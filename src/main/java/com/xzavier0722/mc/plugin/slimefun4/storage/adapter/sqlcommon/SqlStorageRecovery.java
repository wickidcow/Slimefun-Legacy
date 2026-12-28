package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageRecoveryReader.LinkVisitor;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageRecoveryReader.Report;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageRecoveryReader.SlotKind;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageUnitStore;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.Ie2DisplayCheck;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageUnitCapacity;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Read structural fields and bounded IE2 private displays only. No world, menu or cache access. */
final class SqlStorageRecovery {
    private static final String IDS = Stream.concat(StorageUnitStore.UNITS.stream(), StorageUnitStore.QUANTUM.stream())
            .sorted()
            .map(id -> "'" + id + "'")
            .collect(Collectors.joining(","));

    // Same menu bounds as StorageUnitStore.Save. IN also rejects fractional SQLite values.
    private static final String MENU_SLOTS =
            IntStream.range(0, 54).mapToObj(Integer::toString).collect(Collectors.joining(","));

    // Query each key independently so duplicate settings cannot multiply storage or inventory rows.
    // NULL means absent (allowed for a custom limit). An ambiguous, oversized or SQL NULL value is invalid.
    private static String ledger(String prefix, boolean displaysOnly) {
        return Stream.of("stored_amount", "void_excess", "custom_max_amount")
                .map(key -> """
                    (SELECT CASE WHEN COUNT(*)=0 THEN NULL
                                 WHEN COUNT(*)=1 AND MAX(LENGTH(d.data_val))<=64 THEN MIN(d.data_val)
                                 ELSE '' END
                       FROM %sblock_data d WHERE d.loc=r.loc AND d.data_key='%s')
                    """.formatted(prefix, key))
                .map(query -> displaysOnly ? "CASE WHEN i.i_slot IN (4,13) THEN " + query + " END" : query)
                .collect(Collectors.joining(","));
    }

    // A damaged block_record table may have lost its primary key. Count all claimants at
    // each storage location, including unrelated blocks. Keep both slot layouts as evidence
    // when the rows disagree. Only a unique owner can establish a tier or a reserve.
    private static String storageOwners(String prefix) {
        return """
                (SELECT a.loc,MIN(a.sf_id) AS sf_id,
                        MAX(CASE WHEN a.sf_id LIKE 'IE!_STORAGE!_UNIT!_%%' ESCAPE '!' THEN 1 ELSE 0 END) AS ie,
                        MAX(CASE WHEN a.sf_id LIKE 'NTW!_QUANTUM!_STORAGE!_%%' ESCAPE '!' THEN 1 ELSE 0 END) AS quantum,
                        (SELECT COUNT(*) FROM %1$sblock_record b WHERE b.loc=a.loc) AS claimants,
                        (SELECT COUNT(*) FROM %1$sblock_inventory i WHERE i.loc=a.loc
                            AND (i.i_slot IS NULL OR i.i_slot NOT IN (%3$s))) AS invalid_slots
                   FROM %1$sblock_record a WHERE a.sf_id IN (%2$s)
                  GROUP BY a.loc)
                """.formatted(prefix, IDS, MENU_SLOTS);
    }

