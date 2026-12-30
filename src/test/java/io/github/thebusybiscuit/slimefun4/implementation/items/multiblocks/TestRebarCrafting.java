package io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockito.MockedStatic;

class TestRebarCrafting {
    private MockedStatic<Slimefun> slimefun;

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
        slimefun = mockStatic(Slimefun.class);
        var stacks = mock(ItemStackService.class);
        slimefun.when(Slimefun::getItemStackService).thenReturn(stacks);
        slimefun.when(Slimefun::getItemDataService).thenReturn(mock(CustomItemDataService.class));
        when(stacks.matches(any(), any(), eq(MatchContext.GENERIC))).thenReturn(ComparisonResult.NOT_HANDLED);
    }

    @AfterEach
    void tearDown() {
        slimefun.close();
        MockBukkit.unmock();
    }

    // The saved identity is sufficient even if the provider has been removed.
    @ParameterizedTest
    @CsvSource({
        "IRON_PICKAXE, pylon:iron_hammer",
        "DIAMOND_PICKAXE, pylon:steel_pickaxe",
        "LEATHER_HELMET, pylon:bronze_helmet",
        "BOOK, rebar:guide",
        "IRON_INGOT, pylon:mold_ingot",
        "IRON_BLOCK, pylon:tin_block"
    })
    void onlyExplicitMatchingIngredientsCanSpendRebarItems(Material material, String key) {
        var item = new ItemStack(material);
        item.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("rebar", "rebar_item_key"), PersistentDataType.STRING, key));
        var grid = Bukkit.createInventory(null, 9);
        grid.setItem(4, item.clone());
        var vanilla = new ItemStack[9];
        // Paper exposes no meta for the plain ingredient. MockBukkit creates default meta.
        vanilla[4] = mock(ItemStack.class);
        when(vanilla[4].getType()).thenReturn(material);
        when(vanilla[4].getAmount()).thenReturn(1);
        var plainOnly = List.<ItemStack[]>of(vanilla);

        assertNull(AbstractCraftingTable.findManualRecipe(grid, plainOnly, (inv, input) -> false));
        assertNull(AbstractCraftingTable.findManualRecipe(grid, plainOnly, (inv, input) -> true));

        var explicit = vanilla.clone();
        explicit[4] = item.clone();
        assertSame(
                explicit,
                AbstractCraftingTable.findManualRecipe(grid, List.of(vanilla, explicit), (inv, input) -> true));
        assertEquals(item, grid.getItem(4));
    }
}
