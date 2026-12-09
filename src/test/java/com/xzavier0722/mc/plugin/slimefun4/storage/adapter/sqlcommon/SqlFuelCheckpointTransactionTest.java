package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch.*;
import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

class SqlFuelCheckpointTransactionTest {
    private static final String LOC = SqlMigrationFixtures.SOURCE;
    private static final String CHUNK = SqlMigrationFixtures.CHUNK;
    private static final String ID = SqlMigrationFixtures.ID;
    private static final String PREFIX = "fuel_";
    private static final byte[] PRODUCT = {'S', 'F', '2', 0, 5, 6, 7};

    @TempDir
    Path directory;

    @Test
    void checkpointCompletionAndExactRetryPreserveOtherRowsAcrossReopen() throws Exception {
        Path file = directory.resolve("complete.db");
        FuelCheckpointBatch batch;
        Map<String, String> committed;
        try (var db = open(file)) {
            batch = provision(db);
            assertEquals(SqlFuelCheckpointTransaction.Result.COMMITTED,
                    SqlFuelCheckpointTransaction.execute(db, PREFIX, batch));
            assertTrue(db.getAutoCommit());
            assertEquals(2, SqlMigrationFixtures.count(db, PREFIX + "block_record"));
            assertArrayEquals(PRODUCT, inventory(db).get(24));
            assertFalse(inventory(db).containsKey(0));
            assertArrayEquals(new byte[0], inventory(db).get(8));
            assertArrayEquals(batch.before().inventory().get(17), inventory(db).get(17));
            assertEquals(SqlMigrationFixtures.plan().sourceData().get("opaque:key"), value(db, "opaque:key"));
            assertNull(value(db, CHECKPOINT));
            assertNull(value(db, OPERATION));
            assertEquals("rev-2", value(db, REVISION));
            assertEquals("900", value(db, CHARGE));
            committed = SqlMigrationFixtures.dump(db, PREFIX);
        }
        try (var reopened = open(file)) {
            assertEquals(SqlFuelCheckpointTransaction.Result.ALREADY_COMMITTED,
                    SqlFuelCheckpointTransaction.execute(reopened, PREFIX, batch));
            assertEquals(committed, SqlMigrationFixtures.dump(reopened, PREFIX));
        }
    }

    @Test
    void failureAfterMetadataMutationRollsBackInventoryAndAllCheckpointFields() throws Exception {
        try (var db = open(directory.resolve("rollback.db"))) {
            var batch = provision(db);
            var before = SqlMigrationFixtures.dump(db, PREFIX);
            try (var statement = db.createStatement()) {
                statement.execute("CREATE TRIGGER refuse_product BEFORE INSERT ON " + PREFIX
                        + "block_inventory WHEN NEW.i_slot=24 BEGIN SELECT RAISE(ABORT, 'injected failure'); END");
            }
            assertThrows(SQLException.class, () -> SqlFuelCheckpointTransaction.execute(db, PREFIX, batch));
            assertTrue(db.getAutoCommit());
            assertEquals(before, SqlMigrationFixtures.dump(db, PREFIX));
            assertEquals("checkpoint-old", value(db, CHECKPOINT));
            try (var statement = db.createStatement()) {
                statement.execute("DROP TRIGGER refuse_product");
            }
            assertEquals(SqlFuelCheckpointTransaction.Result.COMMITTED,
                    SqlFuelCheckpointTransaction.execute(db, PREFIX, batch));
        }
    }

    @Test
    void lostCommitAcknowledgementRetriesOnlyTheIdenticalState() throws Exception {
        try (var db = open(directory.resolve("lost-ack.db"))) {
            var batch = provision(db);
            Connection uncertain = (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                        if (method.getName().equals("commit")) {
                            db.commit();
                            throw new SQLException("injected lost acknowledgement");
                        }
                        try {
                            return method.invoke(db, args);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                    });
            assertThrows(SQLException.class, () -> SqlFuelCheckpointTransaction.execute(uncertain, PREFIX, batch));
            var committed = SqlMigrationFixtures.dump(db, PREFIX);
            assertEquals(SqlFuelCheckpointTransaction.Result.ALREADY_COMMITTED,
                    SqlFuelCheckpointTransaction.execute(db, PREFIX, batch));
            assertEquals(committed, SqlMigrationFixtures.dump(db, PREFIX));
            SqlMigrationFixtures.execute(db, "UPDATE " + PREFIX
                    + "block_data SET data_val=? WHERE loc=? AND data_key=?", "rev-3", LOC, REVISION);
            var advanced = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(SQLException.class, () -> SqlFuelCheckpointTransaction.execute(db, PREFIX, batch));
            assertEquals(advanced, SqlMigrationFixtures.dump(db, PREFIX));
        }
    }

