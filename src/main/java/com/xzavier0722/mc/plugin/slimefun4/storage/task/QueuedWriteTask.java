package com.xzavier0722.mc.plugin.slimefun4.storage.task;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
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

            var task = next();
            while (!aborted && task != null) {
                try {
                    task.run();
                } catch (Throwable e) {
                    recordFailure(e);
                    try {
                        onError(e);
                    } catch (Throwable callbackFailure) {
                        e.addSuppressed(callbackFailure);
                        recordFailure(callbackFailure);
                    }
                }
                task = next();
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

    public void abort() {
        aborted = true;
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

    private synchronized Runnable next() {
        var entry = queue.poll();
        if (entry == null) {
            done = true;
            return null;
        }
        // Older segments can still contain the same key. Only remove this entry's index.
        tasks.remove(entry.key, entry);
        return entry.task;
    }

    private static final class WriteEntry {
        private final RecordKey key;
        private Runnable task;

        private WriteEntry(RecordKey key, Runnable task) {
            this.key = key;
            this.task = task;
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
