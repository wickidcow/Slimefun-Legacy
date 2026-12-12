package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.annotation.Nonnull;
import javax.annotation.ParametersAreNonnullByDefault;

/** SQL conditions with ordered JDBC parameters for explicit literal comparisons. */
@ParametersAreNonnullByDefault
public record SqlCondition(String sql, List<String> parameters) {
    public enum Dialect {
        SQLITE,
        MYSQL,
        POSTGRESQL
    }

    public SqlCondition {
        Objects.requireNonNull(sql, "sql");
        parameters = List.copyOf(parameters);
    }

    /**
     * Keeps historical SQL generation for legacy conditions. Literal values are bound parameters;
     * prefix matching uses substring equality so SQLite's LIKE case folding cannot change the match.
     * Literal modes support text columns only; numeric, binary and native UUID fields are rejected.
     * NUL is not portable SQL text and is rejected for literal modes before a query can be submitted.
     * Exact matching first supplies an ordinary equality predicate for index-eligible candidate
     * selection; the accompanying case-sensitive comparison remains authoritative.
     */
    @Nonnull
    public static SqlCondition build(RecordKey key, Dialect dialect) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(dialect, "dialect");
        if (!key.hasConditions()) {
            return new SqlCondition("", List.of());
        }

        var clauses = new ArrayList<String>();
        var parameters = new ArrayList<String>();
        for (var criterion : key.getCriteria()) {
            if (criterion.mode() != RecordKey.MatchMode.LEGACY) {
                requireLiteralTextField(criterion.field());
                if (criterion.value().indexOf('\0') >= 0) {
                    throw new IllegalArgumentException("Literal SQL conditions cannot contain NUL");
                }
            }
            var field = SqlUtils.mapField(criterion.field());
            switch (criterion.mode()) {
                case LEGACY -> {
                    // The deprecated String overload rejected null; retain that boundary.
                    String value = Objects.requireNonNull(criterion.value());
                    clauses.add(SqlUtils.buildKvStr(criterion.field(), (Object) value));
                }
                case EXACT -> {
                    var strict =
                            switch (dialect) {
                                case SQLITE -> field + " COLLATE BINARY = ?";
                                case MYSQL ->
                                    "CAST(CONVERT(" + field + " USING utf8mb4) AS BINARY)"
                                            + " = CAST(CONVERT(? USING utf8mb4) AS BINARY)";
                                case POSTGRESQL -> field + " COLLATE \"C\" = ?";
                            };
                    clauses.add(field + " = ? AND " + strict);
                    parameters.add(criterion.value());
                    parameters.add(criterion.value());
                }
                case PREFIX -> {
                    clauses.add(
                            switch (dialect) {
                                case SQLITE -> "substr(" + field + ", 1, length(?)) COLLATE BINARY = ?";
                                case MYSQL ->
                                    "CAST(CONVERT(LEFT(" + field + ", CHAR_LENGTH(?)) USING utf8mb4) AS BINARY)"
                                            + " = CAST(CONVERT(? USING utf8mb4) AS BINARY)";
                                case POSTGRESQL -> "left(" + field + ", char_length(?)) COLLATE \"C\" = ?";
                            });
                    parameters.add(criterion.value());
                    parameters.add(criterion.value());
                }
            }
        }
        return new SqlCondition(" WHERE " + String.join(" AND ", clauses), parameters);
    }

    private static void requireLiteralTextField(FieldKey field) {
        switch (field) {
            case PLAYER_UUID,
                    PLAYER_NAME,
                    RESEARCH_ID,
                    BACKPACK_ID,
                    BACKPACK_NAME,
                    LOCATION,
                    CHUNK,
                    SLIMEFUN_ID,
                    DATA_KEY,
                    DATA_VALUE,
                    UNIVERSAL_TRAITS,
                    METADATA_KEY,
                    METADATA_VALUE -> {}
            default -> throw new IllegalArgumentException("Literal text conditions do not support " + field);
        }
    }
}
