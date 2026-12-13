package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.OrdinaryRelocationStore.Observation;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.OrdinaryRelocationIntent;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/** Actual external SQL engines, with synthetic opaque payloads and isolated fixture tables. */
class SqlOrdinaryRelocationExternalDatabaseTest {

    private static final String SOURCE = SqlMigrationFixtures.SOURCE;
    private static final String TARGET = "new_'world;42:64:5";
    private static final String TARGET_CHUNK = "new_'world;2:0";
    private static final String ID = SqlMigrationFixtures.ID;
    private static final String UNRELATED = "unrelated;11:64:-20";

    @TestFactory
    Stream<DynamicTest> explicitlyConfiguredExternalDatabasesVerifyOrdinaryRelocation() {
        return Stream.of("MYSQL", "POSTGRES")
                .filter(name -> System.getenv("LEGACY_MIGRATION_" + name + "_URL") != null)
                .map(name -> DynamicTest.dynamicTest(name + " ordinary relocation, rollback and readback", () -> {
                    String prefix = "reloc_"
                            + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "_";
                    try (var connection = DriverManager.getConnection(
                            System.getenv("LEGACY_MIGRATION_" + name + "_URL"),
                            System.getenv("LEGACY_MIGRATION_" + name + "_USER"),
                            System.getenv("LEGACY_MIGRATION_" + name + "_PASSWORD"))) {
                        try {
                            SqlMigrationFixtures.create(connection, prefix, true);
                            verifyTransaction(connection, prefix);
                        } finally {
                            dropFixtures(connection, prefix);
                        }
                        try {
                            SqlMigrationFixtures.create(connection, prefix, false);
                            var original = SqlMigrationFixtures.dump(connection, prefix);
                            var intent = capture(connection, prefix);
                            assertThrows(
                                    SQLException.class,
                                    () -> SqlVerifiedBlockRelocation.execute(
                                            connection, prefix + "block_record", intent));
                            assertEquals(original, SqlMigrationFixtures.dump(connection, prefix));
                            assertEquals(
                                    Observation.SOURCE_MATCHES,
                                    SqlVerifiedBlockRelocation.inspect(connection, prefix + "block_record", intent));
                        } finally {
                            dropFixtures(connection, prefix);
                        }
                    }
                }));
    }

    private static OrdinaryRelocationIntent capture(Connection connection, String prefix) throws SQLException {
        return SqlVerifiedBlockRelocation.capture(
                connection,
                prefix + "block_record",
                UUID.randomUUID(),
                SOURCE,
                TARGET,
                SqlMigrationFixtures.CHUNK,
                TARGET_CHUNK,
                ID);
    }

