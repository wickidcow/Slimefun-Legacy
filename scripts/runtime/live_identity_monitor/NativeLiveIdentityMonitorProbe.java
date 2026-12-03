package io.github.wickidcow.validation;

import com.google.gson.GsonBuilder;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ADataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Observation;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Source;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Chest;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Real native sources in a new disposable world. Never install on a production server. */
public final class NativeLiveIdentityMonitorProbe extends JavaPlugin implements Listener {
    static final String WORLD = "live-identity-probe-world";
    static final List<String> NAMES = List.of("DoctorProbeA", "DoctorProbeB");
    private final Map<String, Player> players = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Void>> ready = new ConcurrentHashMap<>();
    private final Map<String, Object> cases = new LinkedHashMap<>();
    private final AtomicInteger nativeOpens = new AtomicInteger();
    private final AtomicInteger nativeSpawns = new AtomicInteger();
    private final AtomicInteger cancelledSpawns = new AtomicInteger();
    private final AtomicInteger stoppedSessions = new AtomicInteger();
    private final AtomicBoolean cancelNextSpawn = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private LiveItemIdentityMonitor monitor;
    private World world;
    private String token;
    private String phase;
    private String source;
    private String version;
    private boolean folia;
    private byte[] templateBytes;
    private Path proof;
    private Map<String, Object> automaticOpenRepair;
    private Map<String, Object> knowledgeTome;

    @Override
    public void onEnable() {
        try {
            token = property("token");
            UUID.fromString(token);
            phase = property("phase");
            require(phase.equals("seed") || phase.equals("restart"), "Unexpected boot phase");
            world = Bukkit.getWorld(WORLD);
            require(world != null, "Disposable world is absent");
            source = property("source");
            version = property("version");
            Properties git = new Properties();
            try (InputStream input = Slimefun.instance().getResource("git.properties")) {
                require(input != null, "Core provenance missing");
                git.load(input);
            }
            require(source.matches("[0-9a-f]{40}")
                    && source.equals(git.getProperty("git.source.commit"))
                    && source.equals(git.getProperty("git.commit.id")), "Loaded core source mismatch");
            require(version.equals(Slimefun.instance().getPluginMeta().getVersion()), "Core version mismatch");
            folia = Slimefun.getSchedulerService().isFolia();
            require(Bukkit.getName().equals(property("software"))
                    && Bukkit.getMinecraftVersion().equals("26.3")
                    && Bukkit.getVersion().startsWith("26.3-" + property("build") + "-")
                    && folia == property("software").equals("Folia"), "Native runtime mismatch");
            require(!Slimefun.getItemDoctorService().isEnabled(), "Presentation repair must remain disabled");
            monitor = Slimefun.getItemDoctorService().getLiveIdentityMonitor();
            require(!monitor.snapshot().running(), "Monitor must begin disabled on each boot");
            proof = getDataFolder().toPath();
            Files.createDirectories(proof);
            for (String name : NAMES) ready.put(name, new CompletableFuture<>());
            Bukkit.getPluginManager().registerEvents(this, this);
        } catch (Throwable failure) {
            fail(failure);
            throw new IllegalStateException("Native live monitor fixture setup failed", failure);
        }
    }

