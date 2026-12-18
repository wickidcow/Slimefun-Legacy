package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.Ie2StorageStore.Snapshot;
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

class SqlIe2StorageTest {
    @TempDir
    Path directory;

    private Connection open() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("store.db"));
    }

    private void seed(String mode) throws SQLException {
        try (var db = open();
                var s = db.createStatement()) {
            try (var r = s.executeQuery("PRAGMA journal_mode=" + mode)) {
                assertTrue(r.next());
                assertTrue(mode.equalsIgnoreCase(r.getString(1)));
            }
            s.execute("CREATE TABLE x_block_record(loc TEXT PRIMARY KEY,chunk TEXT,sf_id TEXT)");
            s.execute("CREATE TABLE x_block_data(loc TEXT,data_key TEXT,data_val TEXT,PRIMARY KEY(loc,data_key))");
            s.execute("CREATE TABLE x_block_inventory(loc TEXT,i_slot INTEGER,i_item BLOB,PRIMARY KEY(loc,i_slot))");
            s.execute("INSERT INTO x_block_record VALUES('w%_;1:2:3','w%_;0:0','IE_STORAGE_UNIT_1')");
            s.execute(
                    "INSERT INTO x_block_data VALUES('w%_;1:2:3','stored_amount','731'),('w%_;1:2:3','void_excess','false'),('w%_;1:2:3','unrelated','kept')");
            s.execute(
                    "INSERT INTO x_block_inventory VALUES('w%_;1:2:3',10,x'0B'),('w%_;1:2:3',13,x'ABCD'),('w%_;1:2:3',16,x'25')");
        }
    }

    private static void verify(Connection db, boolean moved) throws SQLException {
        int total = 0;
        try (var s = db.createStatement();
                var rows = s.executeQuery("SELECT data_key,data_val FROM x_block_data ORDER BY data_key")) {
            assertTrue(rows.next());
            int amount = rows.getInt(2);
            assertEquals(moved ? 715 : 731, amount);
            total += amount;
            assertTrue(rows.next());
            assertEquals("kept", rows.getString(2));
            assertTrue(rows.next());
            assertEquals(Boolean.toString(moved), rows.getString(2));
            assertFalse(rows.next());
        }
        try (var s = db.createStatement();
                var rows = s.executeQuery("SELECT i_slot,i_item FROM x_block_inventory ORDER BY i_slot")) {
            if (!moved) {
                assertTrue(rows.next());
                assertEquals(10, rows.getInt(1));
                total += rows.getBytes(2)[0];
            }
            assertTrue(rows.next());
            assertEquals(13, rows.getInt(1));
            assertArrayEquals(new byte[] {(byte) 0xab, (byte) 0xcd}, rows.getBytes(2));
            assertTrue(rows.next());
            assertEquals(16, rows.getInt(1));
            total += rows.getBytes(2)[0];
            assertFalse(rows.next());
        }
        assertEquals(779, total);
    }

    @ParameterizedTest
    @CsvSource({"WAL,before", "WAL,after", "DELETE,before", "DELETE,after"})
    void crashNeverSplitsLedgerFromInputAndOutput(String mode, String point) throws Exception {
        seed(mode);
        String cp = Stream.of(Ie2CrashProbe.class, Snapshot.class, org.sqlite.JDBC.class, org.slf4j.LoggerFactory.class)
                .map(type -> Path.of(type.getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .getPath())
                        .toString())
                .distinct()
                .collect(Collectors.joining(java.io.File.pathSeparator));
        var log = directory.resolve("child.log");
        var process = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-cp",
                        cp,
                        Ie2CrashProbe.class.getName(),
                        directory.resolve("store.db").toString(),
                        point)
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("SQLite child timed out");
        }
        boolean after = point.equals("after");
        assertEquals(after ? 24 : 23, process.exitValue(), Files.readString(log));
        try (var db = open()) {
            verify(db, after);
            SqlIe2Storage.execute(db, "x_", Ie2CrashProbe.transfer());
            verify(db, true);
        }
    }

    @Test
    void changedOwnerOrSilentSlotCorruptionRollsBack() throws Exception {
        seed("WAL");
        var change = Ie2CrashProbe.transfer();
        change.slots().get(16)[0] = 9;
        assertEquals(64, change.slots().get(16)[0]);
        try (var db = open();
                var s = db.createStatement()) {
            s.execute("UPDATE x_block_record SET sf_id='IE_STORAGE_UNIT_2'");
            assertThrows(SQLException.class, () -> SqlIe2Storage.execute(db, "x_", change));
            verify(db, false);
        }
        try (var db = open();
                var s = db.createStatement()) {
            s.execute("UPDATE x_block_record SET sf_id='IE_STORAGE_UNIT_1'");
            s.execute(
                    "CREATE TRIGGER corrupt AFTER INSERT ON x_block_inventory BEGIN UPDATE x_block_inventory SET i_item=x'01' WHERE i_slot=16; END");
            assertThrows(SQLException.class, () -> SqlIe2Storage.execute(db, "x_", change));
            verify(db, false);
        }
    }

    @Test
    void newStorageCanShareTheExistingMigrationSchema() throws Exception {
        try (var db = open()) {
            SqlMigrationFixtures.create(db, "ie_");
            verifyAlongsideMigratedRows(db, "ie_");
        }
    }

    static void verifyAlongsideMigratedRows(Connection db, String prefix) throws SQLException {
        var before = SqlMigrationFixtures.dump(db, prefix);
        var transfer = Ie2CrashProbe.transfer();
        String loc = "ie2;1:2:3";
        SqlMigrationFixtures.execute(
                db, "INSERT INTO " + prefix + "block_record VALUES(?,?,?)", loc, "ie2;0:0", transfer.id());
        var save = new Snapshot(loc, "ie2;0:0", transfer.id(), transfer.fields(), transfer.slots());
        SqlIe2Storage.execute(db, prefix, save);
        var first = SqlMigrationFixtures.dump(db, prefix);
        assertTrue(first.entrySet().containsAll(before.entrySet()));
        var items = SqlMigrationFixtures.inventory(db, prefix, "block_inventory", loc);
        assertEquals(1, items.size());
        assertArrayEquals(new byte[] {64}, items.get(16));
        SqlIe2Storage.execute(db, prefix, save);
        assertEquals(first, SqlMigrationFixtures.dump(db, prefix));
    }
}
