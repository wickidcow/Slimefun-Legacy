package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BlockIdentityStore.Change;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;

/** Operates on a dedicated pool connection. The caller evicts a failed connection before returning it. */
final class SqlBlockIdentityTransaction {
    private SqlBlockIdentityTransaction() {}

    private static String ownerColumn(Change change) {
        return SqlUtils.mapField(
                change.scope() == DataScope.BLOCK_RECORD ? FieldKey.LOCATION : FieldKey.UNIVERSAL_UUID);
    }

    static void execute(Connection connection, String prefix, List<Change> changes) throws SQLException {
        if (!prefix.matches("[a-zA-Z0-9_]*")) throw new IllegalArgumentException("Invalid SQL table prefix");
        if (!connection.getAutoCommit() || !connection.getMetaData().supportsTransactions()) {
            throw new SQLException("Block ID migration requires a dedicated transactional connection");
        }
        String product = connection.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT);
        boolean sqlite = product.equals("sqlite");
        boolean mysql = product.equals("mysql") || product.equals("mariadb");
        if (mysql) {
            for (var scope : changes.stream().map(Change::scope).distinct().toList()) {
                try (var engine = connection.prepareStatement(
                        "SELECT engine FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?")) {
                    engine.setString(1, SqlUtils.mapTable(scope, prefix));
                    try (var rows = engine.executeQuery()) {
                        if (!rows.next() || !"InnoDB".equalsIgnoreCase(rows.getString(1)) || rows.next()) {
                            throw new SQLException("Block ID migration requires transactional InnoDB tables");
                        }
                    }
                }
            }
        } else if (!sqlite && !product.equals("postgresql")) {
            throw new SQLException("Unsupported block ID migration database");
        }

        connection.setAutoCommit(false);
        try {
            for (var change : changes) {
                String table = SqlUtils.mapTable(change.scope(), prefix);
                String key = ownerColumn(change);
                // Keep the indexed owner lookup. SQLite can inherit NOCASE or RTRIM from a restored
                // schema, so also compare both text values with binary collation before any trigger runs.
                String exact = mysql ? "BINARY " : "";
                String predicate = sqlite
                        ? key + " = ? AND " + key + " COLLATE BINARY = ? AND sf_id COLLATE BINARY = ?"
                        : exact + key + " = ? AND " + exact + "sf_id = ?";
                String sql = "UPDATE " + table + " SET sf_id = ? WHERE " + predicate;
                try (var update = connection.prepareStatement(sql)) {
                    update.setString(1, change.replacementId());
                    update.setString(2, change.key());
                    if (sqlite) update.setString(3, change.key());
                    update.setString(sqlite ? 4 : 3, change.expectedId());
                    if (update.executeUpdate() != 1) throw new SQLException("Missing, stale or ambiguous block ID");
                }
            }
            // Check the final state of the entire batch, including any changes made by database triggers.
            for (var change : changes) {
                String table = SqlUtils.mapTable(change.scope(), prefix);
                String key = ownerColumn(change);
                try (var query = connection.prepareStatement(
                        "SELECT " + key + ", sf_id FROM " + table + " WHERE " + key + " = ?")) {
                    query.setString(1, change.key());
                    try (var rows = query.executeQuery()) {
                        if (!rows.next()
                                || !change.key().equals(rows.getString(1))
                                || !change.replacementId().equals(rows.getString(2))
                                || rows.next()) {
                            throw new SQLException("Block ID verification failed");
                        }
                    }
                }
            }
            connection.commit();
        } catch (SQLException | RuntimeException | Error failure) {
            try {
                connection.rollback();
            } catch (SQLException | RuntimeException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            throw failure;
        }
        connection.setAutoCommit(true);
    }
}
