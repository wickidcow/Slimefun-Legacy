package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.*;

import city.norain.slimefun4.api.menu.UniversalMenu;
import city.norain.slimefun4.api.menu.UniversalMenuPreset;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.IDataSourceAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite.SqliteAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite.SqliteConfig;
import com.xzavier0722.mc.plugin.slimefun4.storage.callback.IAsyncReadCallback;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.BlockStorageMigration;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.attributes.UniversalBlock;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.DataUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.ItemStackDataCodec;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;

/** Real controller, tracked writer queue, production SQLite adapter and disk database; not a live Minecraft server. */
class UniversalMigrationDurabilityTest {
    private static final String ID = "ATOMIC_EXISTING_MACHINE";

    @TempDir
    Path directory;

    private InventoryReadTestPlugin fixture;
    private TestController controller;
    private TestAdapter adapter;
    private Connection observer;
    private Location location;
    private SlimefunBlockData source;
    private SlimefunChunkData chunk;
    private byte[] savedItem;
    private Map<Class<? extends ADataController>, Object> holders;
    private Map<Class<? extends ADataController>, Object> previousHolders;
    private final AtomicBoolean failMenu = new AtomicBoolean();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        var server = MockBukkit.mock();
        server.addSimpleWorld("old_world");
        fixture = new InventoryReadTestPlugin(server);
        controller = new TestController();
        holders = (Map<Class<? extends ADataController>, Object>)
                field(ControllerHolder.class, "holders").get(null);
        previousHolders = new HashMap<>(holders);
        holders.remove(BlockDataController.class);
        ControllerHolder.createController(BlockDataController.class, StorageType.SQLITE);
        ((Map<StorageType, ADataController>)
                        field(ControllerHolder.class, "controllers").get(holders.get(BlockDataController.class)))
                .put(StorageType.SQLITE, controller);
        field(Slimefun.getDatabaseManager().getClass(), "blockDataStorageType")
                .set(Slimefun.getDatabaseManager(), StorageType.SQLITE);
        field(BlockDataController.class, "chunkDataLoadMode").set(controller, ChunkDataLoadMode.LOAD_WITH_CHUNK);
        location = new Location(server.getWorld("old_world"), 10, 64, -20);
        location.getBlock().setType(Material.CHEST);
        new Preset(failMenu);
        Slimefun.getRegistry().getSlimefunItemIds().put(ID, new UniversalItem());
        chunk = new SlimefunChunkData(location.getChunk());
        chunk.setIsDataLoaded(true);
        source = new SlimefunBlockData(location, ID);
        chunk.addBlockCacheInternal(source, true);
        ((Map<String, SlimefunChunkData>)
                        field(BlockDataController.class, "loadedChunk").get(controller))
                .put(chunk.getKey(), chunk);
        var config = new SqliteConfig(directory.resolve("real-adapter.db").toString(), 3);
        adapter = new TestAdapter();
        adapter.prepare(config);
        adapter.initStorage(DataType.BLOCK_STORAGE);
        field(ADataController.class, "dataAdapter").set(controller, adapter);
        observer = DriverManager.getConnection(config.jdbcUrl());
        savedItem = ItemStackDataCodec.serialize(StoredInventoryReaderTest.item());
        insertSource();
    }

    @AfterEach
    void tearDown() throws Exception {
        try {
            if (controller != null) controller.writeExecutor.shutdownNow();
            if (observer != null) observer.close();
            if (adapter != null) adapter.shutdown();
            if (holders != null && previousHolders != null) {
                holders.clear();
                holders.putAll(previousHolders);
            }
            if (fixture != null) fixture.close();
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test
    void normalLoadPublishesOnlyAfterProductionAdapterCommitAndNeverQueuesASecondSourceDelete() throws Exception {
        adapter.before = plan -> {
            assertEquals(1, countUnchecked("block_record"));
            assertEquals(0, countUnchecked("universal_record"));
            assertSame(source, chunk.getBlockCacheInternal(source.getKey()));
            assertTrue(controller.getAllLoadedUniversalData().isEmpty());
            assertTrue(controller.isInventoryMutationBlocked(location));
            assertThrows(IllegalStateException.class, () -> controller.removeBlock(location));
        };
        adapter.after = plan -> {
            assertEquals(0, countUnchecked("block_record"));
            assertEquals(1, countUnchecked("universal_record"));
            assertSame(source, chunk.getBlockCacheInternal(source.getKey()));
            assertTrue(controller.getAllLoadedUniversalData().isEmpty());
        };
        controller.loadBlockData(source);
        assertRecovered();
        assertTrue(source.isPendingRemove());
        assertFalse(source.isDataLoaded());
        assertEquals(1, adapter.attempts.size());
    }

    @Test
    void genericAsyncConversionDeliversTheExactCommittedUniversalOwner() throws Exception {
        var callback = new RecordedCallback<ASlimefunDataContainer>();
        controller.loadDataAsync(source, callback);
        assertEquals(1, controller.reads.size());
        assertSame(source, chunk.getBlockCacheInternal(source.getKey()));
        assertTrue(callback.results.isEmpty());

        controller.reads.removeFirst().run();
        assertRecovered();
        var destination = controller.getAllLoadedUniversalData().iterator().next();
        assertInstanceOf(SlimefunUniversalBlockData.class, destination);
        assertTrue(source.isInventoryPersistenceRetired());
        assertEquals(1, controller.callbacks.size());
        assertTrue(callback.results.isEmpty(), "Dispatch must not deliver the callback inline");

        controller.callbacks.removeFirst().run();
        assertEquals(List.of(destination), callback.results);
        assertSame(destination, callback.results.getFirst());
        assertEquals(0, callback.notFound);
        assertEquals(List.of(false), controller.callbackThreadChoices);
        assertEquals(1, adapter.attempts.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"move", "remove", "replace"})
    void convertedCallbackRechecksItsExactOwnerAndLocationAtDelivery(String change) throws Exception {
        var callback = new RecordedCallback<ASlimefunDataContainer>();
        controller.loadDataAsync(source, callback);
        controller.reads.removeFirst().run();
        assertRecovered();
        var destination = (SlimefunUniversalBlockData)
                controller.getAllLoadedUniversalData().iterator().next();
        assertEquals(1, controller.callbacks.size());

        if (change.equals("move")) {
            Location target = location.clone().add(32, 0, 0);
            target.getBlock().setType(Material.CHEST);
            controller.move(destination, target);
            assertSame(destination, controller.getUniversalDataFromCache(destination.getUUID()));
            assertEquals(LocationUtils.getLocKey(target), destination.getKnownLocationKey());
        } else {
            controller.allowExplicitUniversalDeletion = true;
            controller.removeUniversalBlockData(destination.getUUID());
            assertNull(controller.getUniversalDataFromCache(destination.getUUID()));
            assertTrue(destination.isPendingRemove());
            if (change.equals("replace")) {
                var replacement = controller.createUniversalBlock(location, ID);
                assertNotEquals(destination.getUUID(), replacement.getUUID());
                assertSame(
                        replacement,
                        controller.getUniversalBlockDataFromCache(location).orElseThrow());
            }
        }
        controller.writeExecutor.submit(() -> {}).get(10, java.util.concurrent.TimeUnit.SECONDS);

        controller.callbacks.removeFirst().run();
        assertTrue(
                callback.results.isEmpty(), "A delayed result must not follow a moved owner or a location replacement");
        assertEquals(1, callback.notFound);
        assertEquals(1, adapter.attempts.size(), "Callback delivery must not run another migration");
    }

    @Test
    void typedOrdinaryCallbackDoesNotDeliverTheRetiredSourceAfterConversion() throws Exception {
        var callback = new RecordedCallback<SlimefunBlockData>();
        controller.loadBlockDataAsync(source, callback);
        controller.reads.removeFirst().run();
        assertRecovered();
        assertEquals(1, controller.callbacks.size());

        controller.callbacks.removeFirst().run();
        assertTrue(callback.results.isEmpty());
        assertEquals(1, callback.notFound);
        assertTrue(source.isInventoryPersistenceRetired());
    }

    @Test
    void anObsoleteQueuedSourceCannotResolveToAUniversalOwnerAtItsOldLocation() throws Exception {
        var callback = new RecordedCallback<ASlimefunDataContainer>();
        controller.loadDataAsync(source, callback);
        // A distinct admitted load completes the real conversion before this queued request starts.
        controller.loadBlockData(source);
        assertRecovered();
        var destination = controller.getAllLoadedUniversalData().iterator().next();
        int readsAfterConversion = adapter.reads;

        controller.reads.removeFirst().run();
        assertEquals(readsAfterConversion, adapter.reads, "Obsolete entry admission must not read storage again");
        assertEquals(1, controller.callbacks.size());
        controller.callbacks.removeFirst().run();
        assertTrue(callback.results.isEmpty(), "A stale request must not fall back to an unrelated location lookup");
        assertEquals(1, callback.notFound);
        assertSame(destination, controller.getUniversalDataFromCache(destination.getUUID()));
        assertEquals(1, adapter.attempts.size());
    }

    @Test
    void executeAfterLoadContinuesAfterSuccessfulOrdinaryToUniversalConversion() throws Exception {
        var completed = new AtomicInteger();
        StorageCacheUtils.executeAfterLoad(source, completed::incrementAndGet, true);
        assertEquals(0, completed.get());
        controller.reads.removeFirst().run();
        assertRecovered();
        assertEquals(0, completed.get(), "The continuation must wait for actual callback delivery");
        assertEquals(List.of(true), controller.callbackThreadChoices);

        controller.callbacks.removeFirst().run();
        assertEquals(1, completed.get());
        assertEquals(1, adapter.attempts.size());
    }

    @Test
    void failedStorageCommitLeavesSourceAndCacheIntactAndCompleteRetrySucceeds() throws Exception {
        adapter.before = plan -> {
            throw new BlockStorageMigration.Failure("injected pre-commit failure", null, true);
        };
        assertThrows(IllegalStateException.class, () -> controller.loadBlockData(source));
        assertEquals(1, count("block_record"));
        assertEquals(0, count("universal_record"));
        assertSame(source, chunk.getBlockCacheInternal(source.getKey()));
        assertArrayEquals(savedItem, storedBytes("block_inventory"));
        assertTrue(controller.isInventoryMutationBlocked(location));
        assertTrue(controller.getAllLoadedUniversalData().isEmpty());
        adapter.before = null;
        controller.loadBlockData(source);
        assertRecovered();
    }

    @Test
    void lostCommitAcknowledgementKeepsTheSameUuidAndResumesFromTheCommittedDatabase() throws Exception {
        adapter.after = plan -> {
            throw new BlockStorageMigration.Failure("injected lost ack", null, false);
        };
        assertThrows(IllegalStateException.class, () -> controller.loadBlockData(source));
        assertEquals(0, count("block_record"));
        assertEquals(1, count("universal_record"));
        assertArrayEquals(savedItem, storedBytes("universal_inventory"));
        assertTrue(controller.getAllLoadedUniversalData().isEmpty());
        assertSame(source, chunk.getBlockCacheInternal(source.getKey()));
        assertTrue(controller.isInventoryMutationBlocked(location));
        UUID first = adapter.attempts.getFirst().destination();
        adapter.after = null;
        controller.loadBlockData(source);
        assertRecovered();
        assertEquals(2, adapter.attempts.size());
        assertEquals(first, adapter.attempts.getLast().destination());
        assertEquals(
                first, controller.getAllLoadedUniversalData().iterator().next().getUUID());
    }

    @Test
    void retryReusesADestinationAlreadyActivatedByTheOrdinaryLoader() throws Exception {
        adapter.after = plan -> {
            throw new BlockStorageMigration.Failure("injected lost ack", null, false);
        };
        assertThrows(IllegalStateException.class, () -> controller.loadBlockData(source));
        UUID target = adapter.attempts.getFirst().destination();
        adapter.after = null;
        var loaded = controller.getUniversalBlockData(target);
        assertNotNull(loaded);
        controller.loadUniversalData(loaded);
        controller.loadBlockData(source);
        assertRecovered();
        assertSame(loaded, controller.getUniversalDataFromCache(target));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFreshControllerLoadsCommittedDataWithoutTheOldInMemoryMigrationPlan() throws Exception {
        adapter.after = plan -> {
            throw new BlockStorageMigration.Failure("injected lost ack", null, false);
        };
        assertThrows(IllegalStateException.class, () -> controller.loadBlockData(source));
        UUID target = adapter.attempts.getFirst().destination();
        controller.writeExecutor.shutdownNow();
        controller = new TestController();
        field(ADataController.class, "dataAdapter").set(controller, adapter);
        ((Map<StorageType, ADataController>)
                        field(ControllerHolder.class, "controllers").get(holders.get(BlockDataController.class)))
                .put(StorageType.SQLITE, controller);
        var loaded = controller.getUniversalBlockData(target);
        assertNotNull(loaded);
        controller.loadUniversalData(loaded);
        assertTrue(loaded.isDataLoaded());
        assertEquals(37, loaded.getMenuContents()[8].getAmount());
        assertEquals(StoredInventoryReaderTest.item().getItemMeta(), loaded.getMenuContents()[8].getItemMeta());
        assertEquals(loaded, controller.getUniversalBlockDataFromCache(location).orElseThrow());
        assertArrayEquals(savedItem, storedBytes("universal_inventory"));
        assertEquals(0, count("block_record"));
        assertEquals(1, adapter.attempts.size(), "Restart lookup must not create another destination");
    }

    @Test
    void menuActivationFailureAfterCommitRetainsDataAndRetriesWithoutAnotherMigration() throws Exception {
        failMenu.set(true);
        assertThrows(IllegalStateException.class, () -> controller.loadBlockData(source));
        assertEquals(0, count("block_record"));
        assertEquals(1, count("universal_record"));
        assertArrayEquals(savedItem, storedBytes("universal_inventory"));
        assertTrue(controller.getAllLoadedUniversalData().isEmpty());
        assertTrue(controller.isInventoryMutationBlocked(location));
        assertSame(source, chunk.getBlockCacheInternal(source.getKey()));
        failMenu.set(false);
        controller.loadBlockData(source);
        assertRecovered();
        assertEquals(
                1, adapter.attempts.size(), "A confirmed commit needs activation recovery, not a fresh database move");
    }

    @Test
    void sourceChangedAfterPreflightIsRetainedAndCanBeRestaged() throws Exception {
        adapter.before = plan -> {
            adapter.before = null;
            try (var statement = observer.prepareStatement("UPDATE block_data SET data_val=? WHERE data_key='mode'")) {
                statement.setString(1, DataUtils.blockDataBase64("newer-mode"));
                statement.executeUpdate();
            } catch (SQLException error) {
                throw new IllegalStateException(error);
            }
        };
        assertThrows(IllegalStateException.class, () -> controller.loadBlockData(source));
        assertEquals(1, count("block_record"));
        assertEquals(0, count("universal_record"));
        controller.loadBlockData(source);
        assertRecovered();
        assertEquals(
                "newer-mode",
                controller.getAllLoadedUniversalData().iterator().next().getData("mode"));
    }

    @Test
    void historicalReservedLocationIsPreservedWithoutReencodingOrChangingIdentity() throws Exception {
        String historical = "[world=old_world,x=10.0,y=64.0,z=-20.0]";
        String encoded = DataUtils.blockDataBase64(historical);
        try (var statement =
                observer.prepareStatement("INSERT INTO block_data (loc,data_key,data_val) VALUES (?,?,?)")) {
            statement.setString(1, source.getKey());
            statement.setString(2, "location");
            statement.setString(3, encoded);
            statement.executeUpdate();
        }
        controller.loadBlockData(source);
        assertRecovered();
        try (var statement = observer.createStatement();
                var rows = statement.executeQuery("SELECT data_val FROM universal_data WHERE data_key='location'")) {
            assertTrue(rows.next());
            assertEquals(encoded, rows.getString(1));
            assertFalse(rows.next());
        }
    }

    @Test
    void rejectedOrdinaryMoveOnSharedWriterPreservesSourceForSqliteRetry() throws Exception {
        assertOrdinaryMoveRetry(false);
    }

    @Test
    void rejectedOrdinaryMoveOnSerialWriterPreservesSourceForSqliteRetry() throws Exception {
        assertOrdinaryMoveRetry(true);
    }

    private void loadOrdinarySource() {
        loadOrdinarySource(false);
    }

    private void loadOrdinarySource(boolean compactWithControl) {
        // Keep the seeded parent in ordinary storage for this test. No conversion or simulated write adapter.
        var ordinary = new SlimefunItem(
                new ItemGroup(new NamespacedKey("slimefun", "ordinary_move_test"), new ItemStack(Material.CHEST)),
                new SlimefunItemStack(ID, Material.CHEST, "Existing machine"),
                RecipeType.ENHANCED_CRAFTING_TABLE,
                new ItemStack[9]);
        Slimefun.getRegistry().getSlimefunItemIds().put(ID, ordinary);
        new BlockMenuPreset(ID, "Existing machine") {
            @Override
            public void init() {
                setSize(compactWithControl ? 18 : 54);
                if (compactWithControl) addItem(0, new ItemStack(Material.BARRIER));
            }

            @Override
            public boolean canOpen(Block block, Player player) {
                return true;
            }

            @Override
            public int[] getSlotsAccessedByItemTransport(ItemTransportFlow flow) {
                return new int[] {8};
            }
        };
        controller.loadBlockData(source);
        assertTrue(source.isDataLoaded());
        assertTrue(adapter.attempts.isEmpty());
        var menu = source.getBlockMenu();
        assertNotNull(menu);
        assertEquals(37, menu.getItemInSlot(8).getAmount());
        assertEquals("existing-mode", source.getData("mode"));
        assertFalse(controller.hasObservedWriteFailure());
        assertEquals(0, controller.getPendingWriteTaskCount());
    }

    @ParameterizedTest
    @ValueSource(strings = {"withdraw", "replace", "detach"})
    void doctorDoesNotPersistSupersededContentsBehindInventoryBarrier(String change) throws Exception {
        loadOrdinarySource();
        var original = source.getBlockMenu();
        var staged = original.getItemInSlot(8).clone();
        staged.setAmount(36);
        var latest = staged.clone();
        latest.setAmount(35);
        // Hold just this owner's predecessor. No database writes have been submitted yet.
        var release = new CompletableFuture<Void>();
        var barrier = controller.chainInventorySave("block:" + source.getKey(), () -> release);
        CompletableFuture<Void> doctor;
        try {
            original.replaceExistingItem(8, staged, false);
            doctor = controller.saveCurrentBlockInventoryAsync(source);
            assertFalse(doctor.isDone());
            switch (change) {
                case "withdraw" -> original.replaceExistingItem(8, latest, false);
                case "replace" -> {
                    var replacement = new BlockMenu(original.getPreset(), location);
                    replacement.replaceExistingItem(8, latest, false);
                    source.setBlockMenu(replacement);
                }
                case "detach" -> source.setBlockMenu(null);
                default -> fail(change);
            }
        } finally {
            release.complete(null);
        }
        barrier.get(5, TimeUnit.SECONDS);
        var result = doctor.handle((ignored, error) -> error).get(5, TimeUnit.SECONDS);
        reopenObserver();
        assertOrdinaryRows(location);
        assertNotNull(result, "A superseded Doctor snapshot must not acknowledge a repair");
        assertTrue(original.isDirty());
        if (change.equals("detach")) {
            source.setBlockMenu(original);
            original.replaceExistingItem(8, latest, false);
        }
        var current = source.getBlockMenu();
        assertEquals(latest, current.getItemInSlot(8));
        assertTrue(current.isDirty());
        controller.saveCurrentBlockInventoryAsync(source).get(5, TimeUnit.SECONDS);
        assertFalse(current.isDirty());
        reopenObserver();
        assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(latest));
        assertFalse(controller.hasObservedWriteFailure());
    }

    @ParameterizedTest
    @ValueSource(strings = {"block", "chunk", "removal", "unloaded", "recovery", "replacement"})
    void doctorRefusesRetiredOwnerBeforePublishingBackedUpContents(String change) throws Exception {
        loadOrdinarySource();
        var menu = source.getBlockMenu();
        var original = menu.getItemInSlot(8).clone();
        var sequence = menu.captureChangeSequence();
        assertTrue(controller.isCurrentDoctorInventoryOwner(source));

        // The original menu can still be in memory when the backup worker returns.
        switch (change) {
            case "block" -> source.retireInventoryPersistence();
            case "chunk" -> chunk.retirePersistence();
            case "removal" -> source.setPendingRemove(true);
            case "unloaded" -> source.setIsDataLoaded(false);
            case "recovery" -> {
                var holds = (InventoryRecoveryLocations) field(BlockDataController.class, "inventoryRecoveryLocations")
                        .get(controller);
                holds.remember(UUID.randomUUID().toString(), source.getKey());
            }
            case "replacement" -> chunk.addBlockCacheInternal(new SlimefunBlockData(location, ID), true);
            default -> fail(change);
        }
        if (!change.equals("replacement")) assertSame(source, controller.getBlockDataFromCache(location));
        assertSame(menu, source.getBlockMenu());
        assertEquals(sequence, menu.captureChangeSequence());
        assertTrue(controller.saveCurrentBlockInventoryAsync(source).isCompletedExceptionally());
        assertFalse(controller.isCurrentDoctorInventoryOwner(source));
        assertEquals(original, menu.getItemInSlot(8));
        assertEquals(0, controller.getPendingWriteTaskCount());
        reopenObserver();
        assertOrdinaryRows(location);
    }

    @ParameterizedTest
    @CsvSource({"true,true", "false,true", "true,false", "false,false"})
    void doctorRecoveryHoldProtectsOriginalRowsUntilFreshRetry(boolean beforeSnapshot, boolean removal)
            throws Exception {
        loadOrdinarySource();
        var menu = source.getBlockMenu();
        var holds = (InventoryRecoveryLocations)
                field(BlockDataController.class, "inventoryRecoveryLocations").get(controller);
        var owner = UUID.randomUUID().toString();
        var other = UUID.randomUUID().toString();
        // A withdrawal must not become a queued deletion at a disputed location.
        menu.replaceExistingItem(8, null, false);
        var release = new CompletableFuture<Void>();
        var barrier = controller.chainInventorySave("block:" + source.getKey(), () -> release);
        CompletableFuture<Void> doctor;
        try {
            Runnable protect = () -> {
                if (removal) source.setPendingRemove(true);
                else holds.remember(owner, source.getKey());
            };
            if (beforeSnapshot) protect.run();
            doctor = controller.saveCurrentBlockInventoryAsync(source);
            if (beforeSnapshot) {
                assertTrue(doctor.isCompletedExceptionally());
            } else {
                assertFalse(doctor.isDone());
                protect.run();
            }
        } finally {
            release.complete(null);
        }
        barrier.get(5, TimeUnit.SECONDS);
        var failure = doctor.handle((ignored, error) -> error).get(5, TimeUnit.SECONDS);
        reopenObserver();
        assertOrdinaryRows(location);
        assertNotNull(failure);
        assertTrue(menu.isDirty());
        assertNull(menu.getItemInSlot(8));
        assertEquals(removal, source.isPendingRemove());
        assertEquals(!removal, controller.isInventoryMutationBlocked(location));

        // A different location under recovery must not block a fresh save of the new contents.
        holds.remember(other, "old_world;11:64:-20");
        if (removal) source.setPendingRemove(false);
        else holds.clear(owner);
        var latest = ItemStackDataCodec.deserialize(savedItem);
        latest.setAmount(19);
        menu.replaceExistingItem(8, latest, false);
        controller.saveCurrentBlockInventoryAsync(source).get(5, TimeUnit.SECONDS);
        reopenObserver();
        assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(latest));
        assertFalse(menu.isDirty());
        assertTrue(holds.containsLocation("old_world;11:64:-20"));
        assertFalse(controller.hasObservedWriteFailure());
    }

    @ParameterizedTest
    @ValueSource(strings = {"universal", "block", "retired-chunk", "removal", "unloaded-data"})
    void doctorRecoveryHoldDuringWriteWithholdsCreditWithoutRestoringOutput(String cause) throws Exception {
        loadOrdinarySource();
        var menu = source.getBlockMenu();
        var staged = menu.getItemInSlot(8).clone();
        staged.setAmount(36);
        var release = new CountDownLatch(1);
        var held = controller.writeExecutor.submit(() -> release.await(10, TimeUnit.SECONDS));
        var credited = new AtomicBoolean();
        try {
            menu.replaceExistingItem(8, staged, false);
            var running = controller.saveCurrentBlockInventoryAsync(source).thenRun(() -> credited.set(true));
            assertFalse(running.isDone());
            switch (cause) {
                case "universal" -> {
                    var holds =
                            (InventoryRecoveryLocations) field(BlockDataController.class, "inventoryRecoveryLocations")
                                    .get(controller);
                    holds.remember(UUID.randomUUID().toString(), source.getKey());
                }
                case "block" -> {
                    @SuppressWarnings("unchecked")
                    var loads = (Map<String, Object>) field(BlockDataController.class, "incompleteBlockInventoryLoads")
                            .get(controller);
                    loads.put(source.getKey(), new Object());
                }
                case "retired-chunk" -> chunk.retirePersistence();
                case "removal" -> source.setPendingRemove(true);
                case "unloaded-data" -> source.setIsDataLoaded(false);
                default -> fail(cause);
            }
            release.countDown();
            assertTrue(held.get(5, TimeUnit.SECONDS));
            var failure = running.handle((ignored, error) -> error).get(5, TimeUnit.SECONDS);
            // A write already submitted may finish. No synthetic refund, replay or successful repair.
            reopenObserver();
            assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(staged));
            assertEquals(staged, menu.getItemInSlot(8));
            assertFalse(credited.get());
            assertNotNull(failure);
            if (cause.equals("universal") || cause.equals("block")) {
                assertTrue(controller.isInventoryMutationBlocked(location));
            }
        } finally {
            release.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void doctorCannotCreditStaleMetadataAtTheSameStackCount(boolean submitted) throws Exception {
        loadOrdinarySource();
        var menu = source.getBlockMenu();
        var original = menu.getItemInSlot(8).clone();
        var capacity = new NamespacedKey("oldaddon", "capacity");
        var staged = original.clone();
        staged.editMeta(
                meta -> meta.getPersistentDataContainer().set(capacity, PersistentDataType.LONG, 9_000_000_002L));
        var latest = original.clone();
        latest.editMeta(
                meta -> meta.getPersistentDataContainer().set(capacity, PersistentDataType.LONG, 9_000_000_003L));
        assertNotEquals(original, staged);
        assertNotEquals(staged, latest);
        assertEquals(original.getAmount(), latest.getAmount());

        // Hold either the per-owner queue before submission or the SQLite writer after submission.
        var predecessor = new CompletableFuture<Void>();
        var barrier = controller.chainInventorySave("block:" + source.getKey(), () -> predecessor);
        var release = new CountDownLatch(1);
        var held = controller.writeExecutor.submit(() -> release.await(10, TimeUnit.SECONDS));
        try {
            if (submitted) predecessor.complete(null);
            menu.replaceExistingItem(8, staged, false);
            var running = controller.saveCurrentBlockInventoryAsync(source);
            assertFalse(running.isDone());
            menu.replaceExistingItem(8, latest, false);
            predecessor.complete(null);
            release.countDown();
            assertTrue(held.get(5, TimeUnit.SECONDS));
            barrier.get(5, TimeUnit.SECONDS);
            var failure =
                    assertThrows(java.util.concurrent.ExecutionException.class, () -> running.get(5, TimeUnit.SECONDS));
            var cause = assertInstanceOf(IllegalStateException.class, failure.getCause());
            String reason = submitted ? "MENU_CHANGED_AT_QUEUE_COMPLETION" : "SKIPPED_SUPERSEDED_MENU";
            assertTrue(cause.getMessage().contains(reason), cause::getMessage);
            assertTrue(menu.isDirty());
            assertEquals(latest, menu.getItemInSlot(8));
            reopenObserver();
            assertOrdinaryRows(location, "existing-mode", submitted ? ItemStackDataCodec.serialize(staged) : savedItem);
        } finally {
            predecessor.complete(null);
            release.countDown();
        }

        controller.saveCurrentBlockInventoryAsync(source).get(5, TimeUnit.SECONDS);
        reopenObserver();
        assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(latest));
        assertFalse(menu.isDirty());
        assertFalse(controller.hasObservedWriteFailure());
    }

    @ParameterizedTest
    @ValueSource(strings = {"omitted", "phantom", "preset", "padding", "withdrawal", "deposit", "metadata"})
    void doctorChecksTheAttachedSlotsAfterEncoding(String fault) throws Exception {
        var capacity = new NamespacedKey("oldaddon", "capacity");
        var staged = ItemStackDataCodec.deserialize(savedItem);
        staged.editMeta(
                meta -> meta.getPersistentDataContainer().set(capacity, PersistentDataType.LONG, 9_000_000_002L));
        var latest = staged.clone();
        switch (fault) {
            case "withdrawal" -> latest.setAmount(1);
            case "deposit" -> latest.setAmount(64);
            case "metadata" ->
                latest.editMeta(meta ->
                        meta.getPersistentDataContainer().set(capacity, PersistentDataType.LONG, 9_000_000_003L));
        }
        var inject = new AtomicBoolean();
        source = new SlimefunBlockData(location, ID) {
            @Override
            public ItemStack[] getMenuContents() {
                var contents = super.getMenuContents();
                if (!inject.get()) return contents;
                switch (fault) {
                    case "omitted" -> contents[8] = null;
                    case "phantom" -> contents[17] = staged.clone();
                    case "preset" ->
                        contents[0] = getBlockMenu().getItemInSlot(0).clone();
                    case "padding" -> contents[53] = staged.clone();
                    // Direct slot replacement leaves the captured array and dirty token intact.
                    default -> contents[8] = replaceDuringEncoding(contents[8], getBlockMenu(), latest);
                }
                return contents;
            }
        };
        chunk.addBlockCacheInternal(source, true);
        loadOrdinarySource(true);
        var menu = source.getBlockMenu();
        menu.replaceExistingItem(8, staged, false);
        var sequence = menu.captureChangeSequence();
        inject.set(true);
        var save = controller.saveCurrentBlockInventoryAsync(source);
        var failure = assertThrows(java.util.concurrent.ExecutionException.class, () -> save.get(5, TimeUnit.SECONDS));
        reopenObserver();
        assertEquals(sequence, menu.captureChangeSequence());
        assertEquals(latest, menu.getItemInSlot(8));
        assertEquals(Material.BARRIER, menu.getItemInSlot(0).getType());
        assertNull(menu.getItemInSlot(17));
        assertOrdinaryRows(location);
        assertEquals(
                "Doctor inventory no longer matches the attached menu",
                assertInstanceOf(IllegalStateException.class, failure.getCause())
                        .getMessage());
        assertTrue(menu.isDirty());

        inject.set(false);
        controller.saveCurrentBlockInventoryAsync(source).get(5, TimeUnit.SECONDS);
        reopenObserver();
        assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(latest));
        assertFalse(menu.isDirty());
    }

    private static ItemStack replaceDuringEncoding(ItemStack captured, BlockMenu menu, ItemStack latest) {
        return new ItemStack(captured) {
            @Override
            public ItemStack clone() {
                return new ItemStack(captured) {
                    @Override
                    public byte[] serializeAsBytes() {
                        menu.toInventory().setItem(8, latest.clone());
                        return super.serializeAsBytes();
                    }
                };
            }
        };
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "null",
                "alias",
                "amount",
                "type",
                "metadata",
                "baseline",
                "encoded-loss",
                "encoded-gain",
                "encoded-metadata",
                "encoded-model",
                "encoded-edit"
            })
    void doctorRejectsDamagedSlotCopiesBeforeSaving(String fault) throws Exception {
        var inject = new AtomicBoolean();
        source = new SlimefunBlockData(location, ID) {
            @Override
            public ItemStack[] getMenuContents() {
                var contents = super.getMenuContents();
                if (inject.get()) {
                    contents[8] = faultyStack(contents[8], fault);
                }
                return contents;
            }
        };
        chunk.addBlockCacheInternal(source, true);
        loadOrdinarySource();
        var menu = source.getBlockMenu();
        var updated = menu.getItemInSlot(8).clone();
        updated.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("oldaddon", "capacity"), PersistentDataType.LONG, 9_000_000_002L));
        menu.replaceExistingItem(8, updated, false);
        inject.set(true);
        var save = controller.saveCurrentBlockInventoryAsync(source);
        var failure = assertThrows(java.util.concurrent.ExecutionException.class, () -> save.get(5, TimeUnit.SECONDS));
        reopenObserver();
        assertOrdinaryRows(location);
        var cause = assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertEquals(
                switch (fault) {
                    case "baseline", "encoded-edit" -> "Invalid Doctor inventory baseline";
                    case "encoded-loss", "encoded-gain", "encoded-metadata", "encoded-model" ->
                        "Invalid Doctor inventory encoding at slot 8";
                    default -> "Invalid Doctor inventory copy at slot 8";
                },
                cause.getMessage());
        assertTrue(menu.isDirty());
        assertEquals(updated, menu.getItemInSlot(8));

        inject.set(false);
        controller.saveCurrentBlockInventoryAsync(source).get(5, TimeUnit.SECONDS);
        reopenObserver();
        assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(updated));
        assertFalse(menu.isDirty());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "truncated",
                "oversized",
                "loss",
                "gain",
                "late-edit",
                "other-slot",
                "baseline-live",
                "baseline-staged",
                "baseline-shared",
                "valid"
            })
    void doctorRequiresIndependentSlotAndBaselineCopies(String fault) throws Exception {
        var inject = new AtomicBoolean();
        source = new SlimefunBlockData(location, ID) {
            @Override
            public ItemStack[] getMenuContents() {
                var contents = super.getMenuContents();
                if (!inject.get()) return contents;
                if (fault.equals("truncated")) return java.util.Arrays.copyOf(contents, 8);
                if (fault.equals("oversized")) return java.util.Arrays.copyOf(contents, 55);
                var shared = contents[8].clone();
                for (int index : new int[] {8, 9}) {
                    int slot = index;
                    contents[slot] = new ItemStack(contents[slot]) {
                        @Override
                        public ItemStack clone() {
                            if (fault.equals("loss") || fault.equals("gain")) {
                                // Reusing one buffer passes both per-slot checks but changes the earlier count.
                                shared.setAmount(getAmount());
                                return shared;
                            }
                            if (fault.equals("late-edit")) {
                                if (slot == 8) return shared;
                                shared.setAmount(1);
                                return super.clone();
                            }
                            if (fault.equals("other-slot") && slot == 8) return contents[9];
                            return new ItemStack(getType(), getAmount()) {
                                @Override
                                public ItemStack clone() {
                                    return switch (fault) {
                                        case "baseline-live" -> contents[slot];
                                        case "baseline-staged" -> this;
                                        case "baseline-shared" -> shared;
                                        default -> super.clone();
                                    };
                                }
                            };
                        }
                    };
                }
                return contents;
            }
        };
        chunk.addBlockCacheInternal(source, true);
        loadOrdinarySource();
        var menu = source.getBlockMenu();
        var first = new ItemStack(Material.DIAMOND, fault.equals("gain") ? 7 : 37);
        var second = new ItemStack(Material.DIAMOND, fault.equals("loss") ? 7 : 37);
        menu.replaceExistingItem(8, first, false);
        menu.replaceExistingItem(9, second, false);
        inject.set(true);
        var failure = controller
                .saveCurrentBlockInventoryAsync(source)
                .handle((ignored, error) -> error)
                .get(5, TimeUnit.SECONDS);
        reopenObserver();
        if (!fault.equals("valid")) {
            assertOrdinaryRows(location);
            assertNotNull(failure);
            assertTrue(menu.isDirty());
            assertEquals(first, menu.getItemInSlot(8));
            assertEquals(second, menu.getItemInSlot(9));
            inject.set(false);
            controller.saveCurrentBlockInventoryAsync(source).get(5, TimeUnit.SECONDS);
            reopenObserver();
        } else {
            assertNull(failure);
        }
        assertFalse(menu.isDirty());
        try (var statement = observer.createStatement();
                var rows = statement.executeQuery("SELECT i_slot,i_item FROM block_inventory ORDER BY i_slot")) {
            assertTrue(rows.next());
            assertEquals(8, rows.getInt(1));
            assertEquals(first, ItemStackDataCodec.deserialize(rows.getBytes(2)));
            assertTrue(rows.next());
            assertEquals(9, rows.getInt(1));
            assertEquals(second, ItemStackDataCodec.deserialize(rows.getBytes(2)));
            assertFalse(rows.next());
        }
    }

    private static ItemStack faultyStack(ItemStack live, String fault) {
        return new ItemStack(live) {
            @Override
            public ItemStack clone() {
                return switch (fault) {
                    case "null" -> null;
                    case "alias" -> this;
                    case "amount" -> live.asQuantity(1);
                    case "type" -> new ItemStack(Material.CHARCOAL, live.getAmount());
                    case "metadata" -> new ItemStack(live.getType(), live.getAmount());
                    case "encoded-loss", "encoded-gain", "encoded-metadata", "encoded-model", "encoded-edit" ->
                        new ItemStack(live) {
                            @Override
                            public byte[] serializeAsBytes() {
                                // Clones initially agree. Only the storage serializer diverges.
                                return switch (fault) {
                                    case "encoded-loss" -> live.asQuantity(1).serializeAsBytes();
                                    case "encoded-gain" -> live.asQuantity(64).serializeAsBytes();
                                    case "encoded-model" -> {
                                        var changed = new ItemStack(live);
                                        changed.editMeta(meta -> meta.setCustomModelData(2200080));
                                        yield changed.serializeAsBytes();
                                    }
                                    case "encoded-metadata" ->
                                        new ItemStack(live.getType(), live.getAmount()).serializeAsBytes();
                                    default -> {
                                        var bytes = super.serializeAsBytes();
                                        setAmount(1);
                                        yield bytes;
                                    }
                                };
                            }
                        };
                    case "baseline" ->
                        new ItemStack(live) {
                            @Override
                            public ItemStack clone() {
                                return null;
                            }
                        };
                    default -> throw new AssertionError(fault);
                };
            }
        };
    }

    @Test
    void doctorCannotInterpretMissingMenuAsAnEmptyInventory() throws Exception {
        loadOrdinarySource();
        var original = source.getBlockMenu();
        source.setBlockMenu(null);
        try {
            var result = controller
                    .saveCurrentBlockInventoryAsync(source)
                    .handle((ignored, error) -> error)
                    .get(5, TimeUnit.SECONDS);
            reopenObserver();
            assertOrdinaryRows(location);
            assertNotNull(result);
        } finally {
            source.setBlockMenu(original);
        }
    }

    @Test
    void doctorCanPersistAnEmptiedSlotWhenTheSameMenuRemainsCurrent() throws Exception {
        loadOrdinarySource();
        var menu = source.getBlockMenu();
        menu.replaceExistingItem(8, null, false);
        controller.saveCurrentBlockInventoryAsync(source).get(5, TimeUnit.SECONDS);
        reopenObserver();
        assertEquals(0, count("block_inventory"));
        assertEquals(1, count("block_record"));
        assertEquals(1, count("block_data"));
        assertFalse(menu.isDirty());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"empty", "reused", "reset", "rebuild", "clear", "restore", "reset-during-read", "unchanged"})
    void placedDoctorSaveMustPersistOnlyThePublishedMenu(String change) throws Exception {
        var reads = new AtomicInteger();
        var resetDuringRead = new AtomicBoolean();
        source = new SlimefunBlockData(location, ID) {
            @Override
            public ItemStack[] getMenuContents() {
                reads.incrementAndGet();
                var contents = super.getMenuContents();
                if (resetDuringRead.getAndSet(false)) {
                    // Keep every item and the dirty token identical across the backing swap.
                    getBlockMenu().reset(false);
                    getBlockMenu().toInventory().setContents(contents);
                }
                return contents;
            }
        };
        chunk.addBlockCacheInternal(source, true);
        loadOrdinarySource();
        var published = source.getBlockMenu();
        var backing = published.doctorBackingGeneration();
        var inventory = published.toInventory();
        var updated = published.getItemInSlot(8).clone();
        updated.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("oldaddon", "capacity"), PersistentDataType.LONG, 9_000_000_002L));
        published.replaceExistingItem(8, updated, false);

        // Simulate a swap after the addon edit but before the Doctor asks for a save.
        switch (change) {
            case "reset-during-read" -> resetDuringRead.set(true);
            case "rebuild", "clear" -> {
                published.reset(true);
                assertSame(inventory, published.toInventory());
                // Reset restores the original slot. The rebuilt menu may also start with no output.
                if (change.equals("clear")) inventory.setItem(8, null);
            }
            case "restore" -> {
                published.reset(false);
                published.setInventory(inventory);
                published.replaceExistingItem(8, updated.asQuantity(12), false);
                assertSame(inventory, published.toInventory());
            }
            case "empty" -> source.setBlockMenu(new BlockMenu(published.getPreset(), location));
            case "reused" -> source.setBlockMenu(new BlockMenu(published.getPreset(), location, inventory));
            case "reset" -> {
                published.reset(false);
                assertNotSame(inventory, published.toInventory());
                published.replaceExistingItem(8, updated.asQuantity(12), false);
            }
            default -> {}
        }
        var current = source.getBlockMenu();
        var latest = current.getItemInSlot(8);
        var dirty = current.getUnsavedChanges();
        reads.set(0);
        var failure = controller
                .saveCurrentBlockInventoryAsync(source, published, inventory, backing)
                .handle((ignored, error) -> error)
                .get(5, TimeUnit.SECONDS);
        reopenObserver();
        if (change.equals("unchanged")) {
            assertNull(failure);
            assertFalse(published.isDirty());
            assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(updated));
            return;
        }
        assertOrdinaryRows(location);
        assertNotNull(failure);
        assertEquals(change.equals("reset-during-read") ? 1 : 0, reads.get());
        if (change.equals("reset-during-read")) assertNotSame(inventory, current.toInventory());
        assertEquals(dirty, current.getUnsavedChanges());
        assertEquals(latest, current.getItemInSlot(8));
        switch (change) {
            case "clear" -> assertNull(inventory.getItem(8));
            case "rebuild" -> assertArrayEquals(savedItem, ItemStackDataCodec.serialize(inventory.getItem(8)));
            case "restore" -> assertEquals(updated.asQuantity(12), inventory.getItem(8));
            default -> assertEquals(updated, inventory.getItem(8));
        }
        assertTrue(published.isDirty());

        // A separate save of the current owner still works after the rejected request.
        current.replaceExistingItem(8, updated.asQuantity(11), false);
        controller.saveCurrentBlockInventoryAsync(source).get(5, TimeUnit.SECONDS);
        reopenObserver();
        assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(updated.asQuantity(11)));
        assertFalse(current.isDirty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"reset", "clear", "swap", "restore", "unchanged"})
    void doctorRechecksBackingAfterQueueWait(String change) throws Exception {
        loadOrdinarySource();
        var menu = source.getBlockMenu();
        var inventory = menu.toInventory();
        var staged = menu.getItemInSlot(8).asQuantity(36);
        menu.replaceExistingItem(8, staged, false);
        var release = new CompletableFuture<Void>();
        var barrier = controller.chainInventorySave("block:" + source.getKey(), () -> release);
        CompletableFuture<Void> running;
        try {
            running = controller.saveCurrentBlockInventoryAsync(source, menu, inventory);
            assertFalse(running.isDone());
            switch (change) {
                case "reset" -> menu.reset(false);
                case "clear" -> menu.reset(true);
                case "swap" -> menu.setInventory(new BlockMenu(menu.getPreset(), location).toInventory());
                case "restore" -> {
                    menu.reset(false);
                    menu.setInventory(inventory);
                }
                case "unchanged" -> menu.setInventory(inventory);
                default -> fail(change);
            }
        } finally {
            release.complete(null);
        }
        barrier.get(5, TimeUnit.SECONDS);
        var failure = running.handle((ignored, error) -> error).get(5, TimeUnit.SECONDS);
        reopenObserver();
        if (change.equals("unchanged")) {
            assertNull(failure);
            assertFalse(menu.isDirty());
            assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(staged));
            return;
        }
        assertOrdinaryRows(location);
        assertNotNull(failure);
        assertTrue(menu.isDirty());
        var latest = staged.asQuantity(35);
        menu.replaceExistingItem(8, latest, false);
        controller
                .saveCurrentBlockInventoryAsync(source, menu, menu.toInventory())
                .get(5, TimeUnit.SECONDS);
        reopenObserver();
        assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(latest));
        assertFalse(menu.isDirty());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 35, 37})
    void doctorCannotAcknowledgeResetBackingAfterSubmission(int remaining) throws Exception {
        loadOrdinarySource();
        var menu = source.getBlockMenu();
        var inventory = menu.toInventory();
        var staged = menu.getItemInSlot(8).asQuantity(36);
        menu.replaceExistingItem(8, staged, false);
        var release = new CountDownLatch(1);
        var held = controller.writeExecutor.submit(() -> release.await(10, TimeUnit.SECONDS));
        try {
            var running = controller.saveCurrentBlockInventoryAsync(source, menu, inventory);
            assertFalse(running.isDone());
            menu.reset(false);
            assertNotSame(inventory, menu.toInventory());
            var latest = remaining == 0 ? null : staged.asQuantity(remaining);
            menu.toInventory().setItem(8, latest);
            release.countDown();
            assertTrue(held.get(5, TimeUnit.SECONDS));
            var failure = running.handle((ignored, error) -> error).get(5, TimeUnit.SECONDS);
            assertEquals(staged, ItemStackDataCodec.deserialize(storedBytes("block_inventory")));
            assertEquals(latest, menu.getItemInSlot(8));
            assertNotNull(failure);
            assertTrue(menu.isDirty());
        } finally {
            release.countDown();
        }
        controller.saveCurrentBlockInventoryAsync(source).get(5, TimeUnit.SECONDS);
        reopenObserver();
        if (remaining == 0) {
            assertEquals(0, count("block_inventory"));
        } else {
            // Even a return to the original count must replace the submitted 36.
            assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(staged.asQuantity(remaining)));
        }
        assertFalse(menu.isDirty());
    }

    @Test
    void doctorCannotCreditAReplacementMenuAfterSubmission() throws Exception {
        loadOrdinarySource();
        var original = source.getBlockMenu();
        var staged = original.getItemInSlot(8).clone();
        staged.setAmount(36);
        var replacement = new BlockMenu(original.getPreset(), location);
        var latest = staged.clone();
        latest.setAmount(35);
        replacement.replaceExistingItem(8, latest, false);
        var release = new CountDownLatch(1);
        var held = controller.writeExecutor.submit(() -> release.await(10, TimeUnit.SECONDS));
        try {
            original.replaceExistingItem(8, staged, false);
            var running = controller.saveCurrentBlockInventoryAsync(source);
            assertFalse(running.isDone());
            source.setBlockMenu(replacement);
            release.countDown();
            assertTrue(held.get(5, TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.ExecutionException.class, () -> running.get(5, TimeUnit.SECONDS));
            // Already submitted work cannot be undone. Do not rewind or acknowledge the new menu.
            assertEquals(staged, ItemStackDataCodec.deserialize(storedBytes("block_inventory")));
            assertEquals(latest, replacement.getItemInSlot(8));
            assertTrue(replacement.isDirty());
        } finally {
            release.countDown();
        }
        controller.saveBlockInventoryAsync(source).get(5, TimeUnit.SECONDS);
        reopenObserver();
        assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(latest));
        assertFalse(replacement.isDirty());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 35, 36})
    void doctorCannotCreditAnInFlightSaveAfterAnotherTransfer(int remaining) throws Exception {
        loadOrdinarySource();
        var menu = source.getBlockMenu();
        var staged = menu.getItemInSlot(8).clone();
        staged.setAmount(36);
        var latest = staged.clone();
        latest.setAmount(remaining);
        var release = new CountDownLatch(1);
        var held = controller.writeExecutor.submit(() -> release.await(10, TimeUnit.SECONDS));
        var credited = new AtomicBoolean();
        try {
            menu.replaceExistingItem(8, staged, false);
            var running = controller.saveCurrentBlockInventoryAsync(source).thenRun(() -> credited.set(true));
            assertFalse(running.isDone());
            // A complete withdrawal can be followed by a deposit of even the original amount.
            menu.replaceExistingItem(8, null, false);
            if (remaining > 0) menu.replaceExistingItem(8, latest, false);
            release.countDown();
            assertTrue(held.get(5, TimeUnit.SECONDS));
            var failure = running.handle((ignored, error) -> error).get(5, TimeUnit.SECONDS);
            assertEquals(staged, ItemStackDataCodec.deserialize(storedBytes("block_inventory")));
            assertTrue(menu.isDirty());
            assertEquals(remaining == 0 ? null : latest, menu.getItemInSlot(8));
            assertFalse(credited.get(), "A completed older write cannot verify the current repair");
            assertNotNull(failure);
        } finally {
            release.countDown();
        }

        controller.saveCurrentBlockInventoryAsync(source).get(5, TimeUnit.SECONDS);
        assertFalse(menu.isDirty());
        reopenObserver();
        if (remaining == 0) {
            assertEquals(0, count("block_inventory"));
        } else {
            assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(latest));
        }
        assertFalse(controller.hasObservedWriteFailure());
    }

    @Test
    void queueReceiptAcknowledgesOnlyTheStagedInventoryWhenTheMenuChangesAgain() throws Exception {
        loadOrdinarySource();
        var menu = source.getBlockMenu();
        var staged = menu.getItemInSlot(8).clone();
        staged.setAmount(36);
        var latest = staged.clone();
        latest.setAmount(35);
        var release = new CountDownLatch(1);
        var held = controller.writeExecutor.submit(() -> release.await(10, TimeUnit.SECONDS));
        var completed = BlockDataController.BlockInventoryQueueReceipt.QUEUE_COMPLETED;
        try {
            menu.replaceExistingItem(8, staged);
            var first = controller.saveBlockInventoryQueueReceiptAsync(source);
            assertFalse(first.isDone());
            menu.replaceExistingItem(8, latest);
            assertOrdinaryRows(location);
            release.countDown();
            assertTrue(held.get(5, TimeUnit.SECONDS));
            assertEquals(completed, first.get(5, TimeUnit.SECONDS));
            assertEquals(staged, ItemStackDataCodec.deserialize(storedBytes("block_inventory")));
            assertEquals(latest, menu.getItemInSlot(8));
            assertTrue(menu.isDirty());
        } finally {
            release.countDown();
        }
        assertEquals(
                completed,
                controller.saveBlockInventoryQueueReceiptAsync(source).get(5, TimeUnit.SECONDS));
        assertFalse(menu.isDirty());
        reopenObserver();
        assertOrdinaryRows(location, "existing-mode", ItemStackDataCodec.serialize(latest));
        assertFalse(controller.hasObservedWriteFailure());
    }

    @ParameterizedTest(name = "delayed={0}, exact receipt={1}")
    @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void sameCoordinateReplacementKeepsOnlyNewMetadataAndInventory(boolean delayed, boolean exact) throws Exception {
        loadOrdinarySource();
        controller.setDelayedSavingEnable(delayed);
        Function<SlimefunBlockData, CompletableFuture<?>> save =
                exact ? controller::saveBlockInventoryQueueReceiptAsync : controller::saveBlockInventoryAsync;
        var oldMenu = source.getBlockMenu();
        var replacementItem = oldMenu.getItemInSlot(8).clone();
        replacementItem.setAmount(23);
        var release = new CountDownLatch(1);
        var held = controller.writeExecutor.submit(() -> release.await(10, TimeUnit.SECONDS));
        try {
            // Keep the first write queued and the second one behind its inventory barrier.
            oldMenu.replaceExistingItem(8, new ItemStack(Material.DIAMOND, 12));
            var submitted = save.apply(source);
            oldMenu.replaceExistingItem(8, new ItemStack(Material.EMERALD, 17));
            var deferred = save.apply(source);
            source.setData("retired-only", "old");
            assertFalse(submitted.isDone());
            assertFalse(deferred.isDone());

            controller.removeBlock(location);
            var replacement = controller.createBlock(location, ID);
            replacement.setData("mode", "replacement-mode");
            replacement.getBlockMenu().replaceExistingItem(8, replacementItem);
            var current = save.apply(replacement);
            assertFalse(current.isDone());
            controller.createDelayedSavingLooper(0).run();
            assertOrdinaryRows(location);
            release.countDown();
            assertTrue(held.get(5, TimeUnit.SECONDS));
            assertEquals(
                    exact ? BlockDataController.BlockInventoryQueueReceipt.OWNER_LOST_AT_QUEUE_COMPLETION : null,
                    submitted.get(5, TimeUnit.SECONDS));
            assertEquals(
                    exact ? BlockDataController.BlockInventoryQueueReceipt.SKIPPED_INACTIVE_OWNER : null,
                    deferred.get(5, TimeUnit.SECONDS));
            assertEquals(
                    exact ? BlockDataController.BlockInventoryQueueReceipt.QUEUE_COMPLETED : null,
                    current.get(5, TimeUnit.SECONDS));

            // A stale public save can complete normally, but must leave the new inventory alone.
            controller.saveBlockInventoryAsync(source).get(5, TimeUnit.SECONDS);
            assertSame(replacement, controller.getBlockDataFromCache(location));
            assertEquals(replacementItem, replacement.getBlockMenu().getItemInSlot(8));
            assertFalse(replacement.getBlockMenu().isDirty());
        } finally {
            release.countDown();
        }
        controller.writeExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
        assertEquals(0, controller.getPendingWriteTaskCount());
        assertFalse(controller.hasObservedWriteFailure());
        reopenObserver();
        assertOrdinaryRows(location, "replacement-mode", ItemStackDataCodec.serialize(replacementItem));
    }

    private void assertOrdinaryMoveRetry(boolean serial) throws Exception {
        loadOrdinarySource();
        var menu = source.getBlockMenu();
        var inventory = menu.getInventory();

        // The controller remains live. Its actual scoped submit must encounter a terminated JDK executor.
        var closed = serial ? Executors.newSingleThreadExecutor() : controller.writeExecutor;
        if (serial) controller.serialWriteExecutor = closed;
        closed.shutdownNow();
        assertTrue(closed.awaitTermination(5, TimeUnit.SECONDS));
        var target = location.clone().add(32, 0, 0);
        var scope = new LocationKey(DataScope.NONE, location);
        assertThrows(RejectedExecutionException.class, () -> controller.move(source, target));
        assertTrue(controller.hasObservedWriteFailure());
        assertFalse(controller.wasLastShutdownClean());
        assertEquals(0, controller.getPendingWriteTaskCount());
        controller.getCurrentWriteCompletion(scope).get(5, TimeUnit.SECONDS);
        assertEquals(0, adapter.relocations.get());
        assertOrdinaryRows(location);
        assertSame(source, controller.getBlockDataFromCache(location));
        assertNull(controller.getBlockDataFromCache(target));
        assertFalse(source.isInventoryPersistenceRetired());
        assertSame(menu, source.getBlockMenu());
        assertFalse(menu.locked());
        assertEquals(37, menu.getItemInSlot(8).getAmount());

        // Replace only the failed executor. A rejected queue left in the registry would strand this retry.
        var writer = Executors.newSingleThreadExecutor();
        var releaseWriter = new CountDownLatch(1);
        try {
            if (serial) controller.serialWriteExecutor = writer;
            else controller.writeExecutor = writer;
            // Hold the only writer so the cache boundary and the SQL commit can be observed separately.
            var held = writer.submit(() -> releaseWriter.await(10, TimeUnit.SECONDS));
            controller.move(source, target);
            assertFalse(held.isDone());
            assertNull(controller.getBlockDataFromCache(location));
            assertSame(
                    inventory,
                    controller.getBlockDataFromCache(target).getBlockMenu().getInventory());
            assertEquals(0, adapter.relocations.get());
            assertOrdinaryRows(location);
            releaseWriter.countDown();
            assertTrue(held.get(5, TimeUnit.SECONDS));
            writer.submit(() -> {}).get(10, TimeUnit.SECONDS);
        } finally {
            releaseWriter.countDown();
            writer.shutdownNow();
            assertTrue(writer.awaitTermination(5, TimeUnit.SECONDS));
        }

        assertEquals(0, controller.getPendingWriteTaskCount());
        assertEquals(1, adapter.relocations.get());
        assertNull(controller.getBlockDataFromCache(location));
        var moved = controller.getBlockDataFromCache(target);
        assertNotNull(moved);
        assertSame(inventory, moved.getBlockMenu().getInventory());
        assertEquals(37, moved.getBlockMenu().getItemInSlot(8).getAmount());
        assertEquals(
                StoredInventoryReaderTest.item().getItemMeta(),
                moved.getBlockMenu().getItemInSlot(8).getItemMeta());
        assertEquals("existing-mode", moved.getData("mode"));
        assertTrue(source.isInventoryPersistenceRetired());
        assertFalse(moved.isInventoryPersistenceRetired());
        reopenObserver();
        assertOrdinaryRows(target);
    }

    private void reopenObserver() throws SQLException {
        String jdbc = observer.getMetaData().getURL();
        observer.close();
        observer = DriverManager.getConnection(jdbc);
    }

    private void assertOrdinaryRows(Location owner) throws SQLException {
        assertOrdinaryRows(owner, "existing-mode", savedItem);
    }

    private void assertOrdinaryRows(Location owner, String expectedMode, byte[] expectedItem) throws SQLException {
        assertEquals(1, count("block_record"));
        assertEquals(1, count("block_data"));
        assertEquals(1, count("block_inventory"));
        assertEquals(0, count("universal_record"));
        try (var statement = observer.createStatement();
                var rows =
                        statement.executeQuery("SELECT b.loc,b.chunk,b.sf_id,d.data_key,d.data_val,i.i_slot,i.i_item "
                                + "FROM block_record b JOIN block_data d ON d.loc=b.loc "
                                + "JOIN block_inventory i ON i.loc=b.loc")) {
            assertTrue(rows.next());
            assertEquals(LocationUtils.getLocKey(owner), rows.getString(1));
            assertEquals(LocationUtils.getChunkKey(owner), rows.getString(2));
            assertEquals(ID, rows.getString(3));
            assertEquals("mode", rows.getString(4));
            assertEquals(DataUtils.blockDataBase64(expectedMode), rows.getString(5));
            assertEquals(8, rows.getInt(6));
            assertArrayEquals(expectedItem, rows.getBytes(7));
            assertFalse(rows.next());
        }
        try (var statement = observer.createStatement();
                var rows = statement.executeQuery("PRAGMA foreign_key_check")) {
            assertFalse(rows.next());
        }
    }

    @Test
    void ordinarySourceRecordWritesCannotCompactAwayTheQueuedMigration() throws Exception {
        var writerPaused = new java.util.concurrent.CountDownLatch(1);
        var releaseWriter = new java.util.concurrent.CountDownLatch(1);
        controller.writeExecutor.submit(() -> {
            writerPaused.countDown();
            try {
                if (!releaseWriter.await(10, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Test did not release the writer");
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(failure);
            }
        });
        assertTrue(writerPaused.await(10, java.util.concurrent.TimeUnit.SECONDS));
        var plan = new BlockStorageMigration(
                source.getKey(),
                chunk.getKey(),
                ID,
                UUID.randomUUID(),
                DataUtils.blockDataBase64(source.getKey()),
                Map.of("mode", DataUtils.blockDataBase64("existing-mode")),
                Map.of(8, savedItem));
        try {
            var migration = controller.persistUniversalMigration(plan);
            var ordinary = new RecordKey(DataScope.BLOCK_RECORD);
            ordinary.addCondition(
                    com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey.LOCATION, source.getKey());
            var normalWrite = controller.scheduleWriteTaskWithCompletion(
                    new LocationKey(DataScope.NONE, source.getKey()), ordinary, () -> {}, true);
            releaseWriter.countDown();
            migration.get(10, java.util.concurrent.TimeUnit.SECONDS);
            normalWrite.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, adapter.attempts.size());
            assertEquals(0, count("block_record"));
            assertEquals(1, count("universal_record"));
            assertArrayEquals(savedItem, storedBytes("universal_inventory"));
        } finally {
            releaseWriter.countDown();
        }
    }

    @Test
    void oldAdapterWithoutAtomicSupportRefusesMigrationRatherThanFallingBackToUnsafeWrites() throws Exception {
        IDataSourceAdapter<Void> olderAdapter = new IDataSourceAdapter<>() {
            public void prepare(Void unused) {}

            public void initStorage(DataType type) {}

            public void shutdown() {}

            public void setData(RecordKey key, RecordSet record) {
                fail("No best-effort migration writes allowed");
            }

            public List<RecordSet> getData(RecordKey key, boolean distinct) {
                return adapter.getData(key, distinct);
            }

            public void deleteData(RecordKey key) {
                fail("No best-effort source deletion allowed");
            }

            public void patch() {}
        };
        field(ADataController.class, "dataAdapter").set(controller, olderAdapter);
        assertThrows(IllegalStateException.class, () -> controller.loadBlockData(source));
        assertEquals(1, count("block_record"));
        assertEquals(0, count("universal_record"));
        assertSame(source, chunk.getBlockCacheInternal(source.getKey()));
        assertArrayEquals(savedItem, storedBytes("block_inventory"));
        assertTrue(controller.getAllLoadedUniversalData().isEmpty());
    }

    private void assertRecovered() throws Exception {
        assertEquals(0, count("block_record"));
        assertEquals(0, count("block_data"));
        assertEquals(0, count("block_inventory"));
        assertEquals(1, count("universal_record"));
        assertArrayEquals(savedItem, storedBytes("universal_inventory"));
        assertEquals(1, controller.getAllLoadedUniversalData().size());
        var data = controller.getAllLoadedUniversalData().iterator().next();
        assertTrue(data.isDataLoaded());
        assertEquals(ID, data.getSfId());
        assertEquals(37, data.getMenuContents()[8].getAmount());
        assertEquals(StoredInventoryReaderTest.item().getItemMeta(), data.getMenuContents()[8].getItemMeta());
        assertEquals(
                LocationUtils.getLocKey(location),
                InventoryRecoveryLocations.canonicalLocationKey(data.getData("location")));
        assertFalse(controller.isInventoryMutationBlocked(location));
        assertNull(chunk.getBlockCacheInternal(source.getKey()));
    }

    private void insertSource() throws SQLException {
        try (var statement = observer.prepareStatement("INSERT INTO block_record (loc,chunk,sf_id) VALUES (?,?,?)")) {
            statement.setString(1, source.getKey());
            statement.setString(2, chunk.getKey());
            statement.setString(3, ID);
            statement.executeUpdate();
        }
        try (var statement =
                observer.prepareStatement("INSERT INTO block_data (loc,data_key,data_val) VALUES (?,?,?)")) {
            statement.setString(1, source.getKey());
            statement.setString(2, "mode");
            statement.setString(3, DataUtils.blockDataBase64("existing-mode"));
            statement.executeUpdate();
        }
        try (var statement =
                observer.prepareStatement("INSERT INTO block_inventory (loc,i_slot,i_item) VALUES (?,?,?)")) {
            statement.setString(1, source.getKey());
            statement.setInt(2, 8);
            statement.setBytes(3, savedItem);
            statement.executeUpdate();
        }
    }

    private int count(String table) throws SQLException {
        try (var statement = observer.createStatement();
                var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    private int countUnchecked(String table) {
        try {
            return count(table);
        } catch (SQLException failure) {
            throw new AssertionError(failure);
        }
    }

    private byte[] storedBytes(String table) throws SQLException {
        try (var statement = observer.createStatement();
                var rows = statement.executeQuery("SELECT i_item FROM " + table + " WHERE i_slot=8")) {
            assertTrue(rows.next());
            return rows.getBytes(1);
        }
    }

    private static Field field(Class<?> type, String name) throws Exception {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static final class TestController extends BlockDataController {
        private final ArrayDeque<Runnable> reads = new ArrayDeque<>();
        private final ArrayDeque<Runnable> callbacks = new ArrayDeque<>();
        private final List<Boolean> callbackThreadChoices = new ArrayList<>();
        private boolean allowExplicitUniversalDeletion;

        private TestController() {
            writeExecutor = Executors.newSingleThreadExecutor();
        }

        @Override
        protected void scheduleReadTask(Runnable read) {
            checkDestroy();
            reads.addLast(read);
        }

        @Override
        protected <T> void invokeCallback(IAsyncReadCallback<T> callback, T result) {
            if (callback != null) {
                // Control only dispatch timing; production wraps the callback and resolves its owner.
                callbackThreadChoices.add(callback.runOnMainThread());
                callbacks.addLast(result == null ? callback::onResultNotFound : () -> callback.onResult(result));
            }
        }

        @Override
        protected void deleteData(RecordKey key) {
            if (allowExplicitUniversalDeletion && key.getScope() == DataScope.UNIVERSAL_RECORD) {
                super.deleteData(key);
                return;
            }
            fail("Migration must not schedule an extra source deletion after commit");
        }
    }

    private static final class RecordedCallback<T> implements IAsyncReadCallback<T> {
        private final List<T> results = new ArrayList<>();
        private int notFound;

        @Override
        public void onResult(T result) {
            results.add(result);
        }

        @Override
        public void onResultNotFound() {
            notFound++;
        }
    }

    private static final class TestAdapter extends SqliteAdapter {
        private final List<BlockStorageMigration> attempts = new ArrayList<>();
        private final AtomicInteger relocations = new AtomicInteger();
        private Consumer<BlockStorageMigration> before, after;
        private int reads;

        @Override
        public List<RecordSet> getData(RecordKey key, boolean distinct) {
            reads++;
            return super.getData(key, distinct);
        }

        @Override
        protected void relocateBlockRecord(String table, RecordKey key, RecordSet item) {
            relocations.incrementAndGet();
            super.relocateBlockRecord(table, key, item);
        }

        @Override
        public void migrateBlockToUniversal(BlockStorageMigration plan) {
            attempts.add(plan);
            if (before != null) before.accept(plan);
            super.migrateBlockToUniversal(plan);
            if (after != null) after.accept(plan);
        }
    }

    private static final class UniversalItem extends SlimefunItem implements UniversalBlock {
        private UniversalItem() {
            super(
                    new ItemGroup(
                            new NamespacedKey("slimefun", "atomic_migration_test"), new ItemStack(Material.CHEST)),
                    new SlimefunItemStack(ID, Material.CHEST, "Existing machine"),
                    RecipeType.ENHANCED_CRAFTING_TABLE,
                    new ItemStack[9]);
        }
    }

    private static final class Preset extends UniversalMenuPreset {
        private final AtomicBoolean fail;

        private Preset(AtomicBoolean fail) {
            super(ID, "Existing machine");
            this.fail = fail;
        }

        @Override
        public void init() {
            setSize(9);
        }

        @Override
        public boolean canOpen(Block block, Player player) {
            return true;
        }

        @Override
        public int[] getSlotsAccessedByItemTransport(ItemTransportFlow flow) {
            return new int[] {8};
        }

        @Override
        public void newInstance(UniversalMenu menu, Block block) {
            if (fail.get()) throw new IllegalStateException("injected menu activation failure after commit");
        }
    }
}
