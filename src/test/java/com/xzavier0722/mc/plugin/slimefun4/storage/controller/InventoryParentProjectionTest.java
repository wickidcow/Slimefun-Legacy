package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.mysql.MysqlAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.mysql.MysqlConfig;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite.SqliteAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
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
            var maintenance = new PersistedItemStorageMaintenance(controller);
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
            assertThrows(IllegalArgumentException.class,
                    () -> adapter.readInventoryParents(DataScope.BACKPACK_PROFILE));
        }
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
