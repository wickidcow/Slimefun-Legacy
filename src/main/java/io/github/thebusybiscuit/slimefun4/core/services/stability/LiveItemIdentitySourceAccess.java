package io.github.thebusybiscuit.slimefun4.core.services.stability;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Source;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.SourceLocationKey;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Target;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * Event-discovered, read-only source adapters. No source sweep, cache load, save,
 * slot mutation, loot generation, or menu construction is performed here.
 */
final class LiveItemIdentitySourceAccess {

    private static final int MAX_INVENTORY_SLOTS = 54;

    private final LiveItemIdentityMonitor monitor;
    private final Supplier<SlimefunScheduler> schedulers;
    private final Supplier<BlockDataController> controllers;

    LiveItemIdentitySourceAccess(
            LiveItemIdentityMonitor monitor,
            Supplier<SlimefunScheduler> schedulers,
            Supplier<BlockDataController> controllers) {
        this.monitor = monitor;
        this.schedulers = schedulers;
        this.controllers = controllers;
    }

    void opened(InventoryOpenEvent event) {
        if (event.isCancelled()
                || (!monitor.accepts(Source.ACCESSED_CONTAINER) && !monitor.accepts(Source.MACHINE_MENU))) {
            return;
        }
        try {
            SlimefunScheduler scheduler = schedulers.get();
            // InventoryOpenEvent supplies the already-created inventory. A physical
            // getHolder(false) can still call Block.getState(false), so establish
            // ownership from the inventory's location before asking for its holder.
            if (!scheduler.isOwnedByCurrentRegion(event.getPlayer())) {
                return;
            }
            Inventory inventory = event.getInventory();
            Location physicalLocation = copyLocation(inventory.getLocation());
            if (physicalLocation != null && !ownedAndLoaded(scheduler, physicalLocation)) {
                return;
            }
            var holder = inventory.getHolder(false);
            if (holder instanceof BlockMenu menu && monitor.accepts(Source.MACHINE_MENU)) {
                Location location = copyLocation(menu.getLocation());
                if (!ownedAndLoaded(scheduler, location)) {
                    return;
                }
                BlockDataController controller = controllers.get();
                SlimefunBlockData data = controller.getBlockDataFromCache(location);
                if (data == null
                        || !data.isDataLoaded()
                        || data.isPendingRemove()
                        || data.getBlockMenu() != menu
                        || menu.toInventory() != inventory
                        || controller.isInventoryMutationBlocked(location)) {
                    return;
                }
                int size = inventory.getSize();
                if (size < 1 || size > MAX_INVENTORY_SLOTS) {
                    return;
                }
                // Preset UI panes are not machine stock. Do not call getMenu(),
                // getInventorySlots(), or another accessor that can build/load it.
                List<Integer> slots = new ArrayList<>();
                var presetSlots = menu.getPreset().getPresetSlots();
                for (int slot = 0; slot < size; slot++) {
                    if (!presetSlots.contains(slot)) {
                        slots.add(slot);
                    }
                }
                if (!slots.isEmpty()) {
                    monitor.offer(
                            new MachineTarget(location, controller, data, menu, inventory, size, List.copyOf(slots)));
                }
            } else if (holder instanceof Container container && monitor.accepts(Source.ACCESSED_CONTAINER)) {
                Location location = copyLocation(container.getLocation());
                if (!ownedAndLoaded(scheduler, location)
                        || !container.isPlaced()
                        || DoctorPhysicalInventoryAccess.hasAttachedLootTable(container)) {
                    return;
                }
                // A combined DoubleChest holder is deliberately not admitted.
                // For a single chest, this only obtains that chest's own half.
                Inventory physical = DoctorPhysicalInventoryAccess.getInventory(container);
                if (physical == null || !physical.equals(inventory)) {
                    return;
                }
                int size = physical.getSize();
                if (size >= 1 && size <= MAX_INVENTORY_SLOTS) {
                    monitor.offer(new ContainerTarget(location, container.getType(), physical, size));
                }
            }
        } catch (RuntimeException exception) {
            // Unsupported/retired event sources never grant permission to load,
            // repair, or try a less constrained inventory accessor.
        }
    }

