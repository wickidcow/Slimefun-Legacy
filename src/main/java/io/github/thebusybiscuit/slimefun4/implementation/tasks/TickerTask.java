package io.github.thebusybiscuit.slimefun4.implementation.tasks;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.attributes.UniversalBlock;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.bakedlibs.dough.blocks.BlockPosition;
import io.github.bakedlibs.dough.blocks.ChunkPosition;
import io.github.thebusybiscuit.slimefun4.api.ErrorReport;
import io.github.thebusybiscuit.slimefun4.api.annotations.SlimefunInternal;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.services.profiler.SlimefunProfiler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.core.services.stability.MachineCircuitBreaker;
import io.github.thebusybiscuit.slimefun4.core.services.stability.MachineFailureSnapshot;
import io.github.thebusybiscuit.slimefun4.core.services.stability.MachineFailureTracker;
import io.github.thebusybiscuit.slimefun4.core.ticker.ChunkTickerBudgetPolicy;
import io.github.thebusybiscuit.slimefun4.core.ticker.FairTickerBatch;
import io.github.thebusybiscuit.slimefun4.core.ticker.TickLocation;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.stream.Collectors;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import lombok.Setter;
import me.mrCookieSlime.Slimefun.Objects.handlers.BlockTicker;
import org.apache.commons.lang.Validate;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.plugin.IllegalPluginAccessException;

/**
 * The {@link TickerTask} is responsible for ticking every {@link BlockTicker}, synchronous or not.
 *
 * <p>Paper retains the historical split between asynchronous and synchronized tickers. On Folia, every block tick is
 * dispatched to the region that owns its chunk. The asynchronous coordinator only snapshots registrations and queues
 * region work; it never reads or mutates Bukkit world state.
 *
 * @author TheBusyBiscuit
 *
 * @see BlockTicker
 */
@SlimefunInternal
public class TickerTask implements Runnable {

    private static final int DEFAULT_CIRCUIT_FAILURE_THRESHOLD = 4;
    private static final int PROFILER_TELEMETRY_INTERVAL_SERVER_TICKS = 20 * 60;

    /**
     * This Map holds all currently actively ticking locations.
     * The value of this map (Set entries) MUST be thread-safe and mutable.
     */
    private final Map<ChunkPosition, Set<TickLocation>> tickingLocations = new ConcurrentHashMap<>();

    private volatile Set<Map.Entry<ChunkPosition, Set<TickLocation>>> tickingLocationsSnapshot = Collections.emptySet();
    private volatile boolean tickingLocationsSnapshotDirty = true;

    /**
     * A temporary round-robin cursor for overloaded chunks. Snapshots contain
     * only ticker registrations, never Slimefun block data or inventories.
     * Inactive by default and replaced when the core topology changes.
     */
    private final Map<ChunkPosition, ChunkTickerBudgetSnapshot> chunkTickerBudgetSnapshots = new ConcurrentHashMap<>();

    private record ChunkTickerBudgetSnapshot(Set<TickLocation> source, FairTickerBatch<TickLocation> window) {}

    /**
     * This Map tracks how many bugs have occurred in a given Location.
     */
    private final Map<BlockPosition, Integer> bugs = new ConcurrentHashMap<>();

    /**
     * Locations whose {@link me.mrCookieSlime.Slimefun.api.inventory.BlockMenu} is currently being viewed.
     */
    private final Set<BlockPosition> viewedInventories = ConcurrentHashMap.newKeySet();

    /**
     * Operator-selected machine locations whose callbacks are intentionally skipped without unregistering the ticker.
     */
    private final Set<BlockPosition> targetedPausedMachines = ConcurrentHashMap.newKeySet();

    /**
     * Operator-selected Slimefun item ids whose callbacks are intentionally skipped across every registered location.
     */
    private final Set<String> targetedPausedItemIds = ConcurrentHashMap.newKeySet();

    private final Set<BlockPosition> queuedSynchronousTicks = ConcurrentHashMap.newKeySet();
    private final Map<BlockTicker, Object> foliaTickerLocks = new ConcurrentHashMap<>();
    private final MachineCircuitBreaker<BlockPosition> circuitBreaker = new MachineCircuitBreaker<>();
    private final MachineFailureTracker<BlockPosition> failureTracker = new MachineFailureTracker<>();
    private final Map<BlockTicker, Long> tickerLifecycleLogTimes = new ConcurrentHashMap<>();

    private final AtomicBoolean running = new AtomicBoolean();
    private int tickRate;
    private int profilerTelemetryCycles = 1;
    private int cyclesUntilProfilerTelemetry = 1;
    private TaskHandle scheduledTask;
    private volatile Slimefun owner;
    private volatile boolean halted;

