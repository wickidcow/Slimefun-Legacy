package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch.*;
import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.ItemStackDataCodec;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelCheckpointPlanner;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelCheckpointPlanner.Machine;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelCheckpointPlanner.ReceiverCredit;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelOperation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

/** Detached native operation observations and real SQLite commits. No live network or ticker. */
class SqlClaimedFuelProductionTest {
    private static final String PREFIX = "native_payment_";
    private static final String LOC = SqlMigrationFixtures.SOURCE;
    private static final String CHUNK = SqlMigrationFixtures.CHUNK;
    private static final String ID = SqlMigrationFixtures.ID;
    private static final String WORLD = "old_'world";
    private static final long BUFFER = 73L;
    private static final long SECOND_BALANCE = Long.MAX_VALUE - 5L;

    @TempDir
    Path directory;

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private record Burn(Machine machine, FuelOperation recipe, FuelCheckpointBatch claim, UUID first, UUID second) {
        String stored(String raw) {
            return machine.base64Values()
                    ? Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8)) : raw;
        }

        List<ReceiverCredit> split(long joules) {
            return List.of(
                    new ReceiverCredit(11, 64, -20, "CAP", first, stored("0175"), 1000, joules - 5),
                    new ReceiverCredit(12, 64, -20, "CAP", second, stored(Long.toString(SECOND_BALANCE)),
                            Long.MAX_VALUE, 5));
        }

        FuelOperation observed(int ticks) {
            var operation = FuelCheckpointPlanner.restore(machine, claim.before(), recipe);
            if (ticks > 0) operation.addProgress(ticks);
            return operation;
        }

        NetworkSettlementBatch plan(int ticks, long joules) {
            return FuelCheckpointPlanner.settleClaimedProduction(
                    machine, claim, UUID.randomUUID(), recipe, observed(ticks), ticks, joules, split(joules));
        }
    }

    @Test
    void exactRemainingTicksPayOnceAndPreserveTheBufferAfterReopen() throws Exception {
        for (boolean encoded : new boolean[] {false, true}) {
            for (boolean lava : new boolean[] {false, true}) {
                var file = directory.resolve("resume-" + encoded + "-" + lava + ".db");
                int ticks = lava ? 54 : 27;
                long joules = lava ? 540L : 486L;
                Burn burn;
                NetworkSettlementBatch payment;
                try (var db = open(file)) {
                    burn = seed(db, encoded, lava);
                    assertEquals(ticks, burn.observed(0).getRemainingTicks());
                }
                try (var db = open(file)) {
                    payment = burn.plan(ticks, joules);
                    assertEquals(joules, payment.actuallyProduced());
                    assertEquals(0L, payment.unallocated());
                    assertEquals(NetworkSettlementBatch.StoredState.BEFORE,
                            SqlNetworkSettlementTransaction.inspect(db, PREFIX, payment));
                    assertEquals(SqlNetworkSettlementTransaction.Result.COMMITTED,
                            SqlNetworkSettlementTransaction.execute(db, PREFIX, payment));
                }
                try (var db = open(file)) {
                    assertEquals(NetworkSettlementBatch.StoredState.AFTER,
                            SqlNetworkSettlementTransaction.inspect(db, PREFIX, payment));
                    var paid = SqlMigrationFixtures.dump(db, PREFIX);
                    assertEquals(SqlNetworkSettlementTransaction.Result.ALREADY_COMMITTED,
                            SqlNetworkSettlementTransaction.execute(db, PREFIX, payment));
                    assertThrows(SQLException.class,
                            () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, burn.plan(ticks, joules)));
                    assertEquals(paid, SqlMigrationFixtures.dump(db, PREFIX));
                    assertEquals(burn.stored(Long.toString(175 + joules - 5)), charge(db, 11));
                    assertEquals(burn.stored(Long.toString(Long.MAX_VALUE)), charge(db, 12));
                    State finished = read(db);
                    assertFalse(finished.isRestoreClaimed());
                    assertEquals(burn.stored("73"), finished.data().get(CHARGE));
                    assertTrue(finished.matches(finished.data(), burn.claim.before().inventory()));
                    assertTrue(FuelCheckpointPlanner.restore(burn.machine, finished, burn.recipe).isFinished());
                    var complete = FuelCheckpointPlanner.complete(
                            burn.machine, finished, UUID.randomUUID(), burn.recipe);
                    assertEquals(SqlFuelCheckpointTransaction.Result.COMMITTED,
                            SqlFuelCheckpointTransaction.execute(db, PREFIX, complete));
                    assertEquals(SqlFuelCheckpointTransaction.Result.ALREADY_COMMITTED,
                            SqlFuelCheckpointTransaction.execute(db, PREFIX, complete));
                }
                try (var db = open(file)) {
                    var result = read(db);
                    assertNull(FuelCheckpointPlanner.restore(burn.machine, result, burn.recipe));
                    assertEquals(burn.stored("73"), result.data().get(CHARGE));
                    assertEquals(java.util.Set.of(20, 24), result.inventory().keySet());
                    assertArrayEquals(burn.claim.before().inventory().get(20), result.inventory().get(20));
                    assertEquals(burn.recipe.getResult(), ItemStackDataCodec.deserialize(result.inventory().get(24)));
                    var closed = SqlMigrationFixtures.dump(db, PREFIX);
                    assertThrows(SQLException.class,
                            () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, payment));
                    assertEquals(closed, SqlMigrationFixtures.dump(db, PREFIX));
                }
            }
        }
    }

    @Test
    void refusesBalancedButUnearnedOrMisdirectedCredits() throws Exception {
        try (var db = open(directory.resolve("bounds.db"))) {
            var burn = seed(db, false, false);
            var original = SqlMigrationFixtures.dump(db, PREFIX);
            // Each pair of deposits adds up. The proposed energy still disagrees with the burn.
            assertThrows(IllegalArgumentException.class, () -> burn.plan(1, 486));
            assertThrows(IllegalArgumentException.class, () -> burn.plan(27, 485));
            assertThrows(IllegalArgumentException.class, () -> burn.plan(28, 504));
            assertThrows(IllegalArgumentException.class, () -> FuelCheckpointPlanner.settleClaimedProduction(
                    burn.machine, burn.claim, UUID.randomUUID(), burn.recipe, burn.observed(2), 1, 18, burn.split(18)));
            assertThrows(IllegalArgumentException.class, () -> FuelCheckpointPlanner.settleClaimedProduction(
                    burn.machine, burn.claim, UUID.randomUUID(), burn.recipe, burn.observed(0), 0, 0, burn.split(18)));
            var advanced = burn.plan(1, 18).fuel();
            assertThrows(IllegalArgumentException.class, () -> FuelCheckpointPlanner.settleClaimedProduction(
                    burn.machine, advanced, UUID.randomUUID(), burn.recipe, burn.observed(1), 1, 18, burn.split(18)));
            for (var invalid : List.of(
                    new ReceiverCredit(11, 64, -20, "CAP", burn.first, "175", 192, 18),
                    new ReceiverCredit(11, 64, -20, "CAP", burn.first, "175", 1000, 17),
                    new ReceiverCredit(11, 64, -20, "CAP", burn.first, "175", 1000, -18),
                    new ReceiverCredit(12, 64, -20, "CAP", burn.second, Long.toString(SECOND_BALANCE),
                            Long.MAX_VALUE, 18),
                    new ReceiverCredit(10, 64, -20, "CAP", burn.first, "73", 1000, 18),
                    new ReceiverCredit(11, 64, -20, "CAP", burn.machine.generationId(), "175", 1000, 18))) {
                assertThrows(IllegalArgumentException.class, () -> FuelCheckpointPlanner.settleClaimedProduction(
                        burn.machine, burn.claim, UUID.randomUUID(), burn.recipe, burn.observed(1),
                        1, 18, List.of(invalid)));
            }
            assertEquals(original, SqlMigrationFixtures.dump(db, PREFIX));
        }
    }

    @Test
    void anotherClaimForTheSameFuelCannotPayOrConsumeTheWinnersRevision() throws Exception {
        try (var db = open(directory.resolve("two-claims.db"))) {
            var burn = seed(db, true, false);
            var other = FuelCheckpointPlanner.claimRestore(burn.machine, burn.claim.before(), burn.recipe);
            var loser = FuelCheckpointPlanner.settleClaimedProduction(
                    burn.machine, other, UUID.randomUUID(), burn.recipe, burn.observed(1), 1, 18, burn.split(18));
            var winner = burn.plan(1, 18);
            var initial = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.inspect(db, PREFIX, loser));
            assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, loser));
            assertEquals(initial, SqlMigrationFixtures.dump(db, PREFIX));
            assertEquals(SqlNetworkSettlementTransaction.Result.COMMITTED,
                    SqlNetworkSettlementTransaction.execute(db, PREFIX, winner));
            var paid = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(SQLException.class, () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, loser));
            assertEquals(paid, SqlMigrationFixtures.dump(db, PREFIX));
            assertEquals(burn.stored("188"), charge(db, 11));
            assertEquals(26, FuelCheckpointPlanner.restore(burn.machine, read(db), burn.recipe).getRemainingTicks());
        }
    }

    @Test
    void failedSecondDepositRestoresTheClaimAndRetryPaysOnlyNewProgress() throws Exception {
        var file = directory.resolve("rollback.db");
        NetworkSettlementBatch payment;
        Burn burn;
        try (var db = open(file)) {
            burn = seed(db, true, true);
            payment = burn.plan(1, 10);
            var original = SqlMigrationFixtures.dump(db, PREFIX);
            try (var statement = db.createStatement()) {
                statement.execute("CREATE TEMP TRIGGER reject_second BEFORE UPDATE OF data_val ON " + PREFIX
                        + "block_data WHEN NEW.loc LIKE '%;12:64:-20' AND NEW.data_key='energy-charge'"
                        + " BEGIN SELECT RAISE(ABORT, 'test receiver rejected'); END");
            }
            var failure = assertThrows(SQLException.class,
                    () -> SqlNetworkSettlementTransaction.execute(db, PREFIX, payment));
            assertTrue(failure.getMessage().contains("test receiver rejected"), failure::getMessage);
            assertEquals(original, SqlMigrationFixtures.dump(db, PREFIX));
            assertTrue(read(db).isRestoreClaimed());
        }
        try (var db = open(file)) {
            assertEquals(NetworkSettlementBatch.StoredState.BEFORE,
                    SqlNetworkSettlementTransaction.inspect(db, PREFIX, payment));
            assertEquals(SqlNetworkSettlementTransaction.Result.COMMITTED,
                    SqlNetworkSettlementTransaction.execute(db, PREFIX, payment));
            assertEquals(burn.stored("180"), charge(db, 11));
            assertEquals(burn.stored(Long.toString(Long.MAX_VALUE)), charge(db, 12));
            var state = read(db);
            assertFalse(state.isRestoreClaimed());
            assertEquals(burn.stored("73"), state.data().get(CHARGE));
            assertEquals(53, FuelCheckpointPlanner.restore(burn.machine, state, burn.recipe).getRemainingTicks());
            assertTrue(state.matches(state.data(), burn.claim.before().inventory()));
        }
    }

    private static Burn seed(Connection db, boolean encoded, boolean lava) throws Exception {
        SqlMigrationFixtures.create(db, PREFIX);
        // This isolated schema starts with legacy fixture blobs. Replace only the test owner's rows.
        SqlMigrationFixtures.execute(db, "DELETE FROM " + PREFIX + "block_inventory WHERE loc=?", LOC);
        var machine = new Machine(WORLD, new UUID(1, 2), 10, 64, -20, ID, UUID.randomUUID(), encoded,
                lava ? 10 : 18, lava ? List.of(19, 20, 45, 46, 47, 48) : List.of(19, 20),
                lava ? List.of(24, 25, 50, 51, 52, 53) : List.of(24, 25));
        var recipe = new FuelOperation(new ItemStack(lava ? Material.LAVA_BUCKET : Material.DRAGON_BREATH),
                new ItemStack(lava ? Material.BUCKET : Material.GLASS_BOTTLE), lava ? 80 : 40);
        int input = lava ? 48 : 19;
        var inventory = Map.of(input, ItemStackDataCodec.serialize(recipe.getIngredient()),
                20, ItemStackDataCodec.serialize(new ItemStack(Material.AMETHYST_SHARD, 3)));
        try (var insert = db.prepareStatement("INSERT INTO " + PREFIX + "block_inventory VALUES (?,?,?)")) {
            for (var item : inventory.entrySet()) {
                insert.setString(1, LOC);
                insert.setInt(2, item.getKey());
                insert.setBytes(3, item.getValue());
                insert.executeUpdate();
            }
        }
        String balance = Long.toString(BUFFER);
        if (encoded) balance = Base64.getEncoder().encodeToString(balance.getBytes(StandardCharsets.UTF_8));
        SqlMigrationFixtures.execute(db, "INSERT INTO " + PREFIX + "block_data VALUES (?,?,?)", LOC, CHARGE, balance);
        var initial = FuelCheckpointBatch.provisionIdle(LOC, CHUNK, ID, Map.of(CHARGE, balance), inventory,
                BUFFER, encoded, machine.generationId(), UUID.randomUUID());
        commit(db, initial);
        var start = FuelCheckpointPlanner.start(machine, read(db), UUID.randomUUID(), UUID.randomUUID(), input, recipe);
        commit(db, start);
        var consumed = read(db);
        assertEquals(java.util.Set.of(20), consumed.inventory().keySet());
        var active = FuelCheckpointPlanner.restore(machine, consumed, recipe);
        int paid = lava ? 26 : 13;
        active.addProgress(paid);
        commit(db, FuelCheckpointPlanner.progress(machine, consumed, UUID.randomUUID(), recipe, active, paid, BUFFER));
        var claim = FuelCheckpointPlanner.claimRestore(machine, read(db), recipe);
        commit(db, claim);
        var burn = new Burn(machine, recipe, claim, UUID.randomUUID(), UUID.randomUUID());
        for (int x : new int[] {11, 12}) {
            String loc = WORLD + ";" + x + ":64:-20";
            SqlMigrationFixtures.execute(
                    db, "INSERT INTO " + PREFIX + "block_record VALUES (?,?,?)", loc, CHUNK, "CAP");
            SqlMigrationFixtures.execute(db, "INSERT INTO " + PREFIX + "block_data VALUES (?,?,?)",
                    loc, NetworkSettlementBatch.ACCOUNT_GENERATION,
                    burn.stored((x == 11 ? burn.first : burn.second).toString()));
            SqlMigrationFixtures.execute(db, "INSERT INTO " + PREFIX + "block_data VALUES (?,?,?)",
                    loc, CHARGE, burn.stored(x == 11 ? "0175" : Long.toString(SECOND_BALANCE)));
        }
        return burn;
    }

    private static String charge(Connection db, int x) throws SQLException {
        try (var query = db.prepareStatement(
                "SELECT data_val FROM " + PREFIX + "block_data WHERE loc=? AND data_key=?")) {
            query.setString(1, WORLD + ";" + x + ":64:-20");
            query.setString(2, CHARGE);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getString(1);
            }
        }
    }

    private static void commit(Connection db, FuelCheckpointBatch plan) throws SQLException {
        assertEquals(SqlFuelCheckpointTransaction.Result.COMMITTED,
                SqlFuelCheckpointTransaction.execute(db, PREFIX, plan));
    }

    private static Connection open(Path file) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + file);
    }

    private static State read(Connection db) throws SQLException {
        return SqlFuelCheckpointTransaction.read(db, PREFIX, LOC, CHUNK, ID);
    }
}
