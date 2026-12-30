package io.github.thebusybiscuit.slimefun4.implementation.listeners.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.Crafter;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockbukkit.mockbukkit.MockBukkit;

class VanillaCrafterListenerTest {
    private final VanillaCrafterListener listener = mock(VanillaCrafterListener.class, CALLS_REAL_METHODS);

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @ParameterizedTest
    @CsvSource({"IRON_INGOT, TIN_INGOT", "IRON_BLOCK, AUTO_ANVIL", "IRON_PICKAXE, COBALT_PICKAXE"})
    void rechecksPreloadedSlotsIncludingMixedPylonRecipes(Material material, String id) {
        var block = mock(Block.class);
        var crafter = mock(Crafter.class);
        when(block.getState(false)).thenReturn(crafter);
        var grid = Bukkit.createInventory(null, 9);
        when(crafter.getInventory()).thenReturn(grid);
        var pylon = new ItemStack(Material.CLAY_BALL);
        pylon.editMeta(meta -> meta.getPersistentDataContainer()
                .set(
                        new NamespacedKey("rebar", "rebar_item_key"),
                        PersistentDataType.STRING,
                        "pylon:fluid_pipe_copper"));
        grid.setItem(0, pylon);
        grid.setItem(4, new ItemStack(material));
        var event = mock(CrafterCraftEvent.class);
        when(event.getBlock()).thenReturn(block);
        try (var items = mockStatic(SlimefunItem.class)) {
            // Neither vanilla ingredients nor Pylon's own ingredients are Slimefun restrictions.
            listener.onCraft(event);
            verify(event, never()).setCancelled(anyBoolean());

            var protectedItem = new ItemStack(material);
            protectedItem.editMeta(meta -> meta.getPersistentDataContainer()
                    .set(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING, id));
            grid.setItem(8, protectedItem);
            var sf = mock(SlimefunItem.class);
            items.when(() -> SlimefunItem.getByItem(protectedItem)).thenReturn(sf);
            listener.onCraft(event);
            verify(event).setCancelled(true);
            assertEquals(protectedItem, grid.getItem(8));
            assertEquals(pylon, grid.getItem(0));
            verify(event, never()).setResult(any());

            when(sf.isUseableInWorkbench()).thenReturn(true);
            listener.onCraft(event);
            verify(event, times(1)).setCancelled(anyBoolean());
        }
    }

    @Test
    void cancelsIfCrafterIsNoLongerAvailable() {
        var event = mock(CrafterCraftEvent.class);
        when(event.getBlock()).thenReturn(mock(Block.class));
        listener.onCraft(event);
        verify(event).setCancelled(true);
    }
}
