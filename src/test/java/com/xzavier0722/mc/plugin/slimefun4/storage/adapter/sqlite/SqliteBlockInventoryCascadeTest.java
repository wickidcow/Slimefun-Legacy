package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.QueuedWriteTask;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteBlockInventoryCascadeTest {

    @TempDir
    Path tempDir;

    @Test
    void deletingAndRecreatingBlockDoesNotResurrectInventory() throws Exception {
        try (Connection connection = openDatabase("delete-recreate.db")) {
            createBlockStorageSchema(connection);

            String location = "world;10:64:-3";
            insertBlock(connection, location, "world;0:-1", "TEST_MACHINE");
            insertBlockData(connection, location, "owner", "player");
            insertBlockInventory(connection, location, 0, new byte[] {1, 2, 3});

            assertEquals(1, countRows(connection, DataScope.BLOCK_DATA, location));
            assertEquals(1, countRows(connection, DataScope.BLOCK_INVENTORY, location));

            deleteBlock(connection, location);

            assertEquals(0, countRows(connection, DataScope.BLOCK_DATA, location));
            assertEquals(0, countRows(connection, DataScope.BLOCK_INVENTORY, location));

            insertBlock(connection, location, "world;0:-1", "REPLACEMENT_MACHINE");

            assertEquals(0, countRows(connection, DataScope.BLOCK_DATA, location));
            assertEquals(0, countRows(connection, DataScope.BLOCK_INVENTORY, location));
        }
    }

    @Test
    void movingBlockRecordCascadesInventoryWithoutDuplication() throws Exception {
        try (Connection connection = openDatabase("move.db")) {
            createBlockStorageSchema(connection);

            String oldLocation = "world;10:64:-3";
            String newLocation = "world;11:64:-3";
            insertBlock(connection, oldLocation, "world;0:-1", "TEST_MACHINE");
            insertBlockData(connection, oldLocation, "mode", "round-robin");
            insertBlockInventory(connection, oldLocation, 4, new byte[] {4, 5, 6});

            updateBlockLocation(connection, oldLocation, newLocation);

            assertEquals(0, countRows(connection, DataScope.BLOCK_DATA, oldLocation));
            assertEquals(0, countRows(connection, DataScope.BLOCK_INVENTORY, oldLocation));
            assertEquals(1, countRows(connection, DataScope.BLOCK_DATA, newLocation));
            assertEquals(1, countRows(connection, DataScope.BLOCK_INVENTORY, newLocation));
        }
    }

    @Test
    void queuedSameIdReplacementPreservesNewParentAndChildren() throws Exception {
        queuedReplacement("queued-same-id.db", "TEST_MACHINE");
    }

    @Test
    void queuedChangedIdReplacementPreservesNewParentAndChildren() throws Exception {
        queuedReplacement("queued-changed-id.db", "REPLACEMENT_MACHINE");
    }

    private void queuedReplacement(String database, String replacementId) throws Exception {
        String location = "world;10:64:-3";
        String chunk = "world;0:-1";
        byte[] replacementItem = {4, 5, 6};
        try (Connection connection = openDatabase(database)) {
            createBlockStorageSchema(connection);

            var queue = new QueuedWriteTask();
            var create = new RecordKey(DataScope.BLOCK_RECORD);
            var delete = new RecordKey(DataScope.BLOCK_RECORD);
            delete.addCondition(FieldKey.LOCATION, location);
            var metadata = new RecordKey(DataScope.BLOCK_DATA);
            metadata.addCondition(FieldKey.LOCATION, location);
            metadata.addCondition(FieldKey.DATA_KEY, "generation");
            var slot = new RecordKey(DataScope.BLOCK_INVENTORY);
            slot.addCondition(FieldKey.LOCATION, location);
            slot.addCondition(FieldKey.INVENTORY_SLOT, "48");
            var oldOnlySlot = new RecordKey(DataScope.BLOCK_INVENTORY);
            oldOnlySlot.addCondition(FieldKey.LOCATION, location);
            oldOnlySlot.addCondition(FieldKey.INVENTORY_SLOT, "0");

            // Every write is pending before the queue starts. The old implementation
            // moved the replacement parent and children ahead of the deletion.
            queue.queue(
                    create, () -> assertDoesNotThrow(() -> insertBlock(connection, location, chunk, "TEST_MACHINE")));
            queue.queue(
                    metadata,
                    () -> assertDoesNotThrow(() -> insertBlockData(connection, location, "generation", "old")));
            queue.queue(
                    slot,
                    () -> assertDoesNotThrow(() -> insertBlockInventory(connection, location, 48, new byte[] {1})));
            queue.queue(
                    oldOnlySlot,
                    () -> assertDoesNotThrow(() -> insertBlockInventory(connection, location, 0, new byte[] {2})));
            queue.queue(delete, () -> assertDoesNotThrow(() -> deleteBlock(connection, location)));
            queue.queue(
                    create, () -> assertDoesNotThrow(() -> insertBlock(connection, location, chunk, replacementId)));
            queue.queue(
                    metadata,
                    () -> assertDoesNotThrow(() -> insertBlockData(connection, location, "generation", "new")));
            queue.queue(
                    slot,
                    () -> assertDoesNotThrow(() -> insertBlockInventory(connection, location, 48, replacementItem)));

            queue.run();
            queue.getCompletionFuture().join();

            assertEquals(1, countRows(connection, DataScope.BLOCK_RECORD, location));
            assertEquals(1, countRows(connection, DataScope.BLOCK_DATA, location));
            assertEquals(1, countRows(connection, DataScope.BLOCK_INVENTORY, location));

            try (Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery("SELECT " + SqlUtils.mapField(FieldKey.SLIMEFUN_ID)
                            + " FROM " + SqlUtils.mapTable(DataScope.BLOCK_RECORD))) {
                assertTrue(result.next());
                assertEquals(replacementId, result.getString(1));
                assertFalse(result.next());
            }
            try (Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery("SELECT " + SqlUtils.mapField(FieldKey.DATA_VALUE)
                            + " FROM " + SqlUtils.mapTable(DataScope.BLOCK_DATA))) {
                assertTrue(result.next());
                assertEquals("new", result.getString(1));
                assertFalse(result.next());
            }
            try (Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery("SELECT " + SqlUtils.mapField(FieldKey.INVENTORY_SLOT)
                            + ", " + SqlUtils.mapField(FieldKey.INVENTORY_ITEM)
                            + " FROM " + SqlUtils.mapTable(DataScope.BLOCK_INVENTORY))) {
                assertTrue(result.next());
                assertEquals(48, result.getInt(1));
                assertArrayEquals(replacementItem, result.getBytes(2));
                assertFalse(result.next());
            }
            try (Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery("PRAGMA foreign_key_check;")) {
                assertFalse(result.next());
            }
        }
    }

    private Connection openDatabase(String name) throws Exception {
        var config = new SqliteConfig(tempDir.resolve(name).toString(), 1);
        Connection connection = DriverManager.getConnection(config.jdbcUrl());

        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("PRAGMA foreign_keys;")) {
            assertEquals(1, result.getInt(1));
        }

        return connection;
    }

    private static void createBlockStorageSchema(Connection connection) throws Exception {
        for (String sql : captureBlockStorageSchema()) {
            try (Statement statement = connection.createStatement()) {
                statement.execute(sql);
            }
        }
    }

    private static List<String> captureBlockStorageSchema() throws Exception {
        var adapter = new RecordingSqliteAdapter();
        Method method = SqliteAdapter.class.getDeclaredMethod("createBlockStorageTables");
        method.setAccessible(true);
        method.invoke(adapter);
        return adapter.statements;
    }

    private static void insertBlock(Connection connection, String location, String chunk, String slimefunId)
            throws Exception {
        String sql = "INSERT INTO "
                + SqlUtils.mapTable(DataScope.BLOCK_RECORD)
                + " ("
                + SqlUtils.mapField(FieldKey.LOCATION)
                + ", "
                + SqlUtils.mapField(FieldKey.CHUNK)
                + ", "
                + SqlUtils.mapField(FieldKey.SLIMEFUN_ID)
                + ") VALUES (?, ?, ?);";

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, location);
            statement.setString(2, chunk);
            statement.setString(3, slimefunId);
            statement.executeUpdate();
        }
    }

    private static void insertBlockData(Connection connection, String location, String key, String value)
            throws Exception {
        String sql = "INSERT INTO "
                + SqlUtils.mapTable(DataScope.BLOCK_DATA)
                + " ("
                + SqlUtils.mapField(FieldKey.LOCATION)
                + ", "
                + SqlUtils.mapField(FieldKey.DATA_KEY)
                + ", "
                + SqlUtils.mapField(FieldKey.DATA_VALUE)
                + ") VALUES (?, ?, ?);";

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, location);
            statement.setString(2, key);
            statement.setString(3, value);
            statement.executeUpdate();
        }
    }

    private static void insertBlockInventory(Connection connection, String location, int slot, byte[] item)
            throws Exception {
        String sql = "INSERT INTO "
                + SqlUtils.mapTable(DataScope.BLOCK_INVENTORY)
                + " ("
                + SqlUtils.mapField(FieldKey.LOCATION)
                + ", "
                + SqlUtils.mapField(FieldKey.INVENTORY_SLOT)
                + ", "
                + SqlUtils.mapField(FieldKey.INVENTORY_ITEM)
                + ") VALUES (?, ?, ?);";

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, location);
            statement.setInt(2, slot);
            statement.setBytes(3, item);
            statement.executeUpdate();
        }
    }

    private static void deleteBlock(Connection connection, String location) throws Exception {
        String sql = "DELETE FROM "
                + SqlUtils.mapTable(DataScope.BLOCK_RECORD)
                + " WHERE "
                + SqlUtils.mapField(FieldKey.LOCATION)
                + " = ?;";

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, location);
            assertEquals(1, statement.executeUpdate());
        }
    }

    private static void updateBlockLocation(Connection connection, String oldLocation, String newLocation)
            throws Exception {
        String sql = "UPDATE "
                + SqlUtils.mapTable(DataScope.BLOCK_RECORD)
                + " SET "
                + SqlUtils.mapField(FieldKey.LOCATION)
                + " = ? WHERE "
                + SqlUtils.mapField(FieldKey.LOCATION)
                + " = ?;";

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, newLocation);
            statement.setString(2, oldLocation);
            assertEquals(1, statement.executeUpdate());
        }
    }

    private static int countRows(Connection connection, DataScope scope, String location) throws Exception {
        String sql = "SELECT COUNT(*) FROM "
                + SqlUtils.mapTable(scope)
                + " WHERE "
                + SqlUtils.mapField(FieldKey.LOCATION)
                + " = ?;";

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, location);
            try (ResultSet result = statement.executeQuery()) {
                return result.getInt(1);
            }
        }
    }

    private static final class RecordingSqliteAdapter extends SqliteAdapter {
        private final List<String> statements = new ArrayList<>();

        @Override
        public synchronized void executeSql(String sql) {
            statements.add(sql);
        }
    }
}
