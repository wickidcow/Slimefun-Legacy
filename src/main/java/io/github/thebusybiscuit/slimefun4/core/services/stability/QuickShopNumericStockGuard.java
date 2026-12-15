package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.TileState;
import org.bukkit.block.data.type.Chest;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.Plugin;

/**
 * Refuse generic numeric stock-only writes to known or unresolved QuickShop owners.
 * No shop setter, matcher change, inventory-wrapper access or database operation.
 */
final class QuickShopNumericStockGuard {
    private static final NamespacedKey[] MARKERS = {
        new NamespacedKey("quickshop-hikari", "chest_shop"),
        new NamespacedKey("quickshop-hikari", "chest_shop_owner"),
        new NamespacedKey("quickshop", "chest_shop"),
        new NamespacedKey("quickshop", "chest_shop_owner")
    };

    private QuickShopNumericStockGuard() {}

    /** Called on the already verified loaded physical inventory's owning thread. */
    static boolean allows(Inventory inventory, Location location, ItemDoctorReport report) {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("QuickShop-Hikari");
        boolean shared = inventory.getHolder() instanceof DoubleChest;
        var state = location.getBlock().getState();
        if (!(state instanceof TileState tile) || !(state instanceof InventoryHolder)) {
            // A combined chest location may not identify a particular half.
            if (shared) {
                return record(QuickShopStockAdmission.Decision.UNRESOLVED, report);
            }
            return true;
        }

        return allowsTile(plugin, shared, tile, location, report);
    }

    /** Only for a verified live physical inventory, never a combined chest or arbitrary inventory wrapper. */
    static boolean allowsPhysical(Container current, Location location, ItemDoctorReport report) {
        return allowsTile(Bukkit.getPluginManager().getPlugin("QuickShop-Hikari"), false, current, location, report);
    }

    private static boolean allowsTile(
            Plugin plugin, boolean shared, TileState tile, Location location, ItemDoctorReport report) {
        boolean marked = hasMarker(tile);
        if (!marked && tile.getBlockData() instanceof Chest chest && chest.getType() != Chest.Type.SINGLE) {
            // Hikari can leave a persisted marker on just its own tile after the provider is removed.
            if (!shared && plugin == null) return record(checkPartner(tile, chest, location), report);
            shared = true;
        }
        return record(
                QuickShopStockAdmission.decide(
                        marked, plugin != null, shared, qualifiedLookup(plugin), () -> hasDirectShop(plugin, location)),
                report);
    }

    private static boolean hasMarker(TileState tile) {
        var data = tile.getPersistentDataContainer();
        for (NamespacedKey marker : MARKERS) {
            if (data.has(marker)) return true;
        }
        return false;
    }

    private static QuickShopStockAdmission.Decision checkPartner(TileState tile, Chest chest, Location location) {
        var facing = chest.getFacing();
        var side = chest.getType();
        if (!(tile instanceof org.bukkit.block.Chest)
                || (side != Chest.Type.LEFT && side != Chest.Type.RIGHT)
                || facing == null
                || !facing.isCartesian()
                || facing.getModY() != 0) {
            return QuickShopStockAdmission.Decision.UNRESOLVED;
        }
        // Vanilla connects LEFT clockwise from facing, RIGHT counterclockwise. Never request the combined inventory.
        int turn = side == Chest.Type.LEFT ? 1 : -1;
        var world = location.getWorld();
        var neighbor = new Location(
                world,
                location.getBlockX() - turn * facing.getModZ(),
                location.getBlockY(),
                location.getBlockZ() + turn * facing.getModX());
        if (world == null
                || !Slimefun.getSchedulerService().isOwnedByCurrentRegion(neighbor)
                || !world.isChunkLoaded(neighbor.getBlockX() >> 4, neighbor.getBlockZ() >> 4)) {
            return QuickShopStockAdmission.Decision.UNRESOLVED;
        }
        if (!(neighbor.getBlock().getState(false) instanceof org.bukkit.block.Chest other)
                || !other.isPlaced()
                || !neighbor.equals(other.getLocation())
                || other.getType() != tile.getType()
                || !(other.getBlockData() instanceof Chest data)
                || data.getFacing() != facing
                || data.getType() != (side == Chest.Type.LEFT ? Chest.Type.RIGHT : Chest.Type.LEFT)) {
            return QuickShopStockAdmission.Decision.UNRESOLVED;
        }
        return hasMarker(other) ? QuickShopStockAdmission.Decision.MANAGED : QuickShopStockAdmission.Decision.DIRECT;
    }

    static boolean qualifiedLookup(Plugin plugin) {
        // The primary-thread check does not prove that the global shop
        // registry is safe to query from a Folia region tick.
        return plugin != null
                && plugin.isEnabled()
                && !Slimefun.getSchedulerService().isFolia()
                && Bukkit.isPrimaryThread()
                && QuickShopStockAdmission.reviewedVersion(
                        plugin.getPluginMeta().getVersion());
    }

    private static boolean hasDirectShop(Plugin plugin, Location location) {
        try {
            ClassLoader loader = plugin.getClass().getClassLoader();
            Class<?> api = Class.forName("com.ghostchu.quickshop.api.QuickShopAPI", false, loader);
            Class<?> manager = Class.forName("com.ghostchu.quickshop.api.shop.ShopManager", false, loader);
            Object instance = api.getMethod("getInstance").invoke(null);
            Object owner = api.getMethod("getShopManager").invoke(instance);
            if (owner == null || !manager.isInstance(owner)) {
                throw new IllegalStateException("QuickShop manager unavailable");
            }
            // Reviewed 6.3.0.3/.4 AbstractShopManager: true skips the block
            // shoppable check and performs a direct in-memory location lookup.
            // Never use getShopIncludeAttached or getInventory; those may
            // access other chunks or wrapper-owned state.
            Object shop =
                    manager.getMethod("getShop", Location.class, boolean.class).invoke(owner, location.clone(), true);
            if (!plugin.isEnabled() || Bukkit.getPluginManager().getPlugin("QuickShop-Hikari") != plugin) {
                throw new IllegalStateException("QuickShop changed during owner lookup");
            }
            return shop != null;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("QuickShop owner lookup unavailable", failure);
        }
    }

    private static boolean record(QuickShopStockAdmission.Decision decision, ItemDoctorReport report) {
        if (decision == QuickShopStockAdmission.Decision.DIRECT) {
            return true;
        }
        report.itemModelReadinessDeferred(
                decision == QuickShopStockAdmission.Decision.MANAGED
                        ? "QuickShop managed stock: coordinated sale-template migration required"
                        : "QuickShop stock ownership unresolved");
        return false;
    }
}
