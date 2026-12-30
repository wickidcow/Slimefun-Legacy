package io.github.thebusybiscuit.slimefun4.core.config;

import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.items.ItemSetting;
import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.researches.Research;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import lombok.Getter;
import org.apache.commons.lang.Validate;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;

public class SlimefunConfigManager {
    /**
     * Slimefun plugin instance
     */
    private final Slimefun plugin;

    /**
     * Hold plugin config named "config.yml"
     */
    @Getter
    private final Config pluginConfig;

    @Getter
    private final Config registrationItemConfig;

    private ItemSettingsSnapshot initialItems;
    private Config itemsConfig;

    /**
     * Hold research config named "Researches.yml"
     */
    private Config researchesConfig;

    private boolean automaticallyLoadItems;
    private boolean enableResearches;
    private boolean freeCreativeResearches;
    private boolean researchFireworks;
    private boolean disableLearningAnimation;
    private boolean logDuplicateBlockEntries;
    private boolean talismanActionBarMessages;

    @Getter
    private boolean useMoneyUnlock;

    @Getter
    private boolean showVanillaRecipes;

    @Getter
    private boolean showHiddenItemGroupsInSearch;

    @Getter
    private boolean autoUpdate;

    @Getter
    private double researchCurrencyCostConvertRate;

    @Getter
    private boolean researchAutoConvert;

    @Getter
    private boolean bypassEnvironmentCheck;

    @Getter
    private boolean bypassItemLengthCheck;

    public SlimefunConfigManager(@Nonnull Slimefun plugin) {
        Validate.notNull(plugin, "The Plugin instance cannot be null");

        this.plugin = plugin;
        pluginConfig = getConfig(plugin, "config", () -> new Config(plugin));
        registrationItemConfig = openRegistrationItems(plugin);
        initialItems = captureSettings(registrationItemConfig);
    }

    @Nullable @ParametersAreNonnullByDefault
    private Config getConfig(Slimefun plugin, String name, Supplier<Config> supplier) {
        try {
            return supplier.get();
        } catch (Exception x) {
            plugin.getLogger()
                    .log(
                            Level.SEVERE,
                            x,
                            () -> "An Exception was thrown while loading the config file \""
                                    + name
                                    + ".yml\" for Slimefun v"
                                    + plugin.getPluginMeta().getVersion());
            return null;
        }
    }

    private static Config openRegistrationItems(Slimefun plugin) {
        File file = new File(plugin.getDataFolder(), "Items.yml");
        // Dough uses plugins/<name>. Keep its behavior for alternate layouts and first starts.
        File doughFile = new File("plugins/" + plugin.getName().replace(' ', '_'), "Items.yml");
        if (file.toPath()
                        .toAbsolutePath()
                        .normalize()
                        .equals(doughFile.toPath().toAbsolutePath().normalize())
                && file.isFile()) {
            var yaml = new RegistrationItemYaml();
            try {
                yaml.read(doughFile);
                var config = new Config(doughFile, yaml);
                config.setLogger(plugin.getLogger());
                return config;
            } catch (IOException | InvalidConfigurationException ignored) {
                // Leave diagnostics and malformed file handling to the standard loader.
            }
        }
        return new Config(plugin, "Items.yml");
    }

    @Nullable static ItemSettingsSnapshot captureSettings(Config source) {
        if (!source.getFile().isFile()) return null;
        return ItemSettingsSnapshot.capture(source.getHeader(), source.getConfiguration());
    }

    static boolean matchesSettings(Config source, ItemSettingsSnapshot baseline) {
        return source.getFile().isFile() && baseline.matches(source.getHeader(), source.getConfiguration());
    }

    /** Release the startup snapshot immediately. Explicit saves and reloads never use it. */
    public void saveRegisteredItems(@Nonnull Config registered) {
        if (registered == registrationItemConfig && initialItems != null) {
            var baseline = initialItems;
            initialItems = null;
            if (!matchesSettings(registered, baseline)) registered.save();
        } else {
            saveIfChanged(registered, itemsConfig);
        }
    }

    /** Keep an independent on-disk baseline for research costs, enabled flags and addon settings. */
    public void saveRegisteredResearches(@Nonnull Config registered) {
        saveIfChanged(registered, researchesConfig);
    }

    static void saveIfChanged(Config registered, @Nullable Config loaded) {
        if (loaded == null || !sameItemSettings(registered, loaded)) {
            registered.save();
        }
    }

    static boolean sameItemSettings(Config registered, Config loaded) {
        if (registered == loaded
                || !registered.getFile().isFile()
                || !registered.getFile().equals(loaded.getFile())
                || !Objects.equals(registered.getHeader(), loaded.getHeader())) {
            return false;
        }
        var current = registered.getConfiguration();
        var original = loaded.getConfiguration();
        return current != original
                && current.options().getHeader().equals(original.options().getHeader())
                && current.options().getFooter().equals(original.options().getFooter())
                && sameSection(current, original);
    }