    @Test
    void sameCoordinateReplacementAndChangedInventoryAreNeverOverwritten() throws Exception {
        try (var db = open(directory.resolve("stale.db"))) {
            var batch = provision(db);
            SqlMigrationFixtures.execute(db, "UPDATE " + PREFIX
                    + "block_data SET data_val=? WHERE loc=? AND data_key=?", "replacement-generation", LOC, GENERATION);
            var replacement = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(SQLException.class, () -> SqlFuelCheckpointTransaction.execute(db, PREFIX, batch));
            assertEquals(replacement, SqlMigrationFixtures.dump(db, PREFIX));
            SqlMigrationFixtures.execute(db, "UPDATE " + PREFIX
                    + "block_data SET data_val=? WHERE loc=? AND data_key=?", "generation-1", LOC, GENERATION);
            SqlMigrationFixtures.execute(db, "UPDATE " + PREFIX
                    + "block_inventory SET i_item=? WHERE loc=? AND i_slot=?", "new live bytes", LOC, "17");
            var changed = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(SQLException.class, () -> SqlFuelCheckpointTransaction.execute(db, PREFIX, batch));
            assertEquals(changed, SqlMigrationFixtures.dump(db, PREFIX));
        }
    }

    @Test
    void plansAreDetachedAndRefuseUnprovisionedOrInconsistentStates() throws Exception {
        try (var db = open(directory.resolve("plan.db"))) {
            var batch = provision(db);
            byte[] copy = batch.after().inventory().get(24);
            copy[0] = 0;
            assertArrayEquals(PRODUCT, batch.after().inventory().get(24));
            assertThrows(IllegalArgumentException.class,
                    () -> new FuelCheckpointBatch.State(Map.of(CHARGE, "0"), Map.of()));
            var missing = new HashMap<>(batch.before().data());
            missing.remove(CHECKPOINT);
            assertThrows(IllegalArgumentException.class, () -> new FuelCheckpointBatch.State(missing, Map.of()));
            assertThrows(IllegalArgumentException.class,
                    () -> new FuelCheckpointBatch(LOC, CHUNK, ID, batch.before(), batch.before()));
            var changed = new HashMap<>(batch.after().data());
            changed.put(GENERATION, "other");
            assertThrows(IllegalArgumentException.class, () -> new FuelCheckpointBatch(
                    LOC, CHUNK, ID, batch.before(), new FuelCheckpointBatch.State(changed, batch.after().inventory())));
            assertThrows(IllegalArgumentException.class, () -> new FuelCheckpointBatch(
                    LOC, CHUNK, ID, batch.before(), new FuelCheckpointBatch.State(
                            batch.after().data(), Map.of(24, new byte[] {1, 2, 3}))));
            var original = SqlMigrationFixtures.dump(db, PREFIX);
            db.setAutoCommit(false);
            assertThrows(SQLException.class, () -> SqlFuelCheckpointTransaction.execute(db, PREFIX, batch));
            assertFalse(db.getAutoCommit());
            db.rollback();
            db.setAutoCommit(true);
            assertEquals(original, SqlMigrationFixtures.dump(db, PREFIX));
        }
    }

