package io.github.thebusybiscuit.slimefun4.core.services;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import city.norain.slimefun4.utils.SlimefunRejectedExecutionHandler;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class ThreadServiceAdmissionTest {

    @Test
    void stoppedPrimaryRejectsWithoutConsultingFallback() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.primary.shutdown();
            var executions = new AtomicInteger();

            assertThrows(RejectedExecutionException.class, () -> fixture.primary.submit(executions::incrementAndGet));

            fixture.slimefun.verifyNoInteractions();
            assertEquals(0, executions.get());
            assertFalse(fixture.fallback.isShutdown());
        }
    }

    @Test
    void stoppedFallbackCannotMakePrimarySubmissionAppearAccepted() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.fallback.shutdown();
            var executions = new AtomicInteger();

            assertThrows(RejectedExecutionException.class, () -> fixture.primary.submit(executions::incrementAndGet));

            assertEquals(0, executions.get());
            assertFalse(fixture.primary.isShutdown());
        }
    }

    @Test
    void fallbackShutdownAfterServiceCheckPropagatesRejection() throws Exception {
        try (var fixture = new Fixture()) {
            var enteredSubmission = new AtomicBoolean();
            var executions = new AtomicInteger();
            fixture.cachedPool().setThreadFactory(runnable -> {
                // The service's shutdown check has passed, but the executor has not accepted its new worker.
                enteredSubmission.set(true);
                fixture.fallback.shutdown();
                return new Thread(runnable, "Rejected fallback worker");
            });

            assertThrows(RejectedExecutionException.class, () -> fixture.primary.submit(executions::incrementAndGet));

            assertTrue(enteredSubmission.get());
            assertTrue(fixture.fallback.isShutdown());
            assertEquals(0, executions.get());
            assertFalse(fixture.primary.isShutdown());
        }
    }

    @Test
    void acceptedFallbackExecutesOriginalFutureExactlyOnce() throws Exception {
        try (var fixture = new Fixture()) {
            var executions = new AtomicInteger();

            var submitted = fixture.primary.submit(() -> {
                executions.incrementAndGet();
                return Thread.currentThread().getName();
            });

            assertEquals("Slimefun - Fallback-Service", submitted.get(5, TimeUnit.SECONDS));
            assertEquals(1, executions.get());
            assertFalse(fixture.primary.isShutdown());
            assertFalse(fixture.fallback.isShutdown());
        }
    }

    @Test
    void acceptedBodyFailureRemainsAnExecutionOutcome() throws Exception {
        try (var fixture = new Fixture()) {
            var executions = new AtomicInteger();

            var submitted = fixture.primary.submit(() -> {
                executions.incrementAndGet();
                throw new IllegalStateException("controlled accepted-body failure");
            });

            var failure = assertThrows(ExecutionException.class, () -> submitted.get(5, TimeUnit.SECONDS));
            assertInstanceOf(IllegalStateException.class, failure.getCause());
            assertEquals("controlled accepted-body failure", failure.getCause().getMessage());
            assertEquals(1, executions.get());
        }
    }

    @Test
    void legacyVoidMethodRetainsSilentRefusalAfterShutdown() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.fallback.shutdown();
            var executions = new AtomicInteger();

            assertDoesNotThrow(() -> fixture.fallback.newThread(fixture.plugin, "legacy", executions::incrementAndGet));
            assertFalse(fixture.fallback.tryNewThread(fixture.plugin, "explicit", executions::incrementAndGet));
            assertEquals(0, executions.get());
        }
    }

    @Test
    void missingPluginProducesExplicitRejectionBeforeFallback() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.slimefun.when(Slimefun::instance).thenReturn(null);
            var executions = new AtomicInteger();

            assertThrows(RejectedExecutionException.class, () -> fixture.primary.submit(executions::incrementAndGet));

            assertEquals(0, executions.get());
            assertFalse(fixture.fallback.isShutdown());
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final Slimefun plugin = mock(Slimefun.class);
        private final ThreadService fallback;
        private final ThreadPoolExecutor primary;
        private final MockedStatic<Slimefun> slimefun;
        private final CountDownLatch releasePrimary = new CountDownLatch(1);

        private Fixture() throws Exception {
            when(plugin.getName()).thenReturn("Slimefun");
            var logger = Logger.getLogger(ThreadServiceAdmissionTest.class.getName());
            when(plugin.getLogger()).thenReturn(logger);
            fallback = new ThreadService(plugin);
            primary = new ThreadPoolExecutor(
                    1, 1, 0, TimeUnit.MILLISECONDS, new SynchronousQueue<>(), new SlimefunRejectedExecutionHandler());
            var primaryStarted = new CountDownLatch(1);
            primary.execute(() -> {
                primaryStarted.countDown();
                try {
                    releasePrimary.await();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(primaryStarted.await(5, TimeUnit.SECONDS));
            // Static mocks remain on the submitting test thread. Actual fallback bodies run on the real cached pool.
            slimefun = mockStatic(Slimefun.class);
            slimefun.when(Slimefun::instance).thenReturn(plugin);
            slimefun.when(Slimefun::getThreadService).thenReturn(fallback);
            slimefun.when(Slimefun::logger).thenReturn(logger);
        }

        private ThreadPoolExecutor cachedPool() throws Exception {
            var field = ThreadService.class.getDeclaredField("cachedPool");
            field.setAccessible(true);
            return (ThreadPoolExecutor) field.get(fallback);
        }

        @Override
        public void close() throws Exception {
            try {
                releasePrimary.countDown();
                primary.shutdownNow();
                fallback.shutdown();
                assertTrue(primary.awaitTermination(5, TimeUnit.SECONDS));
                assertTrue(cachedPool().awaitTermination(5, TimeUnit.SECONDS));
            } finally {
                slimefun.close();
            }
        }
    }
}