    @Setter
    private volatile boolean paused;

    /**
     * Starts the asynchronous coordinator. On Folia the coordinator only schedules location-owned work.
     *
     * @param plugin the Slimefun plugin instance
     */
    public void start(@Nonnull Slimefun plugin) {
        chunkTickerBudgetSnapshots.clear();
        this.tickRate = Slimefun.getCfg().getInt("URID.custom-ticker-delay");
        int safeTickRate = Math.max(1, tickRate);
        profilerTelemetryCycles = Math.max(1, PROFILER_TELEMETRY_INTERVAL_SERVER_TICKS / safeTickRate);
        // Take one startup sample, then fall back to the sparse telemetry cadence.
        cyclesUntilProfilerTelemetry = 1;

        if (scheduledTask != null) {
            scheduledTask.cancel();
        }

        owner = plugin;
        scheduledTask = Slimefun.getSchedulerService().runAsyncAtFixedRate(this, 100L, tickRate);
    }

    // The server marks the plugin disabled before onDisable can halt the coordinator.
    private boolean ownerDisabled() {
        Slimefun plugin = owner;
        return plugin != null && !plugin.isEnabled();
    }

    @Override
    public void run() {
        if (paused || halted || ownerDisabled() || !running.compareAndSet(false, true)) {
            return;
        }

        try {
            boolean profiling = Slimefun.getProfiler().startIfRequested();
            if (profiling) {
                // A requested/manual sample also satisfies the periodic telemetry sample.
                cyclesUntilProfilerTelemetry = profilerTelemetryCycles;
            } else if (--cyclesUntilProfilerTelemetry <= 0) {
                Slimefun.getProfiler().startTelemetry();
                cyclesUntilProfilerTelemetry = profilerTelemetryCycles;
            }

            Set<Map.Entry<ChunkPosition, Set<TickLocation>>> snapshot = snapshotTickingLocations();

            if (Slimefun.getSchedulerService().isFolia()) {
                runFoliaCycle(snapshot);
            } else {
                runPaperCycle(snapshot);
            }
        } catch (Exception | LinkageError throwable) {
            failCycle(throwable);
        }
    }

    private Set<Map.Entry<ChunkPosition, Set<TickLocation>>> snapshotTickingLocations() {
        if (!tickingLocationsSnapshotDirty) {
            return tickingLocationsSnapshot;
        }

        synchronized (tickingLocations) {
            if (!tickingLocationsSnapshotDirty) {
                return tickingLocationsSnapshot;
            }

            Set<Map.Entry<ChunkPosition, Set<TickLocation>>> snapshot = new HashSet<>(tickingLocations.size());
            for (Map.Entry<ChunkPosition, Set<TickLocation>> entry : tickingLocations.entrySet()) {
                snapshot.add(Map.entry(entry.getKey(), new HashSet<>(entry.getValue())));
            }

            tickingLocationsSnapshot = snapshot;
            tickingLocationsSnapshotDirty = false;
            return snapshot;
        }
    }

    private void runPaperCycle(Set<Map.Entry<ChunkPosition, Set<TickLocation>>> snapshot) {
        Set<BlockTicker> tickers = new HashSet<>();

        for (Map.Entry<ChunkPosition, Set<TickLocation>> entry : snapshot) {
            tickChunk(entry.getKey(), tickers, entry.getValue(), false);
        }

        finishCycle(tickers, Slimefun.getProfiler());
    }

    private void runFoliaCycle(Set<Map.Entry<ChunkPosition, Set<TickLocation>>> snapshot) {
        TickCycle cycle = new TickCycle(snapshot.size());
        if (snapshot.isEmpty()) {
            cycle.finish();
            return;
        }

        for (Map.Entry<ChunkPosition, Set<TickLocation>> entry : snapshot) {
            Set<TickLocation> locations = entry.getValue();
            if (locations.isEmpty() || halted || ownerDisabled()) {
                cycle.completeChunk();
                continue;
            }

            Location anchor = locations.iterator().next().getLocation();
            // Cancellation can race a callback that already started on its owning region.
            // Claim each chunk once so the cycle cannot finish while other regions are still ticking.
            AtomicBoolean claimed = new AtomicBoolean();
            try {
                TaskHandle handle = Slimefun.getSchedulerService().runAt(anchor, () -> {
                    if (!claimed.compareAndSet(false, true)) {
                        return;
                    }

                    try {
                        if (!halted && !ownerDisabled()) {
                            tickChunk(entry.getKey(), cycle.tickers, locations, true);
                        }
                    } finally {
                        cycle.completeChunk();
                    }
                });

                if (handle.isCancelled() && claimed.compareAndSet(false, true)) {
                    cycle.completeChunk();
                }
            } catch (RuntimeException | LinkageError throwable) {
                // Disable can race the native submission after the preflight check. A rejected
                // chunk still owns a reservation, but must never fall back to an async tick.
                if (!(throwable instanceof IllegalPluginAccessException) || !ownerDisabled()) {
                    String message = "Failed to schedule a Folia-owned machine chunk tick.";
                    Slimefun.logger().log(Level.SEVERE, message, throwable);
                }
                if (claimed.compareAndSet(false, true)) {
                    cycle.completeChunk();
                }
            }
        }
    }

