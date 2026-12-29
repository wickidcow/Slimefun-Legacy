package io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.ComparisonResult;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.MatchContext;
import io.github.thebusybiscuit.slimefun4.core.services.CustomItemDataService;
import io.github.thebusybiscuit.slimefun4.core.services.ItemStackService;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockito.MockedStatic;

class TestSmelteryInputs {
    private MockedStatic<Slimefun> slimefun;
    private Inventory inv;

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
        slimefun = mockStatic(Slimefun.class);
        var stacks = mock(ItemStackService.class);
        var itemData = mock(CustomItemDataService.class);
        slimefun.when(Slimefun::getItemDataService).thenReturn(itemData);
        slimefun.when(Slimefun::getItemStackService).thenReturn(stacks);
        when(stacks.matches(any(), any(), eq(MatchContext.GENERIC))).thenReturn(ComparisonResult.NOT_HANDLED);
        inv = Bukkit.createInventory(null, InventoryType.DISPENSER);
    }

    @AfterEach
    void tearDown() {
        slimefun.close();
        MockBukkit.unmock();
    }

    @Test
    void fullSmoothStoneGeneratorGridFreesSpaceWithoutChangingLiveSlots() {
        // SMG uses four stone, two steel, two bars and the broken generator.
        var stone = new ItemStack(Material.SMOOTH_STONE);
        var steel = new ItemStack(Material.IRON_INGOT);
        var bars = new ItemStack(Material.IRON_BARS);
        var broken = new ItemStack(Material.DISPENSER);
        ItemStack[] recipe = {stone, steel, stone, bars, broken, bars, stone, steel, stone};
        for (int i = 0; i < recipe.length; i++) {
            inv.setItem(i, recipe[i].clone());
        }
        assertEquals(-1, inv.firstEmpty());
        var preview = AbstractSmeltery.previewConsumption(inv, recipe);
        assertNotNull(preview);
        assertTrue(preview.isEmpty());
        assertArrayEquals(recipe, inv.getContents());
        assertTrue(AbstractSmeltery.consumeInputs(inv, recipe));
        assertTrue(inv.isEmpty());
    }

    @Test
    void splitAndRepeatedCostsAreReservedOnceAndUnrelatedSlotsRemain() {
        var cost = new ItemStack(Material.IRON_INGOT, 3);
        ItemStack[] recipe = {cost, cost};
        for (int slot = 1; slot <= 3; slot++) {
            inv.setItem(slot, new ItemStack(Material.IRON_INGOT, 2));
        }
        var extra = new ItemStack(Material.EMERALD, 17);
        inv.setItem(0, extra.clone());
        var preview = AbstractSmeltery.previewConsumption(inv, recipe);
        assertNotNull(preview);
        assertEquals(extra, preview.getItem(0));
        assertEquals(2, inv.getItem(1).getAmount());
        assertTrue(AbstractSmeltery.consumeInputs(inv, recipe));
        assertArrayEquals(preview.getContents(), inv.getContents());
        assertEquals(1, inv.firstEmpty());
        assertEquals(3, cost.getAmount());
    }

    @Test
    void losingAnIngredientAfterPreviewCannotPartiallyConsumeOrPayTwice() {
        var iron = new ItemStack(Material.IRON_INGOT);
        ItemStack[] recipe = {iron, iron};
        inv.setItem(0, new ItemStack(Material.IRON_INGOT, 2));
        assertNotNull(AbstractSmeltery.previewConsumption(inv, recipe));
        inv.setItem(0, iron.clone());
        assertFalse(AbstractSmeltery.consumeInputs(inv, recipe));
        assertNull(AbstractSmeltery.previewConsumption(inv, recipe));
        assertEquals(iron, inv.getItem(0));
        assertFalse(AbstractSmeltery.consumeInputs(inv, new ItemStack[9]));
    }

    @Test
    void unrepresentableBucketReturnCannotPartiallyConsumeEarlierSlots() {
        var stone = new ItemStack(Material.STONE);
        var water = new ItemStack(Material.WATER_BUCKET, 2);
        inv.setItem(0, stone.clone());
        inv.setItem(1, water.clone());
        ItemStack[] recipe = {stone, new ItemStack(Material.WATER_BUCKET)};
        assertNull(AbstractSmeltery.previewConsumption(inv, recipe));
        assertFalse(AbstractSmeltery.consumeInputs(inv, recipe));
        assertEquals(stone, inv.getItem(0));
        assertEquals(water, inv.getItem(1));
    }

    @Test
    void returnedBucketAndPartiallyConsumedStacksStillOccupySlots() {
        var water = new ItemStack(Material.WATER_BUCKET);
        var stone = new ItemStack(Material.STONE);
        ItemStack[] recipe = {water, stone};
        inv.setItem(0, water.clone());
        for (int i = 1; i < 9; i++) inv.setItem(i, new ItemStack(Material.STONE, 2));
        var preview = AbstractSmeltery.previewConsumption(inv, recipe);
        assertNotNull(preview);
        assertEquals(-1, preview.firstEmpty());
        assertEquals(new ItemStack(Material.BUCKET), preview.getItem(0));
        assertEquals(water, inv.getItem(0));
        assertEquals(stone, preview.getItem(1));
        assertTrue(AbstractSmeltery.consumeInputs(inv, recipe));
        assertArrayEquals(preview.getContents(), inv.getContents());
    }
}
