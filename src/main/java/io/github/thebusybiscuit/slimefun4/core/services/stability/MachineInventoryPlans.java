package io.github.thebusybiscuit.slimefun4.core.services.stability;

import java.util.Optional;
import java.util.function.ToLongFunction;

/** Only the handoff is synchronized. No controller work or inventory scans run under this lock. */
final class MachineInventoryPlans<P> {
    private final ToLongFunction<P> expiry;
    private long generation;
    private boolean scanning;
    private P current;

    MachineInventoryPlans(ToLongFunction<P> expiry) {
        this.expiry = expiry;
    }

    synchronized long beginScan() {
        current = null;
        scanning = true;
        return ++generation;
    }

    synchronized boolean publish(long scan, P plan) {
        if (!scanning || scan != generation) return false;
        scanning = false;
        current = plan;
        return true;
    }

    synchronized void invalidate() {
        scanning = false;
        current = null;
    }

    synchronized Optional<P> active() {
        if (current != null && System.currentTimeMillis() >= expiry.applyAsLong(current)) current = null;
        return Optional.ofNullable(current);
    }

    synchronized boolean consume(P plan) {
        if (current == null || current != plan) return false;
        current = null;
        return System.currentTimeMillis() < expiry.applyAsLong(plan);
    }
}
