package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ADataControllerBlockRecordReceiptTest {

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void parentReceiptReportsItsOwnOutcomeBeforeTheSharedQueueDrains(boolean parentFails) throws Exception {
        var releaseWriter = new CountDownLatch(1);
        var releaseLaterWrite = new CountDownLatch(1);
        try (var controller = new TestController()) {
            var writerStarted = new CountDownLatch(1);
            controller.blockWriter(writerStarted, releaseWriter);
            assertTrue(writerStarted.await(5, TimeUnit.SECONDS));

            var scope = new LocationKey(DataScope.NONE, "world;0:64:0");
            var olderFailure = new IllegalStateException("older metadata failed");
            var parentFailure = new IllegalStateException("parent write failed");
            controller.schedule(scope, record(DataScope.BLOCK_DATA, "older"), () -> {
                throw olderFailure;
            });
            var receipt = controller.receipt(scope, record(DataScope.BLOCK_RECORD, "parent"), () -> {
                if (parentFails) {
                    throw parentFailure;
                }
            });
            var laterWriteStarted = new CountDownLatch(1);
            controller.schedule(scope, record(DataScope.BLOCK_DATA, "later"), () -> {
                laterWriteStarted.countDown();
                await(releaseLaterWrite);
            });
            var aggregate = controller.currentCompletion(scope);
            assertFalse(receipt.isDone());

            releaseWriter.countDown();
            assertTrue(laterWriteStarted.await(5, TimeUnit.SECONDS));
            if (parentFails) {
                var failure = assertThrows(ExecutionException.class, () -> receipt.get(5, TimeUnit.SECONDS));
                assertSame(parentFailure, failure.getCause());
            } else {
                receipt.get(5, TimeUnit.SECONDS);
            }
            assertFalse(aggregate.isDone());

            releaseLaterWrite.countDown();
            var failure = assertThrows(ExecutionException.class, () -> aggregate.get(5, TimeUnit.SECONDS));
            assertSame(olderFailure, failure.getCause());
            assertEquals(0, controller.getPendingWriteTaskCount());
            assertTrue(controller.hasObservedWriteFailure());
        } finally {
            releaseWriter.countDown();
            releaseLaterWrite.countDown();
        }
    }

    @Test
    void individualReceiptRejectsCompactedChildWritesBeforeRegisteringAQueue() {
        try (var controller = new TestController()) {
            var scope = new LocationKey(DataScope.NONE, "world;0:64:0");
            assertThrows(
                    IllegalArgumentException.class,
                    () -> controller.receipt(scope, record(DataScope.BLOCK_DATA, "child"), () -> {}));
            assertEquals(0, controller.getPendingWriteTaskCount());
        }
    }

    private static RecordKey record(DataScope scope, String name) {
        var key = new RecordKey(scope);
        key.addCondition(FieldKey.LOCATION, "world;0:64:0");
        if (scope == DataScope.BLOCK_DATA) {
            key.addCondition(FieldKey.DATA_KEY, name);
        }
        return key;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for controlled write release");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static final class TestController extends ADataController implements AutoCloseable {
        private TestController() {
            super(DataType.BLOCK_STORAGE);
            writeExecutor = Executors.newSingleThreadExecutor();
        }

        private void schedule(LocationKey scope, RecordKey key, Runnable task) {
            scheduleWriteTaskWithCompletion(scope, key, task, true);
        }

        private CompletableFuture<Void> receipt(LocationKey scope, RecordKey key, Runnable task) {
            return scheduleBlockRecordWriteWithReceipt(scope, key, task);
        }

        private CompletableFuture<Void> currentCompletion(LocationKey scope) {
            return getCurrentWriteCompletion(scope);
        }

        private void blockWriter(CountDownLatch started, CountDownLatch release) {
            writeExecutor.submit(() -> {
                started.countDown();
                await(release);
            });
        }

        @Override
        public void close() {
            writeExecutor.shutdownNow();
        }
    }
}
