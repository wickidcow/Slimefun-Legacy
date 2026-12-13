package io.github.wickidcow.validation;

import com.google.gson.Gson;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.attributes.UniversalDataTrait;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.DataUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.core.config.CuriositiesConfig;
import io.github.thebusybiscuit.slimefun4.core.guide.SlimefunGuideMode;
import io.github.thebusybiscuit.slimefun4.core.networks.cargo.CargoNet;
import io.github.thebusybiscuit.slimefun4.core.services.stability.ItemDoctorReport;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Rotation;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.GlowItemFrame;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.io.BukkitObjectOutputStream;

/** Synthetic fixture on real Paper/Folia; never install on a production server. */
public final class ResourcePackDoctorProbe extends JavaPlugin {
    private static final String OWNER = "11111111-2222-3333-4444-555555555555";
    private static final String BACKPACK = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
    private static final String UNIVERSAL = "bbbbbbbb-cccc-dddd-eeee-ffffffffffff";
    private static final String LEGACY_UNIVERSAL = "cccccccc-dddd-eeee-ffff-111111111111";
    private static final String HELD_BACKPACK = "dddddddd-eeee-ffff-1111-222222222222";
    private static final String VIRTUAL_MENU = "eeeeeeee-ffff-1111-2222-333333333333";
    private static final float MODEL = 2200080F;
    private static final int NUMERIC_FIXTURE_SLOTS = 16;
    private static final int FAR_CHUNK = 512;
    private static final int FAR_BLOCK = FAR_CHUNK << 4;
    private static final int SYNC_CHUNK = 768;
    private static final int SYNC_BLOCK = (SYNC_CHUNK << 4) + 8;
    private PlayerBackpack heldBackpack;
    private ResourcePackPlayerProbe playerProbe;
    private final IdentityProbeRunner.Admission identityRuns = new IdentityProbeRunner.Admission();

    @Override
    public void onEnable() {
        if (Files.exists(getDataFolder().toPath().resolve("players.enabled"))) {
            playerProbe = new ResourcePackPlayerProbe(this);
            Bukkit.getPluginManager().registerEvents(playerProbe, this);
        }
        // Empty Paper servers need not retain spawn chunks. Keep only the near fixture
        // loaded before Doctor resumes; the far fixture stays unloaded until requested.
        at(0, 0, 1L, () -> Bukkit.getWorlds().getFirst().getChunkAt(0, 0).addPluginChunkTicket(this));
    }

