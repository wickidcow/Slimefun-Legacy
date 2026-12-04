package audit;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.attributes.EnergyNetComponent;
import io.github.thebusybiscuit.slimefun4.core.attributes.Rechargeable;
import io.github.thebusybiscuit.slimefun4.core.networks.energy.EnergyNet;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.ncbpfluffybear.fluffymachines.machines.AdvancedChargingBench;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.block.data.Powerable;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable native witness. No production class, component or network is replaced. */
public final class NetworkAllocationProbe extends JavaPlugin {
    private static final Gson JSON = new GsonBuilder().serializeNulls().setPrettyPrinting().create();
    private static final List<Scenario> SCENARIOS = List.of(
            new Scenario("mixed-last-low", 0, 1, true, 0, 0, "512", false),
            new Scenario("mixed-last-high", 0, 1, false, 0, 0, "512", false),
            new Scenario("uniform-low", 0, 0, true, 0, 0, "512", false),
            new Scenario("uniform-high", 1, 1, false, 0, 0, "512", false),
            new Scenario("legacy-consumer-overcapacity", 0, 0, true, 2000, 0, "512", false),
            new Scenario("legacy-source-overcapacity-demand", 0, 0, true, 0, 0, "001024", true),
            new Scenario("legacy-source-overcapacity-no-demand", 0, 0, true, 128, 128, "001024", true));
    private final List<Map<String, Object>> results = new ArrayList<>();
    private final List<Map<String, Object>> fixtures = new ArrayList<>();
    private final List<Map<String, Object>> restartEncodings = new ArrayList<>();
    private final List<Map<String, Object>> activeEncodings = new ArrayList<>();
    private BlockDataController blocks;
    private World world;
    private boolean running;
    private String mode;
    private String runToken;
    private final String bootId = UUID.randomUUID().toString();
    private Method locationCapacity;
    private Method locationChargeable;
    private String coreSource;
    private String coreSourceField;