    private static void verifyTransaction(Connection connection, String prefix) throws Exception {
        String table = prefix + "block_record";
        var fixture = SqlMigrationFixtures.plan();
        var original = SqlMigrationFixtures.dump(connection, prefix);
        int isolation = connection.getTransactionIsolation();
        var intent = capture(connection, prefix);
        assertTrue(intent.matchesChildren(fixture.sourceData(), fixture.inventory()));
        assertEquals(Observation.SOURCE_MATCHES, SqlVerifiedBlockRelocation.inspect(connection, table, intent));
        assertEquals(original, SqlMigrationFixtures.dump(connection, prefix));

        SqlMigrationFixtures.execute(
                connection, "INSERT INTO " + table + " VALUES (?, ?, ?)", TARGET, TARGET_CHUNK, "OCCUPIED");
        var occupied = SqlMigrationFixtures.dump(connection, prefix);
        assertThrows(SQLException.class, () -> capture(connection, prefix));
        assertThrows(SQLException.class, () -> SqlVerifiedBlockRelocation.execute(connection, table, intent));
        assertEquals(Observation.CONFLICT, SqlVerifiedBlockRelocation.inspect(connection, table, intent));
        assertEquals(occupied, SqlMigrationFixtures.dump(connection, prefix));
        SqlMigrationFixtures.execute(connection, "DELETE FROM " + table + " WHERE loc = ?", TARGET);

        SqlMigrationFixtures.execute(
                connection,
                "UPDATE " + prefix + "block_data SET data_val = ? WHERE loc = ? AND data_key = ?",
                "changed after capture",
                SOURCE,
                "opaque:key");
        var changed = SqlMigrationFixtures.dump(connection, prefix);
        assertEquals(Observation.CONFLICT, SqlVerifiedBlockRelocation.inspect(connection, table, intent));
        assertThrows(SQLException.class, () -> SqlVerifiedBlockRelocation.execute(connection, table, intent));
        assertEquals(changed, SqlMigrationFixtures.dump(connection, prefix));
        SqlMigrationFixtures.execute(
                connection,
                "UPDATE " + prefix + "block_data SET data_val = ? WHERE loc = ? AND data_key = ?",
                fixture.sourceData().get("opaque:key"),
                SOURCE,
                "opaque:key");
        assertEquals(original, SqlMigrationFixtures.dump(connection, prefix));

        // All row updates and readback have run when commit is called. A failure
        // before the real commit must roll back even the cascading child changes.
        var refusedCommit = assertThrows(
                SQLException.class,
                () -> SqlVerifiedBlockRelocation.execute(failCommit(connection, false), table, intent));
        assertEquals("Injected relocation commit acknowledgement failure", refusedCommit.getMessage());
        assertEquals(original, SqlMigrationFixtures.dump(connection, prefix));
        assertEquals(Observation.SOURCE_MATCHES, SqlVerifiedBlockRelocation.inspect(connection, table, intent));
        assertTrue(connection.getAutoCommit());
        assertEquals(isolation, connection.getTransactionIsolation());

        // A commit can reach the database before acknowledgement is lost.
        // Inspection is read-only; never replay or create a second owner.
        var lostAcknowledgement = assertThrows(
                SQLException.class,
                () -> SqlVerifiedBlockRelocation.execute(failCommit(connection, true), table, intent));
        assertEquals("Injected relocation commit acknowledgement failure", lostAcknowledgement.getMessage());
        assertEquals(Observation.TARGET_MATCHES, SqlVerifiedBlockRelocation.inspect(connection, table, intent));
        assertTrue(connection.getAutoCommit());
        assertEquals(isolation, connection.getTransactionIsolation());
        assertPersistedDestination(connection, prefix);
        var committed = SqlMigrationFixtures.dump(connection, prefix);
        assertThrows(SQLException.class, () -> SqlVerifiedBlockRelocation.execute(connection, table, intent));
        assertEquals(committed, SqlMigrationFixtures.dump(connection, prefix));
    }

    private static void assertPersistedDestination(Connection connection, String prefix) throws SQLException {
        var fixture = SqlMigrationFixtures.plan();
        Map<String, List<String>> parents = new HashMap<>();
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT loc, chunk, sf_id FROM " + prefix + "block_record")) {
            while (rows.next()) {
                parents.put(rows.getString(1), List.of(rows.getString(2), rows.getString(3)));
            }
        }
        assertEquals(
                Map.of(
                        TARGET, List.of(TARGET_CHUNK, ID),
                        UNRELATED, List.of(SqlMigrationFixtures.CHUNK, "OTHER_MACHINE")),
                parents);
        Map<String, String> data = new HashMap<>();
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT loc, data_key, data_val FROM " + prefix + "block_data")) {
            while (rows.next()) {
                assertEquals(TARGET, rows.getString(1));
                assertFalse(data.containsKey(rows.getString(2)));
                data.put(rows.getString(2), rows.getString(3));
            }
        }
        assertEquals(fixture.sourceData(), data);
        assertEquals(fixture.inventorySize(), SqlMigrationFixtures.count(connection, prefix + "block_inventory"));
        assertTrue(fixture.matchesInventory(
                SqlMigrationFixtures.inventory(connection, prefix, "block_inventory", TARGET)));
        assertTrue(SqlMigrationFixtures.inventory(connection, prefix, "block_inventory", SOURCE)
                .isEmpty());
        assertEquals(0, SqlMigrationFixtures.count(connection, prefix + "universal_record"));
        assertEquals(0, SqlMigrationFixtures.count(connection, prefix + "universal_data"));
        assertEquals(0, SqlMigrationFixtures.count(connection, prefix + "universal_inventory"));
    }

    private static Connection failCommit(Connection connection, boolean afterCommit) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("commit")) {
                        if (afterCommit) {
                            connection.commit();
                        }
                        throw new SQLException("Injected relocation commit acknowledgement failure");
                    }
                    try {
                        return method.invoke(connection, arguments);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
    }

    private static void dropFixtures(Connection connection, String prefix) throws SQLException {
        // Drop only this test's randomly prefixed disposable tables, children first.
        try (var statement = connection.createStatement()) {
            for (String table : List.of(
                    "universal_inventory",
                    "universal_data",
                    "universal_record",
                    "block_inventory",
                    "block_data",
                    "block_record")) {
                statement.execute("DROP TABLE IF EXISTS " + prefix + table);
            }
        }
    }
}
