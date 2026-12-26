package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BackpackRepairStore.Change;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BackpackRepairStore.Owner;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SqlBackpackRepairTest {
    private static final String BAG = UUID.randomUUID().toString();
    private static final String PERSON = UUID.randomUUID().toString();
    private static final Owner OWNER = new Owner(PERSON, 5, 27);
    private static final Change FIRST = new Change(BAG, OWNER, 1, new byte[] {1}, new byte[] {9});
    private static final Change LAST = new Change(BAG, OWNER, 26, new byte[] {65, 66}, new byte[] {8});
    private Connection db;

    @BeforeEach
    void start() throws Exception {
        db = DriverManager.getConnection("jdbc:sqlite::memory:");
        execute("CREATE TABLE t_player_profile(p_uuid TEXT)");
        execute("CREATE TABLE t_player_backpack(b_id TEXT,p_uuid TEXT,b_num INTEGER,b_size INTEGER)");
        execute("CREATE TABLE t_backpack_inventory(b_id TEXT,i_slot INTEGER,i_item BLOB)");
        execute("INSERT INTO t_player_profile VALUES ('" + PERSON + "')");
        execute("INSERT INTO t_player_backpack VALUES ('" + BAG + "','" + PERSON + "',5,27)");
        execute("INSERT INTO t_backpack_inventory VALUES ('" + BAG + "',1,x'01'),('" + BAG
                + "',26,'AB'),('orphan',1,x'FF')");
    }

    @AfterEach
    void stop() throws Exception {
        db.close();
    }

    private void execute(String sql) throws SQLException {
        try (var statement = db.createStatement()) {
            statement.execute(sql);
        }
    }

    private String bytes() throws SQLException {
        try (var sql = db.createStatement();
                var rows = sql.executeQuery(
                        "SELECT group_concat(hex(i_item)||typeof(i_item)) FROM (SELECT i_item FROM t_backpack_inventory ORDER BY rowid)")) {
            assertTrue(rows.next());
            return rows.getString(1);
        }
    }

    @Test
    void changesOnlySelectedSlotsAndRejectsReplay() throws Exception {
        assertEquals(Map.of(BAG, OWNER), SqlBackpackRepair.owners(db, "t_"));
        assertTrue(SqlBackpackRepair.apply(db, "t_", List.of(FIRST, LAST)));
        assertEquals("09blob,08blob,FFblob", bytes());
        assertFalse(SqlBackpackRepair.apply(db, "t_", List.of(FIRST, LAST)));
        assertThrows(SQLException.class, () -> SqlBackpackRepair.apply(db, "t-;", List.of(FIRST)));
        assertThrows(IllegalArgumentException.class, () -> new Change(BAG, OWNER, 27, FIRST.before(), FIRST.after()));
        assertThrows(IllegalArgumentException.class, () -> new Change("%", OWNER, 0, FIRST.before(), FIRST.after()));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "UPDATE t_player_backpack SET b_size=36",
                "UPDATE t_player_backpack SET b_num=7",
                "INSERT INTO t_player_backpack SELECT '10000000-0000-0000-0000-000000000055',p_uuid,b_num,9 FROM t_player_backpack",
                "DELETE FROM t_player_profile",
                "DELETE FROM t_player_backpack",
                "INSERT INTO t_player_backpack SELECT * FROM t_player_backpack",
                "INSERT INTO t_backpack_inventory SELECT * FROM t_backpack_inventory WHERE i_slot=26",
                "DELETE FROM t_backpack_inventory WHERE i_slot=26",
                "UPDATE t_backpack_inventory SET i_item=x'42' WHERE i_slot=26"
            })
    void staleOrAmbiguousLastRowPreventsEveryWrite(String change) throws Exception {
        execute(change);
        String before = bytes();
        execute(
                "CREATE TRIGGER no_writes BEFORE UPDATE ON t_backpack_inventory BEGIN SELECT RAISE(ABORT,'unexpected'); END");
        assertFalse(SqlBackpackRepair.apply(db, "t_", List.of(FIRST, LAST)));
        assertFalse(SqlBackpackRepair.apply(db, "t_", List.of(FIRST, FIRST)));
        assertEquals(before, bytes());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "BEFORE UPDATE ON t_backpack_inventory WHEN OLD.i_slot=26 BEGIN SELECT RAISE(IGNORE); END",
                "AFTER UPDATE ON t_backpack_inventory WHEN OLD.i_slot=26 BEGIN UPDATE t_backpack_inventory SET i_item=x'FE' WHERE i_slot=1; END",
                "AFTER UPDATE ON t_backpack_inventory WHEN OLD.i_slot=1 BEGIN UPDATE t_backpack_inventory SET i_item=x'FE' WHERE i_slot=26; END",
                "AFTER UPDATE ON t_backpack_inventory WHEN OLD.i_slot=26 BEGIN UPDATE t_player_backpack SET b_num=20; END"
            })
    void ignoredOrInterferingWritesRollBackTheWholeBatchIncludingLegacyText(String trigger) throws Exception {
        execute("CREATE TRIGGER damage " + trigger);
        assertThrows(IllegalStateException.class, () -> SqlBackpackRepair.apply(db, "t_", List.of(FIRST, LAST)));
        assertTrue(db.getAutoCommit());
        assertEquals("01blob,4142text,FFblob", bytes());
        assertEquals(Map.of(BAG, OWNER), SqlBackpackRepair.owners(db, "t_"));
    }

    @Test
    void lostCommitReceiptNeverTriggersACompensatingOverwrite() throws Exception {
        var uncertain = (Connection) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    try {
                        Object result = method.invoke(db, args);
                        if (method.getName().equals("commit")) throw new SQLException("receipt lost");
                        return result;
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
        assertThrows(IllegalStateException.class, () -> SqlBackpackRepair.apply(uncertain, "t_", List.of(FIRST, LAST)));
        assertEquals("09blob,08blob,FFblob", bytes());
        assertFalse(SqlBackpackRepair.apply(db, "t_", List.of(FIRST, LAST)));
    }
}
