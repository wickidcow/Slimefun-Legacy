package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class PersistedItemFormatMigrationPlanTest {

    @Test
    void supersededAndInvalidatedScansCannotPublishOrClearAnotherPlan() {
        var plans = new MachineInventoryPlans<>(PersistedItemFormatMigrationPlan::getExpiresAtMillis);
        long first = plans.beginScan();
        var old = scan(row("world", "0"), System.currentTimeMillis());
        long next = plans.beginScan();
        assertFalse(plans.publish(first, old));
        var current = scan(row("world", "1"), System.currentTimeMillis());
        assertTrue(plans.publish(next, current));
        assertFalse(plans.consume(old));
        assertEquals(current, plans.active().orElseThrow());
        long pending = plans.beginScan();
        assertFalse(plans.consume(current));
        plans.invalidate();
        assertFalse(plans.publish(pending, old));
        assertTrue(plans.active().isEmpty());
    }

    @Test
    void onlyOneOperatorCanConsumeAnUnexpiredConfirmation() throws Exception {
        var plans = new MachineInventoryPlans<>(PersistedItemFormatMigrationPlan::getExpiresAtMillis);
        var expired = scan(row("world", "2"), 1);
        assertTrue(plans.publish(plans.beginScan(), expired));
        assertFalse(plans.consume(expired));
        var plan = scan(row("world", "2"), System.currentTimeMillis());
        assertTrue(plans.publish(plans.beginScan(), plan));
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> confirm = () -> {
                start.await();
                return plans.consume(plan);
            };
            var first = executor.submit(confirm);
            var second = executor.submit(confirm);
            start.countDown();
            assertNotEquals(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS));
        }
        assertTrue(plans.active().isEmpty());
    }

    @Test
    void preservesExactStorageKeysAndFramesImportedFields() {
        var entry = row(" world;1:2:3", " 4");
        assertEquals(" world;1:2:3", entry.ownerKey());
        assertEquals(" 4", entry.slotKey());
        assertNotEquals(
                scan(entry, 1).getFingerprint(),
                scan(row("world;1:2:3", "4"), 1).getFingerprint());
        assertNotEquals(
                scan(row("one\nslot=two", "three"), 1).getFingerprint(),
                scan(row("one", "two\nslot=three"), 1).getFingerprint());
    }

    @Test
    void anotherScanWindowCannotReuseTheSameConfirmation() {
        var entry = row("world;1:2:3", "4");
        assertFalse(scan(entry, 2).matchesFingerprint(scan(entry, 1).getShortFingerprint()));
    }

    private static PersistedItemFormatMigrationPlan.Entry row(String owner, String slot) {
        return new PersistedItemFormatMigrationPlan.Entry(DataScope.BLOCK_INVENTORY, owner, slot, "hash");
    }

    private static PersistedItemFormatMigrationPlan scan(PersistedItemFormatMigrationPlan.Entry entry, long created) {
        return new PersistedItemFormatMigrationPlan(1L, created, 60_000L, List.of(entry), 1L, 0L, 0L, List.of());
    }

    @Test
    void fingerprintBindsScopeOwnerSlotAndStoredValue() {
        long now = 1_000L;
        var originalEntry =
                new PersistedItemFormatMigrationPlan.Entry(DataScope.BLOCK_INVENTORY, "world;1;2;3", "4", "aabbcc");
        var original =
                new PersistedItemFormatMigrationPlan(1L, now, 10_000L, List.of(originalEntry), 5L, 4L, 0L, List.of());
        var changedValue = new PersistedItemFormatMigrationPlan(
                1L,
                now,
                10_000L,
                List.of(new PersistedItemFormatMigrationPlan.Entry(
                        DataScope.BLOCK_INVENTORY, "world;1;2;3", "4", "ddeeff")),
                5L,
                4L,
                0L,
                List.of());
        var changedSlot = new PersistedItemFormatMigrationPlan(
                1L,
                now,
                10_000L,
                List.of(new PersistedItemFormatMigrationPlan.Entry(
                        DataScope.BLOCK_INVENTORY, "world;1;2;3", "5", "aabbcc")),
                5L,
                4L,
                0L,
                List.of());

        assertNotEquals(original.getFingerprint(), changedValue.getFingerprint());
        assertNotEquals(original.getFingerprint(), changedSlot.getFingerprint());
        assertTrue(original.matchesFingerprint(original.getShortFingerprint()));
    }

    @Test
    void fingerprintIsOrderIndependentAndPlanExpires() {
        var first = new PersistedItemFormatMigrationPlan.Entry(DataScope.BLOCK_INVENTORY, "world;1;2;3", "4", "aaa");
        var second = new PersistedItemFormatMigrationPlan.Entry(
                DataScope.UNIVERSAL_INVENTORY, "123e4567-e89b-12d3-a456-426614174000", "9", "bbb");
        var left =
                new PersistedItemFormatMigrationPlan(2L, 5_000L, 500L, List.of(first, second), 8L, 6L, 0L, List.of());
        var right =
                new PersistedItemFormatMigrationPlan(2L, 5_000L, 500L, List.of(second, first), 8L, 6L, 0L, List.of());

        assertTrue(left.matchesFingerprint(right.getFingerprint()));
        assertFalse(left.isExpired(5_499L));
        assertTrue(left.isExpired(5_500L));
    }

    @Test
    void storedValueHashIncludesRepresentationType() {
        byte[] bytes = "legacy".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String text = "legacy";

        String binaryHash = PersistedItemFormatMigrationPlan.hashStoredValue(true, bytes, null);
        String textHash = PersistedItemFormatMigrationPlan.hashStoredValue(false, null, text);

        assertNotEquals(binaryHash, textHash);
    }
}
