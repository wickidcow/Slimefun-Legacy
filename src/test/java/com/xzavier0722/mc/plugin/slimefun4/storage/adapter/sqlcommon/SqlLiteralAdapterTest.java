package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.mysql.MysqlAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.postgresql.PostgreSqlAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite.SqliteAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Native adapter wiring is intercepted; the only real SQL executed here is SELECT. */
class SqlLiteralAdapterTest {
    private static final String PREFIX = "Owner_%!'\\界;";

    @ParameterizedTest
    @EnumSource(SqlCondition.Dialect.class)
    void nativeReadCarriesOrderedLiteralParameters(SqlCondition.Dialect dialect) {
        var adapter = adapter(dialect);
        var captured = new AtomicReference<Call>();
        doAnswer(invocation -> {
                    captured.set(new Call(invocation.getArgument(0), invocation.getArgument(1)));
                    return List.of();
                })
                .when(adapter)
                .executeQuery(anyString(), anyList());
        var key = selection();

        assertTrue(adapter.getData(key, true).isEmpty());

        assertTrue(captured.get().sql().startsWith("SELECT DISTINCT "));
        assertTrue(
                captured.get().sql().endsWith(SqlCondition.build(key, dialect).sql() + ";"));
        assertEquals(
                List.of(PREFIX, PREFIX, "private_%", "private_%"),
                captured.get().parameters());
        assertFalse(captured.get().sql().contains(PREFIX));
        assertFalse(captured.get().sql().contains(" LIKE "));
    }

    @ParameterizedTest
    @EnumSource(SqlCondition.Dialect.class)
    void removalWiringUsesTheSameBoundSelectorWithoutExecutingSql(SqlCondition.Dialect dialect) {
        var adapter = adapter(dialect);
        var captured = new AtomicReference<Call>();
        doAnswer(invocation -> {
                    captured.set(new Call(invocation.getArgument(0), invocation.getArgument(1)));
                    return null;
                })
                .when(adapter)
                .executeSql(anyString(), anyList());
        var key = selection();

        adapter.validateRecordKey(key);
        adapter.deleteData(key);

        assertTrue(captured.get().sql().startsWith("DELETE FROM "));
        assertTrue(
                captured.get().sql().endsWith(SqlCondition.build(key, dialect).sql() + ";"));
        assertEquals(
                List.of(PREFIX, PREFIX, "private_%", "private_%"),
                captured.get().parameters());
        assertFalse(captured.get().sql().contains(PREFIX));
    }

    @ParameterizedTest
    @EnumSource(SqlCondition.Dialect.class)
    void legacyQueriesRetainTheirUnparameterizedExecutionPath(SqlCondition.Dialect dialect) {
        var adapter = adapter(dialect);
        doReturn(List.of()).when(adapter).executeQuery(anyString());
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addCondition(FieldKey.CHUNK, "legacy%;%");

        adapter.getData(key, false);

        verify(adapter).executeQuery(contains(" LIKE "));
    }

    @ParameterizedTest
    @EnumSource(SqlCondition.Dialect.class)
    void literalRelocationIsRefusedBeforeAConnectionIsRequired(SqlCondition.Dialect dialect) {
        var adapter = adapter(dialect);
        var key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addField(FieldKey.LOCATION);
        key.addField(FieldKey.CHUNK);
        key.addExactCondition(FieldKey.LOCATION, "Case_world;1:2:3");

        assertThrows(UnsupportedOperationException.class, () -> adapter.setData(key, new RecordSet()));
        assertNull(adapter.ds);
    }

    @ParameterizedTest
    @EnumSource(SqlCondition.Dialect.class)
    void legacyInsertStillIgnoresUnusedNullableConditions(SqlCondition.Dialect dialect) {
        var adapter = adapter(dialect);
        doNothing().when(adapter).executeSql(anyString());
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addCondition(FieldKey.CHUNK, (String) null);
        var data = new RecordSet();
        data.put(FieldKey.CHUNK, "world;1:2");
        data.put(FieldKey.DATA_KEY, "state");
        data.put(FieldKey.DATA_VALUE, "value");

        assertDoesNotThrow(() -> adapter.setData(key, data));
        verify(adapter).executeSql(startsWith("INSERT "));
    }

    @Test
    void preparedReadHelperPreservesLiteralSelectionAndReadonlyRows() throws Exception {
        String field = SqlUtils.mapField(FieldKey.CHUNK);
        String exact = PREFIX + "1:2";
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addPrefixCondition(FieldKey.CHUNK, PREFIX);
        var condition = SqlCondition.build(key, SqlCondition.Dialect.SQLITE);
        var parameters = new ArrayList<>(List.of(exact, "OwnerX%!'\\界;1:2", "owner_%!'\\界;1:2"));
        parameters.addAll(condition.parameters());
        String sql = "WITH candidates(" + field + ") AS (VALUES (?),(?),(?)) SELECT " + field + " FROM candidates"
                + condition.sql();

        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var rows = SqlUtils.execQuery(connection, sql, parameters);
            assertEquals(1, rows.size());
            assertEquals(exact, rows.getFirst().getString(FieldKey.CHUNK));
            assertThrows(UnsupportedOperationException.class, () -> rows.add(rows.getFirst()));
            assertThrows(IllegalStateException.class, () -> rows.getFirst().put(FieldKey.CHUNK, "changed"));
        }
    }

    private static RecordKey selection() {
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addField(FieldKey.CHUNK);
        key.addPrefixCondition(FieldKey.CHUNK, PREFIX);
        key.addExactCondition(FieldKey.DATA_KEY, "private_%");
        return key;
    }

    private static SqlCommonAdapter<?> adapter(SqlCondition.Dialect dialect) {
        SqlCommonAdapter<?> adapter =
                switch (dialect) {
                    case SQLITE -> new SqliteAdapter();
                    case MYSQL -> new MysqlAdapter();
                    case POSTGRESQL -> new PostgreSqlAdapter();
                };
        adapter.chunkDataTable = SqlUtils.mapTable(DataScope.CHUNK_DATA);
        return spy(adapter);
    }

    private record Call(String sql, List<String> parameters) {
        private Call {
            parameters = List.copyOf(parameters);
        }
    }
}
