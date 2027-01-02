package io.github.thebusybiscuit.slimefun4.api.items;

import io.github.bakedlibs.dough.common.CommonPatterns;
import io.github.bakedlibs.dough.items.ItemMetaSnapshot;
import io.github.bakedlibs.dough.skins.PlayerHead;
import io.github.bakedlibs.dough.skins.PlayerSkin;
import io.github.thebusybiscuit.slimefun4.api.MinecraftVersion;
import io.github.thebusybiscuit.slimefun4.api.annotations.SlimefunAPI;
import io.github.thebusybiscuit.slimefun4.api.exceptions.PrematureCodeException;
import io.github.thebusybiscuit.slimefun4.api.exceptions.WrongItemStackException;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.utils.HeadTexture;
import io.github.thebusybiscuit.slimefun4.utils.compatibility.VersionedItemFlag;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.CustomModelData;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.apache.commons.lang.Validate;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * The {@link SlimefunItemStack} functions as the base for any
 * {@link SlimefunItem}.
 *
 * @author TheBusyBiscuit
 * @author Walshy
 *
 */
@SlimefunAPI
public class SlimefunItemStack extends ItemStack {

    private String id;
    private ItemMetaSnapshot itemMetaSnapshot;

    private boolean locked = false;
    private String texture = null;

    public SlimefunItemStack(@Nonnull String id, @Nonnull ItemStack item) {
        super(item.getType(), item.getAmount());

        // Preserve both virtual metadata calls for addon subclasses and adapters.
        boolean companion = getClass() == SlimefunItemStack.class && item.getClass() == SlimefunItemStack.class;
        if (!companion && item.hasItemMeta()) {
            setItemMeta(item.getItemMeta());
        }

        Validate.notNull(id, "The Item id must never be null!");
        Validate.isTrue(
                id.equals(id.toUpperCase(Locale.ROOT)), "Slimefun Item Ids must be uppercase! (e.g. 'MY_ITEM_ID')");

        if (Slimefun.instance() == null) {
            throw new PrematureCodeException(
                    "A SlimefunItemStack must never be be created before your Plugin was enabled.");
        }

        this.id = id;

        // A registered template can have hundreds of replacement-card recipes. Copy its
        // components onto this fresh stack without decoding lore, skulls or inventories.
        // Only the definition ID and the configured model belong to the new companion.
        if (companion && ((SlimefunItemStack) item).locked && !item.isEmpty()) {
            copyDataFrom(item, type -> true);
            var key = Slimefun.getItemDataService().getKey();
            if (editPersistentDataContainer(pdc -> pdc.set(key, PersistentDataType.STRING, id))) {
                int model = Slimefun.getItemTextureService().getModelData(id);
                if (model != 0) {
                    refreshModel(this, model);
                }
                return;
            }
        }

        ItemMeta meta = companion ? item.getItemMeta() : getItemMeta();

        Slimefun.getItemDataService().setItemData(meta, id);
        Slimefun.getItemTextureService().setTexture(meta, id);

        setItemMeta(meta);
    }

    public SlimefunItemStack(@Nonnull String id, @Nonnull ItemStack item, @Nonnull Consumer<ItemMeta> consumer) {
        this(id, item);

        ItemMeta im = getItemMeta();
        consumer.accept(im);
        setItemMeta(im);
    }

    public SlimefunItemStack(@Nonnull String id, @Nonnull Material type, @Nonnull Consumer<ItemMeta> consumer) {
        this(id, new ItemStack(type), consumer);
    }

    public SlimefunItemStack(
            @Nonnull String id, @Nonnull Material type, @Nullable String name, @Nonnull Consumer<ItemMeta> consumer) {
        this(id, type, meta -> {
            if (name != null) {
                meta.displayName(legacyText(name));
            }

            consumer.accept(meta);
        });
    }

    public SlimefunItemStack(@Nonnull String id, @Nonnull ItemStack item, @Nullable String name, String... lore) {
        this(id, item, im -> {
            if (name != null) {
                im.displayName(legacyText(name));
            }

            if (lore.length > 0) {
                List<Component> lines = new ArrayList<>();

                for (String line : lore) {
                    lines.add(legacyText(line));
                }
                im.lore(lines);
            }
        });
    }

    public SlimefunItemStack(@Nonnull String id, @Nonnull Material type, @Nullable String name, String... lore) {
        this(id, new ItemStack(type), name, lore);
    }

    public SlimefunItemStack(
            @Nonnull String id, @Nonnull Material type, @Nonnull Color color, @Nullable String name, String... lore) {
        this(id, type, im -> {
            if (name != null) {
                im.displayName(legacyText(name));
            }

            if (lore.length > 0) {
                List<Component> lines = new ArrayList<>();

                for (String line : lore) {
                    lines.add(legacyText(line));
                }

                im.lore(lines);
            }

            if (im instanceof LeatherArmorMeta leatherArmorMeta) {
                leatherArmorMeta.setColor(color);
            }

            if (im instanceof PotionMeta potionMeta) {
                potionMeta.setColor(color);
            }
        });
    }

