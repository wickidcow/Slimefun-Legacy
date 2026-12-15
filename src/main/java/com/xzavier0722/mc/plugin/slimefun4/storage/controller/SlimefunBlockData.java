package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelOperation;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import javax.annotation.ParametersAreNullableByDefault;
import lombok.ToString;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;

/**
 * {@link SlimefunBlockData} 是 Slimefun 中机器等方块类物品的数据存储容器。
 * <br/>
 * 它包含了方块对应的键值容器、位置信息和菜单，
 * 是 Slimefun 中常用的方块数据存储类。
 *
 * @author Xzavier0722
 *
 * @see ASlimefunDataContainer
 */
@ToString
public class SlimefunBlockData extends ASlimefunDataContainer {
    private final Location location;
    private volatile BlockMenu menu;
    // Per-container ownership, not a location-keyed lock retained after removal.
    private final Object inventoryPersistenceLock = new Object();
    private volatile boolean inventoryPersistenceRetired;
    @ToString.Exclude
    private volatile LiveFuelTracker liveFuel;

    /** Called by EnergyNet only, after owner resolution and before snapshotting its buffer. */
    public final long supplyNativeFuel(me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.AGenerator generator) {
        if (menu == null || inventoryPersistenceRetired || !isDataLoaded() || isPendingRemove()
                || !Slimefun.getSchedulerService().isOwnedByCurrentRegion(location)) return -1;
        var tracker = liveFuel;
        if (tracker == null) {
            synchronized (this) {
                if (liveFuel == null) liveFuel = new LiveFuelTracker(this, generator);
                tracker = liveFuel;
            }
        }
        return tracker.supply(generator);
    }

    public final void recordNativeIgnition(FuelOperation started) {
        var tracker = liveFuel;
        if (tracker != null && tracker.inProvider()) tracker.recordIgnition(started);
    }

    public final void confirmFuelDistribution() {
        confirmFuelDistribution(null, 0, 0);
    }

    public final void confirmFuelDistribution(@Nullable SlimefunBlockData receiver, long before, long after) {
        var tracker = liveFuel;
        if (tracker != null) tracker.distributed(receiver, before, after);
    }

    public static final class QuietBurn {
        public final String previous;
        public final String updated;

        QuietBurn(String previous, String updated) {
            this.previous = previous;
            this.updated = updated;
        }
    }

    // A persisted or active operation is exclusively advanced by the network.
    public final boolean allowsFuelDispatch() {
        var tracker = liveFuel;
        if (tracker != null) return tracker.inProvider();
        return !isDataLoaded() || (getData(LiveFuelTracker.OWNER) == null
                && getData(LiveFuelTracker.BURN) == null && getData(LiveFuelTracker.PAYLOAD) == null);
    }

    boolean hasBoundFuel() {
        var tracker = liveFuel;
        return (tracker != null && tracker.busy()) || isDataLoaded() && (getData(LiveFuelTracker.OWNER) != null
                || getData(LiveFuelTracker.BURN) != null || getData(LiveFuelTracker.PAYLOAD) != null);
    }

    void prepareFuelEviction() {
        var tracker = liveFuel;
        if (tracker != null) tracker.prepareEviction();
    }

    boolean canEvictFuel(BlockDataController controller) {
        var tracker = liveFuel;
        return tracker == null || (tracker.readyForEviction() && controller.fuelWritesSettled(getKey()));
    }

    void releaseEvictedFuel() {
        var tracker = liveFuel;
        if (tracker != null) tracker.releaseEvictedOwner();
    }

    void saveLiveFuel() {
        var tracker = liveFuel;
        if (tracker != null && !inventoryPersistenceRetired) tracker.save();
    }

    void writeLiveFuel(String key, @Nullable String value) {
        if (value == null) super.removeData(key);
        else super.setData(key, value);
        if (!java.util.Objects.equals(value, getData(key))) throw new IllegalStateException("Fuel write refused");
    }

    @Override
    public void setData(String key, String value) {
        if (key.startsWith("live-fuel-")) throw new IllegalArgumentException("Reserved native fuel data");
        super.setData(key, value);
    }

    @Override
    public void removeData(String key) {
        if (key.startsWith("live-fuel-")) throw new IllegalArgumentException("Reserved native fuel data");
        super.removeData(key);
    }

    Object inventoryPersistenceLock() {
        return inventoryPersistenceLock;
    }

    boolean isInventoryPersistenceRetired() {
        return inventoryPersistenceRetired;
    }

    void retireInventoryPersistence() {
        synchronized (inventoryPersistenceLock) {
            inventoryPersistenceRetired = true;
            // Storage-only removals bypass the normal break callback. Never take
            // the tick monitor under a persistence lock or call into addon code.
            var tracker = liveFuel;
            if (tracker != null) tracker.discardRetiredBurn();
        }
    }

    @ParametersAreNonnullByDefault
    SlimefunBlockData(Location location, String sfId) {
        super(LocationUtils.getLocKey(location), sfId);
        this.location = location.clone();
    }

    @ParametersAreNonnullByDefault
    SlimefunBlockData(Location location, SlimefunBlockData other) {
        // The caller holds the source monitor through this copy and cache ownership transfer.
        // A retained source handle must never share the destination's mutable metadata map.
        super(LocationUtils.getLocKey(location), other, other.getSfId(), true);
        this.location = location.clone();
    }

    @Override
    protected boolean canMutateData() {
        return !inventoryPersistenceRetired
                && Slimefun.getDatabaseManager().getBlockDataController().isCurrentBlockData(this);
    }

    @Override
    protected void withDataMutation(Runnable mutation) {
        Slimefun.getDatabaseManager().getBlockDataController().withNetworkMetadataPreparation(getKey(), mutation);
    }

    /** Returns a snapshot; callers must not change the persisted owner through a Location alias. */
    @Nonnull
    public Location getLocation() {
        return location.clone();
    }

    String getOwnerChunkKey() {
        return LocationUtils.getChunkKey(location);
    }

    @Nonnull
    public String getSfId() {
        return super.getSfId();
    }

    @ParametersAreNullableByDefault
    void setBlockMenu(BlockMenu blockMenu) {
        menu = blockMenu;
    }

    @Nullable public BlockMenu getBlockMenu() {
        return menu;
    }

    @Nullable public ItemStack[] getMenuContents() {
        if (menu == null) {
            return null;
        }
        var re = new ItemStack[54];
        var presetSlots = menu.getPreset().getPresetSlots();
        var inv = menu.toInventory().getContents();
        for (var i = 0; i < inv.length; i++) {
            if (presetSlots.contains(i)) {
                continue;
            }
            re[i] = inv[i];
        }

        return re;
    }

    @Override
    @ParametersAreNonnullByDefault
    public void scheduleUpdateData(String key) {
        Slimefun.getDatabaseManager().getBlockDataController().scheduleDelayedBlockDataUpdate(this, key);
    }
}
