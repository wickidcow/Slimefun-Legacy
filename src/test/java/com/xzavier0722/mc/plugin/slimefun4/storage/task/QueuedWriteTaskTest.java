package com.xzavier0722.mc.plugin.slimefun4.storage.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class QueuedWriteTaskTest {

    @Test
    void completionWaitsForQueuedWork() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var task = new QueuedWriteTask();
        task.queue(key("wait"), () -> {
            started.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("Timed out waiting to release queued write");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        });

        var thread = new Thread(task, "queued-write-completion-test");
        thread.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        assertFalse(task.getCompletionFuture().isDone());

        release.countDown();
        thread.join(5000);

        assertFalse(thread.isAlive());
        task.getCompletionFuture().join();
        assertTrue(task.getCompletionFuture().isDone());
    }

    @Test
    void failedWriteStillDrainsRemainingQueueAndCompletesExceptionally() {
        var completedWrites = new AtomicInteger();
        var reportedErrors = new AtomicInteger();
        var task = new QueuedWriteTask() {
            @Override
            protected void onError(Throwable error) {
                reportedErrors.incrementAndGet();
            }
        };

        task.queue(key("failure"), () -> {
            throw new IllegalStateException("expected write failure");
        });
        task.queue(key("after-failure"), completedWrites::incrementAndGet);
        task.run();

        assertEquals(1, completedWrites.get());
        assertEquals(1, reportedErrors.get());
        assertTrue(task.getCompletionFuture().isCompletedExceptionally());
        var failure = assertThrows(CompletionException.class, () -> task.getCompletionFuture().join());
        assertTrue(failure.getCause() instanceof IllegalStateException);
    }

    @Test
    void abortBeforeExecutionCompletesAndSkipsQueuedWork() {
        var ran = new AtomicBoolean();
        var task = new QueuedWriteTask();
        task.queue(key("abort"), () -> ran.set(true));

        task.abort();
        task.run();

        assertFalse(ran.get());
        assertTrue(task.getCompletionFuture().isCompletedExceptionally());
        var failure = assertThrows(CompletionException.class, () -> task.getCompletionFuture().join());
        assertTrue(failure.getCause() instanceof CancellationException);
    }

    @Test
    void repeatedRecordKeyKeepsLatestQueuedWrite() {
        var value = new AtomicInteger();
        var task = new QueuedWriteTask();
        var key = key("coalesced");

        task.queue(key, () -> value.set(1));
        task.queue(key, () -> value.set(2));
        task.run();

        assertEquals(2, value.get());
        task.getCompletionFuture().join();
    }

    @Test
    void parentLifecycleKeepsCreationDeletionAndChildWritesInGenerationOrder() {
        var trace = new ArrayList<String>();
        var task = new QueuedWriteTask();
        var create = new RecordKey(DataScope.BLOCK_RECORD);
        var delete = new RecordKey(DataScope.BLOCK_RECORD);
        delete.addCondition(FieldKey.LOCATION, "world;1:2:3");
        var metadata = key("energy-charge");
        var inventory = new RecordKey(DataScope.BLOCK_INVENTORY);
        inventory.addCondition(FieldKey.LOCATION, "world;1:2:3");
        inventory.addCondition(FieldKey.INVENTORY_SLOT, "48");

        task.queue(create, () -> trace.add("create-old"));
        task.queue(metadata, () -> trace.add("metadata-old-obsolete"));
        task.queue(metadata, () -> trace.add("metadata-old"));
        task.queue(inventory, () -> trace.add("inventory-old"));
        task.queue(delete, () -> trace.add("delete-old"));
        task.queue(create, () -> trace.add("create-new"));
        task.queue(metadata, () -> trace.add("metadata-new-obsolete"));
        task.queue(metadata, () -> trace.add("metadata-new"));
        task.queue(inventory, () -> trace.add("inventory-new"));
        task.queue(delete, () -> trace.add("delete-new"));
        task.queue(create, () -> trace.add("create-final"));
        task.queue(inventory, () -> trace.add("inventory-final"));

        task.run();
        task.getCompletionFuture().join();

        assertEquals(
                List.of(
                        "create-old",
                        "metadata-old",
                        "inventory-old",
                        "delete-old",
                        "create-new",
                        "metadata-new",
                        "inventory-new",
                        "delete-new",
                        "create-final",
                        "inventory-final"),
                trace);
    }

    @Test
    void drainingAnOlderSegmentDoesNotRemoveTheNewSegmentCompactionIndex() {
        var trace = new ArrayList<String>();
        var task = new QueuedWriteTask();
        var parent = new RecordKey(DataScope.BLOCK_RECORD);
        var child = key("energy-charge");

        task.queue(child, () -> {
            trace.add("old");
            // This submission occurs after the old entry has been polled, while the
            // newer segment is still pending.
            assertTrue(task.queue(child, () -> trace.add("latest")));
        });
        task.queue(parent, () -> trace.add("parent"));
        task.queue(child, () -> trace.add("obsolete"));

        task.run();
        task.getCompletionFuture().join();

        assertEquals(List.of("old", "parent", "latest"), trace);
    }

    private static RecordKey key(String value) {
        var key = new RecordKey(DataScope.BLOCK_DATA);
        key.addCondition(FieldKey.DATA_KEY, value);
        return key;
    }
}
