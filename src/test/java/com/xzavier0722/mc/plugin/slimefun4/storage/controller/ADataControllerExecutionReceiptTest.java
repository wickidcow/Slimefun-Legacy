package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.IDataSourceAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.OrdinaryRelocationStore;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.OrdinaryRelocationIntent;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.BlockRecordWriteReceipt;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.BlockRecordWriteReceipt.State;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.DelayedTask;
import io.github.thebusybiscuit.slimefun4.core.config.SlimefunDatabaseManager;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelCheckpointHandoff;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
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
            var fence = controller.fence(intent.source(), intent.target()).orElseThrow();
            var receipt = controller.staged(prepared, fence);
            assertEquals(
                    State.RETURNED, receipt.outcome().get(5, TimeUnit.SECONDS).state());
            controller.drain(intent.source());
            assertThrows(IllegalStateException.class, () -> controller.staged(prepared, fence));
            fence.close();
            verify((OrdinaryRelocationStore) capable).relocateOrdinaryBlock(intent);
            verifyNoMoreInteractions(capable);
        }
    }

    @Test
    void unsupportedAdapterRefusesStagedRelocationBeforeQueueAdmission() throws Exception {
        try (var controller = new TestController(false)) {
            var intent = stagedIntent();
            var prepared = OrdinaryRelocationJournal.prepare(directory, intent);
            var fence = controller.fence(intent.source(), intent.target()).orElseThrow();
            assertThrows(UnsupportedOperationException.class, () -> controller.staged(prepared, fence));
            fence.close();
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
                var blocker = controller.parentAt("world;96:64:0", () -> {
                    claimed.countDown();
                    await(release);
                });
                assertTrue(claimed.await(5, TimeUnit.SECONDS));
                var intent = stagedIntent();
                var prepared = OrdinaryRelocationJournal.prepare(directory, intent);
                var fence = controller.fence(intent.source(), intent.target()).orElseThrow();
                var staged = controller.staged(prepared, fence);
                assertEquals(State.QUEUED, staged.state());
                Files.delete(directory.resolve(intent.id() + ".intent"));
                release.countDown();
                assertEquals(
                        State.RETURNED,
                        blocker.outcome().get(5, TimeUnit.SECONDS).state());
                var outcome = staged.outcome().get(5, TimeUnit.SECONDS);
                assertEquals(State.FAILED, outcome.state());
                assertTrue(outcome.wasClaimed());
                assertThrows(IllegalStateException.class, fence::close);
                assertTrue(controller.fence(intent.source(), intent.target()).isEmpty());
                verifyNoMoreInteractions(adapter);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void endpointFenceRejectsNewScopedGenericAndDirectWritersWithoutBlockingUnrelatedOwners() throws Exception {
        try (var controller = new TestController(false)) {
            var fence = controller.fence("world;0:64:0", "world;32:64:0").orElseThrow();
            assertEquals(1, controller.getPendingWriteTaskCount());
            assertThrows(IllegalStateException.class, () -> controller.parentAt("world;0:64:0", () -> {}));
            assertThrows(IllegalStateException.class, () -> controller.parentAt("world;32:64:0", () -> {}));
            assertThrows(IllegalStateException.class, () -> controller.generic(() -> {}));
            assertThrows(IllegalStateException.class, controller::direct);
            assertTrue(controller.fence("world;0:64:0", "world;64:64:0").isEmpty());
            var other = controller.fence("world;64:64:0", "world;96:64:0").orElseThrow();
            other.close();
            var unrelated = controller.parentAt("world;128:64:0", () -> {});
            assertEquals(
                    State.RETURNED, unrelated.outcome().get(5, TimeUnit.SECONDS).state());
            fence.close();
            assertEquals(
                    State.RETURNED,
                    controller
                            .parentAt("world;0:64:0", () -> {})
                            .outcome()
                            .get(5, TimeUnit.SECONDS)
                            .state());
        }
    }

    @Test
    void moveIdleGateRecognizesClaimedSourceAndTargetWritesButAllowsDisjointLocations() throws Exception {
        var running = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var controller = new TestController(false)) {
            try {
                var busy = controller.parentAt("world;32:64:0", () -> {
                    running.countDown();
                    await(release);
                });
                assertTrue(running.await(5, TimeUnit.SECONDS));
                assertFalse(controller.moveScopeIdle("world;0:64:0", "world;32:64:0"));
                assertFalse(controller.moveScopeIdle("world;32:64:0", "world;64:64:0"));
                assertTrue(controller.moveScopeIdle("world;96:64:0", "world;128:64:0"));
                release.countDown();
                assertEquals(State.RETURNED, busy.outcome().get(5, TimeUnit.SECONDS).state());
                controller.drain("world;32:64:0");
                assertTrue(controller.moveScopeIdle("world;0:64:0", "world;32:64:0"));
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void moveIdleGateRefusesUnknownScopeGenericWriteWithoutWaiting() throws Exception {
        var running = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var controller = new TestController(false)) {
            try {
                var generic = controller.generic(() -> {
                    running.countDown();
                    await(release);
                });
                assertTrue(running.await(5, TimeUnit.SECONDS));
                assertFalse(controller.moveScopeIdle("world;0:64:0", "world;32:64:0"));
                release.countDown();
                generic.get(5, TimeUnit.SECONDS);
                assertTrue(controller.moveScopeIdle("world;0:64:0", "world;32:64:0"));
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void endpointFenceRequiresOutstandingQueuesToRetireWithoutSleepingOnOwnerThread() throws Exception {
        var running = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var controller = new TestController(false)) {
            try {
                var blocker = controller.parentAt("world;0:64:0", () -> {
                    running.countDown();
                    await(release);
                });
                assertTrue(running.await(5, TimeUnit.SECONDS));
                assertTrue(controller.fence("world;0:64:0", "world;32:64:0").isEmpty());
                // A disjoint scope may still enter while the source's writer is executing.
                var disjoint =
                        controller.fence("world;64:64:0", "world;96:64:0").orElseThrow();
                disjoint.close();
                release.countDown();
                assertEquals(
                        State.RETURNED,
                        blocker.outcome().get(5, TimeUnit.SECONDS).state());
                controller.drain("world;0:64:0");
                var after = controller.fence("world;0:64:0", "world;32:64:0").orElseThrow();
                after.close();
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void claimedStagedSqlWriteKeepsBothEndpointsFencedUntilItsExactReceiptSettles() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var controller = new TestController(false)) {
            try {
                var capable =
                        mock(IDataSourceAdapter.class, withSettings().extraInterfaces(OrdinaryRelocationStore.class));
                controller.replaceAdapter(capable);
                var intent = stagedIntent();
                doAnswer(call -> {
                            started.countDown();
                            await(release);
                            return null;
                        })
                        .when((OrdinaryRelocationStore) capable)
                        .relocateOrdinaryBlock(intent);
                var prepared = OrdinaryRelocationJournal.prepare(directory, intent);
                var fence = controller.fence(intent.source(), intent.target()).orElseThrow();
                var receipt = controller.staged(prepared, fence);
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertEquals(State.CLAIMED, receipt.state());
                assertThrows(IllegalStateException.class, () -> controller.staged(prepared, fence));
                assertThrows(IllegalStateException.class, fence::close);
                assertThrows(IllegalStateException.class, () -> controller.parentAt(intent.target(), () -> {}));
                release.countDown();
                assertEquals(
                        State.RETURNED,
                        receipt.outcome().get(5, TimeUnit.SECONDS).state());
                controller.drain(intent.source());
                fence.close();
                verify((OrdinaryRelocationStore) capable).relocateOrdinaryBlock(intent);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void claimedSqlFailureLeavesBothEndpointsUnderUncertainCustody() throws Exception {
        try (var controller = new TestController(false)) {
            var capable = mock(IDataSourceAdapter.class, withSettings().extraInterfaces(OrdinaryRelocationStore.class));
            controller.replaceAdapter(capable);
            var intent = stagedIntent();
            doThrow(new IllegalStateException("commit outcome unknown"))
                    .when((OrdinaryRelocationStore) capable)
                    .relocateOrdinaryBlock(intent);
            var prepared = OrdinaryRelocationJournal.prepare(directory, intent);
            var fence = controller.fence(intent.source(), intent.target()).orElseThrow();
            var receipt = controller.staged(prepared, fence);
            assertEquals(
                    State.FAILED, receipt.outcome().get(5, TimeUnit.SECONDS).state());
            assertThrows(IllegalStateException.class, () -> controller.staged(prepared, fence));
            assertThrows(IllegalStateException.class, fence::close);
            assertTrue(controller.fence(intent.source(), intent.target()).isEmpty());
            assertThrows(IllegalStateException.class, () -> controller.parentAt(intent.source(), () -> {}));
            verify((OrdinaryRelocationStore) capable).relocateOrdinaryBlock(intent);
        }
    }

    @Test
    void staleOrForeignFenceCannotSubmitAnotherRelocation() throws Exception {
        try (var controller = new TestController(false)) {
            var capable = mock(IDataSourceAdapter.class, withSettings().extraInterfaces(OrdinaryRelocationStore.class));
            controller.replaceAdapter(capable);
            var intent = stagedIntent();
            var prepared = OrdinaryRelocationJournal.prepare(directory, intent);
            var old = controller.fence(intent.source(), intent.target()).orElseThrow();
            old.close();
            var current = controller.fence(intent.source(), intent.target()).orElseThrow();
            assertThrows(IllegalStateException.class, () -> controller.staged(prepared, old));
            assertEquals(1, controller.getPendingWriteTaskCount());
            current.close();
            verifyNoMoreInteractions(capable);
        }
    }

    @Test
    void reversedIntentCannotUseDirectedFence() throws Exception {
        try (var controller = new TestController(false)) {
            var capable = mock(IDataSourceAdapter.class, withSettings().extraInterfaces(OrdinaryRelocationStore.class));
            controller.replaceAdapter(capable);
            var intent = stagedIntent();
            var reversed = OrdinaryRelocationIntent.capture(
                    UUID.randomUUID(),
                    intent.target(),
                    intent.source(),
                    intent.targetChunk(),
                    intent.sourceChunk(),
                    intent.slimefunId(),
                    Map.of("owner", "owner"),
                    Map.of(4, new byte[] {1, 2, 3}));
            var prepared = OrdinaryRelocationJournal.prepare(directory, reversed);
            var fence = controller.fence(intent.source(), intent.target()).orElseThrow();
            assertThrows(IllegalStateException.class, () -> controller.staged(prepared, fence));
            fence.close();
            verifyNoMoreInteractions(capable);
        }
    }

    @Test
    void foreignControllerCannotPoisonValidFence() throws Exception {
        try (var owner = new TestController(false); var foreign = new TestController(false)) {
            var ownerAdapter =
                    mock(IDataSourceAdapter.class, withSettings().extraInterfaces(OrdinaryRelocationStore.class));
            var foreignAdapter =
                    mock(IDataSourceAdapter.class, withSettings().extraInterfaces(OrdinaryRelocationStore.class));
            owner.replaceAdapter(ownerAdapter);
            foreign.replaceAdapter(foreignAdapter);
            var intent = stagedIntent();
            var prepared = OrdinaryRelocationJournal.prepare(directory, intent);
            var fence = owner.fence(intent.source(), intent.target()).orElseThrow();
            assertThrows(IllegalStateException.class, () -> foreign.staged(prepared, fence));
            assertEquals(0, foreign.getPendingWriteTaskCount());
            // A rejected foreign submission must not consume or mark the owner's token uncertain.
            var receipt = owner.staged(prepared, fence);
            assertEquals(
                    State.RETURNED, receipt.outcome().get(5, TimeUnit.SECONDS).state());
            owner.drain(intent.source());
            fence.close();
            verify((OrdinaryRelocationStore) ownerAdapter).relocateOrdinaryBlock(intent);
            verifyNoMoreInteractions(ownerAdapter, foreignAdapter);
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

    @Test
    void restoreReceiptAdmitsExactlyOneCallbackOnTheWinningFence() throws Exception {
        try (var controller = new TestController(false); var callbacks = Executors.newFixedThreadPool(2)) {
            var plan = restoreClaim();
            when(controller.adapter.commitFuelCheckpoint(plan)).thenReturn(FuelCheckpointBatch.CommitResult.COMMITTED);
            when(controller.adapter.readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId()))
                    .thenReturn(plan.after());
            var fence = controller.fuelFence(plan.location()).orElseThrow();
            var receipt = controller.fuel(plan, fence);
            assertEquals(FuelCheckpointBatch.CommitResult.COMMITTED,
                    receipt.confirmation().get(5, TimeUnit.SECONDS));
            assertFalse(controller.tryConsumeRestoreClaim(restoreClaim(), fence, receipt));
            var start = new CountDownLatch(1);
            java.util.concurrent.Callable<Boolean> claim = () -> {
                await(start);
                return controller.tryConsumeRestoreClaim(plan, fence, receipt);
            };
            var first = callbacks.submit(claim);
            var second = callbacks.submit(claim);
            start.countDown();
            assertTrue(first.get(5, TimeUnit.SECONDS) ^ second.get(5, TimeUnit.SECONDS));
            assertFalse(controller.tryConsumeRestoreClaim(plan, fence, receipt));
            controller.drain(plan.location());
            fence.close();
            assertFalse(controller.tryConsumeRestoreClaim(plan, fence, receipt));
        }
    }

    @Test
    void restoreReceiptRefusesLostAcknowledgementReplayAndSpoofedConfirmation() throws Exception {
        try (var controller = new TestController(false)) {
            var plan = restoreClaim();
            when(controller.adapter.commitFuelCheckpoint(plan)).thenReturn(
                    FuelCheckpointBatch.CommitResult.COMMITTED, FuelCheckpointBatch.CommitResult.ALREADY_COMMITTED);
            when(controller.adapter.readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId()))
                    .thenReturn(plan.before(), plan.after());
            var fence = controller.fuelFence(plan.location()).orElseThrow();
            var lost = controller.fuel(plan, fence);
            assertThrows(ExecutionException.class, () -> lost.confirmation().get(5, TimeUnit.SECONDS));
            assertFalse(controller.tryConsumeRestoreClaim(plan, fence, lost));
            assertThrows(IllegalStateException.class, fence::close);
            assertEquals(State.RETURNED, controller.parentAt("world;128:64:0", () -> {})
                    .outcome().get(5, TimeUnit.SECONDS).state());
            var retry = controller.fuel(plan, fence);
            assertEquals(FuelCheckpointBatch.CommitResult.ALREADY_COMMITTED,
                    retry.confirmation().get(5, TimeUnit.SECONDS));
            retry.confirmation().obtrudeValue(FuelCheckpointBatch.CommitResult.COMMITTED);
            assertFalse(controller.tryConsumeRestoreClaim(plan, fence, lost));
            assertFalse(controller.tryConsumeRestoreClaim(plan, fence, retry));
            controller.drain(plan.location());
            fence.close();
        }
    }

    private static FuelCheckpointBatch restoreClaim() {
        var idle = fuelPlan();
        var data = new HashMap<>(idle.after().data());
        data.put(FuelCheckpointBatch.OPERATION, UUID.randomUUID().toString());
        data.put(FuelCheckpointBatch.CHECKPOINT, "opaque-controller-fixture");
        return FuelCheckpointBatch.claimRestore(idle.location(), idle.chunk(), idle.slimefunId(),
                new FuelCheckpointBatch.State(data, Map.of()), false);
    }

    @Test
    void fuelRestoreHoldsOwnerThroughReadAndSingleCallback() throws Exception {
        var plan = fuelPlan();
        try (var controller = new TestController(false)) {
            when(controller.adapter.readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId()))
                    .thenAnswer(call -> {
                        assertTrue(controller.fuelFence(plan.location()).isEmpty());
                        return plan.after();
                    });
            var ticket = controller.restoreTicket(plan);
            assertFalse(controller.tryRunNetworkRetirementPreparation(plan.location(), () -> {}));
            controller.fuelFence("world;128:64:0").orElseThrow().close();
            var result = ticket.consume(controller, plan.location(), plan.chunk(), plan.slimefunId(), (state, held) -> {
                assertSame(plan.after(), state);
                assertTrue(held.getAsBoolean());
                assertFalse(CompletableFuture.supplyAsync(held::getAsBoolean).orTimeout(5, TimeUnit.SECONDS).join());
                assertThrows(IllegalStateException.class, ticket::close);
                assertThrows(IllegalStateException.class, () -> ticket.consume(
                        controller, plan.location(), plan.chunk(), plan.slimefunId(), (s, h) -> s));
                assertTrue(held.getAsBoolean());
                return held;
            });
            assertFalse(result.getAsBoolean());
            assertEquals(0, controller.getPendingWriteTaskCount());
            assertThrows(IllegalStateException.class, () -> ticket.consume(
                    controller, plan.location(), plan.chunk(), plan.slimefunId(), (s, h) -> s));
            verify(controller.adapter).readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId());
            verifyNoMoreInteractions(controller.adapter);
        }
    }

    @Test
    void fuelRestoreRejectsMissingUntrackedChangedAndFailedReads() throws Exception {
        var plan = fuelPlan();
        try (var controller = new TestController(false)) {
            when(controller.adapter.readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId()))
                    .thenReturn(null)
                    .thenReturn(plan.before())
                    .thenReturn(fuelPlan().after())
                    .thenThrow(new IllegalStateException("offline"))
                    .thenAnswer(call -> {
                        controller.pendingNetworkPreQueue.set(true);
                        return plan.after();
                    });
            for (int i = 0; i < 5; i++) {
                assertThrows(IllegalStateException.class, () -> controller.restoreTicket(plan));
                assertEquals(0, controller.getPendingWriteTaskCount());
            }
            assertTrue(controller.pendingNetworkPreQueue.get());
        }
    }

    @Test
    void fuelRestoreInvalidatesForeignReplacedAndAbandonedOwners() throws Exception {
        var plan = fuelPlan();
        try (var controller = new TestController(false); var other = new TestController(false)) {
            when(controller.adapter.readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId()))
                    .thenReturn(plan.after());
            var attempts = new AtomicInteger();
            for (int i = 0; i < 6; i++) {
                var ticket = controller.restoreTicket(plan);
                var target = i == 0 ? other : controller;
                var location = i == 1 ? "world;1:64:0" : plan.location();
                var chunk = i == 2 ? "world;1:0" : plan.chunk();
                var item = i == 3 ? "OTHER" : plan.slimefunId();
                if (i == 4) {
                    ticket.close();
                }
                if (i == 5) {
                    controller.replaceAdapter(other.adapter);
                }
                assertThrows(IllegalStateException.class, () -> ticket.consume(
                        target, location, chunk, item, (state, held) -> attempts.incrementAndGet()));
                assertEquals(0, controller.getPendingWriteTaskCount());
            }
            assertEquals(0, attempts.get());
        }
    }

    @Test
    void fuelRestoreRechecksLateWorkAndReleasesAfterCallbackFailure() throws Exception {
        var plan = fuelPlan();
        try (var controller = new TestController(false)) {
            when(controller.adapter.readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId()))
                    .thenReturn(plan.after());
            var ticket = controller.restoreTicket(plan);
            controller.pendingNetworkPreQueue.set(true);
            assertThrows(IllegalStateException.class, () -> ticket.consume(
                    controller, plan.location(), plan.chunk(), plan.slimefunId(), (state, held) -> state));
            controller.pendingNetworkPreQueue.set(false);
            var next = controller.restoreTicket(plan);
            var failure = new IllegalArgumentException("controlled callback failure");
            assertSame(failure, assertThrows(IllegalArgumentException.class, () -> next.consume(
                    controller, plan.location(), plan.chunk(), plan.slimefunId(), (state, held) -> {
                        controller.pendingNetworkPreQueue.set(true);
                        assertFalse(held.getAsBoolean());
                        throw failure;
                    })));
            assertEquals(0, controller.getPendingWriteTaskCount());
        }
    }

    @Test
    void fuelRestoreBridgeRejectsLostLiveReservationBeforeProcessorAccess() throws Exception {
        var plan = fuelPlan();
        var controller = new BlockDataController();
        var adapter = mock(IDataSourceAdapter.class);
        var field = ADataController.class.getDeclaredField("dataAdapter");
        field.setAccessible(true);
        field.set(controller, adapter);
        when(adapter.readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId())).thenReturn(plan.after());
        var owner = mock(SlimefunBlockData.class);
        when(owner.getKey()).thenReturn(plan.location());
        when(owner.getOwnerChunkKey()).thenReturn(plan.chunk());
        when(owner.getSfId()).thenReturn(plan.slimefunId());
        var ticket = controller.readFuelRestore(plan.location(), plan.chunk(), plan.slimefunId(), plan.after().data());
        assertEquals(FuelCheckpointHandoff.Result.REJECTED,
                controller.restoreLoadedFuel(ticket, null, owner, null, null, () -> false));
        assertEquals(0, controller.getPendingWriteTaskCount());
        assertThrows(IllegalStateException.class,
                () -> controller.restoreLoadedFuel(ticket, null, owner, null, null, () -> true));
    }

    @Test
    void fuelFenceSharesRelocationAdmissionAndRequiresVerifiedReadbackBeforeRelease() throws Exception {
        var reading = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var controller = new TestController(false)) {
            var plan = fuelPlan();
            when(controller.adapter.commitFuelCheckpoint(plan)).thenReturn(FuelCheckpointBatch.CommitResult.COMMITTED);
            when(controller.adapter.readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId()))
                    .thenAnswer(call -> {
                        reading.countDown();
                        await(release);
                        return plan.after();
                    });
            var fence = controller.fuelFence(plan.location()).orElseThrow();
            try {
                assertTrue(controller.fence(plan.location(), "world;32:64:0").isEmpty());
                assertTrue(controller.fuelFence(plan.location()).isEmpty());
                assertThrows(IllegalStateException.class, () -> controller.parentAt(plan.location(), () -> {}));
                assertThrows(IllegalStateException.class, () -> controller.generic(() -> {}));
                assertThrows(IllegalStateException.class, controller::direct);
                var receipt = controller.fuel(plan, fence);
                assertTrue(reading.await(5, TimeUnit.SECONDS));
                assertEquals(State.CLAIMED, receipt.execution().state());
                assertThrows(IllegalStateException.class, fence::close);
                assertThrows(IllegalStateException.class, () -> controller.fuel(plan, fence));
                assertTrue(receipt.confirmation().complete(FuelCheckpointBatch.CommitResult.COMMITTED));
                assertFalse(receipt.confirmation().isDone());
                var unrelated = controller.parentAt("world;128:64:0", () -> {});
                release.countDown();
                assertEquals(FuelCheckpointBatch.CommitResult.COMMITTED,
                        receipt.confirmation().get(5, TimeUnit.SECONDS));
                assertEquals(State.RETURNED, receipt.execution().state());
                assertEquals(State.RETURNED, unrelated.outcome().get(5, TimeUnit.SECONDS).state());
                controller.drain(plan.location());
                assertThrows(IllegalStateException.class, () -> controller.parentAt(plan.location(), () -> {}));
                assertThrows(IllegalStateException.class, () -> controller.fuel(plan, fence));
                fence.close();
                verify(controller.adapter).commitFuelCheckpoint(plan);
                verify(controller.adapter).readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId());
                assertEquals(State.RETURNED,
                        controller.parentAt(plan.location(), () -> {}).outcome().get(5, TimeUnit.SECONDS).state());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void fuelFenceRetainsUncertainReadbackAndAllowsOnlyIdenticalSettledRetry() throws Exception {
        try (var controller = new TestController(false)) {
            var plan = fuelPlan();
            when(controller.adapter.commitFuelCheckpoint(plan)).thenReturn(
                    FuelCheckpointBatch.CommitResult.COMMITTED, FuelCheckpointBatch.CommitResult.ALREADY_COMMITTED);
            when(controller.adapter.readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId()))
                    .thenReturn(plan.before(), plan.after());
            var fence = controller.fuelFence(plan.location()).orElseThrow();
            var failure = controller.fuel(plan, fence);
            assertThrows(ExecutionException.class, () -> failure.confirmation().get(5, TimeUnit.SECONDS));
            assertEquals(State.FAILED, failure.execution().state());
            assertThrows(IllegalStateException.class, fence::close);
            assertThrows(IllegalStateException.class, () -> controller.fuel(fuelPlan(), fence));
            // A subsequent entry on the same single-threaded executor proves
            // the failed queue retired. No sleep or ambiguous queue-wide success.
            assertEquals(State.RETURNED, controller.parentAt("world;128:64:0", () -> {})
                    .outcome().get(5, TimeUnit.SECONDS).state());
            var otherAdapter = mock(IDataSourceAdapter.class);
            controller.replaceAdapter(otherAdapter);
            assertThrows(IllegalStateException.class, () -> controller.fuel(plan, fence));
            verifyNoMoreInteractions(otherAdapter);
            controller.replaceAdapter(controller.adapter);
            var retry = controller.fuel(plan, fence);
            assertEquals(FuelCheckpointBatch.CommitResult.ALREADY_COMMITTED,
                    retry.confirmation().get(5, TimeUnit.SECONDS));
            controller.drain(plan.location());
            fence.close();
            verify(controller.adapter, org.mockito.Mockito.times(2)).commitFuelCheckpoint(plan);
            verify(controller.adapter, org.mockito.Mockito.times(2))
                    .readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId());
        }
    }

    @Test
    void fuelFenceRefusesForeignStaleRelocationAndWrongEndpointTokens() throws Exception {
        try (var controller = new TestController(false); var foreign = new TestController(false)) {
            var plan = fuelPlan();
            var old = controller.fuelFence(plan.location()).orElseThrow();
            old.close();
            var current = controller.fuelFence(plan.location()).orElseThrow();
            var foreignFence = foreign.fuelFence(plan.location()).orElseThrow();
            var other = controller.fuelFence("world;32:64:0").orElseThrow();
            var relocation = controller.fence("world;64:64:0", "world;96:64:0").orElseThrow();
            assertThrows(IllegalStateException.class, () -> controller.fuel(plan, old));
            assertThrows(IllegalStateException.class, () -> controller.fuel(plan, foreignFence));
            assertThrows(IllegalStateException.class, () -> controller.fuel(plan, other));
            assertThrows(IllegalStateException.class, () -> controller.fuel(plan, relocation));
            assertThrows(IllegalStateException.class, () -> foreign.fuel(plan, current));
            verifyNoMoreInteractions(controller.adapter, foreign.adapter);
            foreignFence.close();
            other.close();
            relocation.close();
            current.close();
        }
    }

    @Test
    void fuelFenceRefusesExistingScopedAndUnknownWritersWithoutWaiting() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var controller = new TestController(false)) {
            try {
                var plan = fuelPlan();
                var earlier = controller.parentAt(plan.location(), () -> {
                    started.countDown();
                    await(release);
                });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertTrue(controller.fuelFence(plan.location()).isEmpty());
                var unrelated = controller.fuelFence("world;32:64:0").orElseThrow();
                unrelated.close();
                release.countDown();
                assertEquals(State.RETURNED, earlier.outcome().get(5, TimeUnit.SECONDS).state());
                controller.drain(plan.location());
                var genericStarted = new CountDownLatch(1);
                var genericRelease = new CountDownLatch(1);
                try {
                    var generic = controller.generic(() -> {
                        genericStarted.countDown();
                        await(genericRelease);
                    });
                    assertTrue(genericStarted.await(5, TimeUnit.SECONDS));
                    assertTrue(controller.fuelFence(plan.location()).isEmpty());
                    assertTrue(controller.fuelFence("world;32:64:0").isEmpty());
                    genericRelease.countDown();
                    generic.get(5, TimeUnit.SECONDS);
                    var fence = controller.fuelFence(plan.location()).orElseThrow();
                    fence.close();
                } finally {
                    genericRelease.countDown();
                }
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void fuelCheckpointRefusesDelayedAndUnsettledInventoryWrites() throws Exception {
        var controller = new BlockDataController();
        var plan = fuelPlan();
        var location = plan.location();
        var delayed = (Map<LinkedKey, DelayedTask>) blockControllerField(controller, "delayedWriteTasks");
        var key = delayedKey(location);
        var task = new DelayedTask(1, TimeUnit.DAYS, () -> {
            throw new AssertionError("Checkpoint admission must not flush delayed writes");
        });
        delayed.put(key, task);
        assertTrue(controller.tryFenceFuelCheckpointWrites(location).isEmpty());
        controller.tryFenceFuelCheckpointWrites("world;128:64:0").orElseThrow().close();
        assertSame(task, delayed.remove(key));
        var pending = new CompletableFuture<Void>();
        try {
            controller.chainInventorySave("block:" + location, () -> pending);
            assertTrue(controller.tryFenceFuelCheckpointWrites(location).isEmpty());
        } finally {
            pending.complete(null);
        }
        try (var fence = controller.tryFenceFuelCheckpointWrites(location).orElseThrow()) {
            delayed.put(key, task);
            var refusal = assertThrows(IllegalStateException.class,
                    () -> controller.submitFencedFuelCheckpoint(plan, fence));
            assertTrue(refusal.getMessage().contains("pending pre-queue"));
            assertSame(task, delayed.remove(key));
        }
        assertFalse(task.isExecuted());
        assertEquals(0, controller.getPendingWriteTaskCount());
    }

    @Test
    void fuelCheckpointAndOwnerPreparationExcludeEachOther() {
        var controller = new BlockDataController();
        var location = fuelPlan().location();
        Runnable blocked = () -> assertTrue(controller.tryFenceFuelCheckpointWrites(location).isEmpty());
        controller.withNetworkMetadataPreparation(location, blocked);
        assertTrue(controller.tryRunNetworkRetirementPreparation(location, blocked));
        assertTrue(controller.tryRunNetworkBulkRetirementPreparation(location::equals, blocked));
        Runnable unexpected = () -> {
            throw new AssertionError("Retired or mutated a reserved owner");
        };
        try (var fence = controller.tryFenceFuelCheckpointWrites(location).orElseThrow()) {
            assertFalse(controller.tryRunNetworkRetirementPreparation(location, unexpected));
            assertFalse(controller.tryRunNetworkBulkRetirementPreparation(location::equals, unexpected));
            assertThrows(IllegalStateException.class,
                    () -> controller.withNetworkMetadataPreparation(location, unexpected));
            assertThrows(IllegalStateException.class,
                    () -> controller.withNetworkInventoryPreparation(location, () -> {
                        unexpected.run();
                        return null;
                    }));
            assertTrue(controller.tryRunNetworkRetirementPreparation("world;128:64:0", () -> {}));
        }
        assertTrue(controller.tryRunNetworkRetirementPreparation(location, blocked));
        controller.tryFenceFuelCheckpointWrites(location).orElseThrow().close();
    }

    @Test
    void queuedFuelCheckpointRechecksPendingWritesBeforeSqlAndRetainsFence() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var controller = new TestController(false)) {
            try {
                var plan = fuelPlan();
                when(controller.adapter.commitFuelCheckpoint(plan))
                        .thenReturn(FuelCheckpointBatch.CommitResult.COMMITTED);
                when(controller.adapter.readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId()))
                        .thenReturn(plan.after());
                var unrelated = controller.parentAt("world;128:64:0", () -> {
                    entered.countDown();
                    await(release);
                });
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var fence = controller.fuelFence(plan.location()).orElseThrow();
                var queued = controller.fuel(plan, fence);
                controller.pendingNetworkPreQueue.set(true);
                release.countDown();
                assertEquals(State.RETURNED, unrelated.outcome().get(5, TimeUnit.SECONDS).state());
                assertEquals(State.FAILED, queued.execution().outcome().get(5, TimeUnit.SECONDS).state());
                assertThrows(ExecutionException.class, () -> queued.confirmation().get(5, TimeUnit.SECONDS));
                verifyNoMoreInteractions(controller.adapter);
                assertThrows(IllegalStateException.class, fence::close);
                controller.pendingNetworkPreQueue.set(false);
                assertFalse(controller.tryRunNetworkRetirementPreparation(plan.location(), () -> {}));
                assertEquals(FuelCheckpointBatch.CommitResult.COMMITTED,
                        controller.fuel(plan, fence).confirmation().get(5, TimeUnit.SECONDS));
                controller.drain(plan.location());
                fence.close();
                verify(controller.adapter).commitFuelCheckpoint(plan);
                verify(controller.adapter).readFuelCheckpoint(plan.location(), plan.chunk(), plan.slimefunId());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void networkFenceReservesAllEndpointsOrNone() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var controller = new TestController(false)) {
            try {
                var plan = networkPlan();
                var source = plan.fuel().location();
                var receiver = plan.accounts().getLast().location();
                var earlier = controller.parentAt(receiver, () -> {
                    started.countDown();
                    await(release);
                });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertTrue(controller.networkFence(plan).isEmpty());
                controller.fuelFence(source).orElseThrow().close();
                release.countDown();
                assertEquals(State.RETURNED, earlier.outcome().get(5, TimeUnit.SECONDS).state());
                controller.drain(receiver);
                var fence = controller.networkFence(plan).orElseThrow();
                assertTrue(controller.fuelFence(source).isEmpty());
                for (var account : plan.accounts()) {
                    assertTrue(controller.fuelFence(account.location()).isEmpty());
                    assertThrows(IllegalStateException.class, () -> controller.parentAt(account.location(), () -> {}));
                }
                assertThrows(IllegalStateException.class, () -> controller.generic(() -> {}));
                assertThrows(IllegalStateException.class, controller::direct);
                controller.fuelFence("world;128:64:0").orElseThrow().close();
                fence.close();
                controller.fuelFence(receiver).orElseThrow().close();
                verifyNoMoreInteractions(controller.adapter);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void networkFenceConfirmsOnlyAfterIndependentReadback() throws Exception {
        var reading = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var controller = new TestController(false)) {
            try {
                var plan = networkPlan();
                when(controller.adapter.commitNetworkSettlement(plan))
                        .thenReturn(NetworkSettlementBatch.CommitResult.COMMITTED);
                when(controller.adapter.inspectNetworkSettlement(plan)).thenAnswer(call -> {
                    reading.countDown();
                    await(release);
                    return NetworkSettlementBatch.StoredState.AFTER;
                });
                var fence = controller.networkFence(plan).orElseThrow();
                var receipt = controller.network(plan, fence);
                assertTrue(reading.await(5, TimeUnit.SECONDS));
                assertThrows(IllegalStateException.class, fence::close);
                assertThrows(IllegalStateException.class, () -> controller.network(plan, fence));
                assertTrue(receipt.confirmation().complete(NetworkSettlementBatch.CommitResult.COMMITTED));
                assertFalse(receipt.confirmation().isDone());
                release.countDown();
                assertEquals(NetworkSettlementBatch.CommitResult.COMMITTED,
                        receipt.confirmation().get(5, TimeUnit.SECONDS));
                controller.drain(plan.fuel().location());
                for (var account : plan.accounts()) {
                    assertThrows(IllegalStateException.class, () -> controller.parentAt(account.location(), () -> {}));
                }
                fence.close();
                verify(controller.adapter).commitNetworkSettlement(plan);
                verify(controller.adapter).inspectNetworkSettlement(plan);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void networkFenceRetainsUncertainCustodyAndExactRetry() throws Exception {
        try (var controller = new TestController(false); var foreign = new TestController(false)) {
            var plan = networkPlan();
            var single = controller.fuelFence(plan.fuel().location()).orElseThrow();
            assertThrows(IllegalStateException.class, () -> controller.network(plan, single));
            single.close();
            var relocation = controller.fence(plan.fuel().location(), plan.accounts().getFirst().location()).orElseThrow();
            assertThrows(IllegalStateException.class, () -> controller.network(plan, relocation));
            relocation.close();
            var foreignFence = foreign.networkFence(plan).orElseThrow();
            assertThrows(IllegalStateException.class, () -> controller.network(plan, foreignFence));
            foreignFence.close();
            when(controller.adapter.commitNetworkSettlement(plan)).thenReturn(
                    NetworkSettlementBatch.CommitResult.COMMITTED,
                    NetworkSettlementBatch.CommitResult.ALREADY_COMMITTED);
            when(controller.adapter.inspectNetworkSettlement(plan)).thenReturn(
                    NetworkSettlementBatch.StoredState.BEFORE, NetworkSettlementBatch.StoredState.AFTER);
            var fence = controller.networkFence(plan).orElseThrow();
            assertThrows(IllegalStateException.class, () -> controller.fuel(plan.fuel(), fence));
            var failed = controller.network(plan, fence);
            assertThrows(ExecutionException.class, () -> failed.confirmation().get(5, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, fence::close);
            assertThrows(IllegalStateException.class, () -> controller.network(networkPlan(), fence));
            assertEquals(State.RETURNED, controller.parentAt("world;128:64:0", () -> {})
                    .outcome().get(5, TimeUnit.SECONDS).state());
            var other = mock(IDataSourceAdapter.class);
            controller.replaceAdapter(other);
            assertThrows(IllegalStateException.class, () -> controller.network(plan, fence));
            verifyNoMoreInteractions(other);
            controller.replaceAdapter(controller.adapter);
            assertEquals(NetworkSettlementBatch.CommitResult.ALREADY_COMMITTED,
                    controller.network(plan, fence).confirmation().get(5, TimeUnit.SECONDS));
            controller.drain(plan.fuel().location());
            fence.close();
            assertThrows(IllegalStateException.class, () -> controller.network(plan, fence));
            verify(controller.adapter, org.mockito.Mockito.times(2)).commitNetworkSettlement(plan);
            verify(controller.adapter, org.mockito.Mockito.times(2)).inspectNetworkSettlement(plan);
            verifyNoMoreInteractions(foreign.adapter);
        }
    }

    @Test
    void queuedNetworkWorkerRejectsLatePreQueueWorkBeforeInvokingSqlAdapter() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var controller = new TestController(false)) {
            try {
                var plan = networkPlan();
                when(controller.adapter.commitNetworkSettlement(plan))
                        .thenReturn(NetworkSettlementBatch.CommitResult.COMMITTED);
                when(controller.adapter.inspectNetworkSettlement(plan))
                        .thenReturn(NetworkSettlementBatch.StoredState.AFTER);
                // Keep the one worker occupied at an unrelated location.
                var unrelated = controller.parentAt("world;128:64:0", () -> {
                    entered.countDown();
                    await(release);
                });
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var fence = controller.networkFence(plan).orElseThrow();
                var queued = controller.network(plan, fence);
                controller.pendingNetworkPreQueue.set(true);
                release.countDown();
                assertEquals(State.RETURNED, unrelated.outcome().get(5, TimeUnit.SECONDS).state());
                assertEquals(State.FAILED, queued.execution().outcome().get(5, TimeUnit.SECONDS).state());
                assertThrows(ExecutionException.class, () -> queued.confirmation().get(5, TimeUnit.SECONDS));
                verifyNoMoreInteractions(controller.adapter);
                assertThrows(IllegalStateException.class, fence::close);
                // Only the original plan/fence/adapter is permitted to retry.
                controller.pendingNetworkPreQueue.set(false);
                assertEquals(NetworkSettlementBatch.CommitResult.COMMITTED,
                        controller.network(plan, fence).confirmation().get(5, TimeUnit.SECONDS));
                controller.drain(plan.fuel().location());
                fence.close();
                verify(controller.adapter).commitNetworkSettlement(plan);
                verify(controller.adapter).inspectNetworkSettlement(plan);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void networkFenceRefusesDelayedBlockWritesBeforeQueueAdmission() throws Exception {
        var controller = new BlockDataController();
        var plan = networkPlan();
        var delayed = (Map<LinkedKey, DelayedTask>) blockControllerField(controller, "delayedWriteTasks");
        var unrelated = delayedKey("world;128:64:0");
        var task = new DelayedTask(1, TimeUnit.DAYS, () -> {
            throw new AssertionError("Admission must not run a delayed write");
        });
        delayed.put(unrelated, task);
        controller.tryFenceNetworkSettlementWrites(plan).orElseThrow().close();
        for (String endpoint : List.of(plan.fuel().location(), plan.accounts().getFirst().location(),
                plan.accounts().getLast().location())) {
            var key = delayedKey(endpoint);
            delayed.put(key, task);
            assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty());
            assertEquals(0, controller.getPendingWriteTaskCount());
            assertSame(task, delayed.remove(key));
        }
        var unknown = new LinkedKey(new RecordKey(DataScope.BLOCK_DATA));
        delayed.put(unknown, task);
        assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty());
        delayed.remove(unknown);
        var fence = controller.tryFenceNetworkSettlementWrites(plan).orElseThrow();
        var late = delayedKey(plan.accounts().getFirst().location());
        delayed.put(late, task);
        var failure = assertThrows(IllegalStateException.class,
                () -> controller.submitFencedNetworkSettlement(plan, fence));
        assertTrue(failure.getMessage().contains("pending pre-queue"));
        fence.close();
        assertEquals(0, controller.getPendingWriteTaskCount());
        assertSame(task, delayed.remove(late));
        assertSame(task, delayed.remove(unrelated));
        assertFalse(task.isExecuted());
        controller.tryFenceNetworkSettlementWrites(plan).orElseThrow().close();
    }

    @Test
    @SuppressWarnings("unchecked")
    void networkFenceRefusesUnsettledInventoryBeforeQueueAdmission() throws Exception {
        var controller = new BlockDataController();
        var plan = networkPlan();
        var endpoint = plan.accounts().getLast().location();
        var inFlight = new CompletableFuture<Void>();
        var unrelated = new CompletableFuture<Void>();
        try {
            controller.chainInventorySave("block:" + endpoint, () -> inFlight);
            controller.chainInventorySave("block:world;128:64:0", () -> unrelated);
            assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty());
            assertEquals(0, controller.getPendingWriteTaskCount());
            inFlight.complete(null);
            controller.tryFenceNetworkSettlementWrites(plan).orElseThrow().close();
            for (String field : List.of("uncertainInventoryBaselines", "incompleteInventoryLoads")) {
                var blocked = (Set<String>) blockControllerField(controller, field);
                blocked.add(endpoint);
                assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty());
                assertTrue(blocked.remove(endpoint));
            }
            var attempts = (Map<String, Object>) blockControllerField(controller, "incompleteBlockInventoryLoads");
            attempts.put(endpoint, new Object());
            assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty());
            attempts.remove(endpoint);
            controller.tryFenceNetworkSettlementWrites(plan).orElseThrow().close();
            assertEquals(0, controller.getPendingWriteTaskCount());
        } finally {
            inFlight.complete(null);
            unrelated.complete(null);
        }
    }

    @Test
    void networkFenceExcludesInventorySnapshotCaptureBeforeQueueAdmission() throws Exception {
        var controller = new BlockDataController();
        var plan = networkPlan();
        var owner = mock(SlimefunBlockData.class);
        when(owner.getKey()).thenReturn(plan.accounts().getLast().location());
        var captured = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var captureFailure = new IllegalStateException("controlled snapshot failure");
        when(owner.getMenuContents()).thenAnswer(call -> {
            captured.countDown();
            await(release);
            throw captureFailure;
        });

        try (var executor = Executors.newSingleThreadExecutor()) {
            var save = CompletableFuture.supplyAsync(() -> controller.saveBlockInventoryAsync(owner), executor)
                    .thenCompose(stage -> stage);
            try {
                await(captured);
                assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty());
            } finally {
                release.countDown();
            }
            assertSame(captureFailure,
                    assertThrows(ExecutionException.class, () -> save.get(5, TimeUnit.SECONDS)).getCause());

            var fence = controller.tryFenceNetworkSettlementWrites(plan).orElseThrow();
            try {
                var refused = controller.saveBlockInventoryAsync(owner);
                var failure = assertThrows(ExecutionException.class, () -> refused.get(5, TimeUnit.SECONDS));
                assertTrue(failure.getCause().getMessage().contains("reserved this inventory owner"));
                // A denied save must not read or acknowledge a second snapshot.
                verify(owner).getMenuContents();
            } finally {
                fence.close();
            }
        }
        controller.tryFenceNetworkSettlementWrites(plan).orElseThrow().close();
    }

    @Test
    void networkFenceKeepsPreparationCustodyUntilInventoryChainRegistration() {
        var controller = new BlockDataController();
        var plan = networkPlan();
        var endpoint = plan.fuel().location();
        var pending = new CompletableFuture<Void>();
        try {
            controller.withNetworkInventoryPreparation("world;128:64:0", () -> {
                controller.tryFenceNetworkSettlementWrites(plan).orElseThrow().close();
                return null;
            });
            controller.withNetworkInventoryPreparation(endpoint, () -> {
                controller.withNetworkInventoryPreparation(endpoint, () -> {
                    assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty());
                    return null;
                });
                assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty());
                return controller.chainInventorySave("block:" + endpoint, () -> pending);
            });
            // The preparation has returned, but the exact save chain still owns the endpoint.
            assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty());
        } finally {
            pending.complete(null);
        }
        controller.tryFenceNetworkSettlementWrites(plan).orElseThrow().close();
    }

    @Test
    void networkFenceRefusesOrdinaryMetadataMutationAndRemovalReplayBeforeCacheChanges() {
        var controller = spy(new BlockDataController());
        controller.setDelayedSavingEnable(true);
        doReturn(true).when(controller).isCurrentBlockData(any(SlimefunBlockData.class));
        var database = mock(SlimefunDatabaseManager.class);
        when(database.getBlockDataController()).thenReturn(controller);
        var world = mock(World.class);
        when(world.getName()).thenReturn("world");
        var plan = networkPlan();
        var owner = new SlimefunBlockData(new Location(world, 0, 64, 0), "GENERATOR");
        owner.setIsDataLoaded(true);
        owner.setCacheInternal("energy-charge", "before", true);
        owner.setCacheInternal("delete", "old", true);

        try (var slimefun = mockStatic(Slimefun.class)) {
            slimefun.when(Slimefun::getDatabaseManager).thenReturn(database);
            owner.setPendingRemove(true);
            owner.setData("energy-charge", "pending");
            owner.removeData("delete");
            var before = Map.copyOf(owner.getAllData());
            assertEquals(0, controller.getPendingDelayedWriteTaskCount());

            var fence = controller.tryFenceNetworkSettlementWrites(plan).orElseThrow();
            try {
                assertThrows(IllegalStateException.class, () -> owner.setData("energy-charge", "unexpected"));
                assertThrows(IllegalStateException.class, () -> owner.removeData("energy-charge"));
                assertThrows(IllegalStateException.class, () -> owner.scheduleUpdateData("energy-charge"));
                assertThrows(IllegalStateException.class, () -> owner.setPendingRemove(false));
                assertEquals(before, owner.getAllData());
                assertTrue(owner.isPendingRemove());
                assertEquals(0, controller.getPendingDelayedWriteTaskCount());
            } finally {
                fence.close();
            }
            // Refusal must leave the original pending replay available after release.
            owner.setPendingRemove(false);
            assertFalse(owner.isPendingRemove());
            assertEquals(before, owner.getAllData());
            assertEquals(2, controller.getPendingDelayedWriteTaskCount());
        }
    }

    @Test
    void networkFenceRefusesReentrantAdmissionDuringOrdinaryCacheMutation() {
        var controller = spy(new BlockDataController());
        controller.setDelayedSavingEnable(true);
        doReturn(true).when(controller).isCurrentBlockData(any(SlimefunBlockData.class));
        var database = mock(SlimefunDatabaseManager.class);
        when(database.getBlockDataController()).thenReturn(controller);
        var world = mock(World.class);
        when(world.getName()).thenReturn("world");
        var plan = networkPlan();
        var owner = spy(new SlimefunBlockData(new Location(world, 0, 64, 0), "GENERATOR"));
        owner.setIsDataLoaded(true);
        var callbacks = new AtomicInteger();
        doAnswer(call -> {
            // The metadata has changed but no delayed task has been indexed yet.
            assertEquals("new", owner.getData("energy-charge"));
            assertEquals(0, controller.getPendingDelayedWriteTaskCount());
            assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty());
            callbacks.incrementAndGet();
            return call.callRealMethod();
        }).when(owner).scheduleUpdateData("energy-charge");

        try (var slimefun = mockStatic(Slimefun.class)) {
            slimefun.when(Slimefun::getDatabaseManager).thenReturn(database);
            owner.setData("energy-charge", "new");
            assertEquals(1, callbacks.get());
            assertEquals(1, controller.getPendingDelayedWriteTaskCount());
            assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty());
        }
    }

    @Test
    void networkRetirementRefusesCallbacksAndDirectRemovalBeforeCacheAccess() {
        var controller = new BlockDataController();
        var world = mock(World.class);
        when(world.getName()).thenReturn("world");
        var source = new Location(world, 0, 64, 0);
        var receiver = new Location(world, 16, 64, 0);
        var unrelated = new Location(world, 48, 64, 0);
        var plan = networkPlan();
        var callbacks = new AtomicInteger();
        var fence = controller.tryFenceNetworkSettlementWrites(plan).orElseThrow();
        try {
            assertFalse(controller.tryRunNetworkRetirementPreparation(source, callbacks::incrementAndGet));
            assertFalse(controller.tryRunNetworkRetirementPreparation(receiver, callbacks::incrementAndGet));
            assertThrows(IllegalStateException.class, () -> controller.removeBlock(source));
            assertThrows(IllegalStateException.class, () -> controller.removeBlockData(receiver));
            assertThrows(IllegalStateException.class, () -> controller.removeBlockDirectly(source));
            assertEquals(0, callbacks.get());
            assertTrue(controller.tryRunNetworkRetirementPreparation(unrelated, callbacks::incrementAndGet));
            assertEquals(1, callbacks.get());
        } finally {
            fence.close();
        }
        assertTrue(controller.tryRunNetworkRetirementPreparation(source, callbacks::incrementAndGet));
        assertEquals(2, callbacks.get());
    }

    @Test
    void networkRetirementKeepsNestedCustodyAndPropagatesCallbackFailure() {
        var controller = new BlockDataController();
        var world = mock(World.class);
        when(world.getName()).thenReturn("world");
        var source = new Location(world, 0, 64, 0);
        var plan = networkPlan();
        var failure = new IllegalStateException("retirement callback failure");
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> controller.tryRunNetworkRetirementPreparation(source, () -> {
                    assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty());
                    assertTrue(controller.tryRunNetworkRetirementPreparation(source, () ->
                            assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty())));
                    assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty());
                    throw failure;
                })));
        controller.tryFenceNetworkSettlementWrites(plan).orElseThrow().close();
    }

    @Test
    void networkRetirementDoesNotHoldAdmissionMonitorDuringCallbacks() throws Exception {
        var controller = new BlockDataController();
        var world = mock(World.class);
        when(world.getName()).thenReturn("world");
        var receiver = new Location(world, 16, 64, 0);
        var plan = networkPlan();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var retirement = workers.submit(() -> controller.tryRunNetworkRetirementPreparation(receiver, () -> {
                entered.countDown();
                await(release);
            }));
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var refused = workers.submit(() -> {
                    var possible = controller.tryFenceNetworkSettlementWrites(plan);
                    possible.ifPresent(ADataController.EndpointWriteFence::close);
                    return possible.isEmpty();
                });
                assertTrue(refused.get(5, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
            assertTrue(retirement.get(5, TimeUnit.SECONDS));
        }
        controller.tryFenceNetworkSettlementWrites(plan).orElseThrow().close();
    }

    @Test
    void networkRetirementRefusesHeldDependentBeforeSupportCallbackAndReleasesPreparation() {
        var controller = new BlockDataController();
        var world = mock(World.class);
        when(world.getName()).thenReturn("world");
        var support = new Location(world, 16, 63, 0);
        var dependent = new Location(world, 16, 64, 0);
        var dependentPlan = networkPlan();
        var supportPlan = networkPlanWithLowerReceiver(dependentPlan);
        var callbacks = new AtomicInteger();
        var fence = controller.tryFenceNetworkSettlementWrites(dependentPlan).orElseThrow();
        try {
            assertFalse(controller.tryRunNetworkRetirementPreparation(support, dependent, callbacks::incrementAndGet));
            assertEquals(0, callbacks.get());
        } finally {
            fence.close();
        }
        // The failed second admission must not leak the first preparation.
        controller.tryFenceNetworkSettlementWrites(supportPlan).orElseThrow().close();
        assertTrue(controller.tryRunNetworkRetirementPreparation(support, dependent, callbacks::incrementAndGet));
        assertEquals(1, callbacks.get());
    }

    @Test
    void networkRetirementRetainsBothPreparationsThroughNestedCallbacksAndFailure() {
        var controller = new BlockDataController();
        var world = mock(World.class);
        when(world.getName()).thenReturn("world");
        var support = new Location(world, 16, 63, 0);
        var dependent = new Location(world, 16, 64, 0);
        var dependentPlan = networkPlan();
        var supportPlan = networkPlanWithLowerReceiver(dependentPlan);
        var failure = new IllegalStateException("paired callback failed");
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> controller.tryRunNetworkRetirementPreparation(support, dependent, () -> {
                    assertTrue(controller.tryFenceNetworkSettlementWrites(supportPlan).isEmpty());
                    assertTrue(controller.tryFenceNetworkSettlementWrites(dependentPlan).isEmpty());
                    assertTrue(controller.tryRunNetworkRetirementPreparation(dependent, () ->
                            assertTrue(controller.tryFenceNetworkSettlementWrites(dependentPlan).isEmpty())));
                    assertTrue(controller.tryFenceNetworkSettlementWrites(dependentPlan).isEmpty());
                    throw failure;
                })));
        controller.tryFenceNetworkSettlementWrites(supportPlan).orElseThrow().close();
        controller.tryFenceNetworkSettlementWrites(dependentPlan).orElseThrow().close();
        assertTrue(controller.tryRunNetworkRetirementPreparation(support, support, () ->
                assertTrue(controller.tryFenceNetworkSettlementWrites(supportPlan).isEmpty())));
        controller.tryFenceNetworkSettlementWrites(supportPlan).orElseThrow().close();
    }

    private static NetworkSettlementBatch networkPlanWithLowerReceiver(NetworkSettlementBatch original) {
        var account = original.accounts().get(0);
        var lower = new NetworkSettlementBatch.ChargeChange(
                "world;16:63:0", account.chunk(), account.slimefunId(), account.generationId(),
                account.base64Values(), account.beforeCharge(), account.afterCharge());
        return new NetworkSettlementBatch(
                original.fuel(), original.sourceChargeBase64(), original.actuallyProduced(), original.unallocated(),
                List.of(lower, original.accounts().get(1)));
    }

    @Test
    void networkFenceRefusesWholeChunkAndWorldRemovalBeforeAnyCacheOrSqlChanges() {
        var controller = new BlockDataController();
        var plan = networkPlan();
        var world = mock(World.class);
        when(world.getName()).thenReturn("world");
        var sourceChunk = mock(Chunk.class);
        when(sourceChunk.getWorld()).thenReturn(world);
        when(sourceChunk.getX()).thenReturn(0);
        when(sourceChunk.getZ()).thenReturn(0);
        var receiverChunk = mock(Chunk.class);
        when(receiverChunk.getWorld()).thenReturn(world);
        when(receiverChunk.getX()).thenReturn(1);
        when(receiverChunk.getZ()).thenReturn(0);

        var fence = controller.tryFenceNetworkSettlementWrites(plan).orElseThrow();
        // The custody fence itself is counted as one pending write hold.
        assertEquals(1, controller.getPendingWriteTaskCount());
        try {
            assertThrows(IllegalStateException.class, () -> controller.removeAllDataInChunk(sourceChunk));
            assertThrows(IllegalStateException.class, () -> controller.removeAllDataInChunk(receiverChunk));
            assertThrows(IllegalStateException.class, () -> controller.removeAllDataInWorld(world));
            // No additional DB queue was admitted by any rejected deletion.
            assertEquals(1, controller.getPendingWriteTaskCount());
            assertTrue(controller.getAllLoadedChunkData().isEmpty());
            assertTrue(controller.tryRunNetworkBulkRetirementPreparation(
                    location -> location.startsWith("other;"), () -> {}));
            assertFalse(controller.tryRunNetworkBulkRetirementPreparation(
                    location -> location.startsWith("world;"), () -> {
                        throw new AssertionError("Blocked world removal ran callbacks");
                    }));
        } finally {
            fence.close();
        }
        assertEquals(0, controller.getPendingWriteTaskCount());
        controller.tryFenceNetworkSettlementWrites(plan).orElseThrow().close();
    }

    @Test
    void networkBulkRetirementHoldsExactScopeThroughNestedAndFailedCallbacks() throws Exception {
        var controller = new BlockDataController();
        var plan = networkPlan();
        String worldPrefix = "world;";
        var sourceChunk = (java.util.function.Predicate<String>) location ->
                location.startsWith(worldPrefix)
                        && InventoryRecoveryLocations.isInChunk(location, worldPrefix, 0, 0);
        var otherChunk = (java.util.function.Predicate<String>) location ->
                location.startsWith(worldPrefix)
                        && InventoryRecoveryLocations.isInChunk(location, worldPrefix, 8, 0);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var callbackFailure = new IllegalStateException("controlled bulk retirement failure");
        try (var workers = Executors.newFixedThreadPool(2)) {
            var inFlight = workers.submit(() ->
                    assertSame(callbackFailure, assertThrows(IllegalStateException.class,
                            () -> controller.tryRunNetworkBulkRetirementPreparation(sourceChunk, () -> {
                                entered.countDown();
                                await(release);
                                assertTrue(controller.tryRunNetworkBulkRetirementPreparation(sourceChunk, () ->
                                        assertTrue(controller.tryFenceNetworkSettlementWrites(plan).isEmpty())));
                                throw callbackFailure;
                            }))));
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var refused = workers.submit(() -> {
                    var possible = controller.tryFenceNetworkSettlementWrites(plan);
                    possible.ifPresent(ADataController.EndpointWriteFence::close);
                    return possible.isEmpty();
                });
                assertTrue(refused.get(5, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
            inFlight.get(5, TimeUnit.SECONDS);
        }
        controller.tryFenceNetworkSettlementWrites(plan).orElseThrow().close();
        // A different chunk does not reserve the generator or either receiver.
        assertTrue(controller.tryRunNetworkBulkRetirementPreparation(otherChunk, () ->
                controller.tryFenceNetworkSettlementWrites(plan).orElseThrow().close()));
    }

    private static Object blockControllerField(BlockDataController controller, String name) throws Exception {
        var field = BlockDataController.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(controller);
    }

    private static LinkedKey delayedKey(String location) {
        var key = new RecordKey(DataScope.BLOCK_DATA);
        key.addCondition(FieldKey.LOCATION, location);
        key.addCondition(FieldKey.DATA_KEY, "energy-charge");
        return new LinkedKey(new LocationKey(DataScope.NONE, location), key);
    }

    private static NetworkSettlementBatch networkPlan() {
        var provisioned = fuelPlan();
        var before = provisioned.after();
        var after = new HashMap<>(before.data());
        after.put(FuelCheckpointBatch.REVISION, UUID.randomUUID().toString());
        var fuel = new FuelCheckpointBatch(provisioned.location(), provisioned.chunk(), provisioned.slimefunId(),
                before, new FuelCheckpointBatch.State(after, before.inventory()));
        return new NetworkSettlementBatch(fuel, false, 3L, 0L, List.of(
                new NetworkSettlementBatch.ChargeChange(
                        "world;16:64:0", "world;1:0", "CAPACITOR", UUID.randomUUID(), false, "0", "1"),
                new NetworkSettlementBatch.ChargeChange(
                        "world;32:64:0", "world;2:0", "CAPACITOR", UUID.randomUUID(), false, "0", "2")));
    }

    private static FuelCheckpointBatch fuelPlan() {
        return FuelCheckpointBatch.provisionIdle("world;0:64:0", "world;0:0", "GENERATOR",
                Map.of(), Map.of(), 0L, false, UUID.randomUUID(), UUID.randomUUID());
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
        private final AtomicBoolean pendingNetworkPreQueue = new AtomicBoolean();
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

        private boolean moveScopeIdle(String source, String target) {
            return runIfWriteScopesIdle(
                    scope -> BlockDataController.intersectsMoveWriteScope(scope, source, target), () -> {});
        }

        private Optional<EndpointWriteFence> fence(String source, String target) {
            return tryFenceOrdinaryWriteEndpoints(source, target);
        }

        private FuelRestoreTicket restoreTicket(FuelCheckpointBatch plan) {
            return readFuelRestore(plan.location(), plan.chunk(), plan.slimefunId(), plan.after().data());
        }

        private Optional<EndpointWriteFence> fuelFence(String location) {
            return tryFenceFuelCheckpointWrites(location);
        }

        private FuelCheckpointWriteReceipt fuel(FuelCheckpointBatch batch, EndpointWriteFence fence) {
            return submitFencedFuelCheckpoint(batch, fence);
        }

        @Override
        protected boolean hasPendingNetworkPreQueueWork(Set<String> endpoints) {
            // Lock-free, deterministic stand-in for the real controller's
            // concurrent delayed metadata and inventory-chain indexes.
            return pendingNetworkPreQueue.get();
        }

        private Optional<EndpointWriteFence> networkFence(NetworkSettlementBatch batch) {
            return tryFenceNetworkSettlementWrites(batch);
        }

        private NetworkSettlementWriteReceipt network(NetworkSettlementBatch batch, EndpointWriteFence fence) {
            return submitFencedNetworkSettlement(batch, fence);
        }

        private BlockRecordWriteReceipt staged(
                OrdinaryRelocationJournal.PreparedIntent prepared, EndpointWriteFence fence) {
            return submitStagedOrdinaryRelocation(prepared, fence);
        }

        private CompletableFuture<Void> generic(Runnable action) {
            return scheduleWriteTaskWithCompletion(action);
        }

        private void drain(String location) throws Exception {
            getCurrentWriteCompletion(new LocationKey(DataScope.NONE, location)).get(5, TimeUnit.SECONDS);
        }

        private void direct() {
            setData(new RecordKey(DataScope.BLOCK_RECORD), new RecordSet());
        }

        private BlockRecordWriteReceipt parentAt(String location, Runnable body) {
            var key = new RecordKey(DataScope.BLOCK_RECORD);
            key.addCondition(FieldKey.LOCATION, location);
            return scheduleBlockRecordWriteWithExecutionReceipt(new LocationKey(DataScope.NONE, location), key, body);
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
