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
    private final BlockDataController controller = mock(BlockDataController.class);
    private final BlockIdStorageMaintenance maintenance = new BlockIdStorageMaintenance(controller);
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
                                : List.of());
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
