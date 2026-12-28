package io.github.thebusybiscuit.slimefun4.core.services;

import io.github.bakedlibs.dough.collections.OptionalMap;
import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.MinecraftVersion;
import io.github.thebusybiscuit.slimefun4.api.SlimefunAddon;
import io.github.thebusybiscuit.slimefun4.api.annotations.SlimefunInternal;
import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.apache.commons.lang.Validate;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * This Service is responsible for disabling a {@link SlimefunItem} in a certain {@link World}.
 *
 * @author TheBusyBiscuit
 *
 */
public class PerWorldSettingsService {

    private final Slimefun plugin;

    private final OptionalMap<UUID, Set<String>> disabledItems = new OptionalMap<>(HashMap::new);
    private final Map<SlimefunAddon, Set<String>> enabledAddons = new HashMap<>();
    private final Set<UUID> disabledWorlds = new HashSet<>();

    private Map<UUID, FileConfiguration> registrationReads;

    public PerWorldSettingsService(@Nonnull Slimefun plugin) {
        this.plugin = plugin;
    }

    // Addons can create worlds and query rules while other addons are still registering.
    // Answer those reads from the file, without committing a partial registry to disk or memory.
    @SlimefunInternal
    public void beginRegistration() {
        registrationReads = new HashMap<>();
    }

    @SlimefunInternal
    public void finishRegistration(@Nonnull Iterable<World> worlds) {
        registrationReads = null;
        load(worlds);
    }

    @Nullable private FileConfiguration registrationRules(World world) {
        // Explicit loads, saves and runtime edits keep their normal authoritative state.
        if (registrationReads == null || disabledItems.containsKey(world.getUID())) {
            return null;
        }

        return registrationReads.computeIfAbsent(world.getUID(), id -> {
            File file = worldFile(world);
            try {
                return readConfig(file, readContents(file)).getConfiguration();
            } catch (IOException | InvalidConfigurationException e) {
                logReadFailure(file, world, e);
                var blocked = new YamlConfiguration();
                blocked.set("enabled", false);
                return blocked;
            }
        });
    }

    private static boolean allowed(FileConfiguration rules, String path) {
        return Boolean.TRUE.equals(rules.get(path, Boolean.TRUE));
    }

    private void logReadFailure(File file, World world, Exception error) {
        plugin.getLogger()
                .log(
                        Level.SEVERE,
                        "Cannot read " + file + ". Slimefun is disabled in " + world.getName()
                                + " until the file is repaired and reloaded.",
                        error);
    }

    /**
     * This method will forcefully load all currently active Worlds to load up their settings.
     *
     * @param worlds
     *            An {@link Iterable} of {@link World Worlds} to load
     */
    public void load(@Nonnull Iterable<World> worlds) {
        // Only reuse identical input within this registry pass. World state stays independent.
        var batch = new WorldLoader();
        for (World world : worlds) {
            Validate.notNull(world, "Cannot load a world that is null");
            disabledItems.computeIfAbsent(world.getUID(), id -> batch.load(world));
        }
    }

    /**
     * This method loads the given {@link World} if it was not loaded before.
     *
     * @param world
     *            The {@link World} to load
     */
    public void load(@Nonnull World world) {
        Validate.notNull(world, "Cannot load a world that is null");
        disabledItems.computeIfAbsent(world.getUID(), id -> loadWorldFromConfig(world));
    }

    /**
     * This method checks whether the given {@link SlimefunItem} is enabled in the given {@link World}.
     *
     * @param world
     *            The {@link World} to check
     * @param item
     *            The {@link SlimefunItem} that should be checked
     *
     * @return Whether the given {@link SlimefunItem} is enabled in that {@link World}
     */
    public boolean isEnabled(@Nonnull World world, @Nonnull SlimefunItem item) {
        Validate.notNull(world, "The world cannot be null");
        Validate.notNull(item, "The SlimefunItem cannot be null");

        FileConfiguration rules = registrationRules(world);
        if (rules != null) {
            if (!allowed(rules, "enabled")) {
                return false;
            }
            // A direct API caller can supply an unregistered definition. Its owner
            // is not available yet, so resolve the rule by ID as in the final set.
            SlimefunItem definition = item;
            if (item.getState() == ItemState.UNREGISTERED) {
                definition = Slimefun.getRegistry().getEnabledSlimefunItems().stream()
                        .filter(candidate -> candidate != null && item.getId().equals(candidate.getId()))
                        .findFirst()
                        .orElse(null);
                if (definition == null) {
                    return true;
                }
            }
            String prefix = definition.getAddon().getName().toLowerCase(Locale.ROOT) + '.';
            return allowed(rules, prefix + "enabled") && allowed(rules, prefix + item.getId());
        }

        Set<String> items = disabledItems.computeIfAbsent(world.getUID(), id -> loadWorldFromConfig(world));

        if (disabledWorlds.contains(world.getUID())) {
            return false;
        }

        return !items.contains(item.getId());
    }

