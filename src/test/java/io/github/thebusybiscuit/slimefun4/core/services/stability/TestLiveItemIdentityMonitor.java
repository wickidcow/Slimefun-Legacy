package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Observation;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Source;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Target;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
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
        when(scheduler.isOwnedByCurrentRegion(any(Location.class))).thenReturn(true);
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
        when(scheduler.runAt(any(Location.class), any(Runnable.class))).thenAnswer(invocation -> {
            queued.add(new Work(null, invocation.getArgument(1), () -> {}));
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
        assertEquals(Set.of(Source.PLAYER_STORAGE), monitor.sourceSnapshot().enabledSources());
        assertEquals(0, sourceObservations(Source.PLAYER_STORAGE));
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

    @Test
    void additionalSourcesRequireExplicitOptInAndAdmissionReadsOnlyCapturedMetadata() {
        Target target = target(Source.DROPPED_ITEM, 1);
        assertFalse(monitor.accepts(Source.DROPPED_ITEM));
        assertFalse(monitor.offer(target));
        assertTrue(monitor.start(4));
        assertFalse(monitor.offer(target));
        assertFalse(monitor.accepts(Source.DROPPED_ITEM));
        monitor.stop();
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM)));
        assertTrue(monitor.accepts(Source.PLAYER_STORAGE));
        assertTrue(monitor.accepts(Source.DROPPED_ITEM));
        when(scheduler.isOwnedByCurrentRegion(target.entityOwner())).thenReturn(false);
        assertFalse(monitor.offer(target));
        when(scheduler.isOwnedByCurrentRegion(target.entityOwner())).thenReturn(true);
        assertTrue(monitor.offer(target));
        assertFalse(monitor.offer(target));
        verify(target, never()).isCurrent();
        verify(target, never()).size();
        verify(target, never()).item(anyInt());
        assertEquals(1, source(Source.DROPPED_ITEM).retainedTargets());
    }

    @Test
    void allSourcesShareOneBudgetAndAlternateFairlyWithPlayerStorage() {
        Player player = player();
        Target drop = target(Source.DROPPED_ITEM, 1);
        Target container = target(Source.ACCESSED_CONTAINER, 6);
        Target machine = target(Source.MACHINE_MENU, 2);
        ItemStack old = item("CORE_OR_ADDON_ITEM", NamedTextColor.RED);
        old.setAmount(63);
        when(drop.item(0)).thenReturn(old);
        byte[] original = old.serializeAsBytes();
        byte[] registered = template.serializeAsBytes();
        assertTrue(monitor.start(4, Set.of(Source.values())));
        assertTrue(monitor.offer(drop));
        assertTrue(monitor.offer(container));
        assertTrue(monitor.offer(machine));
        for (int i = 0; i < 10; i++) {
            timer.get().run();
            timer.get().run();
            assertEquals(1, queued.size());
            queued.remove().run().run();
        }
        assertEquals(20, sourceObservations(Source.PLAYER_STORAGE));
        assertEquals(2, sourceObservations(Source.DROPPED_ITEM));
        assertEquals(6, sourceObservations(Source.ACCESSED_CONTAINER));
        assertEquals(2, sourceObservations(Source.MACHINE_MENU));
        assertEquals(2, source(Source.DROPPED_ITEM).completedPasses());
        assertEquals(1, source(Source.ACCESSED_CONTAINER).completedPasses());
        assertEquals(1, source(Source.MACHINE_MENU).completedPasses());
        assertEquals(30, observations());
        assertArrayEquals(original, old.serializeAsBytes());
        assertArrayEquals(registered, template.serializeAsBytes());
        verify(player.getInventory(), never()).setItem(anyInt(), any(ItemStack.class));
    }

    @Test
    void changedOwnerRefusesAllTargetStateAndLaterSourcesStillProgress() {
        Target first = target(Source.ACCESSED_CONTAINER, 4);
        Target second = target(Source.DROPPED_ITEM, 1);
        assertTrue(monitor.start(4, Set.of(Source.ACCESSED_CONTAINER, Source.DROPPED_ITEM)));
        assertTrue(monitor.offer(first));
        assertTrue(monitor.offer(second));
        when(scheduler.isOwnedByCurrentRegion(first.locationOwner())).thenReturn(false);
        slice();
        verify(first, never()).isCurrent();
        verify(first, never()).size();
        verify(first, never()).item(anyInt());
        assertEquals(1, source(Source.ACCESSED_CONTAINER).unavailableTargets());
        assertEquals(0, source(Source.ACCESSED_CONTAINER).retainedTargets());
        slice();
        assertEquals(1, sourceObservations(Source.DROPPED_ITEM));
    }

    @Test
    void targetIdentityChangingDuringComparisonCannotContributeAStableObservation() {
        Target target = target(Source.MACHINE_MENU, 1);
        when(target.item(0)).thenReturn(template);
        when(target.isCurrent()).thenReturn(true, true, false);
        assertTrue(monitor.start(4, Set.of(Source.MACHINE_MENU)));
        assertTrue(monitor.offer(target));
        slice();
        assertEquals(0, sourceObservations(Source.MACHINE_MENU));
        assertEquals(1, source(Source.MACHINE_MENU).unavailableTargets());
        assertEquals(0, source(Source.MACHINE_MENU).completedPasses());
        assertTrue(monitor.sourceSnapshot().registeredItems().isEmpty());
    }

    @Test
    void changedDroppedStackIsUnavailableWithoutRecordingSensitiveUnknownIds() {
        Target target = target(Source.DROPPED_ITEM, 1);
        ItemStack unknown = item("UNREGISTERED_PRIVATE_VALUE", NamedTextColor.RED);
        when(target.item(0)).thenReturn(template, unknown);
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM)));
        assertTrue(monitor.offer(target));
        slice();
        assertEquals(1L, source(Source.DROPPED_ITEM).observations().get(Observation.UNAVAILABLE));
        assertTrue(monitor.sourceSnapshot().registeredItems().isEmpty());
        slice();
        assertEquals(1L, source(Source.DROPPED_ITEM).observations().get(Observation.UNKNOWN_ID));
        assertTrue(monitor.sourceSnapshot().registeredItems().isEmpty());
    }

    @Test
    void sharedTargetCapacityAndReferenceDeduplicationAreExplicitAndImmutable() {
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM, Source.ACCESSED_CONTAINER)));
        Target first = null;
        for (int i = 0; i < 128; i++) {
            Target target = target(i % 2 == 0 ? Source.DROPPED_ITEM : Source.ACCESSED_CONTAINER, 1);
            if (first == null) {
                first = target;
            }
            assertTrue(monitor.offer(target));
        }
        assertFalse(monitor.offer(first));
        assertFalse(monitor.offer(target(Source.ACCESSED_CONTAINER, 1)));
        assertEquals(64, source(Source.DROPPED_ITEM).retainedTargets());
        assertEquals(64, source(Source.ACCESSED_CONTAINER).retainedTargets());
        assertEquals(1, source(Source.ACCESSED_CONTAINER).capacityRejections());
        var snapshot = monitor.sourceSnapshot();
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.enabledSources().clear());
        assertThrows(
                UnsupportedOperationException.class, () -> snapshot.sources().clear());
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.sources().get(Source.DROPPED_ITEM).observations().put(Observation.MATCH, 10L));
        monitor.stop();
        assertEquals(0, source(Source.DROPPED_ITEM).retainedTargets());
        assertEquals(0, source(Source.ACCESSED_CONTAINER).retainedTargets());
        assertEquals(64, snapshot.sources().get(Source.DROPPED_ITEM).retainedTargets());
    }

    @Test
    void expiredSourcesAreReleasedWithoutOwnerOrInventoryReads() {
        AtomicLong clock = new AtomicLong();
        monitor = monitor(clock::get);
        Target target = target(Source.MACHINE_MENU, 54);
        assertTrue(monitor.start(4, Set.of(Source.MACHINE_MENU)));
        assertTrue(monitor.offer(target));
        clock.set(60_000_000_000L);
        timer.get().run();
        assertTrue(queued.isEmpty());
        assertEquals(1, source(Source.MACHINE_MENU).expiredTargets());
        assertEquals(0, source(Source.MACHINE_MENU).retainedTargets());
        verify(target, never()).isCurrent();
        verify(target, never()).size();
        verify(target, never()).item(anyInt());
    }

    @Test
    void timedOutPendingCallbackCannotClearAnotherTaskInTheSameSession() {
        AtomicLong clock = new AtomicLong();
        monitor = monitor(clock::get);
        Target first = target(Source.DROPPED_ITEM, 1);
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM)));
        assertTrue(monitor.offer(first));
        timer.get().run();
        Work stale = queued.remove();
        clock.set(60_000_000_000L);
        timer.get().run();
        assertEquals(1, source(Source.DROPPED_ITEM).schedulingFailures());
        Target second = target(Source.DROPPED_ITEM, 1);
        assertTrue(monitor.offer(second));
        timer.get().run();
        stale.run().run();
        stale.retired().run();
        timer.get().run();
        assertEquals(1, queued.size());
        verify(first, never()).isCurrent();
        verify(first, never()).item(anyInt());
        queued.remove().run().run();
        assertEquals(1, sourceObservations(Source.DROPPED_ITEM));
        assertEquals(1, source(Source.DROPPED_ITEM).retainedTargets());
    }

    @Test
    void unloadInvalidatesOnlyCapturedChunkAndStaleTaskCannotClearReopenedTarget() {
        World world = mock(World.class);
        Location location = new Location(world, 32, 64, -16);
        Target target = target(Source.ACCESSED_CONTAINER, 4);
        when(target.locationOwner()).thenReturn(location);
        assertTrue(monitor.start(4, Set.of(Source.ACCESSED_CONTAINER)));
        assertTrue(monitor.offer(target));
        location.setX(96); // The admitted owner metadata must be detached from this mutable object.
        timer.get().run();
        Work stale = queued.remove();
        monitor.invalidateChunk(world, 6, -1);
        assertEquals(1, source(Source.ACCESSED_CONTAINER).retainedTargets());
        monitor.invalidateChunk(world, 2, -1);
        assertEquals(0, source(Source.ACCESSED_CONTAINER).retainedTargets());
        assertEquals(1, source(Source.ACCESSED_CONTAINER).unavailableTargets());
        assertTrue(monitor.offer(target));
        timer.get().run();
        stale.run().run();
        timer.get().run();
        assertEquals(1, queued.size());
        verify(target, never()).isCurrent();
        queued.remove().run().run();
        assertEquals(4, sourceObservations(Source.ACCESSED_CONTAINER));
    }

    @Test
    void synchronousEntityRetirementAndCancelledHandleReleaseOnlyOnce() {
        Target target = target(Source.DROPPED_ITEM, 1);
        TaskHandle cancelled = mock(TaskHandle.class);
        when(cancelled.isCancelled()).thenReturn(true);
        when(scheduler.runFor(any(Entity.class), any(Runnable.class), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    invocation.<Runnable>getArgument(2).run();
                    return cancelled;
                });
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM)));
        assertTrue(monitor.offer(target));
        timer.get().run();
        assertEquals(1, source(Source.DROPPED_ITEM).unavailableTargets());
        assertEquals(0, source(Source.DROPPED_ITEM).schedulingFailures());
        assertEquals(0, source(Source.DROPPED_ITEM).retainedTargets());
        verify(target, never()).isCurrent();
    }

    @Test
    void invalidSourceSizesAndReadExceptionsFailClosedAndReleaseReferences() {
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM, Source.MACHINE_MENU)));
        for (int size : new int[] {0, 55}) {
            Target target = target(Source.MACHINE_MENU, size);
            assertTrue(monitor.offer(target));
            slice();
            verify(target, never()).item(anyInt());
        }
        Target invalidDrop = target(Source.DROPPED_ITEM, 2);
        assertTrue(monitor.offer(invalidDrop));
        slice();
        verify(invalidDrop, never()).item(anyInt());
        Target broken = target(Source.MACHINE_MENU, 4);
        when(broken.isCurrent()).thenThrow(new IllegalStateException("unloaded"));
        assertTrue(monitor.offer(broken));
        slice();
        assertEquals(3, source(Source.MACHINE_MENU).unavailableTargets());
        assertEquals(1, source(Source.DROPPED_ITEM).unavailableTargets());
        assertEquals(0, source(Source.MACHINE_MENU).retainedTargets());
        assertEquals(0, source(Source.DROPPED_ITEM).retainedTargets());
    }

    @Test
    void registeredItemAndAddonSummariesAreBoundedAndExcludeUnknownIds() {
        Map<String, ItemStack> registry = new HashMap<>();
        for (int i = 0; i < 130; i++) {
            registry.put("KNOWN_" + i, item("KNOWN_" + i, NamedTextColor.GREEN));
        }
        monitor = new LiveItemIdentityMonitor(
                () -> scheduler, () -> players, registry::get, id -> "RegisteredAddon_" + id, () -> 0L);
        Target target = target(Source.DROPPED_ITEM, 1);
        AtomicReference<ItemStack> actual = new AtomicReference<>();
        when(target.item(0)).thenAnswer(ignored -> actual.get());
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM)));
        assertTrue(monitor.offer(target));
        for (int i = 0; i < 130; i++) {
            actual.set(registry.get("KNOWN_" + i));
            slice();
        }
        var snapshot = monitor.sourceSnapshot();
        assertEquals(128, snapshot.registeredItems().size());
        assertEquals(64, snapshot.registeredAddons().size());
        assertEquals(2, snapshot.itemsOutsideCapacity());
        assertEquals(66, snapshot.addonsOutsideCapacity());
        actual.set(item("UNREGISTERED_PRIVATE_VALUE", NamedTextColor.RED));
        slice();
        assertEquals(snapshot.registeredItems(), monitor.sourceSnapshot().registeredItems());
        assertEquals(snapshot.registeredAddons(), monitor.sourceSnapshot().registeredAddons());
        actual.set(registry.get("KNOWN_0"));
        slice();
        assertEquals(2L, monitor.sourceSnapshot().registeredItems().get("KNOWN_0"));
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.registeredItems().clear());
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.registeredAddons().clear());
    }

    @Test
    void watchdogNeverReleasesAnExecutingSliceToRunAnotherOwner() {
        AtomicLong clock = new AtomicLong();
        monitor = monitor(clock::get);
        Target target = target(Source.DROPPED_ITEM, 1);
        when(target.item(0)).thenAnswer(ignored -> {
            clock.set(60_000_000_000L);
            timer.get().run();
            assertTrue(queued.isEmpty());
            return template;
        });
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM)));
        assertTrue(monitor.offer(target));
        slice();
        assertEquals(0, source(Source.DROPPED_ITEM).schedulingFailures());
        assertEquals(1, source(Source.DROPPED_ITEM).unavailableTargets());
        assertEquals(0, sourceObservations(Source.DROPPED_ITEM));
    }

    @Test
    void stopAndRestartWaitForBlockedOldOwnerReadBeforeDispatchingNewSession() throws Exception {
        Target oldTarget = target(Source.DROPPED_ITEM, 1);
        Target newTarget = target(Source.DROPPED_ITEM, 1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        when(oldTarget.item(0)).thenAnswer(ignored -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return null;
        });
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM)));
        assertTrue(monitor.offer(oldTarget));
        timer.get().run();
        Work oldWork = queued.remove();
        Thread worker = Thread.ofPlatform().start(() -> {
            try {
                oldWork.run().run();
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            monitor.stop();
            assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM)));
            assertTrue(monitor.offer(newTarget));
            timer.get().run();
            timer.get().run();
            assertTrue(queued.isEmpty());
            verify(newTarget, never()).isCurrent();
            verify(newTarget, never()).item(anyInt());
        } finally {
            release.countDown();
            worker.join(5_000L);
        }
        assertFalse(worker.isAlive());
        assertEquals(null, failure.get());
        slice();
        assertEquals(1, sourceObservations(Source.DROPPED_ITEM));
        assertEquals(0, source(Source.DROPPED_ITEM).unavailableTargets());
    }

    @Test
    void physicalPositionKeyDeduplicatesFreshWrappersWithoutCallingTheirEquality() {
        World world = mock(World.class);
        Location location = new Location(world, 4, 64, 5);
        Target first = target(Source.ACCESSED_CONTAINER, 6);
        Target reopened = target(Source.ACCESSED_CONTAINER, 6);
        for (Target target : List.of(first, reopened)) {
            when(target.locationOwner()).thenReturn(location);
            when(target.identity()).thenReturn(new LiveItemIdentityMonitor.SourceLocationKey(world, 4, 64, 5));
        }
        assertTrue(monitor.start(4, Set.of(Source.ACCESSED_CONTAINER)));
        assertTrue(monitor.offer(first));
        slice();
        assertFalse(monitor.offer(reopened));
        assertEquals(1, source(Source.ACCESSED_CONTAINER).retainedTargets());
        slice();
        assertEquals(1, source(Source.ACCESSED_CONTAINER).completedPasses());
        assertEquals(6, sourceObservations(Source.ACCESSED_CONTAINER));
        verify(first, times(1)).item(4);
        verify(reopened, never()).isCurrent();

        World otherWorld = mock(World.class);
        Target elsewhere = target(Source.ACCESSED_CONTAINER, 6);
        when(elsewhere.locationOwner()).thenReturn(new Location(otherWorld, 4, 64, 5));
        when(elsewhere.identity()).thenReturn(new LiveItemIdentityMonitor.SourceLocationKey(otherWorld, 4, 64, 5));
        assertTrue(monitor.offer(elsewhere));
        assertEquals(2, source(Source.ACCESSED_CONTAINER).retainedTargets());

        monitor.invalidateChunk(world, 0, 0);
        assertEquals(1, source(Source.ACCESSED_CONTAINER).retainedTargets());
        assertTrue(monitor.offer(reopened));
        assertEquals(2, source(Source.ACCESSED_CONTAINER).retainedTargets());
    }

    @Test
    void physicalPositionKeyMustMatchItsAdmittedOwnerLocation() {
        World world = mock(World.class);
        Target target = target(Source.ACCESSED_CONTAINER, 1);
        when(target.locationOwner()).thenReturn(new Location(world, 4, 64, 5));
        when(target.identity()).thenReturn(new LiveItemIdentityMonitor.SourceLocationKey(world, 100, 64, 5));
        assertTrue(monitor.start(4, Set.of(Source.ACCESSED_CONTAINER)));
        assertFalse(monitor.offer(target));
        verify(target, never()).isCurrent();
        assertEquals(0, source(Source.ACCESSED_CONTAINER).retainedTargets());
    }

    @Test
    void throwingTimerAndOwnerCancellationCannotStrandRestartOrSourceReferences() {
        TaskHandle ownerHandle = throwingCancellation();
        doThrow(new IllegalStateException("timer cancel failed"))
                .when(timerHandle)
                .cancel();
        when(scheduler.runFor(any(Entity.class), any(Runnable.class), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    queued.add(
                            new Work(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)));
                    return ownerHandle;
                });
        Target old = target(Source.DROPPED_ITEM, 1);
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM)));
        assertTrue(monitor.offer(old));
        timer.get().run();
        Work stale = queued.remove();
        monitor.stop();
        assertFalse(monitor.snapshot().running());
        assertEquals(2, monitor.snapshot().schedulingFailures());
        assertEquals(0, source(Source.DROPPED_ITEM).retainedTargets());
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM)));
        assertTrue(monitor.offer(target(Source.DROPPED_ITEM, 1)));
        stale.run().run();
        stale.retired().run();
        slice();
        assertEquals(1, sourceObservations(Source.DROPPED_ITEM));
        assertEquals(0, monitor.snapshot().schedulingFailures());
        verify(old, never()).isCurrent();
    }

    @Test
    void throwingRegionCancellationCannotStrandChunkInvalidation() {
        TaskHandle ownerHandle = throwingCancellation();
        when(scheduler.runAt(any(Location.class), any(Runnable.class))).thenAnswer(invocation -> {
            queued.add(new Work(null, invocation.getArgument(1), () -> {}));
            return ownerHandle;
        });
        Target target = target(Source.MACHINE_MENU, 1);
        Location location = target.locationOwner();
        assertTrue(monitor.start(4, Set.of(Source.MACHINE_MENU)));
        assertTrue(monitor.offer(target));
        timer.get().run();
        Work stale = queued.remove();
        monitor.invalidateChunk(location.getWorld(), 0, 0);
        assertEquals(1, source(Source.MACHINE_MENU).schedulingFailures());
        assertEquals(0, source(Source.MACHINE_MENU).retainedTargets());
        assertTrue(monitor.offer(target));
        stale.run().run();
        slice();
        assertEquals(1, sourceObservations(Source.MACHINE_MENU));
    }

    @Test
    void throwingPendingCancellationCannotStrandWatchdogProgress() {
        AtomicLong clock = new AtomicLong();
        monitor = monitor(clock::get);
        TaskHandle ownerHandle = throwingCancellation();
        when(scheduler.runFor(any(Entity.class), any(Runnable.class), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    queued.add(
                            new Work(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)));
                    return ownerHandle;
                });
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM)));
        assertTrue(monitor.offer(target(Source.DROPPED_ITEM, 1)));
        timer.get().run();
        Work stale = queued.remove();
        clock.set(60_000_000_000L);
        timer.get().run();
        assertEquals(2, source(Source.DROPPED_ITEM).schedulingFailures());
        assertEquals(0, source(Source.DROPPED_ITEM).retainedTargets());
        assertTrue(monitor.offer(target(Source.DROPPED_ITEM, 1)));
        stale.run().run();
        slice();
        assertEquals(1, sourceObservations(Source.DROPPED_ITEM));
    }

    @Test
    void failedStartInvalidatesWorkQueuedBySynchronousTimerBeforeReturningFailure() {
        Player player = player();
        TaskHandle failedTimer = throwingCancellation();
        when(failedTimer.isCancelled()).thenReturn(true);
        when(scheduler.runAtFixedRate(any(Runnable.class), anyLong(), anyLong()))
                .thenAnswer(invocation -> {
                    timer.set(invocation.getArgument(0));
                    timer.get().run();
                    return failedTimer;
                })
                .thenAnswer(invocation -> {
                    timer.set(invocation.getArgument(0));
                    return timerHandle;
                });
        assertFalse(monitor.start(4));
        assertEquals(2, monitor.snapshot().schedulingFailures());
        assertEquals(0, source(Source.PLAYER_STORAGE).retainedTargets());
        Work stale = queued.remove();
        assertTrue(monitor.start(4));
        stale.run().run();
        stale.retired().run();
        verify(player, never()).getInventory();
        slice();
        assertEquals(4, observations());
        assertEquals(0, monitor.snapshot().schedulingFailures());
    }

    private TaskHandle throwingCancellation() {
        TaskHandle handle = mock(TaskHandle.class);
        doThrow(new IllegalStateException("owner cancellation failed"))
                .when(handle)
                .cancel();
        return handle;
    }

    @Test
    void stoppingDuringFinalPlayerSlotKeepsAllStoppedCountersStable() {
        Player player = player();
        AtomicReference<LiveItemIdentityMonitor.Snapshot> stopped = new AtomicReference<>();
        AtomicReference<LiveItemIdentityMonitor.SourceSnapshot> sources = new AtomicReference<>();
        when(player.getInventory().getItem(35)).thenAnswer(ignored -> {
            monitor.stop();
            stopped.set(monitor.snapshot());
            sources.set(monitor.sourceSnapshot());
            return null;
        });
        assertTrue(monitor.start(8));
        for (int i = 0; i < 5; i++) {
            slice();
        }
        assertEquals(stopped.get(), monitor.snapshot());
        assertEquals(sources.get(), monitor.sourceSnapshot());
        assertEquals(0, monitor.snapshot().completedPlayerPasses());
    }

    @Test
    void stoppedExtraComparisonCannotAddUnavailableOrCompletedCounters() {
        Target target = target(Source.DROPPED_ITEM, 1);
        AtomicReference<LiveItemIdentityMonitor.SourceSnapshot> stopped = new AtomicReference<>();
        when(target.item(0)).thenAnswer(ignored -> {
            monitor.stop();
            stopped.set(monitor.sourceSnapshot());
            return null;
        });
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM)));
        assertTrue(monitor.offer(target));
        slice();
        assertEquals(stopped.get(), monitor.sourceSnapshot());
        assertEquals(0, source(Source.DROPPED_ITEM).unavailableTargets());
        assertEquals(0, source(Source.DROPPED_ITEM).completedPasses());
    }

    @Test
    void stoppingDuringRegisteredSummaryCannotCompleteAnExtraPassAfterStop() {
        AtomicReference<LiveItemIdentityMonitor.SourceSnapshot> stopped = new AtomicReference<>();
        monitor = new LiveItemIdentityMonitor(
                () -> scheduler,
                () -> players,
                ignored -> template,
                ignored -> {
                    monitor.stop();
                    stopped.set(monitor.sourceSnapshot());
                    return "RegisteredAddon";
                },
                () -> 0L);
        Target target = target(Source.DROPPED_ITEM, 1);
        when(target.item(0)).thenReturn(template);
        assertTrue(monitor.start(4, Set.of(Source.DROPPED_ITEM)));
        assertTrue(monitor.offer(target));
        slice();
        assertEquals(stopped.get(), monitor.sourceSnapshot());
        assertEquals(0, source(Source.DROPPED_ITEM).completedPasses());
    }

    private Target target(Source source, int size) {
        Target target = mock(Target.class);
        when(target.source()).thenReturn(source);
        when(target.identity()).thenReturn(new Object());
        when(target.size()).thenReturn(size);
        when(target.isCurrent()).thenReturn(true);
        if (source == Source.DROPPED_ITEM) {
            when(target.entityOwner()).thenReturn(mock(Entity.class));
        } else {
            when(target.locationOwner()).thenReturn(new Location(mock(World.class), 0, 64, 0));
        }
        return target;
    }

    private LiveItemIdentityMonitor.SourceStats source(Source source) {
        return monitor.sourceSnapshot().sources().get(source);
    }

    private long sourceObservations(Source source) {
        return source(source).observations().values().stream()
                .mapToLong(Long::longValue)
                .sum();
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
