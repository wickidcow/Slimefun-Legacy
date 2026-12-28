package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageUnitStore.Save;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SqlIe2StorageTest {
    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"4294967312", "16.5", "'16bad'", "NULL"})
    void damagedSlotNumbersCannotAuthorizeAReserveUpdate(String rawSlot) throws Exception {
        seed("WAL");
        var change = Ie2CrashProbe.transfer();
        var withdrawal = new Save(change.location(), change.chunk(), change.id(), change.fields(), Map.of());
        try (var db = open();
                var s = db.createStatement()) {
            s.execute("UPDATE x_block_inventory SET i_slot=" + rawSlot + " WHERE i_slot=16");
            var report = SqlStorageRecovery.inspect(db, "x_", DataType.BLOCK_STORAGE, false);
            assertEquals(1, report.flagged());
            assertTrue(report.examples().getFirst().contains("invalid storage slot number"));
            assertThrows(SQLException.class, () -> SqlStorageUnit.execute(db, "x_", withdrawal));
            try (var rows = s.executeQuery("SELECT data_val FROM x_block_data WHERE data_key='stored_amount'")) {
                assertTrue(rows.next());
                assertEquals("731", rows.getString(1));
            }
            try (var rows = s.executeQuery("SELECT i_item FROM x_block_inventory WHERE i_slot IS " + rawSlot)) {
                assertTrue(rows.next());
                assertArrayEquals(new byte[] {0x25}, rows.getBytes(1));
            }
        }
    }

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
        interrupt(point, "ie2");
        try (var db = open()) {
            verify(db, point.equals("after"));
            SqlStorageUnit.execute(db, "x_", Ie2CrashProbe.transfer());
            verify(db, true);
        }
    }

    private void interrupt(String point, String unit) throws Exception {
        String cp = Stream.of(Ie2CrashProbe.class, Save.class, org.sqlite.JDBC.class, org.slf4j.LoggerFactory.class)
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
                        point,
                        unit)
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("SQLite child timed out");
        }
        boolean after = point.equals("after");
        assertEquals(after ? 24 : 23, process.exitValue(), Files.readString(log));
    }

    @ParameterizedTest
    @CsvSource({"WAL,before", "WAL,after", "DELETE,before", "DELETE,after"})
    void quantumNeverSplitsLongBalanceCapacityAndBuffers(String mode, String point) throws Exception {
        seed(mode);
        try (var db = open();
                var s = db.createStatement()) {
            s.execute("UPDATE x_block_record SET sf_id='NTW_QUANTUM_STORAGE_14'");
            s.execute("UPDATE x_block_inventory SET i_slot=i_slot-9");
            s.execute("UPDATE x_block_data SET data_val='5000000731' WHERE data_key='stored_amount'");
            s.execute("INSERT INTO x_block_data VALUES('w%_;1:2:3','custom_max_amount','6400000000')");
        }
        interrupt(point, "quantum");
        try (var db = open()) {
            verifyQuantum(db, point.equals("after"));
            SqlStorageUnit.execute(db, "x_", Ie2CrashProbe.quantumTransfer());
            verifyQuantum(db, true);
        }
    }

    private static void verifyQuantum(Connection db, boolean moved) throws SQLException {
        try (var s = db.createStatement();
                var rows = s.executeQuery("SELECT data_key,data_val FROM x_block_data ORDER BY data_key")) {
            assertTrue(rows.next());
            assertEquals(moved ? 6600000000L : 6400000000L, rows.getLong(2));
            assertTrue(rows.next());
            long total = rows.getLong(2);
            assertEquals(moved ? 5000000715L : 5000000731L, total);
            assertTrue(rows.next());
            assertEquals("kept", rows.getString(2));
            assertTrue(rows.next());
            assertEquals(Boolean.toString(moved), rows.getString(2));
            assertFalse(rows.next());
            try (var items = db.createStatement();
                    var slots = items.executeQuery("SELECT i_slot,i_item FROM x_block_inventory ORDER BY i_slot")) {
                if (!moved) {
                    assertTrue(slots.next());
                    assertEquals(1, slots.getInt(1));
                    total += slots.getBytes(2)[0];
                }
                assertTrue(slots.next());
                assertEquals(4, slots.getInt(1));
                assertArrayEquals(new byte[] {(byte) 0xab, (byte) 0xcd}, slots.getBytes(2));
                assertTrue(slots.next());
                assertEquals(7, slots.getInt(1));
                assertEquals(5000000779L, total + slots.getBytes(2)[0]);
                assertFalse(slots.next());
            }
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "DELETE FROM x_block_inventory WHERE i_slot=13",
                "UPDATE x_block_inventory SET i_item=x'01' WHERE i_slot=16",
                "UPDATE x_block_record SET sf_id='IE_STORAGE_UNIT_2'",
                "UPDATE x_block_inventory SET i_slot=4294967312 WHERE i_slot=16"
            })
    void reserveOnlyWriteMustPreserveTheTemplateBuffersAndOwner(String corruption) throws Exception {
        seed("WAL");
        var change = Ie2CrashProbe.transfer();
        var withdrawal = new Save(change.location(), change.chunk(), change.id(), change.fields(), Map.of());
        try (var db = open();
                var s = db.createStatement()) {
            s.execute("CREATE TRIGGER corrupt AFTER INSERT ON x_block_data BEGIN " + corruption + "; END");
            assertThrows(SQLException.class, () -> SqlStorageUnit.execute(db, "x_", withdrawal));
            verify(db, false);
            try (var rows = s.executeQuery("SELECT sf_id FROM x_block_record")) {
                assertTrue(rows.next());
                assertEquals("IE_STORAGE_UNIT_1", rows.getString(1));
            }
        }
    }

    @Test
    void unsupportedTiersOrPartialLedgersCannotReachTheWriter() {
        var change = Ie2CrashProbe.quantumTransfer();
        for (String id : java.util.List.of("NTW_QUANTUM_STORAGE_15", "NTW_QUANTUM_STORAGE_00", "IE_STORAGE_UNIT_1")) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new Save(change.location(), change.chunk(), id, change.fields(), change.slots()));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> new Save(
                        change.location(), change.chunk(), change.id(), Map.of("stored_amount", "5"), change.slots()));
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
            assertThrows(SQLException.class, () -> SqlStorageUnit.execute(db, "x_", change));
            verify(db, false);
        }
        try (var db = open();
                var s = db.createStatement()) {
            s.execute("UPDATE x_block_record SET sf_id='IE_STORAGE_UNIT_1'");
            s.execute(
                    "CREATE TRIGGER corrupt AFTER INSERT ON x_block_inventory BEGIN UPDATE x_block_inventory SET i_item=x'01' WHERE i_slot=16; END");
            assertThrows(SQLException.class, () -> SqlStorageUnit.execute(db, "x_", change));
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
        var save = new Save(loc, "ie2;0:0", transfer.id(), transfer.fields(), transfer.slots());
        SqlStorageUnit.execute(db, prefix, save);
        var first = SqlMigrationFixtures.dump(db, prefix);
        assertTrue(first.entrySet().containsAll(before.entrySet()));
        var items = SqlMigrationFixtures.inventory(db, prefix, "block_inventory", loc);
        assertEquals(1, items.size());
        assertArrayEquals(new byte[] {64}, items.get(16));
        SqlStorageUnit.execute(db, prefix, save);
        assertEquals(first, SqlMigrationFixtures.dump(db, prefix));
    }
}
