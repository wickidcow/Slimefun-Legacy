package io.github.wickidcow.validation;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.DataUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable private Paper-only test. The real Slimefun listener handles real wire joins. */
public final class NumericJoinProbe extends JavaPlugin implements Listener {
    private static final Set<String> NAMES = Set.of("DoctorProbeA", "DoctorProbeB");
    private static final float MODEL = 2200080F;
    private final Map<String, Integer> joined = new HashMap<>();
    private final ArrayList<String> timing = new ArrayList<>();
    private static final Pattern COUNTER = Pattern.compile(
            "Live player slots since startup [(]events[)]: repaired ([0-9]+), not ready ([0-9]+)," + " failures 0[.]");
    private String phase;
    private int paused;
    private boolean rotated;
    private boolean midFlight;
    private final Map<String, ItemStack> pausedSlots = new HashMap<>();
    private int firstTick;

    @Override
    public void onEnable() {
        require(
                "127.0.0.1".equals(Bukkit.getIp())
                        && Bukkit.hasWhitelist()
                        && !Bukkit.getOnlineMode()
                        && Files.isRegularFile(getDataFolder().toPath().resolve("disposable.enabled")),
                "Requires private disposable loopback world");
        midFlight = Files.isRegularFile(getDataFolder().toPath().resolve("mid-flight.enabled"));
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var p = event.getPlayer();
        require(phase != null && NAMES.contains(p.getName()) && !p.isOp(), "Unexpected player");
        require(p.getWorld().getDifficulty() == org.bukkit.Difficulty.PEACEFUL, "Hostile mobs can invalidate the probe");
        require(!p.isDead(), "Probe player died");
        int now = Bukkit.getCurrentTick();
        if (joined.isEmpty()) firstTick = now;
        require(joined.putIfAbsent(p.getName(), now) == null, "Duplicate join");
        getLogger().info("JOIN_NATIVE " + phase + " " + p.getName() + " tick=" + now);
        if (joined.size() == 2) {
            if (!midFlight && phase.equals("rotated")) {
                require(now - firstTick < 10, "Client pair too far apart for delayed-callback test");
                Bukkit.getScheduler()
                        .runTaskLater(
                                this,
                                () -> {
                                    var doctor = Slimefun.getItemDoctorService().getResourcePackDoctor();
                                    require(
                                            Bukkit.getCurrentTick() - firstTick < 19,
                                            "Missed pre-join callback window");
                                    doctor.disableLiveRefresh();
                                    require(
                                            !doctor.isNumericStorageRefreshActive(),
                                            "Failed to close temporary window");
                                    doctor.enableLiveRefresh();
                                    require(
                                            doctor.isNumericStorageRefreshActive(),
                                            "Failed to open new temporary window");
                                    rotated = true;
                                    getLogger()
                                            .info("NUMERIC_WINDOW_ROTATED offset="
                                                    + (Bukkit.getCurrentTick() - firstTick));
                                },
                                4L);
            }
            Bukkit.getScheduler()
                    .runTaskLater(
                            this,
                            () -> {
                                try {
                                    require(joined.keySet().equals(NAMES), "Client retired before assertions");
                                    Files.write(getDataFolder().toPath().resolve(phase + ".ticks"), timing);
                                    verify();
                                } catch (Throwable error) {
                                    getLogger()
                                            .log(java.util.logging.Level.SEVERE, "NUMERIC_JOIN_FAIL " + phase, error);
                                }
                            },
                            120L);
        }
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        require(joined.remove(event.getPlayer().getName()) != null, "Unexpected quit");
        getLogger().info("QUIT_NATIVE " + phase + " " + event.getPlayer().getName());
    }

