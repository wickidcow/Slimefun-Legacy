package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.OrdinaryRelocationStore.Observation;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.OrdinaryRelocationIntent;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Verifies the parent and opaque child payloads within one owned relocation transaction. */
final class SqlVerifiedBlockRelocation {

    private SqlVerifiedBlockRelocation() {}

    static void execute(Connection connection, String table, String source, String target, String chunk, String id)
            throws SQLException {
        execute(connection, table, source, target, chunk, id, null);
    }

    /**
     * Staged path: the caller must already have exclusive endpoint admission, settled writer scopes
     * and durable intent. A matching fingerprint is not proof of a live cache generation.
     */
    static void execute(Connection connection, String table, OrdinaryRelocationIntent intent) throws SQLException {
        Objects.requireNonNull(intent, "intent");
        execute(connection, table, intent.source(), intent.target(), intent.targetChunk(), intent.slimefunId(), intent);
    }

    static OrdinaryRelocationIntent capture(
            Connection connection,
            String table,
            UUID operationId,
            String source,
            String target,
            String sourceChunk,
            String targetChunk,
            String id)
            throws SQLException {
        var tables = tables(table, source, target);
        return transact(connection, tables, false, () -> {
            var before = snapshot(connection, tables, source);
            require(new Parent(id, sourceChunk).equals(before.parent), "Relocation source identity changed");
            require(snapshot(connection, tables, target).empty(), "Relocation destination is not empty");
            return OrdinaryRelocationIntent.capture(
                    operationId, source, target, sourceChunk, targetChunk, id, before.data, before.inventory);
        });
    }

    static Observation inspect(Connection connection, String table, OrdinaryRelocationIntent intent)
            throws SQLException {
        Objects.requireNonNull(intent, "intent");
        var tables = tables(table, intent.source(), intent.target());
        return transact(connection, tables, false, () -> {
            var source = snapshot(connection, tables, intent.source());
            var target = snapshot(connection, tables, intent.target());
            if (target.empty() && source.matches(intent, intent.sourceChunk())) {
                return Observation.SOURCE_MATCHES;
            }
            if (source.empty() && target.matches(intent, intent.targetChunk())) {
                return Observation.TARGET_MATCHES;
            }
            return Observation.CONFLICT;
        });
    }

    private static void execute(
            Connection connection,
            String table,
            String source,
            String target,
            String chunk,
            String id,
            OrdinaryRelocationIntent intent)
            throws SQLException {
        var tables = tables(table, source, target);
        transact(connection, tables, true, () -> {
            var before = snapshot(connection, tables, source);
            require(before.parent != null && id.equals(before.parent.id), "Relocation source identity changed");
            if (intent != null) {
                require(
                        before.matches(intent, intent.sourceChunk()),
                        "Relocation source no longer matches the staged intent");
            }
            require(snapshot(connection, tables, target).empty(), "Relocation destination is not empty");
            try (var statement = connection.prepareStatement(
                    "UPDATE " + table + " SET loc = ?, chunk = ? WHERE loc = ? AND sf_id = ?")) {
                statement.setString(1, target);
                statement.setString(2, chunk);
                statement.setString(3, source);
                statement.setString(4, id);
                require(statement.executeUpdate() == 1, "Relocation did not update exactly one parent");
            }
            require(snapshot(connection, tables, source).empty(), "Relocation left source rows behind");
            var after = snapshot(connection, tables, target);
            require(
                    new Parent(id, chunk).equals(after.parent) && before.sameChildren(after),
                    "Relocation destination did not preserve exact parent and child records");
            return null;
        });
    }

    private static Tables tables(String table, String source, String target) {
        if (!table.matches("[A-Za-z0-9_]*block_record") || source.equals(target)) {
            throw new IllegalArgumentException("Invalid block relocation table or endpoints");
        }
        String prefix = table.substring(0, table.length() - "block_record".length());
        return new Tables(table, prefix + "block_data", prefix + "block_inventory");
    }

    @FunctionalInterface
    private interface TransactionWork<T> {
        T run() throws SQLException;
    }

    private static <T> T transact(Connection connection, Tables tables, boolean write, TransactionWork<T> work)
            throws SQLException {
        require(connection.getAutoCommit(), "Block relocation requires an owned transaction");
        var metadata = connection.getMetaData();
        require(
                metadata.supportsTransactions()
                        && metadata.supportsTransactionIsolationLevel(Connection.TRANSACTION_SERIALIZABLE),
                "Block relocation requires serializable transactions");
        requireTransactionalTables(connection, tables);

        int isolation = connection.getTransactionIsolation();
        boolean beginAttempted = false;
        boolean resolved = false;
        Throwable failure = null;
        try {
            connection.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            beginAttempted = true;
            connection.setAutoCommit(false);
            T result = work.run();
            if (write) {
                connection.commit();
            } else {
                // An observation must not commit anything, including on a pooled connection.
                connection.rollback();
            }
            resolved = true;
            return result;
        } catch (SQLException | RuntimeException | Error cause) {
            failure = cause;
            if (beginAttempted) {
                try {
                    connection.rollback();
                    resolved = true;
                } catch (SQLException | RuntimeException rollbackFailure) {
                    cause.addSuppressed(rollbackFailure);
                    // Resetting auto-commit after an uncertain rollback could commit partial writes.
                    try {
                        connection.abort(Runnable::run);
                    } catch (SQLException | RuntimeException abortFailure) {
                        cause.addSuppressed(abortFailure);
                    }
                }
            }
            // Even when rollback returned normally, a thrown commit can be ambiguous. The
            // controller must not interpret this exception as proof that the source still owns the data.
            throw cause;
        } finally {
            if (!beginAttempted || resolved) {
                try {
                    if (beginAttempted) connection.setAutoCommit(true);
                    if (connection.getTransactionIsolation() != isolation) {
                        connection.setTransactionIsolation(isolation);
                    }
                } catch (SQLException | RuntimeException cleanupFailure) {
                    if (failure != null) {
                        failure.addSuppressed(cleanupFailure);
                    } else {
                        throw cleanupFailure;
                    }
                }
            }
        }
    }

