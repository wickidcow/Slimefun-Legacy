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
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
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
        require(Bukkit.getOnlinePlayers().isEmpty(), "Paired changes require an empty server");
        requireFixture(flag, hikari);
    }

    private static void requireFixture(Path flag, org.bukkit.plugin.Plugin hikari)
            throws Exception {
        require(
                Bukkit.isPrimaryThread()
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

    static void requireRecoveryFixture(ResourcePackDoctorProbe plugin) throws Exception {
        requireIsolation(plugin);
        Path folder = plugin.getDataFolder().toPath();
        Path flag = folder.resolve("disposable-recovery.enabled");
        require(
                Files.isRegularFile(flag)
                        && !Files.isSymbolicLink(flag)
                        && Files.readString(flag).equals("one-partial-write-v1\n")
                        && Files.notExists(folder.resolve("disposable-trade.enabled")),
                "Partial writes require the isolated offline recovery fixture");
    }

    static org.bukkit.entity.Player tradePlayer(ResourcePackDoctorProbe plugin) throws Exception {
        Path folder = plugin.getDataFolder().toPath();
        var hikari = Bukkit.getPluginManager().getPlugin("QuickShop-Hikari");
        requireFixture(folder.resolve("disposable-pair.enabled"), hikari);
        Path flag = folder.resolve("disposable-trade.enabled");
        String name = "SFLShopBot";
        var player = Bukkit.getPlayerExact(name);
        var uuid = java.util.UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
        var settings = new YamlConfiguration();
        settings.load(hikari.getDataFolder().toPath().resolve("config.yml").toFile());
        require(
                Files.isRegularFile(flag)
                        && !Files.isSymbolicLink(flag)
                        && Files.readString(flag).equals("loopback-commerce-v1\n")
                        && !Bukkit.getOnlineMode()
                        && Bukkit.getOnlinePlayers().size() == 1
                        && player != null
                        && player.isOnline()
                        && player.getUniqueId().equals(uuid)
                        && player.getAddress() != null
                        && player.getAddress().getAddress().isLoopbackAddress()
                        && !player.isOp()
                        && !player.hasPermission("rpdoctorprobe.run")
                        && "basic".equals(settings.getString("shop-tax.type"))
                        && settings.getDouble("shop-tax.basic.rate", Double.NaN) == 0.0
                        && "".equals(settings.getString("shop-tax.account")),
                "Connected trade requires the non-op loopback client and isolated zero-tax economy");
        return player;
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
        return inspectState(phase, data, original, initial, verifyContents(stock));
    }

    // Connected trades must never grant access to the paired mutation or rollback paths.
    Map<String, Object> inspectState(String phase, Object data, ItemStack original, ItemStack[] initial, ItemStack[] actual)
            throws Exception {
        var projection = verifySale(sale);
        boolean partial = phase.equals("partial") || phase.equals("mixed");
        var eligible = partial ? List.of(0) : MATCHES;
        var matches = shopApi.getMethod("matches", ItemStack.class);
        for (int index = 0; index < actual.length; index++) {
            if (actual[index] == null || actual[index].getType().isAir()) continue;
            require(
                    (boolean) matches.invoke(shop, actual[index].clone()) == eligible.contains(index),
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
                eligible,
                "model",
                partial || phase.equals("apply") || phase.equals("reopen") ? 2200080 : 0);
    }

    private static final class Counterparty implements InventoryHolder {
        private final Inventory inventory = Bukkit.createInventory(this, 27);

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static int matchingAmount(ItemStack[] contents) {
        return MATCHES.stream()
                .map(index -> contents[index])
                .filter(stack -> stack != null && !stack.getType().isAir())
                .mapToInt(ItemStack::getAmount)
                .sum();
    }

    /**
     * Exercise Hikari's inventory transaction after a clean reopen. The detached counterparty
     * is an inventory, not a connected player. This never executes economy settlement.
     */
    Map<String, List<Integer>> transfer() throws Exception {
        requireIsolation(plugin);
        boolean selling = (boolean) read("isSelling");
        require(selling != (boolean) read("isBuying"), "Ambiguous listing direction");
        var chest = wrapper();
        var inventory = new Counterparty().getInventory();
        if (!selling) {
            for (int index = 0; index < stock.length; index++) {
                if (stock[index] != null) inventory.setItem(index, stock[index].clone());
            }
        }
        var other = Class.forName("com.ghostchu.quickshop.shop.inventory.BukkitInventoryWrapper", true, loader)
                .getConstructor(Inventory.class)
                .newInstance(inventory);
        var initial = selling ? new ItemStack[27] : stock;
        require(encoded(inventory.getContents()).equals(encoded(initial)), "Wrong counterparty stock");
        int shopBefore = matchingAmount(verifyContents(stock));
        int otherBefore = matchingAmount(inventory.getContents());

        // Cross both matching stacks, skipping the same-material ID and PDC-type controls.
        int amount = stock[0].getAmount() + 1;
        var outgoing = stock.clone();
        outgoing[0] = null;
        outgoing[18] = stock[18].clone();
        outgoing[18].setAmount(stock[18].getAmount() - 1);
        var incoming = initial.clone();
        incoming[0] = sale.clone();
        incoming[0].setAmount(amount + (selling ? 0 : stock[0].getAmount()));

        var from = selling ? chest : other;
        var to = selling ? other : chest;
        var api = api("shop.InventoryTransaction");
        var transaction = Class.forName("com.ghostchu.quickshop.shop.SimpleInventoryTransaction", true, loader)
                .getConstructor(inventoryApi, inventoryApi, ItemStack.class, int.class)
                .newInstance(from, to, ((ItemStack) read("getItem")).clone(), amount);
        require(
                api.getMethod("getFrom").invoke(transaction) == from
                        && api.getMethod("getTo").invoke(transaction) == to
                        && (int) api.getMethod("getAmount").invoke(transaction) == amount
                        && encode(sale).equals(encode((ItemStack) api.getMethod("getItem").invoke(transaction))),
                "Hikari redirected the inventory transaction");
        require((boolean) api.getMethod("failSafeCommit").invoke(transaction), "Hikari rejected the inventory transfer");
        int shopAfter;
        int otherAfter;
        try {
            shopAfter = matchingAmount(verifyContents(selling ? outgoing : incoming));
            var observed = inventory.getContents();
            require(encoded(observed).equals(encoded(selling ? incoming : outgoing)), "Counterparty transfer mismatch");
            otherAfter = matchingAmount(observed);
            require(
                    shopAfter - shopBefore == (selling ? -amount : amount)
                            && shopBefore + otherBefore == shopAfter + otherAfter,
                    "Hikari inventory transfer lost or duplicated items");
            verifySale(sale);
        } finally {
            api.getMethod("rollback", boolean.class).invoke(transaction, true);
        }
        var restored = verifyContents(stock);
        var returned = inventory.getContents();
        require(encoded(returned).equals(encoded(initial)), "Counterparty rollback changed stock");
        verifySale(sale);
        return Map.of(
                "shop", List.of(shopBefore, shopAfter, matchingAmount(restored)),
                "counterparty", List.of(otherBefore, otherAfter, matchingAmount(returned)));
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

    /** The partial-write fixture changes and restores only the first stack. Always validate all 27 slots. */
    CompletableFuture<?> change(ItemStack modeled, String action) throws Exception {
        require(before != null, "No verified before-image");
        boolean rollback = switch (action) {
            case "quickshop-pair-apply", "quickshop-pair-partial" -> false;
            case "quickshop-pair-rollback", "quickshop-pair-recover" -> true;
            default -> throw new IllegalArgumentException("Unrecognized paired change");
        };
        boolean partial = action.equals("quickshop-pair-partial") || action.equals("quickshop-pair-recover");
        if (partial) requireRecoveryFixture(plugin);
        var targets = partial ? List.of(0) : MATCHES;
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
            if (!targets.contains(index)) continue;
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
