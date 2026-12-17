package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BlockIdentityStore.Change;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SqlBlockIdentityTransactionTest {
    private static final Change BLOCK = new Change(DataScope.BLOCK_RECORD, "world%_1", "OLD", "CURRENT");
    private static final Change UNIVERSAL = new Change(DataScope.UNIVERSAL_RECORD, "unit", "OLD", "CURRENT");
    private Connection connection;

    @BeforeEach
    void open() throws SQLException {
        connection = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (var sql = connection.createStatement()) {
            sql.execute("PRAGMA foreign_keys=ON");
            sql.execute("CREATE TABLE x_block_record(loc TEXT PRIMARY KEY, chunk TEXT NOT NULL, sf_id TEXT NOT NULL)");
            sql.execute(
                    "CREATE TABLE x_block_inventory(loc TEXT REFERENCES x_block_record(loc) ON DELETE CASCADE, i_item BLOB)");
            sql.execute(
                    "CREATE TABLE x_universal_record(universal_uuid TEXT PRIMARY KEY, universal_traits TEXT NOT NULL, sf_id TEXT NOT NULL)");
            sql.execute("INSERT INTO x_block_record VALUES('world%_1','chunk','OLD'),('worldXY1','chunk','OLD')");
            sql.execute("INSERT INTO x_block_inventory VALUES('world%_1',x'AB0081')");
            sql.execute("INSERT INTO x_universal_record VALUES('unit','BLOCK,INVENTORY','OLD')");
        }
    }

    @AfterEach
    void close() throws SQLException {
        connection.close();
    }

    @Test
    void onlyChangesExactExistingParentIdsAndLeavesAllChildrenIntact() throws SQLException {
        SqlBlockIdentityTransaction.execute(connection, "x_", List.of(BLOCK, UNIVERSAL));
        assertRows("CURRENT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"stale", "missing", "ignore", "abort", "trigger"})
    void staleMissingIgnoredOrMisappliedSecondUpdateRollsBackBothScopes(String mode) throws SQLException {
        Change second = UNIVERSAL;
        try (var sql = connection.createStatement()) {
            switch (mode) {
                case "stale" -> second = new Change(DataScope.UNIVERSAL_RECORD, "unit", "OTHER", "CURRENT");
                case "missing" -> second = new Change(DataScope.UNIVERSAL_RECORD, "absent", "OLD", "CURRENT");
                case "ignore" ->
                    sql.execute(
                            "CREATE TRIGGER ignore_write BEFORE UPDATE ON x_universal_record BEGIN SELECT RAISE(IGNORE); END");
                case "abort" ->
                    sql.execute(
                            "CREATE TRIGGER abort_write BEFORE UPDATE ON x_universal_record BEGIN SELECT RAISE(ABORT,'unavailable'); END");
                case "trigger" ->
                    sql.execute(
                            "CREATE TRIGGER change_first AFTER UPDATE ON x_universal_record BEGIN UPDATE x_block_record SET sf_id='OTHER'; END");
            }
        }
        var changes = List.of(BLOCK, second);
        assertThrows(SQLException.class, () -> SqlBlockIdentityTransaction.execute(connection, "x_", changes));
        assertRows("OLD");
    }

    @Test
    void refusesUnrelatedScopesAndCallerOwnedTransactions() throws SQLException {
        assertThrows(IllegalArgumentException.class, () -> new Change(DataScope.BLOCK_DATA, "loc", "OLD", "CURRENT"));
        connection.setAutoCommit(false);
        assertThrows(SQLException.class, () -> SqlBlockIdentityTransaction.execute(connection, "x_", List.of(BLOCK)));
        assertFalse(connection.getAutoCommit());
        assertRows("OLD");
    }

    private void assertRows(String expected) throws SQLException {
        try (var sql = connection.createStatement()) {
            try (var blocks = sql.executeQuery("SELECT loc,chunk,sf_id FROM x_block_record ORDER BY loc")) {
                assertTrue(blocks.next());
                assertEquals("world%_1", blocks.getString(1));
                assertEquals("chunk", blocks.getString(2));
                assertEquals(expected, blocks.getString(3));
                assertTrue(blocks.next());
                assertEquals("OLD", blocks.getString(3));
                assertFalse(blocks.next());
            }
            try (var units = sql.executeQuery("SELECT universal_traits,sf_id FROM x_universal_record")) {
                assertTrue(units.next());
                assertEquals("BLOCK,INVENTORY", units.getString(1));
                assertEquals(expected, units.getString(2));
                assertFalse(units.next());
            }
            try (var items = sql.executeQuery("SELECT hex(i_item) FROM x_block_inventory")) {
                assertTrue(items.next());
                assertEquals("AB0081", items.getString(1));
                assertFalse(items.next());
            }
        }
    }
}