    // Aggregate only counts and lengths. PostgreSQL has no MAX(bytea), and ambiguous templates
    // should never be decoded. The slot lookup below runs only for a single bounded IE2 display.
    private static final String UNITS = """
        SELECT r.loc,r.sf_id,%3$s,MAX(LENGTH(i.i_item)),
               CASE WHEN r.claimants=1 AND r.invalid_slots=0 AND r.ie=1 AND COUNT(i.loc)=1
                         AND MAX(LENGTH(i.i_item)) BETWEEN 1 AND 1048576
                    THEN (SELECT j.i_item FROM %1$sblock_inventory j WHERE j.loc=r.loc AND j.i_slot=13)
               END,COUNT(i.loc),
               (SELECT CASE WHEN COUNT(*)<>COUNT(DISTINCT b.i_slot) THEN 1
                            WHEN COUNT(*)<>COUNT(CASE WHEN LENGTH(b.i_item) BETWEEN 1 AND 1048576 THEN 1 END)
                            THEN 2 ELSE 0 END
                  FROM %1$sblock_inventory b WHERE b.loc=r.loc AND
                    ((r.ie=1 AND b.i_slot IN (10,16))
                     OR (r.quantum=1 AND b.i_slot IN (1,7)))),r.claimants,r.invalid_slots
          FROM %2$s r
          LEFT JOIN %1$sblock_inventory i ON i.loc=r.loc AND i.i_slot=
              CASE WHEN r.ie=1 THEN 13 ELSE 4 END
          GROUP BY r.loc,r.sf_id,r.ie,r.quantum,r.claimants,r.invalid_slots
          ORDER BY r.loc
        """;
    // Start a second arm from the inventory. An inner join from profiles alone hides orphaned slots.
    // An unused backpack has no slot rows. Count only bounded payloads without transferring or decoding blobs.
    // The orphan arm always reports the missing profile, regardless of its contents.
    // Group the owners before joining slots. Even an empty bag must have one profile and one player.
    // Range endpoints alone cannot reveal an interior fractional slot in a damaged SQLite table.
    private static final String PACKS = """
        SELECT b.b_id,b.p_uuid,p.p_uuid,b.b_size,MIN(i.i_slot),MAX(i.i_slot),COUNT(i.b_id),COUNT(DISTINCT i.i_slot),
               COUNT(CASE WHEN LENGTH(i.i_item) BETWEEN 1 AND 1048576 THEN 1 END),b.claimants,
               COUNT(CASE WHEN i.i_slot IN (%2$s) THEN 1 END)
          FROM (SELECT b_id,MIN(p_uuid) AS p_uuid,MIN(b_size) AS b_size,COUNT(*) AS claimants
                  FROM %1$splayer_backpack GROUP BY b_id) b
          LEFT JOIN (SELECT p_uuid FROM %1$splayer_profile GROUP BY p_uuid HAVING COUNT(*)=1) p ON p.p_uuid=b.p_uuid
          LEFT JOIN %1$sbackpack_inventory i ON i.b_id=b.b_id
          GROUP BY b.b_id,b.p_uuid,p.p_uuid,b.b_size,b.claimants
        UNION ALL
        SELECT i.b_id,NULL,NULL,NULL,MIN(i.i_slot),MAX(i.i_slot),COUNT(i.b_id),COUNT(DISTINCT i.i_slot),0,0,0
          FROM %1$sbackpack_inventory i
          LEFT JOIN %1$splayer_backpack b ON b.b_id=i.b_id
          WHERE b.b_id IS NULL GROUP BY i.b_id
        ORDER BY 1
        """;

    // Empty bags can be link targets too. A duplicate player must not multiply profile rows.
    private static final String BACKPACK_PROFILES = """
        SELECT b.b_id,b.p_uuid,b.b_num,b.b_size,p.p_uuid
          FROM %1$splayer_backpack b
          LEFT JOIN (SELECT p_uuid FROM %1$splayer_profile
                      GROUP BY p_uuid HAVING COUNT(*)=1) p ON p.p_uuid=b.p_uuid
        """;

    // Keep every physical row as identity evidence. Group only structural fields, so even a damaged
    // table without its primary keys cannot multiply rows or require a blob aggregate.
    // Only duplicate keys need to be materialized for the slot join.
    private static final String BACKPACK_ITEMS = """
        SELECT i.b_id,i.i_slot,CASE WHEN LENGTH(i.i_item) BETWEEN 1 AND 1048576 THEN i.i_item END,
               b.b_size,CASE WHEN dup.b_id IS NULL THEN 1 ELSE 0 END
          FROM %1$sbackpack_inventory i
          LEFT JOIN (SELECT a.b_id,MIN(a.b_size) AS b_size
                       FROM %1$splayer_backpack a
                       LEFT JOIN %1$splayer_profile p ON a.p_uuid=p.p_uuid
                      GROUP BY a.b_id HAVING COUNT(*)=1 AND COUNT(p.p_uuid)=1) b ON b.b_id=i.b_id
          LEFT JOIN (SELECT b_id,i_slot FROM %1$sbackpack_inventory
                      GROUP BY b_id,i_slot HAVING COUNT(*)>1) dup
                 ON dup.b_id=i.b_id AND dup.i_slot=i.i_slot
        """;

    // This more expensive projection runs only for the explicit links command. Exclude decorative menu slots.
    private static final String STORAGE_ITEMS = """
        SELECT r.loc,i.i_slot,r.sf_id,%3$s,
               CASE WHEN LENGTH(i.i_item) BETWEEN 1 AND 1048576 THEN i.i_item END,
               (SELECT COUNT(*) FROM %1$sblock_inventory j WHERE j.loc=i.loc AND j.i_slot=i.i_slot),r.claimants,r.invalid_slots
          FROM %2$s r
          JOIN %1$sblock_inventory i ON r.loc=i.loc
          WHERE ((r.ie=1 AND i.i_slot IN (10,13,16))
              OR (r.quantum=1 AND i.i_slot IN (1,4,7)))
        """;

