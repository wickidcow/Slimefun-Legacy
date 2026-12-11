package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.TileState;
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
            if (shared && plugin != null) {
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
        boolean marked = false;
        for (NamespacedKey marker : MARKERS) {
            if (tile.getPersistentDataContainer().has(marker)) {
                marked = true;
                break;
            }
        }
        if (tile.getBlockData() instanceof org.bukkit.block.data.type.Chest chest
                && chest.getType() != org.bukkit.block.data.type.Chest.Type.SINGLE) {
            shared = true;
        }
        // Do not consult an unreviewed runtime or cross a region boundary to
        // determine the adjacent half of a double chest.
        return record(
                QuickShopStockAdmission.decide(
                        marked, plugin != null, shared, qualifiedLookup(plugin), () -> hasDirectShop(plugin, location)),
                report);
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
