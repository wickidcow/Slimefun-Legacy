package me.mrCookieSlime.Slimefun.api.inventory;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.annotations.SlimefunAPI;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Level;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

// This class will be deprecated, relocated and rewritten in a future version.
@SlimefunAPI
public class BlockMenu extends DirtyChestMenu {

    private final Location location;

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

    /**
     * Check the exact native menu footprint before committing a restore claim.
     * Refuse stale registrations, custom initializers and any row that would
     * become a UI slot or disappear when applying the preset.
     */
    public static void checkFuelLayout(
            BlockMenuPreset preset, List<Integer> inputs, List<Integer> outputs, Set<Integer> storedSlots) {
        if (preset == null || BlockMenuPreset.getPreset(preset.getID()) != preset || !preset.hasPlainFuelLayout()
                || !Arrays.stream(preset.getSlotsAccessedByItemTransport(ItemTransportFlow.INSERT))
                        .boxed().toList().equals(inputs)
                || !Arrays.stream(preset.getSlotsAccessedByItemTransport(ItemTransportFlow.WITHDRAW))
                        .boxed().toList().equals(outputs)) {
            throw new IllegalStateException("Unexpected native fuel menu registration or transport layout");
        }
        var slots = new HashSet<>(inputs);
        slots.addAll(outputs);
        if (slots.size() != inputs.size() + outputs.size() || !slots.equals(preset.getInventorySlots())
                || !slots.containsAll(storedSlots)) {
            throw new IllegalStateException("Native fuel inventory is incompatible with its registered slots");
        }
    }

    /**
     * Detached owner-thread staging only. The menu remains locked and is never
     * installed on a block here. Only a separately fenced coordinator may use it.
     */
    public static BlockMenu prepareFuelRestore(
            BlockMenuPreset preset, Location location, List<Integer> inputs, List<Integer> outputs, ItemStack[] items) {
        if (items.length != 54 || !Slimefun.getSchedulerService().isOwnedByCurrentRegion(location)) {
            throw new IllegalStateException("Expected complete fuel inventory on its owning region");
        }
        Set<Integer> storedSlots = new HashSet<>();
        for (int slot = 0; slot < items.length; slot++) {
            if (items[slot] != null) {
                storedSlots.add(slot);
            }
        }
        checkFuelLayout(preset, inputs, outputs, storedSlots);
        var menu = new BlockMenu(preset, location, storedSlots, items);
        var inventory = menu.toInventory();
        if (!menu.locked() || menu.hasViewer() || inventory.getSize() != preset.getSize()) {
            throw new IllegalStateException("Unstable fuel menu after preparation");
        }
        for (int slot : preset.getInventorySlots()) {
            if (!Objects.equals(items[slot], inventory.getItem(slot))) {
                throw new IllegalStateException("Prepared fuel contents changed");
            }
        }
        return menu;
    }

    private BlockMenu(BlockMenuPreset preset, Location location, Set<Integer> occupied, ItemStack[] items) {
        super(preset);
        this.location = location.clone();
        preset.copyPlainFuelLayout(this);
        for (int slot : occupied) {
            addItem(slot, items[slot].clone());
        }
        getContents();
        lock();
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
