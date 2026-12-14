package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * First durable multi-endpoint storage primitive for an already quiesced,
 * independently qualified network settlement. No live callers or schema
 * migration. It does not establish the owner, ticker, transfer, menu, region
 * or crash-restart reservations required before activation.
 *
 * <p>The single serializable commit spans the exact fuel operation metadata,
 * fuel inventory and all provisioned charge holders. Failed/ambiguous commits
 * require an identical immutable plan and independent readback before any
 * attempt to resume a live fuel operation. Missing generation tokens refuse
 * old worlds rather than inventing an owner.
 */
final class SqlNetworkSettlementTransaction {
    private SqlNetworkSettlementTransaction() {}

    enum Result {
        COMMITTED,
        ALREADY_COMMITTED
    }

    static Result execute(Connection connection, String prefix, NetworkSettlementBatch batch) throws SQLException {
        Objects.requireNonNull(batch, "batch");
        boolean mysql = SqlFuelCheckpointTransaction.validateConnection(connection, prefix);
        if (mysql) {
            for (String value : batch.fuel().after().data().values()) {
                if (value.getBytes(StandardCharsets.UTF_8).length > 65_535) {
                    throw new SQLException("Network checkpoint exceeds MySQL TEXT capacity");
                }
            }
        }
        return SqlFuelCheckpointTransaction.inTransaction(connection, () -> compareAndWrite(connection, prefix, batch));
    }

    /**
     * Independent all-owner readback of the exact immutable plan. No DML,
     * cache publication, reward delivery or implicit replay is allowed here.
     * Unchanged BEFORE is not permission for a new revision; mixed states
     * and retired generations throw without modifying any data.
     */
    static NetworkSettlementBatch.StoredState inspect(
            Connection connection, String prefix, NetworkSettlementBatch batch) throws SQLException {
        Objects.requireNonNull(batch, "batch");
        SqlFuelCheckpointTransaction.validateConnection(connection, prefix);
        return SqlFuelCheckpointTransaction.inTransaction(connection, () -> {
            var fuel = batch.fuel();
            String recordTable = prefix + "block_record";
            String dataTable = prefix + "block_data";
            SqlFuelCheckpointTransaction.requireParent(
                    connection, recordTable, fuel.location(), fuel.chunk(), fuel.slimefunId());
            var source = FuelCheckpointBatch.State.fromStored(
                    SqlFuelCheckpointTransaction.readData(connection, dataTable, fuel.location()),
                    SqlFuelCheckpointTransaction.readInventory(
                            connection, prefix + "block_inventory", fuel.location()));
            boolean allBefore = fuel.before().matches(source.data(), source.inventory());
            boolean allAfter = fuel.after().matches(source.data(), source.inventory());
            for (var account : batch.accounts()) {
                SqlFuelCheckpointTransaction.requireParent(
                        connection, recordTable, account.location(), account.chunk(), account.slimefunId());
                var charge = readAccount(connection, dataTable, account.location());
                if (!account.storedGeneration().equals(charge.generation())) {
                    throw new SQLException("Network settlement owner changed or is unprovisioned");
                }
                allBefore &= account.beforeCharge().equals(charge.charge());
                allAfter &= account.afterCharge().equals(charge.charge());
            }
            if (allAfter) {
                return NetworkSettlementBatch.StoredState.AFTER;
            }
            if (allBefore) {
                return NetworkSettlementBatch.StoredState.BEFORE;
            }
            throw new SQLException("Mixed or stale network settlement state; no replay authorized");
        });
    }