    @EventHandler
    public void tick(ServerTickEndEvent event) {
        if (joined.isEmpty()) return;
        int repairs = 0;
        if (!phase.equals("seed")) {
            var counter = COUNTER.matcher(
                    Slimefun.getItemDoctorService().getResourcePackDoctor().status());
            repairs = counter.find() && (midFlight || "0".equals(counter.group(2)))
                    ? Integer.parseInt(counter.group(1))
                    : -1;
        }
        if (midFlight && phase.equals("rotated") && repairs > 0 && !rotated) {
            require(joined.size() == 2 && repairs <= 16, "Missed first committed group");
            rotated = true;
            paused = repairs;
            var doctor = Slimefun.getItemDoctorService().getResourcePackDoctor();
            doctor.disableLiveRefresh();
            require(!doctor.isNumericStorageRefreshActive(), "Failed to close live window");
            for (String name : NAMES) {
                Player player = Bukkit.getPlayerExact(name);
                require(player != null, "Both players must be present");
                for (int i = 0; i < 64; i++) {
                    ItemStack stack = i >= 37
                            ? player.getEnderChest().getItem(i - 37)
                            : player.getInventory().getItem(i == 36 ? 40 : i);
                    pausedSlots.put(name + ":" + i, stack.clone());
                }
            }
            getLogger().info("NUMERIC_PAUSE commits=" + paused + " offset=" + (Bukkit.getCurrentTick() - firstTick));
            doctor.enableLiveRefresh();
            require(doctor.isNumericStorageRefreshActive(), "Failed to open new window");
        }
        timing.add((Bukkit.getCurrentTick() - firstTick) + " " + event.getTickDuration() + " " + repairs);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        require(
                sender instanceof ConsoleCommandSender
                        && args.length == 1
                        && joined.isEmpty()
                        && Bukkit.getOnlinePlayers().isEmpty(),
                "Only arm before connecting either client");
        require(
                Set.of("seed", "disabled", "rotated", "live", "repeat", "closed", "restart")
                        .contains(args[0]),
                "Bad phase");
        phase = args[0];
        timing.clear();
        verifyMode();
        getLogger().info("NUMERIC_JOIN_ARMED " + phase);
        return true;
    }

    private void verifyMode() {
        var doctor = Slimefun.getItemDoctorService().getResourcePackDoctor();
        boolean live = phase.equals("live") || phase.equals("repeat") || phase.equals("rotated");
        require(
                !doctor.isSweepActive() && doctor.isNumericStorageRefreshActive() == live,
                "Wrong mode " + doctor.status());
        require(
                Slimefun.getItemTextureService().getModelData("STEEL_INGOT")
                        == (phase.equals("seed") ? 0 : (int) MODEL),
                "Unexpected mapping");
        if (!phase.equals("seed")) {
            require(doctor.status().contains("checkpoint ready"), "Missing upgrade checkpoint");
            require(
                    SlimefunItem.getById("STEEL_INGOT")
                                    .getItem()
                                    .getItemMeta()
                                    .getCustomModelDataComponent()
                                    .getFloats()
                                    .getFirst()
                            == MODEL,
                    "New registered template missing its model");
        }
    }

    private static ItemStack sample(Player player, int ordinal, boolean migrated) {
        var stack = new ItemStack(Material.IRON_INGOT, ordinal + 1);
        var meta = stack.getItemMeta();
        meta.displayName(Component.text("Existing " + ordinal));
        meta.lore(List.of(Component.text("Retain this lore")));
        var data = meta.getPersistentDataContainer();
        data.set(NamespacedKey.fromString("slimefun:slimefun_item"), PersistentDataType.STRING, "STEEL_INGOT");
        data.set(NamespacedKey.fromString("slimefun:item_charge"), PersistentDataType.FLOAT, 123.4567F);
        data.set(
                NamespacedKey.fromString("slimefun:owner_uuid"),
                PersistentDataType.STRING,
                player.getUniqueId().toString());
        data.set(NamespacedKey.fromString("itemsadder:opaque"), PersistentDataType.BYTE_ARRAY, new byte[] {
            0, -1, 42, 127, (byte) ordinal
        });
        var component = meta.getCustomModelDataComponent();
        component.setFloats(ordinal == 63 ? List.of(99123F) : ordinal == 0 || migrated ? List.of(MODEL) : List.of());
        component.setColors(List.of(Color.GREEN));
        component.setStrings(List.of("opaque-" + ordinal));
        component.setFlags(List.of(false, true));
        meta.setCustomModelDataComponent(component);
        stack.setItemMeta(meta);
        return stack;
    }

