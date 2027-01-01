package io.github.thebusybiscuit.slimefun4.core.networks.cargo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.exceptions.TagMisconfigurationException;
import io.github.thebusybiscuit.slimefun4.core.services.PhysicalStackIdentityFixture;
import io.github.thebusybiscuit.slimefun4.utils.itemstack.ItemStackWrapper;
import io.github.thebusybiscuit.slimefun4.utils.tags.SlimefunTag;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.FurnaceInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CargoRoutingWorkTest {
    private PhysicalStackIdentityFixture fixture;
    private Block node;
    private CargoNet network;

    @BeforeEach
    void setUp() {
        fixture = new PhysicalStackIdentityFixture();
        var world = fixture.server.addSimpleWorld("cargo-work");
        world.loadChunk(0, 0);
        node = world.getBlockAt(1, 70, 0);
        network = mock(CargoNet.class);
        when(network.getRegulator()).thenReturn(node.getLocation());
        ItemFilter filter = mock(ItemFilter.class);
        when(filter.test(any(ItemStack.class))).thenReturn(true);
        when(network.getItemFilter(node)).thenReturn(filter);
    }

    @AfterEach
    void close() {
        if (fixture != null) fixture.close();
    }

    @Test
    void onlyChannelsWithSnapshotDestinationsResolveTheirSources() {
        var absent = node.getLocation();
        var empty = node.getRelative(1, 0, 0).getLocation();
        var live = node.getRelative(2, 0, 0).getLocation();
        var outputs = new ArrayList<>(List.of(node.getRelative(3, 0, 0).getLocation()));
        var inputs = Map.of(absent, 0, empty, 1, live, 2);
        when(network.getAttachedBlock(live)).thenReturn(Optional.empty());

        var task = new CargoNetworkTask(network, inputs, Map.of(1, List.of(), 2, outputs));
        outputs.clear();
        task.run();

        verify(network, never()).getAttachedBlock(absent);
        verify(network, never()).getAttachedBlock(empty);
        verify(network).getAttachedBlock(live);
        new CargoNetworkTask(network, inputs, Map.of(0, List.of(live))).run();
        verify(network).getAttachedBlock(absent);
    }

    @Test
    void templateWithdrawalReadsOnlyTheFurnaceResultAndLeavesItsRemainder() {
        FurnaceInventory source = mock(FurnaceInventory.class);
        ItemStack result = fixture.item(12);
        when(source.getItem(2)).thenReturn(result);
        ItemStack request = fixture.item(5);
        assertSame(request, CargoUtils.withdrawFromVanillaInventory(network, node, request, source));
        assertEquals(fixture.item(7), result);
        verify(source, never()).getContents();
        verify(source, never()).getItem(0);
        verify(source, never()).getItem(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 53})
    void chestRoutesStopAtTheFirstUsableSlot(int slot) throws TagMisconfigurationException {
        SlimefunTag.CARGO_SUPPORTED_STORAGE_BLOCKS.reload();
        Block target = mock(Block.class);
        Chest chest = mock(Chest.class);
        Inventory inventory = mock(Inventory.class);
        when(target.getLocation()).thenReturn(node.getRelative(0, 0, 1).getLocation());
        when(target.getType()).thenReturn(Material.CHEST);
        when(target.getState(false)).thenReturn(chest);
        when(chest.getInventory()).thenReturn(inventory);
        when(inventory.getSize()).thenReturn(54);
        when(inventory.getType()).thenReturn(InventoryType.CHEST);
        when(inventory.getMaxStackSize()).thenReturn(64);
        ItemStack original = fixture.different("owner-type", 17);
        when(inventory.getItem(slot)).thenReturn(original);
        try (var storage = mockStatic(StorageCacheUtils.class)) {
            var withdrawn = CargoUtils.withdraw(network, new HashMap<>(), node, target);
            assertEquals(slot, withdrawn.getInt());
            assertEquals(original, withdrawn.getItem());
            verify(inventory).setItem(slot, null);
            when(inventory.getItem(slot)).thenReturn(null);
            for (int i = 0; i < slot; i++) {
                when(inventory.getItem(i)).thenReturn(new ItemStack(Material.STONE, 64));
            }
            assertNull(CargoUtils.insert(
                    network,
                    new HashMap<>(),
                    node,
                    target,
                    false,
                    withdrawn.getItem(),
                    ItemStackWrapper.wrap(withdrawn.getItem())));
            verify(inventory).setItem(slot, original);
            verify(inventory, never()).getContents();
            verify(inventory, never()).getItem(slot + 1);
        }
    }
}
