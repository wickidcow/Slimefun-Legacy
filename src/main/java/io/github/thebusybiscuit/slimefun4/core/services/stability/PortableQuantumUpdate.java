package io.github.thebusybiscuit.slimefun4.core.services.stability;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/** Optional Networks bridge for one explicit auto pass. Never decode private PDC in core. */
final class PortableQuantumUpdate {
    private static final NamespacedKey CURRENT = new NamespacedKey("networks", "quantum_storage");
    private static final NamespacedKey LEGACY = new NamespacedKey("networks-changed", "quantum_storage");
    private final NumericPackRefreshPlan plan;
    private final Plugin owner;
    private final Method prepare;

    PortableQuantumUpdate(NumericPackRefreshPlan plan) {
        this.plan = plan;
        owner = Bukkit.getPluginManager().getPlugin("Networks");
        prepare = resolve(owner);
    }

    private static Method resolve(Plugin plugin) {
        if (!NetworksDrawerSession.Registration.eligible(plugin)) return null;
        try {
            ClassLoader loader = plugin.getClass().getClassLoader();
            Class<?> bridge = Class.forName(
                    "io.github.sefiraat.networks.utils.datatypes.PortableQuantumTextureRefresh", false, loader);
            if (bridge.getClassLoader() != loader) return null;
            return bridge.getMethod("prepareForDoctor", ItemStack.class, UnaryOperator.class);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError missing) {
            return null;
        }
    }

    static boolean matches(ItemStack item) {
        var data = item.getPersistentDataContainer();
        return data.has(CURRENT) || data.has(LEGACY);
    }

    boolean active() {
        return prepare != null && NetworksDrawerSession.Registration.eligible(owner);
    }

    // Retain the original menu and sequence across the backup handoff. The Networks
    // bridge also invokes this guard under its cache lock immediately before publication.
    static BooleanSupplier placedMenuGuard(
            BlockDataController controller,
            SlimefunBlockData data,
            NumericPhysicalJournal batch,
            BooleanSupplier active) {
        var menu = data.getBlockMenu();
        // A reset can rebuild the same inventory or restore its original reference
        // without a tracked slot edit. The old backup must not authorize either.
        Object backing = menu.doctorBackingGeneration();
        var inventory = menu.toInventory();
        long revision = menu.captureChangeSequence();
        // The holder and cache lookups can span a tracked transfer or retirement.
        // Check the original revision again even on the last call from Networks.
        BooleanSupplier sameMenu = () -> active.getAsBoolean()
                && data.getBlockMenu() == menu
                && menu.toInventory() == inventory
                && !menu.locked()
                && menu.captureChangeSequence() == revision
                && menu.doctorBackingGeneration() == backing;
        return () -> sameMenu.getAsBoolean()
                && inventory.getLocation() == null
                && inventory.getHolder(false) == menu
                && controller.isCurrentDoctorInventoryOwner(data)
                && sameMenu.getAsBoolean()
                && batch.intact();
    }

    PlacedQuantumJournal.Publication preparePlaced(
            SlimefunBlockData data,
            ItemDoctorReport report,
            NumericPhysicalJournal batch,
            BooleanSupplier runOwnsChunk) {
        report.inventoryScanned();
        try {
            var definition = SlimefunItem.getById(data.getSfId());
            if (!active()
                    || definition == null
                    || definition.getAddon() != owner
                    || definition.isDisabled()
                    || !data.getSfId().startsWith("NTW_QUANTUM_STORAGE_")) {
                report.itemModelReadinessDeferred("placed Quantum owner unavailable");
                return null;
            }
            var loader = owner.getClass().getClassLoader();
            var bridge = Class.forName(
                    "io.github.sefiraat.networks.utils.datatypes.PlacedQuantumTextureRefresh", false, loader);
            if (bridge.getClassLoader() != loader) throw new ClassNotFoundException();
            var method = bridge.getMethod(
                    "prepareForDoctor",
                    SlimefunBlockData.class,
                    UnaryOperator.class,
                    BiConsumer.class,
                    BooleanSupplier.class);
            var controller = Slimefun.getDatabaseManager().getBlockDataController();
            var ownsMenu = placedMenuGuard(controller, data, batch, () -> runOwnsChunk.getAsBoolean() && active());
            if (!ownsMenu.getAsBoolean()) {
                report.itemModelReadinessDeferred("placed Quantum requires its own unlocked menu");
                return null;
            }
            var policy = new TemplatePolicy();
            var originals = new PlacedQuantumJournal();
            UnaryOperator<ItemStack> authorize = policy::applyPlaced;
            var action = (BooleanSupplier) method.invoke(null, data, authorize, originals, ownsMenu);
            if (action != null && active()) {
                report.stackScanned();
                report.slimefunStackFound();
                if (policy.canonical && originals.isEmpty()) return null;
                if (policy.replacement) {
                    if (!originals.stage(batch, data.getKey(), data.getSfId(), policy.original)) {
                        report.itemModelReadinessDeferred(
                                "placed Quantum originals inconsistent or over backup budget");
                        return null;
                    }
                    report.itemModelCandidateFound(data.getSfId());
                    return new PlacedQuantumJournal.Publication(batch, ownsMenu, policy::stillApproved, action);
                }
            }
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // Older Networks builds and unprovable private state remain protected.
        }
        report.itemModelReadinessDeferred("placed Quantum requires a stable cache, menu and matching ledger");
        return null;
    }