    @ParametersAreNonnullByDefault
    private void tickChunk(
            ChunkPosition chunk, Set<BlockTicker> tickers, Set<TickLocation> locations, boolean regionOwned) {
        try {
            if (locations.isEmpty()) {
                return;
            }

            if (regionOwned) {
                TickLocation anchorTickLocation = locations.iterator().next();
                Location anchor = anchorTickLocation.getLocation();
                if (!Slimefun.getSchedulerService().isOwnedByCurrentRegion(anchor)) {
                    Slimefun.logger()
                            .log(
                                    Level.SEVERE,
                                    "Skipped a machine chunk tick because Folia ownership was not held for {0}.",
                                    anchorTickLocation.getPosition());
                    return;
                }
            }

            // On Folia this check executes on the owning region. Paper preserves the legacy asynchronous check.
            if (chunk.isLoaded()) {
                // Every ordinary machine in this group shares one chunk key. Avoid
                // rebuilding that world/chunk string for each machine callback.
                // Universal blocks use their UUID cache and need no chunk key.
                String chunkCacheKey = null;
                for (TickLocation tickLocation : selectTickersForChunk(chunk, locations)) {
                    BlockPosition position = tickLocation.getPosition();
                    Location location = position.toLocation();
                    if (tickLocation.isUniversal()) {
                        tickUniversalLocation(tickLocation.getUuid(), location, position, tickers, regionOwned);
                    } else {
                        if (chunkCacheKey == null) {
                            chunkCacheKey = LocationUtils.getChunkKey(location);
                        }
                        tickLocation(
                                tickers,
                                location,
                                position,
                                regionOwned,
                                chunkCacheKey,
                                tickLocation.getBlockStorageKey());
                    }
                }
            } else {
                // No work is possible for an unloaded chunk. Discard cached
                // rotation state rather than retaining it indefinitely.
                chunkTickerBudgetSnapshots.remove(chunk);
            }
        } catch (ArrayIndexOutOfBoundsException | NumberFormatException exception) {
            Slimefun.logger()
                    .log(
                            Level.SEVERE,
                            exception,
                            () -> "An Exception has occurred while trying to resolve Chunk: " + chunk);
        }
    }

    /**
     * Opt-in workload governor for already crowded chunks.
     *
     * <p>This is a callback-count budget, not a real-time millisecond cap.
     * We cannot infer the execution time of Paper synchronized callbacks from
     * their scheduling overhead. The circular window guarantees every ticker
     * receives a turn over consecutive Slimefun cycles, even if the chunk was
     * over its limit long before the setting was enabled.</p>
     *
     * <p>Never force-load chunks or unregister machine locations. Folia invokes
     * this only on the region that owns the selected chunk.</p>
     */
    @ParametersAreNonnullByDefault
    private Iterable<TickLocation> selectTickersForChunk(ChunkPosition chunk, Set<TickLocation> locations) {
        if (!Slimefun.getCfg().getBoolean("stability.chunk-ticker-budget.enabled")) {
            if (!chunkTickerBudgetSnapshots.isEmpty()) {
                chunkTickerBudgetSnapshots.clear();
            }
            return locations;
        }

        int configured = Slimefun.getCfg().getInt("stability.chunk-ticker-budget.max-tickers-per-chunk-per-cycle");
        int maximum = ChunkTickerBudgetPolicy.effectiveLimit(configured);
        if (locations.size() <= maximum) {
            chunkTickerBudgetSnapshots.remove(chunk);
            return locations;
        }

        // An unchanged topology reuses a stable list and cursor; do not sort
        // or clone thousands of registrations on every ticker cycle.
        ChunkTickerBudgetSnapshot snapshot = chunkTickerBudgetSnapshots.compute(
                chunk,
                (key, existing) -> existing != null && existing.source() == locations
                        ? existing
                        : new ChunkTickerBudgetSnapshot(
                                locations,
                                new FairTickerBatch<>(
                                        locations,
                                        existing == null ? 0 : existing.window().nextCursor())));
        return snapshot.window().next(maximum);
    }

