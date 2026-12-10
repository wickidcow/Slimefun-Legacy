package io.github.wickidcow.validation;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.java.JavaPlugin;

/** Only for an isolated Paper test world built by run.py. */
public final class UpgradeLoad extends JavaPlugin implements Listener {
    private final List<Double> active = new ArrayList<>();
    private final List<Double> idle = new ArrayList<>();
    private final List<Double> live = new ArrayList<>();
    private boolean prior;
    private boolean baseline;
    private boolean seeded;
    private boolean offVerified;
    private boolean measuring;
    private boolean complete;
    private World world;

    @Override
    public void onEnable() {
        if (!Files.isRegularFile(Path.of("disposable-upgrade.enabled"))
                || !Bukkit.getIp().equals("127.0.0.1")
                || !Bukkit.getWorlds().getFirst().getName().equals("rp-doctor-world")) {
            throw new IllegalStateException("Expected a disposable upgrade test world");
        }
        world = Bukkit.getWorlds().getFirst();
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTask(this, () -> world.getChunkAt(0, 0).addPluginChunkTicket(this));
    }

    @EventHandler
    public void sample(ServerTickEndEvent event) {
        var doctor = Slimefun.getItemDoctorService().getResourcePackDoctor();
        boolean running = doctor.isSweepActive();
        if (running || prior) {
            active.add(event.getTickDuration());
        } else if (baseline && idle.size() < 100) {
            idle.add(event.getTickDuration());
            if (idle.size() == 100) getLogger().info("UPGRADE_IDLE_DONE");
        }
        prior = running;
        if (measuring) {
            live.add(event.getTickDuration());
            if (!doctor.isNumericStorageRefreshActive() || running) {
                measuring = false;
                getLogger().severe("RESOURCE_PACK_DOCTOR_PROBE_FAIL unexpected live window state");
            } else if (liveCount(256)) {
                // Checking counters avoids repeated inventory scans in the timed ticks.
                // Compare every stack, empty slot and quantity after disabling live repair.
                measuring = false;
                complete = true;
                getLogger().info("UPGRADE_LIVE_DONE repaired=256");
            }
        }
    }

    private static boolean liveCount(int expected) {
        return Slimefun.getItemDoctorService().getResourcePackDoctor().status().contains(
                "Live physical chunks since startup (events): repaired " + expected + ", not ready 0, failures 0.");
    }

    private void triggerChunkListener() throws Exception {
        if (!Bukkit.isPrimaryThread() || !world.isChunkLoaded(0, 0)) {
            throw new IllegalStateException("Expected a loaded owner chunk");
        }
        RegisteredListener target = null;
        for (var handler : ChunkLoadEvent.getHandlerList().getRegisteredListeners()) {
            if (handler.getPlugin() == Slimefun.instance() && handler.getListener().getClass().getName().equals(
                    "io.github.thebusybiscuit.slimefun4.core.services.stability.ResourcePackDoctorListener")) {
                if (target != null) throw new IllegalStateException("Duplicate Doctor chunk listener");
                target = handler;
            }
        }
        if (target == null) throw new IllegalStateException("Missing Doctor chunk listener");
        // Synthetic event on a real loaded chunk. Never broadcast a fake load to other plugins.
        target.callEvent(new ChunkLoadEvent(world.getChunkAt(0, 0), false));
    }

    private void liveBarrels(boolean seed, boolean updated) {
        int total = 0;
        for (int barrel = 0; barrel < 16; barrel++) {
            var block = world.getBlockAt(barrel, 91, 0);
            if (seed) {
                if (!block.getType().isAir()) throw new IllegalStateException("Live fixture collision");
                block.setType(Material.BARREL, false);
            }
            var inventory = ((Barrel) block.getState(false)).getInventory();
            if (inventory.getSize() != 27) throw new IllegalStateException("Unexpected barrel size");
            for (int slot = 0; slot < inventory.getSize(); slot++) {
                if (slot >= 16) {
                    if (inventory.getItem(slot) != null) throw new IllegalStateException("Unexpected live stack");
                    continue;
                }
                int id = 2048 + 16 * barrel + slot;
                var expected = fixture(id, updated);
                if (seed) inventory.setItem(slot, expected);
                var actual = inventory.getItem(slot);
                if (!expected.equals(actual)) throw new IllegalStateException("Live inventory mismatch at " + id);
                total += actual.getAmount();
            }
        }
        if (total != 2176) throw new IllegalStateException("Live quantity mismatch");
    }

