package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunChunkData;
import com.xzavier0722.mc.plugin.slimefun4.storage.event.SlimefunChunkDataLoadEvent;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;

/** Exercises the real delayed listener callback, including close/teleport and shutdown races. */
class TestDoctorInventoryOpenRepair {

    private InventoryReadTestPlugin fixture;
    private ItemDoctorService service;
    private SlimefunScheduler scheduler;
    private Player player;
    private Inventory opened;
    private PlayerInventory playerInventory;
    private InventoryView view;
    private InventoryOpenEvent event;
    private final List<Runnable> callbacks = new ArrayList<>();

    @BeforeEach
    void setup() throws Exception {
        var server = MockBukkit.mock();
        server.addSimpleWorld("doctor-automatic");
        fixture = new InventoryReadTestPlugin(server);
        Slimefun.getCfg().setValue("stability.item-doctor.enabled", true);
        Slimefun.getCfg().setValue("stability.item-doctor.repair-opened-inventories", true);
        service = new ItemDoctorService(Slimefun.instance());
        scheduler = mock(SlimefunScheduler.class);
        Field field = Slimefun.class.getDeclaredField("schedulerService");
        field.setAccessible(true);
        field.set(Slimefun.instance(), scheduler);
        player = mock(Player.class);
        opened = mock(Inventory.class);
        playerInventory = mock(PlayerInventory.class);
        view = mock(InventoryView.class);
        event = mock(InventoryOpenEvent.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.getInventory()).thenReturn(opened);
        when(player.getOpenInventory()).thenReturn(view);
        when(view.getTopInventory()).thenReturn(opened);
        when(player.getInventory()).thenReturn(playerInventory);
        when(playerInventory.getSize()).thenReturn(1);
        when(opened.getSize()).thenReturn(1);
        when(player.isValid()).thenReturn(true);
        when(player.isOnline()).thenReturn(true);
        when(scheduler.isOwnedByCurrentRegion(any(Entity.class))).thenReturn(true);
        when(scheduler.isOwnedByCurrentRegion(any(Location.class))).thenReturn(true);
        when(scheduler.runFor(any(Entity.class), any(Runnable.class))).thenAnswer(invocation -> {
            callbacks.add(invocation.getArgument(1));
            return mock(TaskHandle.class);
        });
    }

