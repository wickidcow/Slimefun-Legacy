package io.github.thebusybiscuit.slimefun4.core.services.stability;

import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class TestItemDoctorReportItemModels {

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
        Assertions.assertEquals(
                Map.of("COPPER_INGOT", 1L, "STEEL_INGOT", 2L),
                report.getItemModelCandidateCounts());
    }

    @Test
    void persistedRepairsCountOnlyVerifiedRowsIncludingNestedModels() {
        ItemDoctorReport report = new ItemDoctorReport(true);
        var prepared = Map.of("written", new ResourcePackDoctorService.PreparedRepairCounts(3L, 2L),
                "stale", new ResourcePackDoctorService.PreparedRepairCounts(9L, 5L),
                "failed", new ResourcePackDoctorService.PreparedRepairCounts(7L, 4L));
        for (int i = 0; i < 19; i++) report.itemModelCandidateFound("STEEL_INGOT");

        ResourcePackDoctorService.accountVerifiedPersistedRepairs(report, prepared, java.util.Set.of());
        Assertions.assertEquals(0L, report.getItemModelRepairs());
        Assertions.assertThrows(IllegalStateException.class, () ->
                ResourcePackDoctorService.accountVerifiedPersistedRepairs(
                        report, prepared, java.util.Set.of("written", "unknown")));
        Assertions.assertEquals(0L, report.getItemModelRepairs());
        ResourcePackDoctorService.accountVerifiedPersistedRepairs(report, prepared, java.util.Set.of("written"));

        Assertions.assertEquals(3L, report.getItemModelRepairs());
        Assertions.assertEquals(2L, report.getRepairedStacks());
        Assertions.assertEquals(19L, report.getItemModelCandidates());
    }

    @Test
    void testItemModelConflictCounts() {
        ItemDoctorReport report = new ItemDoctorReport(false);

        report.itemModelConflictFound("STEEL_INGOT");
        report.itemModelConflictFound("STEEL_INGOT");
        report.itemModelConflictFound("COPPER_INGOT");

        Assertions.assertEquals(3L, report.getItemModelConflicts());
        Assertions.assertEquals(
                Map.of("COPPER_INGOT", 1L, "STEEL_INGOT", 2L),
                report.getItemModelConflictCounts());
    }
}
