package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Literal matching checks use SELECT statements over synthetic values only. */
class SqlConditionTest {
    @ParameterizedTest
    @EnumSource(SqlCondition.Dialect.class)
    void emptyConditionsKeepTheExistingUnqualifiedSqlShape(SqlCondition.Dialect dialect) {
        var condition = SqlCondition.build(new RecordKey(DataScope.CHUNK_DATA), dialect);
        assertEquals("", condition.sql());
        assertTrue(condition.parameters().isEmpty());
    }

    @ParameterizedTest
    @EnumSource(SqlCondition.Dialect.class)
    void legacyConditionsRetainSqlUtilsWildcardAndNumericBehavior(SqlCondition.Dialect dialect) {
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addCondition(FieldKey.CHUNK, "world_%;");
        key.addCondition(FieldKey.DATA_KEY, "owner's\\key");
        key.addCondition(FieldKey.BACKPACK_SIZE, "9");
        var condition = SqlCondition.build(key, dialect);
        assertEquals(SqlUtils.buildConditionStr(key.getConditions()), condition.sql());
        assertTrue(condition.parameters().isEmpty());
    }

    @ParameterizedTest
    @EnumSource(SqlCondition.Dialect.class)
    void malformedLegacyNullStillRefusesInsteadOfGeneratingAnSqlNullPredicate(SqlCondition.Dialect dialect) {
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addCondition(FieldKey.CHUNK, (String) null);
        assertThrows(NullPointerException.class, () -> SqlUtils.buildConditionStr(key.getConditions()));
        assertThrows(NullPointerException.class, () -> SqlCondition.build(key, dialect));
    }

    @ParameterizedTest
    @EnumSource(SqlCondition.Dialect.class)
    void literalValuesStayOutsideSqlAndBindingsFollowMixedCriterionOrder(SqlCondition.Dialect dialect) {
        String exact = "owner's_50%!\\世界🚀";
        String prefix = "Mixed_世界%!'\\;";
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addCondition(FieldKey.DATA_KEY, "legacy");
        key.addExactCondition(FieldKey.DATA_VALUE, exact);
        key.addPrefixCondition(FieldKey.CHUNK, prefix);

        var condition = SqlCondition.build(key, dialect);

        assertEquals(List.of(exact, exact, prefix, prefix), condition.parameters());
        assertFalse(condition.sql().contains(exact));
        assertFalse(condition.sql().contains(prefix));
        assertTrue(condition.sql().startsWith(" WHERE " + SqlUtils.mapField(FieldKey.DATA_KEY) + "='legacy' AND "));
        assertTrue(condition.sql().contains(SqlUtils.mapField(FieldKey.DATA_VALUE) + " = ? AND "));
        assertFalse(condition.sql().contains(" LIKE "));
        switch (dialect) {
            case SQLITE -> {
                assertTrue(condition.sql().contains(" COLLATE BINARY = ?"));
                assertTrue(condition.sql().contains("substr("));
                assertTrue(condition.sql().contains("length(?)"));
            }
            case MYSQL -> {
                assertTrue(condition.sql().contains("CAST(CONVERT("));
                assertTrue(condition.sql().contains(" USING utf8mb4) AS BINARY)"));
                assertTrue(condition.sql().contains("LEFT("));
                assertTrue(condition.sql().contains("CHAR_LENGTH(?)"));
                assertEquals(4, condition.sql().split("USING utf8mb4", -1).length - 1);
            }
            case POSTGRESQL -> {
                assertTrue(condition.sql().contains(" COLLATE \"C\" = ?"));
                assertTrue(condition.sql().contains("left("));
                assertTrue(condition.sql().contains("char_length(?)"));
            }
        }
    }

