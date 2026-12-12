package io.github.wickidcow.validation;

import static io.github.wickidcow.validation.ResourcePackDoctorProbe.require;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Disposable Paper fixture. Caller verifies isolation, pinned plugins, bot UUID, listing and SQL row. */
final class QuickShopTradeProbe {
    private static final int QUANTITY = 24;
    private static final int REJECTED = 8;
    private static final UUID OWNER = UUID.fromString("11111111-2222-3333-4444-555555555555");

    private final ResourcePackDoctorProbe plugin;
    private final ClassLoader loader;
    private final Player player;
    private final Object manager, shop, owner, customer, economy;
    private final Class<?> shopApi, managerApi, userApi, economyApi, wrapperApi;
    private final Location location;
    private final ItemStack sale;
    private final ItemStack[] stock;
    private final boolean shopBuys;
    private final Class<?> meowApi;
    private final long price;

    private QuickShopTradeProbe(ResourcePackDoctorProbe plugin, Player player, ClassLoader loader,
            Object manager, Object shop, ItemStack sale, ItemStack[] stock) throws Exception {
        this.plugin = plugin;
        this.loader = loader;
        this.player = player;
        this.manager = manager;
        this.shop = shop;
        this.sale = sale;
        this.stock = stock;
        shopApi = api("shop.Shop");
        managerApi = api("shop.ShopManager");
        userApi = api("obj.QUser");
        economyApi = api("economy.EconomyProvider");
        wrapperApi = api("inventory.InventoryWrapper");
        owner = read("getOwner");
        customer = implementation("obj.QUserImpl").getMethod("createFullFilled", Player.class).invoke(null, player);
        location = (Location) read("bukkitLocation");
        shopBuys = (boolean) read("isBuying");
        price = cents(BigDecimal.valueOf((double) read("getPrice")));
        require(Bukkit.isPrimaryThread() && player.isOnline() && !player.isOp()
                        && player.getName().equals("SFLShopBot") && Bukkit.getOnlinePlayers().size() == 1
                        && player.getGameMode() == GameMode.SURVIVAL && player.getWorld() == location.getWorld()
                        && OWNER.equals(uuid(owner)) && Bukkit.getPlayer(OWNER) == null
                        && price == (shopBuys ? 1475 : 2725) && sale.getAmount() == 1
                        && shopBuys != (boolean) read("isSelling") && !(boolean) read("isUnlimited")
                        && read("getCurrency") == null && stock[0].getAmount() == 23 && stock[18].getAmount() == 5,
                "Unexpected connected Hikari fixture");
        var service = api("QuickShopAPI");
        var instance = service.getMethod("getInstance").invoke(null);
        var economies = service.getMethod("getEconomyManager").invoke(instance);
        economy = api("economy.EconomyManager").getMethod("provider").invoke(economies);
        boolean ci = "26.4".equals(Bukkit.getMinecraftVersion());
        String provider = ci ? "MeowEco" : "banco";
        require(economy != null && (boolean) economyApi.getMethod("valid").invoke(economy)
                        && "BuiltIn-VaultUnlocked".equals(economyApi.getMethod("name").invoke(economy))
                        && provider.equals(economyApi.getMethod("providerName").invoke(economy)),
                "Expected Hikari's active " + provider + " provider through VaultUnlocked");
        if (ci) {
            var meow = Bukkit.getPluginManager().getPlugin("MeowEco");
            require(meow != null && meow.isEnabled(), "Missing MeowEco plugin");
            meowApi = Class.forName("com.xiaoyiluck.meoweco.api.MeowEcoAPI", true, meow.getClass().getClassLoader());
        } else {
            meowApi = null;
        }
    }

    private Class<?> implementation(String name) throws Exception {
        return Class.forName("com.ghostchu.quickshop." + name, true, loader);
    }

    private Class<?> api(String name) throws Exception {
        return implementation("api." + name);
    }

    private Object read(String name) throws Exception {
        return shopApi.getMethod(name).invoke(shop);
    }

    private UUID uuid(Object user) throws Exception {
        return (UUID) userApi.getMethod("getUniqueId").invoke(user);
    }

    private static long cents(BigDecimal amount) {
        return amount.movePointRight(2).longValueExact();
    }

