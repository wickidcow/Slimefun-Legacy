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
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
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
import org.bukkit.configuration.ConfigurationSection;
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
        Object value = rules.get(path);
        return value == null ? validParents(rules, path) : Boolean.TRUE.equals(value);
    }

    // Bukkit returns null for both a missing path and a path below a scalar. Setting the
    // latter silently replaces the original rule with a new section.
    private static boolean validParents(ConfigurationSection rules, String path) {
        for (int dot = path.indexOf('.'); dot >= 0; dot = path.indexOf('.', dot + 1)) {
            Object parent = rules.get(path.substring(0, dot));
            if (parent == null) return true;
            if (!(parent instanceof ConfigurationSection)) return false;
        }
        return true;
    }

    private static void setRule(ConfigurationSection rules, String path, boolean enabled)
            throws InvalidConfigurationException {
        Object previous = rules.get(path);
        boolean writable = previous == null ? validParents(rules, path) : previous instanceof Boolean;
        if (!writable) {
            throw new InvalidConfigurationException("Cannot safely write world setting " + path);
        }
        rules.set(path, enabled);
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
            for (SlimefunItem item : Slimefun.getRegistry().getEnabledSlimefunItems()) {
                if (item != null) {
                    String key = item.getAddon().getName().toLowerCase(Locale.ROOT) + '.' + item.getId();
                    setRule(config.getConfiguration(), key, !items.contains(item.getId()));
                }
            }
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().log(Level.SEVERE, "Cannot safely update world settings for " + world.getName(), e);
            return;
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

    private static byte[] readContents(File file) throws IOException {
        return Files.notExists(file.toPath()) ? new byte[0] : Files.readAllBytes(file.toPath());
    }

    private static Config readConfig(File file, byte[] yaml)
            throws InvalidConfigurationException, CharacterCodingException {
        // Keep Files.readString's strict decoding. Replacing malformed bytes could enable an item
        // or write a damaged policy back to disk.
        String contents = StandardCharsets.UTF_8
                .newDecoder()
                .decode(ByteBuffer.wrap(yaml))
                .toString();
        var configuration = new YamlConfiguration();
        configuration.loadFromString(contents);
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
        private byte[] previous;
        private Set<String> exclusions;
        private Set<SlimefunAddon> owners;
        private Config completed;

        private Set<String> load(World world) {
            File file = worldFile(world);
            String name = world.getName();
            try {
                byte[] yaml = readContents(file);
                // Many worlds use identical policies. Compare before decoding and only reuse a successful read.
                if (Arrays.equals(yaml, previous)) {
                    rememberOwners(name, owners);
                    if (completed != null) {
                        saveDefaults(completed, file, name);
                    }
                    return new LinkedHashSet<>(exclusions);
                }
                Config config = yaml.length == 0
                        ? new Config(file, (FileConfiguration) new WorldDefaults())
                        : readConfig(file, yaml);
                Set<String> items = new LinkedHashSet<>();
                var rules = config.getConfiguration();
                boolean changed = enableIfMissing(rules, "enabled");
                if (!rules.getBoolean("enabled")) {
                    disabledWorlds.add(world.getUID());
                    return items;
                }

                Set<SlimefunAddon> enabled = new HashSet<>();
                changed |= loadItemsFromWorldConfig(rules, items, enabled);
                rememberOwners(name, enabled);
                previous = yaml;
                exclusions = Set.copyOf(items);
                owners = enabled;
                completed = changed ? config : null;
                if (changed) {
                    saveDefaults(config, file, name);
                }
                return items;
            } catch (IOException | InvalidConfigurationException e) {
                // A malformed policy must never be saved or become another world's baseline.
                logReadFailure(file, world, e);
                disabledWorlds.add(world.getUID());
                return new LinkedHashSet<>();
            }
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

    private static boolean enableIfMissing(ConfigurationSection rules, String path)
            throws InvalidConfigurationException {
        if (rules.contains(path)) return false;
        setRule(rules, path, true);
        return true;
    }

    private boolean loadItemsFromWorldConfig(ConfigurationSection rules, Set<String> items, Set<SlimefunAddon> enabled)
            throws InvalidConfigurationException {
        boolean changed = false;
        Map<SlimefunAddon, ConfigurationSection> sections = new HashMap<>();
        for (SlimefunItem item : Slimefun.getRegistry().getEnabledSlimefunItems()) {
            if (item == null) {
                continue;
            }
            SlimefunAddon owner = item.getAddon();
            ConfigurationSection section = sections.get(owner);
            if (section == null) {
                String name = owner.getName().toLowerCase(Locale.ROOT);
                changed |= enableIfMissing(rules, name + ".enabled");
                section = rules.getConfigurationSection(name);
                if (section == null) {
                    throw new InvalidConfigurationException("Missing world settings section for " + name);
                }
                sections.put(owner, section);
                if (section.getBoolean("enabled")) {
                    enabled.add(owner);
                }
            }

            String id = item.getId();
            Object value = section.get(id);
            if (value == null) {
                setRule(section, id, true);
                value = Boolean.TRUE;
                changed = true;
            }
            if (!enabled.contains(owner) || !Boolean.TRUE.equals(value)) {
                items.add(id);
            }
        }
        return changed;
    }
}
