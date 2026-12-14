package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch.*;
import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch.ChargeChange;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

class SqlNetworkSettlementTransactionTest {
    private static final String SOURCE = SqlMigrationFixtures.SOURCE;
    private static final String CHUNK = SqlMigrationFixtures.CHUNK;
    private static final String ID = SqlMigrationFixtures.ID;
    private static final String FIRST = "unrelated;11:64:-20";
    private static final String SECOND = "second;12:64:-20";
    private static final String PREFIX = "settle_";
    private static final UUID FIRST_GEN = UUID.fromString("9f37f5a7-7459-4fca-9001-c6cb10284017");
    private static final UUID SECOND_GEN = UUID.fromString("29c10d17-a39d-4006-a1cd-d5a683ce5275");

    @TempDir
    Path directory;

    @Test
    void completeSettlementAndExactReopenRetryPreserveAllUnrelatedRows() throws Exception {
        var file = directory.resolve("settled.db");
        NetworkSettlementBatch plan;
        Map<String, String> persisted;
        try (var db = open(file)) {
            plan = fixture(db, PREFIX, false);
            var before = SqlMigrationFixtures.dump(db, PREFIX);
            assertEquals(NetworkSettlementBatch.StoredState.BEFORE,
                    SqlNetworkSettlementTransaction.inspect(db, PREFIX, plan));
            assertEquals(before, SqlMigrationFixtures.dump(db, PREFIX));
            assertEquals(SqlNetworkSettlementTransaction.Result.COMMITTED,
                    SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
            assertTrue(db.getAutoCommit());
            var settled = SqlMigrationFixtures.dump(db, PREFIX);
            assertEquals(NetworkSettlementBatch.StoredState.AFTER,
                    SqlNetworkSettlementTransaction.inspect(db, PREFIX, plan));
            assertEquals(settled, SqlMigrationFixtures.dump(db, PREFIX));
            assertEquals("36", value(db, PREFIX, SOURCE, CHARGE));
            assertEquals("37", value(db, PREFIX, FIRST, CHARGE));
            assertEquals("37", value(db, PREFIX, SECOND, CHARGE));
            assertEquals("rev-2", value(db, PREFIX, SOURCE, REVISION));
            assertEquals("checkpoint-new", value(db, PREFIX, SOURCE, CHECKPOINT));
            assertEquals("KEEP_UNRELATED", value(db, PREFIX, SECOND, "unrelated-key"));
            assertArrayEquals(SqlMigrationFixtures.plan().inventory().get(17),
                    SqlMigrationFixtures.inventory(db, PREFIX, "block_inventory", SOURCE).get(17));
            assertEquals(3, SqlMigrationFixtures.count(db, PREFIX + "block_record"));
            persisted = SqlMigrationFixtures.dump(db, PREFIX);
        }
        try (var reopened = open(file)) {
            assertEquals(NetworkSettlementBatch.StoredState.AFTER,
                    SqlNetworkSettlementTransaction.inspect(reopened, PREFIX, plan));
            assertEquals(SqlNetworkSettlementTransaction.Result.ALREADY_COMMITTED,
                    SqlNetworkSettlementTransaction.execute(reopened, PREFIX, plan));
            assertEquals(persisted, SqlMigrationFixtures.dump(reopened, PREFIX));
        }
    }

    @Test
    void failureAfterFuelAndFirstReceiverWriteRollsBackEveryChangedRow() throws Exception {
        try (var db = open(directory.resolve("rollback.db"))) {
            var plan = fixture(db, PREFIX, false);
            var before = SqlMigrationFixtures.dump(db, PREFIX);
            try (var statement = db.createStatement()) {
                statement.execute("CREATE TRIGGER reject_second BEFORE UPDATE OF data_val ON " + PREFIX
                        + "block_data WHEN NEW.loc='" + SECOND + "' AND NEW.data_key='energy-charge'"
                        + " BEGIN SELECT RAISE(ABORT, 'injected receiver failure'); END");
            }
            assertThrows(SQLException.class,
                    () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
            assertTrue(db.getAutoCommit());
            assertEquals(before, SqlMigrationFixtures.dump(db, PREFIX));
            try (var statement = db.createStatement()) {
                statement.execute("DROP TRIGGER reject_second");
            }
            assertEquals(SqlNetworkSettlementTransaction.Result.COMMITTED,
                    SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
        }
    }

    @Test
    void lostCommitAcknowledgementCannotRecreditOrReplayFuel() throws Exception {
        try (var db = open(directory.resolve("lost-ack.db"))) {
            var plan = fixture(db, PREFIX, false);
            assertThrows(SQLException.class,
                    () -> SqlNetworkSettlementTransaction.execute(lostAcknowledgement(db), PREFIX, plan));
            assertTrue(db.getAutoCommit());
            var committed = SqlMigrationFixtures.dump(db, PREFIX);
            assertEquals(SqlNetworkSettlementTransaction.Result.ALREADY_COMMITTED,
                    SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
            assertEquals(committed, SqlMigrationFixtures.dump(db, PREFIX));
        }
    }

    @Test
    void changedParticipantGenerationOrParentRefusesBeforeAnyFuelMutation() throws Exception {
        try (var db = open(directory.resolve("stale-generation.db"))) {
            var plan = fixture(db, PREFIX, false);
            SqlMigrationFixtures.execute(db,
                    "UPDATE " + PREFIX + "block_data SET data_val=? WHERE loc=? AND data_key=?",
                    UUID.randomUUID().toString(), FIRST, NetworkSettlementBatch.ACCOUNT_GENERATION);
            var replaced = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
            assertEquals(replaced, SqlMigrationFixtures.dump(db, PREFIX));

            SqlMigrationFixtures.execute(db,
                    "UPDATE " + PREFIX + "block_data SET data_val=? WHERE loc=? AND data_key=?",
                    FIRST_GEN.toString(), FIRST, NetworkSettlementBatch.ACCOUNT_GENERATION);
            SqlMigrationFixtures.execute(db,
                    "UPDATE " + PREFIX + "block_record SET sf_id=? WHERE loc=?", "DIFFERENT_OWNER", SECOND);
            var wrongParent = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
            assertEquals(wrongParent, SqlMigrationFixtures.dump(db, PREFIX));
        }
    }

    @Test
    void mixedOldAndNewStoredRowsNeverCountAsACompleteLostAckReplay() throws Exception {
        try (var db = open(directory.resolve("mixed.db"))) {
            var plan = fixture(db, PREFIX, false);
            SqlMigrationFixtures.execute(db,
                    "UPDATE " + PREFIX + "block_data SET data_val=? WHERE loc=? AND data_key=?",
                    "37", FIRST, CHARGE);
            var partiallyModified = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.inspect(db, PREFIX, plan));
            assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
            assertEquals(partiallyModified, SqlMigrationFixtures.dump(db, PREFIX));
            assertEquals("73", value(db, PREFIX, SOURCE, CHARGE));
            assertEquals("rev-1", value(db, PREFIX, SOURCE, REVISION));
        }
    }

    @Test
    void missingOrAliasedGenerationCannotSilentlyProvisionAnExistingConsumer() throws Exception {
        try (var db = open(directory.resolve("unprovisioned.db"))) {
            var plan = fixture(db, PREFIX, false);
            SqlMigrationFixtures.execute(db,
                    "DELETE FROM " + PREFIX + "block_data WHERE loc=? AND data_key=?",
                    FIRST, NetworkSettlementBatch.ACCOUNT_GENERATION);
            var unprovisioned = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
            assertEquals(unprovisioned, SqlMigrationFixtures.dump(db, PREFIX));
            SqlMigrationFixtures.execute(db,
                    "INSERT INTO " + PREFIX + "block_data VALUES (?,?,?)",
                    FIRST, "ENERGY-SETTLEMENT-GENERATION", FIRST_GEN.toString());
            var aliased = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
            assertEquals(aliased, SqlMigrationFixtures.dump(db, PREFIX));
        }
    }

    @Test
    void unknownNetworkAccountNamespaceRefusesReadCommitAndReplayWithoutChangingRows() throws Exception {
        try (var db = open(directory.resolve("future-network-account.db"))) {
            var plan = fixture(db, PREFIX, false);
            for (String key : List.of(
                    "energy-settlement-revision",
                    "energy-settlement-checkpoint",
                    "energy-settlement-generation-v2",
                    " ENERGY-SETTLEMENT-FUTURE ",
                    " ENERGY-SETTLEMENT-GENERATION ")) {
                SqlMigrationFixtures.execute(db, "INSERT INTO " + PREFIX + "block_data VALUES (?,?,?)",
                        SECOND, key, "opaque-future-value");
                var quarantined = SqlMigrationFixtures.dump(db, PREFIX);
                assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.inspect(db, PREFIX, plan));
                assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
                assertEquals(quarantined, SqlMigrationFixtures.dump(db, PREFIX));
                SqlMigrationFixtures.execute(db,
                        "DELETE FROM " + PREFIX + "block_data WHERE loc=? AND data_key=?", SECOND, key);
            }
            assertEquals(NetworkSettlementBatch.StoredState.BEFORE,
                    SqlNetworkSettlementTransaction.inspect(db, PREFIX, plan));
            assertEquals(SqlNetworkSettlementTransaction.Result.COMMITTED,
                    SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
            var committed = SqlMigrationFixtures.dump(db, PREFIX);
            assertEquals(NetworkSettlementBatch.StoredState.AFTER,
                    SqlNetworkSettlementTransaction.inspect(db, PREFIX, plan));
            for (String key : List.of("energy-settlement-revision", " ENERGY-SETTLEMENT-FUTURE ")) {
                SqlMigrationFixtures.execute(db, "INSERT INTO " + PREFIX + "block_data VALUES (?,?,?)",
                        FIRST, key, "opaque-new-owner");
                var ambiguous = SqlMigrationFixtures.dump(db, PREFIX);
                assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.inspect(db, PREFIX, plan));
                assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
                assertEquals(ambiguous, SqlMigrationFixtures.dump(db, PREFIX));
                SqlMigrationFixtures.execute(db,
                        "DELETE FROM " + PREFIX + "block_data WHERE loc=? AND data_key=?", FIRST, key);
            }
            assertEquals(committed, SqlMigrationFixtures.dump(db, PREFIX));
            assertEquals(SqlNetworkSettlementTransaction.Result.ALREADY_COMMITTED,
                    SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
        }
    }

    @Test
    void trackedFuelParticipantRefusesChargeOnlySettlementAndReplay() throws Exception {
        try (var db = open(directory.resolve("tracked-participant.db"))) {
            var plan = fixture(db, PREFIX, false);
            for (String key : List.of(GENERATION, REVISION, OPERATION, CHECKPOINT,
                    " NATIVE-FUEL-FUTURE ", "native-fuel-unknown")) {
                SqlMigrationFixtures.execute(db,
                        "INSERT INTO " + PREFIX + "block_data VALUES (?,?,?)",
                        SECOND, key, "retained");
                var tracked = SqlMigrationFixtures.dump(db, PREFIX);
                assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.inspect(db, PREFIX, plan));
                assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
                assertEquals(tracked, SqlMigrationFixtures.dump(db, PREFIX));
                SqlMigrationFixtures.execute(db,
                        "DELETE FROM " + PREFIX + "block_data WHERE loc=? AND data_key=?",
                        SECOND, key);
            }
            assertEquals(NetworkSettlementBatch.StoredState.BEFORE,
                    SqlNetworkSettlementTransaction.inspect(db, PREFIX, plan));
            assertEquals(SqlNetworkSettlementTransaction.Result.COMMITTED,
                    SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
            SqlMigrationFixtures.execute(db,
                    "INSERT INTO " + PREFIX + "block_data VALUES (?,?,?)",
                    FIRST, GENERATION, "new-fuel-owner");
            var trackedAfter = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.inspect(db, PREFIX, plan));
            assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, plan));
            assertEquals(trackedAfter, SqlMigrationFixtures.dump(db, PREFIX));
        }
    }

