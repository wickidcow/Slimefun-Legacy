package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;

/**
 * {@link SlimefunChunkData} 是 Slimefun 中用于存储区块内所有方块数据的容器类。
 */
public class SlimefunChunkData extends ADataContainer {
    private static final SlimefunBlockData INVALID_BLOCK_DATA = new SlimefunBlockData(
            new Location(Bukkit.getWorlds().get(0), Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE),
            "INVALID_BLOCK_DATA_SF_KEY");
    private final UUID worldId;
    private final int chunkX;
    private final int chunkZ;
    private final WeakReference<Chunk> chunkRef;
    private final Map<String, SlimefunBlockData> sfBlocks;
    // Keep SQL loader insertion out of a move's target handoff. Never hold this for a query or menu code.
    private final Object blockPublicationLock = new Object();
    // A removed owner may still be retained by a caller or a delayed-task snapshot.
    private final Object persistenceLock = new Object();
    private volatile boolean persistenceRetired;

    Object persistenceLock() {
        return persistenceLock;
    }

    boolean isPersistenceRetired() {
        return persistenceRetired;
    }

    void retirePersistence() {
        synchronized (persistenceLock) {
            persistenceRetired = true;
        }
    }

    @ParametersAreNonnullByDefault
    SlimefunChunkData(Chunk chunk) {
        super(LocationUtils.getChunkKey(chunk));
        worldId = chunk.getWorld().getUID();
        chunkX = chunk.getX();
        chunkZ = chunk.getZ();
        chunkRef = new WeakReference<>(chunk);
        sfBlocks = new ConcurrentHashMap<>();
    }

    /**
     * Resolves the currently loaded world that owns this chunk data without resolving or loading the chunk itself.
     *
     * @return the loaded world that owns this data
     * @throws IllegalStateException if the owning world is no longer loaded
     */
    @Nonnull
    public World getWorld() {
        World world = Bukkit.getWorld(worldId);
        if (world == null) {
            throw new IllegalStateException("The world for chunk data " + getKey() + " is no longer loaded");
        }
        return world;
    }

    /** Identity only. Callers must check region ownership, load state and cache identity after dispatch. */
    @Nullable public Location getSchedulerAnchor() {
        World world = Bukkit.getWorld(worldId);
        return world == null || persistenceRetired ? null : new Location(world, chunkX << 4, 0, chunkZ << 4);
    }

    @Nonnull
    public Chunk getChunk() {
        Chunk chunk = chunkRef.get();
        if (chunk != null) {
            return chunk;
        }

        return getWorld().getChunkAt(chunkX, chunkZ, false);
    }

    void requireLocationOwner(Location location) {
        World world = location.getWorld();
        if (world == null
                || !worldId.equals(world.getUID())
                || chunkX != (location.getBlockX() >> 4)
                || chunkZ != (location.getBlockZ() >> 4)) {
            throw new IllegalArgumentException("Location does not belong to Slimefun chunk: " + getKey());
        }
    }

    @Nonnull
    @ParametersAreNonnullByDefault
    public SlimefunBlockData createBlockData(Location l, String sfId) {
        var controller = Slimefun.getDatabaseManager().getBlockDataController();
        controller.requireCurrentChunkOwner(this);
        l = l.clone();
        requireLocationOwner(l);
        controller.requireMutableBlockLocation(l);
        var lKey = LocationUtils.getLocKey(l);
        if (getBlockCacheInternal(lKey) != null) {
            throw new IllegalStateException("There already a block in this location: " + lKey);
        }
        var re = new SlimefunBlockData(l, sfId);
        re.setIsDataLoaded(true);
        // Register the parent before exposing this generation to a menu initializer
        // or other cache consumer that can enqueue metadata/inventory writes.
        controller.saveNewBlock(l, sfId);
        sfBlocks.put(lKey, re);

        var preset = BlockMenuPreset.getPreset(sfId);
        if (preset != null) {
            re.setBlockMenu(new BlockMenu(preset, l));
        }

        return re;
    }

    @Nullable @ParametersAreNonnullByDefault
    public SlimefunBlockData getBlockData(Location l) {
        checkData();
        return getBlockCacheInternal(LocationUtils.getLocKey(l));
    }

    @Nullable @ParametersAreNonnullByDefault
    public SlimefunBlockData removeBlockData(Location l) {
        return Slimefun.getDatabaseManager().getBlockDataController().removeChunkBlockData(this, l);
    }

    Object blockPublicationLock() {
        return blockPublicationLock;
    }

    void addBlockCacheInternal(SlimefunBlockData data, boolean override) {
        if (override) {
            sfBlocks.put(data.getKey(), data);
        } else {
            synchronized (blockPublicationLock) {
                // A chunk loader may have captured a cache hit before that owner moved away.
                if (!data.isInventoryPersistenceRetired()) {
                    sfBlocks.putIfAbsent(data.getKey(), data);
                }
            }
        }
    }

    SlimefunBlockData getBlockCacheInternal(String lKey) {
        var re = sfBlocks.get(lKey);
        return re == INVALID_BLOCK_DATA ? null : re;
    }

    Set<SlimefunBlockData> getAllCacheInternal() {
        var re = new HashSet<>(sfBlocks.values());
        re.removeIf(v -> v == INVALID_BLOCK_DATA);
        return re;
    }

    void removeAllCacheInternal() {
        sfBlocks.clear();
    }

    boolean hasBlockCache(String lKey) {
        return sfBlocks.containsKey(lKey);
    }

    SlimefunBlockData removeBlockDataCacheInternal(String lKey) {
        var re = isDataLoaded() ? sfBlocks.remove(lKey) : sfBlocks.put(lKey, INVALID_BLOCK_DATA);
        return re == INVALID_BLOCK_DATA ? null : re;
    }

    @ParametersAreNonnullByDefault
    public void setData(String key, String val) {
        checkData();
        setCacheInternal(key, val, true);
        Slimefun.getDatabaseManager().getBlockDataController().scheduleDelayedChunkDataUpdate(this, key);
    }

    @ParametersAreNonnullByDefault
    public void removeData(String key) {
        if (removeCacheInternal(key) != null) {
            Slimefun.getDatabaseManager().getBlockDataController().scheduleDelayedChunkDataUpdate(this, key);
        }
    }

    public Set<SlimefunBlockData> getAllBlockData() {
        return getAllCacheInternal();
    }

    @Override
    protected void setIsDataLoaded(boolean isDataLoaded) {
        super.setIsDataLoaded(isDataLoaded);
        if (isDataLoaded) {
            sfBlocks.entrySet().removeIf(entry -> entry.getValue() == INVALID_BLOCK_DATA);
        }
    }
}
