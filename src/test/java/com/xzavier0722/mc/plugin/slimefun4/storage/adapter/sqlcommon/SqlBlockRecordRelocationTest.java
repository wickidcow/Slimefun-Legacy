package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.OrdinaryRelocationStore.Observation;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.OrdinaryRelocationIntent;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SqlBlockRecordRelocationTest {

    private static final byte[] ITEM = {0, 1, -1, 42};

    @ParameterizedTest
    @ValueSource(strings = {"", "sf_"})
    void relocationCascadesExactChildrenAndSurvivesOldChunkDeletion(String prefix) throws Exception {
        try (var connection = database(prefix)) {
            SqlBlockRecordRelocation.execute(connection, prefix + "block_record", key("old"), record("new", "MACHINE"));
            try (var statement = connection.createStatement()) {
                assertEquals(
                        0, statement.executeUpdate("DELETE FROM " + prefix + "block_record WHERE chunk='oldChunk'"));
                try (var rows = statement.executeQuery("SELECT loc, chunk, sf_id FROM " + prefix + "block_record")) {
                    assertTrue(rows.next());
                    assertEquals("new", rows.getString(1));
                    assertEquals("newChunk", rows.getString(2));
                    assertEquals("MACHINE", rows.getString(3));
                    assertFalse(rows.next());
                }
            }
            assertChildren(connection, prefix, "new");
        }
    }

    @Test
    void missingOrWrongSourceNeverCreatesDestination() throws Exception {
        try (var connection = database("")) {
            assertThrows(
                    SQLException.class,
                    () -> SqlBlockRecordRelocation.execute(
                            connection, "block_record", key("missing"), record("new", "MACHINE")));
            assertThrows(
                    SQLException.class,
                    () -> SqlBlockRecordRelocation.execute(
                            connection, "block_record", key("old"), record("new", "WRONG")));
            assertChildren(connection, "", "old");
            try (var statement = connection.createStatement();
                    var rows = statement.executeQuery("SELECT loc FROM block_record")) {
                assertTrue(rows.next());
                assertEquals("old", rows.getString(1));
                assertFalse(rows.next());
            }
        }
    }

    @Test
    void occupiedDestinationPreservesBothOwners() throws Exception {
        try (var connection = database("");
                var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO block_record VALUES ('new','newChunk','OTHER')");
            statement.executeUpdate("INSERT INTO block_inventory VALUES ('new', 9, X'CAFE')");
            assertThrows(
                    SQLException.class,
                    () -> SqlBlockRecordRelocation.execute(
                            connection, "block_record", key("old"), record("new", "MACHINE")));
            try (var rows = statement.executeQuery("SELECT loc, i_item FROM block_inventory ORDER BY loc")) {
                assertTrue(rows.next());
                assertEquals("new", rows.getString(1));
                assertArrayEquals(new byte[] {(byte) 0xCA, (byte) 0xFE}, rows.getBytes(2));
                assertTrue(rows.next());
                assertEquals("old", rows.getString(1));
                assertArrayEquals(ITEM, rows.getBytes(2));
                assertFalse(rows.next());
            }
        }
    }

    @Test
    void malformedRelocationCannotFallThroughToUpsert() throws Exception {
        try (var connection = database("")) {
            var incomplete = new RecordKey(DataScope.BLOCK_RECORD);
            incomplete.addField(FieldKey.LOCATION);
            incomplete.addCondition(FieldKey.LOCATION, "old");
            assertTrue(SqlBlockRecordRelocation.matches(incomplete));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> SqlBlockRecordRelocation.execute(
                            connection, "block_record", incomplete, record("new", "MACHINE")));
            var broad = key("old");
            broad.addCondition(FieldKey.CHUNK, "oldChunk");
            assertThrows(
                    IllegalArgumentException.class,
                    () -> SqlBlockRecordRelocation.execute(
                            connection, "block_record", broad, record("new", "MACHINE")));
            assertFalse(SqlBlockRecordRelocation.matches(new RecordKey(DataScope.BLOCK_RECORD)));
            assertChildren(connection, "", "old");
        }
    }

    @Test
    void missingCascadesRollBackParentMoveAndKeepChildren() throws Exception {
        try (var connection = database("");
                var statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys=OFF");
            assertThrows(
                    SQLException.class,
                    () -> SqlBlockRecordRelocation.execute(
                            connection, "block_record", key("old"), record("new", "MACHINE")));
            assertSourcePreserved(connection);
            assertTrue(connection.getAutoCommit());
        }
    }

    @Test
    void corruptDestinationReadbackRollsBackEntireMove() throws Exception {
        try (var connection = database("");
                var statement = connection.createStatement()) {
            statement.execute("CREATE TRIGGER corrupt AFTER UPDATE ON block_record BEGIN "
                    + "UPDATE block_inventory SET i_item=X'BAD0' WHERE loc=NEW.loc; END");
            assertThrows(
                    SQLException.class,
                    () -> SqlBlockRecordRelocation.execute(
                            connection, "block_record", key("old"), record("new", "MACHINE")));
            assertSourcePreserved(connection);
            assertTrue(connection.getAutoCommit());
        }
    }

    @Test
    void orphanDestinationIsNotAbsorbedIntoRelocatedInventory() throws Exception {
        try (var connection = database("");
                var statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys=OFF");
            statement.executeUpdate("INSERT INTO block_inventory VALUES ('new', 9, X'CAFE')");
            assertThrows(
                    SQLException.class,
                    () -> SqlBlockRecordRelocation.execute(
                            connection, "block_record", key("old"), record("new", "MACHINE")));
            try (var rows = statement.executeQuery("SELECT loc, i_item FROM block_inventory ORDER BY loc")) {
                assertTrue(rows.next());
                assertEquals("new", rows.getString(1));
                assertArrayEquals(new byte[] {(byte) 0xCA, (byte) 0xFE}, rows.getBytes(2));
                assertTrue(rows.next());
                assertEquals("old", rows.getString(1));
                assertArrayEquals(ITEM, rows.getBytes(2));
                assertFalse(rows.next());
            }
            try (var rows = statement.executeQuery("SELECT loc FROM block_record")) {
                assertTrue(rows.next());
                assertEquals("old", rows.getString(1));
                assertFalse(rows.next());
            }
            assertTrue(connection.getAutoCommit());
        }
    }

    @Test
    void doesNotCommitCallerOwnedTransaction() throws Exception {
        try (var connection = database("")) {
            connection.setAutoCommit(false);
            assertThrows(
                    SQLException.class,
                    () -> SqlBlockRecordRelocation.execute(
                            connection, "block_record", key("old"), record("new", "MACHINE")));
            assertFalse(connection.getAutoCommit());
            connection.rollback();
            connection.setAutoCommit(true);
            assertSourcePreserved(connection);
        }
    }

    @Test
    void fractionalInventorySlotIsNotSilentlyTruncated() throws Exception {
        try (var connection = database("");
                var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO block_inventory VALUES ('old', 4.5, X'CAFE')");
            assertThrows(
                    SQLException.class,
                    () -> SqlBlockRecordRelocation.execute(
                            connection, "block_record", key("old"), record("new", "MACHINE")));
            try (var rows = statement.executeQuery("SELECT i_slot, i_item FROM block_inventory ORDER BY i_slot")) {
                assertTrue(rows.next());
                assertEquals("4", rows.getString(1));
                assertArrayEquals(ITEM, rows.getBytes(2));
                assertTrue(rows.next());
                assertEquals("4.5", rows.getString(1));
                assertArrayEquals(new byte[] {(byte) 0xCA, (byte) 0xFE}, rows.getBytes(2));
                assertFalse(rows.next());
            }
            try (var rows = statement.executeQuery("SELECT loc FROM block_record")) {
                assertTrue(rows.next());
                assertEquals("old", rows.getString(1));
                assertFalse(rows.next());
            }
        }
    }

    @Test
    void exactStagedIntentRelocatesOnlyOnce() throws Exception {
        try (var connection = database("")) {
            var intent = stagedIntent("oldChunk", ITEM);
            SqlVerifiedBlockRelocation.execute(connection, "block_record", intent);
            assertChildren(connection, "", "new");
            assertThrows(
                    SQLException.class, () -> SqlVerifiedBlockRelocation.execute(connection, "block_record", intent));
            assertChildren(connection, "", "new");
        }
    }

    @Test
    void staleStagedChunkOrInventoryNeverMovesSource() throws Exception {
        try (var connection = database("")) {
            assertThrows(
                    SQLException.class,
                    () -> SqlVerifiedBlockRelocation.execute(
                            connection, "block_record", stagedIntent("wrongChunk", ITEM)));
            assertThrows(
                    SQLException.class,
                    () -> SqlVerifiedBlockRelocation.execute(
                            connection, "block_record", stagedIntent("oldChunk", new byte[] {42})));
            assertSourcePreserved(connection);
        }
    }

    @Test
    void changedMetadataAfterStagingIsPreservedAtSource() throws Exception {
        try (var connection = database("");
                var statement = connection.createStatement()) {
            var intent = stagedIntent("oldChunk", ITEM);
            statement.executeUpdate("UPDATE block_data SET data_val='changed' WHERE loc='old'");
            assertThrows(
                    SQLException.class, () -> SqlVerifiedBlockRelocation.execute(connection, "block_record", intent));
            try (var rows = statement.executeQuery("SELECT loc, data_val FROM block_data")) {
                assertTrue(rows.next());
                assertEquals("old", rows.getString(1));
                assertEquals("changed", rows.getString(2));
                assertFalse(rows.next());
            }
            try (var rows = statement.executeQuery("SELECT loc, i_item FROM block_inventory")) {
                assertTrue(rows.next());
                assertEquals("old", rows.getString(1));
                assertArrayEquals(ITEM, rows.getBytes(2));
                assertFalse(rows.next());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "sf_"})
    void captureAndReadbackDistinguishSourceAndTargetWithoutReplay(String prefix) throws Exception {
        try (var connection = database(prefix)) {
            String table = prefix + "block_record";
            var operation = UUID.randomUUID();
            var intent = SqlVerifiedBlockRelocation.capture(
                    connection, table, operation, "old", "new", "oldChunk", "newChunk", "MACHINE");
            assertEquals(operation, intent.id());
            assertTrue(intent.matchesChildren(Map.of("owner", "owner"), Map.of(4, ITEM)));
            assertEquals(Observation.SOURCE_MATCHES, SqlVerifiedBlockRelocation.inspect(connection, table, intent));
            assertChildren(connection, prefix, "old");
            assertTrue(connection.getAutoCommit());

            SqlVerifiedBlockRelocation.execute(connection, table, intent);
            assertEquals(Observation.TARGET_MATCHES, SqlVerifiedBlockRelocation.inspect(connection, table, intent));
            assertChildren(connection, prefix, "new");
            assertTrue(connection.getAutoCommit());

            assertThrows(SQLException.class, () -> SqlVerifiedBlockRelocation.execute(connection, table, intent));
            assertEquals(Observation.TARGET_MATCHES, SqlVerifiedBlockRelocation.inspect(connection, table, intent));
            assertChildren(connection, prefix, "new");
        }
    }

    @Test
    void recoveryConflictsNeverModifyOccupiedOrChangedOwners() throws Exception {
        try (var connection = database("");
                var statement = connection.createStatement()) {
            var intent = stagedIntent("oldChunk", ITEM);
            statement.executeUpdate("INSERT INTO block_record VALUES ('new','newChunk','OTHER')");
            assertEquals(Observation.CONFLICT, SqlVerifiedBlockRelocation.inspect(connection, "block_record", intent));
            assertThrows(
                    SQLException.class,
                    () -> SqlVerifiedBlockRelocation.capture(
                            connection,
                            "block_record",
                            UUID.randomUUID(),
                            "old",
                            "new",
                            "oldChunk",
                            "newChunk",
                            "MACHINE"));
            try (var rows = statement.executeQuery("SELECT loc, sf_id FROM block_record ORDER BY loc")) {
                assertTrue(rows.next());
                assertEquals("new", rows.getString(1));
                assertEquals("OTHER", rows.getString(2));
                assertTrue(rows.next());
                assertEquals("old", rows.getString(1));
                assertEquals("MACHINE", rows.getString(2));
                assertFalse(rows.next());
            }
            statement.executeUpdate("DELETE FROM block_record WHERE loc='new'");
            statement.executeUpdate("UPDATE block_inventory SET i_item=X'CAFE' WHERE loc='old'");
            assertEquals(Observation.CONFLICT, SqlVerifiedBlockRelocation.inspect(connection, "block_record", intent));
            try (var rows = statement.executeQuery("SELECT loc, i_item FROM block_inventory")) {
                assertTrue(rows.next());
                assertEquals("old", rows.getString(1));
                assertArrayEquals(new byte[] {(byte) 0xCA, (byte) 0xFE}, rows.getBytes(2));
                assertFalse(rows.next());
            }
            assertTrue(connection.getAutoCommit());
        }
    }

    @Test
    void orphanDestinationAndMissingEndpointsRemainConflicts() throws Exception {
        try (var connection = database("");
                var statement = connection.createStatement()) {
            var intent = stagedIntent("oldChunk", ITEM);
            statement.execute("PRAGMA foreign_keys=OFF");
            statement.executeUpdate("INSERT INTO block_inventory VALUES ('new',9,X'CAFE')");
            assertEquals(Observation.CONFLICT, SqlVerifiedBlockRelocation.inspect(connection, "block_record", intent));
            statement.executeUpdate("DELETE FROM block_inventory");
            statement.executeUpdate("DELETE FROM block_data");
            statement.executeUpdate("DELETE FROM block_record");
            assertEquals(Observation.CONFLICT, SqlVerifiedBlockRelocation.inspect(connection, "block_record", intent));
            try (var rows = statement.executeQuery("SELECT loc FROM block_record")) {
                assertFalse(rows.next());
            }
            assertTrue(connection.getAutoCommit());
        }
    }

    @Test
    void observationDoesNotTouchCallerTransaction() throws Exception {
        try (var connection = database("");
                var statement = connection.createStatement()) {
            var intent = stagedIntent("oldChunk", ITEM);
            connection.setAutoCommit(false);
            statement.executeUpdate("UPDATE block_data SET data_val='uncommitted'");
            assertThrows(
                    SQLException.class, () -> SqlVerifiedBlockRelocation.inspect(connection, "block_record", intent));
            assertThrows(
                    SQLException.class,
                    () -> SqlVerifiedBlockRelocation.capture(
                            connection,
                            "block_record",
                            UUID.randomUUID(),
                            "old",
                            "new",
                            "oldChunk",
                            "newChunk",
                            "MACHINE"));
            assertFalse(connection.getAutoCommit());
            connection.rollback();
            connection.setAutoCommit(true);
            assertSourcePreserved(connection);
        }
    }

    private static OrdinaryRelocationIntent stagedIntent(String chunk, byte[] item) {
        return OrdinaryRelocationIntent.capture(
                UUID.randomUUID(),
                "old",
                "new",
                chunk,
                "newChunk",
                "MACHINE",
                Map.of("owner", "owner"),
                Map.of(4, item));
    }

    private static void assertSourcePreserved(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT loc, chunk, sf_id FROM block_record")) {
            assertTrue(rows.next());
            assertEquals("old", rows.getString(1));
            assertEquals("oldChunk", rows.getString(2));
            assertEquals("MACHINE", rows.getString(3));
            assertFalse(rows.next());
        }
        assertChildren(connection, "", "old");
    }

    private static RecordKey key(String source) {
        var key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addField(FieldKey.LOCATION);
        key.addField(FieldKey.CHUNK);
        key.addCondition(FieldKey.LOCATION, source);
        return key;
    }

    private static RecordSet record(String target, String id) {
        var record = new RecordSet();
        record.put(FieldKey.LOCATION, target);
        record.put(FieldKey.CHUNK, "newChunk");
        record.put(FieldKey.SLIMEFUN_ID, id);
        return record;
    }

    private static Connection database(String prefix) throws SQLException {
        var connection = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("CREATE TABLE " + prefix
                    + "block_record (loc TEXT PRIMARY KEY, chunk TEXT NOT NULL, sf_id TEXT NOT NULL)");
            statement.execute(
                    "CREATE TABLE " + prefix
                            + "block_data (loc TEXT REFERENCES " + prefix
                            + "block_record(loc) ON UPDATE CASCADE ON DELETE CASCADE, data_key TEXT NOT NULL, data_val TEXT NOT NULL, PRIMARY KEY (loc, data_key))");
            statement.execute("CREATE TABLE " + prefix
                    + "block_inventory (loc TEXT REFERENCES " + prefix
                    + "block_record(loc) ON UPDATE CASCADE ON DELETE CASCADE, i_slot INTEGER, i_item BLOB)");
            statement.executeUpdate("INSERT INTO " + prefix + "block_record VALUES ('old','oldChunk','MACHINE')");
            statement.executeUpdate("INSERT INTO " + prefix + "block_data VALUES ('old','owner','owner')");
            try (var insert =
                    connection.prepareStatement("INSERT INTO " + prefix + "block_inventory VALUES ('old',4,?)")) {
                insert.setBytes(1, ITEM);
                insert.executeUpdate();
            }
            return connection;
        } catch (SQLException failure) {
            connection.close();
            throw failure;
        }
    }

    private static void assertChildren(Connection connection, String prefix, String location) throws SQLException {
        try (var statement = connection.createStatement()) {
            try (var rows = statement.executeQuery("SELECT loc, data_val FROM " + prefix + "block_data")) {
                assertTrue(rows.next());
                assertEquals(location, rows.getString(1));
                assertEquals("owner", rows.getString(2));
                assertFalse(rows.next());
            }
            try (var rows = statement.executeQuery("SELECT loc, i_slot, i_item FROM " + prefix + "block_inventory")) {
                assertTrue(rows.next());
                assertEquals(location, rows.getString(1));
                assertEquals(4, rows.getInt(2));
                assertArrayEquals(ITEM, rows.getBytes(3));
                assertFalse(rows.next());
            }
            try (var rows = statement.executeQuery("PRAGMA foreign_key_check")) {
                assertFalse(rows.next());
            }
        }
    }
}
