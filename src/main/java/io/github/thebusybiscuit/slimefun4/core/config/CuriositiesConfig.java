package io.github.thebusybiscuit.slimefun4.core.config;

import io.github.thebusybiscuit.slimefun4.core.services.ResourcePackOwnershipMode;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Dedicated configuration access for Adventurer's Curios and related Slimefun Legacy addon-style features.
 *
 * <p>This deliberately stays separate from Slimefun's generic {@code config.yml} so Legacy-only gameplay additions
 * do not leak their settings into the core configuration surface.
 */
public final class CuriositiesConfig {

    public static final String FILE_NAME = "configSFLAddons.yml";

    private static final int CURRENT_CONFIG_VERSION = 3;
    private static final String CONFIG_VERSION_PATH = "config-version";
    private static final String RESOURCE_PACK_GUIDE_MARKER =
            "# Slimefun Legacy resource-pack safety guide (config-version 1)";
    private static final String RESOURCE_PACK_OWNERSHIP_GUIDE_MARKER =
            "# Slimefun Legacy resource-pack ownership mode (config-version 2)";
    private static final String RETIRED_FILE_NAME = "curiosities.yml";
    private static final String LEGACY_MODULE_TOGGLE = "options.enable-non-original-slimefun-additions";
    private static final String LEGACY_ADDITIONS_ROOT = "SlimefunLegacyAddition";
    private static final String LEGACY_BEACON_ROOT = LEGACY_ADDITIONS_ROOT + ".PoweredBeacon";
    private static final String LEGACY_RESOURCE_PACK_ROOT = "resource-pack";
    private static final String DEFAULT_RESOURCE_PACK_URL =
            "https://github.com/wickidcow/SFL_RP_Official/releases/latest/download/SlimefunLegacyRP.zip";
    private static final Set<String> RETIRED_RESOURCE_PACK_URLS = Set.of(
            "https://cdn.modrinth.com/data/TznkVJky/versions/nwij66MR/Slimefun-ResourcePack.zip",
            "http://overlord.kicks-ass.org:8163/SlimefunLegacyRP.zip",
            "https://github.com/wickidcow/SFL_ResourePack_UnOfficial/releases/latest/download/SlimefunLegacyRP.zip",
            "https://github.com/wickidcow/Slimefun-Legacy/releases/latest/download/SlimefunLegacy-ResourcePack-1.21.11-26.3.zip");

    private static CuriositiesConfig config;

    private final Slimefun plugin;
    private final File file;
    private YamlConfiguration yaml;
    private boolean dirty;

