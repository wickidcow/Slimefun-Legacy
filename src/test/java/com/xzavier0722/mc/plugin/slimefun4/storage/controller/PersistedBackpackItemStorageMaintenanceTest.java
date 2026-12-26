package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BackpackRepairStore.Owner;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.PersistedBackpackItemStorageMaintenance.RewriteRequest;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.PersistedItemStorageMaintenance.StoredItemValue;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;

class PersistedBackpackItemStorageMaintenanceTest {
    private static final String BAG = UUID.randomUUID().toString();
    private static final Owner OWNER = new Owner(UUID.randomUUID().toString(), 3, 9);
    private final ProfileDataController controller = mock(ProfileDataController.class);
    private final PersistedBackpackItemStorageMaintenance maintenance =
            new PersistedBackpackItemStorageMaintenance(controller);
    private final BackpackCache cache = new BackpackCache();

    @BeforeEach
    void start() {
        Answer<Boolean> idle = invocation -> {
            invocation.getArgument(0, Runnable.class).run();
            return true;
        };
        when(controller.runIfAllWriteWorkIdle(any())).thenAnswer(idle);
        when(controller.runIfReadExecutorIdle(any())).thenAnswer(idle);
        when(controller.backpackOwners()).thenReturn(Map.of(BAG, OWNER));
        when(controller.getData(any(RecordKey.class)))
                .thenReturn(List.of(
                        row(BAG, "0"),
                        row(BAG, "9"),
                        row(BAG, "00"),
                        row(BAG, " 0"),
                        row(BAG + " ", "1"),
                        row("%", "0"),
                        row(UUID.randomUUID().toString(), "3")));
    }

    @AfterEach
    void stop() {
        cache.clean();
    }

    private static RecordSet row(String id, String slot) {
        var row = new RecordSet();
        row.put(FieldKey.BACKPACK_ID, id);
        row.put(FieldKey.INVENTORY_SLOT, slot);
        row.put(FieldKey.INVENTORY_ITEM, new byte[] {1});
        return row;
    }

    private RewriteRequest request() {
        var snapshot = maintenance.snapshot();
        assertEquals(6, snapshot.unreadableRecords());
        assertEquals(1, snapshot.records().size());
        var record = snapshot.records().getFirst();
        assertEquals(OWNER, record.owner());
        return new RewriteRequest(record, StoredItemValue.copyOf(new byte[] {2}));
    }

    @Test
    void rejectsDuplicateSlotsAndDoesNotRescanUnrelatedInventoriesAtCommit() {
        var next = request();
        assertEquals(1, maintenance.rewrite(List.of(next, next)).stale());
        verify(controller, never()).repairBackpacks(anyList());
        when(controller.repairBackpacks(anyList())).thenReturn(true);
        assertEquals(1, maintenance.rewrite(List.of(next)).rewritten());
        verify(controller).getData(any(RecordKey.class));
        verify(controller)
                .repairBackpacks(argThat(changes ->
                        changes.size() == 1 && changes.getFirst().owner().equals(OWNER)));
        verify(controller, never()).setData(any(), any());
    }

    @Test
    void unsupportedOrUncertainRepairsNeverFallBackToBlindWrites() {
        var next = request();
        when(controller.repairBackpacks(anyList())).thenReturn(false).thenThrow(new IllegalStateException("unknown"));
        assertEquals(1, maintenance.rewrite(List.of(next)).stale());
        var result = maintenance.rewrite(List.of(next));
        assertEquals(1, result.failures());
        assertFalse(result.rollbackComplete());
        assertEquals(0, result.rewritten());
        verify(controller, never()).setData(any(), any());
    }
}
