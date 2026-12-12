package io.github.thebusybiscuit.slimefun4.core.services;

import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.core.guide.SlimefunGuideImplementation;
import io.github.thebusybiscuit.slimefun4.core.guide.SlimefunGuideMode;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.apache.commons.lang.Validate;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.persistence.PersistentDataType;

/**
 * This Service is responsible for applying custom model data to any {@link SlimefunItemStack}
 * if a Server Owner configured Slimefun to use those.
 * Modern Minecraft clients expose custom model data as a component. Slimefun Legacy keeps the
 * historical numeric item-model mapping format, but stores that numeric value as the first float
 * in {@link CustomModelDataComponent}. This is the modern equivalent of the old integer API.
 *
 * @author TheBusyBiscuit
 *
 */
public class CustomTextureService {

    private static final String MOB_CARD = "IE_MOB_DATA_CARD";
    private static final NamespacedKey MOB_ID = new NamespacedKey("infinityexpansion2", "mob_data_id");
    private Map<String, Integer> bundledCardModels = Map.of();

    private static final int SHARED_PAXEL_MODEL_DATA = 2201302;
    private static final String DEEPCORE_PAXEL_VISUAL_MIGRATION =
            "_SLIMEFUN_LEGACY_MIGRATIONS.DEEPCORE_PAXEL_VISUAL_SEPARATION";
    private static final String HOSTED_PACK_MODEL_MIGRATION =
            "_SLIMEFUN_LEGACY_MIGRATIONS.HOSTED_PACK_MODEL_MAP_2026_09";
    private static final String[] DEEPCORE_PAXEL_IDS = {
        "ADVENTURERS_DEEPCORE_PAXEL_3X3", "ADVENTURERS_DEEPCORE_PAXEL_5X5", "ADVENTURERS_DEEPCORE_PAXEL_9X9"
    };

    /**
     * The {@link Config} object in which the Server Owner can configure the item models.
     */
    private final Config config;

    /**
     * This nullable {@link StringBuffer} represents the "version" of the used item-models file.
     * This version is served with our resource pack.
     */
    private String version = null;

    /**
     * This boolean represents whether the file was modified anyway.
     * This is equivalent to at least one value being set to a number which
     * is not zero!
     */
    private boolean modified = false;

    private boolean defaultsLoaded = false;
    private final boolean seedBundledModels;

    /**
     * This creates a new {@link CustomTextureService} for the provided {@link Config}
     *
     * @param config
     *            The {@link Config} to read custom model data from
     */
    public CustomTextureService(@Nonnull Config config) {
        this(config, false);
    }

    /** Initializes bundled model values only for an independently verified fresh installation. */
    public CustomTextureService(@Nonnull Config config, boolean seedBundledModels) {
        this.config = config;
        this.seedBundledModels = seedBundledModels;
        config.getConfiguration()
                .options()
                .setHeader(List.of(
                        "This file is used to assign items from Slimefun or any of its addons",
                        "the 'CustomModelData' NBT tag. This can be used in conjunction with a custom resource pack",
                        "to give items custom textures.",
                        "0 means there is no data assigned to that item.",
                        "",
                        "Fresh installs use bundled model IDs where available.",
                        "On existing installs, missing mappings default to 0; saved values are preserved.",
                        "Pack delivery is configured separately in configSFLAddons.yml."))
                .parseComments(true);

        // Templates read these mappings during construction. Seed before registration, never during an upgrade.
        loadDefaultValues();
        migrateAccidentalDeepcorePaxelMappings();
        if (seedBundledModels && defaultsLoaded) {
            config.save();
        }
    }

