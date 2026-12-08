package io.github.thebusybiscuit.slimefun4.core.services.stability;

import city.norain.slimefun4.api.menu.UniversalMenu;
import city.norain.slimefun4.holder.SlimefunInventoryHolder;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.cargo.CargoNode;
import java.util.UUID;
import javax.annotation.Nullable;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.Inventory;

/**
 * Fail-closed owner policy for the explicit numeric refresh only. Private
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
                || name.startsWith("io.github.sefiraat.networks.")
                || name.startsWith("com.ytdd9527.networksexpansion.");
    }

    static boolean allowsOwner(@Nullable String ownerId, ItemDoctorReport report) {
        return report(classify(ownerId), report);
    }

    static boolean allowsInventory(Inventory inventory, String identity, ItemDoctorReport report) {
        try {
            var holder = inventory.getHolder();
            // Authoritative menu holders are checked even when inventory-open or
            // chunk callbacks do not carry an explicit database identity.
            if (holder instanceof BlockMenu menu) {
                Location location = menu.getLocation();
                if (!ownsLoadedLocation(location)
                        || (identity.startsWith(BLOCK)
                                && !identity.equals(BLOCK + LocationUtils.getLocKey(location)))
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
            if (identity.startsWith(BLOCK)) {
                return checkBlock(inventory, LocationUtils.toLocation(identity.substring(BLOCK.length())), true, report);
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
                if (!ownsLoadedLocation(location)) {
                    return report(Decision.UNRESOLVED, report);
                }
                return checkBlock(inventory, location, false, report);
            }
            // Preserve ordinary non-Slimefun inventory behavior; third-party
            // virtual holders are not covered by the owner-specific guarantee.
            return true;
        } catch (RuntimeException | LinkageError failure) {
            // No generic item write has been attempted. Preserve this target.
            return report(Decision.UNRESOLVED, report);
        }
    }

    private static boolean checkBlock(
            Inventory inventory, @Nullable Location location, boolean explicitMenu, ItemDoctorReport report) {
        if (!ownsLoadedLocation(location)) {
            return report(Decision.UNRESOLVED, report);
        }
        var controller = Slimefun.getDatabaseManager().getBlockDataController();
        if (controller.isInventoryMutationBlocked(location)) {
            return report(Decision.UNRESOLVED, report);
        }
        var data = controller.getBlockDataFromCache(location);
        if (data == null) {
            return explicitMenu ? report(Decision.UNRESOLVED, report) : true;
        }
        if (!data.isDataLoaded() || data.isPendingRemove()) {
            return report(Decision.UNRESOLVED, report);
        }
        if (explicitMenu && (data.getBlockMenu() == null || data.getBlockMenu().toInventory() != inventory)) {
            return report(Decision.UNRESOLVED, report);
        }
        return allowsOwner(data.getSfId(), report);
    }

    private static boolean checkUniversal(Inventory inventory, String key, ItemDoctorReport report) {
        if (Slimefun.getSchedulerService().isFolia() || !org.bukkit.Bukkit.isPrimaryThread()) {
            return report(Decision.UNRESOLVED, report);
        }
        var data = Slimefun.getDatabaseManager().getBlockDataController()
                .getUniversalDataFromCache(UUID.fromString(key));
        if (data == null || !data.isDataLoaded() || data.isPendingRemove()
                || data.getMenu() == null || data.getMenu().toInventory() != inventory) {
            return report(Decision.UNRESOLVED, report);
        }
        return allowsOwner(data.getSfId(), report);
    }

    private static boolean ownsLoadedLocation(@Nullable Location location) {
        return location != null && location.getWorld() != null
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
