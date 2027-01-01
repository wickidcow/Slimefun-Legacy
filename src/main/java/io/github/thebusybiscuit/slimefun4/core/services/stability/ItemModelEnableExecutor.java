package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.guide.SlimefunGuideMode;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.tools.DeepcoreTunnelTool;
import io.github.thebusybiscuit.slimefun4.implementation.items.tools.Paxel;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Applies the selected model map to existing ItemStacks. Basic adoption fills only an empty lane.
 * Numeric upgrades also recognize stored zeros and exact historical values for the same ID.
 * Configured sync also checks the registered template during preview. All modes preserve other lanes.
 */
final class ItemModelEnableExecutor extends ItemDoctorTraversalExecutor {

    static final int MAX_CONTAINER_DEPTH = 4;
    static final String NESTED_DEPTH_DEFERRED = "nested storage depth limit reached";
    static final NamespacedKey IE2_STORAGE_DISPLAY = new NamespacedKey("infinityexpansion2", "display_item");
    static final NamespacedKey FLUFFY_STORAGE_DISPLAY = new NamespacedKey("fluffymachines", "fluffykey");
    static final NamespacedKey IE2_MOB_ID = new NamespacedKey("infinityexpansion2", "mob_data_id");
    private static final NamespacedKey[] DANK_PRIVATE_KEYS = {
        new NamespacedKey("danktech2", "dank_instance"), new NamespacedKey("danktech2", "trash_instance")
    };
    private static final NamespacedKey[] BETTER_CHESTS_PRIVATE_KEYS = {
        new NamespacedKey("betterchests", "drawer_portable_item_v2"),
        new NamespacedKey("betterchests", "drawer_portable_count_v2"),
        new NamespacedKey("betterchests", "item"),
        new NamespacedKey("betterchests", "stored"),
        new NamespacedKey("betterchests", "display"),
        new NamespacedKey("betterchests", "empty")
    };

    private final boolean repair;
    private final boolean explicitSync;
    private final ServerItemUpdate update;
    private final Map<String, Integer> bundledModels;
    private final NumericPackRefreshPlan refresh;

    ItemModelEnableExecutor(boolean repair) {
        this.repair = repair;
        this.explicitSync = false;
        this.bundledModels = loadBundledModels();
        this.refresh = null;
        this.update = null;
    }

    ItemModelEnableExecutor(boolean repair, NumericPackRefreshPlan refresh) {
        this(repair, refresh, null);
    }

    ItemModelEnableExecutor(boolean repair, NumericPackRefreshPlan refresh, ServerItemUpdate update) {
        this(repair, refresh, update, false);
    }

    // An existing checkpoint or live-upgrade window did not approve additional source icons.
    static ItemModelEnableExecutor explicitPass(boolean repair, NumericPackRefreshPlan plan) {
        return new ItemModelEnableExecutor(repair, plan, null, plan.configuredOnly());
    }

    // Explicit general scans and repairs use the same guarded metadata policy in both modes.
    static ItemModelEnableExecutor stackPass(boolean repair, NumericPackRefreshPlan plan, ServerItemUpdate update) {
        return new ItemModelEnableExecutor(repair, plan, update, true);
    }

    private ItemModelEnableExecutor(
            boolean repair, NumericPackRefreshPlan refresh, ServerItemUpdate update, boolean explicitSync) {
        this.explicitSync = explicitSync;
        this.update = update;
        this.repair = repair;
        this.refresh = refresh;
        this.bundledModels = refresh.targets();
    }

    ServerItemUpdate storageUpdate() {
        return java.util.Objects.requireNonNull(update);
    }

    boolean isServerUpdate() {
        return update != null;
    }

    boolean isNumericRefresh() {
        return refresh != null;
    }

    @Override
    boolean inspectInventory(@Nonnull Inventory inventory, @Nonnull ItemDoctorReport report) {
        return ResourcePackModelExecutor.inspectStandaloneInventory(this, inventory, report, null, null);
    }

    @Override
    boolean inspectItem(@Nullable ItemStack item, @Nonnull ItemDoctorReport report) {
        return inspectItem(item, report, 0);
    }

