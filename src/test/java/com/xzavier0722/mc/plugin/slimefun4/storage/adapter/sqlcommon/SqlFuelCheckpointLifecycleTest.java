package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch.*;
import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.ItemStackDataCodec;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelCheckpointPlanner;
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

class SqlFuelCheckpointLifecycleTest {
    private static final String PREFIX = "fuel_lifecycle_";
    private static final String LOC = SqlMigrationFixtures.SOURCE;
    private static final String CHUNK = SqlMigrationFixtures.CHUNK;
    private static final String ID = SqlMigrationFixtures.ID;
    private static final long EXPECTED_CHARGE = 73L;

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

    @Test
    void nativeCodecAndSqlLifecycleConserveExactIngredientProgressAndResultAcrossReopen() throws Exception {
        for (boolean encoded : new boolean[] {false, true}) {
            Path path = directory.resolve("lifecycle-" + encoded + ".db");
            var machine = machine(encoded);
            var recipe = recipe();
            Map<Integer, byte[]> original;
            try (var db = open(path)) {
                var idle = provision(db, machine);
                original = idle.inventory();
                var start = FuelCheckpointPlanner.start(machine, idle, UUID.randomUUID(),
                        UUID.randomUUID(), 19, recipe);
                assertEquals(SqlFuelCheckpointTransaction.Result.COMMITTED,
                        SqlFuelCheckpointTransaction.execute(db, PREFIX, start));
                assertEquals(SqlFuelCheckpointTransaction.Result.ALREADY_COMMITTED,
                        SqlFuelCheckpointTransaction.execute(db, PREFIX, start));
                var active = readState(db);
                assertEquals(new ItemStack(Material.DRAGON_BREATH, 1), decode(active, 19));
                assertFalse(active.inventory().containsKey(24));
                var operation = FuelCheckpointPlanner.restore(machine, active, recipe);
                assertNotNull(operation);
                operation.addProgress(13);
                var progress = FuelCheckpointPlanner.progress(machine, active, UUID.randomUUID(),
                        recipe, operation, 13, EXPECTED_CHARGE);
                assertEquals(SqlFuelCheckpointTransaction.Result.COMMITTED,
                        SqlFuelCheckpointTransaction.execute(db, PREFIX, progress));
                assertEquals(SqlFuelCheckpointTransaction.Result.ALREADY_COMMITTED,
                        SqlFuelCheckpointTransaction.execute(db, PREFIX, progress));
            }
            try (var db = open(path)) {
                var active = readState(db);
                var restored = FuelCheckpointPlanner.restore(machine, active, recipe);
                assertEquals(13, restored.getProgress());
                assertEquals(27, restored.getRemainingTicks());
                assertEquals(new ItemStack(Material.GLASS_BOTTLE), restored.getResult());
                assertEquals(new ItemStack(Material.DRAGON_BREATH, 1), decode(active, 19));
                assertThrows(IllegalArgumentException.class,
                        () -> FuelCheckpointPlanner.complete(machine, active, UUID.randomUUID(), recipe));
                restored.addProgress(27);
                var progress = FuelCheckpointPlanner.progress(machine, active, UUID.randomUUID(),
                        recipe, restored, 27, EXPECTED_CHARGE);
                assertEquals(SqlFuelCheckpointTransaction.Result.COMMITTED,
                        SqlFuelCheckpointTransaction.execute(db, PREFIX, progress));
            }
            try (var db = open(path)) {
                var finished = readState(db);
                assertTrue(FuelCheckpointPlanner.restore(machine, finished, recipe).isFinished());
                var completion = FuelCheckpointPlanner.complete(machine, finished, UUID.randomUUID(), recipe);
                assertEquals(SqlFuelCheckpointTransaction.Result.COMMITTED,
                        SqlFuelCheckpointTransaction.execute(db, PREFIX, completion));
                assertEquals(SqlFuelCheckpointTransaction.Result.ALREADY_COMMITTED,
                        SqlFuelCheckpointTransaction.execute(db, PREFIX, completion));
                var idle = readState(db);
                assertNull(FuelCheckpointPlanner.restore(machine, idle, recipe));
                assertNull(idle.data().get(OPERATION));
                assertNull(idle.data().get(CHECKPOINT));
                assertEquals(stored(Long.toString(EXPECTED_CHARGE), encoded), idle.data().get(CHARGE));
                assertEquals(new ItemStack(Material.DRAGON_BREATH, 1), decode(idle, 19));
                assertEquals(new ItemStack(Material.GLASS_BOTTLE), decode(idle, 24));
                for (int slot : original.keySet()) {
                    if (slot != 19) {
                        assertArrayEquals(original.get(slot), idle.inventory().get(slot));
                    }
                }
                assertThrows(IllegalArgumentException.class,
                        () -> FuelCheckpointPlanner.complete(machine, idle, UUID.randomUUID(), recipe));
            }
        }
    }