    @Test
    void builtConditionsOwnAnImmutableParameterSnapshot() {
        var parameters = new ArrayList<>(List.of("owned"));
        var condition = new SqlCondition(" WHERE value = ?", parameters);
        parameters.set(0, "changed");
        assertEquals(List.of("owned"), condition.parameters());
        assertThrows(
                UnsupportedOperationException.class,
                () -> condition.parameters().clear());

        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addExactCondition(FieldKey.CHUNK, "first");
        var built = SqlCondition.build(key, SqlCondition.Dialect.SQLITE);
        key.addExactCondition(FieldKey.CHUNK, "second");
        assertEquals(List.of("first", "first"), built.parameters());
    }

    @ParameterizedTest
    @EnumSource(SqlCondition.Dialect.class)
    void nontextLiteralFieldsAreRejectedWithoutChangingLegacySupport(SqlCondition.Dialect dialect) {
        for (var field : List.of(
                FieldKey.PLAYER_BACKPACK_NUM,
                FieldKey.BACKPACK_NUMBER,
                FieldKey.BACKPACK_SIZE,
                FieldKey.INVENTORY_SLOT,
                FieldKey.INVENTORY_ITEM,
                FieldKey.UNIVERSAL_UUID)) {
            var exact = new RecordKey(DataScope.CHUNK_DATA);
            exact.addExactCondition(field, "7");
            var prefix = new RecordKey(DataScope.CHUNK_DATA);
            prefix.addPrefixCondition(field, "7");
            assertThrows(IllegalArgumentException.class, () -> SqlCondition.build(exact, dialect));
            assertThrows(IllegalArgumentException.class, () -> SqlCondition.build(prefix, dialect));

            var legacy = new RecordKey(DataScope.CHUNK_DATA);
            legacy.addCondition(field, "7");
            assertEquals(
                    SqlUtils.buildConditionStr(legacy.getConditions()),
                    SqlCondition.build(legacy, dialect).sql());
        }
    }