    private SqlStorageRecovery() {}

    static void readLinks(Connection db, String prefix, DataType scope, boolean encoded, LinkVisitor visitor)
            throws SQLException {
        if (!prefix.matches("[a-zA-Z0-9_]*")) throw new SQLException("Invalid table prefix");
        boolean packs = scope == DataType.PLAYER_PROFILE;
        if (!packs && scope != DataType.BLOCK_STORAGE) throw new SQLException("Unknown recovery scope");
        try (var statement = db.createStatement()) {
            // Connector/J uses this sentinel for streaming. SQLite and MariaDB accept a positive fetch size.
            statement.setFetchSize(
                    db.getMetaData().getDriverName().contains("MySQL Connector") ? Integer.MIN_VALUE : 64);
            if (packs) {
                try (var rows = statement.executeQuery(BACKPACK_PROFILES.formatted(prefix))) {
                    while (rows.next()) {
                        String id = rows.getString(1);
                        String owner = rows.getString(2);
                        int index = number(rows.getString(3));
                        // The database collation may consider two different owner strings equal.
                        if (owner != null && owner.equals(rows.getString(5)) && validSize(number(rows.getString(4)))) {
                            visitor.profile(id, owner, index);
                        } else {
                            visitor.unverifiedProfile(id, owner, index);
                        }
                    }
                }
                try (var rows = statement.executeQuery(BACKPACK_ITEMS.formatted(prefix))) {
                    while (rows.next()) {
                        int slot = number(rows.getString(2));
                        int size = number(rows.getString(4));
                        boolean verified = validSize(size) && slot >= 0 && slot < size && rows.getLong(5) == 1;
                        visitor.slot(rows.getString(1), slot, SlotKind.BACKPACK, verified ? 0 : -1, rows.getBytes(3));
                    }
                }
                return;
            }
            try (var rows = statement.executeQuery(
                    STORAGE_ITEMS.formatted(prefix, storageOwners(prefix), ledger(prefix, true)))) {
                while (rows.next()) {
                    int slot = number(rows.getString(2));
                    String id = rows.getString(3);
                    if (!StorageUnitStore.QUANTUM.contains(id) && !StorageUnitStore.UNITS.contains(id)) continue;
                    boolean display = slot == 4 || slot == 13;
                    byte[] bytes = rows.getBytes(7);
                    // An ambiguous physical slot is still identity evidence but proves no quantity.
                    long reserve = rows.getLong(8) == 1 && rows.getLong(9) == 1 && rows.getLong(10) == 0 ? 0 : -1;
                    if (display && reserve == 0) {
                        try {
                            reserve = count(rows.getString(4), encoded);
                            if (bytes == null
                                    || !validVoid(rows.getString(5), encoded)
                                    || reserve > capacity(id, rows.getString(6), encoded)) reserve = -1;
                        } catch (IllegalArgumentException invalid) {
                            // Never infer stock from a display. Structural scan reports the invalid ledger.
                            reserve = -1;
                        }
                    }
                    visitor.slot(rows.getString(1), slot, display ? SlotKind.DISPLAY : SlotKind.BUFFER, reserve, bytes);
                }
            }
        }
    }

