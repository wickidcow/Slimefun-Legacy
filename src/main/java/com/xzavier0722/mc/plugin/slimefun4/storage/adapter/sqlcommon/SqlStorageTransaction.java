package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;

final class SqlStorageTransaction {
    private SqlStorageTransaction() {}

    static String requireTransactionalTables(Connection db, String prefix) throws SQLException {
        if (!prefix.matches("[a-zA-Z0-9_]*")
                || !db.getAutoCommit()
                || !db.getMetaData().supportsTransactions()) {
            throw new SQLException("Block storage needs a dedicated transactional connection");
        }
        String product = db.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT);
        boolean mysql = product.equals("mysql") || product.equals("mariadb");
        boolean sqlite = product.equals("sqlite");
        if (mysql) {
            try (var engine = db.prepareStatement(
                    "SELECT engine FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?")) {
                for (String table : new String[] {"block_record", "block_data", "block_inventory"}) {
                    engine.setString(1, prefix + table);
                    try (var rows = engine.executeQuery()) {
                        if (!rows.next() || !"InnoDB".equalsIgnoreCase(rows.getString(1)) || rows.next()) {
                            throw new SQLException("Storage verification requires transactional InnoDB tables");
                        }
                    }
                }
            }
        } else if (!sqlite && !product.equals("postgresql")) {
            throw new SQLException("Unknown Block storage dialect");
        }
        return product;
    }
}
