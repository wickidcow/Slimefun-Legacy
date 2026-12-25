package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.mysql.MysqlAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.mysql.MysqlConfig;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlCondition;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite.SqliteAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;

class InventoryParentProjectionTest {
    @Test
    void readsOnlyParentsWithSlotsAndKeepsEverySlotEvenWhenOwnershipIsUnresolved() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE block_record(loc TEXT PRIMARY KEY, sf_id TEXT)");
            sql.execute("CREATE TABLE block_inventory(loc TEXT, i_slot INTEGER, i_item BLOB)");
            // Deliberately loose legacy schema to exercise duplicate parent rows.
            sql.execute("CREATE TABLE universal_record(universal_uuid TEXT, sf_id TEXT)");
            sql.execute("CREATE TABLE universal_inventory(universal_uuid TEXT, i_slot INTEGER, i_item BLOB)");
            sql.execute("INSERT INTO block_record VALUES ('shared', 'BLOCK'), ('idle', 'ORE')");
            sql.execute("INSERT INTO block_inventory VALUES ('shared', 1, x'01'), ('shared', 3, x'02')");
            sql.execute("INSERT INTO universal_record VALUES ('shared', 'UNIVERSAL'), ('idle', 'OTHER'), "
                    + "('ambiguous', 'SAME'), ('ambiguous', 'SAME')");
            sql.execute("INSERT INTO universal_inventory VALUES ('shared', 2, x'03'), "
                    + "('ambiguous', 0, x'04'), ('missing', 1, x'05')");
            var adapter = new DirectAdapter(db);
            var maintenance = maintenance(adapter);
            var snapshot = maintenance.snapshotOwned();
            assertTrue(snapshot.available());
            assertEquals(1, adapter.blockParents);
            assertEquals(3, adapter.universalParents);
            var rows = snapshot.records();
            assertEquals(5, rows.size());
            assertEquals("BLOCK", rows.get(0).ownerSlimefunId());
            assertEquals("BLOCK", rows.get(1).ownerSlimefunId());
            assertNull(rows.get(2).ownerSlimefunId());
            assertNull(rows.get(3).ownerSlimefunId());
            assertEquals("UNIVERSAL", rows.get(4).ownerSlimefunId());