    private static ItemStack fixture(int id, boolean updated) {
        var item = new ItemStack(Material.IRON_INGOT, 1 + id % 16);
        var meta = item.getItemMeta();
        var data = meta.getPersistentDataContainer();
        data.set(NamespacedKey.fromString("slimefun:slimefun_item"), PersistentDataType.STRING, "STEEL_INGOT");
        data.set(NamespacedKey.fromString("slimefun:item_charge"), PersistentDataType.FLOAT, 123.4567F);
        data.set(NamespacedKey.fromString("upgrade_probe:slot"), PersistentDataType.INTEGER, id);
        if (updated) {
            var component = meta.getCustomModelDataComponent();
            component.setFloats(List.of(2200080F));
            meta.setCustomModelDataComponent(component);
        }
        item.setItemMeta(meta);
        return item;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender) || args.length != 1) return false;
        try {
            var doctor = Slimefun.getItemDoctorService().getResourcePackDoctor();
            String phase = args[0];
            if (phase.equals("live-start")) {
                if (!offVerified || measuring || complete || !doctor.isNumericStorageRefreshActive()
                        || doctor.isSweepActive() || !active.isEmpty() || !liveCount(0)) {
                    throw new IllegalStateException("Expected a fresh live window without a sweep");
                }
                liveBarrels(false, false);
                measuring = true;
                triggerChunkListener();
                return true;
            }
            if (doctor.isNumericStorageRefreshActive() || doctor.isSweepActive()) {
                throw new IllegalStateException("Expected idle Doctor and no live handlers");
            }
            if (phase.equals("live-seed")) {
                if (seeded || !active.isEmpty() || !liveCount(0)) throw new IllegalStateException("Not idle");
                seeded = true;
                liveBarrels(true, false);
                triggerChunkListener();
                Bukkit.getScheduler().runTaskLater(this, () -> {
                    try {
                        if (doctor.isNumericStorageRefreshActive() || doctor.isSweepActive()
                                || !active.isEmpty() || !liveCount(0)) throw new IllegalStateException("Window changed");
                        liveBarrels(false, false);
                        offVerified = true;
                        getLogger().info("UPGRADE_LIVE_OFF unchanged=256");
                    } catch (Exception ex) {
                        getLogger().log(java.util.logging.Level.SEVERE, "RESOURCE_PACK_DOCTOR_PROBE_FAIL", ex);
                    }
                }, 20L);
                return true;
            }
            if (phase.equals("baseline")) {
                baseline = true;
                return true;
            }
            boolean seed = phase.equals("seed");
            boolean repaired = phase.equals("updated") || phase.equals("restart") || phase.equals("live");
            if (!seed && !repaired && !phase.equals("preview")) return false;
            int total = 0;
            for (int barrel = 0; barrel < 128; barrel++) {
                var block = world.getBlockAt(barrel % 16, 90, barrel / 16);
                if (seed) {
                    if (!block.getType().isAir()) throw new IllegalStateException("Fixture collision");
                    block.setType(Material.BARREL, false);
                }
                var inventory = ((Barrel) block.getState()).getInventory();
                for (int slot = 0; slot < inventory.getSize(); slot++) {
                    if (slot >= 16) {
                        if (inventory.getItem(slot) != null) throw new IllegalStateException("Unexpected extra stack");
                        continue;
                    }
                    int id = 16 * barrel + slot;
                    ItemStack expected = fixture(id, repaired);
                    if (seed) inventory.setItem(slot, expected);
                    var actual = inventory.getItem(slot);
                    if (!expected.equals(actual)) throw new IllegalStateException("Inventory mismatch at " + id);
                    total += actual.getAmount();
                }
            }
            if (total != 17408) throw new IllegalStateException("Quantity mismatch");
            if (phase.equals("live")) {
                if (!complete || live.size() <= 10 || !active.isEmpty() || !liveCount(256)) {
                    throw new IllegalStateException("Unexpected live measurements or repairs");
                }
                liveBarrels(false, true);
                Files.writeString(Path.of("live.json"), "{\"active\":" + active + ",\"idle\":" + idle
                        + ",\"live\":" + live + ",\"world\":\"" + world.getUID() + "\"}", StandardOpenOption.CREATE_NEW);
                getLogger().info("UPGRADE_LIVE_VERIFIED stacks=256 amount=2176 live=off sweep=off");
            }
            if (phase.equals("updated") || phase.equals("restart") || phase.equals("preview")) {
                if (phase.equals("restart") ? !active.isEmpty() : active.size() < 10) {
                    throw new IllegalStateException("Unexpected sweep samples " + active.size());
                }
                Files.writeString(Path.of(phase + ".json"), "{\"active\":" + active + ",\"idle\":" + idle + "}",
                        StandardOpenOption.CREATE_NEW);
            }
            if (!seed) world.removePluginChunkTicket(0, 0, this);
            getLogger().info("UPGRADE_PASS " + phase + " stacks=2048 amount=" + total);
        } catch (Exception ex) {
            getLogger().log(java.util.logging.Level.SEVERE, "RESOURCE_PACK_DOCTOR_PROBE_FAIL", ex);
        }
        return true;
    }
}