    void spawned(Item item) {
        if (monitor.accepts(Source.DROPPED_ITEM)) {
            // Spawn callbacks can precede isValid(). Capture the reference only;
            // validity and stack access happen later on its entity scheduler.
            monitor.offer(new DroppedTarget(item));
        }
    }

    private static Location copyLocation(Location location) {
        return location == null ? null : location.clone();
    }

    private static boolean ownedAndLoaded(SlimefunScheduler scheduler, Location location) {
        return location != null
                && location.getWorld() != null
                && scheduler.isOwnedByCurrentRegion(location)
                && loaded(location);
    }

    private static boolean loaded(Location location) {
        return location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }

    private static boolean sameBlock(Location first, Location second) {
        return second != null
                && first.getWorld() == second.getWorld()
                && first.getBlockX() == second.getBlockX()
                && first.getBlockY() == second.getBlockY()
                && first.getBlockZ() == second.getBlockZ();
    }

    private record DroppedTarget(Item entity) implements Target {
        @Override
        public Source source() {
            return Source.DROPPED_ITEM;
        }

        @Override
        public Object identity() {
            return entity;
        }

        @Override
        public Entity entityOwner() {
            return entity;
        }

        @Override
        public int size() {
            return 1;
        }

        @Override
        public ItemStack item(int slot) {
            if (slot != 0) {
                throw new IndexOutOfBoundsException(slot);
            }
            return entity.getItemStack();
        }

        @Override
        public boolean isCurrent() {
            return entity.isValid();
        }
    }

    private record ContainerTarget(Location location, Material type, Inventory inventory, int inventorySize)
            implements Target {
        @Override
        public Source source() {
            return Source.ACCESSED_CONTAINER;
        }

        @Override
        public Object identity() {
            // Native chest access returns a fresh CraftInventory wrapper each time.
            // Deduplicate the captured physical position without calling an arbitrary
            // inventory hashCode/equals from the global scheduler.
            return new SourceLocationKey(
                    location.getWorld(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
        }

        @Override
        public Location locationOwner() {
            return location;
        }

        @Override
        public int size() {
            return inventorySize;
        }

        @Override
        public ItemStack item(int slot) {
            return inventory.getItem(slot);
        }

        @Override
        public boolean isCurrent() {
            if (!loaded(location)) {
                return false;
            }
            var block = location.getBlock();
            if (block.getType() != type) {
                return false;
            }
            BlockState state = block.getState(false);
            if (!(state instanceof Container container) || !container.isPlaced()) {
                return false;
            }
            Inventory current = DoctorPhysicalInventoryAccess.getInventory(state);
            return current != null && current.equals(inventory) && current.getSize() == inventorySize;
        }
    }

    private record MachineTarget(
            Location location,
            BlockDataController controller,
            SlimefunBlockData data,
            BlockMenu menu,
            Inventory inventory,
            int inventorySize,
            List<Integer> slots)
            implements Target {
        @Override
        public Source source() {
            return Source.MACHINE_MENU;
        }

        @Override
        public Object identity() {
            return menu;
        }

        @Override
        public Location locationOwner() {
            return location;
        }

        @Override
        public int size() {
            return slots.size();
        }

        @Override
        public ItemStack item(int slot) {
            int physicalSlot = slots.get(slot);
            if (menu.getPreset().getPresetSlots().contains(physicalSlot)) {
                throw new IllegalStateException("Machine stock layout changed during observation");
            }
            return inventory.getItem(physicalSlot);
        }

        @Override
        public boolean isCurrent() {
            return loaded(location)
                    && controller.getBlockDataFromCache(location) == data
                    && data.isDataLoaded()
                    && !data.isPendingRemove()
                    && data.getBlockMenu() == menu
                    && sameBlock(location, menu.getLocation())
                    && menu.toInventory() == inventory
                    && inventory.getSize() == inventorySize
                    && !controller.isInventoryMutationBlocked(location);
        }
    }
}