    @ParameterizedTest
    @EnumSource(SqlCondition.Dialect.class)
    void literalNulIsRejectedWithoutReinterpretingLegacyInputs(SqlCondition.Dialect dialect) {
        var exact = new RecordKey(DataScope.CHUNK_DATA);
        exact.addExactCondition(FieldKey.CHUNK, "world\0;0:0");
        var prefix = new RecordKey(DataScope.CHUNK_DATA);
        prefix.addPrefixCondition(FieldKey.CHUNK, "world\0;");
        assertThrows(IllegalArgumentException.class, () -> SqlCondition.build(exact, dialect));
        assertThrows(IllegalArgumentException.class, () -> SqlCondition.build(prefix, dialect));

        var legacy = new RecordKey(DataScope.CHUNK_DATA);
        legacy.addCondition(FieldKey.CHUNK, "world\0;%");
        assertEquals(
                SqlUtils.buildConditionStr(legacy.getConditions()),
                SqlCondition.build(legacy, dialect).sql());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"world_under", "rate%plan", "bang!field", "owner's", "back\\slash", "世界🚀", "MixedCase", "éclair"
            })
    void sqliteExactTreatsEveryCharacterLiterally(String value) throws Exception {
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addExactCondition(FieldKey.CHUNK, value);
        assertEquals(List.of(0), select(key, Arrays.asList(value, value + "tail", "prefix" + value, null), false));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"world_under", "rate%plan", "bang!field", "owner's", "back\\slash", "世界🚀", "MixedCase", "éclair"
            })
    void sqlitePrefixPreservesLiteralCharactersAndTheCallerSuppliedBoundary(String world) throws Exception {
        var prefix = world + ";";
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addPrefixCondition(FieldKey.CHUNK, prefix);
        assertEquals(
                List.of(0, 1, 2),
                select(
                        key,
                        Arrays.asList(
                                prefix + "0:0",
                                prefix + "-12:34",
                                prefix,
                                world + "_backup;0:0",
                                "x" + prefix + "0:0",
                                world,
                                null),
                        false));
    }

    @Test
    void sqliteLiteralModesRemainCaseSensitiveOnANocaseExpression() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:");
                var statement = connection.createStatement();
                var result = statement.executeQuery("SELECT 'WORLD' LIKE 'world'")) {
            assertTrue(result.next());
            assertEquals(1, result.getInt(1));
        }
        var exact = new RecordKey(DataScope.CHUNK_DATA);
        exact.addExactCondition(FieldKey.CHUNK, "World;0:0");
        assertEquals(List.of(0), select(exact, List.of("World;0:0", "world;0:0", "WORLD;0:0"), true));

        var prefix = new RecordKey(DataScope.CHUNK_DATA);
        prefix.addPrefixCondition(FieldKey.CHUNK, "World;");
        assertEquals(List.of(0), select(prefix, List.of("World;0:0", "world;0:0", "WORLD;0:0", "WorldMore;0:0"), true));
    }

    @Test
    void sqliteCoarseCaseInsensitiveEqualityCannotBroadenTheExactResult() throws Exception {
        String value = "World;0:0";
        var candidates = List.of(value, "world;0:0", "WORLD;0:0");
        var coarse = new SqlCondition(" WHERE " + SqlUtils.mapField(FieldKey.CHUNK) + " = ?", List.of(value));
        assertEquals(List.of(0, 1, 2), select(coarse, candidates, true));

        var exact = new RecordKey(DataScope.CHUNK_DATA);
        exact.addExactCondition(FieldKey.CHUNK, value);
        assertEquals(List.of(0), select(exact, candidates, true));
    }

    @Test
    void sqlitePrefixDoesNotInterpretWildcardLookalikes() throws Exception {
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addPrefixCondition(FieldKey.CHUNK, "area_%!;");
        assertEquals(
                List.of(0),
                select(
                        key,
                        List.of("area_%!;0:0", "areaA%!;0:0", "area_abc!;0:0", "area_%x;0:0", "Area_%!;0:0"),
                        false));
    }

    @Test
    void sqliteEmptyLiteralModesHaveExplicitExactAndPrefixMeanings() throws Exception {
        var exact = new RecordKey(DataScope.CHUNK_DATA);
        exact.addExactCondition(FieldKey.CHUNK, "");
        assertEquals(List.of(0), select(exact, Arrays.asList("", "world;0:0", null), false));
        var prefix = new RecordKey(DataScope.CHUNK_DATA);
        prefix.addPrefixCondition(FieldKey.CHUNK, "");
        assertEquals(List.of(0, 1), select(prefix, Arrays.asList("", "world;0:0", null), false));
    }

    private static List<Integer> select(RecordKey key, List<String> values, boolean nocase) throws Exception {
        return select(SqlCondition.build(key, SqlCondition.Dialect.SQLITE), values, nocase);
    }

    private static List<Integer> select(SqlCondition condition, List<String> values, boolean nocase) throws Exception {
        var field = SqlUtils.mapField(FieldKey.CHUNK);
        String tuples = String.join(", ", Collections.nCopies(values.size(), "(?, ?)"));
        String sql = "WITH samples(ordinal, " + field + ") AS (VALUES " + tuples + "), scoped AS (SELECT ordinal, "
                + field + (nocase ? " COLLATE NOCASE" : "") + " AS " + field + " FROM samples)"
                + " SELECT ordinal FROM scoped" + condition.sql() + " ORDER BY ordinal";
        var selected = new ArrayList<Integer>();
        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:");
                var statement = connection.prepareStatement(sql)) {
            int index = 1;
            for (int ordinal = 0; ordinal < values.size(); ordinal++) {
                statement.setInt(index++, ordinal);
                statement.setString(index++, values.get(ordinal));
            }
            for (String parameter : condition.parameters()) {
                statement.setString(index++, parameter);
            }
            try (var result = statement.executeQuery()) {
                while (result.next()) {
                    selected.add(result.getInt(1));
                }
            }
        }
        return selected;
    }
}
