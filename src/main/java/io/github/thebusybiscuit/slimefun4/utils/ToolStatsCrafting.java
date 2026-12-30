package io.github.thebusybiscuit.slimefun4.utils;

import java.util.regex.Pattern;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** ToolStats records an origin, timestamp and owner on a newly crafted tool. */
final class ToolStatsCrafting {
    static final NamespacedKey ORIGIN = new NamespacedKey("toolstats", "origin");
    private static final NamespacedKey CREATED = new NamespacedKey("toolstats", "time-created");
    private static final NamespacedKey OWNER = new NamespacedKey("toolstats", "owner");
    private static final Pattern DATE = Pattern.compile("Crafted on: [0-9]{1,2}/[0-9]{1,2}/[0-9]{4}");
    private static final Pattern PLAYER = Pattern.compile("Crafted by: [a-zA-Z0-9_]{1,16}");

    private ToolStatsCrafting() {}

    // Only called on detached metadata. Leave all other components for the ordinary
    // equipment comparison, including enchants, wear, model data and other plugin keys.
    static boolean removeStamp(ItemMeta meta, PersistentDataContainer data, boolean smithing) {
        if (!data.has(ORIGIN, PersistentDataType.INTEGER)
                || data.get(ORIGIN, PersistentDataType.INTEGER) != 0
                || !data.has(CREATED, PersistentDataType.LONG)
                || data.get(CREATED, PersistentDataType.LONG) <= 0
                || !data.has(OWNER, PersistentDataType.BYTE_ARRAY)
                || data.get(OWNER, PersistentDataType.BYTE_ARRAY).length != 16) {
            return false;
        }

        var lore = meta.lore();
        if (lore == null || lore.size() < 2 || (!smithing && lore.size() != 2)) {
            return false;
        }
        int start = lore.size() - 2;
        var plain = PlainTextComponentSerializer.plainText();
        if (!DATE.matcher(plain.serialize(lore.get(start))).matches()
                || !PLAYER.matcher(plain.serialize(lore.get(start + 1))).matches()) {
            return false;
        }
        meta.lore(start == 0 ? null : lore.subList(0, start));
        data.remove(ORIGIN);
        data.remove(CREATED);
        data.remove(OWNER);
        return true;
    }
}
