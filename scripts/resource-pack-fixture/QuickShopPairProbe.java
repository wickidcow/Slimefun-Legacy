package io.github.wickidcow.validation;

import static io.github.wickidcow.validation.ResourcePackDoctorProbe.require;

import com.google.gson.Gson;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;

/**
 * Disposable single-shop proof. Hikari owns the item, wrapper and database update.
 * Refuse unexpected state and retain the private before-image for diagnosis.
 * This controlled clean-stop experiment does not implement isolation or crash recovery.
 */
final class QuickShopPairProbe {
    private static final List<Integer> MATCHES = List.of(0, 18);
    private final ResourcePackDoctorProbe plugin;
    private final ClassLoader loader;
    private final Object manager;
    private final Object shop;
    private final Location location;
    private final long id;
    private final ItemStack sale;
    private final ItemStack[] stock;
    private final Class<?> shopApi;
    private final Class<?> inventoryApi;
    private Image before;

    QuickShopPairProbe(
            ResourcePackDoctorProbe plugin,
            ClassLoader loader,
            Object manager,
            Object shop,
            Location location,
            long id,
            ItemStack sale,
            ItemStack[] stock)
            throws Exception {
        this.plugin = plugin;
        this.loader = loader;
        this.manager = manager;
        this.shop = shop;
        this.location = location;
        this.id = id;
        this.sale = sale;
        this.stock = stock;
        shopApi = api("shop.Shop");
        inventoryApi = api("inventory.InventoryWrapper");
    }

    static void requireIsolation(ResourcePackDoctorProbe plugin) throws Exception {
        Path flag = plugin.getDataFolder().toPath().resolve("disposable-pair.enabled");
        var hikari = Bukkit.getPluginManager().getPlugin("QuickShop-Hikari");
        require(
                Bukkit.isPrimaryThread()
                        && Bukkit.getOnlinePlayers().isEmpty()
                        && "127.0.0.1".equals(Bukkit.getServer().getIp())
                        && "rp-doctor-world"
                                .equals(Bukkit.getWorlds().getFirst().getName())
                        && Files.isRegularFile(flag)
                        && !Files.isSymbolicLink(flag)
                        && Files.readString(flag).equals("single-synthetic-shop-v1\n")
                        && hikari != null
                        && hikari.isEnabled()
                        && "6.3.0.4".equals(hikari.getPluginMeta().getVersion())
                        && Slimefun.getItemTextureService().getModelData("STEEL_INGOT") == 2200080,
                "Paired shop changes require a fresh isolated and pinned Hikari test");
    }

    private Class<?> api(String name) throws Exception {
        return Class.forName("com.ghostchu.quickshop.api." + name, true, loader);
    }

    private Object read(String method) throws Exception {
        return shopApi.getMethod(method).invoke(shop);
    }

    private Object wrapper() throws Exception {
        requireIsolation(plugin);
        Object current = api("shop.ShopManager")
                .getMethod("getShop", Location.class, boolean.class)
                .invoke(manager, location, true);
        require(
                current == shop
                        && ((Number) read("getShopId")).longValue() == id
                        && location.equals(read("bukkitLocation"))
                        && Boolean.TRUE.equals(read("isValid"))
                        && "QuickShop-Hikari".equals(read("getInventoryWrapperProvider")),
                "Owner, physical location or inventory provider changed");
        Object inventory = read("getInventory");
        require(
                inventory != null
                        && location.equals(inventoryApi.getMethod("getLocation").invoke(inventory))
                        && Boolean.TRUE.equals(inventoryApi.getMethod("isValid").invoke(inventory)),
                "Missing or redirected Hikari chest inventory");
        return inventory;
    }

    private static String encode(ItemStack stack) {
        return stack == null || stack.getType().isAir()
                ? ""
                : Base64.getEncoder().encodeToString(stack.serializeAsBytes());
    }

    private static ItemStack decode(String value) {
        return ItemStack.deserializeBytes(Base64.getDecoder().decode(value));
    }

    private static List<String> encoded(ItemStack[] contents) {
        return Arrays.stream(contents).map(QuickShopPairProbe::encode).toList();
    }

    private static String digest(byte[] value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
    }

    private ItemStack[] verifyContents(ItemStack[] expected) throws Exception {
        ItemStack[] actual =
                (ItemStack[]) inventoryApi.getMethod("createSnapshot").invoke(wrapper());
        require(encoded(actual).equals(encoded(expected)), "Hikari wrapper changed or differs from physical stock");
        return actual;
    }

    private Object verifySale(ItemStack expected) throws Exception {
        var view = (ItemStack) read("getItem");
        Object projection = read("saveToInfoStorage");
        String projected =
                (String) api("shop.ShopInfoStorage").getMethod("getItem").invoke(projection);
        var cache = new YamlConfiguration();
        cache.loadFromString((String) read("itemSerializeString"));
        require(
                encode(expected).equals(encode(view))
                        && encode(expected).equals(projected)
                        && expected.equals(cache.getItemStack("item")),
                "Cancellable setter, cached template or projected sale diverged");
        return projection;
    }

    private record Image(long id, String settings, String sale, List<String> slots) {}

