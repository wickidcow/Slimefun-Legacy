package io.github.thebusybiscuit.slimefun4.implementation.items.curios;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.events.PlayerRightClickEvent;
import io.github.thebusybiscuit.slimefun4.core.handlers.ItemUseHandler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.ChunkMock;
import org.mockbukkit.mockbukkit.world.WorldMock;
import org.mockito.MockedStatic;

/** Bukkit grants at most one ticket per plugin and chunk, regardless of which item requested it. */
class CuriosChunkTicketTest {
    @TempDir
    Path folder;

    private MockedStatic<Slimefun> slimefun;
    private MockedStatic<StorageCacheUtils> storage;
    private Slimefun plugin;
    private ServerMock server;
    private SlimefunScheduler scheduler;
    private BeaconPlusManager manager;
    private PlayerMock player;
    private TicketWorld world;
    private ItemUseHandler stabilizer;
    private Location center;
    private final ArrayDeque<Runnable> expiries = new ArrayDeque<>();
    private final ArrayDeque<Runnable> releases = new ArrayDeque<>();
    private final TaskHandle expiry = mock(TaskHandle.class);
    private final TaskHandle manual = mock(TaskHandle.class);
    private boolean rejectManual;
    private Location releaseAt;

    @BeforeEach
    void setup() {
        server = MockBukkit.mock();
        world = new TicketWorld();
        server.addWorld(world);
        center = new Location(world, 8, 65, 8);
        player = server.addPlayer();
        player.teleport(center);
        player.getInventory().addItem(new ItemStack(Material.REDSTONE_BLOCK, 2));
        plugin = mock(Slimefun.class);
        when(plugin.getDataFolder()).thenReturn(folder.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("CuriosTicketTest"));
        scheduler = mock(SlimefunScheduler.class);
        when(scheduler.runAtLater(any(Location.class), any(), eq(ChunkStabilizer.DURATION_TICKS)))
                .thenAnswer(call -> {
                    expiries.add(call.getArgument(1));
                    return expiry;
                });
        when(scheduler.runAt(any(Location.class), any())).thenAnswer(call -> {
            if (rejectManual) throw new IllegalStateException("Scheduling stopped");
            releaseAt = call.getArgument(0);
            if (!manual.isCancelled()) releases.add(call.getArgument(1));
            return manual;
        });
        slimefun = mockStatic(Slimefun.class);
        slimefun.when(Slimefun::instance).thenReturn(plugin);
        slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
        storage = mockStatic(StorageCacheUtils.class);
        stabilizer = mock(ChunkStabilizer.class, CALLS_REAL_METHODS).getItemHandler();
        BeaconPlusManager.start(plugin);
        manager = BeaconPlusManager.getInstance();
    }

    @AfterEach
    void cleanup() {
        try {
            world.failRemoval = false;
            releases.forEach(Runnable::run);
            expiries.forEach(Runnable::run);
            BeaconPlusManager.shutdownCurrent();
        } finally {
            if (storage != null) storage.close();
            if (slimefun != null) slimefun.close();
            MockBukkit.unmock();
        }
    }

    @Test
    void zeroTierPulseSuspendsOnlyCoverageAndPreservesTheLegacyChoiceAtRestart() {
        assertTrue(mode(center, BeaconPlusChunkMode.SINGLE));
        var block = center.getBlock();
        for (int i = 0; i < 10; i++) {
            assertTrue(BeaconPlusRuntime.reconcilePulseActivator(block, 0));
            manager.applyGlobalChunkLoadingState();
        }
        assertTrue(world.tickets.isEmpty());
        assertEquals(1, world.adds);
        assertEquals(1, world.removes);
        assertEquals(BeaconPlusChunkMode.SINGLE, manager.getChunkMode(center));
        BeaconPlusManager.shutdownCurrent();
        BeaconPlusManager.start(plugin);
        manager = BeaconPlusManager.getInstance();
        assertEquals(player.getUniqueId(), manager.getOwner(center));
        assertEquals(BeaconPlusChunkMode.SINGLE, manager.getChunkMode(center));
    }

