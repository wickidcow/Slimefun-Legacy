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
import com.xzavier0722.mc.plugin.slimefun4.storage.common.ScopeKey;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ADataControllerGenericWriteTest {

    private static final ScopeKey SCOPE = new LocationKey(DataScope.NONE, "world;0:64:0");

    @Test
    void legacySubmissionsRemainOrderedAndBlockEverySnapshotAndIdleGate() throws Exception {
        var executor = new ControlledExecutor();
        try (var controller = new TestController(executor)) {
            var executions = new ArrayList<Integer>();
            controller.submitLegacy(() -> executions.add(1));
            controller.submitLegacy(() -> executions.add(2));

            assertEquals(2, controller.getPendingWriteTaskCount());
            assertEquals(0, executor.getActiveCount());
            assertTrue(executor.getQueue().isEmpty());
            var locationSnapshot = controller.snapshot(SCOPE);
            var emptyFilterSnapshot = controller.snapshot(scope -> false);
            var actionRan = new AtomicBoolean();
            assertFalse(locationSnapshot.isDone());
            assertFalse(emptyFilterSnapshot.isDone());
            assertFalse(controller.scopedIdle(scope -> false, () -> actionRan.set(true)));
            assertFalse(controller.allIdle(() -> actionRan.set(true)));
            assertFalse(actionRan.get());

            var first = executor.nextTask();
            first.run();
            first.run();
            assertEquals(List.of(1), executions);
            assertEquals(1, controller.getPendingWriteTaskCount());
            assertFalse(locationSnapshot.isDone());
            assertFalse(emptyFilterSnapshot.isDone());

            executor.nextTask().run();
            assertEquals(List.of(1, 2), executions);
            locationSnapshot.get(5, TimeUnit.SECONDS);
            emptyFilterSnapshot.get(5, TimeUnit.SECONDS);
            assertEquals(0, controller.getPendingWriteTaskCount());
            assertTrue(controller.scopedIdle(scope -> false, () -> actionRan.set(true)));
            assertTrue(actionRan.get());
            assertTrue(controller.allIdle(() -> {}));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void bodyFailureSettlesReceiptsOnlyAfterFailureAccounting(boolean error) throws Exception {
        var executor = new ControlledExecutor();
        try (var controller = new TestController(executor)) {
            Throwable failure = error
                    ? new AssertionError("controlled generic body error")
                    : new IllegalStateException("controlled generic body failure");
            var receipt = controller.submit(() -> throwUnchecked(failure));
            var snapshot = controller.snapshot(SCOPE);
            var callback = receipt.handle((ignored, thrown) -> controller.hasObservedWriteFailure()
                    && !controller.wasLastShutdownClean()
                    && controller.getPendingWriteTaskCount() == 0
                    && !Thread.holdsLock(controller.admissionMonitor));

            executor.nextTask().run();

            assertSame(failure, failureOf(receipt));
            assertSame(failure, failureOf(snapshot));
            assertTrue(callback.get(5, TimeUnit.SECONDS));
            assertTrue(controller.hasObservedWriteFailure());
            assertFalse(controller.wasLastShutdownClean());
        }
    }

    @Test
    void completingAndCancellingCallerReceiptsCannotRetireOrSuppressWrites() throws Exception {
        var executor = new ControlledExecutor();
        try (var controller = new TestController(executor)) {
            var executions = new AtomicInteger();
            var failure = new IllegalStateException("actual outcome survives caller completion");
            var completedByCaller = controller.submit(() -> {
                executions.incrementAndGet();
                throw failure;
            });
            var cancelledByCaller = controller.submit(executions::incrementAndGet);
            var snapshot = controller.snapshot(scope -> false);

            assertTrue(completedByCaller.complete(null));
            assertTrue(cancelledByCaller.cancel(true));
            assertEquals(2, controller.getPendingWriteTaskCount());
            assertFalse(snapshot.isDone());
            assertFalse(controller.snapshot(SCOPE).isDone());
            assertFalse(controller.allIdle(() -> {}));

            executor.nextTask().run();
            assertEquals(1, controller.getPendingWriteTaskCount());
            assertFalse(snapshot.isDone());
            executor.nextTask().run();

            assertEquals(2, executions.get());
            assertEquals(0, controller.getPendingWriteTaskCount());
            assertSame(failure, failureOf(snapshot));
            assertFalse(completedByCaller.isCompletedExceptionally());
            assertTrue(cancelledByCaller.isCancelled());
            assertTrue(controller.hasObservedWriteFailure());
        }
    }

    @Test
    void inlineBodyAndItsSnapshotContinuationRunOutsideAdmissionMonitor() throws Exception {
        var executor = new ControlledExecutor() {
            @Override
            public void execute(Runnable command) {
                command.run();
            }
        };
        try (var controller = new TestController(executor)) {
            var callback = new AtomicReference<CompletableFuture<Boolean>>();
            var receipt = controller.submit(() -> {
                assertFalse(Thread.holdsLock(controller.admissionMonitor));
                assertEquals(1, controller.getPendingWriteTaskCount());
                var snapshot = controller.snapshot(SCOPE);
                assertFalse(snapshot.isDone());
                callback.set(snapshot.handle((ignored, failure) -> !Thread.holdsLock(controller.admissionMonitor)));
            });

            receipt.get(5, TimeUnit.SECONDS);
            assertTrue(callback.get().get(5, TimeUnit.SECONDS));
            assertEquals(0, controller.getPendingWriteTaskCount());
        }
    }

    @Test
    void rejectedUnclaimedLegacyWriteDoesNotTrapItsRetry() throws Exception {
        var rejection = new RejectedExecutionException("controlled generic admission failure");
        var executor = new ControlledExecutor() {
            private final AtomicBoolean rejectNext = new AtomicBoolean(true);

            @Override
            public void execute(Runnable command) {
                if (rejectNext.compareAndSet(true, false)) {
                    throw rejection;
                }
                super.execute(command);
            }
        };
        try (var controller = new TestController(executor)) {
            var rejectedBodyRan = new AtomicBoolean();
            assertSame(
                    rejection,
                    assertThrows(
                            RejectedExecutionException.class,
                            () -> controller.submitLegacy(() -> rejectedBodyRan.set(true))));
            assertEquals(0, controller.getPendingWriteTaskCount());
            assertTrue(controller.snapshot(SCOPE).isDone());
            assertTrue(controller.hasObservedWriteFailure());
            assertFalse(controller.wasLastShutdownClean());

            var retryRan = new AtomicBoolean();
            var retry = controller.submit(() -> retryRan.set(true));
            executor.nextTask().run();
            retry.get(5, TimeUnit.SECONDS);

            assertTrue(retryRan.get());
            assertFalse(rejectedBodyRan.get());
            assertEquals(0, controller.getPendingWriteTaskCount());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void dispatchThenRejectionPreservesClaimedBodyOutcome(boolean failBody) throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var rejection = new RejectedExecutionException("executor reported failure after dispatch");
        var bodyFailure = new IllegalStateException("claimed body failed independently");
        var executor = new ControlledExecutor() {
            @Override
            public void execute(Runnable command) {
                startAsync(command);
                await(started);
                throw rejection;
            }
        };
        try (var controller = new TestController(executor)) {
            try {
                assertSame(
                        rejection,
                        assertThrows(
                                RejectedExecutionException.class,
                                () -> controller.submitLegacy(() -> {
                                    started.countDown();
                                    await(release);
                                    if (failBody) {
                                        throw bodyFailure;
                                    }
                                })));
                var actualOutcome = controller.snapshot(SCOPE);
                assertEquals(1, controller.getPendingWriteTaskCount());
                assertFalse(actualOutcome.isDone());
                assertTrue(controller.hasObservedWriteFailure());
                assertFalse(controller.wasLastShutdownClean());

                release.countDown();
                if (failBody) {
                    assertSame(bodyFailure, failureOf(actualOutcome));
                } else {
                    actualOutcome.get(5, TimeUnit.SECONDS);
                }
                assertEquals(0, controller.getPendingWriteTaskCount());
            } finally {
                release.countDown();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void gracefulShutdownRunsAcceptedBodyAndRetainsExistingNestedChecks(boolean nestedCheck) throws Exception {
        var executor = new ControlledExecutor();
        try (var controller = new TestController(executor)) {
            var bodyRan = new AtomicBoolean();
            var receipt = controller.submit(() -> {
                bodyRan.set(true);
                if (nestedCheck) {
                    controller.requireOpen();
                }
            });
            var shutdown = executor.startAsync(controller::shutdown);
            await(controller.shutdownStarted);
            assertTrue(controller.isShuttingDown());
            assertThrows(IllegalStateException.class, () -> controller.submit(() -> {}));
            assertEquals(1, controller.getPendingWriteTaskCount());

            executor.nextTask().run();
            if (nestedCheck) {
                assertInstanceOf(IllegalStateException.class, failureOf(receipt));
            } else {
                receipt.get(5, TimeUnit.SECONDS);
            }
            shutdown.awaitCompletion();

            assertTrue(bodyRan.get());
            assertTrue(controller.isDestroyed());
            assertEquals(0, controller.getPendingWriteTaskCount());
            assertEquals(!nestedCheck, controller.wasLastShutdownClean());
            assertEquals(nestedCheck, controller.hasObservedWriteFailure());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void gracefulShutdownWaitsForFallbackBodyAndRecordsFailureDuringDrain(boolean failBody) throws Exception {
        var executor = new ControlledExecutor();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var failure = new IllegalStateException("generic failure during shutdown");
        try (var controller = new TestController(executor)) {
            try {
                var receipt = controller.submit(() -> {
                    started.countDown();
                    await(release);
                    if (failBody) {
                        throw failure;
                    }
                });
                var worker = executor.startAsync(executor.nextTask());
                await(started);
                assertEquals(0, executor.getActiveCount());
                assertTrue(executor.getQueue().isEmpty());

                var shutdown = executor.startAsync(controller::shutdown);
                await(controller.shutdownStarted);
                assertThrows(TimeoutException.class, () -> shutdown.completion.get(150, TimeUnit.MILLISECONDS));
                assertFalse(receipt.isDone());
                assertEquals(1, controller.getPendingWriteTaskCount());

                release.countDown();
                if (failBody) {
                    assertSame(failure, failureOf(receipt));
                } else {
                    receipt.get(5, TimeUnit.SECONDS);
                }
                worker.awaitCompletion();
                shutdown.awaitCompletion();

                assertTrue(controller.isDestroyed());
                assertEquals(!failBody, controller.wasLastShutdownClean());
                assertEquals(failBody, controller.hasObservedWriteFailure());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void interruptedShutdownAbortsOnlyUnclaimedWriteOutsideAdmissionMonitor() throws Exception {
        var executor = new ControlledExecutor();
        try (var controller = new TestController(executor)) {
            var bodyRan = new AtomicBoolean();
            var receipt = controller.submit(() -> bodyRan.set(true));
            var acceptedTask = executor.nextTask();
            var callback = receipt.handle((ignored, failure) -> !Thread.holdsLock(controller.admissionMonitor)
                    && controller.hasObservedWriteFailure()
                    && controller.getPendingWriteTaskCount() == 0);

            var shutdown = executor.startAsync(() -> {
                Thread.currentThread().interrupt();
                controller.shutdown();
                assertTrue(Thread.currentThread().isInterrupted());
            });
            shutdown.awaitCompletion();

            assertInstanceOf(CancellationException.class, failureOf(receipt));
            assertTrue(callback.get(5, TimeUnit.SECONDS));
            assertFalse(bodyRan.get());
            assertEquals(0, controller.getPendingWriteTaskCount());
            assertTrue(controller.isDestroyed());
            assertFalse(controller.wasLastShutdownClean());
            acceptedTask.run();
            assertFalse(bodyRan.get());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void interruptedShutdownDoesNotSettleAClaimedFallbackWrite(boolean failBody) throws Exception {
        var executor = new ControlledExecutor();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var failure = new IllegalStateException("claimed write finished after shutdown");
        try (var controller = new TestController(executor)) {
            try {
                var receipt = controller.submit(() -> {
                    started.countDown();
                    await(release);
                    if (failBody) {
                        throw failure;
                    }
                });
                var worker = executor.startAsync(executor.nextTask());
                await(started);
                var snapshot = controller.snapshot(SCOPE);
                var shutdown = executor.startAsync(() -> {
                    Thread.currentThread().interrupt();
                    controller.shutdown();
                    assertTrue(Thread.currentThread().isInterrupted());
                });
                shutdown.awaitCompletion();

                assertTrue(executor.isTerminated());
                assertTrue(controller.isDestroyed());
                assertFalse(controller.wasLastShutdownClean());
                assertFalse(controller.hasObservedWriteFailure());
                assertFalse(receipt.isDone());
                assertFalse(snapshot.isDone());
                assertEquals(1, controller.getPendingWriteTaskCount());

                release.countDown();
                if (failBody) {
                    assertSame(failure, failureOf(receipt));
                    assertSame(failure, failureOf(snapshot));
                } else {
                    receipt.get(5, TimeUnit.SECONDS);
                    snapshot.get(5, TimeUnit.SECONDS);
                }
                worker.awaitCompletion();
                assertEquals(0, controller.getPendingWriteTaskCount());
                assertEquals(failBody, controller.hasObservedWriteFailure());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void shutdownCanAbortRegistrationBeforeExecutorAdmissionReturns() throws Exception {
        var admissionEntered = new CountDownLatch(1);
        var releaseAdmission = new CountDownLatch(1);
        var executor = new ControlledExecutor() {
            @Override
            public void execute(Runnable command) {
                admissionEntered.countDown();
                await(releaseAdmission);
                // Model a delayed fallback dispatch even after the nominal pool has terminated.
                command.run();
            }
        };
        try (var controller = new TestController(executor)) {
            try {
                var bodyRan = new AtomicBoolean();
                var receipt = new AtomicReference<CompletableFuture<Void>>();
                var submitter = executor.startAsync(() -> receipt.set(controller.submit(() -> bodyRan.set(true))));
                await(admissionEntered);
                var snapshot = controller.snapshot(SCOPE);
                assertEquals(1, controller.getPendingWriteTaskCount());
                assertFalse(snapshot.isDone());

                var shutdown = executor.startAsync(() -> {
                    Thread.currentThread().interrupt();
                    controller.shutdown();
                });
                shutdown.awaitCompletion();
                assertInstanceOf(CancellationException.class, failureOf(snapshot));
                assertEquals(0, controller.getPendingWriteTaskCount());
                assertFalse(bodyRan.get());

                releaseAdmission.countDown();
                submitter.awaitCompletion();
                assertInstanceOf(CancellationException.class, failureOf(receipt.get()));
                assertFalse(bodyRan.get());
            } finally {
                releaseAdmission.countDown();
            }
        }
    }

    @Test
    void snapshotDoesNotPretendToIncludeScopedWorkSubmittedLaterByGenericBody() throws Exception {
        var executor = new ControlledExecutor();
        try (var controller = new TestController(executor)) {
            var scopedBodyRan = new AtomicBoolean();
            var scopedReceipt = new AtomicReference<CompletableFuture<Void>>();
            controller.submit(() -> scopedReceipt.set(controller.submitScoped(() -> scopedBodyRan.set(true))));
            var earlierSnapshot = controller.snapshot(SCOPE);

            executor.nextTask().run();

            earlierSnapshot.get(5, TimeUnit.SECONDS);
            assertEquals(1, controller.getPendingWriteTaskCount());
            assertFalse(scopedReceipt.get().isDone());
            assertFalse(scopedBodyRan.get());
            var laterSnapshot = controller.snapshot(SCOPE);
            assertFalse(laterSnapshot.isDone());

            executor.nextTask().run();
            scopedReceipt.get().get(5, TimeUnit.SECONDS);
            laterSnapshot.get(5, TimeUnit.SECONDS);
            assertTrue(scopedBodyRan.get());
            assertEquals(0, controller.getPendingWriteTaskCount());
        }
    }

    private static Throwable failureOf(CompletableFuture<?> future) {
        return assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS))
                .getCause();
    }

    private static void throwUnchecked(Throwable failure) {
        if (failure instanceof Error error) {
            throw error;
        }
        throw (RuntimeException) failure;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS), "Timed out waiting for test latch");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private static final class TestController extends ADataController implements AutoCloseable {
        private final ControlledExecutor executor;
        private final Object admissionMonitor;
        private final CountDownLatch shutdownStarted = new CountDownLatch(1);

        private TestController(ControlledExecutor executor) throws ReflectiveOperationException {
            super(DataType.BLOCK_STORAGE);
            this.executor = executor;
            writeExecutor = executor;
            readExecutor = new ControlledExecutor() {
                @Override
                public List<Runnable> shutdownNow() {
                    shutdownStarted.countDown();
                    return super.shutdownNow();
                }
            };
            callbackExecutor = Executors.newSingleThreadExecutor();
            var field = ADataController.class.getDeclaredField("writeSubmissionLock");
            field.setAccessible(true);
            admissionMonitor = field.get(this);
        }

        private void submitLegacy(Runnable body) {
            scheduleWriteTask(body);
        }

        private CompletableFuture<Void> submit(Runnable body) {
            return scheduleWriteTaskWithCompletion(body);
        }

        private CompletableFuture<Void> submitScoped(Runnable body) {
            var record = new RecordKey(DataScope.BLOCK_DATA);
            record.addCondition(FieldKey.LOCATION, "world;0:64:0");
            return scheduleWriteTaskWithCompletion(SCOPE, record, body, true);
        }

        private CompletableFuture<Void> snapshot(ScopeKey scope) {
            return getCurrentWriteCompletion(scope);
        }

        private CompletableFuture<Void> snapshot(Predicate<ScopeKey> filter) {
            return getCurrentWriteCompletion(filter);
        }

        private boolean scopedIdle(Predicate<ScopeKey> filter, Runnable action) {
            return runIfWriteScopesIdle(filter, action);
        }

        private boolean allIdle(Runnable action) {
            return runIfAllWriteWorkIdle(action);
        }

        private void requireOpen() {
            checkDestroy();
        }

        @Override
        public void close() throws InterruptedException {
            readExecutor.shutdownNow();
            callbackExecutor.shutdownNow();
            executor.shutdownNow();
            executor.closeWorkers();
        }
    }

    /**
     * Captures accepted work outside the nominal pool, like the production rejection handler's fallback execution.
     * Pool activity and termination intentionally do not account for captured tasks or explicitly started workers.
     */
    private static class ControlledExecutor extends ThreadPoolExecutor {
        private final LinkedBlockingQueue<Runnable> accepted = new LinkedBlockingQueue<>();
        private final List<AsyncRun> workers = new CopyOnWriteArrayList<>();

        private ControlledExecutor() {
            super(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
        }

        @Override
        public void execute(Runnable command) {
            if (isShutdown()) {
                throw new RejectedExecutionException("controlled executor is shut down");
            }
            accepted.add(command);
        }

        final Runnable nextTask() throws InterruptedException {
            var command = accepted.poll(5, TimeUnit.SECONDS);
            assertNotNull(command, "Expected an accepted write task");
            return command;
        }

        final AsyncRun startAsync(Runnable body) {
            var worker = new AsyncRun(body);
            workers.add(worker);
            return worker;
        }

        private void closeWorkers() throws InterruptedException {
            workers.forEach(worker -> worker.thread.interrupt());
            for (var worker : workers) {
                worker.thread.join(5000L);
                assertFalse(worker.thread.isAlive(), "Controlled worker did not stop");
            }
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
                    "generic-write-test");
            thread.setDaemon(true);
            thread.start();
        }

        private void awaitCompletion() throws Exception {
            completion.get(5, TimeUnit.SECONDS);
            thread.join(5000L);
            assertFalse(thread.isAlive(), "Controlled worker did not stop");
        }
    }
}
