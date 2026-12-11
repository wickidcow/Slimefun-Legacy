package audit;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.curios.BeaconPlusChunkMode;
import io.github.thebusybiscuit.slimefun4.implementation.items.curios.BeaconPlusManager;
import io.github.thebusybiscuit.slimefun4.implementation.items.curios.BeaconPlusSupportMode;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.UUID;
import me.mrCookieSlime.Slimefun.api.BlockStorage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Beacon;
import org.bukkit.block.Block;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** A disposable native-Paper regression plugin. Never package into Slimefun. */
public final class BeaconTicketProbe extends JavaPlugin {
    // Keep the entire valid tier-I beacon pyramid inside the owning Folia region.
    private static final int X = 2056, Y = 200, Z = 2056;
    private static final int EXTERNAL_X = 144, EXTERNAL_Z = 144;
    private static final UUID OWNER = UUID.fromString("984c4ff4-6ff7-4d36-99a9-64d3e15400bf");

    private static final int POLL_TICKS = 10;
    private static final int SETTLE_TICKS = 60;
    private static final int AFTER_RELEASE_TICKS = 40;
    private static final int MAX_POLLS = 40;

    // All callbacks run on the beacon's owning region, or Paper's main thread.
    private String phase;
    private long started;
    private long released = -1L;
    private int initialTier;
    private int polls;
    private boolean lease;

    @Override
    public void onEnable() {
        schedule(80L);
    }