    /**
     * This method enables or disables the given {@link SlimefunItem} in the specified {@link World}.
     *
     * @param world
     *            The {@link World} in which to disable or enable the given {@link SlimefunItem}
     * @param item
     *            The {@link SlimefunItem} to enable or disable
     * @param enabled
     *            Whether the given {@link SlimefunItem} should be enabled in that world
     */
    public void setEnabled(@Nonnull World world, @Nonnull SlimefunItem item, boolean enabled) {
        Validate.notNull(world, "The world cannot be null");
        Validate.notNull(item, "The SlimefunItem cannot be null");

        Set<String> items = disabledItems.computeIfAbsent(world.getUID(), id -> loadWorldFromConfig(world));

        if (enabled) {
            items.remove(item.getId());
        } else {
            items.add(item.getId());
        }
    }

    /**
     * This method enables or disables the given {@link World}.
     *
     * @param world
     *            The {@link World} to enable or disable
     * @param enabled
     *            Whether this {@link World} should be enabled or not
     */
    public void setEnabled(@Nonnull World world, boolean enabled) {
        Validate.notNull(world, "null is not a valid World");
        load(world);

        if (enabled) {
            disabledWorlds.remove(world.getUID());
        } else {
            disabledWorlds.add(world.getUID());
        }
    }

    /**
     * This checks whether the given {@link World} is enabled or not.
     *
     * @param world
     *            The {@link World} to check
     *
     * @return Whether this {@link World} is enabled
     */
    public boolean isWorldEnabled(@Nonnull World world) {
        Validate.notNull(world, "null is not a valid World");
        FileConfiguration rules = registrationRules(world);
        if (rules != null) {
            return allowed(rules, "enabled");
        }
        load(world);

        return !disabledWorlds.contains(world.getUID());
    }

    /**
     * This method checks whether the given {@link SlimefunAddon} is enabled in that {@link World}.
     *
     * @param world
     *            The {@link World} to check
     * @param addon
     *            The {@link SlimefunAddon} to check
     *
     * @return Whether this addon is enabled in that {@link World}
     */
    public boolean isAddonEnabled(@Nonnull World world, @Nonnull SlimefunAddon addon) {
        Validate.notNull(world, "World cannot be null");
        Validate.notNull(addon, "Addon cannot be null");
        FileConfiguration rules = registrationRules(world);
        if (rules != null) {
            return allowed(rules, "enabled")
                    && Slimefun.getRegistry().getEnabledSlimefunItems().stream()
                            .anyMatch(item -> item != null && addon.equals(item.getAddon()))
                    && allowed(rules, addon.getName().toLowerCase(Locale.ROOT) + ".enabled");
        }
        return isWorldEnabled(world)
                && enabledAddons.getOrDefault(addon, Collections.emptySet()).contains(world.getName());
    }

    /**
     * This will forcefully save the settings for that {@link World}.
     * This should only be called if you altered the settings while the {@link Server} was still running.
     * This writes to a {@link File} so it can be a heavy operation.
     *
     * @param world
     *            The {@link World} to save
     */
    public void save(@Nonnull World world) {
        Validate.notNull(world, "Cannot save a World that does not exist");
        Set<String> items = disabledItems.computeIfAbsent(world.getUID(), id -> loadWorldFromConfig(world));

        Config config;
        try {
            File file = worldFile(world);
            config = readConfig(file, readContents(file));
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().log(Level.SEVERE, "Cannot safely update world settings for " + world.getName(), e);
            return;
        }

        for (SlimefunItem item : Slimefun.getRegistry().getEnabledSlimefunItems()) {
            if (item != null) {
                String addon = item.getAddon().getName().toLowerCase(Locale.ROOT);
                config.setValue(addon + '.' + item.getId(), !items.contains(item.getId()));
            }
        }

        config.save();
    }

    @Nonnull
    private Set<String> loadWorldFromConfig(@Nonnull World world) {
        Validate.notNull(world, "Cannot load a World that does not exist");

        return new WorldLoader().load(world);
    }

    // Use the same location as Dough's Config(plugin, relativeName), including on
    // installations where the server's plugin directory has been customized.
    private File worldFile(World world) {
        return new File("plugins/" + plugin.getName().replace(' ', '_'), "world-settings/" + world.getName() + ".yml");
    }