    private String settings(Object data, Object projection) throws Exception {
        var row = api("database.bean.DataRecord");
        var info = api("shop.ShopInfoStorage");
        require(
                Boolean.FALSE.equals(read("isUnlimited"))
                        && Boolean.FALSE.equals(row.getMethod("isUnlimited").invoke(data))
                        && Integer.valueOf(0)
                                .equals(info.getMethod("getUnlimited").invoke(projection))
                        && row.getMethod("getType")
                                .invoke(data)
                                .equals(info.getMethod("getShopType").invoke(projection)),
                "Hikari shop type or unlimited status changed");
        // Freeze the listing's non-item terms, including permissions and its inventory link.
        var values = new java.util.LinkedHashMap<String, Object>();
        for (String getter : List.of(
                "getCurrency",
                "getType",
                "getPrice",
                "getPermissions",
                "getInventoryWrapper",
                "getInventorySymbolLink",
                "getName",
                "getState",
                "getBenefit")) {
            values.put(getter, row.getMethod(getter).invoke(data));
        }
        for (String getter : List.of(
                "getCurrency",
                "getOwner",
                "getPrice",
                "getInventoryWrapperName",
                "getSymbolLink",
                "isDisableDisplay")) {
            values.put("projection." + getter, info.getMethod(getter).invoke(projection));
        }
        return digest(new Gson().toJson(values).getBytes(StandardCharsets.UTF_8));
    }

    Map<String, Object> inspect(String phase, Object data, ItemStack original, ItemStack[] initial) throws Exception {
        var actual = verifyContents(stock);
        var projection = verifySale(sale);
        var matches = shopApi.getMethod("matches", ItemStack.class);
        for (int index = 0; index < actual.length; index++) {
            if (actual[index] == null || actual[index].getType().isAir()) continue;
            require(
                    (boolean) matches.invoke(shop, actual[index].clone()) == MATCHES.contains(index),
                    "Configured shop matcher disagrees with exact eligible slots at " + index);
        }
        String terms = settings(data, projection);
        Path path = plugin.getDataFolder().toPath().resolve("quickshop-pair-before.bin");
        var gson = new Gson();
        if (phase.equals("prepare")) {
            var image = new Image(id, terms, encode((ItemStack) read("getItem")), encoded(actual));
            var buffer = ByteBuffer.wrap(gson.toJson(image).getBytes(StandardCharsets.UTF_8));
            try (var out = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                while (buffer.hasRemaining()) out.write(buffer);
                out.force(true);
            }
        }
        require(
                Files.isRegularFile(path) && !Files.isSymbolicLink(path) && Files.size(path) <= 131072,
                "Missing or invalid disposable before-image");
        byte[] bytes = Files.readAllBytes(path);
        before = gson.fromJson(new String(bytes, StandardCharsets.UTF_8), Image.class);
        require(
                new Image(id, terms, encode(original), encoded(initial)).equals(before)
                        && Arrays.equals(bytes, gson.toJson(before).getBytes(StandardCharsets.UTF_8)),
                "Persisted shop terms, identity or private before-image drifted");
        return Map.of(
                "before_sha256",
                digest(bytes),
                "sale_sha256",
                digest(sale.serializeAsBytes()),
                "settings_sha256",
                terms,
                "matching_slots",
                MATCHES,
                "model",
                phase.equals("apply") || phase.equals("reopen") ? 2200080 : 0);
    }

    /** One real cancellable MAIN event must reject the template before any stock write. */
    void verifyVeto(ItemStack candidate) throws Exception {
        var type = api("event.settings.type.ShopItemEvent").asSubclass(Event.class);
        var observer = new Listener() {};
        var count = new java.util.concurrent.atomic.AtomicInteger();
        Bukkit.getPluginManager()
                .registerEvent(
                        type,
                        observer,
                        EventPriority.HIGHEST,
                        (listener, event) -> {
                            try {
                                if (type.isInstance(event)
                                        && type.getMethod("shop").invoke(event) == shop
                                        && "MAIN"
                                                .equals(((Enum<?>) type.getMethod("phase")
                                                                .invoke(event))
                                                        .name())) {
                                    ((Cancellable) event).setCancelled(true);
                                    count.incrementAndGet();
                                }
                            } catch (ReflectiveOperationException failure) {
                                throw new EventException(failure);
                            }
                        },
                        plugin);
        try {
            shopApi.getMethod("setItem", ItemStack.class).invoke(shop, candidate.clone());
        } finally {
            HandlerList.unregisterAll(observer);
        }
        require(count.get() == 1, "Did not observe exactly one cancelled Hikari sale change");
        verifySale(sale);
        verifyContents(stock);
    }

    /** Only the two preflighted matching slots may move, using Hikari's own iterator. */
    CompletableFuture<?> change(ItemStack modeled, boolean rollback) throws Exception {
        require(before != null, "No verified before-image");
        var target = rollback ? decode(before.sale()) : modeled;
        require(!encode(sale).equals(encode(target)), "Unexpected repeated template transition");
        verifyContents(stock);
        verifySale(sale);
        shopApi.getMethod("setItem", ItemStack.class).invoke(shop, target.clone());
        verifySale(target);
        verifyContents(stock);
        var cursor = (Iterator<?>) inventoryApi.getMethod("iterator").invoke(wrapper());
        var set = api("inventory.InventoryWrapperIterator").getMethod("setCurrent", ItemStack.class);
        var expected = stock.clone();
        for (int index = 0; index < stock.length; index++) {
            require(
                    cursor.hasNext() && encode((ItemStack) cursor.next()).equals(encode(stock[index])),
                    "Wrapper contents changed at " + index);
            if (!MATCHES.contains(index)) continue;
            var replacement = rollback ? decode(before.slots().get(index)) : target.clone();
            if (!rollback) replacement.setAmount(stock[index].getAmount());
            require(replacement.getAmount() == stock[index].getAmount(), "Stock quantity changed during preparation");
            set.invoke(cursor, replacement.clone());
            expected[index] = replacement;
            verifyContents(expected);
        }
        require(!cursor.hasNext(), "Unexpected additional inventory slots");
        verifySale(target);
        return (CompletableFuture<?>) shopApi.getMethod("update").invoke(shop);
    }
}
