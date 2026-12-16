package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class BlockInventorySaveChainTest {

    @Test
    void stalledStageDoesNotHoldGlobalChainMonitorOrAllowSameOwnerToOvertake() throws Exception {
        var controller = new BlockDataController();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var database = new CompletableFuture<Void>();
        var nextRan = new AtomicBoolean();
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> controller.chainInventorySave("block:first", () -> {
                entered.countDown();
                await(release);
                return database;
            }));
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            var next = workers.submit(() -> controller.chainInventorySave("block:first", () -> {
                        nextRan.set(true);
                        return CompletableFuture.completedFuture(null);
                    }))
                    .get(5, TimeUnit.SECONDS);
            assertFalse(nextRan.get());
            assertFalse(next.isDone());

            var independent = workers.submit(() ->
                            controller.chainInventorySave("block:other", () -> CompletableFuture.completedFuture(null)))
                    .get(5, TimeUnit.SECONDS);
            independent.get(5, TimeUnit.SECONDS);
            assertFalse(nextRan.get());

            release.countDown();
            var firstResult = first.get(5, TimeUnit.SECONDS);
            assertFalse(firstResult.isDone());
            database.complete(null);
            firstResult.get(5, TimeUnit.SECONDS);
            next.get(5, TimeUnit.SECONDS);
            assertTrue(nextRan.get());
        } finally {
            release.countDown();
            database.complete(null);
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void callerCompletionAndCancellationCannotReleaseInternalPersistenceBarrier() {
        var controller = new BlockDataController();
        var firstDatabase = new CompletableFuture<Void>();
        var secondDatabase = new CompletableFuture<Void>();
        var trace = new ArrayList<String>();

        var first = controller.chainInventorySave("block:first", () -> {
            trace.add("first");
            return firstDatabase;
        });
        var second = controller.chainInventorySave("block:first", () -> {
            trace.add("second");
            return secondDatabase;
        });
        var third = controller.chainInventorySave("block:first", () -> {
            trace.add("third");
            return CompletableFuture.completedFuture(null);
        });

        assertTrue(first.complete(null));
        assertTrue(second.cancel(false));
        assertEquals(List.of("first"), trace);
        assertFalse(third.isDone());

        firstDatabase.complete(null);
        assertEquals(List.of("first", "second"), trace);
        assertFalse(third.isDone());
        secondDatabase.complete(null);
        third.join();
        assertEquals(List.of("first", "second", "third"), trace);
    }

    @Test
    void failedOrThrowingStageReleasesNextAttemptWithoutPretendingToSucceed() {
        var controller = new BlockDataController();
        var database = new CompletableFuture<Void>();
        var first = controller.chainInventorySave("block:first", () -> database);
        var second = controller.chainInventorySave("block:first", () -> {
            throw new IllegalStateException("controlled stage failure");
        });
        var third = controller.chainInventorySave("block:first", () -> CompletableFuture.completedFuture(null));

        database.completeExceptionally(new IllegalStateException("controlled database failure"));
        assertThrows(CompletionException.class, first::join);
        assertThrows(CompletionException.class, second::join);
        third.join();
        controller
                .chainInventorySave("block:first", () -> CompletableFuture.completedFuture(null))
                .join();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out awaiting controlled inventory stage");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }
}
