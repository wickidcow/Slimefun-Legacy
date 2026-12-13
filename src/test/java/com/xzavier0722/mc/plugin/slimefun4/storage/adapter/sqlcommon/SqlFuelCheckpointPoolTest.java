package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch.*;
import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

class SqlFuelCheckpointPoolTest {
    private static final String LOC = SqlMigrationFixtures.SOURCE;
    private static final String CHUNK = SqlMigrationFixtures.CHUNK;
    private static final String ID = SqlMigrationFixtures.ID;

    @TempDir
    Path directory;

    @Test
    void sqlitePoolCommitsAndReplaysWithoutChangingOtherConnectionState() throws Exception {
        String url = "jdbc:sqlite:" + directory.resolve("pool.db") + "?foreign_keys=on&journal_mode=WAL";
        try (var pool = pool(url, null, null, "TRANSACTION_SERIALIZABLE", true)) {
            verifyPoolContract(pool, "", Connection.TRANSACTION_SERIALIZABLE);
        }
    }

    @Test
    void failedSqliteCommitRetiresLeaseAndRetainsExactPlan() throws Exception {
        String url = "jdbc:sqlite:" + directory.resolve("pool-rollback.db") + "?foreign_keys=on&journal_mode=WAL";
        try (var pool = pool(url, null, null, "TRANSACTION_SERIALIZABLE", true)) {
            FuelCheckpointBatch plan;
            Map<String, String> before;
            Object oldPhysical;
            try (var connection = pool.getConnection()) {
                SqlMigrationFixtures.create(connection, "");
                plan = plan(connection, "");
                before = SqlMigrationFixtures.dump(connection, "");
                oldPhysical = connection.unwrap(org.sqlite.SQLiteConnection.class);
                try (var statement = connection.createStatement()) {
                    statement.execute("CREATE TRIGGER refuse_revision BEFORE INSERT ON block_data"
                            + " WHEN NEW.data_key='native-fuel-revision'"
                            + " BEGIN SELECT RAISE(ABORT, 'injected failure'); END");
                }
            }
            assertThrows(IllegalStateException.class, () -> SqlFuelCheckpointStore.commit(pool, "", plan));
            try (var connection = pool.getConnection()) {
                assertNotSame(oldPhysical, connection.unwrap(org.sqlite.SQLiteConnection.class),
                        "A failed lease must not be returned for unrelated storage work");
                assertTrue(connection.getAutoCommit());
                assertEquals(Connection.TRANSACTION_SERIALIZABLE, connection.getTransactionIsolation());
                assertEquals(before, SqlMigrationFixtures.dump(connection, ""));
                try (var statement = connection.createStatement()) {
                    statement.execute("DROP TRIGGER refuse_revision");
                }
            }
            assertEquals(CommitResult.COMMITTED, SqlFuelCheckpointStore.commit(pool, "", plan));
            assertEquals(CommitResult.ALREADY_COMMITTED, SqlFuelCheckpointStore.commit(pool, "", plan));
        }
    }

    @Test
    void callerOwnedTransactionConfigurationFailsBeforeMutatingDatabase() throws Exception {
        String url = "jdbc:sqlite:" + directory.resolve("pool-autocommit.db") + "?foreign_keys=on&journal_mode=WAL";
        FuelCheckpointBatch plan;
        Map<String, String> before;
        try (var connection = DriverManager.getConnection(url)) {
            SqlMigrationFixtures.create(connection, "");
            plan = plan(connection, "");
            before = SqlMigrationFixtures.dump(connection, "");
        }
        try (var pool = pool(url, null, null, "TRANSACTION_SERIALIZABLE", false)) {
            assertThrows(IllegalStateException.class, () -> SqlFuelCheckpointStore.commit(pool, "", plan));
        }
        try (var connection = DriverManager.getConnection(url)) {
            assertEquals(before, SqlMigrationFixtures.dump(connection, ""));
        }
    }

    @Test
    void readRejectsPartialTrackingAndInexactReservedKeyWithoutChangingRows() throws Exception {
        String url = "jdbc:sqlite:" + directory.resolve("pool-read.db") + "?foreign_keys=on&journal_mode=WAL";
        try (var pool = pool(url, null, null, "TRANSACTION_SERIALIZABLE", true)) {
            Map<String, String> before;
            try (var connection = pool.getConnection()) {
                SqlMigrationFixtures.create(connection, "");
                SqlMigrationFixtures.execute(connection, "INSERT INTO block_data VALUES (?,?,?)",
                        LOC, GENERATION, UUID.randomUUID().toString());
                before = SqlMigrationFixtures.dump(connection, "");
            }
            assertThrows(IllegalArgumentException.class, () -> SqlFuelCheckpointStore.read(pool, "", LOC, CHUNK, ID));
            try (var connection = pool.getConnection()) {
                assertEquals(before, SqlMigrationFixtures.dump(connection, ""));
                assertTrue(connection.getAutoCommit());
                SqlMigrationFixtures.execute(connection, "UPDATE block_data SET data_key=? WHERE loc=? AND data_key=?",
                        GENERATION.toUpperCase(java.util.Locale.ROOT), LOC, GENERATION);
                before = SqlMigrationFixtures.dump(connection, "");
            }
            assertThrows(IllegalStateException.class, () -> SqlFuelCheckpointStore.read(pool, "", LOC, CHUNK, ID));
            try (var connection = pool.getConnection()) {
                assertEquals(before, SqlMigrationFixtures.dump(connection, ""));
                assertEquals(Connection.TRANSACTION_SERIALIZABLE, connection.getTransactionIsolation());
            }
        }
    }

