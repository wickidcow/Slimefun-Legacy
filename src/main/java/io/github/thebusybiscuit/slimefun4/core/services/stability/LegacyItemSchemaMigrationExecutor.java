package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.api.diagnostics.LegacyItemSchemaCandidate;
import io.github.thebusybiscuit.slimefun4.api.diagnostics.LegacyItemSchemaMigrator;
import io.github.thebusybiscuit.slimefun4.api.diagnostics.LegacyItemSchemaProbe;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;

/** Executes one consumed, fingerprint-approved same-ID schema plan against live ItemStacks. */
public final class LegacyItemSchemaMigrationExecutor extends ItemDoctorTraversalExecutor {

    private static final int MAX_CONTAINER_DEPTH = 4;

    private final LegacyItemSchemaMigrationPlan plan;
    private final Map<String, LegacyItemSchemaProbe> probesByItemId;
    private final Map<String, LegacyItemSchemaMigrator> migratorsByType;
    private final Map<LegacyItemSchemaMigrationPlan.Authorization, AtomicLong> remainingAuthorizations =
            new HashMap<>();
    private final AtomicLong authorizedCandidates = new AtomicLong();
    private final AtomicLong migrated = new AtomicLong();
    private final AtomicLong skipped = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();

    LegacyItemSchemaMigrationExecutor(
            @Nonnull LegacyItemSchemaMigrationPlan plan,
            @Nonnull Map<String, LegacyItemSchemaProbe> probesByItemId,
            @Nonnull Map<String, LegacyItemSchemaMigrator> migratorsByType) {
        this.plan = plan;
        this.probesByItemId = Map.copyOf(probesByItemId);
        this.migratorsByType = Map.copyOf(migratorsByType);
        for (LegacyItemSchemaMigrationPlan.Authorization authorization : plan.authorizations()) {
            remainingAuthorizations.put(authorization, new AtomicLong(authorization.candidateCount()));
        }
    }

    public @Nonnull LegacyItemSchemaMigrationPlan getPlan() {
        return plan;
    }

    public long getAuthorizedCandidates() {
        return authorizedCandidates.get();
    }

    public long getMigrated() {
        return migrated.get();
    }

    public long getSkipped() {
        return skipped.get();
    }

    public long getFailures() {
        return failures.get();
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
        if (item == null || item.getType() == Material.AIR) return false;
        report.stackScanned();
        boolean changed = false;
        try {
            Optional<String> storedId = Slimefun.getItemDataService().getItemData(item);
            if (storedId.isPresent()) {
                report.slimefunStackFound();
                changed = migrateCandidate(item, storedId.get(), report);
            }
            if (depth < MAX_CONTAINER_DEPTH) {
                changed |= inspectNestedItems(item, report, depth + 1);
            }
            return changed;
        } catch (RuntimeException | LinkageError exception) {
            failures.incrementAndGet();
            report.failure();
            Slimefun.logger().log(Level.WARNING, "Schema migration skipped a failing live ItemStack.", exception);
            return changed;
        }
    }