    private static Snapshot snapshot(Connection connection, Tables tables, String location) throws SQLException {
        Parent parent = null;
        try (var statement =
                connection.prepareStatement("SELECT loc, sf_id, chunk FROM " + tables.parent + " WHERE loc = ?")) {
            statement.setString(1, location);
            try (var rows = statement.executeQuery()) {
                if (rows.next()) {
                    require(location.equals(rows.getString(1)), "Relocation parent location is not exact");
                    parent = new Parent(rows.getString(2), rows.getString(3));
                    require(parent.id != null && parent.chunk != null && !rows.next(), "Invalid relocation parent");
                }
            }
        }
        Map<String, String> data = new HashMap<>();
        try (var statement =
                connection.prepareStatement("SELECT loc, data_key, data_val FROM " + tables.data + " WHERE loc = ?")) {
            statement.setString(1, location);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    String key = rows.getString(2);
                    String value = rows.getString(3);
                    require(
                            location.equals(rows.getString(1))
                                    && key != null
                                    && value != null
                                    && !data.containsKey(key),
                            "Invalid or duplicated relocation metadata");
                    data.put(key, value);
                }
            }
        }
        Map<Integer, byte[]> inventory = new HashMap<>();
        try (var statement =
                connection.prepareStatement("SELECT loc, i_slot, i_item FROM " + tables.inventory + " WHERE loc = ?")) {
            statement.setString(1, location);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    String storedSlot = rows.getString(2);
                    int slot;
                    try {
                        slot = Integer.parseInt(storedSlot);
                    } catch (NumberFormatException invalidSlot) {
                        throw new SQLException("Invalid relocation inventory slot", invalidSlot);
                    }
                    require(
                            slot >= 0 && slot < 54 && Integer.toString(slot).equals(storedSlot),
                            "Invalid relocation inventory slot");
                    byte[] item = rows.getBytes(3);
                    require(
                            location.equals(rows.getString(1)) && item != null && !inventory.containsKey(slot),
                            "Invalid or duplicated relocation inventory entry");
                    inventory.put(slot, item.clone());
                }
            }
        }
        return new Snapshot(parent, data, inventory);
    }

    private static void requireTransactionalTables(Connection connection, Tables tables) throws SQLException {
        String product = connection.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT);
        if (product.contains("mysql") || product.contains("mariadb")) {
            try (var statement = connection.prepareStatement(
                    "SELECT table_name, engine FROM information_schema.tables WHERE table_schema = DATABASE()"
                            + " AND table_name IN (?, ?, ?)")) {
                statement.setString(1, tables.parent);
                statement.setString(2, tables.data);
                statement.setString(3, tables.inventory);
                var expected = new HashSet<>(List.of(tables.parent, tables.data, tables.inventory));
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        require(
                                expected.remove(rows.getString(1)) && "InnoDB".equalsIgnoreCase(rows.getString(2)),
                                "Block relocation requires exact transactional InnoDB tables");
                    }
                }
                require(expected.isEmpty(), "Block relocation tables could not all be verified");
            }
        } else {
            require(product.contains("sqlite") || product.contains("postgresql"), "Unsupported relocation database");
        }
    }

    private static void require(boolean condition, String message) throws SQLException {
        if (!condition) throw new SQLException(message);
    }

    private record Tables(String parent, String data, String inventory) {}

    private record Parent(String id, String chunk) {}

    private record Snapshot(Parent parent, Map<String, String> data, Map<Integer, byte[]> inventory) {
        boolean empty() {
            return parent == null && data.isEmpty() && inventory.isEmpty();
        }

        boolean matches(OrdinaryRelocationIntent intent, String chunk) {
            return new Parent(intent.slimefunId(), chunk).equals(parent) && intent.matchesChildren(data, inventory);
        }

        boolean sameChildren(Snapshot other) {
            if (!data.equals(other.data) || !inventory.keySet().equals(other.inventory.keySet())) return false;
            for (var entry : inventory.entrySet()) {
                if (!Arrays.equals(entry.getValue(), other.inventory.get(entry.getKey()))) return false;
            }
            return true;
        }
    }
}
