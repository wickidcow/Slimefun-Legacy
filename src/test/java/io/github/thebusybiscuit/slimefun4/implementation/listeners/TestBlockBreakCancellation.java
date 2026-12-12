package io.github.thebusybiscuit.slimefun4.implementation.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunUniversalBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunUniversalData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.config.SlimefunDatabaseManager;
import io.github.thebusybiscuit.slimefun4.core.handlers.BlockBreakHandler;
import io.github.thebusybiscuit.slimefun4.core.handlers.ToolUseHandler;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.tools.ExplosivePickaxe;
import io.github.thebusybiscuit.slimefun4.integrations.IntegrationsManager;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

class TestBlockBreakCancellation {

    private final BlockDataController controller = mock(BlockDataController.class);
    private final ASlimefunDataContainer data = mock(ASlimefunDataContainer.class);
    private final SlimefunItem item = mock(SlimefunItem.class);
    private final Block block = mock(Block.class);
    private final BlockBreakEvent event = new BlockBreakEvent(block, mock(Player.class));
    private final ItemStack tool = mock(ItemStack.class);
    private final ItemStack extra = mock(ItemStack.class);
    private final ItemStack normal = mock(ItemStack.class);
    private final List<ItemStack> drops = new ArrayList<>(List.of(extra));
    private final Location location = new Location(null, 1, 64, 2);