    @ParametersAreNonnullByDefault
    private void tickLocation(
            Set<BlockTicker> tickers,
            Location location,
            BlockPosition position,
            boolean regionOwned,
            String chunkCacheKey,
            String blockCacheKey) {
        var data = StorageCacheUtils.getBlockFromCacheKeys(chunkCacheKey, blockCacheKey);
        if (data == null || !data.isDataLoaded() || data.isPendingRemove()) {
            clearFailureState(position);
            return;
        }

        tickData(tickers, location, position, data, regionOwned);
    }

    @ParametersAreNonnullByDefault
    private void tickUniversalLocation(
            UUID uuid, Location location, BlockPosition position, Set<BlockTicker> tickers, boolean regionOwned) {
        var data = StorageCacheUtils.getUniversalBlock(uuid);
        if (data == null || !data.isDataLoaded() || data.isPendingRemove()) {
            clearFailureState(position);
            return;
        }

        tickData(tickers, location, position, data, regionOwned);
    }

    @ParametersAreNonnullByDefault
    private void tickData(
            Set<BlockTicker> tickers,
            Location location,
            BlockPosition position,
            ASlimefunDataContainer data,
            boolean regionOwned) {
        SlimefunItem item = SlimefunItem.getById(data.getSfId());
        if (item == null) {
            return;
        }
        BlockTicker ticker = item.getBlockTicker();
        if (ticker == null || item.isDisabledIn(location.getWorld())) {
            return;
        }
        if (isTargetedPaused(position, item.getId()) || !canAttemptTick(position)) {
            return;
        }

        boolean owedProfilerEntry = false;
        AtomicBoolean scheduledTickClaimed = null;

        try {
            if (regionOwned) {
                if (!queuedSynchronousTicks.add(position)) {
                    return;
                }

                try {
                    // Addons commonly keep mutable state on a shared BlockTicker instance. Paper's historical
                    // coordinator effectively serialized those callbacks; retain that guarantee across Folia regions.
                    synchronized (foliaTickerLocks.computeIfAbsent(ticker, ignored -> new Object())) {
                        if (isTargetedPaused(position, item.getId())) {
                            return;
                        }

                        ticker.update();
                        long timestamp = Slimefun.getProfiler().newEntry();
                        owedProfilerEntry = timestamp != 0;
                        if (tickBlock(location, item, ticker, data, timestamp)) {
                            markTickSuccess(position);
                        }
                        owedProfilerEntry = false;
                    }
                } finally {
                    queuedSynchronousTicks.remove(position);
                }
            } else if (ticker.isSynchronized() || isInventoryViewed(position)) {
                if (!queuedSynchronousTicks.add(position)) {
                    return;
                }

                boolean profilerScheduled = Slimefun.getProfiler().isProfiling();
                if (profilerScheduled) {
                    Slimefun.getProfiler().scheduleEntries(1);
                    owedProfilerEntry = true;
                }
                ticker.update();

                // Either the callback or rejected-dispatch cleanup owns this tick, never both.
                AtomicBoolean claimed = new AtomicBoolean();
                scheduledTickClaimed = claimed;
                TaskHandle handle = Slimefun.getSchedulerService().runAt(location, () -> {
                    if (!claimed.compareAndSet(false, true)) {
                        return;
                    }

                    try {
                        if (!data.isDataLoaded() || data.isPendingRemove()) {
                            clearFailureState(position);
                            if (profilerScheduled) {
                                Slimefun.getProfiler().cancelScheduledEntry();
                            }
                            return;
                        }

                        if (isTargetedPaused(position, item.getId())) {
                            if (profilerScheduled) {
                                Slimefun.getProfiler().cancelScheduledEntry();
                            }
                            return;
                        }

                        long timestamp = profilerScheduled ? System.nanoTime() : 0L;
                        if (tickBlock(location, item, ticker, data, timestamp)) {
                            markTickSuccess(position);
                        }
                    } catch (Exception | LinkageError throwable) {
                        if (profilerScheduled) {
                            Slimefun.getProfiler().cancelScheduledEntry();
                        }
                        reportErrors(location, item, throwable);
                    } finally {
                        queuedSynchronousTicks.remove(position);
                    }
                });
                if (handle.isCancelled() && claimed.compareAndSet(false, true)) {
                    queuedSynchronousTicks.remove(position);
                    if (profilerScheduled) {
                        Slimefun.getProfiler().cancelScheduledEntry();
                    }
                }
                owedProfilerEntry = false;
            } else {
                if (isTargetedPaused(position, item.getId())) {
                    return;
                }

                long timestamp = Slimefun.getProfiler().newEntry();
                owedProfilerEntry = timestamp != 0;
                ticker.update();
                if (tickBlock(location, item, ticker, data, timestamp)) {
                    markTickSuccess(position);
                }
                owedProfilerEntry = false;
            }

            tickers.add(ticker);
        } catch (Exception | LinkageError throwable) {
            if (scheduledTickClaimed == null || scheduledTickClaimed.compareAndSet(false, true)) {
                queuedSynchronousTicks.remove(position);
                if (owedProfilerEntry) {
                    Slimefun.getProfiler().cancelScheduledEntry();
                }
            }
            reportErrors(location, item, throwable);
        }
    }

