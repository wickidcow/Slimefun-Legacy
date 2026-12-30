package io.github.thebusybiscuit.slimefun4.utils;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.utils.compatibility.VersionedItemFlag;
import io.github.thebusybiscuit.slimefun4.utils.itemstack.ItemStackWrapper;
import java.util.Map;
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

/** Matches stock ValhallaMMO and ToolStats crafting metadata without linking to either plugin. */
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
    private static final NamespacedKey TREATMENTS = key("alchemy_treatments");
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
                || expected instanceof SlimefunItemStack) {
            return false;
        }
        Material type = actual.getType();
        if (type != Material.POTION && type.getMaxDurability() <= 0) {
            return false;
        }
        // The Ancient Altar caches a detached ItemMeta rather than the native stack's components.
        boolean snapshot = actual instanceof ItemStackWrapper;
        if (snapshot && !actual.hasItemMeta()) {
            return false;
        }
        var data = snapshot ? actual.getItemMeta().getPersistentDataContainer() : actual.getPersistentDataContainer();
        return type == Material.POTION
                ? data.has(FLAGS)
                        || data.has(ALCHEMY)
                        || data.has(TREATMENTS)
                        || data.has(EFFECTS)
                        || data.has(DEFAULT_EFFECTS)
                : data.has(SMITHING) || data.has(ToolStatsCrafting.ORIGIN);
    }

    // Work exclusively on detached meta. A foreign key, Slimefun identity, treatment or
    // other unrecognized component remaining after normalization must prevent a match.
    static boolean matches(ItemStack actual, ItemStack expected, boolean checkAmount) {
        if (checkAmount && actual.getAmount() < expected.getAmount()) {
            return false;
        }
        ItemMeta meta = actual.getItemMeta();
        if (actual instanceof ItemStackWrapper) {
            meta = meta.clone();
        }
        PersistentDataContainer data = meta.getPersistentDataContainer();
        // Some immutable addon snapshots reject getItemMeta() for a plain stack.
        ItemMeta targetMeta = expected.hasItemMeta() ? expected.getItemMeta() : null;
        if (meta instanceof PotionMeta potion) {
            if (actual.getAmount() != 1
                    || !(targetMeta instanceof PotionMeta target)
                    || target.getBasePotionType() == null) {
                return false;
            }
            PotionMeta plain = (PotionMeta) Bukkit.getItemFactory().getItemMeta(Material.POTION);
            plain.setBasePotionType(target.getBasePotionType());
            if (!Bukkit.getItemFactory().equals(plain, target)) {
                return Bukkit.getItemFactory().equals(meta, targetMeta);
            }
            return matchesPotion(potion, plain, data);
        }
        if (!isPlainEquipment(targetMeta, expected.getType())) {
            return Bukkit.getItemFactory().equals(meta, targetMeta);
        }
        if (data.has(ToolStatsCrafting.ORIGIN)) {
            boolean smithing = data.has(SMITHING);
            if (actual.getAmount() != 1 || !ToolStatsCrafting.removeStamp(meta, data, smithing)) {
                return false;
            }
            if (!smithing) {
                return data.isEmpty() && isPlainEquipment(meta, actual.getType());
            }
        }
        return matchesEquipment(meta, data, expected.getType());
    }

    private static boolean matchesPotion(PotionMeta potion, PotionMeta plain, PersistentDataContainer data) {
        // Stock awkward brews carry only the display flag, with no alchemy level or effect.
        if (data.has(FLAGS)) {
            if (plain.getBasePotionType() != PotionType.AWKWARD
                    || potion.getBasePotionType() != PotionType.AWKWARD
                    || !data.has(FLAGS, PersistentDataType.STRING)
                    || !"DISPLAY_ATTRIBUTES".equals(data.get(FLAGS, PersistentDataType.STRING))) {
                return false;
            }
            data.remove(FLAGS);
            potion.setColor(null);
            // Removing the flag on Paper can leave an empty tooltip component.
            // Compare against the stock displayed form instead.
            plain.addItemFlags(VersionedItemFlag.HIDE_ADDITIONAL_TOOLTIP);
            return data.isEmpty() && Bukkit.getItemFactory().equals(plain, potion);
        }
        if (!data.has(ALCHEMY, PersistentDataType.INTEGER)) {
            return false;
        }
        if (data.has(EFFECTS) || data.has(DEFAULT_EFFECTS)) {
            Brew brew = Brew.forType(plain.getBasePotionType());
            if (brew == null || !brew.matches(potion, data)) {
                return false;
            }
            data.remove(TREATMENTS);
            data.remove(DEFAULT_EFFECTS);
            data.remove(EFFECTS);
            potion.clearCustomEffects();
            potion.setBasePotionType(plain.getBasePotionType());
        } else if (potion.getBasePotionType() != plain.getBasePotionType() || potion.hasCustomEffects()) {
            return false;
        }
        data.remove(ALCHEMY);
        potion.setColor(null);
        potion.displayName(null);
        potion.lore(null);
        return data.isEmpty() && Bukkit.getItemFactory().equals(plain, potion);
    }

    private static boolean isPlainEquipment(@Nullable ItemMeta meta, Material type) {
        var factory = Bukkit.getItemFactory();
        return factory.equals(meta, null) || factory.equals(meta, factory.getItemMeta(type));
    }

    private static boolean matchesEquipment(ItemMeta meta, PersistentDataContainer data, Material type) {
        // These four stock recipes carry durability but no combat/mining stats.
        boolean utility = type == Material.SHEARS
                || type == Material.FLINT_AND_STEEL
                || type == Material.SHIELD
                || type == Material.ELYTRA;
        if (!isFreshEquipment(data, type, utility)) {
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
        if (!utility) {
            meta.setAttributeModifiers(null);
        }
        if (type != Material.ELYTRA) {
            meta.removeItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        }
        return data.isEmpty() && isPlainEquipment(meta, type);
    }

    private static boolean isFreshEquipment(PersistentDataContainer data, Material type, boolean utility) {
        if (!data.has(SMITHING, PersistentDataType.INTEGER) || !data.has(NEUTRAL, PersistentDataType.INTEGER)) {
            return false;
        }
        if (type == Material.ELYTRA) {
            if (data.has(FLAGS)) {
                return false;
            }
        } else if (!data.has(FLAGS, PersistentDataType.STRING)
                || !"DISPLAY_ATTRIBUTES".equals(data.get(FLAGS, PersistentDataType.STRING))) {
            return false;
        }
        if (utility) {
            if (data.has(STATS) || data.has(DEFAULT_STATS) || data.has(MINING_SPEED)) {
                return false;
            }
        } else if (!data.has(STATS, PersistentDataType.STRING)
                || !data.has(DEFAULT_STATS, PersistentDataType.STRING)
                || (data.has(MINING_SPEED) && !data.has(MINING_SPEED, PersistentDataType.DOUBLE))) {
            return false;
        }
        if (!utility && !data.has(DURABILITY) && !data.has(MAX_DURABILITY)) {
            return true;
        }
        if (!data.has(DURABILITY, PersistentDataType.INTEGER)
                || !data.has(MAX_DURABILITY, PersistentDataType.INTEGER)) {
            return false;
        }
        int remaining = data.get(DURABILITY, PersistentDataType.INTEGER);
        return remaining > 0 && remaining == data.get(MAX_DURABILITY, PersistentDataType.INTEGER);
    }

    // Stock ValhallaMMO 1.10.5 brews use a custom effect with no vanilla base.
    // Compare the exact recipe signature, stored values and live effect independently.
    private record Brew(
            PotionEffectType effect, String defaults, String storedPrefix, int minimum, int maximum, int amplifier) {
        private static final Map<PotionType, Brew> RECIPES = Map.ofEntries(
                Map.entry(
                        PotionType.WEAKNESS,
                        new Brew(PotionEffectType.WEAKNESS, "WEAKNESS:0.01:1200", "WEAKNESS:0.0:", 1200, 2400, 0)),
                Map.entry(
                        PotionType.STRENGTH,
                        new Brew(
                                PotionEffectType.STRENGTH,
                                "INCREASE_DAMAGE:0.01:900",
                                "INCREASE_DAMAGE:0.0:",
                                1800,
                                4800,
                                0)),
                Map.entry(
                        PotionType.SWIFTNESS,
                        new Brew(PotionEffectType.SPEED, "SPEED:0.01:1200", "SPEED:0.0:", 2400, 7200, 0)),
                Map.entry(
                        PotionType.LEAPING,
                        new Brew(PotionEffectType.JUMP_BOOST, "JUMP:0.0:1200", "JUMP:0.0:", 2400, 7200, 0)),
                Map.entry(
                        PotionType.NIGHT_VISION,
                        new Brew(
                                PotionEffectType.NIGHT_VISION,
                                "NIGHT_VISION:0.10000000000000009:1200",
                                "NIGHT_VISION:0.10000000000000009:",
                                2400,
                                7200,
                                0)),
                Map.entry(
                        PotionType.SLOW_FALLING,
                        new Brew(
                                PotionEffectType.SLOW_FALLING,
                                "SLOW_FALLING:0.01:1200",
                                "SLOW_FALLING:0.01:",
                                1200,
                                2400,
                                0)),
                Map.entry(
                        PotionType.HEALING,
                        new Brew(PotionEffectType.INSTANT_HEALTH, "HEAL:0.01:0", "HEAL:0.0:", 0, 0, 0)),
                Map.entry(
                        PotionType.POISON,
                        new Brew(PotionEffectType.POISON, "POISON:0.01:600", "POISON:0.0:", 900, 1200, 0)),
                Map.entry(
                        PotionType.SLOWNESS,
                        new Brew(PotionEffectType.SLOWNESS, "SLOW:0.1:600", "SLOW:0.0:", 1200, 3600, 0)),
                Map.entry(
                        PotionType.STRONG_SLOWNESS,
                        new Brew(PotionEffectType.SLOWNESS, "SLOW:0.1:600", "SLOW:1.0:", 600, 1800, 1)),
                Map.entry(
                        PotionType.STRONG_HEALING,
                        new Brew(PotionEffectType.INSTANT_HEALTH, "HEAL:0.01:0", "HEAL:1.0:", 0, 0, 1)),
                Map.entry(
                        PotionType.STRONG_STRENGTH,
                        new Brew(
                                PotionEffectType.STRENGTH,
                                "INCREASE_DAMAGE:0.01:900",
                                "INCREASE_DAMAGE:1.0:",
                                900,
                                2400,
                                1)));

        static @Nullable Brew forType(PotionType type) {
            return RECIPES.get(type);
        }

        boolean matches(PotionMeta potion, PersistentDataContainer data) {
            var effects = potion.getCustomEffects();
            if (potion.getBasePotionType() != null
                    || effects.size() != 1
                    || !data.has(DEFAULT_EFFECTS, PersistentDataType.STRING)
                    || !defaults.equals(data.get(DEFAULT_EFFECTS, PersistentDataType.STRING))
                    || !data.has(EFFECTS, PersistentDataType.STRING)) {
                return false;
            }
            // Only the stock empowerment treatment (4) produces the supported strong variants.
            if (amplifier == 0
                    ? data.has(TREATMENTS)
                    : !data.has(TREATMENTS, PersistentDataType.STRING)
                            || !"4".equals(data.get(TREATMENTS, PersistentDataType.STRING))) {
                return false;
            }
            PotionEffect live = effects.get(0);
            return live.getType().equals(effect)
                    && live.getAmplifier() == amplifier
                    && live.getDuration() >= minimum
                    && live.getDuration() <= maximum
                    && (storedPrefix + live.getDuration()).equals(data.get(EFFECTS, PersistentDataType.STRING));
        }
    }
}
