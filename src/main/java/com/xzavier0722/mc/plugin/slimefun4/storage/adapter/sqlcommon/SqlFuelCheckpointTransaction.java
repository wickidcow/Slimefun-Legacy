package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * First transactional persistence primitive for a quiesced, provisioned normal
 * block. Deliberately SQLite-only until the other dialects and adapter wiring
 * have been qualified. No runtime caller or schema change.
 */
final class SqlFuelCheckpointTransaction {
    private SqlFuelCheckpointTransaction() {}

    enum Result {
        COMMITTED,
        ALREADY_COMMITTED
    }

    static Result execute(Connection connection, String prefix, FuelCheckpointBatch batch) throws SQLException {
        Objects.requireNonNull(batch);
        if (prefix == null || !prefix.matches("[A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("Unsafe fuel checkpoint table prefix");
        }
        if (!connection.getAutoCommit()
                || !"SQLite".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())
                || !connection.getMetaData().supportsTransactions()
                || connection.getTransactionIsolation() != Connection.TRANSACTION_SERIALIZABLE) {
            throw new SQLException("Fuel checkpoints require a dedicated serializable SQLite connection");
        }
        boolean beginAttempted = false;
        boolean resolved = false;
        Throwable failure = null;
        try {
            beginAttempted = true;
            connection.setAutoCommit(false);
            Result result = compareAndWrite(connection, prefix, batch);
            connection.commit();
            resolved = true;
            return result;
        } catch (SQLException | RuntimeException | Error cause) {
            failure = cause;
            if (beginAttempted) {
                try {
                    connection.rollback();
                    resolved = true;
                } catch (SQLException | RuntimeException | Error rollbackFailure) {
                    cause.addSuppressed(rollbackFailure);
                    abort(connection, cause);
                }
            }
            // A failed commit may have succeeded. The caller must retain the
            // same immutable plan and revision and verify on an exact retry.
            throw cause;
        } finally {
            // Switching auto-commit on can itself commit; never do this if the
            // outcome of rollback is unresolved.
            if (beginAttempted && resolved) {
                try {
                    connection.setAutoCommit(true);
                } catch (SQLException | RuntimeException resetFailure) {
                    abort(connection, resetFailure);
                    if (failure != null) {
                        failure.addSuppressed(resetFailure);
                    } else {
                        throw resetFailure;
                    }
                }
            }
        }
    }

    private static Result compareAndWrite(Connection connection, String prefix, FuelCheckpointBatch batch)
            throws SQLException {
        String loc = batch.location();
        String records = prefix + "block_record";
        String data = prefix + "block_data";
        String inventory = prefix + "block_inventory";
        requireParent(connection, records, batch);
        Map<String, String> storedData = readData(connection, data, loc);
        Map<Integer, byte[]> storedInventory = readInventory(connection, inventory, loc);
        if (batch.after().matches(storedData, storedInventory)) {
            return Result.ALREADY_COMMITTED;
        }
        if (!batch.before().matches(storedData, storedInventory)) {
            throw new SQLException("Fuel checkpoint state changed; no rows were overwritten");
        }

        // Change only the reserved metadata and changed physical slots. Do not
        // touch unrelated KV or re-encode unchanged historical inventory rows.
        try (var delete = connection.prepareStatement("DELETE FROM " + data + " WHERE loc=? AND data_key=?");
                var insert = connection.prepareStatement(
                        "INSERT INTO " + data + " (loc,data_key,data_val) VALUES (?,?,?)")) {
            for (String key : FuelCheckpointBatch.KEYS) {
                String oldValue = storedData.get(key);
                String newValue = batch.after().data().get(key);
                if (Objects.equals(oldValue, newValue)) {
                    continue;
                }
                if (oldValue != null) {
                    delete.setString(1, loc);
                    delete.setString(2, key);
                    requireOne(delete.executeUpdate());
                }
                if (newValue != null) {
                    insert.setString(1, loc);
                    insert.setString(2, key);
                    insert.setString(3, newValue);
                    requireOne(insert.executeUpdate());
                }
            }
        }
        Map<Integer, byte[]> nextInventory = batch.after().inventory();
        try (var delete = connection.prepareStatement("DELETE FROM " + inventory + " WHERE loc=? AND i_slot=?");
                var insert = connection.prepareStatement(
                        "INSERT INTO " + inventory + " (loc,i_slot,i_item) VALUES (?,?,?)")) {
            for (int slot = 0; slot < 54; slot++) {
                byte[] oldValue = storedInventory.get(slot);
                byte[] newValue = nextInventory.get(slot);
                if (Arrays.equals(oldValue, newValue)) {
                    continue;
                }
                if (oldValue != null) {
                    delete.setString(1, loc);
                    delete.setInt(2, slot);
                    requireOne(delete.executeUpdate());
                }
                if (newValue != null) {
                    insert.setString(1, loc);
                    insert.setInt(2, slot);
                    insert.setBytes(3, newValue);
                    requireOne(insert.executeUpdate());
                }
            }
        }
        requireParent(connection, records, batch);
        if (!batch.after().matches(readData(connection, data, loc), readInventory(connection, inventory, loc))) {
            throw new SQLException("Fuel checkpoint transaction did not produce the exact staged state");
        }
        return Result.COMMITTED;
    }

    private static void requireParent(Connection connection, String table, FuelCheckpointBatch batch)
            throws SQLException {
        try (var statement = connection.prepareStatement("SELECT sf_id,chunk FROM " + table + " WHERE loc=?")) {
            statement.setString(1, batch.location());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()
                        || !batch.slimefunId().equals(rows.getString(1))
                        || !batch.chunk().equals(rows.getString(2))
                        || rows.next()) {
                    throw new SQLException("Fuel checkpoint block parent no longer matches");
                }
            }
        }
    }

    private static Map<String, String> readData(Connection connection, String table, String location)
            throws SQLException {
        Map<String, String> data = new HashMap<>();
        try (var statement = connection.prepareStatement("SELECT data_key,data_val FROM " + table + " WHERE loc=?")) {
            statement.setString(1, location);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    String key = rows.getString(1);
                    if (key != null && FuelCheckpointBatch.KEYS.contains(key)) {
                        String value = rows.getString(2);
                        if (value == null || data.putIfAbsent(key, value) != null) {
                            throw new SQLException("Invalid or duplicated fuel checkpoint metadata");
                        }
                    }
                }
            }
        }
        return data;
    }

    private static Map<Integer, byte[]> readInventory(Connection connection, String table, String location)
            throws SQLException {
        Map<Integer, byte[]> inventory = new HashMap<>();
        try (var statement = connection.prepareStatement("SELECT i_slot,i_item FROM " + table + " WHERE loc=?")) {
            statement.setString(1, location);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    int slot = rows.getInt(1);
                    byte[] bytes = rows.getBytes(2);
                    if (slot < 0 || slot >= 54
                            || !Integer.toString(slot).equals(rows.getString(1))
                            || bytes == null
                            || inventory.putIfAbsent(slot, bytes) != null) {
                        throw new SQLException("Invalid or duplicated persisted fuel checkpoint inventory slot");
                    }
                }
            }
        }
        return inventory;
    }

    private static void requireOne(int affected) throws SQLException {
        if (affected != 1) {
            throw new SQLException("Unexpected number of modified fuel checkpoint rows");
        }
    }

    private static void abort(Connection connection, Throwable failure) {
        try {
            connection.abort(Runnable::run);
        } catch (SQLException | RuntimeException | Error abortFailure) {
            failure.addSuppressed(abortFailure);
        }
    }
}
