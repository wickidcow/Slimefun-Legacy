package local.refresh;

import static local.refresh.ListingPolicy.*;

import com.ghostchu.quickshop.QuickShop;
import com.ghostchu.quickshop.api.QuickShopAPI;
import com.ghostchu.quickshop.api.database.bean.DataRecord;
import com.ghostchu.quickshop.api.obj.QUser;
import com.ghostchu.quickshop.api.serialize.BlockPos;
import com.ghostchu.quickshop.shop.ContainerShop;
import com.ghostchu.quickshop.shop.inventory.BukkitInventoryWrapperManager;
import com.google.gson.Gson;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Location;
import org.bukkit.block.Chest;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Immutable comparisons include the entire inventory, not only the sale slots. */
record ShopImage(long shop, String link, String settings, String listing, List<String> contents) {
    static final Gson JSON = new Gson();

    record Plan(ShopImage before, ShopImage after, String id, String action, int slots) {}

    static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    static String encode(ItemStack item) {
        return item == null || item.getType().isAir() ? "" : Base64.getEncoder().encodeToString(bytes(item));
    }

    static ItemStack decode(String stack) {
        check(!stack.isEmpty() && stack.length() <= 350000, "ENCODING");
        return ItemStack.deserializeBytes(Base64.getDecoder().decode(stack));
    }

    private static String person(QUser user) {
        return user == null ? null : Objects.requireNonNull(user.serialize());
    }

    // Hikari 6.3.0.5 maps a null pre-state field to ACTIVE_STATE. ShopLoader ignores
    // empty YAML sections and ShopExtraHolder writes the version marker on the next save.
    // Never parse or normalize arbitrary legacy YAML or unknown state identifiers.
    private static String extras(String data) {
        return "".equals(data) || "QuickShop-Hikari: {}\n".equals(data)
                ? "{\"quickshop:json.extra.version\":\"1\"}"
                : data;
    }

    static String settings(DataRecord record) {
        return JSON.toJson(Arrays.asList(
                person(record.getOwner()),
                record.getType(),
                record.isUnlimited(),
                record.getState() == null ? "active" : record.getState(),
                record.getName(),
                record.getCurrency(),
                record.getPrice(),
                person(record.getTaxAccount()),
                record.getInventorySymbolLink(),
                record.getInventoryWrapper(),
                record.getPermissions(),
                record.getBenefit(),
                extras(record.getExtra()),
                record.isHologram()));
    }

