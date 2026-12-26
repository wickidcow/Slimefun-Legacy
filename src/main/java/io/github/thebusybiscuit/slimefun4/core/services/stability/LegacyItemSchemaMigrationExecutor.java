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
        return inspectInventory(inventory, report, 0) > 0;
    }

    private int inspectInventory(@Nonnull Inventory inventory, @Nonnull ItemDoctorReport report, int depth) {
        report.inventoryScanned();
        int changed = 0;
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (item == null || item.getType().isAir()) continue;
            int repairs = inspectItem(item, report, depth, new Slot(inventory, slot));
            if (repairs > 0) {
                inventory.setItem(slot, item);
                if (depth == 0) recordRepairs(report, repairs);
                changed += repairs;
            }
        }
        return changed;
    }

    @Override
    boolean inspectItem(@Nullable ItemStack item, @Nonnull ItemDoctorReport report) {
        if (item == null || item.getType().isAir()) return false;
        int repairs = inspectItem(item, report, 0, null);
        if (repairs > 0) recordRepairs(report, repairs);
        return repairs > 0;
    }

    // A successful write into a detached child does not count until its outermost parent accepts it.
    private void recordRepairs(ItemDoctorReport report, int repairs) {
        migrated.addAndGet(repairs);
        for (int i = 0; i < repairs; i++) report.stackRepaired();
    }

    private record Slot(Inventory inventory, int index) {
        boolean changed(ItemStack original) {
            return !original.equals(inventory.getItem(index));
        }
    }

    private int inspectItem(ItemStack item, ItemDoctorReport report, int depth, @Nullable Slot owner) {
        report.stackScanned();
        try {
            Optional<String> storedId = Slimefun.getItemDataService().getItemData(item);
            if (storedId.isPresent()) {
                report.slimefunStackFound();
                if (migrateCandidate(item, storedId.get(), report, owner)) return 1;
            }
            return depth < MAX_CONTAINER_DEPTH ? inspectNestedItems(item, report, depth + 1, owner) : 0;
        } catch (RuntimeException | LinkageError exception) {
            failures.incrementAndGet();
            report.failure();
            Slimefun.logger().log(Level.WARNING, "Schema migration skipped a failing live ItemStack.", exception);
            return 0;
        }
    }

    private int inspectNestedItems(ItemStack item, ItemDoctorReport report, int depth, @Nullable Slot owner) {
        if (!item.hasItemMeta()) return 0;
        ItemMeta meta = item.getItemMeta();
        if (meta instanceof BundleMeta bundleMeta && bundleMeta.hasItems()) {
            ItemStack original = item.clone();
            // Some servers expose live child mirrors even from cloned bundle metadata.
            List<ItemStack> contents =
                    bundleMeta.getItems().stream().map(ItemStack::clone).toList();
            int repairs = 0;
            for (ItemStack nested : contents) {
                repairs += inspectItem(nested, report, depth, null);
            }
            if (repairs > 0) {
                bundleMeta.setItems(contents);
                if (!contents.equals(bundleMeta.getItems()))
                    throw new IllegalStateException("Rejected bundle contents");
                publishNested(item, original, bundleMeta, owner);
            }
            return repairs;
        }

        if (meta instanceof BlockStateMeta blockStateMeta && blockStateMeta.hasBlockState()) {
            BlockState blockState = blockStateMeta.getBlockState();
            if (blockState instanceof Container container
                    && !DoctorPhysicalInventoryAccess.hasAttachedLootTable(container)) {
                ItemStack original = item.clone();
                int repairs = inspectInventory(container.getSnapshotInventory(), report, depth);
                if (repairs > 0) {
                    blockStateMeta.setBlockState(container);
                    publishNested(item, original, blockStateMeta, owner);
                }
                return repairs;
            }
        }
        return 0;
    }

    private static void publishNested(ItemStack item, ItemStack original, ItemMeta meta, @Nullable Slot owner) {
        if (!item.equals(original) || (owner != null && owner.changed(original)) || !item.setItemMeta(meta)) {
            throw new IllegalStateException("Rejected or stale nested schema metadata");
        }
    }

    // A schema claim never authorizes replacing an inventory, its contents or the keys used to resolve a bag.
    private static boolean protectedContents(ItemMeta meta) {
        return meta instanceof BundleMeta
                || meta instanceof BlockStateMeta
                || BackpackLinkAudit.hasBindingKey(meta.getPersistentDataContainer())
                || PlayerBackpack.getLegacyBackpackIdentity(meta).isPresent();
    }

    private boolean migrateCandidate(ItemStack item, String slimefunId, ItemDoctorReport report, @Nullable Slot owner) {
        LegacyItemSchemaProbe probe = probesByItemId.get(slimefunId);
        if (probe == null) return false;
        if (protectedContents(item.getItemMeta())) {
            skipped.incrementAndGet();
            return false;
        }
        ItemStack original = item.clone();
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
                    || (owner != null && owner.changed(original))
                    || !item.setItemMeta(replacement)) {
                throw new IllegalStateException("Schema metadata is unsafe, stale or cannot be applied exactly");
            }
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
