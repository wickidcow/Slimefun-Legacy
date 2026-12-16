package io.github.thebusybiscuit.slimefun4.implementation.items.curios;

import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

/**
 * Owns Beacon Plus placement ownership, Activator persistence and reference-counted plugin chunk tickets.
 */
public final class BeaconPlusManager {

    public static final String ITEM_ID = "BEACON_PLUS";
    public static final String OWNER_KEY = "beacon_plus_owner";
    public static final String CHUNK_MODE_KEY = "beacon_plus_chunk_mode";
    public static final String SUPPORT_MODE_KEY = "beacon_plus_support_mode";

    private static final int MAX_ACTIVE_BEACONS = 64;
    private static final int MAX_UNIQUE_CHUNKS = 256;
    private static final int VALIDATION_ATTEMPTS = 3;
    private static final long VALIDATION_DELAY_TICKS = 100L;

    private static BeaconPlusManager instance;

    private final Slimefun plugin;
    private final Path registryPath;
    private final Map<LocationKey, BeaconRecord> records = new HashMap<>();
    // Only locations actually admitted to a chunk own a reference. Suspended and
    // cap-skipped records must never release a neighbouring beacon's ticket.
    private final BeaconTicketReferences<LocationKey, ChunkKey> ticketReferences = new BeaconTicketReferences<>();
    private final Set<LocationKey> suspended = new HashSet<>();
    // A malformed or unreadable saved registry must never be replaced by a
    // partial in-memory copy on restart, shutdown or later admin changes.
    private boolean registryHealthy = true;

    private BeaconPlusManager(Slimefun plugin) {
        this.plugin = plugin;
        registryPath = plugin.getDataFolder().toPath().resolve("adventurers-curios-beacons.properties");
    }

    public static synchronized void start(@Nonnull Slimefun plugin) {
        if (instance != null) {
            instance.shutdown();
        }

        BeaconPlusManager manager = new BeaconPlusManager(plugin);
        instance = manager;
        manager.loadRegistry();
        manager.restoreTickets();
        manager.scheduleValidation();
    }

    public static synchronized void shutdownCurrent() {
        if (instance != null) {
            instance.shutdown();
            instance = null;
        }
    }

    public static @Nullable BeaconPlusManager getInstance() {
        return instance;
    }

    public synchronized void register(@Nonnull Location location, @Nonnull UUID owner) {
        if (!registryHealthy) {
            plugin.getLogger()
                    .severe("Refusing new Resonance Beacon registration while saved owner "
                            + "registry is unreadable; restore the file before allowing placements.");
            return;
        }
        LocationKey key = LocationKey.from(location);
        suspended.remove(key);
        BeaconRecord previous = records.get(key);
        if (previous != null) {
            releaseCoverage(previous);
        }

        BeaconRecord record = new BeaconRecord(key, owner, BeaconPlusChunkMode.OFF, BeaconPlusSupportMode.OFF);
        records.put(key, record);
        persistBlockData(location, record);
        saveRegistry();
    }

    public synchronized void unregister(@Nonnull Location location) {
        if (!registryHealthy) {
            return;
        }
        LocationKey key = LocationKey.from(location);
        suspended.remove(key);
        BeaconRecord record = records.remove(key);
        if (record != null) {
            releaseCoverage(record);
            saveRegistry();
        }
    }

    public synchronized @Nonnull BeaconPlusChunkMode getChunkMode(@Nonnull Location location) {
        BeaconRecord record = records.get(LocationKey.from(location));
        if (record != null) {
            return record.chunkMode();
        }
        return BeaconPlusChunkMode.fromStored(StorageCacheUtils.getData(location, CHUNK_MODE_KEY));
    }

    public synchronized @Nonnull BeaconPlusSupportMode getSupportMode(@Nonnull Location location) {
        BeaconRecord record = records.get(LocationKey.from(location));
        if (record != null) {
            return record.supportMode();
        }
        return BeaconPlusSupportMode.fromStored(StorageCacheUtils.getData(location, SUPPORT_MODE_KEY));
    }

