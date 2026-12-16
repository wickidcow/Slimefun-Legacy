package io.github.thebusybiscuit.slimefun4.core.services.stability;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class TestItemDoctorReportItemModels {

    @Test
    void completedRepairsDoNotRecommendRemovingModelsOrHideDeferrals() {
        var report = new ItemDoctorReport(true);
        for (int i = 0; i < 244; i++) {
            report.itemModelCandidateFound("STEEL_INGOT");
            report.itemModelRepaired();
        }
        report.itemModelReadinessDeferred("unavailable");
        report.itemModelOwnerDeferred(true);
        report.markComplete();

        Assertions.assertFalse(report.hasModelCandidatesToReview());
        Assertions.assertEquals(244L, report.getItemModelCandidates());
        Assertions.assertEquals(244L, report.getItemModelRepairs());
        Assertions.assertEquals(1L, report.getItemModelReadinessDeferrals());
        Assertions.assertEquals(1L, report.getItemModelManagedOwnerDeferrals());
    }

    @Test
    void previewsAndPartialResultsNeedReviewOnlyAfterCompletion() {
        for (boolean repair : new boolean[] {false, true}) {
            var report = new ItemDoctorReport(repair);
            report.itemModelCandidateFound("A");
            report.itemModelCandidateFound("B");
            if (repair) report.itemModelRepaired();
            Assertions.assertFalse(report.hasModelCandidatesToReview());
            report.markComplete();
            Assertions.assertTrue(report.hasModelCandidatesToReview());
        }
        var empty = new ItemDoctorReport(false);
        empty.markComplete();
        Assertions.assertFalse(empty.hasModelCandidatesToReview());
    }

    @Test
    void testItemModelCandidateCountsAndRepairs() {
        ItemDoctorReport report = new ItemDoctorReport(true);

        report.itemModelCandidateFound("STEEL_INGOT");
        report.itemModelCandidateFound("STEEL_INGOT");
        report.itemModelCandidateFound("COPPER_INGOT");
        report.itemModelRepaired();
        report.itemModelRepaired();

        Assertions.assertEquals(3L, report.getItemModelCandidates());
        Assertions.assertEquals(2L, report.getItemModelRepairs());
        Assertions.assertEquals(Map.of("COPPER_INGOT", 1L, "STEEL_INGOT", 2L), report.getItemModelCandidateCounts());
    }

    @Test
    void persistedRepairsCountOnlyVerifiedRowsIncludingNestedModels() {
        ItemDoctorReport report = new ItemDoctorReport(true);
        var prepared = Map.of(
                "written",
                new ResourcePackDoctorService.PreparedRepairCounts(3L, 2L),
                "stale",
                new ResourcePackDoctorService.PreparedRepairCounts(9L, 5L),
                "failed",
                new ResourcePackDoctorService.PreparedRepairCounts(7L, 4L));
        for (int i = 0; i < 19; i++) report.itemModelCandidateFound("STEEL_INGOT");

        ResourcePackDoctorService.accountVerifiedPersistedRepairs(report, prepared, java.util.Set.of());
        Assertions.assertEquals(0L, report.getItemModelRepairs());
        Assertions.assertThrows(
                IllegalStateException.class,
                () -> ResourcePackDoctorService.accountVerifiedPersistedRepairs(
                        report, prepared, java.util.Set.of("written", "unknown")));
        Assertions.assertEquals(0L, report.getItemModelRepairs());
        ResourcePackDoctorService.accountVerifiedPersistedRepairs(report, prepared, java.util.Set.of("written"));

        Assertions.assertEquals(3L, report.getItemModelRepairs());
        Assertions.assertEquals(2L, report.getRepairedStacks());
        Assertions.assertEquals(19L, report.getItemModelCandidates());
    }

    @Test
    void numericPersistedCodecFailureDoesNotPreventLaterRowsFromPreparing() {
        var operations = List.<ResourcePackDoctorService.NumericRowOperation<String>>of(
                () -> "first",
                () -> {
                    throw new IllegalArgumentException("corrupt legacy row");
                },
                () -> null,
                () -> {
                    throw new IOException("round-trip mismatch");
                },
                () -> {
                    throw new LinkageError("incompatible codec");
                },
                () -> "last");
        var results = operations.stream()
                .map(ResourcePackDoctorService::attemptNumericRow)
                .toList();

        Assertions.assertEquals("first", results.get(0).value());
        Assertions.assertNull(results.get(0).failure());
        Assertions.assertInstanceOf(
                IllegalArgumentException.class, results.get(1).failure());
        Assertions.assertNull(results.get(1).value());
        Assertions.assertNull(results.get(2).value());
        Assertions.assertNull(results.get(2).failure());
        Assertions.assertInstanceOf(IOException.class, results.get(3).failure());
        Assertions.assertInstanceOf(LinkageError.class, results.get(4).failure());
        Assertions.assertEquals("last", results.get(5).value());
        Assertions.assertNull(results.get(5).failure());
    }

    @Test
    void numericPersistedCodecIsolationDoesNotSwallowFatalErrors() {
        Assertions.assertThrows(
                AssertionError.class,
                () -> ResourcePackDoctorService.attemptNumericRow(() -> {
                    throw new AssertionError("fatal invariant failure");
                }));
    }

    @Test
    void testItemModelConflictCounts() {
        ItemDoctorReport report = new ItemDoctorReport(false);

        report.itemModelConflictFound("STEEL_INGOT");
        report.itemModelConflictFound("STEEL_INGOT");
        report.itemModelConflictFound("COPPER_INGOT");

        Assertions.assertEquals(3L, report.getItemModelConflicts());
        Assertions.assertEquals(Map.of("COPPER_INGOT", 1L, "STEEL_INGOT", 2L), report.getItemModelConflictCounts());
    }
}