    boolean inspect(ItemStack item, ItemDoctorReport report) {
        report.stackScanned();
        try {
            String id = Slimefun.getItemDataService().getItemData(item).orElse("");
            var definition = id.startsWith("NTW_QUANTUM_STORAGE_") ? SlimefunItem.getById(id) : null;
            var data = item.getItemMeta().getPersistentDataContainer();
            if (!active()
                    || definition == null
                    || definition.getAddon() != owner
                    || definition.isDisabled()
                    || item.getAmount() != 1
                    || !id.equals(definition.getId())
                    || data.has(ItemModelEnableExecutor.IE2_STORAGE_DISPLAY)
                    || data.has(ItemModelEnableExecutor.FLUFFY_STORAGE_DISPLAY)
                    || ItemModelEnableExecutor.privateStorageReason(data) != null) {
                return defer(report);
            }
            report.slimefunStackFound();
            ItemStack detached = item.clone();
            if (!exact(item, detached)) return defer(report);
            var policy = new TemplatePolicy();
            ItemStack result = (ItemStack) prepare.invoke(null, detached, policy);
            if (result == null || !active() || !exact(item, detached)) return defer(report);
            if (result == detached && policy.canonical) return false;
            if (!policy.replacement
                    || result.getAmount() != 1
                    || result.getType() != item.getType()
                    || !id.equals(
                            Slimefun.getItemDataService().getItemData(result).orElse(null))
                    || !item.setItemMeta(result.getItemMeta())
                    || !exact(result, item)) return defer(report);
            report.itemModelCandidateFound(id);
            report.itemModelRepaired();
            report.stackRepaired();
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return defer(report);
        }
    }

    private static boolean defer(ItemDoctorReport report) {
        report.itemModelReadinessDeferred(
                "portable Quantum Storage requires a verified Networks owner and stable template");
        return false;
    }

    static boolean exact(ItemStack expected, ItemStack actual) {
        if (!ResourcePackModelExecutor.sameNumericSlot(expected, actual)) return false;
        // A provider may reuse one encoder buffer for both stacks. Freeze the first
        // image before the second call can overwrite the evidence we are comparing.
        byte[] image = expected.serializeAsBytes();
        if (image == null || image.length == 0) return false;
        byte[] frozen = image.clone();
        return Arrays.equals(frozen, actual.serializeAsBytes());
    }

    final class TemplatePolicy implements UnaryOperator<ItemStack> {
        private boolean inspected;
        private boolean canonical;
        private boolean replacement;
        private ItemStack original;
        private ItemStack approved;

        @Override
        public ItemStack apply(ItemStack template) {
            if (inspected || !active() || matches(template)) return null;
            inspected = true;
            var decision = ResourcePackDoctorService.classifyDrawerTemplate(plan, template);
            canonical = decision.disposition() == NetworksDrawerPreparation.Disposition.ALREADY_CANONICAL;
            replacement = decision.disposition() == NetworksDrawerPreparation.Disposition.REPLACEMENT;
            approved = decision.replacement();
            return canonical ? template : approved;
        }

        // Keep both sides of the placed policy decision private across the asynchronous backup.
        ItemStack applyPlaced(ItemStack template) {
            var result = apply(template);
            if (result == null || !replacement) return result;
            // Networks checks that only the first model changed. Core must also check
            // that the specific model crossing the bridge is the one it authorized.
            original = placedCopy(template);
            var proposed = original == null ? null : placedCopy(result);
            if (proposed == null) replacement = false;
            return proposed;
        }

        boolean stillApproved() {
            if (!replacement || original == null) return false;
            var input = placedCopy(original);
            if (input == null) return false;
            var recheck = new TemplatePolicy();
            var result = recheck.apply(input);
            return recheck.replacement && exact(approved, result);
        }

        private static ItemStack placedCopy(ItemStack source) {
            // Freeze before clone: a faulty provider can mutate its source or reuse its encoder buffer.
            byte[] image = source.serializeAsBytes();
            if (image == null || image.length == 0 || image.length > PlacedQuantumJournal.MAX_IMAGE_BYTES) return null;
            byte[] frozen = image.clone();
            var copy = source.clone();
            if (copy == source || !ResourcePackModelExecutor.sameNumericSlot(source, copy)) return null;
            return Arrays.equals(frozen, copy.serializeAsBytes()) ? copy : null;
        }
    }
}