            sql.execute("DELETE FROM block_inventory");
            sql.execute("DELETE FROM universal_record WHERE universal_uuid = 'shared'");
            var next = maintenance.snapshotOwned();
            assertEquals(0, adapter.blockParents);
            assertEquals(3, next.records().size());
            assertTrue(next.records().stream().allMatch(row -> row.ownerSlimefunId() == null));
            assertThrows(
                    IllegalArgumentException.class, () -> adapter.readInventoryParents(DataScope.BACKPACK_PROFILE));
        }
    }

    @Test
    void sqliteRejectsAnAliasAddedAfterScanAndKeepsOpaqueParentsReadable() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE block_record(loc TEXT, sf_id TEXT)");
            sql.execute("CREATE TABLE block_inventory(loc TEXT, i_slot INTEGER, i_item BLOB)");
            sql.execute("CREATE TABLE universal_record(universal_uuid TEXT, sf_id TEXT)");
            sql.execute("CREATE TABLE universal_inventory(universal_uuid TEXT, i_slot INTEGER, i_item BLOB)");
            sql.execute("INSERT INTO universal_record VALUES ('0000000a-0001-0001-0001-000000000001', 'MACHINE'), "
                    + "('old-machine-key', 'LEGACY')");
            sql.execute("INSERT INTO universal_inventory VALUES ('0000000a-0001-0001-0001-000000000001', 0, x'01'), "
                    + "('old-machine-key', 1, x'02')");
            var maintenance = maintenance(new DirectAdapter(db));
            var initial = maintenance.snapshotOwned().records();
            var saved = initial.getFirst();
            assertEquals("MACHINE", saved.ownerSlimefunId());
            assertEquals("LEGACY", initial.getLast().ownerSlimefunId());
            var replacement = PersistedItemStorageMaintenance.StoredItemValue.copyOf(new byte[] {9});
            var plain = new PersistedItemStorageMaintenance.RewriteRequest(saved.record(), replacement);
            var owned = new PersistedItemStorageMaintenance.OwnedRewriteRequest(saved, replacement);

            sql.execute("INSERT INTO universal_record VALUES ('a-1-1-1-1', 'MACHINE')");
            sql.execute("INSERT INTO universal_inventory VALUES ('a-1-1-1-1', 0, x'03')");
            assertEquals(0, maintenance.rewrite(List.of(plain)).rewritten());
            assertTrue(maintenance
                    .rewriteOwnedWithReceipt(List.of(owned))
                    .verifiedIdentities()
                    .isEmpty());
            var after = maintenance.snapshotOwned().records();
            assertEquals(3, after.size());
            assertNull(after.getFirst().ownerSlimefunId());
            assertNull(after.get(1).ownerSlimefunId());
            assertEquals("LEGACY", after.getLast().ownerSlimefunId());
            try (var rows = sql.executeQuery("SELECT hex(i_item) FROM universal_inventory ORDER BY rowid")) {
                for (String expected : List.of("01", "02", "03")) {
                    assertTrue(rows.next());
                    assertEquals(expected, rows.getString(1));
                }
                assertFalse(rows.next());
            }
        }
    }

    @Test
    void percentInWorldNameCannotSelectAnotherOwnersSlot() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE block_record(loc TEXT PRIMARY KEY, sf_id TEXT)");
            sql.execute("CREATE TABLE block_inventory(loc TEXT, i_slot INTEGER, i_item BLOB)");
            sql.execute("CREATE TABLE universal_record(universal_uuid TEXT, sf_id TEXT)");
            sql.execute("CREATE TABLE universal_inventory(universal_uuid TEXT, i_slot INTEGER, i_item BLOB)");
            sql.execute("INSERT INTO block_record VALUES ('w%;1:2:3', 'A'), ('w2;1:2:3', 'B')");
            sql.execute("INSERT INTO block_inventory VALUES "
                    + "('w%;1:2:3', 1, x'01'), ('w%;1:2:3', 2, x'02'), ('w2;1:2:3', 1, x'03')");
            sql.execute("INSERT INTO universal_record VALUES ('%', 'UNSAFE')");
            sql.execute("INSERT INTO universal_inventory VALUES ('%', 1, x'04')");
            var maintenance = maintenance(new DirectAdapter(db));
            var saved = maintenance.snapshotOwned().records();
            var target = saved.getFirst();
            assertEquals("w%;1:2:3", target.record().ownerKey());
            var request = new PersistedItemStorageMaintenance.OwnedRewriteRequest(
                    target, PersistedItemStorageMaintenance.StoredItemValue.copyOf(new byte[] {9}));
            var unsafe = new PersistedItemStorageMaintenance.OwnedRewriteRequest(
                    saved.getLast(), PersistedItemStorageMaintenance.StoredItemValue.copyOf(new byte[] {8}));
            var rejected = maintenance.rewriteOwnedWithReceipt(List.of(request, unsafe));
            assertEquals(1, rejected.summary().failures());
            assertTrue(rejected.summary().rollbackComplete());
            assertTrue(rejected.verifiedIdentities().isEmpty());
            try (var original = sql.executeQuery("SELECT count(*) FROM block_inventory WHERE hex(i_item) = '01'")) {
                assertTrue(original.next());
                assertEquals(1, original.getInt(1));
            }

            var receipt = maintenance.rewriteOwnedWithReceipt(List.of(request));
            assertEquals(1, receipt.summary().rewritten());
            try (var rows = sql.executeQuery("SELECT hex(i_item) FROM block_inventory ORDER BY loc, i_slot")) {
                for (String expected : List.of("09", "02", "03")) {
                    assertTrue(rows.next());
                    assertEquals(expected, rows.getString(1));
                }
            }
        }
    }

    private static PersistedItemStorageMaintenance maintenance(DirectAdapter adapter)
            throws ReflectiveOperationException {
        var controller = new BlockDataController() {
            @Override
            protected boolean runIfReadExecutorIdle(Runnable action) {
                action.run();
                return true;
            }
        };
        var field = ADataController.class.getDeclaredField("dataAdapter");
        field.setAccessible(true);
        field.set(controller, adapter);
        return new PersistedItemStorageMaintenance(controller);
    }

    @Test
    void appliesConfiguredTablePrefixToBothSides() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE sf_block_record(loc TEXT, sf_id TEXT)");
            sql.execute("CREATE TABLE sf_block_inventory(loc TEXT)");
            sql.execute("INSERT INTO sf_block_record VALUES ('test', 'MACHINE')");
            sql.execute("INSERT INTO sf_block_inventory VALUES ('test')");
            var adapter = new MysqlAdapter() {
                {
                    config = new MysqlConfig("localhost", 3306, "db", "sf_", "", "", false, 1);
                }

                @Override
                protected List<RecordSet> executeQuery(String query) {
                    return read(db, query);
                }
            };
            var rows = adapter.readInventoryParents(DataScope.BLOCK_RECORD);
            assertEquals(1, rows.size());
            assertEquals("MACHINE", rows.getFirst().getValue(FieldKey.SLIMEFUN_ID));
        }
    }

    private static List<RecordSet> read(Connection db, String query) {
        try {
            return SqlUtils.execQuery(db, query);
        } catch (SQLException failure) {
            throw new AssertionError(query, failure);
        }
    }

    private static final class DirectAdapter extends SqliteAdapter {
        private final Connection db;
        private int blockParents = -1;
        private int universalParents = -1;

        private DirectAdapter(Connection db) {
            this.db = db;
        }

        @Override
        public void setData(RecordKey key, RecordSet item) {
            assertEquals(DataScope.BLOCK_INVENTORY, key.getScope());
            var condition = SqlCondition.build(key, SqlCondition.Dialect.SQLITE);
            String assignment = SqlUtils.buildKvStr(FieldKey.INVENTORY_ITEM, item.getValue(FieldKey.INVENTORY_ITEM));
            try {
                SqlUtils.execUpdate(
                        db, "UPDATE block_inventory SET " + assignment + condition.sql(), condition.parameters());
            } catch (SQLException failure) {
                throw new AssertionError(failure);
            }
        }

        @Override
        public List<RecordSet> readInventoryParents(DataScope scope) {
            var rows = super.readInventoryParents(scope);
            if (scope == DataScope.BLOCK_RECORD) blockParents = rows.size();
            else universalParents = rows.size();
            return rows;
        }

        @Override
        protected List<RecordSet> executeQuery(String query) {
            return read(db, query);
        }
    }
}
