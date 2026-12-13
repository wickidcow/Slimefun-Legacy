package io.github.thebusybiscuit.slimefun4.core.services.stability;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Revalidates a delayed inventory-open repair on the viewing player's owner thread. */
final class DoctorOpenedInventoryAccess {

    private DoctorOpenedInventoryAccess() {}

    static boolean isPlayerAvailable(HumanEntity player, SlimefunScheduler scheduler) {
        return scheduler.isOwnedByCurrentRegion(player)
                && player.isValid()
                && (!(player instanceof Player online) || online.isOnline());
    }

    /** Capture native open-event metadata while the event still owns its source. */
    @Nullable static Target capture(HumanEntity player, Inventory opened, SlimefunScheduler scheduler) {
        if (!scheduler.isOwnedByCurrentRegion(player)) {
            return null;
        }
        Location location = opened.getLocation();
        // Even getHolder(false) may obtain a live block state. Establish physical
        // ownership before that lookup, without loading the captured chunk.
        if (location != null && !ownedAndLoaded(location, scheduler)) {
            return null;
        }
        InventoryHolder holder = opened.getHolder(false);
        if (holder == null && location != null && opened.getType() == InventoryType.CHEST) {
            // An earlier open-event listener may already have removed this chest.
            // Native holder lookup now sees AIR, but the old inventory still has
            // its original location. It is not a generic plugin menu.
            return null;
        }
        if (holder instanceof BlockMenu menu) {
            location = menu.getLocation();
            if (!ownedAndLoaded(location, scheduler)) {
                return null;
            }
        }
        if (holder instanceof Entity entity) {
            if (!scheduler.isOwnedByCurrentRegion(entity)) {
                return null;
            }
            // Entity callbacks must never ask this inventory for getLocation()
            // again: native entity inventories delegate it to the moving entity.
            location = null;
        }
        Material type = null;
        if (holder instanceof Container container) {
            location = container.getLocation();
            if (!ownedAndLoaded(location, scheduler) || !container.isPlaced()) {
                return null;
            }
            type = container.getType();
        }
        PhysicalInventory left = null;
        PhysicalInventory right = null;
        if (holder instanceof DoubleChest) {
            if (scheduler.isFolia() || !(opened instanceof DoubleChestInventory combined)) {
                return null;
            }
            left = capturePhysical(combined.getLeftSide(), scheduler);
            right = capturePhysical(combined.getRightSide(), scheduler);
            if (left == null || right == null) {
                return null;
            }
        }
        return new Target(opened, holder, location == null ? null : location.clone(), type, left, right);
    }

    // Paper maintenance loads can return a cached gameplay instance. A viewed
    // backpack belongs to its viewer path, even when the database also lists it.
    // Folia calls this only inside runWhileMaintenanceBackpackOwned.
    static BooleanSupplier maintenanceGuard(
            PlayerBackpack backpack, Inventory inventory, BooleanSupplier active, ItemDoctorReport report) {
        return latch(
                () -> active.getAsBoolean()
                        && !backpack.isInvalid()
                        && backpack.getInventory() == inventory
                        && inventory.getViewers().isEmpty(),
                report);
    }

    private static BooleanSupplier latch(BooleanSupplier authorized, ItemDoctorReport report) {
        return new BooleanSupplier() {
            private boolean lost;

            @Override
            public boolean getAsBoolean() {
                if (lost) return false;
                try {
                    if (authorized.getAsBoolean()) return true;
                } catch (RuntimeException | LinkageError failure) {
                    report.failure();
                }
                lost = true;
                report.itemModelOwnerDeferred(false);
                return false;
            }
        };
    }

