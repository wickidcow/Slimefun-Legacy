package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ADataControllerRejectedSubmissionTest {

    @ParameterizedTest
    @CsvSource({
        "false, aggregate",
        "false, individual",
        "false, typed",
        "true, aggregate",
        "true, individual",
        "true, typed"
    })
    void rejectedQueueDoesNotTrapItsRetry(boolean serial, String receiptMode) throws Exception {
        try (var controller = new TestController(serial)) {
            var scope = new LocationKey(DataScope.NONE, "world;0:64:0");
            var record = new RecordKey(
                    serial || !receiptMode.equals("aggregate") ? DataScope.BLOCK_RECORD : DataScope.BLOCK_DATA);
            record.addCondition(FieldKey.LOCATION, "world;0:64:0");
            var rejectedBodyRan = new AtomicBoolean();
            var successfulWrites = new AtomicInteger();

            assertThrows(
                    RejectedExecutionException.class,
                    () -> controller.schedule(scope, record, () -> rejectedBodyRan.set(true), receiptMode));

            // A queue that no executor accepted must not remain discoverable.
            // Otherwise the next save appends to it and can never execute.
            assertEquals(0, controller.getPendingWriteTaskCount());
            assertTrue(controller.currentCompletion(scope).isDone());
            assertFalse(rejectedBodyRan.get());
            assertTrue(controller.hasObservedWriteFailure());

            controller
                    .schedule(scope, record, successfulWrites::incrementAndGet, receiptMode)
                    .get(5, TimeUnit.SECONDS);
            assertEquals(1, successfulWrites.get());
            assertFalse(rejectedBodyRan.get());
            // An individual receipt settles before the shared queue finishes its cleanup.
            controller.currentCompletion(scope).get(5, TimeUnit.SECONDS);
            assertEquals(0, controller.getPendingWriteTaskCount());
        }
    }

    private static final class TestController extends ADataController implements AutoCloseable {
        private TestController(boolean serial) {
            super(DataType.BLOCK_STORAGE);
            writeExecutor = serial
                    ? Executors.newSingleThreadExecutor()
                    : new RejectOnceExecutor(Executors.newSingleThreadExecutor());
            if (serial) {
                serialWriteExecutor = new RejectOnceExecutor(Executors.newSingleThreadExecutor());
            }
        }

        private CompletableFuture<Void> schedule(LocationKey scope, RecordKey key, Runnable task, String receiptMode) {
            return switch (receiptMode) {
                case "individual" -> scheduleBlockRecordWriteWithReceipt(scope, key, task);
                case "typed" ->
                    scheduleBlockRecordWriteWithExecutionReceipt(scope, key, task)
                            .completion();
                case "aggregate" -> scheduleWriteTaskWithCompletion(scope, key, task, true);
                default -> throw new IllegalArgumentException("Unknown receipt mode: " + receiptMode);
            };
        }

        private CompletableFuture<Void> currentCompletion(LocationKey scope) {
            return getCurrentWriteCompletion(scope);
        }

        @Override
        public void close() {
            writeExecutor.shutdownNow();
            if (serialWriteExecutor != null) {
                serialWriteExecutor.shutdownNow();
            }
        }
    }

    private static final class RejectOnceExecutor extends AbstractExecutorService {
        private final ExecutorService delegate;
        private final AtomicBoolean rejectNext = new AtomicBoolean(true);

        private RejectOnceExecutor(ExecutorService delegate) {
            this.delegate = delegate;
        }

        @Override
        public void execute(Runnable command) {
            if (rejectNext.compareAndSet(true, false)) {
                throw new RejectedExecutionException("controlled executor admission failure");
            }
            delegate.execute(command);
        }

        @Override
        public void shutdown() {
            delegate.shutdown();
        }

        @Override
        public List<Runnable> shutdownNow() {
            return delegate.shutdownNow();
        }

        @Override
        public boolean isShutdown() {
            return delegate.isShutdown();
        }

        @Override
        public boolean isTerminated() {
            return delegate.isTerminated();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            return delegate.awaitTermination(timeout, unit);
        }
    }
}