    public SlimefunItemStack(
            @Nonnull String id,
            @Nonnull Color color,
            @Nonnull PotionEffect effect,
            @Nullable String name,
            String... lore) {
        this(id, Material.POTION, im -> {
            if (name != null) {
                im.displayName(legacyText(name));
            }

            if (lore.length > 0) {
                List<Component> lines = new ArrayList<>();

                for (String line : lore) {
                    lines.add(legacyText(line));
                }

                im.lore(lines);
            }

            if (im instanceof PotionMeta potionMeta) {
                potionMeta.setColor(color);
                potionMeta.addCustomEffect(effect, true);

                if (effect.getType().equals(PotionEffectType.SATURATION)
                        && VersionedItemFlag.HIDE_ADDITIONAL_TOOLTIP != null) {
                    im.addItemFlags(VersionedItemFlag.HIDE_ADDITIONAL_TOOLTIP);
                }
            }
        });
    }

    public SlimefunItemStack(@Nonnull SlimefunItemStack item, int amount) {
        this(item.getItemId(), item);
        setAmount(amount);
    }

    public SlimefunItemStack(@Nonnull String id, @Nonnull String texture, @Nullable String name, String... lore) {
        this(id, getSkull(id, texture), name, lore);
        this.texture = getTexture(id, texture);
    }

    public SlimefunItemStack(@Nonnull String id, @Nonnull HeadTexture head, @Nullable String name, String... lore) {
        this(id, head.getTexture(), name, lore);
    }

    public SlimefunItemStack(
            @Nonnull String id, @Nonnull String texture, @Nullable String name, @Nonnull Consumer<ItemMeta> consumer) {
        this(id, getSkull(id, texture), meta -> {
            if (name != null) {
                meta.displayName(legacyText(name));
            }

            consumer.accept(meta);
        });

        this.texture = getTexture(id, texture);
    }

    public SlimefunItemStack(@Nonnull String id, @Nonnull String texture, @Nonnull Consumer<ItemMeta> consumer) {
        this(id, getSkull(id, texture), consumer);
        this.texture = getTexture(id, texture);
    }

    /**
     * Returns the id that was given to this {@link SlimefunItemStack}.
     *
     * @return The {@link SlimefunItem} id for this {@link SlimefunItemStack}
     */
    public final @Nonnull String getItemId() {
        return id;
    }

    /**
     * Gets the {@link SlimefunItem} associated for this {@link SlimefunItemStack}.
     * Null if no item is found.
     *
     * @return The {@link SlimefunItem} for this {@link SlimefunItemStack}, null if not found.
     */
    public @Nullable SlimefunItem getItem() {
        return SlimefunItem.getById(id);
    }

    /**
     * This method returns the associated {@link SlimefunItem} and casts it to the provided
     * {@link Class}.
     *
     * If no item was found or the found {@link SlimefunItem} is not of the requested type,
     * the method will return null.
     *
     * @param <T>
     *            The type of {@link SlimefunItem} to cast this to
     * @param type
     *            The {@link Class} of the target {@link SlimefunItem}
     *
     * @return The {@link SlimefunItem} this {@link SlimefunItem} represents, casted to the given type
     */
    public @Nullable <T extends SlimefunItem> T getItem(@Nonnull Class<T> type) {
        SlimefunItem item = getItem();
        return type.isInstance(item) ? type.cast(item) : null;
    }

    public @Nonnull ItemMetaSnapshot getItemMetaSnapshot() {
        // Most recipe copies are never compared. Read from the detached copy on first use,
        // so no mutable snapshot or native metadata is shared with the registered template.
        if (itemMetaSnapshot == null) {
            itemMetaSnapshot = new ItemMetaSnapshot(super.getItemMeta());
        }
        return itemMetaSnapshot;
    }

    @Override
    public boolean setItemMeta(ItemMeta meta) {
        validate();
        // Bukkit can reject incompatible metadata. Keep comparisons in sync with
        // the actual item and leave the previous snapshot intact on failure.
        // An intermediate write for an addon subclass may precede ID assignment.
        // That subclass can still request its snapshot on demand.
        var next = id == null ? null : new ItemMetaSnapshot(meta);
        if (!super.setItemMeta(meta)) {
            return false;
        }
        itemMetaSnapshot = next;
        return true;
    }

    @Override
    @SuppressWarnings("deprecation") // Override retained so locked Slimefun templates cannot bypass validation.
    public void setType(Material type) {
        validate();
        super.setType(type);
    }

    @Override
    public void setAmount(int amount) {
        validate();
        super.setAmount(amount);
    }

    private void validate() {
        if (locked) {
            throw new WrongItemStackException(id + " is not mutable.");
        }
    }

    public void lock() {
        locked = true;
    }

    public @Nonnull Optional<String> getSkullTexture() {
        return Optional.ofNullable(texture);
    }

    public @Nullable String getDisplayName() {
        ItemMeta meta = super.getItemMeta();
        Component displayName = meta == null ? null : meta.displayName();
        return displayName == null
                ? null
                : LegacyComponentSerializer.legacySection().serialize(displayName);
    }

