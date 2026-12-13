package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

/**
 * Pool boundary for an already quiesced and fenced plan. Borrow one connection
 * for the entire transaction; never expose intermediate state or invent retry
 * revisions. Database acknowledgement alone does not authorize live restoration.
 */
final class SqlFuelCheckpointStore {
    private SqlFuelCheckpointStore() {}

    static FuelCheckpointBatch.CommitResult commit(
            HikariDataSource pool, String prefix, FuelCheckpointBatch batch) {
        Objects.requireNonNull(batch, "batch");
        return withLease(pool, connection -> switch (SqlFuelCheckpointTransaction.execute(connection, prefix, batch)) {
            case COMMITTED -> FuelCheckpointBatch.CommitResult.COMMITTED;
            case ALREADY_COMMITTED -> FuelCheckpointBatch.CommitResult.ALREADY_COMMITTED;
        });
    }

    static FuelCheckpointBatch.State read(
            HikariDataSource pool, String prefix, String location, String chunk, String slimefunId) {
        return withLease(pool,
                connection -> SqlFuelCheckpointTransaction.read(connection, prefix, location, chunk, slimefunId));
    }

    @FunctionalInterface
    private interface LeaseOperation<T> {
        T run(Connection connection) throws SQLException;
    }

    private static <T> T withLease(HikariDataSource pool, LeaseOperation<T> operation) {
        Objects.requireNonNull(pool, "pool");
        try (Connection connection = pool.getConnection()) {
            try {
                // Never commit or silently alter a transaction inherited from an
                // incompatible pool configuration. The transaction owns the lease.
                if (!connection.getAutoCommit() || connection.isReadOnly()) {
                    throw new SQLException("Fuel checkpoint requires a writable auto-commit connection");
                }
                int previousIsolation = connection.getTransactionIsolation();
                if (previousIsolation != Connection.TRANSACTION_SERIALIZABLE) {
                    connection.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
                }
                T result = operation.run(connection);
                // execute returns only after commit and auto-commit restoration.
                // Restore the borrowed connection's original isolation before it
                // becomes available to unrelated inventory/metadata operations.
                if (!connection.getAutoCommit() || connection.isReadOnly()) {
                    throw new SQLException("Fuel checkpoint connection did not return to writable auto-commit");
                }
                if (connection.getTransactionIsolation() != previousIsolation) {
                    connection.setTransactionIsolation(previousIsolation);
                }
                if (connection.getTransactionIsolation() != previousIsolation) {
                    throw new SQLException("Fuel checkpoint connection isolation could not be restored");
                }
                return result;
            } catch (SQLException | RuntimeException | Error failure) {
                // An exception from commit, rollback or reset is not a reliable
                // indication of the stored state. Retire this lease, never retry
                // internally, and preserve the original exception and plan.
                try {
                    pool.evictConnection(connection);
                } catch (RuntimeException | Error evictionFailure) {
                    if (evictionFailure != failure) {
                        failure.addSuppressed(evictionFailure);
                    }
                }
                throw failure;
            }
        } catch (SQLException failure) {
            // This also covers acquisition or close failures. Return no durable
            // acknowledgement unless the complete try-with-resources succeeds.
            throw new IllegalStateException(
                    "Atomic fuel checkpoint operation could not be confirmed; retain any exact pending plan for reconciliation",
                    failure);
        }
    }
}
