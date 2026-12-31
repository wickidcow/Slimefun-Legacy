package io.github.thebusybiscuit.slimefun4.core.services;

import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.apache.commons.lang.Validate;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permissible;
import org.bukkit.permissions.Permission;

/**
 * This Service is responsible for handling the {@link Permission} of a
 * {@link SlimefunItem}.
 *
 * You can set up these {@link Permission} nodes inside the {@code permissions.yml} file.
 *
 * @author TheBusyBiscuit
 *
 */
public class PermissionsService {

    private final Map<String, String> permissions = new HashMap<>();
    private final Config config;
    private boolean pendingDefaults;

    public PermissionsService(@Nonnull Slimefun plugin) {
        config = new Config(plugin, "permissions.yml");

        config.getConfiguration()
                .options()
                .setHeader(
                        List.of(
                                "This file is used to assign permission nodes to items from Slimefun or any of its addons.",
                                "To assign an item a certain permission node you simply have to set the 'permission' attribute",
                                "to your desired permission node.",
                                "You can also customize the text that is displayed when a Player does not have that permission."))
                .parseComments(true);
    }

    /**
     * This method registers the given {@link Iterable} of {@link SlimefunItem}s
     * for use with this {@link PermissionsService}.
     *
     * @param items An {@link Iterable} of {@link SlimefunItem}s to register
     * @param save  Whether to save the default values to our permissions file
     */
    public void update(@Nonnull Iterable<SlimefunItem> items, boolean save) {
        for (SlimefunItem item : items) {
            update(item, false);
        }

        if (save) {
            saveDefaults();
        }
    }

    public void update(@Nonnull SlimefunItem item, boolean save) {
        Validate.notNull(item, "The Item should not be null!");

        String id = item.getId();
        String path = id + ".permission";
        // Existing permissions need only one traversal of the YAML path per item.
        String permission = config.getString(path);
        if (permission == null && !config.contains(path)) {
            config.setValue(path, "none");
            permission = config.getString(path);
            pendingDefaults = true;
        }
        String lore = id + ".lore";
        if (!config.contains(lore)) {
            config.setValue(lore, new String[] {"&rYou do not have the permission", "&rto access this item."});
            pendingDefaults = true;
        }

        permissions.put(id, permission);

        if (save) {
            saveDefaults();
        }
    }

    // A batch can follow single-item registrations made with save=false.
    // Only serialize when defaults are pending. Explicit save() still writes edits.
    private void saveDefaults() {
        if (pendingDefaults) {
            config.save();
            pendingDefaults = false;
        }
    }

    /**
     * This method checks whether the given {@link Permissible} has the {@link Permission}
     * to access the given {@link SlimefunItem}.
     *
     * @param p
     *            The {@link Permissible} to check
     * @param item
     *            The {@link SlimefunItem} in question
     *
     * @return Whether the {@link Permissible} has the required {@link Permission}
     */
    public boolean hasPermission(Permissible p, SlimefunItem item) {
        if (item == null) {
            // Failsafe
            return true;
        }

        String permission = permissions.get(item.getId());
        return permission == null || permission.equals("none") || p.hasPermission(permission);
    }

    /**
     * This returns the associated {@link Permission} with the given {@link SlimefunItem}.
     * It actually returns an {@link Optional}, {@link Optional#empty()} means that there was no
     * {@link Permission} set for the given {@link SlimefunItem}
     *
     * @param item
     *            The {@link SlimefunItem} to retrieve the {@link Permission} for.
     *
     * @return An {@link Optional} holding the {@link Permission} as a {@link String} or an empty {@link Optional}
     */
    @Nonnull
    public Optional<String> getPermission(@Nonnull SlimefunItem item) {
        Validate.notNull(item, "Cannot get permissions for null");
        String permission = permissions.get(item.getId());

        if (permission == null || permission.equals("none")) {
            return Optional.empty();
        } else {
            return Optional.of(permission);
        }
    }

    /**
     * This method sets the {@link Permission} for a given {@link SlimefunItem}.
     *
     * @param item
     *            The {@link SlimefunItem} to modify
     * @param permission
     *            The {@link Permission} to set
     */
    public void setPermission(@Nonnull SlimefunItem item, @Nullable String permission) {
        Validate.notNull(item, "You cannot set the permission for null");
        permissions.put(item.getId(), permission != null ? permission : "none");
    }

    /**
     * This saves every configured {@link Permission} to the permissions {@link File}.
     */
    public void save() {
        for (Map.Entry<String, String> entry : permissions.entrySet()) {
            config.setValue(entry.getKey() + ".permission", entry.getValue());
        }

        config.save();
    }

    /**
     * This returns the lore to display for a given {@link SlimefunItem} when a {@link Player}
     * does not have the required permission node.
     *
     * @param item
     *            The {@link SlimefunItem}
     *
     * @return The configured lore to display
     */
    public @Nonnull List<String> getLore(@Nonnull SlimefunItem item) {
        return config.getStringList(item.getId() + ".lore");
    }
}