    private boolean isTargetedPaused(BlockPosition position, String itemId) {
        return (!targetedPausedMachines.isEmpty() && targetedPausedMachines.contains(position))
                || (!targetedPausedItemIds.isEmpty() && targetedPausedItemIds.contains(itemId));
    }

    private boolean isInventoryViewed(BlockPosition position) {
        return !viewedInventories.isEmpty() && viewedInventories.contains(position);
    }

    private void clearFailureState(BlockPosition position) {
        if (bugs.isEmpty() && circuitBreaker.size() == 0 && failureTracker.getActiveFailureCount() == 0) {
            return;
        }

        circuitBreaker.clear(position);
        bugs.remove(position);
        failureTracker.clear(position);
    }

    private void clearTickerRuntimeState(BlockPosition position) {
        viewedInventories.remove(position);
        targetedPausedMachines.remove(position);
        queuedSynchronousTicks.remove(position);
        clearFailureState(position);
    }

    @ParametersAreNonnullByDefault
    private boolean tickBlock(
            Location location, SlimefunItem item, BlockTicker ticker, ASlimefunDataContainer data, long timestamp) {
        try {
            ticker.tick(location.getBlock(), item, data);
            return true;
        } catch (Exception | LinkageError throwable) {
            reportErrors(location, item, throwable);
            return false;
        } finally {
            if (timestamp != 0L) {
                Slimefun.getProfiler().closeEntry(location, item, timestamp);
            }
        }
    }

    private void failCycle(Throwable throwable) {
        Slimefun.logger()
                .log(
                        Level.SEVERE,
                        throwable,
                        () -> "An Exception was caught while ticking the Block Tickers Task for Slimefun v"
                                + Slimefun.getVersion());
        finishCycle(Collections.emptySet(), Slimefun.getProfiler());
    }

    private void finishCycle(Set<BlockTicker> tickers, SlimefunProfiler profiler) {
        for (BlockTicker ticker : tickers) {
            try {
                ticker.startNewTick();
                tickerLifecycleLogTimes.remove(ticker);
            } catch (RuntimeException | LinkageError throwable) {
                long now = System.currentTimeMillis();
                long cooldown = getTickerLifecycleLogCooldownSeconds() * 1000L;
                Long previous = tickerLifecycleLogTimes.putIfAbsent(ticker, now);
                if (previous == null || now - previous >= cooldown) {
                    tickerLifecycleLogTimes.put(ticker, now);
                    Slimefun.logger()
                            .log(
                                    Level.SEVERE,
                                    "A BlockTicker failed while starting a new tick cycle. Repeated reports are rate-limited.",
                                    throwable);
                }
            }
        }

        running.set(false);
        if (profiler.isProfiling()) {
            profiler.stop();
        }
    }

    private final class TickCycle {

        // Region callbacks may finish after the plugin singleton is cleared.
        private final SlimefunProfiler profiler = Slimefun.getProfiler();
        private final Set<BlockTicker> tickers = ConcurrentHashMap.newKeySet();
        private final AtomicInteger remainingChunks;
        private final AtomicBoolean finished = new AtomicBoolean();

        private TickCycle(int chunkCount) {
            remainingChunks = new AtomicInteger(chunkCount);
        }

        private void completeChunk() {
            if (remainingChunks.decrementAndGet() == 0) {
                finish();
            }
        }

        private void finish() {
            if (finished.compareAndSet(false, true)) {
                finishCycle(halted || ownerDisabled() ? Collections.emptySet() : tickers, profiler);
            }
        }
    }

