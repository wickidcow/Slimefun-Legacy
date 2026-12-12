package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.IDataSourceAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** An unaware adapter records calls only; no database is opened by these tests. */
class LiteralSelectionAdmissionTest {
    @ParameterizedTest
    @ValueSource(strings = {"read", "write", "remove", "queue"})
    void unawareAdapterRefusesBeforeExecutingOrQueuing(String operation) throws Exception {
        var adapter = new LegacyAdapter();
        var controller = new Controller(adapter);
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addPrefixCondition(FieldKey.CHUNK, "old_world;");

        assertThrows(UnsupportedOperationException.class, () -> controller.operation(operation, key));
        assertEquals(0, adapter.calls);
        assertEquals(0, controller.getPendingWriteTaskCount());
    }

    @Test
    void legacyAdapterStillReceivesLegacySelection() throws Exception {
        var adapter = new LegacyAdapter();
        var controller = new Controller(adapter);
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addCondition(FieldKey.CHUNK, "world;%");

        controller.operation("read", key);
        controller.operation("write", key);
        controller.operation("remove", key);
        assertEquals(3, adapter.calls);
    }

    @ParameterizedTest
    @ValueSource(strings = {"write", "remove", "parent"})
    void queuedAdapterDispatchDoesNotNewlyInvokeProtectedOverrides(String operation) throws Exception {
        var adapter = new LegacyAdapter();
        var controller = new Controller(adapter);
        controller.writeExecutor = Executors.newSingleThreadExecutor();
        try {
            controller.queue(operation).get(5, TimeUnit.SECONDS);
            assertEquals(1, adapter.calls);
            assertEquals(0, controller.directWrites);
            assertEquals(0, controller.directRemovals);

            var direct = new RecordKey(DataScope.CHUNK_DATA);
            controller.operation("write", direct);
            controller.operation("remove", direct);
            assertEquals(1, controller.directWrites);
            assertEquals(1, controller.directRemovals);
            assertEquals(3, adapter.calls);
        } finally {
            controller.writeExecutor.shutdownNow();
            assertTrue(controller.writeExecutor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static final class Controller extends ADataController {
        private int directWrites;
        private int directRemovals;

        private Controller(IDataSourceAdapter<?> adapter) throws Exception {
            super(DataType.BLOCK_STORAGE);
            var field = ADataController.class.getDeclaredField("dataAdapter");
            field.setAccessible(true);
            field.set(this, adapter);
        }

        private void operation(String operation, RecordKey key) {
            switch (operation) {
                case "read" -> getData(key);
                case "write" -> setData(key, new RecordSet());
                case "remove" -> deleteData(key);
                case "queue" ->
                    scheduleWriteTaskWithCompletion(
                            new ChunkKey(DataScope.NONE, "old_world;1:2"), key, new RecordSet(), false);
                default -> throw new IllegalArgumentException(operation);
            }
        }

        private CompletableFuture<Void> queue(String operation) {
            var scope = new LocationKey(DataScope.NONE, "world;1:2:3");
            var key = new RecordKey("parent".equals(operation) ? DataScope.BLOCK_RECORD : DataScope.BLOCK_DATA);
            key.addCondition(FieldKey.LOCATION, "world;1:2:3");
            return switch (operation) {
                case "write" -> scheduleWriteTaskWithCompletion(scope, key, new RecordSet(), true);
                case "remove" -> scheduleDeleteTaskWithCompletion(scope, key, true);
                case "parent" -> scheduleBlockRecordWriteWithReceipt(scope, key, new RecordSet());
                default -> throw new IllegalArgumentException(operation);
            };
        }

        @Override
        protected void setData(RecordKey key, RecordSet data) {
            directWrites++;
            super.setData(key, data);
        }

        @Override
        protected void deleteData(RecordKey key) {
            directRemovals++;
            super.deleteData(key);
        }
    }

    private static final class LegacyAdapter implements IDataSourceAdapter<Void> {
        private int calls;

        @Override
        public void prepare(Void ignored) {}

        @Override
        public void initStorage(DataType type) {}

        @Override
        public void shutdown() {}

        @Override
        public void setData(RecordKey key, RecordSet data) {
            calls++;
        }

        @Override
        public List<RecordSet> getData(RecordKey key, boolean distinct) {
            calls++;
            return List.of();
        }

        @Override
        public void deleteData(RecordKey key) {
            calls++;
        }

        @Override
        public void patch() {}
    }
}