    @Test
    void refusesWrongRecipeGenerationAndUnpaidOrRewoundProgressWithoutWriting() throws Exception {
        var machine = machine(false);
        var recipe = recipe();
        try (var db = open(directory.resolve("invalid.db"))) {
            var idle = provision(db, machine);
            var start = FuelCheckpointPlanner.start(machine, idle, UUID.randomUUID(), UUID.randomUUID(), 19, recipe);
            SqlFuelCheckpointTransaction.execute(db, PREFIX, start);
            var active = readState(db);
            var original = SqlMigrationFixtures.dump(db, PREFIX);
            var changedRate = new FuelCheckpointPlanner.Machine(
                    machine.worldName(), machine.worldId(), machine.x(), machine.y(), machine.z(),
                    machine.slimefunId(), machine.generationId(), machine.base64Values(), 641,
                    machine.inputs(), machine.outputs());
            assertThrows(IllegalArgumentException.class,
                    () -> FuelCheckpointPlanner.restore(changedRate, active, recipe));
            var wrong = new FuelOperation(new ItemStack(Material.DRAGON_BREATH), new ItemStack(Material.BUCKET), 40);
            assertThrows(IllegalArgumentException.class,
                    () -> FuelCheckpointPlanner.restore(machine, active, wrong));
            assertThrows(IllegalArgumentException.class,
                    () -> FuelCheckpointPlanner.restore(machine(false), active, recipe));
            var observed = FuelCheckpointPlanner.restore(machine, active, recipe);
            observed.addProgress(5);
            assertThrows(IllegalArgumentException.class, () -> FuelCheckpointPlanner.progress(
                    machine, active, UUID.randomUUID(), recipe, observed, 4, EXPECTED_CHARGE));
            var paid = FuelCheckpointPlanner.progress(machine, active, UUID.randomUUID(), recipe, observed, 5, EXPECTED_CHARGE);
            assertEquals(original, SqlMigrationFixtures.dump(db, PREFIX));
            SqlFuelCheckpointTransaction.execute(db, PREFIX, paid);
            var later = readState(db);
            var rewind = new FuelOperation(new ItemStack(Material.DRAGON_BREATH), new ItemStack(Material.GLASS_BOTTLE), 40);
            var committed = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(IllegalArgumentException.class, () -> FuelCheckpointPlanner.progress(
                    machine, later, UUID.randomUUID(), recipe, rewind, 0, EXPECTED_CHARGE));
            assertThrows(IllegalArgumentException.class, () -> FuelCheckpointPlanner.start(
                    machine, later, UUID.randomUUID(), UUID.randomUUID(), 19, recipe));
            assertEquals(committed, SqlMigrationFixtures.dump(db, PREFIX));
        }
    }

