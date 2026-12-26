package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BlockIdentityStore.Change;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockIdStorageMaintenance.RewriteRequest;
import io.github.thebusybiscuit.slimefun4.core.services.stability.PersistedBlockIdMigrationPlan;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.stubbing.Answer;

class BlockIdStorageMaintenanceTest {
    private static final String OWNER = "0000000a-0001-0001-0001-000000000001";
    private static final String OTHER = "0000000b-0001-0001-0001-000000000001";
    private static final String LOCATION = "world%_1;-17:64:15";
    private static final String CHUNK = "world%_1;-2:0";
    private final BlockDataController controller = mock(BlockDataController.class);
    private final BlockIdStorageMaintenance maintenance = new BlockIdStorageMaintenance(controller);
    private final List<RecordSet> blocks = new ArrayList<>();
    private final List<RecordSet> records = new ArrayList<>();

    @BeforeEach
    void openGates() {
        Answer<Boolean> run = invocation -> {
            invocation.getArgument(0, Runnable.class).run();
            return true;
        };
        when(controller.runIfAllWriteWorkIdle(any())).thenAnswer(run);
        when(controller.runIfReadExecutorIdle(any())).thenAnswer(run);
        when(controller.getData(any(RecordKey.class)))
                .thenAnswer(invocation ->
                        invocation.getArgument(0, RecordKey.class).getScope() == DataScope.UNIVERSAL_RECORD
                                ? records
                                : blocks);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "0000000A-0001-0001-0001-000000000001",
                "a-1-1-1-1",
                "10000000a-001-0001-0001-000000000001",
                "+000000a-0001-0001-0001-000000000001"
            })
    void skipsNonCanonicalKeysEvenWhenJavaAcceptsThem(String alias) {
        records.add(row(alias));
        records.add(row(OTHER));
        assertEquals(List.of(OTHER), snapshotKeys());
        var result = maintenance.rewrite(List.of(request(alias), request(OTHER)));
        assertEquals(1, result.missing());
        assertEquals(1, result.rewritten());
        verify(controller).rewriteBlockIds(List.of(new Change(DataScope.UNIVERSAL_RECORD, OTHER, "OLD", "NEW")));
    }

    @Test
    void rechecksForAnAmbiguousOwnerBetweenScanAndRewrite() {
        records.add(row(OWNER));
        assertEquals(List.of(OWNER), snapshotKeys());
        records.add(row("a-1-1-1-1"));
        records.add(row("0000000A-0001-0001-0001-000000000001"));
        var result = maintenance.rewrite(List.of(request(OWNER)));
        assertEquals(1, result.missing());
        assertEquals(0, result.rewritten());
        verify(controller, never()).rewriteBlockIds(any());
        assertEquals(List.of(), snapshotKeys());
    }

    @Test
    void evenABlankIdOnAnEarlierAliasPreventsRewritingTheOwner() {
        var alias = row("a-1-1-1-1");
        alias.put(FieldKey.SLIMEFUN_ID, " ");
        records.add(alias);
        records.add(row(OWNER));
        assertEquals(List.of(), snapshotKeys());
        assertEquals(1, maintenance.rewrite(List.of(request(OWNER))).missing());
        verify(controller, never()).rewriteBlockIds(any());
    }

    @Test
    void keepsLoadedOwnersDeferred() {
        records.add(row(OWNER));
        when(controller.getUniversalDataFromCache(UUID.fromString(OWNER)))
                .thenReturn(mock(SlimefunUniversalData.class));
        assertEquals(1, maintenance.rewrite(List.of(request(OWNER))).loaded());
        verify(controller, never()).rewriteBlockIds(any());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "world%_1;-017:64:15",
                "world%_1;-16.5:64:15",
                "world%_1;-17:64:15:0",
                "world%_1;-17:64:15;extra",
                "world%_1;-17:6.4e1:15",
                "world%_1;-17:64:+15"
            })
    void skipsAlternateBlockKeys(String alias) {
        blocks.add(blockRow(alias, CHUNK));
        var result = maintenance.rewrite(List.of(new RewriteRequest(alias, "OLD", "NEW")));
        assertEquals(0, result.rewritten());
        assertEquals(1, result.missing());
        verify(controller, never()).rewriteBlockIds(any());
    }

    @Test
    void aliasAppearingAfterPreviewBlocksOnlyTheContestedLocation() {
        String other = "world%_1;-32:-5:0";
        blocks.add(blockRow(LOCATION, CHUNK));
        blocks.add(blockRow(other, CHUNK));
        assertEquals(List.of(LOCATION, other), snapshotKeys());
        var alias = blockRow("world%_1;-017:64:15", CHUNK);
        alias.put(FieldKey.SLIMEFUN_ID, " ");
        blocks.add(alias);
        assertEquals(List.of(other), snapshotKeys());
        var result = maintenance.rewrite(
                List.of(new RewriteRequest(LOCATION, "OLD", "NEW"), new RewriteRequest(other, "OLD", "NEW")));
        assertEquals(1, result.missing());
        assertEquals(1, result.rewritten());
        verify(controller).rewriteBlockIds(List.of(new Change(DataScope.BLOCK_RECORD, other, "OLD", "NEW")));
    }

    @Test
    void aConflictingFirstRowCannotBeReplacedByLaterOwnersOrHideAnotherWorld() {
        blocks.add(blockRow("WORLD%_1;-17:64:15", "WORLD%_1;-2:0"));
        blocks.add(blockRow(LOCATION, CHUNK));
        assertEquals(List.of(), snapshotKeys());
        blocks.add(blockRow(LOCATION, CHUNK));
        String other = "other;-17:64:15";
        blocks.add(blockRow(other, "other;-2:0"));
        assertEquals(List.of(other), snapshotKeys());
        assertEquals(
                1,
                maintenance
                        .rewrite(List.of(new RewriteRequest(LOCATION, "OLD", "NEW")))
                        .missing());
        verify(controller, never()).rewriteBlockIds(any());
    }

    @Test
    void changedChunkOrMalformedCoordinatesCannotAuthorizeAWrite() {
        blocks.add(blockRow(LOCATION, CHUNK));
        assertEquals(List.of(LOCATION), snapshotKeys());
        blocks.getFirst().put(FieldKey.CHUNK, "world%_1;-1:0");
        blocks.add(blockRow("world%_1;invalid:64:15", CHUNK));
        blocks.add(blockRow("world%_1;0:1", CHUNK));
        blocks.add(blockRow("world%_1", CHUNK));
        assertEquals(List.of(), snapshotKeys());
        assertEquals(
                1,
                maintenance
                        .rewrite(List.of(new RewriteRequest(LOCATION, "OLD", "NEW")))
                        .missing());
        verify(controller, never()).rewriteBlockIds(any());
    }

    @Test
    void replacingAReviewedWorldWithItsTrimmedSpellingCannotRedirectTheWrite() {
        blocks.add(blockRow(" " + LOCATION, " " + CHUNK));
        var row = maintenance.snapshot().identities().getFirst();
        var entry =
                new PersistedBlockIdMigrationPlan.Entry(row.storageScope(), row.recordKey(), row.slimefunId(), "NEW");
        blocks.clear();
        blocks.add(blockRow(LOCATION, CHUNK));

        var result = maintenance.rewrite(List.of(
                new RewriteRequest(entry.storageScope(), entry.recordKey(), entry.legacyId(), entry.canonicalId())));
        assertEquals(0, result.rewritten());
        assertEquals(1, result.missing());
        verify(controller, never()).rewriteBlockIds(any());
    }

    private static RecordSet blockRow(String location, String chunk) {
        var row = new RecordSet();
        row.put(FieldKey.LOCATION, location);
        row.put(FieldKey.CHUNK, chunk);
        row.put(FieldKey.SLIMEFUN_ID, "OLD");
        return row;
    }

    private List<String> snapshotKeys() {
        return maintenance.snapshot().identities().stream()
                .map(BlockIdStorageMaintenance.PersistedBlockIdentity::recordKey)
                .toList();
    }

    private static RecordSet row(String uuid) {
        var row = new RecordSet();
        row.put(FieldKey.UNIVERSAL_UUID, uuid);
        row.put(FieldKey.SLIMEFUN_ID, "OLD");
        return row;
    }

    private static RewriteRequest request(String uuid) {
        return new RewriteRequest(BlockIdStorageMaintenance.UNIVERSAL_SCOPE, uuid, "OLD", "NEW");
    }
}
