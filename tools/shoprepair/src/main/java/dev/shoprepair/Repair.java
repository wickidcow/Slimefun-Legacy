package dev.shoprepair;

import com.ghostchu.quickshop.api.QuickShopAPI;
import com.ghostchu.quickshop.api.shop.Shop;
import com.google.gson.Gson;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import org.bukkit.*;
import org.bukkit.block.Chest;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.*;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;

public final class Repair extends JavaPlugin {
    static final NamespacedKey KEY = NamespacedKey.fromString("slimefun:slimefun_item");
    static final Gson JSON = new Gson();
    // Match published historical display variants, never a shop, server, owner or location.
    private static final Gson DISPLAY_JSON =
            new com.google.gson.GsonBuilder().disableHtmlEscaping().create();
    final Map<String, Set<String>> history = new HashMap<>();
    final List<String> manual = new ArrayList<>();
    int knownText;
    boolean includesText;

    @Override
    public void onEnable() {
        try (var source =
                new BufferedReader(
                        new InputStreamReader(
                                Objects.requireNonNull(getResource("legacy-v84.tsv")),
                                java.nio.charset.StandardCharsets.UTF_8))) {
            for (String line : source.lines().toList()) {
                var fields = line.split("\t");
                check(
                        fields.length == 2
                                && fields[0].matches("[A-Z0-9_]+")
                                && fields[1].matches("[a-f0-9]{64}"),
                        "Invalid legacy rule");
                check(
                        history.computeIfAbsent(fields[0], k -> new HashSet<>()).add(fields[1]),
                        "Duplicate legacy rule");
            }
            check(
                    history.size() == 66
                            && history.values().stream().mapToInt(Set::size).sum() == 68,
                    "Incomplete legacy rules");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static String displayDigest(String key, String before, String after) {
        try {
            String transition = key + "\n" + before + "\n" + after;
            return HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            transition.getBytes(
                                                    java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    boolean localScan() {
        return mode.equals("scan") || mode.equals("autofix");
    }

    boolean stopping;
    int total;
    int runeCount;
    final Map<Long, String> planned = new HashMap<>();
    final Set<String> runeIds =
            Set.of(
                    "ANCIENT_RUNE_RAINBOW",
                    "ANCIENT_RUNE_AIR",
                    "ANCIENT_RUNE_ENCHANTMENT",
                    "BLANK_RUNE",
                    "ANCIENT_RUNE_LIGHTNING",
                    "ANCIENT_RUNE_VILLAGERS",
                    "ANCIENT_RUNE_EARTH",
                    "ANCIENT_RUNE_SOULBOUND",
                    "ANCIENT_RUNE_ENDER",
                    "ANCIENT_RUNE_FIRE",
                    "UNBREAKABLE_RUNE",
                    "ANCIENT_RUNE_WATER");

    record Image(String terms, List<String> items) {}

    record Plan(Image before, Image after) {}

    final Queue<Shop> queue = new ArrayDeque<>();
    boolean busy;
    String mode;
    Path dir;
    int done, skipped, current, other;
    QuickShopAPI api;

    static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    static String encode(ItemStack i) {
        return i == null || i.getType().isAir()
                ? ""
                : Base64.getEncoder().encodeToString(i.serializeAsBytes());
    }

    static ItemStack decode(String s) {
        return s.isEmpty() ? null : ItemStack.deserializeBytes(Base64.getDecoder().decode(s));
    }

    static String id(ItemStack i) {
        return i == null
                ? null
                : i.getPersistentDataContainer()
                        .get(KEY, org.bukkit.persistence.PersistentDataType.STRING);
    }

    static List<String> lines(org.bukkit.inventory.meta.ItemMeta meta) {
        if (!meta.hasLore()) return List.of();
        return meta.lore().stream()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .filter(v -> !v.isBlank())
                .toList();
    }

    ItemStack candidate(ItemStack old, ItemStack fresh, boolean reviewed) {
        check(
                old.getType() == fresh.getType() && id(fresh) != null && id(fresh).equals(id(old)),
                "material or ID differs");
        check(fresh.getMaxStackSize() > 1, "unstackable");
        check(
                old.getAmount() > 0 && old.getAmount() <= fresh.getMaxStackSize(),
                "quantity out of range");
        if (old.isSimilar(fresh)) return old;
        var m = old.getItemMeta();
        var n = fresh.getItemMeta();
        check(
                m.getPersistentDataContainer().getKeys().equals(Set.of(KEY))
                        && n.getPersistentDataContainer().getKeys().equals(Set.of(KEY)),
                "extra state");
        var plain = PlainTextComponentSerializer.plainText();
        check(m.displayName() != null && n.displayName() != null, "missing display name");
        boolean renamed =
                !plain.serialize(m.displayName()).equals(plain.serialize(n.displayName()));
        if (!reviewed && (renamed || !lines(m).equals(lines(n)))) {
            String key = id(old);
            check(
                    history.containsKey(key)
                            && history.get(key)
                                    .contains(displayDigest(key, describe(old), describe(fresh))),
                    renamed ? "name differs" : "lore text differs");
            includesText = true;
        }
        var model = m.getCustomModelDataComponent();
        check(
                model.getFloats().size() <= 1
                        && model.getFlags().isEmpty()
                        && model.getColors().isEmpty()
                        && model.getStrings().isEmpty(),
                "complex model");
        m.displayName(n.displayName());
        m.lore(n.lore());
        m.setCustomModelDataComponent(
                n.hasCustomModelData() ? n.getCustomModelDataComponent() : null);
        if (runeIds.contains(id(old))
                && old.getType() == Material.FIREWORK_STAR
                && m instanceof org.bukkit.inventory.meta.FireworkEffectMeta prior
                && n instanceof org.bukkit.inventory.meta.FireworkEffectMeta now
                && Objects.equals(prior.getEffect(), now.getEffect())
                && n.hasItemFlag(ItemFlag.HIDE_ADDITIONAL_TOOLTIP)) {
            m.addItemFlags(ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        }
        var copy = old.clone();
        check(
                copy.setItemMeta(m) && copy.isSimilar(fresh) && fresh.isSimilar(copy),
                "functional differences");
        return fresh.asQuantity(old.getAmount());
    }

    static Inventory stock(Shop s) {
        Location l = s.bukkitLocation();
        check(
                l != null
                        && l.isWorldLoaded()
                        && l.isChunkLoaded()
                        && s.isValid()
                        && s.isLoaded()
                        && QuickShopAPI.getInstance().getShopManager().getShop(l, true) == s,
                "unloaded or detached");
        check(l.getBlock().getState() instanceof Chest, "unsupported container");
        Chest c = (Chest) l.getBlock().getState();
        check(
                ((org.bukkit.block.data.type.Chest) c.getBlockData()).getType()
                                == org.bukkit.block.data.type.Chest.Type.SINGLE
                        && c.getLootTable() == null
                        && c.getBlockInventory().getViewers().isEmpty()
                        && "QuickShop-Hikari".equals(s.getInventoryWrapperProvider()),
                "shared or busy inventory");
        return c.getBlockInventory();
    }

    static Image read(Shop s) throws Exception {
        Inventory inv = stock(s);
        var w = s.getInventory();
        check(
                w != null
                        && w.isValid()
                        && s.bukkitLocation().equals(w.getLocation())
                        && Arrays.equals(inv.getContents(), w.createSnapshot()),
                "wrapper differs");
        var dto = s.saveToInfoStorage();
        var sale = s.getItem();
        var yaml = new YamlConfiguration();
        yaml.loadFromString(s.itemSerializeString());
        check(
                sale.equals(yaml.getItemStack("item")) && sale.equals(decode(dto.getItem())),
                "listing cache differs");
        var items = new ArrayList<String>();
        items.add(encode(sale));
        for (var i : inv.getContents()) items.add(encode(i));
        var l = s.bukkitLocation();
        return new Image(
                JSON.toJson(
                        Arrays.asList(
                                s.getShopId(),
                                l.getWorld().getUID(),
                                l.getBlockX(),
                                l.getBlockY(),
                                l.getBlockZ(),
                                s.getShopName(),
                                dto.getOwner(),
                                dto.getPrice(),
                                dto.getCurrency(),
                                dto.getShopType(),
                                dto.getUnlimited(),
                                dto.getTaxAccount(),
                                dto.getInventoryWrapperName(),
                                dto.getSymbolLink(),
                                dto.isDisableDisplay(),
                                new TreeMap<>(dto.getPermission()),
                                s.shopState().identifier(),
                                dto.getExtra())),
                items);
    }

    Plan plan(Image a, boolean reviewed) {
        String key = id(decode(a.items.getFirst()));
        var sf = SlimefunItem.getById(key);
        check(sf != null && !sf.isDisabled(), "unknown item");
        var fresh = decode(encode(sf.getItem()));
        check(key.equals(id(fresh)), "registry mismatch");
        var result = new ArrayList<String>();
        for (String str : a.items) {
            var i = decode(str);
            var target = key.equals(id(i)) ? candidate(i, fresh, reviewed) : i;
            result.add(target == i ? str : encode(target));
        }
        return new Plan(a, new Image(a.terms, result));
    }

    Path preview;
    int pending;

    static String describe(ItemStack i) {
        var m = i.getItemMeta();
        return DISPLAY_JSON.toJson(
                Arrays.asList(
                        m.displayName() == null
                                ? ""
                                : PlainTextComponentSerializer.plainText()
                                        .serialize(m.displayName()),
                        lines(m),
                        m.hasCustomModelData()
                                ? m.getCustomModelDataComponent().getFloats()
                                : List.of()));
    }

    static String fingerprint(Plan p) throws Exception {
        return HexFormat.of()
                .formatHex(
                        java.security.MessageDigest.getInstance("SHA-256")
                                .digest(
                                        JSON.toJson(p)
                                                .getBytes(
                                                        java.nio.charset.StandardCharsets.UTF_8)));
    }

    Path report() {
        return preview.resolve("review.txt");
    }

    void preview(Shop s, Image a, IllegalStateException blocked) throws Exception {
        String key = id(decode(a.items.getFirst()));
        String header = "Shop " + s.getShopId() + " " + key + " - " + blocked.getMessage();
        Plan p;
        try {
            p = plan(a, true);
        } catch (IllegalStateException ex) {
            Files.writeString(
                    report(),
                    header + " [protected: " + ex.getMessage() + "]\n",
                    StandardOpenOption.APPEND);
            return;
        }
        check(
                Set.of("name differs", "lore text differs").contains(blocked.getMessage()),
                "unexpected review");
        var changes = new LinkedHashSet<String>();
        for (int j = 0; j < a.items.size(); j++) {
            if (!a.items.get(j).equals(p.after.items.get(j))) {
                changes.add(
                        (j == 0 ? "Listing" : "Stock")
                                + " "
                                + describe(decode(a.items.get(j)))
                                + " -> "
                                + describe(decode(p.after.items.get(j))));
            }
        }
        Files.writeString(
                report(),
                header + " [review]\n  " + String.join("\n  ", changes) + "\n",
                StandardOpenOption.APPEND);
        Files.writeString(
                preview.resolve(s.getShopId() + ".sha256"),
                fingerprint(p),
                StandardOpenOption.CREATE_NEW);
        manual.add(
                "Optional review "
                        + key
                        + " (shop "
                        + s.getShopId()
                        + ") after checking text: qsrepair reviewed "
                        + dir.getFileName()
                        + " "
                        + s.getShopId());
        pending++;
    }

    // Only complete scans can authorize writes. Recompute every plan immediately before journaling.
    boolean prepare(CommandSender sender, String[] args) throws IOException {
        String action = args[0];
        boolean scan = (action.equals("scan") || action.equals("autofix")) && args.length == 1;
        boolean standard = action.equals("apply");
        boolean review = action.equals("reviewed");
        boolean restore = action.equals("undo") || action.equals("verify");
        boolean ids = args.length == 3 && args[2].matches("[1-9][0-9]{0,17}(,[1-9][0-9]{0,17})*");
        if (!scan
                && !(args.length >= 2
                        && args[1].matches("[0-9]{13}")
                        && ((standard && (args.length == 2 || ids))
                                || (review && ids)
                                || (restore && args.length == 2)))) {
            sender.sendMessage(
                    "qsrepair scan | autofix | apply <scan> [id,id] | reviewed <scan> <id,id> |"
                        + " verify <run> | undo <run> | status | stop");
            return false;
        }
        mode = action;
        Path root = getDataFolder().toPath();
        Files.createDirectories(root);
        dir = root.resolve(restore ? args[1] : Long.toString(System.currentTimeMillis()));
        api = QuickShopAPI.getInstance();
        queue.clear();
        queue.addAll(api.getShopManager().getAllShops());
        planned.clear();
        manual.clear();
        knownText = 0;
        pending = 0;
        stopping = false;
        if (scan) {
            if (mode.equals("autofix")) Files.createDirectory(dir);
            preview = root.resolve("review-" + dir.getFileName());
            Files.createDirectory(preview);
            Files.writeString(
                    report(),
                    "Local scan "
                            + dir.getFileName()
                            + ". Old -> current [name, nonblank lore, model floats]. Check custom"
                            + " names and state before selecting [review].\n",
                    StandardOpenOption.CREATE_NEW);
        } else if (restore) {
            var files = dir.toFile().listFiles((d, n) -> n.matches("[0-9]+[.]json"));
            queue.removeIf(shop -> !Files.isRegularFile(file(shop)));
            check(
                    files != null && !queue.isEmpty() && files.length == queue.size(),
                    "Missing shops or run");
        } else {
            preview = root.resolve("review-" + args[1]);
            check(Files.isRegularFile(preview.resolve("complete")), "Missing or incomplete scan");
            var selected = ids ? new HashSet<>(Arrays.asList(args[2].split(","))) : null;
            String suffix = review ? ".sha256" : ".standard";
            for (Shop shop : queue) {
                long number = shop.getShopId();
                if (selected != null && !selected.contains(Long.toString(number))) continue;
                Path f = preview.resolve(number + suffix);
                if (!Files.isRegularFile(f)) continue;
                String hash = Files.readString(f);
                check(hash.matches("[a-f0-9]{64}"), "Invalid scan entry");
                check(planned.put(number, hash) == null, "Duplicate shop");
            }
            check(
                    !planned.isEmpty() && (selected == null || selected.size() == planned.size()),
                    "No matching candidates or wrong category. Check review.txt");
            queue.removeIf(shop -> !planned.containsKey(shop.getShopId()));
            Files.createDirectory(dir);
        }
        total = queue.size();
        return true;
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender)
                || sender instanceof RemoteConsoleCommandSender) {
            sender.sendMessage(
                    "ShopRepair blocked. Use the local server console. Sender="
                            + sender.getClass().getSimpleName());
            return true;
        }
        if (!Bukkit.isPrimaryThread()) {
            sender.sendMessage("ShopRepair blocked. Command was dispatched off the server thread.");
            return true;
        }
        if (args.length == 1 && "stop".equals(args[0])) {
            if (busy) stopping = true;
            sender.sendMessage(
                    busy
                            ? "Stopping after the current shop. Completed writes will remain."
                            : "No active job.");
            return true;
        }
        if (args.length == 1 && "help".equals(args[0])) {
            sender.sendMessage(
                    "qsrepair status | scan | autofix | apply <scan> [id,id] | reviewed <scan>"
                        + " <id,id> | verify <run> | undo <run> | stop");
            return true;
        }
        if (args.length == 1 && args[0].equals("help-auto")) {
            sender.sendMessage(
                    "qsrepair autofix updates eligible shops immediately. Unknown changes stay"
                        + " untouched.");
            return true;
        }
        var qs = Bukkit.getPluginManager().getPlugin("QuickShop-Hikari");
        String version = qs == null ? "absent" : qs.getPluginMeta().getVersion();
        int players = Bukkit.getOnlinePlayers().size();
        var reasons = new ArrayList<String>();
        if (busy)
            reasons.add(
                    "Already running "
                            + mode
                            + " run="
                            + dir.getFileName()
                            + " processed="
                            + done
                            + " deferred="
                            + skipped
                            + " queued="
                            + queue.size()
                            + ". Wait for completion.");
        if (players > 0)
            reasons.add(
                    "Online players="
                            + players
                            + ". Everyone including staff must disconnect from the test copy.");
        if (qs == null || !qs.isEnabled()) reasons.add("QuickShop-Hikari is absent or disabled.");
        else if (!Set.of("6.3.0.4", "6.3.0.5").contains(version))
            reasons.add(
                    "QuickShop-Hikari version="
                            + version
                            + " expected=6.3.0.4 or 6.3.0.5. Keep the installed version and report"
                            + " this line.");
        boolean status = args.length == 0 || args[0].equalsIgnoreCase("status");
        if (status || !reasons.isEmpty()) {
            sender.sendMessage(
                    "ShopRepair "
                            + getPluginMeta().getVersion()
                            + " | "
                            + Bukkit.getName()
                            + " "
                            + Bukkit.getMinecraftVersion()
                            + " | QuickShop-Hikari="
                            + version
                            + " | online="
                            + players
                            + " | busy="
                            + busy
                            + " | local console | primary thread");
            for (String reason : reasons) sender.sendMessage("Blocked. " + reason);
            if (reasons.isEmpty())
                sender.sendMessage(
                        "Preview: qsrepair scan | Repair eligible shops now: qsrepair autofix");
            return true;
        }
        try {
            if (!prepare(sender, args)) return true;
        } catch (Exception e) {
            sender.sendMessage("ShopRepair blocked. " + e.getMessage());
            return true;
        }
        Map<Area, List<Shop>> grouped = new LinkedHashMap<>();
        for (Shop shop : queue)
            grouped.computeIfAbsent(area(shop), key -> new ArrayList<>()).add(shop);
        queue.clear();
        grouped.values().forEach(queue::addAll);
        chunks = reused = retries = 0;
        this.reasons.clear();
        busy = true;
        runeCount = 0;
        done = skipped = current = other = 0;
        getLogger().info(mode + " run " + dir.getFileName() + " shops=" + queue.size());
        next();
        return true;
    }

    Path file(Shop s) {
        return dir.resolve(s.getShopId() + ".json");
    }

    void later(Runnable r) {
        Bukkit.getScheduler().runTaskLater(this, r, 1);
    }

    record Area(UUID world, int x, int z) {}

    Area area(Shop s) {
        try {
            Location l = s.bukkitLocation();
            if (l != null && l.isWorldLoaded())
                return new Area(l.getWorld().getUID(), l.getBlockX() >> 4, l.getBlockZ() >> 4);
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    int chunks, reused, retries;
    final Map<String, Integer> reasons = new TreeMap<>();
    Chunk held;

    void release() {
        if (held != null) {
            held.removePluginChunkTicket(this);
            held = null;
        }
    }

    public void onDisable() {
        release();
    }

    void acquire(Shop s, World world, int x, int z, int attempt) {
        world.getChunkAtAsync(x, z, false)
                .whenComplete(
                        (chunk, error) -> {
                            Runnable ready =
                                    () -> {
                                        if (!isEnabled() || !busy) return;
                                        try {
                                            String reason = null;
                                            if (error != null || chunk == null)
                                                reason = "chunk unavailable";
                                            else if (!chunk.isLoaded())
                                                reason = "chunk unloaded before ticket";
                                            else if (!chunk.addPluginChunkTicket(this)
                                                    && !chunk.getPluginChunkTickets()
                                                            .contains(this))
                                                reason = "chunk ticket refused";
                                            if (reason != null) {
                                                if (attempt >= 2) {
                                                    skip(s, new IllegalStateException(reason));
                                                    return;
                                                }
                                                retries++;
                                                Bukkit.getScheduler()
                                                        .runTaskLater(
                                                                this,
                                                                () -> {
                                                                    try {
                                                                        acquire(
                                                                                s,
                                                                                world,
                                                                                x,
                                                                                z,
                                                                                attempt + 1);
                                                                    } catch (Exception e) {
                                                                        skip(s, e);
                                                                    }
                                                                },
                                                                5);
                                                return;
                                            }
                                            held = chunk;
                                            chunks++;
                                            Bukkit.getScheduler()
                                                    .runTaskLater(this, () -> process(s), 6);
                                        } catch (Exception e) {
                                            skip(s, e);
                                        }
                                    };
                            if (Bukkit.isPrimaryThread()) ready.run();
                            else later(ready);
                        });
    }

    void next() {
        if (total > 0 && queue.size() > 0 && queue.size() % 100 == 0)
            getLogger().info(mode + " " + (total - queue.size()) + "/" + total);
        Shop s = queue.poll();
        if (s == null || stopping || !Bukkit.getOnlinePlayers().isEmpty()) {
            release();
            busy = false;
            getLogger()
                    .info(
                            "Chunks acquired="
                                    + chunks
                                    + " reused="
                                    + reused
                                    + " retries="
                                    + retries);
            if (localScan()) {
                if (s == null && !stopping)
                    try {
                        Files.createFile(preview.resolve("complete"));
                    } catch (IOException e) {
                        getLogger().severe("Cannot seal scan. Run scan again.");
                        return;
                    }
                getLogger()
                        .info(
                                "Text review candidates within deferred="
                                        + pending
                                        + " report="
                                        + report());
                if (s == null && !stopping) {
                    if (mode.equals("scan") && done > 0)
                        getLogger()
                                .info(
                                        "Run the previewed repairs: qsrepair apply "
                                                + dir.getFileName());
                    manual.forEach(line -> getLogger().info(line));
                }
                getLogger().info("Recognized legacy text shops=" + knownText);
            }
            if ((mode.equals("autofix") || mode.equals("apply") || mode.equals("reviewed"))
                    && done > 0)
                getLogger()
                        .info(
                                "Runes="
                                        + runeCount
                                        + " | after restart: qsrepair verify "
                                        + dir.getFileName()
                                        + " | before trading: qsrepair undo "
                                        + dir.getFileName());
            reasons.forEach(
                    (reason, count) -> getLogger().info("Skipped " + count + " - " + reason));
            getLogger()
                    .info(
                            mode
                                    + " run "
                                    + dir.getFileName()
                                    + " "
                                    + (s == null && !stopping ? "complete" : "interrupted")
                                    + " candidates/processed="
                                    + done
                                    + " current="
                                    + current
                                    + " other="
                                    + other
                                    + " deferred="
                                    + skipped);
            return;
        }
        try {
            if (localScan() && id(s.getItem()) == null) {
                other++;
                later(this::next);
                return;
            }
            check(id(s.getItem()) != null, "Slimefun identity missing");
            var l = s.bukkitLocation();
            check(l != null && l.isWorldLoaded() && s.getShopId() > 0, "missing world or id");
            int x = l.getBlockX() >> 4, z = l.getBlockZ() >> 4;
            if (held != null
                    && held.getWorld() == l.getWorld()
                    && held.getX() == x
                    && held.getZ() == z
                    && held.isLoaded()
                    && held.getPluginChunkTickets().contains(this)) {
                reused++;
                process(s);
                return;
            }
            release();
            acquire(s, l.getWorld(), x, z, 0);
        } catch (Exception e) {
            skip(s, e);
        }
    }

    void skip(Shop s, Exception e) {
        reasons.merge(
                e.getClass() == IllegalStateException.class && e.getMessage() != null
                        ? e.getMessage()
                        : e.getClass().getSimpleName(),
                1,
                Integer::sum);
        if (localScan())
            try {
                Files.writeString(
                        preview.resolve("deferred.txt"),
                        s.getShopId() + " " + e.getMessage() + "\n",
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
            } catch (IOException failure) {
                fail(s, failure);
                return;
            }
        skipped++;
        getLogger().warning("Deferred " + s.getShopId() + " " + e);
        later(this::next);
    }

    void fail(Shop s, Throwable e) {
        release();
        busy = false;
        getLogger()
                .severe(
                        "STOP shop "
                                + s.getShopId()
                                + " keep offline and check run "
                                + dir.getFileName()
                                + " "
                                + e);
    }

    void process(Shop s) {
        try {
            if (stopping || !Bukkit.getOnlinePlayers().isEmpty()) {
                stopping = true;
                next();
                return;
            }
            Image a = read(s);
            Image target;
            if (mode.equals("undo") || mode.equals("verify")) {
                Plan p = JSON.fromJson(Files.readString(file(s)), Plan.class);
                check(
                        a.terms.equals(p.before.terms) && a.terms.equals(p.after.terms),
                        "settings changed");
                for (int j = 0; j < a.items.size(); j++) {
                    String v = a.items.get(j);
                    check(
                            same(v, p.after.items.get(j))
                                    || (mode.equals("undo") && same(v, p.before.items.get(j))),
                            "slot changed " + j);
                }
                target = mode.equals("undo") ? p.before : p.after;
                if (mode.equals("verify")) confirmImage(plan(a, false).after, a);
            } else {
                includesText = false;
                Plan p;
                try {
                    p = plan(a, mode.equals("reviewed"));
                } catch (IllegalStateException ex) {
                    if (localScan()) preview(s, a, ex);
                    throw ex;
                }
                if (!localScan())
                    check(
                            fingerprint(p).equals(planned.get(s.getShopId())),
                            "changed since scan, skipped");
                target = p.after;
                if (a.equals(target)) {
                    current++;
                    later(this::next);
                    return;
                }
                if (mode.equals("scan")) {
                    StringBuilder detail =
                            new StringBuilder(
                                    "Shop "
                                            + s.getShopId()
                                            + " "
                                            + id(decode(a.items.getFirst()))
                                            + " [standard]\n");
                    for (int j = 0; j < a.items.size(); j++)
                        if (!a.items.get(j).equals(target.items.get(j))) {
                            var old = decode(a.items.get(j));
                            detail.append(j == 0 ? "Listing" : "Slot " + (j - 1))
                                    .append(" x")
                                    .append(old.getAmount())
                                    .append(" ")
                                    .append(describe(old))
                                    .append(" -> ")
                                    .append(describe(decode(target.items.get(j))))
                                    .append("\n");
                        }
                    Files.writeString(report(), detail, StandardOpenOption.APPEND);
                    Files.writeString(
                            preview.resolve(s.getShopId() + ".standard"),
                            fingerprint(p),
                            StandardOpenOption.CREATE_NEW);
                    if (includesText) knownText++;
                    done++;
                    later(this::next);
                    return;
                }
                try {
                    Files.createDirectories(dir);
                    var buf =
                            ByteBuffer.wrap(
                                    JSON.toJson(p)
                                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    try (var out =
                            FileChannel.open(
                                    file(s),
                                    StandardOpenOption.CREATE_NEW,
                                    StandardOpenOption.WRITE)) {
                        while (buf.hasRemaining()) out.write(buf);
                        out.force(true);
                    }
                    check(
                            p.equals(JSON.fromJson(Files.readString(file(s)), Plan.class)),
                            "backup failed");
                } catch (Exception e) {
                    fail(s, e);
                    return;
                }
            }
            write(s, a, target);
        } catch (Exception e) {
            skip(s, e);
        }
    }

    static boolean same(String left, String right) {
        if (left.equals(right)) return true;
        ItemStack l = decode(left), r = decode(right);
        return l != null
                && r != null
                && l.getAmount() == r.getAmount()
                && l.equals(r)
                && r.equals(l);
    }

    static void confirmImage(Image observed, Image expected) {
        check(observed.terms.equals(expected.terms), "settings changed");
        check(observed.items.size() == expected.items.size(), "size changed");
        for (int i = 0; i < observed.items.size(); i++)
            check(same(observed.items.get(i), expected.items.get(i)), "unexpected item at " + i);
    }

    void write(Shop s, Image a, Image b) {
        try {
            check(read(s).equals(a) && Bukkit.getOnlinePlayers().isEmpty(), "stale");
            var sale = decode(b.items.getFirst());
            if (mode.equals("verify")) {
                confirmImage(a, b);
                for (int j = 1; j < b.items.size(); j++) {
                    var stack = decode(b.items.get(j));
                    if (stack != null)
                        check(s.matches(stack) == sale.isSimilar(stack), "matcher disagreement");
                }
            } else {
                if (!same(a.items.getFirst(), b.items.getFirst())) s.setItem(sale.clone());
                var expected = new ArrayList<>(a.items);
                expected.set(0, b.items.getFirst());
                var observed = read(s);
                if (!same(observed.items.getFirst(), expected.getFirst())) {
                    if (!same(observed.items.getFirst(), a.items.getFirst()))
                        s.setItem(decode(a.items.getFirst()));
                    confirmImage(read(s), a);
                    throw new IllegalStateException("listing veto or modification, restored");
                }
                confirmImage(observed, new Image(a.terms, expected));
                var inv = stock(s);
                for (int j = 1; j < expected.size(); j++) {
                    var stack = decode(b.items.get(j));
                    if (!mode.equals("undo")
                            && stack != null
                            && s.matches(stack) != sale.isSimilar(stack)) {
                        if (!same(a.items.getFirst(), b.items.getFirst()))
                            s.setItem(decode(a.items.getFirst()));
                        check(read(s).equals(a), "matcher rollback rejected");
                        throw new IllegalStateException("matcher disagreement");
                    }
                }
                for (int j = 1; j < expected.size(); j++)
                    if (!same(expected.get(j), b.items.get(j)))
                        inv.setItem(j - 1, decode(b.items.get(j)));
                confirmImage(read(s), b);
            }
            var db = api.getDatabaseHelper();
            long shopId = s.getShopId();
            var saved =
                    mode.equals("verify")
                            ? java.util.concurrent.CompletableFuture.<Void>completedFuture(null)
                            : s.update();
            saved.thenCompose(v -> db.locateShopDataId(shopId))
                    .thenCompose(db::getDataRecord)
                    .orTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    .whenComplete(
                            (row, error) ->
                                    later(
                                            () -> {
                                                try {
                                                    if (error != null)
                                                        throw new IllegalStateException(error);
                                                    confirmImage(read(s), b);
                                                    check(
                                                            row != null
                                                                    && sale.equals(
                                                                            decode(
                                                                                    row
                                                                                            .getEncoded()))
                                                                    && row.getOwner()
                                                                            .serialize()
                                                                            .equals(
                                                                                    s.getOwner()
                                                                                            .serialize())
                                                                    && row.getPrice()
                                                                            == s.getPrice()
                                                                    && row.isUnlimited()
                                                                            == s.isUnlimited()
                                                                    && row.getType()
                                                                            == s.saveToInfoStorage()
                                                                                    .getShopType()
                                                                    && Objects.equals(
                                                                            row.getCurrency(),
                                                                            s.getCurrency()),
                                                            "database or stock readback");
                                                    if (includesText && mode.equals("autofix"))
                                                        knownText++;
                                                    if (runeIds.contains(id(sale))) runeCount++;
                                                    done++;
                                                    next();
                                                } catch (Throwable e) {
                                                    fail(s, e);
                                                }
                                            }));
        } catch (Throwable e) {
            fail(s, e);
        }
    }
}
