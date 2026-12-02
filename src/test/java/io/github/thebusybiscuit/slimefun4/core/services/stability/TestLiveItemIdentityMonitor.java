package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Observation;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class TestLiveItemIdentityMonitor {

    private final AtomicReference<Runnable> timer = new AtomicReference<>();
    private final Queue<Work> queued = new ArrayDeque<>();
    private final List<Player> players = new ArrayList<>();
    private SlimefunScheduler scheduler;
    private TaskHandle timerHandle;
    private LiveItemIdentityMonitor monitor;
    private ItemStack template;
    private int discoveries;

    @BeforeEach
    void setup() {
        MockBukkit.mock();
        template = item("CORE_OR_ADDON_ITEM", NamedTextColor.GREEN);
        scheduler = mock(SlimefunScheduler.class);
        timerHandle = mock(TaskHandle.class);
        when(scheduler.isOwnedByCurrentRegion(any(Entity.class))).thenReturn(true);
        when(scheduler.runAtFixedRate(any(Runnable.class), anyLong(), anyLong()))
                .thenAnswer(invocation -> {
                    timer.set(invocation.getArgument(0));
                    return timerHandle;
                });
        when(scheduler.runFor(any(Entity.class), any(Runnable.class), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    queued.add(
                            new Work(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)));
                    return mock(TaskHandle.class);
                });
        monitor = monitor(() -> 0L);
    }

    private LiveItemIdentityMonitor monitor(LongSupplier clock) {
        return new LiveItemIdentityMonitor(
                () -> scheduler,
                () -> {
                    discoveries++;
                    return players;
                },
                id -> id.equals("CORE_OR_ADDON_ITEM") ? template : null,
                clock);
    }

    @AfterEach
    void cleanup() {
        try {
            if (monitor != null) {
                monitor.stop();
            }
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test
    void disabledUntilExplicitStartAndRejectsInvalidBudgets() {
        assertFalse(monitor.snapshot().running());
        assertEquals(0, discoveries);
        assertThrows(IllegalArgumentException.class, () -> monitor.start(0));
        assertThrows(IllegalArgumentException.class, () -> monitor.start(9));
        assertTrue(monitor.start(4));
        assertFalse(monitor.start(4));
        verify(scheduler, times(1)).runAtFixedRate(any(Runnable.class), anyLong(), anyLong());
    }

    @Test
    void onePendingOwnerTaskBoundsGlobalWorkAndReadsOnlyItsSlice() {
        Player player = player();
        PlayerInventory inventory = player.getInventory();
        ItemStack old = item("CORE_OR_ADDON_ITEM", NamedTextColor.RED);
        old.setAmount(63);
        when(inventory.getItem(0)).thenReturn(old);
        byte[] original = old.serializeAsBytes();
        byte[] registered = template.serializeAsBytes();
        assertTrue(monitor.start(4));
        timer.get().run();
        timer.get().run();
        timer.get().run();
        assertEquals(1, queued.size());
        verify(inventory, never()).getItem(anyInt());
        queued.remove().run().run();
        assertEquals(4, observations());
        assertEquals(1L, monitor.snapshot().observations().get(Observation.PRESENTATION_ONLY_CANDIDATE));
        verify(inventory, never()).getItem(4);
        assertArrayEquals(original, old.serializeAsBytes());
        assertArrayEquals(registered, template.serializeAsBytes());
        verify(inventory, never()).setItem(anyInt(), any(ItemStack.class));
    }

    @Test
    void stopsBetweenSlotsWhenCooperativeTimeBudgetIsExhausted() {
        player();
        AtomicLong clock = new AtomicLong();
        monitor = monitor(() -> clock.getAndAdd(2_000_000L));
        assertTrue(monitor.start(8));
        slice();
        assertEquals(1, observations());
    }

    @Test
    void ordinaryStoragePassesProgressAcrossPlayersAndRepeatWithoutScanningEquipment() {
        Player first = player();
        Player second = player();
        assertTrue(monitor.start(4));
        for (int i = 0; i < 18; i++) {
            slice();
        }
        assertEquals(2, monitor.snapshot().completedPlayerPasses());
        assertEquals(72, observations());
        verify(first.getInventory(), never()).getItem(36);
        verify(second.getInventory(), never()).getItem(36);
        slice();
        assertEquals(1, monitor.snapshot().completedRounds());
        assertEquals(76, observations());
    }

    @Test
    void entityRetirementAdvancesWithoutTouchingInventory() {
        Player first = player();
        Player second = player();
        assertTrue(monitor.start(4));
        timer.get().run();
        queued.remove().retired().run();
        timer.get().run();
        Work work = queued.remove();
        assertEquals(second, work.player());
        work.run().run();
        assertEquals(1, monitor.snapshot().unavailablePlayers());
        verify(first.getInventory(), never()).getItem(anyInt());
    }

    @Test
    void ownershipFailureRefusesEvenObtainingPlayerInventory() {
        Player player = player();
        when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(false);
        assertTrue(monitor.start(4));
        slice();
        assertEquals(1, monitor.snapshot().unavailablePlayers());
        verify(player, times(0)).getInventory();
        assertEquals(0, observations());
    }

    @Test
    void stoppedAndSupersededTasksCannotReadOrAdvanceNewRun() {
        Player player = player();
        assertTrue(monitor.start(4));
        timer.get().run();
        Work stale = queued.remove();
        monitor.stop();
        verify(timerHandle).cancel();
        assertFalse(monitor.snapshot().running());
        assertTrue(monitor.start(4));
        stale.run().run();
        stale.retired().run();
        verify(player, times(0)).getInventory();
        assertEquals(0, observations());
        slice();
        assertEquals(4, observations());
        assertEquals(0, monitor.snapshot().unavailablePlayers());
    }

    @Test
    void capacityIsExplicitAndSnapshotsDoNotExposePlayersOrMutableCounters() {
        for (int i = 0; i < 129; i++) {
            player();
        }
        assertTrue(monitor.start(4));
        slice();
        var snapshot = monitor.snapshot();
        assertEquals(1, snapshot.playersOutsideCapacity());
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.observations().put(Observation.MATCH, 9L));
        assertEquals(4, observations());
    }

    @Test
    void genuineTypedDataAndUnknownIdRemainDistinctFromPresentationCandidates() {
        PlayerInventory inventory = mock(PlayerInventory.class);
        ItemStack historical = item("CORE_OR_ADDON_ITEM", NamedTextColor.RED);
        historical.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("addon", "owner"), PersistentDataType.INTEGER, 77));
        template.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("addon", "owner"), PersistentDataType.LONG, 77L));
        when(inventory.getItem(0)).thenReturn(historical);
        assertEquals(Observation.OTHER_DIFFERENCE, LiveItemIdentityMonitor.observe(inventory, 0, ignored -> template));
        assertEquals(
                Observation.UNKNOWN_ID,
                LiveItemIdentityMonitor.observe(inventory, 0, ignored -> item("DIFFERENT_ID", NamedTextColor.RED)));
        assertEquals(Observation.UNKNOWN_ID, LiveItemIdentityMonitor.observe(inventory, 0, ignored -> null));
    }

    @Test
    void changedSlotCannotBeReportedAsStableMatchAndIsNotOverwritten() {
        PlayerInventory inventory = mock(PlayerInventory.class);
        ItemStack foreign = item("DIFFERENT_ID", NamedTextColor.RED);
        when(inventory.getItem(0)).thenReturn(template, foreign);
        assertEquals(Observation.UNAVAILABLE, LiveItemIdentityMonitor.observe(inventory, 0, ignored -> template));
        verify(inventory, never()).setItem(anyInt(), any(ItemStack.class));
    }

    @Test
    void failedOwnerReadDoesNotStrandMonitoring() {
        Player first = player();
        Player second = player();
        when(first.getInventory()).thenThrow(new IllegalStateException("retired"));
        assertTrue(monitor.start(4));
        slice();
        timer.get().run();
        Work work = queued.remove();
        assertEquals(second, work.player());
        work.run().run();
        assertEquals(1, monitor.snapshot().unavailablePlayers());
        assertEquals(4, observations());
    }

    @Test
    void rejectedSchedulerHandlesDoNotReportAStartedMonitorOrStrandAnOwnerSlice() {
        when(timerHandle.isCancelled()).thenReturn(true);
        assertFalse(monitor.start(4));
        assertFalse(monitor.snapshot().running());
        assertEquals(1, monitor.snapshot().schedulingFailures());
        when(timerHandle.isCancelled()).thenReturn(false);
        player();
        TaskHandle refused = mock(TaskHandle.class);
        when(refused.isCancelled()).thenReturn(true);
        when(scheduler.runFor(any(Entity.class), any(Runnable.class), any(Runnable.class)))
                .thenReturn(refused);
        assertTrue(monitor.start(4));
        timer.get().run();
        timer.get().run();
        assertEquals(2, monitor.snapshot().schedulingFailures());
        assertEquals(0, observations());
    }

    private Player player() {
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(inventory.getSize()).thenReturn(41);
        when(player.getInventory()).thenReturn(inventory);
        when(player.isOnline()).thenReturn(true);
        players.add(player);
        return player;
    }

    private void slice() {
        timer.get().run();
        queued.remove().run().run();
    }

    private long observations() {
        return monitor.snapshot().observations().values().stream()
                .mapToLong(Long::longValue)
                .sum();
    }

    private static ItemStack item(String id, NamedTextColor color) {
        ItemStack stack = new ItemStack(Material.PAPER);
        stack.editMeta(meta -> {
            meta.displayName(Component.text("Historical item", color));
            meta.getPersistentDataContainer()
                    .set(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING, id);
        });
        return stack;
    }

    private record Work(Entity player, Runnable run, Runnable retired) {}
}
