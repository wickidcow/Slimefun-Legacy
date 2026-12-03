package io.github.thebusybiscuit.slimefun4.implementation.items.magical.runes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.services.LocalizationService;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.core.services.sounds.SoundConfiguration;
import io.github.thebusybiscuit.slimefun4.core.services.sounds.SoundService;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/** Executes delayed rune commits with entities that have changed ownership since selection. */
class RuneEntityOwnershipTest {
    private SlimefunScheduler scheduler;
    private MockedStatic<Slimefun> slimefun;
    private MockedStatic<SlimefunItem> items;
    private MockedStatic<SlimefunUtils> itemUtils;
    private LocalizationService localization;

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
        scheduler = mock(SlimefunScheduler.class);
        slimefun = mockStatic(Slimefun.class);
        items = mockStatic(SlimefunItem.class);
        itemUtils = mockStatic(SlimefunUtils.class);
        slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
        localization = mock(LocalizationService.class);
        slimefun.when(Slimefun::getLocalization).thenReturn(localization);
        slimefun.when(Slimefun::logger).thenReturn(Logger.getLogger(getClass().getName()));
        SoundService sounds = mock(SoundService.class);
        SoundConfiguration configuration = mock(SoundConfiguration.class);
        when(configuration.getSoundId()).thenReturn("ENTITY_EXPERIENCE_ORB_PICKUP");
        when(sounds.getConfiguration(any())).thenReturn(configuration);
        slimefun.when(Slimefun::getSoundService).thenReturn(sounds);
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

    @ParameterizedTest
    @EnumSource(Ritual.class)
    void movingRuneToAnotherRegionLeavesBothEntitiesUntouched(Ritual ritual) throws Throwable {
        Item rune = mock(Item.class);
        Item target = mock(Item.class);
        Player player = mock(Player.class);
        World world = mock(World.class);
        when(scheduler.isOwnedByCurrentRegion(rune)).thenReturn(false);
        when(scheduler.isOwnedByCurrentRegion(target)).thenReturn(true);

        ritual.commit(ritual.instance(), player, rune, target, new Location(world, 0, 64, 0));

        verifyNoInteractions(rune, target, player, world);
    }

    @ParameterizedTest
    @EnumSource(Ritual.class)
    void movingTargetToAnotherRegionLeavesBothEntitiesUntouched(Ritual ritual) throws Throwable {
        Item rune = mock(Item.class);
        Item target = mock(Item.class);
        Player player = mock(Player.class);
        World world = mock(World.class);
        when(scheduler.isOwnedByCurrentRegion(rune)).thenReturn(true);
        when(scheduler.isOwnedByCurrentRegion(target)).thenReturn(false);
        when(rune.isValid()).thenReturn(true);

        ritual.commit(ritual.instance(), player, rune, target, new Location(world, 0, 64, 0));

        verifyNoInteractions(rune, target, player, world);
    }

    @ParameterizedTest
    @EnumSource(Ritual.class)
    void nearbyForeignEntityIsNotReadDuringSelection(Ritual ritual) throws Throwable {
        Item target = mock(Item.class);
        when(scheduler.isOwnedByCurrentRegion(target)).thenReturn(false);

        assertFalse(ritual.compatible(ritual.instance(), target));

        verifyNoInteractions(target);
    }

    @ParameterizedTest
    @EnumSource(Ritual.class)
    void ownedCandidateStillParticipatesInSelection(Ritual ritual) throws Throwable {
        Item target = mock(Item.class);
        ItemStack stack = mock(ItemStack.class);
        when(scheduler.isOwnedByCurrentRegion(target)).thenReturn(true);
        when(target.getItemStack()).thenReturn(stack);

        assertTrue(ritual.compatible(ritual.instance(), target));
        verify(target, org.mockito.Mockito.atLeastOnce()).getItemStack();
    }

    @ParameterizedTest
    @EnumSource(Ritual.class)
    void replacedRuneStackCannotPayForTheDelayedRitual(Ritual ritual) throws Throwable {
        Item rune = mock(Item.class);
        Item target = mock(Item.class);
        Player player = mock(Player.class);
        World world = mock(World.class);
        when(scheduler.isOwnedByCurrentRegion(rune)).thenReturn(true);
        when(scheduler.isOwnedByCurrentRegion(target)).thenReturn(true);
        when(rune.isValid()).thenReturn(true);
        when(target.isValid()).thenReturn(true);
        ItemStack replacement = mock(ItemStack.class);
        when(rune.getItemStack()).thenReturn(replacement);
        when(replacement.getAmount()).thenReturn(3);
        when(replacement.clone()).thenReturn(mock(ItemStack.class));
        ItemStack targetStack = mock(ItemStack.class);
        when(target.getItemStack()).thenReturn(targetStack);
        when(targetStack.getAmount()).thenReturn(1);
        when(targetStack.getEnchantments()).thenReturn(Map.of());
        when(targetStack.clone()).thenReturn(mock(ItemStack.class));

        ritual.commit(ritual.instance(), player, rune, target, new Location(world, 0, 64, 0));

        verify(target, never()).getItemStack();
        verify(target, never()).remove();
        verify(rune, never()).remove();
        verify(rune, never()).setItemStack(any());
        verifyNoInteractions(player, world);
    }

