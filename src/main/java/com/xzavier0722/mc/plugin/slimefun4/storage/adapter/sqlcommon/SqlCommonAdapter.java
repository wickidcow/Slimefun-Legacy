package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlConstants.FIELD_TABLE_METADATA_KEY;
import static com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlConstants.FIELD_TABLE_METADATA_VALUE;
import static com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlConstants.LEGACY_FIELD_TABLE_VERSION;
import static com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlConstants.LEGACY_TABLE_NAME_TABLE_INFORMATION;
import static com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlConstants.METADATA_VERSION;

import city.norain.slimefun4.timings.entry.SQLEntry;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BackpackRepairStore;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BlockIdentityStore;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.IDataSourceAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.InventoryParentReader;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.OrdinaryRelocationStore;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.QuantumDisplayStore;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageRecoveryReader;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageUnitStore;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.BackpackInventoryBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.BlockStorageMigration;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.OrdinaryRelocationIntent;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.patch.DatabasePatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.patch.DatabasePatchV1;
import com.xzavier0722.mc.plugin.slimefun4.storage.patch.DatabasePatchV2;
import com.xzavier0722.mc.plugin.slimefun4.storage.patch.DatabasePatchV3;
import com.zaxxer.hikari.HikariDataSource;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

public abstract class SqlCommonAdapter<T extends ISqlCommonConfig>
        implements IDataSourceAdapter<T>,
                InventoryParentReader,
                BackpackRepairStore,
                OrdinaryRelocationStore,
                BlockIdentityStore,
                QuantumDisplayStore,
                StorageRecoveryReader,
                StorageUnitStore {
    protected HikariDataSource ds;
    protected String profileTable, researchTable, backpackTable, bpInvTable;
    protected String blockRecordTable,
            blockDataTable,
            universalRecordTable,
            universalDataTable,
            chunkDataTable,
            blockInvTable,
            universalInvTable;
    protected String tableMetadataTable;
    protected T config;

    @Override
    public void prepare(T config) {
        this.config = config;
        ds = config.createDataSource();
    }

    @Override
    public List<RecordSet> readInventoryParents(DataScope recordScope) {
        DataScope inventory;
        FieldKey owner;
        switch (recordScope) {
            case BLOCK_RECORD -> {
                inventory = DataScope.BLOCK_INVENTORY;
                owner = FieldKey.LOCATION;
            }
            case UNIVERSAL_RECORD -> {
                inventory = DataScope.UNIVERSAL_INVENTORY;
                owner = FieldKey.UNIVERSAL_UUID;
            }
            default -> throw new IllegalArgumentException("Unsupported inventory parent scope: " + recordScope);
        }
        String prefix = config instanceof SqlCommonConfig common ? common.tablePrefix() : "";
        String column = SqlUtils.mapField(owner);
        // A semijoin keeps one result per parent even when it owns many slots.
        // DISTINCT on the outer query would mask ambiguous historical parents.
        return executeQuery("SELECT " + column + ", " + SqlUtils.mapField(FieldKey.SLIMEFUN_ID)
                + " FROM " + SqlUtils.mapTable(recordScope, prefix)
                + " WHERE " + column + " IN (SELECT " + column
                + " FROM " + SqlUtils.mapTable(inventory, prefix) + ")");
    }

    @Override
    public void migrateBlockToUniversal(BlockStorageMigration migration) {
        String prefix = config instanceof SqlCommonConfig common ? common.tablePrefix() : "";
        try (var connection = ds.getConnection()) {
            SqlUniversalBlockMigration.execute(connection, prefix, migration);
        } catch (SQLException failure) {
            // Acquisition/cleanup errors may not prove whether a commit reached the server.
            // Preserve the same destination identity so a retry can verify the exact result.
            throw new BlockStorageMigration.Failure(
                    "Atomic universal migration could not be confirmed", failure, false);
        }
    }

    @Override
    public Map<String, BackpackRepairStore.Owner> backpackOwners() {
        String prefix = config instanceof SqlCommonConfig common ? common.tablePrefix() : "";
        return withTransactionConnection("Read backpack owners", db -> SqlBackpackRepair.owners(db, prefix));
    }

    @Override
    public boolean repairBackpacks(List<BackpackRepairStore.Change> changes) {
        String prefix = config instanceof SqlCommonConfig common ? common.tablePrefix() : "";
        return withTransactionConnection("Repair saved backpacks", db -> SqlBackpackRepair.apply(db, prefix, changes));
    }

    @Override
    public void readLinks(DataType scope, boolean encoded, StorageRecoveryReader.LinkVisitor visitor) {
        String prefix = config instanceof SqlCommonConfig common ? common.tablePrefix() : "";
        try (var db = ds.getConnection()) {
            SqlStorageRecovery.readLinks(db, prefix, scope, encoded, visitor);
        } catch (SQLException error) {
            throw new IllegalStateException("Could not inspect saved backpack links", error);
        }
    }

    @Override
    public StorageRecoveryReader.Report inspectRecovery(DataType scope, boolean encoded) {
        String prefix = config instanceof SqlCommonConfig common ? common.tablePrefix() : "";
        try (var db = ds.getConnection()) {
            return SqlStorageRecovery.inspect(db, prefix, scope, encoded);
        } catch (SQLException error) {
            throw new IllegalStateException("Could not inspect stored recovery evidence", error);
        }
    }

    @Override
    public void saveStorageUnit(StorageUnitStore.Save snapshot) {
        String prefix = config instanceof SqlCommonConfig common ? common.tablePrefix() : "";
        withTransactionConnection("Save storage unit", connection -> {
            SqlStorageUnit.execute(connection, prefix, snapshot);
            return null;
        });
    }

    @Override
    public byte[][] readQuantumLore(QuantumDisplayStore.Owner expected) {
        String prefix = config instanceof SqlCommonConfig common ? common.tablePrefix() : "";
        try (var connection = ds.getConnection()) {
            return SqlQuantumDisplay.readLore(connection, prefix, expected);
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot verify saved Quantum inventory and ledger", failure);
        }
    }

    @Override
    public void verifyAndSaveQuantumDisplay(QuantumDisplayStore.Change change) {
        String prefix = config instanceof SqlCommonConfig common ? common.tablePrefix() : "";
        withTransactionConnection("Verify Quantum display", connection -> {
            SqlQuantumDisplay.execute(connection, prefix, change);
            return null;
        });
    }

    @Override
    public synchronized void rewriteBlockIds(List<BlockIdentityStore.Change> changes) {
        String prefix = config instanceof SqlCommonConfig common ? common.tablePrefix() : "";
        try (var connection = ds.getConnection()) {
            try {
                SqlBlockIdentityTransaction.execute(connection, prefix, changes);
            } catch (SQLException | RuntimeException | Error failure) {
                try {
                    ds.evictConnection(connection);
                } catch (RuntimeException evictionFailure) {
                    failure.addSuppressed(evictionFailure);
                }
                throw failure;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Block identity transaction could not be confirmed", failure);
        }
    }

    @Override
    public void saveBackpackInventory(BackpackInventoryBatch batch) {
        String prefix = config instanceof SqlCommonConfig common ? common.tablePrefix() : "";
        var entry =
                new SQLEntry("Backpack inventory transaction (" + batch.slots().size() + " slots)");
        Slimefun.getSQLProfiler().recordEntry(entry);
        try (var connection = ds.getConnection()) {
            try {
                SqlBackpackInventoryTransaction.execute(connection, prefix, batch);
            } catch (SQLException | RuntimeException | Error failure) {
                // Do not let a failed/uncertain connection return to the pool for another save.
                try {
                    ds.evictConnection(connection);
                } catch (RuntimeException evictionFailure) {
                    failure.addSuppressed(evictionFailure);
                }
                throw failure;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException(
                    "Atomic backpack save could not be confirmed for " + batch.backpackId(), failure);
        } finally {
            Slimefun.getSQLProfiler().finishEntry(entry);
        }
    }

    protected static boolean isBlockRecordRelocation(RecordKey key) {
        return SqlBlockRecordRelocation.matches(key);
    }

    protected void relocateBlockRecord(String table, RecordKey key, RecordSet item) {
        if (key.hasLiteralConditions()) {
            // The separate relocation statement retains its historical semantics.
            // Do not silently discard a new case-sensitive selector in that path.
            throw new UnsupportedOperationException("Literal block relocation is not qualified for this adapter");
        }
        withTransactionConnection("Relocate block record", connection -> {
            SqlBlockRecordRelocation.execute(connection, table, key, item);
            return null;
        });
    }

    @Override
    public OrdinaryRelocationIntent captureRelocation(
            UUID operationId, String source, String target, String sourceChunk, String targetChunk, String slimefunId) {
        return withTransactionConnection(
                "Capture ordinary relocation",
                connection -> SqlVerifiedBlockRelocation.capture(
                        connection,
                        relocationTable(),
                        operationId,
                        source,
                        target,
                        sourceChunk,
                        targetChunk,
                        slimefunId));
    }

    @Override
    public void relocateOrdinaryBlock(OrdinaryRelocationIntent intent) {
        withTransactionConnection("Execute ordinary relocation", connection -> {
            SqlVerifiedBlockRelocation.execute(connection, relocationTable(), intent);
            return null;
        });
    }

    @Override
    public Observation inspectRelocation(OrdinaryRelocationIntent intent) {
        return withTransactionConnection(
                "Inspect ordinary relocation",
                connection -> SqlVerifiedBlockRelocation.inspect(connection, relocationTable(), intent));
    }

    private String relocationTable() {
        String prefix = config instanceof SqlCommonConfig common ? common.tablePrefix() : "";
        return SqlUtils.mapTable(DataScope.BLOCK_RECORD, prefix);
    }

    @FunctionalInterface
    private interface TransactionWork<R> {
        R run(Connection connection) throws SQLException;
    }

    private <R> R withTransactionConnection(String operation, TransactionWork<R> work) {
        var entry = new SQLEntry(operation);
        Slimefun.getSQLProfiler().recordEntry(entry);
        try (var connection = ds.getConnection()) {
            try {
                return work.run(connection);
            } catch (SQLException | RuntimeException | Error failure) {
                // Never return a possibly unresolved transaction to the pool.
                try {
                    ds.evictConnection(connection);
                } catch (RuntimeException evictionFailure) {
                    failure.addSuppressed(evictionFailure);
                }
                throw failure;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException(operation + " could not be confirmed", failure);
        } finally {
            Slimefun.getSQLProfiler().finishEntry(entry);
        }
    }

    protected void executeSql(String sql) {
        var entry = new SQLEntry(sql);
        Slimefun.getSQLProfiler().recordEntry(entry);
        try (var conn = ds.getConnection()) {
            SqlUtils.execSql(conn, sql);
        } catch (SQLException e) {
            throw new IllegalStateException("An exception thrown while executing sql: " + sql, e);
        } finally {
            Slimefun.getSQLProfiler().finishEntry(entry);
        }
    }

    protected void executeSql(String sql, List<String> parameters) {
        if (parameters.isEmpty()) {
            executeSql(sql);
            return;
        }
        var entry = new SQLEntry(sql);
        Slimefun.getSQLProfiler().recordEntry(entry);
        try (var conn = ds.getConnection()) {
            SqlUtils.execSql(conn, sql, parameters);
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not execute a literal storage selection", failure);
        } finally {
            Slimefun.getSQLProfiler().finishEntry(entry);
        }
    }

    protected List<RecordSet> executeQuery(String sql) {
        var entry = new SQLEntry(sql);
        Slimefun.getSQLProfiler().recordEntry(entry);

        try (var conn = ds.getConnection()) {
            return SqlUtils.execQuery(conn, sql);
        } catch (SQLException e) {
            throw new IllegalStateException("An exception thrown while executing sql: " + sql, e);
        } finally {
            Slimefun.getSQLProfiler().finishEntry(entry);
        }
    }

    protected List<RecordSet> executeQuery(String sql, List<String> parameters) {
        if (parameters.isEmpty()) {
            return executeQuery(sql);
        }
        var entry = new SQLEntry(sql);
        Slimefun.getSQLProfiler().recordEntry(entry);
        try (var conn = ds.getConnection()) {
            return SqlUtils.execQuery(conn, sql, parameters);
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not read a literal storage selection", failure);
        } finally {
            Slimefun.getSQLProfiler().finishEntry(entry);
        }
    }

    protected String mapTable(DataScope scope) {
        return switch (scope) {
            case PLAYER_PROFILE -> profileTable;
            case BACKPACK_INVENTORY -> bpInvTable;
            case BACKPACK_PROFILE -> backpackTable;
            case PLAYER_RESEARCH -> researchTable;
            case BLOCK_INVENTORY -> blockInvTable;
            case CHUNK_DATA -> chunkDataTable;
            case BLOCK_DATA -> blockDataTable;
            case BLOCK_RECORD -> blockRecordTable;
            case UNIVERSAL_INVENTORY -> universalInvTable;
            case UNIVERSAL_RECORD -> universalRecordTable;
            case UNIVERSAL_DATA -> universalDataTable;
            case TABLE_METADATA -> tableMetadataTable;
            case NONE -> throw new IllegalArgumentException("NONE cannot be a storage data scope!");
        };
    }

    @Override
    public void shutdown() {
        ds.close();
        ds = null;
        profileTable = null;
        researchTable = null;
        backpackTable = null;
        bpInvTable = null;
        blockDataTable = null;
        blockRecordTable = null;
        chunkDataTable = null;
        blockInvTable = null;
        universalInvTable = null;
        universalDataTable = null;
        universalRecordTable = null;
        tableMetadataTable = null;
    }

    public int getDatabaseVersion() {
        if (Slimefun.isNewlyInstalled()) {
            return IDataSourceAdapter.DATABASE_VERSION;
        }

        var query = executeQuery(String.format(
                "SELECT (%s) FROM %s WHERE %s='%s';",
                FIELD_TABLE_METADATA_VALUE, tableMetadataTable, FIELD_TABLE_METADATA_KEY, METADATA_VERSION));

        if (query.isEmpty()) {
            try {
                var prefix = config instanceof SqlCommonConfig sqc ? sqc.tablePrefix() : "";
                var fallbackQuery = executeQuery("SELECT (" + LEGACY_FIELD_TABLE_VERSION + ") FROM "
                        + (prefix + LEGACY_TABLE_NAME_TABLE_INFORMATION));

                if (fallbackQuery.isEmpty()) {
                    return 0;
                }

                return fallbackQuery.get(0).getInt(null);
            } catch (Exception e) {
                return 0;
            }
        } else {
            return query.get(0).getInt(FieldKey.METADATA_VALUE);
        }
    }

    @Override
    public void patch() {
        DatabasePatch patch = null;
        var dbVer = getDatabaseVersion();

        Slimefun.logger().log(Level.INFO, "Current database version {0}", new Object[] {dbVer});

        switch (dbVer) {
            case 0 -> patch = new DatabasePatchV1();
            case 1 -> patch = new DatabasePatchV2();
            case 2 -> patch = new DatabasePatchV3();
        }

        if (patch == null) {
            return;
        }

        try (var conn = ds.getConnection()) {
            Slimefun.logger()
                    .log(
                            Level.INFO,
                            "Updating database version to " + patch.getVersion() + ". This may take a moment...");
            executePatchTransaction(conn, patch, config);
            Slimefun.logger().log(Level.INFO, "Database update completed.");

            if (getDatabaseVersion() != IDataSourceAdapter.DATABASE_VERSION) {
                patch();
            }
        } catch (SQLException | RuntimeException e) {
            Slimefun.logger()
                    .log(
                            Level.SEVERE,
                            "The database update failed and was rolled back. Restore the pre-upgrade backup before downgrading Slimefun.",
                            e);
        }
    }

    static void executePatchTransaction(Connection conn, DatabasePatch patch, ISqlCommonConfig config)
            throws SQLException {
        var originalAutoCommit = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            try (var stmt = conn.createStatement()) {
                patch.patch(stmt, config);
                patch.updateVersion(stmt, config);
            }
            conn.commit();
        } catch (SQLException | RuntimeException ex) {
            try {
                conn.rollback();
            } catch (SQLException rollbackFailure) {
                ex.addSuppressed(rollbackFailure);
            }
            throw ex;
        } finally {
            if (conn.getAutoCommit() != originalAutoCommit) {
                conn.setAutoCommit(originalAutoCommit);
            }
        }
    }
}
