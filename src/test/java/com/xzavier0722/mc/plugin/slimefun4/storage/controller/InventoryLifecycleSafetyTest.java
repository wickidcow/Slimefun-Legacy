package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.*;

import city.norain.slimefun4.api.menu.UniversalMenu;
import city.norain.slimefun4.api.menu.UniversalMenuPreset;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon.SqlCondition;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.BlockStorageMigration;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.ScopeKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.DelayedTask;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.DataUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.ItemStackDataCodec;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.core.networks.NetworkManager;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.listeners.BlockListener;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
