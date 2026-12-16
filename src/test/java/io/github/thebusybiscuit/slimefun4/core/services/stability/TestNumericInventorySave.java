package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestNumericInventorySave {
    private static boolean visit(ItemDoctorReport staged) {
        staged.inventoryScanned();
        staged.stackScanned();
        staged.itemModelCandidateFound("STEEL_INGOT");
        staged.itemModelCandidateFound("GUIDE");
        staged.itemModelConflictFound("BRONZE_INGOT");
        staged.itemModelRepaired();
        staged.itemModelRepaired();
        staged.stackRepaired();
        return true;
    }

    @Test
    void nestedRepairsWaitForTheCorrectOwnerAndDoNotSuppressDiagnostics() {
        var report = new ItemDoctorReport(true);
        var first = new CompletableFuture<Void>();
        var second = new CompletableFuture<Void>();
        var a = NumericInventorySave.inspect(report, TestNumericInventorySave::visit, () -> first);
        var b = NumericInventorySave.inspect(report, TestNumericInventorySave::visit, () -> second);
        assertEquals(2, report.getInventories());
        assertEquals(2, report.getScannedStacks());
        assertEquals(4, report.getItemModelCandidates());
        assertEquals(Map.of("BRONZE_INGOT", 2L), report.getItemModelConflictCounts());
        assertEquals(0, report.getItemModelRepairs());
        assertEquals(0, report.getRepairedStacks());
        second.complete(null);
        b.join();
        assertFalse(a.isDone());
        assertEquals(2, report.getItemModelRepairs());
        assertEquals(1, report.getRepairedStacks());
        var lost = new IllegalStateException("generation retired");
        first.completeExceptionally(lost);
        assertSame(lost, assertThrows(CompletionException.class, a::join).getCause());
        assertEquals(2, report.getItemModelRepairs());
        assertEquals(1, report.getRepairedStacks());
    }

    @Test
    void noWriteForDeferredOwnersAndNoCreditForRefusedOrCancelledSaves() {
        var report = new ItemDoctorReport(true);
        assertNull(NumericInventorySave.inspect(
                report,
                staged -> {
                    staged.itemModelOwnerDeferred(true);
                    return false;
                },
                () -> fail("no save for unchanged inventory")));
        assertEquals(1, report.getItemModelManagedOwnerDeferrals());
        var failed = NumericInventorySave.inspect(report, TestNumericInventorySave::visit, () -> {
            throw new IllegalStateException("submission refused");
        });
        assertTrue(failed.isCompletedExceptionally());
        var owner = new CompletableFuture<Void>();
        var pending = NumericInventorySave.inspect(report, TestNumericInventorySave::visit, () -> owner);
        owner.cancel(false);
        assertTrue(pending.isCompletedExceptionally());
        assertEquals(0, report.getItemModelRepairs());
        assertEquals(0, report.getRepairedStacks());
        assertEquals(4, report.getItemModelCandidates());
    }

    @Test
    void revokedVisitCannotSaveOrCreditAnEarlierSlot() {
        var report = new ItemDoctorReport(true);
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        var failed = NumericInventorySave.inspect(
                report,
                staged -> {
                    boolean changed = visit(staged);
                    active.set(false);
                    return changed;
                },
                active::get,
                () -> fail("lost owner cannot submit a save"));
        assertTrue(failed.isCompletedExceptionally());
        assertEquals(2, report.getItemModelCandidates());
        assertEquals(0, report.getItemModelRepairs());
        assertEquals(0, report.getRepairedStacks());
    }

    @Test
    void failedInspectionRetainsObservationsAndCannotClaimChanges() {
        var report = new ItemDoctorReport(true);
        assertThrows(
                IllegalArgumentException.class,
                () -> NumericInventorySave.inspect(
                        report,
                        staged -> {
                            visit(staged);
                            throw new IllegalArgumentException("read interrupted");
                        },
                        () -> fail("failed inspection cannot submit")));
        assertEquals(1, report.getInventories());
        assertEquals(2, report.getItemModelCandidates());
        assertEquals(0, report.getItemModelRepairs());
        assertEquals(0, report.getRepairedStacks());
    }

    @Test
    void latePlacedSaveCannotClearReviewAfterAbort(@TempDir Path directory) throws IOException {
        var report = new ItemDoctorReport(true);
        var journal = ResourcePackDoctorBackup.create(directory, "server-update");
        var owner = new CompletableFuture<Void>();
        report.itemModelCandidateFound("NTW_QUANTUM_STORAGE_14");
        var tracked = NumericInventorySave.placedQuantum(report, journal, owner);
        report.markComplete();
        assertTrue(report.hasModelCandidatesToReview());
        assertTrue(owner.complete(null));
        tracked.join();
        assertTrue(report.hasModelCandidatesToReview());
        assertEquals(0, report.getItemModelRepairs());
        assertEquals(0, report.getRepairedStacks());
    }

    @Test
    void lateMenuSavePreservesEarlierAcknowledgedRepairs() {
        var report = new ItemDoctorReport(true);
        var first = new CompletableFuture<Void>();
        var second = new CompletableFuture<Void>();
        var earlier = NumericInventorySave.inspect(report, TestNumericInventorySave::visit, () -> first);
        var later = NumericInventorySave.inspect(report, TestNumericInventorySave::visit, () -> second);
        first.complete(null);
        earlier.join();
        report.markComplete();
        assertTrue(second.complete(null));
        later.join();
        assertEquals(4, report.getItemModelCandidates());
        assertEquals(2, report.getItemModelRepairs());
        assertEquals(1, report.getRepairedStacks());
        assertTrue(report.hasModelCandidatesToReview());
    }
}