    @Test
    void blockedResultAndOpaqueOutputNeverConsumeFuelOrDiscardPendingResult() throws Exception {
        var machine = machine(false);
        var recipe = recipe();
        try (var db = open(directory.resolve("blocked.db"))) {
            var idle = provision(db, machine);
            var blocked = idle.inventory();
            for (int slot : machine.outputs()) {
                blocked.put(slot, ItemStackDataCodec.serialize(new ItemStack(Material.COBBLESTONE, 64)));
            }
            var full = new State(idle.data(), blocked);
            assertThrows(IllegalArgumentException.class,
                    () -> FuelCheckpointPlanner.start(machine, full, UUID.randomUUID(), UUID.randomUUID(), 19, recipe));
            assertEquals(new ItemStack(Material.DRAGON_BREATH, 2), decode(full, 19));
            var opaque = idle.inventory();
            opaque.put(24, "opaque old output".getBytes(StandardCharsets.UTF_8));
            assertThrows(IllegalArgumentException.class, () -> FuelCheckpointPlanner.start(
                    machine, new State(idle.data(), opaque), UUID.randomUUID(), UUID.randomUUID(), 19, recipe));
            // The database distinguishes a missing row from a present empty BLOB.
            // A corrupt stored output must not authorize admission or completion.
            try (var insert = db.prepareStatement("INSERT INTO " + PREFIX + "block_inventory VALUES (?,?,?)")) {
                insert.setString(1, LOC);
                insert.setInt(2, 24);
                insert.setBytes(3, new byte[0]);
                insert.executeUpdate();
            }
            var corrupt = readState(db);
            assertArrayEquals(new byte[0], corrupt.inventory().get(24));
            var unchanged = SqlMigrationFixtures.dump(db, PREFIX);
            assertThrows(IllegalArgumentException.class, () -> FuelCheckpointPlanner.start(
                    machine, corrupt, UUID.randomUUID(), UUID.randomUUID(), 19, recipe));
            assertEquals(unchanged, SqlMigrationFixtures.dump(db, PREFIX));
            try (var delete = db.prepareStatement(
                    "DELETE FROM " + PREFIX + "block_inventory WHERE loc=? AND i_slot=?")) {
                delete.setString(1, LOC);
                delete.setInt(2, 24);
                assertEquals(1, delete.executeUpdate());
            }
            var active = FuelCheckpointPlanner.start(machine, idle, UUID.randomUUID(), UUID.randomUUID(), 19, recipe).after();
            var observed = FuelCheckpointPlanner.restore(machine, active, recipe);
            observed.addProgress(40);
            var finished = FuelCheckpointPlanner.progress(
                    machine, active, UUID.randomUUID(), recipe, observed, 40, EXPECTED_CHARGE).after();
            var corruptResult = finished.inventory();
            corruptResult.put(24, new byte[0]);
            var corruptFinished = new State(finished.data(), corruptResult);
            assertThrows(IllegalArgumentException.class, () -> FuelCheckpointPlanner.complete(
                    machine, corruptFinished, UUID.randomUUID(), recipe));
            assertArrayEquals(new byte[0], corruptFinished.inventory().get(24));
            assertTrue(FuelCheckpointPlanner.restore(machine, corruptFinished, recipe).isFinished());
            var outputBlocked = finished.inventory();
            for (int slot : machine.outputs()) {
                outputBlocked.put(slot, blocked.get(slot));
            }
            var waiting = new State(finished.data(), outputBlocked);
            assertThrows(IllegalArgumentException.class,
                    () -> FuelCheckpointPlanner.complete(machine, waiting, UUID.randomUUID(), recipe));
            assertTrue(FuelCheckpointPlanner.restore(machine, waiting, recipe).isFinished());
            assertEquals(new ItemStack(Material.COBBLESTONE, 64), decode(waiting, 24));
            outputBlocked.remove(25);
            var available = new State(finished.data(), outputBlocked);
            var result = FuelCheckpointPlanner.complete(machine, available, UUID.randomUUID(), recipe).after();
            assertNull(result.data().get(OPERATION));
            assertEquals(new ItemStack(Material.GLASS_BOTTLE), decode(result, 25));
            assertArrayEquals(outputBlocked.get(24), result.inventory().get(24));
            assertArrayEquals(idle.inventory().get(17), result.inventory().get(17));
        }
    }

    @Test
    void completionRespectsStackLimitsAndUsesOnlyRegisteredOutputSlots() throws Exception {
        var machine = machine(false);
        var recipe = recipe();
        try (var db = open(directory.resolve("stack.db"))) {
            var idle = provision(db, machine);
            var active = FuelCheckpointPlanner.start(machine, idle, UUID.randomUUID(), UUID.randomUUID(), 19, recipe).after();
            var operation = FuelCheckpointPlanner.restore(machine, active, recipe);
            operation.addProgress(40);
            var finished = FuelCheckpointPlanner.progress(
                    machine, active, UUID.randomUUID(), recipe, operation, 40, EXPECTED_CHARGE).after();
            var inventory = finished.inventory();
            inventory.put(24, ItemStackDataCodec.serialize(new ItemStack(Material.GLASS_BOTTLE, 63)));
            inventory.put(25, ItemStackDataCodec.serialize(new ItemStack(Material.COBBLESTONE, 64)));
            var result = FuelCheckpointPlanner.complete(
                    machine, new State(finished.data(), inventory), UUID.randomUUID(), recipe).after();
            assertEquals(new ItemStack(Material.GLASS_BOTTLE, 64), decode(result, 24));
            assertEquals(new ItemStack(Material.COBBLESTONE, 64), decode(result, 25));
            assertEquals(new ItemStack(Material.DRAGON_BREATH), decode(result, 19));
            assertArrayEquals(inventory.get(17), result.inventory().get(17));
            assertThrows(IllegalArgumentException.class,
                    () -> FuelCheckpointPlanner.start(machine, idle, UUID.randomUUID(), UUID.randomUUID(), 17, recipe));
        }
    }

