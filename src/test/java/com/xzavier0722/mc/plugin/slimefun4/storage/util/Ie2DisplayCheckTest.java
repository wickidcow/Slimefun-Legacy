package com.xzavier0722.mc.plugin.slimefun4.storage.util;

import static org.junit.jupiter.api.Assertions.*;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class Ie2DisplayCheckTest {
    @Test
    void requiresThePrivateByteMarkerAndExactlyOneItem() {
        MockBukkit.mock();
        try {
            var display = new ItemStack(Material.DIAMOND);
            var key = new NamespacedKey("infinityexpansion2", "display_item");
            assertFalse(Ie2DisplayCheck.valid(display));
            var meta = display.getItemMeta();
            meta.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, 5);
            display.setItemMeta(meta);
            assertFalse(Ie2DisplayCheck.valid(display));
            meta.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 5);
            display.setItemMeta(meta);
            assertTrue(Ie2DisplayCheck.valid(display));
            display.setAmount(2);
            assertFalse(Ie2DisplayCheck.valid(display));
            assertEquals(2, display.getAmount());
            assertEquals(
                    (byte) 5, display.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.BYTE));
        } finally {
            MockBukkit.unmock();
        }
    }
}
