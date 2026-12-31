package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class TestResourcePackPassProgress {
    @Test
    void stackPhaseUsesSeparateStatusWithoutReplacingMigrationEvidence() {
        for (boolean repair : new boolean[] {false, true}) {
            var pass = new ResourcePackPassProgress("stack", repair, 0L);
            assertTrue(pass.stackCheck);
            assertEquals(repair, pass.loaded.isRepairMode());
            assertEquals(repair, pass.beginDatabase(0).report.isRepairMode());
            assertTrue(pass.running(0L).getFirst().contains(repair ? "stack repair" : "stack preview"));
            assertFalse(new ResourcePackPassProgress("update", repair, 0L).stackCheck);
            assertFalse(new ResourcePackPassProgress("sync", repair, 0L).stackCheck);
        }
    }

    @Test
    void showsWorkWithoutTreatingDispatchedSourcesAsFinishedInventories() {
        var pass = new ResourcePackPassProgress("sync", false, 0L);
        assertTrue(pass.running(0L).getFirst().contains("sync preview | Inventories and backpacks"));
        pass.loaded.inventoryScanned();
        pass.loaded.backpackScanned();
        pass.loaded.stackScanned();
        pass.loaded.itemModelCandidateFound("MODEL");
        pass.pending.incrementAndGet();
        pass.sourcesRemaining = 0;
        pass.backpackIdsRemaining = 2;
        pass.inventoriesDone = true;
        String status = String.join(" ", pass.running(TimeUnit.SECONDS.toNanos(77)));
        assertTrue(status.contains("Backpacks | 1m 17s elapsed"));
        assertTrue(status.contains("inventories 1 | backpacks 1 | stacks 1"));
        assertTrue(status.contains("Live models | candidates 1 | repairs 0"));
        assertTrue(status.contains("universal entries 0 | backpack IDs left 2 | tasks and saves in flight 1"));
        assertFalse(status.contains("Complete"));
        pass.backpacksDone = true;
        assertTrue(pass.running(0L).getFirst().contains("Waiting for saves"));
    }

    @Test
    void aNewStorageAttemptReplacesItsCountersButKeepsTheWholePassClock() {
        var pass = new ResourcePackPassProgress("refresh", true, 10L);
        pass.loaded.markComplete();
        var db = pass.beginDatabase(0);
        assertTrue(pass.running(10L).getFirst().contains("Reading database snapshot"));
        db.total = 9;
        db.visited = 5;
        db.report.itemModelCandidateFound("SAMPLE");
        String status = String.join(" ", pass.running(10L + TimeUnit.SECONDS.toNanos(122)));
        assertTrue(status.contains("refresh repair | Checking database rows | 2m 2s elapsed"));
        assertTrue(status.contains("attempt 1 | rows visited 5 of 9 | remaining 4 | candidates 1"));
        db.saving = true;
        assertTrue(pass.running(10L).getFirst().contains("Saving and verifying"));
        db.retrying = true;
        assertTrue(pass.running(10L).getFirst().contains("Storage busy"));
        pass.beginDatabase(1);
        String retry = String.join(" ", pass.running(10L + TimeUnit.SECONDS.toNanos(123)));
        assertTrue(retry.contains("attempt 2 | candidates 0"));
        assertTrue(retry.contains("2m 3s elapsed"));
        assertFalse(retry.contains("5 of 9"));
    }

    @Test
    void freezesLiveAndVerifiedDatabaseTotalsIndependently() {
        var pass = new ResourcePackPassProgress("sync", true, 0L);
        pass.loaded.itemModelCandidateFound("A");
        pass.loaded.itemModelRepaired();
        pass.loaded.itemModelOwnerDeferred(true);
        pass.loaded.itemModelReadinessDeferred("unavailable");
        var db = pass.beginDatabase(0);
        db.report.itemModelCandidateFound("B");
        db.report.itemModelCandidateFound("C");
        db.report.itemModelConflictFound("D");
        db.report.itemModelOwnerDeferred(false);
        db.report.recordVerifiedItemModelRepairs(2L, 2L);
        var result = new ResourcePackDoctorService.SweepResult(pass.loaded, db.report, 10L, 1L, 3L, false, 5L, 2L);
        var lines = pass.finished(result, TimeUnit.SECONDS.toNanos(316));
        pass.loaded.failure();
        String status = String.join(" ", lines);
        assertTrue(status.contains("Last pass | sync repair | Complete | 5m 16s elapsed"));
        assertTrue(status.contains("Live models | candidates 1 | repairs 1"));
        assertTrue(status.contains("Database rows | visited 10 | saved 1 | deferred 3 | protected in cache 5"));
        assertTrue(status.contains("Database models | candidates 2 | verified repairs 2"));
        assertTrue(status.contains("conflicts 1 | failures 0"));
        assertTrue(status.contains("unready 1 | managed 1 | unresolved 1"));
        assertFalse(status.contains("Resource-pack Doctor pass:"));
        assertThrows(UnsupportedOperationException.class, lines::clear);
    }

    @Test
    void failedBusyAndInterruptedPassesCannotLookClean() {
        var pass = new ResourcePackPassProgress("install", false, 0L);
        var rows = pass.beginDatabase(3).report;
        rows.failure();
        for (boolean busy : new boolean[] {true, false}) {
            var outcome = new ResourcePackDoctorService.SweepResult(pass.loaded, rows, 0L, 0L, 0L, busy);
            String status = String.join(" ", pass.finished(outcome, 1L));
            assertTrue(status.contains(busy ? "Incomplete, storage busy" : "Finished with failures"));
            assertTrue(status.contains("failures 1"));
            assertFalse(status.contains("verified repairs"));
        }
        assertTrue(pass.interrupted(0L).getFirst().contains("install preview | Interrupted"));
    }
}
