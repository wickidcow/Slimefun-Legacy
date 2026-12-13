package com.xzavier0722.mc.plugin.slimefun4.storage.task;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

public class QueuedWriteTask implements Runnable {
    private final Queue<WriteEntry> queue = new LinkedList<>();
    private final Map<RecordKey, WriteEntry> tasks = new HashMap<>();
    private final CompletableFuture<Void> completion = new CompletableFuture<>();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean finished = new AtomicBoolean();
    private volatile boolean done = false;
    private volatile boolean aborted = false;
    private volatile Throwable firstFailure;

    @Override
    public final void run() {
        if (!started.compareAndSet(false, true)) {
            return;
        }

        try {
            if (aborted) {
                return;
            }

            var entry = next();
            while (entry != null) {
                try {
                    entry.task.run();
                    entry.succeed();
                } catch (Throwable e) {
                    entry.fail(e);
                    recordFailure(e);
                    try {
                        onError(e);
                    } catch (Throwable callbackFailure) {
                        e.addSuppressed(callbackFailure);
                        recordFailure(callbackFailure);
                    }
                }
                entry = next();
            }

            try {
                onSuccess();
            } catch (Throwable e) {
                recordFailure(e);
                e.printStackTrace();
            }
        } finally {
            finish();
        }
    }

    protected void onSuccess() {}

    protected void onError(Throwable e) {}

    public synchronized boolean queue(RecordKey key, Runnable next) {
        if (done || aborted) {
            return false;
        }

        // A block parent mutation is a lifecycle boundary. Keep it in FIFO order and
        // never compact a later child or parent write into the preceding generation.
        if (key.getScope() == DataScope.BLOCK_RECORD) {
            tasks.clear();
            return queue.offer(new WriteEntry(key, next));
        }

        var existing = tasks.get(key);
        if (existing != null) {
            existing.task = next;
            return true;
        }

        var entry = new WriteEntry(key, next);
        tasks.put(key, entry);
        return queue.offer(entry);
    }

    /**
     * Queues one uncompacted block-parent mutation and returns its individual execution result.
     *
     * <p>The receipt completes only when this entry returns or throws, independently of failures in other entries or
     * queue callbacks. It does not prove that the supplied runnable performs an atomic database transaction. Parent
     * entries remain FIFO lifecycle boundaries; compacted child entries are deliberately not supported here.
     *
     * <p>Aborting cancels entries that have not been claimed for execution. An already claimed entry reports its actual
     * result, since abort cannot roll back a database operation that has started. Completing or cancelling the returned
     * dependent future cannot change the internal receipt or prevent execution.
     *
     * @return a dependent receipt, or {@code null} if this queue no longer accepts work
     * @throws IllegalArgumentException if the key does not describe a block-parent mutation
     */
    public synchronized CompletableFuture<Void> queueBlockRecordWithReceipt(RecordKey key, Runnable next) {
        var receipt = queueBlockRecordWithExecutionReceipt(key, next);
        return receipt == null ? null : receipt.completion();
    }

    /**
     * Queues one uncompacted block-parent mutation with an explicit execution-state receipt.
     *
     * <p>The receipt is claimed when this queue removes its entry for execution. Positive retirement before that
     * boundary is distinct from any failure thrown by a claimed body, including {@link CancellationException}.
     * Normal return describes this runnable only; it does not prove database atomicity, predecessor success, or
     * safe cache/world publication. Observer callbacks run outside this queue's monitor.
     *
     * @return a read-only execution receipt, or {@code null} if this queue no longer accepts work
     * @throws IllegalArgumentException if the key does not describe a block-parent mutation
     */
    public synchronized BlockRecordWriteReceipt queueBlockRecordWithExecutionReceipt(RecordKey key, Runnable next) {
        if (key.getScope() != DataScope.BLOCK_RECORD) {
            throw new IllegalArgumentException("Individual write receipts require a block record");
        }
        if (done || aborted) {
            return null;
        }

        var receipt = new BlockRecordWriteReceipt();
        tasks.clear();
        queue.offer(new WriteEntry(key, next, receipt));
        return receipt;
    }

    public void abort() {
        var discarded = new ArrayList<WriteEntry>();
        synchronized (this) {
            // Scope retirement and shutdown may both request cancellation.
            // Only the first abort owns the discarded entries and their receipts.
            if (aborted) {
                return;
            }
            aborted = true;
            discarded.addAll(queue);
            queue.clear();
            tasks.clear();
        }
        // Receipt callbacks may submit more work through the controller. Do not
        // invoke them while holding this queue's monitor and reverse its lock order.
        for (var entry : discarded) {
            entry.abort();
        }
        if (!started.get()) {
            finish();
        }
    }

    /**
     * Returns a dependent future that completes when this queued write batch has fully drained.
     *
     * <p>The returned future cannot be used to complete the queue's internal completion signal. Aborted queues and
     * batches that observed a write failure complete exceptionally.
     *
     * @return a future representing completion of this queued write batch
     */
    public CompletableFuture<Void> getCompletionFuture() {
        return completion.copy();
    }

    private synchronized WriteEntry next() {
        if (aborted) {
            return null;
        }
        var entry = queue.poll();
        if (entry == null) {
            done = true;
            return null;
        }
        // Older segments can still contain the same key. Only remove this entry's index.
        tasks.remove(entry.key, entry);
        // Removing the entry claims it for execution. A later abort must not
        // report cancellation for an operation that could already have committed.
        entry.claim();
        return entry;
    }

    private static final class WriteEntry {
        private final RecordKey key;
        private final BlockRecordWriteReceipt receipt;
        private Runnable task;

        private WriteEntry(RecordKey key, Runnable task) {
            this(key, task, null);
        }

        private WriteEntry(RecordKey key, Runnable task, BlockRecordWriteReceipt receipt) {
            this.key = key;
            this.task = task;
            this.receipt = receipt;
        }

        private void claim() {
            if (receipt != null) {
                receipt.claim();
            }
        }

        private void succeed() {
            if (receipt != null) {
                receipt.returned();
            }
        }

        private void fail(Throwable failure) {
            if (receipt != null) {
                receipt.failed(failure);
            }
        }

        private void abort() {
            if (receipt != null) {
                receipt.notExecuted();
            }
        }

        @Override
        public String toString() {
            return key.toString();
        }
    }

    private void recordFailure(Throwable failure) {
        if (firstFailure == null) {
            synchronized (this) {
                if (firstFailure == null) {
                    firstFailure = failure;
                }
            }
        }
    }

    private void finish() {
        if (!finished.compareAndSet(false, true)) {
            return;
        }

        if (aborted) {
            completion.completeExceptionally(new CancellationException("Queued write task was aborted"));
        } else if (firstFailure != null) {
            completion.completeExceptionally(firstFailure);
        } else {
            completion.complete(null);
        }
    }

    @Override
    public String toString() {
        return "QueuedWriteTask{" + "queue=" + queue + '}';
    }
}