    private static Result compareAndWrite(Connection connection, String prefix, NetworkSettlementBatch batch)
            throws SQLException {
        FuelCheckpointBatch fuel = batch.fuel();
        String recordTable = prefix + "block_record";
        String dataTable = prefix + "block_data";
        String inventoryTable = prefix + "block_inventory";

        // Check every participant and complete prior state before changing one
        // row. Mixed before/after states are neither retry success nor admission.
        SqlFuelCheckpointTransaction.requireParent(
                connection, recordTable, fuel.location(), fuel.chunk(), fuel.slimefunId());
        var storedSource = FuelCheckpointBatch.State.fromStored(
                SqlFuelCheckpointTransaction.readData(connection, dataTable, fuel.location()),
                SqlFuelCheckpointTransaction.readInventory(connection, inventoryTable, fuel.location()));
        boolean allBefore = fuel.before().matches(storedSource.data(), storedSource.inventory());
        boolean allAfter = fuel.after().matches(storedSource.data(), storedSource.inventory());
        List<AccountState> actual = new ArrayList<>(batch.accounts().size());
        for (var account : batch.accounts()) {
            SqlFuelCheckpointTransaction.requireParent(
                    connection, recordTable, account.location(), account.chunk(), account.slimefunId());
            var state = readAccount(connection, dataTable, account.location());
            if (!account.storedGeneration().equals(state.generation())) {
                throw new SQLException("Unprovisioned or retired network energy account");
            }
            actual.add(state);
            allBefore &= account.beforeCharge().equals(state.charge());
            allAfter &= account.afterCharge().equals(state.charge());
        }
        if (allAfter) {
            return Result.ALREADY_COMMITTED;
        }
        if (!allBefore) {
            throw new SQLException("Network account or fuel checkpoint changed; no partial replay permitted");
        }

        // Existing production checkpoint method is deliberately re-used inside
        // this one transaction: no separate fuel commit or new revision here.
        SqlFuelCheckpointTransaction.compareAndWrite(connection, prefix, fuel);
        try (var update = connection.prepareStatement(
                "UPDATE " + dataTable + " SET data_val=? WHERE loc=? AND data_key=? AND data_val=?")) {
            for (var account : batch.accounts()) {
                update.setString(1, account.afterCharge());
                update.setString(2, account.location());
                update.setString(3, FuelCheckpointBatch.CHARGE);
                update.setString(4, account.beforeCharge());
                if (update.executeUpdate() != 1) {
                    throw new SQLException("Network charge update raced with another writer");
                }
            }
        }

        SqlFuelCheckpointTransaction.requireParent(
                connection, recordTable, fuel.location(), fuel.chunk(), fuel.slimefunId());
        if (!fuel.after().matches(
                SqlFuelCheckpointTransaction.readData(connection, dataTable, fuel.location()),
                SqlFuelCheckpointTransaction.readInventory(connection, inventoryTable, fuel.location()))) {
            throw new SQLException("Fuel checkpoint was not committed as staged");
        }
        for (var account : batch.accounts()) {
            SqlFuelCheckpointTransaction.requireParent(
                    connection, recordTable, account.location(), account.chunk(), account.slimefunId());
            var state = readAccount(connection, dataTable, account.location());
            if (!account.storedGeneration().equals(state.generation())
                    || !account.afterCharge().equals(state.charge())) {
                throw new SQLException("Network account did not match the exact settlement readback");
            }
        }
        return Result.COMMITTED;
    }

    private record AccountState(String generation, String charge) {}

    private static AccountState readAccount(Connection connection, String table, String location) throws SQLException {
        String generation = null;
        String charge = null;
        try (var select = connection.prepareStatement("SELECT loc,data_key,data_val FROM " + table + " WHERE loc=?")) {
            select.setString(1, location);
            try (var rows = select.executeQuery()) {
                while (rows.next()) {
                    if (!location.equals(rows.getString(1))) {
                        throw new SQLException("Inexact stored network participant owner");
                    }
                    String key = rows.getString(2);
                    if (key == null) {
                        continue;
                    }
                    // This initial batch owns exactly one fuel checkpoint. A second
                    // tracked fuel owner cannot be treated as a charge-only account:
                    // changing its charge would bypass its own revision and handoff.
                    if (FuelCheckpointBatch.isTrackingKey(key)) {
                        throw new SQLException("Tracked fuel owner requires its own checkpoint settlement");
                    }
                    // Only the exact first-generation owner key is understood
                    // by this charge-only transaction. A future network
                    // namespace field, even if this old binary does not know
                    // its meaning, could carry extra custody or revision
                    // state. Never debit or recredit that account blindly.
                    if (NetworkSettlementBatch.isTrackingKey(key)
                            && !NetworkSettlementBatch.ACCOUNT_GENERATION.equals(key)) {
                        throw new SQLException("Unknown or inexact network settlement tracking metadata");
                    }
                    boolean generationAlias =
                            key.strip().toLowerCase(Locale.ROOT).equals(NetworkSettlementBatch.ACCOUNT_GENERATION);
                    boolean chargeAlias = key.strip().toLowerCase(Locale.ROOT).equals(FuelCheckpointBatch.CHARGE);
                    if (generationAlias || chargeAlias) {
                        if (!key.equals(generationAlias
                                ? NetworkSettlementBatch.ACCOUNT_GENERATION
                                : FuelCheckpointBatch.CHARGE)) {
                            throw new SQLException("Inexact network settlement reserved metadata key");
                        }
                        String value = rows.getString(3);
                        if (value == null) {
                            throw new SQLException("Missing network account persisted value");
                        }
                        if (generationAlias) {
                            if (generation != null) {
                                throw new SQLException("Duplicated network account generation");
                            }
                            generation = value;
                        } else {
                            if (charge != null) {
                                throw new SQLException("Duplicated network account charge");
                            }
                            charge = value;
                        }
                    }
                }
            }
        }
        if (generation == null || charge == null) {
            throw new SQLException("Missing exact network account generation or charge");
        }
        return new AccountState(generation, charge);
    }
}