    @Test
    void conservesActualProducedEnergyAndRefusesRepeatedOrMalformedParticipants() throws Exception {
        try (var db = open(directory.resolve("invalid-plan.db"))) {
            var plan = fixture(db, PREFIX, false);
            var original = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(IllegalArgumentException.class,
                    () -> new NetworkSettlementBatch(plan.fuel(), false, 36, 0, plan.accounts()));
            assertThrows(IllegalArgumentException.class,
                    () -> new NetworkSettlementBatch(plan.fuel(), false, 37, 38, plan.accounts()));
            assertThrows(IllegalArgumentException.class,
                    () -> new NetworkSettlementBatch(plan.fuel(), false, 37, 0,
                            List.of(plan.accounts().get(0), plan.accounts().get(0))));
            assertThrows(IllegalArgumentException.class,
                    () -> new NetworkSettlementBatch(plan.fuel(), false, 37, 0,
                            List.of(new ChargeChange(SOURCE, CHUNK, ID,
                                            FIRST_GEN, false, "0", "37"), plan.accounts().get(1))));
            // Locations alone are insufficient when copied generation tokens alias two owners.
            assertThrows(IllegalArgumentException.class,
                    () -> new NetworkSettlementBatch(plan.fuel(), false, 37, 0,
                            List.of(plan.accounts().get(0), new ChargeChange(SECOND, CHUNK,
                                    "SECOND_CONSUMER", FIRST_GEN, false, "0", "37"))));
            var sourceGeneration = UUID.fromString(plan.fuel().before().data().get(GENERATION));
            assertThrows(IllegalArgumentException.class,
                    () -> new NetworkSettlementBatch(plan.fuel(), false, 37, 0,
                            List.of(plan.accounts().get(0), new ChargeChange(SECOND, CHUNK,
                                    "SECOND_CONSUMER", sourceGeneration, false, "0", "37"))));
            var badBefore = new HashMap<>(plan.fuel().before().data());
            var badAfter = new HashMap<>(plan.fuel().after().data());
            badBefore.put(GENERATION, "1-1-1-1-1");
            badAfter.put(GENERATION, "1-1-1-1-1");
            var malformedSource = new FuelCheckpointBatch(SOURCE, CHUNK, ID,
                    new FuelCheckpointBatch.State(badBefore, plan.fuel().before().inventory()),
                    new FuelCheckpointBatch.State(badAfter, plan.fuel().after().inventory()));
            assertThrows(IllegalArgumentException.class,
                    () -> new NetworkSettlementBatch(malformedSource, false, 37, 0, plan.accounts()));
            assertThrows(IllegalArgumentException.class,
                    () -> new ChargeChange(FIRST, CHUNK, "OTHER_MACHINE", FIRST_GEN, false, "-1", "37"));
            assertThrows(IllegalArgumentException.class,
                    () -> new ChargeChange(FIRST, CHUNK, "OTHER_MACHINE", FIRST_GEN, false,
                            "9223372036854775808", "37"));
            assertEquals(original, SqlMigrationFixtures.dump(db, PREFIX));
        }
    }