    @AfterEach
    void teardown() {
        try {
            if (fixture != null) {
                try {
                    Slimefun.getProfiler().kill();
                } finally {
                    fixture.close();
                }
            }
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test
    void paperStillRepairsAnUnchangedGenericViewAndPlayerInventory() {
        queue();
        verify(opened, never()).getItem(anyInt());
        callbacks.getFirst().run();
        verify(opened).getItem(0);
        verify(playerInventory).getItem(0);
        verify(player).getItemOnCursor();
    }

    @Test
    void closingOrReplacingViewBeforeCallbackDoesNotInspectOldContents() {
        queue();
        when(view.getTopInventory()).thenReturn(mock(Inventory.class));
        callbacks.getFirst().run();
        verify(opened, never()).getLocation();
        verify(opened, never()).getItem(anyInt());
        verify(playerInventory).getItem(0);
        verify(player).getItemOnCursor();
    }

    @Test
    void playerRegionAfterTeleportDoesNotOwnTheOriginalChest() {
        World world = mock(World.class);
        Location chest = new Location(world, 5, 64, 5);
        when(opened.getLocation()).thenReturn(chest);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(scheduler.isFolia()).thenReturn(true);
        queue();
        clearInvocations(world);
        // The entity callback follows the player; the old view is deliberately
        // retained to exercise independent physical ownership revalidation.
        when(scheduler.isOwnedByCurrentRegion(chest)).thenReturn(false);
        callbacks.getFirst().run();
        verify(opened, never()).getHolder(anyBoolean());
        verify(opened, never()).getItem(anyInt());
        verifyNoInteractions(world);
        verify(playerInventory).getItem(0);
        verify(player).getItemOnCursor();
    }

    @ParameterizedTest
    @ValueSource(strings = {"enabled", "repair-opened-inventories"})
    void disablingRepairBeforeCallbackPreventsAllInventoryAccess(String setting) {
        queue();
        Slimefun.getCfg().setValue("stability.item-doctor." + setting, false);
        callbacks.getFirst().run();
        verifyNoInteractions(opened, playerInventory, view);
        verify(player, never()).isValid();
        verify(player, never()).getItemOnCursor();
    }

    @Test
    void shutdownBeforeCallbackPreventsAllInventoryAccess() {
        queue();
        service.shutdown();
        callbacks.getFirst().run();
        verifyNoInteractions(opened, playerInventory, view);
        verify(player, never()).isValid();
        verify(player, never()).getItemOnCursor();
    }

    @Test
    void retiredPlayerPreventsAllInventoryAccess() {
        queue();
        when(player.isValid()).thenReturn(false);
        callbacks.getFirst().run();
        verifyNoInteractions(opened, playerInventory, view);
        verify(player, never()).isOnline();
        verify(player, never()).getItemOnCursor();
    }

    @Test
    void missingPlayerOwnershipPreventsEvenLivePlayerStateReads() {
        queue();
        when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(false);
        callbacks.getFirst().run();
        verifyNoInteractions(opened, playerInventory, view);
        verify(player, never()).isValid();
        verify(player, never()).isOnline();
        verify(player, never()).getItemOnCursor();
    }

    @Test
    void manualOnlyModeSkipsAllPresentationEventsBeforeReadingTheirTargets() {
        for (String key : List.of(
                "repair-player-on-join",
                "repair-opened-inventories",
                "repair-chunks-on-load",
                "repair-picked-up-items")) {
            Slimefun.getCfg().setValue("stability.item-doctor." + key, false);
        }
        assertTrue(service.isEnabled());
        assertFalse(service.isAutomaticRepairEnabled());
        var join = mock(PlayerJoinEvent.class);
        var chunkLoad = mock(ChunkLoadEvent.class);
        var menus = mock(SlimefunChunkDataLoadEvent.class);
        var pickup = mock(EntityPickupItemEvent.class);
        clearInvocations(event, scheduler, player);
        service.onJoin(join);
        service.onInventoryOpen(event);
        service.onChunkLoad(chunkLoad);
        service.onSlimefunChunkDataLoad(menus);
        service.onPickup(pickup);
        verifyNoInteractions(join, event, chunkLoad, menus, pickup, scheduler, player);
        assertTrue(callbacks.isEmpty());
        Slimefun.getCfg().setValue("stability.item-doctor.repair-picked-up-items", true);
        assertTrue(service.isAutomaticRepairEnabled());
        Slimefun.getCfg().setValue("stability.item-doctor.enabled", false);
        assertFalse(service.isAutomaticRepairEnabled());
    }

    @ParameterizedTest
    @ValueSource(strings = {"enabled", "repair-player-on-join"})
    void disablingJoinRepairRetiresPreviouslyQueuedWork(String setting) {
        Slimefun.getCfg().setValue("stability.item-doctor.repair-player-on-join", true);
        var join = mock(PlayerJoinEvent.class);
        when(join.getPlayer()).thenReturn(player);
        when(scheduler.runForLater(any(Entity.class), any(Runnable.class), anyLong()))
                .thenAnswer(call -> {
                    callbacks.add(call.getArgument(1));
                    return mock(TaskHandle.class);
                });
        service.onJoin(join);
        assertEquals(1, callbacks.size());
        Slimefun.getCfg().setValue("stability.item-doctor." + setting, false);
        clearInvocations(player);
        callbacks.getFirst().run();
        verifyNoInteractions(player, playerInventory);
    }

    @ParameterizedTest
    @ValueSource(strings = {"enabled", "repair-chunks-on-load"})
    void disabledChunkRepairSkipsPhysicalAndDatabaseInventoriesWithoutRetry(String setting) {
        Slimefun.getCfg().setValue("stability.item-doctor.repair-chunks-on-load", true);
        var chunk = mock(Chunk.class);
        // Location only holds a weak reference. Keep the world alive until the chunk owns it.
        var world = mock(World.class);
        var location = new Location(world, 0, 0, 0);
        var data = mock(SlimefunChunkData.class);
        var chunkLoad = mock(ChunkLoadEvent.class);
        when(chunkLoad.getChunk()).thenReturn(chunk);
        when(data.getSchedulerAnchor()).thenReturn(location);
        when(chunk.getWorld()).thenReturn(world);
        when(chunk.isLoaded()).thenReturn(true);
        when(scheduler.runAt(any(Location.class), any(Runnable.class))).thenAnswer(call -> {
            callbacks.add(call.getArgument(1));
            return mock(TaskHandle.class);
        });
        when(scheduler.runAtLater(any(Location.class), any(Runnable.class), anyLong()))
                .thenAnswer(call -> {
                    callbacks.add(call.getArgument(1));
                    return mock(TaskHandle.class);
                });
        service.onChunkLoad(chunkLoad);
        service.onSlimefunChunkDataLoad(new SlimefunChunkDataLoadEvent(data));
        assertEquals(2, callbacks.size());
        verify(chunk, never()).getBlock(anyInt(), anyInt(), anyInt());
        verify(data, never()).getChunk();
        Slimefun.getCfg().setValue("stability.item-doctor." + setting, false);
        clearInvocations(chunk, data, scheduler);
        callbacks.forEach(Runnable::run);
        verifyNoInteractions(chunk, data, scheduler);
    }

    @Test
    void onlyNumericSweepsReserveRoomForOutstandingWorkAndLimitNewTargets() {
        assertEquals(12, ItemDoctorService.inventoryDispatchBudget(12, false, 7));
        assertEquals(1, ItemDoctorService.inventoryDispatchBudget(0, false, 0));
        assertEquals(4, ItemDoctorService.inventoryDispatchBudget(Integer.MAX_VALUE, true, 0));
        assertEquals(1, ItemDoctorService.inventoryDispatchBudget(12, true, 3));
        assertEquals(0, ItemDoctorService.inventoryDispatchBudget(12, true, 4));
        assertEquals(0, ItemDoctorService.inventoryDispatchBudget(2, true, 9));
        assertEquals(2, ItemDoctorService.inventoryDispatchBudget(2, true, 0));
        assertEquals(1, ItemDoctorService.inventoryDispatchBudget(0, true, 0));
    }

    @Test
    void numericPacerBacksOffAtTheBoundaryAndRecoversGradually() {
        var pacer = new ItemDoctorService.NumericSweepPacer();
        long now = 0;
        assertEquals(4, pacer.nextBudget(12, 0, now));
        assertEquals(4, pacer.nextBudget(12, 0, now += 74_999_999L));
        assertEquals(1, pacer.nextBudget(12, 0, now += 75_000_000L));
        for (int tick = 1; tick <= 60; tick++) {
            now += 50_000_000L;
            assertEquals(1 + tick / 20, pacer.nextBudget(12, 0, now));
        }
        assertEquals(2, pacer.nextBudget(2, 0, now += 50_000_000L));
        assertEquals(0, pacer.nextBudget(12, 1, now += 100_000_000L));
        assertEquals(1, pacer.nextBudget(12, 0, now + 50_000_000L));
    }

    @Test
    void slowTicksNeverBuildACatchUpBurstOrStarveAnIdleSweep() {
        var pacer = new ItemDoctorService.NumericSweepPacer();
        long now = Long.MAX_VALUE - 10;
        assertEquals(4, pacer.nextBudget(12, 0, now));
        for (int tick = 0; tick < 10_000; tick++) {
            now += 125_000_000L;
            int pending = tick % 5;
            assertEquals(pending == 0 ? 1 : 0, pacer.nextBudget(12, pending, now));
        }
    }

    private void queue() {
        service.onInventoryOpen(event);
        assertEquals(1, callbacks.size());
        clearInvocations(opened, playerInventory, player, view);
    }
}