    private static boolean sameSection(ConfigurationSection current, ConfigurationSection original) {
        var before = original.getValues(false);
        var after = current.getValues(false);
        if (!before.keySet().equals(after.keySet())) {
            return false;
        }
        for (var entry : after.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            Object previous = before.get(key);
            if (value instanceof ConfigurationSection section) {
                if (!(previous instanceof ConfigurationSection oldSection) || !sameSection(section, oldSection)) {
                    return false;
                }
            } else if (!Objects.equals(value, previous)) {
                return false;
            }
            if (!current.getComments(key).equals(original.getComments(key))
                    || !current.getInlineComments(key).equals(original.getInlineComments(key))) {
                return false;
            }
        }
        return true;
    }

    public boolean load() {
        return load(false);
    }

    public boolean load(boolean reload) {
        boolean isSuccessful = true;

        // Independent policy file; keep the previous valid policy if an edited YAML is malformed.
        if (!Slimefun.getCraftingRestrictionService().reload()) {
            isSuccessful = false;
        }

        try {
            pluginConfig.reload();
            // The registration copy already parsed Items.yml. Only explicit reloads and
            // unsupported settings need another parse of the file.
            if (reload) initialItems = null;
            if (initialItems == null) itemsConfig = new Config(plugin, "Items.yml");
            researchesConfig = new Config(plugin, "Researches.yml");

            // Only the registration copy should gain missing defaults. Keep this baseline untouched.
            String key = "enable-researching";
            enableResearches = !researchesConfig.contains(key) || researchesConfig.getBoolean(key);
            freeCreativeResearches = pluginConfig.getBoolean("researches.free-in-creative-mode");
            researchFireworks = pluginConfig.getBoolean("researches.enable-fireworks");
            disableLearningAnimation = pluginConfig.getBoolean("researches.disable-learning-animation");
            logDuplicateBlockEntries = pluginConfig.getBoolean("options.log-duplicate-block-entries");
            talismanActionBarMessages = pluginConfig.getBoolean("talismans.use-actionbar");
            useMoneyUnlock = pluginConfig.getBoolean("researches.use-money-unlock");
            showVanillaRecipes = pluginConfig.getBoolean("guide.show-vanilla-recipes");
            showHiddenItemGroupsInSearch = pluginConfig.getBoolean("guide.show-hidden-item-groups-in-search");

            // Slimefun Legacy never self-replaces from community/upstream build services.
            // Update discovery is handled exclusively by the GitHub Release notification service.
            if (pluginConfig.getBoolean("options.auto-update")) {
                plugin.getLogger()
                        .warning(
                                "options.auto-update is ignored by Slimefun Legacy. Published GitHub Releases are checked for notifications only.");
            }
            autoUpdate = false;

            bypassEnvironmentCheck = pluginConfig.getBoolean("options.bypass-environment-check");
            bypassItemLengthCheck = pluginConfig.getBoolean("options.bypass-item-length-check");

            pluginConfig.setDefaultValue("researches.currency-cost-convert-rate", 25.0);
            researchCurrencyCostConvertRate = pluginConfig.getDouble("researches.currency-cost-convert-rate");

            pluginConfig.setDefaultValue("researches.auto-convert", false);
            researchAutoConvert = pluginConfig.getBoolean("researches.auto-convert");

            pluginConfig.setDefaultValue("machine-limiter.enabled", false);
            pluginConfig.setDefaultValue("machine-limiter.max-ticking-machines-per-chunk", 256);
            pluginConfig.setDefaultValue("machine-limiter.allow-bypass-permission", false);
            if (pluginConfig.getBoolean("machine-limiter.enabled")
                    && pluginConfig.getInt("machine-limiter.max-ticking-machines-per-chunk") < 1) {
                plugin.getLogger()
                        .warning("Invalid machine-limiter.max-ticking-machines-per-chunk: using safe default 256.");
            }

            pluginConfig.setDefaultValue("stability.chunk-ticker-budget.enabled", false);
            pluginConfig.setDefaultValue("stability.chunk-ticker-budget.max-tickers-per-chunk-per-cycle", 512);
            if (pluginConfig.getBoolean("stability.chunk-ticker-budget.enabled")
                    && pluginConfig.getInt("stability.chunk-ticker-budget.max-tickers-per-chunk-per-cycle") < 1) {
                plugin.getLogger()
                        .warning("Invalid stability.chunk-ticker-budget.max-tickers-per-chunk-per-cycle; using 512.");
            }

            pluginConfig.setDefaultValue("stability.machine-circuit-breaker-cooldown-seconds", 300);
            pluginConfig.setDefaultValue("stability.machine-circuit-breaker-failure-threshold", 4);
            pluginConfig.setDefaultValue("stability.ticker-lifecycle-log-cooldown-seconds", 60);
            pluginConfig.setDefaultValue("stability.item-doctor.enabled", true);
            pluginConfig.setDefaultValue("stability.item-doctor.repair-player-on-join", false);
            pluginConfig.setDefaultValue("stability.item-doctor.repair-opened-inventories", false);
            pluginConfig.setDefaultValue("stability.item-doctor.repair-chunks-on-load", false);
            pluginConfig.setDefaultValue("stability.item-doctor.repair-picked-up-items", false);
            pluginConfig.setDefaultValue("stability.item-doctor.repair-orphaned-item-names", true);
            pluginConfig.setDefaultValue("stability.item-doctor.inventories-per-tick", 12);
        } catch (Exception x) {
            plugin.getLogger()
                    .log(
                            Level.SEVERE,
                            x,
                            () -> "An Exception was caught while (re)loading the config files for Slimefun v"
                                    + plugin.getPluginMeta().getVersion());
            // A failed reload must not apply a missing or stale item baseline.
            return false;
        }

        if (!reload) {
            return true;
        }

        var researchSnapshot = new ArrayList<>(Slimefun.getRegistry().getResearches());

        // Reload Research costs
        for (Research research : researchSnapshot) {
            try {
                NamespacedKey key = research.getKey();
                int cost = researchesConfig.getInt(key.getNamespace() + '.' + key.getKey() + ".cost");
                research.setLevelCost(cost);

                if (researchAutoConvert) {
                    research.setCurrencyCost(researchCurrencyCostConvertRate * cost);
                } else {
                    research.setCurrencyCost(
                            researchesConfig.getDouble(key.getNamespace() + '.' + key.getKey() + ".currency-cost"));
                }

                var status = researchesConfig.getBoolean(key.getNamespace() + '.' + key.getKey() + ".enabled");

                if (research.isEnabled() != status) {
                    if (status) {
                        research.register();
                    } else {
                        research.disable();
                        continue;
                    }
                }
            } catch (Exception x) {
                plugin.getLogger()
                        .log(
                                Level.SEVERE,
                                x,
                                () -> "Something went wrong while trying to update the cost of a research: "
                                        + research);
                isSuccessful = false;
            }
        }

        var enabledItemSnapshot = new ArrayList<>(Slimefun.getRegistry().getAllSlimefunItems());

        for (SlimefunItem item : enabledItemSnapshot) {
            var newState = itemsConfig.getBoolean(item.getId() + ".enabled") ? ItemState.ENABLED : ItemState.DISABLED;

            if (item.getState() != newState) {
                switch (newState) {
                    case ENABLED -> item.enable();
                    case DISABLED -> {
                        item.disable();
                        continue;
                    }
                }
            }

            // Reload Item Settings
            try {
                for (ItemSetting<?> setting : item.getItemSettings()) {
                    setting.reload();
                }
            } catch (Exception x) {
                item.error("Something went wrong while updating the settings for this item!", x);
                isSuccessful = false;
            }

            // Reload permissions
            try {
                Slimefun.getPermissionsService().update(item, false);
            } catch (Exception x) {
                item.error("Something went wrong while updating the permission node for this item!", x);
                isSuccessful = false;
            }
        }

        return isSuccessful;
    }

