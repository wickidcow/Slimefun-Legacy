package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockIdStorageMaintenance;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class PersistedBlockIdMigrationPlanTest {

    @Test
    void fingerprintBindsLocationOldAndNewIds() {
        long now = 1_000L;
        var original = new PersistedBlockIdMigrationPlan(
                1L,
                now,
                10_000L,
                List.of(new PersistedBlockIdMigrationPlan.Entry("world;1;2;3", "OLD_ID", "CURRENT_ID")),
                1L,
                0L,
                0L,
                0L);
        var changedOld = new PersistedBlockIdMigrationPlan(
                1L,
                now,
                10_000L,
                List.of(new PersistedBlockIdMigrationPlan.Entry("world;1;2;3", "OTHER_OLD", "CURRENT_ID")),
                1L,
                0L,
                0L,
                0L);
        var changedLocation = new PersistedBlockIdMigrationPlan(
                1L,
                now,
                10_000L,
                List.of(new PersistedBlockIdMigrationPlan.Entry("world;9;9;9", "OLD_ID", "CURRENT_ID")),
                1L,
                0L,
                0L,
                0L);

        assertNotEquals(original.getFingerprint(), changedOld.getFingerprint());
        assertNotEquals(original.getFingerprint(), changedLocation.getFingerprint());
        assertTrue(original.matchesFingerprint(original.getShortFingerprint()));
    }

    @Test
    void fingerprintIsOrderIndependentAndPlanExpires() {
        var first = new PersistedBlockIdMigrationPlan.Entry("world;1;2;3", "OLD_A", "NEW_A");
        var second = new PersistedBlockIdMigrationPlan.Entry("world;4;5;6", "OLD_B", "NEW_B");
        var left = new PersistedBlockIdMigrationPlan(2L, 5_000L, 500L, List.of(first, second), 2L, 0L, 0L, 0L);
        var right = new PersistedBlockIdMigrationPlan(2L, 5_000L, 500L, List.of(second, first), 2L, 0L, 0L, 0L);

        assertTrue(left.matchesFingerprint(right.getFingerprint()));
        assertFalse(left.isExpired(5_499L));
        assertTrue(left.isExpired(5_500L));
    }

    @Test
    void fingerprintSeparatesNormalAndUniversalStorageScopes() {
        var normal = new PersistedBlockIdMigrationPlan(
                3L,
                9_000L,
                1_000L,
                List.of(new PersistedBlockIdMigrationPlan.Entry(
                        BlockIdStorageMaintenance.BLOCK_SCOPE, "same-key", "OLD_ID", "NEW_ID")),
                1L,
                0L,
                0L,
                0L);
        var universal = new PersistedBlockIdMigrationPlan(
                3L,
                9_000L,
                1_000L,
                List.of(new PersistedBlockIdMigrationPlan.Entry(
                        BlockIdStorageMaintenance.UNIVERSAL_SCOPE, "same-key", "OLD_ID", "NEW_ID")),
                1L,
                0L,
                0L,
                0L);

        assertNotEquals(normal.getFingerprint(), universal.getFingerprint());
    }

    @Test
    void confirmationKeepsTheExactStoredKeyAndBothIds() {
        var reviewed = new PersistedBlockIdMigrationPlan.Entry(" world;1:2:3", " OLD", "NEW ");
        assertEquals(" world;1:2:3", reviewed.recordKey());
        assertEquals(" OLD", reviewed.legacyId());
        assertEquals("NEW ", reviewed.canonicalId());
    }

    @Test
    void confirmationCannotCrossWorldSpellings() {
        var original = new PersistedBlockIdMigrationPlan.Entry(" world;1:2:3", "OLD", "NEW");
        var other = new PersistedBlockIdMigrationPlan.Entry("world;1:2:3", "OLD", "NEW");
        var left = plan(1, 1000, original);
        var right = plan(1, 1000, other);
        assertFalse(right.matchesFingerprint(left.getShortFingerprint()));
        assertFalse(right.matchesFingerprint(left.getFingerprint()));
    }

    @Test
    void confirmationCannotCrossAServiceRestartWithTheSameGenerationAndRows() {
        var entry = new PersistedBlockIdMigrationPlan.Entry("world;1:2:3", "OLD", "NEW");
        var expired = plan(1, 1000, entry);
        var afterRestart = plan(1, 5000, entry);
        assertTrue(expired.isExpired(afterRestart.getCreatedAtMillis()));
        assertFalse(afterRestart.matchesFingerprint(expired.getFingerprint()));
        assertFalse(afterRestart.matchesFingerprint(expired.getShortFingerprint()));
    }

    @Test
    void fingerprintKeepsImportedFieldDelimitersInsideTheirOriginalField() {
        var first = new PersistedBlockIdMigrationPlan.Entry("world;1:2:3", "OLD\ncanonical=X", "NEW");
        var second = new PersistedBlockIdMigrationPlan.Entry("world;1:2:3", "OLD", "X\ncanonical=NEW");
        assertNotEquals(
                plan(1, 1000, first).getFingerprint(), plan(1, 1000, second).getFingerprint());
    }

    @Test
    void competingConfirmationsConsumeExactlyOnePlan() throws Exception {
        var plans = new PersistedBlockIdMigrationService.PreparedPlans();
        var entry = new PersistedBlockIdMigrationPlan.Entry("world;1:2:3", "OLD", "NEW");
        var pending = new PersistedBlockIdMigrationPlan(
                plans.beginScan(), System.currentTimeMillis(), 60_000L, List.of(entry), 1L, 0L, 0L, 0L);
        assertTrue(plans.publish(pending));
        var start = new CyclicBarrier(2);
        Callable<Boolean> confirm = () -> {
            var reviewed = plans.active().orElseThrow();
            start.await(5, TimeUnit.SECONDS);
            return plans.consume(reviewed);
        };
        try (var workers = Executors.newFixedThreadPool(2)) {
            var attempts = workers.invokeAll(List.of(confirm, confirm), 10, TimeUnit.SECONDS);
            assertNotEquals(attempts.getFirst().get(), attempts.getLast().get());
        }
        assertTrue(plans.active().isEmpty());
        assertFalse(plans.consume(pending));
        assertFalse(plans.publish(pending));
    }

    @Test
    void supersededScanAndStaleConfirmationLeaveTheNewPlanAlone() {
        var plans = new PersistedBlockIdMigrationService.PreparedPlans();
        var entry = new PersistedBlockIdMigrationPlan.Entry("world;1:2:3", "OLD", "NEW");
        var old = plan(plans.beginScan(), 1000L, entry);
        var expired = plan(plans.beginScan(), 2000L, entry);
        assertTrue(plans.publish(expired));
        assertFalse(plans.consume(expired));
        var next = new PersistedBlockIdMigrationPlan(
                plans.beginScan(), System.currentTimeMillis(), 60_000L, List.of(entry), 1L, 0L, 0L, 0L);
        assertTrue(plans.publish(next));
        assertFalse(plans.publish(old));
        assertFalse(plans.consume(old));
        assertEquals(next, plans.active().orElseThrow());
        assertTrue(plans.consume(next));
    }

    private static PersistedBlockIdMigrationPlan plan(
            long generation, long now, PersistedBlockIdMigrationPlan.Entry entry) {
        return new PersistedBlockIdMigrationPlan(generation, now, 1000L, List.of(entry), 1L, 0L, 0L, 0L);
    }
}
