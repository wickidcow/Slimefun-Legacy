package io.github.wickidcow.validation;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.destroystokyo.paper.event.server.ServerTickStartEvent;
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
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Only for an isolated Paper test world built by run.py. */
public final class UpgradeLoad extends JavaPlugin implements Listener {
    private final List<Double> active = new ArrayList<>();
    private final List<Double> idle = new ArrayList<>();
    private boolean prior;
    private boolean baseline;
    private World world;
    // Disposable diagnostics only. Never access Bukkit objects from the sampler.
    private record Tick(long started, int tick) {}
    private volatile Tick current;
    private Thread sampler;

    @EventHandler
    public void startTick(ServerTickStartEvent event) {
        current = new Tick(System.nanoTime(), event.getTickNumber());
    }

    @Override
    public void onDisable() {
        if (sampler != null) sampler.interrupt();
    }

    private void observe(Thread server, String boot) {
        for (int i = 0; i < 6000; i++) {
            try {
                Thread.sleep(35);
                Tick tick = current;
                if (tick == null) continue;
                long ms = (System.nanoTime() - tick.started()) / 1_000_000L;
                if (ms < 120) continue;
                StackTraceElement[] frames = server.getStackTrace();
                if (tick != current || frames.length == 0) continue;
                StringBuilder sample = new StringBuilder("TICK " + tick.tick() + " " + ms + "ms\n");
                for (StackTraceElement frame : frames) {
                    sample.append(frame.getClassName()).append('.').append(frame.getMethodName())
                            .append(':').append(frame.getLineNumber()).append('\n');
                }
                Files.writeString(Path.of("tick-" + boot + ".log"), sample, StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
            } catch (InterruptedException stop) {
                return;
            } catch (java.io.IOException problem) {
                throw new IllegalStateException(problem);
            }
        }
    }


    @Override
    public void onEnable() {
        if (!Files.isRegularFile(Path.of("disposable-upgrade.enabled"))
                || !Bukkit.getIp().equals("127.0.0.1")
                || !Bukkit.getWorlds().getFirst().getName().equals("rp-doctor-world")) {
            throw new IllegalStateException("Expected a disposable upgrade test world");
        }
        String boot = System.getProperty("fixture.boot");
        if (boot == null || !boot.matches("[123]")) throw new IllegalStateException("Expected a boot number");
        Thread server = Thread.currentThread();
        sampler = Thread.ofPlatform().name("DisposableSampler").daemon().start(() -> observe(server, boot));
        world = Bukkit.getWorlds().getFirst();
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTask(this, () -> world.getChunkAt(0, 0).addPluginChunkTicket(this));
    }

    @EventHandler
    public void sample(ServerTickEndEvent event) {
        current = null;
        var doctor = Slimefun.getItemDoctorService().getResourcePackDoctor();
        boolean running = doctor.isSweepActive();
        if (event.getTickDuration() >= 100) {
            getLogger().info("TICK_END " + event.getTickNumber() + " " + event.getTickDuration()
                    + " sweep=" + running + " prior=" + prior + " baseline=" + baseline);
        }
        if (running || prior) {
            active.add(event.getTickDuration());
        } else if (baseline && idle.size() < 100) {
            idle.add(event.getTickDuration());
            if (idle.size() == 100) getLogger().info("UPGRADE_IDLE_DONE");
        }
        prior = running;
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
            if (doctor.isNumericStorageRefreshActive() || doctor.isSweepActive()) {
                throw new IllegalStateException("Expected idle Doctor and no live handlers");
            }
            String phase = args[0];
            if (phase.equals("baseline")) {
                baseline = true;
                return true;
            }
            boolean seed = phase.equals("seed");
            boolean repaired = phase.equals("updated") || phase.equals("restart");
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