    private CuriositiesConfig(@Nonnull Slimefun plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), FILE_NAME);
        initialize();
    }

    /**
     * Returns the lazily loaded Slimefun Legacy addons configuration.
     *
     * <p>Fresh installations receive the bundled {@code configSFLAddons.yml} with Curiosities disabled by default.
     * Existing installations are migrated from the retired {@code curiosities.yml} file first, or from the former
     * generic {@code config.yml} keys when those keys are still present. An existing explicit enabled value is
     * preserved, but the migration never opts a server into Curiosities merely because Slimefun was already installed.
     *
     * @return the Slimefun Legacy addons configuration
     */
    public static synchronized @Nonnull CuriositiesConfig getConfig() {
        if (config == null) {
            Slimefun plugin = Slimefun.instance();
            if (plugin == null) {
                throw new IllegalStateException("Cannot load " + FILE_NAME + " while Slimefun is disabled.");
            }
            config = new CuriositiesConfig(plugin);
        }

        return config;
    }

    private void initialize() {
        File retired = new File(plugin.getDataFolder(), RETIRED_FILE_NAME);
        boolean copiedRetiredConfig = false;
        boolean createdFromBundledResource = false;

        if (!file.isFile() && retired.isFile()) {
            try {
                Files.copy(retired.toPath(), file.toPath());
                copiedRetiredConfig = true;
                plugin.getLogger().info("Migrated " + RETIRED_FILE_NAME + " to " + FILE_NAME + ".");
            } catch (IOException exception) {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "Could not copy " + RETIRED_FILE_NAME + " to " + FILE_NAME
                                        + "; falling back to the bundled addons configuration.",
                                exception);
            }
        }

        if (!file.isFile()) {
            plugin.saveResource(FILE_NAME, false);
            createdFromBundledResource = true;
        }

        yaml = YamlConfiguration.loadConfiguration(file);
        dirty = false;

        // Do not restore the former Slimefun.isNewlyInstalled() auto-enable path here.
        // Creating configSFLAddons.yml must never opt a server into Curiosities by itself.
        if (createdFromBundledResource || (!copiedRetiredConfig && !contains("enabled"))) {
            boolean migrated = migrateLegacyCoreSettings();
            if (!migrated && !contains("enabled")) {
                setValue("enabled", false);
                save();
            }
        }

        migrateLegacyResourcePackSettings(createdFromBundledResource);
        migrateConfigVersion();
        migrateRetiredResourcePackUrl();
        ensureResourcePackDefaults();
    }

    /**
     * Applies one-time text-preserving migrations to configSFLAddons.yml.
     *
     * <p>The file version is intentionally independent from the plugin version. A normal Slimefun Legacy
     * update does not rewrite this file. Operator comments are only injected when this config schema version
     * advances, so server-owner formatting and notes are not churned on every startup.</p>
     */
    private void migrateConfigVersion() {
        int existingVersion = yaml.getInt(CONFIG_VERSION_PATH, 0);
        if (existingVersion >= CURRENT_CONFIG_VERSION) {
            return;
        }

        try {
            String contents = Files.readString(file.toPath(), StandardCharsets.UTF_8);
            contents = writeConfigVersion(contents);
            contents = writeResourcePackSafetyGuide(contents);
            contents = writeResourcePackOwnershipGuide(contents);
            contents = writeBeaconChunkLoadingGuide(contents);
            Files.writeString(file.toPath(), contents, StandardCharsets.UTF_8);

            yaml = YamlConfiguration.loadConfiguration(file);
            dirty = false;
            plugin.getLogger()
                    .info("Updated " + FILE_NAME + " config-version from " + existingVersion + " to "
                            + CURRENT_CONFIG_VERSION + " with the resource-pack safety and ownership steps.");
        } catch (IOException exception) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "Could not apply the one-time " + FILE_NAME + " config-version migration. "
                                    + "Existing settings were left unchanged.",
                            exception);
        }
    }

    private String writeConfigVersion(@Nonnull String contents) {
        String versionLine = CONFIG_VERSION_PATH + ": " + CURRENT_CONFIG_VERSION;
        var versionPattern = java.util.regex.Pattern.compile("(?m)^" + CONFIG_VERSION_PATH + "\\s*:\\s*.*$");
        var versionMatcher = versionPattern.matcher(contents);
        if (versionMatcher.find()) {
            return versionMatcher.replaceFirst(java.util.regex.Matcher.quoteReplacement(versionLine));
        }

        int enabledIndex = contents.indexOf("\nenabled:");
        if (enabledIndex >= 0) {
            int insertAt = enabledIndex + 1;
            return contents.substring(0, insertAt) + versionLine + "\n\n" + contents.substring(insertAt);
        }
        return versionLine + "\n\n" + contents;
    }

    /**
     * One-time, text-preserving migration of the historical global boolean.
     * An existing false selection becomes OFF; every other existing server
     * receives the safer ONLINE policy rather than retaining offline tickets.
     */
    static String writeBeaconChunkLoadingGuide(@Nonnull String contents) {
        if (java.util.regex.Pattern.compile("(?m)^    chunk-loading-mode\\s*:")
                .matcher(contents)
                .find()) {
            return contents;
        }

        var oldSwitch = java.util.regex.Pattern.compile(
                "(?mi)^    chunk-loading-enabled:[ \\t]*(true|false)(?:[ \\t]*#.*)?$")
                .matcher(contents);
        String guide = """
                \n    # Activator chunk tickets: ONLINE (default, any player on server), ALWAYS, or OFF.
                    # ONLINE releases beacon chunk tickets when the last player leaves.
                    # ALWAYS keeps selected beacon chunks running while the server is online.
                    # OFF removes Activator from the beacon GUI and releases its tickets.
                    # Old beacon settings, purchases and stored chunk selections remain intact.
                """;
        if (oldSwitch.find()) {
            String migrated = "false".equalsIgnoreCase(oldSwitch.group(1)) ? "OFF" : "ONLINE";
            int end = oldSwitch.end();
            return contents.substring(0, end) + guide + "    chunk-loading-mode: " + migrated + "\n"
                    + contents.substring(end);
        }

        // Very old custom configs may not contain the previous boolean.
        var beacon = java.util.regex.Pattern.compile("(?m)^  PoweredBeacon:[ \\t]*$")
                .matcher(contents);
        if (beacon.find()) {
            int end = beacon.end();
            return contents.substring(0, end) + guide + "    chunk-loading-mode: ONLINE\n"
                    + contents.substring(end);
        }
        return contents;
    }

    private String writeResourcePackSafetyGuide(@Nonnull String contents) {
        if (contents.contains(RESOURCE_PACK_GUIDE_MARKER)) {
            return contents;
        }

        int resourcePackIndex = contents.indexOf("\nresource-pack:");
        if (resourcePackIndex < 0) {
            resourcePackIndex = contents.indexOf("resource-pack:");
        }
        if (resourcePackIndex < 0) {
            return contents;
        }

        String guide = """
                # ---------------------------------------------------------------------------
                # Slimefun Legacy resource-pack safety guide (config-version 1)
                #
                # Optional Slimefun textures (v84 numeric pack)
                # Back up your server first. Include worlds, player data, plugin files and all databases.
                # Keep the original item-models.yml and test a restore on an isolated copy.
                #
                # Choose one sender under resource-pack. Leave the top-level enabled setting alone.
                # Slimefun delivery uses ownership-mode: legacy and enabled: true.
                # Set url to the matching direct Java ZIP and update sha1 if set.
                # For ItemsAdder or Oraxen, use ownership-mode: external and enabled: false.
                # Merge the matching assets into your combined pack and rebuild it.
                # Restart normally and reconnect with the updated pack.
                #
                # Fresh servers and artwork-only changes need no item repair.
                # Compare a new item with an older copy. If both look right, stop here.
                # If new items look wrong, check the client pack and item-models.yml first.
                # Preserve custom numbers and intentional zeros. After editing the YAML,
                # restart normally and test a new item again.
                #
                # For a server-wide update, choose one path. Review the scan and confirm
                # only in maintenance mode.
                # SYNC keeps the loaded item-models.yml. A configured 0 stays disabled.
                # Use this when only older items look wrong. Confirmation starts one pass immediately.
                #   /sf doctor rp sync scan
                #   /sf doctor rp sync confirm
                #
                # REFRESH adopts the official numbers and can enable zero mappings.
                # Keep the original file. After confirmation, stop normally and restart for one pass.
                #   /sf doctor rp refresh scan
                #   /sf doctor rp refresh confirm
                #
                # Check /sf doctor rp status and wait for the confirmed pass to finish.
                # Optional live repair lasts for this session. To catch eligible items as players
                # return and chunks load, run /sf doctor rp live confirm.
                # Use /sf doctor rp off or restart to end live repair. Completed repairs remain.
                #
                # DISABLING THE LEGACY PACK SENDER:
                # 1) Set resource-pack.enabled: false and restart normally.
                # 2) STOP THERE if another pack manager (ItemsAdder/Oraxen/etc.) still supplies
                #    the matching Slimefun models. Do NOT strip model data just because this sender is off.
                # 3) The sender toggle NEVER rewrites item-models.yml or stored ItemStacks.
                # 4) Servers specifically recovering from the historical v4.1.52 forced model migration
                #    or intentionally removing Legacy's bundled model IDs should use:
                #    /sf doctor item-models remove-resourcepack-texture-ids
                #    and follow Doctor's printed restart/cleanup steps.
                # 5) Never manually zero model mappings and mass-edit items without a backup and Doctor audit.
                # ---------------------------------------------------------------------------
                """;

        int insertAt = resourcePackIndex;
        if (contents.charAt(resourcePackIndex) == '\n') {
            insertAt++;
        }
        return contents.substring(0, insertAt) + guide + contents.substring(insertAt);
    }

    private String writeResourcePackOwnershipGuide(@Nonnull String contents) {
        int resourcePackIndex = contents.indexOf("\nresource-pack:");
        if (resourcePackIndex < 0) {
            resourcePackIndex = contents.indexOf("resource-pack:");
        }
        if (resourcePackIndex < 0) {
            return contents;
        }

        String updated = contents;
        if (!updated.contains(RESOURCE_PACK_OWNERSHIP_GUIDE_MARKER)) {
            String guide = """
                    # Slimefun Legacy resource-pack ownership mode (config-version 2)
                    # ownership-mode controls who is expected to DELIVER the Slimefun textures:
                    #   auto     = backwards-compatible; infer intent from resource-pack.enabled.
                    #   legacy   = Slimefun Legacy sends the configured ZIP.
                    #   external = ItemsAdder/Oraxen/proxy/server pack sends a combined pack.
                    #   none     = no Slimefun-textured pack is intentionally in use.
                    #
                    # IMPORTANT: ownership-mode does NOT directly rewrite item-models.yml or stored items.
                    # EXTERNAL is a valid setup with Legacy sender OFF and Slimefun model mappings ON.
                    # NONE is the only explicit mode saying the server intentionally does not use Slimefun models.
                    """;

            int insertAt = resourcePackIndex;
            if (updated.charAt(resourcePackIndex) == '\n') {
                insertAt++;
            }
            updated = updated.substring(0, insertAt) + guide + updated.substring(insertAt);
        }

        if (!java.util.regex.Pattern.compile("(?m)^\\s{2}ownership-mode\\s*:")
                .matcher(updated)
                .find()) {
            var rootPattern = java.util.regex.Pattern.compile("(?m)^resource-pack\\s*:\\s*$");
            var rootMatcher = rootPattern.matcher(updated);
            if (rootMatcher.find()) {
                int insertAt = rootMatcher.end();
                updated = updated.substring(0, insertAt) + "\n  ownership-mode: auto" + updated.substring(insertAt);
            }
        }

        return updated;
    }

    private void migrateRetiredResourcePackUrl() {
        String configuredUrl = getString(LEGACY_RESOURCE_PACK_ROOT + ".url");
        if (configuredUrl == null || !RETIRED_RESOURCE_PACK_URLS.contains(configuredUrl.trim())) {
            return;
        }

        setValue(LEGACY_RESOURCE_PACK_ROOT + ".url", DEFAULT_RESOURCE_PACK_URL);
        // A hash for the retired ZIP cannot be trusted for the replacement pack.
        setValue(LEGACY_RESOURCE_PACK_ROOT + ".sha1", "");

        if (save()) {
            plugin.getLogger()
                    .info("Updated a retired Slimefun Legacy resource-pack URL in " + FILE_NAME
                            + " to the recommended GitHub release URL.");
        } else {
            plugin.getLogger()
                    .warning("Could not persist the recommended Slimefun Legacy resource-pack URL in " + FILE_NAME
                            + "; the retired URL will be normalized at send time.");
        }
    }

    private void ensureResourcePackDefaults() {
        setDefaultValue(LEGACY_RESOURCE_PACK_ROOT + ".enabled", false);
        setDefaultValue(LEGACY_RESOURCE_PACK_ROOT + ".ownership-mode", ResourcePackOwnershipMode.AUTO.configValue());
        setDefaultValue(LEGACY_RESOURCE_PACK_ROOT + ".url", DEFAULT_RESOURCE_PACK_URL);
        setDefaultValue(LEGACY_RESOURCE_PACK_ROOT + ".sha1", "");
        setDefaultValue(LEGACY_RESOURCE_PACK_ROOT + ".required", false);
        setDefaultValue(LEGACY_RESOURCE_PACK_ROOT + ".prompt", "Slimefun Legacy resource pack");
        save();
    }

    private void migrateLegacyResourcePackSettings(boolean replaceBundledDefaults) {
        var core = plugin.getConfig();
        ConfigurationSection legacyResourcePack = core.getConfigurationSection(LEGACY_RESOURCE_PACK_ROOT);
        if (legacyResourcePack == null) {
            return;
        }

        for (var entry : legacyResourcePack.getValues(true).entrySet()) {
            if (!(entry.getValue() instanceof ConfigurationSection)) {
                String target = LEGACY_RESOURCE_PACK_ROOT + "." + entry.getKey();
                if (replaceBundledDefaults || !contains(target)) {
                    setValue(target, entry.getValue());
                }
            }
        }

        if (!save()) {
            plugin.getLogger()
                    .warning("Kept legacy resource-pack settings in config.yml because " + FILE_NAME
                            + " could not be saved successfully.");
            return;
        }

        core.set(LEGACY_RESOURCE_PACK_ROOT, null);
        plugin.saveConfig();
        plugin.getLogger().info("Migrated resource-pack settings from config.yml to " + FILE_NAME + ".");
    }

    private boolean migrateLegacyCoreSettings() {
        var core = plugin.getConfig();
        boolean hasLegacyToggle = core.contains(LEGACY_MODULE_TOGGLE);
        ConfigurationSection legacyBeacon = core.getConfigurationSection(LEGACY_BEACON_ROOT);

        if (!hasLegacyToggle && legacyBeacon == null) {
            return false;
        }

        if (hasLegacyToggle) {
            setValue("enabled", core.getBoolean(LEGACY_MODULE_TOGGLE));
        } else {
            // The old Beacon tree only existed on Curios-enabled development builds.
            setValue("enabled", true);
        }

        if (legacyBeacon != null) {
            for (var entry : legacyBeacon.getValues(true).entrySet()) {
                if (!(entry.getValue() instanceof ConfigurationSection)) {
                    setValue(LEGACY_BEACON_ROOT + "." + entry.getKey(), entry.getValue());
                }
            }
        }

        if (!save()) {
            plugin.getLogger()
                    .warning("Kept legacy Adventurer's Curios settings in config.yml because " + FILE_NAME
                            + " could not be saved successfully.");
            return true;
        }

        cleanupLegacyCoreSettings();
        plugin.getLogger().info("Migrated existing Adventurer's Curios settings from config.yml to " + FILE_NAME + ".");
        return true;
    }

    /**
     * Removes only the retired Curiosities keys after the replacement file has been written successfully.
     * Other generic Slimefun settings and unrelated Slimefun Legacy additions are preserved.
     */
    private void cleanupLegacyCoreSettings() {
        var core = plugin.getConfig();
        core.set(LEGACY_MODULE_TOGGLE, null);
        core.set(LEGACY_BEACON_ROOT, null);

        ConfigurationSection additions = core.getConfigurationSection(LEGACY_ADDITIONS_ROOT);
        if (additions != null && additions.getKeys(false).isEmpty()) {
            core.set(LEGACY_ADDITIONS_ROOT, null);
        }

        plugin.saveConfig();
        plugin.getLogger().info("Removed migrated Adventurer's Curios keys from config.yml.");
    }

    public boolean contains(@Nonnull String path) {
        return yaml.contains(path);
    }

    public boolean getBoolean(@Nonnull String path) {
        return yaml.getBoolean(path);
    }

    /**
     * Enables or disables Slimefun Legacy's own optional resource-pack sender.
     *
     * <p>This only changes {@code resource-pack.enabled}. It never rewrites item-models.yml or stored ItemStacks.</p>
     *
     * @return whether the updated setting was saved successfully
     */
    public synchronized boolean setResourcePackEnabled(boolean enabled) {
        setValue(LEGACY_RESOURCE_PACK_ROOT + ".enabled", enabled);
        return save();
    }

    /** Saves the explicit resource-pack ownership mode without touching item models or stored items. */
    public synchronized boolean setResourcePackOwnershipMode(@Nonnull ResourcePackOwnershipMode mode) {
        setValue(LEGACY_RESOURCE_PACK_ROOT + ".ownership-mode", mode.configValue());
        return save();
    }

    /**
     * Saves ownership mode and Legacy sender state atomically in configSFLAddons.yml.
     *
     * <p>This is used by the Doctor GUI when the operator explicitly chooses a delivery owner.</p>
     */
    public synchronized boolean setResourcePackOwnershipAndSender(
            @Nonnull ResourcePackOwnershipMode mode, boolean enabled) {
        setValue(LEGACY_RESOURCE_PACK_ROOT + ".ownership-mode", mode.configValue());
        setValue(LEGACY_RESOURCE_PACK_ROOT + ".enabled", enabled);
        return save();
    }

    public int getInt(@Nonnull String path) {
        return yaml.getInt(path);
    }

    public double getDouble(@Nonnull String path) {
        return yaml.getDouble(path);
    }

    public @Nullable String getString(@Nonnull String path) {
        return yaml.getString(path);
    }

    public void setDefaultValue(@Nonnull String path, @Nullable Object value) {
        if (!contains(path)) {
            setValue(path, value);
        }
    }

    private void setValue(@Nonnull String path, @Nullable Object value) {
        yaml.set(path, value);
        dirty = true;
    }

    /** Saves pending default or migration changes, leaving an unchanged bundled file untouched. */
    public synchronized boolean save() {
        if (!dirty) {
            return true;
        }

        try {
            yaml.save(file);
            dirty = false;
            return true;
        } catch (IOException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not save " + FILE_NAME + ".", exception);
            return false;
        }
    }

    /** Reloads the addons configuration after an intentional direct file edit. */
    public synchronized void reload() {
        yaml = YamlConfiguration.loadConfiguration(file);
        dirty = false;
    }

    /**
     * Returns whether the Adventurer's Curios module is enabled.
     *
     * @return whether Curiosities content should be registered
     */
    public static boolean isEnabled() {
        return getConfig().getBoolean("enabled");
    }
    /** Explicit Doctor transaction; failed persistence restores the in-memory settings. */
    public synchronized boolean setDoctorResourcePack(
            @Nonnull ResourcePackOwnershipMode mode, boolean enabled, @Nonnull String url, @Nonnull String sha1) {
        var before = yaml.getConfigurationSection(LEGACY_RESOURCE_PACK_ROOT).getValues(true);
        setValue(LEGACY_RESOURCE_PACK_ROOT + ".ownership-mode", mode.configValue());
        setValue(LEGACY_RESOURCE_PACK_ROOT + ".enabled", enabled);
        setValue(LEGACY_RESOURCE_PACK_ROOT + ".url", url);
        setValue(LEGACY_RESOURCE_PACK_ROOT + ".sha1", sha1);
        Path temporary = null;
        try {
            temporary = Files.createTempFile(file.toPath().getParent(), "resource-pack-", ".tmp");
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                ByteBuffer bytes = StandardCharsets.UTF_8.encode(yaml.saveToString());
                while (bytes.hasRemaining()) channel.write(bytes);
                channel.force(true);
            }
            Files.move(temporary, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            dirty = false;
            return true;
        } catch (IOException failure) {
            plugin.getLogger().log(Level.SEVERE, "Could not persist Doctor resource-pack settings.", failure);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException failure) {
                    plugin.getLogger().log(Level.WARNING, "Could not remove temporary config.", failure);
                }
            }
        }
        yaml.set(LEGACY_RESOURCE_PACK_ROOT, null);
        before.forEach((key, value) -> yaml.set(LEGACY_RESOURCE_PACK_ROOT + "." + key, value));
        dirty = true;
        return false;
    }
}
