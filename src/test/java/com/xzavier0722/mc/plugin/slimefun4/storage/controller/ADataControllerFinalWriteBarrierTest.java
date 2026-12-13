package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.IDataSourceAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ADataControllerFinalWriteBarrierTest {

    @Test
    void finalBarrierRefusesAnActiveGenericWrite() throws Exception {
        var controller = new TestController();
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var finished = new CountDownLatch(1);

        try {
            controller.scheduleGeneric(() -> {
                started.countDown();
                await(release);
                finished.countDown();
            });

            assertTrue(started.await(5, TimeUnit.SECONDS));
            var actionRan = new AtomicBoolean();
            assertFalse(controller.runFinalWriteGate(() -> actionRan.set(true)));
            assertFalse(actionRan.get());

            release.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
            assertTrue(waitForFinalGate(controller, actionRan));
            assertTrue(actionRan.get());
        } finally {
            release.countDown();
            controller.closeExecutors();
        }
    }

    @Test
    void genericWriteSubmissionWaitsUntilFinalBarrierReleases() throws Exception {
        var controller = new TestController();
        var gateEntered = new CountDownLatch(1);
        var releaseGate = new CountDownLatch(1);
        var writeRan = new CountDownLatch(1);

        try {
            CompletableFuture<Boolean> gate = CompletableFuture.supplyAsync(() -> controller.runFinalWriteGate(() -> {
                gateEntered.countDown();
                await(releaseGate);
            }));
            assertTrue(gateEntered.await(5, TimeUnit.SECONDS));

            CompletableFuture<Void> submit =
                    CompletableFuture.runAsync(() -> controller.scheduleGeneric(writeRan::countDown));
            assertFalse(writeRan.await(150, TimeUnit.MILLISECONDS));

            releaseGate.countDown();
            assertTrue(gate.get(5, TimeUnit.SECONDS));
            submit.get(5, TimeUnit.SECONDS);
            assertTrue(writeRan.await(5, TimeUnit.SECONDS));
        } finally {
            releaseGate.countDown();
            controller.closeExecutors();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void directWritesAreVisibleToBothSnapshotsAndIdleGates(boolean delete) throws Exception {
        var controller = new TestController();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var callerThread = new java.util.concurrent.atomic.AtomicReference<Thread>();
        var adapter = mock(IDataSourceAdapter.class);
        var key = new RecordKey(DataScope.BLOCK_RECORD);
        var data = new RecordSet();
        controller.installAdapter(adapter);
        var body = (Runnable) () -> {
            assertSame(callerThread.get(), Thread.currentThread());
            started.countDown();
            await(release);
        };
        if (delete) {
            doAnswer(invocation -> {
                        body.run();
                        return null;
                    })
                    .when(adapter)
                    .deleteData(key);
        } else {
            doAnswer(invocation -> {
                        body.run();
                        return null;
                    })
                    .when(adapter)
                    .setData(key, data);
        }
        try {
            var write = CompletableFuture.runAsync(() -> {
                callerThread.set(Thread.currentThread());
                controller.direct(delete, key, data);
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertEquals(1, controller.getPendingWriteTaskCount());
            var exact = controller.exactSnapshot();
            var filtered = controller.filteredSnapshot();
            assertFalse(exact.isDone());
            assertFalse(filtered.isDone());
            assertFalse(controller.scopeIdle());
            assertFalse(controller.runFinalWriteGate(() -> {}));
            release.countDown();
            write.get(5, TimeUnit.SECONDS);
            exact.get(5, TimeUnit.SECONDS);
            filtered.get(5, TimeUnit.SECONDS);
            assertEquals(0, controller.getPendingWriteTaskCount());
            assertTrue(controller.scopeIdle());
            assertTrue(controller.runFinalWriteGate(() -> {}));
        } finally {
            release.countDown();
            controller.closeExecutors();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void directFailuresPropagateUnchangedAndRetireRegistration(boolean delete) throws Exception {
        var controller = new TestController();
        var adapter = mock(IDataSourceAdapter.class);
        var key = new RecordKey(DataScope.BLOCK_RECORD);
        var data = new RecordSet();
        var failure = new IllegalStateException("direct adapter failure");
        controller.installAdapter(adapter);
        if (delete) {
            doAnswer(invocation -> {
                        throw failure;
                    })
                    .when(adapter)
                    .deleteData(key);
        } else {
            doAnswer(invocation -> {
                        throw failure;
                    })
                    .when(adapter)
                    .setData(key, data);
        }
        try {
            assertSame(failure, assertThrows(IllegalStateException.class, () -> controller.direct(delete, key, data)));
            assertTrue(controller.hasObservedWriteFailure());
            assertFalse(controller.wasLastShutdownClean());
            assertEquals(0, controller.getPendingWriteTaskCount());
            assertTrue(controller.exactSnapshot().isDone());
            assertTrue(controller.filteredSnapshot().isDone());
            assertTrue(controller.scopeIdle());
        } finally {
            controller.closeExecutors();
        }
    }

    private static boolean waitForFinalGate(TestController controller, AtomicBoolean actionRan) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (controller.runFinalWriteGate(() -> actionRan.set(true))) {
                return true;
            }
            Thread.sleep(10L);
        }
        return false;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for test latch");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static final class TestController extends ADataController {
        private TestController() {
            super(DataType.BLOCK_STORAGE);
            readExecutor = Executors.newSingleThreadExecutor();
            writeExecutor = new ThreadPoolExecutor(
                    1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
            callbackExecutor = Executors.newSingleThreadExecutor();
        }

        private void scheduleGeneric(Runnable task) {
            scheduleWriteTask(task);
        }

        private boolean runFinalWriteGate(Runnable action) {
            return runIfAllWriteWorkIdle(action);
        }

        private void installAdapter(IDataSourceAdapter<?> adapter) throws ReflectiveOperationException {
            var field = ADataController.class.getDeclaredField("dataAdapter");
            field.setAccessible(true);
            field.set(this, adapter);
        }

        private void direct(boolean delete, RecordKey key, RecordSet data) {
            if (delete) {
                deleteData(key);
            } else {
                setData(key, data);
            }
        }

        private CompletableFuture<Void> exactSnapshot() {
            return getCurrentWriteCompletion(new LocationKey(DataScope.NONE, "world;0:64:0"));
        }

        private CompletableFuture<Void> filteredSnapshot() {
            return getCurrentWriteCompletion(scope -> false);
        }

        private boolean scopeIdle() {
            return runIfWriteScopesIdle(scope -> false, () -> {});
        }

        private void closeExecutors() {
            readExecutor.shutdownNow();
            writeExecutor.shutdownNow();
            callbackExecutor.shutdownNow();
        }
    }
}
