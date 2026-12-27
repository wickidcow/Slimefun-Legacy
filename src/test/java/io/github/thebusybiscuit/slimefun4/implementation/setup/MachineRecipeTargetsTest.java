package io.github.thebusybiscuit.slimefun4.implementation.setup;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.services.CustomTextureService;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.AContainer;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

class MachineRecipeTargetsTest {
    @Test
    void targetsAreLocalOrderedAndApplyEachTiersSpeed(@TempDir Path directory) throws Exception {
        try (var fixture = new InventoryReadTestPlugin(MockBukkit.mock())) {
            var config = CustomTextureService.class.getDeclaredField("config");
            config.setAccessible(true);
            config.set(
                    Slimefun.getItemTextureService(),
                    new Config(directory.resolve("models.yml").toFile(), new YamlConfiguration()));
            var calls = new ArrayList<String>();
            var slow = new Machine("SLOW", "ELECTRIC_SMELTERY", 1, calls);
            var grinder = new Machine("GRINDER", "ELECTRIC_ORE_GRINDER", 1, calls);
            var fast = new Machine("FAST", "ELECTRIC_SMELTERY", 4, calls);
            var targets = new PostSetup.MachineRecipeTargets(List.of(slow, grinder, fast));
            ItemStack[] input = {new ItemStack(Material.COBBLESTONE, 8)};
            ItemStack[] output = {new ItemStack(Material.SAND, 2)};
            targets.register("MISSING", 1, input, output);
            targets.register("ELECTRIC_SMELTERY", 12, input, output);
            assertEquals(List.of("SLOW", "FAST"), calls);
            var first = slow.getMachineRecipes().getFirst();
            var second = fast.getMachineRecipes().getFirst();
            assertNotSame(first, second);
            assertEquals(24, first.getTicks());
            assertEquals(6, second.getTicks());
            assertSame(input, first.getInput());
            assertSame(output, second.getOutput());
            assertEquals(8, input[0].getAmount());
            assertEquals(2, output[0].getAmount());
            assertTrue(grinder.getMachineRecipes().isEmpty());

            ItemStack[] longer = {input[0], new ItemStack(Material.COAL)};
            targets.register("ELECTRIC_SMELTERY", 12, input, longer);
            targets.register("ELECTRIC_SMELTERY", 12, longer, output);
            targets.register("ELECTRIC_ORE_GRINDER", 4, input, output);
            targets.register("ELECTRIC_ORE_GRINDER", 4, longer, output);
            targets.sortSmelteryRecipes();
            assertSame(longer, slow.getMachineRecipes().getFirst().getInput());
            assertSame(first, slow.getMachineRecipes().get(1));
            assertSame(second, fast.getMachineRecipes().get(1));
            assertSame(input, grinder.getMachineRecipes().getFirst().getInput());
            assertEquals(1, slow.lookups);
            assertEquals(1, grinder.lookups);
            assertEquals(1, fast.lookups);

            calls.clear();
            new PostSetup.MachineRecipeTargets(List.of(fast)).register("ELECTRIC_SMELTERY", 12, input, output);
            assertEquals(List.of("FAST"), calls);
        } finally {
            MockBukkit.unmock();
        }
    }

    private static final class Machine extends AContainer {
        private final String identifier;
        private final List<String> calls;
        private int lookups;

        Machine(String id, String identifier, int speed, List<String> calls) {
            super(
                    new ItemGroup(new NamespacedKey("slimefun", "machine_test"), new ItemStack(Material.CHEST)),
                    new SlimefunItemStack(id, Material.CHEST, id),
                    RecipeType.ENHANCED_CRAFTING_TABLE,
                    new ItemStack[9]);
            this.identifier = identifier;
            this.calls = calls;
            setProcessingSpeed(speed);
        }

        @Override
        public void registerRecipe(int seconds, ItemStack[] input, ItemStack[] output) {
            calls.add(getId());
            super.registerRecipe(seconds, input, output);
        }

        @Override
        public String getMachineIdentifier() {
            lookups++;
            return identifier;
        }

        @Override
        public ItemStack getProgressBar() {
            return new ItemStack(Material.FLINT);
        }

        @Override
        public void createPreset(SlimefunItem item, String title, Consumer<BlockMenuPreset> setup) {
            // This test exercises recipe registration without opening a block menu.
        }
    }
}
