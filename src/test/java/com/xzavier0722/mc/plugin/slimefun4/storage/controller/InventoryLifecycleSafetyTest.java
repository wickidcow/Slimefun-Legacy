package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.*;

import city.norain.slimefun4.api.menu.UniversalMenu;
import city.norain.slimefun4.api.menu.UniversalMenuPreset;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlCondition;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite.SqliteAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlite.SqliteConfig;
import com.xzavier0722.mc.plugin.slimefun4.storage.callback.IAsyncReadCallback;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.BlockStorageMigration;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.ScopeKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.DelayedTask;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.DataUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.ItemStackDataCodec;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.networks.NetworkManager;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.listeners.BlockListener;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Predicate;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

/** Real controller/cache/event code with SQLite-backed fixture reads and intercepted write submissions. */
class InventoryLifecycleSafetyTest {
    private static final byte[] BAD = {'S', 'F', '2', 0};
    private ServerMock server;
    private InventoryReadTestPlugin fixture;
    private RecordingController controller;
    private Store store;
    private Map<Class<? extends ADataController>, Object> holders;
    private Map<Class<? extends ADataController>, Object> previousHolders;
    private Location location;
    private SlimefunChunkData chunk;
    private SlimefunBlockData data;
    private HeldReadExecutor callbackTasks;
    private final AtomicInteger successfulLoadCallbacks = new AtomicInteger();
    private final AtomicInteger missingLoadCallbacks = new AtomicInteger();