    public synchronized @Nullable UUID getOwner(@Nonnull Location location) {
        BeaconRecord record = records.get(LocationKey.from(location));
        if (record != null) {
            return record.owner();
        }

        String stored = StorageCacheUtils.getData(location, OWNER_KEY);
        if (stored == null || stored.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(stored);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    /**
     * Returns whether another registered Resonance Beacon exists within the supplied chunk radius.
     * Distance is chunk-aligned and uses a square/Chebyshev radius so a radius of three reserves
     * a 7x7 chunk area centered on each existing beacon. Activator state is deliberately ignored:
     * this is a placement-spacing rule for Resonance Beacons themselves.
     */
    public synchronized boolean isBeaconWithinChunkRadius(@Nonnull Location location, int radius) {
        if (radius < 0) {
            return false;
        }

        UUID worldId = location.getWorld().getUID();
        int chunkX = location.getBlockX() >> 4;
        int chunkZ = location.getBlockZ() >> 4;

        for (BeaconRecord record : records.values()) {
            LocationKey other = record.location();
            if (!other.worldId().equals(worldId)) {
                continue;
            }

            int otherChunkX = other.x() >> 4;
            int otherChunkZ = other.z() >> 4;
            if (Math.abs(otherChunkX - chunkX) <= radius && Math.abs(otherChunkZ - chunkZ) <= radius) {
                return true;
            }
        }
        return false;
    }

    public synchronized boolean updateModes(
            @Nonnull Location location,
            @Nonnull UUID owner,
            @Nonnull BeaconPlusChunkMode chunkMode,
            @Nonnull BeaconPlusSupportMode supportMode) {
        if (!registryHealthy) {
            return false;
        }
        LocationKey key = LocationKey.from(location);
        BeaconRecord previous = records.getOrDefault(
                key, new BeaconRecord(key, owner, BeaconPlusChunkMode.OFF, BeaconPlusSupportMode.OFF));
        BeaconRecord replacement = new BeaconRecord(key, owner, chunkMode, supportMode);

        if (!canActivate(previous, replacement)) {
            return false;
        }

        boolean coverageChanged = previous.chunkMode() != replacement.chunkMode();
        if (coverageChanged) {
            suspended.remove(key);
            releaseCoverage(previous);
        }

        records.put(key, replacement);
        if (coverageChanged) {
            acquireCoverage(replacement);
        }

        persistBlockData(location, replacement);
        saveRegistry();
        return true;
    }

    /** A cold pyramid or failed energy payment stops loading without rewriting the owner's selection. */
    synchronized void suspendCoverage(Location location) {
        LocationKey key = LocationKey.from(location);
        BeaconRecord record = records.get(key);
        if (record != null && record.chunkMode().isActive() && suspended.add(key)) {
            releaseCoverage(record);
        }
    }

    /** Called only after a fresh positive tier and power check. A resumed selection still obeys the caps. */
    synchronized boolean resumeCoverage(Location location) {
        if (suspended.isEmpty()) {
            return true;
        }
        LocationKey key = LocationKey.from(location);
        if (!suspended.contains(key)) {
            return true;
        }
        BeaconRecord record = records.get(key);
        if (!registryHealthy || record == null || !record.chunkMode().isActive() || !canActivate(record, record)) {
            return false;
        }

        return acquireCoverage(record);
    }

    /** Applies the global admin switch without changing any beacon's saved Activator selection. */
    public synchronized void applyGlobalChunkLoadingState() {
        if (!BeaconPlusChunkLoadingControl.shouldHoldTickets()) {
            releaseAllChunkTickets();
            return;
        }

        if (ticketReferences.hasNoOwners()) {
            restoreTickets();
            // Startup validation deliberately skips intentionally unloaded
            // ONLINE chunks. When the first player returns and we restore
            // tickets, revalidate the now-loading beacon records rather than
            // keeping an obsolete entry ticketed forever.
            scheduleValidation();
        }
    }

    public synchronized int getActiveBeaconCount() {
        return (int) records.values().stream()
                .filter(record -> record.chunkMode().isActive())
                .count();
    }

    public synchronized int getLoadedChunkCount() {
        return ticketReferences.size();
    }

    public synchronized boolean isRegistryHealthy() {
        return registryHealthy;
    }

    private boolean canActivate(BeaconRecord previous, BeaconRecord replacement) {
        if (!replacement.chunkMode().isActive()) {
            return true;
        }

        int activeAfter = getActiveBeaconCount() + (previous.chunkMode().isActive() ? 0 : 1);
        if (activeAfter > MAX_ACTIVE_BEACONS) {
            return false;
        }

        // Reserve the configured footprint even while the beacon is suspended
        // or the global policy has released its tickets. This also bounds resume.
        Set<ChunkKey> configuredCoverage = new HashSet<>();
        for (BeaconRecord record : records.values()) {
            if (record.chunkMode().isActive() && !record.location().equals(replacement.location())) {
                configuredCoverage.addAll(coverage(record));
            }
        }
        configuredCoverage.addAll(coverage(replacement));
        return configuredCoverage.size() <= MAX_UNIQUE_CHUNKS;
    }

    private void restoreTickets() {
        if (!BeaconPlusChunkLoadingControl.shouldHoldTickets()) {
            return;
        }

        int restoredActive = 0;

        for (Map.Entry<LocationKey, BeaconRecord> entry : new HashMap<>(records).entrySet()) {
            BeaconRecord record = entry.getValue();
            if (!record.chunkMode().isActive() || suspended.contains(record.location())) {
                continue;
            }

            Set<ChunkKey> recordCoverage = coverage(record);
            long newChunks = recordCoverage.stream()
                    .filter(key -> !ticketReferences.contains(key))
                    .count();
            if (restoredActive >= MAX_ACTIVE_BEACONS || ticketReferences.size() + newChunks > MAX_UNIQUE_CHUNKS) {
                // Limits apply to the LIVE ticket set, never to saved player
                // purchases or configured Activator coverage. An overloaded
                // server may have older beacon data or a changed safety cap;
                // overwriting its chunk mode to OFF would permanently erase
                // valid owner settings across every later restart.
                plugin.getLogger()
                        .warning("Resonance Beacon at " + record.location().describe()
                                + " has no restored Activator tickets because the runtime safety cap was reached. "
                                + "Its saved chunk mode and owner remain unchanged.");
                continue;
            }

            if (acquireCoverage(record)) {
                restoredActive++;
            }
        }
    }

    private void scheduleValidation() {
        for (BeaconRecord record : new HashMap<>(records).values()) {
            World world = Bukkit.getWorld(record.location().worldId());
            if (world == null) {
                continue;
            }
            Location location = record.location().toLocation(world);
            Slimefun.getSchedulerService()
                    .runAtLater(location, () -> validateRecord(record.location(), 1), VALIDATION_DELAY_TICKS);
        }
    }

    private void validateRecord(LocationKey key, int attempt) {
        World world = Bukkit.getWorld(key.worldId());
        if (world == null) {
            return;
        }

        // With ONLINE and no players there may intentionally be no tickets.
        // An unloaded chunk is not evidence the beacon was removed: never
        // erase a valid persisted registry entry because its chunk is dormant.
        if (!world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) {
            return;
        }

        Location location = key.toLocation(world);
        var data = StorageCacheUtils.getBlock(location);
        if (data == null) {
            if (attempt < VALIDATION_ATTEMPTS) {
                Slimefun.getSchedulerService()
                        .runAtLater(location, () -> validateRecord(key, attempt + 1), VALIDATION_DELAY_TICKS);
            } else {
                unregister(location);
                plugin.getLogger().info("Removed stale Beacon Plus registry entry at " + key.describe());
            }
            return;
        }

        if (!ITEM_ID.equals(data.getSfId())) {
            unregister(location);
            plugin.getLogger().info("Removed stale Beacon Plus registry entry at " + key.describe());
            return;
        }

        BeaconRecord persisted;
        synchronized (this) {
            persisted = records.get(key);
        }
        if (persisted == null) {
            return;
        }

        if (data.getData(OWNER_KEY) == null) {
            data.setData(OWNER_KEY, persisted.owner().toString());
        }
        if (data.getData(CHUNK_MODE_KEY) == null) {
            data.setData(CHUNK_MODE_KEY, persisted.chunkMode().name());
        }
        if (data.getData(SUPPORT_MODE_KEY) == null) {
            data.setData(SUPPORT_MODE_KEY, persisted.supportMode().name());
        }
    }

    private boolean acquireCoverage(BeaconRecord record) {
        if (!BeaconPlusChunkLoadingControl.shouldHoldTickets()
                || !record.chunkMode().isActive()) {
            suspended.remove(record.location());
            return true;
        }

        boolean acquired =
                ticketReferences.acquire(record.location(), coverage(record), this::addTicket, this::removeTicket);
        if (acquired) {
            suspended.remove(record.location());
        } else {
            // A missing world or a failed add can recover on a later powered pulse.
            suspended.add(record.location());
        }
        return acquired;
    }

    private boolean addTicket(ChunkKey key) {
        World world = Bukkit.getWorld(key.worldId());
        if (world == null) {
            return false;
        }
        if (ticketReferences.size() >= MAX_UNIQUE_CHUNKS) {
            return false;
        }
        try {
            // Another Slimefun feature may already hold the plugin's ticket.
            // Only remove tickets that this manager actually acquired.
            return world.addPluginChunkTicket(key.x(), key.z(), plugin);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.WARNING, "Could not load Resonance Beacon chunk " + key.describe(), exception);
            return false;
        }
    }

    private boolean removeTicket(ChunkKey key) {
        World world = Bukkit.getWorld(key.worldId());
        if (world != null) {
            try {
                world.removePluginChunkTicket(key.x(), key.z(), plugin);
            } catch (RuntimeException exception) {
                plugin.getLogger()
                        .log(Level.WARNING, "Could not release Resonance Beacon chunk " + key.describe(), exception);
                return false;
            }
        }
        // A false Bukkit result means the plugin ticket was already absent.
        return true;
    }

    private void releaseCoverage(BeaconRecord record) {
        ticketReferences.release(record.location(), coverage(record), this::removeTicket);
    }

    private void releaseAllChunkTickets() {
        ticketReferences.clear(this::removeTicket);
    }

    private Set<ChunkKey> coverage(BeaconRecord record) {
        Set<ChunkKey> chunks = new HashSet<>();
        if (!record.chunkMode().isActive()) {
            return chunks;
        }

        int centerX = record.location().x() >> 4;
        int centerZ = record.location().z() >> 4;
        int radius = record.chunkMode().getRadius();
        for (int x = centerX - radius; x <= centerX + radius; x++) {
            for (int z = centerZ - radius; z <= centerZ + radius; z++) {
                chunks.add(new ChunkKey(record.location().worldId(), x, z));
            }
        }
        return chunks;
    }

    private void persistBlockData(Location location, BeaconRecord record) {
        var data = StorageCacheUtils.getBlock(location);
        if (data == null) {
            return;
        }
        data.setData(OWNER_KEY, record.owner().toString());
        data.setData(CHUNK_MODE_KEY, record.chunkMode().name());
        data.setData(SUPPORT_MODE_KEY, record.supportMode().name());
    }

    /** Parse the entire saved registry before modifying live state. */
    private static Map<LocationKey, BeaconRecord> parseRegistry(Properties properties) {
        Map<LocationKey, BeaconRecord> parsed = new HashMap<>();
        for (String keyText : properties.stringPropertyNames()) {
            LocationKey location = LocationKey.parse(keyText);
            String[] parts = properties.getProperty(keyText, "").split(";", -1);
            if (parts.length != 3) {
                throw new IllegalArgumentException("Malformed saved beacon record at " + keyText);
            }
            String savedChunkMode = parts[1].trim().toUpperCase(Locale.ROOT);
            if (!savedChunkMode.equals("KEEP_CHUNK_LOADED") && !savedChunkMode.equals("CHUNK_ACTIVATOR")) {
                // fromStored is intentionally permissive for incomplete block
                // data, but the OWNER REGISTRY must never turn an unknown
                // newer saved mode into OFF and overwrite it during shutdown.
                BeaconPlusChunkMode.valueOf(savedChunkMode);
            }
            BeaconPlusSupportMode.valueOf(parts[2].trim().toUpperCase(Locale.ROOT));
            BeaconRecord record = new BeaconRecord(
                    location,
                    UUID.fromString(parts[0]),
                    BeaconPlusChunkMode.fromStored(parts[1]),
                    BeaconPlusSupportMode.fromStored(parts[2]));
            if (parsed.putIfAbsent(location, record) != null) {
                throw new IllegalArgumentException("Duplicate Beacon Plus saved position " + keyText);
            }
        }
        return parsed;
    }

    /** Pure parser contract for owner-preservation tests; never touches Bukkit. */
    static int validatedRegistryEntryCount(Properties properties) {
        return parseRegistry(properties).size();
    }

    private void loadRegistry() {
        if (!Files.isRegularFile(registryPath)) {
            if (Files.exists(registryPath)) {
                registryHealthy = false;
                plugin.getLogger()
                        .severe("Beacon Plus owner registry is not a regular file: " + registryPath
                                + ". Refusing to overwrite it.");
            }
            return;
        }

        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(registryPath)) {
            properties.load(input);
            records.putAll(parseRegistry(properties));
        } catch (IOException | IllegalArgumentException exception) {
            records.clear();
            registryHealthy = false;
            plugin.getLogger()
                    .log(
                            Level.SEVERE,
                            "Could not safely load Beacon Plus saved owners/Activator selections from "
                                    + registryPath + ". Refusing placements, breaks and registry rewrites "
                                    + "until the original file is recovered.",
                            exception);
        }
    }

