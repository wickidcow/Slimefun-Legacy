package io.github.wickidcow.validation;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Bounded owner callbacks with an explicit completion/disable linearization point. */
final class IdentityProbeRunner {
    enum State {
        NEW,
        RUNNING,
        FINALIZING,
        COMMITTED,
        SUCCEEDED,
        FAILED,
        CANCELLED
    }

    @FunctionalInterface
    interface Cancellation {
        void cancel();
    }

    @FunctionalInterface
    interface Scheduler {
        Cancellation schedule(long delayTicks, Runnable callback) throws Exception;
    }

    @FunctionalInterface
    interface OwnerCheck {
        void check() throws Exception;
    }

    interface Completion {
        void prepare(IdentityProbeTiming timing) throws Exception;

        void publish() throws Exception;
    }

    /** A disabled admission gate never waits for an owner callback or a filesystem operation. */
    static final class Admission {
        private final AtomicBoolean enabled = new AtomicBoolean(true);
        private final AtomicReference<IdentityProbeRunner> current = new AtomicReference<>();

        boolean start(IdentityProbeRunner next, long initialDelay) {
            for (; ; ) {
                if (!enabled.get()) {
                    next.cancel("Identity fixture is disabled");
                    return false;
                }
                IdentityProbeRunner previous = current.get();
                if (previous != null && previous.state() != State.SUCCEEDED) {
                    previous.cancel("Overlapping or previously failed identity invocation");
                    next.cancel("Overlapping or previously failed identity invocation");
                    return false;
                }
                if (current.compareAndSet(previous, next)) {
                    if (!enabled.get()) {
                        next.cancel("Identity fixture disabled before scheduling");
                        return false;
                    }
                    next.start(initialDelay);
                    return true;
                }
            }
        }

        boolean isCurrent(IdentityProbeRunner run) {
            return enabled.get() && current.get() == run;
        }

        void disable() {
            enabled.set(false);
            IdentityProbeRunner active = current.get();
            if (active != null) active.cancel("Identity fixture disabled before completion commitment");
        }
    }

    private static final class Ticket {
        final long sequence;
        final long enqueued;
        final boolean finalization;
        final AtomicBoolean claimed = new AtomicBoolean();
        final AtomicBoolean cancelled = new AtomicBoolean();
        final Thread submitter = Thread.currentThread();
        volatile boolean submissionReturned;
        volatile Cancellation handle;

        Ticket(long sequence, long enqueued, boolean finalization) {
            this.sequence = sequence;
            this.enqueued = enqueued;
            this.finalization = finalization;
        }

        void cancel() {
            cancelled.set(true);
            Cancellation task = handle;
            if (task != null) task.cancel();
        }

        void attach(Cancellation task) {
            handle = task;
            if (cancelled.get()) task.cancel();
        }
    }

    private final IdentityProbeWork work;
    private final IdentityProbeTiming timing;
    private final Scheduler scheduler;
    private final OwnerCheck owner;
    private final Completion completion;
    private final Consumer<Throwable> failureSink;
    private final int maximumUnits;
    private final long maximumNanos;
    private final AtomicReference<State> state = new AtomicReference<>(State.NEW);
    private final AtomicReference<Ticket> queued = new AtomicReference<>();
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicBoolean callbackActive = new AtomicBoolean();
    private final AtomicBoolean failureReported = new AtomicBoolean();

    IdentityProbeRunner(
            IdentityProbeWork work,
            IdentityProbeTiming timing,
            Scheduler scheduler,
            OwnerCheck owner,
            Completion completion,
            Consumer<Throwable> failureSink,
            int maximumUnits,
            long maximumNanos) {
        if (maximumUnits < 1 || maximumNanos < 1)
            throw new IllegalArgumentException("Positive identity slice bounds required");
        this.work = Objects.requireNonNull(work);
        this.timing = Objects.requireNonNull(timing);
        this.scheduler = Objects.requireNonNull(scheduler);
        this.owner = Objects.requireNonNull(owner);
        this.completion = Objects.requireNonNull(completion);
        this.failureSink = Objects.requireNonNull(failureSink);
        this.maximumUnits = maximumUnits;
        this.maximumNanos = maximumNanos;
    }

    State state() {
        return state.get();
    }

    void start(long delayTicks) {
        if (delayTicks < 1) throw new IllegalArgumentException("Identity continuation requires a positive tick delay");
        if (!state.compareAndSet(State.NEW, State.RUNNING)) return;
        enqueue(delayTicks, false);
    }

    void cancel(String reason) {
        for (; ; ) {
            State previous = state.get();
            // COMMITTED is after all native work/evidence and the final lifecycle check. Publication still may fail.
            if (previous == State.COMMITTED
                    || previous == State.SUCCEEDED
                    || previous == State.FAILED
                    || previous == State.CANCELLED) return;
            if (state.compareAndSet(previous, State.CANCELLED)) {
                var failure = new IllegalStateException(reason);
                cancelQueued(failure);
                report(failure);
                return;
            }
        }
    }