    @TestFactory
    Stream<DynamicTest> externalDatabaseSettlementUsesExistingSerializableBackendContract() {
        return Stream.of("MYSQL", "POSTGRES")
                .filter(name -> System.getenv("LEGACY_MIGRATION_" + name + "_URL") != null)
                .map(name -> DynamicTest.dynamicTest(name + " atomic network settlement", () -> {
                    var env = "LEGACY_MIGRATION_" + name;
                    var prefix = "settle_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "_";
                    try (var db = DriverManager.getConnection(
                            System.getenv(env + "_URL"), System.getenv(env + "_USER"), System.getenv(env + "_PASSWORD"))) {
                        db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
                        try {
                            var plan = fixture(db, prefix, true);
                            var original = SqlMigrationFixtures.dump(db, prefix);
                            var sourceGeneration = UUID.fromString(new String(
                                    Base64.getDecoder().decode(plan.fuel().before().data().get(GENERATION)),
                                    StandardCharsets.UTF_8));
                            assertThrows(IllegalArgumentException.class,
                                    () -> new NetworkSettlementBatch(plan.fuel(), true, 37, 0,
                                            List.of(plan.accounts().get(0), new ChargeChange(SECOND, CHUNK,
                                                    "SECOND_CONSUMER", sourceGeneration, true,
                                                    stored("0", true), stored("37", true)))));
                            assertEquals(original, SqlMigrationFixtures.dump(db, prefix));
                            SqlMigrationFixtures.execute(db,
                                    "INSERT INTO " + prefix + "block_data VALUES (?,?,?)",
                                    FIRST, "energy-settlement-future-v2", stored("future-owner", true));
                            var futureOwner = SqlMigrationFixtures.dump(db, prefix);
                            assertThrows(SQLException.class,
                                    () -> SqlNetworkSettlementTransaction.inspect(db, prefix, plan));
                            assertThrows(SQLException.class,
                                    () -> SqlNetworkSettlementTransaction.execute(db, prefix, plan));
                            assertEquals(futureOwner, SqlMigrationFixtures.dump(db, prefix));
                            SqlMigrationFixtures.execute(db,
                                    "DELETE FROM " + prefix + "block_data WHERE loc=? AND data_key=?",
                                    FIRST, "energy-settlement-future-v2");
                            assertEquals(original, SqlMigrationFixtures.dump(db, prefix));
                            assertEquals(NetworkSettlementBatch.StoredState.BEFORE,
                                    SqlNetworkSettlementTransaction.inspect(db, prefix, plan));
                            assertEquals(SqlNetworkSettlementTransaction.Result.COMMITTED,
                                    SqlNetworkSettlementTransaction.execute(db, prefix, plan));
                            assertTrue(db.getAutoCommit());
                            assertEquals(stored("36", true), value(db, prefix, SOURCE, CHARGE));
                            assertEquals(stored("37", true), value(db, prefix, FIRST, CHARGE));
                            assertEquals(stored("37", true), value(db, prefix, SECOND, CHARGE));
                            var committed = SqlMigrationFixtures.dump(db, prefix);
                            assertEquals(NetworkSettlementBatch.StoredState.AFTER,
                                    SqlNetworkSettlementTransaction.inspect(db, prefix, plan));
                            assertEquals(committed, SqlMigrationFixtures.dump(db, prefix));
                            assertEquals(SqlNetworkSettlementTransaction.Result.ALREADY_COMMITTED,
                                    SqlNetworkSettlementTransaction.execute(db, prefix, plan));
                            assertEquals(committed, SqlMigrationFixtures.dump(db, prefix));
                            SqlMigrationFixtures.execute(db,
                                    "INSERT INTO " + prefix + "block_data VALUES (?,?,?)",
                                    SECOND, "energy-settlement-future-v2", stored("next-generation", true));
                            var futureAfter = SqlMigrationFixtures.dump(db, prefix);
                            assertThrows(SQLException.class,
                                    () -> SqlNetworkSettlementTransaction.inspect(db, prefix, plan));
                            assertThrows(SQLException.class,
                                    () -> SqlNetworkSettlementTransaction.execute(db, prefix, plan));
                            assertEquals(futureAfter, SqlMigrationFixtures.dump(db, prefix));
                            SqlMigrationFixtures.execute(db,
                                    "DELETE FROM " + prefix + "block_data WHERE loc=? AND data_key=?",
                                    SECOND, "energy-settlement-future-v2");
                            assertEquals(committed, SqlMigrationFixtures.dump(db, prefix));

                            SqlMigrationFixtures.execute(db,
                                    "UPDATE " + prefix + "block_data SET data_val=? WHERE loc=? AND data_key=?",
                                    stored("38", true), SECOND, CHARGE);
                            var changed = SqlMigrationFixtures.dump(db, prefix);
                            assertThrows(SQLException.class,
                                    () -> SqlNetworkSettlementTransaction.execute(db, prefix, plan));
                            assertEquals(changed, SqlMigrationFixtures.dump(db, prefix));
                        } finally {
                            try (var statement = db.createStatement()) {
                                for (var table : SqlMigrationFixtures.TABLES.reversed()) {
                                    statement.execute("DROP TABLE IF EXISTS " + prefix + table);
                                }
                            }
                        }
                    }
                }));
    }

