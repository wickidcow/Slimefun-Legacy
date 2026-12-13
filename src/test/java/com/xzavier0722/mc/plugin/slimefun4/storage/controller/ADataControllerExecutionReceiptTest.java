package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.withSettings;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.IDataSourceAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.OrdinaryRelocationStore;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.OrdinaryRelocationIntent;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.BlockRecordWriteReceipt;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.BlockRecordWriteReceipt.State;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ADataControllerExecutionReceiptTest {

    @TempDir
    Path directory;

    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void shutdownDistinguishesAClaimedCancellationFromAnUnexecutedParent(boolean serial, boolean recordSet)
            throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var claimedFailure = new CancellationException("the adapter body was entered before it failed");
        var claimedExecutions = new AtomicInteger();
        var unclaimedExecutions = new AtomicInteger();
        try (var controller = new TestController(serial)) {
            try {
                var claimed = controller.parent(recordSet, () -> {
                    claimedExecutions.incrementAndGet();
                    started.countDown();
                    await(release);
                    throw claimedFailure;
                });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                var unclaimed = controller.parent(false, unclaimedExecutions::incrementAndGet);
                assertEquals(State.CLAIMED, claimed.state());
                assertTrue(claimed.wasClaimed());
                assertEquals(State.QUEUED, unclaimed.state());
                assertFalse(unclaimed.wasClaimed());

                // Caller-side observation cancellation must not retire the running write or forge its result.
                assertTrue(claimed.outcome().cancel(false));
                assertTrue(claimed.completion().complete(null));
                assertFalse(claimed.outcome().isDone());
                assertFalse(claimed.completion().isDone());

                var stopped = new CompletableFuture<Void>();
                var stopper = new Thread(
                        () -> {
                            try {
                                Thread.currentThread().interrupt();
                                controller.shutdown();
                                assertTrue(Thread.currentThread().isInterrupted());
                                stopped.complete(null);
                            } catch (Throwable failure) {
                                stopped.completeExceptionally(failure);
                            }
                        },
                        "typed-receipt-shutdown");
                stopper.setDaemon(true);
                stopper.start();
                try {
                    stopped.get(5, TimeUnit.SECONDS);
                } finally {
                    stopper.join(5000L);
                }
                assertFalse(stopper.isAlive());

                var neverRan = unclaimed.outcome().get(5, TimeUnit.SECONDS);
                assertEquals(State.NOT_EXECUTED, neverRan.state());
                assertFalse(neverRan.wasClaimed());
                assertEquals(0, unclaimedExecutions.get());
                assertEquals(State.CLAIMED, claimed.state());
                assertFalse(claimed.outcome().isDone());
                assertEquals(1, controller.getPendingWriteTaskCount());
                assertTrue(controller.isDestroyed());
                assertFalse(controller.wasLastShutdownClean());
                assertThrows(IllegalStateException.class, () -> controller.parent(false, () -> {}));

                release.countDown();
                var ranAndFailed = claimed.outcome().get(5, TimeUnit.SECONDS);
                assertEquals(State.FAILED, ranAndFailed.state());
                assertTrue(ranAndFailed.wasClaimed());
                assertSame(claimedFailure, ranAndFailed.failure());
                assertEquals(State.FAILED, claimed.state());
                assertEquals(1, claimedExecutions.get());
                controller.awaitWriters();
                assertEquals(0, controller.getPendingWriteTaskCount());
                assertTrue(controller.hasObservedWriteFailure());
                assertFalse(controller.wasLastShutdownClean());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void stagedRelocationUsesExactParentReceiptAndNoLegacyAdapterWrite() throws Exception {
        try (var controller = new TestController(true)) {
            var capable = mock(IDataSourceAdapter.class, withSettings().extraInterfaces(OrdinaryRelocationStore.class));
            controller.replaceAdapter(capable);
            var intent = stagedIntent();
            var prepared = OrdinaryRelocationJournal.prepare(directory, intent);
            var receipt = controller.staged(prepared);
            assertEquals(
                    State.RETURNED, receipt.outcome().get(5, TimeUnit.SECONDS).state());
            verify((OrdinaryRelocationStore) capable).relocateOrdinaryBlock(intent);
            verifyNoMoreInteractions(capable);
        }
    }

    @Test
    void unsupportedAdapterRefusesStagedRelocationBeforeQueueAdmission() throws Exception {
        try (var controller = new TestController(false)) {
            var prepared = OrdinaryRelocationJournal.prepare(directory, stagedIntent());
            assertThrows(UnsupportedOperationException.class, () -> controller.staged(prepared));
            assertEquals(0, controller.getPendingWriteTaskCount());
            verifyNoMoreInteractions(controller.adapter);
        }
    }

    @Test
    void lostJournalBeforeClaimFailsWithoutInvokingRelocationAdapter() throws Exception {
        var claimed = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var controller = new TestController(false)) {
            try {
                var adapter =
                        mock(IDataSourceAdapter.class, withSettings().extraInterfaces(OrdinaryRelocationStore.class));
                controller.replaceAdapter(adapter);
                var blocker = controller.parent(false, () -> {
                    claimed.countDown();
                    await(release);
                });
                assertTrue(claimed.await(5, TimeUnit.SECONDS));
                var intent = stagedIntent();
                var prepared = OrdinaryRelocationJournal.prepare(directory, intent);
                var staged = controller.staged(prepared);
                assertEquals(State.QUEUED, staged.state());
                Files.delete(directory.resolve(intent.id() + ".intent"));
                release.countDown();
                assertEquals(
                        State.RETURNED,
                        blocker.outcome().get(5, TimeUnit.SECONDS).state());
                var outcome = staged.outcome().get(5, TimeUnit.SECONDS);
                assertEquals(State.FAILED, outcome.state());
                assertTrue(outcome.wasClaimed());
                verifyNoMoreInteractions(adapter);
            } finally {
                release.countDown();
            }
        }
    }

    private static OrdinaryRelocationIntent stagedIntent() {
        return OrdinaryRelocationIntent.capture(
                UUID.randomUUID(),
                "world;0:64:0",
                "world;32:64:0",
                "world;0:0",
                "world;2:0",
                "MACHINE",
                Map.of("owner", "owner"),
                Map.of(4, new byte[] {1, 2, 3}));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for controlled writer release");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private static final class TestController extends ADataController implements AutoCloseable {
        private final IDataSourceAdapter<?> adapter = mock(IDataSourceAdapter.class);
        private final LocationKey scope = new LocationKey(DataScope.NONE, "world;0:64:0");

        private TestController(boolean serial) throws ReflectiveOperationException {
            super(DataType.BLOCK_STORAGE);
            writeExecutor = Executors.newSingleThreadExecutor();
            if (serial) {
                serialWriteExecutor = Executors.newSingleThreadExecutor();
            }
            readExecutor = Executors.newSingleThreadExecutor();
            callbackExecutor = Executors.newSingleThreadExecutor();
            var field = ADataController.class.getDeclaredField("dataAdapter");
            field.setAccessible(true);
            field.set(this, adapter);
        }

        private void replaceAdapter(IDataSourceAdapter<?> replacement) throws ReflectiveOperationException {
            var field = ADataController.class.getDeclaredField("dataAdapter");
            field.setAccessible(true);
            field.set(this, replacement);
        }

        private BlockRecordWriteReceipt staged(OrdinaryRelocationJournal.PreparedIntent prepared) {
            return submitStagedOrdinaryRelocation(prepared);
        }

        private BlockRecordWriteReceipt parent(boolean recordSet, Runnable body) {
            var key = new RecordKey(DataScope.BLOCK_RECORD);
            key.addCondition(FieldKey.LOCATION, "world;0:64:0");
            if (recordSet) {
                var values = new RecordSet();
                doAnswer(invocation -> {
                            assertSame(key, invocation.getArgument(0));
                            assertSame(values, invocation.getArgument(1));
                            body.run();
                            return null;
                        })
                        .when(adapter)
                        .setData(key, values);
                return scheduleBlockRecordWriteWithExecutionReceipt(scope, key, values);
            }
            return scheduleBlockRecordWriteWithExecutionReceipt(scope, key, body);
        }

        private void awaitWriters() throws InterruptedException {
            for (ExecutorService writer : writers()) {
                assertTrue(writer.awaitTermination(5, TimeUnit.SECONDS));
            }
        }

        private ExecutorService[] writers() {
            return serialWriteExecutor == null
                    ? new ExecutorService[] {writeExecutor}
                    : new ExecutorService[] {writeExecutor, serialWriteExecutor};
        }

        @Override
        public void close() throws InterruptedException {
            readExecutor.shutdownNow();
            callbackExecutor.shutdownNow();
            for (ExecutorService writer : writers()) {
                writer.shutdownNow();
            }
            awaitWriters();
        }
    }
}