    private long balance(Object user) throws Exception {
        long amount = cents((BigDecimal) economyApi.getMethod("balance", userApi, String.class, String.class)
                .invoke(economy, user, location.getWorld().getName(), null));
        if (meowApi != null) {
            // Read both accounts directly through MeowEco as well as Hikari's VaultUnlocked bridge.
            var ledger = meowApi.getMethod("get").invoke(null);
            require(ledger != null, "Missing MeowEco public economy service");
            double coins = (double) meowApi.getMethod("getBalance", UUID.class, String.class)
                    .invoke(ledger, uuid(user), "coins");
            require(cents(BigDecimal.valueOf(coins)) == amount, "MeowEco and Hikari balances disagree");
        }
        return amount;
    }

    private void accounts(boolean seed) throws Exception {
        var bridge = implementation("economy.provider.VaultUnlockedProvider").getMethod("economy").invoke(economy);
        var vault = Class.forName("net.milkbowl.vault2.economy.Economy", true, loader);
        var exists = vault.getMethod("hasAccount", UUID.class);
        require(Bukkit.getServicesManager().load(vault) == bridge
                        && (boolean) exists.invoke(bridge, player.getUniqueId()), "Missing VaultUnlocked player account");
        if (seed && !(boolean) exists.invoke(bridge, OWNER)) {
            require((boolean) vault.getMethod("createAccount", UUID.class, String.class)
                    .invoke(bridge, OWNER, "DoctorSynthetic"), "Could not create offline shop owner");
        }
        require((boolean) exists.invoke(bridge, OWNER), "Missing offline shop owner");
    }

    /** Seed once before forking. Both forks start with identical native player slots and account balances. */
    static Map<String, Long> seed(ResourcePackDoctorProbe plugin, Player player, ClassLoader loader,
            Object manager, Object shop, ItemStack sale, ItemStack[] stock) throws Exception {
        var probe = new QuickShopTradeProbe(plugin, player, loader, manager, shop, sale, stock);
        probe.accounts(true);
        require(!sale.getItemMeta().hasCustomModelData() && !player.hasPlayedBefore()
                        && player.getEnderChest().isEmpty() && probe.balance(probe.owner) == 0
                        && probe.balance(probe.customer) == 0, "Expected fresh empty trade accounts");
        // The disposable bot may have received a first-join guide.
        var inventory = player.getInventory();
        inventory.setContents(probe.playerStock(false));
        if (probe.shopBuys || probe.meowApi != null) {
            require((boolean) probe.economyApi.getMethod("deposit", probe.userApi, String.class,
                            String.class, BigDecimal.class)
                    .invoke(probe.economy, probe.shopBuys ? probe.owner : probe.customer,
                            probe.location.getWorld().getName(), null,
                            BigDecimal.valueOf(probe.price * 36, 2)), "Could not fund the buying account");
        } else {
            // Banco counts physical emerald blocks as nine units each. Fund 36 items (981 units).
            inventory.setItem(30, new ItemStack(Material.EMERALD_BLOCK, 64));
            inventory.setItem(31, new ItemStack(Material.EMERALD_BLOCK, 45));
        }
        return probe.snapshot(false);
    }

    static ItemStack[] afterStock(ItemStack[] stock, boolean shopBuys) {
        var expected = stock.clone();
        if (shopBuys) {
            expected[0] = stock[0].asQuantity(stock[0].getAmount() + QUANTITY);
        } else {
            expected[0] = null;
            expected[18] = stock[18].asQuantity(4);
        }
        return expected;
    }

    private ItemStack[] playerStock(boolean settled) {
        var result = new ItemStack[player.getInventory().getSize()];
        result[8] = stock[8].clone();
        result[13] = stock[13].clone();
        if (shopBuys) {
            // Both item variants exist in the same bot inventory throughout both runs.
            var old = sale.clone();
            var meta = old.getItemMeta();
            meta.setCustomModelDataComponent(null);
            old.setItemMeta(meta);
            var modeled = plugin.modeled(old, List.of(2200080F), false);
            result[0] = old.asQuantity(23);
            result[18] = old.asQuantity(5);
            result[3] = modeled.asQuantity(23);
            result[21] = modeled.asQuantity(5);
            if (settled) {
                int first = sale.getItemMeta().hasCustomModelData() ? 3 : 0;
                result[first] = null;
                result[first + 18] = sale.asQuantity(4);
            }
        } else if (settled) {
            result[0] = sale.asQuantity(QUANTITY);
        }
        return result;
    }

