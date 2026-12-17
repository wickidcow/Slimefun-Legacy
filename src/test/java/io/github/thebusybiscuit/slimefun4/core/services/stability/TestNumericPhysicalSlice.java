package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import city.norain.slimefun4.api.menu.UniversalMenu;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunChunkData;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunUniversalData;
import com.xzavier0722.mc.plugin.slimefun4.storage.event.SlimefunChunkDataLoadEvent;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.SlimefunRegistry;
import io.github.thebusybiscuit.slimefun4.core.config.SlimefunDatabaseManager;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.cargo.CargoInputNode;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.data.type.Chest.Type;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.loot.LootTable;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

class TestNumericPhysicalSlice {
    private MockedStatic<Slimefun> slimefun;
    private SlimefunScheduler scheduler;
    private BlockDataController blocks;
    private World world;
    private Location location;
    private Block block;
    private Chest chest;
    private Inventory inventory;
    private PersistentDataContainer markers;
    private final ItemDoctorReport report = new ItemDoctorReport(true);

    @BeforeEach
    void setup() {
        MockBukkit.mock().addSimpleWorld("slice");
        scheduler = mock(SlimefunScheduler.class);
        blocks = mock(BlockDataController.class);
        var database = mock(SlimefunDatabaseManager.class);
        when(database.getBlockDataController()).thenReturn(blocks);
        slimefun = mockStatic(Slimefun.class);
        slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
        slimefun.when(Slimefun::getDatabaseManager).thenReturn(database);
        world = mock(World.class);
        location = new Location(world, -1, 60, 16);
        block = mock(Block.class);
        chest = mock(Chest.class);
        inventory = mock(Inventory.class);
        markers = mock(PersistentDataContainer.class);
        when(scheduler.isOwnedByCurrentRegion(location)).thenReturn(true);
        when(world.isChunkLoaded(-1, 1)).thenReturn(true);
        when(world.getBlockAt(location)).thenReturn(block);
        when(block.getState(false)).thenReturn(chest);
        when(chest.getType()).thenReturn(Material.CHEST);
        when(chest.getLocation()).thenReturn(location);
        when(chest.isPlaced()).thenReturn(true);
        when(chest.getBlockInventory()).thenReturn(inventory);
        when(chest.getPersistentDataContainer()).thenReturn(markers);
        when(inventory.getHolder(false)).thenReturn(chest);
        when(inventory.getLocation()).thenReturn(location);
    }

    @AfterEach
    void close() {
        try {
            if (slimefun != null) slimefun.close();
        } finally {
            MockBukkit.unmock();
        }
    }

    private boolean allowed() {
        return NumericRefreshInventoryOwners.allowsPhysicalSlice(inventory, location, report);
    }

