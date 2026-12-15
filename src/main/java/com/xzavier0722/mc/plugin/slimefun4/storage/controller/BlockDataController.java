package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import city.norain.slimefun4.api.menu.UniversalMenu;
import city.norain.slimefun4.api.menu.UniversalMenuPreset;
import city.norain.slimefun4.utils.InventoryUtil;
import city.norain.slimefun4.utils.StringUtil;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.IDataSourceAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.callback.IAsyncReadCallback;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.BlockStorageMigration;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.ScopeKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.attributes.UniversalBlock;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.attributes.UniversalDataTrait;
import com.xzavier0722.mc.plugin.slimefun4.storage.event.SlimefunChunkDataLoadEvent;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.DelayedSavingLooperTask;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.DelayedTask;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.DataUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.InvSnapshot;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.InvStorageUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelCheckpointHandoff;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelCheckpointPlanner;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelOperation;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.AGenerator;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import me.mrCookieSlime.Slimefun.api.inventory.DirtyChestMenu;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;

/**
 * 方块数据控制器
 * <p>
 * 用于管理区块中的 Slimefun 方块数据
 * <p>
 * {@link SlimefunBlockData}
 * {@link SlimefunUniversalData}
 *
 * @author Xzavier0722
 * @author NoRainCity
 */
public class BlockDataController extends ADataController {
    /**
     * 延迟写数据任务队列
     */
    private final Map<LinkedKey, DelayedTask> delayedWriteTasks;
    /**
     * 区块数据缓存
     */
    private final Map<String, SlimefunChunkData> loadedChunk;
    /**
     * 通用数据缓存
     */
    private final Map<UUID, SlimefunUniversalData> loadedUniversalData;
    /** Bounded, advisory hints only: authoritative universal storage remains loadedUniversalData. */
    private final UniversalBlockLocationHints universalBlockLocationHints;
    /**
     * 方块物品栏快照
     */
    private final Map<String, InvSnapshot> invSnapshots;
    /** Serializes acknowledgement-aware inventory save batches per block/universal inventory. */
    private final Map<String, CompletableFuture<Void>> inventorySaveChains;
    /** Marks persisted inventory baselines that may be partially applied after a failed batch. */
    private final Set<String> uncertainInventoryBaselines;
    /** Retained until a complete retry succeeds; never cleared by an attempted save. */
    private final Set<String> incompleteInventoryLoads = ConcurrentHashMap.newKeySet();
    /** Exact ordinary load attempts; an obsolete reader must not release a successor's recovery hold. */
    private final Map<String, Object> incompleteBlockInventoryLoads = new ConcurrentHashMap<>();
    /** Requests from energy, cargo and menu cache misses share one read per current block object. */
    private final Set<SlimefunBlockData> pendingBlockDemands = ConcurrentHashMap.newKeySet();
    /** Maps known universal positions while their UUID's inventory is incomplete; never loads chunks. */
    private final InventoryRecoveryLocations inventoryRecoveryLocations = new InventoryRecoveryLocations();
    /** Retains a destination UUID when commit acknowledgement or activation needs a retry. */
    private final Map<String, PendingUniversalMigration> pendingUniversalMigrations = new ConcurrentHashMap<>();
    /**
     * 全局控制器加载数据锁
     *
     * {@link ScopedLock}
     */
    private final ScopedLock lock;
    /**
     * 延时加载模式标志
     */
    private boolean enableDelayedSaving = false;

    private int delayedSecond = 0;
    private TaskHandle looperTask;
    /**
     * 区块数据加载模式
     * {@link ChunkDataLoadMode}
     */
    private ChunkDataLoadMode chunkDataLoadMode;

    /**
     * 初始化加载中标志
     */
    BlockDataController() {
        super(DataType.BLOCK_STORAGE);
        delayedWriteTasks = new ConcurrentHashMap<>();
        loadedChunk = new ConcurrentHashMap<>();
        loadedUniversalData = new ConcurrentHashMap<>();
        universalBlockLocationHints = new UniversalBlockLocationHints();
        invSnapshots = new ConcurrentHashMap<>();
        inventorySaveChains = new ConcurrentHashMap<>();
        uncertainInventoryBaselines = ConcurrentHashMap.newKeySet();
        lock = new ScopedLock();
    }

    /**
     * 初始化数据控制器
     *
     * @param dataAdapter    使用的 {@link IDataSourceAdapter}
     * @param maxReadThread  最大数据库读线程数
     * @param maxWriteThread 最大数据库写线程数
     */
    @Override
    public void init(IDataSourceAdapter<?> dataAdapter, int maxReadThread, int maxWriteThread) {
        super.init(dataAdapter, maxReadThread, maxWriteThread);
        this.chunkDataLoadMode = Slimefun.getDatabaseManager().getChunkDataLoadMode();
        initLoadData();
    }

    /**
     * 初始化加载数据
     */
    private void initLoadData() {
        switch (chunkDataLoadMode) {
            case LOAD_WITH_CHUNK -> loadLoadedChunks();
            case LOAD_ON_STARTUP -> loadLoadedWorlds();
        }

        Slimefun.getSchedulerService().runLater(this::loadUniversalRecord, 1L);
    }

    /**
     * 加载所有服务器已加载的世界中的数据
     */
    private void loadLoadedWorlds() {
        Slimefun.getSchedulerService()
                .runLater(
                        () -> {
                            for (var world : Bukkit.getWorlds()) {
                                loadWorld(world);
                            }
                        },
                        1L);
    }

    /**
     * 加载所有服务器已加载的世界区块中的数据
     */
    private void loadLoadedChunks() {
        Slimefun.getSchedulerService()
                .runLater(
                        () -> {
                            for (var world : Bukkit.getWorlds()) {
                                if (Slimefun.getSchedulerService().isFolia()) {
                                    scheduleExistingLoadedChunks(world);
                                } else {
                                    for (var chunk : world.getLoadedChunks()) {
                                        loadChunk(chunk, false, true);
                                    }
                                }
                            }
                        },
                        1L);
    }

    private void scheduleExistingLoadedChunks(World world) {
        var chunkKeys = new HashSet<String>();
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addField(FieldKey.CHUNK);
        key.addPrefixCondition(FieldKey.CHUNK, world.getName() + ";");
        getData(key, true).forEach(data -> chunkKeys.add(data.getString(FieldKey.CHUNK)));

        key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addField(FieldKey.CHUNK);
        key.addPrefixCondition(FieldKey.CHUNK, world.getName() + ";");
        getData(key, true).forEach(data -> chunkKeys.add(data.getString(FieldKey.CHUNK)));

        chunkKeys.forEach(cKey -> scheduleExistingLoadedChunk(world, cKey));
    }

    private void scheduleExistingLoadedChunk(World world, String cKey) {
        try {
            var coordinates = cKey.split(";")[1].split(":");
            int chunkX = Integer.parseInt(coordinates[0]);
            int chunkZ = Integer.parseInt(coordinates[1]);
            var anchor = new Location(world, chunkX << 4, 0, chunkZ << 4);
            var task = Slimefun.getSchedulerService().runAt(anchor, () -> {
                if (world.isChunkLoaded(chunkX, chunkZ)) {
                    loadChunk(world.getChunkAt(chunkX, chunkZ, false), false, true);
                }
            });
            if (task.isCancelled()) {
                logger.log(
                        Level.WARNING,
                        "Skipped loaded-chunk Slimefun data bootstrap because scheduling was rejected: {0}",
                        cKey);
            }
        } catch (RuntimeException failure) {
            logger.log(
                    Level.WARNING,
                    "Unable to resolve loaded Slimefun chunk key during Folia startup: " + cKey,
                    failure);
        }
    }

    /**
     * 初始化延时加载任务
     *
     * @param p               插件实例
     * @param delayedSecond   首次执行延时
     * @param forceSavePeriod 强制保存周期
     */
    public void initDelayedSaving(Plugin p, int delayedSecond, int forceSavePeriod) {
        checkDestroy();
        if (delayedSecond < 1 || forceSavePeriod < 1) {
            throw new IllegalArgumentException("save period second must be greater than 0!");
        }
        enableDelayedSaving = true;
        this.delayedSecond = delayedSecond;
        looperTask = Slimefun.getSchedulerService()
                .runAsyncAtFixedRate(createDelayedSavingLooper(forceSavePeriod), 20L, 20L);
    }

    /**
     * Observes known read holds and pending migrations without loading worlds/items or changing
     * guards. The bounded sample is weakly consistent with concurrent loading, not a safety barrier.
     */
    public InventoryRecoverySnapshot getInventoryRecoverySnapshot() {
        var snapshot = new InventoryRecoverySnapshot.Collector();
        Set<String> incompleteOwners = new HashSet<>(incompleteInventoryLoads);
        incompleteOwners.addAll(incompleteBlockInventoryLoads.keySet());
        incompleteOwners.forEach(owner -> snapshot.add(
                owner.indexOf(';') >= 0
                        ? InventoryRecoverySnapshot.Kind.BLOCK_LOAD
                        : InventoryRecoverySnapshot.Kind.UNIVERSAL_LOAD,
                owner,
                null));
        pendingUniversalMigrations.forEach((owner, pending) -> snapshot.add(
                InventoryRecoverySnapshot.Kind.UNIVERSAL_MIGRATION,
                owner,
                pending.plan.destination().toString()));
        return snapshot.build();
    }

    public boolean isDelayedSavingEnabled() {
        return enableDelayedSaving;
    }

    /** Creates the same looper used by delayed saving, with replacement-safe queue completion. */
    DelayedSavingLooperTask createDelayedSavingLooper(int forceSavePeriod) {
        return DelayedSavingLooperTask.withTaskCompletion(
                forceSavePeriod,
                () -> new HashMap<>(delayedWriteTasks),
                (key, completedTask) -> delayedWriteTasks.remove(key, completedTask));
    }

    /**
     * Returns how many delayed-saving mutations are currently waiting to enter the normal write queue.
     *
     * <p>This is a read-only point-in-time diagnostic value. It is intended for storage health checks and must not be
     * treated as a transaction barrier.
     *
     * @return the number of currently deferred write tasks
     */
    public int getPendingDelayedWriteTaskCount() {
        return delayedWriteTasks.size();
    }

    public void setDelayedSavingEnable(boolean isEnable) {
        enableDelayedSaving = isEnable;
    }

    /**
     * 在指定位置创建一个新的 Slimefun 方块数据
     *
     * @param l    Slimefun 方块位置 {@link Location}
     * @param sfId Slimefun 物品 ID {@link SlimefunItem#getId()}
     * @return 方块数据, {@link SlimefunBlockData}
     */
    @Nonnull
    public SlimefunBlockData createBlock(Location l, String sfId) {
        checkDestroy();
        requireMutableBlockLocation(l);
        var sfItem = SlimefunItem.getById(sfId);

        if (sfItem instanceof UniversalBlock) {
            throw new IllegalArgumentException("Cannot create normal block data on UniversalBlock!");
        }

        var re = getChunkDataCache(l.getChunk(), true).createBlockData(l, sfId);
        if (Slimefun.getRegistry().getTickerBlocks().contains(sfId)) {
            Slimefun.getTickerTask().enableTicker(l);
        }
        return re;
    }

    /**
     * 创建一个新的 Slimefun 通用数据
     * <br/>
     * 提供一个可供读写的 KV 存储 Map
     *
     * @param sfId Slimefun 物品 ID {@link SlimefunItem#getId()}
     * @return 通用数据, {@link SlimefunUniversalData}
     */
    @Nonnull
    public SlimefunUniversalData createUniversalData(String sfId) {
        return createUniversalData(UUID.randomUUID(), sfId);
    }

    /**
     * 创建一个新的 Slimefun 通用数据
     * 提供一个可供读写的 KV 存储 Map
     *
     * @param uuid 通用数据的识别 UUID
     * @param sfId Slimefun 物品 ID {@link SlimefunItem#getId()}
     * @return 通用数据, {@link SlimefunUniversalData}
     */
    @Nonnull
    public SlimefunUniversalData createUniversalData(UUID uuid, String sfId) {
        checkDestroy();
        requireCompleteInventoryLoad(uuid.toString());

        if (getUniversalDataFromCache(uuid) != null || getUniversalData(uuid) != null) {
            throw new IllegalArgumentException("A universal data with this UUID already exists: " + uuid);
        }

        var uniData = new SlimefunUniversalData(uuid, sfId);

        uniData.setIsDataLoaded(true);

        loadedUniversalData.put(uuid, uniData);

        Slimefun.getDatabaseManager().getBlockDataController().saveUniversalData(uniData);

        return uniData;
    }

    /**
     * 在指定位置创建一个新的 Slimefun 通用方块数据
     *
     * @param l    Slimefun 方块位置 {@link Location}
     * @param sfId Slimefun 物品 ID {@link SlimefunItem#getId()}
     * @return 通用方块数据, {@link SlimefunUniversalBlockData}
     */
    @Nonnull
    @ParametersAreNonnullByDefault
    public SlimefunUniversalBlockData createUniversalBlock(Location l, String sfId) {
        checkDestroy();
        requireMutableBlockLocation(l);
        return createUniversalBlockAfterPreflight(l, sfId);
    }

    // Private to the controller: the normal API checks recovery state first. The migration
    // caller has separately decoded its source and must keep that source's read guard active.
    private SlimefunUniversalBlockData createUniversalBlockAfterPreflight(Location l, String sfId) {
        var uuid = UUID.randomUUID();
        var uniData = new SlimefunUniversalBlockData(uuid, sfId, l);

        uniData.setIsDataLoaded(true);

        uniData.initTraits();

        loadedUniversalData.put(uuid, uniData);

        var preset = UniversalMenuPreset.getPreset(sfId);
        if (preset != null) {
            uniData.setMenu(new UniversalMenu(preset, uuid, l));
        }

        if (Slimefun.getRegistry().getTickerBlocks().contains(sfId)) {
            Slimefun.getTickerTask().enableTicker(l, uuid);
        }

        Slimefun.getDatabaseManager().getBlockDataController().saveUniversalData(uniData);

        if (Slimefun.getBlockDataService().isTileEntity(l.getBlock().getType())) {
            Slimefun.getBlockDataService().updateUniversalDataUUID(l.getBlock(), uniData.getKey());
        }

        uniData.initLastPresent();
        universalBlockLocationHints.remember(LocationUtils.getLocKey(l), uuid);

        return uniData;
    }

    void saveNewBlock(Location l, String sfId) {
        requireMutableBlockLocation(l);
        var lKey = LocationUtils.getLocKey(l);

        var key = new RecordKey(DataScope.BLOCK_RECORD);
        // key.addCondition(FieldKey.LOCATION, lKey);

        var data = new RecordSet();
        data.put(FieldKey.LOCATION, lKey);
        data.put(FieldKey.CHUNK, LocationUtils.getChunkKey(l.getChunk()));
        data.put(FieldKey.SLIMEFUN_ID, sfId);

        var scopeKey = new LocationKey(DataScope.NONE, l);
        removeDelayedDataUpdates(scopeKey); // Shouldn't have.. But for safe..
        scheduleWriteTask(scopeKey, key, data, true);
    }

    /**
     * 立即计划保存一个通用数据
     *
     * @param universalData 欲写入数据库保存的通用数据
     */
    void saveUniversalData(SlimefunUniversalData universalData) {
        requireCompleteInventoryLoad(universalData.getKey());
        var uuid = universalData.getKey();
        var sfId = universalData.getSfId();
        var traitsStr = StringUtil.getTraitsStr(universalData.getTraits());

        var key = new RecordKey(DataScope.UNIVERSAL_RECORD);

        var data = new RecordSet();
        data.put(FieldKey.UNIVERSAL_UUID, uuid);
        data.put(FieldKey.SLIMEFUN_ID, sfId);
        data.put(FieldKey.UNIVERSAL_TRAITS, traitsStr);

        var scopeKey = new UUIDKey(DataScope.NONE, uuid);
        removeDelayedDataUpdates(scopeKey); // Shouldn't have.. But for safe..
        scheduleWriteTask(scopeKey, key, data, true);
    }

    /**
     * 移除指定位置上的 Slimefun 数据
     *
     * @param l 位置 {@link Location}
     */
    public void removeBlock(Location l) {
        var location = l.clone();
        withNetworkRetirementPreparation(LocationUtils.getLocKey(location), () -> {
            removeBlockAfterRetirementAdmission(location);
            return null;
        });
    }

    private void removeBlockAfterRetirementAdmission(Location l) {
        checkDestroy();
        requireMutableBlockLocation(l);

        var removed = getChunkDataCache(l.getChunk(), true).removeBlockData(l);

        if (removed == null) {
            removeUniversalBlockData(l);

            return;
        }
        if (!removed.isDataLoaded()) {
            return;
        }

        if (Slimefun.getRegistry().getTickerBlocks().contains(removed.getSfId())) {
            Slimefun.getTickerTask().disableTicker(l);
        }

        var menu = removed.getBlockMenu();
        if (menu != null) {
            menu.lock();
        }
    }

    /**
     * 移除指定位置上的 Slimefun 方块数据
     *
     * @param l 位置 {@link Location}
     */
    public void removeBlockData(Location l) {
        var location = l.clone();
        withNetworkRetirementPreparation(LocationUtils.getLocKey(location), () -> {
            removeBlockDataAfterRetirementAdmission(location);
            return null;
        });
    }

    private void removeBlockDataAfterRetirementAdmission(Location l) {
        checkDestroy();
        requireMutableBlockLocation(l);

        var removed = getChunkDataCache(l.getChunk(), true).removeBlockData(l);
        finishBlockDataRemoval(l, removed);
    }

    private void finishBlockDataRemoval(Location l, @Nullable SlimefunBlockData removed) {
        if (removed == null || !removed.isDataLoaded()) {
            return;
        }

        var menu = removed.getBlockMenu();
        if (menu != null) {
            InventoryUtil.closeInventory(menu.toInventory());
        }

        if (Slimefun.getRegistry().getTickerBlocks().contains(removed.getSfId())) {
            Slimefun.getTickerTask().disableTicker(l);
        }
    }

    /**
     * 移除指定位置对应的可能存在的 Slimefun 通用方块数据
     *
     * @param l {@link Location} 位置
     */
    public void removeUniversalBlockData(Location l) {
        checkDestroy();
        requireMutableBlockLocation(l);

        var toRemove = getUniversalBlockDataFromCache(l);

        if (toRemove.isEmpty()) {
            return;
        }

        removeUniversalBlockData(toRemove.get().getUUID());
    }

