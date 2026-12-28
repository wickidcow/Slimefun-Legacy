package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageUnitStore.Save;
import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

/** All statements use the same dedicated connection. No Bukkit objects or callbacks on this worker. */
final class SqlStorageUnit {
    private SqlStorageUnit() {}

    static void execute(Connection db, String prefix, Save save) throws SQLException {
        SqlStorageTransaction.requireTransactionalTables(db, prefix);
        int isolation = db.getTransactionIsolation();
        if (isolation != Connection.TRANSACTION_SERIALIZABLE)
            db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
        db.setAutoCommit(false);
        try {
            verifyOwner(db, prefix, save);
            String loc = save.location();
            var slots = save.slots();
            var fields = ledger(db, prefix, loc);
            var expectedFields = new HashMap<>(fields);
            save.fields().forEach((key, value) -> {
                if (value == null) expectedFields.remove(key);
                else expectedFields.put(key, value);
            });
            var expectedSlots = inventory(db, prefix, loc);
            // Do not rewrite unchanged historical templates. Null entries are explicit removals.
            if (!save.fields().isEmpty()) {
                try (var del = db.prepareStatement("DELETE FROM " + prefix + "block_data WHERE loc=? AND data_key=?");
                        var put = db.prepareStatement(
                                "INSERT INTO " + prefix + "block_data (loc,data_key,data_val) VALUES (?,?,?)")) {
                    for (var field : save.fields().entrySet()) {
                        if (java.util.Objects.equals(field.getValue(), fields.get(field.getKey()))) continue;
                        del.setString(1, loc);
                        del.setString(2, field.getKey());
                        if (del.executeUpdate() > 1) throw new SQLException("Ambiguous storage unit ledger");
                        if (field.getValue() == null) continue;
                        put.setString(1, loc);
                        put.setString(2, field.getKey());
                        put.setString(3, field.getValue());
                        if (put.executeUpdate() != 1) throw new SQLException("Storage unit ledger write failed");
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
                        if (del.executeUpdate() > 1) throw new SQLException("Ambiguous storage unit inventory");
                        if (slot.getValue() == null) {
                            expectedSlots.remove(slot.getKey());
                            continue;
                        }
                        expectedSlots.put(slot.getKey(), ByteBuffer.wrap(slot.getValue()));
                        put.setString(1, loc);
                        put.setInt(2, slot.getKey());
                        put.setBytes(3, slot.getValue());
                        if (put.executeUpdate() != 1) throw new SQLException("Storage unit inventory write failed");
                    }
                }
            }
            // Triggers and cascades can affect a different row than the one we wrote. Verify the
            // original template and untouched buffers too, including on reserve-only withdrawals.
            verifyOwner(db, prefix, save);
            if (!expectedFields.equals(ledger(db, prefix, loc)) || !expectedSlots.equals(inventory(db, prefix, loc)))
                throw new SQLException("Storage unit readback failed");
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

    private static void verifyOwner(Connection db, String prefix, Save save) throws SQLException {
        try (var owner = db.prepareStatement("SELECT loc,chunk,sf_id FROM " + prefix + "block_record WHERE loc=?")) {
            owner.setString(1, save.location());
            try (var rows = owner.executeQuery()) {
                if (!rows.next()
                        || !save.location().equals(rows.getString(1))
                        || !save.chunk().equals(rows.getString(2))
                        || !save.id().equals(rows.getString(3))
                        || rows.next()) throw new SQLException("Storage unit owner changed");
            }
        }
    }

    private static Map<Integer, ByteBuffer> inventory(Connection db, String prefix, String location)
            throws SQLException {
        var slots = new HashMap<Integer, ByteBuffer>();
        try (var read =
                db.prepareStatement("SELECT loc,i_slot,i_item FROM " + prefix + "block_inventory WHERE loc=?")) {
            read.setString(1, location);
            try (var rows = read.executeQuery()) {
                while (rows.next()) {
                    // SQLite can narrow a damaged value such as 4294967312 or 16.5 to slot 16.
                    // Compare the original value before trusting either snapshot of the inventory.
                    String rawSlot = rows.getString(2);
                    int slot = rows.getInt(2);
                    if (!Integer.toString(slot).equals(rawSlot)
                            || slot < 0
                            || slot >= 54
                            || slots.containsKey(slot)
                            || !location.equals(rows.getString(1)))
                        throw new SQLException("Ambiguous storage unit inventory");
                    byte[] bytes = rows.getBytes(3);
                    slots.put(slot, bytes == null ? null : ByteBuffer.wrap(bytes));
                }
            }
        }
        return slots;
    }

    private static Map<String, String> ledger(Connection db, String prefix, String location) throws SQLException {
        var fields = new HashMap<String, String>();
        try (var read = db.prepareStatement("SELECT loc,data_key,data_val FROM " + prefix
                + "block_data WHERE loc=? AND data_key IN ('stored_amount','void_excess','custom_max_amount')")) {
            read.setString(1, location);
            try (var rows = read.executeQuery()) {
                while (rows.next()) {
                    String key = rows.getString(2);
                    if (!location.equals(rows.getString(1))
                            || !("stored_amount".equals(key)
                                    || "void_excess".equals(key)
                                    || "custom_max_amount".equals(key))
                            || rows.getString(3) == null
                            || fields.put(key, rows.getString(3)) != null)
                        throw new SQLException("Ambiguous storage unit ledger");
                }
            }
        }
        return fields;
    }
}
