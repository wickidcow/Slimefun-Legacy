package com.xzavier0722.mc.plugin.slimefun4.storage.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.BlockRecordWriteReceipt.Outcome;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.BlockRecordWriteReceipt.State;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QueuedWriteExecutionReceiptTest {

    @Test
    void preclaimAbortReportsPositiveNonexecutionAndLateDispatchCannotRunIt() {
        var task = new QueuedWriteTask();
        var executions = new AtomicInteger();
        var receipt = task.queueBlockRecordWithExecutionReceipt(parent(), executions::incrementAndGet);
        assertNotNull(receipt);
        assertEquals(State.QUEUED, receipt.state());
        assertFalse(receipt.wasClaimed());
        assertFalse(receipt.outcome().isDone());
        var observed = receipt.outcome().thenApply(outcome -> {
            assertFalse(Thread.holdsLock(task), "An abort observer must run outside the queue monitor");
            assertEquals(State.NOT_EXECUTED, receipt.state());
            assertNull(task.queueBlockRecordWithExecutionReceipt(parent(), executions::incrementAndGet));
            return outcome;
        });
        var legacyObserved = receipt.completion().handle((unused, failure) -> {
            assertFalse(Thread.holdsLock(task), "A legacy completion observer must run outside the queue monitor");
            assertNotNull(failure);
            return true;
        });

        task.abort();
        task.run();
        task.abort();
        task.run();

        var outcome = observed.join();
        assertEquals(State.NOT_EXECUTED, outcome.state());
        assertFalse(outcome.wasClaimed());
        assertFalse(receipt.wasClaimed());
        assertInstanceOf(CancellationException.class, outcome.failure());
        assertSame(outcome.failure(), failureOf(receipt.completion()));
        assertTrue(legacyObserved.join());
        assertEquals(0, executions.get());
    }

    @Test
    void cancellationThrownByAClaimedBodyIsAnExecutionFailure() {
        var task = new QueuedWriteTask();
        var ownFailure = new CancellationException("body threw after changing its controlled store");
        var controlledStore = new AtomicInteger();
        var current = new AtomicReference<BlockRecordWriteReceipt>();
        var receipt = task.queueBlockRecordWithExecutionReceipt(parent(), () -> {
            assertEquals(State.CLAIMED, current.get().state());
            assertTrue(current.get().wasClaimed());
            controlledStore.incrementAndGet();
            throw ownFailure;
        });
        current.set(receipt);

        // Direct dispatch also covers a queue that finishes inline before an executor submission returns.
        task.run();

        var outcome = receipt.outcome().join();
        assertEquals(State.FAILED, outcome.state());
        assertEquals(State.FAILED, receipt.state());
        assertTrue(outcome.wasClaimed());
        assertTrue(receipt.wasClaimed());
        assertSame(ownFailure, outcome.failure());
        assertSame(ownFailure, failureOf(receipt.completion()));
        assertSame(ownFailure, failureOf(task.getCompletionFuture()));
        assertEquals(1, controlledStore.get());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void abortAndDuplicateDispatchPreserveTheClaimedBodyOutcome(int failureKind) throws Exception {
        var task = new QueuedWriteTask();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executions = new AtomicInteger();
        RuntimeException ownFailure =
                switch (failureKind) {
                    case 1 -> new IllegalStateException("claimed database body failed");
                    case 2 -> new CancellationException("claimed database body cancelled itself");
                    default -> null;
                };
        var running = task.queueBlockRecordWithExecutionReceipt(parent(), () -> {
            executions.incrementAndGet();
            entered.countDown();
            await(release);
            if (ownFailure != null) {
                throw ownFailure;
            }
        });
        var tail = task.queueBlockRecordWithExecutionReceipt(parent(), executions::incrementAndGet);
        var completedOutsideMonitor = running.outcome().thenApply(outcome -> {
            assertFalse(Thread.holdsLock(task), "Execution observers must run outside the queue monitor");
            return outcome;
        });
        var writer = new Thread(task, "typed-receipt-claimed-write");
        writer.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(State.CLAIMED, running.state());
            assertTrue(running.wasClaimed());
            assertFalse(running.outcome().isDone());
            task.run();
            task.abort();
            task.run();

            assertEquals(State.CLAIMED, running.state());
            assertFalse(running.completion().isDone());
            assertFalse(task.getCompletionFuture().isDone());
            assertEquals(State.NOT_EXECUTED, tail.outcome().join().state());
            assertFalse(tail.wasClaimed());
            assertEquals(1, executions.get());
        } finally {
            release.countDown();
            writer.join(5000L);
        }

        assertFalse(writer.isAlive());
        task.run();
        task.abort();
        var outcome = completedOutsideMonitor.join();
        assertEquals(ownFailure == null ? State.RETURNED : State.FAILED, outcome.state());
        assertTrue(outcome.wasClaimed());
        assertSame(ownFailure, outcome.failure());
        if (ownFailure == null) {
            running.completion().join();
        } else {
            assertSame(ownFailure, failureOf(running.completion()));
        }
        assertInstanceOf(CancellationException.class, failureOf(task.getCompletionFuture()));
        assertEquals(1, executions.get());
    }

    @Test
    void externalFutureTamperingCannotForgeStateOrPreventRealExecution() {
        var task = new QueuedWriteTask();
        var executions = new AtomicInteger();
        var ownFailure = new IllegalStateException("actual parent failure");
        var failed = task.queueBlockRecordWithExecutionReceipt(parent(), () -> {
            executions.incrementAndGet();
            throw ownFailure;
        });
        var succeeded = task.queueBlockRecordWithExecutionReceipt(parent(), executions::incrementAndGet);

        assertTrue(failed.outcome().complete(new Outcome(State.RETURNED, null)));
        failed.outcome().obtrudeValue(new Outcome(State.NOT_EXECUTED, new CancellationException("forged")));
        assertTrue(failed.completion().complete(null));
        assertTrue(succeeded.outcome().cancel(true));
        assertTrue(succeeded.completion().completeExceptionally(new IllegalStateException("forged")));
        assertTrue(succeeded.completion().cancel(true));
        assertEquals(State.QUEUED, failed.state());
        assertEquals(State.QUEUED, succeeded.state());
        assertFalse(failed.outcome().isDone());
        assertFalse(succeeded.outcome().isDone());

        task.run();

        assertEquals(2, executions.get());
        assertEquals(State.FAILED, failed.state());
        assertEquals(State.RETURNED, succeeded.state());
        assertSame(ownFailure, failed.outcome().join().failure());
        assertSame(ownFailure, failureOf(failed.completion()));
        succeeded.completion().join();
        assertSame(ownFailure, failureOf(task.getCompletionFuture()));
    }

    @Test
    void exactReturnRemainsIndependentOfPrecedingAndLaterQueueFailures() {
        var task = new QueuedWriteTask();
        var earlier = new IllegalStateException("earlier child failed");
        var later = new IllegalArgumentException("later child failed");
        task.queue(child("earlier"), () -> {
            throw earlier;
        });
        var receipt = task.queueBlockRecordWithExecutionReceipt(parent(), () -> {});
        task.queue(child("later"), () -> {
            assertEquals(State.RETURNED, receipt.state());
            assertEquals(State.RETURNED, receipt.outcome().join().state());
            receipt.completion().join();
            throw later;
        });

        task.run();

        assertEquals(State.RETURNED, receipt.outcome().join().state());
        assertTrue(receipt.wasClaimed());
        assertNull(receipt.outcome().join().failure());
        receipt.completion().join();
        assertSame(earlier, failureOf(task.getCompletionFuture()));
    }

    @Test
    void returnObserverCanSubmitAnotherParentOutsideTheQueueMonitor() {
        var task = new QueuedWriteTask();
        var executions = new AtomicInteger();
        var first = task.queueBlockRecordWithExecutionReceipt(parent(), executions::incrementAndGet);
        var observer = first.outcome().thenApply(outcome -> {
            assertFalse(Thread.holdsLock(task));
            assertEquals(State.RETURNED, outcome.state());
            assertTrue(first.wasClaimed());
            return task.queueBlockRecordWithExecutionReceipt(parent(), executions::incrementAndGet);
        });

        task.run();

        var second = observer.join();
        assertNotNull(second);
        assertEquals(State.RETURNED, second.outcome().join().state());
        second.completion().join();
        task.getCompletionFuture().join();
        assertEquals(2, executions.get());
    }

    @Test
    void competingClaimAndAbortAlwaysAgreeWithWhetherTheBodyRan() throws Exception {
        for (int attempt = 0; attempt < 16; attempt++) {
            var task = new QueuedWriteTask();
            var executions = new AtomicInteger();
            var receipt = task.queueBlockRecordWithExecutionReceipt(parent(), executions::incrementAndGet);
            var ready = new CountDownLatch(2);
            var start = new CountDownLatch(1);
            var workerFailure = new AtomicReference<Throwable>();
            var writer = racingWorker("typed-receipt-racing-writer", task, ready, start, workerFailure);
            var aborter = racingWorker("typed-receipt-racing-aborter", task::abort, ready, start, workerFailure);
            writer.start();
            aborter.start();
            try {
                assertTrue(ready.await(5, TimeUnit.SECONDS));
            } finally {
                start.countDown();
                writer.join(5000L);
                aborter.join(5000L);
            }

            assertFalse(writer.isAlive());
            assertFalse(aborter.isAlive());
            assertNull(workerFailure.get());
            var outcome = receipt.outcome().get(5, TimeUnit.SECONDS);
            assertEquals(executions.get() == 1 ? State.RETURNED : State.NOT_EXECUTED, outcome.state());
            assertEquals(executions.get() == 1, outcome.wasClaimed());
            assertEquals(outcome.wasClaimed(), receipt.wasClaimed());
            assertTrue(executions.get() == 0 || executions.get() == 1);
            assertTrue(task.getCompletionFuture().isDone());
        }
    }

    @Test
    void typedReceiptRejectsCompactedKeysAndClosedQueues() {
        var task = new QueuedWriteTask();
        var executions = new AtomicInteger();

        assertThrows(
                IllegalArgumentException.class,
                () -> task.queueBlockRecordWithExecutionReceipt(child("invalid"), executions::incrementAndGet));
        task.run();

        assertEquals(0, executions.get());
        task.getCompletionFuture().join();
        assertNull(task.queueBlockRecordWithExecutionReceipt(parent(), executions::incrementAndGet));
    }

    private static Throwable failureOf(CompletableFuture<?> completion) {
        return assertThrows(CompletionException.class, completion::join).getCause();
    }

    private static Thread racingWorker(
            String name,
            Runnable body,
            CountDownLatch ready,
            CountDownLatch start,
            AtomicReference<Throwable> failure) {
        return new Thread(
                () -> {
                    ready.countDown();
                    try {
                        await(start);
                        body.run();
                    } catch (Throwable thrown) {
                        failure.compareAndSet(null, thrown);
                    }
                },
                name);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for controlled queue execution");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Controlled queue execution was interrupted", failure);
        }
    }

    private static RecordKey parent() {
        return new RecordKey(DataScope.BLOCK_RECORD);
    }

    private static RecordKey child(String value) {
        var key = new RecordKey(DataScope.BLOCK_DATA);
        key.addCondition(FieldKey.DATA_KEY, value);
        return key;
    }
}