    @Test
    void poweredPulseResumesOnceAndAnExplicitOffDuringSuspensionRemainsPermanent() {
        assertTrue(mode(center, BeaconPlusChunkMode.SINGLE));
        var block = center.getBlock();
        assertTrue(BeaconPlusRuntime.reconcilePulseActivator(block, 0));
        assertTrue(BeaconPlusRuntime.reconcilePulseActivator(block, 1));
        assertTrue(BeaconPlusRuntime.reconcilePulseActivator(block, 1));
        assertEquals(2, world.adds);
        assertEquals(1, world.tickets.size());
        assertTrue(BeaconPlusRuntime.reconcilePulseActivator(block, 0));
        assertTrue(BeaconPlusRuntime.reconcileActivator(block, 0));
        manager.applyGlobalChunkLoadingState();
        BeaconPlusManager.shutdownCurrent();
        BeaconPlusManager.start(plugin);
        manager = BeaconPlusManager.getInstance();
        assertEquals(BeaconPlusChunkMode.OFF, manager.getChunkMode(center));
        assertTrue(world.tickets.isEmpty());
        assertEquals(2, world.removes);
    }

    @Test
    void suspendingABeaconDoesNotReleaseAnotherOwnersTicket() {
        use(false);
        assertTrue(mode(center, BeaconPlusChunkMode.SINGLE));
        assertTrue(BeaconPlusRuntime.reconcilePulseActivator(center.getBlock(), 0));
        assertEquals(0, manager.getLoadedChunkCount());
        assertEquals(1, world.tickets.size());
        expiries.remove().run();
        assertTrue(world.tickets.isEmpty());
        assertEquals(1, world.removes);
    }

    @Test
    void queuedStabilizerReleaseCannotRevokeNewBeaconOrDoubleReleaseOnExpiry() {
        use(false);
        use(true);
        assertTrue(mode(center, BeaconPlusChunkMode.SINGLE));
        releases.remove().run();
        expiries.remove().run();
        assertEquals(0, world.removes);
        assertEquals(1, world.adds);
        assertEquals(1, world.tickets.size());
        manager.unregister(center);
        assertEquals(1, world.removes);
        assertTrue(world.tickets.isEmpty());
    }

    @Test
    void beaconShutdownDoesNotRevokeAnExpeditionOrChangeItsExpiry() {
        use(false);
        assertTrue(mode(center, BeaconPlusChunkMode.SINGLE));
        BeaconPlusManager.shutdownCurrent();
        assertEquals(0, world.removes);
        expiries.remove().run();
        assertEquals(1, world.removes);
        assertTrue(world.tickets.isEmpty());
    }

    @Test
    void existingBeaconRefusesAnUnnecessaryPaidStabilizerAndReturnsFuel() {
        assertTrue(mode(center, BeaconPlusChunkMode.SINGLE));
        use(false);
        assertTrue(expiries.isEmpty());
        assertTrue(player.getInventory().contains(Material.REDSTONE_BLOCK, 2));
        assertEquals(1, manager.getLoadedChunkCount());
        assertEquals(0, world.removes);
    }

    @Test
    void preexistingUntrackedTicketIsNeverAdoptedOrRemoved() {
        world.tickets.add(new Key(plugin, 0, 0));
        assertFalse(mode(center, BeaconPlusChunkMode.SINGLE));
        assertEquals(0, manager.getActiveBeaconCount());
        assertEquals(0, manager.getLoadedChunkCount());
        manager.unregister(center);
        BeaconPlusManager.shutdownCurrent();
        assertEquals(0, world.removes);
    }

    @Test
    void partialExpansionFailureRollsBackOnlyNewClaims() {
        assertTrue(mode(center, BeaconPlusChunkMode.SINGLE));
        world.refuseAt = 5;
        assertFalse(mode(center, BeaconPlusChunkMode.AREA_3X3));
        assertEquals(BeaconPlusChunkMode.SINGLE, manager.getChunkMode(center));
        assertEquals(Set.of(new Key(plugin, 0, 0)), world.tickets);
        assertEquals(1, manager.getLoadedChunkCount());
        assertEquals(3, world.removes);
        assertTrue(mode(center, BeaconPlusChunkMode.AREA_3X3));
        assertEquals(9, world.tickets.size());
        assertTrue(mode(center, BeaconPlusChunkMode.SINGLE));
        assertEquals(Set.of(new Key(plugin, 0, 0)), world.tickets);
    }

