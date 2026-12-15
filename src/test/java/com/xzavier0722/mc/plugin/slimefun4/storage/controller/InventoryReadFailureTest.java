package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import city.norain.slimefun4.api.menu.UniversalMenu;
import city.norain.slimefun4.api.menu.UniversalMenuPreset;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.IDataSourceAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite.SqliteAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite.SqliteConfig;
import com.xzavier0722.mc.plugin.slimefun4.storage.callback.IAsyncReadCallback;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.BackpackInventoryBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.ScopeKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.attributes.UniversalDataTrait;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.DataUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.ItemStackDataCodec;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.core.attributes.MachineProcessHolder;
import io.github.thebusybiscuit.slimefun4.core.machines.MachineProcessor;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.electric.generators.CoalGenerator;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelCheckpointPlanner;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelOperation;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

/** Actual controller loads with SQLite-backed reads and intercepted write submissions, not a server-world test. */
class InventoryReadFailureTest {
    private ServerMock server;
    private InventoryReadTestPlugin fixture;

    @TempDir
    Path directory;

    enum Kind {
        BLOCK,
        UNIVERSAL,
        BACKPACK
    }

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        server.addSimpleWorld("old_world");
        fixture = new InventoryReadTestPlugin(server);
        new BlockPreset();
        new UniversalPreset();
    }

    @AfterEach
    void tearDown() {
        try {
            if (fixture != null) fixture.close();
        } finally {
            MockBukkit.unmock();
        }
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void failedLoadRetainsRowsBlocksSavesAndRecoversOnlyAfterCompleteRetry(Kind kind) throws Exception {
        try (Harness harness = new Harness(kind)) {
            byte[] valid = ItemStackDataCodec.serialize(StoredInventoryReaderTest.item());
            byte[] bad = {'S', 'F', '2', 0};
            harness.store.put("0", valid);
            harness.store.put("8", bad);
            assertThrows(IllegalStateException.class, harness::load);
            harness.assertUnpublished();
            var diagnostic = harness.recoverySnapshot();
            assertEquals(1, diagnostic.totalEntries());
            assertTrue(diagnostic.hasEntries());
            assertEquals(0, harness.writes.get());
            assertArrayEquals(bad, harness.store.raw("8"));
            assertArrayEquals(valid, harness.store.raw("0"));
            assertTrue(harness.save().isCompletedExceptionally());
            assertEquals(0, harness.writes.get());
            harness.store.reopen();
            assertThrows(IllegalStateException.class, harness::load);
            assertArrayEquals(bad, harness.store.raw("8"));

            // Represents an explicit external repair/restore; the loader itself never rewrites data.
            harness.store.put("8", valid);
            ItemStack[] contents = harness.load();
            assertFalse(harness.recoverySnapshot().hasEntries());
            assertEquals(1, diagnostic.totalEntries(), "Old diagnostic snapshots must stay detached");
            assertEquals(37, contents[0].getAmount());
            assertEquals(37, contents[8].getAmount());
            assertEquals(StoredInventoryReaderTest.item().getItemMeta(), contents[8].getItemMeta());
            assertFalse(harness.save().isCompletedExceptionally());
            assertArrayEquals(valid, harness.store.raw("8"));
        }
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void outOfRangeAndMalformedSlotKeysBlockLoadsWithoutDeletion(Kind kind) throws Exception {
        for (String slot : List.of("-1", "54", "not-a-slot")) {
            try (Harness harness = new Harness(kind)) {
                byte[] valid = ItemStackDataCodec.serialize(StoredInventoryReaderTest.item());
                harness.store.put(slot, valid);
                assertThrows(IllegalStateException.class, harness::load);
                harness.assertUnpublished();
                assertTrue(harness.save().isCompletedExceptionally());
                assertEquals(0, harness.writes.get());
                assertArrayEquals(valid, harness.store.raw(slot));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = Kind.class,
            names = {"BLOCK", "UNIVERSAL"})
    void missingPresetKeepsItemsUnavailableButRecoverable(Kind kind) throws Exception {
        try (Harness harness = new Harness(kind)) {
            byte[] valid = ItemStackDataCodec.serialize(StoredInventoryReaderTest.item());
            harness.store.put("8", valid);
            Slimefun.getRegistry().getMenuPresets().remove(harness.id());
            assertThrows(IllegalStateException.class, harness::load);
            harness.assertUnpublished();
            assertTrue(harness.save().isCompletedExceptionally());
            assertEquals(0, harness.writes.get());
            new BlockPreset();
            new UniversalPreset();
            assertEquals(37, harness.load()[8].getAmount());
            assertArrayEquals(valid, harness.store.raw("8"));
        }
    }

    @Test
    void migrationChecksUnreadableSourceBeforeAllocatingDestinationOrRemovingSource() throws Exception {
        AtomicInteger sideEffects = new AtomicInteger();
        var controller = new BlockDataController() {
            @Override
            public SlimefunUniversalBlockData createUniversalBlock(Location location, String id) {
                sideEffects.incrementAndGet();
                throw new AssertionError("Migration must not reach destination creation");
            }

            @Override
            public void removeBlockData(Location location) {
                sideEffects.incrementAndGet();
            }
        };
        var method = BlockDataController.class.getDeclaredMethod(
                "migrateUniversalData", Location.class, String.class, List.class, List.class);
        method.setAccessible(true);
        byte[] broken = {'S', 'F', '2', 0};
        var record = StoredInventoryReaderTest.row("8", broken);
        InvocationTargetException failure = assertThrows(
                InvocationTargetException.class,
                () -> method.invoke(controller, location(), "READ_UNIVERSAL", List.of(), List.of(record)));
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertEquals(0, sideEffects.get());
        assertArrayEquals(broken, (byte[]) record.getValue(FieldKey.INVENTORY_ITEM));
        assertTrue(Slimefun.getTickerTask().getTickLocations().isEmpty());
    }

    @Test
    void collectionCallbackRunsOnlyAfterAllLoadsAndNeverAfterFailure() throws Exception {
        List<Runnable> queued = new ArrayList<>();
        AtomicInteger loads = new AtomicInteger();
        AtomicInteger callbacks = new AtomicInteger();
        var controller = new BlockDataController() {
            @Override
            protected void scheduleReadTask(Runnable task) {
                queued.add(task);
            }

            @Override
            public void loadBlockData(SlimefunBlockData data) {
                loads.incrementAndGet();
                if (data.getSfId().equals("BROKEN")) throw new IllegalStateException("fixture read failure");
                data.setIsDataLoaded(true);
            }

            @Override
            protected <T> void invokeCallback(IAsyncReadCallback<T> callback, T result) {
                callbacks.incrementAndGet();
            }
        };
        var healthy = new SlimefunBlockData(location(), "READ_BLOCK");
        var broken = new SlimefunBlockData(location().add(1, 0, 0), "BROKEN");
        registerCurrentBlocks(controller, healthy, broken);
        controller.loadBlockDataAsync(List.of(healthy, healthy), new IAsyncReadCallback<>() {});
        assertEquals(0, callbacks.get());
        assertEquals(0, loads.get());
        queued.removeFirst().run();
        assertEquals(2, loads.get());
        assertEquals(1, callbacks.get());
        controller.loadBlockDataAsync(List.of(healthy, broken), new IAsyncReadCallback<>() {});
        assertEquals(1, callbacks.get());
        assertThrows(IllegalStateException.class, () -> queued.removeFirst().run());
        assertEquals(1, callbacks.get());
    }

    private static String paymentValue(String raw, boolean encoded) {
        return encoded ? java.util.Base64.getEncoder().encodeToString(
                raw.getBytes(java.nio.charset.StandardCharsets.UTF_8)) : raw;
    }

    private BlockDataController.FuelReceiver fuelReceiver(Harness h, int offset, long joules, boolean encoded)
            throws Exception {
        var position = location().add(offset, 0, 0);
        var block = new SlimefunBlockData(position, "TEST_RECEIVER");
        h.blocks.registerCurrentBlock(block);
        var generation = UUID.randomUUID();
        String before = paymentValue("25", encoded);
        try (var parent = h.store.connection.prepareStatement("INSERT INTO block_record VALUES (?,?,?)");
                var data = h.store.connection.prepareStatement("INSERT INTO block_data VALUES (?,?,?)")) {
            parent.setString(1, block.getKey());
            parent.setString(2, block.getOwnerChunkKey());
            parent.setString(3, block.getSfId());
            assertEquals(1, parent.executeUpdate());
            for (var entry : Map.of(NetworkSettlementBatch.ACCOUNT_GENERATION,
                    paymentValue(generation.toString(), encoded), FuelCheckpointBatch.CHARGE, before).entrySet()) {
                data.setString(1, block.getKey());
                data.setString(2, entry.getKey());
                data.setString(3, entry.getValue());
                assertEquals(1, data.executeUpdate());
            }
        }
        return new BlockDataController.FuelReceiver(block, new FuelCheckpointPlanner.ReceiverCredit(
                position.getBlockX(), position.getBlockY(), position.getBlockZ(), block.getSfId(),
                generation, before, 1000L, joules));
    }

    private static String readCredit(Harness h, BlockDataController.FuelReceiver receiver) throws SQLException {
        try (var query = h.store.connection.prepareStatement(
                "SELECT data_val FROM block_data WHERE loc=? AND data_key=?")) {
            query.setString(1, receiver.owner().getKey());
            query.setString(2, FuelCheckpointBatch.CHARGE);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getString(1);
            }
        }
    }

    private BlockDataController.HeldFuelRestore paymentClaim(Harness h, HeldSample sample) throws Exception {
        var generator = registerFuel(h, sample, new FuelPreset(sample.machine()));
        var request = h.blocks.readHeldFuel(h.block);
        assertEquals(FuelCheckpointBatch.CommitResult.COMMITTED, request.claimNative(
                sample.machine(), sample.recipe(), () -> true, generator).get(5, TimeUnit.SECONDS));
        return request;
    }

    private static BlockDataController.ProductionObservation measured(int ticks, long joules) {
        return (operation, current) -> {
            assertTrue(current.getAsBoolean());
            operation.addProgress(ticks);
            return new BlockDataController.MeasuredProduction(ticks, joules);
        };
    }

    @Test
    void fuelPaymentPreservesTheClaimAcrossTwoCreditsAndRejectsReplay() throws Exception {
        for (boolean lava : new boolean[] {false, true}) {
            try (var h = new Harness(Kind.BLOCK)) {
                var sample = seedHeldFuel(h, lava, false, lava);
                var first = fuelReceiver(h, 1, lava ? 500 : 446, lava);
                var second = fuelReceiver(h, 2, 40, lava);
                int ticks = lava ? 54 : 27;
                long joules = lava ? 540L : 486L;
                var receivers = List.of(first, second);
                try (var request = paymentClaim(h, sample)) {
                    var receipt = request.settleNative(receivers, measured(ticks, joules)).get(5, TimeUnit.SECONDS);
                    assertEquals(NetworkSettlementBatch.CommitResult.COMMITTED, receipt.result());
                    assertEquals(joules, receipt.joules());
                    assertEquals(lava ? 80 : 40, receipt.progress());
                    assertThrows(IllegalStateException.class, () -> request.settleNative(receivers,
                            (op, valid) -> fail("double payment observation")));
                    var stored = readFuel(h);
                    assertTrue(stored.matches(stored.data(), sample.saved().inventory()));
                    assertFalse(stored.isRestoreClaimed());
                    assertEquals(paymentValue("73", lava), stored.data().get(FuelCheckpointBatch.CHARGE));
                    assertTrue(FuelCheckpointPlanner.restore(sample.machine(), stored, sample.recipe()).isFinished());
                    assertEquals(paymentValue(lava ? "525" : "471", lava), readCredit(h, first));
                    assertEquals(paymentValue("65", lava), readCredit(h, second));
                    assertFalse(h.blocks.isInventoryMutationBlocked(first.owner().getLocation()));
                    assertFalse(h.blocks.isInventoryMutationBlocked(second.owner().getLocation()));
                    var old = expectedFuel(sample);
                    assertThrows(IllegalStateException.class, () -> h.blocks.readNativeFuel(h.block, old, lava));
                    var next = new NativeFuelRecovery.Expected(
                            old.generation(), receipt.revision(), old.operation(), 73L);
                    try (var read = h.blocks.readNativeFuel(h.block, next, lava)) {
                        read.stage(sample.machine(), sample.recipe(), (snapshot, op, items, current) -> {
                            assertTrue(current.getAsBoolean());
                            assertTrue(op.isFinished());
                            assertEquals(sample.recipe().getResult(), op.getResult());
                            assertNull(items[24]);
                        });
                    }
                }
                assertHeld(h, sample);
            }
        }
    }

    @Test
    void fuelPaymentBlocksLoadsAndRetirementUntilTheRealQueueSettles() throws Exception {
        for (boolean cancel : new boolean[] {false, true}) {
            try (var h = new Harness(Kind.BLOCK)) {
                var sample = seedHeldFuel(h, false, false);
                var first = fuelReceiver(h, 1, 8, false);
                var second = fuelReceiver(h, 2, 10, false);
                var release = new CountDownLatch(1);
                try (var request = paymentClaim(h, sample)) {
                    occupyFuelWriter(h, release);
                    var result = request.settleNative(List.of(first, second), measured(1, 18));
                    if (cancel) assertTrue(result.cancel(false));
                    else assertTrue(result.complete(null));
                    request.close();
                    h.blocks.demandDispatch = task -> fail("cache miss scheduled a competing read");
                    for (var block : List.of(h.block, first.owner(), second.owner())) {
                        assertTrue(h.blocks.isInventoryMutationBlocked(block.getLocation()));
                        assertTrue(h.blocks.tryFenceFuelCheckpointWrites(block.getKey()).isEmpty());
                        assertThrows(IllegalStateException.class,
                                () -> h.blocks.withNetworkMetadataPreparation(block.getKey(), () -> fail("write")));
                        assertFalse(h.blocks.tryRunNetworkRetirementPreparation(block.getKey(), () -> fail("retire")));
                        assertThrows(IllegalStateException.class, () -> h.blocks.loadBlockData(block));
                        h.blocks.requestCachedBlockLoad(block);
                        assertFalse(block.isDataLoaded());
                        assertNull(block.getBlockMenu());
                    }
                    assertTrue(readFuel(h).isRestoreClaimed());
                    assertEquals("25", readCredit(h, first));
                } finally {
                    release.countDown();
                }
                drainFuelWriter(h);
                assertEquals("33", readCredit(h, first));
                assertEquals("35", readCredit(h, second));
                assertFalse(readFuel(h).isRestoreClaimed());
                assertFalse(h.blocks.isInventoryMutationBlocked(second.owner().getLocation()));
                assertHeld(h, sample);
            }
        }
    }

    @Test
    void fuelPaymentCannotTakeAnotherWritersReceiverOrHydrateAReplacement() throws Exception {
        for (boolean replaced : new boolean[] {false, true}) {
            try (var h = new Harness(Kind.BLOCK)) {
                var sample = seedHeldFuel(h, false, false);
                var first = fuelReceiver(h, 1, 8, false);
                var second = fuelReceiver(h, 2, 10, false);
                var receivers = List.of(first, second);
                try (var request = paymentClaim(h, sample)) {
                    if (replaced) {
                        var release = new CountDownLatch(1);
                        CompletableFuture<BlockDataController.PaidInterval> receipt;
                        try {
                            occupyFuelWriter(h, release);
                            receipt = request.settleNative(receivers, measured(1, 18));
                            var replacement = new SlimefunBlockData(second.owner().getLocation(), "TEST_RECEIVER");
                            h.blocks.getAllLoadedChunkData().iterator().next().addBlockCacheInternal(replacement, true);
                            assertFalse(replacement.isDataLoaded());
                        } finally {
                            release.countDown();
                        }
                        assertThrows(ExecutionException.class, () -> receipt.get(5, TimeUnit.SECONDS));
                    } else {
                        try (var other = h.blocks.tryFenceFuelCheckpointWrites(second.owner().getKey()).orElseThrow()) {
                            assertThrows(IllegalStateException.class,
                                    () -> request.settleNative(receivers, measured(1, 18)));
                            assertTrue(h.blocks.tryFenceFuelCheckpointWrites(second.owner().getKey()).isEmpty());
                        }
                    }
                }
                drainFuelWriter(h);
                assertTrue(readFuel(h).isRestoreClaimed());
                for (var receiver : receivers) {
                    assertEquals("25", readCredit(h, receiver));
                    assertFalse(h.blocks.isInventoryMutationBlocked(receiver.owner().getLocation()));
                }
                assertHeld(h, sample);
            }
        }
    }

    @Test
    void fuelPaymentReconcilesALostReplyWithoutSendingAnotherCredit() throws Exception {
        for (boolean unreadable : new boolean[] {false, true}) {
            try (var h = new Harness(Kind.BLOCK)) {
                var sample = seedHeldFuel(h, false, false);
                var receiver = fuelReceiver(h, 1, 18, false);
                var adapter = mock(IDataSourceAdapter.class);
                var commits = new AtomicInteger();
                var inspections = new AtomicInteger();
                when(adapter.readFuelCheckpoint(h.block.getKey(), h.block.getOwnerChunkKey(), h.block.getSfId()))
                        .thenAnswer(call -> readFuel(h));
                when(adapter.commitFuelCheckpoint(any(FuelCheckpointBatch.class)))
                        .thenAnswer(call -> h.adapter.commitFuelCheckpoint(call.getArgument(0)));
                when(adapter.inspectNetworkSettlement(any(NetworkSettlementBatch.class))).thenAnswer(call -> {
                    if (inspections.incrementAndGet() > 1 && unreadable) {
                        throw new IllegalStateException("unreadable payment");
                    }
                    return h.adapter.inspectNetworkSettlement(call.getArgument(0));
                });
                when(adapter.commitNetworkSettlement(any(NetworkSettlementBatch.class))).thenAnswer(call -> {
                    commits.incrementAndGet();
                    h.adapter.commitNetworkSettlement(call.getArgument(0));
                    throw new IllegalStateException("lost commit acknowledgement");
                });
                var field = ADataController.class.getDeclaredField("dataAdapter");
                field.setAccessible(true);
                field.set(h.blocks, adapter);
                try (var request = paymentClaim(h, sample)) {
                    var receipt = request.settleNative(List.of(receiver), measured(1, 18));
                    if (unreadable) {
                        assertThrows(ExecutionException.class, () -> receipt.get(5, TimeUnit.SECONDS));
                    } else {
                        assertEquals(NetworkSettlementBatch.CommitResult.ALREADY_COMMITTED,
                                receipt.get(5, TimeUnit.SECONDS).result());
                    }
                }
                drainFuelWriter(h);
                assertEquals(1, commits.get());
                assertEquals(2, inspections.get());
                assertEquals("43", readCredit(h, receiver));
                assertEquals(14, FuelCheckpointPlanner.restore(
                        sample.machine(), readFuel(h), sample.recipe()).getProgress());
                assertTrue(h.blocks.isInventoryMutationBlocked(location()));
                assertEquals(unreadable, h.blocks.isInventoryMutationBlocked(receiver.owner().getLocation()));
                assertEquals(unreadable ? 1 : 0, h.blocks.getPendingWriteTaskCount());
                if (unreadable) {
                    assertTrue(h.blocks.tryFenceFuelCheckpointWrites(receiver.owner().getKey()).isEmpty());
                    assertThrows(IllegalStateException.class, () -> h.blocks.loadBlockData(receiver.owner()));
                }
            }
        }
    }

    @Test
    void fuelPaymentRejectsStaleGenerationAndRollsBackSecondReceiverFailure() throws Exception {
        for (boolean stale : new boolean[] {false, true}) {
            try (var h = new Harness(Kind.BLOCK)) {
                var sample = seedHeldFuel(h, false, false);
                var first = fuelReceiver(h, 1, 8, false);
                var second = fuelReceiver(h, 2, 10, false);
                try (var request = paymentClaim(h, sample)) {
                    if (stale) {
                        try (var update = h.store.connection.prepareStatement(
                                "UPDATE block_data SET data_val=? WHERE loc=? AND data_key=?")) {
                            update.setString(1, UUID.randomUUID().toString());
                            update.setString(2, second.owner().getKey());
                            update.setString(3, NetworkSettlementBatch.ACCOUNT_GENERATION);
                            assertEquals(1, update.executeUpdate());
                        }
                    } else {
                        try (var stmt = h.store.connection.createStatement()) {
                            stmt.execute("CREATE TRIGGER refuse_receiver BEFORE UPDATE OF data_val ON block_data "
                                    + "WHEN NEW.loc LIKE '%;12:64:-20' AND NEW.data_key='energy-charge' "
                                    + "BEGIN SELECT RAISE(ABORT, 'denied test deposit'); END");
                        }
                    }
                    var original = readFuel(h);
                    var receipt = request.settleNative(List.of(first, second), measured(1, 18));
                    assertThrows(ExecutionException.class, () -> receipt.get(5, TimeUnit.SECONDS));
                    assertTrue(readFuel(h).matches(original.data(), original.inventory()));
                }
                drainFuelWriter(h);
                assertTrue(readFuel(h).isRestoreClaimed());
                assertEquals("25", readCredit(h, first));
                assertEquals("25", readCredit(h, second));
                assertFalse(h.blocks.isInventoryMutationBlocked(first.owner().getLocation()));
                assertFalse(h.blocks.isInventoryMutationBlocked(second.owner().getLocation()));
                assertHeld(h, sample);
            }
        }
    }

    @Test
    void fuelPaymentRefusesLoadedReceiversInvalidIntervalsAndFinishedFuel() throws Exception {
        for (var problem : List.of("loaded", "wrong-credit", "finished", "progress")) {
            try (var h = new Harness(Kind.BLOCK)) {
                var sample = seedHeldFuel(h, false, problem.equals("finished"));
                var receiver = fuelReceiver(h, 1, problem.equals("wrong-credit") ? 17 : 18, false);
                if (problem.equals("loaded")) receiver.owner().setIsDataLoaded(true);
                try (var request = paymentClaim(h, sample)) {
                    if (problem.equals("loaded") || problem.equals("finished")) {
                        assertThrows(IllegalStateException.class, () -> request.settleNative(
                                List.of(receiver), (op, current) -> fail("unavailable operation or receiver")));
                    } else {
                        assertThrows(IllegalArgumentException.class, () -> request.settleNative(
                                List.of(receiver), measured(problem.equals("progress") ? 2 : 1, 18)));
                    }
                }
                assertTrue(readFuel(h).isRestoreClaimed());
                assertEquals("25", readCredit(h, receiver));
                assertFalse(h.blocks.isInventoryMutationBlocked(receiver.owner().getLocation()));
                assertHeld(h, sample);
            }
        }
    }

    @Test
    void fuelDemandCoalescesBurstsAndLeavesTrackedRowsHeld() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, true, true, true, true);
            var queued = new ArrayList<Runnable>();
            h.blocks.demandDispatch = queued::add;
            for (int i = 0; i < 4096; i++) h.blocks.requestCachedBlockLoad(h.block);
            assertEquals(1, queued.size());
            queued.removeFirst().run();
            assertEquals(1, h.blocks.metadataReads.get());
            assertHeld(h, sample);
            try (var request = h.blocks.readHeldFuel(h.block)) {
                for (int i = 0; i < 4096; i++) h.blocks.requestCachedBlockLoad(h.block);
                assertTrue(queued.isEmpty());
                request.stage(sample.machine(), sample.recipe(), (stored, op, items, current) -> {
                    assertTrue(current.getAsBoolean());
                    assertTrue(op.isFinished());
                    assertEquals(new ItemStack(Material.STONE, 64), items[53]);
                });
            }
            assertEquals(1, h.blocks.metadataReads.get());
            assertHeld(h, sample);
        }
    }

    @Test
    void fuelDemandQueuedBeforeRecoveryCannotReplaceItsClaim() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, false, false, false, true);
            var generator = registerFuel(h, sample, new FuelPreset(sample.machine()));
            var queued = new ArrayList<Runnable>();
            h.blocks.demandDispatch = queued::add;
            h.blocks.requestCachedBlockLoad(h.block);
            try (var request = h.blocks.readNativeFuel(h.block, expectedFuel(sample), false)) {
                assertEquals(FuelCheckpointBatch.CommitResult.COMMITTED, request.claimNative(
                        sample.machine(), sample.recipe(), () -> true, generator).get(5, TimeUnit.SECONDS));
                queued.removeFirst().run();
                assertEquals(1, h.blocks.metadataReads.get());
                assertTrue(readFuel(h).isRestoreClaimed());
                assertEquals(27, request.suspendNative().get(5, TimeUnit.SECONDS).observed().remainingTicks());
            }
            drainFuelWriter(h);
            assertFalse(readFuel(h).isRestoreClaimed());
            assertHeld(h, sample);
        }
    }

    @Test
    void fuelDemandClearsRejectedWorkAndProtectsCorruptRowsUntilExplicitRetry() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var bad = new byte[] {'S', 'F', '2', 0};
            h.store.put("8", bad);
            h.blocks.demandDispatch = task -> { throw new RejectedExecutionException(); };
            assertThrows(RejectedExecutionException.class, () -> h.blocks.requestCachedBlockLoad(h.block));
            var queued = new ArrayList<Runnable>();
            h.blocks.demandDispatch = queued::add;
            h.blocks.requestCachedBlockLoad(h.block);
            assertEquals(1, queued.size());
            assertThrows(IllegalStateException.class, queued.removeFirst()::run);
            assertTrue(h.blocks.isInventoryMutationBlocked(location()));
            for (int i = 0; i < 4096; i++) h.blocks.requestCachedBlockLoad(h.block);
            assertTrue(queued.isEmpty());
            assertEquals(1, h.blocks.inventoryReads.get());
            assertArrayEquals(bad, h.store.raw("8"));
            assertTrue(h.save().isCompletedExceptionally());
            h.store.put("8", ItemStackDataCodec.serialize(StoredInventoryReaderTest.item()));
            assertEquals(37, h.load()[8].getAmount());
            assertFalse(h.blocks.isInventoryMutationBlocked(location()));
            h.blocks.requestCachedBlockLoad(h.block);
            assertTrue(queued.isEmpty());
        }
    }

    @Test
    void fuelDemandProtectsReplacementAndStillLoadsHealthyStorage() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var queued = new ArrayList<Runnable>();
            h.blocks.demandDispatch = queued::add;
            h.store.put("8", ItemStackDataCodec.serialize(StoredInventoryReaderTest.item()));
            h.blocks.requestCachedBlockLoad(h.block);
            var replacement = new SlimefunBlockData(location(), h.id());
            h.blocks.getAllLoadedChunkData().iterator().next().addBlockCacheInternal(replacement, true);
            h.blocks.requestCachedBlockLoad(replacement);
            assertEquals(2, queued.size());
            queued.removeFirst().run();
            h.assertUnpublished();
            assertEquals(0, h.blocks.metadataReads.get());
            queued.removeFirst().run();
            assertTrue(replacement.isDataLoaded());
            assertSame(replacement, h.blocks.getBlockDataFromCache(location()));
            assertEquals(37, replacement.getBlockMenu().getItemInSlot(8).getAmount());
            assertEquals(1, h.blocks.metadataReads.get());
            assertEquals(1, h.blocks.inventoryReads.get());
        }
    }

    @Test
    void fuelCoordinatorSuspendsWithoutPayingOrPublishingAndRejectsOldRevisions() throws Exception {
        for (boolean lava : new boolean[] {false, true}) {
            for (boolean finished : new boolean[] {false, true}) {
                try (var h = new Harness(Kind.BLOCK)) {
                    var sample = seedHeldFuel(h, lava, finished, lava, !finished);
                    var generator = registerFuel(h, sample, new FuelPreset(sample.machine()));
                    var expected = expectedFuel(sample);
                    var tasks = new LinkedBlockingQueue<Runnable>();
                    var result = NativeFuelRecovery.start(
                            h.blocks, h.block, generator, sample.recipe(), expected, lava, tasks::add);
                    sample.recipe().getIngredient().setAmount(2);
                    runOwner(tasks);
                    runOwner(tasks);
                    var receipt = result.get(5, TimeUnit.SECONDS);
                    drainFuelWriter(h);
                    var observed = receipt.observed();
                    assertEquals(finished ? 0 : lava ? 54 : 27, observed.remainingTicks());
                    assertEquals(finished ? (lava ? 80 : 40) : (lava ? 26 : 13), observed.progress());
                    assertEquals(lava ? 54 : 45, observed.menuSize());
                    assertEquals(lava ? Material.BUCKET : Material.GLASS_BOTTLE, observed.result());
                    assertEquals(1, observed.amount());
                    assertEquals(finished, observed.blocked());
                    assertNotEquals(expected.revision(), receipt.revision());
                    var stored = readFuel(h);
                    var fields = new java.util.HashMap<>(sample.saved().data());
                    String revision = receipt.revision().toString();
                    fields.put(FuelCheckpointBatch.REVISION, lava ? java.util.Base64.getEncoder()
                            .encodeToString(revision.getBytes(java.nio.charset.StandardCharsets.UTF_8)) : revision);
                    assertTrue(stored.matches(fields, sample.saved().inventory()));
                    assertFalse(stored.isRestoreClaimed());
                    assertNull(generator.getMachineProcessor().getOperation(location()));
                    assertThrows(IllegalStateException.class, () -> h.blocks.readNativeFuel(h.block, expected, lava));
                    var next = new NativeFuelRecovery.Expected(
                            expected.generation(), receipt.revision(), expected.operation(), 73L);
                    try (var held = h.blocks.readNativeFuel(h.block, next, lava)) {
                        assertNotNull(held);
                    }
                    assertTrue(tasks.isEmpty());
                    assertHeld(h, sample);
                }
            }
        }
    }

    @Test
    void fuelCoordinatorRejectsIndependentIdentityAndChargeMismatchBeforeSql() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, false, true);
            var e = expectedFuel(sample);
            for (var changed : List.of(
                    new NativeFuelRecovery.Expected(UUID.randomUUID(), e.revision(), e.operation(), 73),
                    new NativeFuelRecovery.Expected(e.generation(), UUID.randomUUID(), e.operation(), 73),
                    new NativeFuelRecovery.Expected(e.generation(), e.revision(), UUID.randomUUID(), 73),
                    new NativeFuelRecovery.Expected(e.generation(), e.revision(), e.operation(), 0))) {
                assertThrows(IllegalStateException.class, () -> h.blocks.readNativeFuel(h.block, changed, false));
                assertTrue(readFuel(h).matches(sample.saved().data(), sample.saved().inventory()));
            }
            assertThrows(IllegalStateException.class, () -> h.blocks.readNativeFuel(h.block, e, true));
            assertHeld(h, sample);
        }
    }

    @Test
    void fuelCoordinatorRetainsCustodyThroughSecondQueuedWrite() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, true, false, true);
            var generator = registerFuel(h, sample, new FuelPreset(sample.machine()));
            var tasks = new LinkedBlockingQueue<Runnable>();
            var result = NativeFuelRecovery.start(
                    h.blocks, h.block, generator, sample.recipe(), expectedFuel(sample), true, tasks::add);
            runOwner(tasks);
            var next = tasks.poll(5, TimeUnit.SECONDS);
            assertNotNull(next);
            var release = new CountDownLatch(1);
            try {
                occupyFuelWriter(h, release);
                next.run();
                next.run();
                assertFalse(result.isDone());
                assertTrue(readFuel(h).isRestoreClaimed());
                assertFalse(h.blocks.tryRunNetworkRetirementPreparation(h.block.getKey(), () -> {}));
                assertThrows(IllegalStateException.class, () -> h.blocks.readHeldFuel(h.block));
                assertNull(generator.getMachineProcessor().getOperation(location()));
                assertTrue(h.save().isCompletedExceptionally());
                assertTrue(result.cancel(false));
            } finally {
                release.countDown();
            }
            drainFuelWriter(h);
            assertFalse(readFuel(h).isRestoreClaimed());
            assertHeld(h, sample);
        }
    }

    @Test
    void fuelCoordinatorRejectsLostOwnerHopsAndDoesNotUnlockTheClaim() throws Exception {
        for (int rejected : new int[] {1, 2}) {
            try (var h = new Harness(Kind.BLOCK)) {
                var sample = seedHeldFuel(h, false, false);
                var generator = registerFuel(h, sample, new FuelPreset(sample.machine()));
                var tasks = new LinkedBlockingQueue<Runnable>();
                var sequence = new AtomicInteger();
                var result = NativeFuelRecovery.start(
                        h.blocks, h.block, generator, sample.recipe(), expectedFuel(sample), false, work -> {
                            if (sequence.incrementAndGet() == rejected) throw new RejectedExecutionException();
                            tasks.add(work);
                        });
                if (rejected == 2) runOwner(tasks);
                assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
                drainFuelWriter(h);
                assertEquals(rejected == 2, readFuel(h).isRestoreClaimed());
                assertNull(generator.getMachineProcessor().getOperation(location()));
                assertHeld(h, sample);
            }
        }
    }

    @Test
    void fuelCoordinatorKeepsForeignOperationAndRefusesSameCoordinateReplacement() throws Exception {
        for (boolean replace : new boolean[] {false, true}) {
            try (var h = new Harness(Kind.BLOCK)) {
                var sample = seedHeldFuel(h, false, true);
                var generator = registerFuel(h, sample, new FuelPreset(sample.machine()));
                var tasks = new LinkedBlockingQueue<Runnable>();
                var result = NativeFuelRecovery.start(
                        h.blocks, h.block, generator, sample.recipe(), expectedFuel(sample), false, tasks::add);
                runOwner(tasks);
                var prepared = tasks.poll(5, TimeUnit.SECONDS);
                assertNotNull(prepared);
                if (replace) {
                    var successor = new SlimefunBlockData(location(), h.id());
                    h.blocks.getAllLoadedChunkData().iterator().next().addBlockCacheInternal(successor, true);
                } else {
                    assertTrue(generator.getMachineProcessor().startOperation(location(), sample.recipe()));
                }
                prepared.run();
                assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
                drainFuelWriter(h);
                assertTrue(readFuel(h).isRestoreClaimed());
                assertSame(replace ? null : sample.recipe(), generator.getMachineProcessor().getOperation(location()));
                assertHeld(h, sample);
            }
        }
    }

    @Test
    void fuelCoordinatorReconcilesLostSuspensionReadbackWithoutAnotherAdmission() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, true, true, true);
            var generator = registerFuel(h, sample, new FuelPreset(sample.machine()));
            var tasks = new LinkedBlockingQueue<Runnable>();
            var adapter = mock(IDataSourceAdapter.class);
            var reads = new AtomicInteger();
            List<FuelCheckpointBatch> plans = new ArrayList<>();
            when(adapter.readFuelCheckpoint(h.block.getKey(), h.block.getOwnerChunkKey(), h.block.getSfId()))
                    .thenAnswer(call -> {
                        if (reads.incrementAndGet() == 3) throw new IllegalStateException("lost suspension reply");
                        return readFuel(h);
                    });
            when(adapter.commitFuelCheckpoint(any(FuelCheckpointBatch.class))).thenAnswer(call -> {
                FuelCheckpointBatch plan = call.getArgument(0);
                plans.add(plan);
                return h.adapter.commitFuelCheckpoint(plan);
            });
            var field = ADataController.class.getDeclaredField("dataAdapter");
            field.setAccessible(true);
            field.set(h.blocks, adapter);
            var result = NativeFuelRecovery.start(
                    h.blocks, h.block, generator, sample.recipe(), expectedFuel(sample), true, tasks::add);
            runOwner(tasks);
            runOwner(tasks);
            assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
            drainFuelWriter(h);
            assertEquals(3, plans.size());
            assertSame(plans.get(1), plans.get(2));
            assertTrue(tasks.isEmpty());
            var stored = readFuel(h);
            assertTrue(stored.matches(plans.get(1).after().data(), sample.saved().inventory()));
            assertFalse(stored.isRestoreClaimed());
            assertNull(generator.getMachineProcessor().getOperation(location()));
            assertHeld(h, sample);
        }
    }

    private static void runOwner(LinkedBlockingQueue<Runnable> tasks) throws InterruptedException {
        var task = tasks.poll(5, TimeUnit.SECONDS);
        assertNotNull(task);
        task.run();
        task.run();
    }

    private static NativeFuelRecovery.Expected expectedFuel(HeldSample sample) {
        var data = sample.saved().data();
        java.util.function.Function<String, UUID> id = key -> UUID.fromString(sample.machine().base64Values()
                ? new String(java.util.Base64.getDecoder().decode(data.get(key)), java.nio.charset.StandardCharsets.UTF_8)
                : data.get(key));
        return new NativeFuelRecovery.Expected(sample.machine().generationId(), id.apply(FuelCheckpointBatch.REVISION),
                id.apply(FuelCheckpointBatch.OPERATION), 73L);
    }

    @Test
    void fuelNativeMenuStagesPartialAndFinishedBurnsWithoutPublishing() throws Exception {
        for (boolean lava : new boolean[] {false, true}) {
            for (boolean finished : new boolean[] {false, true}) {
                try (var h = new Harness(Kind.BLOCK)) {
                    var sample = seedHeldFuel(h, lava, finished, lava);
                    var preset = new FuelPreset(sample.machine());
                    var generator = registerFuel(h, sample, preset);
                    var callbackGuard = new AtomicReference<BooleanSupplier>();
                    try (var request = h.blocks.readHeldFuel(h.block)) {
                        var result = request.claimNative(sample.machine(), sample.recipe(), () -> true, generator);
                        assertEquals(FuelCheckpointBatch.CommitResult.COMMITTED, result.get(5, TimeUnit.SECONDS));
                        drainFuelWriter(h);
                        var committed = readFuel(h);
                        assertTrue(committed.isRestoreClaimed());
                        assertFalse(request.admit((a, b, c, d) -> fail("native claim used raw callback")));
                        assertTrue(request.admitNative((claim, operation, menu, current) -> {
                            assertTrue(current.getAsBoolean());
                            callbackGuard.set(current);
                            assertSame(preset, menu.getPreset());
                            assertTrue(menu.locked());
                            assertFalse(menu.hasViewer());
                            assertEquals(lava ? 54 : 45, menu.toInventory().getSize());
                            assertEquals(h.block.getLocation(), menu.getLocation());
                            assertNotNull(menu.getMenuClickHandler(24));
                            assertEquals(Material.BLACK_STAINED_GLASS_PANE, menu.getItemInSlot(22).getType());
                            assertNull(menu.getItemInSlot(19));
                            assertEquals(new ItemStack(Material.AMETHYST_SHARD, 3), menu.getItemInSlot(20));
                            if (lava) assertEquals(new ItemStack(Material.DIAMOND, 2), menu.getItemInSlot(48));
                            for (int slot : sample.machine().outputs()) {
                                assertEquals(finished ? new ItemStack(Material.STONE, 64) : null, menu.getItemInSlot(slot));
                            }
                            assertEquals(finished ? 0 : (lava ? 54 : 27), operation.getRemainingTicks());
                            assertEquals(sample.recipe().getResult(), operation.getResult());
                            assertTrue(claim.after().matches(committed.data(), committed.inventory()));
                            assertNull(generator.getMachineProcessor().getOperation(location()));
                            h.assertUnpublished();
                        }));
                        assertFalse(callbackGuard.get().getAsBoolean());
                        assertFalse(request.admitNative((a, b, c, d) -> fail("repeated preparation")));
                    }
                    var stored = readFuel(h);
                    assertTrue(stored.matches(stored.data(), sample.saved().inventory()));
                    assertHeld(h, sample);
                }
            }
        }
    }

    @Test
    void fuelNativeMenuRejectsHiddenRowsBeforeClaim() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, false, false);
            var preset = new FuelPreset(sample.machine());
            var generator = registerFuel(h, sample, preset);
            try (var insert = h.store.connection.prepareStatement(
                    "INSERT INTO block_inventory(loc,i_slot,i_item) VALUES (?,22,?)")) {
                insert.setString(1, h.block.getKey());
                insert.setBytes(2, ItemStackDataCodec.serialize(new ItemStack(Material.DIAMOND, 2)));
                insert.executeUpdate();
            }
            try (var request = h.blocks.readHeldFuel(h.block)) {
                assertThrows(IllegalStateException.class, () -> request.claimNative(
                        sample.machine(), sample.recipe(), () -> true, generator));
            }
            var stored = readFuel(h);
            assertFalse(stored.isRestoreClaimed());
            assertTrue(stored.inventory().containsKey(22));
            assertHeld(h, sample);
        }
    }

    @Test
    void fuelNativeMenuRefusesCustomInitializationAndChangedLayout() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, true, true, true);
            var presets = List.of(new FuelPreset(sample.machine()) {
                @Override
                public void newInstance(BlockMenu menu, Location location) {
                    fail("deferred instance initializer ran");
                }
            }, new FuelPreset(sample.machine()) {
                @Override
                public void newInstance(BlockMenu menu, Block block) {
                    fail("custom block initializer ran");
                }
            }, new FuelPreset(sample.machine()) {
                @Override
                public int[] getSlotsAccessedByItemTransport(ItemTransportFlow flow) {
                    return new int[] {19, 20};
                }
            });
            for (var preset : presets) {
                Slimefun.getRegistry().getMenuPresets().put(h.id(), preset);
                var generator = registerFuel(h, sample, preset);
                try (var request = h.blocks.readHeldFuel(h.block)) {
                    assertThrows(IllegalStateException.class, () -> request.claimNative(
                            sample.machine(), sample.recipe(), () -> true, generator));
                }
                assertFalse(readFuel(h).isRestoreClaimed());
                assertHeld(h, sample);
            }
        }
    }

    @Test
    void fuelNativeMenuRechecksRegistrationAfterClaim() throws Exception {
        for (String change : List.of("menu", "generator", "material", "recipe", "processor", "rate")) {
            try (var h = new Harness(Kind.BLOCK)) {
                var sample = seedHeldFuel(h, false, false);
                var preset = new FuelPreset(sample.machine());
                var generator = registerFuel(h, sample, preset);
                try (var request = h.blocks.readHeldFuel(h.block)) {
                    var result = request.claimNative(sample.machine(), sample.recipe(), () -> true, generator);
                    assertEquals(FuelCheckpointBatch.CommitResult.COMMITTED, result.get(5, TimeUnit.SECONDS));
                    drainFuelWriter(h);
                    switch (change) {
                        case "menu" -> new FuelPreset(sample.machine());
                        case "generator" -> Slimefun.getRegistry().getSlimefunItemIds().remove(h.id());
                        case "material" -> location().getBlock().setType(Material.AIR);
                        case "recipe" -> when(generator.isRegisteredCheckpointRecipe(any())).thenReturn(false);
                        case "processor" -> assertTrue(generator.getMachineProcessor()
                                .startOperation(location(), sample.recipe()));
                        case "rate" -> when(generator.getEnergyProduction()).thenReturn(19);
                        default -> fail("unknown change");
                    }
                    assertFalse(request.admitNative((a, b, c, d) -> fail("stale " + change)));
                    if (change.equals("processor")) {
                        assertSame(sample.recipe(), generator.getMachineProcessor().getOperation(location()));
                    }
                }
                assertTrue(readFuel(h).isRestoreClaimed());
                assertHeld(h, sample);
            }
        }
    }

    private CoalGenerator registerFuel(Harness h, HeldSample sample, BlockMenuPreset preset) {
        // Mock only registration. Use the real processor, menu, database and owner lifecycle.
        var generator = mock(CoalGenerator.class);
        var processor = new MachineProcessor<FuelOperation>(generator);
        var machine = sample.machine();
        when(generator.getId()).thenReturn(h.id());
        when(generator.getItem()).thenReturn(new ItemStack(Material.DISPENSER));
        when(generator.getMachineProcessor()).thenReturn(processor);
        when(generator.ownsNativeFuelPreset(preset)).thenReturn(true);
        when(generator.isRegisteredCheckpointRecipe(any())).thenReturn(true);
        when(generator.getInputSlots()).thenReturn(machine.inputs().stream().mapToInt(Integer::intValue).toArray());
        when(generator.getOutputSlots()).thenReturn(machine.outputs().stream().mapToInt(Integer::intValue).toArray());
        when(generator.getEnergyProduction()).thenReturn(machine.energyPerTick());
        Slimefun.getRegistry().getSlimefunItemIds().put(h.id(), generator);
        location().getBlock().setType(Material.DISPENSER);
        return generator;
    }

    private static class FuelPreset extends BlockMenuPreset {
        private final FuelCheckpointPlanner.Machine machine;

        FuelPreset(FuelCheckpointPlanner.Machine machine) {
            super(machine.slimefunId(), "Test native fuel");
            this.machine = machine;
            int size = machine.inputs().size() == 2 ? 45 : 54;
            setSize(size);
            for (int slot = 0; slot < size; slot++) {
                if (!machine.inputs().contains(slot) && !machine.outputs().contains(slot)) {
                    addItem(slot, new ItemStack(Material.BLACK_STAINED_GLASS_PANE));
                }
            }
            addMenuClickHandler(24, (player, index, item, action) -> false);
        }

        @Override
        public void init() {}

        @Override
        public boolean canOpen(Block block, Player player) {
            return true;
        }

        @Override
        public int[] getSlotsAccessedByItemTransport(ItemTransportFlow flow) {
            var slots = flow == ItemTransportFlow.INSERT ? machine.inputs() : machine.outputs();
            return slots.stream().mapToInt(Integer::intValue).toArray();
        }
    }

    @Test
    void fuelClaimRejectsQueuedReplacementAtIdenticalCoordinates() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, true, true);
            var release = new CountDownLatch(1);
            var replacement = new SlimefunBlockData(location(), h.id());
            try (var request = h.blocks.readHeldFuel(h.block)) {
                CompletableFuture<FuelCheckpointBatch.CommitResult> confirmation;
                try {
                    occupyFuelWriter(h, release);
                    confirmation = request.claim(sample.machine(), sample.recipe(), () -> true);
                    h.blocks.getAllLoadedChunkData().iterator().next().addBlockCacheInternal(replacement, true);
                } finally {
                    release.countDown();
                }
                assertThrows(ExecutionException.class, () -> confirmation.get(5, TimeUnit.SECONDS));
                drainFuelWriter(h);
                assertFalse(request.admit((a, b, c, d) -> fail("replacement")));
            }
            assertFalse(readFuel(h).isRestoreClaimed());
            assertFalse(replacement.isDataLoaded());
            assertNull(replacement.getBlockMenu());
            assertHeld(h, sample);
        }
    }

    @Test
    void fuelClaimRejectedByExecutorReleasesOnlyTheDatabaseReservation() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, false, true);
            h.blocks.writeExecutor.shutdown();
            try (var request = h.blocks.readHeldFuel(h.block)) {
                assertThrows(RejectedExecutionException.class,
                        () -> request.claim(sample.machine(), sample.recipe(), () -> true));
            }
            assertFalse(readFuel(h).isRestoreClaimed());
            assertHeld(h, sample);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void fuelClaimTransfersHeldReadToOneNativeProcessorCallback() throws Exception {
        for (boolean lava : new boolean[] {false, true}) {
            for (boolean finished : new boolean[] {false, true}) {
                try (var h = new Harness(Kind.BLOCK)) {
                    var sample = seedHeldFuel(h, lava, finished);
                    var processor = new MachineProcessor<FuelOperation>(
                            (MachineProcessHolder<FuelOperation>) mock(MachineProcessHolder.class));
                    try (var request = h.blocks.readHeldFuel(h.block)) {
                        var result = request.claim(sample.machine(), sample.recipe(), () -> true);
                        sample.recipe().addProgress(1);
                        assertEquals(FuelCheckpointBatch.CommitResult.COMMITTED, result.get(5, TimeUnit.SECONDS));
                        drainFuelWriter(h);
                        assertEquals(1, h.blocks.getPendingWriteTaskCount());
                        assertFalse(h.blocks.tryRunNetworkRetirementPreparation(h.block.getKey(), () -> {}));
                        assertThrows(IllegalStateException.class, () -> h.blocks.readHeldFuel(h.block));
                        h.assertUnpublished();
                        var stored = readFuel(h);
                        assertTrue(stored.isRestoreClaimed());
                        assertTrue(stored.matches(stored.data(), sample.saved().inventory()));
                        var callbackGuard = new AtomicReference<BooleanSupplier>();
                        assertTrue(request.admit((claim, operation, items, current) -> {
                            callbackGuard.set(current);
                            assertTrue(current.getAsBoolean());
                            assertTrue(claim.after().matches(stored.data(), stored.inventory()));
                            assertEquals(finished ? 0 : (lava ? 54 : 27), operation.getRemainingTicks());
                            assertEquals(finished, operation.isFinished());
                            assertEquals(sample.recipe().getResult(), operation.getResult());
                            assertNull(items[19]);
                            assertEquals(new ItemStack(Material.AMETHYST_SHARD, 3), items[20]);
                            if (finished) {
                                assertEquals(new ItemStack(Material.STONE, 64), items[24]);
                                assertEquals(new ItemStack(Material.STONE, 64), items[25]);
                            }
                            assertThrows(IllegalStateException.class, request::close);
                            assertFalse(request.admit((a, b, c, d) -> fail("reentrant restore")));
                            assertTrue(processor.startOperation(location(), operation));
                            assertSame(operation, processor.getOperation(location()));
                            h.assertUnpublished();
                        }));
                        assertFalse(callbackGuard.get().getAsBoolean());
                        var installed = processor.getOperation(location());
                        assertNotNull(installed);
                        assertTrue(processor.detachCheckpointedOperation(location(), installed));
                        assertFalse(request.admit((a, b, c, d) -> fail("replayed operation")));
                    }
                    assertNull(processor.getOperation(location()));
                    assertThrows(IllegalStateException.class, () -> h.blocks.readHeldFuel(h.block));
                    assertHeld(h, sample);
                }
            }
        }
    }

    @Test
    void fuelClaimRetainsFenceThroughQueuedCancellationAndRejectsSpoofedFuture() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, false, false);
            var release = new CountDownLatch(1);
            var request = h.blocks.readHeldFuel(h.block);
            try {
                occupyFuelWriter(h, release);
                var copy = request.claim(sample.machine(), sample.recipe(), () -> true);
                assertTrue(copy.complete(FuelCheckpointBatch.CommitResult.COMMITTED));
                assertFalse(request.admit((a, b, c, d) -> fail("spoofed completion")));
                assertFalse(readFuel(h).isRestoreClaimed());
                assertTrue(h.save().isCompletedExceptionally());
                assertThrows(IllegalStateException.class, () -> h.blocks.readHeldFuel(h.block));
                request.close();
                assertFalse(h.blocks.tryRunNetworkRetirementPreparation(h.block.getKey(), () -> {}));
                assertThrows(IllegalStateException.class,
                        () -> h.blocks.withNetworkMetadataPreparation(h.block.getKey(), () -> fail("metadata write")));
            } finally {
                release.countDown();
            }
            drainFuelWriter(h);
            assertTrue(readFuel(h).isRestoreClaimed());
            assertFalse(request.admit((a, b, c, d) -> fail("cancelled owner task")));
            assertThrows(IllegalStateException.class, () -> h.blocks.readHeldFuel(h.block));
            assertHeld(h, sample);
        }
    }

    @Test
    void fuelClaimRefusesOwnerLossBeforeSubmissionAndAfterReadback() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, true, true);
            try (var refused = h.blocks.readHeldFuel(h.block)) {
                assertThrows(IllegalStateException.class,
                        () -> refused.claim(sample.machine(), sample.recipe(), () -> false));
            }
            assertFalse(readFuel(h).isRestoreClaimed());
            var reserved = new AtomicBoolean(true);
            try (var request = h.blocks.readHeldFuel(h.block)) {
                request.claim(sample.machine(), sample.recipe(), reserved::get).get(5, TimeUnit.SECONDS);
                drainFuelWriter(h);
                reserved.set(false);
                assertFalse(request.admit((a, b, c, d) -> fail("lost reservation")));
                reserved.set(true);
                assertFalse(request.admit((a, b, c, d) -> fail("resurrected reservation")));
            }
            assertTrue(readFuel(h).isRestoreClaimed());
            assertHeld(h, sample);
        }
    }

    @Test
    void fuelClaimRejectsStaleQueueWorkBeforeSqlWithoutLeakingFence() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, false, true);
            var release = new CountDownLatch(1);
            try (var request = h.blocks.readHeldFuel(h.block)) {
                CompletableFuture<FuelCheckpointBatch.CommitResult> confirmation;
                try {
                    occupyFuelWriter(h, release);
                    confirmation = request.claim(sample.machine(), sample.recipe(), () -> true);
                    assertThrows(IllegalStateException.class, h::load);
                } finally {
                    release.countDown();
                }
                assertThrows(ExecutionException.class, () -> confirmation.get(5, TimeUnit.SECONDS));
                drainFuelWriter(h);
                assertFalse(request.admit((a, b, c, d) -> fail("stale load")));
            }
            assertFalse(readFuel(h).isRestoreClaimed());
            assertHeld(h, sample);
        }
    }

    @Test
    void fuelClaimReconcilesLostReadbackWithoutReactivating() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, true, false);
            var adapter = mock(IDataSourceAdapter.class);
            String key = h.block.getKey();
            var reads = new AtomicInteger();
            when(adapter.readFuelCheckpoint(key, h.block.getOwnerChunkKey(), h.block.getSfId())).thenAnswer(call -> {
                if (reads.incrementAndGet() == 2) {
                    throw new IllegalStateException("lost readback after durable commit");
                }
                return readFuel(h);
            });
            when(adapter.commitFuelCheckpoint(any(FuelCheckpointBatch.class)))
                    .thenAnswer(call -> h.adapter.commitFuelCheckpoint(call.getArgument(0)));
            var field = ADataController.class.getDeclaredField("dataAdapter");
            field.setAccessible(true);
            field.set(h.blocks, adapter);
            try (var request = h.blocks.readHeldFuel(h.block)) {
                var lost = request.claim(sample.machine(), sample.recipe(), () -> true);
                assertThrows(ExecutionException.class, () -> lost.get(5, TimeUnit.SECONDS));
                drainFuelWriter(h);
                var persisted = readFuel(h);
                assertTrue(persisted.isRestoreClaimed());
                assertThrows(IllegalStateException.class, request::close);
                assertFalse(h.blocks.tryRunNetworkRetirementPreparation(key, () -> {}));
                assertEquals(FuelCheckpointBatch.CommitResult.ALREADY_COMMITTED,
                        request.reconcileClaim().get(5, TimeUnit.SECONDS));
                drainFuelWriter(h);
                assertFalse(request.admit((a, b, c, d) -> fail("replayed uncertain claim")));
                var after = readFuel(h);
                assertTrue(after.matches(persisted.data(), persisted.inventory()));
            }
            assertHeld(h, sample);
        }
    }

    private static FuelCheckpointBatch.State readFuel(Harness h) {
        return h.adapter.readFuelCheckpoint(h.block.getKey(), h.block.getOwnerChunkKey(), h.block.getSfId());
    }

    private static void occupyFuelWriter(Harness h, CountDownLatch release) throws Exception {
        var entered = new CountDownLatch(1);
        h.blocks.writeExecutor.submit(() -> {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Test writer timed out");
            }
            return null;
        });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
    }

    private static void drainFuelWriter(Harness h) throws Exception {
        h.blocks.writeExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    @Test
    void fuelHeldRecoveryStagesPartialAndBlockedBurnsWithoutPublishing() throws Exception {
        for (boolean lava : new boolean[] {false, true}) {
            for (boolean finished : new boolean[] {false, true}) {
                try (var h = new Harness(Kind.BLOCK)) {
                    var sample = seedHeldFuel(h, lava, finished);
                    try (var request = h.blocks.readHeldFuel(h.block)) {
                        assertTrue(h.blocks.tryFenceFuelCheckpointWrites(h.block.getKey()).isEmpty());
                        assertTrue(h.blocks.isInventoryMutationBlocked(h.block.getLocation()));
                        assertTrue(h.save().isCompletedExceptionally());
                        var delivered = new AtomicInteger();
                        request.stage(sample.machine(), sample.recipe(), (stored, operation, contents, current) -> {
                            assertTrue(current.getAsBoolean());
                            assertTrue(sample.saved().matches(stored.data(), stored.inventory()));
                            assertNotNull(operation);
                            assertEquals(finished ? 0 : (lava ? 54 : 27), operation.getRemainingTicks());
                            assertEquals(finished, operation.isFinished());
                            assertEquals(sample.recipe().getResult(), operation.getResult());
                            assertNull(contents[19]);
                            assertEquals(new ItemStack(Material.AMETHYST_SHARD, 3), contents[20]);
                            if (finished) {
                                assertEquals(new ItemStack(Material.STONE, 64), contents[24]);
                                assertEquals(new ItemStack(Material.STONE, 64), contents[25]);
                            } else {
                                assertNull(contents[24]);
                            }
                            h.assertUnpublished();
                            delivered.incrementAndGet();
                        });
                        assertEquals(1, delivered.get());
                        var after = h.adapter.readFuelCheckpoint(
                                h.block.getKey(), h.block.getOwnerChunkKey(), h.block.getSfId());
                        assertTrue(sample.saved().matches(after.data(), after.inventory()));
                        assertThrows(IllegalStateException.class, () -> request.stage(
                                sample.machine(), sample.recipe(), (a, b, c, d) -> fail("replayed callback")));
                    }
                    assertHeld(h, sample);
                }
            }
        }
    }

    @Test
    void fuelHeldRecoveryCancellationAndRetryKeepTheOriginalHold() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, false, false);
            var cancelled = h.blocks.readHeldFuel(h.block);
            assertThrows(IllegalStateException.class, () -> h.blocks.readHeldFuel(h.block));
            cancelled.close();
            assertThrows(IllegalStateException.class, () -> cancelled.stage(
                    sample.machine(), sample.recipe(), (a, b, c, d) -> fail("cancelled")));
            assertHeld(h, sample);
            var retry = h.blocks.readHeldFuel(h.block);
            var failure = new IllegalStateException("cancelled owner task");
            assertSame(failure, assertThrows(IllegalStateException.class,
                    () -> retry.stage(sample.machine(), sample.recipe(), (a, b, c, d) -> {
                        throw failure;
                    })));
            assertHeld(h, sample);
        }
    }

    @Test
    void fuelHeldRecoveryRejectsStaleLoadAndSameLocationReplacement() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, true, true);
            var old = h.blocks.readHeldFuel(h.block);
            assertThrows(IllegalStateException.class, h::load);
            assertThrows(IllegalStateException.class, () -> old.stage(
                    sample.machine(), sample.recipe(), (a, b, c, d) -> fail("superseded attempt")));
            assertHeld(h, sample);
            var stale = h.blocks.readHeldFuel(h.block);
            var replacement = new SlimefunBlockData(location(), h.block.getSfId());
            h.blocks.getAllLoadedChunkData().iterator().next().addBlockCacheInternal(replacement, true);
            assertSame(replacement, h.blocks.getBlockDataFromCache(location()));
            assertThrows(IllegalStateException.class, () -> stale.stage(
                    sample.machine(), sample.recipe(), (a, b, c, d) -> fail("replaced owner")));
            assertThrows(IllegalStateException.class, () -> h.blocks.readHeldFuel(replacement));
            assertThrows(IllegalStateException.class, () -> h.blocks.readHeldFuel(h.block));
            assertFalse(replacement.isDataLoaded());
            assertNull(replacement.getBlockMenu());
            assertHeld(h, sample);
        }
    }

    @Test
    void fuelHeldRecoveryRefusesLateInventoryWorkAndChangedDatabase() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, false, true);
            var pending = new CompletableFuture<Void>();
            try {
                h.blocks.chainInventorySave("block:" + h.block.getKey(), () -> pending);
                assertThrows(IllegalStateException.class, () -> h.blocks.readHeldFuel(h.block));
            } finally {
                pending.complete(null);
            }
            assertHeld(h, sample);
            try (var update = h.store.connection.prepareStatement(
                    "UPDATE block_data SET data_val=? WHERE data_key=?")) {
                update.setString(1, UUID.randomUUID().toString());
                update.setString(2, FuelCheckpointBatch.REVISION);
                assertEquals(1, update.executeUpdate());
            }
            assertThrows(IllegalStateException.class, () -> h.blocks.readHeldFuel(h.block));
            assertHeld(h, sample);
        }
    }

    @Test
    void fuelHeldRecoveryRejectsWrongRecipeAndOpaqueInventoryBeforeCallback() throws Exception {
        try (var h = new Harness(Kind.BLOCK)) {
            var sample = seedHeldFuel(h, false, false);
            var wrong = new FuelOperation(new ItemStack(Material.COAL), null, 40);
            var request = h.blocks.readHeldFuel(h.block);
            assertThrows(IllegalArgumentException.class, () -> request.stage(
                    sample.machine(), wrong, (a, b, c, d) -> fail("different recipe")));
            try (var update = h.store.connection.createStatement()) {
                assertEquals(1, update.executeUpdate("UPDATE block_inventory SET i_item=X'010203' WHERE i_slot=20"));
            }
            var unreadable = h.blocks.readHeldFuel(h.block);
            assertThrows(IllegalArgumentException.class, () -> unreadable.stage(
                    sample.machine(), sample.recipe(), (a, b, c, d) -> fail("opaque inventory")));
            assertHeld(h, sample);
        }
    }

    private record HeldSample(
            FuelCheckpointPlanner.Machine machine, FuelOperation recipe, FuelCheckpointBatch.State saved) {}

    private HeldSample seedHeldFuel(Harness h, boolean lava, boolean finished) throws Exception {
        return seedHeldFuel(h, lava, finished, false);
    }

    private HeldSample seedHeldFuel(Harness h, boolean lava, boolean finished, boolean expanded) throws Exception {
        return seedHeldFuel(h, lava, finished, expanded, false);
    }

    private HeldSample seedHeldFuel(Harness h, boolean lava, boolean finished, boolean expanded, boolean lazy)
            throws Exception {
        var loc = h.block.getLocation();
        loc.getWorld().loadChunk(loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
        var machine = new FuelCheckpointPlanner.Machine(
                loc.getWorld().getName(), loc.getWorld().getUID(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ(),
                h.id(), UUID.randomUUID(), lava, lava ? 10 : 18,
                expanded ? List.of(19, 20, 45, 46, 47, 48) : List.of(19, 20),
                expanded ? List.of(24, 25, 50, 51, 52, 53) : List.of(24, 25));
        var recipe = new FuelOperation(new ItemStack(lava ? Material.LAVA_BUCKET : Material.DRAGON_BREATH),
                new ItemStack(lava ? Material.BUCKET : Material.GLASS_BOTTLE), lava ? 80 : 40);
        var idle = FuelCheckpointBatch.provisionIdle(h.block.getKey(), h.block.getOwnerChunkKey(), h.id(),
                Map.of(FuelCheckpointBatch.CHARGE, lava ? "NzM=" : "73"),
                Map.of(19, ItemStackDataCodec.serialize(recipe.getIngredient()),
                        20, ItemStackDataCodec.serialize(new ItemStack(Material.AMETHYST_SHARD, 3))),
                73L, lava, machine.generationId(), UUID.randomUUID()).after();
        var active = FuelCheckpointPlanner.start(machine, idle, UUID.randomUUID(), UUID.randomUUID(), 19, recipe)
                .after();
        var operation = FuelCheckpointPlanner.restore(machine, active, recipe);
        int paid = finished ? recipe.getTotalTicks() : (lava ? 26 : 13);
        operation.addProgress(paid);
        var progress = FuelCheckpointPlanner.progress(machine, active, UUID.randomUUID(), recipe, operation, paid, 73L)
                .after();
        var inventory = progress.inventory();
        if (expanded) {
            inventory.put(48, ItemStackDataCodec.serialize(new ItemStack(Material.DIAMOND, 2)));
        }
        if (finished) {
            for (int slot : machine.outputs()) {
                inventory.put(slot, ItemStackDataCodec.serialize(new ItemStack(Material.STONE, 64)));
            }
        }
        var saved = new FuelCheckpointBatch.State(progress.data(), inventory);
        saved.data().forEach(h.store::putMetadata);
        h.store.putMetadata("addon:unrelated", "preserve");
        for (var entry : saved.inventory().entrySet()) {
            h.store.put(entry.getKey().toString(), entry.getValue());
        }
        // Reopen real SQLite rows through the production adapter. The ordinary
        // loader fixture still records any attempt to read slots or submit writes.
        try (var statement = h.store.connection.createStatement()) {
            statement.execute("CREATE TABLE block_record(loc TEXT PRIMARY KEY, chunk TEXT, sf_id TEXT)");
            try (var insert = h.store.connection.prepareStatement("INSERT INTO block_record VALUES (?,?,?)")) {
                insert.setString(1, h.block.getKey());
                insert.setString(2, h.block.getOwnerChunkKey());
                insert.setString(3, h.id());
                insert.executeUpdate();
            }
            statement.execute("CREATE TABLE block_data AS SELECT loc,data_key,data_val"
                    + " FROM block_record,saved_metadata");
            statement.execute("CREATE TABLE block_inventory AS SELECT loc,CAST(slot AS INTEGER) AS i_slot,"
                    + " item AS i_item FROM block_record,saved_inventory");
        }
        h.store.reopen();
        h.adapter = new SqliteAdapter();
        h.adapter.prepare(new SqliteConfig(h.store.jdbc.substring("jdbc:sqlite:".length()), 1));
        var field = ADataController.class.getDeclaredField("dataAdapter");
        field.setAccessible(true);
        field.set(h.blocks, h.adapter);
        h.blocks.writeExecutor = Executors.newSingleThreadExecutor();
        h.blocks.readExecutor = Executors.newSingleThreadExecutor();
        var sample = new HeldSample(machine, recipe, saved);
        if (!lazy) {
            assertThrows(IllegalStateException.class, h::load);
            assertHeld(h, sample);
        }
        return sample;
    }

    private static void assertHeld(Harness h, HeldSample sample) {
        h.assertUnpublished();
        assertTrue(h.blocks.isInventoryMutationBlocked(h.block.getLocation()));
        assertTrue(h.blocks.tryFenceFuelCheckpointWrites(h.block.getKey()).isEmpty());
        assertThrows(IllegalStateException.class, () -> h.blocks.readFuelRestore(
                h.block.getKey(), h.block.getOwnerChunkKey(), h.id(), sample.saved().data()));
        assertEquals(0, h.blocks.getPendingWriteTaskCount());
        assertEquals(0, h.blocks.inventoryReads.get());
        assertEquals(0, h.writes.get());
        assertEquals("preserve", h.store.rawMetadata().get("addon:unrelated"));
    }

    @Test
    void fuelTrackedRecordsRemainUnpublishedAndImmutableAcrossLoadRetry() throws Exception {
        // Cover a fully shaped active/idle record, partial tracking, and an
        // unknown or inexact reserved namespace. Values need not be decoded
        // by the ordinary loader, even when a future format is unreadable.
        var generation = UUID.randomUUID().toString();
        var revision = UUID.randomUUID().toString();
        List<Map<String, String>> cases = List.of(
                Map.of(FuelCheckpointBatch.GENERATION, generation,
                        FuelCheckpointBatch.REVISION, revision,
                        FuelCheckpointBatch.OPERATION, UUID.randomUUID().toString(),
                        FuelCheckpointBatch.CHECKPOINT, "opaque checkpoint payload",
                        FuelCheckpointBatch.CHARGE, "73"),
                Map.of(FuelCheckpointBatch.GENERATION, generation,
                        FuelCheckpointBatch.REVISION, revision,
                        FuelCheckpointBatch.CHARGE, "73"),
                Map.of(FuelCheckpointBatch.OPERATION, "partial"),
                Map.of(" NATIVE-FUEL-CHECKPOINT ", "inexact"),
                Map.of("native-fuel-future-format", "future"));
        for (var metadata : cases) {
            try (Harness harness = new Harness(Kind.BLOCK)) {
                byte[] item = ItemStackDataCodec.serialize(StoredInventoryReaderTest.item());
                harness.store.put("8", item);
                metadata.forEach((key, value) -> harness.store.putMetadata(key, value));
                Map<String, String> before = harness.store.rawMetadata();
                for (int attempt = 0; attempt < 2; attempt++) {
                    assertThrows(IllegalStateException.class, harness::load);
                    harness.assertUnpublished();
                    assertTrue(harness.blocks.isInventoryMutationBlocked(harness.block.getLocation()));
                    assertEquals(1, harness.recoverySnapshot().totalEntries());
                    assertTrue(harness.save().isCompletedExceptionally());
                    assertThrows(IllegalStateException.class,
                            () -> harness.blocks.removeBlock(harness.block.getLocation()));
                    assertThrows(IllegalStateException.class,
                            () -> harness.blocks.createBlock(harness.block.getLocation(), "READ_BLOCK"));
                    assertEquals(0, harness.writes.get());
                    assertEquals(0, harness.blocks.inventoryReads.get(),
                            "Ordinary hydration must not read/deserialize a tracked inventory");
                    assertSame(harness.block, harness.blocks.getBlockDataFromCache(harness.block.getLocation()));
                    assertArrayEquals(item, harness.store.raw("8"));
                    assertEquals(before, harness.store.rawMetadata());
                    harness.store.reopen();
                }
            }
        }
    }

    @Test
    void fuelOrdinaryUntrackedEnergyAndUnrelatedMetadataStillHydrateNormally() throws Exception {
        try (Harness harness = new Harness(Kind.BLOCK)) {
            byte[] item = ItemStackDataCodec.serialize(StoredInventoryReaderTest.item());
            harness.store.put("8", item);
            harness.store.putMetadata(FuelCheckpointBatch.CHARGE, DataUtils.blockDataBase64("73"));
            harness.store.putMetadata("addon:unrelated-fuel", DataUtils.blockDataBase64("ordinary"));
            var before = harness.store.rawMetadata();
            ItemStack[] contents = harness.load();
            assertTrue(harness.block.isDataLoaded());
            assertEquals("73", harness.block.getData(FuelCheckpointBatch.CHARGE));
            assertEquals("ordinary", harness.block.getData("addon:unrelated-fuel"));
            assertEquals(37, contents[8].getAmount());
            assertEquals(1, harness.blocks.inventoryReads.get());
            assertFalse(harness.blocks.isInventoryMutationBlocked(harness.block.getLocation()));
            assertFalse(harness.recoverySnapshot().hasEntries());
            assertEquals(before, harness.store.rawMetadata());
            assertArrayEquals(item, harness.store.raw("8"));
            assertEquals(0, harness.writes.get());
        }
    }

    @Test
    void fuelTrackedOrdinarySourceCannotEnterUniversalMigration() throws Exception {
        try (Harness harness = new Harness(Kind.BLOCK)) {
            byte[] item = ItemStackDataCodec.serialize(StoredInventoryReaderTest.item());
            harness.store.put("8", item);
            harness.store.putMetadata(FuelCheckpointBatch.GENERATION, UUID.randomUUID().toString());
            var before = harness.store.rawMetadata();
            var method = BlockDataController.class.getDeclaredMethod(
                    "migrateUniversalData", Location.class, String.class, List.class, List.class);
            method.setAccessible(true);
            var failure = assertThrows(InvocationTargetException.class, () -> method.invoke(
                    harness.blocks, harness.block.getLocation(), "READ_UNIVERSAL",
                    harness.store.readMetadata(), harness.store.read()));
            assertInstanceOf(IllegalStateException.class, failure.getCause());
            assertTrue(harness.blocks.getAllLoadedUniversalData().isEmpty());
            harness.assertUnpublished();
            assertEquals(0, harness.writes.get());
            assertEquals(before, harness.store.rawMetadata());
            assertArrayEquals(item, harness.store.raw("8"));
        }
    }

    private Location location() {
        return new Location(server.getWorld("old_world"), 10, 64, -20);
    }

    @SuppressWarnings("unchecked")
    private static void registerCurrentBlocks(BlockDataController controller, SlimefunBlockData... owners)
            throws ReflectiveOperationException {
        var field = BlockDataController.class.getDeclaredField("loadedChunk");
        field.setAccessible(true);
        var loaded = (Map<String, SlimefunChunkData>) field.get(controller);
        for (var owner : owners) {
            var candidate = new SlimefunChunkData(owner.getLocation().getChunk());
            var chunk = loaded.computeIfAbsent(candidate.getKey(), ignored -> candidate);
            chunk.setIsDataLoaded(true);
            chunk.addBlockCacheInternal(owner, false);
            assertSame(owner, controller.getBlockDataFromCache(owner.getLocation()));
        }
    }

    private final class Harness implements AutoCloseable {
        final Kind kind;
        final Store store;
        final AtomicInteger writes = new AtomicInteger();
        final TestBlocks blocks;
        final TestProfiles profiles;
        final SlimefunBlockData block;
        final SlimefunUniversalData universal;
        final UUID backpackId = UUID.randomUUID();
        PlayerBackpack backpack;
        SqliteAdapter adapter;

        Harness(Kind kind) throws Exception {
            this.kind = kind;
            store = new Store(directory.resolve(UUID.randomUUID() + ".db"));
            blocks = new TestBlocks(store, writes);
            profiles = new TestProfiles(store, writes);
            block = new SlimefunBlockData(location(), "READ_BLOCK");
            if (kind == Kind.BLOCK) {
                // Ordinary loaders require the exact current cached generation, as a real parent lookup provides.
                blocks.registerCurrentBlock(block);
                assertSame(block, blocks.getBlockDataFromCache(location()));
            }
            universal = new SlimefunUniversalData(UUID.randomUUID(), "READ_UNIVERSAL");
            universal.addTrait(UniversalDataTrait.INVENTORY);
        }

        InventoryRecoverySnapshot recoverySnapshot() {
            return kind == Kind.BACKPACK
                    ? profiles.getInventoryRecoverySnapshot()
                    : blocks.getInventoryRecoverySnapshot();
        }

        String id() {
            return kind == Kind.BLOCK ? "READ_BLOCK" : "READ_UNIVERSAL";
        }

        ItemStack[] load() throws Exception {
            if (kind == Kind.BLOCK) {
                blocks.loadBlockData(block);
                return block.getMenuContents();
            }
            if (kind == Kind.UNIVERSAL) {
                blocks.loadUniversalData(universal);
                return universal.getMenuContents();
            }
            var method = ProfileDataController.class.getDeclaredMethod("getBackpackInv", String.class, int.class);
            method.setAccessible(true);
            ItemStack[] items;
            try {
                items = (ItemStack[]) method.invoke(profiles, backpackId.toString(), 9);
            } catch (InvocationTargetException failure) {
                if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
                throw failure;
            }
            backpack = new PlayerBackpack(server.addPlayer(), backpackId, "Existing backpack", 1, 9, items);
            return items;
        }

        CompletableFuture<Void> save() {
            if (kind == Kind.BLOCK) return blocks.saveBlockInventoryAsync(block);
            if (kind == Kind.UNIVERSAL) return blocks.saveUniversalInventoryAsync(universal);
            PlayerBackpack candidate = backpack == null
                    ? new PlayerBackpack(server.addPlayer(), backpackId, "Unpublished", 1, 9, null)
                    : backpack;
            return profiles.saveBackpackInventoryAsync(candidate);
        }

        void assertUnpublished() {
            if (kind == Kind.BLOCK) {
                assertFalse(block.isDataLoaded());
                assertNull(block.getBlockMenu());
            }
            if (kind == Kind.UNIVERSAL) {
                assertFalse(universal.isDataLoaded());
                assertNull(universal.getMenu());
                assertFalse(blocks.getAllLoadedUniversalData().contains(universal));
            }
            if (kind == Kind.BACKPACK) assertNull(backpack);
            assertTrue(Slimefun.getTickerTask().getTickLocations().isEmpty());
        }

        @Override
        public void close() throws Exception {
            var field = ProfileDataController.class.getDeclaredField("backpackCache");
            field.setAccessible(true);
            ((BackpackCache) field.get(profiles)).clean();
            if (blocks.readExecutor != null) {
                blocks.readExecutor.shutdownNow();
                assertTrue(blocks.readExecutor.awaitTermination(5, TimeUnit.SECONDS));
            }
            if (blocks.writeExecutor != null) {
                blocks.writeExecutor.shutdownNow();
                assertTrue(blocks.writeExecutor.awaitTermination(5, TimeUnit.SECONDS));
            }
            if (adapter != null) adapter.shutdown();
            store.close();
        }
    }

    private static class TestBlocks extends BlockDataController {
        final Store store;
        final AtomicInteger writes;
        final AtomicInteger inventoryReads = new AtomicInteger();

        final AtomicInteger metadataReads = new AtomicInteger();
        java.util.function.Consumer<Runnable> demandDispatch;

        @Override
        protected void scheduleReadTask(Runnable task) {
            if (demandDispatch == null) super.scheduleReadTask(task);
            else demandDispatch.accept(task);
        }

        TestBlocks(Store store, AtomicInteger writes) {
            this.store = store;
            this.writes = writes;
        }

        void registerCurrentBlock(SlimefunBlockData block) throws ReflectiveOperationException {
            registerCurrentBlocks(this, block);
        }

        @Override
        protected List<RecordSet> getData(RecordKey key) {
            if (key.getScope() == DataScope.BLOCK_DATA) {
                metadataReads.incrementAndGet();
                return store.readMetadata();
            }
            if (key.getScope() == DataScope.BLOCK_INVENTORY || key.getScope() == DataScope.UNIVERSAL_INVENTORY) {
                inventoryReads.incrementAndGet();
                return store.read();
            }
            return List.of();
        }

        @Override
        protected CompletableFuture<Void> scheduleWriteTaskWithCompletion(
                ScopeKey scope, RecordKey key, RecordSet data, boolean serial) {
            writes.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        }

        @Override
        protected CompletableFuture<Void> scheduleDeleteTaskWithCompletion(
                ScopeKey scope, RecordKey key, boolean serial) {
            writes.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        }
    }

    private static class TestProfiles extends ProfileDataController {
        final Store store;
        final AtomicInteger writes;

        TestProfiles(Store store, AtomicInteger writes) {
            this.store = store;
            this.writes = writes;
        }

        @Override
        protected List<RecordSet> getData(RecordKey key) {
            return store.read();
        }

        @Override
        protected CompletableFuture<Void> scheduleBackpackSaveWithCompletion(
                ScopeKey owner, BackpackInventoryBatch batch) {
            return BackpackBatchRecording.capture(
                    batch,
                    (key, data) -> data == null
                            ? scheduleDeleteTaskWithCompletion(owner, key, false)
                            : scheduleWriteTaskWithCompletion(owner, key, data, false));
        }

        @Override
        protected CompletableFuture<Void> scheduleWriteTaskWithCompletion(
                ScopeKey scope, RecordKey key, RecordSet data, boolean serial) {
            writes.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        }

        @Override
        protected CompletableFuture<Void> scheduleDeleteTaskWithCompletion(
                ScopeKey scope, RecordKey key, boolean serial) {
            writes.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        }
    }

    private static final class BlockPreset extends BlockMenuPreset {
        BlockPreset() {
            super("READ_BLOCK", "Old machine");
        }

        @Override
        public void init() {
            setSize(54);
        }

        @Override
        public boolean canOpen(Block block, Player player) {
            return true;
        }

        @Override
        public int[] getSlotsAccessedByItemTransport(ItemTransportFlow flow) {
            return new int[] {0, 8};
        }

        @Override
        public void newInstance(BlockMenu menu, Location location) {}
    }

    private static final class UniversalPreset extends UniversalMenuPreset {
        UniversalPreset() {
            super("READ_UNIVERSAL", "Old universal machine");
        }

        @Override
        public void init() {
            setSize(54);
            addItem(53, null);
        }

        @Override
        public boolean canOpen(Block block, Player player) {
            return true;
        }

        @Override
        public int[] getSlotsAccessedByItemTransport(ItemTransportFlow flow) {
            return new int[] {0, 8};
        }

        @Override
        public void newInstance(UniversalMenu menu, Block block) {}
    }

    private static final class Store implements AutoCloseable {
        final String jdbc;
        Connection connection;

        Store(Path path) throws Exception {
            Class.forName("org.sqlite.JDBC");
            jdbc = "jdbc:sqlite:" + path;
            connection = DriverManager.getConnection(jdbc);
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE saved_inventory(slot TEXT PRIMARY KEY, item BLOB NOT NULL)");
                statement.execute("CREATE TABLE saved_metadata(data_key TEXT PRIMARY KEY, data_val TEXT NOT NULL)");
            }
        }

        void put(String slot, byte[] item) throws SQLException {
            try (var statement = connection.prepareStatement("INSERT OR REPLACE INTO saved_inventory VALUES (?, ?)")) {
                statement.setString(1, slot);
                statement.setBytes(2, item);
                statement.executeUpdate();
            }
        }

        void putMetadata(String key, String value) {
            try (var statement = connection.prepareStatement("INSERT OR REPLACE INTO saved_metadata VALUES (?, ?)")) {
                statement.setString(1, key);
                statement.setString(2, value);
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
        }

        Map<String, String> rawMetadata() {
            Map<String, String> result = new java.util.HashMap<>();
            try (var statement = connection.createStatement();
                    var rows = statement.executeQuery("SELECT data_key,data_val FROM saved_metadata")) {
                while (rows.next()) {
                    result.put(rows.getString(1), rows.getString(2));
                }
                return result;
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
        }

        List<RecordSet> readMetadata() {
            var result = new ArrayList<RecordSet>();
            rawMetadata().forEach((key, value) -> {
                var row = new RecordSet();
                row.put(FieldKey.DATA_KEY, key);
                row.put(FieldKey.DATA_VALUE, value);
                result.add(row);
            });
            return result;
        }

        List<RecordSet> read() {
            List<RecordSet> result = new ArrayList<>();
            try (var statement = connection.createStatement();
                    var rows = statement.executeQuery("SELECT slot,item FROM saved_inventory ORDER BY slot")) {
                while (rows.next()) result.add(StoredInventoryReaderTest.row(rows.getString(1), rows.getBytes(2)));
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
            return result;
        }

        byte[] raw(String slot) throws SQLException {
            try (var statement = connection.prepareStatement("SELECT item FROM saved_inventory WHERE slot=?")) {
                statement.setString(1, slot);
                try (var row = statement.executeQuery()) {
                    assertTrue(row.next());
                    return row.getBytes(1);
                }
            }
        }

        void reopen() throws SQLException {
            connection.close();
            connection = DriverManager.getConnection(jdbc);
        }

        @Override
        public void close() throws SQLException {
            connection.close();
        }
    }
}
