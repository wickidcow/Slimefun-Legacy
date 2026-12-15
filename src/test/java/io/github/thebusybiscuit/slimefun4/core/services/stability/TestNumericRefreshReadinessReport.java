package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class TestNumericRefreshReadinessReport {

    @Test
    void largeDeferredInventoryScanRetainsCountsWithoutReportingCorruption() {
        ItemDoctorReport scan = new ItemDoctorReport(false);
        for (int i = 0; i < 2146; i++) {
            scan.itemModelReadinessDeferred("block data not loaded");
        }
        scan.itemModelReadinessDeferred("inventory recovery guard");
        scan.itemModelOwnerDeferred(true);
        scan.itemModelOwnerDeferred(false);
        assertEquals(2147L, scan.getItemModelReadinessDeferrals());
        assertEquals(
                2146L,
                scan.getItemModelReadinessDeferralCounts()
                        .get("block data not loaded")
                        .longValue());
        assertEquals(
                1L,
                scan.getItemModelReadinessDeferralCounts()
                        .get("inventory recovery guard")
                        .longValue());
        assertEquals(1L, scan.getItemModelManagedOwnerDeferrals());
        assertEquals(1L, scan.getItemModelUnresolvedOwnerDeferrals());
        assertEquals(0L, scan.getFailures());
        assertEquals(0L, scan.getItemModelRepairs());
        assertThrows(
                UnsupportedOperationException.class,
                () -> scan.getItemModelReadinessDeferralCounts().put("other", 1L));
    }

    @Test
    void previewBoundsWarningsAndSeparatesUnavailableMenusFromActualFailures() {
        var scan = new ItemDoctorReport(false);
        int samples = 0;
        for (int i = 0; i < 3864; i++) {
            String reason = i < 8 ? "Networks menus offline for maintenance" : "block data not loaded";
            if (ItemDoctorService.recordModelDeferral(scan, false, reason)) samples++;
        }
        assertEquals(8, samples);
        assertEquals(3864L, scan.getItemModelReadinessDeferrals());
        assertEquals(0L, scan.getFailures());
        ItemDoctorService.recordModelDeferral(scan, false, "inventory recovery guard");
        assertEquals(1L, scan.getFailures());
        var write = new ItemDoctorReport(true);
        ItemDoctorService.recordModelDeferral(write, false, "block data not loaded");
        assertEquals(1L, write.getFailures());
        assertEquals(0L, write.getItemModelReadinessDeferrals());
        ItemDoctorService.recordModelDeferral(write, true, "Networks menus offline for maintenance");
        assertEquals(1L, write.getFailures());
        assertEquals(1L, write.getItemModelReadinessDeferrals());
    }

    @Test
    void mergingDeferralsDoesNotSuppressActualFailures() {
        ItemDoctorReport scan = new ItemDoctorReport(false);
        ItemDoctorReport stage = new ItemDoctorReport(false);
        stage.itemModelReadinessDeferred("block pending removal");
        stage.itemModelReadinessDeferred("block pending removal");
        stage.failure();
        scan.mergeItemModels(stage, false);
        assertEquals(2L, scan.getItemModelReadinessDeferrals());
        assertEquals(
                2L,
                scan.getItemModelReadinessDeferralCounts()
                        .get("block pending removal")
                        .longValue());
        assertEquals(1L, scan.getFailures());
        assertEquals(0L, scan.getItemModelRepairs());
    }
}
