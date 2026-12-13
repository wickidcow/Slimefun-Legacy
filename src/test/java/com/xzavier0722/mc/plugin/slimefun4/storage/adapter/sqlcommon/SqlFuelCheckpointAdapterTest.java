package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.IDataSourceAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite.SqliteAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite.SqliteConfig;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqlFuelCheckpointAdapterTest {
    @TempDir
    Path directory;

    @Test
    void actualSqliteAdapterCommitsTheFencedPlanWithoutFallbackWrites() throws Exception {
        var config = new SqliteConfig(directory.resolve("adapter.db").toString(), 1);
        FuelCheckpointBatch batch;
        Map<String, String> before;
        try (var connection = DriverManager.getConnection(config.jdbcUrl())) {
            SqlMigrationFixtures.create(connection, "");
            batch = FuelCheckpointBatch.provisionIdle(
                    SqlMigrationFixtures.SOURCE, SqlMigrationFixtures.CHUNK, SqlMigrationFixtures.ID, Map.of(),
                    SqlMigrationFixtures.inventory(connection, "", "block_inventory", SqlMigrationFixtures.SOURCE),
                    0L, false, UUID.randomUUID(), UUID.randomUUID());
            before = SqlMigrationFixtures.dump(connection, "");
        }
        IDataSourceAdapter<SqliteConfig> adapter = new SqliteAdapter();
        adapter.prepare(config);
        try {
            var beforeState = adapter.readFuelCheckpoint(SqlMigrationFixtures.SOURCE, SqlMigrationFixtures.CHUNK,
                    SqlMigrationFixtures.ID);
            assertFalse(beforeState.isProvisioned());
            assertTrue(batch.before().matches(beforeState.data(), beforeState.inventory()));
            assertEquals(FuelCheckpointBatch.CommitResult.COMMITTED, adapter.commitFuelCheckpoint(batch));
            var afterState = adapter.readFuelCheckpoint(SqlMigrationFixtures.SOURCE, SqlMigrationFixtures.CHUNK,
                    SqlMigrationFixtures.ID);
            assertTrue(afterState.isProvisioned());
            assertTrue(batch.after().matches(afterState.data(), afterState.inventory()));
            assertEquals(FuelCheckpointBatch.CommitResult.ALREADY_COMMITTED, adapter.commitFuelCheckpoint(batch));
            try (var connection = DriverManager.getConnection(config.jdbcUrl())) {
                var committed = SqlMigrationFixtures.dump(connection, "");
                assertTrue(committed.entrySet().containsAll(before.entrySet()));
                assertEquals(before.size() + 3, committed.size());
            }
        } finally {
            adapter.shutdown();
        }
    }

    @Test
    void legacyAdapterDoesNotFallbackToIndividualWrites() {
        IDataSourceAdapter<Object> unsupported = new IDataSourceAdapter<>() {
            @Override public void prepare(Object config) {}
            @Override public void initStorage(DataType type) {}
            @Override public void shutdown() {}
            @Override public void setData(RecordKey key, RecordSet item) { fail("Fallback write"); }
            @Override public List<RecordSet> getData(RecordKey key, boolean distinct) {
                return fail("Fallback read");
            }
            @Override public void deleteData(RecordKey key) { fail("Fallback delete"); }
            @Override public void patch() {}
        };
        var plan = FuelCheckpointBatch.provisionIdle(
                "world;1:2:3", "world;0:0", "ID", Map.of(), Map.of(),
                0L, false, UUID.randomUUID(), UUID.randomUUID());
        assertThrows(UnsupportedOperationException.class, () -> unsupported.commitFuelCheckpoint(plan));
        assertThrows(UnsupportedOperationException.class,
                () -> unsupported.readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId()));
    }
}
