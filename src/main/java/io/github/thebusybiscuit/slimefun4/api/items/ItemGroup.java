package io.github.thebusybiscuit.slimefun4.api.items;

import io.github.bakedlibs.dough.items.CustomItemStack;
import io.github.thebusybiscuit.slimefun4.api.SlimefunAddon;
import io.github.thebusybiscuit.slimefun4.api.annotations.SlimefunAPI;
import io.github.thebusybiscuit.slimefun4.api.items.groups.LockedItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.groups.SeasonalItemGroup;
import io.github.thebusybiscuit.slimefun4.core.guide.SlimefunGuide;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.utils.compatibility.VersionedItemFlag;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.apache.commons.lang.Validate;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Represents an item group, which structure
 * multiple {@link SlimefunItem} in the {@link SlimefunGuide}.
 *
 * @author TheBusyBiscuit
 *
 * @see LockedItemGroup
 * @see SeasonalItemGroup
 *
 */
@SlimefunAPI
public class ItemGroup implements Keyed {

    private SlimefunAddon addon;
    private int registrationIndex = -1;

    // The icon is mutable and can also be edited directly by the addon. Keep only the latest
    // detached comparison stack and its text together. Never use the snapshot as a guide item.
    private record IconLabel(ItemStack snapshot, String text) {}

    private volatile @Nullable IconLabel lastLabel;

    protected final List<SlimefunItem> items = new GroupItemList();
    protected final NamespacedKey key;
    protected final ItemStack item;
    protected int tier;
    protected boolean crossAddonItemGroup = false;

    /** Optional high-level guide category declared by this group's owner. */
    private @Nullable String categoryId;

    /**
     * Constructs a new {@link ItemGroup} with the given {@link NamespacedKey} as an identifier
     * and the given {@link ItemStack} as its display item.
     * The tier is set to a default value of {@code 3}.
     *
     * @param key
     *            The {@link NamespacedKey} that is used to identify this {@link ItemGroup}
     * @param item
     *            The {@link ItemStack} that is used to display this {@link ItemGroup}
     */
    @ParametersAreNonnullByDefault
    public ItemGroup(NamespacedKey key, ItemStack item) {
        this(key, item, 3);
    }