    static @Nonnull Component legacyText(@Nonnull String value) {
        return LegacyComponentSerializer.legacySection()
                .deserialize(translateAlternateColorCodes(value))
                .decoration(TextDecoration.ITALIC, false);
    }

    /**
     * Preserves the legacy constructor behavior without relying on Bukkit's deprecated
     * ChatColor#translateAlternateColorCodes method. Existing section-sign formatting is left intact,
     * while valid ampersand-prefixed legacy codes are translated to section-sign codes before Adventure parses them.
     */
    private static @Nonnull String translateAlternateColorCodes(@Nonnull String value) {
        char[] chars = value.toCharArray();

        for (int i = 0; i < chars.length - 1; i++) {
            if (chars[i] != '&') {
                continue;
            }

            char code = Character.toLowerCase(chars[i + 1]);
            if ("0123456789abcdefklmnorx".indexOf(code) >= 0) {
                chars[i] = '§';
                chars[i + 1] = code;
            }
        }

        return new String(chars);
    }

    private static @Nonnull ItemStack getSkull(@Nonnull String id, @Nonnull String texture) {
        if (Slimefun.getMinecraftVersion() == MinecraftVersion.UNIT_TEST) {
            return new ItemStack(Material.PLAYER_HEAD);
        }

        PlayerSkin skin = PlayerSkin.fromBase64(getTexture(id, texture));
        return PlayerHead.getItemStack(skin);
    }

    private static @Nonnull String getTexture(@Nonnull String id, @Nonnull String texture) {
        Validate.notNull(id, "The id cannot be null");
        Validate.notNull(texture, "The texture cannot be null");

        if (texture.startsWith("ey")) {
            return texture;
        } else if (CommonPatterns.HEXADECIMAL.matcher(texture).matches()) {
            String value =
                    "{\"textures\":{\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/" + texture + "\"}}}";
            return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
        } else {
            throw new IllegalArgumentException(
                    "The provided texture for Item \"" + id + "\" does not seem to be a valid texture String!");
        }
    }

    private SlimefunItemStack(@Nonnull ItemStack detached, @Nonnull String id) {
        // Paper's copy constructor keeps native components. Passing this instead would recurse into clone().
        super(detached);
        this.id = id;
    }

    @Override
    public ItemStack clone() {
        ItemStack detached = super.clone();
        if (detached instanceof SlimefunItemStack || Slimefun.instance() == null) {
            return new SlimefunItemStack(id, detached);
        }

        // Read and repair only the two fields owned by the definition. Rebuilding an entire ItemMeta
        // here also decodes skulls, lore and nested inventories on every recipe copy.
        var key = Slimefun.getItemDataService().getKey();
        if (!hasDefinitionId(detached.getPersistentDataContainer(), key)) {
            if (!detached.editPersistentDataContainer(pdc -> pdc.set(key, PersistentDataType.STRING, id))) {
                return new SlimefunItemStack(id, detached);
            }
        }

        int model = Slimefun.getItemTextureService().getModelData(id);
        if (model != 0) {
            refreshModel(detached, model);
        }
        return new SlimefunItemStack(detached, id);
    }

    private boolean hasDefinitionId(PersistentDataContainerView data, NamespacedKey key) {
        // Both has() and get() traverse the native custom data. A valid or missing ID needs just one read.
        try {
            return id.equals(data.get(key, PersistentDataType.STRING));
        } catch (IllegalArgumentException failure) {
            // Bukkit rejects a key stored with the wrong primitive. Only that case is repairable.
            if (data.has(key) && !data.has(key, PersistentDataType.STRING)) return false;
            throw failure;
        }
    }

    private static void refreshModel(ItemStack detached, int model) {
        var current = detached.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
        List<Float> floats = current == null ? List.of() : current.floats();
        if (!floats.isEmpty() && floats.getFirst() == (float) model) {
            return;
        }

        // Preserve all addon channels. Only the first float belongs to the configured model.
        var updated = CustomModelData.customModelData().addFloat(model);
        if (current != null) {
            if (floats.size() > 1) {
                updated.addFloats(floats.subList(1, floats.size()));
            }
            updated.addFlags(current.flags()).addStrings(current.strings()).addColors(current.colors());
        }
        detached.setData(DataComponentTypes.CUSTOM_MODEL_DATA, updated);
    }

    /**
     * Compatibility accessor used by Slimefun United/Gugu-style addons.
     *
     * <p>The returned stack is a clone so callers can safely alter amount or metadata without mutating the
     * registered definition.
     *
     * @return a cloned Bukkit item stack for this Slimefun item definition
     */
    public @Nonnull ItemStack item() {
        return clone();
    }

    @Override
    public String toString() {
        return "SlimefunItemStack (" + id + (getAmount() > 1 ? (" x " + getAmount()) : "") + ')';
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public final boolean equals(Object obj) {
        // We don't want people to override this, it should use the super method
        return super.equals(obj);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public final int hashCode() {
        // We don't want people to override this, it should use the super method
        return super.hashCode();
    }
}
