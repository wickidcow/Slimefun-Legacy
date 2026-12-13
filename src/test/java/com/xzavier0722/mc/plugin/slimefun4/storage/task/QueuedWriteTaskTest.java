package com.xzavier0722.mc.plugin.slimefun4.storage.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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
        var failure = assertThrows(
                CompletionException.class, () -> task.getCompletionFuture().join());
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
        var failure = assertThrows(
                CompletionException.class, () -> task.getCompletionFuture().join());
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

    @Test
    void successfulReceiptDoesNotInheritEarlierQueueFailure() {
        var task = new QueuedWriteTask();
        var earlierFailure = new IllegalStateException("earlier metadata failed");
        var writes = new AtomicInteger();
        task.queue(key("before-parent"), () -> {
            throw earlierFailure;
        });
        var receipt = task.queueBlockRecordWithReceipt(parent(), writes::incrementAndGet);
        var receiptCompletedBeforeLaterWrite = new AtomicBoolean();
        task.queue(key("after-parent"), () -> receiptCompletedBeforeLaterWrite.set(receipt.isDone()));

        task.run();

        receipt.join();
        assertEquals(1, writes.get());
        assertTrue(receiptCompletedBeforeLaterWrite.get());
        assertSame(
                earlierFailure,
                assertThrows(
                                CompletionException.class,
                                () -> task.getCompletionFuture().join())
                        .getCause());
    }

    @Test
    void failedReceiptReportsItsOwnFailureWhileLaterParentSucceeds() {
        var task = new QueuedWriteTask();
        var earlierFailure = new IllegalStateException("earlier metadata failed");
        task.queue(key("before-parent"), () -> {
            throw earlierFailure;
        });
        var ownFailure = new IllegalStateException("parent mutation failed");
        var failedReceipt = task.queueBlockRecordWithReceipt(parent(), () -> {
            throw ownFailure;
        });
        var writes = new AtomicInteger();
        var successfulReceipt = task.queueBlockRecordWithReceipt(parent(), writes::incrementAndGet);

        task.run();

        assertSame(
                ownFailure,
                assertThrows(CompletionException.class, failedReceipt::join).getCause());
        successfulReceipt.join();
        assertEquals(1, writes.get());
        assertSame(
                earlierFailure,
                assertThrows(
                                CompletionException.class,
                                () -> task.getCompletionFuture().join())
                        .getCause());
    }

    @Test
    void successfulReceiptDoesNotInheritLaterQueueFailure() {
        var task = new QueuedWriteTask();
        var receipt = task.queueBlockRecordWithReceipt(parent(), () -> {});
        var laterFailure = new IllegalStateException("later metadata failed");
        task.queue(key("after-parent"), () -> {
            throw laterFailure;
        });

        task.run();

        receipt.join();
        assertSame(
                laterFailure,
                assertThrows(
                                CompletionException.class,
                                () -> task.getCompletionFuture().join())
                        .getCause());
    }

    @Test
    void receiptParentsRemainFifoBoundariesBetweenCompactedChildren() {
        var trace = new ArrayList<String>();
        var task = new QueuedWriteTask();
        var child = key("owner");
        var parent = parent();
        task.queue(child, () -> trace.add("obsolete-old"));
        task.queue(child, () -> trace.add("old"));
        var first = task.queueBlockRecordWithReceipt(parent, () -> trace.add("first-parent"));
        task.queue(child, () -> trace.add("obsolete-middle"));
        task.queue(child, () -> trace.add("middle"));
        var second = task.queueBlockRecordWithReceipt(parent, () -> trace.add("second-parent"));
        task.queue(child, () -> trace.add("obsolete-new"));
        task.queue(child, () -> trace.add("new"));

        task.run();

        first.join();
        second.join();
        task.getCompletionFuture().join();
        assertEquals(List.of("old", "first-parent", "middle", "second-parent", "new"), trace);
    }

    @Test
    void abortBeforeExecutionCancelsReceiptsWithoutHoldingQueueMonitorInCallbacks() {
        var task = new QueuedWriteTask();
        var ran = new AtomicBoolean();
        var receipt = task.queueBlockRecordWithReceipt(parent(), () -> ran.set(true));
        var callbackHeldQueueMonitor = new AtomicBoolean(true);
        receipt.whenComplete((ignored, failure) -> callbackHeldQueueMonitor.set(Thread.holdsLock(task)));

        task.abort();
        task.run();

        assertFalse(ran.get());
        assertFalse(callbackHeldQueueMonitor.get());
        assertTrue(assertThrows(CompletionException.class, receipt::join).getCause() instanceof CancellationException);
        assertNull(task.queueBlockRecordWithReceipt(parent(), () -> ran.set(true)));
        assertFalse(task.queue(key("closed"), () -> ran.set(true)));
        assertTrue(
                assertThrows(
                                        CompletionException.class,
                                        () -> task.getCompletionFuture().join())
                                .getCause()
                        instanceof CancellationException);
    }

    @Test
    void abortWaitsForRunningReceiptToReportActualSuccess() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var task = new QueuedWriteTask();
        var running = task.queueBlockRecordWithReceipt(parent(), () -> {
            started.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("Timed out waiting to complete running parent write");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        });
        var laterRan = new AtomicBoolean();
        var queued = task.queueBlockRecordWithReceipt(parent(), () -> laterRan.set(true));
        var thread = new Thread(task, "queued-write-receipt-abort-test");
        thread.start();
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            task.abort();

            assertFalse(running.isDone());
            assertFalse(task.getCompletionFuture().isDone());
            assertTrue(
                    assertThrows(CompletionException.class, queued::join).getCause() instanceof CancellationException);
        } finally {
            release.countDown();
            thread.join(5000);
        }

        assertFalse(thread.isAlive());
        assertFalse(laterRan.get());
        running.join();
        assertTrue(
                assertThrows(
                                        CompletionException.class,
                                        () -> task.getCompletionFuture().join())
                                .getCause()
                        instanceof CancellationException);
    }

    @Test
    void abortDoesNotReplaceRunningEntryFailureWithCancellation() {
        var task = new QueuedWriteTask();
        var ownFailure = new IllegalStateException("running mutation failed");
        var running = task.queueBlockRecordWithReceipt(parent(), () -> {
            task.abort();
            throw ownFailure;
        });
        var laterRan = new AtomicBoolean();
        var queued = task.queueBlockRecordWithReceipt(parent(), () -> laterRan.set(true));

        task.run();

        assertSame(
                ownFailure,
                assertThrows(CompletionException.class, running::join).getCause());
        assertFalse(laterRan.get());
        assertTrue(assertThrows(CompletionException.class, queued::join).getCause() instanceof CancellationException);
    }

    @Test
    void callerCompletionAndCancellationCannotChangeExecutionOrAggregateFailure() {
        var task = new QueuedWriteTask();
        var writes = new AtomicInteger();
        var ownFailure = new IllegalStateException("actual mutation failed");
        var externallyCompleted = task.queueBlockRecordWithReceipt(parent(), () -> {
            writes.incrementAndGet();
            throw ownFailure;
        });
        var cancelled = task.queueBlockRecordWithReceipt(parent(), writes::incrementAndGet);

        assertTrue(externallyCompleted.complete(null));
        assertTrue(cancelled.cancel(true));
        assertFalse(task.getCompletionFuture().isDone());
        task.run();

        assertEquals(2, writes.get());
        assertSame(
                ownFailure,
                assertThrows(
                                CompletionException.class,
                                () -> task.getCompletionFuture().join())
                        .getCause());
    }

    @Test
    void receiptRejectsCompactedChildKeysWithoutQueuingWork() {
        var task = new QueuedWriteTask();
        var ran = new AtomicBoolean();

        assertThrows(
                IllegalArgumentException.class,
                () -> task.queueBlockRecordWithReceipt(key("child"), () -> ran.set(true)));
        task.run();

        assertFalse(ran.get());
        task.getCompletionFuture().join();
        assertNull(task.queueBlockRecordWithReceipt(parent(), () -> ran.set(true)));
    }

    @Test
    void reentrantAbortDoesNotSettleBeforeDiscardedReceipts() {
        var task = new QueuedWriteTask();
        var first = task.queueBlockRecordWithReceipt(parent(), () -> {
            throw new AssertionError("Discarded first write ran");
        });
        var second = task.queueBlockRecordWithReceipt(parent(), () -> {
            throw new AssertionError("Discarded second write ran");
        });
        var completion = task.getCompletionFuture();
        var observer = first.handle((unused, failure) -> {
            task.abort();
            assertFalse(completion.isDone());
            assertFalse(second.isDone());
            return true;
        });

        task.abort();

        assertTrue(observer.join());
        assertTrue(assertThrows(CompletionException.class, first::join).getCause() instanceof CancellationException);
        assertTrue(assertThrows(CompletionException.class, second::join).getCause() instanceof CancellationException);
        assertTrue(
                assertThrows(CompletionException.class, completion::join).getCause() instanceof CancellationException);
    }

    @Test
    void lateDispatchCannotSettleUntilDiscardedReceiptNotificationsFinish() throws Exception {
        var task = new QueuedWriteTask();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var writes = new AtomicInteger();
        var first = task.queueBlockRecordWithExecutionReceipt(parent(), writes::incrementAndGet);
        var second = task.queueBlockRecordWithExecutionReceipt(parent(), writes::incrementAndGet);
        var aggregate = task.getCompletionFuture();
        var observer = first.outcome().thenAccept(outcome -> {
            assertEquals(BlockRecordWriteReceipt.State.NOT_EXECUTED, outcome.state());
            assertFalse(Thread.holdsLock(task));
            entered.countDown();
            try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError(failure);
            }
        });
        var aborter = new Thread(task::abort, "discarded-receipt-notification-test");
        aborter.setDaemon(true);
        aborter.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            task.run();
            assertFalse(second.outcome().isDone());
            assertFalse(aggregate.isDone());
            assertEquals(0, writes.get());
        } finally {
            release.countDown();
            aborter.join(5000L);
        }
        assertFalse(aborter.isAlive());
        observer.get(5, TimeUnit.SECONDS);
        assertEquals(
                BlockRecordWriteReceipt.State.NOT_EXECUTED,
                second.outcome().join().state());
        assertTrue(
                assertThrows(CompletionException.class, aggregate::join).getCause() instanceof CancellationException);
    }

    private static RecordKey parent() {
        return new RecordKey(DataScope.BLOCK_RECORD);
    }

    private static RecordKey key(String value) {
        var key = new RecordKey(DataScope.BLOCK_DATA);
        key.addCondition(FieldKey.DATA_KEY, value);
        return key;
    }
}