    /**
     * Constructs a new {@link ItemGroup} with the given {@link NamespacedKey} as an identifier
     * and the given {@link ItemStack} as its display item.
     *
     * @param key
     *            The {@link NamespacedKey} that is used to identify this {@link ItemGroup}
     * @param item
     *            The {@link ItemStack} that is used to display this {@link ItemGroup}
     * @param tier
     *            The tier of this {@link ItemGroup}, higher tiers will make this {@link ItemGroup} appear further down
     *            in
     *            the {@link SlimefunGuide}
     */
    @ParametersAreNonnullByDefault
    public ItemGroup(NamespacedKey key, ItemStack item, int tier) {
        Validate.notNull(key, "An item group's NamespacedKey must not be null!");
        Validate.notNull(item, "An item group's ItemStack must not be null!");

        this.item = item;
        this.key = key;

        ItemMeta meta = item.getItemMeta();
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        meta.addItemFlags(VersionedItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        this.item.setItemMeta(meta);
        this.tier = tier;
    }

    @Override
    public final @Nonnull NamespacedKey getKey() {
        return key;
    }

    /**
     * Registers this {@link ItemGroup}.
     * <p>
     * By default, an {@link ItemGroup} is automatically registered when
     * a {@link SlimefunItem} was added to it.
     *
     * @param addon
     *            The {@link SlimefunAddon} that wants to register this {@link ItemGroup}
     */
    public void register(@Nonnull SlimefunAddon addon) {
        Validate.notNull(addon, "The Addon cannot be null");

        if (isRegistered()) {
            throw new UnsupportedOperationException("This ItemGroup has already been registered!");
        }

        this.addon = addon;

        Slimefun.getRegistry().getAllItemGroups().add(this);
        sortCategoriesByTier();
    }

    /**
     * This method returns whether this {@link ItemGroup} has been registered yet.
     * More specifically: Whether {@link #register(SlimefunAddon)} was called or not.
     *
     * @return Whether this {@link ItemGroup} has been registered
     */
    public boolean isRegistered() {
        if (addon == null) {
            return false;
        }

        // Registration and loading both ask once per item. Addons may reorder or edit the live list,
        // so remember only a position and verify the key there on every hit. Never cache absence.
        var groups = Slimefun.getRegistry().getAllItemGroups();
        int index = registrationIndex;
        if (index >= 0 && index < groups.size() && equals(groups.get(index))) {
            return true;
        }

        int found = groups.indexOf(this);
        registrationIndex = found;
        return found >= 0;
    }

    /**
     * Returns the tier of this {@link ItemGroup}.
     * The tier determines the position of this {@link ItemGroup} in the {@link SlimefunGuide}.
     *
     * @return the tier of this {@link ItemGroup}
     */
    public int getTier() {
        return tier;
    }

    /**
     * Assigns one high-level guide category to every item in this group.
     *
     * <p>This mirrors the Slimefun5 category declaration API while keeping Slimefun4's existing
     * {@link ItemGroup} layout intact. Addons should normally call this once during setup.
     *
     * @param categoryId
     *            category id such as {@code machines}, or {@code null} to clear it
     * @return this group for fluent setup
     */
    public @Nonnull ItemGroup setCategory(@Nullable String categoryId) {
        this.categoryId = categoryId;
        return this;
    }

    /**
     * Returns the high-level guide category declared for this group.
     *
     * @return category id, or {@code null} when this group did not declare one
     */
    public @Nullable String getCategoryId() {
        return categoryId;
    }

    /**
     * @deprecated Use {@link #setCategory(String)}. Kept for source/runtime compatibility with addons
     *             that used Slimefun5's earlier theme terminology.
     */
    @Deprecated
    public @Nonnull ItemGroup setTheme(@Nullable String themeId) {
        return setCategory(themeId);
    }

    /**
     * @deprecated Use {@link #getCategoryId()}.
     */
    @Deprecated
    public @Nullable String getThemeId() {
        return categoryId;
    }

    /**
     * This sets the tier of this {@link ItemGroup}.
     * The tier determines the position of this {@link ItemGroup} in the {@link SlimefunGuide}.
     *
     * @param tier
     *            The tier for this {@link ItemGroup}
     */
    public void setTier(int tier) {
        this.tier = tier;

        // Refresh ItemGroup order if already registered.
        if (isRegistered()) {
            sortCategoriesByTier();
        }
    }

    /**
     * This refreshes the {@link ItemGroup} order.
     */
    private void sortCategoriesByTier() {
        List<ItemGroup> categories = Slimefun.getRegistry().getAllItemGroups();

        // A group may override its name or change its icon between registrations.
        // Scope this to one sort so later registrations and tier changes see updated labels.
        var names = new IdentityHashMap<ItemGroup, String>(categories.size());

        // Keep Slimefun's built-in categories in their established registration order,
        // then sort addon categories alphabetically inside the same tier.
        // Collections.sort is stable, so built-in categories with equal keys retain
        // their original order while expansions become predictable for players.
        Collections.sort(
                categories,
                Comparator.comparingInt(ItemGroup::getTier)
                        .thenComparing(ItemGroup::isAddonItemGroup)
                        .thenComparing(
                                group -> group.isAddonItemGroup()
                                        ? names.computeIfAbsent(group, ItemGroup::getUnlocalizedName)
                                        : "",
                                String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(
                                group -> group.isAddonItemGroup()
                                        ? group.getKey().toString()
                                        : "",
                                String.CASE_INSENSITIVE_ORDER));
    }

    private boolean isAddonItemGroup() {
        return addon != null && addon != Slimefun.instance();
    }

    /**
     * This returns the {@link SlimefunAddon} which has registered this {@link ItemGroup}.
     * Or null if it has not been registered yet.
     *
     * @return The {@link SlimefunAddon} or null if unregistered
     */
    public final @Nullable SlimefunAddon getAddon() {
        return addon;
    }

    /**
     * Adds the given {@link SlimefunItem} to this {@link ItemGroup}.
     *
     * @param item
     *            the {@link SlimefunItem} that should be added to this {@link ItemGroup}
     */
    public void add(@Nonnull SlimefunItem item) {
        Validate.notNull(item, "Cannot add null Items to an ItemGroup!");

        if (items.contains(item)) {
            // Ignore duplicate entries
            return;
        }

        if (isRegistered()
                && !isCrossAddonItemGroup()
                && !item.getAddon().getName().equals(this.addon.getName())) {
            item.warn("This item does not belong into ItemGroup " + this + " as that group belongs to "
                    + this.addon.getName());
        }

        items.add(item);
    }

    /**
     * Removes the given {@link SlimefunItem} from this {@link ItemGroup}.
     *
     * @param item
     *            the {@link SlimefunItem} that should be removed from this {@link ItemGroup}
     */
    public void remove(@Nonnull SlimefunItem item) {
        Validate.notNull(item, "Cannot remove null from an ItemGroup!");
        items.remove(item);
    }

    /**
     * This method returns a localized display item of this {@link ItemGroup}
     * for the specified {@link Player}.
     *
     * @param p
     *            The Player to create this {@link ItemStack} for
     *
     * @return A localized display item for this {@link ItemGroup}
     */
    public @Nonnull ItemStack getItem(@Nonnull Player p) {
        return new CustomItemStack(item, meta -> {
            String name = Slimefun.getLocalization().getItemGroupName(p, getKey());

            if (name == null) {
                name = legacyString(item.getItemMeta().displayName());
            }

            // The category icon can have been cached before texture adoption.
            // Apply only its own configured identity to the display metadata.
            Slimefun.getItemDataService()
                    .getItemData(meta)
                    .ifPresent(id -> Slimefun.getItemTextureService().setTexture(meta, id));
            meta.displayName(legacyText(name)
                    .color(this instanceof SeasonalItemGroup ? NamedTextColor.GOLD : NamedTextColor.YELLOW));
            meta.lore(List.of(
                    Component.empty(),
                    Component.text("\u21E8 ", NamedTextColor.GRAY)
                            .append(legacyText(
                                            Slimefun.getLocalization().getMessage(p, "guide.tooltips.open-itemgroup"))
                                    .color(NamedTextColor.GREEN))));
        });
    }

    /**
     * This method makes Walshy happy.
     * It adds a way to get the name of an {@link ItemGroup} without localization nor coloring.
     *
     * @return The unlocalized name of this {@link ItemGroup}
     */
    public @Nonnull String getUnlocalizedName() {
        // Paper converts native names to Adventure components on every read. Its native
        // similarity check includes the name and avoids that conversion between registrations.
        IconLabel cached = lastLabel;
        if (cached != null && item.isSimilar(cached.snapshot())) return cached.text();

        Component displayName = item.getData(DataComponentTypes.CUSTOM_NAME);
        if (displayName == null) {
            // Metadata-only wrappers may expose a name outside the native components.
            lastLabel = null;
            Component fallback = item.getItemMeta().displayName();
            return fallback == null
                    ? ""
                    : PlainTextComponentSerializer.plainText().serialize(fallback);
        }

        String text = PlainTextComponentSerializer.plainText().serialize(displayName);
        try {
            // Use a plain comparison target. Paper can reject nested addon delegates passed as
            // the argument to isSimilar, and an addon clone may rewrite its own metadata.
            ItemStack snapshot = new ItemStack(item.getType());
            lastLabel = snapshot.setItemMeta(item.getItemMeta()) && item.isSimilar(snapshot)
                    ? new IconLabel(snapshot, text)
                    : null;
        } catch (UnsupportedOperationException unsupported) {
            // A read-only addon icon may not support comparison.
            lastLabel = null;
        }
        return text;
    }

    private static Component legacyText(String value) {
        return LegacyComponentSerializer.legacySection().deserialize(value).decoration(TextDecoration.ITALIC, false);
    }

    private static String legacyString(@Nullable Component value) {
        return value == null ? "" : LegacyComponentSerializer.legacySection().serialize(value);
    }

    /**
     * This returns the localized display name of this {@link ItemGroup} for the given {@link Player}.
     * The method will fall back to {@link #getUnlocalizedName()} if no translation was found.
     *
     * @param p
     *            The {@link Player} who to translate the name for
     *
     * @return The localized name of this {@link ItemGroup}
     */
    public @Nonnull String getDisplayName(@Nonnull Player p) {
        String localized = Slimefun.getLocalization().getItemGroupName(p, getKey());

        if (localized != null) {
            return localized;
        } else {
            return getUnlocalizedName();
        }
    }

    /**
     * Returns all instances of {@link SlimefunItem} bound to this {@link ItemGroup}.
     *
     * @return the list of SlimefunItems bound to this {@link ItemGroup}
     */
    public @Nonnull List<SlimefunItem> getItems() {
        return items;
    }

    /**
     * This method returns whether a given {@link SlimefunItem} exists in this {@link ItemGroup}.
     *
     * @param item
     *            The {@link SlimefunItem} to find
     *
     * @return Whether the given {@link SlimefunItem} was found in this {@link ItemGroup}
     */
    public boolean contains(@Nullable SlimefunItem item) {
        return item != null && items.contains(item);
    }

    /**
     * This method returns whether this {@link ItemGroup} can be accessed
     * by the given {@link Player}. If an {@link ItemGroup} is not accessible,
     * it will not show up in the {@link SlimefunGuide} nor will items from this
     * {@link ItemGroup} show up in the guide search.
     *
     * @param p
     *            The {@link Player} to check for
     *
     * @return Whether this {@link ItemGroup} is accessible by the given {@link Player}
     */
    public boolean isAccessible(@Nonnull Player p) {
        return true;
    }

    /**
     * This method returns whether this {@link ItemGroup} can be viewed
     * by the given {@link Player}. Empty {@link ItemGroup ItemGroups} will not
     * be visible. This includes {@link ItemGroup ItemGroups} where every {@link SlimefunItem}
     * is disabled. If an {@link ItemGroup} is not accessible by the {@link Player},
     * see {@link #isAccessible(Player)}, this method will also return false.
     *
     * @param p
     *            The {@link Player} to check for
     *
     * @return Whether this {@link ItemGroup} is visible to the given {@link Player}
     */
    public boolean isVisible(@Nonnull Player p) {
        if (items.isEmpty() || !isAccessible(p)) {
            return false;
        }

        for (SlimefunItem slimefunItem : getItems()) {
            /*
             * If any item for this item group is visible,
             * the item group itself is also visible.
             * Empty item groups are not displayed.
             */
            if (!slimefunItem.isHidden() && !slimefunItem.isDisabledIn(p.getWorld())) {
                return true;
            }
        }

        return false;
    }

    /**
     * Returns if items from other addons are allowed to be
     * added to this {@link ItemGroup}.
     *
     * @return true if items from other addons are allowed to be added to this {@link ItemGroup}.
     */
    public boolean isCrossAddonItemGroup() {
        return crossAddonItemGroup;
    }

    /**
     * This method will set if this {@link ItemGroup} will
     * allow {@link SlimefunItem}s from other addons to
     * be added, without a warning, into the group. False by default.
     * If set to true, Slimefun will not warn about items being added.
     *
     * @param crossAddonItemGroup
     *                          Whether items from another addon are allowable
     */
    public void setCrossAddonItemGroup(boolean crossAddonItemGroup) {
        this.crossAddonItemGroup = crossAddonItemGroup;
    }

    @Override
    public final boolean equals(Object obj) {
        if (obj instanceof ItemGroup group) {
            return group.getKey().equals(this.getKey());
        } else {
            return false;
        }
    }

    @Override
    public final int hashCode() {
        return key.hashCode();
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " {" + key + ",tier=" + tier + "}";
    }

    /**
     * This method checks whether this {@link ItemGroup} will be hidden for the specified
     * {@link Player}.
     *
     * Categories are hidden if all of their items have been disabled.
     *
     * @param p
     *            The {@link Player} to check for
     *
     * @return Whether this {@link ItemGroup} will be hidden to the given {@link Player}
     */
    @Deprecated
    public boolean isHidden(@Nonnull Player p) {
        return !isVisible(p);
    }
}