    @ParametersAreNonnullByDefault
    private void reportErrors(Location l, SlimefunItem item, Throwable x) {
        BlockPosition position = new BlockPosition(l);
        long now = System.currentTimeMillis();
        if (circuitBreaker.isOpen(position)) {
            long cooldownSeconds = getCircuitCooldownSeconds();
            long retryAfter = now + cooldownSeconds * 1000L;
            circuitBreaker.open(position, retryAfter);
            bugs.remove(position);
            failureTracker.recordFailure(position, l, item, x, 1, now, retryAfter, true);
            Slimefun.logger()
                    .log(
                            Level.SEVERE,
                            "The retry for machine {0} at {1}, {2}, {3} failed; its circuit has been reopened for {4} seconds.",
                            new Object[] {item.getId(), l.getBlockX(), l.getBlockY(), l.getBlockZ(), cooldownSeconds});
            return;
        }

        int errors = bugs.merge(position, 1, Integer::sum);
        int threshold = getCircuitFailureThreshold();
        boolean suppressFullReport = errors > 1;
        long pausedUntil = 0L;

        if (errors == 1) {
            new ErrorReport<>(x, l, item);
        }

        if (errors >= threshold) {
            long cooldownSeconds = getCircuitCooldownSeconds();
            pausedUntil = now + cooldownSeconds * 1000L;
            circuitBreaker.open(position, pausedUntil);
            bugs.remove(position);

            Slimefun.logger().log(Level.SEVERE, "X: {0} Y: {1} Z: {2} ({3})", new Object[] {
                l.getBlockX(), l.getBlockY(), l.getBlockZ(), item.getId()
            });
            Slimefun.logger()
                    .log(
                            Level.SEVERE,
                            "This machine failed {0} consecutive ticks and has been paused for {1} seconds.",
                            new Object[] {threshold, cooldownSeconds});
            Slimefun.logger()
                    .log(
                            Level.SEVERE,
                            "It will be retried automatically. The ticker registration and stored machine data were preserved.");
        }

        failureTracker.recordFailure(position, l, item, x, errors, now, pausedUntil, suppressFullReport);
    }

    private long getCircuitCooldownSeconds() {
        int configured = Slimefun.getCfg().getInt("stability.machine-circuit-breaker-cooldown-seconds");
        return configured > 0 ? Math.max(30L, configured) : 300L;
    }

    private int getCircuitFailureThreshold() {
        int configured = Slimefun.getCfg().getInt("stability.machine-circuit-breaker-failure-threshold");
        return configured >= 2 ? Math.min(50, configured) : DEFAULT_CIRCUIT_FAILURE_THRESHOLD;
    }

    private long getTickerLifecycleLogCooldownSeconds() {
        int configured = Slimefun.getCfg().getInt("stability.ticker-lifecycle-log-cooldown-seconds");
        return configured > 0 ? Math.max(10L, configured) : 60L;
    }

    private boolean canAttemptTick(BlockPosition position) {
        if (circuitBreaker.size() == 0) {
            return true;
        }

        return circuitBreaker.canAttempt(position, System.currentTimeMillis());
    }

    private void markTickSuccess(BlockPosition position) {
        if (bugs.isEmpty() && circuitBreaker.size() == 0 && failureTracker.getActiveFailureCount() == 0) {
            return;
        }

        bugs.remove(position);
        circuitBreaker.clear(position);
        failureTracker.clear(position);
    }

    public boolean retryMachine(@Nonnull Location location) {
        BlockPosition position = new BlockPosition(location);
        bugs.remove(position);
        // Retrying a circuit breaker does not cancel an accepted scheduler callback.
        // Only that dispatch's completion or rejection may release its queue claim.
        failureTracker.clear(position);
        return circuitBreaker.clear(position);
    }

    public int retryAllMachines() {
        int count = circuitBreaker.clearAll();
        bugs.clear();
        failureTracker.clearAll();
        return count;
    }

    public int getPausedMachineCount() {
        return circuitBreaker.size();
    }

    public int getFailingMachineCount() {
        return failureTracker.getActiveFailureCount();
    }

    public long getObservedMachineFailureCount() {
        return failureTracker.getTotalFailureCount();
    }

    public long getSuppressedMachineFailureReportCount() {
        return failureTracker.getSuppressedReportCount();
    }

    public @Nonnull List<MachineFailureSnapshot> getMachineFailureSnapshots(int limit) {
        return failureTracker.snapshot(limit);
    }

    /**
     * Pauses ticker callbacks for one machine location while preserving its registration and stored data.
     */
    public boolean pauseMachineTicker(@Nonnull Location location) {
        Validate.notNull(location, "Location cannot be null!");
        return targetedPausedMachines.add(new BlockPosition(location));
    }

    /**
     * Resumes ticker callbacks for one machine location.
     */
    public boolean resumeMachineTicker(@Nonnull Location location) {
        Validate.notNull(location, "Location cannot be null!");
        return targetedPausedMachines.remove(new BlockPosition(location));
    }

