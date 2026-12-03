package io.github.thebusybiscuit.slimefun4.implementation.items.magical;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.thebusybiscuit.slimefun4.api.events.PlayerRightClickEvent;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile;
import io.github.thebusybiscuit.slimefun4.api.researches.Research;
import io.github.thebusybiscuit.slimefun4.core.handlers.ItemUseHandler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.Event.Result;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockito.MockedStatic;

/** Runs the real item handler with controlled cached/late profile completions and a guarded player. */
class KnowledgeTomeOwnershipTest {
    private final UUID playerId = UUID.randomUUID();
    private final UUID authorId = UUID.randomUUID();
    private final Queue<Runnable> profileCallbacks = new ArrayDeque<>();
    private final List<Runnable> playerTasks = new ArrayList<>();
    private final Set<Research> authorResearches = new HashSet<>();
    private MockedStatic<Slimefun> slimefun;
    private MockedStatic<PlayerProfile> profiles;
    private SlimefunScheduler scheduler;
    private Player player;
    private PlayerInventory inventory;
    private PlayerProfile recipient;
    private PlayerProfile author;
    private Research research;
    private PlayerRightClickEvent event;
    private ItemUseHandler handler;
    private boolean owned = true;
    private boolean online = true;
    private boolean valid = true;
    private boolean recipientCached = true;
    private boolean authorCached;
    private boolean rejectScheduling;
    private boolean retireScheduling;
    private GameMode gameMode = GameMode.SURVIVAL;

