package local.refresh;

import static local.refresh.ShopImage.*;

import com.ghostchu.quickshop.QuickShop;
import com.ghostchu.quickshop.api.QuickShopAPI;
import com.ghostchu.quickshop.api.shop.Shop;
import com.ghostchu.quickshop.shop.ContainerShop;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Separate test tool. No maintenance work on startup or from production Doctor. */
public final class ShopRefresh extends JavaPlugin implements Listener {
    private static final boolean RESTORE = "isolated-copy".equals(System.getProperty("sfshoprefresh.mode"));
    private static final long START = ManagementFactory.getRuntimeMXBean().getStartTime();
    private final Set<Long> seen = new HashSet<>();
    private final Set<String> positions = new HashSet<>();
    private final Set<String> storage = new HashSet<>();
    private static final int MAX_PLANS = 1000;
    private static final long MAX_BYTES = 32L << 20;
    private final Map<Long, Plan> plans = new LinkedHashMap<>();
    private final Map<Long, ContainerShop> owners = new HashMap<>();
    private final Map<Long, String> expected = new TreeMap<>();
    private final Map<String, Integer> totals = new TreeMap<>();
    private final List<String> report = new ArrayList<>();
    private Iterator<Shop> scan;
    private Iterator<Long> batch;
    private boolean busy, failed, applying;
    private String key;
    private long expires, bytes;
    private int completed;
    private Path folder;

    private Path pending() {
        return folder.resolve("pending");
    }

    private boolean pendingBatch() {
        return Files.exists(pending(), LinkOption.NOFOLLOW_LINKS);
    }

    @Override
    public void onEnable() {
        if (RESTORE) Bukkit.getPluginManager().registerEvents(this, this);
        getLogger()
                .info(
                        RESTORE
                                ? "Isolated-copy mode. Player logins disabled."
                                : "Read-only mode. Use qsrefresh scan in the console.");
    }

    @EventHandler
    public void login(AsyncPlayerPreLoginEvent event) {
        if (RESTORE)
            event.disallow(
                    AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                    net.kyori.adventure.text.Component.text("Offline shop maintenance"));
    }

    static void localCopy(Path path) {
        try {
            var root = Path.of("").toRealPath();
            var absolute = path.toAbsolutePath().normalize();
            check(absolute.startsWith(root) && absolute.equals(path.toRealPath()), "NON_LOCAL_PATH");
        } catch (IOException ex) {
            throw new IllegalStateException("NON_LOCAL_PATH");
        }
    }

