package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlConstants.FIELD_CHUNK;
import static com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlConstants.FIELD_LOCATION;
import static com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlConstants.FIELD_SLIMEFUN_ID;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Set;

/** Strict parent-key relocation, shared by all supported SQL dialects. */
final class SqlBlockRecordRelocation {

    private SqlBlockRecordRelocation() {}

    static boolean matches(RecordKey key) {
        return key.getScope() == DataScope.BLOCK_RECORD && key.getFields().contains(FieldKey.LOCATION);
    }

    static void execute(Connection connection, String table, RecordKey key, RecordSet record) throws SQLException {
        if (!matches(key)
                || !key.getFields().equals(Set.of(FieldKey.LOCATION, FieldKey.CHUNK))
                || key.getCriteria().size() != 1) {
            throw new IllegalArgumentException("Block relocation requires location/chunk and one source location");
        }

        var condition = key.getCriteria().getFirst();
        if (condition == null
                || condition.field() != FieldKey.LOCATION
                || condition.mode() != RecordKey.MatchMode.LEGACY) {
            throw new IllegalArgumentException("Block relocation requires an exact source location");
        }
        String source = condition.value();
        String target = requireText(record, FieldKey.LOCATION);
        String chunk = requireText(record, FieldKey.CHUNK);
        String slimefunId = requireText(record, FieldKey.SLIMEFUN_ID);
        if (source == null || source.isBlank() || source.equals(target)) {
            throw new IllegalArgumentException("Block relocation requires distinct source and destination");
        }

        // The existing parent PK and cascading child FKs make this one atomic statement.
        // Never fall back to an INSERT/upsert: a missing source or occupied target is a failure.
        String sql = "UPDATE " + table + " SET " + FIELD_LOCATION + " = ?, " + FIELD_CHUNK + " = ? WHERE "
                + FIELD_LOCATION + " = ? AND " + FIELD_SLIMEFUN_ID + " = ?";
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, target);
            statement.setString(2, chunk);
            statement.setString(3, source);
            statement.setString(4, slimefunId);
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Block relocation did not update exactly one existing parent");
            }
        }
    }

    private static String requireText(RecordSet record, FieldKey field) {
        if (!(record.getValue(field) instanceof String value) || value.isBlank()) {
            throw new IllegalArgumentException("Missing textual relocation field: " + field);
        }
        return value;
    }
}
