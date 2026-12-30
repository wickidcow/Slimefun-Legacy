package io.github.thebusybiscuit.slimefun4.implementation.items.magical.runes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class EnchantmentRuneChoicesTest {
    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void snapshotProbesOnlyTheRequestedMaterialAndCachesEmptyResults() {
        Enchantment tool = mock(Enchantment.class);
        when(tool.canEnchantItem(any()))
                .thenAnswer(
                        invocation -> invocation.getArgument(0, ItemStack.class).getType() == Material.IRON_PICKAXE);
        var registry = new ArrayList<>(List.of(tool));
        var choices = new EnchantmentRune.EnchantmentChoices(registry);
        registry.clear();
        verify(tool, never()).canEnchantItem(any());
        assertEquals(List.of(tool), choices.candidates(Material.IRON_PICKAXE));
        assertEquals(List.of(tool), choices.candidates(Material.IRON_PICKAXE));
        assertTrue(choices.candidates(Material.COBBLESTONE).isEmpty());
        assertTrue(choices.candidates(Material.COBBLESTONE).isEmpty());
        verify(tool, times(2)).canEnchantItem(any());
    }

    @Test
    void preservesRegistryOrderAndIsolatesBothPredicatesAndTargets() {
        Enchantment first = mock(Enchantment.class);
        Enchantment last = mock(Enchantment.class);
        when(first.canEnchantItem(any())).thenAnswer(invocation -> {
            invocation.getArgument(0, ItemStack.class).setAmount(3);
            return true;
        });
        when(last.canEnchantItem(any())).thenAnswer(invocation -> {
            assertEquals(1, invocation.getArgument(0, ItemStack.class).getAmount());
            return true;
        });
        var choices = new EnchantmentRune.EnchantmentChoices(
                List.of(Enchantment.BINDING_CURSE, first, Enchantment.VANISHING_CURSE, last));
        var result = choices.candidates(Material.IRON_CHESTPLATE);
        assertEquals(List.of(first, last), result);
        result.clear();
        assertEquals(List.of(first, last), choices.candidates(Material.IRON_CHESTPLATE));
        verify(first).canEnchantItem(any());
        verify(last).canEnchantItem(any());
    }

    @Test
    void failedPredicateCannotCachePartialChoices() {
        Enchantment first = mock(Enchantment.class);
        Enchantment retry = mock(Enchantment.class);
        when(first.canEnchantItem(any())).thenReturn(true);
        when(retry.canEnchantItem(any()))
                .thenThrow(new IllegalStateException("not ready"))
                .thenReturn(true);
        var choices = new EnchantmentRune.EnchantmentChoices(List.of(first, retry));
        assertThrows(IllegalStateException.class, () -> choices.candidates(Material.BOW));
        assertEquals(List.of(first, retry), choices.candidates(Material.BOW));
        verify(first, times(2)).canEnchantItem(any());
    }
}
