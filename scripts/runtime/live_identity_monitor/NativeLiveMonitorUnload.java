package io.github.wickidcow.validation;

import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Observation;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Source;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.SourceStats;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** A real unload/load of one remote disposable item chunk while both client regions remain active. */
final class NativeLiveMonitorUnload implements Listener {
    private static final int CHUNK = 64;
    private final JavaPlugin plugin;
    private final World world;
    private final ItemStack stock;
    private final LiveItemIdentityMonitor monitor;
    private final CompletableFuture<Map<String, Object>> done = new CompletableFuture<>();
    private final Location point;
    private io.papermc.paper.threadedregions.scheduler.ScheduledTask timeout;
    private volatile String phase = "prepare";
    private volatile boolean unloaded;
    private volatile boolean reloaded;
    private volatile Boolean unloadRequest;
    private volatile SourceStats observationStats;
    private UUID itemId;
    private byte[] before;
    private long playerPasses;
    private int absentTicks;

    private NativeLiveMonitorUnload(JavaPlugin plugin, World world, ItemStack stock, LiveItemIdentityMonitor monitor) {
        this.plugin = plugin;
        this.world = world;
        this.stock = stock;
        this.monitor = monitor;
        point = new Location(world, (CHUNK << 4) + 4.5, 100, (CHUNK << 4) + 4.5);
    }

    static CompletableFuture<Map<String, Object>> exercise(
            JavaPlugin plugin, World world, ItemStack stock, LiveItemIdentityMonitor monitor) {
        var fixture = new NativeLiveMonitorUnload(plugin, world, stock, monitor);
        Bukkit.getPluginManager().registerEvents(fixture, plugin);
        fixture.timeout = Bukkit.getGlobalRegionScheduler().runDelayed(plugin,
                ignored -> fixture.fail(new IllegalStateException("Real unload/load timed out: " + fixture.phase
                        + "; unload request=" + fixture.unloadRequest)), 1200);
        world.getChunkAtAsync(CHUNK, CHUNK, true).whenComplete((chunk, failure) -> {
            if (failure != null) fixture.fail(failure);
            else fixture.owned(() -> fixture.seed(chunk));
        });
        return fixture.done;
    }

    private void seed(Chunk chunk) {
        requireOwner();
        chunk.addPluginChunkTicket(plugin);
        Item item = world.dropItem(point, stock, entity -> {
            entity.setGravity(false);
            entity.setVelocity(new org.bukkit.util.Vector());
            entity.setPickupDelay(Integer.MAX_VALUE);
            entity.setUnlimitedLifetime(true);
        });
        itemId = item.getUniqueId();
        before = stock.serializeAsBytes();
        phase = "observe";
        awaitObservation(0);
    }

