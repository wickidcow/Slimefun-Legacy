package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.Ie2StorageStore.Snapshot;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** All statements use the same dedicated connection. No Bukkit objects or callbacks on this worker. */
final class SqlIe2Storage {
    private SqlIe2Storage() {}

    static void execute(Connection db, String prefix, Snapshot save) throws SQLException {
        SqlStorageTransaction.requireTransactionalTables(db, prefix);
        int isolation = db.getTransactionIsolation();
        if (isolation != Connection.TRANSACTION_SERIALIZABLE)
            db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
        db.setAutoCommit(false);
        try {
            try (var owner =
                    db.prepareStatement("SELECT loc,chunk,sf_id FROM " + prefix + "block_record WHERE loc=?")) {
                owner.setString(1, save.location());
                try (var rows = owner.executeQuery()) {
                    if (!rows.next()
                            || !save.location().equals(rows.getString(1))
                            || !save.chunk().equals(rows.getString(2))
                            || !save.id().equals(rows.getString(3))
                            || rows.next()) throw new SQLException("IE2 owner changed");
                }
            }
            String loc = save.location();
            var slots = save.slots();
            // Do not rewrite unchanged historical templates. Null entries are explicit removals.
            if (!save.fields().isEmpty()) {
                var fields = ledger(db, prefix, loc);
                try (var del = db.prepareStatement("DELETE FROM " + prefix + "block_data WHERE loc=? AND data_key=?");
                        var put = db.prepareStatement(
                                "INSERT INTO " + prefix + "block_data (loc,data_key,data_val) VALUES (?,?,?)")) {
                    for (var field : save.fields().entrySet()) {
                        if (field.getValue().equals(fields.get(field.getKey()))) continue;
                        del.setString(1, loc);
                        del.setString(2, field.getKey());
                        del.executeUpdate();
                        put.setString(1, loc);
                        put.setString(2, field.getKey());
                        put.setString(3, field.getValue());
                        if (put.executeUpdate() != 1) throw new SQLException("IE2 ledger write failed");
                    }
                }
            }
            if (!slots.isEmpty()) {
                try (var del = db.prepareStatement(
                                "DELETE FROM " + prefix + "block_inventory WHERE loc=? AND i_slot=?");
                        var put = db.prepareStatement(
                                "INSERT INTO " + prefix + "block_inventory (loc,i_slot,i_item) VALUES (?,?,?)")) {
                    for (var slot : slots.entrySet()) {
                        del.setString(1, loc);
                        del.setInt(2, slot.getKey());
                        if (del.executeUpdate() > 1) throw new SQLException("Ambiguous IE2 inventory");
                        if (slot.getValue() == null) continue;
                        put.setString(1, loc);
                        put.setInt(2, slot.getKey());
                        put.setBytes(3, slot.getValue());
                        if (put.executeUpdate() != 1) throw new SQLException("IE2 inventory write failed");
                    }
                }
                var expected = new HashMap<>(slots);
                try (var read = db.prepareStatement(
                        "SELECT loc,i_slot,i_item FROM " + prefix + "block_inventory WHERE loc=?")) {
                    read.setString(1, loc);
                    try (var rows = read.executeQuery()) {
                        while (rows.next()) {
                            int slot = rows.getInt(2);
                            if (!loc.equals(rows.getString(1))) throw new SQLException("Ambiguous IE2 location");
                            if (slots.containsKey(slot)
                                    && (!expected.containsKey(slot)
                                            || expected.get(slot) == null
                                            || !Arrays.equals(expected.remove(slot), rows.getBytes(3))))
                                throw new SQLException("IE2 slot readback failed");
                        }
                    }
                }
                if (expected.values().stream().anyMatch(java.util.Objects::nonNull))
                    throw new SQLException("Missing IE2 inventory row");
            }
            if (!save.fields().isEmpty() && !save.fields().equals(ledger(db, prefix, loc)))
                throw new SQLException("IE2 ledger readback failed");
            db.commit();
        } catch (SQLException | RuntimeException | Error failure) {
            try {
                db.rollback();
            } catch (SQLException | RuntimeException rollback) {
                failure.addSuppressed(rollback);
            }
            throw failure;
        }
        db.setAutoCommit(true);
        if (isolation != Connection.TRANSACTION_SERIALIZABLE) db.setTransactionIsolation(isolation);
    }

    private static Map<String, String> ledger(Connection db, String prefix, String location) throws SQLException {
        var fields = new HashMap<String, String>();
        try (var read = db.prepareStatement("SELECT loc,data_key,data_val FROM " + prefix
                + "block_data WHERE loc=? AND data_key IN ('stored_amount','void_excess')")) {
            read.setString(1, location);
            try (var rows = read.executeQuery()) {
                while (rows.next()) {
                    String key = rows.getString(2);
                    if (!location.equals(rows.getString(1))
                            || !("stored_amount".equals(key) || "void_excess".equals(key))
                            || rows.getString(3) == null
                            || fields.put(key, rows.getString(3)) != null)
                        throw new SQLException("Ambiguous IE2 ledger");
                }
            }
        }
        return fields;
    }
}
