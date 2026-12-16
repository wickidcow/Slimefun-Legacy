package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class TestDoctorOwnedTask {
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicInteger visits = new AtomicInteger();
    private final Scheduler scheduler = new Scheduler();

    @Test
    void retiredEntityCannotDeliverLateInventoryWork() {
        DoctorOwnedTask.dispatch(pending, visits::incrementAndGet, scheduler);
        Assertions.assertEquals(1, pending.get());
        scheduler.retire.run();
        scheduler.retire.run();
        scheduler.work.run();
        Assertions.assertEquals(0, visits.get());
        Assertions.assertEquals(0, pending.get());
    }

    @Test
    void cancelledOrRejectedSubmissionRevokesCapturedCallback() {
        scheduler.cancel();
        DoctorOwnedTask.dispatch(pending, visits::incrementAndGet, scheduler);
        scheduler.work.run();
        Assertions.assertEquals(0, pending.get());
        Assertions.assertThrows(
                RejectedExecutionException.class,
                () -> DoctorOwnedTask.dispatch(pending, visits::incrementAndGet, (work, retire) -> {
                    scheduler.apply(work, retire);
                    throw new RejectedExecutionException();
                }));
        scheduler.work.run();
        scheduler.retire.run();
        Assertions.assertEquals(0, visits.get());
        Assertions.assertEquals(0, pending.get());
    }

    @Test
    void runningOwnerKeepsReservationUntilJournalHandoff() {
        var journal = new Scheduler();
        DoctorOwnedTask.dispatch(
                pending,
                () -> {
                    visits.incrementAndGet();
                    scheduler.retire.run();
                    Assertions.assertEquals(1, pending.get());
                    DoctorOwnedTask.dispatch(pending, visits::incrementAndGet, journal);
                    Assertions.assertEquals(2, pending.get());
                },
                scheduler);
        scheduler.work.run();
        scheduler.work.run();
        Assertions.assertEquals(1, visits.get());
        Assertions.assertEquals(1, pending.get());
        journal.work.run();
        Assertions.assertEquals(2, visits.get());
        Assertions.assertEquals(0, pending.get());
    }

    @Test
    void inlineDeliveryBeforeCancelledHandleReleasesOnlyItsOwnReservation() {
        pending.set(1);
        DoctorOwnedTask.dispatch(pending, visits::incrementAndGet, (work, retire) -> {
            work.run();
            retire.run();
            scheduler.cancel();
            return scheduler;
        });
        Assertions.assertEquals(1, visits.get());
        Assertions.assertEquals(1, pending.get());
    }

    @Test
    void exceptionalWorkReleasesExactlyOnce() {
        DoctorOwnedTask.dispatch(
                pending,
                () -> {
                    visits.incrementAndGet();
                    throw new IllegalStateException();
                },
                scheduler);
        Assertions.assertThrows(IllegalStateException.class, scheduler.work::run);
        scheduler.work.run();
        scheduler.retire.run();
        Assertions.assertEquals(1, visits.get());
        Assertions.assertEquals(0, pending.get());
    }

    private static final class Scheduler implements BiFunction<Runnable, Runnable, TaskHandle>, TaskHandle {
        private Runnable work;
        private Runnable retire;
        private boolean cancelled;

        @Override
        public TaskHandle apply(Runnable work, Runnable retire) {
            this.work = work;
            this.retire = retire;
            return this;
        }

        @Override
        public void cancel() {
            cancelled = true;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }
    }
}