    @Test
    void restoreClaimSurvivesReopenAndRejectsAnotherWinnerAndLateSettlement() throws Exception {
        for (boolean encoded : new boolean[] {false, true}) {
            var machine = machine(encoded);
            var path = directory.resolve("restore-claim-" + encoded + ".db");
            FuelCheckpointBatch winner;
            FuelCheckpointBatch loser;
            State paid;
            try (var db = open(path)) {
                paid = seedClaimCandidate(db, machine, 13);
                winner = FuelCheckpointPlanner.claimRestore(machine, paid, recipe());
                loser = FuelCheckpointPlanner.claimRestore(machine, paid, recipe());
                assertNotEquals(winner.after().data().get(REVISION), loser.after().data().get(REVISION));
                assertEquals(SqlFuelCheckpointTransaction.Result.COMMITTED,
                        SqlFuelCheckpointTransaction.execute(db, PREFIX, winner));
            }
            try (var db = open(path)) {
                var held = readState(db);
                assertTrue(held.isRestoreClaimed());
                assertEquals(paid.data().get(REVISION), held.data().get(RESTORE_CLAIM));
                assertEquals(paid.data().get(CHECKPOINT), held.data().get(CHECKPOINT));
                assertEquals(paid.data().get(CHARGE), held.data().get(CHARGE));
                assertTrue(held.matches(winner.after().data(), paid.inventory()));
                assertThrows(IllegalArgumentException.class,
                        () -> FuelCheckpointPlanner.claimRestore(machine, held, recipe()));
                assertThrows(IllegalArgumentException.class,
                        () -> FuelCheckpointPlanner.restore(machine, held, recipe()));
                assertThrows(SQLException.class, () -> SqlFuelCheckpointTransaction.execute(db, PREFIX, loser));
                assertEquals(SqlFuelCheckpointTransaction.Result.ALREADY_COMMITTED,
                        SqlFuelCheckpointTransaction.execute(db, PREFIX, winner));

                var observed = FuelCheckpointPlanner.restore(machine, paid, recipe());
                assertEquals(27, observed.getRemainingTicks());
                observed.addProgress(1);
                var progress = FuelCheckpointPlanner.progress(
                        machine, paid, UUID.randomUUID(), recipe(), observed, 1, EXPECTED_CHARGE);
                assertThrows(IllegalArgumentException.class,
                        () -> new FuelCheckpointBatch(LOC, CHUNK, ID, held, progress.after()));
                assertThrows(SQLException.class, () -> SqlFuelCheckpointTransaction.execute(db, PREFIX, progress));
                assertThrows(SQLException.class,
                        () -> SqlFuelCheckpointTransaction.execute(db, PREFIX, loser.settleRestore(progress)));
                var next = winner.settleRestore(progress);
                assertEquals(SqlFuelCheckpointTransaction.Result.COMMITTED,
                        SqlFuelCheckpointTransaction.execute(db, PREFIX, next));
                assertEquals(SqlFuelCheckpointTransaction.Result.ALREADY_COMMITTED,
                        SqlFuelCheckpointTransaction.execute(db, PREFIX, next));
                assertThrows(SQLException.class, () -> SqlFuelCheckpointTransaction.execute(db, PREFIX, winner));
            }
            try (var db = open(path)) {
                var settled = readState(db);
                assertFalse(settled.isRestoreClaimed());
                assertEquals(14, FuelCheckpointPlanner.restore(machine, settled, recipe()).getProgress());
                assertEquals(paid.data().get(CHARGE), settled.data().get(CHARGE));
                assertTrue(settled.matches(settled.data(), paid.inventory()));
            }
        }
    }