    private void schedule(long delay) {
        // Region-owned servers prohibit Bukkit's global synchronous scheduler.
        // Schedule the probe on the actual beacon chunk's owning region.
        if (Slimefun.getSchedulerService().isFolia()) {
            World world = Bukkit.getWorlds().get(0);
            Bukkit.getRegionScheduler().runDelayed(this, world, X >> 4, Z >> 4, ignored -> verify(), delay);
        } else {
            Bukkit.getScheduler().runTaskLater(this, this::verify, delay);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }

    private void verify() {
        World world = Bukkit.getWorlds().get(0);
        int cx = X >> 4, cz = Z >> 4;
        try {
            boolean first = phase == null;
            if (first) {
                phase = Files.readString(Path.of("beacon-policy-phase.txt")).trim();
                started = world.getGameTime();
            }
            require(Bukkit.getOnlinePlayers().isEmpty(), "Probe requires zero online players");
            Plugin slimefun = Bukkit.getPluginManager().getPlugin("Slimefun");
            require(slimefun != null && slimefun.isEnabled(), "Real Slimefun Legacy must be enabled");
            require(SlimefunItem.getById("BEACON_PLUS") != null, "The actual Resonance Beacon must register");
            boolean regionized = Slimefun.getSchedulerService().isFolia();
            require(!regionized || Bukkit.isOwnedByCurrentRegion(world, X >> 4, Z >> 4),
                    "Folia probe did not run on owning region");
            Block block = world.getBlockAt(X, Y, Z);
            Location location = block.getLocation();
            BeaconPlusManager manager = BeaconPlusManager.getInstance();
            require(manager != null && manager.isRegistryHealthy(), "Beacon Plus owner manager must be initialized");
            if (first && "ALWAYS_FIRST".equals(phase)) {
                // Even a randomly generated mountain must leave a clear beam in this disposable world.
                for (int y = Y + 1; y < world.getMaxHeight(); y++) {
                    Block above = world.getBlockAt(X, y, Z);
                    if (!above.getType().isAir()) {
                        above.setType(Material.AIR, false);
                    }
                }
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        world.getBlockAt(X + dx, Y - 1, Z + dz).setType(Material.IRON_BLOCK);
                    }
                }
                block.setType(Material.BEACON);
                BlockStorage.store(block, "BEACON_PLUS");
                manager.register(location, OWNER);
                require(manager.updateModes(location, OWNER, BeaconPlusChunkMode.SINGLE, BeaconPlusSupportMode.OFF),
                        "Could not register a real native Beacon Plus Activator mode");
                if (!regionized) {
                    world.setChunkForceLoaded(EXTERNAL_X, EXTERNAL_Z, true);
                }
            }
            require(block.getType() == Material.BEACON, "Old placed beacon was lost across restart");
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    require(world.getBlockAt(X + dx, Y - 1, Z + dz).getType() == Material.IRON_BLOCK,
                            "Tier-I mineral pyramid changed across restart");
                }
            }
            require(OWNER.equals(manager.getOwner(location)), "Beacon owner changed on " + phase);
            BeaconPlusChunkMode restoredMode = manager.getChunkMode(location);
            require(restoredMode == BeaconPlusChunkMode.SINGLE,
                    "Saved Activator mode changed unexpectedly: current=" + restoredMode + " phase=" + phase
                            + " elapsed=" + (world.getGameTime() - started) + " initialTier=" + initialTier);
            boolean expect = !regionized && phase.startsWith("ALWAYS");
            int tier = ((Beacon) block.getState()).getTier();
            if (first) {
                initialTier = tier;
                boolean initialTicket = world.getPluginChunkTickets(cx, cz).contains(slimefun);
                if (!regionized) {
                    require(!world.isChunkForceLoaded(cx, cz), "Beacon was already vanilla force-loaded");
                    require(world.isChunkForceLoaded(EXTERNAL_X, EXTERNAL_Z), "External force-load missing");
                    if ("ALWAYS_FIRST".equals(phase)) {
                        require(initialTicket, "Registering the first Activator did not acquire a Slimefun ticket");
                    }
                }
                getLogger().info("BEACON_NATIVE_CHUNK_POLICY_BEGIN " + phase + " world=" + world.getUID()
                        + " initialTier=" + tier + " tick=" + started + " initialTicket=" + initialTicket);
                if (expect) {
                    // A fresh vanilla beacon can report tier zero until its next native evaluation.
                    // The real Activator may pause its own ticket. Keep this single test chunk ticking
                    // under the probe's identity until it can be handed back to Slimefun.
                    lease = world.addPluginChunkTicket(cx, cz, this);
                    require(lease, "Could not obtain temporary probe ticket");
                }
            }
            long elapsed = world.getGameTime() - started;
            boolean actual = world.getPluginChunkTickets(cx, cz).contains(slimefun);
            if (!expect) {
                require(!actual, "Unexpected Slimefun plugin ticket on " + phase);
            }
            polls++;
            require(elapsed >= 0 && elapsed <= MAX_POLLS * POLL_TICKS && polls <= MAX_POLLS,
                    "Beacon readiness timeout phase=" + phase + " ticks=" + elapsed + " tier=" + tier
                            + " Slimefun ticket=" + actual);
            if (elapsed < SETTLE_TICKS || (lease && (tier <= 0 || !actual))) {
                schedule(POLL_TICKS);
                return;
            }
            if (lease) {
                require(world.removePluginChunkTicket(cx, cz, this), "Could not remove temporary probe ticket");
                lease = false;
                released = elapsed;
                schedule(AFTER_RELEASE_TICKS);
                return;
            }

            require(!world.getPluginChunkTickets(cx, cz).contains(this), "Leaked temporary probe ticket");
            require(!expect || (tier > 0 && released >= SETTLE_TICKS && elapsed - released >= AFTER_RELEASE_TICKS),
                    "Powered beacon did not remain active after releasing the probe ticket");
            require(expect == actual, "Paper plugin chunk ticket mismatch on " + phase
                    + ": expected=" + expect + " actual=" + actual);
            if (!regionized) {
                // Folia restricts vanilla force-loaded state to the global region.
                // The Folia fixture already verifies zero plugin tickets and saved
                // Activator ownership on the beacon's actual owning region.
                require(!world.isChunkForceLoaded(cx, cz),
                        "New Beacon must not set persistent vanilla force-loaded flag");
                require(world.isChunkForceLoaded(EXTERNAL_X, EXTERNAL_Z),
                        "Unrelated operator force-loaded chunk was modified");
            } else {
                require(manager.getLoadedChunkCount() == 0,
                        "Region-owned runtime incorrectly accounted for chunk tickets");
            }
            Path registry = slimefun.getDataFolder().toPath().resolve("adventurers-curios-beacons.properties");
            require(Files.isRegularFile(registry), "Beacon Plus owner registry was not persisted");
            Properties saved = new Properties();
            try (var input = Files.newInputStream(registry)) {
                saved.load(input);
            }
            String key = world.getUID() + ";" + X + ";" + Y + ";" + Z;
            require((OWNER + ";SINGLE;OFF").equals(saved.getProperty(key)),
                    "Stored Beacon Plus owner or Activator mode changed at " + key);

            if (phase.equals("ALWAYS_FIRST") && !regionized) {
                require(Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "beacon mode off"),
                        "Admin command /beacon mode off is not registered");
                require(!world.getPluginChunkTickets(cx, cz).contains(slimefun),
                        "Admin OFF did not release the active Paper plugin ticket");
                require(manager.getChunkMode(location) == BeaconPlusChunkMode.SINGLE,
                        "Admin OFF reset saved Activator selection");
                require(Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "beacon mode always"),
                        "Admin command /beacon mode always is not registered");
                require(world.getPluginChunkTickets(cx, cz).contains(slimefun),
                        "Admin ALWAYS did not restore the Paper plugin ticket");
                require(!world.isChunkForceLoaded(cx, cz) && world.isChunkForceLoaded(EXTERNAL_X, EXTERNAL_Z),
                        "Admin policy switch changed a vanilla force-loaded flag");
                require(manager.getChunkMode(location) == BeaconPlusChunkMode.SINGLE
                                && OWNER.equals(manager.getOwner(location)),
                        "Admin policy switch changed owner or Activator selection");
            }

            getLogger().info("BEACON_NATIVE_CHUNK_POLICY_PASS " + phase
                    + " ticket=" + actual + " mode=SINGLE owner=preserved players=0 forceLoaded=false"
                    + " regionized=" + regionized + " nativeTier=" + tier + " elapsed=" + elapsed
                    + " released=" + released + " probeTicket=false");
        } catch (Throwable error) {
            getLogger().severe("BEACON_NATIVE_CHUNK_POLICY_FAIL "
                    + error.getClass().getSimpleName() + ": " + error.getMessage());
            error.printStackTrace();
            if (lease) {
                world.removePluginChunkTicket(cx, cz, this);
                lease = false;
            }
        }
    }
}
