package io.github.thebusybiscuit.slimefun4.api.items;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.multiblocks.MultiBlockMachine;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class RecipeRegistrationTest {
    private InventoryReadTestPlugin fixture;
    private ItemGroup group;
    private SlimefunItemStack source;

    @BeforeEach
    void setUp() {
        fixture = new InventoryReadTestPlugin(MockBukkit.mock());
        group = new ItemGroup(new NamespacedKey("test", "items"), new ItemStack(Material.PAPER));
        source = new SlimefunItemStack("REGISTRATION_TEST", Material.DIAMOND, meta -> {});
    }

    @AfterEach
    void tearDown() {
        if (fixture != null) fixture.close();
        MockBukkit.unmock();
    }

    @Test
    void registrationChecksLiveMachinesAndKeepsRecipeCopiesIndependent() {
        var type = new RecipeType(new ItemStack(Material.STONE), "TEST_MACHINE");
        var grid = new ItemStack[9];
        var item = new SlimefunItem(group, source, type, grid);
        item.setHidden(true);
        assertTrue(RecipeType.isDisplayOnly(type));
        item.load();
        var machine =
                new MultiBlockMachine(
                        group,
                        new SlimefunItemStack("TEST_MACHINE", Material.FURNACE, meta -> {}),
                        new ItemStack[9],
                        BlockFace.SELF) {
                    @Override
                    public void onInteract(Player player, Block block) {}
                };
        var ids = Slimefun.getRegistry().getSlimefunItemIds();
        ids.put(machine.getId(), machine);
        assertFalse(RecipeType.isDisplayOnly(type));
        item.load();
        item.load();
        var registered = machine.getRecipes();
        assertEquals(4, registered.size());
        assertSame(grid, registered.get(0));
        assertNotSame(source, registered.get(1)[0]);
        registered.get(1)[0].setAmount(7);
        assertEquals(1, registered.get(3)[0].getAmount());
        assertEquals(1, source.getAmount());
        ids.remove(machine.getId());
        assertTrue(RecipeType.isDisplayOnly(type));
        item.load();
        assertEquals(4, registered.size());
    }

    @Test
    void customRecipeAndOutputHooksRemainOrderedWithoutAMachine() {
        var calls = new ArrayList<String>();
        var grid = new ItemStack[9];
        var type = new RecipeType(new ItemStack(Material.STONE), "") {
            @Override
            public void register(ItemStack[] input, ItemStack result) {
                assertSame(grid, input);
                calls.add("register");
                result.setAmount(8);
            }
        };
        var callback = new RecipeType(
                new NamespacedKey("test", "callback"), new ItemStack(Material.PAPER), (input, result) -> {
                    calls.add("accept");
                    assertNotSame(source, result);
                    assertEquals(source, result);
                });
        for (var next : List.of(RecipeType.NULL, type, callback)) {
            var item = new SlimefunItem(group, source, next, grid) {
                @Override
                public ItemStack getRecipeOutput() {
                    calls.add("output");
                    return super.getRecipeOutput();
                }
            };
            item.setHidden(true);
            item.load();
        }
        assertEquals(List.of("output", "output", "register", "output", "accept"), calls);
        assertEquals(1, source.getAmount());
    }

    @Test
    void customStackCloneHooksStillRunForImplicitAndExplicitOutputs() {
        var copies = new ArrayList<String>();
        var custom = new SlimefunItemStack("CUSTOM_STACK", Material.STONE, meta -> {}) {
            @Override
            public ItemStack clone() {
                copies.add(getItemId());
                return super.clone();
            }
        };
        copies.clear();
        for (var item : List.of(
                new SlimefunItem(group, custom, RecipeType.NULL, new ItemStack[9]),
                new SlimefunItem(group, source, RecipeType.NULL, new ItemStack[9], custom))) {
            item.setHidden(true);
            item.load();
        }
        assertEquals(List.of("CUSTOM_STACK", "CUSTOM_STACK"), copies);
    }

    @Test
    void onlyCompleteLocalBooleanSettingsQualify() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString("""
                TOOL:
                  enabled: false
                  can-be-used-in-workbenches: true
                  hide-in-guide: false
                  allow-enchanting: true
                  allow-disenchanting: false # keep
                """);
        String before = yaml.saveToString();
        assertEquals(
                new SlimefunItem.RegistrationFlags(false, true, false, true, false),
                SlimefunItem.RegistrationFlags.read(yaml, "TOOL"));
        assertEquals(before, yaml.saveToString());
        yaml.set("TOOL.enabled", true);
        assertTrue(SlimefunItem.RegistrationFlags.read(yaml, "TOOL").enabled());
        yaml.set("TOOL.enabled", "true");
        assertNull(SlimefunItem.RegistrationFlags.read(yaml, "TOOL"));
        yaml.set("TOOL.enabled", null);
        assertNull(SlimefunItem.RegistrationFlags.read(yaml, "TOOL"));
        assertNull(SlimefunItem.RegistrationFlags.read(yaml, "NEW"));
        yaml.set("TOOL.enabled", true);
        yaml.options().pathSeparator('/');
        assertNull(SlimefunItem.RegistrationFlags.read(yaml, "TOOL"));
        yaml.options().pathSeparator('.');
        yaml.addDefault("TOOL.enabled", false);
        assertNull(SlimefunItem.RegistrationFlags.read(yaml, "TOOL"));
    }
}
