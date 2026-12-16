package io.github.thebusybiscuit.slimefun4.core.services.stability;

import city.norain.slimefun4.api.menu.UniversalMenu;
import city.norain.slimefun4.holder.SlimefunInventoryHolder;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.cargo.AdvancedCargoOutputNode;
import io.github.thebusybiscuit.slimefun4.implementation.items.cargo.CargoInputNode;
import io.github.thebusybiscuit.slimefun4.implementation.items.cargo.CargoNode;
import java.util.UUID;
import javax.annotation.Nullable;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;

/**
 * Owner policy for numeric refresh and protected physical item-model operations. Private
 * templates, physical buffers and caches must be migrated together by their
 * actual addon owner. A registered ID is not itself a complete storage proof.
 */
final class NumericRefreshInventoryOwners {

    private static final String BLOCK = "BLOCK_INVENTORY:";
    private static final String UNIVERSAL = "UNIVERSAL_INVENTORY:";

    enum Decision {
        DIRECT,
        MANAGED,
        UNRESOLVED
    }

    private NumericRefreshInventoryOwners() {}

    static Decision classify(@Nullable String ownerId) {
        if (ownerId == null || ownerId.isBlank()) {
            return Decision.UNRESOLVED;
        }
        SlimefunItem owner = SlimefunItem.getById(ownerId);
        if (owner == null || !ownerId.equals(owner.getId()) || owner.getState() != ItemState.ENABLED) {
            return Decision.UNRESOLVED;
        }
        if (owner instanceof CargoNode node && node.hasItemFilter()) {
            return Decision.MANAGED;
        }
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            if (isManagedClassName(type.getName())) {
                return Decision.MANAGED;
            }
        }
        return Decision.DIRECT;
    }

    // These are reviewed implementation hierarchies, not item-ID substrings.
    // Networks remains conservatively deferred as a whole until its storage,
    // grid and filter owners have coordinated migration adapters.
    static boolean isManagedClassName(String name) {
        return name.equals("net.guizhanss.infinityexpansion2.implementation.items.storage.StorageUnit")
                || name.equals("io.ncbpfluffybear.fluffymachines.items.Barrel")
                || name.equals("me.mmmjjkx.betterChests.items.chests.SimpleDrawer")
                || name.equals("me.mmmjjkx.betterChests.items.chests.ie.IEStorageUnit")
                || name.startsWith("io.github.sefiraat.networks.")
                || name.startsWith("com.ytdd9527.networksexpansion.");
    }

    static boolean allowsOwner(@Nullable String ownerId, ItemDoctorReport report) {
        return report(classify(ownerId), report);
    }

    /**
     * Only the two reviewed built-in filtered nodes have this live adapter.
     * Their nine filter slots are not ordinary transfer buffers. Keep the
     * persisted-owner classification MANAGED, and never infer an addon
     * filter's slot layout or authorize an unrelated physical container.
     */
    static @Nullable CargoFilterOwner findCargoFilterOwner(Inventory inventory, String identity) {
        try {
            // A real container must pass the physical stock policy. Even a registered cargo
            // menu cannot turn its backing chest into nine virtual filter slots.
            if (inventory instanceof DoubleChestInventory || identity.startsWith(UNIVERSAL)) return null;
            if (identity.startsWith(BLOCK) && inventory.getLocation() != null) return null;
            var holder = inventory.getHolder(false);
            if (holder instanceof Container || holder instanceof DoubleChest) return null;
            Location location;
            if (holder instanceof BlockMenu menu) {
                location = menu.getLocation();
                if (identity.startsWith(BLOCK)
                        && (location == null || !identity.equals(BLOCK + LocationUtils.getLocKey(location))))
                    return null;
            } else if (holder == null && identity.startsWith(BLOCK)) {
                location = LocationUtils.toLocation(identity.substring(BLOCK.length()));
            } else {
                return null;
            }
            if (!ownsLoadedLocation(location)) return null;
            var controller = Slimefun.getDatabaseManager().getBlockDataController();
            if (controller.isInventoryMutationBlocked(location)) return null;
            var data = controller.getBlockDataFromCache(location);
            if (data == null || !controller.isCurrentDoctorInventoryOwner(data)) return null;
            var menu = data.getBlockMenu();
            if (menu == null || menu.locked() || menu.toInventory() != inventory || inventory.getSize() <= 39)
                return null;
            if (holder instanceof BlockMenu held && held != menu) return null;
            SlimefunItem owner = SlimefunItem.getById(data.getSfId());
            if (owner == null
                    || owner.getState() != ItemState.ENABLED
                    || !owner.getId().equals(data.getSfId())) return null;
            boolean builtIn = ("CARGO_NODE_INPUT".equals(data.getSfId()) && owner.getClass() == CargoInputNode.class)
                    || ("CARGO_NODE_OUTPUT_ADVANCED".equals(data.getSfId())
                            && owner.getClass() == AdvancedCargoOutputNode.class);
            if (!builtIn) return null;
            return new CargoFilterOwner(data, menu);
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }

    record CargoFilterOwner(SlimefunBlockData data, BlockMenu menu) {
        boolean stillOwns(Inventory inventory, String identity) {
            CargoFilterOwner current = findCargoFilterOwner(inventory, identity);
            return current != null && current.data == data && current.menu == menu;
        }
    }

    static boolean isStoredInventory(String identity) {
        return identity.startsWith(BLOCK) || identity.startsWith(UNIVERSAL);
    }

    static boolean allowsInventory(Inventory inventory, String identity, ItemDoctorReport report) {
        try {
            if (inventory instanceof DoubleChestInventory) return report(Decision.UNRESOLVED, report);
            boolean stored = isStoredInventory(identity);
            // A BlockMenu can adopt a caller-supplied inventory. Its database identity proves
            // neither ownership of the backing tile nor permission to change shop stock.
            // Check the live region before obtaining a tile holder, including on every reread.
            Location backing = stored ? inventory.getLocation() : null;
            if (backing != null && !ownsLoadedLocation(backing)) return report(Decision.UNRESOLVED, report);
            var holder = stored ? inventory.getHolder(false) : inventory.getHolder();
            // Authoritative menu holders are checked even when inventory-open or
            // chunk callbacks do not carry an explicit database identity.
            if (holder instanceof BlockMenu menu) {
                Location location = menu.getLocation();
                if (!ownsLoadedLocation(location)
                        || (identity.startsWith(BLOCK) && !identity.equals(BLOCK + LocationUtils.getLocKey(location)))
                        || identity.startsWith(UNIVERSAL)) {
                    return report(Decision.UNRESOLVED, report);
                }
                return checkBlock(inventory, location, true, report);
            }
            if (holder instanceof UniversalMenu menu) {
                String key = menu.getUuid().toString();
                if (identity.startsWith(BLOCK)
                        || (identity.startsWith(UNIVERSAL) && !identity.equals(UNIVERSAL + key))) {
                    return report(Decision.UNRESOLVED, report);
                }
                return checkUniversal(inventory, key, report);
            }
            // A stored menu may adopt an externally supplied Bukkit inventory
            // rather than being that inventory's holder. Do not bypass its owner.
            if (stored
                    && (backing != null || holder instanceof Container || holder instanceof DoubleChest)
                    && !allowsPhysicalSlice(inventory, backing, report)) return false;
            if (identity.startsWith(BLOCK)) {
                return checkBlock(
                        inventory, LocationUtils.toLocation(identity.substring(BLOCK.length())), true, report);
            }
            if (identity.startsWith(UNIVERSAL)) {
                return checkUniversal(inventory, identity.substring(UNIVERSAL.length()), report);
            }
            if (holder instanceof PlayerBackpack || holder instanceof Entity) {
                return true;
            }
            if (holder instanceof SlimefunInventoryHolder) {
                return report(Decision.UNRESOLVED, report);
            }

            Location location = inventory.getLocation();
            if (location != null) {
                // A location supplied by a third-party view is not a proof of
                // physical ownership. Require the same live backing/loot and
                // region checks as a scheduled physical slice. Combined chest
                // views defer; the physical sweep can visit each owned half.
                return allowsPhysicalSlice(inventory, location, report);
            }
            // A locationless third-party GUI or holderless inventory is not
            // proof of durable storage ownership. Do not publish numeric changes
            // into a private bag/shop view until its adapter is qualified.
            return report(Decision.UNRESOLVED, report);
        } catch (RuntimeException | LinkageError failure) {
            // No generic item write has been attempted. Preserve this target.
            return report(Decision.UNRESOLVED, report);
        }
    }

    /**
     * Revalidate a physical slot slice on its owning region. Native inventory wrappers
     * are recreated on access, so compare their backing inventory against the current
     * placed tile. A cached holder or matching coordinates alone cannot prove identity.
     */
    static boolean allowsPhysicalSlice(Inventory inventory, Location physical, ItemDoctorReport report) {
        try {
            if (!ownsLoadedLocation(physical)
                    || inventory instanceof DoubleChestInventory
                    || !sameBlock(physical, inventory.getLocation())) {
                return report(Decision.UNRESOLVED, report);
            }
            var holder = inventory.getHolder(false);
            if (!(holder instanceof Container placed)
                    || holder instanceof SlimefunInventoryHolder
                    || holder instanceof Entity
                    || !placed.isPlaced()
                    || !sameBlock(physical, placed.getLocation())
                    || DoctorPhysicalInventoryAccess.hasAttachedLootTable(placed)) {
                return report(Decision.UNRESOLVED, report);
            }
            var state = physical.getBlock().getState(false);
            if (!(state instanceof Container current)
                    || !current.isPlaced()
                    || current.getType() != placed.getType()
                    || !sameBlock(physical, current.getLocation())) {
                return report(Decision.UNRESOLVED, report);
            }
            // Checks loot first and uses only getBlockInventory() on a chest half.
            Inventory backing = DoctorPhysicalInventoryAccess.getInventory(current);
            if (backing == null || !backing.equals(inventory)) {
                return report(Decision.UNRESOLVED, report);
            }
            return QuickShopNumericStockGuard.allowsPhysical(current, physical, report)
                    && checkStoredBlock(inventory, physical, false, report);
        } catch (RuntimeException | LinkageError failure) {
            return report(Decision.UNRESOLVED, report);
        }
    }

    private static boolean sameBlock(Location expected, @Nullable Location actual) {
        return actual != null
                && expected.getWorld() == actual.getWorld()
                && expected.getBlockX() == actual.getBlockX()
                && expected.getBlockY() == actual.getBlockY()
                && expected.getBlockZ() == actual.getBlockZ();
    }

    private static boolean checkBlock(
            Inventory inventory, @Nullable Location location, boolean explicitMenu, ItemDoctorReport report) {
        if (!ownsLoadedLocation(location)) {
            return report(Decision.UNRESOLVED, report);
        }
        // Physical stock can have an independent persisted shop sale reference.
        // Do not rewrite it without the shop owner's coordinated migration.
        if (!explicitMenu && !QuickShopNumericStockGuard.allows(inventory, location, report)) {
            return false;
        }
        return checkStoredBlock(inventory, location, explicitMenu, report);
    }

    private static boolean checkStoredBlock(
            Inventory inventory, Location location, boolean explicitMenu, ItemDoctorReport report) {
        var controller = Slimefun.getDatabaseManager().getBlockDataController();
        if (controller.isInventoryMutationBlocked(location)) {
            return report(Decision.UNRESOLVED, report);
        }
        var data = controller.getBlockDataFromCache(location);
        if (data == null) {
            return explicitMenu ? report(Decision.UNRESOLVED, report) : true;
        }
        if (!controller.isCurrentDoctorInventoryOwner(data)) {
            return report(Decision.UNRESOLVED, report);
        }
        var menu = data.getBlockMenu();
        if ((menu != null && menu.locked()) || (explicitMenu && (menu == null || menu.toInventory() != inventory))) {
            return report(Decision.UNRESOLVED, report);
        }
        return allowsOwner(data.getSfId(), report);
    }

    private static boolean checkUniversal(Inventory inventory, String key, ItemDoctorReport report) {
        if (Slimefun.getSchedulerService().isFolia() || !org.bukkit.Bukkit.isPrimaryThread()) {
            return report(Decision.UNRESOLVED, report);
        }
        var data =
                Slimefun.getDatabaseManager().getBlockDataController().getUniversalDataFromCache(UUID.fromString(key));
        if (data == null
                || !data.isDataLoaded()
                || data.isPendingRemove()
                || data.getMenu() == null
                || data.getMenu().locked()
                || data.getMenu().toInventory() != inventory) {
            return report(Decision.UNRESOLVED, report);
        }
        return allowsOwner(data.getSfId(), report);
    }

    private static boolean ownsLoadedLocation(@Nullable Location location) {
        return location != null
                && location.getWorld() != null
                && Slimefun.getSchedulerService().isOwnedByCurrentRegion(location)
                && location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }

    private static boolean report(Decision decision, ItemDoctorReport report) {
        if (decision == Decision.DIRECT) {
            return true;
        }
        report.itemModelOwnerDeferred(decision == Decision.MANAGED);
        return false;
    }
}