    record Target(
            Inventory opened,
            InventoryHolder holder,
            Location location,
            Material type,
            PhysicalInventory left,
            PhysicalInventory right) {
        /**
         * A menu's holder alone does not identify its storage. Numeric updates
         * require a current backing inventory even on the Paper main thread.
         * Combined chests are visited by physical half during chunk traversal.
         */
        boolean canRepairNumeric(
                HumanEntity player, SlimefunScheduler scheduler, Supplier<BlockDataController> controllers) {
            if (!(holder instanceof BlockMenu
                            || holder instanceof PlayerBackpack
                            || holder instanceof Entity
                            || holder instanceof Container)
                    || opened instanceof DoubleChestInventory
                    || !isPlayerAvailable(player, scheduler)
                    || !canRepair(player, scheduler, controllers)) {
                return false;
            }
            if (holder instanceof PlayerBackpack && !scheduler.isFolia()) {
                var viewers = opened.getViewers();
                return viewers.size() == 1 && viewers.getFirst() == player;
            }
            return true;
        }

        // A temporary refusal retires the whole visit, including later slices.
        BooleanSupplier numericGuard(
                HumanEntity player,
                SlimefunScheduler scheduler,
                Supplier<BlockDataController> controllers,
                BooleanSupplier active,
                ItemDoctorReport report) {
            return latch(() -> active.getAsBoolean() && canRepairNumeric(player, scheduler, controllers), report);
        }

        boolean canRepair(HumanEntity player, SlimefunScheduler scheduler, Supplier<BlockDataController> controllers) {
            // Entity tasks follow the player after a teleport. The inventory from
            // the old event must not follow into another region or closed view.
            if (player.getOpenInventory().getTopInventory() != opened) {
                return false;
            }
            if (location != null && !ownedAndLoaded(location, scheduler)) {
                return false;
            }
            if (holder instanceof BlockMenu menu) {
                if (!sameBlock(location, menu.getLocation())) {
                    return false;
                }
                BlockDataController controller = controllers.get();
                var data = controller.getBlockDataFromCache(location);
                return data != null
                        && data.isDataLoaded()
                        && !data.isPendingRemove()
                        && data.getBlockMenu() == menu
                        && menu.toInventory() == opened
                        && !controller.isInventoryMutationBlocked(location);
            }
            if (holder instanceof PlayerBackpack backpack) {
                // Addons can open backpacks through the public API without the
                // ordinary listener's single-viewer reservation. Another viewer
                // must not authorize a shared inventory mutation on Folia.
                if (backpack.isInvalid() || backpack.getInventory() != opened) {
                    return false;
                }
                if (!scheduler.isFolia()) {
                    return true;
                }
                var viewers = opened.getViewers();
                return viewers.size() == 1 && viewers.getFirst() == player;
            }
            if (holder instanceof Entity entity) {
                if (!DoctorPhysicalInventoryAccess.canInspectEntity(entity, scheduler::isOwnedByCurrentRegion)
                        || DoctorPhysicalInventoryAccess.hasAttachedLootTable(entity)) {
                    return false;
                }
                if (entity instanceof HumanEntity human && human.getEnderChest().equals(opened)) {
                    return true;
                }
                return entity instanceof InventoryHolder inventoryHolder
                        && inventoryHolder.getInventory().equals(opened);
            }
            if (holder instanceof Container) {
                var current = location.getBlock().getState(false);
                if (!(current instanceof Container) || current.getType() != type) {
                    return false;
                }
                Inventory inventory = DoctorPhysicalInventoryAccess.getInventory(current);
                return inventory != null && inventory.equals(opened);
            }
            if (holder instanceof DoubleChest) {
                // A combined inventory can touch both chest halves. Background
                // chunk repair handles each half on its own owner instead.
                return !scheduler.isFolia() && left.isCurrent(scheduler) && right.isCurrent(scheduler);
            }
            // Paper's main thread also owns generic plugin menus. An arbitrary
            // Folia menu's advertised location does not prove backing ownership.
            return !scheduler.isFolia();
        }
    }

    @Nullable private static PhysicalInventory capturePhysical(Inventory inventory, SlimefunScheduler scheduler) {
        Location location = inventory.getLocation();
        if (!ownedAndLoaded(location, scheduler)
                || !(inventory.getHolder(false) instanceof Container container)
                || !container.isPlaced()) {
            return null;
        }
        return new PhysicalInventory(location.clone(), container.getType(), inventory);
    }

    private record PhysicalInventory(Location location, Material type, Inventory inventory) {
        boolean isCurrent(SlimefunScheduler scheduler) {
            if (!ownedAndLoaded(location, scheduler)) {
                return false;
            }
            var state = location.getBlock().getState(false);
            if (!(state instanceof Container) || state.getType() != type) {
                return false;
            }
            Inventory current = DoctorPhysicalInventoryAccess.getInventory(state);
            return current != null && current.equals(inventory);
        }
    }

    private static boolean sameBlock(Location first, Location second) {
        return first != null
                && second != null
                && first.getWorld() == second.getWorld()
                && first.getBlockX() == second.getBlockX()
                && first.getBlockY() == second.getBlockY()
                && first.getBlockZ() == second.getBlockZ();
    }

    private static boolean ownedAndLoaded(Location location, SlimefunScheduler scheduler) {
        return location != null
                && location.getWorld() != null
                && scheduler.isOwnedByCurrentRegion(location)
                && location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }
}
