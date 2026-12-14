package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch;
import com.zaxxer.hikari.HikariDataSource;
import java.util.Objects;

/**
 * Reuse the proven fuel-checkpoint lease contract for one complete network
 * storage transaction. An ambiguous commit evicts the connection; no retry,
 * repayment or owner-custody release occurs inside this helper.
 */
final class SqlNetworkSettlementStore {
    private SqlNetworkSettlementStore() {}

    static NetworkSettlementBatch.StoredState inspect(
            HikariDataSource pool, String prefix, NetworkSettlementBatch batch) {
        Objects.requireNonNull(batch, "batch");
        return SqlFuelCheckpointStore.withLease(
                pool, connection -> SqlNetworkSettlementTransaction.inspect(connection, prefix, batch));
    }

    static NetworkSettlementBatch.CommitResult commit(
            HikariDataSource pool, String prefix, NetworkSettlementBatch batch) {
        Objects.requireNonNull(batch, "batch");
        return SqlFuelCheckpointStore.withLease(
                pool,
                connection -> switch (SqlNetworkSettlementTransaction.execute(connection, prefix, batch)) {
                    case COMMITTED -> NetworkSettlementBatch.CommitResult.COMMITTED;
                    case ALREADY_COMMITTED -> NetworkSettlementBatch.CommitResult.ALREADY_COMMITTED;
                });
    }
}