    private static NetworkSettlementBatch fixture(Connection db, String prefix, boolean encoded)
            throws SQLException {
        SqlMigrationFixtures.create(db, prefix);
        SqlMigrationFixtures.execute(db, "INSERT INTO " + prefix + "block_record VALUES (?,?,?)",
                SECOND, CHUNK, "SECOND_CONSUMER");
        Map<String, String> before = Map.of(
                GENERATION, stored("1c0e34ac-566b-4e2a-a318-c0ee59dfa440", encoded),
                REVISION, stored("rev-1", encoded),
                OPERATION, stored("operation-1", encoded),
                CHECKPOINT, stored("checkpoint-old", encoded),
                CHARGE, stored("73", encoded));
        for (var item : before.entrySet()) {
            SqlMigrationFixtures.execute(db, "INSERT INTO " + prefix + "block_data VALUES (?,?,?)",
                    SOURCE, item.getKey(), item.getValue());
        }
        for (var item : Map.of(
                FIRST, FIRST_GEN,
                SECOND, SECOND_GEN).entrySet()) {
            SqlMigrationFixtures.execute(db, "INSERT INTO " + prefix + "block_data VALUES (?,?,?)",
                    item.getKey(), NetworkSettlementBatch.ACCOUNT_GENERATION,
                    stored(item.getValue().toString(), encoded));
            SqlMigrationFixtures.execute(db, "INSERT INTO " + prefix + "block_data VALUES (?,?,?)",
                    item.getKey(), CHARGE, stored("0", encoded));
        }
        SqlMigrationFixtures.execute(db, "INSERT INTO " + prefix + "block_data VALUES (?,?,?)",
                SECOND, "unrelated-key", "KEEP_UNRELATED");
        Map<String, String> after = new HashMap<>(before);
        after.put(REVISION, stored("rev-2", encoded));
        after.put(CHECKPOINT, stored("checkpoint-new", encoded));
        after.put(CHARGE, stored("36", encoded));
        var inventory = SqlMigrationFixtures.inventory(db, prefix, "block_inventory", SOURCE);
        var fuel = new FuelCheckpointBatch(SOURCE, CHUNK, ID,
                new FuelCheckpointBatch.State(before, inventory),
                new FuelCheckpointBatch.State(after, inventory));
        return new NetworkSettlementBatch(fuel, encoded, 37, 0, List.of(
                new ChargeChange(FIRST, CHUNK, "OTHER_MACHINE", FIRST_GEN,
                        encoded, stored("0", encoded), stored("37", encoded)),
                new ChargeChange(SECOND, CHUNK, "SECOND_CONSUMER", SECOND_GEN,
                        encoded, stored("0", encoded), stored("37", encoded))));
    }

    private static String stored(String raw, boolean encoded) {
        return encoded
                ? Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8))
                : raw;
    }

    private static String value(Connection db, String prefix, String location, String key) throws SQLException {
        try (var statement = db.prepareStatement(
                "SELECT data_val FROM " + prefix + "block_data WHERE loc=? AND data_key=?")) {
            statement.setString(1, location);
            statement.setString(2, key);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    private static Connection open(Path file) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + file);
    }

    private static Connection lostAcknowledgement(Connection db) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("commit")) {
                        db.commit();
                        throw new SQLException("injected lost settlement acknowledgement");
                    }
                    try {
                        return method.invoke(db, arguments);
                    } catch (InvocationTargetException error) {
                        throw error.getCause();
                    }
                });
    }
}