    @Override
    public void onDisable() {
        if (monitor != null) monitor.stop();
        if (!started.get() || proof == null) return;
        try {
            writeJson(phase + "-shutdown.json", Map.of("token", token, "phase", phase,
                    "server_stopping", Bukkit.getServer().isStopping()));
        } catch (Exception failure) {
            getLogger().log(java.util.logging.Level.SEVERE, "LIVE_MONITOR_SHUTDOWN_FAIL", failure);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        String name = player.getName();
        if (!NAMES.contains(name)) return;
        players.put(name, player);
        int index = NAMES.indexOf(name);
        owned(player, () -> {
            player.setInvulnerable(true);
            player.setAllowFlight(true);
            player.setFlying(true);
            return null;
        }).thenCompose(ignored -> player.teleportAsync(home(index)))
                .thenCompose(moved -> {
                    require(moved, "Fixture teleport was declined");
                    return owned(player, () -> {
                        requireRegion(player, index);
                        home(index).getChunk().addPluginChunkTicket(this);
                        ready.get(name).complete(null);
                        getLogger().info("LIVE_MONITOR_PLAYER_READY " + name + " phase=" + phase);
                        return null;
                    });
                }).exceptionally(failure -> {
                    ready.get(name).completeExceptionally(failure);
                    fail(failure);
                    return null;
                });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player) || !NAMES.contains(player.getName())) return;
        try {
            requireOwned(player);
            nativeOpens.incrementAndGet();
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void cancelSpawn(ItemSpawnEvent event) {
        if (!cancelNextSpawn.compareAndSet(true, false)) return;
        require(Bukkit.isOwnedByCurrentRegion(event.getLocation()), "Cancelled spawn outside owner");
        event.setCancelled(true);
        cancelledSpawns.incrementAndGet();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(ItemSpawnEvent event) {
        if (!event.getLocation().getWorld().getName().equals(WORLD)) return;
        require(Bukkit.isOwnedByCurrentRegion(event.getLocation()), "Native spawn outside owner");
        nativeSpawns.incrementAndGet();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMerge(ItemMergeEvent event) {
        // Entity merging is outside this observation fixture. Keep each saved source independent.
        if (event.getEntity().getWorld().getName().equals(WORLD)) event.setCancelled(true);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof org.bukkit.command.ConsoleCommandSender) || args.length != 0
                || !started.compareAndSet(false, true)) return false;
        CompletableFuture.allOf(ready.values().toArray(CompletableFuture[]::new))
                .thenCompose(ignored -> prepare(0))
                .thenCompose(ignored -> prepare(1))
                .thenCompose(ignored -> disabledProof())
                .thenCompose(ignored -> playerProof())
                .thenCompose(ignored -> containerProof(0))
                .thenCompose(ignored -> containerProof(1))
                .thenCompose(ignored -> machineProof(0))
                .thenCompose(ignored -> machineProof(1))
                .thenCompose(ignored -> dropProof(0))
                .thenCompose(ignored -> dropProof(1))
                .thenCompose(ignored -> replacementProof())
                .thenCompose(ignored -> cancelledSpawnProof())
                .thenCompose(ignored -> retirementProof())
                .thenCompose(ignored -> unloadProof())
                .thenCompose(ignored -> verifyPreserved(0))
                .thenCompose(ignored -> verifyPreserved(1))
                .thenCompose(ignored -> NativeAutomaticInventoryRepairProbe.exercise(player(0), home(0)))
                .thenAccept(receipt -> automaticOpenRepair = receipt)
                .thenCompose(ignored -> NativeKnowledgeTomeProbe.exercise(this, player(0)))
                .thenAccept(receipt -> knowledgeTome = receipt)
                .whenComplete((ignored, failure) -> {
                    monitor.stop();
                    if (failure != null) fail(failure);
                    else succeed();
                });
        return true;
    }

    private CompletableFuture<Void> prepare(int index) {
        Player player = player(index);
        return owned(player, () -> {
            requireRegion(player, index);
            SlimefunItem registered = SlimefunItem.getById("COPPER_INGOT");
            require(registered != null, "COPPER_INGOT absent");
            if (templateBytes == null) templateBytes = registered.getItem().serializeAsBytes();
            require(Arrays.equals(templateBytes, registered.getItem().serializeAsBytes()), "Template changed");
            Location chestLocation = home(index).clone().add(2, 0, 0);
            Location machineLocation = home(index).clone().add(4, 0, 0);
            if (phase.equals("seed")) {
                player.getInventory().clear();
                for (int slot = 0; slot < 4; slot++) player.getInventory().setItem(slot, fixture(slot, index));
                chestLocation.getBlock().setType(Material.CHEST, false);
                Inventory chest = ((Chest) chestLocation.getBlock().getState()).getBlockInventory();
                chest.clear();
                for (int slot = 0; slot < 4; slot++) chest.setItem(slot, fixture(slot, index));
                saveOrCompare("player-" + index, inventoryBytes(player.getInventory()), true);
                saveOrCompare("chest-" + index, inventoryBytes(chest), true);
                machineLocation.getBlock().setType(Material.FURNACE, false);
            } else {
                saveOrCompare("player-" + index, inventoryBytes(player.getInventory()), false);
                saveOrCompare("chest-" + index, inventoryBytes(chest(index)), false);
                require(machineLocation.getBlock().getType() == Material.FURNACE, "Persisted machine missing");
            }
            return null;
        }).thenCompose(ignored -> awaitOwned(player, () ->
                Slimefun.getDatabaseManager().getBlockDataController()
                        .getChunkData(home(index).getChunk()).isDataLoaded(), "machine chunk load"))
                .thenCompose(ignored -> owned(player, () -> {
                    var controller = Slimefun.getDatabaseManager().getBlockDataController();
                    Location location = home(index).clone().add(4, 0, 0);
                    SlimefunBlockData data = phase.equals("seed")
                            ? controller.createBlock(location, "ELECTRIC_FURNACE")
                            : controller.getBlockDataFromCache(location);
                    require(data != null && data.isDataLoaded() && data.getBlockMenu() != null,
                            "Real persisted machine menu unavailable");
                    if (phase.equals("seed")) data.getBlockMenu().replaceExistingItem(24, fixture(2, index));
                    saveOrCompare("machine-output-" + index, stackBytes(data.getBlockMenu().getItemInSlot(24)),
                            phase.equals("seed"));
                    return data;
                })).thenCompose(data -> phase.equals("seed")
                        ? Slimefun.getDatabaseManager().getBlockDataController().saveBlockInventoryAsync(data)
                        : CompletableFuture.completedFuture(null))
                .thenCompose(ignored -> databaseBytes(index))
                .thenAccept(bytes -> {
                    try {
                        saveOrCompare("machine-row-" + index, bytes, phase.equals("seed"));
                        cases.put("persisted_baseline_region_" + index, Map.of("verified", true,
                                "phase", phase, "player_chest_machine", true));
                    } catch (Exception failure) {
                        throw new IllegalStateException(failure);
                    }
                });
    }

    private CompletableFuture<Void> disabledProof() {
        require(!monitor.snapshot().running(), "Fixture accidentally activated monitor");
        return owned(player(0), () -> {
            player(0).openInventory(chest(0));
            player(0).closeInventory();
            Item item = drop(0, fixture(2, 0));
            item.remove();
            return null;
        }).thenCompose(ignored -> delay(12)).thenAccept(ignored -> {
            require(!monitor.snapshot().running() && monitor.snapshot().observations().isEmpty(),
                    "Disabled listener observed source");
            cases.put("disabled", Map.of("native_open_and_spawn", true, "zero_observations", true));
        });
    }

    private CompletableFuture<Void> playerProof() {
        start(Source.PLAYER_STORAGE);
        return await(() -> monitor.snapshot().completedPlayerPasses() >= 2, "two player passes")
                .thenCompose(ignored -> owned(player(0), () -> {
                    requireRegion(player(0), 0);
                    saveOrCompare("player-0", inventoryBytes(player(0).getInventory()), false);
                    return null;
                })).thenCompose(ignored -> owned(player(1), () -> {
                    requireRegion(player(1), 1);
                    saveOrCompare("player-1", inventoryBytes(player(1).getInventory()), false);
                    return null;
                })).thenCompose(ignored -> finishCase("players", Source.PLAYER_STORAGE, -1));
    }

    private CompletableFuture<Void> containerProof(int index) {
        start(Source.ACCESSED_CONTAINER);
        int before = nativeOpens.get();
        return owned(player(index), () -> {
            requireRegion(player(index), index);
            Inventory stock = chest(index);
            player(index).openInventory(stock);
            require(player(index).getOpenInventory().getTopInventory().equals(stock), "Native chest did not open");
            return null;
        }).thenCompose(ignored -> await(() -> passes(Source.ACCESSED_CONTAINER) >= 1, "physical chest pass"))
                .thenCompose(ignored -> owned(player(index), () -> {
                    require(nativeOpens.get() > before, "No actual accepted open event");
                    saveOrCompare("chest-" + index, inventoryBytes(chest(index)), false);
                    player(index).closeInventory();
                    return null;
                })).thenCompose(ignored -> finishCase("container_" + index, Source.ACCESSED_CONTAINER, index));
    }

    private CompletableFuture<Void> machineProof(int index) {
        start(Source.MACHINE_MENU);
        return owned(player(index), () -> {
            requireRegion(player(index), index);
            var data = machine(index);
            var menu = data.getBlockMenu();
            menu.open(player(index));
            require(player(index).getOpenInventory().getTopInventory().equals(menu.toInventory()),
                    "Production machine menu did not open");
            return new MenuBaseline(data, inventoryBytes(menu.toInventory()), menu.captureChangeSequence());
        }).thenCompose(before -> await(() -> passes(Source.MACHINE_MENU) >= 1, "real BlockMenu pass")
                .thenCompose(ignored -> owned(player(index), () -> {
                    var data = machine(index);
                    require(data == before.data(), "Monitor replaced live machine data");
                    require(Arrays.equals(before.bytes(), inventoryBytes(data.getBlockMenu().toInventory())),
                            "Monitor changed machine inventory bytes");
                    require(before.sequence() == data.getBlockMenu().captureChangeSequence(),
                            "Monitor dirtied production menu");
                    player(index).closeInventory();
                    return null;
                }))).thenCompose(ignored -> databaseBytes(index))
                .thenAccept(bytes -> {
                    try { saveOrCompare("machine-row-" + index, bytes, false); }
                    catch (Exception failure) { throw new IllegalStateException(failure); }
                }).thenCompose(ignored -> finishCase("machine_" + index, Source.MACHINE_MENU, index));
    }

    private CompletableFuture<Void> dropProof(int index) {
        start(Source.DROPPED_ITEM);
        return owned(player(index), () -> {
            requireRegion(player(index), index);
            if (phase.equals("restart")) verifyPersistedDrop(index);
            ItemStack stock = fixture(2, index);
            Item drop = drop(index, stock);
            if (phase.equals("seed")) {
                Files.writeString(proof.resolve("drop-" + index + ".uuid"), drop.getUniqueId().toString());
                saveOrCompare("drop-" + index, stock.serializeAsBytes(), true);
            }
            return new DropBaseline(drop, stock.serializeAsBytes());
        }).thenCompose(before -> await(() -> passes(Source.DROPPED_ITEM) >= 1, "native dropped item pass")
                .thenCompose(ignored -> owned(player(index), () -> {
                    require(Bukkit.isOwnedByCurrentRegion(before.item()), "Drop verification owner mismatch");
                    require(before.item().isValid(), "Stable native drop disappeared");
                    require(Arrays.equals(before.bytes(), before.item().getItemStack().serializeAsBytes()),
                            "Monitor changed drop count or metadata");
                    if (phase.equals("restart")) before.item().remove();
                    return null;
                }))).thenCompose(ignored -> finishCase("drop_" + index, Source.DROPPED_ITEM, index));
    }

    private CompletableFuture<Void> replacementProof() {
        start(Source.ACCESSED_CONTAINER);
        return owned(player(0), () -> {
            Location point = home(0).clone().add(6, 0, 0);
            point.getBlock().setType(Material.CHEST, false);
            Inventory old = ((Chest) point.getBlock().getState()).getBlockInventory();
            old.setItem(0, fixture(0, 0));
            player(0).openInventory(old);
            player(0).closeInventory();
            point.getBlock().setType(Material.AIR, false);
            point.getBlock().setType(Material.CHEST, false);
            Inventory replacement = ((Chest) point.getBlock().getState()).getBlockInventory();
            replacement.setItem(0, fixture(3, 1));
            return inventoryBytes(replacement);
        }).thenCompose(bytes -> await(() -> unavailable(Source.ACCESSED_CONTAINER) > 0,
                        "closed replaced source rejection")
                .thenCompose(ignored -> owned(player(0), () -> {
                    Inventory replacement = ((Chest) home(0).clone().add(6, 0, 0).getBlock().getState())
                            .getBlockInventory();
                    require(Arrays.equals(bytes, inventoryBytes(replacement)), "Stale target changed replacement");
                    require(passes(Source.ACCESSED_CONTAINER) == 0, "Closed stale source was traversed");
                    player(0).openInventory(replacement);
                    return null;
                })).thenCompose(ignored -> await(() -> passes(Source.ACCESSED_CONTAINER) >= 1,
                        "new replacement source admission"))
                .thenCompose(ignored -> owned(player(0), () -> {
                    Inventory replacement = ((Chest) home(0).clone().add(6, 0, 0).getBlock().getState())
                            .getBlockInventory();
                    require(Arrays.equals(bytes, inventoryBytes(replacement)), "New source changed replacement");
                    player(0).closeInventory();
                    return null;
                }))).thenCompose(ignored -> finishCase("replacement", Source.ACCESSED_CONTAINER, 0));
    }

    private CompletableFuture<Void> cancelledSpawnProof() {
        start(Source.DROPPED_ITEM);
        int before = cancelledSpawns.get();
        return owned(player(0), () -> {
            cancelNextSpawn.set(true);
            drop(0, fixture(2, 0));
            return null;
        }).thenCompose(ignored -> delay(20)).thenCompose(ignored -> {
            require(cancelledSpawns.get() == before + 1, "Cancelled native spawn absent");
            var stats = monitor.sourceSnapshot().sources().get(Source.DROPPED_ITEM);
            require(stats.completedPasses() == 0 && stats.retainedTargets() == 0
                    && stats.observations().isEmpty(), "Cancelled drop admitted to observation");
            cases.put("cancelled_spawn", Map.of("native_event", true, "zero_admission", true));
            return stoppedProof();
        });
    }

    private CompletableFuture<Void> retirementProof() {
        start(Source.DROPPED_ITEM);
        return owned(player(0), () -> {
            Item retired = drop(0, fixture(2, 0));
            retired.remove();
            return null;
        }).thenCompose(ignored -> await(() -> unavailable(Source.DROPPED_ITEM) > 0,
                        "removed queued source cleanup"))
                .thenCompose(ignored -> owned(player(1), () -> {
                    ItemStack stock = fixture(2, 1);
                    return new DropBaseline(drop(1, stock), stock.serializeAsBytes());
                })).thenCompose(before -> await(() -> passes(Source.DROPPED_ITEM) >= 1,
                                "progress after source retirement")
                        .thenCompose(ignored -> owned(player(1), () -> {
                            require(Arrays.equals(before.bytes(), before.item().getItemStack().serializeAsBytes()),
                                    "Survivor bytes changed after retired source");
                            before.item().remove();
                            return null;
                        }))).thenCompose(ignored -> finishCase("retirement", Source.DROPPED_ITEM, 1));
    }

    private CompletableFuture<Void> unloadProof() {
        start(Source.DROPPED_ITEM);
        return NativeLiveMonitorUnload.exercise(this, world, fixture(2, 0), monitor)
                .thenCompose(receipt -> {
                    cases.put("live_unload", receipt);
                    return stoppedProof();
                });
    }

    private CompletableFuture<Void> verifyPreserved(int index) {
        return owned(player(index), () -> {
            requireRegion(player(index), index);
            saveOrCompare("player-" + index, inventoryBytes(player(index).getInventory()), false);
            saveOrCompare("chest-" + index, inventoryBytes(chest(index)), false);
            saveOrCompare("machine-output-" + index,
                    stackBytes(machine(index).getBlockMenu().getItemInSlot(24)), false);
            verifyPersistedDrop(index);
            require(Arrays.equals(templateBytes, SlimefunItem.getById("COPPER_INGOT").getItem().serializeAsBytes()),
                    "Registered template mutated");
            return null;
        }).thenCompose(ignored -> databaseBytes(index)).thenAccept(bytes -> {
            try { saveOrCompare("machine-row-" + index, bytes, false); }
            catch (Exception failure) { throw new IllegalStateException(failure); }
        });
    }

    private void verifyPersistedDrop(int index) throws Exception {
        UUID uuid = UUID.fromString(Files.readString(proof.resolve("drop-" + index + ".uuid")).trim());
        Item found = null;
        for (var entity : home(index).getChunk().getEntities()) {
            if (entity.getUniqueId().equals(uuid) && entity instanceof Item item) found = item;
        }
        require(found != null && Bukkit.isOwnedByCurrentRegion(found) && found.isValid(), "Saved drop unavailable");
        saveOrCompare("drop-" + index, found.getItemStack().serializeAsBytes(), false);
    }

    private CompletableFuture<Void> finishCase(String name, Source kind, int index) {
        var stats = monitor.sourceSnapshot().sources().get(kind);
        require(stats != null && stats.completedPasses() > 0, "Source completion proof absent: " + name);
        require(stats.schedulingFailures() == 0 && stats.capacityRejections() == 0, "Source scheduling failed");
        require(stats.observations().getOrDefault(Observation.UNAVAILABLE, 0L) == 0,
                "Native item comparison unavailable: " + name);
        List<Observation> required = switch (name) {
            case "players", "container_0", "container_1" -> List.of(Observation.MATCH,
                    Observation.PRESENTATION_ONLY_CANDIDATE, Observation.OTHER_DIFFERENCE, Observation.UNKNOWN_ID);
            case "machine_0", "machine_1", "drop_0", "drop_1", "retirement" ->
                    List.of(Observation.OTHER_DIFFERENCE);
            case "replacement" -> List.of(Observation.UNKNOWN_ID);
            default -> throw new IllegalStateException("No native classification contract for " + name);
        };
        long minimum = name.equals("players") ? 2L : 1L;
        for (Observation expected : required) {
            require(stats.observations().getOrDefault(expected, 0L) >= minimum,
                    "Seeded native classification missing: " + name + "/" + expected + "; " + stats.observations());
        }
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("source", kind.name());
        receipt.put("region", index);
        receipt.put("stats", stats);
        receipt.put("native_bytes_preserved", true);
        if (kind == Source.MACHINE_MENU) {
            receipt.put("dirty_sequence_unchanged", true);
            receipt.put("database_row_unchanged", true);
        }
        cases.put(name, receipt);
        return stoppedProof();
    }

    private CompletableFuture<Void> stoppedProof() {
        monitor.stop();
        var before = monitor.sourceSnapshot();
        require(!before.running(), "Monitor did not stop");
        return delay(12).thenAccept(ignored -> {
            var after = monitor.sourceSnapshot();
            require(!after.running() && before.equals(after), "Stopped session counters changed");
            stoppedSessions.incrementAndGet();
        });
    }

    private void start(Source kind) {
        require(!monitor.snapshot().running(), "Overlapping monitor sessions");
        require(monitor.start(8, EnumSet.of(Source.PLAYER_STORAGE, kind)), "Monitor start rejected");
    }

    private long passes(Source kind) { return monitor.sourceSnapshot().sources().get(kind).completedPasses(); }
    private long unavailable(Source kind) { return monitor.sourceSnapshot().sources().get(kind).unavailableTargets(); }

    private CompletableFuture<byte[]> databaseBytes(int index) {
        // Database-only access. Do not read Bukkit location/entity/inventory state on this executor.
        String location = LocationUtils.getLocKey(home(index).clone().add(4, 0, 0));
        var controller = Slimefun.getDatabaseManager().getBlockDataController();
        return CompletableFuture.supplyAsync(() -> {
            try {
                RecordKey key = new RecordKey(DataScope.BLOCK_INVENTORY);
                key.addCondition(FieldKey.LOCATION, location);
                key.addCondition(FieldKey.INVENTORY_SLOT, "24");
                key.addField(FieldKey.INVENTORY_ITEM);
                var method = ADataController.class.getDeclaredMethod("getData", RecordKey.class);
                method.setAccessible(true);
                @SuppressWarnings("unchecked")
                List<RecordSet> rows = (List<RecordSet>) method.invoke(controller, key);
                require(rows.size() == 1, "Exactly one persisted output row required");
                Object value = rows.getFirst().getValue(FieldKey.INVENTORY_ITEM);
                require(value instanceof byte[] || value instanceof String, "Unexpected item row representation");
                return value instanceof byte[] bytes ? bytes : ((String) value).getBytes(StandardCharsets.UTF_8);
            } catch (Exception failure) { throw new IllegalStateException(failure); }
        });
    }

    private Inventory chest(int index) {
        Location point = home(index).clone().add(2, 0, 0);
        require(Bukkit.isOwnedByCurrentRegion(point), "Chest read outside owning region");
        require(point.getBlock().getState() instanceof Chest, "Native chest missing");
        Chest state = (Chest) point.getBlock().getState();
        require(state.getLootTable() == null, "Fixture unexpectedly has loot");
        return state.getBlockInventory();
    }

    private SlimefunBlockData machine(int index) {
        Location point = home(index).clone().add(4, 0, 0);
        require(Bukkit.isOwnedByCurrentRegion(point), "Machine read outside owner");
        var data = Slimefun.getDatabaseManager().getBlockDataController().getBlockDataFromCache(point);
        require(data != null && data.isDataLoaded() && !data.isPendingRemove() && data.getBlockMenu() != null,
                "Production machine no longer available");
        return data;
    }

    private Item drop(int index, ItemStack stock) {
        Location point = home(index).clone().add(0, 1, 2);
        require(Bukkit.isOwnedByCurrentRegion(point), "Drop creation outside owner");
        return world.dropItem(point, stock, item -> {
            item.setGravity(false);
            item.setVelocity(new org.bukkit.util.Vector());
            item.setPickupDelay(Integer.MAX_VALUE);
            item.setUnlimitedLifetime(true);
        });
    }

    private ItemStack fixture(int variant, int index) {
        ItemStack stack = ItemStack.deserializeBytes(templateBytes);
        stack.setAmount(11 + variant * 7 + index);
        if (variant == 1) stack.editMeta(meta -> {
            Component name = meta.displayName();
            require(name != null, "Template lacks a name");
            meta.displayName(name.decoration(TextDecoration.BOLD,
                    name.decoration(TextDecoration.BOLD) != TextDecoration.State.TRUE));
        });
        if (variant == 2) stack.editMeta(meta -> meta.getPersistentDataContainer().set(
                new NamespacedKey("liveidentityprobe", "typed_owner"), PersistentDataType.LONG, 1009L + index));
        if (variant == 3) stack.editMeta(meta -> meta.getPersistentDataContainer().set(
                new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING, "UNREGISTERED_PROBE_ID"));
        return stack;
    }

    private Location home(int index) { return new Location(world, index == 0 ? 4.5 : 8196.5, 80, index == 0 ? 4.5 : 8196.5); }
    private Player player(int index) { return players.get(NAMES.get(index)); }

    private void requireRegion(Player player, int index) {
        requireOwned(player);
        require(Bukkit.isOwnedByCurrentRegion(home(index)), "Player does not own fixture source");
        if (folia) require(!Bukkit.isGlobalTickThread() && !Bukkit.isOwnedByCurrentRegion(home(1 - index)),
                "Native fixtures are not in distinct Folia regions");
    }

    private static void requireOwned(Player player) {
        require(Bukkit.isOwnedByCurrentRegion(player), "Player access outside entity owner");
        require(player.isOnline(), "Fixture player disconnected");
    }

    private <T> CompletableFuture<T> owned(Player player, Callable<T> action) {
        CompletableFuture<T> result = new CompletableFuture<>();
        try {
            var task = Slimefun.getSchedulerService().runFor(player, () -> {
                try {
                    requireOwned(player);
                    result.complete(action.call());
                } catch (Throwable failure) { result.completeExceptionally(failure); }
            }, () -> result.completeExceptionally(new IllegalStateException("Fixture player retired")));
            if (task.isCancelled()) result.completeExceptionally(new IllegalStateException("Owner task rejected"));
        } catch (Throwable failure) { result.completeExceptionally(failure); }
        return result;
    }

    private CompletableFuture<Void> awaitOwned(Player player, BooleanSupplier condition, String label) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        pollOwned(player, condition, label, 0, result);
        return result;
    }