    @Test
    void pendingOwnerCannotBeBrokenAgain() {
        when(data.isPendingRemove()).thenReturn(true);
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            assertFalse(BlockListener.readyToBreak(event, data));
            assertTrue(event.isCancelled());
            cache.verifyNoInteractions();
            verify(data, never()).setPendingRemove(false);
        }
    }

    @Test
    void unloadedOwnerNeedsANewBreakAfterPrefetch() {
        when(data.isDataLoaded()).thenReturn(false, true);
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            assertFalse(BlockListener.readyToBreak(event, data));
            cache.verify(() -> StorageCacheUtils.requestLoad(data));
            verify(data, never()).setPendingRemove(true);
            var retry = new BlockBreakEvent(block, mock(Player.class));
            assertTrue(BlockListener.readyToBreak(retry, data));
            assertTrue(event.isCancelled());
            assertFalse(retry.isCancelled());
            cache.verifyNoMoreInteractions();
        }
    }

    @Test
    void formerlyOrdinaryCenterCannotBreakANewOwner() {
        when(block.getLocation()).thenReturn(location);
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            cache.when(() -> StorageCacheUtils.getDataContainer(location)).thenReturn(data);
            assertFalse(BlockListener.retainsBreakAdmission(event, null, controller));
            assertTrue(event.isCancelled());
            verifyNoInteractions(data, controller);
        }
    }

    @Test
    void removedOrReplacedCenterCannotContinue() {
        when(block.getLocation()).thenReturn(location);
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            assertFalse(BlockListener.retainsBreakAdmission(event, data, controller));
            assertTrue(event.isCancelled());
            verifyNoInteractions(data, controller);
        }
    }

    @Test
    void ordinaryCenterCannotBypassNewMutationBarrier() {
        when(block.getLocation()).thenReturn(location);
        when(controller.isInventoryMutationBlocked(location)).thenReturn(true);
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            assertFalse(BlockListener.retainsBreakAdmission(event, null, controller));
            assertTrue(event.isCancelled());
        }
    }

    @Test
    void unchangedCenterRemainsEligibleUnlessColdOrPending() {
        when(block.getLocation()).thenReturn(location);
        when(data.isDataLoaded()).thenReturn(true, false);
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            assertTrue(BlockListener.retainsBreakAdmission(event, null, controller));
            cache.when(() -> StorageCacheUtils.getDataContainer(location)).thenReturn(data);
            assertTrue(BlockListener.retainsBreakAdmission(event, data, controller));
            assertFalse(BlockListener.retainsBreakAdmission(event, data, controller));
            assertTrue(event.isCancelled());
            cache.verify(() -> StorageCacheUtils.requestLoad(data));
        }
    }

    @Test
    void cancelledCenterDoesNotProbeStorageAgain() {
        event.setCancelled(true);
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            assertFalse(BlockListener.retainsBreakAdmission(event, data, controller));
            cache.verifyNoInteractions();
            verifyNoInteractions(data, controller);
        }
    }

    @Test
    void genericPrefetchDoesNotRecurseForLoadedUniversalOwners() {
        ASlimefunDataContainer universal = mock(SlimefunUniversalData.class);
        ASlimefunDataContainer placed = mock(SlimefunUniversalBlockData.class);
        for (var owner : List.of(universal, placed)) {
            when(owner.isDataLoaded()).thenReturn(true);
            StorageCacheUtils.requestLoad(owner);
            verify(owner).isDataLoaded();
        }
    }

    @Test
    void listenerPreservesTheSupportedBlockAndVetoedDrops() {
        var database = mock(SlimefunDatabaseManager.class);
        var integrations = mock(IntegrationsManager.class);
        var plugins = mock(PluginManager.class);
        var inventory = mock(PlayerInventory.class);
        var air = mock(Material.class);
        when(database.getBlockDataController()).thenReturn(controller);
        when(block.getLocation()).thenReturn(location);
        when(event.getPlayer().getInventory()).thenReturn(inventory);
        when(inventory.getItemInMainHand()).thenReturn(tool);
        when(tool.getType()).thenReturn(air);
        when(air.isAir()).thenReturn(true);
        when(data.isDataLoaded()).thenReturn(true);
        when(data.getSfId()).thenReturn("FIXTURE");
        simulateHandler(() -> event.setCancelled(true));

        try (var slimefun = mockStatic(Slimefun.class);
                var cache = mockStatic(StorageCacheUtils.class);
                var items = mockStatic(SlimefunItem.class);
                var bukkit = mockStatic(Bukkit.class)) {
            slimefun.when(Slimefun::getDatabaseManager).thenReturn(database);
            slimefun.when(Slimefun::getIntegrations).thenReturn(integrations);
            bukkit.when(Bukkit::getPluginManager).thenReturn(plugins);
            cache.when(() -> StorageCacheUtils.getDataContainer(location)).thenReturn(data);
            items.when(() -> SlimefunItem.getById("FIXTURE")).thenReturn(item);

            mock(BlockListener.class, CALLS_REAL_METHODS).onBlockBreak(event);

            assertTrue(event.isCancelled());
            verify(data).setPendingRemove(false);
            verify(controller, never()).removeBlock(location);
            verify(block, never()).getRelative(BlockFace.UP);
            verify(block, never()).getWorld();
            verifyNoInteractions(normal);
        }
    }

    @Test
    void independentlyRemovedNeighborSurvivesCenterVeto() {
        var neighborTool = mock(ExplosivePickaxe.class);
        var world = mock(World.class);
        var completed = mock(ItemStack.class);
        when(completed.getType()).thenReturn(Material.STONE);
        when(block.getLocation()).thenReturn(location);
        when(block.getWorld()).thenReturn(world);
        when(neighborTool.canUse(event.getPlayer(), true)).thenReturn(true);
        when(neighborTool.callItemHandler(eq(ToolUseHandler.class), any())).thenAnswer(invocation -> {
            Consumer<ToolUseHandler> dispatch = invocation.getArgument(1);
            dispatch.accept((e, held, fortune, queued) -> queued.add(completed));
            return true;
        });
        try (var items = mockStatic(SlimefunItem.class)) {
            items.when(() -> SlimefunItem.getByItem(tool)).thenReturn(neighborTool);
            BlockListener.callToolHandler(event, tool, 1, drops);
        }
        simulateHandler(() -> event.setCancelled(true));
        assertFalse(attempt(data, data));
        assertTrue(event.isCancelled());
        verify(world).dropItemNaturally(location, completed);
        verify(completed).setAmount(0);
        verifyNoInteractions(extra, normal);
    }

    @Test
    void vetoDoesNotPublishQueuedToolOrHandlerDrops() {
        simulateHandler(() -> event.setCancelled(true));
        assertFalse(attempt(data, data));
        assertTrue(event.isCancelled());
        verify(data).setPendingRemove(false);
        verify(controller, never()).removeBlock(location);
        verify(item, never()).getDrops();
        verifyNoInteractions(extra, normal);
    }

    @Test
    void caughtHandlerFailureIsAlsoAVeto() {
        simulateHandler(() -> {
            throw new IllegalStateException("rejected");
        });
        assertFalse(attempt(data, data));
        assertTrue(event.isCancelled());
        verify(data).setPendingRemove(false);
        verify(controller, never()).removeBlock(location);
        verify(item, never()).getDrops();
    }

    @Test
    void toolReplacementCannotReceiveTheOldHandlers() {
        var replacement = mock(ASlimefunDataContainer.class);
        assertFalse(attempt(replacement, replacement));
        assertTrue(event.isCancelled());
        verifyNoInteractions(replacement, item, data);
        verify(controller, never()).removeBlock(location);
    }

    @Test
    void handlerReplacementCannotBeRemovedByLocation() {
        var replacement = mock(ASlimefunDataContainer.class);
        assertFalse(attempt(data, replacement));
        assertTrue(event.isCancelled());
        verify(data, never()).setPendingRemove(false);
        verifyNoInteractions(replacement);
        verify(controller, never()).removeBlock(location);
    }

    @Test
    void newlyBlockedInventoryRetainsItsOwner() {
        when(controller.isInventoryMutationBlocked(location)).thenReturn(false, true);
        assertFalse(attempt(data, data));
        assertTrue(event.isCancelled());
        verify(data).setPendingRemove(false);
        verify(controller, never()).removeBlock(location);
    }

    @Test
    void supportedBlockKeepsItsPlayerDropsWithoutAddingAnotherDefault() {
        assertTrue(attempt(data, data, false));
        assertEquals(List.of(extra), drops);
        verify(item, never()).getDrops();
        verify(controller).removeBlock(location);
    }

    @Test
    void supportedBlockVetoRetainsTheOwner() {
        simulateHandler(() -> event.setCancelled(true));
        assertFalse(attempt(data, data, false));
        assertTrue(event.isCancelled());
        verify(data).setPendingRemove(false);
        verify(controller, never()).removeBlock(location);
        verifyNoInteractions(extra, normal);
    }

    @Test
    void acceptedBreakRemovesOnceAndAllowsPublication() {
        when(item.getDrops()).thenReturn(List.of(normal));
        assertTrue(attempt(data, data));
        assertFalse(event.isCancelled());
        assertEquals(List.of(extra, normal), drops);
        verify(data).setPendingRemove(true);
        verify(data, never()).setPendingRemove(false);
        verify(controller).removeBlock(location);
    }

    private boolean attempt(ASlimefunDataContainer first, ASlimefunDataContainer last) {
        return attempt(first, last, true);
    }

    private boolean attempt(ASlimefunDataContainer first, ASlimefunDataContainer last, boolean direct) {
        when(block.getLocation()).thenReturn(location);
        when(data.isPendingRemove()).thenReturn(false, true);
        when(data.isDataLoaded()).thenReturn(true);
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            cache.when(() -> StorageCacheUtils.getDataContainer(location)).thenReturn(first, last);
            if (direct) {
                return BlockListener.callBlockHandler(event, tool, drops, data, item, controller);
            }
            return BlockListener.callBlockHandler(event, tool, drops, data, item, controller, false);
        }
    }

    private void simulateHandler(Runnable action) {
        when(item.callItemHandler(eq(BlockBreakHandler.class), any())).thenAnswer(invocation -> {
            Consumer<BlockBreakHandler> dispatch = invocation.getArgument(1);
            try {
                dispatch.accept(new BlockBreakHandler(false, false) {
                    @Override
                    public void onPlayerBreak(BlockBreakEvent e, ItemStack held, List<ItemStack> queued) {
                        queued.add(normal);
                        action.run();
                    }
                });
            } catch (RuntimeException ignored) {
                // SlimefunItem catches handler errors internally and reports a handler was present.
            }
            return true;
        });
    }
}
