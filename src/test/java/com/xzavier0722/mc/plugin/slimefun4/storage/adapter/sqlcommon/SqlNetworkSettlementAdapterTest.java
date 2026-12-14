package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch.*;
import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.IDataSourceAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite.SqliteAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite.SqliteConfig;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqlNetworkSettlementAdapterTest {
    private static final String SOURCE = SqlMigrationFixtures.SOURCE;
    private static final String CHUNK = SqlMigrationFixtures.CHUNK;
    private static final String ID = SqlMigrationFixtures.ID;
    private static final String RECEIVER = "unrelated;11:64:-20";
    private static final UUID RECEIVER_GENERATION =
            UUID.fromString("05d50fb1-4e48-4b2f-b6a5-0a34a8c47600");

    @TempDir
    Path directory;

    @Test
    void actualSqliteAdapterCommitsAllOwnersAndReplaysOnlyTheExactPlan() throws Exception {
        var config = new SqliteConfig(directory.resolve("network-adapter.db").toString(), 1);
        NetworkSettlementBatch plan;
        Map<String, String> original;
        try (var connection = DriverManager.getConnection(config.jdbcUrl())) {
            plan = fixture(connection);
            original = SqlMigrationFixtures.dump(connection, "");
        }

        IDataSourceAdapter<SqliteConfig> adapter = new SqliteAdapter();
        adapter.prepare(config);
        try {
            assertEquals(NetworkSettlementBatch.StoredState.BEFORE, adapter.inspectNetworkSettlement(plan));
            assertEquals(NetworkSettlementBatch.CommitResult.COMMITTED, adapter.commitNetworkSettlement(plan));
            assertEquals(NetworkSettlementBatch.StoredState.AFTER, adapter.inspectNetworkSettlement(plan));
            try (var db = DriverManager.getConnection(config.jdbcUrl())) {
                assertEquals("36", value(db, SOURCE, CHARGE));
                assertEquals("37", value(db, RECEIVER, CHARGE));
                assertEquals("revision-new", value(db, SOURCE, REVISION));
                assertEquals("KEEP_OPAQUE", value(db, RECEIVER, "unrelated-key"));
                assertArrayEquals(SqlMigrationFixtures.plan().inventory().get(17),
                        SqlMigrationFixtures.inventory(db, "", "block_inventory", SOURCE).get(17));
                assertTrue(SqlMigrationFixtures.dump(db, "").entrySet().containsAll(
                        original.entrySet().stream().filter(e -> !e.getKey().startsWith(
                                "block_data|" + SOURCE + "|" + REVISION)
                                && !e.getKey().startsWith("block_data|" + SOURCE + "|" + CHECKPOINT)
                                && !e.getKey().startsWith("block_data|" + SOURCE + "|" + CHARGE)
                                && !e.getKey().startsWith("block_data|" + RECEIVER + "|" + CHARGE))
                                .toList()));
            }
            assertEquals(NetworkSettlementBatch.CommitResult.ALREADY_COMMITTED, adapter.commitNetworkSettlement(plan));
        } finally {
            adapter.shutdown();
        }
    }

    @Test
    void failedSqliteAdapterSettlementDoesNotPartiallyCommitAndCanRetryExactPlan() throws Exception {
        var config = new SqliteConfig(directory.resolve("network-failed.db").toString(), 1);
        NetworkSettlementBatch plan;
        Map<String, String> original;
        try (var db = DriverManager.getConnection(config.jdbcUrl())) {
            plan = fixture(db);
            original = SqlMigrationFixtures.dump(db, "");
            try (var statement = db.createStatement()) {
                statement.execute("CREATE TRIGGER block_receiver BEFORE UPDATE ON block_data"
                        + " WHEN NEW.loc='" + RECEIVER + "' AND NEW.data_key='energy-charge'"
                        + " BEGIN SELECT RAISE(ABORT,'test-only failed network account'); END");
            }
        }

        IDataSourceAdapter<SqliteConfig> adapter = new SqliteAdapter();
        adapter.prepare(config);
        try {
            assertEquals(NetworkSettlementBatch.StoredState.BEFORE, adapter.inspectNetworkSettlement(plan));
            assertThrows(IllegalStateException.class, () -> adapter.commitNetworkSettlement(plan));
            assertEquals(NetworkSettlementBatch.StoredState.BEFORE, adapter.inspectNetworkSettlement(plan));
            try (var db = DriverManager.getConnection(config.jdbcUrl())) {
                assertEquals(original, SqlMigrationFixtures.dump(db, ""));
                try (var statement = db.createStatement()) {
                    statement.execute("DROP TRIGGER block_receiver");
                }
            }
            assertEquals(NetworkSettlementBatch.CommitResult.COMMITTED, adapter.commitNetworkSettlement(plan));
            assertEquals(NetworkSettlementBatch.StoredState.AFTER, adapter.inspectNetworkSettlement(plan));
        } finally {
            adapter.shutdown();
        }
    }

    @Test
    void thirdPartyAdaptersCannotFallbackToUnfencedIndividualChargeWrites() throws Exception {
        var config = new SqliteConfig(directory.resolve("unsupported.db").toString(), 1);
        NetworkSettlementBatch plan;
        try (var db = DriverManager.getConnection(config.jdbcUrl())) {
            plan = fixture(db);
        }
        IDataSourceAdapter<Object> unsupported = new IDataSourceAdapter<>() {
            @Override public void prepare(Object configuration) {}
            @Override public void initStorage(DataType type) {}
            @Override public void shutdown() {}
            @Override public void setData(RecordKey key, RecordSet value) {
                fail("Unfenced network write");
            }
            @Override public List<RecordSet> getData(RecordKey key, boolean distinct) {
                return fail("Unfenced network read");
            }
            @Override public void deleteData(RecordKey key) {
                fail("Unfenced network delete");
            }
            @Override public void patch() {}
        };
        assertThrows(UnsupportedOperationException.class, () -> unsupported.commitNetworkSettlement(plan));
        assertThrows(UnsupportedOperationException.class, () -> unsupported.inspectNetworkSettlement(plan));
        try (var db = DriverManager.getConnection(config.jdbcUrl())) {
            assertEquals("73", value(db, SOURCE, CHARGE));
            assertEquals("0", value(db, RECEIVER, CHARGE));
        }
    }

    private static NetworkSettlementBatch fixture(Connection db) throws SQLException {
        SqlMigrationFixtures.create(db, "");
        Map<String, String> metadata = Map.of(
                GENERATION, "1c0e34ac-566b-4e2a-a318-c0ee59dfa440",
                REVISION, "revision-old", OPERATION, "operation-old",
                CHECKPOINT, "checkpoint-old", CHARGE, "73");
        for (var entry : metadata.entrySet()) {
            SqlMigrationFixtures.execute(db, "INSERT INTO block_data VALUES (?,?,?)",
                    SOURCE, entry.getKey(), entry.getValue());
        }
        SqlMigrationFixtures.execute(db, "INSERT INTO block_data VALUES (?,?,?)",
                RECEIVER, NetworkSettlementBatch.ACCOUNT_GENERATION, RECEIVER_GENERATION.toString());
        SqlMigrationFixtures.execute(db, "INSERT INTO block_data VALUES (?,?,?)", RECEIVER, CHARGE, "0");
        SqlMigrationFixtures.execute(db, "INSERT INTO block_data VALUES (?,?,?)",
                RECEIVER, "unrelated-key", "KEEP_OPAQUE");

        Map<String, String> after = new HashMap<>(metadata);
        after.put(REVISION, "revision-new");
        after.put(CHECKPOINT, "checkpoint-new");
        after.put(CHARGE, "36");
        var inventory = SqlMigrationFixtures.inventory(db, "", "block_inventory", SOURCE);
        var fuel = new FuelCheckpointBatch(SOURCE, CHUNK, ID,
                new FuelCheckpointBatch.State(metadata, inventory),
                new FuelCheckpointBatch.State(after, inventory));
        return new NetworkSettlementBatch(fuel, false, 0L, 0L, List.of(
                new NetworkSettlementBatch.ChargeChange(
                        RECEIVER, CHUNK, "OTHER_MACHINE", RECEIVER_GENERATION, false, "0", "37")));
    }

    private static String value(Connection db, String location, String key) throws SQLException {
        try (var select = db.prepareStatement("SELECT data_val FROM block_data WHERE loc=? AND data_key=?")) {
            select.setString(1, location);
            select.setString(2, key);
            try (var rows = select.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }
}
