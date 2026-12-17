package io.github.thebusybiscuit.slimefun4.core.services.stability;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.function.BooleanSupplier;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;

/** Session-only. No offline NBT, chunk tickets, polling of players or forced database reads. */
final class UpdateCatchup {
    private final ResourcePackDoctorService service;
    private final SlimefunScheduler scheduler;
    final ResourcePackModelExecutor executor;
    final ItemDoctorReport players = new ItemDoctorReport(true);
    private final ItemDoctorReport storage = new ItemDoctorReport(true);
    private final NumericLiveJournal journal = new NumericLiveJournal();
    private final NumericPlayerVisits visits;
    private final ArrayBlockingQueue<Runnable> queue = new ArrayBlockingQueue<>(128);
    private final ArrayBlockingQueue<Player> joins = new ArrayBlockingQueue<>(64);
    private final BooleanSupplier overloaded;
    private volatile boolean paused;
    private TaskHandle clock;
    private volatile boolean closed;

    UpdateCatchup(
            ResourcePackDoctorService service,
            SlimefunScheduler scheduler,
            ResourcePackModelExecutor executor,
            BooleanSupplier overloaded) {
        this.overloaded = overloaded;
        this.service = service;
        this.scheduler = scheduler;
        this.executor = executor;
        visits = new NumericPlayerVisits(service, journal);
    }

    boolean start() {
        clock = scheduler.runAtFixedRate(this::tick, 1L, 1L);
        return !clock.isCancelled();
    }

    void close() {
        closed = true;
        if (clock != null) clock.cancel();
        queue.clear();
        joins.clear();
    }

    private boolean active() {
        return !closed && service.deferredExecutor() == executor;
    }

    String status() {
        return (paused ? "Catch-up paused for tick load" : "Catch-up") + " | player stacks updated "
                + players.getItemModelRepairs() + " | storage stacks updated "
                + storage.getItemModelRepairs()
                + " | queued " + (joins.size() + queue.size()) + " | deferred "
                + (players.getItemModelReadinessDeferrals() + storage.getItemModelReadinessDeferrals())
                + " | managed " + storage.getItemModelManagedOwnerDeferrals() + " | unresolved "
                + storage.getItemModelUnresolvedOwnerDeferrals()
                + " | failures " + (players.getFailures() + storage.getFailures());
    }

    void join(Player player) {
        if (active() && !joins.offer(player)) players.itemModelReadinessDeferred("join queue full");
    }

    private void offer(Runnable work) {
        if (active() && !queue.offer(work)) storage.itemModelReadinessDeferred("storage queue full");
    }

    // Global dispatcher never inspects inventory or block state. Fair one-tick slices go to owners.
    private void tick() {
        if (!active()) return;
        try {
            if (joins.isEmpty() && queue.isEmpty()) {
                paused = false;
                return;
            }
            paused = overloaded.getAsBoolean();
            if (paused) return;
            var player = joins.poll();
            if (player != null
                    && scheduler
                            .runForLater(
                                    player,
                                    () -> {
                                        if (active()
                                                && DoctorOpenedInventoryAccess.isPlayerAvailable(player, scheduler))
                                            visits.inspect(scheduler, executor, player, true, null);
                                    },
                                    () -> players.itemModelReadinessDeferred("join retired"),
                                    1L)
                            .isCancelled()) players.itemModelReadinessDeferred("join cancelled");
            var work = queue.poll();
            if (work != null) work.run();
        } catch (RuntimeException | LinkageError failure) {
            storage.failure();
        }
    }

    private boolean loaded(Location loc) {
        return active()
                && loc.getWorld() != null
                && scheduler.isOwnedByCurrentRegion(loc)
                && loc.getWorld().isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
    }

    private void at(Location loc, Runnable work) {
        offer(() -> {
            if (scheduler
                    .runAtLater(
                            loc,
                            () -> {
                                try {
                                    if (loaded(loc)) work.run();
                                    else storage.itemModelReadinessDeferred("storage unloaded");
                                } catch (RuntimeException | LinkageError failure) {
                                    storage.failure();
                                }
                            },
                            1L)
                    .isCancelled()) storage.itemModelReadinessDeferred("storage owner retired");
        });
    }

    void chunk(Chunk chunk) {
        var anchor = new Location(chunk.getWorld(), chunk.getX() << 4, 0, chunk.getZ() << 4);
        at(anchor, () -> {
            if (chunk.isLoaded()) tiles(anchor, chunk.getTileEntities(false), 0);
        });
    }