    private void pollOwned(Player player, BooleanSupplier condition, String label, int tries, CompletableFuture<Void> result) {
        owned(player, condition::getAsBoolean).whenComplete((ok, failure) -> {
            if (failure != null) result.completeExceptionally(failure);
            else if (ok) result.complete(null);
            else if (tries >= 200) result.completeExceptionally(new IllegalStateException("Timed out: " + label));
            else delay(2).thenRun(() -> pollOwned(player, condition, label, tries + 1, result));
        });
    }

    private CompletableFuture<Void> await(BooleanSupplier condition, String label) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        AtomicInteger tries = new AtomicInteger();
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> {
            try {
                if (condition.getAsBoolean()) { task.cancel(); result.complete(null); }
                else if (tries.incrementAndGet() > 200) throw new IllegalStateException("Timed out: " + label);
            } catch (Throwable failure) { task.cancel(); result.completeExceptionally(failure); }
        }, 1, 2);
        return result;
    }

    private CompletableFuture<Void> delay(long ticks) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        Bukkit.getGlobalRegionScheduler().runDelayed(this, ignored -> result.complete(null), ticks);
        return result;
    }

    private static byte[] inventoryBytes(Inventory inventory) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(inventory.getSize());
            for (int slot = 0; slot < inventory.getSize(); slot++) {
                byte[] item = stackBytes(inventory.getItem(slot));
                out.writeInt(item.length);
                out.write(item);
            }
        }
        return bytes.toByteArray();
    }

    private static byte[] stackBytes(ItemStack item) {
        return item == null || item.getType().isAir() ? new byte[0] : item.serializeAsBytes();
    }

    private void saveOrCompare(String label, byte[] bytes, boolean seed) throws Exception {
        Path path = proof.resolve(label + ".bin");
        if (seed) {
            require(!Files.exists(path), "Refusing to replace original fixture evidence");
            Files.write(path, bytes);
        } else require(Files.exists(path) && Arrays.equals(Files.readAllBytes(path), bytes),
                "Native count/metadata preservation failed: " + label);
    }

    private void succeed() {
        try {
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("schema", 1);
            report.put("status", "PASS");
            report.put("token", token);
            report.put("phase", phase);
            report.put("core_source", source);
            report.put("core_version", version);
            report.put("software", Bukkit.getName());
            report.put("server_version", Bukkit.getVersion());
            report.put("folia", folia);
            report.put("two_connected_players", players.size() == 2);
            report.put("distinct_regions", folia);
            report.put("native_open_events", nativeOpens.get());
            report.put("native_spawn_events", nativeSpawns.get());
            report.put("stopped_sessions", stoppedSessions.get());
            report.put("cases", cases);
            report.put("automatic_open_repair", automaticOpenRepair);
            report.put("knowledge_tome_transfer", knowledgeTome);
            writeJson(phase + "-result.json", report);
            getLogger().info("LIVE_IDENTITY_MONITOR_PASS phase=" + phase + " token=" + token);
        } catch (Throwable failure) { fail(failure); }
    }

    private void fail(Throwable failure) {
        if (monitor != null) monitor.stop();
        getLogger().log(java.util.logging.Level.SEVERE, "LIVE_IDENTITY_MONITOR_FAIL", failure);
        try {
            Path folder = getDataFolder().toPath();
            Files.createDirectories(folder);
            Files.writeString(folder.resolve((phase == null ? "setup" : phase) + "-failure.txt"), failure.toString());
        } catch (Exception ignored) { /* The native failure log remains a hard rejection. */ }
    }

    private void writeJson(String name, Object data) throws Exception {
        Files.writeString(proof.resolve(name), new GsonBuilder().setPrettyPrinting().create().toJson(data) + "\n");
    }

    private static String property(String name) { return System.getProperty("sfl.live.monitor." + name, ""); }
    static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }
    private record MenuBaseline(SlimefunBlockData data, byte[] bytes, long sequence) {}
    private record DropBaseline(Item item, byte[] bytes) {}
}
