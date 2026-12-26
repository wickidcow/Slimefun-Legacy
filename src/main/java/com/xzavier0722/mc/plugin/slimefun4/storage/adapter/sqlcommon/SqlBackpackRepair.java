package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BackpackRepairStore;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BackpackRepairStore.Change;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BackpackRepairStore.Owner;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Doctor changes existing slots only. Never upsert an orphan or compensate after an uncertain commit. */
final class SqlBackpackRepair {
    private SqlBackpackRepair() {}

    private static final String OWNER = "b.b_id,b.p_uuid,b.b_num,b.b_size,p.p_uuid";
    private static final String PROFILES =
            " FROM %1$splayer_backpack b JOIN %1$splayer_profile p ON b.p_uuid=p.p_uuid ";

    // Both cache lookup paths (UUID and player/number) must resolve to the same single backpack.
    private static final String UNIQUE_NUMBER = " NOT EXISTS (SELECT 1 FROM %1$splayer_backpack other"
            + " WHERE other.p_uuid=b.p_uuid AND other.b_num=b.b_num AND other.b_id<>b.b_id)";

    static Map<String, Owner> owners(Connection db, String prefix) throws SQLException {
        if (prefix == null || !prefix.matches("[A-Za-z0-9_]*")) throw new SQLException("Unsafe backpack table prefix");
        var result = new HashMap<String, Owner>();
        try (var statement = db.createStatement();
                var rows = statement.executeQuery(
                        "SELECT " + OWNER + PROFILES.formatted(prefix) + " WHERE" + UNIQUE_NUMBER.formatted(prefix))) {
            while (rows.next()) {
                String id = rows.getString(1);
                if (!BackpackRepairStore.canonical(id)) continue;
                result.put(id, result.containsKey(id) ? null : owner(rows));
            }
        }
        result.values().removeIf(java.util.Objects::isNull);
        return result;
    }

    private static Owner owner(ResultSet rows) throws SQLException {
        String player = rows.getString(2);
        if (player == null || !player.equals(rows.getString(5))) return null;
        try {
            String number = rows.getString(3);
            String size = rows.getString(4);
            Owner owner = new Owner(player, Integer.parseInt(number), Integer.parseInt(size));
            return Integer.toString(owner.number()).equals(number)
                            && Integer.toString(owner.size()).equals(size)
                    ? owner
                    : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    static boolean apply(Connection db, String prefix, List<Change> requests) throws SQLException {
        var changes = List.copyOf(requests);
        if (changes.isEmpty()) return true;
        var slots = new HashSet<String>();
        for (Change change : changes) {
            if (!slots.add(change.id() + ":" + change.slot())) return false;
        }
        var written = new java.util.concurrent.atomic.AtomicBoolean();
        SqlBackpackInventoryTransaction.atomic(db, prefix, "Doctor repair", (table, mysql) -> {
            if (mysql) {
                SqlBackpackInventoryTransaction.requireInnoDb(db, prefix + "player_profile");
                SqlBackpackInventoryTransaction.requireInnoDb(db, prefix + "player_backpack");
            }
            // SQLite takes a snapshot at first read and rejects a stale upgrade to a writer.
            String lock = db.getMetaData().getDatabaseProductName().equalsIgnoreCase("SQLite") ? "" : " FOR UPDATE";
            String payload = lock.isEmpty() ? "CAST(i_item AS BLOB)" : "i_item";
            String query = "SELECT " + OWNER + ",i.b_id,i.i_slot,i.i_item" + PROFILES.formatted(prefix) + " JOIN "
                    + table + " i ON b.b_id=i.b_id WHERE i.b_id=? AND i.i_slot=? AND" + UNIQUE_NUMBER.formatted(prefix)
                    + lock;
            try (var read = db.prepareStatement(query);
                    var update = db.prepareStatement(
                            "UPDATE " + table + " SET i_item=? WHERE b_id=? AND i_slot=? AND " + payload + "=?")) {
                for (Change change : changes) {
                    if (!matches(read, change, change.before())) return;
                }
                for (Change change : changes) {
                    update.setBytes(1, change.after());
                    update.setString(2, change.id());
                    update.setInt(3, change.slot());
                    update.setBytes(4, change.before());
                    if (update.executeUpdate() != 1)
                        throw new SQLException("Backpack slot was not updated exactly once");
                }
                for (Change change : changes) {
                    if (!matches(read, change, change.after()))
                        throw new SQLException("Backpack repair failed readback");
                }
                written.set(true);
            }
        });
        return written.get();
    }

    private static boolean matches(PreparedStatement read, Change change, byte[] expected) throws SQLException {
        read.setString(1, change.id());
        read.setInt(2, change.slot());
        try (var rows = read.executeQuery()) {
            return rows.next()
                    && change.id().equals(rows.getString(1))
                    && change.owner().equals(owner(rows))
                    && change.id().equals(rows.getString(6))
                    && Integer.toString(change.slot()).equals(rows.getString(7))
                    && Arrays.equals(expected, rows.getBytes(8))
                    && !rows.next();
        }
    }
}