    private void tiles(Location anchor, BlockState[] states, int index) {
        for (int count = 0; count < 4 && index < states.length; count++) {
            var state = states[index++];
            if (state instanceof Container) {
                tile(state.getLocation());
                break;
            }
        }
        int next = index;
        if (next < states.length) at(anchor, () -> tiles(anchor, states, next));
    }

    void tile(Location loc) {
        at(loc, () -> {
            var state = loc.getBlock().getState(false);
            if (!(state instanceof Container)) return;
            var inventory = DoctorPhysicalInventoryAccess.getInventory(state);
            if (inventory != null) physical(loc, inventory, 0);
        });
    }

    private void physical(Location loc, Inventory inventory, int first) {
        BooleanSupplier guard = () -> loaded(loc);
        var batch = executor.beginPhysicalJournal();
        int next = executor.inspectPhysicalSlice(inventory, loc, storage, first, guard, System::nanoTime, batch);
        Runnable resume = () -> {
            if (next > 0) at(loc, () -> physical(loc, inventory, next));
        };
        if (batch.isEmpty()) resume.run();
        else journal.submit(scheduler, executor, service, inventory, loc, storage, guard, batch.seal(), null, resume);
    }

    void menu(SlimefunBlockData data) {
        var loc = data.getLocation();
        at(loc, () -> {
            var menu = data.getBlockMenu();
            if (menu == null) return;
            var backing = menu.doctorBackingGeneration();
            menuSlice(loc, new MenuVisit(data, menu, menu.toInventory(), backing), 0);
        });
    }

    // A continuation owns the original menu. A new menu must start at slot zero
    // on a fresh visit, even if it reuses the same Bukkit inventory.
    private record MenuVisit(SlimefunBlockData data, BlockMenu menu, Inventory inventory, Object backing) {
        boolean current() {
            return data.getBlockMenu() == menu
                    && !menu.locked()
                    && menu.toInventory() == inventory
                    && menu.doctorBackingGeneration() == backing;
        }
    }

    private void menuSlice(Location loc, MenuVisit visit, int first) {
        var controller = io.github.thebusybiscuit.slimefun4.implementation.Slimefun.getDatabaseManager()
                .getBlockDataController();
        var data = visit.data();
        var menu = visit.menu();
        var inventory = visit.inventory();
        if (!controller.isCurrentDoctorInventoryOwner(data) || !visit.current()) {
            storage.itemModelReadinessDeferred("catch-up menu changed");
            return;
        }
        String identity = "BLOCK_INVENTORY:" + data.getKey();
        long revision = menu.captureChangeSequence();
        // The owner policy can invoke provider callbacks. A reset or a tracked
        // transfer during the backup must invalidate even a matching slot image.
        BooleanSupplier owner = ResourcePackModelExecutor.latchOwner(() -> loaded(loc)
                && controller.isCurrentDoctorInventoryOwner(data)
                && visit.current()
                && menu.captureChangeSequence() == revision
                && NumericRefreshInventoryOwners.allowsInventory(inventory, identity, storage)
                && loaded(loc)
                && controller.isCurrentDoctorInventoryOwner(data)
                && visit.current()
                && menu.captureChangeSequence() == revision);
        var slots = new NumericSlots.Storage(inventory, identity + ":");
        var batch = executor.beginPhysicalJournal();
        int next = executor.inspectSlotSlice(slots, storage, first, owner, System::nanoTime, System.nanoTime(), batch);
        Runnable resume = () -> {
            if (next > 0) at(loc, () -> menuSlice(loc, visit, next));
        };
        if (batch.isEmpty()) {
            resume.run();
            return;
        }
        journal.submit(
                scheduler,
                executor,
                service,
                loc,
                storage,
                batch.seal(),
                null,
                receipt -> {
                    if (!owner.getAsBoolean()) {
                        storage.itemModelReadinessDeferred("catch-up menu changed during backup");
                        return false;
                    }
                    var pending = NumericInventorySave.inspect(
                            storage,
                            staged -> {
                                executor.publishSlots(slots, staged, owner, receipt);
                                return staged.getItemModelRepairs() > 0;
                            },
                            owner,
                            () -> controller.saveCurrentBlockInventoryAsync(data, menu, inventory, visit.backing()));
                    if (pending == null) return owner.getAsBoolean();
                    pending.whenComplete((ok, failure) -> {
                        if (failure != null) storage.failure();
                        else resume.run();
                    });
                    return false;
                },
                resume,
                () -> {});
    }
}