    @Test
    void skippedSavedBeaconCannotReleaseAnotherBeaconsAdmission() {
        Location other = center.clone().add(64, 0, 0);
        when(scheduler.isFolia()).thenReturn(true);
        assertTrue(mode(center, BeaconPlusChunkMode.AREA_5X5));
        assertTrue(mode(other, BeaconPlusChunkMode.AREA_5X5));
        assertEquals(0, world.adds);
        when(scheduler.isFolia()).thenReturn(false);
        world.refuseAt = 1;
        manager.applyGlobalChunkLoadingState();
        assertEquals(25, manager.getLoadedChunkCount());
        Location skipped = world.tickets.contains(new Key(plugin, 0, 0)) ? other : center;
        manager.unregister(skipped);
        assertEquals(25, world.tickets.size());
        assertEquals(0, world.removes);
    }

    @Test
    void sharedBeaconCoverageReleasesOnlyAfterTheLastActualOwner() {
        Location other = center.clone().add(64, 0, 0);
        assertTrue(mode(center, BeaconPlusChunkMode.AREA_5X5));
        assertTrue(mode(other, BeaconPlusChunkMode.AREA_5X5));
        assertEquals(45, world.adds);
        manager.unregister(center);
        assertEquals(25, world.tickets.size());
        manager.unregister(other);
        assertEquals(45, world.removes);
        assertTrue(world.tickets.isEmpty());
    }

    @Test
    void thrownBeaconRemovalKeepsReceiptForCleanupAndNeverAdmitsAFalseAdd() {
        assertTrue(mode(center, BeaconPlusChunkMode.SINGLE));
        world.failRemoval = true;
        manager.unregister(center);
        assertFalse(mode(center, BeaconPlusChunkMode.SINGLE));
        assertEquals(1, world.adds);
        world.failRemoval = false;
        BeaconPlusManager.shutdownCurrent();
        assertTrue(world.tickets.isEmpty());
    }

    @Test
    void alreadyMissingTicketDoesNotAuthorizeLaterCleanupOfAnUnrelatedTicket() {
        assertTrue(mode(center, BeaconPlusChunkMode.SINGLE));
        world.tickets.clear();
        manager.unregister(center);
        world.tickets.add(new Key(plugin, 0, 0));
        BeaconPlusManager.shutdownCurrent();
        assertEquals(1, world.removes);
        assertEquals(1, world.tickets.size());
    }

    @Test
    void cancellationAndFailedAdmissionReturnFuelWithoutLeakingAReservation() {
        world.failAddition = true;
        use(false);
        assertEquals(0, world.removes);
        assertTrue(player.getInventory().contains(Material.REDSTONE_BLOCK, 2));
        world.failAddition = false;
        when(expiry.isCancelled()).thenReturn(true);
        use(false);
        assertTrue(world.tickets.isEmpty());
        assertTrue(player.getInventory().contains(Material.REDSTONE_BLOCK, 2));
        when(expiry.isCancelled()).thenReturn(false);
        use(false);
        expiries.remove().run(); // stale callback after cancellation
        assertEquals(1, world.tickets.size());
        expiries.remove().run();
        assertTrue(world.tickets.isEmpty());
    }

    @Test
    void foliaSkipsBeaconTicketsAndQueuesManualReleaseOnTheStabilizedChunk() {
        when(scheduler.isFolia()).thenReturn(true);
        assertTrue(mode(center, BeaconPlusChunkMode.AREA_5X5));
        use(false);
        assertEquals(1, world.adds);
        player.teleport(center.clone().add(64, 0, 0));
        use(true);
        assertEquals(0, releaseAt.getBlockX() >> 4);
        assertEquals(0, releaseAt.getBlockZ() >> 4);
        assertEquals(0, world.removes);
        releases.remove().run();
        assertEquals(1, world.removes);
        assertTrue(world.tickets.isEmpty());
    }

    @Test
    void refusedOrThrowingScheduleLeavesTheReservationForAnOwnedRetry() {
        use(false);
        rejectManual = true;
        use(true);
        rejectManual = false;
        when(manual.isCancelled()).thenReturn(true);
        use(true);
        assertTrue(releases.isEmpty());
        assertEquals(0, world.removes);
        when(manual.isCancelled()).thenReturn(false);
        use(true);
        releases.remove().run();
        assertEquals(1, world.removes);
        assertTrue(world.tickets.isEmpty());
    }

    @Test
    void failedStabilizerReleaseCannotBeSharedAsAConfirmedTicket() {
        use(false);
        world.failRemoval = true;
        use(true);
        releases.remove().run();
        assertFalse(mode(center, BeaconPlusChunkMode.SINGLE));
        assertEquals(0, manager.getLoadedChunkCount());
        world.failRemoval = false;
        use(true);
        releases.remove().run();
        assertTrue(world.tickets.isEmpty());
    }