    @ParameterizedTest
    @MethodSource("ritualsAndPlayerOwnership")
    void ownedCommitConsumesOneRuneAndProducesOnePreparedOutput(Ritual ritual, boolean playerOwned) throws Throwable {
        Item rune = mock(Item.class);
        Item target = mock(Item.class);
        Player player = mock(Player.class);
        World world = mock(World.class);
        Location location = new Location(world, 0, 64, 0);
        ItemStack liveTarget = new ItemStack(Material.DIAMOND_SWORD);
        ItemStack liveRunes = new ItemStack(Material.ENDER_EYE, 3);
        AtomicReference<ItemStack> targetContents = new AtomicReference<>(liveTarget.clone());
        AtomicReference<ItemStack> runeContents = new AtomicReference<>(liveRunes.clone());
        Item outputEntity = mock(Item.class);
        AtomicReference<ItemStack> output = new AtomicReference<>();
        when(scheduler.isOwnedByCurrentRegion(rune)).thenReturn(true);
        when(scheduler.isOwnedByCurrentRegion(target)).thenReturn(true);
        when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(playerOwned);
        when(scheduler.isOwnedByCurrentRegion(outputEntity)).thenReturn(true);
        when(rune.isValid()).thenReturn(true);
        when(target.isValid()).thenReturn(true);
        when(target.getItemStack()).thenAnswer(ignored -> targetContents.get().clone());
        when(rune.getItemStack()).thenAnswer(ignored -> runeContents.get().clone());
        doAnswer(invocation -> {
                    targetContents.set(((ItemStack) invocation.getArgument(0)).clone());
                    return null;
                })
                .when(target)
                .setItemStack(any());
        doAnswer(invocation -> {
                    runeContents.set(((ItemStack) invocation.getArgument(0)).clone());
                    return null;
                })
                .when(rune)
                .setItemStack(any());
        when(outputEntity.isValid()).thenReturn(true);
        when(outputEntity.getItemStack()).thenAnswer(ignored -> output.get());
        when(world.dropItemNaturally(eq(location), any(ItemStack.class), any())).thenAnswer(invocation -> {
            output.set(invocation.getArgument(1));
            Consumer<Item> beforeSpawn = invocation.getArgument(2);
            beforeSpawn.accept(outputEntity);
            return outputEntity;
        });
        SlimefunItem ritualItem = ritual.instance();
        doReturn(true).when(ritualItem).isItem(liveRunes);
        AtomicReference<Runnable> feedback = new AtomicReference<>();
        doAnswer(invocation -> {
                    feedback.set(invocation.getArgument(1));
                    return mock(TaskHandle.class);
                })
                .when(scheduler)
                .runFor(eq(player), any(Runnable.class));

        ritual.commit(ritualItem, player, rune, target, location);

        verify(target).remove();
        ArgumentCaptor<ItemStack> remainder = ArgumentCaptor.forClass(ItemStack.class);
        verify(rune).setItemStack(remainder.capture());
        assertEquals(2, remainder.getValue().getAmount());
        assertTrue(liveRunes.isSimilar(remainder.getValue()));
        verify(rune, never()).remove();
        assertEquals(3, liveRunes.getAmount());
        verify(world).dropItemNaturally(eq(location), any(ItemStack.class), any());
        if (ritual == Ritual.ENCHANTMENT) {
            assertEquals(1, output.get().getEnchantmentLevel(Enchantment.UNBREAKING));
        } else {
            itemUtils.verify(() -> SlimefunUtils.setSoulbound(output.get(), true));
        }
        if (!playerOwned) {
            verifyNoInteractions(localization);
            assertNotNull(feedback.get(), "Translation must follow the player before reading their language");
            feedback.get().run();
        } else {
            verify(scheduler, never()).runFor(eq(player), any(Runnable.class));
        }
        verify(localization)
                .sendMessage(
                        player,
                        "messages." + (ritual == Ritual.ENCHANTMENT ? "enchantment" : "soulbound") + "-rune.success",
                        true);
    }

    static Stream<Arguments> ritualsAndPlayerOwnership() {
        return Stream.of(Ritual.values())
                .flatMap(ritual -> Stream.of(Arguments.of(ritual, true), Arguments.of(ritual, false)));
    }

    enum Ritual {
        ENCHANTMENT(EnchantmentRune.class, "commitEnchantment"),
        SOULBOUND(SoulboundRune.class, "commitSoulbound");

        private final Class<? extends SlimefunItem> type;
        private final String commitMethod;

        Ritual(Class<? extends SlimefunItem> type, String commitMethod) {
            this.type = type;
            this.commitMethod = commitMethod;
        }

        SlimefunItem instance() {
            SlimefunItem instance = mock(type, CALLS_REAL_METHODS);
            doReturn(false).when(instance).isItem(any());
            return instance;
        }

        boolean compatible(SlimefunItem instance, Entity target) throws Throwable {
            return (boolean) invoke(type.getDeclaredMethod("findCompatibleItem", Entity.class), instance, target);
        }

        void commit(SlimefunItem instance, Player player, Item rune, Item target, Location location) throws Throwable {
            if (this == ENCHANTMENT) {
                Enchantment enchantment = Enchantment.UNBREAKING;
                invoke(
                        type.getDeclaredMethod(
                                commitMethod,
                                Player.class,
                                Item.class,
                                Item.class,
                                Enchantment.class,
                                int.class,
                                Location.class),
                        instance,
                        player,
                        rune,
                        target,
                        enchantment,
                        1,
                        location);
            } else {
                invoke(
                        type.getDeclaredMethod(commitMethod, Player.class, Item.class, Item.class, Location.class),
                        instance,
                        player,
                        rune,
                        target,
                        location);
            }
        }

        private static Object invoke(Method method, Object instance, Object... arguments) throws Throwable {
            method.setAccessible(true);
            try {
                return method.invoke(instance, arguments);
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        }
    }
}
