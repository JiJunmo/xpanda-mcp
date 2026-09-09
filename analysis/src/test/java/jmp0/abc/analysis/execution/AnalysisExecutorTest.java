package jmp0.abc.analysis.execution;

import jmp0.abc.analysis.AnalysisException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class AnalysisExecutorTest {
    @Test
    void serializesAcceptedWorkAndRunsCleanupAfterIt() throws Exception {
        AnalysisExecutor executor = new AnalysisExecutor();
        var closer = Executors.newSingleThreadExecutor();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch cleanupStarted = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        List<Integer> order = new ArrayList<>();
        try {
            var first = executor.submit(() -> {
                firstStarted.countDown();
                assertTrue(releaseFirst.await(5, TimeUnit.SECONDS));
                order.add(1);
                return 1;
            });
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            var second = executor.submit(() -> { order.add(2); return 2; });
            assertFalse(second.isDone(), "A later operation cannot enter the engine while the first owns it");
            var closed = closer.submit(() -> executor.close(() -> {
                order.add(3);
                cleanupStarted.countDown();
                try { assertTrue(releaseCleanup.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
            }));
            releaseFirst.countDown();
            assertTrue(cleanupStarted.await(5, TimeUnit.SECONDS));
            assertEquals(List.of(1, 2, 3), order);
            assertEquals(1, first.get());
            assertEquals(2, second.get());
            assertFalse(closed.isDone(), "close must wait for resource cleanup");
            assertEquals("SERVICE_CLOSED", assertThrows(AnalysisException.class, () -> executor.execute(() -> 4)).diagnostic().code());
            releaseCleanup.countDown();
            closed.get(5, TimeUnit.SECONDS);
        } finally {
            releaseFirst.countDown();
            releaseCleanup.countDown();
            executor.close();
            closer.shutdownNow();
        }
    }

    @Test
    void anOperationFailureDoesNotPoisonTheWorker() {
        try (AnalysisExecutor executor = new AnalysisExecutor()) {
            AnalysisException failure = new AnalysisException("PARSE_FAILED", "bad input");
            assertSame(failure, assertThrows(AnalysisException.class, () -> executor.execute(() -> { throw failure; })));
            assertEquals(42, executor.execute(() -> 42));
        }
    }

    @Test
    void interruptingTheWaitingCallerDoesNotReleaseTheRunningEngineOperation() throws Exception {
        AnalysisExecutor executor = new AnalysisExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread caller = new Thread(() -> {
            try {
                executor.execute(() -> {
                    started.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return null;
                });
            } catch (Throwable error) {
                failure.set(error);
                interrupted.set(Thread.currentThread().isInterrupted());
            }
        });
        try {
            caller.start();
            assertTrue(started.await(5, TimeUnit.SECONDS));
            caller.interrupt();
            caller.join(5000);
            assertFalse(caller.isAlive());
            assertInstanceOf(AnalysisException.class, failure.get());
            assertEquals("WAIT_INTERRUPTED", ((AnalysisException) failure.get()).diagnostic().code());
            assertTrue(interrupted.get());
            var next = executor.submit(() -> "next");
            assertFalse(next.isDone());
            release.countDown();
            assertEquals("next", next.get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            caller.join(5000);
            executor.close();
        }
    }
}
