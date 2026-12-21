package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.QuantumDisplayStore.Change;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SqlQuantumDisplayTest {
    @TempDir
    Path directory;

    private Connection create(String mode) throws SQLException {
        var db = open();
        try (var s = db.createStatement()) {
            try (var r = s.executeQuery("PRAGMA journal_mode=" + mode)) {
                assertTrue(r.next());
                assertEquals(mode, r.getString(1).toUpperCase(java.util.Locale.ROOT));
            }
            s.execute("CREATE TABLE x_block_record(loc TEXT PRIMARY KEY COLLATE NOCASE,chunk TEXT,sf_id TEXT)");
            s.execute(
                    "CREATE TABLE x_block_inventory(loc TEXT COLLATE NOCASE,i_slot INTEGER,i_item BLOB,PRIMARY KEY(loc,i_slot))");
            s.execute(
                    "CREATE TABLE x_block_data(loc TEXT COLLATE NOCASE,data_key TEXT COLLATE NOCASE,data_val TEXT,PRIMARY KEY(loc,data_key))");
            s.execute("INSERT INTO x_block_record VALUES('w%_;1:2:3','w%_;0:0','NTW_QUANTUM_STORAGE_1')");
            s.execute(
                    "INSERT INTO x_block_inventory VALUES('w%_;1:2:3',4,x'0100FF'),('w%_;1:2:3',7,x'0300FF'),('wXY;1:2:3',4,x'0100FF')");
            s.execute(
                    "INSERT INTO x_block_data VALUES('w%_;1:2:3','stored_amount','43'),('w%_;1:2:3','void_excess','false'),('w%_;1:2:3','custom_max_amount','256')");
        }
        return db;
    }

    private Connection open() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("store.db"));
    }

    private static String scalar(Connection db, String sql) throws SQLException {
        try (var s = db.createStatement();
                var r = s.executeQuery(sql)) {
            assertTrue(r.next());
            String value = r.getString(1);
            assertFalse(r.next());
            return value;
        }
    }

    private static void assertState(Connection db, String display) throws SQLException {
        assertEquals("ok", scalar(db, "PRAGMA integrity_check"));
        assertEquals("43", scalar(db, "SELECT data_val FROM x_block_data WHERE data_key='stored_amount'"));
        assertEquals("3", scalar(db, "SELECT count(*) FROM x_block_inventory"));
        assertEquals(
                display, scalar(db, "SELECT hex(i_item) FROM x_block_inventory WHERE loc='w%_;1:2:3' AND i_slot=4"));
        assertEquals("0300FF", scalar(db, "SELECT hex(i_item) FROM x_block_inventory WHERE i_slot=7"));
        assertEquals("0100FF", scalar(db, "SELECT hex(i_item) FROM x_block_inventory WHERE loc='wXY;1:2:3'"));
    }

    @Test
    void displayChangePreservesOtherStorageOnTheSameDatabase() throws Exception {
        try (var db = open()) {
            SqlMigrationFixtures.create(db, "q_");
            SqlUniversalBlockMigration.execute(db, "q_", SqlMigrationFixtures.plan());
            verifyAlongsideMigratedRows(db, "q_");
        }
    }

    // Also called against both real SQL engines by the migration compatibility workflow.
    static void verifyAlongsideMigratedRows(Connection db, String prefix) throws SQLException {
        var c = QuantumCrashProbe.change();
        SqlMigrationFixtures.execute(
                db, "INSERT INTO " + prefix + "block_record VALUES(?,?,?)", c.location(), c.chunk(), c.id());
        for (var entry : java.util.Map.of(
                        "stored_amount", c.amount(), "void_excess", c.voidExcess(), "custom_max_amount", c.capacity())
                .entrySet()) {
            SqlMigrationFixtures.execute(
                    db,
                    "INSERT INTO " + prefix + "block_data VALUES(?,?,?)",
                    c.location(),
                    entry.getKey(),
                    entry.getValue());
        }
        try (var slot = db.prepareStatement("INSERT INTO " + prefix + "block_inventory VALUES(?,?,?)")) {
            slot.setString(1, c.location());
            slot.setInt(2, 4);
            slot.setBytes(3, c.before());
            slot.executeUpdate();
            slot.setInt(2, 7);
            slot.setBytes(3, c.output());
            slot.executeUpdate();
        }
        var originals = SqlMigrationFixtures.dump(db, prefix);
        int isolation = db.getTransactionIsolation();
        var savedSlots = SqlQuantumDisplay.readLore(db, prefix, c.owner());
        assertArrayEquals(c.before(), savedSlots[0]);
        assertArrayEquals(c.output(), savedSlots[1]);
        assertEquals(originals, SqlMigrationFixtures.dump(db, prefix));
        SqlQuantumDisplay.execute(db, prefix, c);
        assertTrue(db.getAutoCommit());
        assertEquals(isolation, db.getTransactionIsolation());
        var saved = SqlMigrationFixtures.dump(db, prefix);
        assertEquals(originals.keySet(), saved.keySet());
        assertEquals(
                1,
                originals.entrySet().stream()
                        .filter(e -> !e.getValue().equals(saved.get(e.getKey())))
                        .count());
        var inventory = SqlMigrationFixtures.inventory(db, prefix, "block_inventory", c.location());
        assertArrayEquals(c.after(), inventory.get(4));
        assertArrayEquals(c.output(), inventory.get(7));
        assertThrows(SQLException.class, () -> SqlQuantumDisplay.execute(db, prefix, c));
        db.setAutoCommit(true);
        assertEquals(saved, SqlMigrationFixtures.dump(db, prefix));
    }

    @ParameterizedTest
    @CsvSource({"WAL,before", "WAL,after", "DELETE,before", "DELETE,after"})
    void abruptStopLeavesOneCompleteDisplayAndNeverReplaysStock(String mode, String point) throws Exception {
        try (var db = create(mode)) {
            assertState(db, "0100FF");
        }
        String cp = Stream.of(
                        QuantumCrashProbe.class, Change.class, org.sqlite.JDBC.class, org.slf4j.LoggerFactory.class)
                .map(type -> Path.of(type.getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .getPath())
                        .toString())
                .distinct()
                .collect(Collectors.joining(java.io.File.pathSeparator));
        Path log = directory.resolve("probe.log");
        var process = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-cp",
                        cp,
                        QuantumCrashProbe.class.getName(),
                        directory.resolve("store.db").toString(),
                        point)
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("Timed out waiting for SQLite commit");
        }
        boolean before = point.equals("before");
        assertEquals(before ? 23 : 24, process.exitValue(), Files.readString(log));
        try (var db = open()) {
            assertState(db, before ? "0100FF" : "0200FF");
            if (before) SqlQuantumDisplay.execute(db, "x_", QuantumCrashProbe.change());
            assertState(db, "0200FF");
            assertThrows(SQLException.class, () -> SqlQuantumDisplay.execute(db, "x_", QuantumCrashProbe.change()));
            assertState(db, "0200FF");
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "UPDATE x_block_data SET data_val='42' WHERE data_key='stored_amount'",
                "UPDATE x_block_data SET data_val='true' WHERE data_key='void_excess'",
                "UPDATE x_block_data SET data_val='255' WHERE data_key='custom_max_amount'",
                "UPDATE x_block_data SET data_key='Stored_amount' WHERE data_key='stored_amount'",
                "UPDATE x_block_record SET sf_id='NTW_QUANTUM_STORAGE_2'",
                "UPDATE x_block_record SET chunk='elsewhere'",
                "UPDATE x_block_record SET loc='W%_;1:2:3'",
                "UPDATE x_block_inventory SET loc='W%_;1:2:3' WHERE i_slot=7",
                "INSERT INTO x_block_inventory VALUES('w%_;1:2:3',1,x'11')",
                "INSERT INTO x_block_inventory VALUES('w%_;1:2:3',8,x'11')",
                "INSERT INTO x_block_inventory VALUES('w%_;1:2:3',NULL,x'11')",
                "DELETE FROM x_block_inventory WHERE i_slot=7",
                "DELETE FROM x_block_record",
                "DELETE FROM x_block_data WHERE data_key='stored_amount'"
            })
    void staleOrIncompleteEvidenceDoesNotStartAnUpdate(String mutation) throws Exception {
        try (var db = create("WAL");
                var sql = db.createStatement()) {
            sql.execute(mutation);
            String before = scalar(db, "SELECT total_changes()");
            var change = QuantumCrashProbe.change();
            assertThrows(SQLException.class, () -> SqlQuantumDisplay.readLore(db, "x_", change.owner()));
            assertTrue(db.getAutoCommit());
            assertThrows(SQLException.class, () -> SqlQuantumDisplay.execute(db, "x_", change));
            assertEquals(before, scalar(db, "SELECT total_changes()"));
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "UPDATE x_block_inventory SET i_item=x'01' WHERE i_slot=7",
                "UPDATE x_block_data SET data_val='42' WHERE data_key='stored_amount'",
                "INSERT INTO x_block_inventory VALUES('w%_;1:2:3',9,x'01')"
            })
    void changeAfterPreflightStillBlocksTheWrite(String mutation) throws Exception {
        try (var db = create("WAL");
                var sql = db.createStatement()) {
            var change = QuantumCrashProbe.change();
            var slots = SqlQuantumDisplay.readLore(db, "x_", change.owner());
            assertArrayEquals(change.before(), slots[0]);
            assertArrayEquals(change.output(), slots[1]);
            sql.execute(mutation);
            String before = scalar(db, "SELECT total_changes()");
            assertThrows(SQLException.class, () -> SqlQuantumDisplay.execute(db, "x_", change));
            assertEquals(before, scalar(db, "SELECT total_changes()"));
        }
    }

    @ParameterizedTest
    @CsvSource({"4,NULL", "7,zeroblob(0)", "4,zeroblob(262145)", "7,zeroblob(262145)"})
    void preflightRejectsInvalidPayloadsAndDoesNotHideDuplicateRows(int slot, String value) throws Exception {
        try (var db = create("WAL");
                var sql = db.createStatement()) {
            var owner = QuantumCrashProbe.change().owner();
            sql.execute("ALTER TABLE x_block_inventory RENAME TO original");
            sql.execute("CREATE TABLE x_block_inventory AS SELECT * FROM original");
            sql.execute("UPDATE x_block_inventory SET i_item=" + value + " WHERE i_slot=" + slot);
            assertThrows(SQLException.class, () -> SqlQuantumDisplay.readLore(db, "x_", owner));
            sql.execute(
                    "INSERT INTO x_block_inventory SELECT * FROM original WHERE loc='w%_;1:2:3' AND i_slot=" + slot);
            assertThrows(SQLException.class, () -> SqlQuantumDisplay.readLore(db, "x_", owner));
        }
    }

    @Test
    void triggerChangingStockRollsBackDisplayAndBalance() throws Exception {
        try (var db = create("WAL");
                var sql = db.createStatement()) {
            sql.execute(
                    "CREATE TRIGGER lost AFTER UPDATE ON x_block_inventory BEGIN UPDATE x_block_data SET data_val='42' WHERE data_key='stored_amount'; END");
            assertThrows(SQLException.class, () -> SqlQuantumDisplay.execute(db, "x_", QuantumCrashProbe.change()));
            assertState(db, "0100FF");
        }
    }

    @Test
    void postCommitWithdrawalFailsReadbackWithoutRefundOrReplay() throws Exception {
        try (var db = create("WAL")) {
            var racing = QuantumCrashProbe.atCommit(db, () -> {}, () -> {
                try (var other = open();
                        var sql = other.createStatement()) {
                    sql.execute("UPDATE x_block_data SET data_val='42' WHERE data_key='stored_amount'");
                } catch (SQLException failure) {
                    throw new AssertionError(failure);
                }
            });
            assertThrows(SQLException.class, () -> SqlQuantumDisplay.execute(racing, "x_", QuantumCrashProbe.change()));
            assertEquals("42", scalar(db, "SELECT data_val FROM x_block_data WHERE data_key='stored_amount'"));
            assertEquals(
                    "0200FF",
                    scalar(db, "SELECT hex(i_item) FROM x_block_inventory WHERE loc='w%_;1:2:3' AND i_slot=4"));
        }
    }

    @Test
    void noOpChecksEncodedRowsAndAbsentBufferWithoutWriting() throws Exception {
        try (var db = create("WAL");
                var sql = db.createStatement()) {
            sql.execute("DELETE FROM x_block_inventory WHERE i_slot=7");
            sql.execute("DELETE FROM x_block_data WHERE data_key='custom_max_amount'");
            sql.execute(
                    "UPDATE x_block_data SET data_val=CASE WHEN data_key='stored_amount' THEN 'NDM=' ELSE 'ZmFsc2U=' END");
            var c = QuantumCrashProbe.change();
            var same =
                    new Change(c.location(), c.chunk(), c.id(), "NDM=", "ZmFsc2U=", null, c.before(), c.before(), null);
            String count = scalar(db, "SELECT total_changes()");
            SqlQuantumDisplay.execute(db, "x_", same);
            assertEquals(count, scalar(db, "SELECT total_changes()"));
            sql.execute("UPDATE x_block_inventory SET i_item=x'0400FF' WHERE i_slot=4");
            assertThrows(SQLException.class, () -> SqlQuantumDisplay.execute(db, "x_", same));
        }
    }
}