    /**
     * Fail closed when there is any existing plugin configuration or storage evidence.
     * Capture this before constructing any Config or database service.
     */
    public static boolean isFreshInstallation(@Nonnull Path pluginDirectory, @Nonnull Path storageDirectory) {
        try {
            if (!Files.notExists(storageDirectory, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            if (Files.notExists(pluginDirectory, LinkOption.NOFOLLOW_LINKS)) {
                return true;
            }
            if (!Files.isDirectory(pluginDirectory, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            try (var entries = Files.list(pluginDirectory)) {
                return entries.findAny().isEmpty();
            }
        } catch (IOException | SecurityException exception) {
            return false;
        }
    }

    /**
     * This method registers the given {@link SlimefunItem SlimefunItems} to this {@link CustomTextureService}.
     * If saving is enabled, it will save them to the {@link Config} file.
     *
     * @param items
     *            The {@link SlimefunItem SlimefunItems} to register
     * @param save
     *            Whether to save this file
     */
    public void register(@Nonnull Collection<SlimefunItem> items, boolean save) {
        Validate.notEmpty(items, "items must neither be null or empty.");

        loadDefaultValues();

        for (SlimefunItem item : items) {
            if (item != null) {
                config.setDefaultValue(item.getId(), 0);

                if (config.getInt(item.getId()) != 0) {
                    modified = true;
                }
            }
        }

        version = config.getString("version");

        if (save) {
            config.save();
        }
    }

    private void loadDefaultValues() {
        if (defaultsLoaded) {
            return;
        }

        InputStream inputStream = Slimefun.class.getResourceAsStream("/item-models.yml");

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            FileConfiguration cfg = YamlConfiguration.loadConfiguration(reader);

            // Check the supplied keys before filling gaps. The v84 pack intentionally routes
            // all three Deepcore sizes through the netherite forms of the shared Paxel model.
            boolean completeMap = true;
            Map<String, Integer> cardModels = new HashMap<>();
            for (String key : cfg.getKeys(false)) {
                if ((key.equals(MOB_CARD) || key.startsWith(MOB_CARD + "_")) && cfg.isInt(key) && cfg.getInt(key) > 0) {
                    cardModels.put(key, cfg.getInt(key));
                }
                if (!config.contains(key)) {
                    completeMap = false;
                    int model = seedBundledModels ? cfg.getInt(key) : 0;
                    config.setValue(key, model);
                    if (model != 0) {
                        modified = true;
                    }
                }
            }

            // Slimefun Legacy 4.1.52 temporarily upgraded existing zero placeholders to the bundled
            // hosted-pack model map. That changed ItemStack equality for pre-existing servers and could
            // make otherwise identical Slimefun items stop matching storage/machine templates.
            //
            // Never rewrite an existing zero mapping here again. Servers affected by that historical
            // migration can use /sf doctor item-models rollback-v52, which is explicit and reversible
            // through the server owner's normal config backup instead of silently changing item identity.

            // A new installation or a complete replacement map has no old Paxel mistake to repair.
            // Retain the marker across restarts, including later partial edits by the operator.
            if (seedBundledModels || (completeMap && !cfg.getKeys(false).isEmpty())) {
                config.getConfiguration().set(DEEPCORE_PAXEL_VISUAL_MIGRATION, true);
            }

            bundledCardModels = Map.copyOf(cardModels);
            defaultsLoaded = true;
        } catch (Exception e) {
            Logger logger = Slimefun.instance() == null
                    ? Logger.getLogger(CustomTextureService.class.getName())
                    : Slimefun.logger();
            logger.log(Level.SEVERE, "Failed to load default item-models.yml file", e);
        }
    }

    private void migrateAccidentalDeepcorePaxelMappings() {
        FileConfiguration configuration = config.getConfiguration();
        if (configuration.getBoolean(DEEPCORE_PAXEL_VISUAL_MIGRATION, false)) {
            return;
        }

        int migrated = 0;
        for (String id : DEEPCORE_PAXEL_IDS) {
            if (configuration.isSet(id) && hasExactModelData(id, SHARED_PAXEL_MODEL_DATA)) {
                configuration.set(id, 0);
                migrated++;
            }
        }

        // This marker makes the repair one-time. Server owners remain free to deliberately assign
        // any custom model data they want after the migration has completed.
        configuration.set(DEEPCORE_PAXEL_VISUAL_MIGRATION, true);

        if (migrated > 0) {
            Logger logger = Slimefun.instance() == null
                    ? Logger.getLogger(CustomTextureService.class.getName())
                    : Slimefun.logger();
            logger.info("Cleared accidental shared Paxel visual mapping from " + migrated + " Deepcore Paxel item(s).");
        }
    }

    /**
     * Returns whether this item-models.yml was touched by the historical v4.1.52 hosted-pack migration.
     *
     * <p>The marker is diagnostic evidence only. It does not mean every bundled-looking mapping was
     * necessarily unwanted, so rollback remains an explicit operator action.</p>
     */
    public boolean wasHostedPackModelMigrationApplied() {
        return config.getConfiguration().getBoolean(HOSTED_PACK_MODEL_MIGRATION, false);
    }

    /**
     * Counts mappings that still exactly match Slimefun Legacy's bundled hosted-pack values.
     *
     * <p>This count is only considered a v4.1.52 rollback candidate when the historical migration
     * marker is present. Custom values that do not exactly match the bundled map are never included.</p>
     */
    public int getHostedPackRollbackCandidateCount() {
        if (!wasHostedPackModelMigrationApplied()) {
            return 0;
        }

        FileConfiguration bundled = loadBundledModelConfiguration();
        int candidates = 0;
        for (String key : bundled.getKeys(false)) {
            int bundledModel = bundled.getInt(key);
            if (bundledModel != 0 && config.contains(key) && hasExactModelData(key, bundledModel)) {
                candidates++;
            }
        }
        return candidates;
    }

    /**
     * Counts exact bundled resource-pack mappings that can be safely removed.
     *
     * <p>This is intentionally provenance-independent: it covers both the historical v4.1.52 migration and
     * mappings explicitly enabled later through Doctor. Custom/non-matching non-zero values are never included.</p>
     */
    public int getHostedPackRemovalCandidateCount() {
        FileConfiguration bundled = loadBundledModelConfiguration();
        int candidates = 0;
        for (String key : bundled.getKeys(false)) {
            int bundledModel = bundled.getInt(key);
            if (bundledModel != 0
                    && SlimefunItem.getById(key) != null
                    && config.contains(key)
                    && hasExactModelData(key, bundledModel)) {
                candidates++;
            }
        }
        return candidates;
    }

    /**
     * Counts bundled hosted-pack mappings that are currently disabled with an explicit zero.
     */
    public int getHostedPackEnableCandidateCount() {
        FileConfiguration bundled = loadBundledModelConfiguration();
        int candidates = 0;
        for (String key : bundled.getKeys(false)) {
            int bundledModel = bundled.getInt(key);
            if (bundledModel != 0
                    && SlimefunItem.getById(key) != null
                    && config.contains(key)
                    && hasExactModelData(key, 0)) {
                candidates++;
            }
        }
        return candidates;
    }

    /** Returns how many bundled hosted-pack mappings are already active exactly as shipped. */
    public int getHostedPackEnabledMappingCount() {
        FileConfiguration bundled = loadBundledModelConfiguration();
        int enabled = 0;
        for (String key : bundled.getKeys(false)) {
            int bundledModel = bundled.getInt(key);
            if (bundledModel != 0
                    && SlimefunItem.getById(key) != null
                    && config.contains(key)
                    && hasExactModelData(key, bundledModel)) {
                enabled++;
            }
        }
        return enabled;
    }

    /** Returns how many bundled IDs currently use a custom or non-integer setting. */
    public int getHostedPackCustomMappingCount() {
        FileConfiguration bundled = loadBundledModelConfiguration();
        int custom = 0;
        for (String key : bundled.getKeys(false)) {
            int bundledModel = bundled.getInt(key);
            Object configured = config.getConfiguration().get(key);
            if (bundledModel != 0
                    && SlimefunItem.getById(key) != null
                    && configured != null
                    && !Integer.valueOf(0).equals(configured)
                    && !Integer.valueOf(bundledModel).equals(configured)) {
                custom++;
            }
        }
        return custom;
    }

    /**
     * Explicitly opts an existing server into Slimefun Legacy's bundled hosted-pack mappings.
     *
     * <p>Only mappings that are currently exactly zero are changed. Existing non-zero custom values
     * are preserved. Registered Slimefun templates are not rebuilt in-place, so operators must restart
     * after the corresponding Doctor traversal finishes.</p>
     *
     * @return number of zero mappings changed to bundled values
     */
    public int enableHostedPackMappings() {
        FileConfiguration bundled = loadBundledModelConfiguration();
        int enabled = 0;
        for (String key : bundled.getKeys(false)) {
            int bundledModel = bundled.getInt(key);
            if (bundledModel != 0
                    && SlimefunItem.getById(key) != null
                    && config.contains(key)
                    && hasExactModelData(key, 0)) {
                config.setValue(key, bundledModel);
                enabled++;
            }
        }

        if (enabled > 0) {
            modified = true;
            config.save();
        }
        return enabled;
    }

    /**
     * Resets exact bundled mappings back to zero for a server explicitly rolling back the v4.1.52
     * hosted-pack migration.
     *
     * <p>Only exact bundled values are changed. Unrelated/custom model values are preserved. A clean
     * restart is required afterwards because registered Slimefun item templates were created earlier
     * in this runtime using the old mappings.</p>
     *
     * @return number of item-model entries reset to zero
     */
    public int rollbackHostedPackMigrationMappings() {
        if (!wasHostedPackModelMigrationApplied()) {
            return 0;
        }

        return removeHostedPackMappings();
    }

    /**
     * Removes every currently configured mapping that still exactly matches Slimefun Legacy's bundled
     * resource-pack model value.
     *
     * <p>This is safe for both historical and newly adopted Legacy mappings. Server-customized values that differ
     * from the bundled map are preserved. A clean restart is required afterwards because registered item templates
     * were built earlier in this runtime.</p>
     *
     * @return number of exact bundled mappings reset to zero
     */
    public int removeHostedPackMappings() {
        FileConfiguration bundled = loadBundledModelConfiguration();
        int reset = 0;
        for (String key : bundled.getKeys(false)) {
            int bundledModel = bundled.getInt(key);
            if (bundledModel != 0
                    && SlimefunItem.getById(key) != null
                    && config.contains(key)
                    && hasExactModelData(key, bundledModel)) {
                config.setValue(key, 0);
                reset++;
            }
        }

        if (reset > 0) {
            config.save();
        }
        return reset;
    }

    private FileConfiguration loadBundledModelConfiguration() {
        InputStream stream = Slimefun.class.getResourceAsStream("/item-models.yml");
        if (stream == null) {
            Logger logger = Slimefun.instance() == null
                    ? Logger.getLogger(CustomTextureService.class.getName())
                    : Slimefun.logger();
            logger.warning("Could not load bundled item-models.yml while checking v4.1.52 recovery.");
            return new YamlConfiguration();
        }

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            return YamlConfiguration.loadConfiguration(reader);
        } catch (java.io.IOException exception) {
            Logger logger = Slimefun.instance() == null
                    ? Logger.getLogger(CustomTextureService.class.getName())
                    : Slimefun.logger();
            logger.log(Level.SEVERE, "Could not read bundled item-models.yml for v4.1.52 recovery.", exception);
            return new YamlConfiguration();
        }
    }

    @Nullable public String getVersion() {
        return version;
    }

    /**
     * This returns true if any custom model data was configured.
     * If every item id has no configured custom model data, it will return false.
     *
     * @return Whether any custom model data was configured
     */
    public boolean isActive() {
        return modified;
    }

    /**
     * This returns the configured custom model data for a given id.
     *
     * @param id
     *            The id to get the data for
     *
     * @return The configured custom model data
     */
    public int getModelData(@Nonnull String id) {
        Validate.notNull(id, "Cannot get the ModelData for 'null'");

        return config.getInt(id);
    }

    /**
     * Adjust only the detached result metadata of an enabled IE2 infuser recipe. The generic card
     * remains the crafted identity. Both configured models must still be the exact bundled integers.
     */
    public boolean applyMobCardRecipeModel(
            @Nonnull String variant, @Nonnull ItemMeta template, @Nonnull ItemMeta output) {
        Integer genericModel = bundledCardModels.get(MOB_CARD);
        Integer variantModel = bundledCardModels.get(variant);
        if (genericModel == null
                || variantModel == null
                || variant.equals(MOB_CARD + "_EMPTY")
                || !genericModel.equals(config.getConfiguration().get(MOB_CARD))
                || !variantModel.equals(config.getConfiguration().get(variant))
                || template.hasItemModel()
                || output.hasItemModel()) {
            return false;
        }
        SlimefunItem generic = SlimefunItem.getById(MOB_CARD);
        if (generic == null || !MOB_CARD.equals(generic.getId()) || generic.getState() != ItemState.ENABLED) {
            return false;
        }
        var data = output.getPersistentDataContainer();
        if (!data.has(MOB_ID, PersistentDataType.STRING)) {
            return false;
        }
        String mob = data.get(MOB_ID, PersistentDataType.STRING);
        if (mob == null
                || !mob.matches("[a-z0-9_]+")
                || !variant.equals(MOB_CARD + "_" + mob.toUpperCase(Locale.ROOT))
                || !matchesCard(template, variant, mob, variantModel)
                || !matchesCard(output, MOB_CARD, mob, genericModel)) {
            return false;
        }
        setTexture(output, variant);
        return true;
    }

    private static boolean matchesCard(ItemMeta meta, String id, String mob, int model) {
        var data = meta.getPersistentDataContainer();
        var key = Slimefun.getItemDataService().getKey();
        var floats = meta.getCustomModelDataComponent().getFloats();
        return data.has(key, PersistentDataType.STRING)
                && id.equals(data.get(key, PersistentDataType.STRING))
                && data.has(MOB_ID, PersistentDataType.STRING)
                && mob.equals(data.get(MOB_ID, PersistentDataType.STRING))
                && !floats.isEmpty()
                && Float.compare(floats.getFirst(), (float) model) == 0;
    }

    /** Snapshot for an explicit inventory sync. Never coerce fractional or string configuration values. */
    public @Nonnull Map<String, Integer> snapshotConfiguredModels() {
        Map<String, Integer> models = new HashMap<>();
        config.getConfiguration().getValues(true).forEach((id, value) -> {
            if (value instanceof Integer model && model > 0 && (float) model == (double) model) {
                models.put(id, model);
            }
        });
        return Map.copyOf(models);
    }

    /**
     * This method sets the custom model data for this {@link ItemStack}
     * to the value configured for the provided item id.
     *
     * @param item
     *            The {@link ItemStack} to set the custom model data for
     * @param id
     *            The id for which to get the configured model data
     */
    public void setTexture(@Nonnull ItemStack item, @Nonnull String id) {
        Validate.notNull(item, "The Item cannot be null!");
        Validate.notNull(id, "Cannot store null on an Item!");

        ItemMeta im = item.getItemMeta();
        setTexture(im, id);
        item.setItemMeta(im);
    }

    /**
     * This method applies the custom model data configured for the provided item id.
     * A configured value of {@code 0} means Slimefun has no model override and therefore
     * leaves any model data supplied by another plugin, such as ItemsAdder, untouched.
     *
     * @param im
     *            The {@link ItemMeta} to set custom model data on
     * @param id
     *            The id for which to get the configured model data
     */
    public void setTexture(@Nonnull ItemMeta im, @Nonnull String id) {
        Validate.notNull(im, "The ItemMeta cannot be null!");
        Validate.notNull(id, "Cannot store null on an ItemMeta!");

        int data = getModelData(id);
        if (data != 0) {
            CustomModelDataComponent component = im.getCustomModelDataComponent();
            List<Float> floats = new ArrayList<>(component.getFloats());

            // Paper defines a legacy integer CustomModelData value as the first float in the
            // modern component. Preserve any extra values supplied by another plugin/resource
            // pack integration while replacing only Slimefun's legacy-compatible model slot.
            if (floats.isEmpty()) {
                floats.add((float) data);
            } else {
                floats.set(0, (float) data);
            }

            component.setFloats(floats);
            im.setCustomModelDataComponent(component);
        }
    }

    /** Match an exact integer setting without treating missing, string or fractional values as zero. */
    public boolean hasExactModelData(@Nonnull String id, int expected) {
        return Integer.valueOf(expected).equals(config.getConfiguration().get(id));
    }

    public int removeHostedPackMappingsChecked(@Nonnull Path backupDirectory) throws IOException {
        YamlConfiguration staged = YamlConfiguration.loadConfiguration(
                (Reader) new StringReader(this.config.getConfiguration().saveToString()));
        this.writeAtomically(backupDirectory.resolve("item-models-current.yml"), staged.saveToString());
        FileConfiguration bundled = this.loadBundledModelConfiguration();
        ArrayList<String> reset = new ArrayList<String>();
        for (String id2 : bundled.getKeys(false)) {
            int model = bundled.getInt(id2);
            if (model == 0
                    || !hasExactModelData(id2, model)
                    || !Integer.valueOf(model).equals(staged.get(id2))) {
                continue;
            }
            staged.set(id2, (Object) 0);
            reset.add(id2);
        }
        if (!reset.isEmpty()) {
            this.writeAtomically(this.config.getFile().toPath(), staged.saveToString());
            reset.forEach(id -> this.config.setValue((String) id, 0));
        }
        return reset.size();
    }

    /**
     * Applies a confirmed numeric-pack plan. Unknown nonzero values remain untouched.
     * Keep the original config snapshot on retries and persist before changing the live view.
     */
    public int refreshHostedPackMappingsChecked(
            @Nonnull Path backupDirectory,
            @Nonnull Map<String, Integer> targets,
            @Nonnull Map<String, Integer> previous)
            throws IOException {
        YamlConfiguration staged = YamlConfiguration.loadConfiguration(
                new StringReader(this.config.getConfiguration().saveToString()));
        Path backup = backupDirectory.resolve("item-models-before-refresh.yml");
        if (!Files.exists(backup)) {
            this.writeAtomically(backup, staged.saveToString());
        }
        YamlConfiguration original = new YamlConfiguration();
        try {
            original.load(backup.toFile());
        } catch (org.bukkit.configuration.InvalidConfigurationException e) {
            throw new IOException("Invalid original numeric refresh configuration", e);
        }
        Set<String> guideMappings = Set.of(
                "SLIMEFUN_GUIDE",
                "_UI_BACKGROUND",
                "_UI_BACK",
                "_UI_MENU",
                "_UI_SEARCH",
                "_UI_WIKI",
                "_UI_PREVIOUS_ACTIVE",
                "_UI_PREVIOUS_INACTIVE",
                "_UI_NEXT_ACTIVE",
                "_UI_NEXT_INACTIVE");
        List<String> changed = new ArrayList<>();
        for (var entry : targets.entrySet()) {
            String id = entry.getKey();
            int target = entry.getValue();
            if (target <= 0 || (SlimefunItem.getById(id) == null && !guideMappings.contains(id))) {
                continue;
            }
            // Bukkit getInt truncates fractions and returns zero for missing or mistyped values.
            // A rewrite requires the same explicit integer at backup, in memory and in the staged file.
            if (!(staged.get(id) instanceof Integer configured)
                    || configured == target
                    || !hasExactModelData(id, configured)
                    || !configured.equals(original.get(id))) {
                continue;
            }
            if (configured == 0 || configured.equals(previous.get(id))) {
                staged.set(id, target);
                changed.add(id);
            }
        }
        if (!changed.isEmpty()) {
            this.writeAtomically(this.config.getFile().toPath(), staged.saveToString());
            changed.forEach(id -> this.config.setValue(id, targets.get(id)));
            modified = true;
        }
        return changed.size();
    }

    public int getHostedPackTemplateMismatchCount() {
        FileConfiguration bundled = this.loadBundledModelConfiguration();
        int mismatches = 0;
        for (String id : bundled.getKeys(false)) {
            SlimefunItem definition = SlimefunItem.getById(id);
            if (definition == null
                    || !hasExactModelData(id, 0)
                    || !this.hasBundledFloat(definition.getItem(), bundled.getInt(id))) continue;
            ++mismatches;
        }
        for (SlimefunGuideMode mode : SlimefunGuideMode.values()) {
            SlimefunGuideImplementation guide = Slimefun.getRegistry().getSlimefunGuide(mode);
            if (guide == null
                    || !hasExactModelData("SLIMEFUN_GUIDE", 0)
                    || !this.hasBundledFloat(guide.getItem(), bundled.getInt("SLIMEFUN_GUIDE"))) continue;
            ++mismatches;
        }
        return mismatches;
    }

    private boolean hasBundledFloat(ItemStack item, int bundledModel) {
        if (bundledModel == 0 || item == null || !item.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        List floats = meta.getCustomModelDataComponent().getFloats();
        return meta.hasCustomModelDataComponent()
                && !floats.isEmpty()
                && Float.compare(((Float) floats.get(0)).floatValue(), bundledModel) == 0;
    }

    private void writeAtomically(Path file, String text) throws IOException {
        Path temporary =
                Files.createTempFile(file.toAbsolutePath().getParent(), "item-models-", ".tmp", new FileAttribute[0]);
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE); ) {
                ByteBuffer bytes = StandardCharsets.UTF_8.encode(text);
                while (bytes.hasRemaining()) {
                    channel.write(bytes);
                }
                channel.force(true);
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