    /**
     * 移除指定 UUID 对应的 Slimefun 通用方块数据
     *
     * @param uuid 通用方块数据识别符
     */
    public void removeUniversalBlockData(UUID uuid) {
        checkDestroy();
        requireCompleteInventoryLoad(uuid.toString());

        var toRemove = loadedUniversalData.get(uuid);

        if (toRemove == null) {
            return;
        }

        if (!toRemove.isDataLoaded()) {
            return;
        }

        toRemove.setPendingRemove(true);

        if (toRemove instanceof SlimefunUniversalBlockData ubd) {
            ubd.setPendingRemove(true);

            var menu = ubd.getMenu();
            if (menu != null) {
                menu.lock();
            }

            removeUniversalBlockDirectly(uuid);

            var lastPresent = ubd.getLastPresent();
            if (lastPresent != null && Slimefun.getRegistry().getTickerBlocks().contains(toRemove.getSfId())) {
                Slimefun.getTickerTask().disableTicker(lastPresent.toLocation());
            }
        }

        if (toRemove instanceof SlimefunUniversalBlockData ubd) {
            universalBlockLocationHints.forget(ubd.getKnownLocationKey(), uuid);
        }
        loadedUniversalData.remove(uuid);
    }

    void removeBlockDirectly(Location l) {
        var location = l.clone();
        withNetworkRetirementPreparation(LocationUtils.getLocKey(location), () -> {
            checkDestroy();
            requireMutableBlockLocation(location);
            deleteBlockRecordAfterPreflight(location);
            return null;
        });
    }

    private void deleteBlockRecordAfterPreflight(Location l) {
        var scopeKey = new LocationKey(DataScope.NONE, l);
        removeDelayedDataUpdates(scopeKey);

        var key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addCondition(FieldKey.LOCATION, LocationUtils.getLocKey(l));
        scheduleDeleteTask(scopeKey, key, true);
    }

    void removeUniversalBlockDirectly(UUID uuid) {
        checkDestroy();
        requireCompleteInventoryLoad(uuid.toString());
        var scopeKey = new UUIDKey(DataScope.NONE, uuid);
        removeDelayedDataUpdates(scopeKey);

        var key = new RecordKey(DataScope.UNIVERSAL_RECORD);
        key.addCondition(FieldKey.UNIVERSAL_UUID, uuid.toString());
        scheduleDeleteTask(scopeKey, key, true);
    }

    SlimefunBlockData removeChunkBlockData(SlimefunChunkData chunk, Location location) {
        var target = location.clone();
        return withNetworkRetirementPreparation(LocationUtils.getLocKey(target), () -> {
            checkDestroy();
            requireCurrentChunkOwner(chunk);
            chunk.requireLocationOwner(target);
            requireMutableBlockLocation(target);
            return removeChunkBlockDataAfterPreflight(chunk, target);
        });
    }

    /**
     * Internal event boundary for pre-side-effect retirement custody. Refusal
     * means the callback did not run. Callback failures propagate unchanged.
     * No database admission monitor is held while invoking addon code.
     */
    @ApiStatus.Internal
    public boolean tryRunNetworkRetirementPreparation(@Nonnull Location location, @Nonnull Runnable retirement) {
        return tryRunNetworkRetirementPreparation(LocationUtils.getLocKey(location), retirement);
    }

    /**
     * Internal paired preparation for a player breaking the support of an already
     * observed sensitive block. Both locations must admit before callbacks run.
     */
    @ApiStatus.Internal
    public boolean tryRunNetworkRetirementPreparation(
            @Nonnull Location location, @Nonnull Location dependent, @Nonnull Runnable retirement) {
        return tryRunNetworkRetirementPreparation(
                LocationUtils.getLocKey(location), LocationUtils.getLocKey(dependent), retirement);
    }

    // Entry admission for retained public chunk handles, not a reservation against
    // removal beginning after this check. Keep callbacks outside the owner lock.
    void requireCurrentChunkOwner(SlimefunChunkData chunk) {
        checkDestroy();
        if (chunk.isPersistenceRetired() || loadedChunk.get(chunk.getKey()) != chunk) {
            throw new IllegalStateException("Cannot mutate stale Slimefun chunk data: " + chunk.getKey());
        }
    }

    // Admission for an exact ordinary generation, not a reservation against concurrent detachment.
    // In particular, this must remain lock-free when called by delayed writes under their own locks.
    boolean isCurrentBlockData(SlimefunBlockData blockData) {
        if (isShuttingDown() || isDestroyed() || blockData.isInventoryPersistenceRetired()) {
            return false;
        }
        var chunk = loadedChunk.get(blockData.getOwnerChunkKey());
        return chunk != null
                && !chunk.isPersistenceRetired()
                && chunk.getBlockCacheInternal(blockData.getKey()) == blockData;
    }

    private SlimefunBlockData removeChunkBlockDataAfterPreflight(SlimefunChunkData chunk, Location location) {
        var removed = chunk.removeBlockDataCacheInternal(LocationUtils.getLocKey(location));
        if (removed == null && chunk.isDataLoaded()) {
            return null;
        }
        // Retire this exact inventory generation before the parent delete is queued.
        // Any already submitted writes precede deletion; a chained save that has
        // not submitted yet must never write into the replacement generation.
        if (removed != null) {
            retireBlockInventoryPersistence(removed);
        }
        // Preserve the existing cache tombstone and record-cascade behavior. Only a
        // private, fully preflighted migration may reach this with its source guard set.
        deleteBlockRecordAfterPreflight(location);
        return removed;
    }

    /**
     * Get slimefun block data at specific location
     *
     * @param l slimefun block location {@link Location}
     * @return {@link SlimefunBlockData}
     */
    @Nullable @ParametersAreNonnullByDefault
    public SlimefunBlockData getBlockData(Location l) {
        checkDestroy();
        if (chunkDataLoadMode.readCacheOnly()) {
            return getBlockDataFromCache(l);
        }
        var chunkData = getChunkDataCache(l, false);
        // fix issue #935
        if (chunkData != null) {
            var lKey = LocationUtils.getLocKey(l);
            var re = chunkData.getBlockCacheInternal(lKey);
            if (re != null || chunkData.hasBlockCache(lKey) || chunkData.isDataLoaded()) {
                return re;
            }
        }

        return loadBlockData(l);
    }

    private SlimefunBlockData loadBlockData(Location l) {
        var lKey = LocationUtils.getLocKey(l);
        var key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addCondition(FieldKey.LOCATION, lKey);
        key.addField(FieldKey.SLIMEFUN_ID);

        var result = getData(key);
        var re =
                result.isEmpty() ? null : new SlimefunBlockData(l, result.get(0).getString(FieldKey.SLIMEFUN_ID));
        if (re != null) {
            // fix issue #935
            SlimefunChunkData chunkData = getChunkDataCache(l, true);
            chunkData.addBlockCacheInternal(re, false);
            re = chunkData.getBlockCacheInternal(lKey);
        }
        return re;
    }

    public CompletableFuture<SlimefunBlockData> getBlockDataAsync(Location l) {
        checkDestroy();
        var requested = l.clone();
        if (chunkDataLoadMode.readCacheOnly()) {
            return CompletableFuture.completedFuture(getBlockDataFromCache(requested));
        }

        var chunkData = getChunkDataCache(requested, false);
        // fix issue #935
        if (chunkData != null) {
            var lKey = LocationUtils.getLocKey(requested);
            var re = chunkData.getBlockCacheInternal(lKey);
            if (re != null || chunkData.hasBlockCache(lKey) || chunkData.isDataLoaded()) {
                return CompletableFuture.completedFuture(re);
            }
        }
        return CompletableFuture.supplyAsync(() -> loadBlockData(requested), this.readExecutor);
    }

    /**
     * Get slimefun block data at specific location asynchronous
     *
     * @param l        slimefun block location {@link Location}
     * @param callback operation when block data fetched {@link IAsyncReadCallback}
     */
    public void getBlockDataAsync(Location l, IAsyncReadCallback<SlimefunBlockData> callback) {
        var requested = l.clone();
        scheduleReadTask(() -> invokeCallback(callback, getBlockData(requested)));
    }

    /**
     * Get slimefun block data at specific location from cache
     *
     * @param l slimefun block location {@link Location}
     * @return {@link SlimefunBlockData}
     */
    public SlimefunBlockData getBlockDataFromCache(Location l) {
        return getBlockDataFromCache(LocationUtils.getChunkKey(l), LocationUtils.getLocKey(l));
    }

    /**
     * Read-only cache fast path for callers already traversing a known chunk (for example, the
     * Slimefun machine ticker). The supplied key must identify the chunk containing the location.
     * This does not load a chunk or touch the persisted storage format.
     */
    @Nullable public SlimefunBlockData getBlockDataFromCache(Location l, String chunkKey) {
        return getBlockDataFromCache(chunkKey, LocationUtils.getLocKey(l));
    }

    /**
     * Read-only fast path for machine registrations holding exact canonical
     * chunk and block keys. Cache identity and incomplete reads are unchanged.
     */
    @Nullable public SlimefunBlockData getBlockDataFromCacheByKeys(String chunkKey, String blockKey) {
        return getBlockDataFromCache(chunkKey, blockKey);
    }

    /**
     * 从数据库中获取 {@link SlimefunUniversalData}
     */
    @Nullable public SlimefunUniversalData getUniversalData(@Nonnull UUID uuid) {
        checkDestroy();

        var key = new RecordKey(DataScope.UNIVERSAL_RECORD);
        key.addCondition(FieldKey.UNIVERSAL_UUID, uuid.toString());
        key.addField(FieldKey.SLIMEFUN_ID);
        key.addField(FieldKey.UNIVERSAL_TRAITS);

        var result = getData(key);

        if (result.isEmpty()) {
            return null;
        }

        var traits = StringUtil.getTraitsFromStr(result.get(0).getString(FieldKey.UNIVERSAL_TRAITS));

        if (traits.contains(UniversalDataTrait.BLOCK)) {
            var ubd = new SlimefunUniversalBlockData(uuid, result.get(0).getString(FieldKey.SLIMEFUN_ID));
            traits.forEach(ubd::addTrait);
            return ubd;
        } else {
            return new SlimefunUniversalData(uuid, result.get(0).getString(FieldKey.SLIMEFUN_ID), traits);
        }
    }

    /**
     * Get slimefun universal data
     *
     * @param uuid universal data uuid {@link UUID}
     */
    @Nullable public SlimefunUniversalBlockData getUniversalBlockData(@Nonnull UUID uuid) {
        SlimefunUniversalData universalData = getUniversalData(uuid);

        if (universalData instanceof SlimefunUniversalBlockData ubd) {
            return ubd;
        } else {
            return null;
        }
    }

    /**
     * Get slimefun universal data asynchronous
     *
     * @param uuid     universal data uuid {@link UUID}
     * @param callback operation when block data fetched {@link IAsyncReadCallback}
     */
    public void getUniversalBlockData(@Nonnull UUID uuid, IAsyncReadCallback<SlimefunUniversalBlockData> callback) {
        scheduleReadTask(() -> invokeCallback(callback, getUniversalBlockData(uuid)));
    }

    /**
     * 从缓存中获取 {@link SlimefunUniversalData}
     *
     * @param uuid 通用数据 UUID
     * @return {@link SlimefunUniversalData}
     */
    @Nullable public SlimefunUniversalData getUniversalDataFromCache(@Nonnull UUID uuid) {
        checkDestroy();

        return loadedUniversalData.get(uuid);
    }

    /**
     * Get slimefun universal data from cache
     *
     * @param uuid universal data uuid {@link UUID}
     */
    @Nullable public SlimefunUniversalBlockData getUniversalBlockDataFromCache(@Nonnull UUID uuid) {
        var cache = getUniversalDataFromCache(uuid);

        if (cache instanceof SlimefunUniversalBlockData ubd) {
            return ubd;
        } else {
            return null;
        }
    }

    /**
     * Get slimefun universal data from cache by location
     *
     * @param l Slimefun block location {@link Location}
     */
    public Optional<SlimefunUniversalBlockData> getUniversalBlockDataFromCache(@Nonnull Location l) {
        checkDestroy();

        // This is an advisory hint, never a new storage source of truth. An
        // absent/invalidated hint falls back to the exact legacy scan, so old
        // records, incomplete inventory reads and migration retries keep their
        // established behavior. A null-world probe also takes that path.
        String key = l.getWorld() == null ? null : LocationUtils.getLocKey(l);
        return universalBlockLocationHints.resolve(
                key,
                uuid -> {
                    SlimefunUniversalData data = loadedUniversalData.get(uuid);
                    if (data instanceof SlimefunUniversalBlockData block
                            && block.isDataLoaded()
                            && block.getLastPresent() != null
                            && l.equals(block.getLastPresent().toLocation())) {
                        return Optional.of(block);
                    }
                    return Optional.empty();
                },
                () -> {
                    for (SlimefunUniversalData uniData : loadedUniversalData.values()) {
                        if (uniData instanceof SlimefunUniversalBlockData block) {
                            if (!block.isDataLoaded() || block.getLastPresent() == null) {
                                continue;
                            }
                            if (l.equals(block.getLastPresent().toLocation())) {
                                return Optional.of(block);
                            }
                        }
                    }
                    return Optional.empty();
                },
                SlimefunUniversalBlockData::getUUID);
    }

    /**
     * @deprecated use {@link #move(SlimefunBlockData, Location)} instead
     */
    @Deprecated(forRemoval = true)
    public void setBlockDataLocation(SlimefunBlockData blockData, Location target) {
        move(blockData, target);
    }

    /**
     * Move block data to specific location
     * <p>
     * Similar to original BlockStorage#move. Ordinary blocks pending removal must first complete or cancel
     * removal; captured metadata cannot be transferred to a different owner by this API.
     *
     * @param data   the block data {@link SlimefunBlockData} need to move
     * @param target move target {@link Location}
     */
    public void move(ASlimefunDataContainer data, Location target) {
        if (data instanceof SlimefunBlockData blockData) {
            move(blockData, target);
        } else if (data instanceof SlimefunUniversalBlockData universalBlockData) {
            move(universalBlockData, target);
        }
    }

    private void move(SlimefunBlockData blockData, Location requestedTarget) {
        checkDestroy();
        // Callers can retain and mutate either Location, including during menu-close callbacks.
        var target = requestedTarget.clone();
        var source = blockData.getLocation().clone();
        var targetKey = LocationUtils.getLocKey(target);
        requireMutableBlockLocation(source);
        requireMutableBlockLocation(target);
        if (LocationUtils.isSameLoc(source, target)) {
            return;
        }
        if (!blockData.getKey().equals(LocationUtils.getLocKey(source)) || !isCurrentBlockData(blockData)) {
            throw new IllegalStateException("Cannot move stale Slimefun block data: " + blockData.getKey());
        }
        // A pending removal keeps unsaved changes tied to this owner. Copying the cache and
        // cascading the persisted parent would otherwise leave different metadata after restart.
        requireMoveSourceNotPendingRemoval(blockData);
        // A parent primary-key update cannot replace an existing machine record.
        // Refuse a known occupied destination before removing either cached owner.
        if (getBlockDataFromCache(target) != null) {
            throw new IllegalStateException(
                    "Cannot move Slimefun block data onto an occupied location: " + LocationUtils.getLocKey(target));
        }

        if (blockData.hasBoundFuel()) {
            throw new IllegalStateException("Cannot move a generator with location-bound fuel: " + blockData.getKey());
        }

        // An inventory stage can still submit writes to its original location after a move.
        // Refuse known unsettled endpoints before changing tickers, menus or cache ownership.
        // This admission check is not a cross-owner write barrier.
        requireSettledMoveInventory(blockData.getKey());
        requireSettledMoveInventory(targetKey);
        var scopeKey = new LocationKey(DataScope.NONE, blockData.getKey());
        // A failed delayed submission must remain retryable at the original
        // owner. Do not detach the source cache before this preflight.
        flushMoveSourceDelayedData(scopeKey);
        // A metadata flush submits asynchronous work. Merely accepting that
        // submission does not make its database bytes durable. Refuse without
        // blocking if either endpoint still has a pending writer.
        requireIdleMoveWriteScopes(blockData.getKey(), targetKey);

        boolean loaded = blockData.isDataLoaded();
        var menu = blockData.getBlockMenu();
        if (menu != null && (!loaded || menu.locked())) {
            throw new IllegalStateException("Cannot move a busy Slimefun block menu: " + blockData.getKey());
        }

        try {
            if (menu != null) {
                menu.lock();
            }
            var chunkData = getChunkDataCache(source.getChunk(), false);
            var targetChunkData = getChunkDataCache(target.getChunk(), true);
            boolean hasTicker =
                    loaded && Slimefun.getRegistry().getTickerBlocks().contains(blockData.getSfId());
            SlimefunBlockData newBlockData;
            synchronized (blockData) {
                if (!isCurrentBlockData(blockData)) {
                    throw new IllegalStateException("Cannot move stale Slimefun block data: " + blockData.getKey());
                }
                requireMutableBlockLocation(source);
                requireMutableBlockLocation(target);
                if (getBlockDataFromCache(target) != null) {
                    throw new IllegalStateException("Cannot move Slimefun block data onto an occupied location: "
                            + LocationUtils.getLocKey(target));
                }
                // Menu-close callbacks may also have begun removal and captured unsaved metadata.
                requireMoveSourceNotPendingRemoval(blockData);
                // Menu-close callbacks and already admitted setters may have added metadata after preflight.
                // Drain it before the detached copy and cache transfer, under the setter's existing monitor.
                // This does not make the asynchronous parent relocation a committed transaction.
                flushMoveSourceDelayedData(scopeKey);
                synchronized (blockData.inventoryPersistenceLock()) {
                    // A loader publishes metadata under this lock. Recheck its hold before taking
                    // the detached copy, so a cold move cannot copy a partial map with a loaded flag.
                    requireMutableBlockLocation(source);
                    requireMutableBlockLocation(target);
                    if (chunkData == null
                            || !isCurrentBlockData(blockData)
                            || !blockData.getKey().equals(LocationUtils.getLocKey(blockData.getLocation()))) {
                        throw new IllegalStateException("Cannot move stale Slimefun block data: " + blockData.getKey());
                    }
                    requireCurrentChunkOwner(chunkData);
                    if (loaded != blockData.isDataLoaded() || menu != blockData.getBlockMenu()) {
                        throw new IllegalStateException(
                                "Source changed while preparing Slimefun block move: " + blockData.getKey());
                    }
                    // Closing a menu can stage inventory writes after the initial preflight.
                    requireSettledMoveInventory(blockData.getKey());
                    requireSettledMoveInventory(targetKey);
                    // A dirty or silently modified physical menu must not be replaced by a
                    // newly created, clean destination menu before its contents are saved.
                    // This comparison is owner-local and never waits for database I/O.
                    requireAcknowledgedMoveSourceInventory(blockData);
                    newBlockData = new SlimefunBlockData(target, blockData);
                    // A fast writer may commit before submit returns. A loader that sees that row
                    // must not install a second, cold owner between submission and publication.
                    synchronized (targetChunkData.blockPublicationLock()) {
                        requireCurrentChunkOwner(targetChunkData);
                        if (targetChunkData.getBlockCacheInternal(targetKey) != null) {
                            throw new IllegalStateException(
                                    "Cannot move Slimefun block data onto an occupied location: " + targetKey);
                        }
                        // Submit before detaching the original owner. A synchronous refusal must
                        // leave its inventory, snapshot and ticker available for retry.
                        requireMoveSourceNotPendingRemoval(blockData);
                        // Recheck after menu/owner callbacks and cache admission, as
                        // new queued work may have appeared since the first preflight.
                        requireIdleMoveWriteScopes(blockData.getKey(), targetKey);
                        submitOrdinaryMove(scopeKey, blockData, targetKey, targetChunkData.getKey());
                        retireBlockInventoryPersistence(blockData);
                        chunkData.removeBlockDataCacheInternal(blockData.getKey());
                        targetChunkData.addBlockCacheInternal(newBlockData, true);
                    }
                }
            }

            // Disabling clears pause and circuit state. Do it only after acceptance, before any
            // destination preset runs, and keep ticker/menu work outside the storage monitors.
            if (hasTicker
                    && loadedChunk.get(chunkData.getKey()) == chunkData
                    && chunkData.getBlockCacheInternal(blockData.getKey()) == null) {
                Slimefun.getTickerTask().disableTicker(source);
            }
            if (menu != null) {
                newBlockData.setBlockMenu(new BlockMenu(menu.getPreset(), target.clone(), menu.getInventory()));
            }

            if (hasTicker && isCurrentBlockData(newBlockData)) {
                Slimefun.getTickerTask().enableTicker(target);
            }
        } finally {
            if (menu != null) {
                menu.unlock();
            }
        }
    }

