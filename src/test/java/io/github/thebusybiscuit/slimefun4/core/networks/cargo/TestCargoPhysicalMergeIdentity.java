package io.github.thebusybiscuit.slimefun4.core.networks.cargo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.exceptions.TagMisconfigurationException;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.ComparisonResult;
import io.github.thebusybiscuit.slimefun4.core.services.PhysicalStackIdentityFixture;
import io.github.thebusybiscuit.slimefun4.utils.itemstack.ItemStackWrapper;
import io.github.thebusybiscuit.slimefun4.utils.tags.SlimefunTag;
import java.util.HashMap;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

/** Calls the actual Cargo insertion path with real inventories and a controlled storage-menu lookup. */
class TestCargoPhysicalMergeIdentity {
    private PhysicalStackIdentityFixture fixture;
    private Block node;
    private Block target;
    private AbstractItemNetwork network;

    @BeforeEach
    void setup() throws TagMisconfigurationException {
        fixture = new PhysicalStackIdentityFixture();
        SlimefunTag.CARGO_SUPPORTED_STORAGE_BLOCKS.reload();
        var world = fixture.server.addSimpleWorld("physical-cargo");
        world.loadChunk(0, 0);
        node = world.getBlockAt(1, 70, 0);
        target = world.getBlockAt(0, 70, 0);
        target.setType(Material.CHEST);
        assertTrue(CargoUtils.hasInventory(target));
        assertTrue(world.isChunkLoaded(0, 0));
        network = mock(AbstractItemNetwork.class);
        ItemFilter filter = mock(ItemFilter.class);
        when(filter.test(any(ItemStack.class))).thenReturn(true);
        when(network.getItemFilter(node)).thenReturn(filter);
    }

    @AfterEach
    void close() {
        if (fixture != null) fixture.close();
    }

    @ParameterizedTest
    @CsvSource({
        "name,true",
        "name,false",
        "lore,true",
        "lore,false",
        "owner-value,true",
        "owner-value,false",
        "owner-type,true",
        "owner-type,false",
        "model,true",
        "model,false"
    })
    void cargoDoesNotAssimilateFreshItemsIntoDistinctMetadata(String difference, boolean menuTarget) {
        ItemStack existing = fixture.different(difference, 3);
        ItemStack incoming = fixture.item(5);
        BlockMenu menu = menuTarget ? menu() : null;
        Inventory inventory = inventory(menu, existing);
        try (MockedStatic<StorageCacheUtils> storage = mockStatic(StorageCacheUtils.class)) {
            storage.when(() -> StorageCacheUtils.getMenu(target.getLocation())).thenReturn(menu);
            for (boolean smartFill : new boolean[] {false, true}) {
                ItemStack transfer = incoming.clone();
                ItemStack remainder = CargoUtils.insert(
                        network, new HashMap<>(), node, target, smartFill, transfer, ItemStackWrapper.wrap(transfer));
                assertEquals(incoming, remainder);
                assertEquals(existing, inventory.getItem(0), "The existing three must not absorb the five outputs");
                assertEquals(incoming, transfer);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void matchingCargoStillTransfersTheExactAvailableSpace(boolean menuTarget) {
        BlockMenu menu = menuTarget ? menu() : null;
        Inventory inventory = inventory(menu, fixture.item(62));
        ItemStack transfer = fixture.item(5);
        try (MockedStatic<StorageCacheUtils> storage = mockStatic(StorageCacheUtils.class)) {
            storage.when(() -> StorageCacheUtils.getMenu(target.getLocation())).thenReturn(menu);
            ItemStack remainder = CargoUtils.insert(
                    network, new HashMap<>(), node, target, false, transfer, ItemStackWrapper.wrap(transfer));
            assertEquals(fixture.item(3), remainder);
            assertEquals(fixture.item(64), inventory.getItem(0));
        }
    }

    @ParameterizedTest
    @CsvSource({"MATCH,true", "MATCH,false", "NO_MATCH,true", "NO_MATCH,false", "NOT_HANDLED,true", "NOT_HANDLED,false"
    })
    void cargoPreservesVirtualComparisonDecisions(ComparisonResult comparison, boolean menuTarget) {
        fixture.virtualComparison(comparison);
        ItemStack existing =
                comparison == ComparisonResult.NO_MATCH ? fixture.item(3) : fixture.different("owner-type", 3);
        ItemStack transfer = fixture.item(5);
        BlockMenu menu = menuTarget ? menu() : null;
        Inventory inventory = inventory(menu, existing);
        try (MockedStatic<StorageCacheUtils> storage = mockStatic(StorageCacheUtils.class)) {
            storage.when(() -> StorageCacheUtils.getMenu(target.getLocation())).thenReturn(menu);
            ItemStack remainder = CargoUtils.insert(
                    network, new HashMap<>(), node, target, false, transfer, ItemStackWrapper.wrap(transfer));
            if (comparison == ComparisonResult.MATCH) {
                assertNull(remainder);
                ItemStack expected = existing.clone();
                expected.setAmount(8);
                assertEquals(expected, inventory.getItem(0));
            } else {
                assertEquals(fixture.item(5), remainder);
                assertEquals(existing, inventory.getItem(0));
            }
        }
    }

    private Inventory inventory(BlockMenu menu, ItemStack existing) {
        Inventory inventory = menu == null ? ((Chest) target.getState(false)).getInventory() : menu.toInventory();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, new ItemStack(Material.BEDROCK, 64));
        }
        inventory.setItem(0, existing.clone());
        if (menu == null) {
            assertSame(
                    inventory,
                    CargoUtils.getLiveInventory(new HashMap<>(), target),
                    "The fixture must reach the actual live vanilla insertion path");
        }
        return inventory;
    }

    private BlockMenu menu() {
        return new BlockMenu(new TestPreset(), target.getLocation(), fixture.server.createInventory(null, 18));
    }

    private static final class TestPreset extends BlockMenuPreset {
        private TestPreset() {
            super("TEST_CARGO_PHYSICAL_IDENTITY", "Cargo physical identity");
        }

        @Override
        public void init() {
            setSize(18);
        }

        @Override
        public boolean canOpen(Block block, Player player) {
            return true;
        }

        @Override
        public int[] getSlotsAccessedByItemTransport(ItemTransportFlow flow) {
            return new int[] {0};
        }
    }
}