    @Override
    public void onEnable() {
        mode = System.getProperty("slimefun.energyProbe.mode", "");
        runToken = System.getProperty("slimefun.energyProbe.token", "");
        require(mode.equals("baseline") || mode.equals("fixed"), "Explicit baseline or fixed mode is required");
        require(runToken.matches("[0-9a-f]{64}"), "Fresh run token is required");
        try {
            Properties properties = new Properties();
            try (var input = Slimefun.class.getClassLoader().getResourceAsStream("git.properties")) {
                require(input != null, "Loaded core source properties are absent");
                properties.load(input);
            }
            coreSource = properties.getProperty("git.commit.id", "");
            coreSourceField = properties.getProperty("git.source.commit", "");
            require(coreSource.matches("[0-9a-f]{40}") && coreSource.equals(coreSourceField),
                    "Loaded core source fields disagree");
            try {
                locationCapacity = EnergyNetComponent.class.getMethod(
                        "getCapacityLong", Location.class, ASlimefunDataContainer.class);
                locationChargeable = EnergyNetComponent.class.getMethod(
                        "isChargeable", Location.class, ASlimefunDataContainer.class);
            } catch (NoSuchMethodException oldCore) {
                require(mode.equals("baseline"), "Candidate core lacks the paired location-capacity API");
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Native provenance/API admission failed", failure);
        }
        getLogger().info("Real regulator allocation witness ready in " + mode + " mode.");
    }

    @Override
    public void onDisable() {
        for (World loaded : Bukkit.getWorlds()) loaded.removePluginChunkTickets(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (running || args.length != 1 || !(args[0].equals("run") || args[0].equals("read"))) {
            sender.sendMessage("Usage: fluffynetworkprobe run|read");
            return true;
        }
        running = true;
        blocks = Slimefun.getDatabaseManager().getBlockDataController();
        world = Bukkit.getWorlds().getFirst();
        // Fixture chunks are outside spawn. Pause before loading them on either boot.
        Slimefun.getTickerTask().pauseItemTicker("ENERGY_REGULATOR");
        Slimefun.getTickerTask().pauseItemTicker("ADVANCED_CHARGING_BENCH");
        CompletableFuture<Void> phase;
        try {
            phase = args[0].equals("run") ? seed() : restart();
        } catch (Throwable failure) {
            phase = CompletableFuture.failedFuture(failure);
        }
        phase.whenComplete((unused, failure) -> owner(() -> {
            finish(args[0], failure);
            return null;
        }));
        return true;
    }

    private CompletableFuture<Void> seed() {
        return owner(() -> {
            for (int i = 0; i < SCENARIOS.size(); i++) {
                Scenario scenario = SCENARIOS.get(i);
                Fixture f = create(scenario, new Location(world, 3080 + i * 64, 64, 3080));
                exercise(scenario.name, scenario, f, false);
                retain(scenario, f);
            }
            write(getDataFolder().toPath().resolve("fixtures.json"), fixtures);
            world.save();
            return null;
        });
    }

    private Fixture create(Scenario scenario, Location origin) {
        hold(origin);
        require(blocks.getChunkData(origin.getChunk()).isDataLoaded(), "Fresh fixture chunk data is not loaded");
        Node regulator = createNode("ENERGY_REGULATOR", origin);
        Node source = createNode("MEDIUM_CAPACITOR", origin.clone().add(2, 0, 0));
        Node low = createNode("ADVANCED_CHARGING_BENCH", origin.clone().add(-2, 0, 0));
        Node high = createNode("ADVANCED_CHARGING_BENCH", origin.clone().add(0, 0, 2));
        require(low.item == high.item && low.item instanceof AdvancedChargingBench,
                "The two physical benches must use the same actual registered singleton");
        require(source.energy().getCapacityLong() == 512, "Registered medium capacitor capacity differs");
        require(regulator.item.getBlockTicker() != null && regulator.item.getBlockTicker().isSynchronized(),
                "Actual registered regulator ticker is not synchronized");
        require(low.item.getBlockTicker() != null && !low.item.getBlockTicker().isSynchronized(),
                "Registered charging bench ticker contract differs");
        low.data.setData("tier", Integer.toString(scenario.lowTier));
        high.data.setData("tier", Integer.toString(scenario.highTier));
        Block unrelated = origin.getBlock().getRelative(2, 0, 2);
        require(unrelated.getType().isAir(), "Unrelated fixture block is occupied");
        unrelated.setType(Material.CHEST, false);
        Chest chest = (Chest) unrelated.getState();
        ItemStack sentinel = new ItemStack(Material.DIAMOND, 37);
        sentinel.editMeta(meta -> {
            meta.getPersistentDataContainer().set(new NamespacedKey(this, "ledger"),
                    PersistentDataType.LONG, 9_007_199_254_741_111L);
            meta.getPersistentDataContainer().set(new NamespacedKey(this, "payload"),
                    PersistentDataType.BYTE_ARRAY, new byte[] {-1, 0, 42});
        });
        chest.getBlockInventory().setItem(11, sentinel);
        return new Fixture(origin, regulator, source, low, high, unrelated);
    }

    private Node createNode(String id, Location location) {
        SlimefunItem item = SlimefunItem.getById(id);
        require(item != null && item.getItem().getType().isBlock(), "Actual registered node unavailable: " + id);
        require(location.getBlock().getType().isAir() && StorageCacheUtils.getBlock(location) == null,
                "Fixture node is not fresh: " + id);
        location.getBlock().setType(item.getItem().getType(), false);
        SlimefunBlockData data = blocks.createBlock(location, id);
        require(data.isDataLoaded(), "Created node data is not loaded: " + id);
        BlockMenu menu = data.getBlockMenu();
        if (id.equals("ADVANCED_CHARGING_BENCH")) require(menu != null && !menu.locked(), "Bench menu unavailable");
        return new Node(item, location, data, menu);
    }

    private void exercise(String name, Scenario scenario, Fixture f, boolean afterRestart) {
        // Explicit disposable scenario initialization. Passive restart verification
        // happens before this method is called again; this is not a repair path.
        for (Node n : List.of(f.source, f.low, f.high)) n.energy().setCharge(n.location, 0L);
        clearInputs(f.low); clearInputs(f.high);
        discover(f);
        require(f.source.energy().getChargeLong(f.source.location) == 0
                && f.low.energy().getChargeLong(f.low.location) == 0
                && f.high.energy().getChargeLong(f.high.location) == 0, "Discovery consumed unseeded energy");
        List<List<Long>> warmCapacities = new ArrayList<>();
        if (mode.equals("fixed")) warmCapacities.add(capacities(f));
        if (scenario.lastLow) {
            tick(f.high);
            if (mode.equals("fixed")) warmCapacities.add(capacities(f));
            tick(f.low);
        } else {
            tick(f.low);
            if (mode.equals("fixed")) warmCapacities.add(capacities(f));
            tick(f.high);
        }
        if (mode.equals("fixed")) warmCapacities.add(capacities(f));
        long sharedCapacity = f.low.energy().getCapacityLong();
        if (mode.equals("baseline")) {
            require(sharedCapacity == 128L * (1 + (scenario.lastLow ? scenario.lowTier : scenario.highTier)),
                    "Actual warm-up ticks did not expose the predicted existing capacity bridge");
        }
        List<Long> localCapacities = mode.equals("fixed") ? capacities(f) : List.of(sharedCapacity, sharedCapacity);
        stageCharge(f.low, scenario.lowInitial, scenario.lowInitial > 128L * (1 + scenario.lowTier));
        stageCharge(f.high, scenario.highInitial, false);
        if (scenario.historicalSource) f.source.data.setData("energy-charge", scenario.sourceInitial);
        else f.source.energy().setCharge(f.source.location, Long.parseLong(scenario.sourceInitial));
        require(scenario.sourceInitial.equals(f.source.data.getData("energy-charge")), "Source fixture balance differs");
        installInputs(f.low, name + "-low"); installInputs(f.high, name + "-high");
        ItemStack[] beforeItems = allItems(f);
        Map<String, String> blockBefore = blockStates(f);
        List<String> balancesBefore = rawBalances(f);
        long totalBefore = total(f);
        long lowBefore = f.low.energy().getChargeLong(f.low.location);
        long highBefore = f.high.energy().getChargeLong(f.high.location);
        tick(f.regulator);
        long lowAllocated = f.low.energy().getChargeLong(f.low.location);
        long highAllocated = f.high.energy().getChargeLong(f.high.location);
        long sourceRemaining = f.source.energy().getChargeLong(f.source.location);
        long totalAllocated = total(f);
        List<String> balancesAllocated = rawBalances(f);
        ItemStack[] allocatedItems = allItems(f);
        Check check = new Check();
        if (mode.equals("fixed")) {
            List<Long> expectedCapacities = List.of(128L * (1 + scenario.lowTier), 128L * (1 + scenario.highTier));
            check.that("location_capacity", warmCapacities.size() == 3
                    && warmCapacities.stream().allMatch(expectedCapacities::equals)
                    && expectedCapacities.equals(capacities(f)),
                    "The paired public capacity API follows each physical tier before, between and after warm-up ticks and allocation");
        }
        check.that("allocation_inventory", Arrays.equals(beforeItems, allocatedItems),
                "Actual regulator allocation changes no native menu/chest item, amount or typed metadata");
        long expectedLow = Math.max(lowBefore, 128L * (1 + scenario.lowTier));
        long expectedHigh = Math.max(highBefore, 128L * (1 + scenario.highTier));
        check.that("location_budget", lowAllocated == expectedLow && highAllocated == expectedHigh,
                "Each physical bench receives its own tier capacity independent of the last warmed singleton tier");
        check.that("energy_total_after_allocation", totalBefore == totalAllocated,
                "Source plus consumer energy is conserved by actual regulator allocation, including legacy balances");
        if (scenario.name.equals("legacy-source-overcapacity-no-demand")) {
            check.that("legacy_source_no_write", scenario.sourceInitial.equals(f.source.data.getData("energy-charge")),
                    "No-demand allocation preserves the exact historical source string without normalization");
        }
        if (scenario.lowInitial > 128L * (1 + scenario.lowTier)) {
            check.that("legacy_consumer_no_write", Long.toString(scenario.lowInitial).equals(f.low.data.getData("energy-charge")),
                    "Full legacy over-capacity consumer is not rewritten during distribution");
        }
        ItemStack[] expectedItems = copy(beforeItems);
        AdvancedChargingBench bench = (AdvancedChargingBench) f.low.item;
        SlimefunItem batteryItem = SlimefunItem.getById("BIG_PORTABLE_CHARGER");
        Rechargeable battery = (Rechargeable) batteryItem;
        long lowCost = 10L * (1 + scenario.lowTier);
        long highCost = 10L * (1 + scenario.highTier);
        int input = bench.getInputSlots()[0];
        battery.setItemCharge(expectedItems[input], 5.0F * (1 + scenario.lowTier));
        battery.setItemCharge(expectedItems[f.low.menu.getContents().length + input], 5.0F * (1 + scenario.highTier));
        tick(f.low); tick(f.high);
        long totalAfterDebit = total(f);
        check.that("local_operation_debit", f.low.energy().getChargeLong(f.low.location) == lowAllocated - lowCost
                && f.high.energy().getChargeLong(f.high.location) == highAllocated - highCost,
                "Each actual bench ticker debits its own exact local-tier operation cost");
        check.that("local_operation_items", Arrays.equals(expectedItems, allItems(f)),
                "Whole native menus/chest equal the exact rechargeable oracle; counts, PDC and unrelated slots remain intact");
        check.that("energy_total_after_debit", totalBefore == totalAfterDebit + lowCost + highCost,
                "Final energy plus the exact two paid operation costs equals the original supply and saved balances");
        check.that("source_not_consumed_by_machine", sourceRemaining == f.source.energy().getChargeLong(f.source.location),
                "Consumer operations do not alter capacitor remainder");
        // The real core intentionally mirrors transport power into these two
        // player-head states. Preserve the complete state oracle, including
        // rotation and every unrelated block, while expecting that one property.
        Map<String, String> expectedBlocks = new LinkedHashMap<>(blockBefore);
        boolean demandPresent = lowBefore < localCapacities.get(0) || highBefore < localCapacities.get(1);
        expectHeadPower(expectedBlocks, f.regulator, demandPresent);
        expectHeadPower(expectedBlocks, f.source, true);
        check.that("world_state", expectedBlocks.equals(blockStates(f)),
                "Only the real regulator/capacitor power indication changes; every other block-data property stays exact");
        check.that("tier_identity", Integer.toString(scenario.lowTier).equals(f.low.data.getData("tier"))
                && Integer.toString(scenario.highTier).equals(f.high.data.getData("tier")), "Per-location upgrade data remains exact");
        if (mode.equals("fixed")) {
            check.that("location_capacity_after_operations", localCapacities.equals(capacities(f)),
                    "Real paid operations do not change either physical location's capacity");
        }
        require(topology(f), "The actual regulator topology changed during the witness");
        Map<String, Object> observation = new LinkedHashMap<>();
        observation.put("shared_capacity_at_allocation", sharedCapacity);
        observation.put("location_capacities", localCapacities);
        observation.put("warmup_location_capacities", warmCapacities);
        observation.put("location_capacities_after_operations", mode.equals("fixed") ? capacities(f) : List.of());
        observation.put("capacity_method_owner", mode.equals("fixed") ? capacityOwner(f.low) : "legacy-no-argument");
        observation.put("low_tier", scenario.lowTier); observation.put("high_tier", scenario.highTier);
        observation.put("warm_last", scenario.lastLow ? "low" : "high");
        observation.put("source_is_historical_raw_fixture", scenario.historicalSource);
        observation.put("balances_before", balancesBefore); observation.put("balances_after_allocation", balancesAllocated);
        observation.put("balances_after_operations", rawBalances(f));
        observation.put("total_before", totalBefore); observation.put("total_after_allocation", totalAllocated);
        observation.put("total_after_operations", totalAfterDebit);
        observation.put("expected_operation_costs", List.of(lowCost, highCost));
        observation.put("expected_consumer_balances", List.of(expectedLow, expectedHigh));
        observation.put("expected_remainder_if_allocated", totalBefore - expectedLow - expectedHigh);
        observation.put("blocks_before", blockBefore); observation.put("blocks_expected", expectedBlocks);
        observation.put("blocks_after", blockStates(f));
        observation.put("menu_before", encode(beforeItems)); observation.put("menu_after_allocation", encode(allocatedItems));
        observation.put("charged_slots", List.of(input, f.low.menu.getContents().length + input));
        observation.put("menu_expected", encode(expectedItems));
        observation.put("menu_after", encode(allItems(f))); observation.put("inventory_lengths", lengths(f));
        record(name, check, observation);
        if (afterRestart) activeEncodings.add(Map.of("name", name, "expected", encode(expectedItems), "actual", encode(allItems(f))));
        f.low.menu.markDirty(); f.high.menu.markDirty();
    }

    private String capacityOwner(Node node) {
        try {
            require(locationCapacity != null && locationChargeable != null, "Paired core API is unavailable");
            Class<?> declaring = node.item.getClass().getMethod(
                    "getCapacityLong", Location.class, ASlimefunDataContainer.class).getDeclaringClass();
            require(declaring == AdvancedChargingBench.class,
                    "Candidate requires the actual registered Fluffy bench's paired location-capacity override");
            return declaring.getName();
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Paired addon capacity override is unavailable", failure);
        }
    }

    private List<Long> capacities(Fixture fixture) {
        return List.of(capacity(fixture.low), capacity(fixture.high));
    }

    private long capacity(Node node) {
        capacityOwner(node);
        try {
            Object result = locationCapacity.invoke(node.energy(), node.location, node.data);
            require(result instanceof Long && (Long) result > 0, "Invalid native per-location capacity");
            require(Boolean.TRUE.equals(locationChargeable.invoke(node.energy(), node.location, node.data)),
                    "Native bench read admission refuses its physical location");
            return (Long) result;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Native per-location API invocation failed", failure);
        }
    }

    private static Map<String, Object> loadedSource(Class<?> type) throws Exception {
        Path path = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
        require(Files.isRegularFile(path), "Loaded source is not a JAR");
        try (var input = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
            require(input != null, "Loaded class resource absent");
            return Map.of("path", path.toString(), "sha256", hash(Files.readAllBytes(path)),
                    "size", Files.size(path), "class_name", type.getName(), "class_sha256", hash(input.readAllBytes()));
        }
    }

    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private void clearInputs(Node n) {
        AdvancedChargingBench bench = (AdvancedChargingBench) n.item;
        for (int slot : bench.getInputSlots()) n.menu.replaceExistingItem(slot, null);
    }

    private void installInputs(Node n, String name) {
        SlimefunItem item = SlimefunItem.getById("BIG_PORTABLE_CHARGER");
        require(item instanceof Rechargeable, "Registered rechargeable oracle unavailable");
        ItemStack input = ItemStack.deserializeBytes(item.getItem().serializeAsBytes());
        require(((Rechargeable) item).getMaxItemCharge(input) >= 20, "Registered battery capacity is insufficient");
        input.editMeta(meta -> {
            meta.getPersistentDataContainer().set(new NamespacedKey(this, "owner"), PersistentDataType.STRING, name);
            meta.getPersistentDataContainer().set(new NamespacedKey(this, "ledger"), PersistentDataType.LONG, 9_007_199_254_741_111L);
            meta.getPersistentDataContainer().set(new NamespacedKey(this, "payload"), PersistentDataType.BYTE_ARRAY, new byte[] {-1, 0, 42});
        });
        ((Rechargeable) item).setItemCharge(input, 0);
        int[] slots = ((AdvancedChargingBench) n.item).getInputSlots();
        n.menu.replaceExistingItem(slots[0], input);
        ItemStack sentinel = new ItemStack(Material.DIRT, 13);
        sentinel.editMeta(meta -> meta.getPersistentDataContainer().set(new NamespacedKey(this, "sentinel"),
                PersistentDataType.STRING, name + "-unrelated"));
        n.menu.replaceExistingItem(slots[1], sentinel);
    }

    private void stageCharge(Node node, long charge, boolean historical) {
        if (historical) node.data.setData("energy-charge", Long.toString(charge));
        else node.energy().setCharge(node.location, charge);
        require(node.energy().getChargeLong(node.location) == charge, "Per-node initial charge differs");
    }

    private void discover(Fixture f) {
        for (int tick = 0; tick < 30 && !topology(f); tick++) tick(f.regulator);
        require(topology(f), "Actual regulator did not discover two benches and one capacitor");
    }

    private boolean topology(Fixture f) {
        EnergyNet network = Slimefun.getNetworkManager().getNetworkFromRegulator(f.regulator.location, EnergyNet.class).orElse(null);
        return network != null && network.getRegulator().equals(f.regulator.location)
                && network.getConsumers().size() == 2 && network.getCapacitors().size() == 1 && network.getGenerators().isEmpty()
                && network.getConsumers().get(f.low.location) == f.low.item && network.getConsumers().get(f.high.location) == f.high.item
                && network.getCapacitors().get(f.source.location) == f.source.item;
    }

    private void tick(Node node) {
        require(Bukkit.isPrimaryThread(), "Actual ticker must run on the owner thread");
        require(StorageCacheUtils.getBlock(node.location) == node.data, "Captured physical node is no longer authoritative");
        if (node.menu != null) require(StorageCacheUtils.getMenu(node.location) == node.menu && !node.menu.locked(),
                "Captured menu is no longer authoritative/unlocked");
        node.item.getBlockTicker().tick(node.location.getBlock(), node.item, node.data);
        if (node.menu != null) node.menu.markDirty();
    }

    private void retain(Scenario scenario, Fixture f) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", scenario.name); row.put("x", f.origin.getBlockX()); row.put("y", f.origin.getBlockY()); row.put("z", f.origin.getBlockZ());
        row.put("seed_pid", ProcessHandle.current().pid()); row.put("seed_boot_id", bootId);
        row.put("mode", mode); row.put("run_token", runToken); row.put("nodes", nodeState(f));
        row.put("blocks", blockStates(f)); row.put("menu", encode(allItems(f))); row.put("inventory_lengths", lengths(f));
        fixtures.add(row);
    }

    private CompletableFuture<Void> restart() throws Exception {
        List<Map<String, Object>> saved = JSON.fromJson(Files.readString(getDataFolder().toPath().resolve("fixtures.json")),
                new TypeToken<List<Map<String, Object>>>() {}.getType());
        require(saved != null && saved.size() == SCENARIOS.size(), "Complete independent seed evidence required");
        require(saved.stream().allMatch(row -> mode.equals(row.get("mode")) && runToken.equals(row.get("run_token"))
                && !bootId.equals(row.get("seed_boot_id"))), "Persisted fixtures belong to another mode, run or JVM");
        List<Fixture> restored = new ArrayList<>();
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (Map<String, Object> row : saved) {
            chain = chain.thenCompose(unused -> owner(() -> {
                Location origin = new Location(world, ((Number) row.get("x")).intValue(), ((Number) row.get("y")).intValue(),
                        ((Number) row.get("z")).intValue());
                hold(origin);
                List<SlimefunBlockData> data = new ArrayList<>();
                for (Location l : List.of(origin, origin.clone().add(2, 0, 0), origin.clone().add(-2, 0, 0), origin.clone().add(0, 0, 2))) {
                    SlimefunBlockData blockData = blocks.getBlockData(l);
                    require(blockData != null, "Persisted network node is missing");
                    if (!blockData.isDataLoaded()) blocks.loadBlockData(blockData);
                    data.add(blockData);
                }
                return data;
            })).thenCompose(data -> waitUntil(() -> data.stream().allMatch(SlimefunBlockData::isDataLoaded)
                    && data.get(2).getBlockMenu() != null && data.get(3).getBlockMenu() != null, 100).thenCompose(unused -> owner(() -> {
                List<Node> nodes = data.stream().map(d -> new Node(SlimefunItem.getById(d.getSfId()), d.getLocation(), d, d.getBlockMenu())).toList();
                Fixture f = new Fixture(nodes.getFirst().location, nodes.get(0), nodes.get(1), nodes.get(2), nodes.get(3),
                        nodes.getFirst().location.getBlock().getRelative(2, 0, 2));
                restored.add(f);
                Check check = new Check();
                check.that("fresh_jvm", ((Number) row.get("seed_pid")).longValue() != ProcessHandle.current().pid()
                        && !bootId.equals(row.get("seed_boot_id")), "Persistence uses a separate native JVM");
                check.that("node_data", row.get("nodes").equals(nodeState(f)), "All exact raw energy strings, local tiers and machine IDs persist");
                check.that("world_state", row.get("blocks").equals(blockStates(f)), "Physical node and unrelated block states persist");
                check.that("inventory_layout", ((List<?>) row.get("inventory_lengths")).stream().map(v -> ((Number) v).intValue()).toList().equals(lengths(f)),
                        "The two native menu roles and physical chest retain their individual slot boundaries");
                check.that("native_inventory", Arrays.equals(decode(strings(row.get("menu"))), allItems(f)),
                        "All native menu/chest slots, quantities, complete components and typed PDC persist");
                List<String> actual = encode(allItems(f));
                restartEncodings.add(Map.of("name", row.get("name"), "seed", row.get("menu"), "restart", actual));
                record("restart-" + row.get("name"), check, Map.of("seed_pid", row.get("seed_pid"), "verify_pid", ProcessHandle.current().pid(),
                        "seed_boot_id", row.get("seed_boot_id"), "verify_boot_id", bootId,
                        "nodes", nodeState(f), "inventory_lengths", lengths(f)));
                return (Void) null;
            })));
        }
        return chain.thenCompose(unused -> owner(() -> {
            write(getDataFolder().toPath().resolve("restart-encodings.json"), restartEncodings);
            // Every original afterimage is checked before the explicit fresh-scenario replay.
            for (int i = 0; i < SCENARIOS.size(); i++) {
                Scenario scenario = SCENARIOS.get(i);
                require(scenario.name.equals(saved.get(i).get("name")), "Scenario identity/order differs");
                exercise("replay-" + scenario.name, scenario, restored.get(i), true);
            }
            write(getDataFolder().toPath().resolve("restart-active-encodings.json"), activeEncodings);
            world.save();
            return null;
        }));
    }

    private Map<String, Object> nodeState(Fixture f) {
        Map<String, Object> state = new LinkedHashMap<>();
        for (Node n : List.of(f.regulator, f.source, f.low, f.high)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", n.data.getSfId()); row.put("energy-charge", n.data.getData("energy-charge")); row.put("tier", n.data.getData("tier"));
            state.put(key(n.location.getBlock()), row);
        }
        return state;
    }

    private Map<String, String> blockStates(Fixture f) {
        Map<String, String> state = new LinkedHashMap<>();
        for (Block b : List.of(f.regulator.location.getBlock(), f.source.location.getBlock(), f.low.location.getBlock(),
                f.high.location.getBlock(), f.unrelated)) state.put(key(b), b.getBlockData().getAsString());
        return state;
    }

    private void expectHeadPower(Map<String, String> expected, Node node, boolean powered) {
        var data = Bukkit.createBlockData(expected.get(key(node.location.getBlock())));
        require(data.getMaterial() == Material.PLAYER_HEAD && data instanceof Powerable,
                "Expected actual core player-head power indicator");
        Powerable head = (Powerable) data;
        head.setPowered(powered);
        expected.put(key(node.location.getBlock()), head.getAsString());
    }

    private List<String> rawBalances(Fixture f) {
        return Arrays.asList(f.source.data.getData("energy-charge"), f.low.data.getData("energy-charge"), f.high.data.getData("energy-charge"));
    }

    private long total(Fixture f) {
        return Math.addExact(f.source.energy().getChargeLong(f.source.location),
                Math.addExact(f.low.energy().getChargeLong(f.low.location), f.high.energy().getChargeLong(f.high.location)));
    }

    private ItemStack[] allItems(Fixture f) {
        ItemStack[] low = f.low.menu.getContents(); ItemStack[] high = f.high.menu.getContents();
        ItemStack[] chest = ((Chest) f.unrelated.getState()).getBlockInventory().getContents();
        ItemStack[] joined = new ItemStack[low.length + high.length + chest.length];
        System.arraycopy(low, 0, joined, 0, low.length); System.arraycopy(high, 0, joined, low.length, high.length);
        System.arraycopy(chest, 0, joined, low.length + high.length, chest.length);
        return copy(joined);
    }

    private List<Integer> lengths(Fixture f) {
        return List.of(f.low.menu.getContents().length, f.high.menu.getContents().length,
                ((Chest) f.unrelated.getState()).getBlockInventory().getSize());
    }

    private Chunk hold(Location location) {
        Chunk chunk = world.getChunkAt(location.getBlockX() >> 4, location.getBlockZ() >> 4);
        chunk.addPluginChunkTicket(this);
        require(chunk.getPluginChunkTickets().contains(this), "Fixture chunk ticket unavailable");
        blocks.getChunkData(chunk);
        return chunk;
    }

    private void record(String name, Check check, Map<String, Object> observation) {
        Map<String, Object> row = new LinkedHashMap<>(); row.put("name", name);
        row.put("passed", check.rows.stream().allMatch(r -> Boolean.TRUE.equals(r.get("passed"))));
        row.put("assertions", check.rows); row.put("observation", observation); results.add(row);
        getLogger().info("FLUFFY_NETWORK_CASE " + name + " " + row.get("passed"));
    }

    private void finish(String phase, Throwable failure) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("phase", phase); report.put("at", Instant.now().toString()); report.put("pid", ProcessHandle.current().pid());
        report.put("mode", mode); report.put("run_token", runToken); report.put("boot_id", bootId);
        report.put("core_source", coreSource); report.put("core_source_field", coreSourceField);
        report.put("software", Bukkit.getName()); report.put("minecraft", Bukkit.getMinecraftVersion());
        report.put("server_version", Bukkit.getVersion()); report.put("java", System.getProperty("java.version"));
        try {
            report.put("loaded_binaries", Map.of(
                    "core", loadedSource(Slimefun.class), "network", loadedSource(EnergyNet.class),
                    "component", loadedSource(EnergyNetComponent.class),
                    "bench", loadedSource(AdvancedChargingBench.class), "probe", loadedSource(getClass())));
        } catch (Exception provenanceFailure) {
            if (failure == null) failure = provenanceFailure;
            else failure.addSuppressed(provenanceFailure);
        }
        report.put("cases", results); report.put("registered_synchronized_tickers", Map.of(
                "ENERGY_REGULATOR", SlimefunItem.getById("ENERGY_REGULATOR").getBlockTicker().isSynchronized(),
                "ADVANCED_CHARGING_BENCH", SlimefunItem.getById("ADVANCED_CHARGING_BENCH").getBlockTicker().isSynchronized()));
        report.put("passed", failure == null && !results.isEmpty() && results.stream().allMatch(row -> Boolean.TRUE.equals(row.get("passed"))));
        if (failure != null) { report.put("fatal", failure.toString()); failure.printStackTrace(); }
        write(getDataFolder().toPath().resolve(phase + "-result.json"), report);
        getLogger().info("FLUFFY_NETWORK_PHASE " + phase + " " + report.get("passed")); running = false;
    }