    private static void requireMoveSourceNotPendingRemoval(SlimefunBlockData blockData) {
        if (blockData.isPendingRemove()) {
            throw new IllegalStateException("Cannot move Slimefun block data pending removal: " + blockData.getKey());
        }
    }

    private void submitOrdinaryMove(ScopeKey scopeKey, SlimefunBlockData source, String targetKey, String targetChunk) {
        var key = new RecordKey(DataScope.BLOCK_RECORD);
        // A cross-chunk primary-key update must also change the persisted chunk index.
        key.addField(FieldKey.CHUNK);
        key.addField(FieldKey.LOCATION);
        key.addCondition(FieldKey.LOCATION, source.getKey());
        var data = new RecordSet();
        data.put(FieldKey.LOCATION, targetKey);
        data.put(FieldKey.CHUNK, targetChunk);
        data.put(FieldKey.SLIMEFUN_ID, source.getSfId());
        scheduleWriteTask(scopeKey, key, data, true);
    }

    private void flushMoveSourceDelayedData(ScopeKey scopeKey) {
        synchronized (delayedWriteTasks) {
            var iterator = delayedWriteTasks.entrySet().iterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                if (scopeKey.equals(entry.getKey().getParent())) {
                    if (!entry.getValue().runNow()) {
                        throw new IllegalStateException("Cannot move Slimefun block data with failed delayed writes");
                    }
                    iterator.remove();
                }
            }
        }
    }

    /**
     * Refuse a move when a previous source/target writer (or an unknown-scope write)
     * is still registered. No wait or database query is performed on the owner tick.
     *
     * <p>This is a bounded preflight only; subsequent writers can still be admitted
     * after its monitor is released. A complete move must use the separate durable
     * relocation journal, both-endpoint reservations and commit-aware publication.
     */
    private void requireIdleMoveWriteScopes(String sourceKey, String targetKey) {
        if (!runIfWriteScopesIdle(
                scope -> intersectsMoveWriteScope(scope, sourceKey, targetKey), () -> {})) {
            throw new IllegalStateException(
                    "Cannot move Slimefun block data while database writes may still affect either endpoint: "
                            + sourceKey);
        }
    }

    /** Exact location scopes are independent; unclassified scopes are conservatively global. */
    static boolean intersectsMoveWriteScope(ScopeKey scope, String sourceKey, String targetKey) {
        if (scope instanceof LocationKey location) {
            return sourceKey.equals(location.getLocationKey()) || targetKey.equals(location.getLocationKey());
        }
        return true;
    }

    /**
     * Refuse known pre-queue work for every settlement endpoint. This is an
     * observation under the database admission monitor, not a live-owner lock:
     * the coordinator must already exclude new menu, ticker, delayed and lifecycle
     * mutations. Do not acquire the delayed-task or inventory-chain monitor here.
     */
    @Override
    protected final boolean hasPendingNetworkPreQueueWork(Set<String> endpoints) {
        return hasPendingRestoreWork(endpoints, null);
    }

    @Override
    final boolean hasPendingRestoreWork(Set<String> endpoints, Object recoveryHold) {
        if (recoveryHold instanceof PaymentHold payment) {
            if (!payment.owners.keySet().equals(endpoints)) return true;
            for (var entry : payment.owners.entrySet()) {
                var pin = entry.getValue();
                var block = pin.owner.get();
                var chunk = loadedChunk.get(pin.chunk);
                if (block == null || block.isInventoryPersistenceRetired() || chunk == null
                        || chunk.isPersistenceRetired() || chunk.getBlockCacheInternal(entry.getKey()) != block
                        || block.isDataLoaded() || block.isPendingRemove() || block.getBlockMenu() != null) {
                    return true;
                }
            }
        } else if (recoveryHold != null) {
            if (!(recoveryHold instanceof FuelLoadHold hold) || endpoints.size() != 1) {
                return true;
            }
            // The SQL worker must not touch Bukkit or take a block monitor.
            // The same coordinates and the same item ID can belong to a replacement.
            var block = hold.owner.get();
            var chunk = loadedChunk.get(hold.chunkKey);
            if (block == null || block.isInventoryPersistenceRetired() || chunk == null
                    || chunk.isPersistenceRetired()
                    || chunk.getBlockCacheInternal(endpoints.iterator().next()) != block) {
                return true;
            }
        }
        for (var key : delayedWriteTasks.keySet()) {
            if (!(key.getParent() instanceof LocationKey location)
                    || endpoints.contains(location.getLocationKey())) {
                return true;
            }
        }
        for (String endpoint : endpoints) {
            if (inventorySaveChains.containsKey("block:" + endpoint)
                    || uncertainInventoryBaselines.contains(endpoint)
                    || incompleteInventoryLoads.contains(endpoint)
                    || incompleteBlockInventoryLoads.get(endpoint) != recoveryHold
                    || pendingUniversalMigrations.containsKey(endpoint)) {
                return true;
            }
        }
        return false;
    }

    boolean fuelWritesSettled(String location) {
        return !hasObservedWriteFailure() && !inventorySaveChains.containsKey("block:" + location)
                && !uncertainInventoryBaselines.contains(location)
                && !incompleteInventoryLoads.contains(location) && !incompleteBlockInventoryLoads.containsKey(location);
    }

    private void requireSettledMoveInventory(String location) {
        var pending = inventorySaveChains.get("block:" + location);
        if ((pending != null && !pending.isDone()) || uncertainInventoryBaselines.contains(location)) {
            throw new IllegalStateException("Cannot move Slimefun block data with unsettled inventory: " + location);
        }
    }

    /**
     * Fail closed when the current menu has content absent from the last acknowledged
     * inventory baseline. This does not certify the database or make relocation atomic:
     * it only prevents a known unsaved in-memory inventory from being attached to a
     * fresh destination menu whose initial dirty flag would otherwise be clear.
     *
     * <p>Call only while holding the exact block owner's inventory persistence lock
     * and with the menu locked against ordinary user interaction.
     */
    private void requireAcknowledgedMoveSourceInventory(SlimefunBlockData blockData) {
        if (blockData.getBlockMenu() == null) {
            return;
        }
        requireCompleteInventoryLoad(blockData.getKey());
        ItemStack[] contents = blockData.getMenuContents();
        if (contents == null) {
            throw new IllegalStateException(
                    "Cannot move Slimefun block data with an unavailable source inventory: " + blockData.getKey());
        }
        InvSnapshot baseline = invSnapshots.get(blockData.getKey());
        // A freshly created empty menu may legitimately have no saved baseline.
        // A nonempty source without a baseline is not safe to move.
        if (baseline == null) {
            boolean nonempty = false;
            for (ItemStack item : contents) {
                if (item != null && !item.isEmpty()) {
                    nonempty = true;
                    break;
                }
            }
            if (!nonempty) {
                return;
            }
        }
        if (baseline == null || !InvStorageUtils.getChangedSlots(baseline, contents).isEmpty()) {
            throw new IllegalStateException(
                    "Cannot move Slimefun block data with unacknowledged source inventory: " + blockData.getKey());
        }
    }

    private void move(SlimefunUniversalBlockData uniData, Location target) {
        checkDestroy();
        requireCompleteInventoryLoad(uniData.getKey());
        requireMutableBlockLocation(target);
        var lastPresent = uniData.getLastPresent();
        if (lastPresent == null) {
            uniData.setLastPresent(target);
            return;
        }
        var loc = lastPresent.toLocation();
        requireMutableBlockLocation(loc);

        if (LocationUtils.isSameLoc(loc, target)) {
            return;
        }

        var hasTicker = false;

        if (uniData.isDataLoaded() && Slimefun.getRegistry().getTickerBlocks().contains(uniData.getSfId())) {
            Slimefun.getTickerTask().disableTicker(loc);
            hasTicker = true;
        }

        UniversalMenu menu = null;

        if (uniData.isDataLoaded() && uniData.getMenu() != null) {
            menu = uniData.getMenu();
            menu.lock();
        }

        try {
            uniData.setLastPresent(target);

            Slimefun.getBlockDataService()
                    .updateUniversalDataUUID(
                            target.getBlock(), uniData.getUUID().toString());

            if (menu != null) {
                menu.update(target);
            }

            if (hasTicker) {
                Slimefun.getTickerTask().enableTicker(target, uniData.getUUID());
            }
            universalBlockLocationHints.forget(LocationUtils.getLocKey(loc), uniData.getUUID());
            universalBlockLocationHints.remember(LocationUtils.getLocKey(target), uniData.getUUID());
        } finally {
            if (menu != null) {
                menu.unlock();
            }
        }
    }

    private SlimefunBlockData getBlockDataFromCache(String cKey, String lKey) {
        checkDestroy();
        var chunkData = loadedChunk.get(cKey);
        return chunkData == null ? null : chunkData.getBlockCacheInternal(lKey);
    }

    public void loadChunk(Chunk chunk, boolean isNewChunk) {
        loadChunk(chunk, isNewChunk, false);
    }

    public void loadChunk(Chunk chunk, boolean isNewChunk, boolean forceReadData) {
        checkDestroy();
        var chunkData = getChunkDataCache(chunk, true);
        // what if the database already contains data here but the WORLD CHUNK is newly generated

        // escape all return if forceRead Flag is true
        if (forceReadData) {
            if (chunkDataLoadMode.readCacheOnly()) {
                // if readCache only , then all the chunkData get from cache is DataLoaded
                // since we removed initLoading, so we set DataLoad false here, so it will trigger the loadChunkData
                chunkData.setIsDataLoaded(false);
            }
            // else force loading, escape all returns
        } else {
            // not force loading
            if (isNewChunk) {
                chunkData.setIsDataLoaded(true);
                Bukkit.getPluginManager().callEvent(new SlimefunChunkDataLoadEvent(chunkData));
                return;
            }

            if (chunkData.isDataLoaded()) {
                return;
            }
        }

        loadChunkData(chunkData);

        // 按区块加载方块数据

        var key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addField(FieldKey.LOCATION);
        key.addField(FieldKey.SLIMEFUN_ID);
        key.addExactCondition(FieldKey.CHUNK, chunkData.getKey());

        getData(key).forEach(block -> {
            var lKey = block.getString(FieldKey.LOCATION);
            var sfId = block.getString(FieldKey.SLIMEFUN_ID);
            var sfItem = SlimefunItem.getById(sfId);
            if (sfItem == null) {
                return;
            }

            var cache = getBlockDataFromCache(chunkData.getKey(), lKey);
            var blockData = cache == null ? new SlimefunBlockData(LocationUtils.toLocation(lKey), sfId) : cache;
            chunkData.addBlockCacheInternal(blockData, false);

            if (sfItem.loadDataByDefault()) {
                scheduleReadTask(() -> loadBlockData(blockData));
            }
        });

        Bukkit.getPluginManager().callEvent(new SlimefunChunkDataLoadEvent(chunkData));
    }

    public void loadWorld(World world) {
        var start = System.currentTimeMillis();
        var worldName = world.getName();
        logger.log(Level.INFO, "Loading Slimefun block data for world {0}...", worldName);
        var chunkKeys = new HashSet<String>();
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addField(FieldKey.CHUNK);
        key.addPrefixCondition(FieldKey.CHUNK, worldName + ";");
        getData(key, true).forEach(data -> chunkKeys.add(data.getString(FieldKey.CHUNK)));

        key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addField(FieldKey.CHUNK);
        key.addPrefixCondition(FieldKey.CHUNK, world.getName() + ";");
        getData(key, true).forEach(data -> chunkKeys.add(data.getString(FieldKey.CHUNK)));

        if (Slimefun.getSchedulerService().isFolia()) {
            // Folia's global region must not directly touch chunk state. Resolve each stored chunk on the
            // scheduler for the region that owns its coordinates, while Paper keeps the legacy synchronous path.
            chunkKeys.forEach(cKey -> scheduleWorldChunkLoad(world, cKey));
            logger.log(Level.INFO, "World {0} Slimefun data scheduled across owning regions in {1}ms", new Object[] {
                worldName, (System.currentTimeMillis() - start)
            });
        } else {
            chunkKeys.forEach(cKey -> loadChunk(LocationUtils.toChunk(world, cKey), false, true));
            logger.log(Level.INFO, "World {0} data loaded in {1}ms", new Object[] {
                worldName, (System.currentTimeMillis() - start)
            });
        }
    }

    private void scheduleWorldChunkLoad(World world, String cKey) {
        try {
            var coordinates = cKey.split(";")[1].split(":");
            int chunkX = Integer.parseInt(coordinates[0]);
            int chunkZ = Integer.parseInt(coordinates[1]);
            var anchor = new Location(world, chunkX << 4, 0, chunkZ << 4);
            var task = Slimefun.getSchedulerService().runAt(anchor, () -> {
                try {
                    loadChunk(world.getChunkAt(chunkX, chunkZ, false), false, true);
                } catch (RuntimeException | LinkageError failure) {
                    logger.log(
                            Level.SEVERE,
                            "Failed to load Slimefun startup block data for " + cKey + " on its owning region.",
                            failure);
                }
            });
            if (task.isCancelled()) {
                logger.log(
                        Level.WARNING,
                        "Skipped Slimefun startup block-data load because scheduling was rejected: {0}",
                        cKey);
            }
        } catch (RuntimeException failure) {
            logger.log(
                    Level.WARNING,
                    "Unable to resolve stored Slimefun chunk key during world startup: " + cKey,
                    failure);
        }
    }

    public void loadUniversalRecord() {
        var uniKey = new RecordKey(DataScope.UNIVERSAL_RECORD);
        uniKey.addField(FieldKey.UNIVERSAL_UUID);
        uniKey.addField(FieldKey.SLIMEFUN_ID);
        uniKey.addField(FieldKey.UNIVERSAL_TRAITS);

        var uniRecord = getData(uniKey);

        uniRecord.forEach(data -> {
            var sfId = data.getString(FieldKey.SLIMEFUN_ID);
            var sfItem = SlimefunItem.getById(sfId);

            if (sfItem == null) {
                return;
            }

            var uuid = data.getUUID(FieldKey.UNIVERSAL_UUID);
            var traitsData = data.getString(FieldKey.UNIVERSAL_TRAITS);
            var traits = new HashSet<UniversalDataTrait>();

            // Read trait(s) of universal data
            if (traitsData != null && !traitsData.isBlank()) {
                for (String traitStr : traitsData.split(",")) {
                    try {
                        traits.add(UniversalDataTrait.valueOf(traitStr.toUpperCase()));
                    } catch (IllegalArgumentException e) {
                        logger.log(Level.WARNING, "Invalid trait '{0}' for universal data {1}.", new Object[] {
                            traitStr, uuid
                        });
                    }
                }
            }

            var uniData = traits.contains(UniversalDataTrait.BLOCK)
                    ? new SlimefunUniversalBlockData(uuid, sfId)
                    : new SlimefunUniversalData(uuid, sfId);

            traits.forEach(uniData::addTrait);

            scheduleReadTask(() -> loadUniversalData(uniData));
        });
    }

    private void loadChunkData(SlimefunChunkData chunkData) {
        if (chunkData.isDataLoaded()) {
            return;
        }
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addField(FieldKey.DATA_KEY);
        key.addField(FieldKey.DATA_VALUE);
        key.addExactCondition(FieldKey.CHUNK, chunkData.getKey());

        lock.lock(key);
        try {
            if (chunkData.isDataLoaded()) {
                return;
            }
            getData(key)
                    .forEach(data -> chunkData.setCacheInternal(
                            data.getString(FieldKey.DATA_KEY),
                            DataUtils.blockDataDebase64(data.getString(FieldKey.DATA_VALUE)),
                            false));
            chunkData.setIsDataLoaded(true);
        } finally {
            lock.unlock(key);
        }
    }

    public void loadBlockData(SlimefunBlockData blockData) {
        loadCurrentBlockData(blockData);
    }

    /**
     * Coalesce background cache misses without scheduling an ordinary reload
     * over the exact owner of a fuel recovery. Explicit owner-qualified retries
     * remain available through the normal controller load methods.
     */
    @ApiStatus.Internal
    public final void requestCachedBlockLoad(SlimefunBlockData block) {
        if (block.isDataLoaded() || block.isPendingRemove() || heldForRecovery(block)
                || !isCurrentBlockData(block) || !pendingBlockDemands.add(block)) {
            return;
        }
        try {
            scheduleReadTask(() -> {
                try {
                    loadCurrentBlockData(block, true);
                } finally {
                    pendingBlockDemands.remove(block);
                }
            });
        } catch (RuntimeException | Error failure) {
            pendingBlockDemands.remove(block);
            throw failure;
        }
    }

    // Do not keep retired owners/worlds alive after a failed background read.
    private record FailedBlockLoad(WeakReference<SlimefunBlockData> owner) {}

    private boolean heldForRecovery(SlimefunBlockData owner) {
        Object attempt = incompleteBlockInventoryLoads.get(owner.getKey());
        if (attempt instanceof PaymentHold) return true;
        if (attempt instanceof FuelLoadHold hold) return hold.owner.get() == owner;
        return attempt instanceof FailedBlockLoad failed && failed.owner().get() == owner;
    }

    @Nullable private ASlimefunDataContainer loadCurrentBlockData(SlimefunBlockData blockData) {
        return loadCurrentBlockData(blockData, false);
    }

    @Nullable private ASlimefunDataContainer loadCurrentBlockData(SlimefunBlockData blockData, boolean demand) {
        if (!isCurrentBlockData(blockData)) {
            return null;
        }
        if (blockData.isDataLoaded()) {
            return blockData;
        }
        var key = new RecordKey(DataScope.BLOCK_DATA);
        key.addCondition(FieldKey.LOCATION, blockData.getKey());
        key.addField(FieldKey.DATA_KEY);
        key.addField(FieldKey.DATA_VALUE);

        Object attempt = new Object();
        boolean refusedPayment = false;
        FuelLoadHold recovery = null;
        lock.lock(key);
        try {
            synchronized (blockData.inventoryPersistenceLock()) {
                if (!isCurrentBlockData(blockData)) {
                    return null;
                }
                if (blockData.isDataLoaded()) {
                    return blockData;
                }
                // A worker queued before the recovery reader can arrive after it.
                // Recheck within the same per-record lock used by readNativeFuel.
                if (demand && (blockData.isPendingRemove() || heldForRecovery(blockData))) {
                    return null;
                }
                // A payment can pin an unloaded receiver after the initial
                // cache check. Even an explicit load must not expose its old balance.
                if (incompleteBlockInventoryLoads.compute(blockData.getKey(),
                        (ignored, prior) -> prior instanceof PaymentHold ? prior : attempt) != attempt) {
                    if (demand) return null;
                    refusedPayment = true;
                    throw StoredInventoryReader.refused(blockData.getKey(), "fuel payment in progress", null);
                }
            }
            var kvData = getData(key);
            // Keep tracked fuel owners unavailable until their exact lifecycle is restored.
            if (hasTrackedFuel(kvData)) {
                recovery = new FuelLoadHold(blockData, kvData);
                throw StoredInventoryReader.refused(
                        blockData.getKey(), "native fuel lifecycle requires owner-qualified restoration", null);
            }
            var menuKey = new RecordKey(DataScope.BLOCK_INVENTORY);
            menuKey.addCondition(FieldKey.LOCATION, blockData.getKey());
            menuKey.addField(FieldKey.INVENTORY_SLOT);
            menuKey.addField(FieldKey.INVENTORY_ITEM);
            var invData = getData(menuKey);
            // Decode before changing cached values, loaded flags, menus or ticker registration.
            var inv = StoredInventoryReader.read(invData, 54, "block " + blockData.getKey());
            if (!ownsBlockLoadAttempt(blockData, attempt)) {
                incompleteBlockInventoryLoads.remove(blockData.getKey(), attempt);
                return null;
            }
            var sfItem = SlimefunItem.getById(blockData.getSfId());
            if (sfItem instanceof UniversalBlock) {
                var converted = migrateUniversalData(blockData.getLocation(), blockData.getSfId(), kvData, invData);
                incompleteInventoryLoads.remove(blockData.getKey());
                incompleteBlockInventoryLoads.remove(blockData.getKey(), attempt);
                return converted;
            }

            var menuPreset = BlockMenuPreset.getPreset(blockData.getSfId());
            if (menuPreset == null && StoredInventoryReader.hasItems(inv)) {
                throw StoredInventoryReader.refused(blockData.getKey(), "inventory preset is unavailable", null);
            }
            Map<String, String> decodedData = new HashMap<>();
            kvData.forEach(recordSet -> decodedData.putIfAbsent(
                    java.util.Objects.requireNonNull(recordSet.getString(FieldKey.DATA_KEY)),
                    java.util.Objects.requireNonNull(
                            DataUtils.blockDataDebase64(recordSet.getString(FieldKey.DATA_VALUE)))));
            synchronized (blockData.inventoryPersistenceLock()) {
                if (!ownsBlockLoadAttempt(blockData, attempt)) {
                    incompleteBlockInventoryLoads.remove(blockData.getKey(), attempt);
                    return null;
                }
                decodedData.forEach((dataKey, value) -> blockData.setCacheInternal(dataKey, value, false));
                // Historical presets may read their KV state while constructing the menu.
                // This flag is not proof that deferred preset initialization has completed.
                blockData.setIsDataLoaded(true);
            }
            if (menuPreset != null) {
                // Presets execute addon code, sometimes through a later owner callback. Do not hold
                // the container monitor across them or claim constructor return as activation readiness.
                var menu = new BlockMenu(menuPreset, blockData.getLocation(), inv);
                synchronized (blockData.inventoryPersistenceLock()) {
                    if (!ownsBlockLoadAttempt(blockData, attempt)) {
                        incompleteBlockInventoryLoads.remove(blockData.getKey(), attempt);
                        return null;
                    }
                    blockData.setBlockMenu(menu);
                }
            }
            var content = blockData.getMenuContents();
            var snapshot = content == null ? null : new InvSnapshot(content);
            synchronized (blockData.inventoryPersistenceLock()) {
                if (!ownsBlockLoadAttempt(blockData, attempt)) {
                    incompleteBlockInventoryLoads.remove(blockData.getKey(), attempt);
                    return null;
                }
                if (snapshot != null) {
                    invSnapshots.put(blockData.getKey(), snapshot);
                }
            }
            if (isCurrentBlockData(blockData) && sfItem != null && sfItem.isTicking()) {
                Slimefun.getTickerTask().enableTicker(blockData.getLocation());
            }
            incompleteBlockInventoryLoads.remove(blockData.getKey(), attempt);
        } catch (Exception | LinkageError failure) {
            if (refusedPayment) {
                throw StoredInventoryReader.refused(blockData.getKey(), "fuel payment in progress", failure);
            }
            BlockMenu menu;
            synchronized (blockData.inventoryPersistenceLock()) {
                if (!ownsBlockLoadAttempt(blockData, attempt)) {
                    incompleteBlockInventoryLoads.remove(blockData.getKey(), attempt);
                    return null;
                }
                // Keep this attempt's recovery hold; an obsolete failure must never install a new
                // location-only hold, remove a successor's snapshot, or lock its live menu.
                blockData.setIsDataLoaded(false);
                menu = blockData.getBlockMenu();
                blockData.setBlockMenu(null);
                invSnapshots.remove(blockData.getKey());
                if (recovery != null) {
                    incompleteBlockInventoryLoads.replace(blockData.getKey(), attempt, recovery);
                } else if (demand) {
                    incompleteBlockInventoryLoads.replace(
                            blockData.getKey(), attempt, new FailedBlockLoad(new WeakReference<>(blockData)));
                }
            }
            if (menu != null) {
                menu.lock();
            }
            if (demand && recovery != null) {
                // A valid tracked record remains intentionally unavailable until
                // native recovery. No success callback and no repeated SQL reads.
                return null;
            }
            throw StoredInventoryReader.refused("block " + blockData.getKey(), "load did not complete", failure);
        } finally {
            lock.unlock(key);
        }

        // Notify only after the normal successful inventory hydration and after
        // releasing the loader lock. Doctor may schedule owner-thread work, but
        // must never change the result of a normal database load.
        if (isCurrentBlockData(blockData) && blockData.getBlockMenu() != null) {
            try {
                Slimefun.getItemDoctorService().getResourcePackDoctor().onBlockInventoryLoaded(blockData);
            } catch (RuntimeException | LinkageError failure) {
                logger.log(
                        Level.WARNING,
                        "Could not schedule deferred numeric item refresh; inventory load succeeded.",
                        failure);
            }
        }
        return isCurrentBlockData(blockData) ? blockData : null;
    }

    /**
     * Owner-thread half of a controlled restore. The separate lifecycle coordinator
     * must keep the qualified owner quiescent through this call and retain a recovery
     * hold on any failure. Ordinary loading still rejects tracked records.
     */
    final FuelCheckpointHandoff.Result restoreLoadedFuel(
            FuelRestoreTicket ticket,
            AGenerator generator,
            SlimefunBlockData owner,
            FuelCheckpointPlanner.Machine machine,
            FuelOperation recipe,
            BooleanSupplier liveReservation) {
        try (ticket) {
            return ticket.consume(this, owner.getKey(), owner.getOwnerChunkKey(), owner.getSfId(), (snapshot, held) -> {
                BooleanSupplier authorized = () -> liveReservation.getAsBoolean()
                        && isCurrentBlockData(owner) && held.getAsBoolean();
                if (!authorized.getAsBoolean()) {
                    return FuelCheckpointHandoff.Result.REJECTED;
                }
                return FuelCheckpointHandoff.forLoadedGenerator(generator, owner, machine, snapshot, recipe, authorized)
                        .apply();
            });
        }
    }

    // The marker replaces only the failed load attempt. Keep neither the live
    // world nor the inventory alive through the controller's recovery index.
    private static final class FuelLoadHold {
        private final WeakReference<SlimefunBlockData> owner;
        private final String chunkKey;
        private final Map<String, String> reserved;

        private FuelLoadHold(FuelLoadHold previous, Map<String, String> verified) {
            owner = previous.owner;
            chunkKey = previous.chunkKey;
            reserved = Map.copyOf(verified);
        }

        private FuelLoadHold(SlimefunBlockData block, List<RecordSet> rows) {
            owner = new WeakReference<>(block);
            chunkKey = block.getOwnerChunkKey();
            Map<String, String> values = new HashMap<>();
            for (RecordSet row : rows) {
                String key = row.getString(FieldKey.DATA_KEY);
                if (FuelCheckpointBatch.isTrackingKey(key) || FuelCheckpointBatch.CHARGE.equals(key)) {
                    if (!FuelCheckpointBatch.KEYS.contains(key)
                            || values.put(key, java.util.Objects.requireNonNull(row.getString(FieldKey.DATA_VALUE)))
                                    != null) {
                        throw StoredInventoryReader.refused(block.getKey(), "ambiguous fuel metadata", null);
                    }
                }
            }
            // Reject partial records before granting even a recovery read.
            reserved = new FuelCheckpointBatch.State(values, Map.of()).data();
        }
    }

    private boolean ownsFuelLoad(SlimefunBlockData owner, FuelLoadHold hold) {
        return hold.owner.get() == owner && ownsBlockLoadAttempt(owner, hold)
                && !inventoryRecoveryLocations.containsLocation(owner.getKey())
                && !owner.isPendingRemove() && !owner.isDataLoaded() && owner.getBlockMenu() == null;
    }

    /**
     * Worker side only. Never clear an incomplete inventory hold to read a checkpoint.
     * Closing an abandoned request releases SQL custody but preserves the recovery hold.
     */
    final HeldFuelRestore readHeldFuel(SlimefunBlockData owner) {
        if (!(incompleteBlockInventoryLoads.get(owner.getKey()) instanceof FuelLoadHold hold)
                || !ownsFuelLoad(owner, hold)) {
            throw new IllegalStateException("No current tracked fuel load for this owner");
        }
        var ticket = readFuelRestore(
                owner.getKey(), owner.getOwnerChunkKey(), owner.getSfId(), hold.reserved, hold);
        try {
            if (!ownsFuelLoad(owner, hold)) {
                throw new IllegalStateException("Fuel owner changed while reading storage");
            }
            return new HeldFuelRestore(owner, hold, ticket);
        } catch (RuntimeException | Error failure) {
            ticket.close();
            throw failure;
        }
    }

    // Explicit recovery also handles a lazily loaded block whose normal KV
    // load has not run yet. Never trigger ordinary hydration to discover whether
    // this is tracked. The database reader shares the normal per-record lock.
    final HeldFuelRestore readNativeFuel(SlimefunBlockData owner, NativeFuelRecovery.Expected expected, boolean base64) {
        var key = new RecordKey(DataScope.BLOCK_DATA);
        key.addCondition(FieldKey.LOCATION, owner.getKey());
        key.addField(FieldKey.DATA_KEY);
        key.addField(FieldKey.DATA_VALUE);
        lock.lock(key);
        try {
            Object attempt = incompleteBlockInventoryLoads.get(owner.getKey());
            if (attempt == null) {
                var rows = getData(key);
                if (!hasTrackedFuel(rows)) {
                    throw new IllegalStateException("No active native fuel checkpoint");
                }
                var observed = new FuelLoadHold(owner, rows);
                synchronized (owner.inventoryPersistenceLock()) {
                    if (!isCurrentBlockData(owner) || owner.isPendingRemove() || owner.isDataLoaded()
                            || owner.getBlockMenu() != null || incompleteInventoryLoads.contains(owner.getKey())
                            || incompleteBlockInventoryLoads.putIfAbsent(owner.getKey(), observed) != null) {
                        throw new IllegalStateException("Native fuel owner unavailable");
                    }
                    attempt = observed;
                }
            }
            if (!(attempt instanceof FuelLoadHold held) || !ownsFuelLoad(owner, held)) {
                throw new IllegalStateException("Native fuel hold changed");
            }
            expected.require(held.reserved, base64);
            var request = readHeldFuel(owner);
            if (request.hold != held) {
                request.close();
                throw new IllegalStateException("Native fuel attempt changed during reservation");
            }
            return request;
        } finally {
            lock.unlock(key);
        }
    }

    @FunctionalInterface
    interface FuelHydration {
        void stage(FuelCheckpointBatch.State snapshot, @Nullable FuelOperation operation, ItemStack[] items,
                BooleanSupplier current);
    }

    @FunctionalInterface
    interface ClaimedFuelHydration {
        void prepare(FuelCheckpointBatch claim, FuelOperation operation, ItemStack[] items, BooleanSupplier current);
    }

    @FunctionalInterface
    interface PreparedFuelHydration {
        void prepare(FuelCheckpointBatch claim, FuelOperation operation, BlockMenu menu, BooleanSupplier current);
    }

    private record PaymentOwner(WeakReference<SlimefunBlockData> owner, String chunk) {}

    // Identity token shared only by the exact participants. Keep no world
    // reference alive if an ambiguous database failure requires investigation.
    private static final class PaymentHold {
        final Map<String, PaymentOwner> owners;

        PaymentHold(Map<String, PaymentOwner> owners) {
            this.owners = Map.copyOf(owners);
        }
    }

    record FuelReceiver(SlimefunBlockData owner, FuelCheckpointPlanner.ReceiverCredit credit) {}

    record MeasuredProduction(int ticks, long joules) {}

    /**
     * Stage the actual observed interval against the exact recovered operation.
     * No visible credit or menu publication is allowed in this callback.
     */
    @FunctionalInterface
    interface ProductionObservation {
        MeasuredProduction observe(FuelOperation operation, BooleanSupplier current);
    }

    record PaidInterval(UUID revision, int progress, long joules, NetworkSettlementBatch.CommitResult result) {}

    final class HeldFuelRestore implements AutoCloseable {
        private final SlimefunBlockData owner;
        private final FuelLoadHold hold;
        private final FuelRestoreTicket ticket;
        private FuelCheckpointPlanner.Machine plannedMachine;
        private FuelOperation plannedRecipe;
        private BooleanSupplier liveReservation;
        private BlockMenuPreset plannedPreset;
        private AGenerator plannedGenerator;
        private BooleanSupplier plannedRegistration = () -> true;

        private HeldFuelRestore(SlimefunBlockData owner, FuelLoadHold hold, FuelRestoreTicket ticket) {
            this.owner = owner;
            this.hold = hold;
            this.ticket = ticket;
        }

        private boolean ownsRegion(FuelCheckpointPlanner.Machine machine, BooleanSupplier held) {
            if (!held.getAsBoolean()) {
                return false;
            }
            Location location = owner.getLocation();
            World world = location.getWorld();
            return world != null && Slimefun.getSchedulerService().isOwnedByCurrentRegion(location)
                    && world.isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)
                    && machine.slimefunId().equals(owner.getSfId())
                    && machine.worldId().equals(world.getUID()) && machine.worldName().equals(world.getName())
                    && machine.x() == location.getBlockX() && machine.y() == location.getBlockY()
                    && machine.z() == location.getBlockZ() && ownsFuelLoad(owner, hold);
        }

        // Inspection only. The block stays unpublished even after a successful decode.
        void stage(FuelCheckpointPlanner.Machine machine, FuelOperation recipe, FuelHydration hydration) {
            ticket.consume(BlockDataController.this, owner.getKey(), owner.getOwnerChunkKey(), owner.getSfId(),
                    (snapshot, held) -> {
                        BooleanSupplier current = () -> ownsRegion(machine, held);
                        if (!current.getAsBoolean()) {
                            throw new IllegalStateException("Stale fuel restore or wrong region");
                        }
                        var operation = FuelCheckpointPlanner.restore(machine, snapshot, recipe);
                        var items = FuelCheckpointPlanner.restoreInventory(snapshot);
                        if (!current.getAsBoolean()) {
                            throw new IllegalStateException("Fuel owner changed during inventory decode");
                        }
                        hydration.stage(snapshot, operation, items, current);
                        return null;
                    });
        }

        /**
         * Called on the owning region with the independently selected native
         * recipe and a live machine reservation. The future reports SQL only.
         * The coordinator must return to the owner thread for admission.
         */
        CompletableFuture<FuelCheckpointBatch.CommitResult> claim(
                FuelCheckpointPlanner.Machine machine, FuelOperation recipe, BooleanSupplier reservation) {
            return planClaim(machine, recipe, reservation, null);
        }

        /** Preflight the live native registration and all stored slots before SQL. */
        CompletableFuture<FuelCheckpointBatch.CommitResult> claimNative(
                FuelCheckpointPlanner.Machine machine, FuelOperation recipe,
                BooleanSupplier reservation, AGenerator generator) {
            return planClaim(machine, recipe, reservation, java.util.Objects.requireNonNull(generator));
        }

        private CompletableFuture<FuelCheckpointBatch.CommitResult> planClaim(
                FuelCheckpointPlanner.Machine machine, FuelOperation recipe,
                BooleanSupplier reservation, @Nullable AGenerator generator) {
            return ticket.submitClaim(hold, (snapshot, held) -> {
                if (!ownsRegion(machine, held) || !reservation.getAsBoolean()
                        || recipe == null || recipe.getClass() != FuelOperation.class || recipe.getProgress() != 0) {
                    throw new IllegalStateException("Unqualified fuel restore owner or recipe");
                }
                var selected = new FuelOperation(recipe.getIngredient(), recipe.getResult(), recipe.getTotalTicks());
                var proposed = FuelCheckpointPlanner.claimRestore(machine, snapshot, selected);
                if (generator != null) {
                    if (!ownsRegion(machine, held)) {
                        throw new IllegalStateException("Owner changed while validating fuel data");
                    }
                    var preset = BlockMenuPreset.getPreset(machine.slimefunId());
                    BlockMenu.checkFuelLayout(preset, machine.inputs(), machine.outputs(), snapshot.inventory().keySet());
                    plannedRegistration = FuelCheckpointHandoff.heldRegistration(
                            generator, preset, owner.getLocation(), machine, selected);
                    plannedPreset = preset;
                    plannedGenerator = generator;
                }
                if (!reservation.getAsBoolean() || !ownsRegion(machine, held)
                        || !plannedRegistration.getAsBoolean() || !ownsRegion(machine, held)) {
                    throw new IllegalStateException("Fuel owner changed before claim submission");
                }
                plannedRecipe = selected;
                plannedMachine = machine;
                liveReservation = reservation;
                return proposed;
            });
        }

        /**
         * A fresh SQL winner gets one synchronous owner callback. Never pass an
         * inventory or operation captured before the write to the callback.
         * Return false on lost ownership, stale receipts or duplicate delivery.
         */
        boolean admit(ClaimedFuelHydration hydration) {
            return plannedPreset == null && deliver(hydration, null);
        }

        /** Keep the new menu private and locked. No ticker, cache publication or energy payment. */
        boolean admitNative(PreparedFuelHydration hydration) {
            return plannedPreset != null && deliver(null, java.util.Objects.requireNonNull(hydration));
        }

        private boolean deliver(
                @Nullable ClaimedFuelHydration inspection, @Nullable PreparedFuelHydration nativeHydration) {
            return ticket.consumeClaim((claim, held) -> prepare(claim, held, inspection, nativeHydration));
        }

        private boolean prepare(FuelCheckpointBatch claim, BooleanSupplier held,
                @Nullable ClaimedFuelHydration inspection, @Nullable PreparedFuelHydration nativeHydration) {
            BooleanSupplier current = () -> ownsRegion(plannedMachine, held)
                    && liveReservation.getAsBoolean() && ownsRegion(plannedMachine, held)
                    && plannedRegistration.getAsBoolean() && ownsRegion(plannedMachine, held);
            if (!current.getAsBoolean()) {
                return false;
            }
            // Only the marker and revision differ. The batch constructor
            // preserves the operation and slots from the exact before-state.
            var operation = FuelCheckpointPlanner.restore(plannedMachine, claim.before(), plannedRecipe);
            var items = FuelCheckpointPlanner.restoreInventory(claim.before());
            if (operation == null || !current.getAsBoolean()) {
                return false;
            }
            if (nativeHydration == null) {
                java.util.Objects.requireNonNull(inspection).prepare(claim, operation, items, current);
            } else {
                BlockMenu prepared = BlockMenu.prepareFuelRestore(plannedPreset, owner.getLocation(),
                        plannedMachine.inputs(), plannedMachine.outputs(), items);
                if (!current.getAsBoolean()) {
                    return false;
                }
                nativeHydration.prepare(claim, operation, prepared, current);
            }
            return true;
        }

        /**
         * No energy network has accepted this owner. Install exactly once, then
         * detach the same operation before relinquishing owner-thread custody.
         * Do not expose an unlocked menu, a ticker or a mutable operation.
         */
        CompletableFuture<NativeFuelRecovery.Suspended> suspendNative() {
            if (plannedGenerator == null || plannedPreset == null) {
                throw new IllegalStateException("Native claim required");
            }
            var result = new AtomicReference<NativeFuelRecovery.Observation>();
            var confirmation = ticket.suspendClaim((claim, held) ->
                    prepare(claim, held, null, (received, operation, menu, current) -> {
                        var processor = plannedGenerator.getMachineProcessor();
                        var location = owner.getLocation();
                        var pending = operation.getResult();
                        boolean blocked = pending != null && !menu.fits(pending, plannedGenerator.getOutputSlots());
                        var report = new NativeFuelRecovery.Observation(
                                operation.getProgress(), operation.getRemainingTicks(), menu.toInventory().getSize(),
                                pending == null ? null : pending.getType(), pending == null ? 0 : pending.getAmount(),
                                blocked);
                        if (!current.getAsBoolean() || !processor.startOperation(location, operation)) {
                            throw new IllegalStateException("Native processor cannot accept this operation");
                        }
                        boolean unchanged;
                        try {
                            unchanged = processor.getOperation(location) == operation
                                    && operation.getProgress() == report.progress()
                                    && operation.getRemainingTicks() == report.remainingTicks();
                        } finally {
                            if (!processor.detachCheckpointedOperation(location, operation)) {
                                throw new IllegalStateException("Native operation changed during suspension");
                            }
                        }
                        if (!unchanged || !current.getAsBoolean()) {
                            throw new IllegalStateException("Lost native owner during suspension");
                        }
                        result.set(report);
                    }), plannedMachine.base64Values());
            return confirmation.thenApply(suspended -> {
                // Completion runs on storage threads. Use cached keys and the
                // exact original attempt, never world/region state or callbacks.
                var verified = suspended.after().data();
                var next = new FuelLoadHold(hold, verified);
                if (!incompleteBlockInventoryLoads.replace(owner.getKey(), hold, next)) {
                    throw new IllegalStateException("Native suspension owner changed after commit");
                }
                String revision = verified.get(FuelCheckpointBatch.REVISION);
                if (plannedMachine.base64Values()) {
                    revision = new String(java.util.Base64.getDecoder().decode(revision),
                            java.nio.charset.StandardCharsets.UTF_8);
                }
                return new NativeFuelRecovery.Suspended(
                        UUID.fromString(revision), java.util.Objects.requireNonNull(result.get()));
            });
        }

        /**
         * Internal storage handoff for already measured, fixed-rate production.
         * The caller must reserve all owners and independently establish the
         * receiver capacities. Receivers are deliberately restricted to exact,
         * unloaded ordinary blocks. SQL receipt delivery cannot activate a ticker.
         */
        CompletableFuture<PaidInterval> settleNative(
                List<FuelReceiver> requested, ProductionObservation observation) {
            if (plannedPreset == null || requested.isEmpty()
                    || requested.size() > NetworkSettlementBatch.MAX_ACCOUNTS) {
                throw new IllegalStateException("Expected a native claim and bounded receiver list");
            }
            var receivers = List.copyOf(requested);
            var revision = UUID.randomUUID();
            var payment = new AtomicReference<PendingPayment>();
            boolean admitted = admitNative((claim, operation, menu, current) -> {
                checkParticipants(receivers);
                BooleanSupplier valid = () -> {
                    if (!current.getAsBoolean()) return false;
                    checkParticipants(receivers);
                    return true;
                };
                if (!valid.getAsBoolean() || operation.isFinished()) {
                    throw new IllegalStateException("No remaining fixed-rate production");
                }
                var measured = observation.observe(operation, valid);
                if (!valid.getAsBoolean()) throw new IllegalStateException("Changed owner during measurement");
                var plan = FuelCheckpointPlanner.settleClaimedProduction(
                        plannedMachine, claim, revision, plannedRecipe, operation, measured.ticks(), measured.joules(),
                        receivers.stream().map(FuelReceiver::credit).toList());
                if (!valid.getAsBoolean()) throw new IllegalStateException("Changed owner before payment");
                payment.set(pinPayment(plan, receivers, operation.getProgress(), revision));
            });
            if (!admitted || payment.get() == null) {
                throw new IllegalStateException("No fresh native payment admission");
            }
            return payment.get().submit();
        }

        private void checkParticipants(List<FuelReceiver> receivers) {
            // Establish ownership of every region before any receiver block, menu
            // or cached identity lookup. Never force a chunk load to settle.
            for (var entry : receivers) {
                var pos = entry.owner().getLocation();
                if (!Slimefun.getSchedulerService().isOwnedByCurrentRegion(pos)) {
                    throw new IllegalStateException("Receiver belongs to another region");
                }
            }
            for (var entry : receivers) {
                var block = entry.owner();
                var credit = entry.credit();
                var pos = block.getLocation();
                World world = pos.getWorld();
                if (block.getClass() != SlimefunBlockData.class || world == null
                        || !plannedMachine.worldId().equals(world.getUID())
                        || !plannedMachine.worldName().equals(world.getName())
                        || pos.getBlockX() != credit.x() || pos.getBlockY() != credit.y()
                        || pos.getBlockZ() != credit.z()
                        || !world.isChunkLoaded(credit.x() >> 4, credit.z() >> 4)
                        || !block.getSfId().equals(credit.slimefunId()) || block == owner
                        || !isCurrentBlockData(block) || block.isPendingRemove() || block.isDataLoaded()
                        || block.getBlockMenu() != null || isInventoryMutationBlocked(pos)) {
                    throw new IllegalStateException("Network receiver unavailable");
                }
            }
        }

        private PendingPayment pinPayment(NetworkSettlementBatch plan, List<FuelReceiver> receivers,
                int progress, UUID revision) {
            var pins = new HashMap<String, PaymentOwner>();
            pins.put(owner.getKey(), new PaymentOwner(hold.owner, hold.chunkKey));
            for (int i = 0; i < receivers.size(); i++) {
                var block = receivers.get(i).owner();
                var change = plan.accounts().get(i);
                if (!change.location().equals(block.getKey()) || !change.chunk().equals(block.getOwnerChunkKey())) {
                    throw new IllegalStateException("Inconsistent payment owner");
                }
                pins.put(block.getKey(), new PaymentOwner(new WeakReference<>(block), change.chunk()));
            }
            var group = new PaymentHold(pins);
            if (!incompleteBlockInventoryLoads.replace(owner.getKey(), hold, group)) {
                throw new IllegalStateException("Fuel recovery attempt was replaced");
            }
            try {
                for (var entry : receivers) {
                    if (incompleteBlockInventoryLoads.putIfAbsent(entry.owner().getKey(), group) != null) {
                        throw new IllegalStateException("Receiver load already in progress");
                    }
                }
                var fence = ticket.reservePayment(plan, group);
                return new PendingPayment(plan, group, fence, progress, revision);
            } catch (RuntimeException | Error failure) {
                releasePins(group, hold);
                throw failure;
            }
        }

        private void releasePins(PaymentHold group, FuelLoadHold source) {
            boolean retained = incompleteBlockInventoryLoads.replace(owner.getKey(), group, source);
            for (String key : group.owners.keySet()) {
                if (!key.equals(owner.getKey())) incompleteBlockInventoryLoads.remove(key, group);
            }
            if (!retained) throw new IllegalStateException("Payment lost its recovery hold");
        }

        private final class PendingPayment {
            private final NetworkSettlementBatch plan;
            private final PaymentHold group;
            private final EndpointWriteFence fence;
            private final int progress;
            private final UUID revision;

            PendingPayment(NetworkSettlementBatch plan, PaymentHold group, EndpointWriteFence fence,
                    int progress, UUID revision) {
                this.plan = plan;
                this.group = group;
                this.fence = fence;
                this.progress = progress;
                this.revision = revision;
            }

            CompletableFuture<PaidInterval> submit() {
                NetworkSettlementWriteReceipt receipt;
                try {
                    receipt = submitFencedNetworkSettlement(plan, fence);
                } catch (RuntimeException | Error failure) {
                    releaseAfterFailure(failure);
                    throw failure;
                }
                // Only the actual queue receipt can release these pins. A cancelled
                // or fabricated completion of the returned copy is observational.
                return receipt.confirmation().handle((result, failure) -> {
                    if (failure != null) {
                        releaseAfterFailure(failure);
                        throw new CompletionException(failure);
                    }
                    var next = new FuelLoadHold(hold, plan.fuel().after().data());
                    fence.close();
                    releasePins(group, next);
                    return new PaidInterval(revision, progress, plan.actuallyProduced(), result);
                }).copy();
            }

            private void releaseAfterFailure(Throwable cause) {
                try {
                    // close refuses an unresolved commit. Leave every participant
                    // offline if the actual stored outcome could not be established.
                    fence.close();
                    releasePins(group, hold);
                } catch (IllegalStateException uncertain) {
                    cause.addSuppressed(uncertain);
                }
            }
        }

        CompletableFuture<FuelCheckpointBatch.CommitResult> reconcileClaim() {
            return ticket.reconcileClaim();
        }

        @Override
        public void close() {
            ticket.close();
        }
    }

    private static boolean hasTrackedFuel(List<RecordSet> metadata) {
        for (RecordSet row : metadata) {
            if (FuelCheckpointBatch.isTrackingKey(row.getString(FieldKey.DATA_KEY))) {
                return true;
            }
        }
        return false;
    }

    private static void requireOrdinaryFuelLoad(List<RecordSet> metadata, String owner) {
        if (hasTrackedFuel(metadata)) {
            throw StoredInventoryReader.refused(
                    owner, "native fuel lifecycle requires owner-qualified restoration", null);
        }
    }

    private boolean ownsBlockLoadAttempt(SlimefunBlockData blockData, Object attempt) {
        return isCurrentBlockData(blockData) && incompleteBlockInventoryLoads.get(blockData.getKey()) == attempt;
    }

    public void loadDataAsync(ASlimefunDataContainer container, IAsyncReadCallback<ASlimefunDataContainer> callback) {
        scheduleReadTask(() -> {
            if (container instanceof SlimefunBlockData blockData) {
                var loaded = loadCurrentBlockData(blockData);
                if (loaded instanceof SlimefunUniversalBlockData converted) {
                    // Successful conversion intentionally retires the ordinary source. Generic callers
                    // still receive the exact converted owner; never resolve an obsolete request by location.
                    invokeCurrentBlockCallback(
                            callback, loaded, () -> isCurrentConversion(converted, blockData.getKey()));
                } else {
                    invokeCurrentBlockCallback(callback, loaded, () -> isCurrentBlockData(blockData));
                }
            } else if (container instanceof SlimefunUniversalData uniData) {
                loadUniversalData(uniData);
                invokeCallback(callback, container);
            } else {
                invokeCallback(callback, container);
            }
        });
    }

    public void loadBlockDataAsync(SlimefunBlockData blockData, IAsyncReadCallback<SlimefunBlockData> callback) {
        scheduleReadTask(() -> {
            loadBlockData(blockData);
            invokeCurrentBlockCallback(callback, blockData, () -> isCurrentBlockData(blockData));
        });
    }

    public void loadBlockDataAsync(
            List<SlimefunBlockData> blockDataList, IAsyncReadCallback<List<SlimefunBlockData>> callback) {
        // A caller editing its original list after submission cannot change which owners this
        // request loads or bypass the generation checks before its result is delivered.
        var requestedOwners = List.copyOf(blockDataList);
        scheduleReadTask(() -> {
            requestedOwners.forEach(this::loadBlockData);
            invokeCurrentBlockCallback(
                    callback,
                    new ArrayList<>(requestedOwners),
                    () -> requestedOwners.stream().allMatch(this::isCurrentBlockData));
        });
    }

    private <T> void invokeCurrentBlockCallback(IAsyncReadCallback<T> callback, T result, BooleanSupplier isCurrent) {
        // Recheck inside the actual delivery task: callback dispatch itself can be delayed until
        // after replacement. Preserve the caller's executor choice and its not-found cleanup path.
        IAsyncReadCallback<T> guarded = callback == null
                ? null
                : new IAsyncReadCallback<>() {
                    @Override
                    public boolean runOnMainThread() {
                        return callback.runOnMainThread();
                    }

                    @Override
                    public void onResult(T value) {
                        if (isCurrent.getAsBoolean()) {
                            callback.onResult(value);
                        } else {
                            callback.onResultNotFound();
                        }
                    }

                    @Override
                    public void onResultNotFound() {
                        callback.onResultNotFound();
                    }
                };
        invokeCallback(guarded, result);
    }

    private boolean isCurrentConversion(SlimefunUniversalBlockData converted, String sourceLocation) {
        return !isShuttingDown()
                && !isDestroyed()
                && converted.isDataLoaded()
                && !converted.isPendingRemove()
                && loadedUniversalData.get(converted.getUUID()) == converted
                && sourceLocation.equals(converted.getKnownLocationKey());
    }

    @ParametersAreNonnullByDefault
    public void loadUniversalData(SlimefunUniversalData uniData) {
        if (uniData.isDataLoaded()) {
            return;
        }
        var key = new RecordKey(DataScope.UNIVERSAL_DATA);
        key.addCondition(FieldKey.UNIVERSAL_UUID, uniData.getKey());
        key.addField(FieldKey.DATA_KEY);
        key.addField(FieldKey.DATA_VALUE);
        lock.lock(key);
        try {
            if (uniData.isDataLoaded()) {
                return;
            }
            incompleteInventoryLoads.add(uniData.getKey());
            if (uniData instanceof SlimefunUniversalBlockData block) {
                inventoryRecoveryLocations.remember(uniData.getKey(), block.getKnownLocationKey());
            }
            var kvData = getData(key);
            if (uniData.hasTrait(UniversalDataTrait.BLOCK)) {
                for (RecordSet row : kvData) {
                    if (UniversalDataTrait.BLOCK.getReservedKey().equals(row.getString(FieldKey.DATA_KEY))) {
                        inventoryRecoveryLocations.remember(
                                uniData.getKey(),
                                InventoryRecoveryLocations.canonicalLocationKey(
                                        DataUtils.blockDataDebase64(row.getString(FieldKey.DATA_VALUE))));
                    }
                }
            }
            var menuKey = new RecordKey(DataScope.UNIVERSAL_INVENTORY);
            menuKey.addCondition(FieldKey.UNIVERSAL_UUID, uniData.getKey());
            menuKey.addField(FieldKey.INVENTORY_SLOT);
            menuKey.addField(FieldKey.INVENTORY_ITEM);
            var inv = StoredInventoryReader.read(getData(menuKey), 54, "universal " + uniData.getKey());
            var menuPreset = uniData.hasTrait(UniversalDataTrait.INVENTORY)
                    ? UniversalMenuPreset.getPreset(uniData.getSfId())
                    : null;
            if (menuPreset == null && StoredInventoryReader.hasItems(inv)) {
                throw StoredInventoryReader.refused(uniData.getKey(), "inventory trait or preset is unavailable", null);
            }
            kvData.forEach(recordSet -> uniData.setCacheInternal(
                    recordSet.getString(FieldKey.DATA_KEY),
                    DataUtils.blockDataDebase64(recordSet.getString(FieldKey.DATA_VALUE)),
                    false));
            uniData.setIsDataLoaded(true);
            loadedUniversalData.putIfAbsent(uniData.getUUID(), uniData);
            if (menuPreset != null) {
                Location location = null;
                if (uniData instanceof SlimefunUniversalBlockData ubd
                        && ubd.hasTrait(UniversalDataTrait.BLOCK)
                        && ubd.getLastPresent() != null) {
                    location = ubd.getLastPresent().toLocation();
                }
                uniData.setMenu(new UniversalMenu(menuPreset, uniData.getUUID(), location, inv));
                var content = uniData.getMenuContents();
                if (content != null) {
                    invSnapshots.put(uniData.getKey(), new InvSnapshot(content));
                }
            }
            // Publish ticking only after the entire stored inventory was decoded and installed.
            if (uniData instanceof SlimefunUniversalBlockData ubd && ubd.hasTrait(UniversalDataTrait.BLOCK)) {
                var sfItem = SlimefunItem.getById(ubd.getSfId());
                if (sfItem != null && sfItem.isTicking() && ubd.getLastPresent() != null) {
                    Slimefun.getTickerTask().enableTicker(ubd.getLastPresent().toLocation(), ubd.getUUID());
                }
            }
            incompleteInventoryLoads.remove(uniData.getKey());
            inventoryRecoveryLocations.clear(uniData.getKey());
            // Publish a fast hint only after all persisted inventory records
            // decode and menus/tickers are fully installed without errors.
            if (uniData instanceof SlimefunUniversalBlockData block && block.getLastPresent() != null) {
                universalBlockLocationHints.remember(block.getKnownLocationKey(), block.getUUID());
            }
        } catch (Exception | LinkageError failure) {
            incompleteInventoryLoads.add(uniData.getKey());
            uniData.setIsDataLoaded(false);
            var menu = uniData.getMenu();
            if (menu != null) {
                menu.lock();
            }
            uniData.setMenu(null);
            invSnapshots.remove(uniData.getKey());
            loadedUniversalData.remove(uniData.getUUID(), uniData);
            if (uniData instanceof SlimefunUniversalBlockData block) {
                universalBlockLocationHints.forget(block.getKnownLocationKey(), block.getUUID());
            }
            throw StoredInventoryReader.refused("universal " + uniData.getKey(), "load did not complete", failure);
        } finally {
            lock.unlock(key);
        }
    }

    @ParametersAreNonnullByDefault
    public void loadUniversalDataAsync(
            SlimefunUniversalData uniData, IAsyncReadCallback<SlimefunUniversalData> callback) {
        scheduleReadTask(() -> {
            loadUniversalData(uniData);
            invokeCallback(callback, uniData);
        });
    }

    public SlimefunChunkData getChunkData(Chunk chunk) {
        checkDestroy();
        loadChunk(chunk, false);
        return getChunkDataCache(chunk, false);
    }

    public CompletableFuture<SlimefunChunkData> getChunkDataAsync(Chunk chunk) {
        checkDestroy();
        SlimefunChunkData chunkData = getChunkDataCache(chunk, true);
        if (chunkData.isDataLoaded()) {
            return CompletableFuture.completedFuture(chunkData);
        }

        // loadChunk fires SlimefunChunkDataLoadEvent and touches Bukkit chunk state. Route the load through the
        // scheduler that owns this chunk without reading a block from an arbitrary caller thread first.
        CompletableFuture<SlimefunChunkData> future = new CompletableFuture<>();
        var task = Slimefun.runSyncAt(chunkSchedulerAnchor(chunk), () -> {
            try {
                future.complete(getChunkData(chunk));
            } catch (Throwable error) {
                future.completeExceptionally(error);
            }
        });

        // Unit tests execute runSync immediately and return null. A null task with an incomplete
        // future means the plugin was disabled before the load could be scheduled.
        if (task == null && !future.isDone()) {
            future.completeExceptionally(
                    new IllegalStateException("Cannot load Slimefun chunk data because the plugin is disabled."));
        }
        return future;
    }

    static Location chunkSchedulerAnchor(Chunk chunk) {
        return new Location(chunk.getWorld(), chunk.getX() << 4, 0, chunk.getZ() << 4);
    }

    public void getChunkDataAsync(Chunk chunk, IAsyncReadCallback<SlimefunChunkData> callback) {
        getChunkDataAsync(chunk).whenComplete((result, error) -> {
            if (error != null) {
                logger.log(Level.SEVERE, "Exception thrown while loading Slimefun chunk data.", error);
            } else {
                invokeCallback(callback, result);
            }
        });
    }

    public void saveAllBlockInventories() {
        var chunks = new HashSet<>(loadedChunk.values());
        chunks.forEach(chunk -> chunk.getAllCacheInternal().forEach(block -> {
            if (block.isPendingRemove() || !block.isDataLoaded()) {
                return;
            }
            var menu = block.getBlockMenu();
            if (menu == null || !menu.isDirty()) {
                return;
            }

            saveBlockInventory(block);
        }));
    }

    public void saveAllUniversalInventories() {
        var uniData = new HashSet<>(loadedUniversalData.values());
        uniData.forEach(data -> {
            if (data.isPendingRemove() || !data.isDataLoaded()) {
                return;
            }
            var menu = data.getMenu();
            if (menu == null || !menu.isDirty()) {
                return;
            }

            saveUniversalInventory(data);
        });
    }

    private void requireCompleteInventoryLoad(String owner) {
        if (incompleteInventoryLoads.contains(owner) || incompleteBlockInventoryLoads.containsKey(owner)) {
            throw StoredInventoryReader.refused(owner, "read not completed", null);
        }
    }

    /**
     * Reports whether a known incomplete inventory load protects this block position.
     * This read-only check does not fetch data, resolve chunks, or clear recovery state.
     * Callers handling player events should cancel before producing drops or changing blocks.
     */
    public boolean isInventoryMutationBlocked(@Nonnull Location location) {
        if (incompleteInventoryLoads.isEmpty()
                && incompleteBlockInventoryLoads.isEmpty()
                && inventoryRecoveryLocations.isEmpty()) {
            return false;
        }
        String key = LocationUtils.getLocKey(location);
        return incompleteInventoryLoads.contains(key)
                || incompleteBlockInventoryLoads.containsKey(key)
                || inventoryRecoveryLocations.containsLocation(key);
    }

    void requireMutableBlockLocation(Location location) {
        requireCompleteInventoryLoad(LocationUtils.getLocKey(location));
        requireNoIncompleteUniversalAt(location);
    }

    private void requireNoIncompleteUniversalAt(Location location) {
        String key = LocationUtils.getLocKey(location);
        if (inventoryRecoveryLocations.containsLocation(key)) {
            throw StoredInventoryReader.refused(key, "a universal inventory at this location needs recovery", null);
        }
    }

    private void requireMutableScope(World world, @Nullable Chunk chunk) {
        String prefix = world.getName() + ";";
        Set<String> protectedLocations = new HashSet<>(incompleteInventoryLoads);
        protectedLocations.addAll(incompleteBlockInventoryLoads.keySet());
        protectedLocations.addAll(inventoryRecoveryLocations.locationKeys());
        for (String key : protectedLocations) {
            if (key.startsWith(prefix)
                    && (chunk == null
                            || InventoryRecoveryLocations.isInChunk(key, prefix, chunk.getX(), chunk.getZ()))) {
                throw StoredInventoryReader.refused(key, "bulk removal includes an incomplete inventory", null);
            }
        }
    }

    public void saveBlockInventory(SlimefunBlockData blockData) {
        saveBlockInventoryAsync(blockData).whenComplete((ignored, failure) -> {
            if (failure != null) {
                logger.log(Level.SEVERE, "Failed to persist Slimefun block inventory " + blockData.getKey(), failure);
            }
        });
    }

    /**
     * Stages an immutable block-inventory state and completes only after its exact
     * changed-slot write batch has reached the database queue completion boundary,
     * or the retired generation was skipped. This legacy Void receipt is not
     * evidence of an exact persisted inventory.
     */
    public CompletableFuture<Void> saveBlockInventoryAsync(@Nonnull SlimefunBlockData blockData) {
        return saveBlockInventoryAsync(blockData, null);
    }

    /**
     * Queue a Doctor menu save only for the current block generation. Fail if the owner
     * retires before the queue finishes, including when the writer skipped this save.
     * A successful queue completion can include a no-op. It provides neither a fresh
     * database readback nor an exclusive reservation for a subsequent transfer.
     */
    @ApiStatus.Internal
    public CompletableFuture<Void> saveCurrentBlockInventoryAsync(@Nonnull SlimefunBlockData blockData) {
        return saveBlockInventoryQueueReceiptAsync(blockData).thenAccept(receipt -> {
            if (receipt != BlockInventoryQueueReceipt.QUEUE_COMPLETED) {
                throw new IllegalStateException("Inventory owner changed during Doctor save: " + receipt);
            }
        });
    }

    enum BlockInventoryQueueReceipt {
        SKIPPED_INACTIVE_OWNER,
        OWNER_LOST_AT_QUEUE_COMPLETION,
        QUEUE_COMPLETED
    }

    /**
     * Internal receipt for an exact current ordinary owner. QUEUE_COMPLETED
     * includes a no-op and only describes the queue completion boundary, not
     * an independent database readback or an owner reservation. The owner can
     * retire immediately afterward. Do not use this as a transfer commit.
     */
    CompletableFuture<BlockInventoryQueueReceipt> saveBlockInventoryQueueReceiptAsync(
            @Nonnull SlimefunBlockData blockData) {
        var receipt = new AtomicReference<BlockInventoryQueueReceipt>();
        return saveBlockInventoryAsync(blockData, receipt)
                .thenApply(ignored -> java.util.Objects.requireNonNull(receipt.get()));
    }

    private boolean isInactiveInventoryOwner(SlimefunBlockData blockData, boolean requireCurrentOwner) {
        return blockData.isInventoryPersistenceRetired() || (requireCurrentOwner && !isCurrentBlockData(blockData));
    }

    private CompletableFuture<Void> saveBlockInventoryAsync(
            @Nonnull SlimefunBlockData blockData, @Nullable AtomicReference<BlockInventoryQueueReceipt> receipt) {
        boolean requireCurrentOwner = receipt != null;
        if (isInactiveInventoryOwner(blockData, requireCurrentOwner)) {
            if (receipt != null) {
                receipt.set(BlockInventoryQueueReceipt.SKIPPED_INACTIVE_OWNER);
            }
            return CompletableFuture.completedFuture(null);
        }
        try {
            return withNetworkInventoryPreparation(blockData.getKey(), () -> {
                requireCompleteInventoryLoad(blockData.getKey());
                BlockMenu menu = blockData.getBlockMenu();
                long changeSequence = menu == null ? 0L : menu.captureChangeSequence();
                ItemStack[] contents = copyInventoryContents(blockData.getMenuContents());
                String snapshotKey = blockData.getKey();
                String chainKey = "block:" + snapshotKey;
                InvSnapshot stagedSnapshot = contents == null ? null : new InvSnapshot(contents);
                Map<Integer, InventoryWrite> stagedWrites =
                        stageInventoryWrites(DataScope.BLOCK_INVENTORY, FieldKey.LOCATION, snapshotKey, contents);

                return chainInventorySave(chainKey, () -> {
                    synchronized (blockData.inventoryPersistenceLock()) {
                        if (isInactiveInventoryOwner(blockData, requireCurrentOwner)) {
                            if (receipt != null) {
                                receipt.set(BlockInventoryQueueReceipt.SKIPPED_INACTIVE_OWNER);
                            }
                            return CompletableFuture.completedFuture(null);
                        }
                        var persisted = persistInventoryStage(
                                snapshotKey,
                                new LocationKey(DataScope.NONE, blockData.getLocation()),
                                contents,
                                stagedSnapshot,
                                stagedWrites,
                                menu,
                                changeSequence,
                                blockData);
                        if (receipt == null) {
                            return persisted;
                        }
                        return persisted.thenRun(() -> {
                            synchronized (blockData.inventoryPersistenceLock()) {
                                receipt.set(
                                        isInactiveInventoryOwner(blockData, true)
                                                ? BlockInventoryQueueReceipt.OWNER_LOST_AT_QUEUE_COMPLETION
                                                : BlockInventoryQueueReceipt.QUEUE_COMPLETED);
                            }
                        });
                    }
                });
            });
        } catch (RuntimeException | LinkageError failure) {
            // No write has been submitted and no dirty token/snapshot was acknowledged.
            // Keep the previous persisted baseline and let a later save retry this state.
            return CompletableFuture.failedFuture(failure);
        }
    }

    public void saveBlockInventorySlot(SlimefunBlockData blockData, int slot) {
        // Route legacy slot-save callers through the acknowledgement-aware batch.
        // Persisting all currently changed slots avoids creating an untracked
        // per-slot write that can race the inventory snapshot.
        saveBlockInventory(blockData);
    }

    public Set<SlimefunChunkData> getAllLoadedChunkData() {
        return new HashSet<>(loadedChunk.values());
    }

    public Set<SlimefunUniversalData> getAllLoadedUniversalData() {
        return new HashSet<>(loadedUniversalData.values());
    }

    public void removeAllDataInChunk(Chunk chunk) {
        checkDestroy();
        requireMutableScope(chunk.getWorld(), chunk);
        // A settlement endpoint may be persisted but not currently in this
        // chunk cache. Fence the entire scope before discovering/removing
        // storage rows and before retiring any live owner or ticker.
        var worldPrefix = chunk.getWorld().getName() + ";";
        int x = chunk.getX();
        int z = chunk.getZ();
        boolean admitted = tryRunNetworkBulkRetirementPreparation(
                location -> location.startsWith(worldPrefix)
                        && InventoryRecoveryLocations.isInChunk(location, worldPrefix, x, z),
                () -> {
                    var cKey = LocationUtils.getChunkKey(chunk);
                    var removalKeys = prepareChunkRemovalKeys(cKey, false);
                    var cache = loadedChunk.get(cKey);

                    if (cache != null) {
                        retireChunkPersistence(cache);
                        var owners = cache.getAllBlockData();
                        // A partially loaded chunk can already contain real
                        // owners. Retire before dropping the cache.
                        owners.forEach(this::retireBlockInventoryPersistence);
                        loadedChunk.remove(cKey, cache);
                        if (cache.isDataLoaded()) {
                            owners.forEach(this::clearBlockCacheAndTasks);
                        }
                    }
                    removalKeys.forEach(this::deleteData);
                });
        if (!admitted) {
            throw new IllegalStateException("Network settlement has reserved a block in this chunk");
        }
    }

    public void removeAllDataInChunkAsync(Chunk chunk, Runnable onFinishedCallback) {
        scheduleWriteTask(() -> {
            removeAllDataInChunk(chunk);
            onFinishedCallback.run();
        });
    }

    public void removeAllDataInWorld(World world) {
        checkDestroy();
        requireMutableScope(world, null);
        var prefix = world.getName() + ";";
        // A whole-world deletion cannot infer safety from the loaded cache:
        // guard even an unloaded settlement parent before dropping any rows.
        boolean admitted = tryRunNetworkBulkRetirementPreparation(
                location -> location.startsWith(prefix),
                () -> {
                    var removalKeys = prepareChunkRemovalKeys(prefix, true);
                    // 1. remove block cache
                    var loadedBlockData = new HashSet<SlimefunBlockData>();
                    for (var chunkData : getAllLoadedChunkData(world)) {
                        retireChunkPersistence(chunkData);
                        var owners = chunkData.getAllBlockData();
                        owners.forEach(this::retireBlockInventoryPersistence);
                        loadedBlockData.addAll(owners);
                        chunkData.removeAllCacheInternal();
                    }

                    // 2. remove ticker and delayed tasks
                    loadedBlockData.forEach(this::clearBlockCacheAndTasks);

                    // 3. remove from database
                    removalKeys.forEach(this::deleteData);

                    // 4. remove chunk cache
                    loadedChunk.entrySet().removeIf(entry -> entry.getKey().startsWith(prefix));
                });
        if (!admitted) {
            throw new IllegalStateException("Network settlement has reserved a block in this world");
        }
    }

    public void removeAllDataInWorldAsync(World world, Runnable onFinishedCallback) {
        scheduleWriteTask(() -> {
            removeAllDataInWorld(world);
            onFinishedCallback.run();
        });
    }

    public void saveUniversalInventory(@Nonnull SlimefunUniversalData universalData) {
        saveUniversalInventoryAsync(universalData).whenComplete((ignored, failure) -> {
            if (failure != null) {
                logger.log(
                        Level.SEVERE,
                        "Failed to persist Slimefun universal inventory " + universalData.getKey(),
                        failure);
            }
        });
    }

    /**
     * Stages an immutable universal-inventory state and serializes save attempts
     * for the same UUID so acknowledgements cannot complete out of order.
     */
    public CompletableFuture<Void> saveUniversalInventoryAsync(@Nonnull SlimefunUniversalData universalData) {
        try {
            requireCompleteInventoryLoad(universalData.getKey());
            UniversalMenu menu = universalData.getMenu();
            long changeSequence = menu == null ? 0L : menu.captureChangeSequence();
            ItemStack[] contents = copyInventoryContents(universalData.getMenuContents());
            String snapshotKey = universalData.getKey();
            String chainKey = "universal:" + snapshotKey;
            InvSnapshot stagedSnapshot = contents == null ? null : new InvSnapshot(contents);
            Map<Integer, InventoryWrite> stagedWrites = stageInventoryWrites(
                    DataScope.UNIVERSAL_INVENTORY, FieldKey.UNIVERSAL_UUID, universalData.getKey(), contents);

            return chainInventorySave(
                    chainKey,
                    () -> persistInventoryStage(
                            snapshotKey,
                            new UUIDKey(DataScope.NONE, universalData.getKey()),
                            contents,
                            stagedSnapshot,
                            stagedWrites,
                            menu,
                            changeSequence,
                            null));
        } catch (RuntimeException | LinkageError failure) {
            // No write has been submitted and no dirty token/snapshot was acknowledged.
            // Keep the previous persisted baseline and let a later save retry this state.
            return CompletableFuture.failedFuture(failure);
        }
    }

    CompletableFuture<Void> chainInventorySave(
            @Nonnull String chainKey, @Nonnull java.util.function.Supplier<CompletableFuture<Void>> saveAttempt) {
        var next = new CompletableFuture<Void>();
        CompletableFuture<Void> previous;
        synchronized (inventorySaveChains) {
            // Reserve the successor before running any continuation. A completed
            // predecessor can invoke thenCompose inline on the submitting thread.
            previous = inventorySaveChains.put(chainKey, next);
        }

        // Never invoke a stage, per-container lock or writer submission while
        // holding the global inventory-chain monitor. Unrelated owners must be
        // able to submit independently.
        CompletableFuture<Void> start = previous == null
                ? CompletableFuture.completedFuture(null)
                : previous.handle((ignored, failure) -> null);
        start.thenCompose(ignored -> saveAttempt.get()).whenComplete((ignored, failure) -> {
            synchronized (inventorySaveChains) {
                inventorySaveChains.remove(chainKey, next);
            }
            if (failure == null) {
                next.complete(null);
            } else {
                next.completeExceptionally(failure);
            }
        });
        // An addon completing or cancelling its returned future must not release
        // another save before the actual database stage is acknowledged.
        return next.copy();
    }

    private CompletableFuture<Void> persistInventoryStage(
            @Nonnull String snapshotKey,
            @Nonnull ScopeKey scopeKey,
            @Nullable ItemStack[] contents,
            @Nullable InvSnapshot stagedSnapshot,
            @Nonnull Map<Integer, InventoryWrite> stagedWrites,
            @Nullable DirtyChestMenu menu,
            long changeSequence,
            @Nullable SlimefunBlockData blockOwner) {
        requireCompleteInventoryLoad(snapshotKey);
        InvSnapshot acknowledged = invSnapshots.get(snapshotKey);
        Set<Integer> changed = uncertainInventoryBaselines.contains(snapshotKey)
                ? new HashSet<>(stagedWrites.keySet())
                : InvStorageUtils.getChangedSlots(acknowledged, contents);

        if (changed.isEmpty()) {
            acknowledgeInventoryStage(snapshotKey, stagedSnapshot, menu, changeSequence);
            uncertainInventoryBaselines.remove(snapshotKey);
            return CompletableFuture.completedFuture(null);
        }

        var completions = new ArrayList<CompletableFuture<Void>>(changed.size());
        try {
            for (int slot : changed) {
                InventoryWrite write = stagedWrites.get(slot);
                if (write == null) {
                    throw new IllegalStateException("Missing staged inventory write for slot " + slot);
                }

                CompletableFuture<Void> completion = write.data() == null
                        ? scheduleDeleteTaskWithCompletion(scopeKey, write.key(), true)
                        : scheduleWriteTaskWithCompletion(scopeKey, write.key(), write.data(), true);
                completions.add(completion);
            }
        } catch (RuntimeException | LinkageError failure) {
            completions.add(CompletableFuture.failedFuture(failure));
        }

        CompletableFuture<Void> batch = CompletableFuture.allOf(completions.toArray(CompletableFuture[]::new));
        return batch.whenComplete((ignored, failure) -> {
            if (blockOwner == null) {
                completeInventoryStage(snapshotKey, stagedSnapshot, menu, changeSequence, failure);
            } else {
                synchronized (blockOwner.inventoryPersistenceLock()) {
                    if (!blockOwner.isInventoryPersistenceRetired()) {
                        completeInventoryStage(snapshotKey, stagedSnapshot, menu, changeSequence, failure);
                    }
                }
            }
        });
    }

    private void completeInventoryStage(
            @Nonnull String snapshotKey,
            @Nullable InvSnapshot stagedSnapshot,
            @Nullable DirtyChestMenu menu,
            long changeSequence,
            @Nullable Throwable failure) {
        if (failure == null) {
            acknowledgeInventoryStage(snapshotKey, stagedSnapshot, menu, changeSequence);
            uncertainInventoryBaselines.remove(snapshotKey);
        } else {
            // A failed/partially submitted batch has an unknown database
            // baseline. Force the next retry to rewrite/delete every staged
            // slot, including the contents == null deletion case.
            invSnapshots.remove(snapshotKey);
            uncertainInventoryBaselines.add(snapshotKey);
        }
    }

    private void acknowledgeInventoryStage(
            @Nonnull String snapshotKey,
            @Nullable InvSnapshot stagedSnapshot,
            @Nullable DirtyChestMenu menu,
            long changeSequence) {
        if (stagedSnapshot == null) {
            invSnapshots.remove(snapshotKey);
        } else {
            invSnapshots.put(snapshotKey, stagedSnapshot);
        }

        if (menu != null) {
            menu.acknowledgeChanges(changeSequence);
        }
    }

    private Map<Integer, InventoryWrite> stageInventoryWrites(
            @Nonnull DataScope inventoryScope,
            @Nonnull FieldKey ownerField,
            @Nonnull String ownerValue,
            @Nullable ItemStack[] contents) {
        // Block and universal menus are chest-style inventories with a
        // maximum persisted slot range of 0..53. Always stage that complete
        // range so menu-size shrinkage and failed deletion retries can remove
        // stale higher slots deterministically.
        int size = 54;
        Map<Integer, InventoryWrite> staged = new HashMap<>(size);

        for (int slot = 0; slot < size; slot++) {
            var key = new RecordKey(inventoryScope);
            key.addCondition(ownerField, ownerValue);
            key.addCondition(FieldKey.INVENTORY_SLOT, slot + "");
            key.addField(FieldKey.INVENTORY_ITEM);

            ItemStack item = contents == null || slot >= contents.length ? null : contents[slot];
            if (item == null || item.isEmpty()) {
                staged.put(slot, new InventoryWrite(key, null));
            } else {
                var data = new RecordSet();
                data.put(ownerField, ownerValue);
                data.put(FieldKey.INVENTORY_SLOT, slot + "");
                // RecordSet serializes the ItemStack immediately. No Bukkit/Paper
                // inventory serialization is deferred to a database completion thread.
                data.put(FieldKey.INVENTORY_ITEM, item);
                staged.put(slot, new InventoryWrite(key, data));
            }
        }

        return staged;
    }

    @Nullable private ItemStack[] copyInventoryContents(@Nullable ItemStack[] contents) {
        if (contents == null) {
            return null;
        }

        ItemStack[] copy = new ItemStack[contents.length];
        for (int i = 0; i < contents.length; i++) {
            copy[i] = contents[i] == null ? null : contents[i].clone();
        }
        return copy;
    }

    @Nullable private ItemStack snapshotInventoryItem(@Nullable ItemStack[] contents, int slot) {
        if (contents == null || slot < 0 || slot >= contents.length) {
            return null;
        }

        ItemStack item = contents[slot];
        return item == null ? null : item.clone();
    }

    private record InventoryWrite(
            @Nonnull RecordKey key, @Nullable RecordSet data) {}

    public Set<SlimefunChunkData> getAllLoadedChunkData(World world) {
        var prefix = world.getName() + ";";
        var re = new HashSet<SlimefunChunkData>();
        loadedChunk.forEach((k, v) -> {
            if (k.startsWith(prefix)) {
                re.add(v);
            }
        });
        return re;
    }

    public void removeFromAllChunkInWorld(World world, String key) {
        var req = new RecordKey(DataScope.CHUNK_DATA);
        req.addPrefixCondition(FieldKey.CHUNK, world.getName() + ";");
        req.addExactCondition(FieldKey.DATA_KEY, key);
        validateRecordKey(req);
        deleteData(req);
        getAllLoadedChunkData(world).forEach(data -> data.removeData(key));
    }

    public void removeFromAllChunkInWorldAsync(World world, String key, Runnable onFinishedCallback) {
        scheduleWriteTask(() -> {
            removeFromAllChunkInWorld(world, key);
            onFinishedCallback.run();
        });
    }

    private void scheduleDelayedBlockInvUpdate(SlimefunBlockData blockData, int slot) {
        var scopeKey = new LocationKey(DataScope.NONE, blockData.getLocation());
        var reqKey = new RecordKey(DataScope.BLOCK_INVENTORY);
        reqKey.addCondition(FieldKey.LOCATION, blockData.getKey());
        reqKey.addCondition(FieldKey.INVENTORY_SLOT, slot + "");
        reqKey.addField(FieldKey.INVENTORY_ITEM);

        if (enableDelayedSaving) {
            scheduleDelayedUpdateTask(
                    new LinkedKey(scopeKey, reqKey),
                    () -> scheduleBlockInvUpdate(
                            scopeKey, reqKey, blockData.getKey(), blockData.getMenuContents(), slot));
        } else {
            scheduleBlockInvUpdate(scopeKey, reqKey, blockData.getKey(), blockData.getMenuContents(), slot);
        }
    }

    private void scheduleBlockInvUpdate(ScopeKey scopeKey, RecordKey reqKey, String lKey, ItemStack[] inv, int slot) {
        requireCompleteInventoryLoad(lKey);
        ItemStack item = snapshotInventoryItem(inv, slot);

        if (item == null || item.isEmpty()) {
            scheduleDeleteTask(scopeKey, reqKey, true);
        } else {
            try {
                var data = new RecordSet();
                data.put(FieldKey.LOCATION, lKey);
                data.put(FieldKey.INVENTORY_SLOT, slot + "");
                data.put(FieldKey.INVENTORY_ITEM, item);
                scheduleWriteTask(scopeKey, reqKey, data, true);
            } catch (RuntimeException | LinkageError failure) {
                logger.log(
                        Level.WARNING,
                        "Could not serialize inventory slot " + lKey + ":" + slot
                                + "; the existing stored value was retained.",
                        failure);
            }
        }
    }

    /**
     * Save universal inventory by async way
     *
     * @param ubd  {@link SlimefunUniversalBlockData}
     * @param slot updated item slot
     */
    private void scheduleDelayedUniversalInvUpdate(SlimefunUniversalData ubd, int slot) {
        var scopeKey = new UUIDKey(DataScope.NONE, ubd.getKey());
        var reqKey = new RecordKey(DataScope.UNIVERSAL_INVENTORY);
        reqKey.addCondition(FieldKey.UNIVERSAL_UUID, ubd.getKey());
        reqKey.addCondition(FieldKey.INVENTORY_SLOT, slot + "");
        reqKey.addField(FieldKey.INVENTORY_ITEM);

        if (enableDelayedSaving) {
            scheduleDelayedUpdateTask(
                    new LinkedKey(scopeKey, reqKey),
                    () -> scheduleUniversalInvUpdate(scopeKey, reqKey, ubd.getKey(), ubd.getMenuContents(), slot));
        } else {
            scheduleUniversalInvUpdate(scopeKey, reqKey, ubd.getKey(), ubd.getMenuContents(), slot);
        }
    }

    private void scheduleUniversalInvUpdate(
            ScopeKey scopeKey, RecordKey reqKey, String uuid, ItemStack[] inv, int slot) {
        requireCompleteInventoryLoad(uuid);
        ItemStack item = snapshotInventoryItem(inv, slot);

        if (item == null || item.isEmpty()) {
            scheduleDeleteTask(scopeKey, reqKey, true);
        } else {
            try {
                var data = new RecordSet();
                data.put(FieldKey.UNIVERSAL_UUID, uuid);
                data.put(FieldKey.INVENTORY_SLOT, slot + "");
                data.put(FieldKey.INVENTORY_ITEM, item);
                scheduleWriteTask(scopeKey, reqKey, data, true);
            } catch (RuntimeException | LinkageError failure) {
                logger.log(
                        Level.WARNING,
                        "Could not serialize inventory slot " + uuid + ":" + slot
                                + "; the existing stored value was retained.",
                        failure);
            }
        }
    }

    @Override
    public void shutdown() {
        // Ticking has stopped. Register snapshots before draining either write lane.
        // A failed snapshot must not prevent ordinary inventory/charge persistence.
        for (var chunk : new HashSet<>(loadedChunk.values())) {
            for (var block : chunk.getAllCacheInternal()) {
                try {
                    block.saveLiveFuel();
                } catch (RuntimeException | LinkageError failure) {
                    recordCheckpointFailure();
                    java.util.logging.Logger.getLogger("Slimefun").log(java.util.logging.Level.SEVERE,
                            "Cannot checkpoint fuel at " + block.getKey(), failure);
                }
            }
        }
        saveAllBlockInventories();
        saveAllUniversalInventories();
        if (enableDelayedSaving) {
            looperTask.cancel();
            executeAllDelayedTasks();
        }
        awaitInventorySaveChains();
        try {
            super.shutdown();
        } finally {
            pendingBlockDemands.clear();
            universalBlockLocationHints.clear();
        }
    }

    private void awaitInventorySaveChains() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);

        while (System.nanoTime() < deadline) {
            CompletableFuture<?>[] snapshot;
            synchronized (inventorySaveChains) {
                if (inventorySaveChains.isEmpty()) {
                    return;
                }

                snapshot = inventorySaveChains.values().stream()
                        .map(future -> future.handle((ignored, failure) -> null))
                        .toArray(CompletableFuture<?>[]::new);
            }

            try {
                long remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0) {
                    break;
                }
                CompletableFuture.allOf(snapshot).get(remainingNanos, TimeUnit.NANOSECONDS);
            } catch (Exception failure) {
                logger.log(Level.WARNING, "Interrupted while waiting for inventory persistence chains", failure);
                if (failure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                break;
            }
        }

        if (!inventorySaveChains.isEmpty()) {
            logger.log(
                    Level.SEVERE,
                    "Timed out with {0} acknowledgement-aware inventory save chain(s) still pending.",
                    inventorySaveChains.size());
        }
    }

    // Submit the exact current field through the ordinary location queue. Delayed
    // saves still read the live value, so a later change supersedes this flush.
    CompletableFuture<Void> flushQuietFuelField(SlimefunBlockData owner, String key, String expected) {
        if (!key.equals("energy-charge") && !key.equals(LiveFuelTracker.PAYLOAD)) {
            throw new IllegalArgumentException("Unexpected fuel field");
        }
        var result = new CompletableFuture<Void>();
        withNetworkMetadataPreparation(owner.getKey(), () -> {
            synchronized (owner.inventoryPersistenceLock()) {
                requireNoPendingUniversalMigration(owner.getKey());
                if (!owner.canMutateData() || owner.isPendingRemove() || !owner.isDataLoaded()
                        || !expected.equals(owner.getData(key)) || !fuelWritesSettled(owner.getKey())) {
                    throw new IllegalStateException("Unsettled native fuel owner");
                }
                var scope = new LocationKey(DataScope.NONE, owner.getLocation());
                var record = new RecordKey(DataScope.BLOCK_DATA);
                record.addCondition(FieldKey.LOCATION, owner.getKey());
                record.addCondition(FieldKey.DATA_KEY, key);
                record.addField(FieldKey.DATA_VALUE);
                var data = new RecordSet();
                data.put(FieldKey.LOCATION, owner.getKey());
                data.put(FieldKey.DATA_KEY, key);
                data.put(FieldKey.DATA_VALUE, DataUtils.blockDataBase64(expected));
                scheduleWriteTaskWithCompletion(scope, record, data, true).whenComplete((ignored, error) -> {
                    if (error == null) result.complete(null);
                    else result.completeExceptionally(error);
                });
            }
        });
        return result;
    }

    void scheduleDelayedBlockDataUpdate(SlimefunBlockData blockData, String key) {
        if (blockData.isInventoryPersistenceRetired()) {
            return;
        }
        // Direct legacy scheduleUpdateData callers must share the cache mutation
        // admission boundary, including delayed-task indexing.
        withNetworkMetadataPreparation(
                blockData.getKey(), () -> scheduleDelayedBlockDataUpdateAfterAdmission(blockData, key));
    }

    private void scheduleDelayedBlockDataUpdateAfterAdmission(SlimefunBlockData blockData, String key) {
        if (blockData.isInventoryPersistenceRetired()) {
            return;
        }
        requireNoPendingUniversalMigration(blockData.getKey());
        var scopeKey = new LocationKey(DataScope.NONE, blockData.getLocation());
        var reqKey = new RecordKey(DataScope.BLOCK_DATA);
        reqKey.addCondition(FieldKey.LOCATION, blockData.getKey());
        reqKey.addCondition(FieldKey.DATA_KEY, key);
        // Set and delete target the same persisted field. Build the complete key
        // before indexing the delayed task, and keep it immutable afterwards.
        reqKey.addField(FieldKey.DATA_VALUE);
        Runnable update = () -> {
            synchronized (blockData.inventoryPersistenceLock()) {
                // A looper snapshot can retain an old task even after removal clears
                // the delayed-task map. Only the still-live generation may submit it.
                if (!blockData.isInventoryPersistenceRetired()) {
                    scheduleBlockDataUpdate(scopeKey, reqKey, blockData.getKey(), key, blockData.getData(key));
                }
            }
        };
        if (enableDelayedSaving) {
            synchronized (delayedWriteTasks) {
                // Removal sets the volatile retired flag before clearing this map.
                // Check again here so an old caller cannot replace a new task.
                // Do not hold the per-block lock while acquiring the delayed-task monitor.
                if (!blockData.isInventoryPersistenceRetired()) {
                    scheduleDelayedUpdateTask(new LinkedKey(scopeKey, reqKey), update);
                }
            }
        } else {
            update.run();
        }
    }

    void scheduleDelayedUniversalDataUpdate(SlimefunUniversalData universalData, String key) {
        var scopeKey = new UUIDKey(DataScope.NONE, universalData.getKey());
        var reqKey = new RecordKey(DataScope.UNIVERSAL_DATA);
        reqKey.addCondition(FieldKey.UNIVERSAL_UUID, universalData.getKey());
        reqKey.addCondition(FieldKey.DATA_KEY, key);
        // Set and delete share one persisted field identity. Complete the key before
        // putting it in the delayed-task index; do not mutate its hash afterwards.
        reqKey.addField(FieldKey.DATA_VALUE);

        if (enableDelayedSaving) {
            scheduleDelayedUpdateTask(
                    new LinkedKey(scopeKey, reqKey),
                    () -> scheduleUniversalDataUpdate(
                            scopeKey, reqKey, universalData.getKey(), key, universalData.getData(key)));
        } else {
            scheduleUniversalDataUpdate(scopeKey, reqKey, universalData.getKey(), key, universalData.getData(key));
        }
    }

    private void removeDelayedDataUpdates(ScopeKey scopeKey) {
        synchronized (delayedWriteTasks) {
            delayedWriteTasks
                    .entrySet()
                    .removeIf(each -> scopeKey.equals(each.getKey().getParent()));
        }
    }

    private void scheduleBlockDataUpdate(ScopeKey scopeKey, RecordKey reqKey, String lKey, String key, String val) {
        requireNoPendingUniversalMigration(lKey);
        if (val == null) {
            // Deletion must share the location queue with parent lifecycle mutations
            // and field writes, not race them in a separate record-key queue.
            scheduleDeleteTask(scopeKey, reqKey, true);
        } else {
            var data = new RecordSet();
            data.put(FieldKey.LOCATION, lKey);
            data.put(FieldKey.DATA_KEY, key);
            data.put(FieldKey.DATA_VALUE, DataUtils.blockDataBase64(val));
            scheduleWriteTask(scopeKey, reqKey, data, true);
        }
    }

    private void scheduleUniversalDataUpdate(ScopeKey scopeKey, RecordKey reqKey, String uuid, String key, String val) {
        if (val == null) {
            // Use the same UUID queue as the write and universal parent operations.
            scheduleDeleteTask(scopeKey, reqKey, true);
        } else {
            var data = new RecordSet();
            data.put(FieldKey.UNIVERSAL_UUID, uuid);
            data.put(FieldKey.DATA_KEY, key);
            data.put(FieldKey.DATA_VALUE, DataUtils.blockDataBase64(val));
            scheduleWriteTask(scopeKey, reqKey, data, true);
        }
    }

    void scheduleDelayedChunkDataUpdate(SlimefunChunkData chunkData, String key) {
        if (chunkData.isPersistenceRetired()) {
            return;
        }
        var scopeKey = new ChunkKey(DataScope.NONE, chunkData.getKey());
        var reqKey = new RecordKey(DataScope.CHUNK_DATA);
        reqKey.addExactCondition(FieldKey.CHUNK, chunkData.getKey());
        reqKey.addExactCondition(FieldKey.DATA_KEY, key);
        // Preserve the existing per-field chunk queue for both set and delete.
        reqKey.addField(FieldKey.DATA_VALUE);
        validateRecordKey(reqKey);
        Runnable update = () -> {
            synchronized (chunkData.persistenceLock()) {
                // A captured task must not revive metadata after its chunk owner
                // has been retired, even if an old loader marks it loaded again.
                if (!chunkData.isPersistenceRetired()) {
                    scheduleChunkDataUpdate(scopeKey, reqKey, chunkData.getKey(), key, chunkData.getData(key));
                }
            }
        };
        if (enableDelayedSaving) {
            synchronized (delayedWriteTasks) {
                // Recheck before indexing: a stale caller cannot retain or replace
                // the newly registered owner's task for the same persisted field.
                if (!chunkData.isPersistenceRetired()) {
                    scheduleDelayedUpdateTask(new LinkedKey(scopeKey, reqKey), update);
                }
            }
        } else {
            update.run();
        }
    }

    private void scheduleDelayedUpdateTask(LinkedKey key, Runnable run) {
        synchronized (delayedWriteTasks) {
            var task = delayedWriteTasks.get(key);

            if (task != null && !task.isExecuted()) {
                task.setRunAfter(delayedSecond, TimeUnit.SECONDS);
                return;
            }

            task = new DelayedTask(delayedSecond, TimeUnit.SECONDS, run);
            delayedWriteTasks.put(key, task);
        }
    }

    private void scheduleChunkDataUpdate(ScopeKey scopeKey, RecordKey reqKey, String cKey, String key, String val) {
        if (val == null) {
            scheduleDeleteTask(scopeKey, reqKey, false);
        } else {
            var data = new RecordSet();
            data.put(FieldKey.CHUNK, cKey);
            data.put(FieldKey.DATA_KEY, key);
            data.put(FieldKey.DATA_VALUE, DataUtils.blockDataBase64(val));
            scheduleWriteTask(scopeKey, reqKey, data, false);
        }
    }

    private void executeAllDelayedTasks() {
        synchronized (delayedWriteTasks) {
            delayedWriteTasks.values().forEach(DelayedTask::runUnsafely);
        }
    }

    public SlimefunChunkData getChunkDataFromCache(Location chunk) {
        return getChunkDataCache(chunk, false);
    }

    public SlimefunChunkData getChunkDataFromCache(Chunk chunk) {
        return getChunkDataCache(chunk, false);
    }

    private SlimefunChunkData getChunkDataCache(Chunk chunk, boolean createOnNotExists) {
        return createOnNotExists
                ? loadedChunk.computeIfAbsent(LocationUtils.getChunkKey(chunk), k -> {
                    var re = new SlimefunChunkData(chunk);
                    if (chunkDataLoadMode.readCacheOnly()) {
                        re.setIsDataLoaded(true);
                    }
                    return re;
                })
                : loadedChunk.get(LocationUtils.getChunkKey(chunk));
    }

    // Fixed #935: use cache chunk data to generate chunkKey by location first.
    private SlimefunChunkData getChunkDataCache(Location loc, boolean createOnNotExists) {
        var re = loadedChunk.get(LocationUtils.getChunkKey(loc));
        if (re != null) {
            return re;
        } else {
            // If cache not exists, use `getChunkDataCache` and trigger chunk loading
            return getChunkDataCache(loc.getChunk(), createOnNotExists);
        }
    }

    private List<RecordKey> prepareChunkRemovalKeys(String cKey, boolean prefix) {
        var keys = new ArrayList<RecordKey>();
        for (var scope : List.of(DataScope.BLOCK_RECORD, DataScope.CHUNK_DATA)) {
            var key = new RecordKey(scope);
            if (prefix) {
                key.addPrefixCondition(FieldKey.CHUNK, cKey);
            } else {
                key.addExactCondition(FieldKey.CHUNK, cKey);
            }
            // Qualify both selectors before retiring any cache or delayed task.
            // An older adapter must refuse without discarding unsaved state.
            validateRecordKey(key);
            keys.add(key);
        }
        return List.copyOf(keys);
    }

    private void retireBlockInventoryPersistence(SlimefunBlockData blockData) {
        synchronized (blockData.inventoryPersistenceLock()) {
            blockData.retireInventoryPersistence();
            invSnapshots.remove(blockData.getKey());
            uncertainInventoryBaselines.remove(blockData.getKey());
        }
    }

    private void retireChunkPersistence(SlimefunChunkData chunkData) {
        chunkData.retirePersistence();
        // Release the owner lock before taking the delayed-task monitor. Shutdown
        // and delayed callbacks may acquire these locks in the opposite order.
        removeDelayedDataUpdates(new ChunkKey(DataScope.NONE, chunkData.getKey()));
    }

    private void clearBlockCacheAndTasks(SlimefunBlockData blockData) {
        var l = blockData.getLocation();
        if (blockData.isDataLoaded() && Slimefun.getRegistry().getTickerBlocks().contains(blockData.getSfId())) {
            Slimefun.getTickerTask().disableTicker(l);
        }
        Slimefun.getNetworkManager().updateAllNetworks(l);

        var scopeKey = new LocationKey(DataScope.NONE, l);
        removeDelayedDataUpdates(scopeKey);
        abortScopeTask(scopeKey);
    }

    /**
     * 迁移旧 Slimefun 机器数据至通用数据
     */
    private SlimefunUniversalBlockData migrateUniversalData(
            @Nonnull Location l,
            @Nonnull String sfId,
            @Nonnull List<RecordSet> kvData,
            @Nonnull List<RecordSet> invData) {
        String source = LocationUtils.getLocKey(l);
        PendingUniversalMigration pending = pendingUniversalMigrations.get(source);
        try {
            if (pending == null) {
                // Tracked ordinary fuel owners cannot be silently converted.
                requireOrdinaryFuelLoad(kvData, source);
                var inv = StoredInventoryReader.read(invData, 54, "migration " + source);
                var preset = UniversalMenuPreset.getPreset(sfId);
                if (preset == null && StoredInventoryReader.hasItems(inv)) {
                    throw StoredInventoryReader.refused(sfId, "migration inventory preset is unavailable", null);
                }
                Map<String, String> sourceData = new HashMap<>();
                for (RecordSet record : kvData) {
                    String key = java.util.Objects.requireNonNull(record.getString(FieldKey.DATA_KEY));
                    String encoded = java.util.Objects.requireNonNull(record.getString(FieldKey.DATA_VALUE));
                    java.util.Objects.requireNonNull(DataUtils.blockDataDebase64(encoded));
                    if (sourceData.putIfAbsent(key, encoded) != null) {
                        throw new IllegalStateException("Migration source contains duplicated custom-data keys");
                    }
                }
                Map<Integer, byte[]> items = new HashMap<>();
                for (RecordSet row : invData) {
                    Object raw = row.getValue(FieldKey.INVENTORY_ITEM);
                    items.put(
                            row.getInt(FieldKey.INVENTORY_SLOT),
                            raw instanceof byte[] bytes
                                    ? bytes.clone()
                                    : raw == null
                                            ? null
                                            : ((String) raw).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                }
                requireNoIncompleteUniversalAt(l);
                String storedLocation = sourceData.get(UniversalDataTrait.BLOCK.getReservedKey());
                if (storedLocation != null
                        && !source.equals(InventoryRecoveryLocations.canonicalLocationKey(
                                DataUtils.blockDataDebase64(storedLocation)))) {
                    throw StoredInventoryReader.refused(
                            source, "stored universal location conflicts with source", null);
                }
                // Preserve a valid historical location representation byte-for-byte; only add
                // the reserved location value when the source does not already contain it.
                var plan = new BlockStorageMigration(
                        source,
                        LocationUtils.getChunkKey(l),
                        sfId,
                        UUID.randomUUID(),
                        storedLocation == null ? DataUtils.blockDataBase64(source) : storedLocation,
                        sourceData,
                        items);
                pending = new PendingUniversalMigration(plan);
                pendingUniversalMigrations.put(source, pending);
            }
            var plan = pending.plan;
            if (!sfId.equals(plan.slimefunId())
                    || inventoryRecoveryLocations.containsOtherOwner(
                            source, plan.destination().toString())) {
                throw StoredInventoryReader.refused(source, "migration identity or recovery ownership changed", null);
            }
            incompleteInventoryLoads.add(source);
            if (!pending.activated) {
                incompleteInventoryLoads.add(plan.destination().toString());
                inventoryRecoveryLocations.remember(plan.destination().toString(), source);
            }
            if (!pending.committed) {
                // Queue completion is checked; merely scheduling the destination is not durable storage.
                persistUniversalMigration(plan).join();
                pending.committed = true;
            }

            // Neither a menu nor ticker is published until the database atomically contains the
            // complete destination and no source. The ordinary strict reader installs that state.
            if (!pending.activated) {
                activateCommittedUniversalMigration(plan, l);
                pending.activated = true;
            }

            var activated = loadedUniversalData.get(plan.destination());
            if (!(activated instanceof SlimefunUniversalBlockData converted)
                    || !converted.isDataLoaded()
                    || !source.equals(converted.getKnownLocationKey())) {
                throw StoredInventoryReader.refused(source, "converted owner is no longer active at its source", null);
            }

            var chunk = getChunkDataCache(l, false);
            if (chunk != null) {
                var removed = chunk.removeBlockDataCacheInternal(source);
                if (removed != null) {
                    // The transaction has already deleted this source record.
                    // Retained references must not submit or acknowledge writes
                    // against a later machine occupying the same location.
                    retireBlockInventoryPersistence(removed);
                    removed.setPendingRemove(true);
                    removed.setIsDataLoaded(false);
                    var menu = removed.getBlockMenu();
                    if (menu != null) menu.lock();
                }
            }
            invSnapshots.remove(source);
            uncertainInventoryBaselines.remove(source);
            // This is cache retirement only. The SQL transaction already removed the source;
            // another queued delete could otherwise erase a later replacement at this position.
            pendingUniversalMigrations.remove(source, pending);
            Location anchor = l.clone();
            try {
                Slimefun.runSyncAt(anchor, () -> {
                    try {
                        if (Slimefun.getBlockDataService()
                                .isTileEntity(anchor.getBlock().getType())) {
                            Slimefun.getBlockDataService()
                                    .updateUniversalDataUUID(
                                            anchor.getBlock(),
                                            plan.destination().toString());
                        }
                    } catch (RuntimeException | LinkageError metadataFailure) {
                        logger.log(
                                Level.SEVERE,
                                "Committed universal data was retained, but block UUID refresh failed at " + source,
                                metadataFailure);
                    }
                });
            } catch (RuntimeException | LinkageError schedulingFailure) {
                // A world/scheduler failure after commit must not be reported as an undone database move.
                logger.log(
                        Level.SEVERE,
                        "Committed universal data was retained, but block UUID refresh could not be scheduled at "
                                + source,
                        schedulingFailure);
            }
            return converted;
        } catch (Exception | LinkageError failure) {
            Throwable cause =
                    failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
            // Only a confirmed pre-commit rollback permits taking a fresh snapshot/new identity.
            // An ambiguous commit or post-commit activation error keeps the original plan for retry.
            if (pending != null
                    && !pending.committed
                    && cause instanceof BlockStorageMigration.Failure storageFailure
                    && storageFailure.isRestagingSafe()
                    && pendingUniversalMigrations.remove(source, pending)) {
                incompleteInventoryLoads.remove(pending.plan.destination().toString());
                inventoryRecoveryLocations.clear(pending.plan.destination().toString());
            }
            throw StoredInventoryReader.refused("migration " + source, "migration did not complete", failure);
        }
    }

    private void activateCommittedUniversalMigration(BlockStorageMigration migration, Location location) {
        var key = new RecordKey(DataScope.UNIVERSAL_DATA);
        key.addCondition(FieldKey.UNIVERSAL_UUID, migration.destination().toString());
        key.addField(FieldKey.DATA_KEY);
        key.addField(FieldKey.DATA_VALUE);
        lock.lock(key);
        try {
            var existing = loadedUniversalData.get(migration.destination());
            if (existing != null && existing.isDataLoaded()) {
                // The ordinary record loader may already have activated this committed UUID.
                // Retain that live menu (including unsaved changes), not a second copy of it.
                if (!(existing instanceof SlimefunUniversalBlockData block)
                        || !migration.slimefunId().equals(existing.getSfId())
                        || !migration.location().equals(block.getKnownLocationKey())) {
                    throw StoredInventoryReader.refused(
                            migration.location(), "committed destination cache conflicts", null);
                }
                incompleteInventoryLoads.remove(existing.getKey());
                inventoryRecoveryLocations.clear(existing.getKey());
                return;
            }
            var destination = new SlimefunUniversalBlockData(migration.destination(), migration.slimefunId(), location);
            destination.initTraits();
            loadUniversalData(destination);
        } finally {
            lock.unlock(key);
        }
    }

    /** Tracks the transaction on the source's existing writer scope before activating a destination. */
    protected CompletableFuture<Void> persistUniversalMigration(BlockStorageMigration migration) {
        var scope = new LocationKey(DataScope.NONE, migration.location());
        synchronized (delayedWriteTasks) {
            if (delayedWriteTasks.keySet().stream().anyMatch(key -> scope.equals(key.getParent()))) {
                return CompletableFuture.failedFuture(new BlockStorageMigration.Failure(
                        "Migration source still has delayed custom-data writes; retry after they drain", null, true));
            }
        }
        var inventorySave = inventorySaveChains.get("block:" + migration.location());
        if (inventorySave != null && !inventorySave.isDone()) {
            return CompletableFuture.failedFuture(new BlockStorageMigration.Failure(
                    "Migration source still has an inventory save in progress", null, true));
        }
        // Coordination-only key: never passed to an SQL adapter. Ordinary BLOCK_RECORD writes
        // must not compact away this transaction while sharing the same source queue.
        var record = new RecordKey(DataScope.NONE);
        record.addCondition(FieldKey.LOCATION, migration.location());
        record.addCondition(FieldKey.UNIVERSAL_UUID, migration.destination().toString());
        var confirmed = new java.util.concurrent.atomic.AtomicBoolean();
        return scheduleWriteTaskWithCompletion(
                        scope,
                        record,
                        () -> {
                            migrateBlockToUniversal(migration);
                            confirmed.set(true);
                        },
                        true)
                .thenRun(() -> {
                    if (!confirmed.get()) {
                        throw new BlockStorageMigration.Failure(
                                "Migration queue drained without confirming the exact transaction", null, false);
                    }
                });
    }

    private void requireNoPendingUniversalMigration(String source) {
        if (pendingUniversalMigrations.containsKey(source)) {
            throw StoredInventoryReader.refused(source, "universal migration has not completed", null);
        }
    }

    private static final class PendingUniversalMigration {
        private final BlockStorageMigration plan;
        private boolean committed;
        private boolean activated;

        private PendingUniversalMigration(BlockStorageMigration plan) {
            this.plan = plan;
        }
    }
}
