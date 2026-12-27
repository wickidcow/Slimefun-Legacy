package io.github.thebusybiscuit.slimefun4.utils;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.utils.itemstack.ItemStackWrapper;
import javax.annotation.Nullable;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;

/** Recognizes ValhallaMMO's stock crafting outputs without linking to the optional plugin. */
final class ValhallaCrafting {
    private static final NamespacedKey SMITHING = key("quality_smithing");
    private static final NamespacedKey NEUTRAL = key("neutral_quality");
    private static final NamespacedKey DURABILITY = key("durability");
    private static final NamespacedKey MAX_DURABILITY = key("max_durability");
    private static final NamespacedKey FLAGS = key("item_flags");
    private static final NamespacedKey STATS = key("actual_stats");
    private static final NamespacedKey DEFAULT_STATS = key("default_stats");
    private static final NamespacedKey MINING_SPEED = key("mining_speed_multiplier_base");
    private static final NamespacedKey ALCHEMY = key("quality_alchemy");
    private static final NamespacedKey EFFECTS = key("stored_effects");
    private static final NamespacedKey DEFAULT_EFFECTS = key("default_stored_effects");

    private ValhallaCrafting() {}

    private static NamespacedKey key(String name) {
        return new NamespacedKey("valhallammo", name);
    }

    static boolean applies(@Nullable ItemStack actual, @Nullable ItemStack expected) {
        if (actual == null
                || expected == null
                || actual.getType() != expected.getType()
                || actual instanceof SlimefunItemStack
                || expected instanceof SlimefunItemStack
                || actual instanceof ItemStackWrapper
                || expected instanceof ItemStackWrapper) {
            return false;
        }
        Material type = actual.getType();
        if (type == Material.POTION) {
            var data = actual.getPersistentDataContainer();
            return data.has(ALCHEMY) || data.has(EFFECTS) || data.has(DEFAULT_EFFECTS);
        }
        return type.getMaxDurability() > 0
                && actual.getPersistentDataContainer().has(SMITHING);
    }

    // Work exclusively on detached meta. A foreign key, Slimefun identity, treatment or
    // other unrecognized component remaining after normalization must prevent a match.
    static boolean matches(ItemStack actual, ItemStack expected, boolean checkAmount) {
        if (checkAmount && actual.getAmount() < expected.getAmount()) {
            return false;
        }
        ItemMeta meta = actual.getItemMeta();
        PersistentDataContainer data = meta.getPersistentDataContainer();
        if (meta instanceof PotionMeta potion) {
            if (actual.getAmount() != 1
                    || !(expected.getItemMeta() instanceof PotionMeta target)
                    || target.getBasePotionType() == null) {
                return false;
            }
            PotionMeta plain = (PotionMeta) Bukkit.getItemFactory().getItemMeta(Material.POTION);
            plain.setBasePotionType(target.getBasePotionType());
            if (!Bukkit.getItemFactory().equals(plain, target)) {
                return actual.isSimilar(expected);
            }
            return matchesPotion(potion, plain, data);
        }
        if (!isPlainEquipment(expected.getItemMeta(), expected.getType())) {
            return actual.isSimilar(expected);
        }
        return matchesEquipment(meta, data, expected.getType());
    }

    private static boolean matchesPotion(PotionMeta potion, PotionMeta plain, PersistentDataContainer data) {
        if (!data.has(ALCHEMY, PersistentDataType.INTEGER)) {
            return false;
        }
        if (data.has(EFFECTS) || data.has(DEFAULT_EFFECTS)) {
            if (plain.getBasePotionType() != PotionType.WEAKNESS || !isBasicWeakness(potion, data)) {
                return false;
            }
            data.remove(DEFAULT_EFFECTS);
            data.remove(EFFECTS);
            potion.clearCustomEffects();
            potion.setBasePotionType(PotionType.WEAKNESS);
        } else if (potion.getBasePotionType() != plain.getBasePotionType() || potion.hasCustomEffects()) {
            return false;
        }
        data.remove(ALCHEMY);
        potion.setColor(null);
        potion.displayName(null);
        potion.lore(null);
        return data.isEmpty() && Bukkit.getItemFactory().equals(plain, potion);
    }

    private static boolean isPlainEquipment(ItemMeta meta, Material type) {
        var factory = Bukkit.getItemFactory();
        return factory.equals(meta, null) || factory.equals(meta, factory.getItemMeta(type));
    }

    private static boolean matchesEquipment(ItemMeta meta, PersistentDataContainer data, Material type) {
        if (!isFreshEquipment(data)) {
            return false;
        }
        data.remove(SMITHING);
        data.remove(NEUTRAL);
        data.remove(DURABILITY);
        data.remove(MAX_DURABILITY);
        data.remove(STATS);
        data.remove(DEFAULT_STATS);
        data.remove(FLAGS);
        data.remove(MINING_SPEED);
        meta.lore(null);
        meta.setAttributeModifiers(null);
        meta.removeItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        return data.isEmpty() && isPlainEquipment(meta, type);
    }

    private static boolean isFreshEquipment(PersistentDataContainer data) {
        if (!data.has(SMITHING, PersistentDataType.INTEGER)
                || !data.has(NEUTRAL, PersistentDataType.INTEGER)
                || !data.has(STATS, PersistentDataType.STRING)
                || !data.has(DEFAULT_STATS, PersistentDataType.STRING)
                || !data.has(FLAGS, PersistentDataType.STRING)
                || !"DISPLAY_ATTRIBUTES".equals(data.get(FLAGS, PersistentDataType.STRING))
                || (data.has(MINING_SPEED) && !data.has(MINING_SPEED, PersistentDataType.DOUBLE))) {
            return false;
        }
        if (!data.has(DURABILITY) && !data.has(MAX_DURABILITY)) {
            return true;
        }
        if (!data.has(DURABILITY, PersistentDataType.INTEGER)
                || !data.has(MAX_DURABILITY, PersistentDataType.INTEGER)) {
            return false;
        }
        int remaining = data.get(DURABILITY, PersistentDataType.INTEGER);
        return remaining > 0 && remaining == data.get(MAX_DURABILITY, PersistentDataType.INTEGER);
    }

    // ValhallaMMO 1.10.5 brew_weakness_potion uses a custom effect with no vanilla base.
    // Skill scales duration and potency. Verify both representations before accepting Weakness I.
    private static boolean isBasicWeakness(PotionMeta potion, PersistentDataContainer data) {
        if (potion.getBasePotionType() != null
                || potion.getCustomEffects().size() != 1
                || !data.has(DEFAULT_EFFECTS, PersistentDataType.STRING)
                || !"WEAKNESS:0.01:1200".equals(data.get(DEFAULT_EFFECTS, PersistentDataType.STRING))
                || !data.has(EFFECTS, PersistentDataType.STRING)) {
            return false;
        }
        PotionEffect effect = potion.getCustomEffects().get(0);
        if (!effect.getType().equals(PotionEffectType.WEAKNESS)
                || effect.getAmplifier() != 0
                || effect.getDuration() < 1200
                || effect.getDuration() > 2400) {
            return false;
        }
        return ("WEAKNESS:0.0:" + effect.getDuration()).equals(data.get(EFFECTS, PersistentDataType.STRING));
    }
}