    private boolean inspectNestedItems(ItemStack item, ItemDoctorReport report, int depth) {
        if (!item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        if (meta instanceof BundleMeta bundleMeta && bundleMeta.hasItems()) {
            // Some servers expose live child mirrors even from cloned bundle metadata.
            List<ItemStack> contents =
                    bundleMeta.getItems().stream().map(ItemStack::clone).toList();
            boolean nestedChanged = false;
            for (ItemStack nested : contents) {
                nestedChanged |= inspectItem(nested, report, depth);
            }
            if (nestedChanged) {
                bundleMeta.setItems(contents);
                return publishNested(item, bundleMeta);
            }
        }

        if (meta instanceof BlockStateMeta blockStateMeta && blockStateMeta.hasBlockState()) {
            BlockState blockState = blockStateMeta.getBlockState();
            if (blockState instanceof Container container
                    && !DoctorPhysicalInventoryAccess.hasAttachedLootTable(container)
                    && inspectInventory(container.getSnapshotInventory(), report, depth)) {
                blockStateMeta.setBlockState(container);
                return publishNested(item, blockStateMeta);
            }
        }
        return false;
    }

    private static boolean publishNested(ItemStack item, ItemMeta meta) {
        if (!item.setItemMeta(meta)) throw new IllegalStateException("Rejected nested schema metadata");
        return true;
    }

    // A schema claim never authorizes replacing an inventory, its contents or the keys used to resolve a bag.
    private static boolean protectedContents(ItemMeta meta) {
        return meta instanceof BundleMeta
                || meta instanceof BlockStateMeta
                || BackpackLinkAudit.hasBindingKey(meta.getPersistentDataContainer())
                || PlayerBackpack.getLegacyBackpackIdentity(meta).isPresent();
    }

    private boolean migrateCandidate(ItemStack item, String slimefunId, ItemDoctorReport report) {
        LegacyItemSchemaProbe probe = probesByItemId.get(slimefunId);
        if (probe == null) return false;
        if (protectedContents(item.getItemMeta())) {
            skipped.incrementAndGet();
            return false;
        }
        LegacyItemSchemaCandidate candidate = probe.probeItem(item.clone(), slimefunId);
        if (candidate == null || candidate.getValidationClaim() == null) return false;

        LegacyItemSchemaMigrationPlan.Authorization authorization =
                plan.findAuthorization(slimefunId, candidate.getCandidateType(), candidate.getValidationClaim());
        if (authorization == null || !consumeAuthorization(authorization)) {
            skipped.incrementAndGet();
            return false;
        }

        LegacyItemSchemaMigrator migrator = migratorsByType.get(candidate.getCandidateType());
        if (migrator == null) {
            failures.incrementAndGet();
            report.failure();
            return false;
        }

        authorizedCandidates.incrementAndGet();
        ItemStack original = item.clone();
        ItemStack staged = original.clone();
        try {
            boolean changed = migrator.migrateItem(
                    staged,
                    slimefunId,
                    candidate.getCandidateType(),
                    candidate.getValidationClaim(),
                    authorization.migrationPayload());

            if (!changed && staged.equals(original)) {
                skipped.incrementAndGet();
                return false;
            }
            var resultingId = Slimefun.getItemDataService().getItemData(staged);
            if (!changed
                    || resultingId.isEmpty()
                    || !slimefunId.equals(resultingId.get())
                    || staged.getType() != original.getType()
                    || staged.getAmount() != original.getAmount()) {
                throw new IllegalStateException("Schema migration changed the material, count, ID or undeclared state");
            }
            if (staged.equals(original)) {
                skipped.incrementAndGet();
                return false;
            }

            // Verify that one metadata write can represent the entire change before touching the live reference.
            ItemMeta replacement = staged.getItemMeta();
            ItemStack trial = original.clone();
            if (protectedContents(replacement)
                    || !trial.setItemMeta(replacement)
                    || !trial.equals(staged)
                    || !item.equals(original)
                    || !item.setItemMeta(replacement)) {
                throw new IllegalStateException("Schema metadata is unsafe, stale or cannot be applied exactly");
            }
            migrated.incrementAndGet();
            report.stackRepaired();
            return true;
        } catch (RuntimeException | LinkageError exception) {
            failures.incrementAndGet();
            report.failure();
            Slimefun.logger().log(Level.WARNING, "Doctor could not apply the addon item schema.", exception);
            return false;
        }
    }

    private boolean consumeAuthorization(LegacyItemSchemaMigrationPlan.Authorization authorization) {
        AtomicLong remaining = remainingAuthorizations.get(authorization);
        if (remaining == null) return false;
        while (true) {
            long value = remaining.get();
            if (value <= 0L) return false;
            if (remaining.compareAndSet(value, value - 1L)) return true;
        }
    }
}
