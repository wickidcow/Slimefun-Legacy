package io.github.thebusybiscuit.slimefun4.implementation.setup;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class SeasonalRecipeTest {
    @Test
    void applePiesHaveDistinctGridsAtTheSameCost() {
        MockBukkit.mock();
        try {
            ItemStack sugar = new ItemStack(Material.SUGAR);
            ItemStack apple = new ItemStack(Material.APPLE);
            ItemStack egg = new ItemStack(Material.EGG);
            assertArrayEquals(
                    new ItemStack[] {sugar, apple, egg, null, null, null, null, null, null},
                    SlimefunItemSetup.christmasApplePieRecipe());
            assertArrayEquals(
                    new ItemStack[] {sugar, null, null, apple, null, null, egg, null, null},
                    SlimefunItemSetup.easterApplePieRecipe());
        } finally {
            MockBukkit.unmock();
        }
    }
}
