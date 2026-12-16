package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

/** One inventory sweep reservation. Retirement may run inline or on another thread. */
final class DoctorOwnedTask implements Runnable {
    private final AtomicBoolean claimed = new AtomicBoolean();
    private final AtomicInteger pending;
    private final Runnable work;

    private DoctorOwnedTask(AtomicInteger pending, Runnable work) {
        this.pending = pending;
        this.work = work;
    }

    static void dispatch(AtomicInteger pending, Runnable work, BiFunction<Runnable, Runnable, TaskHandle> scheduler) {
        var task = new DoctorOwnedTask(pending, work);
        pending.incrementAndGet();
        boolean accepted = false;
        try {
            accepted = !scheduler.apply(task, task::retire).isCancelled();
        } finally {
            if (!accepted) task.retire();
        }
    }

    private void retire() {
        if (claimed.compareAndSet(false, true)) pending.decrementAndGet();
    }

    @Override
    public void run() {
        // Only the winner can release the reservation. A late retirement must
        // not finish the sweep while this callback is handing off a backup.
        if (!claimed.compareAndSet(false, true)) return;
        try {
            work.run();
        } finally {
            pending.decrementAndGet();
        }
    }
}