    /**
     * Returns whether one machine location has been explicitly paused by an operator.
     */
    public boolean isMachineTickerPaused(@Nonnull Location location) {
        Validate.notNull(location, "Location cannot be null!");
        return targetedPausedMachines.contains(new BlockPosition(location));
    }

    /**
     * Pauses ticker callbacks for every machine registered under the given canonical Slimefun item id.
     */
    public boolean pauseItemTicker(@Nonnull String itemId) {
        Validate.notNull(itemId, "Slimefun item id cannot be null!");
        return targetedPausedItemIds.add(itemId);
    }

    /**
     * Resumes ticker callbacks for the given Slimefun item id.
     */
    public boolean resumeItemTicker(@Nonnull String itemId) {
        Validate.notNull(itemId, "Slimefun item id cannot be null!");
        return targetedPausedItemIds.remove(itemId);
    }

    /**
     * Returns whether the given Slimefun item id has been explicitly paused by an operator.
     */
    public boolean isItemTickerPaused(@Nonnull String itemId) {
        Validate.notNull(itemId, "Slimefun item id cannot be null!");
        return targetedPausedItemIds.contains(itemId);
    }

    public int getTargetedPausedMachineCount() {
        return targetedPausedMachines.size();
    }

    @Nonnull
    public Set<String> getTargetedPausedItemIds() {
        return Set.copyOf(targetedPausedItemIds);
    }

    public int clearTargetedTickerPauses() {
        int count = targetedPausedMachines.size() + targetedPausedItemIds.size();
        targetedPausedMachines.clear();
        targetedPausedItemIds.clear();
        return count;
    }

    public boolean isPaused() {
        return paused;
    }

    public boolean isHalted() {
        return halted;
    }

    public void halt() {
        halted = true;
        targetedPausedMachines.clear();
        targetedPausedItemIds.clear();

        if (scheduledTask != null) {
            scheduledTask.cancel();
            scheduledTask = null;
        }
    }

    /**
     * This returns the delay between ticks
     *
     * @return The tick delay
     */
    public int getTickRate() {
        return tickRate;
    }

