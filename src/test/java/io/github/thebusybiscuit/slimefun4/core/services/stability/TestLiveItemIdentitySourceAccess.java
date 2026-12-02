package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Source;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.SourceLocationKey;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Target;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ChestMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootTable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TestLiveItemIdentitySourceAccess {

    private final List<Target> admitted = new ArrayList<>();
    private LiveItemIdentityMonitor monitor;
    private SlimefunScheduler scheduler;
    private BlockDataController controller;
    private LiveItemIdentitySourceAccess access;
    private World world;
    private Location location;
    private Block block;
    private Player player;
    private Inventory inventory;
    private InventoryOpenEvent event;

    @BeforeEach
    void setup() {
        monitor = mock(LiveItemIdentityMonitor.class);
        scheduler = mock(SlimefunScheduler.class);
        controller = mock(BlockDataController.class);
        access = new LiveItemIdentitySourceAccess(monitor, () -> scheduler, () -> controller);
        world = mock(World.class);
        location = new Location(world, 5, 64, 5);
        block = mock(Block.class);
        player = mock(Player.class);
        inventory = mock(Inventory.class);
        event = mock(InventoryOpenEvent.class);
        when(monitor.accepts(any(Source.class))).thenReturn(true);
        when(monitor.offer(any(Target.class))).thenAnswer(invocation -> {
            admitted.add(invocation.getArgument(0));
            return true;
        });
        when(scheduler.isOwnedByCurrentRegion(any(Entity.class))).thenReturn(true);
        when(scheduler.isOwnedByCurrentRegion(any(Location.class))).thenReturn(true);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(world.getBlockAt(5, 64, 5)).thenReturn(block);
        when(world.getBlockAt(any(Location.class))).thenReturn(block);
        when(event.getPlayer()).thenReturn(player);
        when(event.getInventory()).thenReturn(inventory);
        when(inventory.getSize()).thenReturn(27);
    }

    @Test
    void disabledAndCancelledDiscoveryDoesNotObtainHolderOrItemData() {
        when(monitor.accepts(any(Source.class))).thenReturn(false);
        access.opened(event);
        Item item = mock(Item.class);
        access.spawned(item);
        verify(inventory, never()).getHolder(anyBoolean());
        verifyNoInteractions(item, controller);
        assertTrue(admitted.isEmpty());

        when(monitor.accepts(any(Source.class))).thenReturn(true);
        when(event.isCancelled()).thenReturn(true);
        access.opened(event);
        verify(inventory, never()).getHolder(anyBoolean());
        assertTrue(admitted.isEmpty());
    }

    @Test
    void foreignPlayerOwnerIsRejectedBeforeInventoryMetadata() {
        when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(false);
        access.opened(event);
        verify(event, never()).getInventory();
        assertTrue(admitted.isEmpty());
    }

    @Test
    void playerOwnershipDoesNotSubstituteForContainerOwnership() {
        Chest chest = chest();
        when(scheduler.isOwnedByCurrentRegion(any(Location.class))).thenReturn(false);
        access.opened(event);
        assertTrue(admitted.isEmpty());
        verify(inventory, never()).getHolder(anyBoolean());
        verify(chest, never()).getBlockInventory();
        verify(chest, never()).getLootTable();
        verify(world, never()).isChunkLoaded(anyInt(), anyInt());
        verify(inventory, never()).getItem(anyInt());
    }

    @Test
    void unloadedAndLootBearingContainersNeverMaterializeTheirContents() {
        Chest chest = chest();
        when(world.isChunkLoaded(0, 0)).thenReturn(false);
        access.opened(event);
        verify(inventory, never()).getHolder(anyBoolean());
        verify(chest, never()).getBlockInventory();
        assertTrue(admitted.isEmpty());

        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(chest.getLootTable()).thenReturn(mock(LootTable.class));
        access.opened(event);
        verify(chest, never()).getBlockInventory();
        verify(chest, never()).getInventory();
        assertTrue(admitted.isEmpty());
    }

    @Test
    void singleChestUsesOnlyItsOwnPhysicalHalfAndRevalidatesBackingIdentity() {
        Chest chest = chest();
        access.opened(event);
        Target target = onlyTarget(Source.ACCESSED_CONTAINER);
        assertEquals(location, target.locationOwner());
        assertEquals(new SourceLocationKey(world, 5, 64, 5), target.identity());
        assertTrue(target.isCurrent());
        assertEquals(27, target.size());
        ItemStack stack = mock(ItemStack.class);
        when(inventory.getItem(2)).thenReturn(stack);
        assertSame(stack, target.item(2));
        verify(chest, never()).getInventory();
        verify(inventory, never()).setItem(anyInt(), any(ItemStack.class));

        Inventory replacement = mock(Inventory.class);
        when(chest.getBlockInventory()).thenReturn(replacement);
        assertFalse(target.isCurrent());
        verify(replacement, never()).getItem(anyInt());
        when(chest.getBlockInventory()).thenReturn(inventory);
        when(block.getType()).thenReturn(Material.AIR);
        assertFalse(target.isCurrent());
    }

    @Test
    void chunkUnloadAndNewLootTableInvalidateBeforeInventoryReads() {
        Chest chest = chest();
        access.opened(event);
        Target target = onlyTarget(Source.ACCESSED_CONTAINER);
        when(world.isChunkLoaded(0, 0)).thenReturn(false);
        assertFalse(target.isCurrent());
        verify(world, never()).getChunkAt(anyInt(), anyInt());
        verify(block, never()).getState(anyBoolean());

        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(chest.getLootTable()).thenReturn(mock(LootTable.class));
        assertFalse(target.isCurrent());
        verify(inventory, never()).getItem(anyInt());
    }

    @Test
    void freshNativeInventoryWrappersShareOnlyTheirCapturedPhysicalKey() {
        Chest chest = chest();
        access.opened(event);
        Object firstKey = onlyTarget(Source.ACCESSED_CONTAINER).identity();
        Inventory anotherWrapper = mock(Inventory.class);
        when(anotherWrapper.getLocation()).thenReturn(location.clone());
        when(anotherWrapper.getHolder(false)).thenReturn(chest);
        when(anotherWrapper.getSize()).thenReturn(27);
        when(chest.getBlockInventory()).thenReturn(anotherWrapper);
        when(event.getInventory()).thenReturn(anotherWrapper);
        access.opened(event);
        assertEquals(2, admitted.size());
        assertEquals(firstKey, admitted.get(1).identity());
        verify(anotherWrapper, never()).getItem(anyInt());
    }

    @Test
    void combinedDoubleChestsAndOwnerlessMenusAreExcluded() {
        DoubleChest doubleChest = mock(DoubleChest.class);
        when(inventory.getHolder(false)).thenReturn(doubleChest);
        access.opened(event);
        verifyNoInteractions(doubleChest);
        when(inventory.getHolder(false)).thenReturn(mock(ChestMenu.class));
        access.opened(event);
        assertTrue(admitted.isEmpty());
        verify(inventory, never()).getItem(anyInt());
        verifyNoInteractions(controller);
    }

    @Test
    void droppedEntityDiscoveryCapturesOnlyReferenceUntilOwnedCallback() {
        Item item = mock(Item.class);
        access.spawned(item);
        Target target = onlyTarget(Source.DROPPED_ITEM);
        assertSame(item, target.entityOwner());
        assertSame(item, target.identity());
        verifyNoInteractions(item);
        assertEquals(1, target.size());
        when(item.isValid()).thenReturn(true);
        assertTrue(target.isCurrent());
        ItemStack stack = mock(ItemStack.class);
        when(item.getItemStack()).thenReturn(stack);
        assertSame(stack, target.item(0));
        assertThrows(IndexOutOfBoundsException.class, () -> target.item(1));
        when(item.isValid()).thenReturn(false);
        assertFalse(target.isCurrent());
        verify(item, never()).setItemStack(any(ItemStack.class));
        verifyNoInteractions(controller);
    }

    @Test
    void machineAdmissionRequiresAlreadyLoadedExactCacheAndBackingInventory() {
        Machine fixture = machine();
        when(fixture.data().isDataLoaded()).thenReturn(false);
        access.opened(event);
        assertTrue(admitted.isEmpty());
        verify(inventory, never()).getItem(anyInt());
        when(fixture.data().isDataLoaded()).thenReturn(true);
        when(fixture.data().isPendingRemove()).thenReturn(true);
        access.opened(event);
        assertTrue(admitted.isEmpty());
        when(fixture.data().isPendingRemove()).thenReturn(false);
        when(controller.isInventoryMutationBlocked(location)).thenReturn(true);
        access.opened(event);
        assertTrue(admitted.isEmpty());
        when(controller.isInventoryMutationBlocked(location)).thenReturn(false);
        when(fixture.menu().toInventory()).thenReturn(mock(Inventory.class));
        access.opened(event);
        assertTrue(admitted.isEmpty());
        verify(fixture.menu(), never()).getInventory();
        verify(controller, never()).saveBlockInventory(any(SlimefunBlockData.class));
        verify(controller, never()).saveBlockInventoryAsync(any(SlimefunBlockData.class));
    }

    @Test
    void realMachineAdapterExcludesUiSlotsAndRejectsReplacedOrChangingMenus() {
        Machine fixture = machine();
        access.opened(event);
        Target target = onlyTarget(Source.MACHINE_MENU);
        assertTrue(target.isCurrent());
        assertEquals(2, target.size());
        ItemStack first = mock(ItemStack.class);
        ItemStack second = mock(ItemStack.class);
        when(inventory.getItem(2)).thenReturn(first);
        when(inventory.getItem(6)).thenReturn(second);
        assertSame(first, target.item(0));
        assertSame(second, target.item(1));
        verify(inventory, never()).getItem(0);
        verify(fixture.menu(), never()).markDirty();
        verify(fixture.menu(), never()).save(any(Location.class));
        verify(controller, never()).saveBlockInventory(any(SlimefunBlockData.class));

        fixture.presetSlots().add(2);
        assertThrows(IllegalStateException.class, () -> target.item(0));
        when(controller.getBlockDataFromCache(location)).thenReturn(mock(SlimefunBlockData.class));
        assertFalse(target.isCurrent());
        when(controller.getBlockDataFromCache(location)).thenReturn(fixture.data());
        when(fixture.menu().toInventory()).thenReturn(mock(Inventory.class));
        assertFalse(target.isCurrent());
    }

    @Test
    void unknownPhysicalLayoutAndForeignMachineLocationAreNotAdmitted() {
        chest();
        when(inventory.getSize()).thenReturn(55);
        access.opened(event);
        assertTrue(admitted.isEmpty());
        Machine fixture = machine();
        when(scheduler.isOwnedByCurrentRegion(any(Location.class))).thenReturn(false);
        access.opened(event);
        assertTrue(admitted.isEmpty());
        verify(fixture.data(), never()).getBlockMenu();
    }

    private Chest chest() {
        Chest chest = mock(Chest.class);
        when(chest.getLocation()).thenReturn(location);
        when(chest.isPlaced()).thenReturn(true);
        when(chest.getType()).thenReturn(Material.CHEST);
        when(chest.getBlockInventory()).thenReturn(inventory);
        when(inventory.getHolder(false)).thenReturn(chest);
        when(inventory.getLocation()).thenReturn(location);
        when(block.getType()).thenReturn(Material.CHEST);
        when(block.getState(false)).thenReturn(chest);
        return chest;
    }

    private Machine machine() {
        BlockMenu menu = mock(BlockMenu.class);
        BlockMenuPreset preset = mock(BlockMenuPreset.class);
        SlimefunBlockData data = mock(SlimefunBlockData.class);
        Set<Integer> presetSlots = new HashSet<>(Set.of(0, 1, 3, 4, 5, 7, 8));
        when(inventory.getHolder(false)).thenReturn(menu);
        when(inventory.getLocation()).thenReturn(null);
        when(inventory.getSize()).thenReturn(9);
        when(menu.getLocation()).thenReturn(location);
        when(menu.toInventory()).thenReturn(inventory);
        when(menu.getPreset()).thenReturn(preset);
        when(preset.getPresetSlots()).thenReturn(presetSlots);
        when(controller.getBlockDataFromCache(location)).thenReturn(data);
        when(data.isDataLoaded()).thenReturn(true);
        when(data.getBlockMenu()).thenReturn(menu);
        return new Machine(menu, data, presetSlots);
    }

    private Target onlyTarget(Source source) {
        assertEquals(1, admitted.size());
        Target target = admitted.get(0);
        assertEquals(source, target.source());
        return target;
    }

    private record Machine(BlockMenu menu, SlimefunBlockData data, Set<Integer> presetSlots) {}
}