    @Test
    void foliaDisableRetiresReservationsWithoutNativeRemovalAndAnOldCallbackCannotTouchANewPlugin() {
        when(scheduler.isFolia()).thenReturn(true);
        use(false);
        use(true);
        var lifecycle = new ChunkStabilizer.Lifecycle();
        lifecycle.onDisable(new PluginDisableEvent(mock(Plugin.class)));
        assertNotNull(ChunkStabilizer.findTicket(plugin, world, 0, 0));
        lifecycle.onDisable(new PluginDisableEvent(plugin));
        assertEquals(0, world.removes);
        assertNull(ChunkStabilizer.findTicket(plugin, world, 0, 0));
        world.tickets.clear(); // server-owned cleanup on disable
        Slimefun replacement = mock(Slimefun.class);
        slimefun.when(Slimefun::instance).thenReturn(replacement);
        use(false);
        releases.remove().run();
        expiries.remove().run();
        assertEquals(Set.of(new Key(replacement, 0, 0)), world.tickets);
        expiries.remove().run();
        assertTrue(world.tickets.isEmpty());
    }

    @Test
    void sameUuidWorldReloadRestoresOnlySavedBeaconAndRetiresOldStabilizerAndCallbacks() {
        use(false);
        use(true);
        assertTrue(mode(center, BeaconPlusChunkMode.SINGLE));
        var original = world;
        new ChunkStabilizer.Lifecycle().onUnload(new WorldUnloadEvent(original));
        manager.forgetWorld(original);
        assertEquals(0, original.removes);
        assertEquals(0, manager.getLoadedChunkCount());
        assertNull(ChunkStabilizer.findTicket(plugin, original, 0, 0));
        assertTrue(server.removeWorld(original));
        world = new TicketWorld() {
            @Override
            public UUID getUID() {
                return original.getUID();
            }
        };
        server.addWorld(world);
        manager.restoreWorld(world);
        manager.restoreWorld(world);
        manager.forgetWorld(original);
        releases.remove().run();
        expiries.remove().run();
        assertEquals(1, world.adds);
        assertEquals(0, world.removes);
        assertEquals(1, manager.getLoadedChunkCount());
        var restored = new Location(world, 8, 65, 8);
        assertEquals(BeaconPlusChunkMode.SINGLE, manager.getChunkMode(restored));
        manager.unregister(restored);
        assertTrue(world.tickets.isEmpty());
    }

    private void use(boolean sneaking) {
        player.setSneaking(sneaking);
        PlayerRightClickEvent event = mock(PlayerRightClickEvent.class);
        when(event.getPlayer()).thenReturn(player);
        stabilizer.onRightClick(event);
    }

    private boolean mode(Location at, BeaconPlusChunkMode mode) {
        return manager.updateModes(at, player.getUniqueId(), mode, BeaconPlusSupportMode.OFF);
    }

    private record Key(Plugin owner, int x, int z) {}

    private static class TicketWorld extends WorldMock {
        final Set<Key> tickets = new HashSet<>();
        int adds;
        int removes;
        int refuseAt;
        boolean failAddition;
        boolean failRemoval;

        // MockBukkit leaves the Chunk methods unimplemented. Model their
        // delegation to the same World API to exercise both original call paths.
        @Override
        public ChunkMock getChunkAt(int x, int z) {
            return new ChunkMock(this, x, z) {
                @Override
                public boolean addPluginChunkTicket(Plugin owner) {
                    return TicketWorld.this.addPluginChunkTicket(x, z, owner);
                }

                @Override
                public boolean removePluginChunkTicket(Plugin owner) {
                    return TicketWorld.this.removePluginChunkTicket(x, z, owner);
                }
            };
        }

        @Override
        public boolean isChunkLoaded(int x, int z) {
            return tickets.stream().anyMatch(key -> key.x() == x && key.z() == z) || super.isChunkLoaded(x, z);
        }

        @Override
        public boolean addPluginChunkTicket(int x, int z, Plugin owner) {
            adds++;
            if (failAddition) throw new IllegalStateException("Synthetic admission failure");
            return adds != refuseAt && tickets.add(new Key(owner, x, z));
        }

        @Override
        public boolean removePluginChunkTicket(int x, int z, Plugin owner) {
            removes++;
            if (failRemoval) throw new IllegalStateException("Synthetic release failure");
            return tickets.remove(new Key(owner, x, z));
        }
    }
}