    private static byte[] bytes(ItemStack item) {
        return item == null || item.getType().isAir() ? new byte[0] : item.serializeAsBytes();
    }

    private record Totals(long matching, long controls, long wallet) {}

    private Totals checkSlots(ItemStack[] actual, ItemStack[] expected, boolean bot) throws Exception {
        require(actual.length == expected.length, "Trade inventory size changed");
        long matching = 0, controls = 0, wallet = 0;
        var matches = shopApi.getMethod("matches", ItemStack.class);
        for (int i = 0; i < actual.length; i++) {
            var stack = actual[i];
            if (bot && meowApi == null && expected[i] == null && stack != null
                    && (stack.getType() == Material.EMERALD || stack.getType() == Material.EMERALD_BLOCK)) {
                require(i < 36 && !stack.hasItemMeta(), "Unexpected Banco tender");
                wallet += stack.getAmount() * (stack.getType() == Material.EMERALD ? 100L : 900L);
                continue;
            }
            require(Arrays.equals(bytes(stack), bytes(expected[i])), "Trade changed " + (bot ? "bot" : "shop") + " slot " + i);
            if (expected[i] == null) continue;
            boolean eligible = (boolean) matches.invoke(shop, stack.clone());
            require(eligible == stack.isSimilar(sale), "Matcher disagrees with exact item identity");
            if (eligible) matching += stack.getAmount();
            else controls += stack.getAmount();
        }
        return new Totals(matching, controls, wallet);
    }

    private Map<String, Long> snapshot(boolean settled) throws Exception {
        require(player.isOnline() && player.getEnderChest().isEmpty()
                        && Arrays.equals(bytes((ItemStack) read("getItem")), bytes(sale))
                        && managerApi.getMethod("getShop", Location.class, boolean.class)
                                .invoke(manager, location, true) == shop,
                "Missing player, redirected shop or changed sale");
        var expected = settled ? afterStock(stock, shopBuys) : stock;
        var physical = ((Chest) location.getBlock().getState()).getBlockInventory();
        var chest = checkSlots(physical.getContents(), expected, false);
        var wrapper = (ItemStack[]) wrapperApi.getMethod("createSnapshot").invoke(read("getInventory"));
        require(chest.equals(checkSlots(wrapper, expected, false)), "Trade wrapper changed");
        var bot = checkSlots(player.getInventory().getContents(), playerStock(settled), true);
        long playerMoney = balance(customer), ownerMoney = balance(owner);
        long payment = settled ? price * QUANTITY : 0;
        long funding = price * 36;
        require((meowApi == null ? playerMoney == bot.wallet() : bot.wallet() == 0)
                        && playerMoney == (shopBuys ? payment : funding - payment)
                        && ownerMoney == (shopBuys ? funding - payment : payment),
                "Unexpected player or offline owner balance");
        // With the tax account disabled, the measured sink is the loss from both seeded balances.
        return Map.of("player_balance", playerMoney, "owner_balance", ownerMoney,
                "fee_counter", funding - playerMoney - ownerMoney, "stock", chest.matching(),
                "player_items", bot.matching(), "other_stock", chest.controls(), "other_player_items", bot.controls());
    }

    static Map<String, Map<String, Long>> trade(ResourcePackDoctorProbe plugin, Player player, ClassLoader loader,
            Object manager, Object shop, ItemStack sale, ItemStack[] stock, boolean restart) throws Exception {
        var probe = new QuickShopTradeProbe(plugin, player, loader, manager, shop, sale, stock);
        probe.accounts(false);
        var before = probe.snapshot(restart);
        var slots = Arrays.stream(player.getInventory().getContents()).map(QuickShopTradeProbe::bytes).toArray(byte[][]::new);
        probe.execute(restart);
        var after = probe.snapshot(true);
        if (restart) {
            require(before.equals(after) && Arrays.deepEquals(slots,
                    Arrays.stream(player.getInventory().getContents()).map(QuickShopTradeProbe::bytes).toArray(byte[][]::new)),
                    "Rejected nonmatch changed player slots or balances");
            return Map.of("restart", before, "nonmatch_after", after);
        }
        return Map.of("before", before, "after", after);
    }