    @Override
    public void onDisable() {
        // Invalidate immediately; never wait for an owner callback or touch native world/item state here.
        identityRuns.disable();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1) return false;
        if (args[0].startsWith("player-")) {
            return playerProbe != null && playerProbe.command(args[0]);
        }
        if (args[0].equals("identity") || args[0].equals("identity-restart")) {
            try {
                beginIdentity(args[0], args[0].equals("identity-restart"));
            } catch (Throwable failure) {
                fail(failure);
            }
            return true; // The final continuation, never this command callback, publishes terminal PASS.
        }
        at(0, 0, 20L, () -> {
            try {
                Files.createDirectories(getDataFolder().toPath());
                switch (args[0]) {
                    case "fresh-defaults-first", "fresh-defaults-restart" ->
                        verifyFreshModelDefaults(2200080, 2200001, 2200003, 2300000, false);
                    case "fresh-defaults-custom" -> verifyFreshModelDefaults(0, 2200001, 73421, 2300000, false);
                    case "fresh-defaults-missing" -> verifyFreshModelDefaults(0, 0, 0, 0, true);
                    case "quickshop-api" -> verifyQuickShopPublicRuntime();
                    case "quickshop-db-prepare", "quickshop-numeric-prepare", "quickshop-pair-prepare" -> {
                        if (args[0].startsWith("quickshop-pair-")) QuickShopPairProbe.requireIsolation(this);
                        prepareQuickShopDisposableSqlFixture(args[0]);
                        return;
                    }
                    case "quickshop-pair-veto",
                            "quickshop-pair-apply",
                            "quickshop-pair-rollback",
                            "quickshop-pair-partial",
                            "quickshop-pair-recover" -> {
                        changeQuickShopPair(args[0]);
                        return;
                    }
                    case "quickshop-trade-seed",
                            "quickshop-trade-baseline",
                            "quickshop-trade-baseline-restart",
                            "quickshop-trade-candidate",
                            "quickshop-trade-candidate-restart",
                            "quickshop-pair-before",
                            "quickshop-pair-reopen",
                            "quickshop-pair-restored",
                            "quickshop-pair-mixed",
                            "quickshop-pair-recovered",
                            "quickshop-db-restart",
                            "quickshop-numeric-preview",
                            "quickshop-numeric-checkpoint",
                            "quickshop-numeric-active",
                            "quickshop-numeric-resume",
                            "quickshop-numeric-restart",
                            "quickshop-numeric-idempotent" -> verifyQuickShopDisposableSqlFixture(args[0], null);
                    case "identity-output-restart" ->
                        ItemIdentityProbe.verifyOutputRestart(getDataFolder().toPath());
                    case "prepare" -> {
                        prepare();
                        at(FAR_CHUNK, FAR_CHUNK, 1L, () -> {
                            chest(FAR_BLOCK, FAR_BLOCK).getBlockInventory().setItem(0, expected("old-0"));
                            pass("prepare");
                        });
                        return;
                    }
                    case "numeric-seed" -> {
                        prepareNumericRefresh();
                        at(FAR_CHUNK, FAR_CHUNK, 1L, () -> {
                            chest(FAR_BLOCK + 8, FAR_BLOCK + 8)
                                    .getBlockInventory()
                                    .setItem(0, expected("old-0"));
                            seedNumericFrame(FAR_BLOCK + 4, FAR_BLOCK + 4, true, "far");
                            seedNumericFrame(FAR_BLOCK + 6, FAR_BLOCK + 4, false, "far-regular");
                            // Leave this chest unloaded throughout the subsequent configured sweep.
                            at(SYNC_CHUNK, SYNC_CHUNK, 1L, () -> {
                                var remote = chest(SYNC_BLOCK, SYNC_BLOCK).getBlockInventory();
                                var bronze = configuredBronze();
                                remote.setItem(0, modeled(bronze, List.of(0F, 42.25F), true));
                                remote.setItem(1, modeled(bronze, List.of(MODEL, 1F), true));
                                pass("numeric-seed");
                            });
                        });
                        return;
                    }
                    case "numeric-preview" -> verifyNumericCheckpoint(false);
                    case "numeric-checkpoint" -> verifyNumericCheckpoint(true);
                    case "upgrade-once", "upgrade-restarted", "upgrade-off" -> {
                        idle();
                        var doctor = Slimefun.getItemDoctorService().getResourcePackDoctor();
                        require(!doctor.isNumericStorageRefreshActive() && doctor.status().contains("repair OFF"),
                                "Numeric upgrade listener or storage adapter unexpectedly active");
                        require(doctor.backupPath() != null && Files.isRegularFile(
                                doctor.backupPath().resolve("numeric-refresh.sha256")), "Saved upgrade lost its backup");
                    }
                    case "upgrade-live" -> {
                        idle();
                        var doctor = Slimefun.getItemDoctorService().getResourcePackDoctor();
                        require(doctor.isNumericStorageRefreshActive() && doctor.status().contains("repair ON"),
                                "Explicit live upgrade authorization missing");
                    }
                    case "numeric-verified" -> verifyNumericRefresh();
                    case "sync-seed" -> seedConfiguredSync();
                    case "sync-preview", "sync-applied", "sync-repeated", "sync-verified" ->
                        verifyConfiguredSync(args[0]);
                    case "sync-reopened" -> {
                        verifyConfiguredSync(args[0]);
                        verifyDeferredSync(args[0], false);
                        return;
                    }
                    case "sync-live", "sync-off", "sync-armed" -> {
                        idle();
                        var doctor = Slimefun.getItemDoctorService().getResourcePackDoctor();
                        String status = doctor.status();
                        verifySyncStatus(args[0], status);
                        require(status.contains("sync: checkpoint ready")
                                        && doctor.isNumericStorageRefreshActive() == !args[0].equals("sync-off"),
                                "Configured sync live window did not follow explicit authorization");
                        if (args[0].equals("sync-armed")) {
                            verifyDeferredSync(args[0], true);
                            return;
                        }
                    }
                    case "numeric-lazy" -> {
                        // Simulate a delayed normal loader in the disposable
                        // fixture, using two real registered machine menus.
                        prepareMachine(12, 8);
                        prepareMachine(13, 8);
                        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
                        var location = new Location(Bukkit.getWorlds().getFirst(), 12, 80, 8);
                        var cold = blocks.getBlockDataFromCache(location);
                        require(cold != null && cold.isDataLoaded(), "Cold fixture was not initially saved");
                        Slimefun.getTickerTask().disableTicker(location);
                        var setMenu = cold.getClass()
                                .getDeclaredMethod(
                                        "setBlockMenu", me.mrCookieSlime.Slimefun.api.inventory.BlockMenu.class);
                        setMenu.setAccessible(true);
                        setMenu.invoke(cold, new Object[] {null});
                        var setLoaded = com.xzavier0722.mc.plugin.slimefun4.storage.controller.ADataContainer.class
                                .getDeclaredMethod("setIsDataLoaded", boolean.class);
                        setLoaded.setAccessible(true);
                        setLoaded.invoke(cold, false);
                        var chunk = blocks.getChunkData(location.getChunk());
                        Bukkit.getPluginManager()
                                .callEvent(
                                        new com.xzavier0722.mc.plugin.slimefun4.storage.event
                                                .SlimefunChunkDataLoadEvent(chunk));
                        at(0, 0, 60L, () -> {
                            verifyMachine(13, 8);
                            require(
                                    !cold.isDataLoaded() && cold.getBlockMenu() == null,
                                    "Doctor forced a cold cached record to load");
                            require(
                                    expected("old-0")
                                            .equals(readSlot(
                                                            blocks,
                                                            DataScope.BLOCK_INVENTORY,
                                                            FieldKey.LOCATION,
                                                            machineLocation(12, 8),
                                                            24)
                                                    .getItemStack(FieldKey.INVENTORY_ITEM)),
                                    "Cold cached row was rewritten without a live owner");
                            blocks.loadBlockData(cold);
                            require(
                                    cold.isDataLoaded() && cold.getBlockMenu() != null,
                                    "Normal delayed inventory load failed");
                            at(0, 0, 60L, () -> {
                                verifyMachine(12, 8);
                                verifyMachine(13, 8);
                                pass("numeric-lazy");
                            });
                        });
                        return;
                    }
                    case "numeric-lazy-restart" -> {
                        idle();
                        verifyMachine(12, 8);
                        verifyMachine(13, 8);
                    }
                    case "numeric-cargo" -> {
                        var input = seedNumericCargo(10, "CARGO_NODE_INPUT", false);
                        var output = seedNumericCargo(12, "CARGO_NODE_OUTPUT_ADVANCED", true);
                        at(0, 0, 60L, () -> {
                            verifyNumericCargo(input.data(), input.network(), input.oldFilter(), false);
                            verifyNumericCargo(output.data(), output.network(), output.oldFilter(), true);
                            Slimefun.getNetworkManager().unregisterNetwork(input.network());
                            Slimefun.getNetworkManager().unregisterNetwork(output.network());
                            pass("numeric-cargo");
                        });
                        return;
                    }
                    case "numeric-cargo-restart" -> {
                        idle();
                        verifyNumericCargoRestart(10, false);
                        verifyNumericCargoRestart(12, true);
                    }
                    case "numeric-idempotent" -> {
                        verifyNumericRefresh();
                        require(
                                Slimefun.getItemDoctorService().getLastReport().getItemModelRepairs() == 0,
                                "Repeated numeric sweep changed already current stacks");
                    }
                    case "numeric-deferred" -> {
                        var world = Bukkit.getWorlds().getFirst();
                        require(!world.isChunkLoaded(FAR_CHUNK, FAR_CHUNK), "Far numeric fixture must start unloaded");
                        at(FAR_CHUNK, FAR_CHUNK, 1L, () -> {
                            world.getChunkAt(FAR_CHUNK, FAR_CHUNK).addPluginChunkTicket(this);
                            at(FAR_CHUNK, FAR_CHUNK, 60L, () -> {
                                require(
                                        expected("clean-0")
                                                .equals(chest(FAR_BLOCK + 8, FAR_BLOCK + 8)
                                                        .getBlockInventory()
                                                        .getItem(0)),
                                        "Deferred numeric chest was not refreshed");
                                verifyNumericFrame("far", true);
                                verifyNumericFrame("far-regular", false);
                                pass("numeric-deferred");
                            });
                        });
                        return;
                    }
                    case "preview" -> verifyPreview();
                    case "checkpoint" -> verifyCheckpoint();
                    case "installed" -> verifyInstalled();
                    case "menus-prepare" -> {
                        prepareMachine(10, 8);
                        prepareVirtualMenu();
                        at(FAR_CHUNK, FAR_CHUNK, 1L, () -> {
                            prepareMachine(FAR_BLOCK + 2, FAR_BLOCK);
                            pass("menus-prepare");
                        });
                        return;
                    }
                    case "menus-verified" -> {
                        idle();
                        verifyMachine(10, 8);
                        verifyVirtualMenu();
                        require(
                                Slimefun.getItemDoctorService().getLastReport().getFailures() == virtualDeferrals(),
                                "Unexpected failure count in loaded-menu cleanup");
                        at(FAR_CHUNK, FAR_CHUNK, 1L, () -> {
                            verifyMachine(FAR_BLOCK + 2, FAR_BLOCK);
                            pass("menus-verified");
                        });
                        return;
                    }
                    case "ownership-prepare" -> {
                        prepareOwnedBackpack();
                        return;
                    }
                    case "ownership-deferred" -> verifyOwnedBackpackDeferred();
                    case "uninstalled" -> verifyUninstalled();
                    case "restarted" -> {
                        idle();
                        verifyContents();
                        if (Files.exists(getDataFolder().toPath().resolve("ownership-prepare.pass"))) {
                            require(
                                    expected("clean-0")
                                            .equals(read(
                                                    Slimefun.getDatabaseManager()
                                                            .getProfileDataController(),
                                                    DataScope.BACKPACK_INVENTORY,
                                                    FieldKey.BACKPACK_ID,
                                                    HELD_BACKPACK)),
                                    "Restart did not safely repair the previously gameplay-owned backpack");
                            require(
                                    Slimefun.getItemDoctorService()
                                                    .getLastReport()
                                                    .getFailures()
                                            == virtualDeferrals(),
                                    "Restart still reports a deferred backpack");
                        }
                        require(
                                !CuriositiesConfig.getConfig().getBoolean("resource-pack.enabled"),
                                "Restart re-enabled Legacy delivery");
                        require(
                                "external"
                                        .equals(CuriositiesConfig.getConfig()
                                                .getString("resource-pack.ownership-mode")),
                                "Restart replaced the external pack owner");
                    }
                    case "deferred" -> {
                        var world = Bukkit.getWorlds().getFirst();
                        require(
                                !world.isChunkLoaded(FAR_CHUNK, FAR_CHUNK),
                                "Deferred vanilla fixture must start unloaded");
                        at(FAR_CHUNK, FAR_CHUNK, 1L, () -> {
                            world.getChunkAt(FAR_CHUNK, FAR_CHUNK).addPluginChunkTicket(this);
                            at(FAR_CHUNK, FAR_CHUNK, 20L, () -> {
                                try {
                                    require(
                                            expected("clean-0")
                                                    .equals(chest(FAR_BLOCK, FAR_BLOCK)
                                                            .getBlockInventory()
                                                            .getItem(0)),
                                            "Chunk-load cleanup did not repair the deferred chest");
                                    pass("deferred");
                                } catch (Throwable failure) {
                                    fail(failure);
                                }
                            });
                        });
                        return;
                    }
                    default -> throw new IllegalArgumentException("Unknown probe action");
                }
                pass(args[0]);
            } catch (Throwable failure) {
                fail(failure);
            }
        });
        return true;
    }

    private void beginIdentity(String action, boolean restart) {
        // Select the world exactly once. Every owner entry validates this same object and UUID.
        var world = Bukkit.getWorlds().getFirst();
        UUID worldId = world.getUID();
        String runId = UUID.randomUUID().toString();
        Path folder = getDataFolder().toPath();
        Path marker = folder.resolve(action + ".pass");
        Path temporary = folder.resolve(action + ".pass.pending-" + runId);
        Path timingFile = folder.resolve(action + "-timings.json");
        var timing = new IdentityProbeTiming(
                action, runId, System::nanoTime, message -> getLogger().info(message));
        var sequence = ItemIdentityProbe.sequence(folder, restart);
        var work = new IdentityProbeWork() {
            private boolean initialize = true;
            private boolean policy = !restart;

            @Override
            public boolean hasNext() {
                return initialize || policy || sequence.hasNext();
            }

            @Override
            public String stage() {
                return initialize ? "fixture-initialize" : policy ? "crafting-restrictions" : sequence.stage();
            }

            @Override
            public String itemId() {
                return initialize || policy ? "" : sequence.itemId();
            }

            @Override
            public void next(IdentityProbeTiming measured) throws Exception {
                if (initialize) {
                    Files.createDirectories(folder);
                    require(
                            !Files.exists(marker) && !Files.exists(timingFile),
                            "Identity invocation found stale completion evidence: " + action);
                    initialize = false;
                } else if (policy) {
                    // Keep policy mutation and its finally restoration in one indivisible owner unit.
                    measured.measureVoid("crafting-restriction-lifecycle", CraftingRestrictionProbe::verify);
                    policy = false;
                } else {
                    sequence.next(measured);
                }
            }
        };
        class PinnedOwner {
            IdentityProbeRunner run;

            void check() {
                require(identityRuns.isCurrent(run) && isEnabled(), "Identity invocation is no longer active");
                require(
                        Bukkit.getWorld(worldId) == world
                                && !Bukkit.getWorlds().isEmpty()
                                && Bukkit.getWorlds().getFirst() == world,
                        "Identity fixture world changed during staged work");
                require(Bukkit.isOwnedByCurrentRegion(world, 0, 0), "Probe ran outside its owning region");
                if (Slimefun.getSchedulerService().isFolia()) {
                    require(!Bukkit.isGlobalTickThread(), "Folia probe ran on the global thread");
                    require(
                            !Bukkit.isOwnedByCurrentRegion(world, FAR_CHUNK, FAR_CHUNK),
                            "Distant fixtures share an owner");
                }
            }
        }
        var owner = new PinnedOwner();
        var completion = new IdentityProbeRunner.Completion() {
            private String proof;

            @Override
            public void prepare(IdentityProbeTiming measured) throws Exception {
                require(!Files.exists(marker), "Identity terminal marker already exists: " + action);
                proof = "RESOURCE_PACK_DOCTOR_PROBE_PASS " + action + " | " + Bukkit.getVersion();
                measured.writeCompleted(timingFile);
                Files.writeString(temporary, proof + '\n', StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            }

            @Override
            public void publish() throws Exception {
                // Admission owns this phase exclusively. Unsupported atomic publication fails closed.
                require(!Files.exists(marker), "Identity terminal marker appeared before publication: " + action);
                Files.move(temporary, marker, StandardCopyOption.ATOMIC_MOVE);
                getLogger().info(proof);
            }
        };
        owner.run = new IdentityProbeRunner(
                work,
                timing,
                (delay, callback) -> {
                    var task =
                            Bukkit.getRegionScheduler().runDelayed(this, world, 0, 0, ignored -> callback.run(), delay);
                    return task::cancel;
                },
                owner::check,
                completion,
                this::fail,
                8,
                TimeUnit.MILLISECONDS.toNanos(5));
        identityRuns.start(owner.run, 20L);
    }

    private void verifyFreshModelDefaults(int steel, int guide, int back, int banana, boolean missingOnUpgrade)
            throws Exception {
        var service = Slimefun.getItemTextureService();
        var file = Slimefun.instance().getDataFolder().toPath().resolve("item-models.yml");
        require(Files.isRegularFile(file), "Model mapping file not created");
        var saved = YamlConfiguration.loadConfiguration(file.toFile());
        var expected = Map.of("STEEL_INGOT", steel, "SLIMEFUN_GUIDE", guide, "_UI_BACK", back, "CLT_BANANA", banana);
        for (var entry : expected.entrySet()) {
            require(
                    saved.isInt(entry.getKey()) && saved.getInt(entry.getKey()) == entry.getValue(),
                    "Saved model mapping mismatch: " + entry.getKey());
            require(
                    service.getModelData(entry.getKey()) == entry.getValue(),
                    "Runtime model mapping mismatch: " + entry.getKey());
        }
        // Compare every assigned ID, including optional addons that are absent from this core-only server.
        // A missing file on an established server must still produce zeros, never a fresh installation.
        try (var reader = new java.io.InputStreamReader(
                Slimefun.instance().getResource("item-models.yml"), java.nio.charset.StandardCharsets.UTF_8)) {
            var bundled = YamlConfiguration.loadConfiguration(reader);
            require(bundled.isInt("ADVENTURERS_DEEPCORE_PAXEL_3X3"), "Missing bundled Deepcore mapping");
            for (String id : bundled.getKeys(false)) {
                int model = expected.getOrDefault(id, missingOnUpgrade ? 0 : bundled.getInt(id));
                require(saved.isInt(id) && saved.getInt(id) == model, "Saved bundled model mismatch: " + id);
                require(service.getModelData(id) == model, "Runtime bundled model mismatch: " + id);
            }
        }
        var definition = SlimefunItem.getById("STEEL_INGOT");
        require(definition != null, "Missing registered steel item");
        var template = definition.getItem();
        require(
                Slimefun.getItemDataService().getItemData(template).orElse("").equals("STEEL_INGOT"),
                "Registered steel template lost Slimefun identity");
        requireModel(template, steel, "registered steel");
        for (var mode : SlimefunGuideMode.values()) {
            var implementation = Slimefun.getRegistry().getSlimefunGuide(mode);
            require(implementation != null, "Missing native guide: " + mode);
            requireModel(implementation.getItem(), guide, mode.name());
        }
        require(
                !CuriositiesConfig.getConfig().getBoolean("resource-pack.enabled"),
                "Fresh model defaults unexpectedly enabled resource-pack delivery");
    }

    private static void requireModel(ItemStack item, int expected, String label) {
        require(item != null && item.hasItemMeta(), "Missing native metadata: " + label);
        var meta = item.getItemMeta();
        var floats = meta.getCustomModelDataComponent().getFloats();
        if (expected == 0) {
            require(floats.isEmpty(), "Disabled mapping produced a model float: " + label);
        } else {
            require(
                    meta.hasCustomModelDataComponent()
                            && !floats.isEmpty()
                            && Float.compare(floats.getFirst(), (float) expected) == 0,
                    "Native template model mismatch: " + label);
        }
    }

    private void at(int chunkX, int chunkZ, long delay, ProbeAction action) {
        var world = Bukkit.getWorlds().getFirst();
        Bukkit.getRegionScheduler()
                .runDelayed(
                        this,
                        world,
                        chunkX,
                        chunkZ,
                        task -> {
                            try {
                                require(
                                        Bukkit.isOwnedByCurrentRegion(world, chunkX, chunkZ),
                                        "Probe ran outside its owning region");
                                if (Slimefun.getSchedulerService().isFolia()) {
                                    require(!Bukkit.isGlobalTickThread(), "Folia probe ran on the global thread");
                                    int other = chunkX == 0 ? FAR_CHUNK : 0;
                                    require(
                                            !Bukkit.isOwnedByCurrentRegion(world, other, other),
                                            "Distant fixtures share an owner");
                                }
                                action.run();
                            } catch (Throwable failure) {
                                fail(failure);
                            }
                        },
                        delay);
    }

    @FunctionalInterface
    private interface ProbeAction {
        void run() throws Exception;
    }

    private void prepare() throws Exception {
        require(!Files.exists(file("clean-0")), "Refusing to replace a previous probe fixture");
        var world = Bukkit.getWorlds().getFirst();
        ItemStack clean = item("STEEL_INGOT");
        ItemStack old = modeled(clean, List.of(MODEL), false);
        var near = chest(8, 8).getBlockInventory();
        near.clear();
        near.setItem(0, old);
        save("clean-0", clean);
        save("old-0", old);
        // A persisted QuickShop marker must still protect stock while the provider is absent.
        var marked = world.getBlockAt(14, 180, 14);
        require(marked.getType().isAir(), "Refusing to replace a marked-chest fixture site");
        marked.setType(Material.CHEST);
        var stock = (Chest) marked.getState();
        stock.getPersistentDataContainer()
                .set(key("quickshop-hikari:chest_shop_owner"), PersistentDataType.STRING, OWNER);
        require(stock.update(false, false), "Could not persist the synthetic shop marker");
        var contents = ((Chest) marked.getState()).getBlockInventory();
        require(contents.isEmpty(), "Unexpected initial managed stock");
        contents.setItem(0, old.clone());
        verifyMarkedStock();
        ItemStack external = modeled(clean, List.of(99123F), false);
        near.setItem(1, external);
        save("clean-1", external);
        ItemStack mixed = modeled(clean, List.of(MODEL, 99123F), true);
        near.setItem(2, mixed);
        save("clean-2", modeled(clean, List.of(99123F), true));
        near.setItem(3, bundle(old));
        save("clean-3", bundle(clean));
        near.setItem(4, shulker(old));
        save("clean-4", shulker(clean));
        ItemStack unknown = modeled(item("UNAVAILABLE_ADDON_ID"), List.of(MODEL), false);
        near.setItem(5, unknown);
        save("clean-5", unknown);
        ItemStack guide = new ItemStack(Material.ENCHANTED_BOOK);
        var guideMeta = guide.getItemMeta();
        guideMeta
                .getPersistentDataContainer()
                .set(key("slimefun:slimefun_guide_mode"), PersistentDataType.STRING, "SURVIVAL_MODE");
        guide.setItemMeta(guideMeta);
        near.setItem(6, modeled(guide, List.of(2200001F), false));
        save("clean-6", guide);
        Item dropped = world.dropItem(new Location(world, 2, 81, 2), old.clone());
        dropped.setGravity(false);
        dropped.setUnlimitedLifetime(true);
        Files.writeString(
                getDataFolder().toPath().resolve("drop.uuid"),
                dropped.getUniqueId().toString());
        // A normal stop saves both independent regions. The clean restart below is the
        // unload boundary; the deferred probe verifies the distant chest starts unloaded.

        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
        RecordSet blockRecord = new RecordSet();
        blockRecord.put(FieldKey.LOCATION, machineOwner());
        blockRecord.put(FieldKey.CHUNK, world.getName() + ";128:128");
        blockRecord.put(FieldKey.SLIMEFUN_ID, "ELECTRIC_FURNACE");
        setData(blocks, new RecordKey(DataScope.BLOCK_RECORD), blockRecord);
        write(blocks, DataScope.BLOCK_INVENTORY, FieldKey.LOCATION, machineOwner(), old, true);
        write(blocks, DataScope.UNIVERSAL_INVENTORY, FieldKey.UNIVERSAL_UUID, UNIVERSAL, old, false);
        // Retained Bukkit object-stream envelope, distinct from today's SF2 writer.
        RecordSet legacy = new RecordSet();
        legacy.put(FieldKey.UNIVERSAL_UUID, LEGACY_UNIVERSAL);
        legacy.put(FieldKey.INVENTORY_SLOT, "0");
        byte[] oldEnvelope = legacyBytes(old);
        Files.write(getDataFolder().toPath().resolve("legacy-envelope.bin"), oldEnvelope);
        legacy.put(FieldKey.INVENTORY_ITEM, oldEnvelope);
        setData(blocks, new RecordKey(DataScope.UNIVERSAL_INVENTORY), legacy);
        var profiles = Slimefun.getDatabaseManager().getProfileDataController();
        RecordSet playerRecord = new RecordSet();
        playerRecord.put(FieldKey.PLAYER_UUID, OWNER);
        playerRecord.put(FieldKey.PLAYER_NAME, "ResourcePackDoctorProbe");
        playerRecord.put(FieldKey.PLAYER_BACKPACK_NUM, "1");
        setData(profiles, new RecordKey(DataScope.PLAYER_PROFILE), playerRecord);
        RecordSet profile = new RecordSet();
        profile.put(FieldKey.BACKPACK_ID, BACKPACK);
        profile.put(FieldKey.PLAYER_UUID, OWNER);
        profile.put(FieldKey.BACKPACK_SIZE, "9");
        profile.put(FieldKey.BACKPACK_NUMBER, "1");
        profile.put(FieldKey.BACKPACK_NAME, "RXhpc3RpbmcgYmFja3BhY2s=");
        setData(profiles, new RecordKey(DataScope.BACKPACK_PROFILE), profile);
        write(profiles, DataScope.BACKPACK_INVENTORY, FieldKey.BACKPACK_ID, BACKPACK, old, false);
    }

    /**
     * A separate disposable numeric migration world. The original three-boot
     * removal/identity fixture is unchanged and remains a separate gate.
     */
    private void prepareNumericRefresh() throws Exception {
        require(
                Slimefun.getItemTextureService().getModelData("STEEL_INGOT") == 0,
                "Numeric seed must use the original disabled model mapping");
        require(
                Slimefun.getItemTextureService().getModelData("BRONZE_INGOT") == 99123,
                "Numeric seed must retain its unrelated custom mapping");
        ItemStack clean = item("STEEL_INGOT");
        ItemStack updated = modeled(clean, List.of(MODEL), false);
        save("old-0", clean);
        save("clean-0", updated);
        ItemStack[] before = {
            clean,
            modeled(clean, List.of(99123F), false),
            modeled(clean, List.of(), true),
            bundle(modeled(clean, List.of(), true)),
            numericNestedShulker(modeled(clean, List.of(), true)),
            modeled(item("UNAVAILABLE_ADDON_ID"), List.of(99123F), false),
            updated,
            item("BRONZE_INGOT"),
            nestedBundles(modeled(clean, List.of(), true), 4),
            nestedBundles(modeled(clean, List.of(), true), 5),
            privateNumericRecord(clean, "danktech2:dank_instance", true),
            privateNumericRecord(clean, "betterchests:drawer_portable_item_v2", false),
            bundle(privateNumericRecord(clean, "danktech2:trash_instance", true)),
            privateNumericRecord(clean, "external:dank_instance", true),
            modeled(clean, List.of(0F, 42.25F, -7F), true),
            modeled(clean, List.of(99123F, 42.25F, -7F), true)
        };
        ItemStack[] after = {
            updated,
            before[1],
            modeled(clean, List.of(MODEL), true),
            bundle(modeled(clean, List.of(MODEL), true)),
            numericNestedShulker(modeled(clean, List.of(MODEL), true)),
            before[5],
            updated,
            before[7],
            nestedBundles(modeled(clean, List.of(MODEL), true), 4),
            before[9],
            before[10],
            before[11],
            before[12],
            modeled(before[13], List.of(MODEL), true),
            modeled(clean, List.of(MODEL, 42.25F, -7F), true),
            before[15]
        };
        require(
                before.length == NUMERIC_FIXTURE_SLOTS && after.length == before.length,
                "Numeric fixture slot coverage drifted");
        var near = chest(8, 8).getBlockInventory();
        near.clear();
        for (int slot = 0; slot < before.length; slot++) {
            near.setItem(slot, before[slot].clone());
            save("numeric-before-" + slot, before[slot]);
            save("numeric-after-" + slot, after[slot]);
        }
        seedNumericFrame(4, 4, false, "near");
        seedNumericFrame(6, 4, true, "glow");
        seedNumericFrame(4, 6, false, "custom");
        prepareMachine(10, 8);

        // A real persisted unloaded block inventory, not just a GUI snapshot.
        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
        RecordSet blockRecord = new RecordSet();
        blockRecord.put(FieldKey.LOCATION, machineOwner());
        blockRecord.put(FieldKey.CHUNK, Bukkit.getWorlds().getFirst().getName() + ";128:128");
        blockRecord.put(FieldKey.SLIMEFUN_ID, "ELECTRIC_FURNACE");
        setData(blocks, new RecordKey(DataScope.BLOCK_RECORD), blockRecord);
        write(blocks, DataScope.BLOCK_INVENTORY, FieldKey.LOCATION, machineOwner(), clean, true);
        // A real universal parent becomes a cached menu at startup. Reuse
        // the existing non-preset slot fixture and its Paper/Folia owner policy,
        // rather than assuming a registered universal always stays uncached.
        prepareVirtualMenu();
        // Keep an intentionally parentless historical row as a negative control.
        write(blocks, DataScope.UNIVERSAL_INVENTORY, FieldKey.UNIVERSAL_UUID, LEGACY_UNIVERSAL, clean, false);
    }

    private record NumericCargoFixture(SlimefunBlockData data, CargoNet network, Object oldFilter) {}

    private NumericCargoFixture seedNumericCargo(int x, String id, boolean blacklist) throws Exception {
        var location = new Location(Bukkit.getWorlds().getFirst(), x, 80, 12);
        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
        location.getBlock().setType(Material.STONE);
        require(blocks.getChunkData(location.getChunk()).isDataLoaded(), "Cargo fixture chunk not ready");
        var data = blocks.createBlock(location, id);
        require(data.isDataLoaded() && data.getBlockMenu() != null, "Registered Cargo menu did not initialize");
        data.setData("filter-type", blacklist ? "blacklist" : "whitelist");
        data.setData("filter-lore", "true");
        data.setData("filter-durability", "false");
        data.setData("frequency", "7");
        data.getBlockMenu().replaceExistingItem(19, expected("old-0"));
        data.getBlockMenu().replaceExistingItem(20, expected("numeric-before-1"));
        blocks.saveBlockInventoryAsync(data).get(10, TimeUnit.SECONDS);
        var network = CargoNet.getNetworkFromLocationOrCreate(location);
        Object snapshot = cargoSnapshot(network, location);
        require(cargoModel(snapshot).isEmpty(), "Cargo filter fixture did not cache the old model");
        Slimefun.getItemDoctorService().getResourcePackDoctor().onBlockInventoryLoaded(data);
        return new NumericCargoFixture(data, network, snapshot);
    }

    private static Object cargoSnapshot(CargoNet network, Location location) throws Exception {
        var method = CargoNet.class.getSuperclass().getDeclaredMethod("getItemFilter", org.bukkit.block.Block.class);
        method.setAccessible(true);
        return method.invoke(network, location.getBlock());
    }

    private static List<Float> cargoModel(Object filter) throws Exception {
        var publicationField = filter.getClass().getDeclaredField("publication");
        publicationField.setAccessible(true);
        Object publication = publicationField.get(filter);
        var current = publication.getClass().getDeclaredMethod("current");
        current.setAccessible(true);
        Object generation = current.invoke(publication);
        var snapshotAccessor = generation.getClass().getDeclaredMethod("snapshot");
        snapshotAccessor.setAccessible(true);
        Object snapshot = snapshotAccessor.invoke(generation);
        require(snapshot != null, "Cargo filter snapshot is not published");
        var itemsAccessor = snapshot.getClass().getDeclaredMethod("items");
        itemsAccessor.setAccessible(true);
        var items = (List<?>) itemsAccessor.invoke(snapshot);
        require(!items.isEmpty() && items.getFirst() instanceof ItemStack, "Cargo filter snapshot missing");
        return ((ItemStack) items.getFirst())
                .getItemMeta()
                .getCustomModelDataComponent()
                .getFloats();
    }

    @SuppressWarnings("unchecked")
    private void verifyNumericCargo(SlimefunBlockData data, CargoNet network, Object oldFilter, boolean blacklist)
            throws Exception {
        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
        var menu = data.getBlockMenu();
        require(menu != null, "Cargo menu missing");
        require(expected("clean-0").equals(menu.getItemInSlot(19)), "Cargo filter texture not refreshed");
        require(expected("numeric-before-1").equals(menu.getItemInSlot(20)), "Cargo custom model was overwritten");
        require(
                expected("clean-0")
                        .equals(readSlot(blocks, DataScope.BLOCK_INVENTORY, FieldKey.LOCATION, data.getKey(), 19)
                                .getItemStack(FieldKey.INVENTORY_ITEM)),
                "Cargo refreshed filter not persisted");
        require(
                expected("numeric-before-1")
                        .equals(readSlot(blocks, DataScope.BLOCK_INVENTORY, FieldKey.LOCATION, data.getKey(), 20)
                                .getItemStack(FieldKey.INVENTORY_ITEM)),
                "Cargo custom filter row changed");
        require(
                (blacklist ? "blacklist" : "whitelist").equals(data.getData("filter-type"))
                        && "true".equals(data.getData("filter-lore"))
                        && "false".equals(data.getData("filter-durability"))
                        && "7".equals(data.getData("frequency")),
                "Cargo configuration changed");
        Object snapshot = cargoSnapshot(network, data.getLocation());
        require(
                snapshot != oldFilter && cargoModel(snapshot).equals(List.of(MODEL)),
                "Cargo retained a stale immutable filter snapshot");
        var predicate = (java.util.function.Predicate<ItemStack>) snapshot;
        require(
                predicate.test(expected("clean-0")) == !blacklist
                        && predicate.test(new ItemStack(Material.DIRT)) == blacklist,
                "Cargo whitelist/blacklist behavior changed");
    }

    private void verifyNumericCargoRestart(int x, boolean blacklist) throws Exception {
        var location = new Location(Bukkit.getWorlds().getFirst(), x, 80, 12);
        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
        blocks.getChunkData(location.getChunk());
        var data = blocks.getBlockDataFromCache(location);
        require(data != null, "Cargo owner lost after restart");
        if (!data.isDataLoaded()) blocks.loadBlockData(data);
        var network = CargoNet.getNetworkFromLocationOrCreate(location);
        try {
            verifyNumericCargo(data, network, null, blacklist);
        } finally {
            Slimefun.getNetworkManager().unregisterNetwork(network);
        }
    }

    private void seedNumericFrame(int x, int z, boolean glow, String name) throws Exception {
        var world = Bukkit.getWorlds().getFirst();
        world.getBlockAt(x, 81, z - 1).setType(Material.STONE);
        Location location = new Location(world, x + 0.5, 81.5, z + 0.5);
        ItemStack display = expected("old-0");
        display.setAmount(1);
        if ("custom".equals(name)) {
            display = modeled(display, List.of(99123F), true);
        }
        ItemStack displayed = display;
        Class<? extends ItemFrame> frameType = glow ? GlowItemFrame.class : ItemFrame.class;
        ItemFrame frame = world.spawn(location, frameType, entity -> {
            entity.setFacingDirection(BlockFace.SOUTH, true);
            // Keep one ordinary, visible frame as a positive control alongside fixed/invisible frames.
            entity.setFixed(!"near".equals(name));
            entity.setVisible("near".equals(name));
            entity.setGlowing(glow);
            entity.setRotation(Rotation.CLOCKWISE_45);
            entity.setItemDropChance(0.25F);
            entity.setItem(displayed, false);
            entity.getPersistentDataContainer()
                    .set(key("resourcepackdoctorprobe:frame"), PersistentDataType.STRING, name);
            // Synthetic lock/protection metadata; not claimed to be the actual
            // InvisibleItemFrames plugin's schema or protection behavior.
            entity.getPersistentDataContainer()
                    .set(key("resourcepackdoctorprobe:lock-owner"), PersistentDataType.STRING, OWNER);
            entity.getPersistentDataContainer()
                    .set(key("resourcepackdoctorprobe:lock-flags"), PersistentDataType.BYTE_ARRAY, new byte[] {1, 7, -1
                    });
            entity.addScoreboardTag("doctor-probe-locked");
        });
        require(frame.isValid(), "Native frame fixture did not spawn");
        save("numeric-frame-" + name + "-before", frame.getItem());
        Files.writeString(
                getDataFolder().toPath().resolve("numeric-frame-" + name + ".uuid"),
                frame.getUniqueId().toString());
        Files.writeString(
                getDataFolder().toPath().resolve("numeric-frame-" + name + ".attachment"), frameAttachment(frame));
    }

    private static String frameAttachment(ItemFrame frame) {
        Location location = frame.getLocation();
        return location.getWorld().getUID() + "|" + Double.toHexString(location.getX()) + "|"
                + Double.toHexString(location.getY()) + "|" + Double.toHexString(location.getZ()) + "|"
                + frame.getAttachedFace().name();
    }

    private void verifyNumericFrame(String name, boolean glow) throws Exception {
        verifyNumericFrame(name, glow, true);
    }

    private void verifyNumericFrame(String name, boolean glow, boolean refreshed) throws Exception {
        UUID id =
                UUID.fromString(Files.readString(getDataFolder().toPath().resolve("numeric-frame-" + name + ".uuid")));
        var entity = Bukkit.getEntity(id);
        require(
                entity instanceof ItemFrame && Bukkit.isOwnedByCurrentRegion(entity),
                "Frame must remain present on its owner region");
        ItemFrame frame = (ItemFrame) entity;
        boolean custom = "custom".equals(name);
        boolean ordinary = "near".equals(name);
        require(
                frame.isValid() && !frame.isDead() && id.equals(frame.getUniqueId()),
                "Frame no longer has its original live identity: " + name);
        require(
                Files.readString(getDataFolder().toPath().resolve("numeric-frame-" + name + ".attachment"))
                        .equals(frameAttachment(frame)),
                "Frame world, exact position or attached face changed: " + name);
        ItemStack original = expected("numeric-frame-" + name + "-before");
        ItemStack expected = refreshed && !custom ? expected("clean-0") : original;
        expected.setAmount(1);
        require(
                expected.equals(frame.getItem())
                        && expected.getItemMeta()
                                .getCustomModelDataComponent()
                                .getFloats()
                                .equals(frame.getItem()
                                        .getItemMeta()
                                        .getCustomModelDataComponent()
                                        .getFloats())
                        && expected.getItemMeta()
                                .getCustomModelDataComponent()
                                .getFlags()
                                .equals(frame.getItem()
                                        .getItemMeta()
                                        .getCustomModelDataComponent()
                                        .getFlags())
                        && expected.getItemMeta()
                                .getCustomModelDataComponent()
                                .getStrings()
                                .equals(frame.getItem()
                                        .getItemMeta()
                                        .getCustomModelDataComponent()
                                        .getStrings())
                        && expected.getItemMeta()
                                .getCustomModelDataComponent()
                                .getColors()
                                .equals(frame.getItem()
                                        .getItemMeta()
                                        .getCustomModelDataComponent()
                                        .getColors()),
                "Frame model refresh did not preserve exact stack " + name);
        require(
                (frame instanceof GlowItemFrame) == glow
                        && frame.isFixed() == !ordinary
                        && frame.isVisible() == ordinary
                        && frame.isGlowing() == glow
                        && frame.getRotation() == Rotation.CLOCKWISE_45
                        && frame.getFacing() == BlockFace.SOUTH
                        && Float.compare(frame.getItemDropChance(), 0.25F) == 0
                        && name.equals(frame.getPersistentDataContainer()
                                .get(key("resourcepackdoctorprobe:frame"), PersistentDataType.STRING))
                        && OWNER.equals(frame.getPersistentDataContainer()
                                .get(key("resourcepackdoctorprobe:lock-owner"), PersistentDataType.STRING))
                        && Arrays.equals(
                                new byte[] {1, 7, -1},
                                frame.getPersistentDataContainer()
                                        .get(key("resourcepackdoctorprobe:lock-flags"), PersistentDataType.BYTE_ARRAY))
                        && frame.getPersistentDataContainer()
                                .getKeys()
                                .equals(Set.of(
                                        key("resourcepackdoctorprobe:frame"),
                                        key("resourcepackdoctorprobe:lock-owner"),
                                        key("resourcepackdoctorprobe:lock-flags")))
                        && frame.getScoreboardTags().equals(Set.of("doctor-probe-locked")),
                "Frame rotation, attachment, type, flags or protection metadata changed: " + name);
        if (refreshed) {
            var backup = Slimefun.getItemDoctorService().getResourcePackDoctor().backupPath();
            require(backup != null, "Missing frame migration journal");
            String identity = Base64.getEncoder()
                    .encodeToString(("frame:" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            long records = 0;
            for (String line : Files.readAllLines(backup.resolve("items.tsv"))) {
                String[] fields = line.split("\\t", -1);
                if (!identity.equals(fields[0])) continue;
                records++;
                require(fields.length == 3 && "B".equals(fields[1]), "Invalid frame journal record");
                ItemStack before =
                        DataUtils.deserializeItemStack(Base64.getDecoder().decode(fields[2]));
                require(original.equals(before), "Frame journal did not preserve original item " + name);
            }
            require(
                    records == (custom ? 0L : 1L),
                    "Missing or duplicate frame before-image, or custom item unexpectedly journaled: " + name);
        }
    }

    // After the independent refresh checks, exercise a positive server-specific mapping.
    // Use a different item's assigned number as an untrusted first float.
    private ItemStack configuredBronze() {
        var definition = SlimefunItem.getById("BRONZE_INGOT");
        require(definition != null, "Missing bronze template");
        var template = definition.getItem();
        require(template.getItemMeta().getCustomModelDataComponent().getFloats().getFirst() == 99123F,
                "Custom model was not applied to the newly registered template");
        ItemStack bronze = new ItemStack(template.getType(), 32);
        require(bronze.setItemMeta(item("BRONZE_INGOT").getItemMeta()), "Cannot seed custom model fixture");
        return bronze;
    }

    private void seedConfiguredSync() throws Exception {
        idle();
        ItemStack bronze = configuredBronze();
        var near = chest(8, 8).getBlockInventory();
        var sources = List.of(List.<Float>of(), List.of(0F, 42.25F), List.of(2200081F, -7F), List.of(MODEL, 1F));
        var targets = List.of(List.of(99123F), List.of(99123F, 42.25F), List.of(99123F, -7F), sources.get(3));
        for (int index = 0; index < sources.size(); index++) {
            ItemStack original = modeled(bronze, sources.get(index), true);
            near.setItem(16 + index, original.clone());
            save("sync-before-" + index, original);
            save("sync-after-" + index, modeled(bronze, targets.get(index), true));
        }
    }

    private void verifyConfiguredSync(String phase) throws Exception {
        idle();
        boolean preview = phase.equals("sync-preview");
        var doctor = Slimefun.getItemDoctorService().getResourcePackDoctor();
        require(!doctor.isNumericStorageRefreshActive(), "Sync enabled listeners without authorization");
        String status = doctor.status();
        boolean reopened = phase.equals("sync-reopened");
        if (reopened) {
            require(status.contains("repair OFF") && !status.contains("Last pass |") && !status.contains("Running |"),
                    "Live authorization or in-memory pass history survived restart");
        } else {
            verifySyncStatus(phase, status);
        }
        require(status.contains((preview ? "refresh" : "sync") + ": checkpoint ready"),
                "Unexpected checkpoint after " + phase);
        require(Slimefun.getItemTextureService().getModelData("BRONZE_INGOT") == 99123
                        && !CuriositiesConfig.getConfig().getBoolean("resource-pack.enabled")
                        && "external".equals(CuriositiesConfig.getConfig().getString("resource-pack.ownership-mode")),
                "Sync changed the pack settings or model configuration");
        var report = Slimefun.getItemDoctorService().getLastReport();
        if (preview) {
            require(report.getItemModelCandidateCounts().getOrDefault("BRONZE_INGOT", 0L) >= 3
                            && report.getItemModelRepairs() == 0,
                    "Configured scan missed candidates or changed stacks");
        } else {
            require(Files.readString(doctor.backupPath().resolve("numeric-refresh.sha256")).startsWith("sync-v1:")
                            && Files.isRegularFile(doctor.backupPath().resolve("items.tsv")),
                    "Configured sync lost its policy fingerprint or original stacks");
            if (!reopened) {
                long expectedRepairs = phase.equals("sync-applied") ? 3 : 0;
                require(report.getItemModelRepairs() == expectedRepairs,
                        "Configured sync did not converge");
            }
            if (reopened || phase.equals("sync-verified")) {
                require(Files.mismatch(doctor.backupPath().resolve("items.tsv"),
                                getDataFolder().toPath().resolve("sync-journal.tsv")) == -1,
                        "Restart or repeated sync changed the before-images");
            }
        }
        var near = chest(8, 8).getBlockInventory();
        for (int index = 0; index < 4; index++) {
            ItemStack reference = expected((preview ? "sync-before-" : "sync-after-") + index);
            ItemStack actual = near.getItem(16 + index);
            require(reference.equals(actual), "Sync changed unrelated metadata or quantity at " + index);
            verifyNumericModelLanes(actual, reference.getItemMeta().getCustomModelDataComponent().getFloats(), phase);
        }
        verifyNumericModelLanes(near.getItem(15), List.of(99123F, 42.25F, -7F), "Cross-ID control");
    }

    private void verifyDeferredSync(String phase, boolean live) throws Exception {
        var world = Bukkit.getWorlds().getFirst();
        require(!world.isChunkLoaded(SYNC_CHUNK, SYNC_CHUNK), "Sync fixture must start unloaded");
        var doctor = Slimefun.getItemDoctorService().getResourcePackDoctor();
        var journal = doctor.backupPath().resolve("items.tsv");
        var before = Files.readAllLines(journal);
        at(SYNC_CHUNK, SYNC_CHUNK, 1L, () -> {
            world.getChunkAt(SYNC_CHUNK, SYNC_CHUNK).addPluginChunkTicket(this);
            at(SYNC_CHUNK, SYNC_CHUNK, 60L, () -> {
                idle();
                var remote = chest(SYNC_BLOCK, SYNC_BLOCK).getBlockInventory();
                require(expected("sync-after-1").equals(remote.getItem(0)), "Deferred sync lost the configured item");
                require(expected("sync-before-3").equals(remote.getItem(1)), "Deferred sync changed a foreign model");
                require(doctor.isNumericStorageRefreshActive() == live, "Unexpected live state after chunk load");
                var after = Files.readAllLines(journal);
                if (live) {
                    require(after.size() == before.size() + 1 && after.subList(0, before.size()).equals(before),
                            "Expected exactly one new deferred before-image");
                    String[] fields = after.getLast().split("\t", -1);
                    require(fields.length == 3 && "B".equals(fields[1]), "Malformed deferred backup");
                    String id =
                            new String(Base64.getDecoder().decode(fields[0]), java.nio.charset.StandardCharsets.UTF_8);
                    String slot = "block:" + world.getUID() + ":" + SYNC_BLOCK + ":80:" + SYNC_BLOCK + ":0";
                    require(slot.equals(id) && expected("sync-before-1").equals(
                                    DataUtils.deserializeItemStack(Base64.getDecoder().decode(fields[2]))),
                            "Deferred sync did not journal the original stack at the correct slot");
                    Files.copy(journal, getDataFolder().toPath().resolve("sync-journal.tsv"));
                } else {
                    require(after.equals(before), "Reopening a chunk with live repair off wrote new before-images");
                }
                pass(phase);
            });
        });
    }

    private static void verifySyncStatus(String phase, String status) {
        boolean preview = phase.equals("sync-preview");
        boolean applied = phase.equals("sync-applied");
        String kind = preview ? "preview" : "repair";
        int candidates = preview || applied ? 3 : 0;
        int repairs = applied ? 3 : 0;
        require(status.contains("Last pass | sync " + kind + " | Complete"),
                "Missing completed inventory sync after " + phase);
        require(status.contains("Live models | candidates " + candidates + " | repairs " + repairs),
                "Incorrect inventory sync counts after " + phase);
        require(status.contains("Database rows | visited ") && status.contains(" | saved 0 | deferred ")
                        && status.contains(" | failures 0"),
                "Missing database results or unexpected writes or failures after " + phase);
        require(!status.contains("Resource-pack Doctor pass:"),
                "Reading status repeated the completion marker after " + phase);
    }

    private void verifyNumericCheckpoint(boolean confirmed) throws Exception {
        idle();
        require(
                Slimefun.getItemTextureService().getModelData("STEEL_INGOT") == (confirmed ? (int) MODEL : 0),
                "Numeric scan/confirmation mapping state is incorrect");
        require(
                Slimefun.getItemTextureService().getModelData("BRONZE_INGOT") == 99123,
                "Numeric setup overwrote a custom mapping");
        var near = chest(8, 8).getBlockInventory();
        for (int slot = 0; slot < NUMERIC_FIXTURE_SLOTS; slot++) {
            require(
                    expected("numeric-before-" + slot).equals(near.getItem(slot)),
                    "Numeric scan or pre-restart confirmation changed slot " + slot);
        }
        verifyNumericModelLanes(near.getItem(14), List.of(0F, 42.25F, -7F), "Zero model before restart");
        verifyNumericModelLanes(near.getItem(15), List.of(99123F, 42.25F, -7F), "Foreign model before restart");
        verifyNumericFrame("near", false, false);
        verifyNumericFrame("glow", true, false);
        verifyNumericFrame("custom", false, false);
        require(
                !CuriositiesConfig.getConfig().getBoolean("resource-pack.enabled")
                        && "external".equals(CuriositiesConfig.getConfig().getString("resource-pack.ownership-mode")),
                "Numeric refresh changed external resource-pack delivery");
        if (confirmed) {
            require(
                    Slimefun.getItemDoctorService()
                            .getResourcePackDoctor()
                            .status()
                            .contains("awaiting-restart"),
                    "Numeric confirm did not save the restart barrier");
            var backup = Slimefun.getItemDoctorService().getResourcePackDoctor().backupPath();
            require(
                    backup != null && Files.isRegularFile(backup.resolve("item-models-before-refresh.yml")),
                    "Numeric configuration backup is missing");
        } else {
            require(
                    !Files.exists(Slimefun.instance().getDataFolder().toPath().resolve("resource-pack-doctor.yml")),
                    "Read-only numeric scan saved authorization");
            var report = Slimefun.getItemDoctorService().getLastReport();
            require(report.getItemModelCandidates() >= 7, "Numeric scan did not identify the known live candidates");
            require(
                    report.getItemModelReadinessDeferralCounts().getOrDefault("nested storage depth limit reached", 0L)
                            >= 1L,
                    "Numeric scan silently omitted over-depth nested storage");
            var reasons = report.getItemModelReadinessDeferralCounts();
            require(
                    reasons.getOrDefault("DankTech2 private pack or filter requires owner migration", 0L) >= 2L
                            && reasons.getOrDefault(
                                            "BetterChests private portable record or display requires owner migration",
                                            0L)
                                    >= 1L,
                    "Numeric scan did not explicitly defer the marked private storage fixtures");
        }
    }

    private void verifyNumericRefresh() throws Exception {
        idle();
        require(
                Slimefun.getItemDoctorService().getResourcePackDoctor().status().contains("refresh: checkpoint ready"),
                "Numeric checkpoint missing after restart");
        require(
                Slimefun.getItemTextureService().getModelData("STEEL_INGOT") == (int) MODEL
                        && Slimefun.getItemTextureService().getModelData("BRONZE_INGOT") == 99123,
                "Numeric configuration or custom mapping did not survive restart");
        require(
                SlimefunItem.getById("STEEL_INGOT")
                                .getItem()
                                .getItemMeta()
                                .getCustomModelDataComponent()
                                .getFloats()
                                .getFirst()
                        == MODEL,
                "Registered runtime template is not using the paired model");
        require(
                !CuriositiesConfig.getConfig().getBoolean("resource-pack.enabled")
                        && "external".equals(CuriositiesConfig.getConfig().getString("resource-pack.ownership-mode")),
                "Numeric migration changed external pack delivery");
        var near = chest(8, 8).getBlockInventory();
        for (int slot = 0; slot < NUMERIC_FIXTURE_SLOTS; slot++) {
            require(
                    expected("numeric-after-" + slot).equals(near.getItem(slot)),
                    "Numeric refresh failed exact metadata/quantity check at slot " + slot);
        }
        verifyNumericModelLanes(near.getItem(14), List.of(MODEL, 42.25F, -7F), "Repaired zero model");
        verifyNumericModelLanes(near.getItem(15), List.of(99123F, 42.25F, -7F), "Preserved foreign model");
        verifyNumericNestedChildren(near.getItem(3), near.getItem(4));
        verifyNestedBundleLeaf(near.getItem(8), 4, List.of(MODEL));
        verifyNestedBundleLeaf(near.getItem(9), 5, List.of());
        // Synthetic owner markers on real native ItemStacks. These are not
        // actual addon registry records, and prove only the generic guard.
        for (int slot : List.of(10, 11, 12, 13)) {
            ItemStack saved = expected("numeric-after-" + slot);
            ItemStack live = near.getItem(slot);
            require(
                    saved.getAmount() == live.getAmount()
                            && saved.getItemMeta()
                                    .getPersistentDataContainer()
                                    .equals(live.getItemMeta().getPersistentDataContainer())
                            && saved.getItemMeta()
                                    .getCustomModelDataComponent()
                                    .getFloats()
                                    .equals(live.getItemMeta()
                                            .getCustomModelDataComponent()
                                            .getFloats()),
                    "Private marker or ordinary lookalike changed unexpectedly at slot " + slot);
        }
        verifyNumericFrame("near", false);
        verifyNumericFrame("glow", true);
        verifyNumericFrame("custom", false);
        verifyMachine(10, 8);
        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
        require(
                expected("clean-0").equals(read(blocks, DataScope.BLOCK_INVENTORY, FieldKey.LOCATION, machineOwner())),
                "Unloaded numeric machine row mismatch");
        verifyVirtualMenu();
        require(
                expected("old-0")
                        .equals(read(blocks, DataScope.UNIVERSAL_INVENTORY, FieldKey.UNIVERSAL_UUID, LEGACY_UNIVERSAL)),
                "Ownerless persisted row was modified by generic numeric refresh");
        var backup = Slimefun.getItemDoctorService().getResourcePackDoctor().backupPath();
        require(
                backup != null && Files.isRegularFile(backup.resolve("rows.tsv")),
                "Numeric migration omitted persisted before-images");
        require(
                Files.readAllLines(backup.resolve("items.tsv")).stream()
                        .anyMatch(line -> new String(
                                        Base64.getDecoder().decode(line.split("\\t")[0]),
                                        java.nio.charset.StandardCharsets.UTF_8)
                                .startsWith("frame:")),
                "Native frame before-image was not journaled");
    }

    // Exercise the same standalone executors on a persisted marker without a provider and on
    // native Hikari SQL stock. Never install the fixture on a server with real inventories.
    private void verifyStandaloneShopGuards(Chest chest) throws Exception {
        var stock = chest.getBlockInventory();
        for (String name : List.of("ItemModelEnableExecutor", "ItemModelRepairExecutor")) {
            var type = Class.forName(
                    ItemDoctorReport.class.getPackageName() + "." + name, true, Slimefun.class.getClassLoader());
            var constructor = type.getDeclaredConstructor(boolean.class);
            var inspect = type.getDeclaredMethod("inspectInventory", Inventory.class, ItemDoctorReport.class);
            constructor.setAccessible(true);
            inspect.setAccessible(true);
            for (boolean confirm : List.of(false, true)) {
                var report = new ItemDoctorReport(confirm);
                var changed = inspect.invoke(constructor.newInstance(confirm), stock, report);
                require(
                        Boolean.FALSE.equals(changed)
                                && report.getInventories() == 0
                                && report.getFailures() == 0
                                && report.getItemModelReadinessDeferralCounts().equals(
                                        Map.of("QuickShop managed stock: coordinated sale-template migration required", 1L)),
                        name + " did not defer shop stock before reading slots (confirm=" + confirm + "): "
                                + report.getItemModelReadinessDeferralCounts());
            }
        }
    }

    private void verifyMarkedStock() throws Exception {
        var state = Bukkit.getWorlds().getFirst().getBlockAt(14, 180, 14).getState();
        require(state instanceof Chest, "Protected chest disappeared");
        var chest = (Chest) state;
        require(
                OWNER.equals(chest.getPersistentDataContainer()
                        .get(key("quickshop-hikari:chest_shop_owner"), PersistentDataType.STRING)),
                "Protected stock lost its marker");
        var data = (org.bukkit.block.data.type.Chest) chest.getBlockData();
        require(data.getType() == org.bukkit.block.data.type.Chest.Type.SINGLE, "Protected chest changed shape");
        verifyStandaloneShopGuards(chest);
        var slots = chest.getBlockInventory().getContents();
        require(slots.length == 27, "Protected chest size changed");
        // NBT field order can differ across a save and reload. Compare the decoded original
        // including its quantity, model and private bytes, without re-encoding it as a new reference.
        ItemStack original = expected("old-0");
        require(original.equals(slots[0]) && slots[0].getAmount() == 32, "Protected stock changed");
        var meta = slots[0].getItemMeta();
        require(meta.getCustomModelDataComponent().getFloats().equals(List.of(MODEL)),
                "Protected model changed");
        require(Arrays.equals(new byte[] {0, -1, 42, 127},
                        meta.getPersistentDataContainer().get(key("itemsadder:opaque"), PersistentDataType.BYTE_ARRAY)),
                "Protected stock lost private metadata");
        for (int i = 1; i < slots.length; i++) {
            require(slots[i] == null || slots[i].getType().isAir(), "Unexpected protected stock at slot " + i);
        }
    }

    private void verifyPreview() throws Exception {
        idle();
        verifyMarkedStock();
        require(Slimefun.getItemTextureService().getModelData("STEEL_INGOT") == (int) MODEL, "Scan changed mappings");
        require(expected("old-0").equals(chest(8, 8).getBlockInventory().getItem(0)), "Scan changed a stored stack");
        require(
                !Files.exists(Slimefun.instance().getDataFolder().toPath().resolve("resource-pack-doctor.yml")),
                "Scan saved authorization");
    }

    private void verifyCheckpoint() throws Exception {
        idle();
        verifyMarkedStock();
        require(
                Slimefun.getItemDoctorService().getResourcePackDoctor().status().contains("awaiting-restart"),
                "Missing restart checkpoint");
        require(Slimefun.getItemTextureService().getModelData("STEEL_INGOT") == 0, "Mappings were not reset");
        require(
                expected("old-0").equals(chest(8, 8).getBlockInventory().getItem(0)),
                "Items changed before template restart");
        require(!CuriositiesConfig.getConfig().getBoolean("resource-pack.enabled"), "Sender enabled before restart");
    }

    private void verifyInstalled() throws Exception {
        idle();
        require(
                Slimefun.getItemDoctorService().getResourcePackDoctor().status().contains("active"),
                "Cleanup is not active");
        require(
                CuriositiesConfig.getConfig().getBoolean("resource-pack.enabled"),
                "Install did not enable Legacy delivery");
        require(
                "legacy".equals(CuriositiesConfig.getConfig().getString("resource-pack.ownership-mode")),
                "Install did not retain the chosen delivery owner");
        require(
                io.github.thebusybiscuit.slimefun4.core.services.stability.ResourcePackDoctorService.ID_PACK_URL.equals(
                        CuriositiesConfig.getConfig().getString("resource-pack.url")),
                "Install did not pin the ID pack URL");
        require(
                io.github.thebusybiscuit.slimefun4.core.services.stability.ResourcePackDoctorService.ID_PACK_SHA1
                        .equals(CuriositiesConfig.getConfig().getString("resource-pack.sha1")),
                "Install did not pin the matching pack hash");
        verifyContents();
        var backup = Slimefun.getItemDoctorService().getResourcePackDoctor().backupPath();
        require(
                backup != null && Files.isRegularFile(backup.resolve("item-models-current.yml")),
                "Config backup missing");
        var report = Slimefun.getItemDoctorService().getLastReport();
        require(report != null, "Install report missing");
        long deferred = report.getItemModelReadinessDeferralCounts()
                .getOrDefault("QuickShop managed stock: coordinated sale-template migration required", 0L);
        require(deferred > 0, "Install did not defer protected shop stock");
        String block = "block:" + Bukkit.getWorlds().getFirst().getUID() + ":";
        boolean oldStackBackedUp = false;
        boolean bundleBackedUp = false;
        boolean shulkerBackedUp = false;
        for (String line : Files.readAllLines(backup.resolve("items.tsv"))) {
            String[] fields = line.split("\t", -1);
            require(fields.length == 3 && "B".equals(fields[1]), "Malformed install journal");
            String id = new String(Base64.getDecoder().decode(fields[0]), java.nio.charset.StandardCharsets.UTF_8);
            require(!id.startsWith(block + "14:180:14:"), "Protected stock entered the install journal");
            ItemStack original =
                    DataUtils.deserializeItemStack(Base64.getDecoder().decode(fields[2]));
            require(original != null, "Unreadable item journal entry");
            oldStackBackedUp |= id.equals(block + "8:80:8:0") && expected("old-0").equals(original);
            if (id.equals(block + "8:80:8:3")) {
                var children = ((BundleMeta) original.getItemMeta()).getItems();
                require(children.size() == 1 && expected("old-0").equals(children.getFirst()),
                        "Bundle journal lost the original model or child quantity");
                bundleBackedUp = true;
            } else if (id.equals(block + "8:80:8:4")) {
                var container = (Container) ((BlockStateMeta) original.getItemMeta()).getBlockState();
                require(expected("old-0").equals(container.getSnapshotInventory().getItem(0)),
                        "Shulker journal lost the original model or child quantity");
                shulkerBackedUp = true;
            }
        }
        require(bundleBackedUp && shulkerBackedUp, "Missing nested before-image journal");
        require(oldStackBackedUp, "Original native model component missing from before-image journal");
        List<String> rows = Files.readAllLines(backup.resolve("rows.tsv"));
        require(rows.size() >= 3, "Unloaded database before-images missing");
        String legacyPayload = Base64.getEncoder()
                .encodeToString(Files.readAllBytes(getDataFolder().toPath().resolve("legacy-envelope.bin")));
        require(
                rows.stream().anyMatch(line -> line.endsWith("\tB\t" + legacyPayload)),
                "Original legacy object-stream envelope was not backed up byte-for-byte");
        require(Slimefun.getItemDoctorService().getLastReport().getFailures() == 0, "Doctor reported failures");
    }

    private void verifyContents() throws Exception {
        verifyMarkedStock();
        if (Files.exists(getDataFolder().toPath().resolve("menus-prepare.pass"))) {
            verifyMachine(10, 8);
            verifyVirtualMenu();
            require(
                    expected("clean-0")
                            .equals(readSlot(
                                            Slimefun.getDatabaseManager().getBlockDataController(),
                                            DataScope.BLOCK_INVENTORY,
                                            FieldKey.LOCATION,
                                            machineLocation(FAR_BLOCK + 2, FAR_BLOCK),
                                            24)
                                    .getItemStack(FieldKey.INVENTORY_ITEM)),
                    "Distant machine contents did not remain durable");
        }
        for (int slot = 0; slot < 7; slot++) {
            require(
                    expected("clean-" + slot)
                            .equals(chest(8, 8).getBlockInventory().getItem(slot)),
                    "Chest metadata mismatch at slot " + slot);
        }
        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
        require(
                expected("clean-0").equals(read(blocks, DataScope.BLOCK_INVENTORY, FieldKey.LOCATION, machineOwner())),
                "Unloaded machine row mismatch");
        require(
                expected("clean-0")
                        .equals(read(blocks, DataScope.UNIVERSAL_INVENTORY, FieldKey.UNIVERSAL_UUID, UNIVERSAL)),
                "Universal row mismatch");
        require(
                expected("clean-0")
                        .equals(read(blocks, DataScope.UNIVERSAL_INVENTORY, FieldKey.UNIVERSAL_UUID, LEGACY_UNIVERSAL)),
                "Historical object-stream row mismatch");
        var profiles = Slimefun.getDatabaseManager().getProfileDataController();
        require(
                expected("clean-0")
                        .equals(read(profiles, DataScope.BACKPACK_INVENTORY, FieldKey.BACKPACK_ID, BACKPACK)),
                "Backpack row mismatch");
        UUID drop = UUID.fromString(Files.readString(getDataFolder().toPath().resolve("drop.uuid")));
        require(
                Bukkit.getEntity(drop) != null && Bukkit.isOwnedByCurrentRegion(Bukkit.getEntity(drop)),
                "Dropped-item assertion ran outside its entity owner");
        require(
                Bukkit.getEntity(drop) instanceof Item dropped
                        && expected("clean-0").equals(dropped.getItemStack()),
                "Dropped stack mismatch");
    }

    private void verifyUninstalled() throws Exception {
        idle();
        verifyContents();
        if (heldBackpack != null) verifyOwnedBackpackDeferred();
        require(
                !CuriositiesConfig.getConfig().getBoolean("resource-pack.enabled"),
                "Uninstall left the sender enabled");
        require(
                expected("clean-0").equals(chest(8, 8).getBlockInventory().getItem(0)),
                "Uninstall changed clean item data");
        require(
                Slimefun.getItemDoctorService().getLastReport().getItemModelRepairs() == 0,
                "Repeated cleanup was not idempotent");
    }

    private void prepareOwnedBackpack() throws Exception {
        idle();
        require(Slimefun.getSchedulerService().isFolia(), "Ownership-deferral probe requires Folia");
        var profiles = Slimefun.getDatabaseManager().getProfileDataController();
        RecordSet profile = new RecordSet();
        profile.put(FieldKey.BACKPACK_ID, HELD_BACKPACK);
        profile.put(FieldKey.PLAYER_UUID, OWNER);
        profile.put(FieldKey.BACKPACK_SIZE, "9");
        profile.put(FieldKey.BACKPACK_NUMBER, "2");
        profile.put(FieldKey.BACKPACK_NAME, "R2FtZXBsYXkgb3duZWQgYmFja3BhY2s=");
        setData(profiles, new RecordKey(DataScope.BACKPACK_PROFILE), profile);
        write(profiles, DataScope.BACKPACK_INVENTORY, FieldKey.BACKPACK_ID, HELD_BACKPACK, expected("old-0"), false);
        // The normal gameplay API claims this cache entry. Maintenance must not mutate
        // it globally merely because this synthetic server has no connected viewer.
        profiles.getBackpackAsync(HELD_BACKPACK).whenComplete((backpack, failure) -> {
            if (failure != null) {
                fail(failure);
                return;
            }
            at(0, 0, 1L, () -> {
                require(backpack != null, "Gameplay backpack did not load");
                heldBackpack = backpack;
                require(
                        !profiles.runWhileMaintenanceBackpackOwned(backpack, () -> {}),
                        "Gameplay backpack was incorrectly marked maintenance-owned");
                require(
                        expected("old-0").equals(backpack.getInventory().getItem(0)),
                        "Gameplay backpack changed before cleanup");
                pass("ownership-prepare");
            });
        });
    }

    private void verifyOwnedBackpackDeferred() throws Exception {
        idle();
        require(heldBackpack != null, "Missing gameplay-owned backpack fixture");
        require(
                expected("old-0").equals(heldBackpack.getInventory().getItem(0)),
                "Doctor mutated a gameplay-owned backpack without an entity owner");
        require(
                expected("old-0")
                        .equals(read(
                                Slimefun.getDatabaseManager().getProfileDataController(),
                                DataScope.BACKPACK_INVENTORY,
                                FieldKey.BACKPACK_ID,
                                HELD_BACKPACK)),
                "Doctor rewrote the gameplay-owned backpack row");
        require(
                Slimefun.getItemDoctorService().getLastReport().getFailures() == 1 + virtualDeferrals(),
                "Expected only the gameplay-backpack and ownerless-menu deferrals");
        require(
                Slimefun.getItemDoctorService().getLastReport().getItemModelRepairs() == 0,
                "Deferral pass unexpectedly repaired a stack");
    }

    private void idle() {
        require(!Slimefun.getItemDoctorService().getResourcePackDoctor().isSweepActive(), "Doctor pass still running");
    }

    private String machineLocation(int x, int z) {
        return LocationUtils.getLocKey(new Location(Bukkit.getWorlds().getFirst(), x, 80, z));
    }

    private void prepareMachine(int x, int z) throws Exception {
        var location = new Location(Bukkit.getWorlds().getFirst(), x, 80, z);
        require(Bukkit.isOwnedByCurrentRegion(location), "Machine seed is outside its region");
        location.getBlock().setType(Material.FURNACE);
        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
        // An existing empty chunk may not have a loaded Slimefun data container on
        // Folia. Complete its normal load before claiming this is a ready live menu.
        require(blocks.getChunkData(location.getChunk()).isDataLoaded(), "Machine chunk data did not load");
        var data = blocks.createBlock(location, "ELECTRIC_FURNACE");
        require(data.isDataLoaded() && data.getBlockMenu() != null, "Machine menu did not initialize");
        // An output slot keeps the fixture independent of smelting and energy behavior.
        data.getBlockMenu().replaceExistingItem(24, expected("old-0"));
        blocks.saveBlockInventoryAsync(data).get(10, TimeUnit.SECONDS);
        require(
                expected("old-0")
                        .equals(readSlot(
                                        blocks, DataScope.BLOCK_INVENTORY, FieldKey.LOCATION, machineLocation(x, z), 24)
                                .getItemStack(FieldKey.INVENTORY_ITEM)),
                "Machine fixture was not persisted before cleanup");
    }

    private void verifyMachine(int x, int z) throws Exception {
        var location = new Location(Bukkit.getWorlds().getFirst(), x, 80, z);
        require(Bukkit.isOwnedByCurrentRegion(location), "Machine assertion is outside its region");
        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
        var data = blocks.getBlockDataFromCache(location);
        require(
                data != null && data.isDataLoaded() && data.getBlockMenu() != null,
                "Loaded machine inventory is unavailable");
        require(
                expected("clean-0").equals(data.getBlockMenu().getItemInSlot(24)),
                "Loaded machine menu retained or lost item metadata");
        require(
                expected("clean-0")
                        .equals(readSlot(
                                        blocks, DataScope.BLOCK_INVENTORY, FieldKey.LOCATION, machineLocation(x, z), 24)
                                .getItemStack(FieldKey.INVENTORY_ITEM)),
                "Loaded machine cleanup was not saved");
    }

    private void prepareVirtualMenu() throws Exception {
        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
        RecordSet record = new RecordSet();
        record.put(FieldKey.UNIVERSAL_UUID, VIRTUAL_MENU);
        record.put(FieldKey.SLIMEFUN_ID, "PROGRAMMABLE_ANDROID");
        record.put(FieldKey.UNIVERSAL_TRAITS, "INVENTORY");
        setData(blocks, new RecordKey(DataScope.UNIVERSAL_RECORD), record);
        RecordSet row = new RecordSet();
        row.put(FieldKey.UNIVERSAL_UUID, VIRTUAL_MENU);
        row.put(FieldKey.INVENTORY_SLOT, "20");
        byte[] original = DataUtils.serializeItemStackBytesForStorage(expected("old-0"));
        row.put(FieldKey.INVENTORY_ITEM, original);
        setData(blocks, new RecordKey(DataScope.UNIVERSAL_INVENTORY), row);
        Files.write(getDataFolder().toPath().resolve("virtual-original.bin"), original);
        // Use the existing Android menu preset without a block trait/location. This
        // exercises the production ownerless universal inventory path without a player.
        var data = blocks.getUniversalData(UUID.fromString(VIRTUAL_MENU));
        require(data != null, "Virtual menu record is missing");
        blocks.loadUniversalData(data);
        require(data.isDataLoaded() && data.getMenu() != null, "Virtual menu did not load");
        require(expected("old-0").equals(data.getMenu().getItemInSlot(20)), "Virtual menu changed while loading");
    }

    private int virtualDeferrals() {
        return Slimefun.getSchedulerService().isFolia() ? 1 : 0;
    }

    private void verifyVirtualMenu() throws Exception {
        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
        var data = blocks.getUniversalDataFromCache(UUID.fromString(VIRTUAL_MENU));
        require(
                data != null && data.isDataLoaded() && data.getMenu() != null,
                "Virtual menu was dropped from the loaded cache");
        require(
                !data.hasTrait(UniversalDataTrait.BLOCK)
                        && data.getMenu().toInventory().getLocation() == null,
                "Virtual fixture unexpectedly acquired a block owner");
        ItemStack expected = expected(virtualDeferrals() == 1 ? "old-0" : "clean-0");
        require(expected.equals(data.getMenu().getItemInSlot(20)), "Virtual menu cleanup policy mismatch");
        RecordSet row = readSlot(blocks, DataScope.UNIVERSAL_INVENTORY, FieldKey.UNIVERSAL_UUID, VIRTUAL_MENU, 20);
        require(expected.equals(row.getItemStack(FieldKey.INVENTORY_ITEM)), "Virtual menu row mismatch");
        if (virtualDeferrals() == 1) {
            Object value = row.getValue(FieldKey.INVENTORY_ITEM);
            require(
                    value instanceof byte[] bytes
                            && Arrays.equals(
                                    bytes,
                                    Files.readAllBytes(getDataFolder().toPath().resolve("virtual-original.bin"))),
                    "Ownerless Folia row was rewritten instead of deferred");
        }
    }

    private String machineOwner() {
        return machineLocation(2048, 2048);
    }

    private void write(
            com.xzavier0722.mc.plugin.slimefun4.storage.controller.ADataController controller,
            DataScope scope,
            FieldKey ownerField,
            String owner,
            ItemStack item,
            boolean text)
            throws Exception {
        RecordSet row = new RecordSet();
        row.put(ownerField, owner);
        row.put(FieldKey.INVENTORY_SLOT, "0");
        if (text) row.put(FieldKey.INVENTORY_ITEM, DataUtils.serializeItemStack(item));
        else row.put(FieldKey.INVENTORY_ITEM, DataUtils.serializeItemStackBytesForStorage(item));
        setData(controller, new RecordKey(scope), row);
    }

    ItemStack read(
            com.xzavier0722.mc.plugin.slimefun4.storage.controller.ADataController controller,
            DataScope scope,
            FieldKey ownerField,
            String owner)
            throws Exception {
        return readSlot(controller, scope, ownerField, owner, 0).getItemStack(FieldKey.INVENTORY_ITEM);
    }

    RecordSet readSlot(
            com.xzavier0722.mc.plugin.slimefun4.storage.controller.ADataController controller,
            DataScope scope,
            FieldKey ownerField,
            String owner,
            int slot)
            throws Exception {
        RecordKey key = new RecordKey(scope);
        key.addCondition(ownerField, owner);
        key.addCondition(FieldKey.INVENTORY_SLOT, Integer.toString(slot));
        key.addField(FieldKey.INVENTORY_ITEM);
        var method = com.xzavier0722.mc.plugin.slimefun4.storage.controller.ADataController.class.getDeclaredMethod(
                "getData", RecordKey.class);
        method.setAccessible(true);
        @SuppressWarnings("unchecked")
        var rows = (List<RecordSet>) method.invoke(controller, key);
        require(rows.size() == 1, "Expected one inventory fixture row");
        return rows.getFirst();
    }

    private void setData(
            com.xzavier0722.mc.plugin.slimefun4.storage.controller.ADataController controller,
            RecordKey key,
            RecordSet row)
            throws Exception {
        var method = com.xzavier0722.mc.plugin.slimefun4.storage.controller.ADataController.class.getDeclaredMethod(
                "setData", RecordKey.class, RecordSet.class);
        method.setAccessible(true);
        method.invoke(controller, key, row);
    }

    /**
     * Optional real QuickShop-Hikari runtime activation test. This is an
     * actual plugin/service lookup on a disposable native Paper server, not
     * an item trade, configured shop matcher or persisted sale-record test.
     */
    private void verifyQuickShopPublicRuntime() throws Exception {
        var plugin = Bukkit.getPluginManager().getPlugin("QuickShop-Hikari");
        require(plugin != null && plugin.isEnabled(), "Official QuickShop-Hikari did not enable");
        var loader = plugin.getClass().getClassLoader();
        Class<?> apiClass = Class.forName("com.ghostchu.quickshop.api.QuickShopAPI", true, loader);
        Class<?> managerClass = Class.forName("com.ghostchu.quickshop.api.shop.ShopManager", true, loader);
        Class<?> shopClass = Class.forName("com.ghostchu.quickshop.api.shop.Shop", true, loader);
        Class<?> userClass = Class.forName("com.ghostchu.quickshop.api.obj.QUser", true, loader);
        Object api = apiClass.getMethod("getInstance").invoke(null);
        require(api != null, "QuickShop public service was not registered");
        Object manager = apiClass.getMethod("getShopManager").invoke(api);
        require(manager != null && managerClass.isInstance(manager), "QuickShop manager was not initialized");
        for (String method : List.of("getItem", "itemSerializeString", "getPrice", "getOwner", "bukkitLocation")) {
            require(
                    Arrays.stream(shopClass.getMethods())
                            .anyMatch(candidate -> candidate.getName().equals(method)),
                    "QuickShop shop public inherited method missing: " + method);
        }
        Class<?> storageClass = Class.forName("com.ghostchu.quickshop.api.shop.ShopInfoStorage", true, loader);
        require(
                shopClass.getMethod("saveToInfoStorage").getReturnType() == storageClass,
                "QuickShop in-memory prospective storage projection missing");
        require(
                storageClass.getMethod("getItem").getReturnType() == String.class,
                "QuickShop prospective encoded item getter missing");
        require(
                storageClass.getMethod("getOwner").getReturnType() == String.class,
                "QuickShop prospective owner getter missing");
        require(
                storageClass.getMethod("getPrice").getReturnType() == double.class,
                "QuickShop prospective price getter missing");
        require(
                shopClass.getMethod("matches", ItemStack.class).getReturnType() == boolean.class,
                "QuickShop matcher method is not public boolean");
        require(
                userClass.getMethod("serialize").getReturnType() == String.class,
                "QuickShop owner serializer method missing");
        var world = Bukkit.getWorlds().getFirst();
        var block = world.getBlockAt(3, 180, 3);
        require(block.getType().isAir(), "QuickShop API smoke test world block already occupied");
        // Keep this activation probe strictly read-only on both boots. No
        // chest or shop fixture is created here; true trade/DB tests are separate.
        Object shop = managerClass.getMethod("getShop", Location.class).invoke(manager, block.getLocation());
        require(shop == null, "Fresh disposable chest unexpectedly has a persisted QuickShop");
        verifyRealQuickShopMatcher(apiClass, api, loader, plugin);
        verifyRealQuickShopInMemoryProjection(
                api, loader, manager, managerClass, shopClass, storageClass, userClass, block.getLocation());
        Bukkit.getLogger().info("SFL_REAL_QUICKSHOP_API_ACTIVATION_PASS");
    }

    /**
     * Observes the real, configured QuickShop matcher on detached, synthetic
     * Slimefun-like items on a native Paper server. A matcher accepting
     * mismatched PDC/legacy presentation NEVER authorizes Doctor repair.
     * The Python runner compares these redacted outcomes across two JVM boots.
     */
    private void verifyRealQuickShopMatcher(
            Class<?> apiClass, Object api, ClassLoader loader, org.bukkit.plugin.Plugin quickShop) throws Exception {
        Class<?> matcherClass = Class.forName("com.ghostchu.quickshop.api.shop.ItemMatcher", true, loader);
        Object matcher = apiClass.getMethod("getItemMatcher").invoke(api);
        require(matcher != null && matcherClass.isInstance(matcher), "Real QuickShop item matcher was not initialized");
        var compare = matcherClass.getMethod("matches", ItemStack.class, ItemStack.class);
        var old = new ItemStack(Material.PAPER);
        var originalMeta = old.getItemMeta();
        originalMeta.displayName(
                Component.text("Carbonado").decoration(net.kyori.adventure.text.format.TextDecoration.BOLD, true));
        originalMeta.lore(List.of(Component.text("Old paper shop item")));
        originalMeta
                .getPersistentDataContainer()
                .set(key("slimefun:slimefun_item"), PersistentDataType.STRING, "CARBONADO");
        originalMeta.getPersistentDataContainer().set(key("addon:stored_owner"), PersistentDataType.LONG, 72527L);
        old.setItemMeta(originalMeta);
        var fresh = old.clone();
        var freshMeta = fresh.getItemMeta();
        freshMeta.displayName(
                Component.text("Carbonado").decoration(net.kyori.adventure.text.format.TextDecoration.BOLD, false));
        fresh.setItemMeta(freshMeta);
        var wrongId = old.clone();
        var wrongMeta = wrongId.getItemMeta();
        wrongMeta
                .getPersistentDataContainer()
                .set(key("slimefun:slimefun_item"), PersistentDataType.STRING, "CARBON_CHUNK");
        wrongId.setItemMeta(wrongMeta);
        var typedOwner = old.clone();
        var typedMeta = typedOwner.getItemMeta();
        typedMeta.getPersistentDataContainer().set(key("addon:stored_owner"), PersistentDataType.INTEGER, 72527);
        typedOwner.setItemMeta(typedMeta);
        byte[][] originals = {
            old.serializeAsBytes(), fresh.serializeAsBytes(),
            wrongId.serializeAsBytes(), typedOwner.serializeAsBytes()
        };

        boolean same = (Boolean) compare.invoke(matcher, old.clone(), old.clone());
        boolean oldFresh = (Boolean) compare.invoke(matcher, old.clone(), fresh.clone());
        boolean oldWrongId = (Boolean) compare.invoke(matcher, old.clone(), wrongId.clone());
        boolean oldTypedOwner = (Boolean) compare.invoke(matcher, old.clone(), typedOwner.clone());
        require(same, "Real QuickShop matcher rejected an identical detached stack");
        require(
                Arrays.equals(originals[0], old.serializeAsBytes())
                        && Arrays.equals(originals[1], fresh.serializeAsBytes())
                        && Arrays.equals(originals[2], wrongId.serializeAsBytes())
                        && Arrays.equals(originals[3], typedOwner.serializeAsBytes()),
                "Real QuickShop matcher mutated a source item");
        // Hikari can expose the active matcher while Bukkit JavaPlugin.getConfig()
        // is null on a first fresh disposable boot. The matcher verdicts are the
        // authoritative observation; an unavailable config is recorded UNKNOWN.
        var bukkitConfig = ((JavaPlugin) quickShop).getConfig();
        int workType = bukkitConfig == null ? -1 : bukkitConfig.getInt("matcher.work-type", -1);
        String outcomes = "work-type=" + workType
                + ";same=" + same
                + ";old-current=" + oldFresh
                + ";different-slimefun-id=" + oldWrongId
                + ";different-owner-pdc-type=" + oldTypedOwner + "\\n";
        Files.writeString(getDataFolder().toPath().resolve("quickshop-matcher-observed.txt"), outcomes);
        getLogger().info("SFL_REAL_QUICKSHOP_MATCHER_OBSERVATION_PASS " + outcomes.trim() + ";diagnostic-only=true");
    }

    /**
     * Native upstream QuickShop ContainerShop save projection on synthetic
     * in-memory fixtures. Never call createShop, registerShop, loadShop,
     * database APIs or trade; zero production records are involved.
     */
    private void verifyRealQuickShopInMemoryProjection(
            Object api,
            ClassLoader loader,
            Object manager,
            Class<?> managerClass,
            Class<?> shopClass,
            Class<?> storageClass,
            Class<?> userClass,
            Location location)
            throws Exception {
        Class<?> qsClass = Class.forName("com.ghostchu.quickshop.QuickShop", true, loader);
        Class<?> container = Class.forName("com.ghostchu.quickshop.shop.ContainerShop", true, loader);
        Class<?> userImpl = Class.forName("com.ghostchu.quickshop.obj.QUserImpl", true, loader);
        Class<?> managerImpl = Class.forName("com.ghostchu.quickshop.shop.SimpleShopManager", true, loader);
        Class<?> shopKind = Class.forName("com.ghostchu.quickshop.api.shop.IShopType", true, loader);
        Class<?> shopState = Class.forName("com.ghostchu.quickshop.api.shop.state.ShopState", true, loader);
        Class<?> benefit = Class.forName("com.ghostchu.quickshop.api.economy.benefit.BenefitProvider", true, loader);
        Class<?> benefitImpl = Class.forName("com.ghostchu.quickshop.economy.QSBenefitProvider", true, loader);
        Class<?> cacheImpl =
                Class.forName("com.ghostchu.quickshop.shop.cache.SimpleShopInventoryCountCache", true, loader);
        // The already-initialized public API singleton is the actual
        // QuickShop implementation. Avoid reflecting QuickShop's full public
        // method table: optional PlaceholderAPI method signatures are absent
        // on the minimal disposable server.
        require(qsClass.isInstance(api), "QuickShop public API singleton is not the implementation");
        Object qs = api;
        Object owner = userImpl.getMethod("createFullFilled", UUID.class, String.class, boolean.class)
                .invoke(null, UUID.fromString(OWNER), "DoctorSynthetic", false);
        String ownerKey = (String) userClass.getMethod("serialize").invoke(owner);
        require(ownerKey != null && !ownerKey.isBlank(), "QuickShop synthetic owner cannot serialize");
        Object sell = managerImpl.getField("SELLING_TYPE").get(null);
        Object active = managerImpl.getField("ACTIVE_STATE").get(null);
        var make = container.getConstructor(
                qsClass,
                long.class,
                Location.class,
                double.class,
                ItemStack.class,
                userClass,
                boolean.class,
                shopKind,
                shopState,
                Map.class,
                String.class,
                boolean.class,
                userClass,
                String.class,
                String.class,
                String.class,
                Map.class,
                benefit,
                cacheImpl);
        var save = shopClass.getMethod("saveToInfoStorage");
        var encodedGetter = storageClass.getMethod("getItem");
        var ownerGetter = storageClass.getMethod("getOwner");
        var priceGetter = storageClass.getMethod("getPrice");
        var cachedGetter = shopClass.getMethod("itemSerializeString");
        var old = new ItemStack(Material.PAPER);
        var oldMeta = old.getItemMeta();
        oldMeta.displayName(
                Component.text("Carbonado").decoration(net.kyori.adventure.text.format.TextDecoration.BOLD, true));
        oldMeta.getPersistentDataContainer().set(key("slimefun:slimefun_item"), PersistentDataType.STRING, "CARBONADO");
        oldMeta.getPersistentDataContainer().set(key("addon:stored_owner"), PersistentDataType.LONG, 72527L);
        old.setItemMeta(oldMeta);
        var fresh = old.clone();
        var freshMeta = fresh.getItemMeta();
        freshMeta.displayName(
                Component.text("Carbonado").decoration(net.kyori.adventure.text.format.TextDecoration.BOLD, false));
        fresh.setItemMeta(freshMeta);
        var wrongId = old.clone();
        var idMeta = wrongId.getItemMeta();
        idMeta.getPersistentDataContainer()
                .set(key("slimefun:slimefun_item"), PersistentDataType.STRING, "CARBON_CHUNK");
        wrongId.setItemMeta(idMeta);
        var wrongType = old.clone();
        var typedMeta = wrongType.getItemMeta();
        typedMeta.getPersistentDataContainer().set(key("addon:stored_owner"), PersistentDataType.INTEGER, 72527);
        wrongType.setItemMeta(typedMeta);
        ItemStack[] originals = {old, fresh, wrongId, wrongType};
        byte[][] source =
                Arrays.stream(originals).map(ItemStack::serializeAsBytes).toArray(byte[][]::new);
        String[] representations = new String[originals.length];
        for (int i = 0; i < originals.length; i++) {
            // The upstream ContainerShop constructor explicitly forbids
            // persistent storage writes. No shop registration follows.
            Object shop = make.newInstance(
                    qs,
                    -1L,
                    location,
                    27.25d,
                    originals[i].clone(),
                    owner,
                    false,
                    sell,
                    active,
                    Map.of(),
                    null,
                    true,
                    null,
                    "QuickShop-Hikari",
                    "disposable-in-memory-only",
                    null,
                    Map.of(),
                    benefitImpl.getConstructor().newInstance(),
                    cacheImpl.getConstructor().newInstance());
            String cached = (String) cachedGetter.invoke(shop);
            require(cached != null && !cached.isBlank(), "QuickShop synthetic internal cache is absent");
            Object first = save.invoke(shop);
            Object second = save.invoke(shop);
            require(first != null && second != null, "QuickShop prospective save DTO absent");
            String serialized = (String) encodedGetter.invoke(first);
            require(
                    serialized != null && !serialized.isBlank() && serialized.length() <= 1_048_576,
                    "QuickShop prospective item encoding is missing or too large");
            // Official SHA-pinned PaperPlatform 6.3.0.4 uses native item
            // bytes inside a Base64 envelope. Prove the prospective DB
            // payload contains the precise ORIGINAL item, including PDC
            // types, display components and Slimefun ID. Comparing merely
            // distinct Base64 strings is insufficient to prove preservation.
            byte[] encodedNative = Base64.getDecoder().decode(serialized);
            require(
                    Arrays.equals(source[i], encodedNative),
                    "Real QuickShop prospective save altered original native item bytes");
            ItemStack reloadedNative = ItemStack.deserializeBytes(encodedNative);
            require(
                    Arrays.equals(source[i], reloadedNative.serializeAsBytes()),
                    "Real QuickShop prospective save failed native item round-trip");
            require(
                    serialized.equals(encodedGetter.invoke(second)),
                    "QuickShop save projection changed across two reads");
            require(
                    ownerKey.equals(ownerGetter.invoke(first)) && ownerKey.equals(ownerGetter.invoke(second)),
                    "QuickShop prospective shop owner was not preserved");
            require(
                    Double.doubleToLongBits(27.25d)
                                    == Double.doubleToLongBits(((Number) priceGetter.invoke(first)).doubleValue())
                            && Double.doubleToLongBits(27.25d)
                                    == Double.doubleToLongBits(((Number) priceGetter.invoke(second)).doubleValue()),
                    "QuickShop prospective shop price was not preserved");
            require(
                    Arrays.equals(source[i], originals[i].serializeAsBytes()),
                    "QuickShop in-memory projection mutated a source item");
            representations[i] = serialized;
        }
        require(
                !representations[0].equals(representations[1]),
                "QuickShop save projection collapsed legacy/current style");
        require(!representations[0].equals(representations[2]), "QuickShop save projection collapsed Slimefun ID");
        require(!representations[0].equals(representations[3]), "QuickShop save projection collapsed typed metadata");
        require(
                managerClass.getMethod("getShop", Location.class).invoke(manager, location) == null,
                "QuickShop in-memory fixture was unexpectedly registered");
        Files.writeString(
                getDataFolder().toPath().resolve("quickshop-prospective-observed.txt"),
                "in-memory-only=true;unregistered=true;encoding-stable=true;"
                        + "owner-price-stable=true;style-distinct=true;slimefun-id-distinct=true;"
                        + "typed-pdc-distinct=true;source-unchanged=true;"
                        + "saved-native-bytes-identical=true\\n");
        getLogger()
                .info("SFL_QUICKSHOP_IN_MEMORY_PROJECTION_PASS " + "no-sql=true;no-registration=true;no-trades=true");
    }

    // IDs from QuickShop-Hikari 6.3.0.4 SellingType and BuyingType.
    private enum Listing {
        SELLING(0, 27.25d),
        BUYING(1, 14.75d);

        final int type;
        final double price;

        Listing(int type, double price) {
            this.type = type;
            this.price = price;
        }
    }

    private Listing listing(String action) throws Exception {
        if (action.startsWith("quickshop-db-")) return Listing.SELLING;
        Path marker = getDataFolder().toPath().resolve("disposable-shop-side.txt");
        require(Files.isRegularFile(marker) && !Files.isSymbolicLink(marker), "Missing disposable shop type");
        return switch (Files.readString(marker)) {
            case "BUYING\n" -> Listing.BUYING;
            case "SELLING\n" -> Listing.SELLING;
            default -> throw new IllegalStateException("Unrecognized disposable shop type");
        };
    }

    /**
     * This is a TEST PLUGIN ONLY, loaded exclusively in a brand-new disposable
     * server directory. It deliberately creates one synthetic shop in that
     * server's isolated QuickShop database; production Doctor never
     * calls registration or any database writer.
     */
    private void prepareQuickShopDisposableSqlFixture(String action) throws Exception {
        var listing = listing(action);
        boolean numeric = action.equals("quickshop-numeric-prepare");
        boolean steel = numeric || action.equals("quickshop-pair-prepare");
        var loc = Bukkit.getWorlds().getFirst().getBlockAt(6, 180, 6).getLocation();
        require(loc.getBlock().getType().isAir(), "QuickShop disposable SQL test site was already used");
        require(
                !Files.exists(getDataFolder().toPath().resolve(action + ".pass")),
                "Refusing duplicate disposable shop insertion");
        var quickShop = Bukkit.getPluginManager().getPlugin("QuickShop-Hikari");
        require(quickShop != null && quickShop.isEnabled(), "Official QuickShop is absent");
        var loader = quickShop.getClass().getClassLoader();
        var apiType = Class.forName("com.ghostchu.quickshop.api.QuickShopAPI", true, loader);
        var managerType = Class.forName("com.ghostchu.quickshop.api.shop.ShopManager", true, loader);
        var shopType = Class.forName("com.ghostchu.quickshop.api.shop.Shop", true, loader);
        var userType = Class.forName("com.ghostchu.quickshop.api.obj.QUser", true, loader);
        var qsImpl = Class.forName("com.ghostchu.quickshop.QuickShop", true, loader);
        var containerType = Class.forName("com.ghostchu.quickshop.shop.ContainerShop", true, loader);
        var userImpl = Class.forName("com.ghostchu.quickshop.obj.QUserImpl", true, loader);
        var managerImpl = Class.forName("com.ghostchu.quickshop.shop.SimpleShopManager", true, loader);
        var kind = Class.forName("com.ghostchu.quickshop.api.shop.IShopType", true, loader);
        var state = Class.forName("com.ghostchu.quickshop.api.shop.state.ShopState", true, loader);
        var benefit = Class.forName("com.ghostchu.quickshop.api.economy.benefit.BenefitProvider", true, loader);
        var benefitImpl = Class.forName("com.ghostchu.quickshop.economy.QSBenefitProvider", true, loader);
        var countCache = Class.forName("com.ghostchu.quickshop.shop.cache.SimpleShopInventoryCountCache", true, loader);
        var blockPos = Class.forName("com.ghostchu.quickshop.api.serialize.BlockPos", true, loader);
        Object api = apiType.getMethod("getInstance").invoke(null);
        require(qsImpl.isInstance(api), "Official QuickShop implementation singleton unavailable");
        Object manager = apiType.getMethod("getShopManager").invoke(api);
        require(
                managerType.getMethod("getShop", Location.class).invoke(manager, loc) == null,
                "Refusing to replace an existing shop");
        var old = quickShopPersistedItem(steel);
        loc.getBlock().setType(Material.CHEST);
        var chest = (Chest) loc.getBlock().getState();
        var inventory = chest.getBlockInventory();
        require(inventory.isEmpty() && inventory.getSize() == 27, "Expected an empty single QuickShop chest");
        inventory.setContents(quickShopStock(steel));
        verifyQuickShopStock(chest, quickShopStock(steel));
        if (numeric) {
            var block = loc.getWorld().getBlockAt(10, 180, 6);
            require(block.getType().isAir(), "Refusing to replace an existing control block");
            block.setType(Material.CHEST);
            var control = ((Chest) block.getState()).getBlockInventory();
            require(control.isEmpty(), "Unexpected existing control inventory");
            control.setItem(0, inventory.getItem(0).clone());
        }
        Object owner = userImpl.getMethod("createFullFilled", UUID.class, String.class, boolean.class)
                .invoke(null, UUID.fromString(OWNER), "DoctorSynthetic", true);
        Object symbol = blockPos.getConstructor(Location.class).newInstance(loc);
        String link = (String) blockPos.getMethod("serialize").invoke(symbol);
        Object shop = containerType
                .getConstructor(
                        qsImpl,
                        long.class,
                        Location.class,
                        double.class,
                        ItemStack.class,
                        userType,
                        boolean.class,
                        kind,
                        state,
                        Map.class,
                        String.class,
                        boolean.class,
                        userType,
                        String.class,
                        String.class,
                        String.class,
                        Map.class,
                        benefit,
                        countCache)
                .newInstance(
                        api,
                        -1L,
                        loc,
                        listing.price,
                        old.clone(),
                        owner,
                        false,
                        managerImpl.getField(listing.name() + "_TYPE").get(null),
                        managerImpl.getField("ACTIVE_STATE").get(null),
                        Map.of(),
                        null,
                        true,
                        null,
                        quickShop.getName(),
                        link,
                        null,
                        Map.of(),
                        benefitImpl.getConstructor().newInstance(),
                        countCache.getConstructor().newInstance());
        verifyQuickShopStock(chest, quickShopStock(steel));
        // registerShop(..., true) is used ONLY in this disposable fixture:
        // unlike prospective saveToInfoStorage, it deliberately writes a
        // synthetic row to a fresh isolated QuickShop test database.
        var registration = (java.util.concurrent.CompletableFuture<?>)
                managerType.getMethod("registerShop", shopType, boolean.class).invoke(manager, shop, true);
        registration.whenComplete((result, failure) -> at(0, 0, 1L, () -> {
            try {
                require(failure == null, "QuickShop test database registration failed");
                long registeredId = ((Number) shopType.getMethod("getShopId").invoke(shop)).longValue();
                require(registeredId > 0, "QuickShop assigned no persisted shop ID");
                verifyQuickShopDisposableSqlFixture(action, registeredId);
                pass(action);
            } catch (Throwable problem) {
                fail(problem);
            }
        }));
    }

    private ItemStack quickShopPersistedItem(boolean numeric) {
        // The synthetic PAPER/CARBONADO matcher fixture is ineligible for numeric refresh.
        // The separate owner test needs a registered ID with its actual base material.
        var old = new ItemStack(numeric ? Material.IRON_INGOT : Material.PAPER, 1);
        var meta = old.getItemMeta();
        meta.displayName(Component.text(numeric ? "Steel Ingot" : "Carbonado")
                .decoration(net.kyori.adventure.text.format.TextDecoration.BOLD, true));
        meta.lore(List.of(Component.text("Original shop stock")));
        meta.getPersistentDataContainer()
                .set(key("slimefun:slimefun_item"), PersistentDataType.STRING, numeric ? "STEEL_INGOT" : "CARBONADO");
        meta.getPersistentDataContainer().set(key("addon:stored_owner"), PersistentDataType.LONG, 72527L);
        old.setItemMeta(meta);
        return old;
    }

    /** Two matching sale stacks, two similar-looking controls and unrelated physical inventory. */
    private ItemStack[] quickShopStock(boolean numeric) {
        var stock = new ItemStack[27];
        stock[0] = quickShopPersistedItem(numeric);
        stock[0].setAmount(23);
        stock[8] = quickShopPersistedItem(numeric);
        stock[8].setAmount(7);
        var differentId = stock[8].getItemMeta();
        differentId
                .getPersistentDataContainer()
                .set(
                        key("slimefun:slimefun_item"),
                        PersistentDataType.STRING,
                        numeric ? "DAMASCUS_STEEL_INGOT" : "CARBON");
        stock[8].setItemMeta(differentId);
        stock[13] = quickShopPersistedItem(numeric);
        stock[13].setAmount(11);
        var typed = stock[13].getItemMeta();
        typed.getPersistentDataContainer().set(key("addon:stored_owner"), PersistentDataType.STRING, "72527");
        stock[13].setItemMeta(typed);
        stock[18] = quickShopPersistedItem(numeric);
        stock[18].setAmount(5);
        stock[26] = new ItemStack(Material.EMERALD, 13);
        return stock;
    }

    private record QuickShopSlot(int amount, String sha256) {}

    private QuickShopSlot[] verifyQuickShopStock(Chest chest, ItemStack[] expected) throws Exception {
        var data = (org.bukkit.block.data.type.Chest) chest.getBlockData();
        require(data.getType() == org.bukkit.block.data.type.Chest.Type.SINGLE, "QuickShop chest changed shape");
        var contents = chest.getBlockInventory().getContents();
        require(contents.length == expected.length, "QuickShop inventory size changed");
        var slots = new QuickShopSlot[contents.length];
        var digest = MessageDigest.getInstance("SHA-256");
        for (int i = 0; i < contents.length; i++) {
            var actual = contents[i];
            if (expected[i] == null) {
                require(actual == null || actual.getType().isAir(), "Unexpected item in empty QuickShop slot " + i);
                slots[i] = new QuickShopSlot(0, "");
                continue;
            }
            require(actual != null && actual.getAmount() == expected[i].getAmount(), "QuickShop count changed at " + i);
            byte[] raw = actual.serializeAsBytes();
            require(Arrays.equals(expected[i].serializeAsBytes(), raw), "QuickShop item bytes changed at " + i);
            slots[i] = new QuickShopSlot(actual.getAmount(), HexFormat.of().formatHex(digest.digest(raw)));
        }
        return slots;
    }

    private void changeQuickShopPair(String action) throws Exception {
        // Check the live SQL row, owner, template, projection and every physical slot immediately before mutation.
        String prerequisite = switch (action) {
            case "quickshop-pair-veto", "quickshop-pair-apply" -> "quickshop-pair-before";
            case "quickshop-pair-rollback" -> "quickshop-pair-reopen";
            case "quickshop-pair-partial" -> "quickshop-pair-restored";
            case "quickshop-pair-recover" -> "quickshop-pair-mixed";
            default -> throw new IllegalArgumentException("Unknown shop transition");
        };
        var pair = checkQuickShopFixture(prerequisite, null, false);
        var candidate = modeled(quickShopPersistedItem(true), List.of(MODEL), false);
        if (action.endsWith("-veto")) {
            pair.verifyVeto(candidate);
            verifyQuickShopDisposableSqlFixture(action, null);
            pass(action);
            return;
        }
        var update = pair.change(candidate, action);
        update.whenComplete((result, failure) -> at(0, 0, 2L, () -> {
            if (failure != null) throw new IllegalStateException("Disposable Hikari update failed", failure);
            // A completed future can also mean an ignored or cancelled update. Read the database again.
            verifyQuickShopDisposableSqlFixture(action, null);
            pass(action);
        }));
    }

    private void verifyQuickShopDisposableSqlFixture(String action, Long registeredId) throws Exception {
        checkQuickShopFixture(action, registeredId, true);
    }

    /**
     * Read the actual Hikari database row, not a projected in-memory DTO,
     * then check a physical-world chest after an independent JVM restart.
     * All item, owner and price data are synthetic and never logged.
     */
    private QuickShopPairProbe checkQuickShopFixture(String action, Long registeredId, boolean publish)
            throws Exception {
        var listing = listing(action);
        boolean numeric = action.startsWith("quickshop-numeric-");
        boolean paired = action.startsWith("quickshop-pair-");
        boolean trade = action.startsWith("quickshop-trade-");
        boolean restart = trade && action.endsWith("-restart");
        var player = trade ? QuickShopPairProbe.tradePlayer(this) : null;
        boolean partial = action.equals("quickshop-pair-partial") || action.equals("quickshop-pair-mixed");
        if (partial || action.equals("quickshop-pair-recover") || action.equals("quickshop-pair-recovered")) {
            QuickShopPairProbe.requireRecoveryFixture(this);
        }
        boolean changed = partial
                || action.equals("quickshop-pair-apply")
                || action.equals("quickshop-pair-reopen")
                || action.startsWith("quickshop-trade-candidate");
        if (paired) QuickShopPairProbe.requireIsolation(this);
        var loc = Bukkit.getWorlds().getFirst().getBlockAt(6, 180, 6).getLocation();
        require(loc.getBlock().getType() == Material.CHEST, "Persisted QuickShop fixture chest missing after restart");
        ItemStack sale = quickShopPersistedItem(numeric || paired || trade);
        var expectedStock = quickShopStock(numeric || paired || trade);
        if (changed) {
            sale = modeled(sale, List.of(MODEL), false);
            for (int index : partial ? List.of(0) : List.of(0, 18)) {
                expectedStock[index] = modeled(expectedStock[index], List.of(MODEL), false);
            }
        }
        var physical = restart ? QuickShopTradeProbe.afterStock(expectedStock, listing == Listing.BUYING) : expectedStock;
        var slots = verifyQuickShopStock((Chest) loc.getBlock().getState(), physical);
        var quickShop = Bukkit.getPluginManager().getPlugin("QuickShop-Hikari");
        require(quickShop != null && quickShop.isEnabled(), "Official QuickShop unavailable");
        var loader = quickShop.getClass().getClassLoader();
        var api = Class.forName("com.ghostchu.quickshop.api.QuickShopAPI", true, loader);
        var dbType = Class.forName("com.ghostchu.quickshop.api.database.DatabaseHelper", true, loader);
        var recordType = Class.forName("com.ghostchu.quickshop.api.database.bean.ShopRecord", true, loader);
        var dataType = Class.forName("com.ghostchu.quickshop.api.database.bean.DataRecord", true, loader);
        var infoType = Class.forName("com.ghostchu.quickshop.api.database.bean.InfoRecord", true, loader);
        var userType = Class.forName("com.ghostchu.quickshop.api.obj.QUser", true, loader);
        Object instance = api.getMethod("getInstance").invoke(null);
        Object database = api.getMethod("getDatabaseHelper").invoke(instance);
        @SuppressWarnings("unchecked")
        var records = (List<Object>) dbType.getMethod("listShops", String.class, boolean.class)
                .invoke(database, loc.getWorld().getName(), false);
        require(records.size() == 1, "QuickShop disposable database must contain exactly one shop row");
        Object record = records.getFirst();
        Object info = recordType.getMethod("getInfoRecord").invoke(record);
        long sqlId = ((Number) infoType.getMethod("getShopId").invoke(info)).longValue();
        require(sqlId > 0 && (registeredId == null || registeredId == sqlId), "QuickShop SQL row identity changed");
        require(
                loc.getWorld().getName().equals(infoType.getMethod("getWorld").invoke(info))
                        && ((Number) infoType.getMethod("getX").invoke(info)).intValue() == loc.getBlockX()
                        && ((Number) infoType.getMethod("getY").invoke(info)).intValue() == loc.getBlockY()
                        && ((Number) infoType.getMethod("getZ").invoke(info)).intValue() == loc.getBlockZ(),
                "QuickShop persisted the wrong physical shop location");
        Object data = recordType.getMethod("getDataRecord").invoke(record);
        String persistedItem = (String) dataType.getMethod("getEncoded").invoke(data);
        require(
                persistedItem != null
                        && !persistedItem.isBlank()
                        && Arrays.equals(
                                sale.serializeAsBytes(), Base64.getDecoder().decode(persistedItem)),
                "QuickShop persisted SQL item bytes differ from the original legacy shop item");
        Object owner = dataType.getMethod("getOwner").invoke(data);
        require(
                owner != null && ((String) userType.getMethod("serialize").invoke(owner)).equals(OWNER),
                "QuickShop persisted the wrong real-player UUID owner");
        require(
                Double.doubleToLongBits(listing.price)
                        == Double.doubleToLongBits(
                                ((Number) dataType.getMethod("getPrice").invoke(data)).doubleValue()),
                "QuickShop persisted the wrong exact shop price");
        var managerType = Class.forName("com.ghostchu.quickshop.api.shop.ShopManager", true, loader);
        Object manager = api.getMethod("getShopManager").invoke(instance);
        var shopType = Class.forName("com.ghostchu.quickshop.api.shop.Shop", true, loader);
        Object loaded = managerType.getMethod("getShop", Location.class).invoke(manager, loc);
        require(loaded != null, "QuickShop persisted row was not restored to runtime shop lookup");
        long loadedId = ((Number) shopType.getMethod("getShopId").invoke(loaded)).longValue();
        require(loadedId == sqlId, "Loaded QuickShop ID differs from the SQL row");
        require(
                Double.doubleToLongBits(listing.price)
                        == Double.doubleToLongBits(
                                ((Number) shopType.getMethod("getPrice").invoke(loaded)).doubleValue()),
                "QuickShop loaded shop price changed");
        Object loadedOwner = shopType.getMethod("getOwner").invoke(loaded);
        require(
                loadedOwner != null
                        && OWNER.equals(userType.getMethod("serialize").invoke(loadedOwner)),
                "QuickShop loaded shop lost its real-player UUID owner");
        var view = (ItemStack) shopType.getMethod("getItem").invoke(loaded);
        require(
                view != null && Arrays.equals(sale.serializeAsBytes(), view.serializeAsBytes()),
                "QuickShop loaded shop sale item does not equal original native item bytes");
        require(
                Arrays.equals(slots, verifyQuickShopStock((Chest) loc.getBlock().getState(), physical)),
                "Reading the QuickShop row changed stock");
        String phase = action.substring(action.lastIndexOf('-') + 1);
        var observation = new java.util.LinkedHashMap<String, Object>();
        observation.put("phase", phase);
        if (registeredId != null) observation.put("registered_id", registeredId);
        observation.put("sql_id", sqlId);
        observation.put("loaded_id", loadedId);
        observation.put(
                "total_items",
                Arrays.stream(slots).mapToInt(QuickShopSlot::amount).sum());
        observation.put("slots", slots);
        if (paired || numeric || trade) {
            var type = Class.forName("com.ghostchu.quickshop.api.shop.IShopType", true, loader);
            Object loadedType = shopType.getMethod("shopType").invoke(loaded);
            int live = (int) type.getMethod("id").invoke(loadedType);
            int sql = (int) dataType.getMethod("getType").invoke(data);
            boolean offline = Bukkit.getPlayer(UUID.fromString(OWNER)) == null;
            require(
                    offline
                            && sql == listing.type
                            && live == listing.type
                            && listing.name().equals(type.getMethod("identifier").invoke(loadedType))
                            && (boolean) type.getMethod("isBuying").invoke(loadedType) == (listing == Listing.BUYING),
                    "Unexpected Hikari listing type or online test owner");
            observation.put("owner_offline", offline);
            observation.put("sql_type", sql);
            observation.put("loaded_type", live);
        }
        QuickShopPairProbe pair = null;
        if (paired) {
            pair = new QuickShopPairProbe(this, loader, manager, loaded, loc, sqlId, sale, expectedStock);
            observation.put("pair", pair.inspect(phase, data, quickShopPersistedItem(true), quickShopStock(true)));
        }
        if (trade) {
            var check = new QuickShopPairProbe(this, loader, manager, loaded, loc, sqlId, sale, expectedStock);
            var terms = check.inspectState(
                    changed ? "reopen" : "before", data, quickShopPersistedItem(true), quickShopStock(true), physical);
            boolean seed = action.equals("quickshop-trade-seed");
            var counts = seed
                    ? Map.of("pre_migration",
                            QuickShopTradeProbe.seed(this, player, loader, manager, loaded, sale, expectedStock))
                    : QuickShopTradeProbe.trade(this, player, loader, manager, loaded, sale, expectedStock, restart);
            var post = seed ? expectedStock : QuickShopTradeProbe.afterStock(expectedStock, listing == Listing.BUYING);
            verifyQuickShopStock((Chest) loc.getBlock().getState(), post);
            require(
                    player == QuickShopPairProbe.tradePlayer(this)
                            && terms.equals(check.inspectState(
                                    changed ? "reopen" : "before",
                                    data,
                                    quickShopPersistedItem(true),
                                    quickShopStock(true),
                                    post)),
                    "Trade changed the player or listing terms");
            Files.writeString(
                    getDataFolder().toPath().resolve(action + ".json"),
                    new Gson().toJson(Map.of("stage", action, "sql_id", sqlId, "pair", terms, "counts", counts)) + "\n",
                    StandardOpenOption.CREATE_NEW);
            return null;
        }
        if (!publish) return pair;
        if (paired && List.of("before", "reopen", "restored", "recovered").contains(phase)) {
            observation.put("transfer", pair.transfer());
            require(
                    Arrays.equals(slots, verifyQuickShopStock((Chest) loc.getBlock().getState(), physical)),
                    "Hikari transfer rollback changed physical stock");
        }
        if (numeric) {
            var direct = managerType.getMethod("getShop", Location.class, boolean.class);
            var managed = direct.invoke(manager, loc, true);
            var control = loc.getWorld().getBlockAt(10, 180, 6).getLocation();
            require(
                    managed != null
                            && ((Number) shopType.getMethod("getShopId").invoke(managed)).longValue() == sqlId
                            && direct.invoke(manager, control, true) == null,
                    "QuickShop owner or control lookup changed");
            var stockChest = (Chest) loc.getBlock().getState();
            verifyStandaloneShopGuards(stockChest);
            require(Arrays.equals(slots, verifyQuickShopStock(stockChest, physical)),
                    "Standalone item-models commands changed managed shop stock");
            observation.put("numeric", verifyQuickShopNumericControl(phase, control));
        }
        Files.writeString(
                getDataFolder().toPath().resolve(action + ".json"),
                new Gson().toJson(observation) + "\n",
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);
        Files.writeString(
                getDataFolder().toPath().resolve("quickshop-db-observed.txt"),
                "synthetic-only=true;isolated-sql-row=true;shop-loaded=true;"
                        + "native-sale-bytes-identical=true;stock-count-preserved=true;"
                        + "stock-metadata-identical=true;real-owner-uuid-stable=true;price-stable=true\\n");
        getLogger()
                .info("SFL_QUICKSHOP_DISPOSABLE_SQL_PROOF_PASS "
                        + "synthetic-only=true;no-trades=true;not-production=true");
        return pair;
    }

    /** The production numeric scan must defer the loaded shop and refresh its exact unowned twin. */
    private Map<String, Object> verifyQuickShopNumericControl(String phase, Location control) throws Exception {
        idle();
        var service = Slimefun.getItemDoctorService();
        var doctor = service.getResourcePackDoctor();
        boolean active = Set.of("active", "resume", "restart", "idempotent").contains(phase);
        boolean checkpoint = phase.equals("checkpoint");
        require(
                Slimefun.getItemTextureService().getModelData("STEEL_INGOT")
                        == (active || checkpoint ? (int) MODEL : 0),
                "Unexpected STEEL_INGOT mapping");
        require(
                !CuriositiesConfig.getConfig().getBoolean("resource-pack.enabled")
                        && "external".equals(CuriositiesConfig.getConfig().getString("resource-pack.ownership-mode")),
                "QuickShop test changed external pack delivery");
        if (active) {
            require(!doctor.isNumericStorageRefreshActive() && doctor.status().contains("checkpoint ready"),
                    "One-time upgrade pass must not activate continuous numeric repair");
        } else if (checkpoint) {
            require(doctor.status().contains("awaiting-restart"), "No restart barrier after confirmation");
        } else {
            require(
                    !Files.exists(Slimefun.instance().getDataFolder().toPath().resolve("resource-pack-doctor.yml")),
                    "Numeric preview saved authorization");
        }
        require(control.getBlock().getType() == Material.CHEST, "Control chest disappeared");
        var chest = (Chest) control.getBlock().getState();
        var inventory = chest.getBlockInventory();
        require(
                inventory.getSize() == 27
                        && ((org.bukkit.block.data.type.Chest) chest.getBlockData()).getType()
                                == org.bukkit.block.data.type.Chest.Type.SINGLE,
                "Control chest changed shape");
        var original = quickShopStock(true)[0];
        var expected = active ? modeled(original, List.of(MODEL), false) : original;
        var actual = inventory.getItem(0);
        require(
                actual != null
                        && actual.equals(expected)
                        && Arrays.equals(actual.serializeAsBytes(), expected.serializeAsBytes()),
                "Control stack changed outside the approved numeric model lane or did not refresh");
        for (int i = 1; i < inventory.getSize(); i++) {
            var stack = inventory.getItem(i);
            require(stack == null || stack.getType().isAir(), "Unexpected item in control slot " + i);
        }

        long managed = 0;
        long candidates = 0;
        long repairs = 0;
        if (!phase.equals("prepare")) {
            var report = service.getLastReport();
            require(report != null && report.getFailures() == 0, "Numeric QuickShop sweep missing or failed");
            managed = report.getItemModelReadinessDeferralCounts()
                    .getOrDefault("QuickShop managed stock: coordinated sale-template migration required", 0L);
            candidates = report.getItemModelCandidateCounts().getOrDefault("STEEL_INGOT", 0L);
            repairs = report.getItemModelRepairs();
            require(managed > 0, "Production scan did not defer the populated shop");
            if (phase.equals("preview")) require(candidates > 0, "Matched control was not eligible");
            if (!phase.equals("active")) require(repairs == 0, "Preview or repeated sweep reported new repairs");
        }
        int journaled = 0;
        if (active || checkpoint) {
            Path backup = doctor.backupPath();
            require(backup != null, "Numeric QuickShop backup missing");
            Path journal = backup.resolve("items.tsv");
            String block = "block:" + control.getWorld().getUID() + ":";
            if (Files.exists(journal)) {
                for (String line : Files.readAllLines(journal)) {
                    String[] fields = line.split("\t", -1);
                    require(fields.length == 3 && "B".equals(fields[1]), "Malformed numeric journal");
                    String id =
                            new String(Base64.getDecoder().decode(fields[0]), java.nio.charset.StandardCharsets.UTF_8);
                    require(!id.startsWith(block + "6:180:6:"), "Managed QuickShop stock entered the numeric journal");
                    if (!id.startsWith(block + "10:180:6:")) continue;
                    var before =
                            DataUtils.deserializeItemStack(Base64.getDecoder().decode(fields[2]));
                    require(
                            id.equals(block + "10:180:6:0") && original.equals(before),
                            "Wrong control slot or before-image");
                    journaled++;
                }
            }
            require(journaled == (active ? 1 : 0), "Missing or duplicate control before-image");
        }
        String hash =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(actual.serializeAsBytes()));
        return Map.of(
                "control_sha256",
                hash,
                "control_before_images",
                journaled,
                "managed_deferrals",
                managed,
                "steel_candidates",
                candidates,
                "repairs",
                repairs);
    }

    private Chest chest(int x, int z) {
        var block = Bukkit.getWorlds().getFirst().getBlockAt(x, 80, z);
        if (block.getType() != Material.CHEST) block.setType(Material.CHEST);
        return (Chest) block.getState();
    }

    private ItemStack item(String id) {
        ItemStack item = new ItemStack(Material.IRON_INGOT, 32);
        var meta = item.getItemMeta();
        meta.displayName(Component.text("Existing item"));
        meta.lore(List.of(Component.text("Original lore")));
        var data = meta.getPersistentDataContainer();
        data.set(key("slimefun:slimefun_item"), PersistentDataType.STRING, id);
        data.set(key("slimefun:item_charge"), PersistentDataType.FLOAT, 123.4567F);
        data.set(key("slimefun:b_uuid"), PersistentDataType.STRING, BACKPACK);
        data.set(key("slimefun:owner_uuid"), PersistentDataType.STRING, OWNER);
        data.set(key("itemsadder:opaque"), PersistentDataType.BYTE_ARRAY, new byte[] {0, -1, 42, 127});
        item.setItemMeta(meta);
        return item;
    }

    ItemStack modeled(ItemStack original, List<Float> floats, boolean external) {
        ItemStack item = original.clone();
        var meta = item.getItemMeta();
        var component = meta.getCustomModelDataComponent();
        component.setFloats(floats);
        if (external) {
            component.setFlags(List.of(true, false));
            component.setStrings(List.of("itemsadder:custom"));
            component.setColors(List.of(Color.RED));
        }
        meta.setCustomModelDataComponent(component);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack bundle(ItemStack child) {
        ItemStack item = new ItemStack(Material.BUNDLE);
        var meta = (BundleMeta) item.getItemMeta();
        meta.setItems(List.of(child.clone()));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack privateNumericRecord(ItemStack source, String marker, boolean nested) {
        ItemStack stack = modeled(source, List.of(), true);
        var meta = stack.getItemMeta();
        var data = meta.getPersistentDataContainer();
        if (nested) {
            var payload = data.getAdapterContext().newPersistentDataContainer();
            payload.set(key("resourcepackdoctorprobe:quantity"), PersistentDataType.LONG, 9_007_199_254_740_993L);
            payload.set(key("resourcepackdoctorprobe:opaque"), PersistentDataType.BYTE_ARRAY, new byte[] {1, 7, -1});
            data.set(key(marker), PersistentDataType.TAG_CONTAINER, payload);
        } else {
            data.set(key(marker), PersistentDataType.BYTE_ARRAY, new byte[] {1, 7, -1});
            data.set(key("betterchests:drawer_portable_count_v2"), PersistentDataType.LONG, 2_140_000_000L);
        }
        require(stack.setItemMeta(meta), "Native marker fixture rejected its metadata");
        return stack;
    }

    private ItemStack nestedBundles(ItemStack child, int layers) {
        ItemStack result = child.clone();
        for (int index = 0; index < layers; index++) {
            result = bundle(result);
        }
        return result;
    }

    private void verifyNestedBundleLeaf(ItemStack root, int layers, List<Float> floats) {
        ItemStack leaf = root;
        for (int index = 0; index < layers; index++) {
            require(
                    leaf != null && leaf.getItemMeta() instanceof BundleMeta,
                    "Nested depth fixture lost a bundle at " + index);
            var children = ((BundleMeta) leaf.getItemMeta()).getItems();
            require(children.size() == 1, "Nested depth fixture changed bundle contents");
            leaf = children.getFirst();
        }
        require(leaf.getAmount() == 32, "Nested depth fixture changed leaf quantity");
        var model = leaf.getItemMeta().getCustomModelDataComponent();
        require(
                model.getFloats().equals(floats)
                        && model.getFlags().equals(List.of(true, false))
                        && model.getStrings().equals(List.of("itemsadder:custom"))
                        && model.getColors().equals(List.of(Color.RED)),
                "Nested depth fixture changed an unapproved model lane or omitted a reachable update");
    }

    private ItemStack shulker(ItemStack child) {
        ItemStack item = new ItemStack(Material.SHULKER_BOX);
        var meta = (BlockStateMeta) item.getItemMeta();
        Container state = (Container) meta.getBlockState();
        state.getInventory().setItem(0, child.clone());
        meta.setBlockState(state);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack numericNestedShulker(ItemStack child) {
        ItemStack item = shulker(child);
        var meta = (BlockStateMeta) item.getItemMeta();
        Container state = (Container) meta.getBlockState();
        state.getSnapshotInventory().setItem(7, modeled(item("STEEL_INGOT"), List.of(99123F), true));
        meta.setBlockState(state);
        item.setItemMeta(meta);
        return item;
    }

    private void verifyNumericModelLanes(ItemStack item, List<Float> floats, String label) {
        require(item != null && item.getAmount() == 32, label + " quantity changed");
        var model = item.getItemMeta().getCustomModelDataComponent();
        require(
                model.getFloats().equals(floats)
                        && model.getFlags().equals(List.of(true, false))
                        && model.getStrings().equals(List.of("itemsadder:custom"))
                        && model.getColors().equals(List.of(Color.RED)),
                label + " model lanes differ from expected values");
    }

    private void verifyNumericNestedChildren(ItemStack bundle, ItemStack shulker) {
        var bundleItems = ((BundleMeta) bundle.getItemMeta()).getItems();
        require(bundleItems.size() == 1, "Numeric bundle size changed");
        var state = (Container) ((BlockStateMeta) shulker.getItemMeta()).getBlockState();
        var inventory = state.getSnapshotInventory();
        ItemStack preserved = inventory.getItem(7);
        require(
                preserved != null && preserved.equals(modeled(item("STEEL_INGOT"), List.of(99123F), true)),
                "Numeric nested custom neighbor was altered");
        for (ItemStack child : List.of(bundleItems.getFirst(), inventory.getItem(0))) {
            verifyNumericModelLanes(child, List.of(MODEL), "Numeric nested item");
        }
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            if (slot != 0 && slot != 7) {
                ItemStack unused = inventory.getItem(slot);
                require(unused == null || unused.getType().isAir(), "Numeric nested empty slot was changed");
            }
        }
    }

    private Path file(String name) {
        return getDataFolder().toPath().resolve(name + ".bin");
    }

    private void save(String name, ItemStack item) throws Exception {
        Files.write(file(name), item.serializeAsBytes());
    }

    private byte[] legacyBytes(ItemStack item) throws Exception {
        try (var bytes = new ByteArrayOutputStream();
                var output = new BukkitObjectOutputStream(bytes)) {
            output.writeObject(item);
            output.flush();
            return Base64.getEncoder().encode(bytes.toByteArray());
        }
    }

    ItemStack expected(String name) throws Exception {
        return ItemStack.deserializeBytes(Files.readAllBytes(file(name)));
    }

    private static NamespacedKey key(String key) {
        return NamespacedKey.fromString(key);
    }

    static void require(boolean value, String message) {
        if (!value) throw new IllegalStateException(message);
    }

    void pass(String phase) throws Exception {
        String proof = "RESOURCE_PACK_DOCTOR_PROBE_PASS " + phase + " | " + Bukkit.getVersion();
        NativePhaseProof.publish(getDataFolder().toPath().resolve(phase + ".pass"), proof);
        getLogger().info(proof);
    }

    void fail(Throwable failure) {
        getLogger().log(java.util.logging.Level.SEVERE, "RESOURCE_PACK_DOCTOR_PROBE_FAIL", failure);
    }
}