    private void enqueue(long delay, boolean finalization) {
        State expected = finalization ? State.FINALIZING : State.RUNNING;
        if (state.get() != expected) return;
        Ticket ticket = new Ticket(sequence.getAndIncrement(), timing.now(), finalization);
        if (!queued.compareAndSet(null, ticket)) {
            fail(new IllegalStateException("More than one pending identity continuation"));
            return;
        }
        try {
            if (state.get() != expected) {
                if (queued.compareAndSet(ticket, null)) ticket.cancel();
                return;
            }
            try {
                ticket.attach(Objects.requireNonNull(scheduler.schedule(delay, () -> callback(ticket))));
            } finally {
                ticket.submissionReturned = true;
            }
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    private void callback(Ticket ticket) {
        long entry = timing.now(); // Capture before native ownership/lifecycle validation.
        if (Thread.currentThread() == ticket.submitter && !ticket.submissionReturned) {
            fail(new IllegalStateException("Identity scheduler invoked a delayed callback reentrantly"));
            return;
        }
        if (!ticket.claimed.compareAndSet(false, true) || !queued.compareAndSet(ticket, null)) return;
        State expected = ticket.finalization ? State.FINALIZING : State.RUNNING;
        if (state.get() != expected) return;
        if (!callbackActive.compareAndSet(false, true)) {
            fail(new IllegalStateException("Overlapping identity callbacks"));
            return;
        }
        boolean complete = false;
        try {
            if (ticket.finalization) finish(ticket, entry);
            else complete = slice(ticket, entry);
        } catch (Throwable failure) {
            fail(failure);
        } finally {
            callbackActive.set(false);
        }
        if (!ticket.finalization && state.get() == State.RUNNING) {
            if (complete) {
                if (state.compareAndSet(State.RUNNING, State.FINALIZING)) enqueue(1L, true);
            } else enqueue(1L, false);
        }
    }

    private boolean slice(Ticket ticket, long entry) throws Exception {
        String initialStage = work.stage();
        int startUnit = timing.unitCount();
        boolean successful = false;
        timing.sliceBegin(ticket.sequence, ticket.enqueued, entry, initialStage, work.itemId());
        try {
            owner.check();
            int count = 0;
            while (state.get() == State.RUNNING && work.hasNext()) {
                String stage = work.stage();
                long start = timing.unitBegin(stage, work.itemId());
                boolean unitSuccessful = false;
                try {
                    work.next(timing);
                    unitSuccessful = true;
                } finally {
                    timing.unitEnd(start, unitSuccessful);
                }
                count++;
                if (state.get() != State.RUNNING
                        || count >= maximumUnits
                        || timing.now() - entry >= maximumNanos
                        || !Objects.equals(stage, work.stage())) break;
            }
            if (state.get() != State.RUNNING) return false;
            owner.check();
            successful = true;
            return !work.hasNext();
        } finally {
            timing.sliceEnd(ticket.sequence, ticket.enqueued, entry, startUnit, initialStage, work.stage(), successful);
        }
    }

    private void finish(Ticket ticket, long entry) throws Exception {
        boolean published = false;
        try {
            timing.finalizationBegin(ticket.enqueued, entry);
            owner.check();
            if (state.get() != State.FINALIZING) return;
            if (work.hasNext()) throw new IllegalStateException("Identity completion has unfinished work");
            completion.prepare(timing);
            if (state.get() != State.FINALIZING) return;
            owner.check();
            // This CAS is the explicit linearization point. Disable before it cancels; later disable is after
            // commitment.
            if (!state.compareAndSet(State.FINALIZING, State.COMMITTED)) return;
            completion.publish();
            published = true;
        } catch (Throwable failure) {
            fail(failure); // A write/move/log failure after commitment still cannot become successful.
        } finally {
            try {
                timing.finalizationEnd(entry, published && state.get() == State.COMMITTED);
            } catch (Throwable diagnosticFailure) {
                fail(diagnosticFailure);
            }
        }
        if (published && state.get() == State.COMMITTED && !state.compareAndSet(State.COMMITTED, State.SUCCEEDED)) {
            fail(new IllegalStateException("Identity publication lost its committed state"));
        }
    }

    private void cancelQueued(Throwable primary) {
        Ticket task = queued.getAndSet(null);
        if (task != null) {
            try {
                task.cancel();
            } catch (Throwable failure) {
                if (primary != failure) primary.addSuppressed(failure);
            }
        }
    }

    private void fail(Throwable failure) {
        for (; ; ) {
            State previous = state.get();
            if (previous == State.FAILED || previous == State.CANCELLED) return;
            if (state.compareAndSet(previous, State.FAILED)) {
                cancelQueued(failure);
                report(failure);
                return;
            }
        }
    }

    private void report(Throwable failure) {
        if (failureReported.compareAndSet(false, true)) {
            try {
                failureSink.accept(failure);
            } catch (Throwable reportingFailure) {
                System.err.println("RESOURCE_PACK_DOCTOR_PROBE_FAIL identity failure reporter threw "
                        + reportingFailure.getClass().getName());
            }
        }
    }
}