    static Report inspect(Connection db, String prefix, DataType scope, boolean encoded) throws SQLException {
        if (!prefix.matches("[a-zA-Z0-9_]*")) throw new SQLException("Invalid table prefix");
        boolean units = scope == DataType.BLOCK_STORAGE;
        if (!units && scope != DataType.PLAYER_PROFILE) throw new SQLException("Unknown recovery scope");
        long checked = 0, flagged = 0;
        List<String> samples = new ArrayList<>();
        String query = units
                ? UNITS.formatted(prefix, storageOwners(prefix), ledger(prefix, false))
                : PACKS.formatted(prefix, MENU_SLOTS);
        try (var statement = db.prepareStatement(query)) {
            statement.setFetchSize(256);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    checked++;
                    String owner = rows.getString(1);
                    String problem;
                    if (units && rows.getLong(10) != 1) {
                        problem = "ambiguous storage owner";
                    } else if (units && rows.getLong(11) != 0) {
                        problem = "invalid storage slot number";
                    } else if (units) {
                        String id = rows.getString(2);
                        problem = unit(
                                id,
                                rows.getString(3),
                                rows.getString(4),
                                rows.getString(5),
                                rows.getLong(6),
                                rows.getLong(8),
                                encoded,
                                rows.getBytes(7));
                        if (problem == null) {
                            problem = switch (rows.getInt(9)) {
                                case 1 -> "duplicate storage buffer slot";
                                case 2 -> "empty or oversized storage buffer";
                                default -> null;
                            };
                        }
                        owner = id + " " + owner;
                    } else {
                        String rawSize = rows.getString(4);
                        int size = number(rawSize);
                        long slots = rows.getLong(7);
                        int first = slots == 0 ? 0 : number(rows.getString(5));
                        int last = slots == 0 ? 0 : number(rows.getString(6));
                        if (rows.getLong(10) == 0) problem = "missing backpack profile (" + slots + " slots)";
                        else if (rows.getLong(10) != 1) problem = "ambiguous backpack profile";
                        else if (!uuid(owner) || !uuid(rows.getString(2))) problem = "invalid backpack or owner UUID";
                        else if (!rows.getString(2).equals(rows.getString(3)))
                            problem = "missing or mismatched player profile";
                        else if (!validSize(size)) problem = "invalid backpack size";
                        else if (slots != rows.getLong(8)) problem = "duplicate or missing slot number";
                        else if (first < 0 || last < 0 || last >= size || slots > size)
                            problem = "slot outside backpack";
                        else if (slots != rows.getLong(11)) problem = "invalid backpack slot number";
                        else if (slots != rows.getLong(9)) problem = "empty or oversized backpack item";
                        else problem = null;
                    }
                    if (problem != null) {
                        flagged++;
                        if (samples.size() < 10) samples.add(problem + " — " + owner);
                    }
                }
            }
        }
        return new Report(checked, flagged, samples);
    }

    // JDBC getInt can silently narrow a legacy backpack number to a different, valid identity.
    private static int number(String raw) {
        try {
            int value = Integer.parseInt(raw);
            return value >= 0 && Integer.toString(value).equals(raw) ? value : -1;
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    private static boolean validSize(int size) {
        return size >= 9 && size <= 54 && size % 9 == 0;
    }

    private static boolean validVoid(String flag, boolean encoded) {
        String voiding = decode(flag, encoded);
        return "true".equals(voiding) || "false".equals(voiding);
    }

    private static boolean uuid(String raw) {
        try {
            return raw != null && UUID.fromString(raw).toString().equalsIgnoreCase(raw);
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    private static String decode(String value, boolean encoded) {
        if (value == null || value.length() > 64) throw new IllegalArgumentException();
        return encoded ? new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8) : value;
    }

    private static long count(String value, boolean encoded) {
        String raw = decode(value, encoded);
        long parsed = Long.parseLong(raw);
        if (parsed < 0 || !Long.toString(parsed).equals(raw)) throw new IllegalArgumentException();
        return parsed;
    }

    private static long capacity(String id, String limit, boolean encoded) {
        return StorageUnitCapacity.maximum(id, limit == null ? null : decode(limit, encoded));
    }

    private static String unit(
            String id,
            String balance,
            String flag,
            String limit,
            long displayBytes,
            long displayRows,
            boolean encoded,
            byte[] ie2Display) {
        boolean quantum = StorageUnitStore.QUANTUM.contains(id);
        if (!quantum && !StorageUnitStore.UNITS.contains(id)) return "ambiguous storage ID";
        if (balance == null && flag == null && limit == null && displayRows == 0) return null;
        if (displayRows > 1) return "ambiguous storage display";
        if (displayRows == 1 && (displayBytes == 0 || displayBytes > 1048576))
            return "empty or oversized storage display";
        try {
            long capacity = capacity(id, limit, encoded);
            if (capacity < 0) return "invalid custom limit";
            long reserve = count(balance, encoded);
            if (reserve > capacity) return "reserve exceeds capacity";
            if (!validVoid(flag, encoded)) return "invalid void setting";
            if (reserve > 0 && displayBytes == 0) return "positive reserve without display";
            if (!quantum && reserve > 0) return Ie2DisplayCheck.problem(ie2Display);
            return null;
        } catch (IllegalArgumentException malformed) {
            return "missing or malformed storage settings";
        }
    }
}
