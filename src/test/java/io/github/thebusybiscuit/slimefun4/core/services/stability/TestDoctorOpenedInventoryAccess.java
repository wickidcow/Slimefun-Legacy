package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import java.util.List;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.loot.LootTable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TestDoctorOpenedInventoryAccess {

    private SlimefunScheduler scheduler;
    private BlockDataController controller;
    private Player player;
    private Inventory opened;
    private InventoryView view;
    private World world;
    private Location location;
    private Block block;

    @BeforeEach
    void setup() {
        scheduler = mock(SlimefunScheduler.class);
        controller = mock(BlockDataController.class);
        player = mock(Player.class);
        opened = mock(Inventory.class);
        view = mock(InventoryView.class);
        world = mock(World.class);
        block = mock(Block.class);
        location = new Location(world, 5, 64, 5);
        when(player.getOpenInventory()).thenReturn(view);
        when(view.getTopInventory()).thenReturn(opened);
        when(scheduler.isFolia()).thenReturn(true);
        when(scheduler.isOwnedByCurrentRegion(any(Entity.class))).thenReturn(true);
        when(scheduler.isOwnedByCurrentRegion(any(Location.class))).thenReturn(true);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(world.getBlockAt(any(Location.class))).thenReturn(block);
    }

    @Test
    void closedViewDoesNotReadCapturedInventoryMetadata() {
        var target = capture();
        clearInvocations(opened, controller, world);
        when(view.getTopInventory()).thenReturn(mock(Inventory.class));
        assertFalse(target.canRepair(player, scheduler, () -> controller));
        verifyNoInteractions(opened, controller, world);
    }

    @Test
    void foreignPhysicalOwnerIsRejectedBeforeHolderAndChunkLookups() {
        when(opened.getLocation()).thenReturn(location);
        when(scheduler.isOwnedByCurrentRegion(location)).thenReturn(false);
        assertFalse(allowed());
        verify(opened, never()).getHolder(anyBoolean());
        verify(world, never()).isChunkLoaded(anyInt(), anyInt());
        verifyNoInteractions(block, controller);
    }

    @Test
    void unloadedPhysicalInventoryDoesNotLookUpItsHolderOrLoadTheChunk() {
        when(opened.getLocation()).thenReturn(location);
        when(world.isChunkLoaded(0, 0)).thenReturn(false);
        assertFalse(allowed());
        verify(opened, never()).getHolder(anyBoolean());
        verify(world, never()).getChunkAt(anyInt(), anyInt());
        verifyNoInteractions(block, controller);
    }

    @Test
    void singleChestMustStillHaveTheSamePhysicalBacking() {
        Chest chest = chest();
        assertTrue(allowed());
        verify(chest, never()).getInventory();
        verify(block).getState(false);

        when(chest.getBlockInventory()).thenReturn(mock(Inventory.class));
        assertFalse(allowed(), "A replacement chest must not authorize the old inventory");
        when(chest.getBlockInventory()).thenReturn(opened);
        when(chest.getLootTable()).thenReturn(mock(LootTable.class));
        assertFalse(allowed(), "New loot metadata must prevent contents access");
        verify(opened, never()).getItem(anyInt());
    }

    @Test
    void removedPhysicalContainerDoesNotAuthorizeItsOldInventory() {
        chest();
        var target = capture();
        // Native getHolder(false) now resolves AIR and returns null. The captured
        // source kind must not turn into an unrestricted generic menu.
        when(opened.getHolder(false)).thenReturn(null);
        when(block.getState(false)).thenReturn(null);
        assertFalse(target.canRepair(player, scheduler, () -> controller));
        when(scheduler.isFolia()).thenReturn(false);
        assertFalse(target.canRepair(player, scheduler, () -> controller));
        verify(opened, never()).getItem(anyInt());
    }

    @Test
    void chestRemovedBeforeCaptureCannotBecomeAGenericPaperMenu() {
        when(scheduler.isFolia()).thenReturn(false);
        when(opened.getLocation()).thenReturn(location);
        when(opened.getType()).thenReturn(InventoryType.CHEST);
        assertFalse(allowed());
        verify(opened, never()).getItem(anyInt());
    }

    @Test
    void combinedChestIsDeferredOnFoliaAndRetainedOnPaper() {
        DoubleChestInventory combinedInventory = mock(DoubleChestInventory.class);
        opened = combinedInventory;
        when(view.getTopInventory()).thenReturn(opened);
        when(opened.getLocation()).thenReturn(location);
        DoubleChest combined = mock(DoubleChest.class);
        when(opened.getHolder(false)).thenReturn(combined);
        assertFalse(allowed());
        verifyNoInteractions(combined);

        when(scheduler.isFolia()).thenReturn(false);
        Chest left = mock(Chest.class);
        Inventory leftInventory = mock(Inventory.class);
        Chest right = mock(Chest.class);
        Inventory rightInventory = mock(Inventory.class);
        Location rightLocation = new Location(world, 6, 64, 5);
        Block rightBlock = mock(Block.class);
        when(world.getBlockAt(rightLocation)).thenReturn(rightBlock);
        when(combinedInventory.getLeftSide()).thenReturn(leftInventory);
        when(combinedInventory.getRightSide()).thenReturn(rightInventory);
        when(leftInventory.getLocation()).thenReturn(location);
        when(rightInventory.getLocation()).thenReturn(rightLocation);
        when(leftInventory.getHolder(false)).thenReturn(left);
        when(rightInventory.getHolder(false)).thenReturn(right);
        when(left.isPlaced()).thenReturn(true);
        when(right.isPlaced()).thenReturn(true);
        when(left.getType()).thenReturn(Material.CHEST);
        when(right.getType()).thenReturn(Material.CHEST);
        when(left.getBlockInventory()).thenReturn(leftInventory);
        when(right.getBlockInventory()).thenReturn(rightInventory);
        when(block.getState(false)).thenReturn(left);
        when(rightBlock.getState(false)).thenReturn(right);
        assertTrue(allowed());
        var target = capture();
        when(rightBlock.getState(false)).thenReturn(null);
        assertFalse(target.canRepair(player, scheduler, () -> controller));
    }

    @Test
    void ownerlessPluginViewIsRetainedOnlyOnPaper() {
        assertFalse(allowed());
        when(scheduler.isFolia()).thenReturn(false);
        assertTrue(allowed());
    }

    @Test
    void arbitraryFoliaViewCannotClaimOwnershipByAdvertisingAPhysicalLocation() {
        when(opened.getLocation()).thenReturn(location);
        assertFalse(allowed());
        when(scheduler.isFolia()).thenReturn(false);
        assertTrue(allowed());
        verify(opened, never()).getItem(anyInt());
    }

    @Test
    void movingInventoryEntityMustStillBeOwnedValidAndTheSameBacking() {
        StorageMinecart cart = mock(StorageMinecart.class);
        when(opened.getHolder(false)).thenReturn(cart);
        when(scheduler.isOwnedByCurrentRegion(cart)).thenReturn(false);
        assertFalse(allowed());
        verify(cart, never()).isValid();
        verify(cart, never()).getInventory();

        when(scheduler.isOwnedByCurrentRegion(cart)).thenReturn(true);
        when(cart.isValid()).thenReturn(true);
        when(cart.getInventory()).thenReturn(opened);
        assertTrue(allowed());
        when(cart.getInventory()).thenReturn(mock(Inventory.class));
        assertFalse(allowed());
        when(cart.getInventory()).thenReturn(opened);
        when(cart.getLootTable()).thenReturn(mock(LootTable.class));
        assertFalse(allowed());
    }

    @Test
    void delayedMovingEntityCheckNeverCallsLiveInventoryLocationOrHolder() {
        StorageMinecart cart = mock(StorageMinecart.class);
        when(opened.getLocation()).thenReturn(location);
        when(opened.getHolder(false)).thenReturn(cart);
        var target = capture();
        clearInvocations(opened, cart, world);
        when(scheduler.isOwnedByCurrentRegion(cart)).thenReturn(false);
        assertFalse(target.canRepair(player, scheduler, () -> controller));
        verifyNoInteractions(opened, cart, world);
    }

    @Test
    void backpackRequiresTheCurrentValidBackingInventory() {
        PlayerBackpack backpack = mock(PlayerBackpack.class);
        when(opened.getHolder(false)).thenReturn(backpack);
        when(backpack.getInventory()).thenReturn(opened);
        when(opened.getViewers()).thenReturn(List.of(player));
        assertTrue(allowed());
        Player other = mock(Player.class);
        when(opened.getViewers()).thenReturn(List.of(player, other));
        assertFalse(allowed());
        verifyNoInteractions(other);
        when(opened.getViewers()).thenReturn(List.of(player));
        when(backpack.isInvalid()).thenReturn(true);
        assertFalse(allowed());
        when(backpack.isInvalid()).thenReturn(false);
        when(backpack.getInventory()).thenReturn(mock(Inventory.class));
        assertFalse(allowed());
        verifyNoInteractions(controller, world);
    }

    @Test
    void machineRequiresItsLoadedCacheMenuAndSafeMutationState() {
        BlockMenu menu = mock(BlockMenu.class);
        SlimefunBlockData data = mock(SlimefunBlockData.class);
        when(opened.getHolder(false)).thenReturn(menu);
        when(menu.getLocation()).thenReturn(location);
        when(controller.getBlockDataFromCache(location)).thenReturn(data);
        when(data.isDataLoaded()).thenReturn(true);
        when(data.getBlockMenu()).thenReturn(menu);
        when(menu.toInventory()).thenReturn(opened);
        assertTrue(allowed());

        when(data.isPendingRemove()).thenReturn(true);
        assertFalse(allowed());
        when(data.isPendingRemove()).thenReturn(false);
        when(controller.isInventoryMutationBlocked(location)).thenReturn(true);
        assertFalse(allowed());
        when(controller.isInventoryMutationBlocked(location)).thenReturn(false);
        when(data.getBlockMenu()).thenReturn(mock(BlockMenu.class));
        assertFalse(allowed());
        verify(opened, never()).getItem(anyInt());
    }

    @Test
    void machineLocationOwnershipPrecedesCacheAccess() {
        BlockMenu menu = mock(BlockMenu.class);
        when(opened.getHolder(false)).thenReturn(menu);
        when(menu.getLocation()).thenReturn(location);
        when(scheduler.isOwnedByCurrentRegion(location)).thenReturn(false);
        assertFalse(allowed());
        verifyNoInteractions(controller, world);
        verify(menu, never()).toInventory();
    }

    @Test
    void foreignPlayerIsRejectedBeforeReadingItsLiveState() {
        when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(false);
        assertFalse(DoctorOpenedInventoryAccess.isPlayerAvailable(player, scheduler));
        verify(player, never()).isValid();
        verify(player, never()).isOnline();
    }

    @Test
    void maintenanceCannotBypassOpenOrSharedViewerGuardsOrReclaimAClosedVisit() {
        var backpack = mock(PlayerBackpack.class);
        when(backpack.getInventory()).thenReturn(opened);
        var report = new ItemDoctorReport(true);
        for (var viewers : List.of(List.of(player), List.of(player, mock(Player.class)))) {
            when(opened.getViewers()).thenReturn(List.of());
            var guard = DoctorOpenedInventoryAccess.maintenanceGuard(backpack, opened, () -> true, report);
            assertTrue(guard.getAsBoolean());
            when(opened.getViewers()).thenReturn(new java.util.ArrayList<>(viewers));
            assertFalse(guard.getAsBoolean());
            when(opened.getViewers()).thenReturn(List.of());
            assertFalse(guard.getAsBoolean());
        }
        var current = DoctorOpenedInventoryAccess.maintenanceGuard(backpack, opened, () -> true, report);
        assertTrue(current.getAsBoolean());
        when(backpack.getInventory()).thenReturn(mock(Inventory.class));
        assertFalse(current.getAsBoolean());
        assertEquals(3, report.getItemModelUnresolvedOwnerDeferrals());
    }

    @Test
    void numericViewsRejectAdvertisedOwnersAndRequireRealBackingOnBothSchedulers() {
        when(player.isOnline()).thenReturn(true);
        when(player.isValid()).thenReturn(true);
        when(player.getInventory()).thenReturn(mock(org.bukkit.inventory.PlayerInventory.class));
        Inventory other = mock(Inventory.class);
        for (boolean folia : List.of(false, true)) {
            when(scheduler.isFolia()).thenReturn(folia);
            when(opened.getLocation()).thenReturn(location);
            when(opened.getHolder(false)).thenReturn(null);
            assertFalse(capture().canRepairNumeric(player, scheduler, () -> controller));
            when(opened.getLocation()).thenReturn(null);
            when(opened.getHolder(false)).thenReturn(player);
            when(player.getEnderChest()).thenReturn(other);
            assertFalse(capture().canRepairNumeric(player, scheduler, () -> controller));
            when(player.getEnderChest()).thenReturn(opened);
            assertTrue(capture().canRepairNumeric(player, scheduler, () -> controller));
        }
        verify(opened, never()).getItem(anyInt());
    }

    @Test
    void numericBackpackRequiresExactBackingSingleViewerAndOnlineOwner() {
        var backpack = mock(PlayerBackpack.class);
        var other = mock(Player.class);
        var wrong = mock(Inventory.class);
        when(opened.getHolder(false)).thenReturn(backpack);
        when(player.isValid()).thenReturn(true);
        var target = capture();
        for (boolean folia : List.of(false, true)) {
            when(scheduler.isFolia()).thenReturn(folia);
            when(player.isOnline()).thenReturn(true);
            when(backpack.getInventory()).thenReturn(opened);
            when(opened.getViewers()).thenReturn(List.of(player));
            assertTrue(target.canRepairNumeric(player, scheduler, () -> controller));
            when(opened.getViewers()).thenReturn(List.of(player, other));
            assertFalse(target.canRepairNumeric(player, scheduler, () -> controller));
            when(opened.getViewers()).thenReturn(List.of(other));
            assertFalse(target.canRepairNumeric(player, scheduler, () -> controller));
            when(opened.getViewers()).thenReturn(List.of(player));
            when(backpack.getInventory()).thenReturn(wrong);
            assertFalse(target.canRepairNumeric(player, scheduler, () -> controller));
            when(backpack.getInventory()).thenReturn(opened);
            when(player.isOnline()).thenReturn(false);
            assertFalse(target.canRepairNumeric(player, scheduler, () -> controller));
        }
        verify(opened, never()).getItem(anyInt());
    }

    @Test
    void numericVisitCannotResumeAfterClosingViewOrLosingRegionEvenIfSameBackingReturns() {
        chest();
        when(player.isOnline()).thenReturn(true);
        when(player.isValid()).thenReturn(true);
        var target = capture();
        var report = new ItemDoctorReport(true);
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        for (String reason : List.of("close", "region", "off", "replace", "foreign")) {
            var guard = target.numericGuard(player, scheduler, () -> controller, active::get, report);
            assertTrue(guard.getAsBoolean());
            if (reason.equals("close")) when(view.getTopInventory()).thenReturn(null);
            if (reason.equals("region"))
                when(scheduler.isOwnedByCurrentRegion(location)).thenReturn(false);
            if (reason.equals("foreign"))
                when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(false);
            if (reason.equals("off")) active.set(false);
            if (reason.equals("replace")) when(block.getState(false)).thenReturn(null);
            assertFalse(guard.getAsBoolean(), reason);
            when(view.getTopInventory()).thenReturn(opened);
            when(scheduler.isOwnedByCurrentRegion(location)).thenReturn(true);
            when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(true);
            active.set(true);
            chest();
            clearInvocations(opened, player, scheduler, block);
            assertFalse(guard.getAsBoolean(), reason);
            verifyNoInteractions(opened, player, scheduler, block);
        }
        assertEquals(5L, report.getItemModelUnresolvedOwnerDeferrals());
    }

    private Chest chest() {
        Chest chest = mock(Chest.class);
        when(opened.getLocation()).thenReturn(location);
        when(opened.getHolder(false)).thenReturn(chest);
        when(chest.getLocation()).thenReturn(location);
        when(chest.getType()).thenReturn(Material.CHEST);
        when(chest.isPlaced()).thenReturn(true);
        when(chest.getBlockInventory()).thenReturn(opened);
        when(block.getState(false)).thenReturn(chest);
        return chest;
    }

    private boolean allowed() {
        var target = DoctorOpenedInventoryAccess.capture(player, opened, scheduler);
        return target != null && target.canRepair(player, scheduler, () -> controller);
    }

    private DoctorOpenedInventoryAccess.Target capture() {
        var target = DoctorOpenedInventoryAccess.capture(player, opened, scheduler);
        assertNotNull(target);
        return target;
    }
}