    @Test
    void unknownTrackingNamespaceRefusesReadAndCommitWithoutChangingRows() throws Exception {
        String url = "jdbc:sqlite:" + directory.resolve("pool-future-key.db") + "?foreign_keys=on&journal_mode=WAL";
        try (var pool = pool(url, null, null, "TRANSACTION_SERIALIZABLE", true)) {
            FuelCheckpointBatch plan;
            Map<String, String> before;
            try (var connection = pool.getConnection()) {
                SqlMigrationFixtures.create(connection, "");
                plan = plan(connection, "");
                SqlMigrationFixtures.execute(connection, "INSERT INTO block_data VALUES (?,?,?)",
                        LOC, "native-fuel-future-format", "unrecognized saved value");
                before = SqlMigrationFixtures.dump(connection, "");
            }
            assertThrows(IllegalStateException.class,
                    () -> SqlFuelCheckpointStore.read(pool, "", LOC, CHUNK, ID));
            assertThrows(IllegalStateException.class, () -> SqlFuelCheckpointStore.commit(pool, "", plan));
            try (var connection = pool.getConnection()) {
                assertEquals(before, SqlMigrationFixtures.dump(connection, ""));
                assertTrue(connection.getAutoCommit());
            }
        }
    }

    @TestFactory
    Stream<DynamicTest> externalPoolsRestoreOriginalIsolationAndRejectStalePlans() {
        return Stream.of("MYSQL", "POSTGRES")
                .filter(name -> System.getenv("LEGACY_MIGRATION_" + name + "_URL") != null)
                .map(name -> DynamicTest.dynamicTest(name + " pooled fuel checkpoint", () -> {
                    String env = "LEGACY_MIGRATION_" + name;
                    String prefix = "fuel_pool_"
                            + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + "_";
                    String isolation = name.equals("MYSQL") ? "TRANSACTION_REPEATABLE_READ" : "TRANSACTION_READ_COMMITTED";
                    int expected = name.equals("MYSQL")
                            ? Connection.TRANSACTION_REPEATABLE_READ
                            : Connection.TRANSACTION_READ_COMMITTED;
                    try (var pool = pool(System.getenv(env + "_URL"), System.getenv(env + "_USER"),
                            System.getenv(env + "_PASSWORD"), isolation, true)) {
                        try {
                            verifyPoolContract(pool, prefix, expected);
                        } finally {
                            try (var connection = pool.getConnection(); var statement = connection.createStatement()) {
                                for (String table : SqlMigrationFixtures.TABLES.reversed()) {
                                    statement.execute("DROP TABLE IF EXISTS " + prefix + table);
                                }
                            }
                        }
                    }
                }));
    }

    private static void verifyPoolContract(HikariDataSource pool, String prefix, int isolation) throws SQLException {
        FuelCheckpointBatch plan;
        try (var connection = pool.getConnection()) {
            SqlMigrationFixtures.create(connection, prefix);
            plan = plan(connection, prefix);
            assertEquals(isolation, connection.getTransactionIsolation());
        }
        State before = SqlFuelCheckpointStore.read(pool, prefix, LOC, CHUNK, ID);
        assertFalse(before.isProvisioned());
        assertTrue(plan.before().matches(before.data(), before.inventory()));
        assertEquals(CommitResult.COMMITTED, SqlFuelCheckpointStore.commit(pool, prefix, plan));
        State observed = SqlFuelCheckpointStore.read(pool, prefix, LOC, CHUNK, ID);
        assertTrue(observed.isProvisioned());
        assertTrue(plan.after().matches(observed.data(), observed.inventory()));
        byte[] copied = observed.inventory().get(17);
        copied[0] ^= 1;
        assertTrue(plan.after().matches(observed.data(), observed.inventory()));
        Map<String, String> committed;
        try (var connection = pool.getConnection()) {
            assertTrue(connection.getAutoCommit());
            assertFalse(connection.isReadOnly());
            assertEquals(isolation, connection.getTransactionIsolation());
            committed = SqlMigrationFixtures.dump(connection, prefix);
        }
        assertEquals(CommitResult.ALREADY_COMMITTED, SqlFuelCheckpointStore.commit(pool, prefix, plan));
        assertThrows(IllegalStateException.class,
                () -> SqlFuelCheckpointStore.read(pool, prefix, LOC, CHUNK, "WRONG_MACHINE"));
        assertThrows(IllegalStateException.class,
                () -> SqlFuelCheckpointStore.read(pool, prefix, LOC, "wrong;0:0", ID));
        FuelCheckpointBatch stale = FuelCheckpointBatch.provisionIdle(
                LOC, CHUNK, ID, Map.of(), plan.before().inventory(), 0L, false, UUID.randomUUID(), UUID.randomUUID());
        assertThrows(IllegalStateException.class, () -> SqlFuelCheckpointStore.commit(pool, prefix, stale));
        try (var connection = pool.getConnection()) {
            assertEquals(committed, SqlMigrationFixtures.dump(connection, prefix));
            assertEquals(isolation, connection.getTransactionIsolation());
            assertTrue(connection.getAutoCommit());
        }
    }

    private static FuelCheckpointBatch plan(Connection connection, String prefix) throws SQLException {
        return FuelCheckpointBatch.provisionIdle(LOC, CHUNK, ID, Map.of(),
                SqlMigrationFixtures.inventory(connection, prefix, "block_inventory", LOC),
                0L, false, UUID.randomUUID(), UUID.randomUUID());
    }

    private static HikariDataSource pool(
            String url, String user, String password, String isolation, boolean autoCommit) {
        var config = new HikariConfig();
        config.setJdbcUrl(url);
        if (user != null) {
            config.setUsername(user);
            config.setPassword(password);
        }
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(0);
        config.setConnectionTimeout(5000L);
        config.setTransactionIsolation(isolation);
        config.setAutoCommit(autoCommit);
        return new HikariDataSource(config);
    }
}
