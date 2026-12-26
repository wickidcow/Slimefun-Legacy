package com.xzavier0722.mc.plugin.slimefun4.storage.util;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/** Check a detached IE2 private display using the normal native item reader, without loading an addon or menu. */
public final class Ie2DisplayCheck {
    private static final NamespacedKey MARKER = new NamespacedKey("infinityexpansion2", "display_item");

    private Ie2DisplayCheck() {}

    public static String problem(byte[] bytes) {
        if (bytes == null) return "oversized IE2 display needs review";
        if (ItemStackDataCodec.isLegacy(bytes)) return "legacy IE2 display needs review";
        try {
            return valid(ItemStackDataCodec.deserialize(bytes)) ? null : "invalid IE2 display count or marker";
        } catch (Exception unreadable) {
            return "unreadable IE2 display";
        }
    }

    public static boolean valid(ItemStack item) {
        return item != null
                && !item.getType().isAir()
                && item.getAmount() == 1
                && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(MARKER, PersistentDataType.BYTE);
    }
}