    @Test
    void finishedRestoreSettlementClearsClaimWithExactlyOneBottle() throws Exception {
        var machine = machine(false);
        var path = directory.resolve("restore-complete.db");
        FuelCheckpointBatch settlement;
        try (var db = open(path)) {
            var paid = seedClaimCandidate(db, machine, 40);
            var claim = FuelCheckpointPlanner.claimRestore(machine, paid, recipe());
            var complete = FuelCheckpointPlanner.complete(machine, paid, UUID.randomUUID(), recipe());
            assertThrows(IllegalArgumentException.class,
                    () -> FuelCheckpointPlanner.claimRestore(machine, complete.after(), recipe()));
            assertThrows(IllegalArgumentException.class,
                    () -> new FuelCheckpointBatch(LOC, CHUNK, ID, paid, claim.after()));
            var other = new FuelCheckpointBatch("other;10:64:-20", "other;0:-2", ID, paid, complete.after());
            assertThrows(IllegalArgumentException.class, () -> claim.settleRestore(other));
            settlement = claim.settleRestore(complete);
            assertEquals(SqlFuelCheckpointTransaction.Result.COMMITTED,
                    SqlFuelCheckpointTransaction.execute(db, PREFIX, claim));
            assertThrows(SQLException.class, () -> SqlFuelCheckpointTransaction.execute(db, PREFIX, complete));
            assertFalse(readState(db).inventory().containsKey(24));
            assertEquals(SqlFuelCheckpointTransaction.Result.COMMITTED,
                    SqlFuelCheckpointTransaction.execute(db, PREFIX, settlement));
        }
        try (var db = open(path)) {
            assertEquals(SqlFuelCheckpointTransaction.Result.ALREADY_COMMITTED,
                    SqlFuelCheckpointTransaction.execute(db, PREFIX, settlement));
            var finished = readState(db);
            assertFalse(finished.isRestoreClaimed());
            assertNull(FuelCheckpointPlanner.restore(machine, finished, recipe()));
            assertEquals(new ItemStack(Material.GLASS_BOTTLE), decode(finished, 24));
            assertEquals(new ItemStack(Material.DRAGON_BREATH), decode(finished, 19));
            assertFalse(finished.inventory().containsKey(25));
        }
    }

    private static State seedClaimCandidate(Connection db, FuelCheckpointPlanner.Machine machine, int ticks)
            throws Exception {
        provision(db, machine);
        // The shared synthetic migration fixture includes intentionally undecodable rows.
        // This isolated native owner starts with only its native ingredient stack.
        try (var clear = db.prepareStatement("DELETE FROM " + PREFIX + "block_inventory WHERE loc=? AND i_slot<>19")) {
            clear.setString(1, LOC);
            clear.executeUpdate();
        }
        var start = FuelCheckpointPlanner.start(
                machine, readState(db), UUID.randomUUID(), UUID.randomUUID(), 19, recipe());
        SqlFuelCheckpointTransaction.execute(db, PREFIX, start);
        var active = readState(db);
        var observed = FuelCheckpointPlanner.restore(machine, active, recipe());
        observed.addProgress(ticks);
        var progress = FuelCheckpointPlanner.progress(
                machine, active, UUID.randomUUID(), recipe(), observed, ticks, EXPECTED_CHARGE);
        SqlFuelCheckpointTransaction.execute(db, PREFIX, progress);
        return readState(db);
    }

    private static FuelCheckpointPlanner.Machine machine(boolean encoded) {
        return new FuelCheckpointPlanner.Machine(
                "old_'world", new UUID(1, 2), 10, 64, -20, ID, UUID.randomUUID(), encoded, 640,
                List.of(19, 20), List.of(24, 25));
    }

    private static FuelOperation recipe() {
        return new FuelOperation(new ItemStack(Material.DRAGON_BREATH), new ItemStack(Material.GLASS_BOTTLE), 40);
    }

    private static Connection open(Path path) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + path);
    }

    private static String stored(String text, boolean encoded) {
        return encoded ? Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)) : text;
    }

    private static State provision(Connection db, FuelCheckpointPlanner.Machine machine) throws Exception {
        SqlMigrationFixtures.create(db, PREFIX);
        SqlMigrationFixtures.execute(db, "INSERT INTO " + PREFIX + "block_data VALUES (?,?,?)",
                LOC, CHARGE, stored(Long.toString(EXPECTED_CHARGE), machine.base64Values()));
        try (var statement = db.prepareStatement("INSERT INTO " + PREFIX + "block_inventory VALUES (?,?,?)")) {
            statement.setString(1, LOC);
            statement.setInt(2, 19);
            statement.setBytes(3, ItemStackDataCodec.serialize(new ItemStack(Material.DRAGON_BREATH, 2)));
            statement.executeUpdate();
        }
        var provision = FuelCheckpointBatch.provisionIdle(LOC, CHUNK, ID,
                Map.of(CHARGE, stored(Long.toString(EXPECTED_CHARGE), machine.base64Values())),
                SqlMigrationFixtures.inventory(db, PREFIX, "block_inventory", LOC),
                EXPECTED_CHARGE, machine.base64Values(), machine.generationId(), UUID.randomUUID());
        assertEquals(SqlFuelCheckpointTransaction.Result.COMMITTED,
                SqlFuelCheckpointTransaction.execute(db, PREFIX, provision));
        return readState(db);
    }

    private static State readState(Connection db) throws SQLException {
        return SqlFuelCheckpointTransaction.read(db, PREFIX, LOC, CHUNK, ID);
    }

    private static ItemStack decode(State state, int slot) throws Exception {
        return ItemStackDataCodec.deserialize(state.inventory().get(slot));
    }
}
