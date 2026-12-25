package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PersistedItemStorageMaintenanceTest {
    private static final String OWNER = "0000000a-2222-3333-4444-555555555555";

    @Test
    void plainRewriteVerifiesBothScopesAndRestoresOnlyThePublishedSlot() {
        var fixture = new Fixture();
        byte[] original = {0, -1, 42};
        fixture.blockValues.put("0", original);
        fixture.values.put("0", "legacy text");
        fixture.ignoredWrites = Set.of(2);

        var result = fixture.maintenance.rewrite(fixture.requests());

        assertEquals(1, result.failures());
        assertEquals(0, result.rewritten());
        assertTrue(result.rollbackComplete());
        assertArrayEquals(original, (byte[]) fixture.blockValues.get("0"));
        assertEquals("legacy text", fixture.values.get("0"));
        assertEquals(3, fixture.writes);
    }

    @Test
    void plainRewritePreservesAnIndependentValueDespiteSuccessfulAcknowledgement() {
        var fixture = new Fixture();
        fixture.values.put("0", "original");
        fixture.foreignWrite = 1;

        var result = fixture.maintenance.rewrite(fixture.requests());

        assertEquals(1, result.failures());
        assertEquals(0, result.rewritten());
        assertFalse(result.rollbackComplete());
        assertEquals("independent value", fixture.values.get("0"));
        assertEquals(1, fixture.writes);
    }

    @Test
    void plainRewriteCannotVerifyOrRestoreAfterCacheTakesOwnership() {
        var fixture = new Fixture();
        fixture.values.put("0", "original");
        fixture.cacheAfterWrite = 1;

        var result = fixture.maintenance.rewrite(fixture.requests());

        assertEquals(1, result.failures());
        assertEquals(0, result.rewritten());
        assertFalse(result.rollbackComplete());
        assertArrayEquals(new byte[] {9, 8, 7}, (byte[]) fixture.values.get("0"));
        assertEquals(1, fixture.writes);
    }

    @Test
    void plainRewriteReadsOnlyTheAffectedScopeOncePerPassRegardlessOfSlotCount() {
        var fixture = new Fixture();
        for (int i = 0; i < 256; i++) fixture.values.put(Integer.toString(i), "old");
        var requests = fixture.requests();
        int reads = fixture.reads;

        var result = fixture.maintenance.rewrite(requests);

        assertEquals(256, result.rewritten());
        assertEquals(0, result.failures());
        assertEquals(2, fixture.reads - reads);
        assertEquals(256, fixture.writes);
        reads = fixture.reads;
        assertEquals(256, fixture.maintenance.rewrite(requests).stale());
        assertEquals(1, fixture.reads - reads);
        assertEquals(256, fixture.writes);
    }

    @Test
    void plainRollbackPreservesIndependentChangeAfterLostAcknowledgement() {
        var fixture = new Fixture();
        fixture.values.put("0", "first");
        fixture.values.put("1", "second");
        fixture.foreignWrite = fixture.failAfterWrite = 2;

        var result = fixture.maintenance.rewrite(fixture.requests());

        assertEquals(1, result.failures());
        assertEquals("first", fixture.values.get("0"));
        assertEquals("independent value", fixture.values.get("1"));
        assertFalse(result.rollbackComplete());
        assertEquals(3, fixture.writes);
    }

    @Test
    void plainRollbackDefersAnOwnerThatBecameCachedDuringFailure() {
        var fixture = new Fixture();
        fixture.values.put("1", "original");
        fixture.cacheAfterWrite = fixture.failAfterWrite = 1;
        var result = fixture.maintenance.rewrite(fixture.requests());
        assertEquals(1, result.failures());
        assertFalse(result.rollbackComplete());
        assertEquals(1, fixture.writes);
        assertArrayEquals(new byte[] {9, 8, 7}, (byte[]) fixture.values.get("1"));
    }

    @Test
    void plainRollbackDoesNotClaimAnIgnoredRestoration() {
        var fixture = new Fixture();
        fixture.values.put("0", "original");
        fixture.failAfterWrite = 1;
        fixture.ignoredWrites = Set.of(2);

        var result = fixture.maintenance.rewrite(fixture.requests());

        assertEquals(1, result.failures());
        assertFalse(result.rollbackComplete());
        assertArrayEquals(new byte[] {9, 8, 7}, (byte[]) fixture.values.get("0"));
    }

    @Test
    void collidingDisplayIdentityCannotRedirectEitherRewrite() {
        var fixture = new Fixture();
        fixture.blockParents = List.of("MACHINE");
        fixture.blockValues.put("other:0", "same");
        var actual = fixture.requests().getFirst();
        var alias = new PersistedItemStorageMaintenance.PersistedItemRecord(
                DataScope.BLOCK_INVENTORY,
                OWNER + ":other",
                "0",
                actual.expected().storedValue());
        assertEquals(actual.expected().identity(), alias.identity());
        var plain = new PersistedItemStorageMaintenance.RewriteRequest(alias, actual.replacement());
        var owned = new PersistedItemStorageMaintenance.OwnedRewriteRequest(
                new PersistedItemStorageMaintenance.OwnedItemRecord(alias, "MACHINE"), actual.replacement());

        assertEquals(1, fixture.maintenance.rewrite(List.of(plain)).stale());
        assertEquals(1, fixture.maintenance.rewriteOwned(List.of(owned)).stale());
        assertEquals(0, fixture.writes);
        assertEquals("same", fixture.blockValues.get("other:0"));
    }

    @Test
    void plainRewriteRejectsDuplicateStoredRowsAndDuplicateRequests() {
        var fixture = new Fixture();
        fixture.values.put("0", "original");
        var request = fixture.requests().getFirst();
        fixture.duplicate = true;
        assertEquals(1, fixture.maintenance.rewrite(List.of(request)).missing());
        fixture.duplicate = false;
        assertThrows(IllegalArgumentException.class, () -> fixture.maintenance.rewrite(List.of(request, request)));
        assertEquals(0, fixture.writes);
    }

    @Test
    void updatesExistingRowsRatherThanIssuingAnInsertOnlyWrite() {
        var fixture = new Fixture();
        fixture.values.put("0", "original");
        var result = fixture.maintenance.rewrite(fixture.requests());
        assertEquals(1, result.rewritten());
        assertEquals(0, result.failures());
        assertArrayEquals(new byte[] {9, 8, 7}, (byte[]) fixture.values.get("0"));
    }

    @Test
    void restoresTheAttemptedRowWhenAnAdapterCommitsThenThrows() {
        var fixture = new Fixture();
        byte[] originalBinary = {0, -1, 42};
        fixture.values.put("0", originalBinary);
        fixture.values.put("1", "exact legacy text envelope");
        fixture.failAfterWrite = 2;
        var result = fixture.maintenance.rewrite(fixture.requests());
        assertEquals(1, result.failures());
        assertEquals(0, result.rewritten());
        assertTrue(result.rollbackComplete());
        assertArrayEquals(originalBinary, (byte[]) fixture.values.get("0"));
        assertEquals("exact legacy text envelope", fixture.values.get("1"));
        assertEquals(4, fixture.writes);
    }

    @Test
    void preservesRowsChangedOrPromotedToLoadedOwnershipAfterScanning() {
        var fixture = new Fixture();
        fixture.values.put("0", "scanned value");
        var requests = fixture.requests();
        fixture.values.put("0", "new gameplay value");
        var stale = fixture.maintenance.rewrite(requests);
        assertEquals(1, stale.stale());
        assertEquals("new gameplay value", fixture.values.get("0"));
        requests = fixture.requests();
        fixture.loaded = Set.of(new SlimefunUniversalData(UUID.fromString(OWNER), "fixture"));
        var owned = fixture.maintenance.rewrite(requests);
        assertEquals(1, owned.loaded());
        assertEquals(0, fixture.writes);
        assertEquals("new gameplay value", fixture.values.get("0"));
    }

    @Test
    void malformedSlotCannotSelectOtherRows() {
        var fixture = new Fixture();
        fixture.values.put("%", "invalid slot");
        fixture.values.put("2", "preserved");
        fixture.universalParents = List.of("MACHINE");
        var receipt = fixture.maintenance.rewriteOwnedWithReceipt(fixture.ownedRequests());
        assertEquals(1, receipt.summary().failures());
        assertTrue(receipt.verifiedIdentities().isEmpty());
        assertEquals(0, fixture.writes);
        assertEquals("preserved", fixture.values.get("2"));
    }

    @Test
    void refusesBusyStorageWithoutReadingOrWritingRows() {
        var fixture = new Fixture();
        fixture.values.put("0", "original");
        var requests = fixture.requests();
        fixture.idle = false;
        int reads = fixture.reads;
        assertFalse(fixture.maintenance.snapshot().available());
        assertTrue(fixture.maintenance.rewrite(requests).busy());
        assertEquals(reads, fixture.reads);
        assertEquals(0, fixture.writes);
        assertEquals("original", fixture.values.get("0"));
    }

    @Test
    void ownerBoundRewriteRejectsAnIdenticalRowWhoseMachineTypeChanged() {
        var fixture = new Fixture();
        fixture.values.put("0", "same inventory bytes");
        fixture.universalParents = List.of("IE_STORAGE_UNIT_1");
        var requests = fixture.ownedRequests();

        fixture.universalParents = List.of("OTHER_MACHINE");
        var result = fixture.maintenance.rewriteOwned(requests);
        assertEquals(1, result.stale());
        assertEquals(0, result.rewritten());
        assertEquals(0, fixture.writes);
        assertEquals("same inventory bytes", fixture.values.get("0"));

        fixture.universalParents = List.of("IE_STORAGE_UNIT_1");
        result = fixture.maintenance.rewriteOwned(requests);
        assertEquals(1, result.rewritten());
        assertArrayEquals(new byte[] {9, 8, 7}, (byte[]) fixture.values.get("0"));
    }

    @Test
    void ownerBoundSnapshotDefersMissingBlankOrDuplicateParents() {
        var fixture = new Fixture();
        fixture.values.put("0", "unchanged");
        for (List<String> parents :
                List.of(List.<String>of(), List.of(" "), List.of("FIRST", "SECOND"), List.of("SAME", "SAME"))) {
            fixture.universalParents = parents;
            var snapshot = fixture.maintenance.snapshotOwned();
            assertTrue(snapshot.available());
            assertEquals(1, snapshot.records().size());
            assertNull(snapshot.records().getFirst().ownerSlimefunId());
            assertThrows(IllegalArgumentException.class, fixture::ownedRequests);
        }
        assertEquals(0, fixture.writes);
        assertEquals("unchanged", fixture.values.get("0"));
    }

    @Test
    void ownerBoundRewritePreservesMissingParentsLoadedOwnersAndChangedBytes() {
        var fixture = new Fixture();
        fixture.values.put("0", "original");
        fixture.universalParents = List.of("NETWORK_STORAGE");
        var requests = fixture.ownedRequests();

        fixture.universalParents = List.of();
        assertEquals(1, fixture.maintenance.rewriteOwned(requests).stale());
        fixture.universalParents = List.of("NETWORK_STORAGE", "NETWORK_STORAGE");
        assertEquals(1, fixture.maintenance.rewriteOwned(requests).stale());
        fixture.universalParents = List.of("NETWORK_STORAGE");
        fixture.loaded = Set.of(new SlimefunUniversalData(UUID.fromString(OWNER), "NETWORK_STORAGE"));
        assertEquals(1, fixture.maintenance.rewriteOwned(requests).loaded());
        fixture.loaded = Set.of();
        fixture.values.put("0", "new gameplay value");
        assertEquals(1, fixture.maintenance.rewriteOwned(requests).stale());
        assertEquals("new gameplay value", fixture.values.get("0"));
        assertEquals(0, fixture.writes);
    }

    @Test
    void ownerBoundRowsDistinguishBlockAndUniversalParentNamespaces() {
        var fixture = new Fixture();
        // Deliberately use the same synthetic key in both namespaces. The
        // storage view must resolve scope as well as the owner key.
        fixture.blockValues.put("0", "block row");
        fixture.values.put("0", "universal row");
        fixture.blockParents = List.of("FLUFFY_BARREL");
        fixture.universalParents = List.of("NETWORK_STORAGE");

        var records = fixture.maintenance.snapshotOwned().records();
        assertEquals(2, records.size());
        var requests = fixture.ownedRequests();
        assertEquals("FLUFFY_BARREL", records.get(0).ownerSlimefunId());
        assertEquals("NETWORK_STORAGE", records.get(1).ownerSlimefunId());
        fixture.blockParents = List.of("REPLACED_BLOCK");
        var result = fixture.maintenance.rewriteOwned(requests);
        assertEquals(1, result.stale());
        assertEquals(1, result.rewritten());
        assertEquals("block row", fixture.blockValues.get("0"));
        assertArrayEquals(new byte[] {9, 8, 7}, (byte[]) fixture.values.get("0"));
    }

    @Test
    void verifiedReceiptContainsOnlyTheExactOwnerBoundRowsActuallyWritten() {
        var fixture = new Fixture();
        fixture.universalParents = List.of("NETWORK_STORAGE");
        fixture.values.put("0", "original first");
        fixture.values.put("1", "original second");
        fixture.values.put("2", "original third");
        var requests = fixture.ownedRequests();
        fixture.values.put("1", "new gameplay value");
        fixture.values.remove("2");
        var receipt = fixture.maintenance.rewriteOwnedWithReceipt(requests);

        assertEquals(1, receipt.summary().rewritten());
        assertEquals(1, receipt.summary().stale());
        assertEquals(1, receipt.summary().missing());
        assertEquals(Set.of(requests.getFirst().expected().record().identity()), receipt.verifiedIdentities());
        assertThrows(
                UnsupportedOperationException.class,
                () -> receipt.verifiedIdentities().clear());
        assertEquals("new gameplay value", fixture.values.get("1"));
    }

    @Test
    void failedAndBusyOwnerBoundBatchesNeverReturnVerifiedRows() {
        var fixture = new Fixture();
        fixture.universalParents = List.of("NETWORK_STORAGE");
        fixture.values.put("0", "original first");
        fixture.values.put("1", "original second");
        var requests = fixture.ownedRequests();

        fixture.idle = false;
        var busy = fixture.maintenance.rewriteOwnedWithReceipt(requests);
        assertTrue(busy.summary().busy());
        assertTrue(busy.verifiedIdentities().isEmpty());
        fixture.idle = true;

        fixture.ignoredWrites = Set.of(2, 3);
        var failed = fixture.maintenance.rewriteOwnedWithReceipt(requests);
        assertEquals(0, failed.summary().rewritten());
        assertFalse(failed.summary().rollbackComplete());
        assertTrue(failed.verifiedIdentities().isEmpty());
    }

    @Test
    void ownerBoundRewriteRetainsRollbackAndBusyGatesAndRejectsDuplicateRequests() {
        var fixture = new Fixture();
        fixture.universalParents = List.of("NETWORK_STORAGE");
        fixture.values.put("0", new byte[] {0, -1, 42});
        fixture.values.put("1", "legacy text envelope");
        var requests = fixture.ownedRequests();

        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.maintenance.rewriteOwned(List.of(requests.getFirst(), requests.getFirst())));
        fixture.idle = false;
        int reads = fixture.reads;
        assertFalse(fixture.maintenance.snapshotOwned().available());
        assertTrue(fixture.maintenance.rewriteOwned(requests).busy());
        assertEquals(reads, fixture.reads);
        assertEquals(0, fixture.writes);
        fixture.idle = true;

        fixture.failAfterWrite = 2;
        var result = fixture.maintenance.rewriteOwned(requests);
        assertEquals(1, result.failures());
        assertEquals(0, result.rewritten());
        assertTrue(result.rollbackComplete());
        assertArrayEquals(new byte[] {0, -1, 42}, (byte[]) fixture.values.get("0"));
        assertEquals("legacy text envelope", fixture.values.get("1"));
        assertEquals(4, fixture.writes);
    }

    @Test
    void ownerBoundRewriteDoesNotCountAnUnacknowledgedPersistedValue() {
        var fixture = new Fixture();
        fixture.universalParents = List.of("NETWORK_STORAGE");
        fixture.values.put("0", new byte[] {0, -1, 42});
        fixture.values.put("1", "legacy text envelope");
        var requests = fixture.ownedRequests();
        fixture.ignoredWrites = Set.of(2);

        var result = fixture.maintenance.rewriteOwned(requests);

        assertEquals(0, result.rewritten());
        assertEquals(1, result.failures());
        assertTrue(result.rollbackComplete());
        assertArrayEquals(new byte[] {0, -1, 42}, (byte[]) fixture.values.get("0"));
        assertEquals("legacy text envelope", fixture.values.get("1"));
        assertEquals(3, fixture.writes);
    }

    @Test
    void ownerBoundRollbackMustBeVerifiedIndependently() {
        var fixture = new Fixture();
        fixture.universalParents = List.of("NETWORK_STORAGE");
        fixture.values.put("0", "original first");
        fixture.values.put("1", "original second");
        var requests = fixture.ownedRequests();
        fixture.ignoredWrites = Set.of(2, 3);

        var result = fixture.maintenance.rewriteOwned(requests);

        assertEquals(0, result.rewritten());
        assertEquals(1, result.failures());
        assertFalse(result.rollbackComplete());
        assertArrayEquals(new byte[] {9, 8, 7}, (byte[]) fixture.values.get("0"));
        assertEquals("original second", fixture.values.get("1"));
        assertEquals(3, fixture.writes);
    }

    @Test
    void ownerBoundRollbackPreservesAnUnrelatedObservedValue() {
        var fixture = new Fixture();
        fixture.universalParents = List.of("NETWORK_STORAGE");
        fixture.values.put("0", "original first");
        fixture.values.put("1", "original second");
        var requests = fixture.ownedRequests();
        fixture.foreignWrite = 2;

        var result = fixture.maintenance.rewriteOwned(requests);

        assertEquals(0, result.rewritten());
        assertEquals(1, result.failures());
        assertFalse(result.rollbackComplete());
        assertEquals("original first", fixture.values.get("0"));
        assertEquals("independent value", fixture.values.get("1"));
        assertEquals(3, fixture.writes);
    }

    @Test
    void ownerBoundReadbackDoesNotRestoreIntoAReplacedOwner() {
        var fixture = new Fixture();
        fixture.universalParents = List.of("NETWORK_STORAGE");
        fixture.values.put("0", "original first");
        var requests = fixture.ownedRequests();
        fixture.replaceOwnerAfterWrite = 1;

        var result = fixture.maintenance.rewriteOwned(requests);

        assertEquals(0, result.rewritten());
        assertEquals(1, result.failures());
        assertFalse(result.rollbackComplete());
        assertArrayEquals(new byte[] {9, 8, 7}, (byte[]) fixture.values.get("0"));
        assertEquals(List.of("REPLACED"), fixture.universalParents);
        assertEquals(1, fixture.writes);
    }

    @Test
    void ownerBoundRollbackAcceptsRestorationEvenIfAcknowledgementThrows() {
        var fixture = new Fixture();
        fixture.universalParents = List.of("NETWORK_STORAGE");
        fixture.values.put("0", "original first");
        fixture.values.put("1", "original second");
        var requests = fixture.ownedRequests();
        fixture.ignoredWrites = Set.of(2);
        fixture.failAfterWrite = 3;

        var result = fixture.maintenance.rewriteOwned(requests);

        assertEquals(0, result.rewritten());
        assertEquals(1, result.failures());
        assertTrue(result.rollbackComplete());
        assertEquals("original first", fixture.values.get("0"));
        assertEquals("original second", fixture.values.get("1"));
        assertEquals(3, fixture.writes);
    }

    @Test
    void coldCachedRowsAreCountedWithoutBecomingRewriteCandidates() {
        var fixture = new Fixture();
        fixture.universalParents = List.of("NETWORK_STORAGE");
        fixture.values.put("0", "persisted first row");
        fixture.values.put("1", new byte[] {1, 2, 3});
        fixture.values.put("2", new byte[0]); // Counts are rows, not occupied slots.
        var cold = new SlimefunUniversalData(UUID.fromString(OWNER), "NETWORK_STORAGE");
        fixture.loaded = Set.of(cold);

        var snapshot = fixture.maintenance.snapshotOwned();
        assertTrue(snapshot.available());
        assertTrue(snapshot.records().isEmpty());
        assertEquals(3L, snapshot.coldCachedRows());
        assertEquals(1L, snapshot.coldCachedOwners());
        assertTrue(fixture.maintenance.snapshot().records().isEmpty());
        assertEquals(0, fixture.writes);

        cold.setIsDataLoaded(true);
        snapshot = fixture.maintenance.snapshotOwned();
        assertEquals(0L, snapshot.coldCachedRows());
        assertEquals(0L, snapshot.coldCachedOwners());
        assertTrue(snapshot.records().isEmpty());

        // Only a genuinely uncached owner enters the persisted rewrite lane.
        fixture.loaded = Set.of();
        var requests = fixture.ownedRequests();
        assertEquals(3, requests.size());
        cold.setIsDataLoaded(false);
        fixture.loaded = Set.of(cold);
        assertEquals(3, fixture.maintenance.rewriteOwned(requests).loaded());
        assertEquals(0, fixture.writes);
        assertEquals("persisted first row", fixture.values.get("0"));
        assertArrayEquals(new byte[] {1, 2, 3}, (byte[]) fixture.values.get("1"));
    }

    @Test
    void aliasAppearingAfterScanCannotAuthorizeEitherInventoryRewrite() {
        for (String alias : List.of("a-2222-3333-4444-555555555555", OWNER.toUpperCase(java.util.Locale.ROOT))) {
            assertEquals(UUID.fromString(OWNER), UUID.fromString(alias));
            var fixture = new Fixture();
            fixture.values.put("0", "legacy");
            fixture.universalParents = List.of("NETWORK_STORAGE");
            var plain = fixture.requests();
            var owned = fixture.ownedRequests();
            fixture.inventoryAlias = alias;
            assertEquals(0, fixture.maintenance.rewrite(plain).rewritten());
            assertTrue(fixture.maintenance
                    .rewriteOwnedWithReceipt(owned)
                    .verifiedIdentities()
                    .isEmpty());
            assertEquals(0, fixture.writes);
            assertEquals("legacy", fixture.values.get("0"));
        }
    }

    @Test
    void newAliasDuringWriteWithholdsReceiptAndPreventsBlindRollback() {
        var fixture = new Fixture();
        fixture.universalParents = List.of("NETWORK_STORAGE");
        fixture.values.put("0", "legacy");
        var requests = fixture.ownedRequests();
        fixture.aliasAfterWrite = true;
        var receipt = fixture.maintenance.rewriteOwnedWithReceipt(requests);
        assertEquals(1, receipt.summary().failures());
        assertFalse(receipt.summary().rollbackComplete());
        assertTrue(receipt.verifiedIdentities().isEmpty());
        assertEquals(1, fixture.writes);
        assertArrayEquals(new byte[] {9, 8, 7}, (byte[]) fixture.values.get("0"));
    }

    @Test
    void ambiguousUniversalParentInvalidatesTheOwnerBoundReceipt() {
        var fixture = new Fixture();
        fixture.values.put("0", "legacy");
        fixture.universalParents = List.of("NETWORK_STORAGE");
        var requests = fixture.ownedRequests();
        fixture.parentAlias = "a-2222-3333-4444-555555555555";
        assertTrue(fixture.maintenance
                .rewriteOwnedWithReceipt(requests)
                .verifiedIdentities()
                .isEmpty());
        assertEquals(0, fixture.writes);
        assertEquals("legacy", fixture.values.get("0"));
    }

    @Test
    void ownerBoundMaintenanceSkipsUnrelatedTablesAndCachesEvenForManySlots() {
        var fixture = new Fixture();
        fixture.universalParents = List.of("NETWORK_STORAGE");
        for (int i = 0; i < 54; i++) fixture.values.put(String.valueOf(i), "legacy");
        var requests = fixture.ownedRequests();
        int reads = fixture.reads;
        int blockCacheReads = fixture.blockCacheReads;
        assertEquals(54, fixture.maintenance.rewriteOwned(requests).rewritten());
        assertEquals(4, fixture.reads - reads);
        assertEquals(blockCacheReads, fixture.blockCacheReads);
    }

    @Test
    void alternateUuidSpellingDoesNotBypassColdOrLoadedUniversalOwnership() {
        var fixture = new Fixture();
        var cached = new SlimefunUniversalData(UUID.fromString(OWNER), "NETWORK_STORAGE");
        fixture.loaded = Set.of(cached);
        fixture.values.put("0", "legacy");
        fixture.inventoryAlias = "a-2222-3333-4444-555555555555";
        var cold = fixture.maintenance.snapshotOwned();
        assertTrue(cold.records().isEmpty());
        assertEquals(2L, cold.coldCachedRows());
        assertEquals(1L, cold.coldCachedOwners());
        cached.setIsDataLoaded(true);
        assertTrue(fixture.maintenance.snapshot().records().isEmpty());
        var loaded = fixture.maintenance.snapshotOwned();
        assertTrue(loaded.records().isEmpty());
        assertEquals(0L, loaded.coldCachedRows());
        assertEquals(0, fixture.writes);
    }

    /** Records the existing adapter contract: update fields/conditions select UPDATE; otherwise INSERT only. */
    private static final class Fixture extends BlockDataController {
        String inventoryAlias, parentAlias;
        boolean aliasAfterWrite;
        int blockCacheReads;
        final PersistedItemStorageMaintenance maintenance = new PersistedItemStorageMaintenance(this);
        final Map<String, Object> values = new LinkedHashMap<>();
        final Map<String, Object> blockValues = new LinkedHashMap<>();
        List<String> universalParents = List.of();
        List<String> blockParents = List.of();
        Set<SlimefunUniversalData> loaded = Set.of();
        int cacheAfterWrite, writes, reads, failAfterWrite, foreignWrite, replaceOwnerAfterWrite;
        Set<Integer> ignoredWrites = Set.of();
        boolean idle = true;
        boolean duplicate;

        @Override
        protected boolean runIfAllWriteWorkIdle(Runnable action) {
            if (!idle) return false;
            action.run();
            return true;
        }

        @Override
        protected boolean runIfReadExecutorIdle(Runnable action) {
            if (!idle) return false;
            action.run();
            return true;
        }

        @Override
        public Set<SlimefunChunkData> getAllLoadedChunkData() {
            blockCacheReads++;
            return Set.of();
        }

        @Override
        public Set<SlimefunUniversalData> getAllLoadedUniversalData() {
            return loaded;
        }

        @Override
        protected List<RecordSet> getData(RecordKey key) {
            reads++;
            List<RecordSet> rows = new ArrayList<>();
            if (key.getScope() == DataScope.BLOCK_RECORD || key.getScope() == DataScope.UNIVERSAL_RECORD) {
                boolean block = key.getScope() == DataScope.BLOCK_RECORD;
                if (!block && parentAlias != null) {
                    RecordSet alias = new RecordSet();
                    alias.put(FieldKey.UNIVERSAL_UUID, parentAlias);
                    alias.put(FieldKey.SLIMEFUN_ID, "NETWORK_STORAGE");
                    rows.add(alias);
                }
                for (String id : block ? blockParents : universalParents) {
                    RecordSet row = new RecordSet();
                    row.put(block ? FieldKey.LOCATION : FieldKey.UNIVERSAL_UUID, OWNER);
                    row.put(FieldKey.SLIMEFUN_ID, id);
                    rows.add(row);
                }
                return rows;
            }
            if (key.getScope() != DataScope.UNIVERSAL_INVENTORY && key.getScope() != DataScope.BLOCK_INVENTORY) {
                return List.of();
            }
            boolean block = key.getScope() == DataScope.BLOCK_INVENTORY;
            (block ? blockValues : values).forEach((slot, value) -> {
                RecordSet row = new RecordSet();
                row.put(block ? FieldKey.LOCATION : FieldKey.UNIVERSAL_UUID, OWNER);
                row.put(FieldKey.INVENTORY_SLOT, slot);
                if (value instanceof byte[] bytes) row.put(FieldKey.INVENTORY_ITEM, bytes.clone());
                else row.put(FieldKey.INVENTORY_ITEM, (String) value);
                rows.add(row);
                if (duplicate) rows.add(row);
                if (!block && inventoryAlias != null) {
                    RecordSet alias = new RecordSet();
                    alias.put(FieldKey.UNIVERSAL_UUID, inventoryAlias);
                    alias.put(FieldKey.INVENTORY_SLOT, slot);
                    alias.put(FieldKey.INVENTORY_ITEM, "other");
                    rows.add(alias);
                }
            });
            return rows;
        }

        @Override
        protected void setData(RecordKey key, RecordSet row) {
            String slot = row.getString(FieldKey.INVENTORY_SLOT);
            Object value = row.getValue(FieldKey.INVENTORY_ITEM);
            Object copy = value instanceof byte[] bytes ? bytes.clone() : value;
            boolean block = key.getScope() == DataScope.BLOCK_INVENTORY;
            FieldKey ownerField = block ? FieldKey.LOCATION : FieldKey.UNIVERSAL_UUID;
            Map<String, Object> target = block ? blockValues : values;
            int attempt = ++writes;
            if (key.getFields().contains(FieldKey.INVENTORY_ITEM)) {
                assertEquals(2, key.getConditions().size());
                assertTrue(key.getConditions().stream()
                        .anyMatch(condition ->
                                condition.getFirstValue() == ownerField && OWNER.equals(condition.getSecondValue())));
                assertTrue(key.getConditions().stream()
                        .anyMatch(condition -> condition.getFirstValue() == FieldKey.INVENTORY_SLOT
                                && slot.equals(condition.getSecondValue())));
                if (!ignoredWrites.contains(attempt)) target.put(slot, copy);
            } else {
                if (!ignoredWrites.contains(attempt)) target.putIfAbsent(slot, copy);
            }
            if (attempt == foreignWrite) target.put(slot, "independent value");
            if (attempt == replaceOwnerAfterWrite) {
                if (block) blockParents = List.of("REPLACED");
                else universalParents = List.of("REPLACED");
            }
            if (aliasAfterWrite) inventoryAlias = "a-2222-3333-4444-555555555555";
            if (attempt == cacheAfterWrite)
                loaded = Set.of(new SlimefunUniversalData(UUID.fromString(OWNER), "fixture"));
            if (attempt == failAfterWrite) throw new IllegalStateException("Write committed, acknowledgement failed");
        }

        List<PersistedItemStorageMaintenance.OwnedRewriteRequest> ownedRequests() {
            return maintenance.snapshotOwned().records().stream()
                    .map(record -> new PersistedItemStorageMaintenance.OwnedRewriteRequest(
                            record, PersistedItemStorageMaintenance.StoredItemValue.copyOf(new byte[] {9, 8, 7})))
                    .toList();
        }

        List<PersistedItemStorageMaintenance.RewriteRequest> requests() {
            return maintenance.snapshot().records().stream()
                    .map(record -> new PersistedItemStorageMaintenance.RewriteRequest(
                            record, PersistedItemStorageMaintenance.StoredItemValue.copyOf(new byte[] {9, 8, 7})))
                    .toList();
        }
    }
}