    /**
     * This returns whether auto-loading is enabled.
     * Auto-Loading will automatically call {@link SlimefunItem#load()} when the item is registered.
     * Normally that method is called after the {@link Server} finished starting up.
     * But in the unusual scenario if a {@link SlimefunItem} is registered after that, this is gonna cover that.
     *
     * @return Whether auto-loading is enabled
     */
    public boolean isAutoLoadingEnabled() {
        return automaticallyLoadItems;
    }

    /**
     * This method will make any {@link SlimefunItem} which is registered automatically
     * call {@link SlimefunItem#load()}.
     * Normally this method call is delayed but when the {@link Server} is already running,
     * the method can be called instantaneously.
     *
     * @param mode Whether auto-loading should be enabled
     */
    public void setAutoLoadingMode(boolean mode) {
        automaticallyLoadItems = mode;
    }

    public void setResearchingEnabled(boolean enabled) {
        enableResearches = enabled;
    }

    public boolean isResearchingEnabled() {
        return enableResearches;
    }

    public void setFreeCreativeResearchingEnabled(boolean enabled) {
        freeCreativeResearches = enabled;
    }

    public boolean isFreeCreativeResearchingEnabled() {
        return freeCreativeResearches;
    }

    public boolean isResearchFireworkEnabled() {
        return researchFireworks;
    }

    /**
     * Returns whether the research learning animations is disabled
     *
     * @return Whether the research learning animations is disabled
     */
    public boolean isLearningAnimationDisabled() {
        return disableLearningAnimation;
    }

    public boolean logDuplicateBlockEntries() {
        return logDuplicateBlockEntries;
    }

    public boolean useActionbarForTalismans() {
        return talismanActionBarMessages;
    }

    public void setShowVanillaRecipes(boolean enabled) {
        showVanillaRecipes = enabled;
    }

    public void setShowHiddenItemGroupsInSearch(boolean enabled) {
        showHiddenItemGroupsInSearch = enabled;
    }
}