    private boolean inspectItem(@Nullable ItemStack item, @Nonnull ItemDoctorReport report, int depth) {
        if (item == null || item.getType() == Material.AIR) {
            return false;
        }

        report.stackScanned();
        boolean changed = false;
        try {
            ItemMeta meta = item.getItemMeta();
            if (meta != null && item.hasItemMeta()) {
                var data = meta.getPersistentDataContainer();
                String privateReason = refresh == null ? genericStorageHold(data) : BackpackLinkAudit.repairHold(data);
                if (privateReason == null && refresh != null) privateReason = privateStorageReason(data);
                if (privateReason != null) {
                    report.itemModelReadinessDeferred(privateReason);
                    return false;
                }
            }
            Optional<String> storedId = Slimefun.getItemDataService().getItemData(item);
            // Private display templates belong to their storage owner. The
            // dedicated adapter must update the reserve identity and buffers
            // together, not a generic inventory traversal.
            if (refresh != null
                    && meta != null
                    && (meta.getPersistentDataContainer().has(IE2_STORAGE_DISPLAY)
                            || meta.getPersistentDataContainer().has(FLUFFY_STORAGE_DISPLAY))) {
                storedId.filter(bundledModels::containsKey).ifPresent(report::itemModelConflictFound);
                return false;
            }
            if (NestedModelItems.deferSharedContents(item, meta, report)) return false;
            if (storedId.isPresent()) {
                report.slimefunStackFound();
                if (update != null) {
                    String id = storedId.get();
                    // A card's hidden registration is not its physical template. Only the proven
                    // variant may supply a numeric correction. Never replace the card or its lore.
                    if (explicitSync && (OscillatorModels.GENERIC.equals(id) || MobCardModels.isCard(id))) {
                        if (item.getAmount() < 1 || item.getAmount() > item.getMaxStackSize()) {
                            report.itemModelConflictFound(id);
                            return false;
                        }
                        return inspectCandidate(item, id, report);
                    }
                    return update.inspect(item, id, report, refresh, repair);
                }
                changed = inspectCandidate(item, storedId.get(), report);
            } else if (update == null && refresh != null && guideMode(item) != null) {
                report.slimefunStackFound();
                changed = inspectCandidate(item, "SLIMEFUN_GUIDE", report);
            }

            if (!NestedModelItems.canContainItems(meta)) return changed;
            if (depth < MAX_CONTAINER_DEPTH) {
                changed |= NestedModelItems.inspect(item, report, depth + 1, this::inspectItem);
            } else if (refresh != null && hasStorageBeyondDepthLimit(item.getItemMeta())) {
                report.itemModelReadinessDeferred(NESTED_DEPTH_DEFERRED);
            }
            return changed;
        } catch (RuntimeException | LinkageError exception) {
            report.failure();
            Slimefun.logger().log(Level.WARNING, "Hosted-pack Doctor skipped a failing ItemStack.", exception);
            return changed;
        }
    }

    static boolean deferGenericInspection(ItemStack item, @Nullable ItemMeta meta, ItemDoctorReport report) {
        if (meta != null && item.hasItemMeta()) {
            String reason = genericStorageHold(meta.getPersistentDataContainer());
            if (reason != null) {
                report.itemModelReadinessDeferred(reason);
                return true;
            }
        }
        return NestedModelItems.deferSharedContents(item, meta, report);
    }

    // Exact owner keys, including malformed/partial records: do not invoke an addon
    // codec from a generic scan or update the outer model independently of its owner.
    static @Nullable String genericStorageHold(PersistentDataContainer data) {
        if (data.has(IE2_STORAGE_DISPLAY) || data.has(FLUFFY_STORAGE_DISPLAY)) {
            return "private storage display requires its owner";
        }
        return BackpackLinkAudit.repairHold(data);
    }

    private static @Nullable String privateStorageReason(PersistentDataContainer data) {
        for (NamespacedKey key : DANK_PRIVATE_KEYS) {
            if (data.has(key)) {
                return "DankTech2 private pack or filter requires owner migration";
            }
        }
        for (NamespacedKey key : BETTER_CHESTS_PRIVATE_KEYS) {
            if (data.has(key)) {
                return "BetterChests private portable record or display requires owner migration";
            }
        }
        return null;
    }

    private boolean allowsMapping(String id) {
        var textures = Slimefun.getItemTextureService();
        int configured = textures.getModelData(id);
        if (!textures.hasExactModelData(id, configured)) {
            return false;
        }
        if (refresh != null) {
            return refresh.allowsConfig(id, configured, repair);
        }
        int bundled = bundledModels.getOrDefault(id, 0);
        return bundled > 0 && (configured == 0 || configured == bundled);
    }