    private synchronized void saveRegistry() {
        if (!registryHealthy) {
            plugin.getLogger().severe("Refusing to overwrite unreadable Beacon Plus owner registry.");
            return;
        }
        Properties properties = new Properties();
        for (BeaconRecord record : records.values()) {
            properties.setProperty(
                    record.location().serialize(),
                    record.owner() + ";" + record.chunkMode().name() + ";"
                            + record.supportMode().name());
        }

        try {
            Files.createDirectories(registryPath.getParent());
            Path pending = Files.createTempFile(registryPath.getParent(), "beacon-plus-registry-", ".tmp");
            try {
                try (OutputStream output = Files.newOutputStream(pending)) {
                    properties.store(output, "Slimefun Legacy Adventurer's Curios - Beacon Plus registry");
                }
                try {
                    Files.move(
                            pending, registryPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(pending, registryPath, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(pending);
            }
        } catch (IOException exception) {
            // Never truncate the original registry before its replacement is
            // completely written. Failed writes preserve saved owner and
            // Activator selections for operator recovery.
            plugin.getLogger()
                    .log(
                            Level.SEVERE,
                            "Could not safely save Beacon Plus owner registry; original file retained.",
                            exception);
        }
    }

    private synchronized void shutdown() {
        releaseAllChunkTickets();
        saveRegistry();
    }

    private record BeaconRecord(
            LocationKey location, UUID owner, BeaconPlusChunkMode chunkMode, BeaconPlusSupportMode supportMode) {}

    private record LocationKey(UUID worldId, int x, int y, int z) {
        private static LocationKey from(Location location) {
            return new LocationKey(
                    location.getWorld().getUID(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
        }

        private static LocationKey parse(String value) {
            String[] parts = value.split(";", -1);
            if (parts.length != 4) {
                throw new IllegalArgumentException("Malformed location key");
            }
            return new LocationKey(
                    UUID.fromString(parts[0]),
                    Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2]),
                    Integer.parseInt(parts[3]));
        }

        private Location toLocation(World world) {
            return new Location(world, x, y, z);
        }

        private String serialize() {
            return worldId + ";" + x + ";" + y + ";" + z;
        }

        private String describe() {
            return worldId + " [" + x + ", " + y + ", " + z + "]";
        }
    }

    private record ChunkKey(UUID worldId, int x, int z) {
        private String describe() {
            return worldId + " [" + x + ", " + z + "]";
        }
    }
}