    /**
     * BINARY COMPATIBILITY
     *
     * Use #getTickLocations instead
     *
     * @return A {@link Map} representation of all ticking {@link Location Locations}
     */
    @Nonnull
    public Map<ChunkPosition, Set<Location>> getLocations() {
        return tickingLocations.entrySet().stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        e -> e.getValue().stream()
                                .map(TickLocation::getLocation)
                                .collect(Collectors.toUnmodifiableSet())));
    }

    /**
     * This method returns a <strong>read-only</strong> {@link Map}
     * representation of every {@link ChunkPosition} and its corresponding
     * {@link Set} of ticking {@link Location Locations}.
     *
     * This does include any {@link Location} from an unloaded {@link Chunk} too!
     *
     * @return A {@link Map} representation of all ticking {@link TickLocation Locations}
     */
    @Nonnull
    public Map<ChunkPosition, Set<TickLocation>> getTickLocations() {
        return Collections.unmodifiableMap(tickingLocations);
    }

    /**
     * This method returns a <strong>read-only</strong> {@link Set}
     * of all ticking {@link Location Locations} in a given {@link Chunk}.
     * The {@link Chunk} does not have to be loaded.
     * If no {@link Location} is present, the returned {@link Set} will be empty.
     *
     * @param chunk
     *            The {@link Chunk}
     *
     * @return A {@link Set} of all ticking {@link Location Locations}
     */
    @Nonnull
    public Set<Location> getLocations(@Nonnull Chunk chunk) {
        Validate.notNull(chunk, "The Chunk cannot be null!");

        Set<TickLocation> locations = tickingLocations.getOrDefault(new ChunkPosition(chunk), Collections.emptySet());
        return locations.stream().map(TickLocation::getLocation).collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 返回一个给定区块下的 <strong>只读</strong> 的 {@link Map}
     * 代表每个 {@link ChunkPosition} 中有 {@link UniversalBlock} 属性的物品
     * Tick 的 {@link Location 位置}集合.
     *
     * 其中包含的 {@link Location} 可以是已加载或卸载的 {@link Chunk}
     *
     * @param chunk
     *            {@link Chunk}
     *
     * @return 包含所有机器 Tick {@link TickLocation 位置}的只读 {@link Map}
     */
    @Nonnull
    public Set<TickLocation> getTickLocations(@Nonnull Chunk chunk) {
        Validate.notNull(chunk, "The Chunk cannot be null!");

        return tickingLocations.getOrDefault(new ChunkPosition(chunk), Collections.emptySet());
    }

    /**
     * This enables the ticker at the given {@link Location} and adds it to our "queue".
     *
     * @param l
     *            The {@link Location} to activate
     */
    public void enableTicker(@Nonnull Location l) {
        enableTicker(l, null);
    }

    public void enableTicker(@Nonnull Location l, @Nullable UUID uuid) {
        Validate.notNull(l, "Location cannot be null!");

        synchronized (tickingLocations) {
            ChunkPosition chunk = new ChunkPosition(l.getWorld(), l.getBlockX() >> 4, l.getBlockZ() >> 4);
            final var tickPosition = uuid == null
                    ? new TickLocation(new BlockPosition(l))
                    : new TickLocation(new BlockPosition(l), uuid);

            // Look up the already registered chunk first. Repeated addon or
            // chunk-load registrations should not allocate a new concurrent
            // set, duplicate the ticker, or rebuild the whole ticker snapshot.
            Set<TickLocation> locations = tickingLocations.get(chunk);
            if (locations == null) {
                Set<TickLocation> created = ConcurrentHashMap.newKeySet();
                Set<TickLocation> previous = tickingLocations.putIfAbsent(chunk, created);
                locations = previous != null ? previous : created;
            }

            if (locations.add(tickPosition)) {
                tickingLocationsSnapshotDirty = true;
            }
        }
    }

    /**
     * This method disables the ticker at the given {@link Location} and removes it from our internal
     * "queue".
     *
     * @param l
     *            The {@link Location} to remove
     */
    public void disableTicker(@Nonnull Location l) {
        Validate.notNull(l, "Location cannot be null!");

        BlockPosition position = new BlockPosition(l);
        clearTickerRuntimeState(position);

        synchronized (tickingLocations) {
            ChunkPosition chunk = new ChunkPosition(l.getWorld(), l.getBlockX() >> 4, l.getBlockZ() >> 4);
            Set<TickLocation> locations = tickingLocations.get(chunk);

            if (locations != null) {
                // Identify registered machines by integer block position.
                // A different block-center offset, yaw or pitch must not
                // leave a ghost ticker or force pointless snapshot work.
                boolean changed = locations.removeIf(tk -> position.equals(tk.getPosition()));
                if (locations.isEmpty() && tickingLocations.remove(chunk, locations)) {
                    chunkTickerBudgetSnapshots.remove(chunk);
                    changed = true;
                }
                if (changed) {
                    tickingLocationsSnapshotDirty = true;
                }
            }
        }
    }

    /**
     * This method disables the ticker at the given {@link UUID} and removes it from our internal
     * "queue".
     *
     * DO NOT USE THIS until you cannot disable by location,
     * or enjoy extremely slow.
     *
     * @param uuid
     *            The {@link UUID} to remove
     */
    public void disableTicker(@Nonnull UUID uuid) {
        Validate.notNull(uuid, "Universal Data ID cannot be null!");

        synchronized (tickingLocations) {
            Set<ChunkPosition> emptyChunks = new HashSet<>();
            boolean changed = false;
            for (Map.Entry<ChunkPosition, Set<TickLocation>> entry : tickingLocations.entrySet()) {
                Set<TickLocation> locations = entry.getValue();
                changed |= locations.removeIf(tk -> {
                    if (!uuid.equals(tk.getUuid())) {
                        return false;
                    }

                    clearTickerRuntimeState(tk.getPosition());
                    return true;
                });

                if (locations.isEmpty()) {
                    emptyChunks.add(entry.getKey());
                }
            }
            for (ChunkPosition emptyChunk : emptyChunks) {
                if (tickingLocations.remove(emptyChunk) != null) {
                    chunkTickerBudgetSnapshots.remove(emptyChunk);
                    changed = true;
                }
            }
            // An unknown UUID must not rebuild a 13,000-machine global
            // snapshot or reset runtime fairness windows.
            if (changed) {
                tickingLocationsSnapshotDirty = true;
            }
        }
    }

    /**
     * Marks a machine inventory as viewed or unviewed.
     *
     * @param location
     *            The machine location
     * @param viewed
     *            Whether at least one player is viewing it
     */
    public void setInventoryViewed(@Nonnull Location location, boolean viewed) {
        Validate.notNull(location, "Location cannot be null!");

        BlockPosition position = new BlockPosition(location);
        if (viewed) {
            viewedInventories.add(position);
        } else {
            viewedInventories.remove(position);
        }
    }

    /**
     * Returns whether the machine inventory at this location is currently open.
     * This is a cheap concurrent-set lookup and does not load block data.
     */
    public boolean isInventoryViewed(@Nonnull Location location) {
        Validate.notNull(location, "Location cannot be null!");
        return isInventoryViewed(new BlockPosition(location));
    }
}
