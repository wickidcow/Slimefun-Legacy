package io.github.thebusybiscuit.slimefun4.implementation.items.autocrafters;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class AutoCrafterGridTest {
    @Test
    void neverCraftsOnlyTheFirstNineSlotsOfALargerRecipe() {
        try (var fixture = new InventoryReadTestPlugin(MockBukkit.mock())) {
            SlimefunItem item = mock(SlimefunItem.class);
            var table = RecipeType.ENHANCED_CRAFTING_TABLE;
            when(item.getRecipeType()).thenReturn(table);
            when(item.getRecipeOutput()).thenReturn(new ItemStack(Material.ANVIL));
            for (int size : new int[] {0, 8, 16, 36}) {
                when(item.getRecipe()).thenReturn(new ItemStack[size]);
                assertNull(AbstractRecipe.of(item, table));
            }
            var grid = new ItemStack[9];
            grid[4] = new ItemStack(Material.IRON_INGOT);
            when(item.getRecipe()).thenReturn(grid);
            assertNotNull(AbstractRecipe.of(item, table));
            assertNull(AbstractRecipe.of(item, RecipeType.MAGIC_WORKBENCH));
        } finally {
            MockBukkit.unmock();
        }
    }
}
