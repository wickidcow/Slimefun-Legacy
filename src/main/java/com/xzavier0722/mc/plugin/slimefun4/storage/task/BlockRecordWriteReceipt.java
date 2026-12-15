package com.xzavier0722.mc.plugin.slimefun4.storage.task;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import javax.annotation.Nullable;

/**
 * Read-only execution observation for one uncompacted block-parent queue entry.
 *
 * <p>A claim means that the queue has selected the entry for execution, not that its database operation committed.
 * A normally returned body also does not establish transaction atomicity or authorize cache/world publication.
 * Only {@link State#NOT_EXECUTED} positively establishes that this entry was retired before the queue claimed it.
 * A claimed body that throws, including one throwing {@link CancellationException}, reports {@link State#FAILED}.
 *
 * <p>Every returned future is a dependent observation. Completing or cancelling it cannot change this receipt's
 * state, settle another observer, or prevent the queue from executing the entry.
 */
public final class BlockRecordWriteReceipt {

    public enum State {
        QUEUED,
        CLAIMED,
        RETURNED,
        FAILED,
        NOT_EXECUTED
    }

    /** The terminal execution classification and the original failure, if any. */
    public record Outcome(State state, @Nullable Throwable failure) {

        public Outcome {
            Objects.requireNonNull(state, "Execution state cannot be null");
            if (state != State.RETURNED && state != State.FAILED && state != State.NOT_EXECUTED) {
                throw new IllegalArgumentException("An execution outcome must be terminal");
            }
            if (state == State.RETURNED) {
                if (failure != null) {
                    throw new IllegalArgumentException("A returned body cannot have a failure");
                }
            } else {
                Objects.requireNonNull(failure, "An unsuccessful execution outcome requires its failure");
            }
        }

        public boolean wasClaimed() {
            return state != State.NOT_EXECUTED;
        }
    }

    private final AtomicReference<State> state = new AtomicReference<>(State.QUEUED);
    private final CompletableFuture<Outcome> outcome = new CompletableFuture<>();

    BlockRecordWriteReceipt() {}

    /**
     * Returns a current state snapshot. Use {@link #outcome()} to await the terminal result; observing a state is not
     * a reservation against subsequent transitions or a database commit acknowledgement.
     */
    public State state() {
        return state.get();
    }

    public boolean wasClaimed() {
        State current = state.get();
        return current == State.CLAIMED || current == State.RETURNED || current == State.FAILED;
    }

    /** Returns a defensive future that normally completes with this entry's terminal execution classification. */
    public CompletableFuture<Outcome> outcome() {
        return outcome.copy();
    }

    /**
     * Returns the historical exact-entry completion shape: normal completion after return, or exceptional completion
     * with the original failure after a claimed failure or positive preclaim retirement.
     */
    public CompletableFuture<Void> completion() {
        return outcome.thenCompose(result -> result.failure() == null
                ? CompletableFuture.completedFuture(null)
                : CompletableFuture.failedFuture(result.failure()));
    }

    // The queue calls this while removing the entry under its monitor. It must never invoke observer callbacks.
    void claim() {
        if (!state.compareAndSet(State.QUEUED, State.CLAIMED)) {
            throw new IllegalStateException("A block-parent entry can only be claimed once");
        }
    }

    // Terminal publication belongs outside the queue monitor, because observers can submit more queue work.
    void returned() {
        finish(State.CLAIMED, new Outcome(State.RETURNED, null));
    }

    void failed(Throwable failure) {
        finish(State.CLAIMED, new Outcome(State.FAILED, failure));
    }

    void notExecuted() {
        finish(
                State.QUEUED,
                new Outcome(
                        State.NOT_EXECUTED,
                        new CancellationException("Queued write entry was aborted before execution")));
    }

    private void finish(State expected, Outcome result) {
        if (!state.compareAndSet(expected, result.state())) {
            throw new IllegalStateException("A block-parent execution outcome cannot replace another outcome");
        }
        outcome.complete(result);
    }
}
