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
        assertEquals(2146L, scan.getItemModelReadinessDeferralCounts().get("block data not loaded").longValue());
        assertEquals(1L, scan.getItemModelReadinessDeferralCounts().get("inventory recovery guard").longValue());
        assertEquals(1L, scan.getItemModelManagedOwnerDeferrals());
        assertEquals(1L, scan.getItemModelUnresolvedOwnerDeferrals());
        assertEquals(0L, scan.getFailures());
        assertEquals(0L, scan.getItemModelRepairs());
        assertThrows(UnsupportedOperationException.class,
                () -> scan.getItemModelReadinessDeferralCounts().put("other", 1L));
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
        assertEquals(2L, scan.getItemModelReadinessDeferralCounts().get("block pending removal").longValue());
        assertEquals(1L, scan.getFailures());
        assertEquals(0L, scan.getItemModelRepairs());
    }
}
