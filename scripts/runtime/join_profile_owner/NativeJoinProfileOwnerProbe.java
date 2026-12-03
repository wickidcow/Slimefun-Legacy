package io.github.wickidcow.validation;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ProfileDataController;
import io.github.thebusybiscuit.slimefun4.api.events.AsyncProfileLoadEvent;
import io.github.thebusybiscuit.slimefun4.api.items.HashedArmorpiece;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.armor.SlimefunArmorPiece;
import io.github.thebusybiscuit.slimefun4.implementation.listeners.JoinListener;
import io.github.thebusybiscuit.slimefun4.utils.ThreadUtils;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Actual joins in a new disposable world. Never install this fixture on a live server. */
public final class NativeJoinProfileOwnerProbe extends JavaPlugin implements Listener {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String WORLD = "join-profile-owner-world";
    private static final String JOIN_CLASS = JoinListener.class.getName();
    private static final String ARMOR_ID = "SLIME_HELMET";
    private static final Map<String, String> NAMES = Map.of(
            "warm", "JoinWarmProbe", "cold", "JoinColdProbe", "disconnect", "JoinQuitProbe");
    private final Map<UUID, Case> players = new ConcurrentHashMap<>();
    private final Map<String, Case> cases = new ConcurrentHashMap<>();
    private final Map<String, Object> completed = new LinkedHashMap<>();
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicBoolean failed = new AtomicBoolean();
    private final AtomicBoolean prepared = new AtomicBoolean();
    private Path proof;
    private World world;
    private String token;
    private String mode;
    private String source;
    private String version;
    private boolean folia;
    private Handler callbackLog;

