package io.github.wickidcow.validation;

import com.google.gson.GsonBuilder;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.SlimefunItems;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable native proof of the shared commit boundary, without simulating a player or drop handler. */
public final class NativeRuneOutputProbe extends JavaPlugin implements Listener {
    private static final String WORLD = "rune-output-probe-world";
    private static final NamespacedKey OWNER = new NamespacedKey("rune_probe", "owner");
    private static final NamespacedKey PAYLOAD = new NamespacedKey("rune_probe", "payload");
    private static final NamespacedKey LISTENER = new NamespacedKey("rune_probe", "remove_listener");
    private final Map<String, Object> cases = new LinkedHashMap<>();
    private final Map<String, String> captures = new LinkedHashMap<>();
    private final List<String> failures = new ArrayList<>();
    private boolean started;
    private String token;
    private String source;
    private String version;
    private Method commit;
    private Trial current;

    @Override
    public void onEnable() {
        token = System.getProperty("sfl.native.rune.token", "");
        UUID.fromString(token);
        require(
                Bukkit.getWorld(WORLD) != null && Bukkit.getOnlinePlayers().isEmpty(),
                "Disposable empty world required");
        version = Slimefun.instance().getPluginMeta().getVersion();
        Properties git = new Properties();
        try (InputStream input = Slimefun.instance().getResource("git.properties")) {
            require(input != null, "Core provenance absent");
            git.load(input);
            source = git.getProperty("git.source.commit", "");
            require(
                    source.matches("[0-9a-f]{40}")
                            && source.equals(git.getProperty("git.commit.id"))
                            && source.equals(System.getProperty("sfl.native.rune.source")),
                    "Core source mismatch");
            require(version.equals(System.getProperty("sfl.native.rune.version")), "Core version mismatch");
            require(
                    Bukkit.getName().equals(System.getProperty("sfl.native.rune.software"))
                            && Bukkit.getMinecraftVersion().equals(System.getProperty("sfl.native.rune.minecraft"))
                            && Bukkit.getVersion()
                                    .startsWith(System.getProperty("sfl.native.rune.minecraft") + "-"
                                            + System.getProperty("sfl.native.rune.build") + "-"),
                    "Native platform mismatch");
            Class<?> transaction = Class.forName(
                    "io.github.thebusybiscuit.slimefun4.implementation.items.magical.runes.RuneOutputTransaction",
                    true,
                    Slimefun.class.getClassLoader());
            commit = transaction.getDeclaredMethod(
                    "commit",
                    Item.class,
                    Item.class,
                    ItemStack.class,
                    ItemStack.class,
                    ItemStack.class,
                    Location.class);
            commit.setAccessible(true);
            Files.createDirectories(getDataFolder().toPath());
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot initialize exact native rune proof", failure);
        }
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof org.bukkit.command.ConsoleCommandSender) || started || args.length != 0) return false;
        started = true;
        World world = Bukkit.getWorld(WORLD);
        Runnable run = () -> {
            Map<String, Object> ticket = new LinkedHashMap<>();
            Chunk chunk = null;
            boolean acquired = false;
            boolean released = false;
            try {
                chunk = world.getChunkAt(0, 0);
                ticket.put("world", chunk.getWorld().getName());
                ticket.put("x", chunk.getX());
                ticket.put("z", chunk.getZ());
                acquired = chunk.addPluginChunkTicket(this);
                require(acquired, "Rune probe chunk ticket was not acquired");
                for (String ritual : List.of("enchantment", "soulbound")) {
                    for (String mode : List.of("cancelled", "accepted_one", "accepted_many", "remove_listener")) {
                        trial(ritual, mode, new Location(world, 8.5, 80, 8.5));
                    }
                }
            } catch (Throwable failure) {
                failures.add(failure.toString());
                getLogger().log(java.util.logging.Level.SEVERE, "RUNE_OUTPUT_PROBE unexpected failure", failure);
            } finally {
                current = null;
                // Release on the owning callback, including on trial failure. Keep both failures
                // if cleanup also fails. The runner still inspects both logs after shutdown.
                if (acquired) {
                    try {
                        released = chunk.removePluginChunkTicket(this);
                        require(released, "Rune probe chunk ticket was not released");
                    } catch (Throwable failure) {
                        failures.add("Chunk ticket release: " + failure);
                        getLogger()
                                .log(java.util.logging.Level.SEVERE, "RUNE_OUTPUT_PROBE ticket release failed", failure);
                    }
                }
                ticket.put("acquired", acquired);
                ticket.put("released_before_result", released);
                writeResult(ticket);
            }
        };
        if (Slimefun.getSchedulerService().isFolia()) {
            Bukkit.getRegionScheduler().runDelayed(this, world, 0, 0, ignored -> run.run(), 1L);
        } else {
            Bukkit.getScheduler().runTaskLater(this, run, 1L);
        }
        return true;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void spawn(ItemSpawnEvent event) {
        Trial trial = current;
        if (trial == null || !trial.output.equals(event.getEntity().getItemStack())) return;
        trial.spawnEvents++;
        trial.spawned = event.getEntity();
        if (trial.mode.equals("cancelled")) {
            event.setCancelled(true);
            trial.cancelledEvent = true;
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void removed(EntityRemoveEvent event) {
        Trial trial = current;
        if (trial == null || !trial.mode.equals("remove_listener") || event.getEntity() != trial.target) return;
        require(Slimefun.getSchedulerService().isOwnedByCurrentRegion(trial.rune), "Removal listener rune owner");
        ItemStack changed = trial.rune.getItemStack().clone();
        changed.editMeta(meta -> meta.getPersistentDataContainer().set(LISTENER, PersistentDataType.LONG, 73L));
        trial.rune.setItemStack(changed);
        trial.listenerValue = changed.clone();
        trial.removeEvents++;
    }

    private void trial(String ritual, String mode, Location location) throws Exception {
        String name = ritual + "_" + mode;
        int amount = mode.equals("accepted_one") ? 1 : 3;
        ItemStack runeStack =
                (ritual.equals("enchantment") ? SlimefunItems.ENCHANTMENT_RUNE : SlimefunItems.SOULBOUND_RUNE).clone();
        runeStack.setAmount(amount);
        ItemStack targetStack = new ItemStack(Material.DIAMOND_SWORD);
        targetStack.editMeta(meta -> {
            meta.displayName(Component.text("Legacy rune fixture • 保留", TextColor.color(0x7FAACC)));
            meta.lore(List.of(Component.text("Custom player lore"), Component.text("Typed data must survive")));
            meta.getPersistentDataContainer()
                    .set(OWNER, PersistentDataType.STRING, UUID.randomUUID().toString());
            meta.getPersistentDataContainer().set(PAYLOAD, PersistentDataType.BYTE_ARRAY, new byte[] {0, 7, -1, 42});
        });
        runeStack.editMeta(meta -> meta.getPersistentDataContainer().set(PAYLOAD, PersistentDataType.INTEGER, 271));
        Item rune = spawnInput(location, runeStack);
        Item target = spawnInput(location, targetStack);
        ItemStack beforeRune = rune.getItemStack().clone();
        ItemStack beforeTarget = target.getItemStack().clone();
        ItemStack output = beforeTarget.clone();
        if (ritual.equals("enchantment")) output.addEnchantment(Enchantment.UNBREAKING, 1);
        else SlimefunUtils.setSoulbound(output, true);
        Trial trial = new Trial(mode, rune, target, output);
        Map<String, Object> result = new LinkedHashMap<>();
        String runeId = rune.getUniqueId().toString();
        String targetId = target.getUniqueId().toString();
        byte[] originalRune = capture(name + "-rune-before", beforeRune);
        byte[] originalTarget = capture(name + "-target-before", beforeTarget);
        current = trial;
        try {
            require(
                    Slimefun.getSchedulerService().isOwnedByCurrentRegion(rune)
                            && Slimefun.getSchedulerService().isOwnedByCurrentRegion(target),
                    "Inputs owner-local");
            boolean accepted = (boolean) commit.invoke(null, rune, target, beforeRune, beforeTarget, output, location);
            require(trial.spawnEvents == 1 && trial.spawned != null, "Exactly one native output spawn event");
            result.put("ritual", ritual);
            result.put("mode", mode);
            result.put("runes_before", amount);
            result.put("spawn_events", trial.spawnEvents);
            result.put("native_cancelled_event", trial.cancelledEvent);
            result.put("target_uuid", targetId);
            result.put("rune_uuid", runeId);
            result.put("owned", true);
            if (mode.equals("cancelled")) {
                require(
                        !accepted && rune.isValid() && target.isValid() && !trial.spawned.isValid(),
                        "Cancellation conserves native entities");
                require(
                        runeId.equals(rune.getUniqueId().toString())
                                && targetId.equals(target.getUniqueId().toString()),
                        "Original identities retained");
                require(
                        Arrays.equals(originalRune, capture(name + "-rune-after", rune.getItemStack()))
                                && Arrays.equals(
                                        originalTarget, capture(name + "-target-after", target.getItemStack())),
                        "Cancelled input bytes unchanged");
                result.put("input_bytes_preserved", true);
                result.put("runes_after", amount);
                result.put("valid_outputs", 0);
                result.put("target_removed", false);
                result.put("rune_removed", false);
            } else {
                require(accepted && !target.isValid() && trial.spawned.isValid(), "Accepted output replaces target");
                require(Slimefun.getSchedulerService().isOwnedByCurrentRegion(trial.spawned), "Output owner-local");
                require(
                        Arrays.equals(
                                output.serializeAsBytes(), capture(name + "-output", trial.spawned.getItemStack())),
                        "Output components and typed data preserved");
                require(amount == 1 ? !rune.isValid() : rune.isValid(), "Exactly one rune consumed");
                if (amount > 1) {
                    ItemStack expected = beforeRune.clone();
                    expected.setAmount(amount - 1);
                    if (mode.equals("remove_listener")) {
                        require(
                                trial.removeEvents == 1 && trial.listenerValue != null,
                                "Native target-removal callback executed");
                        expected.editMeta(
                                meta -> meta.getPersistentDataContainer().set(LISTENER, PersistentDataType.LONG, 73L));
                        require(trial.listenerValue.equals(expected), "Listener observed committed rune count");
                        result.put("native_remove_events", trial.removeEvents);
                        result.put("listener_change_preserved", true);
                    }
                    require(
                            Arrays.equals(
                                    expected.serializeAsBytes(), capture(name + "-rune-after", rune.getItemStack())),
                            "Remaining rune bytes preserve current metadata");
                }
                result.put("output_bytes_preserved", true);
                result.put("runes_after", amount - 1);
                result.put("valid_outputs", 1);
                result.put("target_removed", true);
                result.put("rune_removed", amount == 1);
            }
            result.put("completed", true);
            cases.put(name, result);
        } finally {
            current = null;
            for (Item entity : new Item[] {rune, target, trial.spawned}) {
                if (entity != null && Slimefun.getSchedulerService().isOwnedByCurrentRegion(entity) && entity.isValid())
                    entity.remove();
            }
        }
    }

    private Item spawnInput(Location location, ItemStack stack) {
        return location.getWorld().dropItem(location, stack.clone(), entity -> {
            entity.setGravity(false);
            entity.setPickupDelay(32767);
        });
    }

    private byte[] capture(String name, ItemStack stack) throws Exception {
        byte[] bytes = stack.serializeAsBytes();
        Files.write(getDataFolder().toPath().resolve(name + ".bin"), bytes);
        captures.put(
                name + ".bin",
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        return bytes;
    }

    private void writeResult(Map<String, Object> ticket) {
        Map<String, Object> result = new LinkedHashMap<>();
        String status = failures.isEmpty() && cases.size() == 8 ? "PASS" : "FAIL";
        result.put("schema", 1);
        result.put("status", status);
        result.put("token", token);
        result.put("core_source", source);
        result.put("core_version", version);
        result.put("software", Bukkit.getName());
        result.put("minecraft", Bukkit.getMinecraftVersion());
        result.put("server_version", Bukkit.getVersion());
        result.put("folia", Slimefun.getSchedulerService().isFolia());
        result.put("scope", "native_shared_rune_output_transaction");
        result.put("chunk_ticket", ticket);
        result.put("cases", cases);
        result.put("captures", captures);
        result.put("failures", failures);
        write("result.json", result);
        getLogger().info("RUNE_OUTPUT_PROBE " + status);
    }

    @Override
    public void onDisable() {
        if (started)
            write(
                    "normal-shutdown.json",
                    Map.of("token", token, "server_stopping", Bukkit.getServer().isStopping()));
    }

    private void write(String name, Object data) {
        try {
            Path path = getDataFolder().toPath().resolve(name);
            Files.writeString(
                    path, new GsonBuilder().setPrettyPrinting().create().toJson(data) + "\n");
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot retain native rune evidence", failure);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static final class Trial {
        final String mode;
        final Item rune;
        final Item target;
        final ItemStack output;
        Item spawned;
        ItemStack listenerValue;
        int spawnEvents;
        int removeEvents;
        boolean cancelledEvent;

        Trial(String mode, Item rune, Item target, ItemStack output) {
            this.mode = mode;
            this.rune = rune;
            this.target = target;
            this.output = output;
        }
    }
}
