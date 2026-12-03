package io.github.thebusybiscuit.slimefun4.implementation.items.magical.runes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.services.LocalizationService;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.core.services.sounds.SoundConfiguration;
import io.github.thebusybiscuit.slimefun4.core.services.sounds.SoundService;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.magical.runes.RuneEntityOwnershipTest.Ritual;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.logging.Logger;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockito.MockedStatic;

/** Exercises the real ritual commit methods through failed and reentrant Bukkit output creation. */
class RuneOutputConservationTest {
    private static final NamespacedKey OWNER = new NamespacedKey("rune_test", "owner");
    private static final NamespacedKey EFFECT = new NamespacedKey("rune_test", "soulbound");
    private SlimefunScheduler scheduler;
    private LocalizationService localization;
    private MockedStatic<Slimefun> slimefun;
    private MockedStatic<SlimefunItem> items;
    private MockedStatic<SlimefunUtils> itemUtils;

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
        scheduler = mock(SlimefunScheduler.class);
        localization = mock(LocalizationService.class);
        slimefun = mockStatic(Slimefun.class);
        items = mockStatic(SlimefunItem.class);
        itemUtils = mockStatic(SlimefunUtils.class);
        slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
        slimefun.when(Slimefun::getLocalization).thenReturn(localization);
        slimefun.when(Slimefun::logger).thenReturn(mock(Logger.class));
        SoundService sounds = mock(SoundService.class);
        SoundConfiguration configuration = mock(SoundConfiguration.class);
        when(configuration.getSoundId()).thenReturn("ENTITY_EXPERIENCE_ORB_PICKUP");
        when(sounds.getConfiguration(any())).thenReturn(configuration);
        slimefun.when(Slimefun::getSoundService).thenReturn(sounds);
        itemUtils
                .when(() -> SlimefunUtils.setSoulbound(any(ItemStack.class), eq(true)))
                .thenAnswer(invocation -> {
                    ItemStack stack = invocation.getArgument(0);
                    ItemMeta meta = stack.getItemMeta();
                    meta.getPersistentDataContainer().set(EFFECT, PersistentDataType.BYTE, (byte) 1);
                    stack.setItemMeta(meta);
                    return null;
                });
    }

    @AfterEach
    void tearDown() {
        try {
            if (itemUtils != null) itemUtils.close();
            if (items != null) items.close();
            if (slimefun != null) slimefun.close();
        } finally {
            MockBukkit.unmock();
        }
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("ritualsAndRejectedOutputs")
    void rejectedOutputLeavesCurrentInputsUntouched(Ritual ritual, Rejection rejection) throws Throwable {
        Fixture fixture = new Fixture(ritual, 3);
        fixture.rejection = rejection;

        fixture.commit();

        verify(fixture.rune, never()).setItemStack(any());
        verify(fixture.rune, never()).remove();
        verify(fixture.target, never()).setItemStack(any());
        verify(fixture.target, never()).remove();
        assertEquals(fixture.runeAfterListener, fixture.runeStack.get());
        assertEquals(fixture.targetAfterListener, fixture.targetStack.get());
        fixture.verifyFeedback(false);
        if (rejection == Rejection.FOREIGN_OUTPUT) {
            assertNotNull(fixture.cleanup.get(), "Uncommitted foreign output must follow its entity owner");
            verify(fixture.output, never()).remove();
            fixture.outputOwned.set(true);
            fixture.cleanup.get().run();
        }
        assertFalse(fixture.outputValid.get(), "No uncommitted ritual output may remain");
    }

    @ParameterizedTest
    @MethodSource("ritualsAndRuneAmounts")
    void validOutputPreservesComponentsAndConsumesExactlyOneRune(Ritual ritual, int runeAmount) throws Throwable {
        Fixture fixture = new Fixture(ritual, runeAmount);

        fixture.commit();

        fixture.verifySuccess(runeAmount);
    }

    @ParameterizedTest
    @EnumSource(Ritual.class)
    void cosmeticFailureDoesNotDiscardInputsOrPreventAValidOutput(Ritual ritual) throws Throwable {
        Fixture fixture = new Fixture(ritual, 3);
        if (ritual == Ritual.ENCHANTMENT) {
            doThrow(new IllegalStateException("particle failure"))
                    .when(fixture.world)
                    .spawnParticle(Particle.ENCHANTED_HIT, fixture.location, 1);
        } else {
            when(fixture.world.createExplosion(fixture.location, 0))
                    .thenThrow(new IllegalStateException("effect failure"));
        }

        fixture.commit();

        fixture.verifySuccess(3);
    }

    @ParameterizedTest
    @MethodSource("ritualsAndRuneAmounts")
    void targetRemovalListenerSeesConsumedInputsAndItsRuneChangesSurvive(Ritual ritual, int runeAmount)
            throws Throwable {
        Fixture fixture = new Fixture(ritual, runeAmount);
        ItemStack replacement = fixture.originalRunes.clone();
        replacement.setAmount(runeAmount == 1 ? 4 : runeAmount - 1);
        replacement.editMeta(meta -> meta.getPersistentDataContainer().set(OWNER, PersistentDataType.INTEGER, 57319));
        AtomicReference<ItemStack> observedRunes = new AtomicReference<>();
        doAnswer(ignored -> {
                    observedRunes.set(fixture.runeStack.get().clone());
                    fixture.runeStack.set(replacement.clone());
                    fixture.targetValid.set(false);
                    return null;
                })
                .when(fixture.target)
                .remove();

        fixture.commit();

        assertFalse(fixture.targetValid.get());
        assertTrue(fixture.runeValid.get(), "A listener-refilled rune entity must not be retired");
        assertEquals(replacement, fixture.runeStack.get());
        assertEquals(
                runeAmount - 1,
                observedRunes.get().getAmount(),
                "Removal listeners must see the already-consumed rune quantity");
        verify(fixture.rune, never()).remove();
        fixture.verifyOutput();
        fixture.verifyFeedback(true);
    }

    @ParameterizedTest
    @MethodSource("ritualsAndRuneRetirement")
    void targetRemovalListenerCanRetireOrMoveTheConsumedRune(Ritual ritual, boolean movesRune) throws Throwable {
        Fixture fixture = new Fixture(ritual, 1);
        doAnswer(ignored -> {
                    assertTrue(fixture.runeStack.get().isEmpty());
                    if (movesRune) fixture.runeOwned.set(false);
                    else fixture.runeValid.set(false);
                    fixture.targetValid.set(false);
                    return null;
                })
                .when(fixture.target)
                .remove();

        fixture.commit();

        assertTrue(fixture.runeStack.get().isEmpty());
        verify(fixture.rune, never()).remove();
        fixture.verifyOutput();
        fixture.verifyFeedback(true);
    }

    @ParameterizedTest
    @MethodSource("ritualsAndMutationFailures")
    void failedInputWriteRestoresOnlyThisExchangeAndDiscardsOutput(
            Ritual ritual, MutationFailure failure, int runeAmount) throws Throwable {
        Fixture fixture = new Fixture(ritual, runeAmount);
        Item entity = failure.target ? fixture.target : fixture.rune;
        AtomicReference<ItemStack> contents = failure.target ? fixture.targetStack : fixture.runeStack;
        AtomicInteger attempts = new AtomicInteger();
        doAnswer(invocation -> {
                    ItemStack replacement = ((ItemStack) invocation.getArgument(0)).clone();
                    if (attempts.getAndIncrement() == 0) {
                        if (failure.afterMutation) contents.set(replacement);
                        throw new IllegalStateException("input write failure");
                    }
                    contents.set(replacement);
                    return null;
                })
                .when(entity)
                .setItemStack(any());

        fixture.commit();

        assertTrue(fixture.runeValid.get());
        assertTrue(fixture.targetValid.get());
        assertEquals(fixture.originalRunes, fixture.runeStack.get());
        assertEquals(fixture.originalTarget, fixture.targetStack.get());
        assertFalse(fixture.outputValid.get());
        verify(fixture.rune, never()).remove();
        verify(fixture.target, never()).remove();
        fixture.verifyFeedback(false);
    }

    @ParameterizedTest
    @MethodSource("ritualsAndRuneRetirement")
    void inputWriteCompensationDoesNotOverwriteAnInterveningChange(Ritual ritual, boolean changesTarget)
            throws Throwable {
        Fixture fixture = new Fixture(ritual, 3);
        ItemStack changed = stack(Material.DIAMOND, 7, "external replacement");
        doAnswer(ignored -> {
                    if (changesTarget) fixture.targetStack.set(changed.clone());
                    else fixture.runeStack.set(changed.clone());
                    throw new IllegalStateException("input write failed after external change");
                })
                .when(fixture.rune)
                .setItemStack(any());

        fixture.commit();

        assertEquals(changesTarget ? changed : fixture.originalTarget, fixture.targetStack.get());
        assertEquals(changesTarget ? fixture.originalRunes : changed, fixture.runeStack.get());
        assertFalse(fixture.outputValid.get());
        fixture.verifyFeedback(false);
    }

    @ParameterizedTest
    @MethodSource("ritualsAndRetirementFailures")
    void emptyEntityRetirementFailureDoesNotUndoTheCommittedExchange(Ritual ritual, MutationFailure failure)
            throws Throwable {
        Fixture fixture = new Fixture(ritual, 1);
        Item entity = failure.target ? fixture.target : fixture.rune;
        AtomicBoolean valid = failure.target ? fixture.targetValid : fixture.runeValid;
        doAnswer(ignored -> {
                    assertTrue(fixture.targetStack.get().isEmpty());
                    assertTrue(fixture.runeStack.get().isEmpty());
                    if (failure.afterMutation) valid.set(false);
                    throw new IllegalStateException("empty entity retirement failure");
                })
                .when(entity)
                .remove();

        fixture.commit();

        assertTrue(fixture.targetStack.get().isEmpty());
        assertTrue(fixture.runeStack.get().isEmpty());
        fixture.verifyOutput();
        fixture.verifyFeedback(true);
    }

    @ParameterizedTest
    @MethodSource("ritualsAndRuneRetirement")
    void rejectedOutputRemovalFailureCannotLeaveAUsableDuplicate(Ritual ritual, boolean afterRemoval) throws Throwable {
        Fixture fixture = new Fixture(ritual, 3);
        fixture.rejection = Rejection.CHANGED_TARGET_PRESENTATION;
        RuntimeException removalFailure = new IllegalStateException("output removal failure");
        doAnswer(ignored -> {
                    if (afterRemoval) fixture.outputValid.set(false);
                    throw removalFailure;
                })
                .when(fixture.output)
                .remove();

        fixture.commit();

        assertTrue(fixture.outputStack.get().isEmpty(), "Failed cleanup must not retain a usable duplicate stack");
        assertEquals(!afterRemoval, fixture.outputValid.get());
        assertEquals(fixture.runeAfterListener, fixture.runeStack.get());
        assertEquals(fixture.targetAfterListener, fixture.targetStack.get());
        verify(fixture.rune, never()).setItemStack(any());
        verify(fixture.target, never()).setItemStack(any());
        verify(fixture.output).remove();
        verify(fixture.ritualItem).error(anyString(), same(removalFailure));
        fixture.verifyFeedback(false);
    }

    @ParameterizedTest
    @MethodSource("ritualsAndRuneRetirement")
    void outputClearFailureStillAttemptsRemovalAndRetainsBothFailures(Ritual ritual, boolean afterClear)
            throws Throwable {
        Fixture fixture = new Fixture(ritual, 3);
        fixture.rejection = Rejection.CHANGED_TARGET_PRESENTATION;
        RuntimeException clearFailure = new IllegalStateException("output clear failure");
        RuntimeException removalFailure = new IllegalStateException("output removal failure after retiring");
        doAnswer(invocation -> {
                    if (afterClear) {
                        fixture.outputStack.set(((ItemStack) invocation.getArgument(0)).clone());
                    }
                    throw clearFailure;
                })
                .when(fixture.output)
                .setItemStack(any());
        doAnswer(ignored -> {
                    fixture.outputValid.set(false);
                    throw removalFailure;
                })
                .when(fixture.output)
                .remove();

        fixture.commit();

        assertFalse(fixture.outputValid.get(), "Removal must still run after an output setter failure");
        assertEquals(afterClear, fixture.outputStack.get().isEmpty());
        assertEquals(fixture.runeAfterListener, fixture.runeStack.get());
        assertEquals(fixture.targetAfterListener, fixture.targetStack.get());
        verify(fixture.output).setItemStack(any());
        verify(fixture.output).remove();
        verify(fixture.ritualItem).error(anyString(), same(clearFailure));
        assertArrayEquals(new Throwable[] {removalFailure}, clearFailure.getSuppressed());
        fixture.verifyFeedback(false);
    }

    @ParameterizedTest
    @EnumSource(Ritual.class)
    void failedExchangeRetainsItsCauseWhenOutputCleanupAlsoFails(Ritual ritual) throws Throwable {
        Fixture fixture = new Fixture(ritual, 3);
        RuntimeException inputFailure = new IllegalStateException("input write failure");
        RuntimeException removalFailure = new IllegalStateException("output removal failure");
        doThrow(inputFailure).when(fixture.target).setItemStack(any());
        doThrow(removalFailure).when(fixture.output).remove();

        fixture.commit();

        assertEquals(fixture.originalRunes, fixture.runeStack.get());
        assertEquals(fixture.originalTarget, fixture.targetStack.get());
        assertTrue(fixture.outputStack.get().isEmpty());
        verify(fixture.rune, never()).setItemStack(any());
        verify(fixture.target, never()).remove();
        verify(fixture.rune, never()).remove();
        verify(fixture.ritualItem).error(anyString(), same(inputFailure));
        assertArrayEquals(new Throwable[] {removalFailure}, inputFailure.getSuppressed());
        fixture.verifyFeedback(false);
    }

    static Stream<Arguments> ritualsAndRejectedOutputs() {
        return Stream.of(Ritual.values())
                .flatMap(ritual -> Stream.of(Rejection.values()).map(rejection -> Arguments.of(ritual, rejection)));
    }

    static Stream<Arguments> ritualsAndRuneAmounts() {
        return Stream.of(Ritual.values())
                .flatMap(ritual -> Stream.of(Arguments.of(ritual, 1), Arguments.of(ritual, 3)));
    }

    static Stream<Arguments> ritualsAndRuneRetirement() {
        return Stream.of(Ritual.values())
                .flatMap(ritual -> Stream.of(Arguments.of(ritual, true), Arguments.of(ritual, false)));
    }

    static Stream<Arguments> ritualsAndMutationFailures() {
        return Stream.of(Ritual.values())
                .flatMap(ritual -> Stream.of(MutationFailure.values())
                        .flatMap(failure ->
                                Stream.of(Arguments.of(ritual, failure, 1), Arguments.of(ritual, failure, 3))));
    }

    static Stream<Arguments> ritualsAndRetirementFailures() {
        return Stream.of(Ritual.values())
                .flatMap(ritual -> Stream.of(MutationFailure.values()).map(failure -> Arguments.of(ritual, failure)));
    }

    enum MutationFailure {
        TARGET_BEFORE(true, false),
        TARGET_AFTER(true, true),
        RUNE_BEFORE(false, false),
        RUNE_AFTER(false, true);

        final boolean target;
        final boolean afterMutation;

        MutationFailure(boolean target, boolean afterMutation) {
            this.target = target;
            this.afterMutation = afterMutation;
        }
    }

    enum Rejection {
        NULL_BEFORE_CREATE,
        NULL_AFTER_CREATE,
        INVALID_OUTPUT,
        EXCEPTION_BEFORE_CREATE,
        EXCEPTION_AFTER_CREATE,
        CHANGED_OUTPUT,
        CHANGED_RUNE_PDC_TYPE,
        CHANGED_TARGET_PRESENTATION,
        CHANGED_TARGET_AMOUNT,
        RETIRED_RUNE,
        RETIRED_TARGET,
        FOREIGN_RUNE,
        FOREIGN_TARGET,
        FOREIGN_OUTPUT
    }

    private final class Fixture {
        final Ritual ritual;
        final SlimefunItem ritualItem;
        final Item rune = mock(Item.class);
        final Item target = mock(Item.class);
        final Item output = mock(Item.class);
        final Player player = mock(Player.class);
        final World world = mock(World.class);
        final Location location = new Location(world, 0, 64, 0);
        final AtomicBoolean runeOwned = new AtomicBoolean(true);
        final AtomicBoolean targetOwned = new AtomicBoolean(true);
        final AtomicBoolean outputOwned = new AtomicBoolean(true);
        final AtomicBoolean runeValid = new AtomicBoolean(true);
        final AtomicBoolean targetValid = new AtomicBoolean(true);
        final AtomicBoolean outputValid = new AtomicBoolean(false);
        final AtomicReference<ItemStack> runeStack;
        final AtomicReference<ItemStack> targetStack;
        final AtomicReference<ItemStack> outputStack = new AtomicReference<>();
        final AtomicReference<Runnable> cleanup = new AtomicReference<>();
        final ItemStack originalRunes;
        final ItemStack originalTarget;
        ItemStack runeAfterListener;
        ItemStack targetAfterListener;
        Rejection rejection;

        Fixture(Ritual ritual, int runeAmount) {
            this.ritual = ritual;
            originalRunes = stack(Material.ENDER_EYE, runeAmount, "rune");
            originalTarget = stack(Material.DIAMOND_SWORD, 1, "target");
            runeStack = new AtomicReference<>(originalRunes.clone());
            targetStack = new AtomicReference<>(originalTarget.clone());
            runeAfterListener = originalRunes.clone();
            targetAfterListener = originalTarget.clone();
            bind(rune, runeOwned, runeValid, runeStack);
            bind(target, targetOwned, targetValid, targetStack);
            bind(output, outputOwned, outputValid, outputStack);
            when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(true);
            doAnswer(invocation -> {
                        cleanup.set(invocation.getArgument(1));
                        return mock(TaskHandle.class);
                    })
                    .when(scheduler)
                    .runFor(eq(output), any(Runnable.class));
            ritualItem = ritual.instance();
            doReturn(true).when(ritualItem).isItem(originalRunes);
            doNothing().when(ritualItem).error(anyString(), any(Throwable.class));
            when(world.dropItemNaturally(eq(location), any(ItemStack.class), any()))
                    .thenAnswer(invocation -> spawn(invocation.getArgument(1), invocation.getArgument(2)));
            when(world.dropItemNaturally(eq(location), any(ItemStack.class)))
                    .thenAnswer(invocation -> spawn(invocation.getArgument(1), null));
        }

        Item spawn(ItemStack prepared, Consumer<Item> beforeSpawn) {
            // Both Bukkit overloads have the same spawn outcome; the consumer adds a pre-event cleanup handle.
            if (rejection == Rejection.NULL_BEFORE_CREATE) return null;
            if (rejection == Rejection.EXCEPTION_BEFORE_CREATE) throw new IllegalStateException("before create");
            outputStack.set(prepared.clone());
            if (beforeSpawn != null) beforeSpawn.accept(output);
            outputValid.set(true);
            applyListener();
            runeAfterListener = runeStack.get().clone();
            targetAfterListener = targetStack.get().clone();
            if (rejection == Rejection.EXCEPTION_AFTER_CREATE) throw new IllegalStateException("after create");
            return rejection == Rejection.NULL_AFTER_CREATE ? null : output;
        }

        void bind(Item entity, AtomicBoolean owned, AtomicBoolean valid, AtomicReference<ItemStack> currentStack) {
            when(scheduler.isOwnedByCurrentRegion(entity)).thenAnswer(ignored -> owned.get());
            when(entity.isValid()).thenAnswer(ignored -> {
                assertTrue(owned.get(), "Never read validity on a foreign region");
                return valid.get();
            });
            when(entity.getItemStack()).thenAnswer(ignored -> {
                assertTrue(owned.get(), "Never read an item stack on a foreign region");
                return currentStack.get().clone();
            });
            doAnswer(invocation -> {
                        assertTrue(owned.get(), "Never replace an item stack on a foreign region");
                        currentStack.set(((ItemStack) invocation.getArgument(0)).clone());
                        return null;
                    })
                    .when(entity)
                    .setItemStack(any(ItemStack.class));
            doAnswer(ignored -> {
                        assertTrue(owned.get(), "Never remove an entity on a foreign region");
                        valid.set(false);
                        return null;
                    })
                    .when(entity)
                    .remove();
        }

        void applyListener() {
            if (rejection == null) return;
            switch (rejection) {
                case INVALID_OUTPUT -> outputValid.set(false);
                case CHANGED_OUTPUT -> outputStack.get().setAmount(2);
                case CHANGED_RUNE_PDC_TYPE -> {
                    ItemMeta meta = runeStack.get().getItemMeta();
                    meta.getPersistentDataContainer().set(OWNER, PersistentDataType.INTEGER, 57319);
                    runeStack.get().setItemMeta(meta);
                }
                case CHANGED_TARGET_PRESENTATION -> {
                    ItemMeta meta = targetStack.get().getItemMeta();
                    meta.displayName(Component.text("changed by a spawn listener"));
                    targetStack.get().setItemMeta(meta);
                }
                case CHANGED_TARGET_AMOUNT -> targetStack.get().setAmount(2);
                case RETIRED_RUNE -> runeValid.set(false);
                case RETIRED_TARGET -> targetValid.set(false);
                case FOREIGN_RUNE -> runeOwned.set(false);
                case FOREIGN_TARGET -> targetOwned.set(false);
                case FOREIGN_OUTPUT -> outputOwned.set(false);
                default -> {}
            }
        }

        void commit() throws Throwable {
            ritual.commit(ritualItem, player, rune, target, location);
        }

        void verifyFeedback(boolean success) {
            String prefix = "messages." + (ritual == Ritual.ENCHANTMENT ? "enchantment" : "soulbound") + "-rune.";
            verify(localization).sendMessage(player, prefix + (success ? "success" : "fail"), true);
            verify(localization, never()).sendMessage(player, prefix + (success ? "fail" : "success"), true);
        }

        void verifySuccess(int runeAmount) {
            assertFalse(targetValid.get());
            verify(target).remove();
            verifyOutput();
            if (runeAmount == 1) {
                assertFalse(runeValid.get());
                verify(rune).remove();
                assertTrue(runeStack.get().isEmpty());
            } else {
                assertTrue(runeValid.get());
                verify(rune, never()).remove();
                assertEquals(runeAmount - 1, runeStack.get().getAmount());
                assertTrue(originalRunes.isSimilar(runeStack.get()));
            }
            verifyFeedback(true);
        }

        void verifyOutput() {
            assertTrue(outputValid.get());
            verify(output, never()).remove();
            assertEquals(1, outputStack.get().getAmount());
            ItemMeta before = originalTarget.getItemMeta();
            ItemMeta after = outputStack.get().getItemMeta();
            assertEquals(before.displayName(), after.displayName());
            assertEquals(before.lore(), after.lore());
            assertEquals(57319L, after.getPersistentDataContainer().get(OWNER, PersistentDataType.LONG));
        }
    }

    private static ItemStack stack(Material material, int amount, String label) {
        ItemStack result = new ItemStack(material, amount);
        ItemMeta meta = result.getItemMeta();
        meta.displayName(Component.text(label)
                .color(TextColor.color(0x12ABEF))
                .insertion("retained insertion")
                .append(Component.text(" nested component")));
        meta.lore(List.of(Component.text("preserved lore").append(Component.text(" child"))));
        meta.getPersistentDataContainer().set(OWNER, PersistentDataType.LONG, 57319L);
        result.setItemMeta(meta);
        return result;
    }
}
