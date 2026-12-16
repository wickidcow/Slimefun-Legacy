package io.github.thebusybiscuit.slimefun4.core.services.stability;

import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/** Separates live numeric inspection counters from the owner's asynchronous save outcome. */
final class NumericInventorySave {
    private NumericInventorySave() {}

    /** Keep the save after a placed update. Never restore stock or grant credit on lost evidence. */
    static CompletableFuture<Void> placedQuantum(
            ItemDoctorReport report, ResourcePackDoctorBackup backup, CompletableFuture<Void> save) {
        return save.thenRun(() -> {
            if (backup.itemJournalFailed()) {
                report.failure();
            } else {
                report.recordVerifiedItemModelRepairs(1, 1);
            }
        });
    }

    /**
     * Run on the inventory owner. The caller tracks the returned stage and records failures once.
     * Null means no change. The continuation only updates counters, never the inventory.
     */
    @Nullable static CompletableFuture<Void> inspect(
            ItemDoctorReport report, Predicate<ItemDoctorReport> visit, Supplier<CompletableFuture<Void>> save) {
        return inspect(report, visit, () -> true, save);
    }

    @Nullable static CompletableFuture<Void> inspect(
            ItemDoctorReport report,
            Predicate<ItemDoctorReport> visit,
            BooleanSupplier authorized,
            Supplier<CompletableFuture<Void>> save) {
        ItemDoctorReport staged = new ItemDoctorReport(true);
        boolean changed;
        try {
            changed = visit.test(staged);
        } finally {
            report.mergeItemModels(staged, false);
        }
        if (!changed) {
            return null;
        }
        long models = staged.getItemModelRepairs();
        long stacks = staged.getRepairedStacks();
        try {
            // A later slot may have retired the visit after an earlier verified write.
            if (!authorized.getAsBoolean()) {
                throw new IllegalStateException("Numeric inventory owner retired before save");
            }
            return save.get().thenRun(() -> report.recordVerifiedItemModelRepairs(models, stacks));
        } catch (RuntimeException | LinkageError failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }
}
