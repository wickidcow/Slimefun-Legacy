package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;

/** Live player visits are finite. They never poll or schedule work outside the authorized window. */
final class NumericPlayerVisits {
    private enum Part {
        INVENTORY,
        ENDER,
        CURSOR
    }

    private record Key(UUID uuid, Part part) {}

    private final ConcurrentHashMap<Key, Visit> visits = new ConcurrentHashMap<>();
    private final ResourcePackDoctorService service;
    private final NumericLiveJournal journal;

    NumericPlayerVisits(ResourcePackDoctorService service, NumericLiveJournal journal) {
        this.service = service;
        this.journal = journal;
    }

    private BooleanSupplier playerGuard(
            SlimefunScheduler scheduler,
            ResourcePackModelExecutor expected,
            Player player,
            ItemDoctorReport report,
            BooleanSupplier backing) {
        return () -> {
            if (service.deferredExecutor() == expected
                    && DoctorOpenedInventoryAccess.isPlayerAvailable(player, scheduler)
                    && backing.getAsBoolean()) return true;
            report.itemModelReadinessDeferred("player inventory changed or retired");
            return false;
        };
    }

    void inspect(
            SlimefunScheduler scheduler,
            ResourcePackModelExecutor expected,
            Player player,
            boolean includeEnder,
            @Nullable InventoryView view) {
        if (service.deferredExecutor() != expected || !DoctorOpenedInventoryAccess.isPlayerAvailable(player, scheduler))
            return;
        var report = service.numericPlayerReport();
        String prefix = "player:" + player.getUniqueId() + ":";
        if (view != null) {
            if (player.getOpenInventory() != view) return;
            start(
                    scheduler,
                    expected,
                    player,
                    Part.CURSOR,
                    view,
                    new NumericSlots.Cursor(player, prefix + "cursor"),
                    report,
                    playerGuard(scheduler, expected, player, report, () -> player.getOpenInventory() == view));
        }
        if (service.deferredExecutor() != expected || !DoctorOpenedInventoryAccess.isPlayerAvailable(player, scheduler))
            return;
        var inventory = player.getInventory();
        start(
                scheduler,
                expected,
                player,
                Part.INVENTORY,
                null,
                new NumericSlots.Storage(inventory, prefix + "inventory:"),
                report,
                playerGuard(
                        scheduler,
                        expected,
                        player,
                        report,
                        () -> inventory.equals(player.getInventory()) && inventory.getHolder() == player));
        if (includeEnder
                && service.deferredExecutor() == expected
                && DoctorOpenedInventoryAccess.isPlayerAvailable(player, scheduler)) {
            var ender = player.getEnderChest();
            start(
                    scheduler,
                    expected,
                    player,
                    Part.ENDER,
                    null,
                    new NumericSlots.Storage(ender, prefix + "ender-chest:"),
                    report,
                    playerGuard(
                            scheduler,
                            expected,
                            player,
                            report,
                            () -> ender.equals(player.getEnderChest()) && ender.getHolder() == player));
        }
    }

    void opened(
            SlimefunScheduler scheduler,
            ResourcePackModelExecutor expected,
            Player player,
            Inventory inventory,
            InventoryView view,
            ItemDoctorReport report,
            BooleanSupplier authorized) {
        if (!authorized.getAsBoolean()) return;
        Part part;
        if (inventory.equals(player.getEnderChest())) part = Part.ENDER;
        else if (inventory.equals(player.getInventory())) part = Part.INVENTORY;
        else {
            report.itemModelOwnerDeferred(false);
            return;
        }
        start(
                scheduler,
                expected,
                player,
                part,
                view,
                new NumericSlots.Storage(inventory, expected.inventoryIdentity(inventory) + ":"),
                report,
                authorized);
    }

    private void start(
            SlimefunScheduler scheduler,
            ResourcePackModelExecutor expected,
            Player player,
            Part part,
            @Nullable InventoryView view,
            NumericSlots slots,
            ItemDoctorReport report,
            BooleanSupplier backing) {
        var key = new Key(player.getUniqueId(), part);
        var next = new Visit(scheduler, expected, player, key, view, slots, report, backing);
        // Combine overlapping opens and chunk callbacks. A reconnect or a fresh live command
        // creates a new visit, and an old retirement must never remove its replacement.
        if (visits.compute(key, (ignored, current) -> {
                    if (service.deferredExecutor() != expected) return current;
                    // A direct join visit outlives any particular view. Never let a pending
                    // visit from a closed view suppress a new view or a full join visit.
                    return current != null
                                    && current.expected == expected
                                    && current.player == player
                                    && (current.view == null || current.view == view)
                            ? current
                            : next;
                })
                == next) next.inspect(0);
    }

    private final class Visit {
        private final SlimefunScheduler scheduler;
        private final ResourcePackModelExecutor expected;
        private final Player player;
        private final Key key;

        @Nullable private final InventoryView view;

        private final NumericSlots slots;
        private final ItemDoctorReport report;
        private final BooleanSupplier backing;

        private Visit(
                SlimefunScheduler scheduler,
                ResourcePackModelExecutor expected,
                Player player,
                Key key,
                @Nullable InventoryView view,
                NumericSlots slots,
                ItemDoctorReport report,
                BooleanSupplier backing) {
            this.scheduler = scheduler;
            this.expected = expected;
            this.player = player;
            this.key = key;
            this.view = view;
            this.slots = slots;
            this.report = report;
            this.backing = backing;
        }

        private void finish() {
            visits.remove(key, this);
        }

        private void retire() {
            if (visits.remove(key, this)) report.itemModelReadinessDeferred("player inventory visit retired");
        }

        // This predicate runs only on the entity owner. The first failed check retires the entire visit.
        private boolean active() {
            if (visits.get(key) != this) return false;
            if (backing.getAsBoolean()) return true;
            finish();
            return false;
        }

        private void inspect(int first) {
            try {
                if (!active()) return;
                var batch = expected.beginPhysicalJournal();
                int next = expected.inspectSlotSlice(
                        slots, report, first, this::active, System::nanoTime, System.nanoTime(), batch);
                if (batch == null || batch.isEmpty()) {
                    resume(next);
                } else {
                    journal.submit(
                            scheduler,
                            expected,
                            service,
                            null,
                            report,
                            batch.seal(),
                            player,
                            receipt -> expected.publishSlots(slots, report, this::active, receipt),
                            () -> resume(next),
                            this::finish);
                }
            } catch (RuntimeException | LinkageError failure) {
                finish();
                report.failure();
            }
        }

        private void resume(int next) {
            if (next < 0 || !active()) {
                finish();
                return;
            }
            if (scheduler
                    .runForLater(player, () -> inspect(next), this::retire, 1L)
                    .isCancelled()) retire();
        }
    }
}