    /** Same synchronous ShopManager entry and non-bypassed SimpleInfo as the pinned trade GUI. */
    private void execute(boolean reject) throws Exception {
        int count = reject ? REJECTED : QUANTITY;
        var inventory = implementation("shop.inventory.BukkitInventoryWrapper")
                .getConstructor(Inventory.class).newInstance(player.getInventory());
        var service = managerApi.getMethod("tradeService").invoke(manager);
        var preview = api("shop.trading.TradeService")
                .getMethod(shopBuys ? "previewSellToShop" : "previewBuyFromShop", shopApi, userApi, wrapperApi, int.class)
                .invoke(service, shop, customer, inventory, count);
        var result = api("shop.trading.TradePreview");
        require((boolean) result.getMethod("allowed").invoke(preview) != reject
                        && (int) result.getMethod("allowedAmount").invoke(preview) == (reject ? 4 : count)
                        && (!reject || (shopBuys ? "ITEM_NOT_ENOUGH" : "STOCK_TOO_LOW")
                                .equals(((Enum<?>) result.getMethod("limitingReason").invoke(preview)).name())),
                "Unexpected Hikari preview for exact stock versus nonmatches");
        var action = api("shop.ShopAction");
        var direction = action.getField(shopBuys ? "PURCHASE_SELL" : "PURCHASE_BUY").get(null);
        var info = implementation("shop.SimpleInfo")
                .getConstructor(Location.class, action, ItemStack.class, Block.class, shopApi, boolean.class)
                .newInstance(location, direction, null, null, shop, false);
        var observer = new Listener() {};
        var purchase = api("event.economy.ShopPurchaseEvent").asSubclass(Event.class);
        var transaction = api("event.economy.EconomyTransactionEvent").asSubclass(Event.class);
        var success = api("event.economy.ShopSuccessPurchaseEvent").asSubclass(Event.class);
        var events = new ArrayList<Event>();
        try {
            for (var type : List.of(purchase, transaction, success)) {
                Bukkit.getPluginManager().registerEvent(type, observer, EventPriority.MONITOR, (listener, event) -> {
                    if (type.isInstance(event) && Bukkit.isPrimaryThread()) events.add(event);
                }, plugin);
            }
            boolean committed = (boolean) managerApi
                    .getMethod(shopBuys ? "actionBuying" : "actionSelling", Player.class, wrapperApi, economyApi,
                            api("shop.Info"), shopApi, int.class)
                    .invoke(manager, player, inventory, economy, info, shop, count);
            require(committed != reject, "Unexpected Hikari trade result");
        } finally {
            HandlerList.unregisterAll(observer);
        }
        require(events.size() == (reject ? 2 : 3) && purchase.isInstance(events.get(0))
                        && transaction.isInstance(events.get(1))
                        && !(boolean) purchase.getMethod("isCancelled").invoke(events.get(0))
                        && (reject || success.isInstance(events.get(2))
                                && (double) success.getMethod("getTax").invoke(events.get(2)) == 0),
                "Missing or unexpected Hikari purchase, economy or success event");
        var transfer = transaction.getMethod("getTransaction").invoke(events.get(1));
        var money = api("economy.transaction.EconomyTransaction");
        require(uuid(money.getMethod("from").invoke(transfer)).equals(shopBuys ? OWNER : player.getUniqueId())
                        && uuid(money.getMethod("to").invoke(transfer)).equals(shopBuys ? player.getUniqueId() : OWNER)
                        && cents((BigDecimal) money.getMethod("amount").invoke(transfer)) == price * count
                        && cents((BigDecimal) money.getMethod("fromTax").invoke(transfer)) == 0
                        && cents((BigDecimal) money.getMethod("toTax").invoke(transfer)) == 0
                        && money.getMethod("taxer").invoke(transfer) == null,
                "Wrong payment direction, amount or tax");
        for (var event : events) {
            if (transaction.isInstance(event)) continue;
            var type = event.getClass();
            var total = type.getMethod(purchase.isInstance(event) ? "getTotal" : "getBalanceWithoutTax");
            require(type.getMethod("getShop").invoke(event) == shop
                            && type.getMethod("getPurchaserInventory").invoke(event) == inventory
                            && player.getUniqueId().equals(uuid(type.getMethod("getPurchaser").invoke(event)))
                            && (int) type.getMethod("getAmount").invoke(event) == count
                            && cents(BigDecimal.valueOf((double) total.invoke(event))) == price * count,
                    "Trade event does not identify the expected shop, player, amount and total");
        }
    }
}