    private Chest pair(BlockFace facing, Type side, BlockFace direction) {
        var half = mock(org.bukkit.block.data.type.Chest.class);
        when(half.getType()).thenReturn(side);
        when(half.getFacing()).thenReturn(facing);
        when(chest.getBlockData()).thenReturn(half);
        var neighbor = location.clone().add(direction.getModX(), 0, direction.getModZ());
        var otherBlock = mock(Block.class);
        var other = mock(Chest.class);
        var data = mock(org.bukkit.block.data.type.Chest.class);
        when(scheduler.isOwnedByCurrentRegion(neighbor)).thenReturn(true);
        when(world.isChunkLoaded(neighbor.getBlockX() >> 4, neighbor.getBlockZ() >> 4))
                .thenReturn(true);
        when(world.getBlockAt(neighbor)).thenReturn(otherBlock);
        when(otherBlock.getState(false)).thenReturn(other);
        when(other.isPlaced()).thenReturn(true);
        when(other.getType()).thenReturn(Material.CHEST);
        when(other.getLocation()).thenReturn(neighbor);
        when(other.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
        when(other.getBlockData()).thenReturn(data);
        when(data.getType()).thenReturn(side == Type.LEFT ? Type.RIGHT : Type.LEFT);
        when(data.getFacing()).thenReturn(facing);
        return other;
    }

    @ParameterizedTest
    @CsvSource({
        "NORTH,LEFT,EAST", "NORTH,RIGHT,WEST", "EAST,LEFT,SOUTH", "EAST,RIGHT,NORTH",
        "SOUTH,LEFT,WEST", "SOUTH,RIGHT,EAST", "WEST,LEFT,NORTH", "WEST,RIGHT,SOUTH"
    })
    void absentProviderStillProtectsEitherHalfWithoutJoiningInventories(BlockFace facing, Type side, BlockFace toward) {
        var other = pair(facing, side, toward);
        assertTrue(allowed());
        var key = new NamespacedKey("quickshop-hikari", side == Type.LEFT ? "chest_shop" : "chest_shop_owner");
        when(other.getPersistentDataContainer().has(key)).thenReturn(true);
        assertFalse(allowed());
        assertEquals(
                1L,
                report.getItemModelReadinessDeferralCounts()
                        .get("QuickShop managed stock: coordinated sale-template migration required"));
        verify(other, never()).getInventory();
        verify(other, never()).getBlockInventory();
        verify(other, never()).getSnapshotInventory();
        verify(inventory, never()).getItem(anyInt());
    }

    @Test
    void unownedUnloadedOrInconsistentPartnerCannotAuthorizeStock() {
        var other = pair(BlockFace.NORTH, Type.LEFT, BlockFace.EAST);
        var neighbor = other.getLocation();
        when(scheduler.isOwnedByCurrentRegion(neighbor)).thenReturn(false);
        assertFalse(allowed());
        verify(world, never()).isChunkLoaded(0, 1);
        when(scheduler.isOwnedByCurrentRegion(neighbor)).thenReturn(true);
        when(world.isChunkLoaded(0, 1)).thenReturn(false);
        assertFalse(allowed());
        verify(world, never()).getBlockAt(neighbor);
        when(world.isChunkLoaded(0, 1)).thenReturn(true);
        var data = (org.bukkit.block.data.type.Chest) other.getBlockData();
        when(data.getType()).thenReturn(Type.LEFT);
        assertFalse(allowed());
        when(data.getType()).thenReturn(Type.RIGHT);
        when(data.getFacing()).thenReturn(BlockFace.SOUTH);
        assertFalse(allowed());
        when(data.getFacing()).thenReturn(BlockFace.NORTH);
        when(other.getType()).thenReturn(Material.TRAPPED_CHEST);
        assertFalse(allowed());
        verify(other, never()).getPersistentDataContainer();
        verifyNoInteractions(blocks);
    }

    @Test
    void markedHalfOrPresentProviderNeedsNoPartnerRead() {
        var other = pair(BlockFace.NORTH, Type.LEFT, BlockFace.EAST);
        var key = new NamespacedKey("quickshop", "chest_shop_owner");
        when(markers.has(key)).thenReturn(true);
        assertFalse(allowed());
        when(markers.has(key)).thenReturn(false);
        MockBukkit.createMockPlugin("QuickShop-Hikari");
        assertFalse(allowed());
        var neighbor = other.getLocation();
        verify(world, never()).getBlockAt(neighbor);
        verifyNoInteractions(blocks);
    }

    @Test
    void liveBackingIsRecheckedWithoutSnapshotsOrJoiningChestHalves() {
        pair(BlockFace.NORTH, Type.LEFT, BlockFace.EAST);
        assertTrue(allowed());
        verify(block).getState(false);
        verify(inventory).getHolder(false);
        verify(block, never()).getState();
        verify(inventory, never()).getHolder();
        verify(chest, never()).getInventory();
        verify(chest, never()).getSnapshotInventory();
        when(chest.getBlockInventory()).thenReturn(mock(Inventory.class));
        assertFalse(allowed());
        assertEquals(1L, report.getItemModelUnresolvedOwnerDeferrals());
        verify(inventory, never()).getItem(anyInt());
    }

    @Test
    void locationfulGenericViewMustProveTheCurrentPhysicalBacking() {
        assertTrue(NumericRefreshInventoryOwners.allowsInventory(inventory, "OPEN", report));
        verify(block).getState(false);
        when(chest.getBlockInventory()).thenReturn(mock(Inventory.class));
        assertFalse(NumericRefreshInventoryOwners.allowsInventory(inventory, "OPEN", report));
        when(inventory.getHolder(false)).thenReturn(null);
        assertFalse(NumericRefreshInventoryOwners.allowsInventory(inventory, "OPEN", report));
        assertEquals(2L, report.getItemModelUnresolvedOwnerDeferrals());
        verify(inventory, never()).getItem(anyInt());
        verify(block, never()).getState();
    }

    @Test
    void genericCombinedViewDefersWithoutInspectingEitherHalf() {
        var combined = mock(DoubleChestInventory.class);
        when(combined.getLocation()).thenReturn(location);
        assertFalse(NumericRefreshInventoryOwners.allowsInventory(combined, "OPEN", report));
        assertEquals(1L, report.getItemModelUnresolvedOwnerDeferrals());
        verify(combined, never()).getHolder(false);
        verify(combined, never()).getItem(anyInt());
        verifyNoInteractions(block, chest, blocks);
    }

    @Test
    void regionUnloadAndMovedInventoryAreRejectedBeforeHolderLookup() {
        when(scheduler.isOwnedByCurrentRegion(location)).thenReturn(false);
        assertFalse(allowed());
        verify(world, never()).isChunkLoaded(anyInt(), anyInt());
        when(scheduler.isOwnedByCurrentRegion(location)).thenReturn(true);
        when(world.isChunkLoaded(-1, 1)).thenReturn(false);
        assertFalse(allowed());
        verifyNoInteractions(inventory);
        when(world.isChunkLoaded(-1, 1)).thenReturn(true);
        when(inventory.getLocation()).thenReturn(new Location(world, -1, 64, 16));
        assertFalse(allowed());
        verify(inventory, never()).getHolder(anyBoolean());
        verifyNoInteractions(block, chest, blocks);
        var combined = mock(DoubleChestInventory.class);
        assertFalse(NumericRefreshInventoryOwners.allowsPhysicalSlice(combined, location, report));
        verifyNoInteractions(combined);
    }

    @Test
    void missingOwnerDetachedStateAndNewLootNeverExposeContents() {
        when(inventory.getHolder(false)).thenReturn(null);
        assertFalse(allowed());
        when(inventory.getHolder(false)).thenReturn(chest);
        when(chest.isPlaced()).thenReturn(false);
        assertFalse(allowed());
        when(chest.isPlaced()).thenReturn(true);
        var replacement = mock(Chest.class);
        when(block.getState(false)).thenReturn(replacement);
        when(replacement.getLocation()).thenReturn(location);
        when(replacement.isPlaced()).thenReturn(true);
        when(replacement.getType()).thenReturn(Material.CHEST);
        when(replacement.getLootTable()).thenReturn(mock(LootTable.class));
        assertFalse(allowed());
        verify(chest, never()).getBlockInventory();
        verify(replacement, never()).getBlockInventory();
        verify(replacement, never()).getInventory();
        verifyNoInteractions(blocks);
    }

    @Test
    void installAndUninstallNeverStripModelsFromProtectedShopStock() {
        var models = mock(ItemDoctorTraversalExecutor.class);
        var executor = new ResourcePackModelExecutor(
                true,
                (identity, original) -> {
                    throw new AssertionError("A protected shop must never reach the backup writer");
                },
                models);
        var key = new NamespacedKey("quickshop-hikari", "chest_shop");
        when(markers.has(key)).thenReturn(true);
        when(inventory.getSize()).thenReturn(1);
        assertFalse(executor.inspectInventory(inventory, report, "block:test"));
        verify(inventory, never()).getItem(anyInt());
        assertEquals(
                1L,
                report.getItemModelReadinessDeferralCounts()
                        .get("QuickShop managed stock: coordinated sale-template migration required"));
        var combined = mock(DoubleChestInventory.class);
        assertFalse(executor.inspectInventory(combined, report, "block:combined"));
        verifyNoInteractions(combined, blocks, models);
        assertEquals(1L, report.getItemModelUnresolvedOwnerDeferrals());

        // Unmarked ordinary stock must still be inspected.
        when(markers.has(key)).thenReturn(false);
        assertFalse(executor.inspectInventory(inventory, report, "block:test"));
        verify(inventory).getItem(0);
        verifyNoInteractions(models);
    }

    @ParameterizedTest
    @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void standaloneAdoptionAndCleanupRespectLiveShopOwners(boolean adopt, boolean repair) {
        ItemDoctorTraversalExecutor models =
                adopt ? new ItemModelEnableExecutor(repair) : new ItemModelRepairExecutor(repair);
        var result = new ItemDoctorReport(repair);
        var key = new NamespacedKey("quickshop-hikari", "chest_shop");
        when(markers.has(key)).thenReturn(true);
        when(inventory.getSize()).thenReturn(1);
        assertFalse(models.inspectInventory(inventory, result));
        verify(inventory, never()).getItem(anyInt());
        verifyNoInteractions(blocks);
        assertEquals(0, result.getInventories());
        assertEquals(0, result.getScannedStacks());
        assertEquals(0, result.getItemModelCandidates());
        assertEquals(0, result.getItemModelRepairs());
        assertEquals(1, result.getItemModelReadinessDeferrals());
        assertEquals(
                1L,
                result.getItemModelReadinessDeferralCounts()
                        .get("QuickShop managed stock: coordinated sale-template migration required"));
        var combined = mock(DoubleChestInventory.class);
        assertFalse(models.inspectInventory(combined, result));
        verifyNoInteractions(combined);
        assertEquals(1, result.getItemModelUnresolvedOwnerDeferrals());

        when(markers.has(key)).thenReturn(false);
        assertFalse(models.inspectInventory(inventory, result));
        verify(inventory).getItem(0);
        assertEquals(1, result.getInventories());
        assertEquals(0, result.getFailures());
    }

    @Test
    void queuedStandaloneTraversalCannotTreatMissingHolderOrPartnerMarkerAsOrdinaryStock() {
        when(inventory.getSize()).thenReturn(1);
        var models = new ItemModelRepairExecutor(true);
        when(inventory.getHolder(false)).thenReturn(null);
        assertFalse(ResourcePackModelExecutor.inspectStandaloneInventory(models, inventory, report, location, null));
        assertEquals(1, report.getItemModelUnresolvedOwnerDeferrals());
        when(inventory.getHolder(false)).thenReturn(chest);
        var other = pair(BlockFace.NORTH, Type.LEFT, BlockFace.EAST);
        when(other.getPersistentDataContainer().has(new NamespacedKey("quickshop", "chest_shop_owner")))
                .thenReturn(true);
        assertFalse(ResourcePackModelExecutor.inspectStandaloneInventory(models, inventory, report, location, null));
        assertEquals(1, report.getItemModelReadinessDeferrals());
        verify(inventory, never()).getItem(anyInt());
        verifyNoInteractions(blocks);
    }

    @Test
    void standaloneTraversalLatchesOwnerLossBeforeReadingAnotherSlot() {
        var key = new NamespacedKey("quickshop", "chest_shop");
        when(inventory.getSize()).thenReturn(2);
        when(inventory.getItem(0)).thenAnswer(invocation -> {
            when(markers.has(key)).thenReturn(true, false);
            return null;
        });
        assertFalse(new ItemModelEnableExecutor(true).inspectInventory(inventory, report));
        verify(inventory).getItem(0);
        verify(inventory, never()).getItem(1);
        assertEquals(1, report.getItemModelReadinessDeferrals());
        assertEquals(0, report.getItemModelRepairs());
    }

    @Test
    void queuedStandaloneTraversalRespectsStoredMenuLocksBeforeReadingSlots() {
        var data = mock(SlimefunBlockData.class);
        var menu = mock(me.mrCookieSlime.Slimefun.api.inventory.BlockMenu.class);
        when(world.getName()).thenReturn("slice");
        when(blocks.getBlockDataFromCache(location)).thenReturn(data);
        when(blocks.isCurrentDoctorInventoryOwner(data)).thenReturn(true);
        when(data.getBlockMenu()).thenReturn(menu);
        when(menu.getLocation()).thenReturn(location);
        when(menu.toInventory()).thenReturn(inventory);
        when(menu.locked()).thenReturn(true);
        when(inventory.getHolder()).thenReturn(menu);
        when(inventory.getHolder(false)).thenReturn(menu);
        var identity =
                "BLOCK_INVENTORY:" + com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils.getLocKey(location);
        assertFalse(ResourcePackModelExecutor.inspectStandaloneInventory(
                new ItemModelEnableExecutor(true), inventory, report, null, identity));
        assertEquals(1, report.getItemModelUnresolvedOwnerDeferrals());
        verify(menu).locked();
        verify(inventory, never()).getItem(anyInt());
        verify(data, never()).getSfId();
    }

    // A saved menu can adopt an externally supplied inventory. The database owner and the
    // physical backing are independent constraints, even when the database key itself is valid.
    private String bindStoredInventory(Inventory backing, boolean universal, boolean cargo) {
        String id = cargo ? "CARGO_NODE_INPUT" : "ORDINARY_MACHINE";
        SlimefunItem owner = cargo ? mock(CargoInputNode.class) : mock(SlimefunItem.class);
        when(owner.getId()).thenReturn(id);
        when(owner.getState()).thenReturn(ItemState.ENABLED);
        if (owner instanceof CargoInputNode input) when(input.hasItemFilter()).thenReturn(true);
        var registry = mock(SlimefunRegistry.class);
        when(registry.getSlimefunItemIds()).thenReturn(Map.of(id, owner));
        slimefun.when(Slimefun::getRegistry).thenReturn(registry);
        if (universal) {
            var uuid = UUID.randomUUID();
            var data = mock(SlimefunUniversalData.class);
            var menu = mock(UniversalMenu.class);
            when(blocks.getUniversalDataFromCache(uuid)).thenReturn(data);
            when(data.isDataLoaded()).thenReturn(true);
            when(data.getSfId()).thenReturn(id);
            when(data.getMenu()).thenReturn(menu);
            when(menu.getUuid()).thenReturn(uuid);
            when(menu.toInventory()).thenReturn(backing);
            return "UNIVERSAL_INVENTORY:" + uuid;
        }

        var stored = new Location(Bukkit.getWorld("slice"), 8, 60, 8);
        stored.getChunk().load();
        String key = LocationUtils.getLocKey(stored);
        var data = mock(SlimefunBlockData.class);
        var menu = mock(BlockMenu.class);
        when(scheduler.isOwnedByCurrentRegion(stored)).thenReturn(true);
        when(blocks.getBlockDataFromCache(stored)).thenReturn(data);
        when(data.isDataLoaded()).thenReturn(true);
        when(blocks.isCurrentDoctorInventoryOwner(data)).thenReturn(true);
        when(data.getSfId()).thenReturn(id);
        when(data.getKey()).thenReturn(key);
        when(data.getBlockMenu()).thenReturn(menu);
        when(menu.getLocation()).thenReturn(stored);
        when(menu.toInventory()).thenReturn(backing);
        return "BLOCK_INVENTORY:" + key;
    }

    private ResourcePackModelExecutor numericExecutor(boolean repair) {
        var plan = new NumericPackRefreshPlan(Map.of("STEEL_INGOT", 2200080), Map.of(), "test");
        return new ResourcePackModelExecutor(
                repair,
                (identity, original) -> {
                    throw new AssertionError("Protected stock reached the numeric journal");
                },
                new ItemModelEnableExecutor(repair, plan));
    }

    @ParameterizedTest
    @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void numericMenuIdentityCannotAuthorizeMarkedPhysicalStock(boolean universal, boolean repair) {
        when(inventory.getHolder()).thenReturn(chest);
        when(inventory.getSize()).thenReturn(27);
        var key = new NamespacedKey("quickshop-hikari", "chest_shop_owner");
        when(markers.has(key)).thenReturn(true);
        var identity = bindStoredInventory(inventory, universal, false);
        var result = new ItemDoctorReport(repair);
        assertFalse(numericExecutor(repair).inspectInventory(inventory, result, identity));
        verify(inventory, never()).getItem(anyInt());
        assertEquals(0, result.getInventories());
        assertEquals(0, result.getItemModelRepairs());
        assertEquals(0, result.getFailures());
        assertEquals(1, result.getItemModelReadinessDeferrals() + result.getItemModelUnresolvedOwnerDeferrals());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unownedBackingDefersBeforeResolvingTheTileOrReadingSlots(boolean universal) {
        var identity = bindStoredInventory(inventory, universal, false);
        when(scheduler.isOwnedByCurrentRegion(location)).thenReturn(false);
        assertFalse(numericExecutor(true).inspectInventory(inventory, report, identity));
        assertFalse(ResourcePackModelExecutor.inspectStandaloneInventory(
                new ItemModelEnableExecutor(true), inventory, report, null, identity));
        var cleanup = new ResourcePackModelExecutor(true, (key, before) -> {});
        assertFalse(cleanup.inspectInventory(inventory, report, identity));
        verify(inventory, never()).getHolder();
        verify(inventory, never()).getHolder(false);
        verify(inventory, never()).getItem(anyInt());
        assertEquals(3, report.getItemModelUnresolvedOwnerDeferrals());
        assertEquals(0, report.getFailures());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void installAndUninstallCannotTreatMissingPhysicalHoldersAsVirtualMenus(boolean universal) {
        var identity = bindStoredInventory(inventory, universal, false);
        when(inventory.getHolder(false)).thenReturn(null);
        when(inventory.getSize()).thenReturn(1);
        var cleanup = new ResourcePackModelExecutor(true, (key, before) -> {});
        assertFalse(cleanup.inspectInventory(inventory, report, identity));
        verify(inventory, never()).getItem(anyInt());
        assertEquals(1, report.getItemModelUnresolvedOwnerDeferrals());
        assertEquals(0, report.getInventories());
    }

    @ParameterizedTest
    @ValueSource(strings = {"unloaded", "replaced", "retired", "foreign"})
    void numericMenuContinuationStopsBeforeVisitingStaleRecords(String change) {
        var owner = new Location(Bukkit.getWorld("slice"), -16, 0, 16);
        owner.getChunk().load();
        var chunk = mock(SlimefunChunkData.class);
        when(chunk.getSchedulerAnchor()).thenReturn(owner);
        when(blocks.getChunkDataFromCache(owner)).thenReturn(chunk);
        when(scheduler.isOwnedByCurrentRegion(owner)).thenReturn(true);
        var records = new java.util.LinkedHashSet<SlimefunBlockData>();
        for (int i = 0; i < 5; i++) records.add(mock(SlimefunBlockData.class));
        when(chunk.getAllBlockData()).thenReturn(records);

        var service = mock(ResourcePackDoctorService.class);
        var executor = numericExecutor(true);
        when(service.deferredExecutor()).thenReturn(executor);
        var listener = new ResourcePackDoctorListener(mock(Slimefun.class), service);
        listener.onSlimefunChunkLoad(new SlimefunChunkDataLoadEvent(chunk));
        var task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runAtLater(eq(owner), task.capture(), eq(2L));
        task.getValue().run();
        verify(service, times(4)).repairReadyNumericMenu(any(), eq(executor), any());
        verify(scheduler).runAtLater(eq(owner), task.capture(), eq(1L));

        switch (change) {
            case "unloaded" -> owner.getChunk().unload();
            case "replaced" -> when(blocks.getChunkDataFromCache(owner)).thenReturn(mock(SlimefunChunkData.class));
            case "retired" -> when(chunk.getSchedulerAnchor()).thenReturn(null);
            case "foreign" -> when(scheduler.isOwnedByCurrentRegion(owner)).thenReturn(false);
            default -> throw new AssertionError(change);
        }
        task.getValue().run();
        verify(service, times(4)).repairReadyNumericMenu(any(), eq(executor), any());
        verify(chunk, never()).getChunk();
        if (change.equals("unloaded")) assertFalse(owner.getWorld().isChunkLoaded(-1, 1));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void deferredCleanupDoesNotSnapshotProtectedOrForeignStock(boolean owned) {
        bindStoredInventory(inventory, false, false);
        var stored = new Location(Bukkit.getWorld("slice"), 8, 60, 8);
        var data = blocks.getBlockDataFromCache(stored);
        when(data.getLocation()).thenReturn(stored);
        var chunk = mock(SlimefunChunkData.class);
        when(chunk.getSchedulerAnchor()).thenReturn(stored);
        when(blocks.getChunkDataFromCache(stored)).thenReturn(chunk);
        when(chunk.getAllBlockData()).thenReturn(Set.of(data));
        when(scheduler.isOwnedByCurrentRegion(location)).thenReturn(owned);
        when(markers.has(new NamespacedKey("quickshop", "chest_shop"))).thenReturn(true);
        when(inventory.getSize()).thenReturn(1);
        when(blocks.saveBlockInventoryAsync(data)).thenReturn(CompletableFuture.completedFuture(null));
        var service = mock(ResourcePackDoctorService.class);
        var cleanup = new ResourcePackModelExecutor(true, (key, before) -> {});
        when(service.deferredExecutor()).thenReturn(cleanup);

        var listener = new ResourcePackDoctorListener(mock(Slimefun.class), service);
        listener.onSlimefunChunkLoad(new SlimefunChunkDataLoadEvent(chunk));
        var task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runAtLater(any(Location.class), task.capture(), eq(2L));
        task.getValue().run();

        // Both save paths synchronously snapshot getMenuContents() before queueing persistence.
        verify(blocks, never()).saveBlockInventoryAsync(data);
        verify(blocks, never()).saveCurrentBlockInventoryAsync(data);
        verify(blocks, never()).saveCurrentBlockInventoryAsync(any(), any(), any());
        if (owned) {
            verify(markers).has(new NamespacedKey("quickshop", "chest_shop"));
        } else {
            verify(inventory, never()).getHolder(false);
        }
        verify(inventory, never()).getHolder();
        verify(inventory, never()).getItem(anyInt());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void adoptedPhysicalMenuCannotContinueAfterShopMarkerAppears(boolean universal) {
        when(inventory.getHolder()).thenReturn(chest);
        when(inventory.getSize()).thenReturn(2);
        var key = new NamespacedKey("quickshop-hikari", "chest_shop_owner");
        when(inventory.getItem(0)).thenAnswer(call -> {
            when(markers.has(key)).thenReturn(true, false);
            return null;
        });
        var identity = bindStoredInventory(inventory, universal, false);
        assertFalse(numericExecutor(true).inspectInventory(inventory, report, identity));
        verify(inventory).getItem(0);
        verify(inventory, never()).getItem(1);
        assertEquals(1, report.getItemModelReadinessDeferrals() + report.getItemModelUnresolvedOwnerDeferrals());
        assertEquals(0, report.getFailures());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void ordinaryVirtualMenuRemainsEligibleWithItsStoredIdentity(boolean universal) {
        var virtual = mock(Inventory.class);
        when(virtual.getSize()).thenReturn(1);
        var identity = bindStoredInventory(virtual, universal, false);
        assertFalse(numericExecutor(true).inspectInventory(virtual, report, identity));
        verify(virtual).getItem(0);
        assertEquals(1, report.getInventories());
        assertEquals(0, report.getFailures());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void cargoShortcutCannotClaimCombinedOrPhysicalStock(boolean combined) {
        var backing = combined ? mock(DoubleChestInventory.class) : inventory;
        if (!combined) {
            when(backing.getHolder()).thenReturn(chest);
            when(markers.has(new NamespacedKey("quickshop-hikari", "chest_shop")))
                    .thenReturn(true);
        }
        when(backing.getSize()).thenReturn(54);
        var identity = bindStoredInventory(backing, false, true);
        assertFalse(numericExecutor(true).inspectInventory(backing, report, identity));
        verify(backing, never()).getItem(anyInt());
        assertEquals(0, report.getInventories());
        assertEquals(0, report.getFailures());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 20, 21, 28, 29, 30, 37, 38, 39})
    void earlierFilterRepairCannotAuthorizeSavingARetiredCargoMenu(int retirementSlot) {
        var virtual = mock(Inventory.class);
        when(virtual.getSize()).thenReturn(54);
        var identity = bindStoredInventory(virtual, false, true);
        var data = blocks.getBlockDataFromCache(new Location(Bukkit.getWorld("slice"), 8, 60, 8));
        var menu = data.getBlockMenu();
        var locked = new AtomicBoolean();
        // Even a transient loss of ownership retires this visit.
        when(menu.locked()).thenAnswer(call -> locked.getAndSet(false));
        when(virtual.getItem(anyInt())).thenAnswer(call -> {
            locked.set(call.<Integer>getArgument(0) == retirementSlot);
            return null;
        });
        var executor = spy(numericExecutor(true));
        // The first slot already completed. Exercise the real owner checks on all later slots.
        doReturn(true).when(executor).inspectOwnedNumericStack(any(), any(), any(), any(), eq(identity + ":19"));

        boolean save = executor.inspectInventory(virtual, report, identity);
        assertEquals(retirementSlot < 0, save);
        verify(virtual).getItem(20);
        verify(virtual, times(retirementSlot < 0 || retirementSlot == 39 ? 1 : 0))
                .getItem(39);
        assertEquals(retirementSlot < 0 ? 0 : 1, report.getItemModelUnresolvedOwnerDeferrals());
        assertEquals(0, report.getFailures());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cachedMenuWithRetiredPersistenceCannotExposeStockOrFilters(boolean cargo) {
        var virtual = mock(Inventory.class);
        when(virtual.getSize()).thenReturn(54);
        var identity = bindStoredInventory(virtual, false, cargo);
        var data = blocks.getBlockDataFromCache(new Location(Bukkit.getWorld("slice"), 8, 60, 8));
        when(blocks.isCurrentDoctorInventoryOwner(data)).thenReturn(false);

        assertFalse(numericExecutor(true).inspectInventory(virtual, report, identity));
        verify(virtual, never()).getItem(anyInt());
        assertEquals(1, report.getItemModelUnresolvedOwnerDeferrals());
        assertEquals(0, report.getItemModelRepairs());
    }

    @Test
    void genuineVirtualCargoFilterStillInspectsOnlyItsNineSlots() {
        var virtual = mock(Inventory.class);
        when(virtual.getSize()).thenReturn(54);
        var identity = bindStoredInventory(virtual, false, true);
        assertFalse(numericExecutor(true).inspectInventory(virtual, report, identity));
        for (int slot : new int[] {19, 20, 21, 28, 29, 30, 37, 38, 39}) {
            verify(virtual).getItem(slot);
        }
        verify(virtual, times(9)).getItem(anyInt());
        assertEquals(1, report.getInventories());
        assertEquals(0, report.getFailures());
    }

    @ParameterizedTest
    @ValueSource(strings = {"6.3.0.3", "6.3.0.4", "6.3.0.5"})
    void reviewedQuickShopRequiresAnEnabledProviderAndPrimaryThreadOutsideFolia(String version) {
        Plugin provider = mock(Plugin.class, RETURNS_DEEP_STUBS);
        when(provider.getPluginMeta().getVersion()).thenReturn(version);
        assertFalse(QuickShopNumericStockGuard.qualifiedLookup(provider));
        when(provider.isEnabled()).thenReturn(true);
        assertTrue(Bukkit.isPrimaryThread());
        assertTrue(QuickShopNumericStockGuard.qualifiedLookup(provider));
        when(scheduler.isFolia()).thenReturn(true);
        assertFalse(QuickShopNumericStockGuard.qualifiedLookup(provider));
    }

    @Test
    void persistentShopMarkerAndUnavailableProviderStillDeferStock() {
        var key = new NamespacedKey("quickshop-hikari", "chest_shop_owner");
        when(markers.has(key)).thenReturn(true);
        assertFalse(allowed());
        when(markers.has(key)).thenReturn(false);
        var provider = MockBukkit.createMockPlugin("QuickShop-Hikari");
        Bukkit.getPluginManager().disablePlugin(provider);
        assertFalse(allowed());
        assertEquals(
                1L,
                report.getItemModelReadinessDeferralCounts()
                        .get("QuickShop managed stock: coordinated sale-template migration required"));
        assertEquals(1L, report.getItemModelReadinessDeferralCounts().get("QuickShop stock ownership unresolved"));
        verifyNoInteractions(blocks);
    }

    @Test
    void changedStorageGuardsAndUnreadyOrUnknownMachineOwnersCannotBeBypassed() {
        assertTrue(allowed());
        clearInvocations(blocks);
        when(blocks.isInventoryMutationBlocked(location)).thenReturn(true);
        assertFalse(allowed());
        verify(blocks, never()).getBlockDataFromCache(location);
        when(blocks.isInventoryMutationBlocked(location)).thenReturn(false);
        var data = mock(SlimefunBlockData.class);
        when(blocks.getBlockDataFromCache(location)).thenReturn(data);
        assertFalse(allowed());
        when(blocks.isCurrentDoctorInventoryOwner(data)).thenReturn(true);
        when(data.getSfId()).thenReturn("");
        assertFalse(allowed());
        assertEquals(3L, report.getItemModelUnresolvedOwnerDeferrals());
        verify(inventory, never()).getItem(anyInt());
    }
}