    private void verify() throws Exception {
        verifyMode();
        require(!phase.equals("rotated") || rotated, "Window did not rotate");
        boolean migrated = Set.of("live", "repeat", "closed", "restart").contains(phase);
        int items = 0, updated = 0;
        var expectedBackups = new HashMap<String, ItemStack>();
        var permitted = new HashMap<String, ItemStack>();
        int count = 0;
        boolean interrupted = midFlight && (phase.equals("rotated") || migrated);
        for (String name : NAMES) {
            Player player = Bukkit.getPlayerExact(name);
            require(
                    player != null && !player.isOp() && player.isOnline() && Bukkit.isOwnedByCurrentRegion(player),
                    "Bad owner");
            require(
                    player.getInventory().getStorageContents().length == 36
                            && player.getEnderChest().getSize() == 27,
                    "Expected standard Paper inventories");
            for (int ordinal = 0; ordinal < 64; ordinal++) {
                boolean ender = ordinal >= 37;
                var inventory = ender ? player.getEnderChest() : player.getInventory();
                int slot = ender ? ordinal - 37 : ordinal == 36 ? 40 : ordinal;
                ItemStack original = sample(player, ordinal, false);
                String id = "player:" + player.getUniqueId() + (ender ? ":ender-chest:" : ":inventory:") + slot;
                if (phase.equals("seed")) inventory.setItem(slot, original.clone());
                ItemStack actual = inventory.getItem(slot);
                ItemStack expected = sample(player, ordinal, migrated);
                if (ordinal > 0 && ordinal < 63) permitted.put(id, original);
                if (midFlight && phase.equals("rotated")) {
                    expected = pausedSlots.get(name + ":" + ordinal);
                    require(
                            expected.equals(original) || expected.equals(sample(player, ordinal, true)),
                            "Corrupt paused sample");
                }
                require(
                        actual != null
                                && expected.getAmount() == actual.getAmount()
                                && expected.getItemMeta()
                                        .getPersistentDataContainer()
                                        .equals(actual.getItemMeta().getPersistentDataContainer())
                                && expected.equals(actual),
                        "Incorrect slot " + id + " expected=" + expected + " actual=" + actual);
                items += actual.getAmount();
                if (!actual.equals(original)) {
                    updated++;
                    expectedBackups.put(id, original);
                }
            }
        }
        require(
                items == 4160 && updated == (phase.equals("rotated") ? paused : migrated ? 124 : 0),
                "Incorrect totals");
        if (!phase.equals("seed")) {
            var journal = Slimefun.getItemDoctorService()
                    .getResourcePackDoctor()
                    .backupPath()
                    .resolve("items.tsv");
            if (Files.exists(journal)) {
                for (String line : Files.readAllLines(journal)) {
                    var fields = line.split("\t", -1);
                    String id = new String(Base64.getDecoder().decode(fields[0]), StandardCharsets.UTF_8);
                    require(fields.length == 3 && fields[1].equals("B"), "Bad row");
                    count++;
                    ItemStack original = expectedBackups.remove(id);
                    if (interrupted && original == null) original = permitted.get(id);
                    require(
                            original != null
                                    && original.equals(DataUtils.deserializeItemStack(
                                            Base64.getDecoder().decode(fields[2]))),
                            "Missing, duplicate, or incorrect original " + id);
                }
            }
            require(expectedBackups.isEmpty(), "Missing originals " + expectedBackups.size());
        }
        require(count >= updated && count <= updated + (interrupted ? 16 : 0), "Unexpected number of before-images");
        getLogger()
                .info("NUMERIC_JOIN_PASS " + phase + " players=2 stacks=128 items=" + items + " changed=" + updated
                        + " backups=" + count);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
