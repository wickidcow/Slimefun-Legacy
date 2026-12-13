package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ADataControllerScopedShutdownTest {

    private static final String PARENT_LOCATION = "world;0:64:0";
    private static final String CHILD_LOCATION = "world;32:64:0";
    private static final LocationKey PARENT_SCOPE = new LocationKey(DataScope.NONE, PARENT_LOCATION);
    private static final LocationKey CHILD_SCOPE = new LocationKey(DataScope.NONE, CHILD_LOCATION);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void interruptedShutdownCancelsUnclaimedScopedQueuesAndLateDrainCannotRunThem(boolean serial) throws Exception {
        try (var controller = new TestController(serial)) {
            var parentExecutions = new AtomicInteger();
            var sharedChildExecutions = new AtomicInteger();
            var separateChildExecutions = new AtomicInteger();
            var parentReceipt = controller.parent(PARENT_SCOPE, parentExecutions::incrementAndGet);
            var sharedChildCompletion = controller.child(
                    PARENT_SCOPE, PARENT_LOCATION, "shared-child", sharedChildExecutions::incrementAndGet);
            var separateChildCompletion = controller.child(
                    CHILD_SCOPE, CHILD_LOCATION, "separate-child", separateChildExecutions::incrementAndGet);
            var parentSnapshot = controller.snapshot(PARENT_SCOPE);
            var childSnapshot = controller.snapshot(CHILD_SCOPE);
            var parentCallback = controller.checkCancellationCallback(parentReceipt, PARENT_SCOPE);
            var childCallback = controller.checkCancellationCallback(separateChildCompletion, CHILD_SCOPE);
            var parentDispatch = controller.parentWriter.nextTask();
            var childDispatch = controller.generalWriter.nextTask();

            assertEquals(2, controller.getPendingWriteTaskCount());
            assertFalse(parentReceipt.isDone());
            assertFalse(sharedChildCompletion.isDone());
            assertFalse(separateChildCompletion.isDone());
            assertFalse(parentSnapshot.isDone());
            assertFalse(childSnapshot.isDone());

            controller.interruptShutdown().awaitCompletion();

            assertTrue(controller.isShuttingDown());
            assertTrue(controller.isDestroyed());
            assertFalse(controller.wasLastShutdownClean());
            assertEquals(0, controller.getPendingWriteTaskCount());
            for (var completion : List.of(
                    parentReceipt, sharedChildCompletion, separateChildCompletion, parentSnapshot, childSnapshot)) {
                assertTrue(completion.isDone(), "Unclaimed scoped work must settle during interrupted shutdown");
                assertInstanceOf(CancellationException.class, failureOf(completion));
            }
            assertTrue(parentCallback.get(5, TimeUnit.SECONDS));
            assertTrue(childCallback.get(5, TimeUnit.SECONDS));
            assertTrue(controller.hasObservedWriteFailure());
            assertThrows(IllegalStateException.class, () -> controller.parent(PARENT_SCOPE, () -> {}));

            // A delayed executor/fallback may still deliver the accepted dispatch after pool termination.
            parentDispatch.run();
            childDispatch.run();
            parentDispatch.run();
            childDispatch.run();
            assertEquals(0, parentExecutions.get());
            assertEquals(0, sharedChildExecutions.get());
            assertEquals(0, separateChildExecutions.get());
            assertEquals(0, controller.getPendingWriteTaskCount());
            assertTrue(controller.hasObservedWriteFailure());
            assertFalse(controller.wasLastShutdownClean());
        }
    }

    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void interruptedShutdownCancelsOnlyTheUnclaimedTailOfARunningParent(boolean serial, boolean parentFails)
            throws Exception {
        var parentStarted = new CountDownLatch(1);
        var releaseParent = new CountDownLatch(1);
        var parentFailure = new IllegalStateException("claimed scoped parent finished after shutdown");
        try (var controller = new TestController(serial)) {
            try {
                var parentExecutions = new AtomicInteger();
                var laterParentExecutions = new AtomicInteger();
                var laterChildExecutions = new AtomicInteger();
                var parentReceipt = controller.parent(PARENT_SCOPE, () -> {
                    parentExecutions.incrementAndGet();
                    parentStarted.countDown();
                    await(releaseParent);
                    if (parentFails) {
                        throw parentFailure;
                    }
                });
                var parentDispatch = controller.parentWriter.nextTask();
                var worker = controller.startAsync(parentDispatch);
                await(parentStarted);

                var laterParentReceipt = controller.parent(PARENT_SCOPE, laterParentExecutions::incrementAndGet);
                var laterChildCompletion = controller.child(
                        PARENT_SCOPE, PARENT_LOCATION, "later-child", laterChildExecutions::incrementAndGet);
                var snapshot = controller.snapshot(PARENT_SCOPE);
                var tailCallback = controller.checkCancellationCallback(laterParentReceipt, PARENT_SCOPE);
                assertEquals(1, controller.getPendingWriteTaskCount());
                assertFalse(parentReceipt.isDone());
                assertFalse(laterParentReceipt.isDone());
                assertFalse(laterChildCompletion.isDone());
                assertFalse(snapshot.isDone());

                controller.interruptShutdown().awaitCompletion();

                assertTrue(controller.isDestroyed());
                assertTrue(controller.parentWriter.isTerminated());
                assertFalse(controller.wasLastShutdownClean());
                assertTrue(laterParentReceipt.isDone(), "Shutdown must cancel the unclaimed parent tail");
                assertInstanceOf(CancellationException.class, failureOf(laterParentReceipt));
                assertTrue(tailCallback.get(5, TimeUnit.SECONDS));
                assertTrue(controller.hasObservedWriteFailure());
                assertFalse(parentReceipt.isDone(), "A claimed parent must retain its actual execution outcome");
                assertFalse(laterChildCompletion.isDone(), "The shared queue still contains a running parent");
                assertFalse(snapshot.isDone());
                assertEquals(1, controller.getPendingWriteTaskCount());
                assertEquals(1, parentExecutions.get());
                assertEquals(0, laterParentExecutions.get());
                assertEquals(0, laterChildExecutions.get());

                releaseParent.countDown();
                if (parentFails) {
                    assertSame(parentFailure, failureOf(parentReceipt));
                } else {
                    parentReceipt.get(5, TimeUnit.SECONDS);
                    assertFalse(parentReceipt.isCompletedExceptionally());
                }
                worker.awaitCompletion();
                assertInstanceOf(CancellationException.class, failureOf(laterChildCompletion));
                assertInstanceOf(CancellationException.class, failureOf(snapshot));
                assertEquals(0, controller.getPendingWriteTaskCount());
                assertEquals(1, parentExecutions.get());
                assertEquals(0, laterParentExecutions.get());
                assertEquals(0, laterChildExecutions.get());
                assertTrue(controller.hasObservedWriteFailure());
                assertFalse(controller.wasLastShutdownClean());

                parentDispatch.run();
                assertEquals(1, parentExecutions.get());
                assertEquals(0, laterParentExecutions.get());
                assertEquals(0, laterChildExecutions.get());
            } finally {
                releaseParent.countDown();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void scopedAbortRetainsClaimedWriterUntilSettlement(boolean serial) throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var discarded = new AtomicInteger();
        var replacement = new AtomicInteger();
        try (var controller = new TestController(serial)) {
            try {
                var running = controller.parent(PARENT_SCOPE, () -> {
                    started.countDown();
                    await(release);
                });
                var worker = controller.startAsync(controller.parentWriter.nextTask());
                await(started);
                var tail = controller.parent(PARENT_SCOPE, discarded::incrementAndGet);
                var callback = tail.handle((unused, failure) -> {
                    assertFalse(Thread.holdsLock(controller.admissionMonitor));
                    assertThrows(IllegalStateException.class, () -> controller.parent(PARENT_SCOPE, () -> {}));
                    return true;
                });

                controller.abort(PARENT_SCOPE);
                assertTrue(callback.get(5, TimeUnit.SECONDS));
                assertInstanceOf(CancellationException.class, failureOf(tail));
                assertFalse(running.isDone());
                assertEquals(1, controller.getPendingWriteTaskCount());
                var exact = controller.snapshot(PARENT_SCOPE);
                var filtered = controller.filteredSnapshot(PARENT_SCOPE);
                assertFalse(exact.isDone());
                assertFalse(filtered.isDone());
                assertFalse(controller.scopeIdle(PARENT_SCOPE));
                assertFalse(controller.allIdle());
                assertThrows(
                        IllegalStateException.class,
                        () -> controller.parent(PARENT_SCOPE, replacement::incrementAndGet));

                // Disjoint queues may still be admitted and completed while the old writer drains.
                var independent = controller.child(CHILD_SCOPE, CHILD_LOCATION, "independent", () -> {});
                controller.generalWriter.nextTask().run();
                independent.get(5, TimeUnit.SECONDS);
                assertTrue(controller.scopeIdle(CHILD_SCOPE));
                assertEquals(1, controller.getPendingWriteTaskCount());

                release.countDown();
                running.get(5, TimeUnit.SECONDS);
                worker.awaitCompletion();
                assertInstanceOf(CancellationException.class, failureOf(exact));
                assertInstanceOf(CancellationException.class, failureOf(filtered));
                assertEquals(0, discarded.get());
                assertEquals(0, controller.getPendingWriteTaskCount());
                assertTrue(controller.scopeIdle(PARENT_SCOPE));
                assertTrue(controller.allIdle());

                var next = controller.parent(PARENT_SCOPE, replacement::incrementAndGet);
                controller.parentWriter.nextTask().run();
                next.get(5, TimeUnit.SECONDS);
                assertEquals(1, replacement.get());
            } finally {
                release.countDown();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void scopedAbortBeforeClaimDoesNotDetachReplacement(boolean serial) throws Exception {
        try (var controller = new TestController(serial)) {
            var oldWrites = new AtomicInteger();
            var newWrites = new AtomicInteger();
            var old = controller.parent(PARENT_SCOPE, oldWrites::incrementAndGet);
            var lateDispatch = controller.parentWriter.nextTask();

            controller.abort(PARENT_SCOPE);
            assertInstanceOf(CancellationException.class, failureOf(old));
            assertEquals(0, controller.getPendingWriteTaskCount());
            var replacement = controller.parent(PARENT_SCOPE, newWrites::incrementAndGet);
            var replacementDispatch = controller.parentWriter.nextTask();

            lateDispatch.run();
            assertEquals(0, oldWrites.get());
            assertEquals(1, controller.getPendingWriteTaskCount());
            assertFalse(controller.snapshot(PARENT_SCOPE).isDone());
            replacementDispatch.run();
            replacement.get(5, TimeUnit.SECONDS);
            assertEquals(1, newWrites.get());
            assertEquals(0, controller.getPendingWriteTaskCount());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void scopedAbortRetainsHoldWhileDiscardedReceiptNotificationRuns(boolean serial) throws Exception {
        var started = new CountDownLatch(1);
        var releaseBody = new CountDownLatch(1);
        var notifying = new CountDownLatch(1);
        var releaseNotification = new CountDownLatch(1);
        var writes = new AtomicInteger();
        try (var controller = new TestController(serial)) {
            try {
                var running = controller.parent(PARENT_SCOPE, () -> {
                    started.countDown();
                    await(releaseBody);
                });
                var worker = controller.startAsync(controller.parentWriter.nextTask());
                await(started);
                var first = controller.parent(PARENT_SCOPE, writes::incrementAndGet);
                var second = controller.parent(PARENT_SCOPE, writes::incrementAndGet);
                var observer = first.handle((unused, failure) -> {
                    assertFalse(Thread.holdsLock(controller.admissionMonitor));
                    notifying.countDown();
                    await(releaseNotification);
                    return true;
                });
                var aborter = controller.startAsync(() -> controller.abort(PARENT_SCOPE));
                await(notifying);
                var aggregate = controller.snapshot(PARENT_SCOPE);
                releaseBody.countDown();
                running.get(5, TimeUnit.SECONDS);
                worker.awaitCompletion();

                assertFalse(second.isDone());
                assertFalse(aggregate.isDone());
                assertEquals(1, controller.getPendingWriteTaskCount());
                assertFalse(controller.scopeIdle(PARENT_SCOPE));
                assertFalse(controller.allIdle());
                assertThrows(IllegalStateException.class, () -> controller.parent(PARENT_SCOPE, () -> {}));

                releaseNotification.countDown();
                aborter.awaitCompletion();
                assertTrue(observer.get(5, TimeUnit.SECONDS));
                assertInstanceOf(CancellationException.class, failureOf(first));
                assertInstanceOf(CancellationException.class, failureOf(second));
                assertInstanceOf(CancellationException.class, failureOf(aggregate));
                assertEquals(0, writes.get());
                assertEquals(0, controller.getPendingWriteTaskCount());
                assertTrue(controller.scopeIdle(PARENT_SCOPE));
                var replacement = controller.parent(PARENT_SCOPE, writes::incrementAndGet);
                controller.parentWriter.nextTask().run();
                replacement.get(5, TimeUnit.SECONDS);
                assertEquals(1, writes.get());
            } finally {
                releaseBody.countDown();
                releaseNotification.countDown();
            }
        }
    }

    private static RecordKey record(DataScope scope, String location, String name) {
        var key = new RecordKey(scope);
        key.addCondition(FieldKey.LOCATION, location);
        if (scope == DataScope.BLOCK_DATA) {
            key.addCondition(FieldKey.DATA_KEY, name);
        }
        return key;
    }

    private static Throwable failureOf(CompletableFuture<?> future) {
        return assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS))
                .getCause();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS), "Timed out waiting for controlled scoped write release");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private static final class TestController extends ADataController implements AutoCloseable {
        private final ControlledExecutor generalWriter = new ControlledExecutor();
        private final ControlledExecutor parentWriter;
        private final Object admissionMonitor;
        private final Map<?, ?> registeredQueues;
        private final List<AsyncRun> workers = new CopyOnWriteArrayList<>();

        private TestController(boolean serial) throws ReflectiveOperationException {
            super(DataType.BLOCK_STORAGE);
            writeExecutor = generalWriter;
            if (serial) {
                serialWriteExecutor = new ControlledExecutor();
            }
            parentWriter = serial ? (ControlledExecutor) serialWriteExecutor : generalWriter;
            readExecutor = new ControlledExecutor();
            callbackExecutor = new ControlledExecutor();
            var admission = ADataController.class.getDeclaredField("writeSubmissionLock");
            admission.setAccessible(true);
            admissionMonitor = admission.get(this);
            var queues = ADataController.class.getDeclaredField("scheduledWriteTasks");
            queues.setAccessible(true);
            registeredQueues = (Map<?, ?>) queues.get(this);
        }

        private CompletableFuture<Void> parent(LocationKey scope, Runnable body) {
            return scheduleBlockRecordWriteWithReceipt(
                    scope, record(DataScope.BLOCK_RECORD, PARENT_LOCATION, "parent"), body);
        }

        private CompletableFuture<Void> child(LocationKey scope, String location, String name, Runnable body) {
            return scheduleWriteTaskWithCompletion(scope, record(DataScope.BLOCK_DATA, location, name), body, true);
        }

        private CompletableFuture<Void> snapshot(LocationKey scope) {
            return getCurrentWriteCompletion(scope);
        }

        private CompletableFuture<Void> filteredSnapshot(LocationKey scope) {
            return getCurrentWriteCompletion(scope::equals);
        }

        private boolean scopeIdle(LocationKey scope) {
            return runIfWriteScopesIdle(scope::equals, () -> {});
        }

        private boolean allIdle() {
            return runIfAllWriteWorkIdle(() -> {});
        }

        private void abort(LocationKey scope) {
            abortScopeTask(scope);
        }

        private CompletableFuture<Boolean> checkCancellationCallback(CompletableFuture<?> future, LocationKey scope) {
            var queue = registeredQueues.get(scope);
            assertNotNull(queue);
            return future.handle((ignored, failure) -> {
                assertFalse(Thread.holdsLock(admissionMonitor), "Receipt callbacks must run outside admission lock");
                assertFalse(Thread.holdsLock(queue), "Receipt callbacks must run outside the scoped queue monitor");
                assertTrue(isShuttingDown());
                assertThrows(IllegalStateException.class, () -> parent(scope, () -> {}));
                return true;
            });
        }

        private AsyncRun interruptShutdown() {
            return startAsync(() -> {
                // Exercise the real interrupted-drain path without waiting for its 120-second deadline.
                Thread.currentThread().interrupt();
                shutdown();
                assertTrue(Thread.currentThread().isInterrupted(), "Shutdown must preserve the interruption");
            });
        }

        private AsyncRun startAsync(Runnable body) {
            var worker = new AsyncRun(body);
            workers.add(worker);
            return worker;
        }

        @Override
        public void close() throws InterruptedException {
            readExecutor.shutdownNow();
            callbackExecutor.shutdownNow();
            generalWriter.shutdownNow();
            if (serialWriteExecutor != null) {
                serialWriteExecutor.shutdownNow();
            }
            workers.forEach(worker -> worker.thread.interrupt());
            for (var worker : workers) {
                worker.thread.join(5000L);
                assertFalse(worker.thread.isAlive(), "Controlled scoped writer did not stop");
            }
        }
    }

    /** Accepted dispatch is retained outside nominal pool activity, as with a delayed fallback executor. */
    private static final class ControlledExecutor extends ThreadPoolExecutor {
        private final LinkedBlockingQueue<Runnable> accepted = new LinkedBlockingQueue<>();

        private ControlledExecutor() {
            super(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
        }

        @Override
        public void execute(Runnable command) {
            if (isShutdown()) {
                throw new RejectedExecutionException("controlled scoped executor is shut down");
            }
            accepted.add(command);
        }

        private Runnable nextTask() {
            var command = accepted.poll();
            assertNotNull(command, "Expected an accepted scoped write dispatch");
            return command;
        }
    }

    private static final class AsyncRun {
        private final CompletableFuture<Void> completion = new CompletableFuture<>();
        private final Thread thread;

        private AsyncRun(Runnable body) {
            thread = new Thread(
                    () -> {
                        try {
                            body.run();
                            completion.complete(null);
                        } catch (Throwable failure) {
                            completion.completeExceptionally(failure);
                        }
                    },
                    "scoped-shutdown-test");
            thread.setDaemon(true);
            thread.start();
        }

        private void awaitCompletion() throws Exception {
            completion.get(5, TimeUnit.SECONDS);
            thread.join(5000L);
            assertFalse(thread.isAlive(), "Controlled scoped writer did not stop");
        }
    }
}
