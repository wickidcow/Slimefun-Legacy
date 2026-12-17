package me.mrCookieSlime.Slimefun.api.inventory;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.annotations.SlimefunAPI;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.logging.Level;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.ApiStatus;

// This class will be deprecated, relocated and rewritten in a future version.
@SlimefunAPI
public class BlockMenu extends DirtyChestMenu {

    private final Location location;
    private Object backingGeneration = new Object();

    // Reset can replace the inventory, clear it in place or restore the same
    // reference later. None of those operations necessarily marks a slot dirty.
    // Only publish a new generation after Bukkit has finished rebuilding it.
    @Override
    public void reset(boolean update) {
        synchronized (this) {
            backingGeneration = null;
        }
        super.reset(update);
        synchronized (this) {
            backingGeneration = new Object();
        }
    }

    @Override
    public synchronized void setInventory(Inventory inventory) {
        if (this.inventory != inventory) {
            super.setInventory(inventory);
            backingGeneration = new Object();
        }
    }

    /** Opaque identity for pending Doctor saves. No Bukkit calls on the storage worker. */
    @ApiStatus.Internal
    public synchronized Object doctorBackingGeneration() {
        if (backingGeneration == null || inventory == null) {
            throw new IllegalStateException("Block inventory unavailable during Doctor save");
        }
        return backingGeneration;
    }

    private static String serializeLocation(Location l) {
        return l.getWorld().getName() + ';' + l.getBlockX() + ';' + l.getBlockY() + ';' + l.getBlockZ();
    }

    public BlockMenu(BlockMenuPreset preset, Location l) {
        super(preset);
        this.location = l == null ? null : l.clone();

        preset.clone(this);
        this.getContents();
    }

    @Deprecated
    public BlockMenu(BlockMenuPreset preset, Location l, Config cfg) {
        super(preset);
        this.location = l == null ? null : l.clone();

        for (int i = 0; i < 54; i++) {
            if (cfg.contains(String.valueOf(i))) {
                addItem(i, cfg.getItem(String.valueOf(i)));
            }
        }

        preset.clone(this);

        if (preset.getSize() > -1
                && !preset.getPresetSlots().contains(preset.getSize() - 1)
                && cfg.contains(String.valueOf(preset.getSize() - 1))) {
            addItem(preset.getSize() - 1, cfg.getItem(String.valueOf(preset.getSize() - 1)));
        }

        this.getContents();
    }

    public BlockMenu(BlockMenuPreset preset, Location l, ItemStack[] contents) {
        super(preset);
        this.location = l == null ? null : l.clone();

        for (int i = 0; i < contents.length; i++) {
            var item = contents[i];
            if (item == null) {
                continue;
            }
            addItem(i, item);
        }

        preset.clone(this);
        this.getContents();
    }

    public BlockMenu(BlockMenuPreset preset, Location l, Inventory inv) {
        super(preset);
        this.location = l == null ? null : l.clone();
        if (inv != null) {
            // A pre-supplied inventory must remain the physical backing store.
            // ChestMenu's lazy first slot lookup can otherwise call addItem()
            // and reset(false), silently replacing it with an empty chest.
            // Reserve the slot list without creating another Bukkit inventory
            // or dispatching overridable reset() in this constructor.
            prepareExternalInventorySlots(inv.getSize());
        }
        this.inventory = inv;
        if (inv != null && location != null) {
            // Stored inventories are already hydrated and must not be rebuilt
            // from the preset. Restore click/open/close callbacks only, after
            // adopting the exact original physical inventory.
            preset.initializeLoadedMenu(this);
        }
    }

    public void save(Location l) {
        if (!isDirty()) {
            return;
        }

        SlimefunBlockData blockData = StorageCacheUtils.getBlock(location);
        // A delayed save from an old menu must not save a replacement menu or
        // materialize a removed block's inventory. This menu owns only its generation.
        if (blockData == null || blockData.getBlockMenu() != this) {
            return;
        }

        // To force CS-CoreLib to build the Inventory
        this.getContents();
        Slimefun.getDatabaseManager().getBlockDataController().saveBlockInventory(blockData);
    }

    /**
     * Reload this {@link BlockMenu} based on its {@link BlockMenuPreset}.
     */
    public void reload() {
        this.preset.clone(this);
    }

    @Override
    public void open(Player... players) {
        if (locked() || players.length == 0) {
            return;
        }

        // Mark before Bukkit exposes the inventory to the player so an async
        // ticker cannot slip into the small window during menu opening.
        Slimefun.getTickerTask().setInventoryViewed(location, true);
        try {
            super.open(players);
        } finally {
            if (!hasViewer()) {
                Slimefun.getTickerTask().setInventoryViewed(location, false);
            }
        }
    }

    public Block getBlock() {
        return location.getBlock();
    }

    /** Returns a snapshot of the bound machine position, not a mutable ownership handle. */
    public Location getLocation() {
        return location == null ? null : location.clone();
    }

    /**
     * This method drops the contents of this {@link BlockMenu} on the ground at the given
     * {@link Location}.
     *
     * @param l
     *            Where to drop these items
     * @param slots
     *            The slots of items that should be dropped
     */
    public void dropItems(Location l, int... slots) {
        for (int slot : slots) {
            ItemStack item = getItemInSlot(slot);

            if (item != null) {
                l.getWorld().dropItemNaturally(l, item);
                replaceExistingItem(slot, null);
            }
        }
    }

    @Deprecated
    public void delete(Location l) {
        Slimefun.logger()
                .log(
                        Level.WARNING,
                        () -> "BlockMenu#delete(Location l) is not supported anymore. l is " + serializeLocation(l));
    }
}