    static Inventory chest(ContainerShop owner) {
        Location loc = owner.bukkitLocation().clone();
        check(
                owner.getShopId() > 0
                        && loc.isWorldLoaded()
                        && owner.isLoaded()
                        && loc.getWorld().isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4),
                "UNLOADED");
        var api = QuickShopAPI.getInstance();
        check(
                api instanceof QuickShop engine
                        && engine.getInventoryWrapperManager().getClass() == BukkitInventoryWrapperManager.class
                        && engine.getInventoryWrapperRegistry().get("QuickShop-Hikari")
                                == engine.getInventoryWrapperManager()
                        && !loc.getWorld().getName().contains(";"),
                "PROVIDER");
        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
        check(
                !blocks.isInventoryMutationBlocked(loc)
                        && blocks.getBlockDataFromCache(loc) == null
                        && blocks.getUniversalBlockDataFromCache(loc).isEmpty(),
                "SLIMEFUN_BLOCK");
        check(
                "QuickShop-Hikari".equals(owner.getInventoryWrapperProvider())
                        && new BlockPos(loc).serialize().equals(owner.saveToSymbolLink()),
                "PROVIDER");
        check(
                QuickShopAPI.getInstance().getShopManager().getShop(loc, true) == owner
                        && !owner.isFrozen()
                        && "active".equals(owner.shopState().identifier())
                        && ((owner.shopType().id() == 0 && owner.isSelling() && !owner.isBuying())
                                || (owner.shopType().id() == 1 && owner.isBuying() && !owner.isSelling())),
                "STATE");
        check(
                loc.getBlock().getBlockData() instanceof org.bukkit.block.data.type.Chest type
                        && type.getType() == org.bukkit.block.data.type.Chest.Type.SINGLE
                        && loc.getBlock().getState(false) instanceof Chest,
                "NOT_SINGLE_CHEST");
        Chest block = (Chest) loc.getBlock().getState(false);
        check(block.getLootTable() == null && owner.isValid(), "UNREADY");
        var physical = block.getBlockInventory();
        check(physical.getSize() == 27 && physical.getViewers().isEmpty(), "BUSY");
        return physical;
    }

    static ShopImage read(ContainerShop owner) throws Exception {
        var inv = chest(owner);
        var item = detached(owner.getItem());
        check(item.getAmount() == owner.getShopStackingAmount(), "BUNDLE");
        var yaml = owner.itemSerializeString();
        check(yaml != null && yaml.length() <= 1048576, "CACHE");
        var cache = new YamlConfiguration();
        cache.loadFromString(yaml);
        check(cache.getKeys(false).equals(Set.of("item")) && same(item, detached(cache.getItemStack("item"))), "CACHE");
        var record = owner.createDataRecord();
        check(
                same(decode(record.getEncoded()), item)
                        && same(decode(record.getItem()), item)
                        && owner.matches(item.clone()),
                "PROJECTION");
        var slots = Arrays.stream(inv.getContents()).map(ShopImage::encode).toList();
        check(slots.stream().mapToInt(String::length).sum() <= 1048576, "SIZE");
        return new ShopImage(owner.getShopId(), owner.saveToSymbolLink(), settings(record), encode(item), slots);
    }

    static Plan plan(ContainerShop owner, ListingPolicy.Result result) throws Exception {
        check(!owner.isDirty(), "DIRTY");
        ShopImage before = read(owner);
        var listing = decode(before.listing);
        var current = inspect(listing);
        check(current.id().equals(result.id()) && current.status().equals(result.status()), "CHANGED");
        check(current.status().equals("CURRENT") || current.replacement() != null, "NOT_ELIGIBLE");
        var target = current.replacement() == null ? listing : current.replacement();
        var slots = new ArrayList<>(before.contents);
        int count = 0;
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i).isEmpty()) continue;
            var stock = decode(slots.get(i));
            check(encode(stock).equals(slots.get(i)), "UNSTABLE_STOCK");
            if (!current.id().equals(id(stock))) {
                check(!owner.matches(stock.clone()), "FOREIGN_MATCH");
                continue;
            }
            check(stock.getAmount() <= stock.getMaxStackSize(), "OVERSTACK");
            var converted = inspect(stock);
            if (converted.replacement() == null) {
                check(
                        "CURRENT".equals(converted.status()) && same(stock, target.asQuantity(stock.getAmount())),
                        "STOCK_CONFLICT");
            } else {
                check(!owner.isUnlimited(), "UNLIMITED_WITH_STOCK");
                check(same(converted.replacement(), target.asQuantity(stock.getAmount())), "STOCK_CONFLICT");
                slots.set(i, encode(converted.replacement()));
                count++;
            }
        }
        var matcher = QuickShopAPI.getInstance().getItemMatcher();
        for (var slot : slots) {
            if (slot.isEmpty()) continue;
            var stack = decode(slot);
            boolean matching = current.id().equals(id(stack));
            check(
                    matcher.matches(target.asQuantity(1), stack.asQuantity(1)) == matching
                            && matcher.matches(target.clone(), stack.clone()) == matching,
                    "PROPOSED_MATCHER");
        }
        var after = new ShopImage(before.shop, before.link, before.settings, encode(target), List.copyOf(slots));
        return new Plan(
                before, after, current.id(), current.replacement() == null ? "STOCK_ONLY" : current.status(), count);
    }

    static CompletableFuture<DataRecord> persisted(ContainerShop owner) {
        var db = QuickShopAPI.getInstance().getDatabaseHelper();
        long id = owner.getShopId();
        Location loc = owner.bukkitLocation().clone();
        return db.locateShopId(loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ())
                .thenCompose(actual -> {
                    check(actual != null && actual == id, "LOCATION");
                    return db.locateShopDataId(id);
                })
                .thenCompose(key -> {
                    check(key != null && key > 0, "ROW");
                    return db.getDataRecord(key);
                });
    }

    void verifyRow(DataRecord row, boolean both) {
        check(row != null && settings.equals(settings(row)), "DB_SETTINGS");
        check(same(decode(row.getEncoded()), decode(listing)), "DB_ITEM");
        if (both) check(same(decode(row.getItem()), decode(listing)), "DB_FALLBACK");
    }

    String fingerprint() {
        return hash(JSON.toJson(this).getBytes(StandardCharsets.UTF_8));
    }

    void verifyAfter(ContainerShop owner) throws Exception {
        check(equals(read(owner)) && !owner.isDirty(), "RAM_VERIFY");
        check("CURRENT".equals(inspect(owner.getItem()).status()), "TEMPLATE_CHANGED");
        var listingId = id(owner.getItem());
        for (var encoded : contents) {
            if (!encoded.isEmpty()) {
                var stock = decode(encoded);
                check(owner.matches(stock.clone()) == listingId.equals(id(stock)), "MATCHER");
            }
        }
    }

    static void apply(ContainerShop owner, Plan planned) throws Exception {
        var before = planned.before();
        var after = planned.after();
        check(planned.equals(plan(owner, inspect(owner.getItem()))), "STALE");
        if (!before.listing.equals(after.listing)) owner.setItem(decode(after.listing));
        var interim = new ShopImage(before.shop, before.link, before.settings, after.listing, before.contents);
        check(interim.equals(read(owner)), "VETO_OR_CHANGE");
        Inventory inventory = chest(owner);
        for (int slot = 0; slot < after.contents.size(); slot++) {
            if (!before.contents.get(slot).equals(after.contents.get(slot))) {
                check(encode(inventory.getItem(slot)).equals(before.contents.get(slot)), "SLOT_CHANGED");
                inventory.setItem(slot, decode(after.contents.get(slot)));
            }
        }
        check(after.equals(read(owner)), "WRITE_VERIFY");
    }
}