    private void awaitObservation(int attempts) {
        if (done.isDone()) return;
        Bukkit.getGlobalRegionScheduler().runDelayed(plugin, ignored -> {
            try {
                var stats = monitor.sourceSnapshot().sources().get(Source.DROPPED_ITEM);
                check(stats != null, "Dropped-item source was not enabled");
                if (stats.completedPasses() < 1) {
                    check(attempts < 200, "Remote native item was never observed");
                    awaitObservation(attempts + 1);
                    return;
                }
                check(stats.observations().getOrDefault(Observation.OTHER_DIFFERENCE, 0L) >= 1,
                        "Remote typed item classification missing: " + stats.observations());
                check(stats.observations().getOrDefault(Observation.UNAVAILABLE, 0L) == 0,
                        "Remote typed item comparison unavailable");
                check(stats.schedulingFailures() == 0 && stats.capacityRejections() == 0,
                        "Remote typed item source was rejected or omitted");
                observationStats = stats;
                owned(() -> {
                    Item item = loadedItem();
                    check(Arrays.equals(before, item.getItemStack().serializeAsBytes()), "Pre-unload item changed");
                    phase = "waiting-unload";
                    Chunk chunk = world.getChunkAt(CHUNK, CHUNK);
                    chunk.removePluginChunkTicket(plugin);
                    // This is the real native unload API. No synthetic event is dispatched.
                    unloadRequest = world.unloadChunk(CHUNK, CHUNK, true);
                });
            } catch (Throwable failure) { fail(failure); }
        }, 2);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void beforeUnload(ChunkUnloadEvent event) {
        if (!matches(event.getChunk()) || !phase.equals("waiting-unload") || done.isDone()) return;
        try {
            requireOwner();
            // Native engines may retire entity schedulers before this chunk callback.
            // The pre-request snapshot and post-load bytes establish conservation without
            // querying a retired entity from the unload notification.
            check(before != null && itemId != null, "Pre-unload native item snapshot missing");
            phase = "unloading";
        } catch (Throwable failure) { fail(failure); }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void afterUnload(ChunkUnloadEvent event) {
        if (!matches(event.getChunk()) || !phase.equals("unloading") || done.isDone()) return;
        try {
            requireOwner();
            unloaded = true;
            phase = "unloaded";
            playerPasses = monitor.snapshot().completedPlayerPasses();
            waitAbsent(0);
        } catch (Throwable failure) { fail(failure); }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void afterLoad(ChunkLoadEvent event) {
        if (!matches(event.getChunk()) || !phase.equals("reloading") || !unloaded || done.isDone()) return;
        try {
            requireOwner();
            check(!reloaded, "Duplicate native load callback");
            reloaded = true;
        } catch (Throwable failure) { fail(failure); }
    }

    private void waitAbsent(int attempts) {
        Bukkit.getGlobalRegionScheduler().runDelayed(plugin, ignored -> {
            if (done.isDone()) return;
            try {
                // On the exact pinned native runtimes this snapshots the concurrent loaded-chunk map.
                // Never call getChunkAt/isChunkLoaded or inspect items from this global callback.
                boolean loaded = Arrays.stream(world.getLoadedChunks()).anyMatch(this::matches);
                if (loaded) {
                    check(absentTicks == 0, "Monitoring reloaded a chunk during the observation interval");
                    check(attempts < 200, "Unload event did not remove native chunk");
                    waitAbsent(attempts + 1);
                    return;
                }
                absentTicks += 2;
                if (absentTicks < 60) {
                    waitAbsent(attempts + 1);
                    return;
                }
                check(monitor.snapshot().completedPlayerPasses() > playerPasses,
                        "Unloaded source stalled the remaining player work");
                phase = "reloading";
                world.getChunkAtAsync(CHUNK, CHUNK, true).whenComplete((chunk, failure) -> {
                    if (failure != null) fail(failure);
                    else owned(() -> {
                        chunk.addPluginChunkTicket(plugin);
                        verifyReload(0);
                    });
                });
            } catch (Throwable failure) { fail(failure); }
        }, 2);
    }

    private void verifyReload(int attempts) {
        requireOwner();
        Item item = findItem();
        if (!reloaded || item == null || !item.isValid()) {
            check(attempts < 80, "Native item did not return after real load");
            Bukkit.getRegionScheduler().runDelayed(plugin, point, ignored -> {
                try { verifyReload(attempts + 1); }
                catch (Throwable failure) { fail(failure); }
            }, 2);
            return;
        }
        check(Bukkit.isOwnedByCurrentRegion(item), "Reloaded item has foreign owner");
        check(Arrays.equals(before, item.getItemStack().serializeAsBytes()), "Saved drop bytes changed on unload/load");
        item.remove();
        world.getChunkAt(CHUNK, CHUNK).removePluginChunkTicket(plugin);
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("source", Source.DROPPED_ITEM.name());
        receipt.put("stats", observationStats);
        receipt.put("unload_event", unloaded);
        receipt.put("load_event", reloaded);
        receipt.put("unload_request_result", unloadRequest);
        receipt.put("absent_ticks", absentTicks);
        receipt.put("other_player_work_progressed", monitor.snapshot().completedPlayerPasses() > playerPasses);
        receipt.put("native_bytes_preserved", true);
        receipt.put("scope", "one real remote dropped-item chunk; orderly unload and explicit reload");
        phase = "complete";
        timeout.cancel();
        HandlerList.unregisterAll(this);
        done.complete(receipt);
    }

    private Item loadedItem() {
        Item item = findItem();
        check(item != null && Bukkit.isOwnedByCurrentRegion(item) && item.isValid(), "Native item unavailable");
        return item;
    }

    private Item findItem() {
        requireOwner();
        check(world.isChunkLoaded(CHUNK, CHUNK), "Fixture must not synchronously load its chunk");
        for (var entity : world.getChunkAt(CHUNK, CHUNK).getEntities()) {
            if (entity instanceof Item item && item.getUniqueId().equals(itemId)) return item;
        }
        return null;
    }

    private void owned(Runnable action) {
        Bukkit.getRegionScheduler().run(plugin, point, ignored -> {
            if (done.isDone()) return;
            try { requireOwner(); action.run(); }
            catch (Throwable failure) { fail(failure); }
        });
    }

    private void requireOwner() { check(Bukkit.isOwnedByCurrentRegion(point), "Unload fixture owner mismatch"); }
    private boolean matches(Chunk chunk) { return chunk.getWorld().equals(world) && chunk.getX() == CHUNK && chunk.getZ() == CHUNK; }
    private static void check(boolean condition, String message) { NativeLiveIdentityMonitorProbe.require(condition, message); }

    private void fail(Throwable failure) {
        if (timeout != null) timeout.cancel();
        HandlerList.unregisterAll(this);
        done.completeExceptionally(failure);
    }
}