    private static String readContents(File file) throws IOException {
        return Files.notExists(file.toPath()) ? "" : Files.readString(file.toPath());
    }

    private static Config readConfig(File file, String yaml) throws InvalidConfigurationException {
        var configuration = new YamlConfiguration();
        configuration.loadFromString(yaml);
        return new Config(file, (FileConfiguration) configuration);
    }

    // Only used for empty files within one batch. After the first save the tree is
    // complete and never edited. If the serializer includes the world-specific
    // header, let it render a fresh document for each destination.
    private static final class WorldDefaults extends YamlConfiguration {
        private String rendered;

        @Override
        public @Nonnull String saveToString() {
            if (options().parseComments()) {
                return super.saveToString();
            }
            if (rendered == null) {
                rendered = super.saveToString();
            }
            return rendered;
        }
    }

    private final class WorldLoader {
        private String previous;
        private Set<String> exclusions;
        private Set<SlimefunAddon> owners;
        private Config completed;

        private Set<String> load(World world) {
            File file = worldFile(world);
            String name = world.getName();
            String yaml;
            Config config;
            try {
                yaml = readContents(file);
                if (yaml.equals(previous)) {
                    rememberOwners(name, owners);
                    if (completed != null) {
                        saveDefaults(completed, file, name);
                    }
                    return new LinkedHashSet<>(exclusions);
                }
                config = yaml.isEmpty()
                        ? new Config(file, (FileConfiguration) new WorldDefaults())
                        : readConfig(file, yaml);
            } catch (IOException | InvalidConfigurationException e) {
                // A parse failure is not an empty policy. Never write defaults over it.
                logReadFailure(file, world, e);
                disabledWorlds.add(world.getUID());
                return new LinkedHashSet<>();
            }

            Set<String> items = new LinkedHashSet<>();
            boolean changed = enableIfMissing(config, "enabled");

            if (config.getBoolean("enabled")) {
                Set<SlimefunAddon> enabled = new HashSet<>();
                changed |= loadItemsFromWorldConfig(config, items, enabled);
                rememberOwners(name, enabled);
                previous = yaml;
                exclusions = Set.copyOf(items);
                owners = enabled;
                completed = changed ? config : null;
                if (changed) {
                    saveDefaults(config, file, name);
                }
            } else {
                disabledWorlds.add(world.getUID());
            }

            return items;
        }

        private void saveDefaults(Config config, File file, String name) {
            if (Slimefun.getMinecraftVersion() == MinecraftVersion.UNIT_TEST) {
                return;
            }
            // The same incomplete document may appear in several worlds. Always save
            // through Bukkit with the current world's header and destination.
            config.getConfiguration()
                    .options()
                    .setHeader(
                            List.of(
                                    "This file is used to disable certain items in a particular world.",
                                    "You can set any item to 'false' to disable it in the world '" + name + "'.",
                                    "You can also disable an entire addon from Slimefun by setting the respective",
                                    "value of 'enabled' for that Addon.",
                                    "",
                                    "Items which are disabled in this world will not show up in the Slimefun Guide.",
                                    "You won't be able to use these items either. Using them will result in a warning message."))
                    .parseComments(true);
            config.save(file);
        }

        private void rememberOwners(String name, Set<SlimefunAddon> enabled) {
            for (SlimefunAddon owner : enabled) {
                enabledAddons.computeIfAbsent(owner, key -> new HashSet<>()).add(name);
            }
        }
    }

    private static boolean enableIfMissing(Config config, String path) {
        if (config.contains(path)) {
            return false;
        }
        config.setValue(path, true);
        return true;
    }

    private boolean loadItemsFromWorldConfig(Config config, Set<String> items, Set<SlimefunAddon> enabled) {
        boolean changed = false;
        Map<SlimefunAddon, String> prefixes = new HashMap<>();
        for (SlimefunItem item : Slimefun.getRegistry().getEnabledSlimefunItems()) {
            if (item == null) {
                continue;
            }
            SlimefunAddon owner = item.getAddon();
            String prefix = prefixes.get(owner);
            if (prefix == null) {
                prefix = owner.getName().toLowerCase(Locale.ROOT) + '.';
                prefixes.put(owner, prefix);
                changed |= enableIfMissing(config, prefix + "enabled");
                if (config.getBoolean(prefix + "enabled")) {
                    enabled.add(owner);
                }
            }

            String itemKey = prefix + item.getId();
            Object value = config.getValue(itemKey);
            if (value == null) {
                config.setValue(itemKey, true);
                value = Boolean.TRUE;
                changed = true;
            }
            if (!enabled.contains(owner) || !Boolean.TRUE.equals(value)) {
                items.add(item.getId());
            }
        }
        return changed;
    }
}