    private CompletableFuture<Void> waitUntil(BooleanSupplier condition, int remaining) {
        return owner(condition::getAsBoolean).thenCompose(done -> {
            if (done) return CompletableFuture.completedFuture(null);
            if (remaining <= 0) return CompletableFuture.failedFuture(new IllegalStateException("Native load timed out"));
            CompletableFuture<Void> delay = new CompletableFuture<>();
            Bukkit.getScheduler().runTaskLater(this, () -> delay.complete(null), 1);
            return delay.thenCompose(unused -> waitUntil(condition, remaining - 1));
        });
    }

    private <T> CompletableFuture<T> owner(Supplier<T> task) {
        CompletableFuture<T> result = new CompletableFuture<>();
        Runnable work = () -> { try { result.complete(task.get()); } catch (Throwable failure) { result.completeExceptionally(failure); } };
        if (Bukkit.isPrimaryThread()) work.run(); else Bukkit.getScheduler().runTask(this, work);
        return result;
    }

    private static String key(Block b) { return b.getX() + "," + b.getY() + "," + b.getZ(); }
    private static ItemStack[] copy(ItemStack[] items) { return Arrays.stream(items).map(i -> i == null ? null : i.clone()).toArray(ItemStack[]::new); }
    private static boolean empty(ItemStack item) { return item == null || item.getType().isAir() || item.getAmount() == 0; }
    private static List<String> encode(ItemStack[] items) { return Arrays.stream(items).map(i -> empty(i) ? "" : Base64.getEncoder().encodeToString(i.serializeAsBytes())).toList(); }
    private static List<String> strings(Object list) { return ((List<?>) list).stream().map(v -> (String) v).toList(); }
    private static ItemStack[] decode(List<String> encoded) { return encoded.stream().map(v -> v.isEmpty() ? null : ItemStack.deserializeBytes(Base64.getDecoder().decode(v))).toArray(ItemStack[]::new); }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }
    private static void write(Path path, Object value) {
        try {
            Files.createDirectories(path.getParent()); Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(temporary, JSON.toJson(value) + "\n"); Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception failure) { throw new IllegalStateException("Evidence write failed", failure); }
    }
    private record Scenario(String name, int lowTier, int highTier, boolean lastLow, long lowInitial, long highInitial,
                            String sourceInitial, boolean historicalSource) {}
    private record Node(SlimefunItem item, Location location, SlimefunBlockData data, BlockMenu menu) {
        EnergyNetComponent energy() { return (EnergyNetComponent) item; }
    }
    private record Fixture(Location origin, Node regulator, Node source, Node low, Node high, Block unrelated) {}
    private static final class Check {
        private final List<Map<String, Object>> rows = new ArrayList<>();
        void that(String id, boolean value, String detail) { rows.add(Map.of("id", id, "passed", value, "detail", detail)); }
    }
}
