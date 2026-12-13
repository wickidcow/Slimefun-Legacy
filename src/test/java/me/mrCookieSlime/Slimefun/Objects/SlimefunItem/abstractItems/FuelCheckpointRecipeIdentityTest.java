package me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems;

import static org.junit.jupiter.api.Assertions.*;

import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelOperation;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class FuelCheckpointRecipeIdentityTest {
    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void nativeBucketReturnAndExplicitResultUseTheSameResolutionAsNormalBurn() {
        var lava = new ItemStack(Material.LAVA_BUCKET);
        var bucket = new ItemStack(Material.BUCKET);
        var bottle = new ItemStack(Material.GLASS_BOTTLE);
        var fallback = new MachineFuel(20, lava);
        var registry = List.of(fallback);
        assertTrue(AGenerator.matchesRegisteredCheckpointRecipe(
                registry, new FuelOperation(lava, bucket, 40), AGenerator::getFuelResult));
        assertFalse(AGenerator.matchesRegisteredCheckpointRecipe(
                registry, new FuelOperation(lava, null, 40), AGenerator::getFuelResult));
        assertFalse(AGenerator.matchesRegisteredCheckpointRecipe(
                registry, new FuelOperation(lava, bottle, 40), AGenerator::getFuelResult));
        var explicit = new MachineFuel(20, lava, bottle);
        assertTrue(AGenerator.matchesRegisteredCheckpointRecipe(
                List.of(explicit), new FuelOperation(lava, bottle, 40), AGenerator::getFuelResult));
        assertFalse(AGenerator.matchesRegisteredCheckpointRecipe(
                List.of(explicit), new FuelOperation(lava, bucket, 40), AGenerator::getFuelResult));
    }

    @Test
    void rejectsChangedAmountDurationMetadataAndProgress() {
        var coal = new ItemStack(Material.COAL);
        var key = new NamespacedKey("fuel", "typed");
        var tagged = coal.clone();
        var meta = tagged.getItemMeta();
        meta.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, 1);
        tagged.setItemMeta(meta);
        var different = tagged.clone();
        meta = different.getItemMeta();
        meta.getPersistentDataContainer().set(key, PersistentDataType.LONG, 1L);
        different.setItemMeta(meta);
        var fuel = new MachineFuel(20, tagged);
        var registry = List.of(fuel);
        assertTrue(AGenerator.matchesRegisteredCheckpointRecipe(
                registry, new FuelOperation(tagged, null, 40), MachineFuel::getOutput));
        assertFalse(AGenerator.matchesRegisteredCheckpointRecipe(
                registry, new FuelOperation(different, null, 40), MachineFuel::getOutput));
        var doubled = tagged.clone();
        doubled.setAmount(2);
        assertFalse(AGenerator.matchesRegisteredCheckpointRecipe(
                registry, new FuelOperation(doubled, null, 40), MachineFuel::getOutput));
        assertFalse(AGenerator.matchesRegisteredCheckpointRecipe(
                registry, new FuelOperation(tagged, null, 39), MachineFuel::getOutput));
        var started = new FuelOperation(tagged, null, 40);
        started.addProgress(1);
        assertFalse(AGenerator.matchesRegisteredCheckpointRecipe(registry, started, MachineFuel::getOutput));
    }

    @Test
    void rejectsAmbiguousRemovedAndUnsupportedRecipes() {
        var coal = new ItemStack(Material.COAL);
        var recipe = new FuelOperation(coal, null, 40);
        var fuel = new MachineFuel(20, coal);
        var duplicate = new MachineFuel(20, coal.clone());
        var custom = new MachineFuel(20, coal) {};
        assertFalse(AGenerator.matchesRegisteredCheckpointRecipe(
                List.of(fuel, duplicate), recipe, MachineFuel::getOutput));
        assertFalse(AGenerator.matchesRegisteredCheckpointRecipe(
                List.of(), recipe, MachineFuel::getOutput));
        assertFalse(AGenerator.matchesRegisteredCheckpointRecipe(
                List.of(custom), recipe, MachineFuel::getOutput));
        assertFalse(AGenerator.matchesRegisteredCheckpointRecipe(
                List.of(fuel), new FuelOperation(coal, null, 40) {}, MachineFuel::getOutput));
    }
}