    @TestFactory
    Stream<DynamicTest> explicitlyConfiguredExternalDatabasesUseExactFuelCheckpointContract() {
        return Stream.of("MYSQL", "POSTGRES")
                .filter(name -> System.getenv("LEGACY_MIGRATION_" + name + "_URL") != null)
                .map(name -> DynamicTest.dynamicTest(name + " fuel checkpoint rollback and exact replay", () -> {
                    String env = "LEGACY_MIGRATION_" + name;
                    String prefix = "fuel_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "_";
                    try (var db = DriverManager.getConnection(
                            System.getenv(env + "_URL"), System.getenv(env + "_USER"), System.getenv(env + "_PASSWORD"))) {
                        db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
                        try {
                            var batch = provision(db, prefix);
                            var original = SqlMigrationFixtures.dump(db, prefix);

                            // Reject an inexact parent even on a case-insensitive database.
                            var wrongOwner = new FuelCheckpointBatch(
                                    LOC.toUpperCase(java.util.Locale.ROOT), CHUNK, ID, batch.before(), batch.after());
                            assertThrows(SQLException.class,
                                    () -> SqlFuelCheckpointTransaction.execute(db, prefix, wrongOwner));
                            assertEquals(original, SqlMigrationFixtures.dump(db, prefix));

                            // Force failure after the actual product INSERT, not before it.
                            assertThrows(SQLException.class, () -> SqlFuelCheckpointTransaction.execute(
                                    failAfterProductInsert(db, prefix), prefix, batch));
                            assertTrue(db.getAutoCommit());
                            assertEquals(original, SqlMigrationFixtures.dump(db, prefix));

                            if ("MYSQL".equals(name)) {
                                var oversized = new HashMap<>(batch.before().data());
                                oversized.put(REVISION, "oversize-test");
                                oversized.put(CHECKPOINT, "x".repeat(65_536));
                                var tooLarge = new FuelCheckpointBatch(LOC, CHUNK, ID, batch.before(),
                                        new FuelCheckpointBatch.State(oversized, batch.before().inventory()));
                                assertThrows(SQLException.class,
                                        () -> SqlFuelCheckpointTransaction.execute(db, prefix, tooLarge));
                                assertEquals(original, SqlMigrationFixtures.dump(db, prefix));
                            }

                            assertThrows(SQLException.class, () -> SqlFuelCheckpointTransaction.execute(
                                    loseCommitAcknowledgement(db), prefix, batch));
                            assertTrue(db.getAutoCommit());
                            var committed = SqlMigrationFixtures.dump(db, prefix);
                            assertArrayEquals(PRODUCT, SqlMigrationFixtures.inventory(
                                    db, prefix, "block_inventory", LOC).get(24));
                            assertEquals(SqlFuelCheckpointTransaction.Result.ALREADY_COMMITTED,
                                    SqlFuelCheckpointTransaction.execute(db, prefix, batch));
                            assertEquals(committed, SqlMigrationFixtures.dump(db, prefix));

                            SqlMigrationFixtures.execute(db, "UPDATE " + prefix
                                    + "block_data SET data_val=? WHERE loc=? AND data_key=?", "rev-3", LOC, REVISION);
                            var advanced = SqlMigrationFixtures.dump(db, prefix);
                            assertThrows(SQLException.class,
                                    () -> SqlFuelCheckpointTransaction.execute(db, prefix, batch));
                            assertEquals(advanced, SqlMigrationFixtures.dump(db, prefix));
                        } finally {
                            try (var statement = db.createStatement()) {
                                for (String table : SqlMigrationFixtures.TABLES.reversed()) {
                                    statement.execute("DROP TABLE IF EXISTS " + prefix + table);
                                }
                            }
                        }
                    }
                }));
    }

    private static Connection failAfterProductInsert(Connection db, String prefix) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    try {
                        Object result = method.invoke(db, args);
                        if (method.getName().equals("prepareStatement")
                                && ((String) args[0]).startsWith("INSERT INTO " + prefix + "block_inventory")) {
                            var real = (PreparedStatement) result;
                            return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                                    new Class<?>[] {PreparedStatement.class}, (statement, call, parameters) -> {
                                        try {
                                            Object value = call.invoke(real, parameters);
                                            if (call.getName().equals("executeUpdate")) {
                                                throw new SQLException("injected failure after real product insert");
                                            }
                                            return value;
                                        } catch (InvocationTargetException failure) {
                                            throw failure.getCause();
                                        }
                                    });
                        }
                        return result;
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
    }

    private static Connection loseCommitAcknowledgement(Connection db) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    if (method.getName().equals("commit")) {
                        db.commit();
                        throw new SQLException("injected lost acknowledgement after real commit");
                    }
                    try {
                        return method.invoke(db, args);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
    }

    private static FuelCheckpointBatch provision(Connection db) throws SQLException {
        return provision(db, PREFIX);
    }

    private static FuelCheckpointBatch provision(Connection db, String prefix) throws SQLException {
        SqlMigrationFixtures.create(db, prefix);
        Map<String, String> beforeData = Map.of(GENERATION, "generation-1", REVISION, "rev-1", CHARGE, "452",
                OPERATION, "operation-1", CHECKPOINT, "checkpoint-old");
        for (var entry : beforeData.entrySet()) {
            SqlMigrationFixtures.execute(db, "INSERT INTO " + prefix + "block_data VALUES (?,?,?)",
                    LOC, entry.getKey(), entry.getValue());
        }
        Map<Integer, byte[]> before = SqlMigrationFixtures.inventory(db, prefix, "block_inventory", LOC);
        var after = new HashMap<>(before);
        after.remove(0);
        after.put(24, PRODUCT);
        return new FuelCheckpointBatch(LOC, CHUNK, ID,
                new FuelCheckpointBatch.State(beforeData, before),
                new FuelCheckpointBatch.State(
                        Map.of(GENERATION, "generation-1", REVISION, "rev-2", CHARGE, "900"), after));
    }

    private static Map<Integer, byte[]> inventory(Connection db) throws SQLException {
        return SqlMigrationFixtures.inventory(db, PREFIX, "block_inventory", LOC);
    }

    private static String value(Connection db, String key) throws SQLException {
        try (var statement = db.prepareStatement("SELECT data_val FROM " + PREFIX
                + "block_data WHERE loc=? AND data_key=?")) {
            statement.setString(1, LOC);
            statement.setString(2, key);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    private static Connection open(Path path) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + path);
    }
}
