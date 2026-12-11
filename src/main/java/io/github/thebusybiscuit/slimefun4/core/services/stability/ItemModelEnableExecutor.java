package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.guide.SlimefunGuideMode;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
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
    private static final String MOB_CARD = "IE_MOB_DATA_CARD";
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
    private final Map<String, Integer> bundledModels;
    private final NumericPackRefreshPlan refresh;

    ItemModelEnableExecutor(boolean repair) {
        this.repair = repair;
        this.bundledModels = loadBundledModels();
        this.refresh = null;
    }

    ItemModelEnableExecutor(boolean repair, NumericPackRefreshPlan refresh) {
        this.repair = repair;
        this.refresh = refresh;
        this.bundledModels = refresh.targets();
    }

    boolean isNumericRefresh() {
        return refresh != null;
    }

    @Override
    boolean inspectInventory(@Nonnull Inventory inventory, @Nonnull ItemDoctorReport report) {
        return inspectInventory(inventory, report, 0);
    }

    private boolean inspectInventory(@Nonnull Inventory inventory, @Nonnull ItemDoctorReport report, int depth) {
        report.inventoryScanned();
        boolean changed = false;
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (inspectItem(item, report, depth)) {
                inventory.setItem(slot, item);
                changed = true;
            }
        }
        return changed;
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
            if (refresh != null && item.hasItemMeta()) {
                String privateReason = privateStorageReason(item.getItemMeta().getPersistentDataContainer());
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
                    && item.hasItemMeta()
                    && (item.getItemMeta().getPersistentDataContainer().has(IE2_STORAGE_DISPLAY)
                            || item.getItemMeta().getPersistentDataContainer().has(FLUFFY_STORAGE_DISPLAY))) {
                storedId.filter(bundledModels::containsKey).ifPresent(report::itemModelConflictFound);
                return false;
            }
            if (storedId.isPresent()) {
                report.slimefunStackFound();
                changed = inspectCandidate(item, storedId.get(), report);
            } else if (refresh != null && guideMode(item) != null) {
                report.slimefunStackFound();
                changed = inspectCandidate(item, "SLIMEFUN_GUIDE", report);
            }

            if (depth < MAX_CONTAINER_DEPTH) {
                changed |= inspectNestedItems(item, report, depth + 1);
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

    // Exact owner keys, including malformed/partial records: do not invoke an addon
    // codec from a generic scan or update the outer model independently of its owner.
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

    private boolean inspectCandidate(ItemStack item, String slimefunId, ItemDoctorReport report) {
        SlimefunItem definition = SlimefunItem.getById(slimefunId);
        String guide = refresh != null && "SLIMEFUN_GUIDE".equals(slimefunId) ? guideMode(item) : null;
        if (definition == null && guide == null) {
            return false;
        }

        // Verify the saved ID before a generic IE2 card is resolved to its mob.
        // The generic registration is a placeholder. Only the variant owns the material.
        if (refresh != null && refresh.configuredOnly() && definition != null
                && (definition.getState() != ItemState.ENABLED || !slimefunId.equals(definition.getId()))) {
            report.itemModelConflictFound(slimefunId);
            return false;
        }

        String modelId = slimefunId;
        boolean genericCard = false;
        if (refresh != null
                && (MOB_CARD.equals(slimefunId)
                        || (slimefunId.startsWith(MOB_CARD + "_") && !slimefunId.equals(MOB_CARD + "_EMPTY")))) {
            String mob = item.getItemMeta().getPersistentDataContainer().get(IE2_MOB_ID, PersistentDataType.STRING);
            // Built-in IE2 keys are lower-case snake_case. Refuse unknown custom
            // naming rules rather than infer an identity from a texture or lore.
            if (mob == null || !mob.matches("[a-z0-9_]+")) {
                report.itemModelConflictFound(slimefunId);
                return false;
            }
            String variantId = MOB_CARD + "_" + mob.toUpperCase(Locale.ROOT);
            if (!MOB_CARD.equals(slimefunId) && !variantId.equals(slimefunId)) {
                report.itemModelConflictFound(slimefunId);
                return false;
            }
            var variant = SlimefunItem.getById(variantId);
            if (variant == null
                    || !variantId.equals(variant.getId())
                    || variant.getState() != ItemState.ENABLED
                    || variant.getItem().getType() != item.getType()
                    || !mob.equals(variant.getItem()
                            .getItemMeta()
                            .getPersistentDataContainer()
                            .get(IE2_MOB_ID, PersistentDataType.STRING))) {
                report.itemModelConflictFound(slimefunId);
                return false;
            }
            genericCard = MOB_CARD.equals(slimefunId);
            if (genericCard
                    && !refresh.allowsConfig(
                            MOB_CARD, Slimefun.getItemTextureService().getModelData(MOB_CARD), repair)) {
                report.itemModelConflictFound(slimefunId);
                return false;
            }
            modelId = variantId;
            definition = variant;
        }

        int bundledModel = bundledModels.getOrDefault(modelId, 0);
        if (bundledModel == 0) {
            return false;
        }

        int configuredModel = Slimefun.getItemTextureService().getModelData(modelId);
        if (refresh != null) {
            if (!refresh.allowsConfig(modelId, configuredModel, repair)) {
                report.itemModelConflictFound(slimefunId);
                return false;
            }
            ItemStack template = definition == null ? guideTemplate(guide) : definition.getItem();
            if (template == null
                    || template.getType() != item.getType()
                    || ((repair || refresh.configuredOnly()) && !hasModel(template, bundledModel))) {
                report.itemModelConflictFound(slimefunId);
                return false;
            }
        } else if (configuredModel != 0 && configuredModel != bundledModel) {
            return false;
        }

        ItemMeta currentMeta = item.getItemMeta();
        CustomModelDataComponent component = currentMeta.getCustomModelDataComponent();
        List<Float> floats = new ArrayList<>(component.getFloats());

        if (!floats.isEmpty()) {
            if (Float.compare(floats.get(0), (float) bundledModel) != 0) {
                // Older crafted cards can carry the official generic icon even
                // though their mob PDC identifies a registered per-mob template.
                int genericModel = bundledModels.getOrDefault(MOB_CARD, 0);
                float first = floats.get(0);
                boolean knownGeneric = genericCard
                        && genericModel > 0
                        && (Float.compare(first, (float) genericModel) == 0 || refresh.replaceable(MOB_CARD, first));
                if (refresh == null || (!refresh.replaceable(modelId, first) && !knownGeneric)) {
                    report.itemModelConflictFound(slimefunId);
                    return false;
                }
            } else {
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
    private static boolean hasStorageBeyondDepthLimit(@Nullable ItemMeta meta) {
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

    private boolean inspectNestedItems(ItemStack item, ItemDoctorReport report, int depth) {
        if (refresh != null) return inspectNumericNestedItems(item, report, depth);
        boolean changed = false;

        ItemMeta meta = item.getItemMeta();
        if (meta instanceof BundleMeta bundleMeta && bundleMeta.hasItems()) {
            List<ItemStack> contents = new ArrayList<>(bundleMeta.getItems());
            boolean nestedChanged = false;
            for (ItemStack nested : contents) {
                nestedChanged |= inspectItem(nested, report, depth);
            }
            if (nestedChanged) {
                bundleMeta.setItems(contents);
                item.setItemMeta(bundleMeta);
                changed = true;
            }
        }

        meta = item.getItemMeta();
        if (meta instanceof BlockStateMeta blockStateMeta && blockStateMeta.hasBlockState()) {
            BlockState blockState = blockStateMeta.getBlockState();
            if (blockState instanceof Container container
                    && inspectInventory(container.getInventory(), report, depth)) {
                blockStateMeta.setBlockState(container);
                item.setItemMeta(blockStateMeta);
                changed = true;
            }
        }

        return changed;
    }

    /**
     * Work exclusively on detached snapshots. A failed child or rejected outer
     * setter makes the enclosing stack ineligible for the journaled publication.
     */
    private boolean inspectNumericNestedItems(ItemStack item, ItemDoctorReport report, int depth) {
        ItemMeta meta = item.getItemMeta();
        long failuresBefore = report.getFailures();
        if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
            List<ItemStack> contents = new ArrayList<>();
            boolean changed = false;
            for (ItemStack child : bundle.getItems()) {
                ItemStack copy = copyNumericChild(child);
                changed |= inspectItem(copy, report, depth);
                contents.add(copy);
            }
            if (!changed || report.getFailures() != failuresBefore) return false;
            bundle.setItems(contents.stream().map(ItemStack::clone).toList());
            if (!ResourcePackModelExecutor.sameNumericContents(contents, bundle.getItems(), depth)) {
                throw new IllegalStateException("Numeric bundle preparation changed its expected contents");
            }
            publishNumericNestedMeta(item, bundle);
            return true;
        }
        if (meta instanceof BlockStateMeta blockMeta
                && blockMeta.hasBlockState()
                && blockMeta.getBlockState() instanceof Container container) {
            if (DoctorPhysicalInventoryAccess.hasAttachedLootTable(container)) {
                report.itemModelReadinessDeferred("nested container has unresolved loot table");
                return false;
            }
            Inventory inventory = container.getSnapshotInventory();
            List<ItemStack> contents = new ArrayList<>();
            List<Integer> changedSlots = new ArrayList<>();
            report.inventoryScanned();
            for (int slot = 0; slot < inventory.getSize(); slot++) {
                ItemStack copy = copyNumericChild(inventory.getItem(slot));
                if (inspectItem(copy, report, depth)) changedSlots.add(slot);
                contents.add(copy);
            }
            if (changedSlots.isEmpty() || report.getFailures() != failuresBefore) return false;
            for (int slot : changedSlots) {
                inventory.setItem(slot, contents.get(slot).clone());
            }
            if (!ResourcePackModelExecutor.sameNumericContents(
                    contents, Arrays.asList(inventory.getContents()), depth)) {
                throw new IllegalStateException("Numeric container preparation changed its expected slots");
            }
            blockMeta.setBlockState(container);
            if (!(blockMeta.getBlockState() instanceof Container prepared)
                    || DoctorPhysicalInventoryAccess.hasAttachedLootTable(prepared)
                    || !ResourcePackModelExecutor.sameNumericContents(
                            contents,
                            Arrays.asList(prepared.getSnapshotInventory().getContents()),
                            depth)) {
                throw new IllegalStateException("Numeric container state rejected the prepared slots");
            }
            publishNumericNestedMeta(item, blockMeta);
            return true;
        }
        return false;
    }

    private static ItemStack copyNumericChild(@Nullable ItemStack child) {
        if (child == null) return null;
        ItemStack copy = child.clone();
        if (!ResourcePackModelExecutor.sameNumericSlot(child, copy)) {
            throw new IllegalStateException("Nested numeric item could not be copied exactly");
        }
        return copy;
    }

    static void publishNumericNestedMeta(ItemStack item, ItemMeta expected) {
        Material type = item.getType();
        int amount = item.getAmount();
        if (!item.setItemMeta(expected.clone())
                || item.getType() != type
                || item.getAmount() != amount
                || !ResourcePackModelExecutor.sameNumericMeta(expected, item.getItemMeta(), 0)) {
            throw new IllegalStateException("Numeric nested metadata publication could not be verified");
        }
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