    // Core Paxels retain their saved ID while mining or smithing changes the vanilla tool.
    // The bundled route covers these forms. A custom route may cover only the registered form.
    static boolean matchesNumericMaterial(
            @Nullable SlimefunItem definition, String id, Material template, Material actual, int target) {
        if (template == actual) return true;
        if (target != 2201302
                || definition == null
                || definition.getState() != ItemState.ENABLED
                || !id.equals(definition.getId())
                || definition.getAddon() != Slimefun.instance()) {
            return false;
        }
        boolean netherite = actual == Material.NETHERITE_PICKAXE
                || actual == Material.NETHERITE_AXE
                || actual == Material.NETHERITE_SHOVEL;
        return switch (id) {
            case "ADVENTURERS_PAXEL" ->
                definition instanceof Paxel
                        && template == Material.DIAMOND_PICKAXE
                        && (netherite || actual == Material.DIAMOND_AXE || actual == Material.DIAMOND_SHOVEL);
            case "ADVENTURERS_DEEPCORE_PAXEL_3X3", "ADVENTURERS_DEEPCORE_PAXEL_5X5", "ADVENTURERS_DEEPCORE_PAXEL_9X9" ->
                definition instanceof DeepcoreTunnelTool && template == Material.NETHERITE_PICKAXE && netherite;
            default -> false;
        };
    }

    private boolean inspectCandidate(ItemStack item, String slimefunId, ItemDoctorReport report) {
        SlimefunItem definition = SlimefunItem.getById(slimefunId);
        String guide = refresh != null && "SLIMEFUN_GUIDE".equals(slimefunId) ? guideMode(item) : null;
        if (definition == null && guide == null) {
            return false;
        }

        // Verify the saved ID before a generic IE2 card is resolved to its mob.
        // The generic registration is a placeholder. Only the variant owns the material.
        if (refresh != null
                && refresh.configuredOnly()
                && definition != null
                && (definition.getState() != ItemState.ENABLED || !slimefunId.equals(definition.getId()))) {
            report.itemModelConflictFound(slimefunId);
            return false;
        }

        String modelId = slimefunId;
        boolean genericCard = false;
        if (OscillatorModels.GENERIC.equals(slimefunId)) {
            // Old journals, catch-up and unrelated pack operations never inherit permission
            // to touch an oscillator. Only a fresh sync or a general stack check qualifies.
            if (!explicitSync) return false;
            var oscillator = OscillatorModels.resolve(item);
            if (oscillator == null || !Slimefun.getItemTextureService().hasExactModelData(slimefunId, 0)) {
                report.itemModelConflictFound(slimefunId);
                return false;
            }
            definition = oscillator;
            modelId = oscillator.getId();
        } else if (MobCardModels.isCard(slimefunId)) {
            var variant = MobCardModels.resolve(item, slimefunId);
            genericCard = MobCardModels.GENERIC.equals(slimefunId);
            if (variant == null || (genericCard && !allowsMapping(slimefunId))) {
                report.itemModelConflictFound(slimefunId);
                return false;
            }
            modelId = variant.getId();
            definition = variant;
        }

        int bundledModel = bundledModels.getOrDefault(modelId, 0);
        if (bundledModel == 0) {
            return false;
        }

        if (!allowsMapping(modelId)) {
            report.itemModelConflictFound(slimefunId);
            return false;
        }
        if (refresh != null) {
            ItemStack template = definition == null ? guideTemplate(guide) : definition.getItem();
            if (template == null
                    || !matchesNumericMaterial(definition, modelId, template.getType(), item.getType(), bundledModel)
                    || ((repair || refresh.configuredOnly()) && !hasModel(template, bundledModel))) {
                report.itemModelConflictFound(slimefunId);
                return false;
            }
        }

        ItemMeta currentMeta = item.getItemMeta();
        CustomModelDataComponent component = currentMeta.getCustomModelDataComponent();
        List<Float> floats = new ArrayList<>(component.getFloats());

        if (!floats.isEmpty()) {
            if (Float.compare(floats.get(0), (float) bundledModel) != 0) {
                // Older crafted cards can carry the official generic icon even
                // though their mob PDC identifies a registered per-mob template.
                int genericModel = bundledModels.getOrDefault(MobCardModels.GENERIC, 0);
                float first = floats.get(0);
                boolean knownGeneric = refresh != null
                        && genericCard
                        && genericModel > 0
                        && (Float.compare(first, (float) genericModel) == 0
                                || refresh.replaceable(MobCardModels.GENERIC, first));
                if (!knownGeneric && explicitSync && MobCardModels.isCard(modelId)) {
                    // resolve() already checked the stored variant, exact mob PDC, carrier and current template.
                    // Only the official, still enabled generic icon is evidence on a per-mob ID.
                    var generic = SlimefunItem.getById(MobCardModels.GENERIC);
                    knownGeneric = genericModel > 0
                            && first == genericModel
                            && refresh.bundledSources().getOrDefault(MobCardModels.GENERIC, 0) == genericModel
                            && allowsMapping(MobCardModels.GENERIC)
                            && generic != null
                            && generic.getState() == ItemState.ENABLED
                            && MobCardModels.GENERIC.equals(generic.getId());
                }
                if (refresh == null || (!refresh.replaceable(modelId, first) && !knownGeneric)) {
                    report.itemModelConflictFound(slimefunId);
                    if (refresh != null) report.numericConflictPreserved();
                    return false;
                }
            } else {
                if (refresh != null) report.exactModelMatched();
                return false;
            }
        }

        report.itemModelCandidateFound(refresh != null && refresh.configuredOnly() ? modelId : slimefunId);
        if (!repair) {
            return false;
        }

        ItemMeta originalMeta = currentMeta.clone();
        try {
            if (floats.isEmpty()) {
                floats.add((float) bundledModel);
            } else {
                floats.set(0, (float) bundledModel);
            }
            component.setFloats(floats);
            currentMeta.setCustomModelDataComponent(component);
            if (!item.setItemMeta(currentMeta)) {
                throw new IllegalStateException("Server rejected numeric model metadata");
            }

            Optional<String> resultingId = Slimefun.getItemDataService().getItemData(item);
            if (refresh != null && !ResourcePackModelExecutor.sameNumericMeta(currentMeta, item.getItemMeta(), 0)) {
                throw new IllegalStateException("Numeric model metadata could not be verified after preparation");
            }
            if ((guide != null
                            ? !guide.equals(guideMode(item))
                            : resultingId.isEmpty() || !slimefunId.equals(resultingId.get()))
                    || (refresh != null
                            && !originalMeta
                                    .getPersistentDataContainer()
                                    .equals(item.getItemMeta().getPersistentDataContainer()))) {
                item.setItemMeta(originalMeta);
                report.failure();
                Slimefun.logger()
                        .warning(
                                "Hosted-pack Doctor refused a repair because the Slimefun item ID changed unexpectedly.");
                return false;
            }

            report.itemModelRepaired();
            report.stackRepaired();
            return true;
        } catch (RuntimeException | LinkageError exception) {
            try {
                item.setItemMeta(originalMeta);
            } catch (RuntimeException | LinkageError rollbackError) {
                exception.addSuppressed(rollbackError);
            }
            report.failure();
            Slimefun.logger()
                    .log(
                            Level.WARNING,
                            "Doctor could not safely apply the numeric model to " + slimefunId + '.',
                            exception);
            return false;
        }
    }

