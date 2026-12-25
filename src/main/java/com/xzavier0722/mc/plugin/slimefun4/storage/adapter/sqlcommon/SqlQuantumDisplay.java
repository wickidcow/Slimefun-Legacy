package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.QuantumDisplayStore.Change;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.QuantumDisplayStore.Owner;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Objects;

/** One existing display row. Recovery is database rollback/commit, never replay of an item balance. */
final class SqlQuantumDisplay {
    private SqlQuantumDisplay() {}

    // A single indexed statement also gives the post-commit read a consistent view. Do not hide
    // duplicate rows with DISTINCT, or allow case-insensitive joins to substitute another owner.
    private static final String READ = """
            SELECT r.loc,r.chunk,r.sf_id,a.loc,a.data_key,a.data_val,v.loc,v.data_key,v.data_val,
                   c.loc,c.data_key,c.data_val,d.loc,d.i_slot,%2$s,o.loc,o.i_slot,%3$s
            FROM %1$sblock_record r
            JOIN %1$sblock_data a ON a.loc=r.loc AND a.data_key='stored_amount'
            JOIN %1$sblock_data v ON v.loc=r.loc AND v.data_key='void_excess'
            LEFT JOIN %1$sblock_data c ON c.loc=r.loc AND c.data_key='custom_max_amount'
            JOIN %1$sblock_inventory d ON d.loc=r.loc AND d.i_slot=4
            LEFT JOIN %1$sblock_inventory o ON o.loc=r.loc AND o.i_slot=7
            WHERE r.loc=? AND NOT EXISTS (
                SELECT 1 FROM %1$sblock_inventory i
                WHERE i.loc=r.loc AND (i.i_slot IS NULL OR i.i_slot NOT IN (4,7)))
            """;

    // Bound the projected bytes, never filter malformed rows out of the duplicate check.
    private static final String BOUNDED = "CASE WHEN LENGTH(%1$s.i_item) BETWEEN 1 AND 262144 THEN %1$s.i_item END";

    // One read-only statement before live publication. The later transaction compares everything again.
    static byte[][] readLore(Connection db, String prefix, Owner expected) throws SQLException {
        String bounded = READ.formatted(prefix, BOUNDED.formatted("d"), BOUNDED.formatted("o"));
        return readSlots(db, bounded, expected, true);
    }

    static void execute(Connection db, String prefix, Change change) throws SQLException {
        String product = SqlStorageTransaction.requireTransactionalTables(db, prefix);
        boolean mysql = product.equals("mysql") || product.equals("mariadb");
        boolean sqlite = product.equals("sqlite");
        int isolation = db.getTransactionIsolation();
        if (isolation != Connection.TRANSACTION_SERIALIZABLE)
            db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
        String read = READ.formatted(prefix, "d.i_item", "o.i_item");
        db.setAutoCommit(false);
        try {
            verify(db, read, change, change.before());
            if (!change.unchanged()) {
                String exact = sqlite ? " AND loc COLLATE BINARY=?" : mysql ? " AND BINARY loc=?" : "";
                try (var update = db.prepareStatement("UPDATE " + prefix
                        + "block_inventory SET i_item=? WHERE loc=? AND i_slot=4 AND i_item=?" + exact)) {
                    update.setBytes(1, change.after());
                    update.setString(2, change.location());
                    update.setBytes(3, change.before());
                    if (!exact.isEmpty()) update.setString(4, change.location());
                    if (update.executeUpdate() != 1) throw new SQLException("Stale or ambiguous Quantum display");
                }
                verify(db, read, change, change.after());
            }
            db.commit();
        } catch (SQLException | RuntimeException | Error failure) {
            try {
                db.rollback();
            } catch (SQLException | RuntimeException rollback) {
                failure.addSuppressed(rollback);
            }
            throw failure;
        }
        // End the transaction before reading again. A failure here is uncertain, never a reason to refund.
        db.setAutoCommit(true);
        if (isolation != Connection.TRANSACTION_SERIALIZABLE) db.setTransactionIsolation(isolation);
        verify(db, read, change, change.after());
    }

    private static void verify(Connection db, String read, Change change, byte[] display) throws SQLException {
        byte[] output = change.output();
        byte[][] slots = readSlots(db, read, change.owner(), output != null);
        if (!Arrays.equals(display, slots[0]) || !Arrays.equals(output, slots[1])) {
            throw new SQLException("Quantum inventory does not match at " + change.location());
        }
    }

    private static byte[][] readSlots(Connection db, String read, Owner owner, boolean hasOutput) throws SQLException {
        try (var query = db.prepareStatement(read + " LIMIT 2")) {
            String location = owner.location();
            query.setString(1, location);
            try (var row = query.executeQuery()) {
                if (!row.next()
                        || !location.equals(row.getString(1))
                        || !owner.chunk().equals(row.getString(2))
                        || !owner.id().equals(row.getString(3))
                        || !location.equals(row.getString(4))
                        || !"stored_amount".equals(row.getString(5))
                        || !owner.amount().equals(row.getString(6))
                        || !location.equals(row.getString(7))
                        || !"void_excess".equals(row.getString(8))
                        || !owner.voidExcess().equals(row.getString(9))
                        || !Objects.equals(owner.capacity() == null ? null : location, row.getString(10))
                        || !Objects.equals(owner.capacity() == null ? null : "custom_max_amount", row.getString(11))
                        || !Objects.equals(owner.capacity(), row.getString(12))
                        || !location.equals(row.getString(13))
                        || !"4".equals(row.getString(14))
                        || !Objects.equals(hasOutput ? location : null, row.getString(16))
                        || !Objects.equals(hasOutput ? "7" : null, row.getString(17))) {
                    throw new SQLException("Quantum owner, balance, settings or inventory do not match at " + location);
                }
                byte[] display = row.getBytes(15);
                byte[] output = row.getBytes(18);
                if (display == null || hasOutput != (output != null) || row.next()) {
                    throw new SQLException("Missing or ambiguous Quantum inventory at " + location);
                }
                return new byte[][] {display, output};
            }
        }
    }
}