    @BeforeEach
    void setup() {
        var server = MockBukkit.mock();
        inventory = server.addPlayer().getInventory();
        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.isOnline()).thenAnswer(ignored -> {
            requireOwner();
            return online;
        });
        when(player.isValid()).thenAnswer(ignored -> {
            requireOwner();
            return valid;
        });
        when(player.getGameMode()).thenAnswer(ignored -> {
            requireOwner();
            return gameMode;
        });
        when(player.getInventory()).thenAnswer(ignored -> {
            requireOwner();
            return inventory;
        });
        scheduler = mock(SlimefunScheduler.class);
        when(scheduler.isOwnedByCurrentRegion(player)).thenAnswer(ignored -> owned);
        when(scheduler.runFor(eq(player), any(Runnable.class))).thenAnswer(invocation -> {
            if (rejectScheduling) throw new RejectedExecutionException("Controlled disabled scheduler");
            if (!retireScheduling) playerTasks.add(invocation.getArgument(1));
            return mock(TaskHandle.class);
        });
        slimefun = mockStatic(Slimefun.class);
        slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
        profiles = mockStatic(PlayerProfile.class);
        recipient = mock(PlayerProfile.class);
        author = mock(PlayerProfile.class);
        profiles.when(() -> PlayerProfile.get(eq(player), any())).thenAnswer(invocation -> {
            Consumer<PlayerProfile> callback = invocation.getArgument(1);
            completeOrQueue(recipientCached, () -> callback.accept(recipient));
            return recipientCached;
        });
        profiles.when(() -> PlayerProfile.fromUUID(eq(authorId), any())).thenAnswer(invocation -> {
            Consumer<PlayerProfile> callback = invocation.getArgument(1);
            completeOrQueue(authorCached, () -> callback.accept(author));
            return authorCached;
        });
        research = mock(Research.class);
        authorResearches.add(research);
        when(author.getResearches()).thenAnswer(ignored -> Set.copyOf(authorResearches));
        ItemStack tome = tome(37);
        inventory.setItem(0, tome);
        event = mock(PlayerRightClickEvent.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.getItem()).thenReturn(tome);
        handler = mock(KnowledgeTome.class, CALLS_REAL_METHODS).getItemHandler();
    }

    @AfterEach
    void teardown() {
        try {
            if (profiles != null) profiles.close();
            if (slimefun != null) slimefun.close();
        } finally {
            MockBukkit.unmock();
        }
    }

    @ParameterizedTest
    @CsvSource({"true,false", "false,true", "false,false"})
    void lateProfilesWaitForPlayerOwnerBeforeReadingOrConsuming(boolean cachedRecipient, boolean cachedAuthor) {
        recipientCached = cachedRecipient;
        authorCached = cachedAuthor;
        startUse();
        finishProfilesWithoutOwnership();

        assertEquals(1, playerTasks.size());
        verifyNoLivePlayerReads();
        assertEquals(37, inventory.getItem(0).getAmount());
        verifyNoInteractions(research);

        runPlayerTasks();
        assertEquals(36, inventory.getItem(0).getAmount());
        verify(research).unlock(player, true);
    }

    @Test
    void cachedOwnedProfilesKeepImmediateOneItemPayment() {
        authorCached = true;
        handler.onRightClick(event);

        assertTrue(profileCallbacks.isEmpty());
        assertTrue(playerTasks.isEmpty());
        assertEquals(36, inventory.getItem(0).getAmount());
        verify(research).unlock(player, true);
        verify(event).setUseBlock(Result.DENY);
    }

    @Test
    void callbackThatStillLacksOwnershipCannotReadPlayerState() {
        startUse();
        finishProfilesWithoutOwnership();
        playerTasks.getFirst().run();

        verifyNoLivePlayerReads();
        assertEquals(37, inventory.getItem(0).getAmount());
        verifyNoInteractions(research);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retiredOrDisconnectedPlayerKeepsTome(boolean disconnect) {
        startUse();
        finishProfilesWithoutOwnership();
        online = !disconnect;
        valid = disconnect;
        runPlayerTasks();

        assertEquals(37, inventory.getItem(0).getAmount());
        verify(player, never()).getInventory();
        verifyNoInteractions(research);
    }

    @Test
    void disconnectedCachedPlayerDoesNotConsumeOrGrant() {
        authorCached = true;
        online = false;
        handler.onRightClick(event);

        assertEquals(37, inventory.getItem(0).getAmount());
        verify(player, never()).getInventory();
        verifyNoInteractions(research);
    }

    @Test
    void failedSchedulerAdmissionDoesNotConsumeOrGrant() {
        startUse();
        rejectScheduling = true;
        assertThrows(RejectedExecutionException.class, this::finishProfilesWithoutOwnership);

        verifyNoLivePlayerReads();
        assertEquals(37, inventory.getItem(0).getAmount());
        verifyNoInteractions(research);
    }

    @Test
    void retiredSchedulerAdmissionDoesNotConsumeOrGrant() {
        startUse();
        retireScheduling = true;
        finishProfilesWithoutOwnership();

        assertTrue(playerTasks.isEmpty());
        verifyNoLivePlayerReads();
        assertEquals(37, inventory.getItem(0).getAmount());
        verifyNoInteractions(research);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingInitiatingTomeDoesNotGrantEvenInCreative(boolean creative) {
        gameMode = creative ? GameMode.CREATIVE : GameMode.SURVIVAL;
        startUse();
        finishProfilesWithoutOwnership();
        inventory.clear();
        runPlayerTasks();

        assertTrue(inventory.isEmpty());
        verifyNoInteractions(research);
    }

    @Test
    void changedTypedMetadataCannotPayForCapturedTome() {
        startUse();
        finishProfilesWithoutOwnership();
        ItemStack replacement = tome(37);
        var meta = replacement.getItemMeta();
        meta.getPersistentDataContainer().set(new NamespacedKey("test", "owner"), PersistentDataType.LONG, 992L);
        replacement.setItemMeta(meta);
        inventory.setItem(0, replacement);
        byte[] original = replacement.serializeAsBytes();
        runPlayerTasks();

        assertArrayEquals(original, inventory.getItem(0).serializeAsBytes());
        verifyNoInteractions(research);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void validTransferPreservesAllRemainingComponentsAndCreativeCost(boolean creative) {
        gameMode = creative ? GameMode.CREATIVE : GameMode.SURVIVAL;
        ItemStack expected = inventory.getItem(0).clone();
        expected.setAmount(creative ? 37 : 36);
        byte[] expectedBytes = expected.serializeAsBytes();
        startUse();
        finishProfilesWithoutOwnership();
        runPlayerTasks();

        assertArrayEquals(expectedBytes, inventory.getItem(0).serializeAsBytes());
        verify(research).unlock(player, true);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void movingTheExactTomeToOffhandPreservesCreativeUseAndStoragePaymentRules(boolean creative) {
        gameMode = creative ? GameMode.CREATIVE : GameMode.SURVIVAL;
        startUse();
        finishProfilesWithoutOwnership();
        ItemStack offhand = inventory.getItem(0).clone();
        inventory.setItem(0, null);
        inventory.setItemInOffHand(offhand);
        byte[] original = offhand.serializeAsBytes();
        runPlayerTasks();

        assertArrayEquals(original, inventory.getItemInOffHand().serializeAsBytes());
        if (creative) verify(research).unlock(player, true);
        else verifyNoInteractions(research);
    }

    @Test
    void changedOffhandTomeCannotAuthorizeCreativeTransfer() {
        gameMode = GameMode.CREATIVE;
        startUse();
        finishProfilesWithoutOwnership();
        ItemStack other = tome(37);
        var meta = other.getItemMeta();
        meta.getPersistentDataContainer().set(new NamespacedKey("test", "owner"), PersistentDataType.LONG, 993L);
        other.setItemMeta(meta);
        inventory.setItem(0, null);
        inventory.setItemInOffHand(other);
        byte[] original = other.serializeAsBytes();
        runPlayerTasks();

        assertArrayEquals(original, inventory.getItemInOffHand().serializeAsBytes());
        verifyNoInteractions(research);
    }

    @Test
    void snapshotRetainsTheResearchOrderReturnedByTheProfile() {
        Research later = mock(Research.class);
        when(author.getResearches()).thenReturn(new LinkedHashSet<>(List.of(research, later)));
        startUse();
        finishProfilesWithoutOwnership();
        runPlayerTasks();

        var order = inOrder(research, later);
        order.verify(research).unlock(player, true);
        order.verify(later).unlock(player, true);
        assertEquals(36, inventory.getItem(0).getAmount());
    }

    @Test
    void unreadableResearchSnapshotCannotConsumeAnItem() {
        authorCached = true;
        when(author.getResearches()).thenThrow(new IllegalStateException("Controlled unreadable snapshot"));
        byte[] original = inventory.getItem(0).serializeAsBytes();

        assertThrows(IllegalStateException.class, () -> handler.onRightClick(event));

        assertArrayEquals(original, inventory.getItem(0).serializeAsBytes());
        verifyNoInteractions(research);
    }

    @Test
    void queuedTransferUsesTheCompletedProfileSnapshot() {
        startUse();
        finishProfilesWithoutOwnership();
        Research addedLater = mock(Research.class);
        authorResearches.clear();
        authorResearches.add(addedLater);
        runPlayerTasks();

        verify(research).unlock(player, true);
        verifyNoInteractions(addedLater);
        assertEquals(36, inventory.getItem(0).getAmount());
    }

    @Test
    void independentPendingUsesCannotSpendOneTomeTwice() {
        inventory.getItem(0).setAmount(1);
        handler.onRightClick(event);
        handler.onRightClick(event);
        clearInvocations(player);
        finishProfilesWithoutOwnership();
        assertEquals(2, playerTasks.size());
        runPlayerTasks();

        assertTrue(inventory.isEmpty());
        verify(research).unlock(player, true);
    }

    @Test
    void independentPendingUsesEachPayExactlyOneAvailableTome() {
        handler.onRightClick(event);
        handler.onRightClick(event);
        clearInvocations(player);
        finishProfilesWithoutOwnership();
        runPlayerTasks();

        assertEquals(35, inventory.getItem(0).getAmount());
        verify(research, times(2)).unlock(player, true);
    }

    @Test
    void oneCompletionCannotCommitTwice() {
        startUse();
        finishProfilesWithoutOwnership();
        Runnable callback = playerTasks.getFirst();
        owned = true;
        callback.run();
        callback.run();

        assertEquals(36, inventory.getItem(0).getAmount());
        verify(research).unlock(player, true);
    }

    private void requireOwner() {
        assertTrue(owned, "Profile completion accessed live player state outside its owner");
    }

    private void startUse() {
        handler.onRightClick(event);
        clearInvocations(player);
        assertFalse(profileCallbacks.isEmpty());
    }

    private void finishProfilesWithoutOwnership() {
        owned = false;
        while (!profileCallbacks.isEmpty()) profileCallbacks.remove().run();
    }

    private void runPlayerTasks() {
        owned = true;
        for (Runnable task : List.copyOf(playerTasks)) task.run();
    }

    private void completeOrQueue(boolean cached, Runnable callback) {
        if (cached) callback.run();
        else profileCallbacks.add(callback);
    }

    private void verifyNoLivePlayerReads() {
        verify(player, never()).isOnline();
        verify(player, never()).isValid();
        verify(player, never()).getGameMode();
        verify(player, never()).getInventory();
    }

    private ItemStack tome(int amount) {
        ItemStack tome = new ItemStack(Material.BOOK, amount);
        var meta = tome.getItemMeta();
        meta.displayName(Component.text("Tome of Knowledge", NamedTextColor.AQUA));
        meta.lore(List.of(
                Component.text("Owner: prior player"),
                Component.text(authorId.toString(), NamedTextColor.BLACK),
                Component.text("Keep this custom lore").insertion("preserved-insertion")));
        meta.getPersistentDataContainer()
                .set(
                        new NamespacedKey("slimefun", "slimefun_item"),
                        PersistentDataType.STRING,
                        "TOME_OF_KNOWLEDGE_SHARING");
        meta.getPersistentDataContainer().set(new NamespacedKey("test", "owner"), PersistentDataType.LONG, 731L);
        meta.getPersistentDataContainer()
                .set(new NamespacedKey("test", "payload"), PersistentDataType.BYTE_ARRAY, new byte[] {0, -1, 37, 12});
        tome.setItemMeta(meta);
        return tome;
    }
}