    // At the boundary, only establish whether a detached snapshot is empty.
    // Never inspect its children, resolve loot or obtain a live inventory.
    static boolean hasStorageBeyondDepthLimit(@Nullable ItemMeta meta) {
        if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
            return true;
        }
        if (meta instanceof BlockStateMeta blockMeta
                && blockMeta.hasBlockState()
                && blockMeta.getBlockState() instanceof Container container) {
            try {
                if (DoctorPhysicalInventoryAccess.hasAttachedLootTable(container)) {
                    return true;
                }
                Inventory snapshot = container.getSnapshotInventory();
                return snapshot == null || !snapshot.isEmpty();
            } catch (RuntimeException | LinkageError unavailable) {
                // An unreadable snapshot is not evidence that the container is empty.
                return true;
            }
        }
        return false;
    }

    private String guideMode(ItemStack item) {
        if (!item.hasItemMeta() || Slimefun.getRegistry().getGuideDataKey() == null) {
            return null;
        }
        String mode = item.getItemMeta()
                .getPersistentDataContainer()
                .get(Slimefun.getRegistry().getGuideDataKey(), PersistentDataType.STRING);
        return "SURVIVAL_MODE".equals(mode) || "CHEAT_MODE".equals(mode) ? mode : null;
    }

    private ItemStack guideTemplate(String mode) {
        var guide = Slimefun.getRegistry().getSlimefunGuide(SlimefunGuideMode.valueOf(mode));
        return guide == null ? null : guide.getItem();
    }

    private boolean hasModel(ItemStack item, int model) {
        if (!item.hasItemMeta()) {
            return false;
        }
        List<Float> floats = item.getItemMeta().getCustomModelDataComponent().getFloats();
        return !floats.isEmpty() && Float.compare(floats.get(0), (float) model) == 0;
    }

    private static Map<String, Integer> loadBundledModels() {
        Map<String, Integer> models = new HashMap<>();
        InputStream stream = Slimefun.class.getResourceAsStream("/item-models.yml");
        if (stream == null) {
            Slimefun.logger().warning("Hosted-pack Doctor could not find the bundled item-models.yml resource.");
            return models;
        }

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            FileConfiguration config = YamlConfiguration.loadConfiguration(reader);
            for (String key : config.getKeys(false)) {
                int model = config.getInt(key);
                if (model != 0) {
                    models.put(key, model);
                }
            }
        } catch (RuntimeException | java.io.IOException exception) {
            Slimefun.logger()
                    .log(Level.SEVERE, "Hosted-pack Doctor could not load bundled item-model mappings.", exception);
        }

        return Map.copyOf(models);
    }
}