    @TempDir
    Path directory;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        server = MockBukkit.mock();
        server.addSimpleWorld("old_world");
        server.addSimpleWorld("unrelated_world");
        fixture = new InventoryReadTestPlugin(server);
        // The retained test constructor does not invoke onUnitTestStart.
        // Use its real, empty network service so bulk cleanup is exercised.
        field(Slimefun.class, "networkManager").set(Slimefun.instance(), new NetworkManager(200));
        new BlockPreset();
        new UniversalPreset();
        store = new Store(directory.resolve("legacy.db"));
        controller = new RecordingController(store);
        holders = (Map<Class<? extends ADataController>, Object>)
                field(ControllerHolder.class, "holders").get(null);
        previousHolders = new HashMap<>(holders);
        holders.remove(BlockDataController.class);
        ControllerHolder.createController(BlockDataController.class, StorageType.SQLITE);
        var holder = holders.get(BlockDataController.class);
        ((Map<StorageType, ADataController>)
                        field(ControllerHolder.class, "controllers").get(holder))
                .put(StorageType.SQLITE, controller);
        field(Slimefun.getDatabaseManager().getClass(), "blockDataStorageType")
                .set(Slimefun.getDatabaseManager(), StorageType.SQLITE);
        field(BlockDataController.class, "chunkDataLoadMode").set(controller, ChunkDataLoadMode.LOAD_WITH_CHUNK);
        location = new Location(server.getWorld("old_world"), 10, 64, -20);
        location.getBlock().setType(Material.STONE);
        chunk = new SlimefunChunkData(location.getChunk());
        chunk.setIsDataLoaded(true);
        data = new SlimefunBlockData(location, "LIFECYCLE_BLOCK");
        chunk.addBlockCacheInternal(data, true);
        ((Map<String, SlimefunChunkData>)
                        field(BlockDataController.class, "loadedChunk").get(controller))
                .put(chunk.getKey(), chunk);
    }

    @AfterEach
    void tearDown() throws Exception {
        try {
            if (store != null) store.close();
            if (holders != null && previousHolders != null) {
                holders.clear();
                holders.putAll(previousHolders);
            }
            if (fixture != null) fixture.close();
        } finally {
            MockBukkit.unmock();
        }
    }

    @ParameterizedTest
    @CsvSource({"chunk,BLOCK_RECORD", "chunk,CHUNK_DATA", "world,BLOCK_RECORD", "world,CHUNK_DATA"})
    void unsupportedLiteralSelectionPreservesOwnersAndPendingMetadata(String scope, DataScope rejectedScope) {
        controller.setDelayedSavingEnable(true);
        chunk.setData("generation", "cached");
        controller.rejectValidationScope = rejectedScope;

        assertThrows(UnsupportedOperationException.class, () -> removeChunkMetadataScope(scope));

        assertSame(chunk, controller.getChunkDataFromCache(location.getChunk()));
        assertSame(data, controller.getBlockDataFromCache(location));
        assertFalse(chunk.isPersistenceRetired());
        assertFalse(data.isInventoryPersistenceRetired());
        assertEquals("cached", chunk.getData("generation"));
        assertEquals(1, controller.getPendingDelayedWriteTaskCount());
        assertTrue(controller.directDeletes.isEmpty());
        assertTrue(controller.metadataSubmissions.isEmpty());
    }

    @Test
    void unsupportedChunkMetadataSelectionDoesNotRegisterADelayedTask() {
        controller.setDelayedSavingEnable(true);
        controller.rejectValidationScope = DataScope.CHUNK_DATA;

        assertThrows(UnsupportedOperationException.class, () -> chunk.setData("generation", "retained"));

        assertEquals(0, controller.getPendingDelayedWriteTaskCount());
        assertTrue(controller.metadataSubmissions.isEmpty());
        assertEquals("retained", chunk.getData("generation"));
        assertFalse(chunk.isPersistenceRetired());
    }

    @Test
    void tickerChunkKeyFastPathPreservesCacheIdentityAndChunkIsolation() {
        String chunkKey = LocationUtils.getChunkKey(location);
        assertSame(data, controller.getBlockDataFromCache(location));
        assertSame(data, controller.getBlockDataFromCache(location, chunkKey));
        assertSame(data, StorageCacheUtils.getBlock(location, chunkKey));
        String blockKey = LocationUtils.getLocKey(location);
        assertSame(data, controller.getBlockDataFromCacheByKeys(chunkKey, blockKey));
        assertSame(data, StorageCacheUtils.getBlockFromCacheKeys(chunkKey, blockKey));
        assertNull(controller.getBlockDataFromCacheByKeys("other_world;0:-2", blockKey));

        // This fixture uses a negative chunk Z; the optimized key must follow
        // exactly the same Minecraft floor-division semantics as the old path.
        Location emptySlot = location.clone().add(1, 0, 0);
        assertNull(controller.getBlockDataFromCache(emptySlot, chunkKey));
        Location anotherChunk = location.clone().add(32, 0, 0);
        String otherKey = LocationUtils.getChunkKey(anotherChunk);
        assertNull(controller.getBlockDataFromCache(anotherChunk, otherKey));
        assertNull(controller.getBlockDataFromCache(location, otherKey));
        assertSame(data, controller.getBlockDataFromCache(location, chunkKey));
    }

    @Test
    void blockMetadataWriteDeleteAndRewriteUseOneStableLocationQueueKey() {
        data.setIsDataLoaded(true);
        data.setData("energy-charge", "first");
        data.removeData("energy-charge");
        data.setData("energy-charge", "last");

        var submissions = controller.metadataSubmissions;
        assertEquals(3, submissions.size());
        assertEquals(
                List.of(false, true, false),
                submissions.stream().map(MetadataSubmission::deletion).toList());
        var expectedScope = new LocationKey(DataScope.NONE, location);
        var key = submissions.getFirst().key();
        assertEquals(java.util.Set.of(FieldKey.DATA_VALUE), key.getFields());
        for (var submission : submissions) {
            assertEquals(expectedScope, submission.scope());
            assertTrue(submission.forceScope());
            assertEquals(key, submission.key());
            assertEquals(key.hashCode(), submission.key().hashCode());
        }
        assertEquals("last", data.getData("energy-charge"));
    }

    @Test
    void delayedBlockMetadataKeyRemainsStableAcrossFlushAndSubsequentRemoval() {
        data.setIsDataLoaded(true);
        controller.setDelayedSavingEnable(true);
        var looper = controller.createDelayedSavingLooper(0);
        data.setData("energy-charge", "first");
        assertEquals(1, controller.getPendingDelayedWriteTaskCount());
        looper.run();
        assertEquals(0, controller.getPendingDelayedWriteTaskCount());

        data.removeData("energy-charge");
        data.setData("energy-charge", "last");
        assertEquals(1, controller.getPendingDelayedWriteTaskCount());
        looper.run();
        assertEquals(0, controller.getPendingDelayedWriteTaskCount());

        assertEquals(2, controller.metadataSubmissions.size());
        var first = controller.metadataSubmissions.getFirst();
        var last = controller.metadataSubmissions.getLast();
        assertEquals(first.key(), last.key());
        assertEquals(first.key().hashCode(), last.key().hashCode());
        assertFalse(last.deletion());
        assertTrue(last.forceScope());
        assertEquals("last", data.getData("energy-charge"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void retiredMetadataSnapshotCannotSubmitOrReplaceNewGenerationTask() throws Exception {
        data.setIsDataLoaded(true);
        controller.setDelayedSavingEnable(true);
        data.setData("generation", "old");
        var delayed = (Map<LinkedKey, DelayedTask>)
                field(BlockDataController.class, "delayedWriteTasks").get(controller);
        assertEquals(1, delayed.size());
        var capturedOldTask = delayed.values().iterator().next();

        controller.removeBlock(location);
        assertTrue(data.isInventoryPersistenceRetired());
        assertTrue(delayed.isEmpty());
        var replacement = controller.createBlock(location, "LIFECYCLE_BLOCK");
        replacement.setData("generation", "replacement");
        var replacementTask = delayed.values().iterator().next();

        // Model a looper snapshot taken before removal, then a stale caller
        // attempting both metadata set and delete after the new task is registered.
        assertTrue(capturedOldTask.runNow());
        data.setData("generation", "stale");
        data.removeData("generation");
        assertTrue(controller.metadataSubmissions.isEmpty());
        assertEquals(1, delayed.size());
        assertSame(replacementTask, delayed.values().iterator().next());

        controller.createDelayedSavingLooper(0).run();
        assertEquals(0, controller.getPendingDelayedWriteTaskCount());
        assertEquals(1, controller.metadataSubmissions.size());
        assertFalse(controller.metadataSubmissions.getFirst().deletion());
        var lastWrite = controller.writes.getLast();
        assertEquals("replacement", DataUtils.blockDataDebase64(lastWrite.getString(FieldKey.DATA_VALUE)));
    }

    @Test
    void immediateMetadataWritesFromRemovedContainerDoNotReachReplacement() {
        data.setIsDataLoaded(true);
        data.setData("generation", "old");
        controller.removeBlock(location);
        var replacement = controller.createBlock(location, "LIFECYCLE_BLOCK");
        replacement.setData("generation", "replacement");

        data.setData("generation", "stale");
        data.removeData("generation");

        assertEquals(2, controller.metadataSubmissions.size());
        assertEquals("replacement", replacement.getData("generation"));
        assertEquals(
                "replacement",
                DataUtils.blockDataDebase64(controller.writes.getLast().getString(FieldKey.DATA_VALUE)));
    }

    @ParameterizedTest
    @EnumSource(
            value = DataScope.class,
            names = {"UNIVERSAL_DATA", "CHUNK_DATA"})
    void otherMetadataSetDeleteAndRewriteUseStableQueueIdentity(DataScope scope) {
        var owner = metadataOwner(scope);
        owner.setData("custom-metadata", "first");
        owner.removeData("custom-metadata");
        owner.setData("custom-metadata", "last");

        assertMetadataSubmissions(scope, owner, List.of(false, true, false));
        assertEquals("last", owner.getData("custom-metadata"));
        assertEquals(
                "last", DataUtils.blockDataDebase64(controller.writes.getLast().getString(FieldKey.DATA_VALUE)));
    }

    @ParameterizedTest
    @EnumSource(
            value = DataScope.class,
            names = {"UNIVERSAL_DATA", "CHUNK_DATA"})
    void otherDelayedMetadataRetiresEachFlushAndKeepsLatestMutation(DataScope scope) {
        var owner = metadataOwner(scope);
        controller.setDelayedSavingEnable(true);
        var looper = controller.createDelayedSavingLooper(0);

        owner.setData("custom-metadata", "first");
        assertEquals(1, controller.getPendingDelayedWriteTaskCount());
        looper.run();
        assertEquals(0, controller.getPendingDelayedWriteTaskCount());

        owner.removeData("custom-metadata");
        assertEquals(1, controller.getPendingDelayedWriteTaskCount());
        looper.run();
        assertEquals(0, controller.getPendingDelayedWriteTaskCount());

        owner.setData("custom-metadata", "obsolete");
        owner.removeData("custom-metadata");
        owner.setData("custom-metadata", "last");
        assertEquals(1, controller.getPendingDelayedWriteTaskCount());
        looper.run();
        assertEquals(0, controller.getPendingDelayedWriteTaskCount());

        assertMetadataSubmissions(scope, owner, List.of(false, true, false));
        assertEquals("last", owner.getData("custom-metadata"));
        assertEquals(
                "last", DataUtils.blockDataDebase64(controller.writes.getLast().getString(FieldKey.DATA_VALUE)));
    }

    private ADataContainer metadataOwner(DataScope scope) {
        if (scope == DataScope.UNIVERSAL_DATA) {
            var owner = new SlimefunUniversalData(UUID.randomUUID(), "LIFECYCLE_UNIVERSAL");
            owner.setIsDataLoaded(true);
            return owner;
        }
        assertEquals(DataScope.CHUNK_DATA, scope);
        return chunk;
    }

    @ParameterizedTest
    @ValueSource(strings = {"chunk", "partial-chunk", "world"})
    @SuppressWarnings("unchecked")
    void capturedChunkMetadataCannotResurrectAfterBulkRemoval(String scope) throws Exception {
        controller.setDelayedSavingEnable(true);
        chunk.setData("generation", "old");
        var delayed = (Map<LinkedKey, DelayedTask>)
                field(BlockDataController.class, "delayedWriteTasks").get(controller);
        var capturedOldTask = delayed.values().iterator().next();

        removeChunkMetadataScope(scope);

        // The looper may already hold this task after the owner's index was cleared.
        assertTrue(capturedOldTask.runNow());
        assertTrue(controller.metadataSubmissions.isEmpty(), "Removed chunk metadata must not be resubmitted");
        assertTrue(delayed.isEmpty());
        assertNull(controller.getChunkDataFromCache(location));
    }

    @ParameterizedTest
    @ValueSource(strings = {"chunk", "partial-chunk", "world"})
    @SuppressWarnings("unchecked")
    void retiredChunkMetadataCannotReplaceNewGenerationTask(String scope) throws Exception {
        controller.setDelayedSavingEnable(true);
        chunk.setData("generation", "old");
        var delayed = (Map<LinkedKey, DelayedTask>)
                field(BlockDataController.class, "delayedWriteTasks").get(controller);
        var capturedOldTask = delayed.values().iterator().next();

        removeChunkMetadataScope(scope);
        var replacement = replacementChunk();
        replacement.setData("generation", "replacement");
        assertEquals(1, delayed.size());
        var replacementTask = delayed.values().iterator().next();
        assertNotSame(capturedOldTask, replacementTask);

        assertTrue(capturedOldTask.runNow());
        // An old loader finishing must not revive this owner's write permission.
        chunk.setIsDataLoaded(true);
        chunk.setData("generation", "stale");
        chunk.removeData("generation");
        assertTrue(controller.metadataSubmissions.isEmpty());
        assertEquals(1, delayed.size());
        assertSame(replacementTask, delayed.values().iterator().next());

        controller.createDelayedSavingLooper(0).run();
        assertEquals(0, controller.getPendingDelayedWriteTaskCount());
        assertEquals(1, controller.metadataSubmissions.size());
        assertFalse(controller.metadataSubmissions.getFirst().deletion());
        assertEquals("replacement", replacement.getData("generation"));
        assertEquals(
                "replacement",
                DataUtils.blockDataDebase64(controller.writes.getLast().getString(FieldKey.DATA_VALUE)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"chunk", "partial-chunk", "world"})
    void retiredChunkImmediateMetadataCannotReachReplacement(String scope) {
        chunk.setData("generation", "old");
        removeChunkMetadataScope(scope);
        var replacement = replacementChunk();
        replacement.setData("generation", "replacement");

        chunk.setIsDataLoaded(true);
        chunk.setData("generation", "stale");
        chunk.removeData("generation");

        assertEquals(2, controller.metadataSubmissions.size());
        assertEquals("replacement", replacement.getData("generation"));
        assertEquals(
                "replacement",
                DataUtils.blockDataDebase64(controller.writes.getLast().getString(FieldKey.DATA_VALUE)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"chunk", "partial-chunk", "world"})
    @SuppressWarnings("unchecked")
    void chunkMetadataRetirementPreservesUnrelatedOwnerTasks(String scope) throws Exception {
        var unrelated = new SlimefunChunkData(server.getWorld("unrelated_world").getChunkAt(0, 0));
        unrelated.setIsDataLoaded(true);
        ((Map<String, SlimefunChunkData>)
                        field(BlockDataController.class, "loadedChunk").get(controller))
                .put(unrelated.getKey(), unrelated);
        controller.setDelayedSavingEnable(true);
        chunk.setData("generation", "old");
        unrelated.setData("generation", "unrelated");
        assertEquals(2, controller.getPendingDelayedWriteTaskCount());

        removeChunkMetadataScope(scope);

        assertEquals(1, controller.getPendingDelayedWriteTaskCount());
        assertSame(unrelated, controller.getChunkDataFromCache(unrelated.getChunk()));
        controller.createDelayedSavingLooper(0).run();
        assertEquals(0, controller.getPendingDelayedWriteTaskCount());
        assertEquals(1, controller.metadataSubmissions.size());
        assertEquals("unrelated", unrelated.getData("generation"));
        assertEquals(
                "unrelated",
                DataUtils.blockDataDebase64(controller.writes.getLast().getString(FieldKey.DATA_VALUE)));
    }

    private void removeChunkMetadataScope(String scope) {
        if ("world".equals(scope)) {
            controller.removeAllDataInWorld(location.getWorld());
        } else {
            if ("partial-chunk".equals(scope)) {
                chunk.setIsDataLoaded(false);
            }
            controller.removeAllDataInChunk(location.getChunk());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"chunk", "partial-chunk", "world"})
    void retainedRemovedChunkCannotCreateNewParentRecords(String scope) {
        removeChunkMetadataScope(scope);
        var replacement = replacementChunk();
        Location empty = location.clone().add(1, 0, 0);
        var initializers = new AtomicInteger();
        ((BlockPreset) BlockMenuPreset.getPreset("LIFECYCLE_BLOCK")).onInitialize = initializers::incrementAndGet;
        int parentWrites = controller.blockRecordSubmissions.size();

        assertThrows(IllegalStateException.class, () -> chunk.createBlockData(empty, "LIFECYCLE_BLOCK"));

        assertEquals(parentWrites, controller.blockRecordSubmissions.size());
        assertEquals(0, initializers.get());
        assertNull(chunk.getBlockCacheInternal(LocationUtils.getLocKey(empty)));
        assertNull(replacement.getBlockCacheInternal(LocationUtils.getLocKey(empty)));
        assertSame(replacement, controller.getChunkDataFromCache(location));
    }

    @ParameterizedTest
    @ValueSource(strings = {"chunk", "partial-chunk", "world"})
    void retainedRemovedChunkCannotDeleteReplacementParent(String scope) {
        removeChunkMetadataScope(scope);
        var replacement = replacementChunk();
        var liveBlock = controller.getBlockDataFromCache(location);
        int deletes = controller.deleted.size();

        assertThrows(IllegalStateException.class, () -> chunk.removeBlockData(location));

        assertEquals(deletes, controller.deleted.size());
        assertSame(liveBlock, controller.getBlockDataFromCache(location));
        assertSame(replacement, controller.getChunkDataFromCache(location));
    }

    @ParameterizedTest
    @ValueSource(strings = {"chunk", "partial-chunk", "world"})
    void replacementChunkRetainsDirectCreateAndRemoveBehavior(String scope) {
        removeChunkMetadataScope(scope);
        var replacement = replacementChunk();
        Location empty = location.clone().add(1, 0, 0);
        int parentWrites = controller.blockRecordSubmissions.size();
        int deletes = controller.deleted.size();

        var created = replacement.createBlockData(empty, "LIFECYCLE_BLOCK");

        assertEquals(parentWrites + 1, controller.blockRecordSubmissions.size());
        assertSame(created, controller.getBlockDataFromCache(empty));
        assertSame(created, replacement.removeBlockData(empty));
        assertEquals(deletes + 1, controller.deleted.size());
        assertNull(controller.getBlockDataFromCache(empty));
        assertSame(replacement, controller.getChunkDataFromCache(location));
    }

    @Test
    void unregisteredChunkCannotMutateRegisteredOwners() {
        var unregistered = new SlimefunChunkData(location.getChunk());
        unregistered.setIsDataLoaded(true);
        Location empty = location.clone().add(1, 0, 0);
        int parentWrites = controller.blockRecordSubmissions.size();
        int deletes = controller.deleted.size();

        assertThrows(IllegalStateException.class, () -> unregistered.createBlockData(empty, "LIFECYCLE_BLOCK"));
        assertThrows(IllegalStateException.class, () -> unregistered.removeBlockData(location));

        assertEquals(parentWrites, controller.blockRecordSubmissions.size());
        assertEquals(deletes, controller.deleted.size());
        assertNull(unregistered.getBlockCacheInternal(LocationUtils.getLocKey(empty)));
        assertSame(data, controller.getBlockDataFromCache(location));
        assertSame(chunk, controller.getChunkDataFromCache(location));
    }

    @ParameterizedTest
    @CsvSource({"x,false", "x,true", "z,false", "z,true", "world,false", "world,true"})
    @SuppressWarnings("unchecked")
    void currentChunkCannotMutateForeignLocation(String scope, boolean partial) throws Exception {
        Location foreign = location.clone();
        switch (scope) {
            case "x" -> foreign.add(16, 0, 0);
            case "z" -> foreign.add(0, 0, 16);
            case "world" -> foreign.setWorld(server.getWorld("unrelated_world"));
            default -> throw new IllegalArgumentException(scope);
        }
        var foreignOwner = new SlimefunChunkData(foreign.getChunk());
        foreignOwner.setIsDataLoaded(true);
        var foreignData = new SlimefunBlockData(foreign, "LIFECYCLE_BLOCK");
        foreignOwner.addBlockCacheInternal(foreignData, true);
        ((Map<String, SlimefunChunkData>)
                        field(BlockDataController.class, "loadedChunk").get(controller))
                .put(foreignOwner.getKey(), foreignOwner);
        Location empty = foreign.clone().add(1, 0, 0);
        chunk.setIsDataLoaded(!partial);
        int parentWrites = controller.blockRecordSubmissions.size();
        int deletes = controller.deleted.size();

        assertThrows(IllegalArgumentException.class, () -> chunk.createBlockData(empty, "LIFECYCLE_BLOCK"));
        assertThrows(IllegalArgumentException.class, () -> chunk.removeBlockData(foreign));

        assertEquals(parentWrites, controller.blockRecordSubmissions.size());
        assertEquals(deletes, controller.deleted.size());
        assertFalse(chunk.hasBlockCache(LocationUtils.getLocKey(empty)));
        assertFalse(chunk.hasBlockCache(LocationUtils.getLocKey(foreign)));
        assertNull(foreignOwner.getBlockCacheInternal(LocationUtils.getLocKey(empty)));
        assertSame(foreignData, controller.getBlockDataFromCache(foreign));
        assertSame(data, controller.getBlockDataFromCache(location));

        var created = foreignOwner.createBlockData(empty, "LIFECYCLE_BLOCK");
        assertEquals(parentWrites + 1, controller.blockRecordSubmissions.size());
        assertSame(created, controller.getBlockDataFromCache(empty));
        assertSame(created, foreignOwner.removeBlockData(empty));
        assertEquals(deletes + 1, controller.deleted.size());
        assertNull(controller.getBlockDataFromCache(empty));
        assertSame(foreignData, controller.getBlockDataFromCache(foreign));
    }

    @Test
    void ordinaryOwnerLocationCannotBeChangedThroughAliases() {
        Location expected = location.clone();
        location.add(16, 0, 0).setWorld(server.getWorld("unrelated_world"));
        data.getLocation().add(32, 0, 0).setWorld(server.getWorld("unrelated_world"));

        assertEquals(expected, data.getLocation());
        assertEquals(LocationUtils.getLocKey(expected), data.getKey());
        assertEquals(LocationUtils.getChunkKey(expected), data.getOwnerChunkKey());
        assertTrue(controller.isCurrentBlockData(data));
        assertSame(data, controller.getBlockDataFromCache(expected));

        Location destination = expected.clone().add(16, 0, 0);
        Location expectedDestination = destination.clone();
        var copy = new SlimefunBlockData(destination, data);
        destination.add(16, 0, 0);
        copy.getLocation().setWorld(server.getWorld("unrelated_world"));

        assertEquals(expectedDestination, copy.getLocation());
        assertEquals(LocationUtils.getLocKey(expectedDestination), copy.getKey());
        assertEquals(expected, data.getLocation());
    }

    @Test
    void asynchronousFutureUsesLocationAtSubmission() throws Exception {
        Location requested = location.clone().add(32, 0, 0);
        Location expected = requested.clone();
        Location unrelated = requested.clone().add(16, 0, 0);
        store.putOwner(expected, "LIFECYCLE_BLOCK");
        store.putOwner(unrelated, "UNRELATED_BLOCK");
        var reads = new HeldReadExecutor();
        controller.readExecutor = reads;

        var future = controller.getBlockDataAsync(requested);
        requested.add(16, 0, 0);
        assertEquals(1, reads.queued.size());
        reads.queued.removeFirst().run();

        var actual = future.get(5, TimeUnit.SECONDS);
        assertEquals(expected, actual.getLocation());
        assertEquals("LIFECYCLE_BLOCK", actual.getSfId());
        assertSame(actual, controller.getBlockDataFromCache(expected));
        assertNull(controller.getBlockDataFromCache(unrelated));
    }

    @Test
    void asynchronousCallbackUsesLocationAtSubmission() throws Exception {
        Location requested = location.clone();
        var reads = new HeldReadExecutor();
        controller.readExecutor = reads;
        callbackTasks = new HeldReadExecutor();
        controller.callbackExecutor = callbackTasks;
        var delivered = new AtomicReference<SlimefunBlockData>();

        controller.getBlockDataAsync(requested, new IAsyncReadCallback<>() {
            @Override
            public void onResult(SlimefunBlockData result) {
                delivered.set(result);
            }

            @Override
            public void onResultNotFound() {
                missingLoadCallbacks.incrementAndGet();
            }
        });
        requested.add(1, 0, 0);
        assertNull(reads.runNext());
        drainCallbacks();

        assertSame(data, delivered.get());
        assertEquals(0, missingLoadCallbacks.get());
    }

    private SlimefunChunkData replacementChunk() {
        controller.createBlock(location, "LIFECYCLE_BLOCK");
        var replacement = controller.getChunkDataFromCache(location);
        assertNotSame(chunk, replacement);
        replacement.setIsDataLoaded(true);
        return replacement;
    }

    private void assertMetadataSubmissions(DataScope scope, ADataContainer owner, List<Boolean> operations) {
        var submissions = controller.metadataSubmissions;
        assertEquals(
                operations,
                submissions.stream().map(MetadataSubmission::deletion).toList());
        var key = submissions.getFirst().key();
        boolean forceScope = scope == DataScope.UNIVERSAL_DATA;
        ScopeKey expectedScope =
                forceScope ? new UUIDKey(DataScope.NONE, owner.getKey()) : new ChunkKey(DataScope.NONE, owner.getKey());
        assertEquals(scope, key.getScope());
        assertEquals(java.util.Set.of(FieldKey.DATA_VALUE), key.getFields());
        for (var submission : submissions) {
            assertEquals(expectedScope, submission.scope());
            assertEquals(forceScope, submission.forceScope());
            assertEquals(key, submission.key());
            assertEquals(key.hashCode(), submission.key().hashCode());
        }
    }

    @Test
    void failedReadPreventsDirectChunkRemovalBeforeCacheMutation() throws Exception {
        failBlockLoad();
        assertThrows(IllegalStateException.class, () -> chunk.removeBlockData(location));
        assertSame(data, controller.getBlockDataFromCache(location), "The guarded cache identity must survive");
        assertGuardedBlockUntouched();
    }

    enum Mutation {
        REMOVE,
        REMOVE_DATA,
        DIRECT_DELETE,
        CREATE,
        CREATE_CHUNK,
        CREATE_UNIVERSAL,
        SAVE_NEW,
        REMOVE_UNIVERSAL_AT_LOCATION
    }

    @ParameterizedTest
    @EnumSource(Mutation.class)
    void failedReadsProtectEveryAuditedLocationMutation(Mutation mutation) throws Exception {
        failBlockLoad();
        assertThrows(IllegalStateException.class, () -> {
            switch (mutation) {
                case REMOVE -> controller.removeBlock(location);
                case REMOVE_DATA -> controller.removeBlockData(location);
                case DIRECT_DELETE -> controller.removeBlockDirectly(location);
                case CREATE -> controller.createBlock(location, "LIFECYCLE_BLOCK");
                case CREATE_CHUNK -> chunk.createBlockData(location, "LIFECYCLE_BLOCK");
                case CREATE_UNIVERSAL -> controller.createUniversalBlock(location, "LIFECYCLE_UNIVERSAL");
                case SAVE_NEW -> controller.saveNewBlock(location, "LIFECYCLE_BLOCK");
                case REMOVE_UNIVERSAL_AT_LOCATION -> controller.removeUniversalBlockData(location);
            }
        });
        assertGuardedBlockUntouched();
        store.reopen();
        assertArrayEquals(BAD, store.raw());
    }

    @Test
    @SuppressWarnings({"deprecation", "removal"
    }) // Retain behavior for the historical move alias as well as modern callers.
    void movingFromOrOntoAProtectedPositionDoesNotDetachEitherCache() throws Exception {
        failBlockLoad();
        Location other = location.clone().add(1, 0, 0);
        var healthy = new SlimefunBlockData(other, "UNCHANGED_MACHINE_ID");
        chunk.addBlockCacheInternal(healthy, true);
        assertThrows(IllegalStateException.class, () -> controller.move(data, other));
        assertThrows(IllegalStateException.class, () -> controller.move(healthy, location));
        assertThrows(IllegalStateException.class, () -> controller.setBlockDataLocation(data, other));
        assertSame(data, controller.getBlockDataFromCache(location));
        assertSame(healthy, controller.getBlockDataFromCache(other));
        assertEquals(other, healthy.getLocation());
        assertEquals("UNCHANGED_MACHINE_ID", healthy.getSfId());
        assertGuardedBlockUntouched();
    }

    @Test
    void bulkAndQueuedDeletesRefuseBeforeDroppingCachesOrReportingSuccess() throws Exception {
        failBlockLoad();
        assertThrows(IllegalStateException.class, () -> controller.removeAllDataInChunk(location.getChunk()));
        assertThrows(IllegalStateException.class, () -> controller.removeAllDataInWorld(location.getWorld()));
        AtomicBoolean callback = new AtomicBoolean();
        controller.removeAllDataInChunkAsync(location.getChunk(), () -> callback.set(true));
        assertEquals(1, controller.queued.size());
        assertThrows(
                IllegalStateException.class,
                () -> controller.queued.removeFirst().run());
        assertFalse(callback.get());
        assertGuardedBlockUntouched();
    }

    @Test
    void unrelatedChunksAndWorldsAreNotGloballyBlocked() throws Exception {
        failBlockLoad();
        assertFalse(controller.isInventoryMutationBlocked(new Location(location.getWorld(), 32, 64, -20)));
        controller.removeAllDataInChunk(location.getWorld().getChunkAt(2, -2));
        controller.removeAllDataInWorld(server.getWorld("unrelated_world"));
        assertEquals(4, controller.directDeletes.size());
        assertArrayEquals(BAD, store.raw());
        assertSame(data, controller.getBlockDataFromCache(location));
        assertTrue(controller.isInventoryMutationBlocked(location));
    }

    @Test
    void completeRecoveryRestoresNormalRemovalAndRecreationWithoutResettingIds() throws Exception {
        failBlockLoad();
        store.put(validBytes()); // Explicit fixture repair, never performed by production guard code.
        controller.loadBlockData(data);
        assertFalse(controller.isInventoryMutationBlocked(location));
        assertTrue(data.isDataLoaded());
        assertEquals(37, data.getMenuContents()[8].getAmount());
        assertEquals("LIFECYCLE_BLOCK", data.getSfId());
        controller.removeBlock(location);
        assertNull(controller.getBlockDataFromCache(location));
        assertEquals(1, controller.deleted.size());
        var replacement = controller.createBlock(location, "LIFECYCLE_BLOCK");
        assertEquals("LIFECYCLE_BLOCK", replacement.getSfId());
        assertSame(replacement, controller.getBlockDataFromCache(location));
        assertFalse(controller.isInventoryMutationBlocked(location));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retiredInventorySavesCannotWriteOrAcknowledgeAgainstReplacement(boolean failOldWrite) throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var oldMenu = data.getBlockMenu();
        assertNotNull(oldMenu);
        var firstItem = new ItemStack(Material.DIAMOND, 12);
        oldMenu.replaceExistingItem(8, firstItem);
        var oldCompletion = new CompletableFuture<Void>();
        controller.inventoryCompletion = oldCompletion;
        var first = controller.saveBlockInventoryAsync(data);
        assertFalse(first.isDone());
        int oldSubmissions = controller.inventorySubmissions.size();
        assertTrue(oldSubmissions > 0);

        oldMenu.replaceExistingItem(0, new ItemStack(Material.EMERALD, 17));
        var deferred = controller.saveBlockInventoryAsync(data);
        assertFalse(deferred.isDone());
        assertEquals(oldSubmissions, controller.inventorySubmissions.size());

        controller.removeBlock(location);
        var replacement = controller.createBlock(location, "LIFECYCLE_BLOCK");
        var replacementMenu = replacement.getBlockMenu();
        assertNotNull(replacementMenu);
        // Matching the old in-flight snapshot must not allow its late completion
        // to hide an unwritten replacement inventory.
        replacementMenu.replaceExistingItem(8, firstItem.clone());
        var replacementCompletion = new CompletableFuture<Void>();
        controller.inventoryCompletion = replacementCompletion;
        var replacementSave = controller.saveBlockInventoryAsync(replacement);
        assertFalse(replacementSave.isDone());

        if (failOldWrite) {
            oldCompletion.completeExceptionally(new IllegalStateException("controlled old inventory failure"));
            assertTrue(first.isCompletedExceptionally());
        } else {
            oldCompletion.complete(null);
            first.join();
        }
        deferred.join();
        assertTrue(data.isInventoryPersistenceRetired());
        assertFalse(replacement.isInventoryPersistenceRetired());
        assertFalse(replacementSave.isDone());
        assertTrue(replacementMenu.isDirty());
        var newSubmissions =
                controller.inventorySubmissions.subList(oldSubmissions, controller.inventorySubmissions.size());
        assertEquals(54, newSubmissions.size());
        var written = newSubmissions.stream()
                .filter(submission -> submission.record() != null)
                .toList();
        assertEquals(1, written.size(), "The old deferred emerald slot must never be written");
        var record = written.getFirst().record();
        assertEquals("8", record.getString(FieldKey.INVENTORY_SLOT));
        assertEquals(firstItem, ItemStackDataCodec.deserialize((byte[]) record.getValue(FieldKey.INVENTORY_ITEM)));

        replacementCompletion.complete(null);
        replacementSave.join();
        int submitted = controller.inventorySubmissions.size();
        controller.saveBlockInventoryAsync(replacement).join();
        controller.saveBlockInventoryAsync(data).join();
        assertEquals(submitted, controller.inventorySubmissions.size());
        assertFalse(replacementMenu.isDirty());
        assertSame(replacement, controller.getBlockDataFromCache(location));
    }

    @Test
    void exactQueueReceiptDistinguishesSkippedAndRetiredOwners() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var menu = data.getBlockMenu();
        assertNotNull(menu);
        menu.replaceExistingItem(8, new ItemStack(Material.DIAMOND, 12));
        var database = new CompletableFuture<Void>();
        controller.inventoryCompletion = database;
        var first = controller.saveBlockInventoryQueueReceiptAsync(data);
        assertFalse(first.isDone());
        int oldSubmissions = controller.inventorySubmissions.size();
        assertTrue(oldSubmissions > 0);
        menu.replaceExistingItem(0, new ItemStack(Material.EMERALD, 17));
        var deferred = controller.saveBlockInventoryQueueReceiptAsync(data);
        assertFalse(deferred.isDone());

        controller.removeBlock(location);
        var replacement = controller.createBlock(location, "LIFECYCLE_BLOCK");
        var skipped = BlockDataController.BlockInventoryQueueReceipt.SKIPPED_INACTIVE_OWNER;
        assertEquals(
                skipped, controller.saveBlockInventoryQueueReceiptAsync(data).join());
        assertEquals(
                skipped,
                controller
                        .saveBlockInventoryQueueReceiptAsync(new SlimefunBlockData(location, "LIFECYCLE_BLOCK"))
                        .join());

        database.complete(null);
        assertEquals(BlockDataController.BlockInventoryQueueReceipt.OWNER_LOST_AT_QUEUE_COMPLETION, first.join());
        assertEquals(skipped, deferred.join());
        assertEquals(oldSubmissions, controller.inventorySubmissions.size());

        controller.inventoryCompletion = CompletableFuture.completedFuture(null);
        var current = BlockDataController.BlockInventoryQueueReceipt.QUEUE_COMPLETED;
        assertEquals(
                current,
                controller.saveBlockInventoryQueueReceiptAsync(replacement).join());
        int submitted = controller.inventorySubmissions.size();
        assertEquals(
                current,
                controller.saveBlockInventoryQueueReceiptAsync(replacement).join());
        assertNull(controller.saveBlockInventoryAsync(data).join());
        assertEquals(submitted, controller.inventorySubmissions.size());
        assertSame(replacement, controller.getBlockDataFromCache(location));
    }

    @Test
    void doctorSaveRejectsBothRetirementWindowsWithoutWritingTheReplacement() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var menu = data.getBlockMenu();
        assertNotNull(menu);
        menu.replaceExistingItem(8, new ItemStack(Material.DIAMOND, 12));
        var database = new CompletableFuture<Void>();
        controller.inventoryCompletion = database;
        var running = controller.saveCurrentBlockInventoryAsync(data);
        assertFalse(running.isDone());
        int submissions = controller.inventorySubmissions.size();
        assertTrue(submissions > 0);
        menu.replaceExistingItem(0, new ItemStack(Material.EMERALD, 17));
        var waiting = controller.saveCurrentBlockInventoryAsync(data);
        assertFalse(waiting.isDone());

        controller.removeBlock(location);
        var replacement = controller.createBlock(location, "LIFECYCLE_BLOCK");
        assertTrue(controller.saveCurrentBlockInventoryAsync(data).isCompletedExceptionally());
        database.complete(null);
        assertTrue(running.isCompletedExceptionally());
        assertTrue(waiting.isCompletedExceptionally());
        assertEquals(submissions, controller.inventorySubmissions.size());
        assertSame(replacement, controller.getBlockDataFromCache(location));
        assertNull(controller.saveBlockInventoryAsync(data).join());
        controller.inventoryCompletion = CompletableFuture.completedFuture(null);
        assertNull(controller.saveCurrentBlockInventoryAsync(replacement).join());
        int submitted = controller.inventorySubmissions.size();
        assertNull(controller.saveCurrentBlockInventoryAsync(replacement).join());
        assertEquals(submitted, controller.inventorySubmissions.size());
    }

    @ParameterizedTest
    @CsvSource({
        "IE_STORAGE_UNIT_1,13,16,715,699",
        "NTW_QUANTUM_STORAGE_0,4,7,63,61",
        "NTW_QUANTUM_STORAGE_14,4,7,5000000715,5000000699"
    })
    void storageUnitsSaveCompleteSnapshotsAndKeepNewerWithdrawalsDirty(
            String id, int display, int output, String amount, String withdrawn) throws Exception {
        var unit = new SlimefunBlockData(location, id);
        unit.setIsDataLoaded(true);
        chunk.addBlockCacheInternal(unit, true);
        var menu = new BlockMenu(BlockMenuPreset.getPreset("LIFECYCLE_BLOCK"), location);
        unit.setBlockMenu(menu);
        field(BlockDataController.class, "enableDelayedSaving").set(controller, true);
        field(BlockDataController.class, "delayedSecond").set(controller, 5);
        var path = directory.resolve("ie2.db");
        var adapter = new SqliteAdapter();
        adapter.prepare(new SqliteConfig(path.toString(), 1));
        var start = new CountDownLatch(1);
        var worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + path);
                var sql = db.createStatement()) {
            adapter.initStorage(DataType.BLOCK_STORAGE);
            sql.execute("INSERT INTO block_record VALUES('old_world;10:64:-20','old_world;0:-2','" + id + "')");
            field(ADataController.class, "dataAdapter").set(controller, adapter);
            controller.writeExecutor = worker;
            worker.submit(() -> start.await(10, TimeUnit.SECONDS));
            menu.replaceExistingItem(display, new ItemStack(Material.DIAMOND));
            menu.replaceExistingItem(output, new ItemStack(Material.DIAMOND, 64));
            unit.setData("stored_amount", amount);
            unit.setData("void_excess", "true");
            if (id.endsWith("_14")) unit.setData("custom_max_amount", "6000000000");
            assertEquals(1, controller.getPendingDelayedWriteTaskCount());
            var saved = controller.saveBlockInventoryAsync(unit);
            unit.setData("stored_amount", withdrawn);
            start.countDown();
            saved.get(10, TimeUnit.SECONDS);
            assertTrue(menu.isDirty());
            try (var r = sql.executeQuery("SELECT data_val FROM block_data WHERE data_key='stored_amount'")) {
                assertTrue(r.next());
                assertEquals(DataUtils.blockDataBase64(amount), r.getString(1));
            }
            controller.saveBlockInventoryAsync(unit).get(10, TimeUnit.SECONDS);
            assertFalse(menu.isDirty());
            try (var r = sql.executeQuery("SELECT data_val FROM block_data WHERE data_key='stored_amount'")) {
                assertTrue(r.next());
                assertEquals(DataUtils.blockDataBase64(withdrawn), r.getString(1));
            }
            try (var r = sql.executeQuery("SELECT i_item FROM block_inventory WHERE i_slot=" + output)) {
                assertTrue(r.next());
                assertArrayEquals(
                        DataUtils.serializeItemStackBytesForStorage(menu.getItemInSlot(output)), r.getBytes(1));
            }
            if (id.endsWith("_14")) {
                try (var r = sql.executeQuery("SELECT data_val FROM block_data WHERE data_key='custom_max_amount'")) {
                    assertTrue(r.next());
                    assertEquals(DataUtils.blockDataBase64("6000000000"), r.getString(1));
                }
                unit.removeData("custom_max_amount");
                controller.saveBlockInventoryAsync(unit).get(10, TimeUnit.SECONDS);
                try (var r = sql.executeQuery("SELECT data_val FROM block_data WHERE data_key='custom_max_amount'")) {
                    assertFalse(r.next());
                }
                unit.setData("custom_max_amount", "1");
                assertTrue(controller.saveBlockInventoryAsync(unit).isCompletedExceptionally());
                assertTrue(menu.isDirty());
            }
            assertTrue(controller.inventorySubmissions.isEmpty());
            assertTrue(controller.metadataSubmissions.isEmpty());
        } finally {
            start.countDown();
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
            adapter.shutdown();
        }
    }

    // MockBukkit drops modern model data on clone. Preserve the numeric component and
    // expose deterministic bytes for this queue test. Native bytes are tested by StorageProbe.
    private static final class QuantumDisplay extends ItemStack {
        private List<Float> model = List.of();
        private boolean nativeDifference;

        QuantumDisplay() {
            super(Material.DIAMOND);
        }

        @Override
        public org.bukkit.inventory.meta.ItemMeta getItemMeta() {
            var meta = super.getItemMeta();
            var component = meta.getCustomModelDataComponent();
            component.setFloats(model);
            meta.setCustomModelDataComponent(component);
            return meta;
        }

        @Override
        public boolean setItemMeta(org.bukkit.inventory.meta.ItemMeta meta) {
            model = List.copyOf(meta.getCustomModelDataComponent().getFloats());
            return super.setItemMeta(meta);
        }

        @Override
        public QuantumDisplay clone() {
            QuantumDisplay copy = new QuantumDisplay();
            copy.nativeDifference = nativeDifference;
            copy.setItemMeta(getItemMeta());
            return copy;
        }

        @Override
        public byte[] serializeAsBytes() {
            return (model.toString() + getItemMeta().isUnbreakable() + nativeDifference)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"verified", "withdraw", "retire", "buffer", "refill", "different", "unrelated", "nativeOutput"})
    void quantumDoctorUsesTheScopedWorkerAndRejectsStaleOwners(String mode) throws Exception {
        var quantum = new SlimefunBlockData(location, "NTW_QUANTUM_STORAGE_1");
        quantum.setIsDataLoaded(true);
        quantum.setCacheInternal("stored_amount", "43", false);
        quantum.setCacheInternal("void_excess", "false", false);
        chunk.addBlockCacheInternal(quantum, true);
        var menu = new BlockMenu(BlockMenuPreset.getPreset("LIFECYCLE_BLOCK"), location);
        quantum.setBlockMenu(menu);
        menu.replaceExistingItem(4, new QuantumDisplay());
        if (mode.equals("nativeOutput")) menu.replaceExistingItem(7, new QuantumDisplay());
        int submissions = controller.inventorySubmissions.size();
        byte[] before = ItemStackDataCodec.serialize(menu.getItemInSlot(4));
        var path = directory.resolve("quantum.db");
        var adapter = new SqliteAdapter();
        adapter.prepare(new SqliteConfig(path.toString(), 1));
        var start = new CountDownLatch(1);
        var worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + path);
                var sql = db.createStatement()) {
            adapter.initStorage(DataType.BLOCK_STORAGE);
            sql.execute(
                    "INSERT INTO block_record VALUES('old_world;10:64:-20','old_world;0:-2','NTW_QUANTUM_STORAGE_1')");
            try (var row = db.prepareStatement("INSERT INTO block_data VALUES(?,?,?)")) {
                for (var entry : quantum.getAllData().entrySet()) {
                    row.setString(1, quantum.getKey());
                    row.setString(2, entry.getKey());
                    row.setString(3, DataUtils.blockDataBase64(entry.getValue()));
                    row.executeUpdate();
                }
            }
            field(ADataController.class, "dataAdapter").set(controller, adapter);
            controller.writeExecutor = worker;
            // Establish the real ordinary-save baseline before testing the display-only Doctor path.
            controller.saveBlockInventoryAsync(quantum).get(10, TimeUnit.SECONDS);
            // A per-entry receipt can complete while the previous queue still accepts work.
            // Wait until the single writer has left that queue and reached our gate. The
            // finally block always releases it, even if a preflight assertion fails.
            var blocked = new CountDownLatch(1);
            worker.submit(() -> {
                blocked.countDown();
                start.await();
                return null;
            });
            assertTrue(blocked.await(10, TimeUnit.SECONDS));
            var display = menu.getItemInSlot(4).clone();
            display.editMeta(meta -> {
                var model = meta.getCustomModelDataComponent();
                model.setFloats(List.of(1001F));
                meta.setCustomModelDataComponent(model);
                if (mode.equals("unrelated")) meta.setUnbreakable(true);
            });
            if (mode.equals("different")) display = new ItemStack(Material.EMERALD);
            boolean eligible = !mode.equals("unrelated") && !mode.equals("different");
            assertEquals(eligible, controller.canRepairQuantumModel(quantum, display));
            assertArrayEquals(before, ItemStackDataCodec.serialize(menu.getItemInSlot(4)));
            // A reload can rebuild status lore from the reserve while the saved display
            // still shows the pre-withdrawal amount. Refuse before live publication.
            if (eligible) {
                for (String limit : List.of("42", "043", "+43", "4097", "bad")) {
                    quantum.setCacheInternal("custom_max_amount", limit, true);
                    assertFalse(controller.canRepairQuantumModel(quantum, display), limit);
                }
                quantum.setCacheInternal("custom_max_amount", "43", true);
                assertTrue(controller.canRepairQuantumModel(quantum, display));
                quantum.removeCacheInternal("custom_max_amount");
                quantum.setCacheInternal("stored_amount", "4097", true);
                assertFalse(controller.canRepairQuantumModel(quantum, display));
                quantum.setCacheInternal("stored_amount", "43", true);
                var changed = menu.getItemInSlot(4).clone();
                changed.editMeta(meta -> meta.setUnbreakable(true));
                menu.replaceExistingItem(4, changed, false);
                assertFalse(controller.canRepairQuantumModel(quantum, display));
                menu.replaceExistingItem(4, new QuantumDisplay(), false);
                assertTrue(controller.canRepairQuantumModel(quantum, display));
            }
            if (mode.equals("nativeOutput")) {
                // A change outside Bukkit equality must block both preflight and the queued save.
                var changed = new QuantumDisplay();
                changed.nativeDifference = true;
                assertEquals(changed, menu.getItemInSlot(7));
                assertFalse(Arrays.equals(ItemStackDataCodec.serialize(changed), before));
                menu.replaceExistingItem(7, changed, false);
                assertFalse(controller.canRepairQuantumModel(quantum, display));
            }
            menu.replaceExistingItem(4, display, false);
            if (mode.equals("buffer")) menu.replaceExistingItem(7, new ItemStack(Material.IRON_INGOT, 2));
            var future = controller.saveCurrentBlockInventoryAsync(quantum);
            if (mode.equals("verified")) assertFalse(Arrays.equals(before, ItemStackDataCodec.serialize(display)));
            if (Set.of("buffer", "different", "unrelated", "nativeOutput").contains(mode))
                assertTrue(future.isCompletedExceptionally());
            else assertFalse(future.isDone());
            if (mode.equals("withdraw")) quantum.setCacheInternal("stored_amount", "42", true);
            if (mode.equals("retire")) quantum.retireInventoryPersistence();
            if (mode.equals("refill")) {
                menu.replaceExistingItem(7, new ItemStack(Material.IRON_INGOT, 2));
                menu.replaceExistingItem(7, null);
            }
            start.countDown();
            boolean success = mode.equals("verified");
            if (success) assertNull(future.get(10, TimeUnit.SECONDS));
            else assertThrows(ExecutionException.class, () -> future.get(10, TimeUnit.SECONDS));
            assertEquals(!success, menu.isDirty());
            assertEquals(submissions, controller.inventorySubmissions.size());
            try (var rows = sql.executeQuery("SELECT i_item FROM block_inventory ORDER BY i_slot")) {
                assertTrue(rows.next());
                assertArrayEquals(success ? ItemStackDataCodec.serialize(display) : before, rows.getBytes(1));
                if (mode.equals("nativeOutput")) {
                    assertTrue(rows.next());
                    assertArrayEquals(before, rows.getBytes(1));
                }
                assertFalse(rows.next());
            }
        } finally {
            start.countDown();
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
            adapter.shutdown();
        }
    }

    @Test
    void doctorSavePropagatesWriterFailureAndPermitsDirtyRetry() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var menu = data.getBlockMenu();
        assertNotNull(menu);
        menu.replaceExistingItem(8, new ItemStack(Material.DIAMOND, 12));
        var failed = new IllegalStateException("controlled writer failure");
        controller.inventoryCompletion = CompletableFuture.failedFuture(failed);
        var save = controller.saveCurrentBlockInventoryAsync(data);
        assertSame(
                failed,
                assertThrows(java.util.concurrent.CompletionException.class, save::join)
                        .getCause());
        assertTrue(menu.isDirty());
        controller.inventoryCompletion = CompletableFuture.completedFuture(null);
        assertNull(controller.saveCurrentBlockInventoryAsync(data).join());
        assertFalse(menu.isDirty());
    }

    @Test
    void exactQueueReceiptRetainsFailureAndCannotReleaseInternalBarrier() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var menu = data.getBlockMenu();
        assertNotNull(menu);
        menu.replaceExistingItem(8, new ItemStack(Material.DIAMOND, 12));
        var database = new CompletableFuture<Void>();
        controller.inventoryCompletion = database;
        var caller = controller.saveBlockInventoryQueueReceiptAsync(data);
        var second = controller.saveBlockInventoryQueueReceiptAsync(data);
        assertFalse(second.isDone());
        int submitted = controller.inventorySubmissions.size();
        assertTrue(caller.cancel(false));
        assertFalse(second.isDone());
        assertEquals(submitted, controller.inventorySubmissions.size());
        database.completeExceptionally(new IllegalStateException("controlled database failure"));
        assertThrows(java.util.concurrent.CompletionException.class, second::join);
        assertTrue(menu.isDirty());
        controller.inventoryCompletion = CompletableFuture.completedFuture(null);
        assertEquals(
                BlockDataController.BlockInventoryQueueReceipt.QUEUE_COMPLETED,
                controller.saveBlockInventoryQueueReceiptAsync(data).join());
        assertFalse(menu.isDirty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"chunk", "partial-chunk", "world"})
    void bulkRemovalRetiresCachedOwnerBeforeDeferredInventorySave(String scope) throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var oldMenu = data.getBlockMenu();
        assertNotNull(oldMenu);
        var item = new ItemStack(Material.DIAMOND, 12);
        oldMenu.replaceExistingItem(8, item);
        var oldCompletion = new CompletableFuture<Void>();
        controller.inventoryCompletion = oldCompletion;
        var first = controller.saveBlockInventoryAsync(data);
        assertFalse(first.isDone());
        int oldSubmissions = controller.inventorySubmissions.size();
        assertTrue(oldSubmissions > 0);
        oldMenu.replaceExistingItem(0, new ItemStack(Material.EMERALD, 17));
        var deferred = controller.saveBlockInventoryAsync(data);
        assertFalse(deferred.isDone());

        if ("world".equals(scope)) {
            controller.removeAllDataInWorld(location.getWorld());
        } else {
            if ("partial-chunk".equals(scope)) {
                chunk.setIsDataLoaded(false);
            }
            controller.removeAllDataInChunk(location.getChunk());
        }
        assertTrue(data.isInventoryPersistenceRetired());
        assertNull(controller.getBlockDataFromCache(location));
        assertEquals(2, controller.directDeletes.size());

        var replacement = controller.createBlock(location, "LIFECYCLE_BLOCK");
        var replacementMenu = replacement.getBlockMenu();
        assertNotNull(replacementMenu);
        replacementMenu.replaceExistingItem(8, item.clone());
        var replacementCompletion = new CompletableFuture<Void>();
        controller.inventoryCompletion = replacementCompletion;
        var replacementSave = controller.saveBlockInventoryAsync(replacement);
        assertFalse(replacementSave.isDone());

        oldCompletion.complete(null);
        first.join();
        deferred.join();
        assertFalse(replacementSave.isDone());
        assertTrue(replacementMenu.isDirty());
        var writes = controller.inventorySubmissions.subList(oldSubmissions, controller.inventorySubmissions.size());
        assertEquals(54, writes.size());
        var items = writes.stream()
                .filter(submission -> submission.record() != null)
                .toList();
        assertEquals(1, items.size(), "Retired deferred emerald must not reach the replacement");
        var record = items.getFirst().record();
        assertEquals("8", record.getString(FieldKey.INVENTORY_SLOT));
        assertEquals(item, ItemStackDataCodec.deserialize((byte[]) record.getValue(FieldKey.INVENTORY_ITEM)));

        replacementCompletion.complete(null);
        replacementSave.join();
        int submitted = controller.inventorySubmissions.size();
        controller.saveBlockInventoryAsync(data).join();
        controller.saveBlockInventoryAsync(replacement).join();
        assertEquals(submitted, controller.inventorySubmissions.size());
        assertFalse(replacementMenu.isDirty());
    }

    @Test
    void ordinaryEmptyTombstonesStillPreventRepeatedDeletes() throws Exception {
        chunk.removeBlockDataCacheInternal(data.getKey());
        assertNull(chunk.removeBlockData(location));
        assertTrue(controller.deleted.isEmpty());
        chunk.setIsDataLoaded(false);
        assertNull(chunk.removeBlockData(location));
        assertTrue(chunk.hasBlockCache(data.getKey()));
        assertEquals(1, controller.deleted.size());
        chunk.setIsDataLoaded(true);
        assertFalse(chunk.hasBlockCache(data.getKey()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void newBlockParentPrecedesMenuInitializerMetadata(boolean delayedSaving) {
        controller.removeBlock(location);
        controller.setDelayedSavingEnable(delayedSaving);
        var preset = new BlockPreset();
        preset.onInitialize = () -> {
            var live = controller.getBlockDataFromCache(location);
            assertNotNull(live);
            live.setData("initializer", "ready");
        };

        var replacement = controller.createBlock(location, "LIFECYCLE_BLOCK");
        assertEquals("ready", replacement.getData("initializer"));
        if (delayedSaving) {
            assertEquals(1, controller.getPendingDelayedWriteTaskCount());
            controller.createDelayedSavingLooper(0).run();
            assertEquals(0, controller.getPendingDelayedWriteTaskCount());
        }

        assertEquals(2, controller.writes.size());
        var parent = controller.writes.getFirst();
        var metadata = controller.writes.getLast();
        assertEquals("LIFECYCLE_BLOCK", parent.getString(FieldKey.SLIMEFUN_ID));
        assertEquals("initializer", metadata.getString(FieldKey.DATA_KEY));
        assertEquals("ready", DataUtils.blockDataDebase64(metadata.getString(FieldKey.DATA_VALUE)));
    }

    @Test
    void staleSourceMoveCannotDetachReplacementOrCreateGhostDestination() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        controller.removeBlock(location);
        var replacement = controller.createBlock(location, "LIFECYCLE_BLOCK");
        Location target = location.clone().add(1, 0, 0);
        int writes = controller.writes.size();
        int deletes = controller.deleted.size();

        assertThrows(IllegalStateException.class, () -> controller.move(data, target));
        assertSame(replacement, controller.getBlockDataFromCache(location));
        assertNull(controller.getBlockDataFromCache(target));
        assertEquals(writes, controller.writes.size());
        assertEquals(deletes, controller.deleted.size());
    }

    @Test
    void occupiedMoveDestinationPreservesBothMachineOwners() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        Location target = location.clone().add(1, 0, 0);
        var existing = controller.createBlock(target, "LIFECYCLE_BLOCK");
        var sourceMenu = data.getBlockMenu();
        var targetMenu = existing.getBlockMenu();
        assertNotNull(sourceMenu);
        assertNotNull(targetMenu);
        targetMenu.replaceExistingItem(8, new ItemStack(Material.DIAMOND, 9));
        int writes = controller.writes.size();
        int deletes = controller.deleted.size();

        assertThrows(IllegalStateException.class, () -> controller.move(data, target));
        assertSame(data, controller.getBlockDataFromCache(location));
        assertSame(existing, controller.getBlockDataFromCache(target));
        assertEquals(37, sourceMenu.getItemInSlot(8).getAmount());
        assertEquals(9, targetMenu.getItemInSlot(8).getAmount());
        assertEquals(writes, controller.writes.size());
        assertEquals(deletes, controller.deleted.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"source", "target", "unknown"})
    void ordinaryMoveRefusesPendingEndpointOrUnclassifiedWriteWithoutPublishing(String blocked) {
        Location target = location.clone().add(32, 0, 0);
        controller.pendingMoveScope = switch (blocked) {
            case "source" -> new LocationKey(DataScope.NONE, location);
            case "target" -> new LocationKey(DataScope.NONE, target);
            default -> new ScopeKey(DataScope.NONE);
        };
        var sourceMenu = data.getBlockMenu();

        assertThrows(IllegalStateException.class, () -> controller.move(data, target));
        assertSame(data, controller.getBlockDataFromCache(location));
        assertNull(controller.getBlockDataFromCache(target));
        assertFalse(data.isInventoryPersistenceRetired());
        assertSame(sourceMenu, data.getBlockMenu());
        assertEquals(0, controller.relocationParentSubmissionAttempts);
        assertTrue(controller.blockRecordSubmissions.isEmpty());

        controller.pendingMoveScope = null;
        controller.move(data, target);
        assertNull(controller.getBlockDataFromCache(location));
        assertNotNull(controller.getBlockDataFromCache(target));
        assertEquals(1, controller.relocationParentSubmissionAttempts);
    }

    @Test
    void ordinaryMoveRechecksNewlyAdmittedEndpointWriteImmediatelyBeforeParentSubmission() {
        Location target = location.clone().add(32, 0, 0);
        controller.pendingMoveScope = new LocationKey(DataScope.NONE, target);
        controller.blockMoveAtWriteGateCheck = 2;

        assertThrows(IllegalStateException.class, () -> controller.move(data, target));
        assertEquals(2, controller.moveWriteGateChecks);
        assertSame(data, controller.getBlockDataFromCache(location));
        assertNull(controller.getBlockDataFromCache(target));
        assertFalse(data.isInventoryPersistenceRetired());
        assertEquals(0, controller.relocationParentSubmissionAttempts);

        controller.pendingMoveScope = null;
        controller.blockMoveAtWriteGateCheck = 0;
        controller.move(data, target);
        assertNotNull(controller.getBlockDataFromCache(target));
        assertEquals(1, controller.relocationParentSubmissionAttempts);
    }

    @Test
    void ordinaryMoveDoesNotRejectUnrelatedLocationWriterOnAnotherWorld() {
        Location target = location.clone().add(32, 0, 0);
        controller.pendingMoveScope = new LocationKey(DataScope.NONE, "unrelated_world;1200:64:400");
        controller.move(data, target);
        assertNull(controller.getBlockDataFromCache(location));
        assertNotNull(controller.getBlockDataFromCache(target));
        assertEquals(1, controller.relocationParentSubmissionAttempts);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void moveRefusesPendingInventoryAtEitherEndpoint(boolean destination) {
        Location target = location.clone().add(32, 0, 0);
        String endpoint = LocationUtils.getLocKey(destination ? target : location);
        var pending = new CompletableFuture<Void>();
        var reserved = controller.chainInventorySave("block:" + endpoint, () -> pending);
        assertFalse(reserved.isDone());

        assertThrows(IllegalStateException.class, () -> controller.move(data, target));
        assertSame(data, controller.getBlockDataFromCache(location));
        assertNull(controller.getBlockDataFromCache(target));
        assertTrue(controller.writes.isEmpty());
        assertTrue(controller.deleted.isEmpty());

        pending.complete(null);
        reserved.join();
        controller.move(data, target);
        assertNull(controller.getBlockDataFromCache(location));
        assertNotNull(controller.getBlockDataFromCache(target));
        assertEquals(1, controller.blockRecordSubmissions.size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void moveRetainsFailedDelayedMetadataAndLeavesSourceAttached(boolean deletion) {
        data.setIsDataLoaded(true);
        data.setCacheInternal("move-metadata", "original", true);
        controller.setDelayedSavingEnable(true);
        if (deletion) {
            data.removeData("move-metadata");
        } else {
            data.setData("move-metadata", "updated");
        }
        Location target = location.clone().add(32, 0, 0);
        assertEquals(1, controller.getPendingDelayedWriteTaskCount());

        controller.rejectMetadataSubmissions = true;
        assertThrows(IllegalStateException.class, () -> controller.move(data, target));
        assertSame(data, controller.getBlockDataFromCache(location));
        assertNull(controller.getBlockDataFromCache(target));
        assertFalse(data.isInventoryPersistenceRetired());
        assertEquals(1, controller.getPendingDelayedWriteTaskCount());
        assertTrue(controller.metadataSubmissions.isEmpty());
        assertTrue(controller.blockRecordSubmissions.isEmpty());
        assertTrue(controller.writes.isEmpty());
        assertTrue(controller.deleted.isEmpty());

        controller.rejectMetadataSubmissions = false;
        controller.move(data, target);
        assertNull(controller.getBlockDataFromCache(location));
        var moved = controller.getBlockDataFromCache(target);
        assertNotNull(moved);
        assertEquals(deletion ? null : "updated", moved.getData("move-metadata"));
        assertEquals(0, controller.getPendingDelayedWriteTaskCount());
        assertEquals(1, controller.metadataSubmissions.size());
        assertEquals(deletion, controller.metadataSubmissions.getFirst().deletion());
        assertEquals(1, controller.blockRecordSubmissions.size());
        assertEquals(deletion ? 1 : 2, controller.writes.size());
        assertEquals(deletion ? 1 : 0, controller.deleted.size());
    }

    @Test
    void ordinaryMoveRefusesUnsavedMenuChangesWithoutRetiringOrClearingTheSource() throws Exception {
        byte[] original = validBytes();
        store.put(original);
        controller.loadBlockData(data);
        var menu = data.getBlockMenu();
        assertNotNull(menu);
        var target = location.clone().add(32, 0, 0);
        assertEquals(37, menu.getItemInSlot(8).getAmount());
        menu.replaceExistingItem(8, new ItemStack(Material.DIAMOND, 9));
        assertTrue(menu.isDirty());

        assertThrows(IllegalStateException.class, () -> controller.move(data, target));
        assertSame(data, controller.getBlockDataFromCache(location));
        assertSame(menu, data.getBlockMenu());
        assertNull(controller.getBlockDataFromCache(target));
        assertFalse(data.isInventoryPersistenceRetired());
        assertFalse(menu.locked());
        assertEquals(9, menu.getItemInSlot(8).getAmount());
        assertEquals(0, controller.relocationParentSubmissionAttempts);
        assertTrue(controller.blockRecordSubmissions.isEmpty());
        assertArrayEquals(original, store.raw());

        // The operation may be retried only after the source's existing
        // acknowledgement-aware inventory save has completed successfully.
        controller.saveBlockInventoryAsync(data).join();
        assertFalse(menu.isDirty());
        controller.move(data, target);
        var moved = controller.getBlockDataFromCache(target);
        assertNotNull(moved);
        assertEquals(9, moved.getBlockMenu().getItemInSlot(8).getAmount());
        assertEquals(1, controller.blockRecordSubmissions.size());
    }

    @Test
    void ordinaryMoveRefusesSilentAddonInventoryMutationEvenWithoutDirtyFlag() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var menu = data.getBlockMenu();
        assertNotNull(menu);
        // Loaded-menu initialization can itself mark a menu dirty. Establish a
        // real acknowledged clean baseline before simulating a silent addon write.
        controller.saveBlockInventoryAsync(data).join();
        assertFalse(menu.isDirty());
        var target = location.clone().add(32, 0, 0);
        // A third-party holder can mutate the underlying physical inventory
        // without calling the DirtyChestMenu mutator or marking the menu dirty.
        menu.getInventory().setItem(8, new ItemStack(Material.EMERALD, 23));
        assertFalse(menu.isDirty());

        assertThrows(IllegalStateException.class, () -> controller.move(data, target));
        assertSame(data, controller.getBlockDataFromCache(location));
        assertNull(controller.getBlockDataFromCache(target));
        assertFalse(data.isInventoryPersistenceRetired());
        assertEquals(23, menu.getItemInSlot(8).getAmount());
        assertEquals(0, controller.relocationParentSubmissionAttempts);

        controller.saveBlockInventoryAsync(data).join();
        controller.move(data, target);
        assertEquals(
                23,
                controller
                        .getBlockDataFromCache(target)
                        .getBlockMenu()
                        .getItemInSlot(8)
                        .getAmount());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 32, -32})
    void rejectedOrdinaryRelocationParentPreservesLiveSourceAndAllowsOneRetry(int offset) throws Exception {
        byte[] storedInventory = validBytes();
        store.put(storedInventory);
        controller.loadBlockData(data);
        assertTrue(data.isDataLoaded());
        assertFalse(controller.isInventoryMutationBlocked(location));
        var sourceMenu = data.getBlockMenu();
        assertNotNull(sourceMenu);
        var sourceInventory = sourceMenu.getInventory();
        assertNotNull(sourceInventory);
        var expectedContents = Arrays.stream(sourceInventory.getContents())
                .map(item -> item == null ? null : item.clone())
                .toArray(ItemStack[]::new);
        assertEquals(37, sourceMenu.getItemInSlot(8).getAmount());
        sourceMenu.markDirty();
        data.setCacheInternal("relocation-owner", "hydrated-source", false);
        var inventorySnapshots =
                (Map<?, ?>) field(BlockDataController.class, "invSnapshots").get(controller);
        var sourceSnapshot = inventorySnapshots.get(data.getKey());
        assertNotNull(sourceSnapshot);
        var sourceGenerationLock = data.inventoryPersistenceLock();

        Location target = location.clone().add(offset, 0, 0);
        String targetKey = LocationUtils.getLocKey(target);
        assertNull(controller.getBlockDataFromCache(target));
        assertNull(inventorySnapshots.get(targetKey));
        var targetInitializations = new AtomicInteger();
        ((BlockPreset) sourceMenu.getPreset()).onInitialize = targetInitializations::incrementAndGet;

        // Exercise real ticker removal effects without starting the ticker coordinator.
        Slimefun.getRegistry().getTickerBlocks().add(data.getSfId());
        var ticker = Slimefun.getTickerTask();
        ticker.enableTicker(location);
        assertTrue(ticker.pauseMachineTicker(location));
        ticker.setInventoryViewed(location, true);
        var sourceRegistrations = List.copyOf(ticker.getTickLocations(location.getChunk()));
        assertEquals(1, sourceRegistrations.size());
        var sourceRegistration = sourceRegistrations.getFirst();
        assertEquals(location, sourceRegistration.getLocation());
        assertTrue(controller.writes.isEmpty());

        // Arm only after hydration: the failure belongs to this relocation's parent admission.
        controller.rejectRelocationParentSubmissions = true;
        var failure = assertThrows(RejectedExecutionException.class, () -> controller.move(data, target));
        assertEquals("controlled ordinary relocation parent rejection", failure.getMessage());
        assertEquals(1, controller.relocationParentSubmissionAttempts);

        assertAll(
                "A refused parent admission must leave the hydrated source generation usable",
                () -> assertSame(data, controller.getBlockDataFromCache(location)),
                () -> assertSame(chunk, controller.getChunkDataFromCache(location.getChunk())),
                () -> assertNull(controller.getBlockDataFromCache(target)),
                () -> assertEquals(location, data.getLocation()),
                () -> assertEquals("LIFECYCLE_BLOCK", data.getSfId()),
                () -> assertEquals("hydrated-source", data.getData("relocation-owner")),
                () -> assertTrue(data.isDataLoaded()),
                () -> assertFalse(data.isPendingRemove()),
                () -> assertFalse(data.isInventoryPersistenceRetired()),
                () -> assertSame(sourceGenerationLock, data.inventoryPersistenceLock()),
                () -> assertSame(sourceMenu, data.getBlockMenu()),
                () -> assertSame(sourceInventory, sourceMenu.getInventory()),
                () -> assertArrayEquals(expectedContents, sourceInventory.getContents()),
                () -> assertTrue(sourceMenu.isDirty()),
                () -> assertFalse(sourceMenu.locked()),
                () -> assertSame(sourceSnapshot, inventorySnapshots.get(data.getKey())),
                () -> assertNull(inventorySnapshots.get(targetKey)),
                () -> assertEquals(0, targetInitializations.get()),
                () -> assertEquals(Set.of(location), ticker.getLocations(location.getChunk())),
                () -> assertSame(
                        sourceRegistration,
                        ticker.getTickLocations(location.getChunk()).stream()
                                .findFirst()
                                .orElse(null)),
                () -> assertFalse(ticker.getLocations(target.getChunk()).contains(target)),
                () -> assertTrue(ticker.isMachineTickerPaused(location)),
                () -> assertTrue(ticker.isInventoryViewed(location)),
                () -> assertTrue(controller.blockRecordSubmissions.isEmpty()),
                () -> assertTrue(controller.metadataSubmissions.isEmpty()),
                () -> assertTrue(controller.inventorySubmissions.isEmpty()),
                () -> assertTrue(controller.writes.isEmpty()),
                () -> assertTrue(controller.deleted.isEmpty()),
                () -> assertTrue(controller.directDeletes.isEmpty()),
                () -> assertArrayEquals(storedInventory, store.raw()));

        controller.rejectRelocationParentSubmissions = false;
        controller.move(data, target);
        var moved = controller.getBlockDataFromCache(target);
        assertNotNull(moved);
        assertNotSame(data, moved);
        assertNull(controller.getBlockDataFromCache(location));
        assertEquals(target, moved.getLocation());
        assertEquals("LIFECYCLE_BLOCK", moved.getSfId());
        assertEquals("hydrated-source", moved.getData("relocation-owner"));
        assertTrue(moved.isDataLoaded());
        assertFalse(moved.isInventoryPersistenceRetired());
        assertNotNull(moved.getBlockMenu());
        assertSame(sourceInventory, moved.getBlockMenu().getInventory());
        assertArrayEquals(expectedContents, moved.getBlockMenu().getInventory().getContents());
        assertEquals(1, targetInitializations.get());
        assertFalse(ticker.getLocations(location.getChunk()).contains(location));
        assertEquals(Set.of(target), ticker.getLocations(target.getChunk()));
        assertEquals(
                1,
                ticker.getTickLocations().values().stream().mapToInt(Set::size).sum());
        assertEquals(2, controller.relocationParentSubmissionAttempts);
        assertEquals(1, controller.blockRecordSubmissions.size());
        assertEquals(1, controller.writes.size());
        var submission = controller.blockRecordSubmissions.getFirst();
        assertEquals(new LocationKey(DataScope.NONE, location), submission.scope());
        assertTrue(submission.forceScope());
        assertEquals(Set.of(FieldKey.LOCATION, FieldKey.CHUNK), submission.key().getFields());
        assertEquals(1, submission.key().getConditions().size());
        var condition = submission.key().getConditions().getFirst();
        assertEquals(FieldKey.LOCATION, condition.getFirstValue());
        assertEquals(data.getKey(), condition.getSecondValue());
        var record = controller.writes.getFirst();
        assertEquals(targetKey, record.getString(FieldKey.LOCATION));
        assertEquals(LocationUtils.getChunkKey(target), record.getString(FieldKey.CHUNK));
        assertEquals("LIFECYCLE_BLOCK", record.getString(FieldKey.SLIMEFUN_ID));
        assertTrue(controller.metadataSubmissions.isEmpty());
        assertTrue(controller.inventorySubmissions.isEmpty());
        assertTrue(controller.deleted.isEmpty());
        assertTrue(controller.directDeletes.isEmpty());
        assertArrayEquals(storedInventory, store.raw());
    }

    @Test
    void delayedChunkCacheInsertionCannotRestoreRetiredMoveSource() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var target = location.clone().add(1, 0, 0);
        // A chunk loader can observe this cache hit before a move, then attempt insertion afterwards.
        var observed = chunk.getBlockCacheInternal(data.getKey());
        assertSame(data, observed);
        controller.move(data, target);
        assertTrue(observed.isInventoryPersistenceRetired());
        chunk.addBlockCacheInternal(observed, false);
        assertNull(controller.getBlockDataFromCache(location));
        assertNotNull(controller.getBlockDataFromCache(target));
    }

    @Test
    void fastDestinationReadDuringSubmissionReturnsTheMovedOwner() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var sourceMenu = data.getBlockMenu();
        var target = location.clone().add(32, 0, 0);
        // Simulate a fast writer. The row is visible to a reader before submit returns to the owner.
        store.putOwner(target, data.getSfId());
        var result = new CompletableFuture<SlimefunBlockData>();
        var reader = new Thread(
                () -> {
                    try {
                        result.complete(controller.getBlockData(target));
                    } catch (Throwable failure) {
                        result.completeExceptionally(failure);
                    }
                },
                "ordinary-destination-read");
        reader.setDaemon(true);
        var owner = Thread.currentThread();
        controller.duringRelocationSubmission = () -> {
            reader.start();
            var threads = ManagementFactory.getThreadMXBean();
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!result.isDone()) {
                var state = threads.getThreadInfo(reader.threadId());
                if (state != null
                        && state.getThreadState() == Thread.State.BLOCKED
                        && state.getLockOwnerId() == owner.threadId()) {
                    break;
                }
                if (System.nanoTime() >= deadline) {
                    throw new AssertionError("Reader neither finished nor reached the move handoff");
                }
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            }
        };
        try {
            controller.move(data, target);
            var moved = controller.getBlockDataFromCache(target);
            assertNotNull(moved);
            assertSame(moved, result.get(5, TimeUnit.SECONDS));
            assertSame(sourceMenu.getInventory(), moved.getBlockMenu().getInventory());
        } finally {
            reader.join(5000);
            assertFalse(reader.isAlive());
        }
    }

    @Test
    void ordinaryMoveDoesNotReactivateDestinationRemovedByItsInitializer() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var menu = data.getBlockMenu();
        var target = location.clone().add(32, 0, 0);
        Slimefun.getRegistry().getTickerBlocks().add(data.getSfId());
        var ticker = Slimefun.getTickerTask();
        ticker.enableTicker(location);
        ((BlockPreset) menu.getPreset()).onInitialize = () -> {
            assertNotNull(controller.getBlockDataFromCache(target));
            controller.removeBlock(target);
        };

        controller.move(data, target);

        assertNull(controller.getBlockDataFromCache(location));
        assertNull(controller.getBlockDataFromCache(target));
        assertFalse(menu.locked());
        assertFalse(ticker.getLocations(location.getChunk()).contains(location));
        assertFalse(ticker.getLocations(target.getChunk()).contains(target));
    }

    @Test
    void ordinaryMoveDoesNotReleaseAnotherOperationsMenuLock() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var menu = data.getBlockMenu();
        var target = location.clone().add(1, 0, 0);
        menu.lock();
        try {
            assertThrows(IllegalStateException.class, () -> controller.move(data, target));
            assertTrue(menu.locked());
            assertSame(data, controller.getBlockDataFromCache(location));
            assertNull(controller.getBlockDataFromCache(target));
            assertEquals(0, controller.relocationParentSubmissionAttempts);
        } finally {
            menu.unlock();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ordinaryMoveRechecksSavesStartedDuringMenuClose(boolean destination) throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var target = location.clone().add(32, 0, 0);
        var endpoint = LocationUtils.getLocKey(destination ? target : location);
        var pending = new CompletableFuture<Void>();
        var original = data.getBlockMenu();
        var menu = new BlockMenu(original.getPreset(), location, original.getInventory()) {
            @Override
            public void lock() {
                super.lock();
                controller.chainInventorySave("block:" + endpoint, () -> pending);
            }
        };
        data.setBlockMenu(menu);
        try {
            assertThrows(IllegalStateException.class, () -> controller.move(data, target));
            assertSame(data, controller.getBlockDataFromCache(location));
            assertNull(controller.getBlockDataFromCache(target));
            assertFalse(data.isInventoryPersistenceRetired());
            assertFalse(menu.locked());
            assertEquals(0, controller.relocationParentSubmissionAttempts);
            assertEquals(37, menu.getItemInSlot(8).getAmount());
        } finally {
            pending.complete(null);
        }
    }

    @Test
    void ordinaryMoveRejectsReplacedMenuWithoutPublishingItsOldInventory() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var current = data.getBlockMenu();
        var stale = new BlockMenu(current.getPreset(), location, current.getInventory()) {
            @Override
            public void lock() {
                super.lock();
                data.setBlockMenu(current);
            }
        };
        data.setBlockMenu(stale);
        var target = location.clone().add(1, 0, 0);
        assertThrows(IllegalStateException.class, () -> controller.move(data, target));
        assertSame(current, data.getBlockMenu());
        assertFalse(stale.locked());
        assertFalse(data.isInventoryPersistenceRetired());
        assertSame(data, controller.getBlockDataFromCache(location));
        assertNull(controller.getBlockDataFromCache(target));
        assertEquals(0, controller.relocationParentSubmissionAttempts);
    }

    @Test
    void ordinaryMoveQueuesCloseMetadataThenParentBeforeDestinationInitializer() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        controller.setDelayedSavingEnable(true);
        var requested = location.clone().add(32, 0, 0);
        var target = requested.clone();
        var original = data.getBlockMenu();
        var menu = new BlockMenu(original.getPreset(), location, original.getInventory()) {
            @Override
            public void lock() {
                super.lock();
                requested.add(32, 0, 0);
                data.setData("closed", "at-source");
            }
        };
        data.setBlockMenu(menu);
        var initialized = new AtomicInteger();
        ((BlockPreset) menu.getPreset()).onInitialize = () -> {
            assertFalse(Thread.holdsLock(data));
            assertFalse(Thread.holdsLock(data.inventoryPersistenceLock()));
            assertEquals(1, controller.relocationParentSubmissionAttempts);
            assertEquals(2, controller.writes.size());
            var moved = controller.getBlockDataFromCache(target);
            assertEquals("at-source", moved.getData("closed"));
            moved.setData("opened", "at-destination");
            initialized.incrementAndGet();
        };
        controller.move(data, requested);
        controller.createDelayedSavingLooper(0).run();
        assertEquals(1, initialized.get());
        assertEquals(3, controller.writes.size());
        assertEquals("closed", controller.writes.getFirst().getString(FieldKey.DATA_KEY));
        assertEquals(LocationUtils.getLocKey(target), controller.writes.get(1).getString(FieldKey.LOCATION));
        assertEquals(LocationUtils.getChunkKey(target), controller.writes.get(1).getString(FieldKey.CHUNK));
        assertEquals("opened", controller.writes.getLast().getString(FieldKey.DATA_KEY));
        assertNull(controller.getBlockDataFromCache(requested));
        assertEquals(target, controller.getBlockDataFromCache(target).getLocation());
        assertFalse(menu.locked());
    }

    @Test
    void moveRefusesFailedInventoryUntilSourceSaveIsConfirmed() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var menu = data.getBlockMenu();
        assertNotNull(menu);
        menu.replaceExistingItem(8, new ItemStack(Material.DIAMOND, 9));
        controller.inventoryCompletion = CompletableFuture.failedFuture(new IllegalStateException("failed write"));
        var failed = controller.saveBlockInventoryAsync(data);
        assertTrue(failed.isCompletedExceptionally());
        Location target = location.clone().add(32, 0, 0);
        int writes = controller.writes.size();
        int deletes = controller.deleted.size();

        assertThrows(IllegalStateException.class, () -> controller.move(data, target));
        assertSame(data, controller.getBlockDataFromCache(location));
        assertSame(menu, data.getBlockMenu());
        assertEquals(9, menu.getItemInSlot(8).getAmount());
        assertNull(controller.getBlockDataFromCache(target));
        assertEquals(writes, controller.writes.size());
        assertEquals(deletes, controller.deleted.size());

        controller.inventoryCompletion = CompletableFuture.completedFuture(null);
        controller.saveBlockInventoryAsync(data).join();
        controller.move(data, target);
        assertNotNull(controller.getBlockDataFromCache(target));
        assertEquals(1, controller.blockRecordSubmissions.size());
    }

    @Test
    void staleMenuSaveCannotAcknowledgeReplacementInventory() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var oldMenu = data.getBlockMenu();
        assertNotNull(oldMenu);
        oldMenu.markDirty();
        controller.removeBlock(location);
        int submitted = controller.inventorySubmissions.size();
        oldMenu.save(location);
        assertEquals(submitted, controller.inventorySubmissions.size());

        var replacement = controller.createBlock(location, "LIFECYCLE_BLOCK");
        var liveMenu = replacement.getBlockMenu();
        assertNotNull(liveMenu);
        liveMenu.replaceExistingItem(8, new ItemStack(Material.DIAMOND, 9));
        assertTrue(liveMenu.isDirty());
        oldMenu.save(location);
        assertEquals(submitted, controller.inventorySubmissions.size());
        assertTrue(liveMenu.isDirty());

        liveMenu.save(location);
        assertTrue(controller.inventorySubmissions.size() > submitted);
        assertFalse(liveMenu.isDirty());
        assertSame(replacement, controller.getBlockDataFromCache(location));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 32, -32})
    void ordinaryMoveStillPreservesIdentityAndOnlyUpdatesItsExistingRecord(int offset) {
        Location target = location.clone().add(offset, 0, 0);
        controller.move(data, target);
        assertNull(controller.getBlockDataFromCache(location));
        var moved = controller.getBlockDataFromCache(target);
        assertNotNull(moved);
        assertEquals("LIFECYCLE_BLOCK", moved.getSfId());
        assertEquals(target, moved.getLocation());
        assertEquals(1, controller.writes.size());
        assertEquals(
                LocationUtils.getLocKey(target), controller.writes.getFirst().getString(FieldKey.LOCATION));
        assertTrue(controller.deleted.isEmpty());
        assertEquals(1, controller.blockRecordSubmissions.size());
        var submission = controller.blockRecordSubmissions.getFirst();
        assertEquals(new LocationKey(DataScope.NONE, location), submission.scope());
        assertTrue(submission.forceScope());
        assertEquals(
                java.util.Set.of(FieldKey.LOCATION, FieldKey.CHUNK),
                submission.key().getFields());
        assertEquals(1, submission.key().getConditions().size());
        var condition = submission.key().getConditions().getFirst();
        assertEquals(FieldKey.LOCATION, condition.getFirstValue());
        assertEquals(LocationUtils.getLocKey(location), condition.getSecondValue());
        assertEquals(
                LocationUtils.getChunkKey(target), controller.writes.getFirst().getString(FieldKey.CHUNK));
        assertEquals("LIFECYCLE_BLOCK", controller.writes.getFirst().getString(FieldKey.SLIMEFUN_ID));
    }

    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void retainedMoveSourceCannotMutateMovedGenerationMetadata(boolean deletion, boolean delayedSaving)
            throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        data.setCacheInternal("move-owner", "live-value", false);
        controller.setDelayedSavingEnable(delayedSaving);
        Location target = location.clone().add(32, 0, 0);
        controller.move(data, target);
        var moved = controller.getBlockDataFromCache(target);
        assertNotNull(moved);
        assertNotSame(data, moved);
        assertEquals("live-value", moved.getData("move-owner"));
        var movedMenu = moved.getBlockMenu();
        assertNotNull(movedMenu);
        int writes = controller.writes.size();
        int deletes = controller.deleted.size();
        int metadata = controller.metadataSubmissions.size();

        // A real caller can retain the pre-move container after the new generation is published.
        // Rejecting its eventual persistence is insufficient if the cached map was already shared.
        if (deletion) {
            data.removeData("move-owner");
        } else {
            data.setData("move-owner", "stale-value");
        }
        controller.createDelayedSavingLooper(0).run();

        assertAll(
                () -> assertEquals("live-value", moved.getData("move-owner")),
                () -> assertSame(moved, controller.getBlockDataFromCache(target)),
                () -> assertNull(controller.getBlockDataFromCache(location)),
                () -> assertSame(movedMenu, moved.getBlockMenu()),
                () -> assertEquals(37, movedMenu.getItemInSlot(8).getAmount()),
                () -> assertEquals(writes, controller.writes.size()),
                () -> assertEquals(deletes, controller.deleted.size()),
                () -> assertEquals(metadata, controller.metadataSubmissions.size()),
                () -> assertEquals(0, controller.getPendingDelayedWriteTaskCount()));
    }

    @Test
    void retainedMoveSourceCannotSaveIntoReplacementAndTargetRemainsWritable() throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        var oldMenu = data.getBlockMenu();
        assertNotNull(oldMenu);
        var inventory = oldMenu.getInventory();
        oldMenu.markDirty();
        Location target = location.clone().add(32, 0, 0);
        controller.move(data, target);
        var moved = controller.getBlockDataFromCache(target);
        assertNotNull(moved);
        var targetMenu = moved.getBlockMenu();
        assertNotNull(targetMenu);
        assertSame(inventory, targetMenu.getInventory());
        assertEquals(37, targetMenu.getItemInSlot(8).getAmount());

        var replacement = controller.createBlock(location, "LIFECYCLE_BLOCK");
        var replacementMenu = replacement.getBlockMenu();
        assertNotNull(replacementMenu);
        replacementMenu.replaceExistingItem(8, new ItemStack(Material.DIAMOND, 9));
        controller.saveBlockInventoryAsync(replacement).join();
        var snapshots =
                (Map<?, ?>) field(BlockDataController.class, "invSnapshots").get(controller);
        var replacementSnapshot = snapshots.get(replacement.getKey());
        assertNotNull(replacementSnapshot);
        int beforeStale = controller.inventorySubmissions.size();

        controller.saveBlockInventoryAsync(data).join();
        controller.saveBlockInventorySlot(data, 8);
        controller.saveBlockInventory(data);
        int afterStale = controller.inventorySubmissions.size();
        var snapshotAfterStale = snapshots.get(replacement.getKey());
        boolean oldDirtyAfterStale = oldMenu.isDirty();
        int targetAmountAfterStale = targetMenu.getItemInSlot(8).getAmount();

        targetMenu.replaceExistingItem(8, new ItemStack(Material.DIAMOND, 11));
        controller.saveBlockInventoryAsync(moved).join();
        var targetWrites = controller.inventorySubmissions.subList(afterStale, controller.inventorySubmissions.size());

        assertAll(
                () -> assertEquals(beforeStale, afterStale),
                () -> assertSame(replacementSnapshot, snapshotAfterStale),
                () -> assertSame(replacementSnapshot, snapshots.get(replacement.getKey())),
                () -> assertTrue(oldDirtyAfterStale),
                () -> assertEquals(37, targetAmountAfterStale),
                () -> assertSame(replacement, controller.getBlockDataFromCache(location)),
                () -> assertEquals(9, replacementMenu.getItemInSlot(8).getAmount()),
                () -> assertSame(moved, controller.getBlockDataFromCache(target)),
                () -> assertSame(inventory, targetMenu.getInventory()),
                () -> assertEquals(11, targetMenu.getItemInSlot(8).getAmount()),
                () -> assertFalse(targetMenu.isDirty()),
                () -> assertFalse(targetWrites.isEmpty()),
                () -> assertTrue(targetWrites.stream()
                        .allMatch(write -> write.key().getConditions().stream()
                                .anyMatch(condition -> condition.getFirstValue() == FieldKey.LOCATION
                                        && LocationUtils.getLocKey(target).equals(condition.getSecondValue())))));
    }

    enum StaleLoadEntry {
        BLOCK,
        GENERIC,
        COLLECTION
    }

    @ParameterizedTest
    @CsvSource({
        "false, BLOCK",
        "true, BLOCK",
        "false, GENERIC",
        "true, GENERIC",
        "false, COLLECTION",
        "true, COLLECTION"
    })
    void queuedStaleLoaderCannotPublishOrEraseCurrentGenerationState(boolean malformedOldBytes, StaleLoadEntry entry)
            throws Exception {
        store.put(validBytes());
        var reads = queueOldLoad(entry);

        // The old read was admitted but has not entered hydration, so ordinary removal is still permitted.
        controller.removeBlock(location);
        assertTrue(data.isInventoryPersistenceRetired());
        var replacement = controller.createBlock(location, "LIFECYCLE_BLOCK");
        var liveMenu = replacement.getBlockMenu();
        assertNotNull(liveMenu);
        liveMenu.replaceExistingItem(8, new ItemStack(Material.DIAMOND, 9));
        controller.saveBlockInventoryAsync(replacement).join();
        liveMenu.markDirty();
        var snapshots =
                (Map<?, ?>) field(BlockDataController.class, "invSnapshots").get(controller);
        var liveSnapshot = snapshots.get(replacement.getKey());
        assertNotNull(liveSnapshot);
        assertFalse(controller.isInventoryMutationBlocked(location));
        var initializations = new AtomicInteger();
        ((BlockPreset) liveMenu.getPreset()).onInitialize = initializations::incrementAndGet;
        int writes = controller.writes.size();
        int deletes = controller.deleted.size();
        store.put(malformedOldBytes ? BAD : validBytes());

        // Drain the actual ADataController-submitted FutureTask only after replacement publication.
        Throwable staleFailure = drainOldLoad(reads);
        assertTrue(staleFailure == null || staleFailure instanceof IllegalStateException);

        assertAll(
                () -> assertSame(replacement, controller.getBlockDataFromCache(location)),
                () -> assertTrue(replacement.isDataLoaded()),
                () -> assertSame(liveMenu, replacement.getBlockMenu()),
                () -> assertEquals(9, liveMenu.getItemInSlot(8).getAmount()),
                () -> assertTrue(liveMenu.isDirty()),
                () -> assertSame(liveSnapshot, snapshots.get(replacement.getKey())),
                () -> assertFalse(controller.isInventoryMutationBlocked(location)),
                () -> assertFalse(data.isDataLoaded()),
                () -> assertNull(data.getBlockMenu()),
                () -> assertEquals(0, initializations.get()),
                () -> assertEquals(0, successfulLoadCallbacks.get()),
                () -> assertEquals(1, missingLoadCallbacks.get()),
                () -> assertEquals(writes, controller.writes.size()),
                () -> assertEquals(deletes, controller.deleted.size()),
                () -> assertEquals(0, reads.queued.size()));
    }

    @Test
    void queuedStaleLoaderCannotClearReplacementRecoveryHold() throws Exception {
        var reads = queueOldLoad(StaleLoadEntry.BLOCK);
        controller.removeAllDataInChunk(location.getChunk());
        assertTrue(data.isInventoryPersistenceRetired());
        assertNull(controller.getChunkDataFromCache(location.getChunk()));

        // Seed a different persisted generation, then use the public lookup to construct its real unloaded owner.
        store.putOwner(location, "LIFECYCLE_BLOCK");
        var replacement = controller.getBlockData(location);
        assertNotNull(replacement);
        assertNotSame(data, replacement);
        assertFalse(replacement.isDataLoaded());
        assertSame(replacement, controller.getBlockDataFromCache(location));
        store.put(BAD);
        assertThrows(IllegalStateException.class, () -> controller.loadBlockData(replacement));
        assertTrue(controller.isInventoryMutationBlocked(location));
        assertNull(replacement.getBlockMenu());
        var snapshots =
                (Map<?, ?>) field(BlockDataController.class, "invSnapshots").get(controller);
        assertNull(snapshots.get(replacement.getKey()));
        var initializations = new AtomicInteger();
        ((BlockPreset) BlockMenuPreset.getPreset("LIFECYCLE_BLOCK")).onInitialize = initializations::incrementAndGet;

        // An external byte repair alone does not complete this current owner's hydration.
        // A read retained for a retired owner must not release its successor's recovery hold.
        store.put(validBytes());
        Throwable staleFailure = drainOldLoad(reads);
        assertTrue(staleFailure == null || staleFailure instanceof IllegalStateException);

        assertAll(
                () -> assertSame(replacement, controller.getBlockDataFromCache(location)),
                () -> assertFalse(replacement.isDataLoaded()),
                () -> assertNull(replacement.getBlockMenu()),
                () -> assertTrue(controller.isInventoryMutationBlocked(location)),
                () -> assertNull(snapshots.get(replacement.getKey())),
                () -> assertFalse(data.isDataLoaded()),
                () -> assertNull(data.getBlockMenu()),
                () -> assertEquals(0, initializations.get()),
                () -> assertEquals(0, successfulLoadCallbacks.get()),
                () -> assertEquals(1, missingLoadCallbacks.get()),
                () -> assertEquals(0, reads.queued.size()));
    }

    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void ordinaryMoveRetainsPendingRemovalMetadataUntilCancellation(boolean deletion, boolean duringClose)
            throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        controller.setDelayedSavingEnable(false);
        data.setCacheInternal("pending-owner", "before-pending", false);
        var target = location.clone().add(32, 0, 0);
        Runnable capture = () -> {
            data.setPendingRemove(true);
            if (deletion) {
                data.removeData("pending-owner");
            } else {
                data.setData("pending-owner", "captured-before-move");
            }
        };
        var original = data.getBlockMenu();
        var armed = new AtomicBoolean(duringClose);
        var menu = new BlockMenu(original.getPreset(), location, original.getInventory()) {
            @Override
            public void lock() {
                super.lock();
                if (armed.compareAndSet(true, false)) {
                    capture.run();
                }
            }
        };
        data.setBlockMenu(menu);
        if (!duringClose) {
            capture.run();
        }

        var failure = assertThrows(IllegalStateException.class, () -> controller.move(data, target));
        assertTrue(failure.getMessage().contains("pending removal"));
        assertSame(data, controller.getBlockDataFromCache(location));
        assertNull(controller.getBlockDataFromCache(target));
        assertTrue(data.isPendingRemove());
        assertFalse(data.isInventoryPersistenceRetired());
        assertSame(menu, data.getBlockMenu());
        assertFalse(menu.locked());
        assertEquals(37, menu.getItemInSlot(8).getAmount());
        assertEquals(deletion ? null : "captured-before-move", data.getData("pending-owner"));
        assertEquals(0, controller.relocationParentSubmissionAttempts);
        assertTrue(controller.metadataSubmissions.isEmpty());

        // Cancellation must still replay the captured set/delete against its original owner.
        data.setPendingRemove(false);
        assertFalse(data.isPendingRemove());
        assertEquals(1, controller.metadataSubmissions.size());
        assertEquals(deletion, controller.metadataSubmissions.getFirst().deletion());
        controller.move(data, target);
        var moved = controller.getBlockDataFromCache(target);
        assertNotNull(moved);
        assertNull(controller.getBlockDataFromCache(location));
        assertTrue(data.isInventoryPersistenceRetired());
        assertEquals(1, controller.relocationParentSubmissionAttempts);
        assertEquals(deletion ? null : "captured-before-move", moved.getData("pending-owner"));
        assertEquals(37, moved.getBlockMenu().getItemInSlot(8).getAmount());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stalePendingRemoveReplayCannotMutateReplacement(boolean deletion) throws Exception {
        store.put(validBytes());
        controller.loadBlockData(data);
        controller.setDelayedSavingEnable(false);
        data.setCacheInternal("pending-owner", "before-pending", false);
        data.setPendingRemove(true);
        if (deletion) {
            data.removeData("pending-owner");
        } else {
            data.setData("pending-owner", "captured-before-retirement");
        }
        assertTrue(data.isPendingRemove());
        assertTrue(controller.metadataSubmissions.isEmpty());
        controller.removeBlock(location);
        Location liveLocation = location;
        SlimefunBlockData live = controller.createBlock(location, "LIFECYCLE_BLOCK");
        assertNotNull(live);
        assertNotSame(data, live);
        live.setData("pending-owner", "current-generation");
        live.setData("current-only", "preserved");
        String retainedValue = data.getData("pending-owner");
        int writes = controller.writes.size();
        int deletes = controller.deleted.size();
        int metadata = controller.metadataSubmissions.size();

        // Replay captured while this owner was current must not cancel retirement or reach its successor.
        data.setPendingRemove(false);

        assertAll(
                () -> assertSame(live, controller.getBlockDataFromCache(liveLocation)),
                () -> assertEquals("current-generation", live.getData("pending-owner")),
                () -> assertEquals("preserved", live.getData("current-only")),
                () -> assertEquals(retainedValue, data.getData("pending-owner")),
                () -> assertTrue(data.isPendingRemove()),
                () -> assertFalse(live.isPendingRemove()),
                () -> assertEquals(writes, controller.writes.size()),
                () -> assertEquals(deletes, controller.deleted.size()),
                () -> assertEquals(metadata, controller.metadataSubmissions.size()),
                () -> assertEquals(0, controller.getPendingDelayedWriteTaskCount()));
    }

    private SlimefunItem installMaintenanceFixture() throws Exception {
        Slimefun.getRegistry().getMenuPresets().remove(data.getSfId());
        var item = org.mockito.Mockito.mock(SlimefunItem.class);
        var group = new ItemGroup(
                new org.bukkit.NamespacedKey("networks", "networks_doctor_maintenance_only"),
                new ItemStack(Material.BARRIER));
        org.mockito.Mockito.when(item.getItemGroup()).thenReturn(group);
        org.mockito.Mockito.when(item.getAddon()).thenReturn(Slimefun.instance());
        org.mockito.Mockito.when(item.getState()).thenReturn(ItemState.ENABLED);
        org.mockito.Mockito.when(item.isHidden()).thenReturn(true);
        Slimefun.getRegistry().getSlimefunItemIds().put(data.getSfId(), item);
        var doctor = Slimefun.getItemDoctorService().getResourcePackDoctor();
        assertFalse(doctor.isNetworksMaintenanceDefinition(item));
        // MockBukkit loads the plugin through a separate class loader. A spoofed cross-loader item must fail.
        field(doctor.getClass(), "networksMenuOwner").set(doctor, Slimefun.instance());
        assertFalse(doctor.isNetworksMaintenanceDefinition(item));
        var owner = org.mockito.Mockito.mock(Slimefun.class);
        org.mockito.Mockito.when(item.getAddon()).thenReturn(owner);
        field(doctor.getClass(), "networksMenuOwner").set(doctor, owner);
        assertTrue(doctor.isNetworksMaintenanceDefinition(item));
        return item;
    }

    @ParameterizedTest
    @EnumSource(StaleLoadEntry.class)
    void maintenanceMenusRemainProtectedAndReportUnavailableUntilOrdinaryLoad(StaleLoadEntry entry) throws Exception {
        byte[] original = validBytes();
        store.put(original);
        installMaintenanceFixture();
        var reads = queueOldLoad(entry);
        assertNull(drainOldLoad(reads));
        assertEquals(0, successfulLoadCallbacks.get());
        assertEquals(1, missingLoadCallbacks.get());
        assertFalse(data.isDataLoaded());
        assertNull(data.getBlockMenu());
        assertTrue(controller.isMaintenanceMenuDeferred(data));
        assertFalse(controller.isMaintenanceMenuDeferred(new SlimefunBlockData(location, data.getSfId())));
        assertTrue(controller.isInventoryMutationBlocked(location));
        assertThrows(IllegalStateException.class, () -> controller.removeBlock(location));
        assertTrue(controller.saveBlockInventoryAsync(data).isCompletedExceptionally());
        assertTrue(controller.writes.isEmpty());
        assertTrue(controller.deleted.isEmpty());
        assertArrayEquals(original, store.raw());
        assertThrows(IllegalStateException.class, () -> controller.loadBlockData(data));
        assertTrue(controller.isInventoryMutationBlocked(location));

        // A real menu is restored only on an ordinary boot. Simulate the new registry here.
        Slimefun.getRegistry().getSlimefunItemIds().remove(data.getSfId());
        new BlockPreset();
        controller.loadBlockData(data);
        assertTrue(data.isDataLoaded());
        assertNotNull(data.getBlockMenu());
        assertFalse(controller.isInventoryMutationBlocked(location));
        assertFalse(controller.isMaintenanceMenuDeferred(data));
        assertArrayEquals(original, store.raw());
        assertTrue(controller.writes.isEmpty());
    }

    @Test
    void maintenanceLookupReleasesUtilityRequestAndDoesNotPollTheDatabase() throws Exception {
        store.put(validBytes());
        installMaintenanceFixture();
        var reads = new HeldReadExecutor();
        controller.readExecutor = reads;
        callbackTasks = new HeldReadExecutor();
        controller.callbackExecutor = callbackTasks;
        var loading = (Set<?>) field(StorageCacheUtils.class, "loadingData").get(null);
        try {
            StorageCacheUtils.requestLoad(data);
            assertTrue(loading.contains(data));
            assertNull(drainOldLoad(reads));
            assertFalse(loading.contains(data));
            StorageCacheUtils.requestLoad(data);
            assertTrue(reads.queued.isEmpty());
            assertFalse(loading.contains(data));
            assertTrue(controller.isInventoryMutationBlocked(location));
        } finally {
            loading.remove(data);
        }
    }

    @Test
    void nestedMaintenanceReadCannotSuppressTheCallingOwnersFailure() throws Exception {
        store.put(validBytes());
        installMaintenanceFixture();
        var parent = new SlimefunBlockData(location.clone().add(1, 0, 0), "OTHER_OWNER");
        chunk.addBlockCacheInternal(parent, false);
        controller.onRead = () -> controller.loadBlockData(data);
        var reads = new HeldReadExecutor();
        controller.readExecutor = reads;
        callbackTasks = new HeldReadExecutor();
        controller.callbackExecutor = callbackTasks;
        controller.loadBlockDataAsync(parent, staleLoadCallback());
        var failure = assertInstanceOf(IllegalStateException.class, drainOldLoad(reads));
        assertTrue(failure.getMessage().contains("load did not complete"));
        assertTrue(controller.isMaintenanceMenuDeferred(data));
        assertFalse(controller.isMaintenanceMenuDeferred(parent));
        assertTrue(controller.isInventoryMutationBlocked(parent.getLocation()));
        assertEquals(0, missingLoadCallbacks.get());
        assertEquals(0, successfulLoadCallbacks.get());
        assertTrue(controller.writes.isEmpty());
    }

    @Test
    void corruptRowsAndUnrelatedMissingPresetsStillFailDuringMaintenance() throws Exception {
        var item = installMaintenanceFixture();
        store.put(BAD);
        assertInstanceOf(IllegalStateException.class, drainOldLoad(queueOldLoad(StaleLoadEntry.BLOCK)));
        assertFalse(controller.isMaintenanceMenuDeferred(data));
        assertTrue(controller.isInventoryMutationBlocked(location));
        assertArrayEquals(BAD, store.raw());

        store.put(validBytes());
        org.mockito.Mockito.when(item.isHidden()).thenReturn(false);
        var failure = assertInstanceOf(IllegalStateException.class, drainOldLoad(queueOldLoad(StaleLoadEntry.BLOCK)));
        assertTrue(failure.getCause().getMessage().contains("inventory preset is unavailable for LIFECYCLE_BLOCK"));
        assertFalse(controller.isMaintenanceMenuDeferred(data));
        assertEquals(0, successfulLoadCallbacks.get());
        assertEquals(0, missingLoadCallbacks.get());
        assertTrue(controller.isInventoryMutationBlocked(location));
        assertTrue(controller.writes.isEmpty());
    }

    @ParameterizedTest
    @EnumSource(StaleLoadEntry.class)
    void loadedCallbackDeliveredAfterReplacementReportsNotFound(StaleLoadEntry entry) throws Exception {
        store.put(validBytes());
        var reads = queueOldLoad(entry);
        assertNull(reads.runNext());
        assertTrue(data.isDataLoaded());
        assertNotNull(data.getBlockMenu());
        assertEquals(1, callbackTasks.queued.size());
        assertEquals(0, successfulLoadCallbacks.get());
        assertEquals(0, missingLoadCallbacks.get());

        // The database read succeeded for this exact owner. Its callback has not been delivered yet.
        controller.removeBlock(location);
        var replacement = controller.createBlock(location, "LIFECYCLE_BLOCK");
        replacement.setData("callback-owner", "replacement");
        var menu = replacement.getBlockMenu();
        assertNotNull(menu);
        menu.replaceExistingItem(8, new ItemStack(Material.DIAMOND, 9));
        controller.saveBlockInventoryAsync(replacement).join();
        menu.markDirty();
        var snapshots =
                (Map<?, ?>) field(BlockDataController.class, "invSnapshots").get(controller);
        var snapshot = snapshots.get(replacement.getKey());
        assertNotNull(snapshot);
        int writes = controller.writes.size();
        int deletes = controller.deleted.size();

        drainCallbacks();

        assertAll(
                () -> assertEquals(0, successfulLoadCallbacks.get()),
                () -> assertEquals(1, missingLoadCallbacks.get()),
                () -> assertSame(replacement, controller.getBlockDataFromCache(location)),
                () -> assertEquals("replacement", replacement.getData("callback-owner")),
                () -> assertSame(menu, replacement.getBlockMenu()),
                () -> assertEquals(9, menu.getItemInSlot(8).getAmount()),
                () -> assertTrue(menu.isDirty()),
                () -> assertSame(snapshot, snapshots.get(replacement.getKey())),
                () -> assertFalse(controller.isInventoryMutationBlocked(location)),
                () -> assertEquals(writes, controller.writes.size()),
                () -> assertEquals(deletes, controller.deleted.size()));
    }

    @ParameterizedTest
    @EnumSource(StaleLoadEntry.class)
    void loadedCallbackDeliveredAfterShutdownReportsNotFound(StaleLoadEntry entry) throws Exception {
        store.put(validBytes());
        var reads = queueOldLoad(entry);
        assertNull(reads.runNext());
        assertTrue(data.isDataLoaded());
        assertEquals(1, callbackTasks.queued.size());
        // Model a worker that dequeued its callback before shutdown but has not entered the callback body.
        var dispatched = callbackTasks.queued.removeFirst();
        var completion = assertInstanceOf(Future.class, dispatched);
        controller.writeExecutor = new HeldReadExecutor();
        controller.shutdown();
        assertTrue(controller.isDestroyed());

        dispatched.run();
        assertDoesNotThrow(() -> completion.get(5, TimeUnit.SECONDS));
        assertEquals(0, successfulLoadCallbacks.get());
        assertEquals(1, missingLoadCallbacks.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void collectionLoadRetainsSubmittedMembershipThroughCallback(boolean mutateBeforeRead) throws Exception {
        store.put(validBytes());
        var other = new SlimefunBlockData(location.clone().add(1, 0, 0), "LIFECYCLE_BLOCK");
        chunk.addBlockCacheInternal(other, false);
        var requested = new ArrayList<>(List.of(data));
        var delivered = new AtomicReference<List<SlimefunBlockData>>();
        var reads = new HeldReadExecutor();
        controller.readExecutor = reads;
        callbackTasks = new HeldReadExecutor();
        controller.callbackExecutor = callbackTasks;
        controller.loadBlockDataAsync(requested, new IAsyncReadCallback<>() {
            @Override
            public void onResult(List<SlimefunBlockData> result) {
                successfulLoadCallbacks.incrementAndGet();
                delivered.set(List.copyOf(result));
                // Captured request membership must not make the callback's result read-only.
                result.clear();
            }

            @Override
            public void onResultNotFound() {
                missingLoadCallbacks.incrementAndGet();
            }
        });
        if (!mutateBeforeRead) assertNull(reads.runNext());
        requested.clear();
        requested.add(other);
        if (mutateBeforeRead) assertNull(reads.runNext());
        drainCallbacks();

        assertAll(
                () -> assertEquals(1, successfulLoadCallbacks.get()),
                () -> assertEquals(0, missingLoadCallbacks.get()),
                () -> assertEquals(List.of(data), delivered.get()),
                () -> assertTrue(data.isDataLoaded()),
                () -> assertFalse(other.isDataLoaded()),
                () -> assertSame(data, controller.getBlockDataFromCache(location)),
                () -> assertSame(other, controller.getBlockDataFromCache(other.getLocation())));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void requestLoadClearsMarkerAfterCurrentOrRetiredOwner(boolean retired) throws Exception {
        store.put(validBytes());
        var reads = new HeldReadExecutor();
        controller.readExecutor = reads;
        callbackTasks = new HeldReadExecutor();
        controller.callbackExecutor = callbackTasks;
        var loading = (Set<?>) field(StorageCacheUtils.class, "loadingData").get(null);
        assertFalse(loading.contains(data));
        try {
            StorageCacheUtils.requestLoad(data);
            StorageCacheUtils.requestLoad(data);
            assertTrue(loading.contains(data));
            assertEquals(1, reads.queued.size(), "A pending utility request must still deduplicate");
            SlimefunBlockData live = data;
            if (retired) {
                controller.removeBlock(location);
                live = controller.createBlock(location, "LIFECYCLE_BLOCK");
                live.setData("request-owner", "replacement");
            }

            Throwable readFailure = drainOldLoad(reads);
            assertTrue(readFailure == null || readFailure instanceof IllegalStateException);
            assertFalse(loading.contains(data), "Both success and not-found delivery must release the request marker");
            assertSame(live, controller.getBlockDataFromCache(location));
            if (retired) {
                assertFalse(data.isDataLoaded());
                assertNull(data.getBlockMenu());
                assertEquals("replacement", live.getData("request-owner"));
                assertFalse(controller.isInventoryMutationBlocked(location));
            } else {
                assertTrue(data.isDataLoaded());
                assertNotNull(data.getBlockMenu());
                assertEquals(37, data.getBlockMenu().getItemInSlot(8).getAmount());
            }
        } finally {
            // Preserve isolation even when reproducing a leaked production marker on the baseline.
            loading.remove(data);
            reads.shutdownNow();
            callbackTasks.shutdownNow();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void admittedMetadataSetterSettlesBeforeMoveCopiesItsGeneration(boolean delayedSaving) throws Exception {
        var source = new HeldMetadataBlockData(location, "LIFECYCLE_BLOCK");
        data = source;
        chunk.addBlockCacheInternal(source, true);
        store.put(validBytes());
        controller.loadBlockData(source);
        controller.setDelayedSavingEnable(delayedSaving);
        source.holdNextMutation = true;
        var setterFinished = new CompletableFuture<Void>();
        var releaseFinished = new CompletableFuture<Void>();
        var moveReturned = new CountDownLatch(1);
        Thread owner = Thread.currentThread();
        var setter = new Thread(
                () -> {
                    try {
                        source.setData(HeldMetadataBlockData.KEY, "admitted-value");
                        setterFinished.complete(null);
                    } catch (Throwable failure) {
                        setterFinished.completeExceptionally(failure);
                    }
                },
                "ordinary-metadata-setter");
        setter.setDaemon(true);
        var releaser = new Thread(
                () -> {
                    try {
                        var threads = ManagementFactory.getThreadMXBean();
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                        while (moveReturned.getCount() != 0) {
                            var state = threads.getThreadInfo(owner.threadId());
                            if (state != null
                                    && state.getThreadState() == Thread.State.BLOCKED
                                    && state.getLockOwnerId() == setter.threadId()
                                    && state.getLockInfo() != null
                                    && state.getLockInfo().getIdentityHashCode() == System.identityHashCode(source)) {
                                break;
                            }
                            if (System.nanoTime() >= deadline) {
                                throw new AssertionError("Owner did not reach the admitted setter or finish its move");
                            }
                            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
                        }
                        releaseFinished.complete(null);
                    } catch (Throwable failure) {
                        releaseFinished.completeExceptionally(failure);
                    } finally {
                        // Only the owner thread below performs relocation or touches Bukkit state.
                        source.releaseMutation.countDown();
                    }
                },
                "ordinary-metadata-release");
        releaser.setDaemon(true);
        Location target = location.clone().add(32, 0, 0);
        try {
            setter.start();
            assertTrue(source.beforeMutation.await(5, TimeUnit.SECONDS));
            releaser.start();
            boolean returnedBeforeSetterSubmission;
            try {
                controller.move(source, target);
                returnedBeforeSetterSubmission = source.submitted.getCount() != 0;
            } finally {
                moveReturned.countDown();
            }
            setterFinished.get(5, TimeUnit.SECONDS);
            releaseFinished.get(5, TimeUnit.SECONDS);
            var moved = controller.getBlockDataFromCache(target);
            assertNotNull(moved);
            assertNotSame(source, moved);

            assertAll(
                    () -> assertFalse(returnedBeforeSetterSubmission),
                    () -> assertEquals("admitted-value", moved.getData(HeldMetadataBlockData.KEY)),
                    () -> assertNull(controller.getBlockDataFromCache(location)),
                    () -> assertEquals(2, controller.writes.size()),
                    () -> assertEquals(
                            HeldMetadataBlockData.KEY,
                            controller.writes.getFirst().getString(FieldKey.DATA_KEY)),
                    () -> assertEquals(
                            LocationUtils.getLocKey(target),
                            controller.writes.getLast().getString(FieldKey.LOCATION)),
                    () -> assertEquals(1, controller.metadataSubmissions.size()),
                    () -> assertEquals(1, controller.blockRecordSubmissions.size()),
                    () -> assertEquals(0, controller.getPendingDelayedWriteTaskCount()));
        } finally {
            moveReturned.countDown();
            source.releaseMutation.countDown();
            setter.join(5000L);
            if (releaser.isAlive()) releaser.join(5000L);
            assertFalse(setter.isAlive());
            assertFalse(releaser.isAlive());
        }
    }

    private HeldReadExecutor queueOldLoad(StaleLoadEntry entry) {
        assertFalse(data.isDataLoaded());
        var reads = new HeldReadExecutor();
        controller.readExecutor = reads;
        callbackTasks = new HeldReadExecutor();
        controller.callbackExecutor = callbackTasks;
        switch (entry) {
            case BLOCK -> controller.loadBlockDataAsync(data, staleLoadCallback());
            case GENERIC -> controller.loadDataAsync(data, staleLoadCallback());
            case COLLECTION -> controller.loadBlockDataAsync(List.of(data), staleLoadCallback());
        }
        assertEquals(1, reads.queued.size());
        assertFalse(data.isDataLoaded());
        return reads;
    }

    private <T> IAsyncReadCallback<T> staleLoadCallback() {
        return new IAsyncReadCallback<>() {
            @Override
            public void onResult(T result) {
                successfulLoadCallbacks.incrementAndGet();
            }

            @Override
            public void onResultNotFound() {
                missingLoadCallbacks.incrementAndGet();
            }
        };
    }

    private Throwable drainOldLoad(HeldReadExecutor reads) throws Exception {
        Throwable failure = reads.runNext();
        drainCallbacks();
        return failure;
    }

    private void drainCallbacks() throws Exception {
        while (!callbackTasks.queued.isEmpty()) {
            assertNull(callbackTasks.runNext());
        }
    }

    @Test
    void universalUuidGuardSurvivesCacheEvictionAndProtectsItsKnownPosition() throws Exception {
        var universal = failUniversal(true, LocationUtils.getLocKey(location));
        assertNull(controller.getUniversalDataFromCache(universal.getUUID()));
        assertTrue(controller.isInventoryMutationBlocked(location));
        assertThrows(IllegalStateException.class, () -> controller.removeUniversalBlockData(universal.getUUID()));
        assertThrows(IllegalStateException.class, () -> controller.removeUniversalBlockDirectly(universal.getUUID()));
        assertThrows(
                IllegalStateException.class,
                () -> controller.createUniversalData(universal.getUUID(), "LIFECYCLE_UNIVERSAL"));
        assertThrows(
                IllegalStateException.class, () -> controller.createUniversalBlock(location, "LIFECYCLE_UNIVERSAL"));
        assertThrows(IllegalStateException.class, () -> controller.removeUniversalBlockData(location));
        assertThrows(
                IllegalStateException.class,
                () -> controller.move(universal, location.clone().add(1, 0, 0)));
        assertThrows(IllegalStateException.class, () -> controller.removeAllDataInChunk(location.getChunk()));
        assertFalse(universal.isPendingRemove());
        assertEquals(LocationUtils.getLocKey(location), universal.getKnownLocationKey());
        assertArrayEquals(BAD, store.raw());
        assertTrue(controller.deleted.isEmpty());
        assertTrue(controller.writes.isEmpty());
    }

    @Test
    void historicalUniversalLocationProtectsTheBlockEvenWithoutACachedAnchor() throws Exception {
        var universal = failUniversal(false, LocationUtils.locationToString(location));
        assertTrue(controller.isInventoryMutationBlocked(location));
        assertThrows(IllegalStateException.class, () -> controller.createBlock(location, "LIFECYCLE_BLOCK"));
        store.put(validBytes());
        controller.loadUniversalData(universal);
        assertFalse(controller.isInventoryMutationBlocked(location));
        assertTrue(universal.isDataLoaded());
        assertEquals(37, universal.getMenuContents()[8].getAmount());
        assertEquals(
                LocationUtils.getLocKey(location),
                LocationUtils.getLocKey(universal.getLastPresent().toLocation()));
    }

    @Test
    void twoUniversalOwnersAtOnePositionRequireTwoSuccessfulRecoveries() throws Exception {
        var first = failUniversal(true, LocationUtils.getLocKey(location));
        var second = failUniversal(true, LocationUtils.getLocKey(location));
        store.put(validBytes());
        controller.loadUniversalData(first);
        assertTrue(controller.isInventoryMutationBlocked(location));
        controller.loadUniversalData(second);
        assertFalse(controller.isInventoryMutationBlocked(location));
    }

    @Test
    void guardIsActiveDuringAnInProgressReadBeforeAnyFailureIsKnown() throws Exception {
        store.put(validBytes());
        controller.onRead = () -> {
            assertTrue(controller.isInventoryMutationBlocked(location));
            assertThrows(IllegalStateException.class, () -> controller.removeBlock(location));
            assertSame(data, controller.getBlockDataFromCache(location));
        };
        controller.loadBlockData(data);
        assertFalse(controller.isInventoryMutationBlocked(location));
        assertTrue(controller.deleted.isEmpty());
    }

    @Test
    void protectedPlayerBreakAndPlacementAreCancelledBeforeAnySideEffects() throws Exception {
        failBlockLoad();
        // Permit listener registration without starting production services. The test
        // invokes the real handlers directly, then restores the fixture's original state.
        var plugin = Slimefun.instance();
        var enabled = field(JavaPlugin.class, "isEnabled");
        boolean wasEnabled = enabled.getBoolean(plugin);
        BlockListener listener;
        try {
            enabled.setBoolean(plugin, true);
            listener = new BlockListener(plugin);
        } finally {
            enabled.setBoolean(plugin, wasEnabled);
        }
        org.bukkit.event.HandlerList.unregisterAll(listener);
        Player player = server.addPlayer();
        Block block = location.getBlock();
        var broken = new BlockBreakEvent(block, player);
        listener.onBlockBreak(broken);
        assertTrue(broken.isCancelled());
        assertFalse(data.isPendingRemove());
        var placed = new BlockPlaceEvent(
                block,
                block.getState(),
                block.getRelative(0, -1, 0),
                new ItemStack(Material.STONE),
                player,
                true,
                EquipmentSlot.HAND);
        listener.onBlockPlaceExisting(placed);
        assertTrue(placed.isCancelled());
        placed.setCancelled(false);
        listener.onBlockPlace(placed);
        assertTrue(placed.isCancelled());
        assertEquals(Material.STONE, block.getType());
        assertGuardedBlockUntouched();
    }

    @Test
    void validMigrationUsesPrivatePreflightWithoutLiftingThePublicSourceGuard() throws Exception {
        failBlockLoad();
        controller.beforeUniversalRecord = () -> {
            assertTrue(controller.isInventoryMutationBlocked(location));
            assertThrows(IllegalStateException.class, () -> controller.removeBlock(location));
        };
        var method = BlockDataController.class.getDeclaredMethod(
                "migrateUniversalData", Location.class, String.class, List.class, List.class);
        method.setAccessible(true);
        method.invoke(
                controller,
                location,
                "LIFECYCLE_UNIVERSAL",
                List.of(),
                List.of(StoredInventoryReaderTest.row("8", validBytes())));
        assertEquals(1, controller.getAllLoadedUniversalData().size());
        var migrated = controller.getAllLoadedUniversalData().iterator().next();
        assertEquals("LIFECYCLE_UNIVERSAL", migrated.getSfId());
        assertEquals(37, migrated.getMenuContents()[8].getAmount());
        assertEquals(0, controller.deleted.size(), "The atomic adapter contract already retired the source");
        assertNotNull(controller.committedMigration);
        assertTrue(
                controller.isInventoryMutationBlocked(location),
                "Only the complete outer loader may release the source guard");
        assertTrue(data.isInventoryPersistenceRetired(), "Committed migration must retire the old source generation");
        assertNull(controller.getBlockDataFromCache(location));
        int writes = controller.writes.size();
        int deletes = controller.deleted.size();
        int inventoryWrites = controller.inventorySubmissions.size();
        int metadataWrites = controller.metadataSubmissions.size();
        // Retained addon/ticker references cannot submit data after the source
        // row has been removed by the migration transaction.
        controller.saveBlockInventoryAsync(data).join();
        data.scheduleUpdateData("late-source-callback");
        assertEquals(writes, controller.writes.size());
        assertEquals(deletes, controller.deleted.size());
        assertEquals(inventoryWrites, controller.inventorySubmissions.size());
        assertEquals(metadataWrites, controller.metadataSubmissions.size());
        // This test intercepts the atomic adapter boundary; separate production-adapter tests exercise persistence
        // ordering.
    }

    private void failBlockLoad() throws Exception {
        store.put(BAD);
        assertThrows(IllegalStateException.class, () -> controller.loadBlockData(data));
        assertGuardedBlockUntouched();
    }

    private SlimefunUniversalBlockData failUniversal(boolean cached, String savedLocation) throws Exception {
        var universal = cached
                ? new SlimefunUniversalBlockData(UUID.randomUUID(), "LIFECYCLE_UNIVERSAL", location)
                : new SlimefunUniversalBlockData(UUID.randomUUID(), "LIFECYCLE_UNIVERSAL");
        universal.initTraits();
        controller.savedLocation = savedLocation;
        store.put(BAD);
        assertThrows(IllegalStateException.class, () -> controller.loadUniversalData(universal));
        return universal;
    }

    private void assertGuardedBlockUntouched() throws Exception {
        assertTrue(controller.isInventoryMutationBlocked(location));
        assertSame(data, controller.getBlockDataFromCache(location));
        assertFalse(data.isPendingRemove());
        assertFalse(data.isDataLoaded());
        assertTrue(controller.deleted.isEmpty());
        assertTrue(controller.directDeletes.isEmpty());
        assertTrue(controller.writes.isEmpty());
        assertArrayEquals(BAD, store.raw());
        assertTrue(Slimefun.getTickerTask().getTickLocations().isEmpty());
    }

    private byte[] validBytes() {
        return ItemStackDataCodec.serialize(StoredInventoryReaderTest.item());
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private record MetadataSubmission(ScopeKey scope, RecordKey key, boolean forceScope, boolean deletion) {}

    private record InventorySubmission(RecordKey key, RecordSet record) {}

    private static final class RecordingController extends BlockDataController {
        final Store store;
        final List<RecordSet> writes = new ArrayList<>();
        final List<MetadataSubmission> metadataSubmissions = new ArrayList<>();
        final List<MetadataSubmission> blockRecordSubmissions = new ArrayList<>();
        final List<InventorySubmission> inventorySubmissions = new ArrayList<>();
        CompletableFuture<Void> inventoryCompletion = CompletableFuture.completedFuture(null);
        boolean rejectMetadataSubmissions;
        boolean rejectRelocationParentSubmissions;
        ScopeKey pendingMoveScope;
        int blockMoveAtWriteGateCheck;
        int moveWriteGateChecks;
        Runnable duringRelocationSubmission;
        int relocationParentSubmissionAttempts;
        DataScope rejectValidationScope;
        final List<RecordKey> deleted = new ArrayList<>();
        final List<RecordKey> directDeletes = new ArrayList<>();
        final List<Runnable> queued = new ArrayList<>();
        String savedLocation;
        Runnable onRead;
        Runnable beforeUniversalRecord;
        BlockStorageMigration committedMigration;

        RecordingController(Store store) {
            this.store = store;
        }

        @Override
        protected boolean runIfWriteScopesIdle(Predicate<ScopeKey> filter, Runnable action) {
            moveWriteGateChecks++;
            if (pendingMoveScope != null
                    && (blockMoveAtWriteGateCheck == 0 || moveWriteGateChecks == blockMoveAtWriteGateCheck)
                    && filter.test(pendingMoveScope)) {
                return false;
            }
            return super.runIfWriteScopesIdle(filter, action);
        }

        @Override
        protected void validateRecordKey(RecordKey key) {
            if (key.getScope() == rejectValidationScope) {
                throw new UnsupportedOperationException("controlled unsupported literal selector");
            }
            SqlCondition.build(key, SqlCondition.Dialect.SQLITE);
        }

        @Override
        protected List<RecordSet> getData(RecordKey key) {
            if (onRead != null) {
                var task = onRead;
                onRead = null;
                task.run();
            }
            if (key.getScope() == DataScope.BLOCK_RECORD
                    && key.getConditions().size() == 1
                    && key.getConditions().getFirst().getFirstValue() == FieldKey.LOCATION) {
                return store.owner(key.getConditions().getFirst().getSecondValue());
            }
            if (committedMigration != null && key.getScope() == DataScope.UNIVERSAL_INVENTORY) {
                return committedMigration.inventory().entrySet().stream()
                        .map(entry -> StoredInventoryReaderTest.row(String.valueOf(entry.getKey()), entry.getValue()))
                        .toList();
            }
            if (committedMigration != null && key.getScope() == DataScope.UNIVERSAL_DATA) {
                return committedMigration.destinationData().entrySet().stream()
                        .map(entry -> {
                            var row = new RecordSet();
                            row.put(FieldKey.DATA_KEY, entry.getKey());
                            row.put(FieldKey.DATA_VALUE, entry.getValue());
                            return row;
                        })
                        .toList();
            }
            if (key.getScope() == DataScope.BLOCK_INVENTORY || key.getScope() == DataScope.UNIVERSAL_INVENTORY) {
                return List.of(StoredInventoryReaderTest.row("8", store.raw()));
            }
            if (key.getScope() == DataScope.UNIVERSAL_DATA && savedLocation != null) {
                var row = new RecordSet();
                row.put(FieldKey.DATA_KEY, "location");
                row.put(FieldKey.DATA_VALUE, DataUtils.blockDataBase64(savedLocation));
                return List.of(row);
            }
            return List.of();
        }

        @Override
        protected CompletableFuture<Void> persistUniversalMigration(BlockStorageMigration migration) {
            if (beforeUniversalRecord != null) beforeUniversalRecord.run();
            committedMigration = migration;
            return CompletableFuture.completedFuture(null);
        }

        @Override
        protected CompletableFuture<Void> scheduleWriteTaskWithCompletion(
                ScopeKey scope, RecordKey key, RecordSet record, boolean serial) {
            if (key.getScope() == DataScope.BLOCK_RECORD
                    && key.getFields().equals(Set.of(FieldKey.LOCATION, FieldKey.CHUNK))
                    && key.getConditions().size() == 1
                    && key.getConditions().getFirst().getFirstValue() == FieldKey.LOCATION) {
                relocationParentSubmissionAttempts++;
                if (rejectRelocationParentSubmissions) {
                    throw new RejectedExecutionException("controlled ordinary relocation parent rejection");
                }
                if (duringRelocationSubmission != null) duringRelocationSubmission.run();
            }
            if (key.getScope() == DataScope.UNIVERSAL_RECORD && beforeUniversalRecord != null)
                beforeUniversalRecord.run();
            if (isMetadataScope(key.getScope())) {
                if (rejectMetadataSubmissions) {
                    throw new IllegalStateException("controlled metadata submission failure");
                }
                metadataSubmissions.add(new MetadataSubmission(scope, key, serial, false));
            }
            if (key.getScope() == DataScope.BLOCK_RECORD) {
                blockRecordSubmissions.add(new MetadataSubmission(scope, key, serial, false));
            }
            writes.add(record);
            if (key.getScope() == DataScope.BLOCK_INVENTORY) {
                inventorySubmissions.add(new InventorySubmission(key, record));
                return inventoryCompletion;
            }
            return CompletableFuture.completedFuture(null);
        }

        @Override
        protected CompletableFuture<Void> scheduleDeleteTaskWithCompletion(
                ScopeKey scope, RecordKey key, boolean serial) {
            if (isMetadataScope(key.getScope())) {
                if (rejectMetadataSubmissions) {
                    throw new IllegalStateException("controlled metadata submission failure");
                }
                metadataSubmissions.add(new MetadataSubmission(scope, key, serial, true));
            }
            deleted.add(key);
            if (key.getScope() == DataScope.BLOCK_INVENTORY) {
                inventorySubmissions.add(new InventorySubmission(key, null));
                return inventoryCompletion;
            }
            return CompletableFuture.completedFuture(null);
        }

        private static boolean isMetadataScope(DataScope scope) {
            return scope == DataScope.BLOCK_DATA || scope == DataScope.UNIVERSAL_DATA || scope == DataScope.CHUNK_DATA;
        }

        @Override
        protected void deleteData(RecordKey key) {
            directDeletes.add(key);
        }

        @Override
        protected void scheduleWriteTask(Runnable task) {
            queued.add(task);
        }
    }

    /** Deterministically holds the real submitted read body without replacing controller scheduling. */
    private static final class HeldReadExecutor extends AbstractExecutorService {
        final List<Runnable> queued = new ArrayList<>();
        private boolean stopped;

        @Override
        public void execute(Runnable task) {
            if (stopped) throw new RejectedExecutionException("Held read executor is closed");
            queued.add(task);
        }

        Throwable runNext() throws Exception {
            assertFalse(queued.isEmpty());
            var task = queued.removeFirst();
            var completion = assertInstanceOf(Future.class, task);
            task.run();
            try {
                completion.get(5, TimeUnit.SECONDS);
                return null;
            } catch (ExecutionException failure) {
                return failure.getCause();
            }
        }

        @Override
        public void shutdown() {
            stopped = true;
        }

        @Override
        public List<Runnable> shutdownNow() {
            stopped = true;
            var remaining = List.copyOf(queued);
            queued.clear();
            return remaining;
        }

        @Override
        public boolean isShutdown() {
            return stopped;
        }

        @Override
        public boolean isTerminated() {
            return stopped && queued.isEmpty();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return isTerminated();
        }
    }

    private static final class HeldMetadataBlockData extends SlimefunBlockData {
        static final String KEY = "admitted-before-move";
        final CountDownLatch beforeMutation = new CountDownLatch(1);
        final CountDownLatch releaseMutation = new CountDownLatch(1);
        final CountDownLatch submitted = new CountDownLatch(1);
        volatile boolean holdNextMutation;

        HeldMetadataBlockData(Location location, String id) {
            super(location, id);
        }

        @Override
        protected void setCacheInternal(String key, String value, boolean override) {
            if (holdNextMutation && KEY.equals(key)) {
                assertTrue(Thread.holdsLock(this), "The metadata setter must retain its existing owner monitor");
                holdNextMutation = false;
                beforeMutation.countDown();
                try {
                    assertTrue(releaseMutation.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(failure);
                }
            }
            super.setCacheInternal(key, value, override);
        }

        @Override
        public void scheduleUpdateData(String key) {
            super.scheduleUpdateData(key);
            if (KEY.equals(key)) submitted.countDown();
        }
    }

    private static final class BlockPreset extends BlockMenuPreset {
        Runnable onInitialize;

        BlockPreset() {
            super("LIFECYCLE_BLOCK", "Existing machine");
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
        public void newInstance(BlockMenu menu, Location location) {
            if (onInitialize != null) {
                onInitialize.run();
            }
        }
    }

    private static final class UniversalPreset extends UniversalMenuPreset {
        UniversalPreset() {
            super("LIFECYCLE_UNIVERSAL", "Existing universal machine");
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
            try (var sql = connection.createStatement()) {
                sql.execute("CREATE TABLE item (slot INTEGER PRIMARY KEY, bytes BLOB NOT NULL)");
                sql.execute("CREATE TABLE block_owner (location TEXT PRIMARY KEY, sf_id TEXT NOT NULL)");
            }
        }

        void putOwner(Location location, String id) throws Exception {
            try (var sql = connection.prepareStatement("INSERT OR REPLACE INTO block_owner VALUES (?,?)")) {
                sql.setString(1, LocationUtils.getLocKey(location));
                sql.setString(2, id);
                sql.executeUpdate();
            }
        }

        List<RecordSet> owner(String location) {
            try (var sql = connection.prepareStatement("SELECT sf_id FROM block_owner WHERE location=?")) {
                sql.setString(1, location);
                try (var rows = sql.executeQuery()) {
                    if (!rows.next()) return List.of();
                    var record = new RecordSet();
                    record.put(FieldKey.SLIMEFUN_ID, rows.getString(1));
                    return List.of(record);
                }
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        }

        void put(byte[] bytes) throws Exception {
            try (var sql = connection.prepareStatement("INSERT OR REPLACE INTO item VALUES (8,?)")) {
                sql.setBytes(1, bytes);
                sql.executeUpdate();
            }
        }

        byte[] raw() {
            try (var sql = connection.createStatement();
                    var rows = sql.executeQuery("SELECT bytes FROM item WHERE slot=8")) {
                return rows.next() ? rows.getBytes(1) : null;
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        }

        void reopen() throws Exception {
            connection.close();
            connection = DriverManager.getConnection(jdbc);
        }

        @Override
        public void close() throws Exception {
            connection.close();
        }
    }
}