    private void guard(boolean write) {
        check(Bukkit.isPrimaryThread() && Bukkit.getMinecraftVersion().equals("26.3"), "PAPER_26_3_REQUIRED");
        var qs = QuickShopAPI.getPluginInstance();
        var sf = Bukkit.getPluginManager().getPlugin("Slimefun");
        check(qs.isEnabled() && "6.3.0.5".equals(qs.getPluginMeta().getVersion()), "REQUIRES_HIKARI_6_3_0_5");
        check(sf != null && sf.isEnabled() && sf.getPluginMeta().getVersion().startsWith("4.1.84"), "REQUIRES_V84");
        if (write) {
            check(
                    RESTORE
                            && Bukkit.getIp().equals("127.0.0.1")
                            && Bukkit.hasWhitelist()
                            && Bukkit.getOnlinePlayers().isEmpty(),
                    "ISOLATED_COPY_REQUIRED");
            check(
                    QuickShopAPI.getInstance() instanceof QuickShop engine
                            && engine.getDatabaseDriverType() == QuickShop.DatabaseDriverType.H2,
                    "LOCAL_H2_REQUIRED");
            localCopy(qs.getDataFolder().toPath().resolve("shops.mv.db"));
            localCopy(folder);
            check(
                    Files.isRegularFile(qs.getDataFolder().toPath().resolve("shops.mv.db"), LinkOption.NOFOLLOW_LINKS),
                    "LOCAL_H2_REQUIRED");
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender()) return true;
        if (busy || failed) {
            getLogger()
                    .warning(
                            failed
                                    ? "Stopped. Discard this test copy and restore the complete backup."
                                    : "A batch is running.");
            return true;
        }
        try {
            guard(false);
            folder = getDataFolder().toPath();
            Files.createDirectories(folder);
            check(Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS), "FOLDER");
            if (args.length == 1 && args[0].equals("scan")) {
                key = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
                var shops = QuickShopAPI.getInstance().getShopManager().getAllShops();
                check(shops.size() <= 50000, "SHOP_LIMIT");
                seen.clear();
                positions.clear();
                storage.clear();
                plans.clear();
                owners.clear();
                totals.clear();
                report.clear();
                expected.clear();
                bytes = 0;
                expires = 0;
                applying = false;
                busy = true;
                report.add("Shop ID,Slimefun ID,Mode,Listing,Result,Stock slots");
                batch = null;
                scan = shops.iterator();
                getLogger().info("Scanning " + shops.size() + " registered listings without loading chunks.");
                later(this::slice);
            } else if (args.length == 2 && args[0].equals("apply")) {
                guard(true);
                check(!pendingBatch(), "VERIFY_PREVIOUS_BATCH_FIRST");
                check(args[1].equals(key) && !plans.isEmpty() && expires > System.nanoTime(), "SCAN_AGAIN");
                expires = 0;
                applying = true;
                busy = true;
                completed = 0;
                writeNew(pending(), key);
                Files.createDirectory(folder.resolve(key));
                plans.forEach((id, p) -> expected.put(
                        id,
                        (p.before().listing().equals(p.after().listing()) ? "S" : "L")
                                + p.after().fingerprint()));
                writeNew(folder.resolve(key).resolve("expected.json"), JSON.toJson(expected));
                batch = plans.keySet().iterator();
                later(this::next);
            } else if (args.length == 2 && args[0].equals("verify") && args[1].matches("[0-9a-f]{16}")) {
                guard(true);
                key = args[1];
                expires = 0;
                applying = false;
                completed = 0;
                check(
                        Files.isRegularFile(pending(), LinkOption.NOFOLLOW_LINKS)
                                && Files.readString(pending()).equals(key),
                        "CHECK_PENDING_BATCH_CODE");
                Path dir = folder.resolve(key);
                check(Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS), "MISSING_BATCH");
                Path manifest = dir.resolve("expected.json");
                check(
                        Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) && Files.size(manifest) < 256000,
                        "MANIFEST");
                String text = Files.readString(manifest);
                var receipt = Files.readAllLines(dir.resolve("complete"));
                check(
                        receipt.size() == 2
                                && receipt.getFirst().equals(ListingPolicy.hash(text.getBytes(StandardCharsets.UTF_8))),
                        "INCOMPLETE");
                check(Long.parseLong(receipt.getLast()) < START, "RESTART_REQUIRED");
                expected.clear();
                owners.clear();
                var obj = com.google.gson.JsonParser.parseString(text).getAsJsonObject();
                for (var e : obj.entrySet())
                    expected.put(Long.parseLong(e.getKey()), e.getValue().getAsString());
                check(!expected.isEmpty() && expected.size() <= MAX_PLANS, "MANIFEST_SIZE");
                for (var shop : QuickShopAPI.getInstance().getShopManager().getAllShops()) {
                    if (expected.containsKey(shop.getShopId()) && shop instanceof ContainerShop owner)
                        check(owners.put(owner.getShopId(), owner) == null, "DUPLICATE");
                }
                check(owners.size() == expected.size(), "MISSING_SHOPS");
                batch = expected.keySet().iterator();
                busy = true;
                later(this::next);
            } else getLogger().info("qsrefresh scan | apply <scan-code> | verify <batch-code>");
        } catch (Exception | LinkageError ex) {
            stop(ex);
        }
        return true;
    }

    private void slice() throws Exception {
        guard(false);
        long start = System.nanoTime();
        for (int step = 0; step < 8 && scan.hasNext(); step++) {
            Shop shop = scan.next();
            long number = shop.getShopId();
            check(seen.add(number), "DUPLICATE_ID");
            var loc = shop.bukkitLocation().clone();
            if (loc.isWorldLoaded())
                check(
                        positions.add(new com.ghostchu.quickshop.api.serialize.BlockPos(loc).serialize()),
                        "DUPLICATE_LOCATION");
            var link = shop.saveToSymbolLink();
            if (link != null && !link.isBlank()) check(storage.add(link), "DUPLICATE_INVENTORY");
            String reason = "UNSUPPORTED", id = "-", kind = "-", mode = "-";
            int slots = 0;
            try {
                var result = ListingPolicy.inspect(shop.getItem());
                id = result.id();
                kind = result.status();
                reason = kind;
                mode = (shop.isUnlimited() ? "unlimited" : "finite") + "-"
                        + shop.shopType().id();
                if ((result.replacement() != null || kind.equals("CURRENT")) && shop instanceof ContainerShop owner) {
                    var plan = plan(owner, result);
                    if (!plan.before().equals(plan.after())) {
                        long size = JSON.toJson(plan).getBytes(StandardCharsets.UTF_8).length;
                        check(bytes + size <= MAX_BYTES && plans.size() < MAX_PLANS, "PLAN_LIMIT");
                        check(plans.putIfAbsent(number, plan) == null, "DUPLICATE");
                        owners.put(number, owner);
                        bytes += size;
                        reason = "READY_" + plan.action();
                        slots = plan.slots();
                    }
                }
            } catch (Exception ex) {
                reason = reason(ex);
            }
            report.add(number + "," + id + "," + mode + "," + kind + "," + reason + "," + slots);
            totals.merge(reason, 1, Integer::sum);
            if (RESTORE && plans.containsKey(number)) {
                guard(true);
                int index = report.size() - 1;
                // Validate the actual backing record before offering a plan. The apply
                // pass still reads it again immediately before each individual write.
                await(persisted(owners.get(number)), row -> {
                    try {
                        plans.get(number).before().verifyRow(row, false);
                    } catch (RuntimeException mismatch) {
                        String[] cols = report.get(index).split(",", -1);
                        String deferred = reason(mismatch);
                        totals.compute(cols[4], (k, n) -> n == 1 ? null : n - 1);
                        totals.merge(deferred, 1, Integer::sum);
                        cols[4] = deferred;
                        cols[5] = "0";
                        report.set(index, String.join(",", cols));
                        plans.remove(number);
                        owners.remove(number);
                    }
                    slice();
                });
                return;
            }
            if (System.nanoTime() - start >= 1500000) break;
        }
        if (scan.hasNext()) {
            later(this::slice);
            return;
        }
        scan = null;
        writeNew(folder.resolve("scan-" + key + ".csv"), String.join("\n", report) + "\n");
        getLogger()
                .info("Read-only scan " + key + " finished. " + totals + ". Ready " + plans.size()
                        + ". No shops changed.");
        if (pendingBatch())
            getLogger()
                    .warning(
                            "Pending batch. Verify after a full restart. If interrupted, discard this copy and restore.");
        else if (!plans.isEmpty() && RESTORE)
            getLogger()
                    .info("Review the CSV. Only on a backed-up isolated copy, run qsrefresh apply " + key
                            + " within 10 minutes.");
        expires = System.nanoTime() + TimeUnit.MINUTES.toNanos(10);
        busy = false;
    }

    private void next() throws Exception {
        guard(true);
        if (!batch.hasNext()) {
            if (applying) {
                writeNew(
                        folder.resolve(key).resolve("complete"),
                        ListingPolicy.hash(JSON.toJson(expected).getBytes(StandardCharsets.UTF_8)) + "\n" + START);
                getLogger()
                        .info("Applied " + completed
                                + " shops to the test copy. Stop normally, restart, then run qsrefresh verify " + key);
            } else {
                check(Files.readString(pending()).equals(key), "PENDING_CHANGED");
                Files.move(pending(), folder.resolve(key).resolve("verified"), StandardCopyOption.ATOMIC_MOVE);
                getLogger()
                        .info(
                                "Verified " + completed
                                        + " shops including the saved listings, settings and every slot. Test actual trades separately.");
            }
            busy = false;
            applying = false;
            return;
        }
        long id = batch.next();
        var owner = owners.get(id);
        check(id == owner.getShopId(), "ID_CHANGED");
        localCopy(owner.bukkitLocation().getWorld().getWorldFolder().toPath());
        if (!applying) {
            verify(id, owner);
            return;
        }
        Plan approved = plans.get(id);
        await(persisted(owner), row -> {
            guard(true);
            approved.before().verifyRow(row, false);
            var recovery = JSON.toJson(
                    Arrays.asList(approved, row.getEncoded(), row.getItem(), row.getState(), row.getExtra()));
            var path = folder.resolve(key).resolve(id + ".json");
            await(
                    CompletableFuture.runAsync(() -> {
                        try {
                            writeNew(path, recovery);
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    }),
                    ignored -> {
                        guard(true);
                        apply(owner, approved);
                        if (approved.before().listing().equals(approved.after().listing())) verify(id, owner);
                        else await(owner.update(), unused -> verify(id, owner));
                    });
        });
    }

    private void verify(long id, ContainerShop owner) {
        await(persisted(owner), row -> {
            guard(true);
            var image = read(owner);
            check(image.fingerprint().equals(expected.get(id).substring(1)), "UNEXPECTED_IMAGE");
            image.verifyRow(row, expected.get(id).startsWith("L"));
            image.verifyAfter(owner);
            completed++;
            later(this::next);
        });
    }

    private static void writeNew(Path file, String data) throws IOException {
        var buffer = ByteBuffer.wrap(data.getBytes(StandardCharsets.UTF_8));
        try (var channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
    }

    private interface Step {
        void run() throws Exception;
    }

    private interface Callback<T> {
        void run(T value) throws Exception;
    }

    private void later(Step action) {
        Bukkit.getScheduler().runTask(this, () -> {
            try {
                action.run();
            } catch (Exception | LinkageError ex) {
                stop(ex);
            }
        });
    }

    private <T> void await(CompletableFuture<T> future, Callback<T> callback) {
        future.thenApply(x -> x)
                .orTimeout(30, TimeUnit.SECONDS)
                .whenComplete((value, error) -> later(() -> {
                    if (error != null) throw new IllegalStateException("ASYNC_FAILURE");
                    callback.run(value);
                }));
    }

    private static String reason(Throwable ex) {
        String reason = ex.getMessage();
        return ex instanceof IllegalStateException && reason != null && reason.matches("[A-Z_0-9]{1,48}")
                ? reason
                : "UNSAFE";
    }

    private void stop(Throwable ex) {
        failed = applying || (busy && batch != null && scan == null);
        busy = false;
        expires = 0;
        getLogger()
                .warning("Stopped (" + reason(ex) + "). "
                        + (failed
                                ? "Discard the test copy and restore the complete backup."
                                : "No batch in progress."));
    }
}