    @Override
    public void onEnable() {
        try {
            token = property("token");
            UUID.fromString(token);
            mode = property("mode");
            require(mode.equals("baseline") || mode.equals("candidate"), "Invalid fixture mode");
            source = property("source");
            require(source.matches("[0-9a-f]{40}"), "Full source commit required");
            version = property("version");
            folia = Bukkit.getName().equals("Folia");
            require(Bukkit.getName().equals(property("software")), "Wrong native software");
            require(Bukkit.getMinecraftVersion().equals(property("minecraft")), "Wrong Minecraft runtime");
            require(Bukkit.getVersion().startsWith(property("minecraft") + "-" + property("build") + "-"),
                    "Wrong native build");
            require(Slimefun.getSchedulerService().isFolia() == folia, "Core scheduler platform mismatch");
            require(Slimefun.instance().getDescription().getVersion().equals(version), "Loaded core version mismatch");
            try (var input = Slimefun.class.getClassLoader().getResourceAsStream("git.properties")) {
                require(input != null, "Loaded core provenance absent");
                Properties git = new Properties();
                git.load(input);
                require(source.equals(git.getProperty("git.source.commit"))
                        && source.equals(git.getProperty("git.commit.id")), "Loaded core source mismatch");
            }
            world = Bukkit.getWorld(WORLD);
            require(world != null, "Disposable fixture world absent");
            proof = getDataFolder().toPath();
            Files.createDirectories(proof);
            for (var entry : NAMES.entrySet()) {
                Case state = new Case(entry.getKey(), entry.getValue());
                cases.put(state.id, state);
                players.put(state.uuid, state);
            }
            callbackLog = new Handler() {
                @Override
                public void publish(LogRecord record) {
                    for (Case state : cases.values()) {
                        if (!("Could not invoke PlayerProfile callback for " + state.uuid).equals(record.getMessage())) {
                            continue;
                        }
                        Throwable error = record.getThrown();
                        StringWriter text = new StringWriter();
                        if (error != null) error.printStackTrace(new PrintWriter(text));
                        state.callbackFailures.add(Map.of(
                                "type", error == null ? "missing" : error.getClass().getName(),
                                "message", error == null ? "missing" : String.valueOf(error.getMessage()),
                                "stack", text.toString(), "thread", Thread.currentThread().getName(),
                                "join_listener", text.toString().contains(JOIN_CLASS + ".")));
                        event(state, "callback-exception");
                    }
                }
                @Override public void flush() {}
                @Override public void close() {}
            };
            Slimefun.logger().addHandler(callbackLog);
            Bukkit.getPluginManager().registerEvents(this, this);
            getLogger().info("JOIN_PROFILE_PROBE_READY token=" + token);
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    @Override
    public void onDisable() {
        cases.values().forEach(state -> state.gate.countDown());
        if (callbackLog != null) Slimefun.logger().removeHandler(callbackLog);
        if (proof != null) {
            try {
                write("shutdown.json", Map.of("token", token, "server_stopping", Bukkit.getServer().isStopping()));
            } catch (Exception failure) {
                getLogger().log(java.util.logging.Level.SEVERE, "JOIN_PROFILE_SHUTDOWN_FAIL", failure);
            }
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player || args.length != 1 || !args[0].equals("prepare")) return false;
        try {
            require(prepared.compareAndSet(false, true), "Duplicate preparation");
            Case warm = cases.get("warm");
            OfflinePlayer owner = Bukkit.getOfflinePlayer(warm.name);
            require(owner.getUniqueId().equals(warm.uuid), "Offline client UUID mismatch");
            require(PlayerProfile.find(owner).isEmpty() && controller().getProfileFromCache(owner) == null,
                    "Fresh warm profile was already cached");
            boolean cached = PlayerProfile.get(owner, profile -> {
                try {
                    require(profile == warm.profile, "Warm preload did not return injected profile");
                    require(PlayerProfile.find(owner).orElseThrow() == profile
                            && controller().getProfileFromCache(owner) == profile, "Warm caches disagree");
                    warm.preloadCallbacks.incrementAndGet();
                    event(warm, "preload-completed");
                    write("warm-ready.json", Map.of("token", token, "uuid", warm.uuid.toString(), "ready", true));
                } catch (Throwable failure) {
                    fail(failure);
                }
            });
            require(!cached, "Warm preparation did not use real cold controller load");
        } catch (Throwable failure) {
            fail(failure);
        }
        return true;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLoad(AsyncProfileLoadEvent load) {
        Case state = players.get(load.getPlayerUUID());
        if (state == null) return;
        try {
            require(load.isAsynchronous(), "Profile event did not run asynchronously");
            require(state.loads.incrementAndGet() == 1, "Duplicate real profile load");
            PlayerProfile original = load.getProfile();
            require(original.getBackpackCount() == 0 && original.getResearches().isEmpty(),
                    "Fixture UUID unexpectedly contains historical profile data");
            require(PlayerProfile.find(original.getOwner()).isEmpty()
                    && controller().getProfileFromCache(original.getOwner()) == null,
                    "Load gate arrived after cache registration");
            state.profile = new RecordingProfile(original, state);
            load.setProfile(state.profile);
            state.profileDataPreserved = state.profile.getBackpackCount() == original.getBackpackCount()
                    && state.profile.getResearches().equals(original.getResearches());
            event(state, "load-event");
            if (!state.id.equals("warm")) {
                event(state, "load-blocked");
                write(state.id + "-gate.json", Map.of("token", token, "uuid", state.uuid.toString(), "blocked", true));
                state.gateEntered.complete(null);
                require(state.gate.await(90, TimeUnit.SECONDS), "Bounded profile gate timed out: " + state.id);
                event(state, "load-released");
            }
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoinLowest(PlayerJoinEvent join) {
        Case state = players.get(join.getPlayer().getUniqueId());
        if (state == null) return;
        try {
            require(prepared.get(), "Client connected before fixture preparation");
            require(state.joins.incrementAndGet() == 1, "Duplicate real login");
            state.player = join.getPlayer();
            requireOwned(state.player);
            state.joinValid = state.player.isValid();
            state.joinOnline = state.player.isOnline();
            require(state.joinValid && state.joinOnline, "Native join lifecycle is not valid and online");
            state.cachedAtJoin = PlayerProfile.find(state.player).isPresent();
            require(state.cachedAtJoin == state.id.equals("warm"), "Unexpected join cache state");
            if (state.cachedAtJoin) {
                require(PlayerProfile.find(state.player).orElseThrow() == state.profile
                        && controller().getProfileFromCache(state.player) == state.profile,
                        "Warm profile caches do not contain the real preloaded profile");
            } else {
                require(controller().getProfileFromCache(state.player) == null, "Cold controller cache was warm");
            }
            state.player.setInvulnerable(true);
            state.player.setAllowFlight(true);
            state.player.setFlying(true);
            state.player.getInventory().setArmorContents(armor("initial"));
            state.initialArmor = capture(state, "initial");
            event(state, "join-lowest");
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoinMonitor(PlayerJoinEvent join) {
        Case state = players.get(join.getPlayer().getUniqueId());
        if (state == null) return;
        try {
            requireOwned(state.player);
            event(state, "join-monitor");
            boolean cached = PlayerProfile.get(state.player, profile -> {
                try {
                    require(profile == state.profile, "Real completion did not return injected profile");
                    state.observerCallbacks.incrementAndGet();
                    state.observerThread = Thread.currentThread().getName();
                    event(state, "observer-callback");
                    if (state.id.equals("cold")) {
                        later(state.player, () -> verifyLive(state), 5L);
                    } else if (state.id.equals("disconnect")) {
                        globalLater(() -> verifyDisconnected(state), 10L);
                    }
                } catch (Throwable failure) {
                    fail(failure);
                }
            });
            require(cached == state.id.equals("warm"), "Real monitor callback took the wrong cache branch");
            if (state.id.equals("warm")) {
                state.expectedArmor = state.initialArmor;
                verifyLive(state);
            } else if (state.id.equals("cold")) {
                later(state.player, () -> {
                    try {
                        requireOwned(state.player);
                        state.player.getInventory().setArmorContents(armor("replacement"));
                        state.expectedArmor = capture(state, "replacement");
                        require(!state.expectedArmor.equals(state.initialArmor), "Armor replacement was not distinct");
                        event(state, "armor-replaced");
                        state.player.teleportAsync(new Location(world, 2048.5, 80, 2048.5)).thenAccept(moved -> {
                            if (!moved) {
                                fail(new IllegalStateException("Real cold-player teleport was rejected"));
                                return;
                            }
                            owned(state.player, () -> {
                                try {
                                    requireOwned(state.player);
                                    Location location = state.player.getLocation();
                                    require(location.getBlockX() >> 4 == 128 && location.getBlockZ() >> 4 == 128,
                                            "Cold player did not reach the distant owner region");
                                    state.distantRegion = true;
                                    event(state, "teleport-completed");
                                    state.gateEntered.thenRun(() -> owned(state.player, () -> release(state)));
                                } catch (Throwable failure) {
                                    fail(failure);
                                }
                            });
                        }).exceptionally(failure -> { fail(failure); return null; });
                    } catch (Throwable failure) {
                        fail(failure);
                    }
                }, 3L);
            } else {
                write("disconnect-ready.json", Map.of("token", token, "uuid", state.uuid.toString(), "joined", true));
            }
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent quit) {
        Case state = players.get(quit.getPlayer().getUniqueId());
        if (state == null || !state.id.equals("disconnect")) return;
        try {
            requireOwned(quit.getPlayer());
            require(state.quits.incrementAndGet() == 1, "Duplicate real quit");
            require(PlayerProfile.find(quit.getPlayer()).isEmpty(), "Disconnected cold profile was already registered");
            state.afterArmor = capture(state, "quit");
            require(state.afterArmor.equals(state.initialArmor), "Disconnect fixture altered equipped items");
            event(state, "quit");
            globalLater(() -> {
                try {
                    require(Bukkit.getPlayer(state.uuid) == null, "Quit player remains online");
                    if (folia) {
                        require(state.player.getScheduler().run(this,
                                ignored -> fail(new IllegalStateException("Retired player unexpectedly executed work")),
                                () -> {}) == null, "Native player scheduler did not reject removed entity");
                    }
                    state.retirementObserved = true;
                    event(state, "retirement-observed");
                    state.gateEntered.thenRun(() -> release(state));
                } catch (Throwable failure) {
                    fail(failure);
                }
            }, 10L);
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    private void release(Case state) {
        event(state, "release-requested");
        state.gate.countDown();
    }

    private void verifyLive(Case state) {
        try {
            requireOwned(state.player);
            state.afterArmor = capture(state, "after");
            require(state.afterArmor.equals(state.expectedArmor), "Join initialization changed physical armor");
            boolean healthy = state.joinCalls.size() == 1
                    && Boolean.TRUE.equals(state.joinCalls.getFirst().get("owned"))
                    && state.callbackFailures.isEmpty();
            if (state.id.equals("warm") || mode.equals("candidate")) {
                require(healthy, "Production join armor read did not execute exactly once on owner: " + state.id);
                require(state.expectedArmor.equals(state.joinCalls.getFirst().get("armor")),
                        "Production join did not observe current physical armor");
                HashedArmorpiece helmet = state.profile.rawArmor()[3];
                require(helmet.getItem().orElseThrow().getId().equals(ARMOR_ID)
                        && !helmet.hasDiverged(state.player.getInventory().getHelmet()), "Current armor cache was not initialized");
                state.cacheMatches = true;
            } else {
                requireBaselineDefect(state);
            }
            finish(state);
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    private void verifyDisconnected(Case state) {
        try {
            require(state.retirementObserved && state.quits.get() == 1 && Bukkit.getPlayer(state.uuid) == null,
                    "Missing real disconnect and retirement");
            state.cacheEmpty = Arrays.stream(state.profile.rawArmor())
                    .allMatch(armor -> armor.getItem().isEmpty() && !armor.hasDiverged(null));
            if (mode.equals("candidate")) {
                require(state.joinCalls.isEmpty() && state.callbackFailures.isEmpty() && state.cacheEmpty,
                        "Disconnected callback touched the armor cache or failed");
            } else {
                requireBaselineDefect(state);
            }
            finish(state);
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    private void requireBaselineDefect(Case state) {
        boolean observed = state.joinCalls.size() == 1
                && Boolean.FALSE.equals(state.joinCalls.getFirst().get("owned")) && state.callbackFailures.isEmpty();
        boolean rejected = state.joinCalls.isEmpty() && state.callbackFailures.size() == 1
                && Boolean.TRUE.equals(state.callbackFailures.getFirst().get("join_listener"));
        require(observed || rejected, "Expected baseline owner defect was not reproduced exactly: " + state.id);
    }

    private synchronized void finish(Case state) throws Exception {
        require(state.joins.get() == 1 && state.loads.get() == 1 && state.observerCallbacks.get() == 1,
                "Real load/join/completion counters incomplete");
        require(!completed.containsKey(state.id), "Duplicate case completion");
        event(state, "verified");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", state.id);
        row.put("player_name", state.name);
        row.put("uuid", state.uuid.toString());
        row.put("counts", Map.of("joins", state.joins.get(), "loads", state.loads.get(),
                "observer_callbacks", state.observerCallbacks.get(), "preload_callbacks", state.preloadCallbacks.get(),
                "quits", state.quits.get()));
        row.put("join_valid", state.joinValid);
        row.put("join_online", state.joinOnline);
        row.put("cached_at_join", state.cachedAtJoin);
        row.put("profile_data_preserved", state.profileDataPreserved);
        row.put("distant_region", state.distantRegion);
        row.put("retirement_observed", state.retirementObserved);
        row.put("cache_matches", state.cacheMatches);
        row.put("cache_empty", state.cacheEmpty);
        row.put("observer_thread", state.observerThread);
        row.put("initial_armor", state.initialArmor);
        row.put("expected_armor", state.id.equals("disconnect") ? state.initialArmor : state.expectedArmor);
        row.put("after_armor", state.afterArmor);
        row.put("join_calls", List.copyOf(state.joinCalls));
        row.put("callback_failures", List.copyOf(state.callbackFailures));
        row.put("events", List.copyOf(state.events));
        row.put("status", mode.equals("baseline") && !state.id.equals("warm") ? "EXPECTED_BASELINE_DEFECT" : "PASS");
        completed.put(state.id, row);
        write(state.id + "-result.json", row);
        getLogger().info("JOIN_PROFILE_CASE " + state.id + " " + row.get("status") + " token=" + token);
        if (completed.size() == 3) {
            Map<String, Object> result = identity();
            result.put("status", mode.equals("baseline") ? "EXPECTED_BASELINE_DEFECT" : "PASS");
            result.put("cases", new LinkedHashMap<>(completed));
            Map<String, Object> binaries = new LinkedHashMap<>();
            binaries.put("core", loadedSource(Slimefun.class));
            binaries.put("join_listener", loadedSource(JoinListener.class));
            binaries.put("thread_utils", loadedSource(ThreadUtils.class));
            binaries.put("player_profile", loadedSource(PlayerProfile.class));
            binaries.put("profile_controller", loadedSource(ProfileDataController.class));
            binaries.put("probe", loadedSource(getClass()));
            result.put("loaded_binaries", binaries);
            write("result.json", result);
            getLogger().info("JOIN_PROFILE_PROBE " + result.get("status") + " token=" + token);
        }
    }

    private ItemStack[] armor(String variant) {
        SlimefunItem registered = SlimefunItem.getById(ARMOR_ID);
        require(registered instanceof SlimefunArmorPiece, "Required canonical SlimefunArmorPiece is unavailable");
        ItemStack helmet = registered.getItem().clone();
        var meta = helmet.getItemMeta();
        meta.getPersistentDataContainer().set(new NamespacedKey(this, "fixture"), PersistentDataType.STRING,
                token + ":" + variant);
        helmet.setItemMeta(meta);
        require(SlimefunItem.getByItem(helmet) == registered, "Tagged fixture no longer resolves to its registered armor");
        return new ItemStack[] {new ItemStack(Material.LEATHER_BOOTS), null,
                new ItemStack(Material.DIAMOND_CHESTPLATE), helmet};
    }

    private List<String> capture(Case state, String label) throws Exception {
        requireOwned(state.player);
        List<String> hashes = new ArrayList<>();
        ItemStack[] armor = state.player.getInventory().getArmorContents();
        for (int slot = 0; slot < 4; slot++) {
            byte[] bytes = armor[slot] == null || armor[slot].getType().isAir()
                    ? new byte[] {0} : armor[slot].serializeAsBytes();
            Files.write(proof.resolve(state.id + "-" + label + "-slot-" + slot + ".bin"), bytes);
            hashes.add(hash(bytes));
        }
        return hashes;
    }

    private final class RecordingProfile extends PlayerProfile {
        private final Case state;
        RecordingProfile(PlayerProfile original, Case state) {
            super(original.getOwner(), original.getBackpackCount(), new HashSet<>(original.getResearches()));
            this.state = state;
        }
        @Override
        public HashedArmorpiece[] getArmor() {
            if (StackWalker.getInstance().walk(frames -> frames.anyMatch(frame -> frame.getClassName().equals(JOIN_CLASS)))) {
                try {
                    boolean owned = nativeOwned(state.player);
                    Map<String, Object> observation = new LinkedHashMap<>();
                    observation.put("owned", owned);
                    observation.put("thread", Thread.currentThread().getName());
                    observation.put("caller", JOIN_CLASS);
                    observation.put("armor", owned ? capture(state, "join-call") : List.of());
                    state.joinCalls.add(observation);
                    event(state, "join-armor-call");
                } catch (Throwable failure) {
                    fail(failure);
                }
            }
            return super.getArmor();
        }
        HashedArmorpiece[] rawArmor() { return super.getArmor(); }
    }

    private static final class Case {
        final String id;
        final String name;
        final UUID uuid;
        final CountDownLatch gate = new CountDownLatch(1);
        final CompletableFuture<Void> gateEntered = new CompletableFuture<>();
        final AtomicInteger loads = new AtomicInteger();
        final AtomicInteger joins = new AtomicInteger();
        final AtomicInteger quits = new AtomicInteger();
        final AtomicInteger observerCallbacks = new AtomicInteger();
        final AtomicInteger preloadCallbacks = new AtomicInteger();
        final List<Map<String, Object>> events = new CopyOnWriteArrayList<>();
        final List<Map<String, Object>> joinCalls = new CopyOnWriteArrayList<>();
        final List<Map<String, Object>> callbackFailures = new CopyOnWriteArrayList<>();
        volatile Player player;
        volatile RecordingProfile profile;
        volatile boolean joinValid;
        volatile boolean joinOnline;
        volatile boolean cachedAtJoin;
        volatile boolean profileDataPreserved;
        volatile boolean distantRegion;
        volatile boolean retirementObserved;
        volatile boolean cacheMatches;
        volatile boolean cacheEmpty;
        volatile String observerThread = "";
        volatile List<String> initialArmor = List.of();
        volatile List<String> expectedArmor = List.of();
        volatile List<String> afterArmor = List.of();
        Case(String id, String name) {
            this.id = id;
            this.name = name;
            uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
        }
    }

    private void event(Case state, String name) {
        long order = sequence.incrementAndGet();
        state.events.add(Map.of("sequence", order, "event", name, "thread", Thread.currentThread().getName()));
        getLogger().info("JOIN_PROFILE_EVENT " + state.id + " " + name + " sequence=" + order + " token=" + token);
    }

    private boolean nativeOwned(Player player) {
        return folia ? Bukkit.isOwnedByCurrentRegion(player) : Bukkit.isPrimaryThread();
    }
    private void requireOwned(Player player) { require(nativeOwned(player), "Fixture accessed player outside native owner"); }
    private void owned(Player player, Runnable work) {
        if (nativeOwned(player)) work.run();
        else if (folia) {
            require(player.getScheduler().run(this, ignored -> work.run(),
                    () -> fail(new IllegalStateException("Live fixture player retired"))) != null,
                    "Live fixture player was already retired");
        } else Bukkit.getScheduler().runTask(this, work);
    }
    private void later(Player player, Runnable work, long ticks) {
        if (folia) {
            require(player.getScheduler().runDelayed(this, ignored -> work.run(),
                    () -> fail(new IllegalStateException("Live fixture delay retired")), ticks) != null,
                    "Live delayed fixture player was already retired");
        } else Bukkit.getScheduler().runTaskLater(this, work, ticks);
    }
    private void globalLater(Runnable work, long ticks) {
        if (folia) Bukkit.getGlobalRegionScheduler().runDelayed(this, ignored -> work.run(), ticks);
        else Bukkit.getScheduler().runTaskLater(this, work, ticks);
    }
    private ProfileDataController controller() { return Slimefun.getDatabaseManager().getProfileDataController(); }
    private static String property(String key) {
        String value = System.getProperty("sfl.join.profile." + key);
        require(value != null && !value.isBlank(), "Missing fixture property: " + key);
        return value;
    }
    private Map<String, Object> identity() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("schema", 1);
        row.put("token", token);
        row.put("mode", mode);
        row.put("core_source", source);
        row.put("core_version", version);
        row.put("software", Bukkit.getName());
        row.put("minecraft", Bukkit.getMinecraftVersion());
        row.put("server_version", Bukkit.getVersion());
        row.put("folia", folia);
        return row;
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
    private void write(String name, Object data) throws Exception {
        Path temporary = proof.resolve(name + ".tmp");
        Files.writeString(temporary, JSON.toJson(data) + "\n");
        Files.move(temporary, proof.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
    private static String hash(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
    private void fail(Throwable failure) {
        if (!failed.compareAndSet(false, true)) return;
        cases.values().forEach(state -> state.gate.countDown());
        getLogger().log(java.util.logging.Level.SEVERE, "JOIN_PROFILE_PROBE_FAIL", failure);
        if (proof != null) {
            try {
                StringWriter trace = new StringWriter();
                failure.printStackTrace(new PrintWriter(trace));
                Files.writeString(proof.resolve("failure.txt"), trace.toString());
            } catch (Exception ignored) {
                // The severe log still makes the outer runner reject the run.
            }
        }
    }
}
