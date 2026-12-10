package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import java.io.IOException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import org.bukkit.Location;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.Inventory;

/** Back pressure for upgrade-only events. A busy disk must not create an unbounded queue of chunk or player visits. */
final class NumericLiveJournal {
    private final Semaphore available = new Semaphore(4);

    void submit(
            SlimefunScheduler scheduler,
            ResourcePackModelExecutor expected,
            ResourcePackDoctorService service,
            Inventory inventory,
            Location location,
            ItemDoctorReport report,
            BooleanSupplier authorized,
            NumericPhysicalJournal.Pending pending,
            @Nullable HumanEntity viewer,
            Runnable continuation) {
        submit(
                scheduler,
                expected,
                service,
                location,
                report,
                pending,
                viewer,
                receipt -> expected.publishPhysical(inventory, location, report, authorized, receipt),
                continuation,
                () -> {});
    }

    void submit(
            SlimefunScheduler scheduler,
            ResourcePackModelExecutor expected,
            ResourcePackDoctorService service,
            @Nullable Location location,
            ItemDoctorReport report,
            NumericPhysicalJournal.Pending pending,
            @Nullable HumanEntity viewer,
            Predicate<NumericPhysicalJournal.Receipt> apply,
            Runnable continuation,
            Runnable abandon) {
        if (service.deferredExecutor() != expected) {
            abandon.run();
            return;
        }
        if (!available.tryAcquire()) {
            report.itemModelReadinessDeferred("live inventory backup busy");
            abandon.run();
            return;
        }

        // The scheduler can reject, retire an entity or deliver a task before returning its handle.
        // Count the whole handoff against the limit until publication or definitive cancellation.
        AtomicBoolean started = new AtomicBoolean();
        AtomicBoolean finished = new AtomicBoolean();
        Runnable retire = () -> {
            if (finished.compareAndSet(false, true)) {
                available.release();
                report.itemModelReadinessDeferred("live inventory upgrade retired");
                abandon.run();
            }
        };
        Runnable fail = () -> {
            if (finished.compareAndSet(false, true)) {
                available.release();
                report.failure();
                abandon.run();
            }
        };
        Runnable write = () -> {
            if (!started.compareAndSet(false, true)) return;
            if (service.deferredExecutor() != expected) {
                retire.run();
                return;
            }
            try {
                var receipt = pending.force();
                if (service.deferredExecutor() != expected) {
                    retire.run();
                    return;
                }
                Runnable publish = () -> {
                    if (!finished.compareAndSet(false, true)) return;
                    try {
                        // Never call a Bukkit ownership or view predicate on the disk worker.
                        if (service.deferredExecutor() == expected && apply.test(receipt)) {
                            continuation.run();
                        } else {
                            abandon.run();
                        }
                    } catch (RuntimeException | LinkageError failure) {
                        report.failure();
                        abandon.run();
                    } finally {
                        available.release();
                    }
                };
                var handle = viewer == null
                        ? scheduler.runAtLater(java.util.Objects.requireNonNull(location), publish, 1L)
                        : scheduler.runForLater(viewer, publish, retire, 1L);
                if (handle.isCancelled()) retire.run();
            } catch (IOException | RuntimeException | LinkageError failure) {
                fail.run();
            }
        };
        try {
            if (scheduler.runAsync(write).isCancelled() && started.compareAndSet(false, true)) retire.run();
        } catch (RuntimeException | LinkageError failure) {
            if (started.compareAndSet(false, true)) fail.run();
        }
    }
}
