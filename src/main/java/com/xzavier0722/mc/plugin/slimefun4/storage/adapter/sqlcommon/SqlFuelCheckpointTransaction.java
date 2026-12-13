package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Transactional persistence primitive for a quiesced, provisioned normal
 * block. Explicit SQLite, PostgreSQL and transactional MySQL/MariaDB contracts.
 * External database qualification and adapter/lifecycle wiring are separate
 * gates. No runtime caller or schema change.
 */
final class SqlFuelCheckpointTransaction {
    private SqlFuelCheckpointTransaction() {}

    enum Result {
        COMMITTED,
        ALREADY_COMMITTED
    }

    static Result execute(Connection connection, String prefix, FuelCheckpointBatch batch) throws SQLException {
        Objects.requireNonNull(batch);
        boolean mysql = validateConnection(connection, prefix);
        if (mysql) {
            // Existing block_data.data_val is TEXT, not MEDIUMTEXT. Bound the
            // actual encoded SQL bytes, including any coordinator Base64 layer.
            for (String value : batch.after().data().values()) {
                if (value.getBytes(StandardCharsets.UTF_8).length > 65_535) {
                    throw new SQLException("Fuel checkpoint exceeds existing MySQL TEXT capacity");
                }
            }
        }
        return inTransaction(connection, () -> compareAndWrite(connection, prefix, batch));
    }

    /**
     * Consistent parent/metadata/inventory read using one serializable transaction.
     * No DML, generation allocation, legacy decoding or runtime activation.
     */
    static FuelCheckpointBatch.State read(
            Connection connection, String prefix, String location, String chunk, String slimefunId)
            throws SQLException {
        Objects.requireNonNull(location, "location");
        Objects.requireNonNull(chunk, "chunk");
        Objects.requireNonNull(slimefunId, "slimefunId");
        if (location.isBlank() || chunk.isBlank() || slimefunId.isBlank()) {
            throw new IllegalArgumentException("Missing fuel checkpoint parent identity");
        }
        validateConnection(connection, prefix);
        return inTransaction(connection, () -> {
            requireParent(connection, prefix + "block_record", location, chunk, slimefunId);
            return FuelCheckpointBatch.State.fromStored(
                    readData(connection, prefix + "block_data", location),
                    readInventory(connection, prefix + "block_inventory", location));
        });
    }

    private static boolean validateConnection(Connection connection, String prefix) throws SQLException {
        if (prefix == null || !prefix.matches("[A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("Unsafe fuel checkpoint table prefix");
        }
        var metadata = connection.getMetaData();
        if (!connection.getAutoCommit()
                || !metadata.supportsTransactions()
                || !metadata.supportsTransactionIsolationLevel(Connection.TRANSACTION_SERIALIZABLE)
                || connection.getTransactionIsolation() != Connection.TRANSACTION_SERIALIZABLE) {
            throw new SQLException("Fuel checkpoints require a dedicated serializable connection");
        }
        String product = metadata.getDatabaseProductName().toLowerCase(Locale.ROOT);
        boolean mysql = product.equals("mysql") || product.equals("mariadb");
        if (mysql) {
            requireInnoDb(connection, prefix);
        } else if (!product.equals("sqlite") && !product.equals("postgresql")) {
            throw new SQLException("No atomic fuel checkpoint contract is defined for this database");
        }
        return mysql;
    }

    @FunctionalInterface
    private interface Transaction<T> {
        T run() throws SQLException;
    }

    private static <T> T inTransaction(Connection connection, Transaction<T> transaction) throws SQLException {
        boolean beginAttempted = false;
        boolean resolved = false;
        Throwable failure = null;
        try {
            beginAttempted = true;
            connection.setAutoCommit(false);
            T result = transaction.run();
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
                } catch (SQLException | RuntimeException | Error resetFailure) {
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
        requireParent(connection, records, loc, batch.chunk(), batch.slimefunId());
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
        requireParent(connection, records, loc, batch.chunk(), batch.slimefunId());
        if (!batch.after().matches(readData(connection, data, loc), readInventory(connection, inventory, loc))) {
            throw new SQLException("Fuel checkpoint transaction did not produce the exact staged state");
        }
        return Result.COMMITTED;
    }

    private static void requireParent(
            Connection connection, String table, String location, String chunk, String slimefunId)
            throws SQLException {
        try (var statement = connection.prepareStatement("SELECT loc,sf_id,chunk FROM " + table + " WHERE loc=?")) {
            statement.setString(1, location);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()
                        || !location.equals(rows.getString(1))
                        || !slimefunId.equals(rows.getString(2))
                        || !chunk.equals(rows.getString(3))
                        || rows.next()) {
                    throw new SQLException("Fuel checkpoint block parent no longer matches");
                }
            }
        }
    }

    private static Map<String, String> readData(Connection connection, String table, String location)
            throws SQLException {
        Map<String, String> data = new HashMap<>();
        try (var statement = connection.prepareStatement("SELECT loc,data_key,data_val FROM " + table + " WHERE loc=?")) {
            statement.setString(1, location);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    // SQL collations can match a different case or padded
                    // representation. Never mutate an inexact stored owner.
                    if (!location.equals(rows.getString(1))) {
                        throw new SQLException("Inexact persisted fuel checkpoint owner");
                    }
                    String key = rows.getString(2);
                    if (key != null && !FuelCheckpointBatch.KEYS.contains(key)
                            && (FuelCheckpointBatch.isTrackingKey(key)
                                    || FuelCheckpointBatch.KEYS.contains(key.strip().toLowerCase(Locale.ROOT)))) {
                        throw new SQLException("Unknown or inexact reserved fuel checkpoint key");
                    }
                    if (key != null && FuelCheckpointBatch.KEYS.contains(key)) {
                        String value = rows.getString(3);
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
        try (var statement = connection.prepareStatement("SELECT loc,i_slot,i_item FROM " + table + " WHERE loc=?")) {
            statement.setString(1, location);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    int slot = rows.getInt(2);
                    byte[] bytes = rows.getBytes(3);
                    if (!location.equals(rows.getString(1)) || slot < 0 || slot >= 54
                            || !Integer.toString(slot).equals(rows.getString(2))
                            || bytes == null
                            || inventory.putIfAbsent(slot, bytes) != null) {
                        throw new SQLException("Invalid or duplicated persisted fuel checkpoint inventory slot");
                    }
                }
            }
        }
        return inventory;
    }

    private static void requireInnoDb(Connection connection, String prefix) throws SQLException {
        Set<String> expected = Set.of(prefix + "block_record", prefix + "block_data", prefix + "block_inventory");
        Set<String> found = new HashSet<>();
        try (var statement = connection.prepareStatement(
                "SELECT table_name,engine FROM information_schema.tables WHERE table_schema=DATABASE()"
                        + " AND table_name IN (?,?,?)")) {
            int index = 1;
            for (String table : expected) {
                statement.setString(index++, table);
            }
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    String table = rows.getString(1);
                    if (!expected.contains(table) || !found.add(table)
                            || !"InnoDB".equalsIgnoreCase(rows.getString(2))) {
                        throw new SQLException("Fuel checkpoint requires verified transactional InnoDB tables");
                    }
                }
            }
        }
        if (!found.equals(expected)) {
            throw new SQLException("Fuel checkpoint tables could not all be verified");
        }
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
