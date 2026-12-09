import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable-clone fixture only. Never include in a release or install in production. */
public final class QuickShopCensusProbe extends JavaPlugin {
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender() || !command.getName().equals("sflqscensus") || args.length != 0) {
            return false;
        }
        try {
            if (!Bukkit.isPrimaryThread() || !Bukkit.getName().equals("Paper")
                    || !Bukkit.getMinecraftVersion().equals("26.3")) {
                throw new IllegalStateException("unsupported fixture runtime");
            }
            Plugin shopPlugin = Bukkit.getPluginManager().getPlugin("QuickShop-Hikari");
            if (shopPlugin == null || !shopPlugin.isEnabled()
                    || !shopPlugin.getPluginMeta().getVersion().equals("6.3.0.4")) {
                throw new IllegalStateException("unsupported QuickShop runtime");
            }
            ClassLoader loader = shopPlugin.getClass().getClassLoader();
            Class<?> api = Class.forName("com.ghostchu.quickshop.api.QuickShopAPI", false, loader);
            Class<?> managerType = Class.forName("com.ghostchu.quickshop.api.shop.ShopManager", false, loader);
            Class<?> shopType = Class.forName("com.ghostchu.quickshop.api.shop.Shop", false, loader);
            Object instance = api.getMethod("getInstance").invoke(null);
            Method managerGetter = api.getMethod("getShopManager");
            Object manager = managerGetter.invoke(instance);
            if (!managerType.isInstance(manager)) {
                throw new IllegalStateException("missing shop manager");
            }
            Method registered = managerType.getMethod("getAllShops");
            Method loaded = managerType.getMethod("getLoadedShops");
            Method id = shopType.getMethod("getShopId");
            String json = QuickShopCensusSnapshot.capture(
                    () -> readCollection(registered, manager), () -> readCollection(loaded, manager),
                    shop -> readId(id, shop, shopType));
            if (!shopPlugin.isEnabled() || Bukkit.getPluginManager().getPlugin("QuickShop-Hikari") != shopPlugin
                    || api.getMethod("getInstance").invoke(null) != instance
                    || managerGetter.invoke(instance) != manager) {
                throw new IllegalStateException("shop runtime changed");
            }
            Path directory = getDataFolder().toPath();
            Files.createDirectories(directory);
            Path temp = Files.createTempFile(directory, "capture-", ".tmp");
            Path output = directory.resolve("census-" + UUID.randomUUID() + ".json");
            try {
                Files.writeString(temp, json);
                // Do not replace another capture. Only a completed write gets a JSON name.
                Files.move(temp, output);
            } finally {
                Files.deleteIfExists(temp);
            }
            getLogger().info("CENSUS_ONLY private evidence saved as " + output.getFileName());
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError failure) {
            // Never leak raw shop IDs, private paths, item data or foreign exception text.
            getLogger().warning("Census refused; no migration or total-coverage claim.");
        }
        return true;
    }

    @SuppressWarnings("unchecked") // Read-only traversal; never add to the provider's collection.
    private static Collection<Object> readCollection(Method method, Object manager) {
        try {
            Object result = method.invoke(manager);
            if (!(result instanceof Collection<?> collection)) {
                throw new IllegalStateException("missing collection");
            }
            return (Collection<Object>) collection;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("collection unavailable", failure);
        }
    }

    private static long readId(Method method, Object shop, Class<?> shopType) {
        try {
            if (!shopType.isInstance(shop)) {
                throw new IllegalStateException("foreign shop");
            }
            Object value = method.invoke(shop);
            if (!(value instanceof Long id)) {
                throw new IllegalStateException("invalid stable ID");
            }
            return id;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("ID unavailable", failure);
        }
    }
}
