package jmp0.abc.analysis.execution;
import jmp0.abc.analysis.*;
import jmp0.abc.analysis.cache.ResultCache;
import jmp0.abc.analysis.fixtures.AnalysisFixtures;
import jmp0.abc.analysis.model.*;
import jmp0.abc.analysis.workspace.WorkspaceManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ResourceControlTest {
    @TempDir Path directory;
    @Test void queueSaturationAndTimeoutDoNotReleasePhysicalWorker() throws Exception {
        var executor = new AnalysisExecutor(new AnalysisLimits(1, 150, 1024));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
            var first = executor.submit(() -> { entered.countDown(); release.await(); return 1; });
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            AtomicBoolean ran = new AtomicBoolean();
            var queued = executor.submit(() -> { ran.set(true); return 2; });
            assertEquals("BUSY", assertThrows(AnalysisException.class, () -> executor.submit(() -> 3)).diagnostic().code());
            assertEquals("TIMEOUT", ((AnalysisException) assertThrows(ExecutionException.class,
                    () -> first.get(2, TimeUnit.SECONDS)).getCause()).diagnostic().code());
            assertThrows(ExecutionException.class, () -> queued.get(2, TimeUnit.SECONDS));
            assertTrue(executor.state().running());
            assertTrue(executor.state().stopping());
            assertFalse(ran.get());
            release.countDown();
            assertEquals(4, executor.execute(() -> 4));
            assertFalse(ran.get(), "Expired queued task must never enter the engine");
        } finally { release.countDown(); executor.close(); }
    }

    @Test void cancellationReturnsBeforeAnUncooperativeTaskStops() throws Exception {
        var executor = new AnalysisExecutor(new AnalysisLimits(2, 5000, 0));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var caller = Executors.newSingleThreadExecutor();
        var token = new CancellationToken();
        try {
            var request = caller.submit(() -> token.call(() -> executor.execute(() -> {
                entered.countDown(); release.await(); return 1;
            })));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            token.cancel();
            assertEquals("CANCELLED", ((AnalysisException) assertThrows(ExecutionException.class,
                    () -> request.get(2, TimeUnit.SECONDS)).getCause()).diagnostic().code());
            assertTrue(executor.state().running());
            var next = executor.submit(() -> 2);
            assertFalse(next.isDone());
            release.countDown();
            assertEquals(2, next.get(2, TimeUnit.SECONDS));
        } finally { release.countDown(); executor.close(); caller.shutdownNow(); }
    }

    @Test void cacheEvictsAndNeverPublishesCancelledComputation() throws Exception {
        var cache = new ResultCache(800);
        assertEquals("a".repeat(100), cache.get("first", () -> "a".repeat(100)));
        cache.get("second", () -> "b".repeat(100));
        assertTrue(cache.stats().bytes() <= 800);
        assertEquals(1, cache.stats().entries());
        var token = new CancellationToken();
        assertThrows(AnalysisException.class, () -> token.call(() -> cache.get("cancelled", () -> {
            token.cancel(); return "discard";
        })));
        assertEquals("fresh", cache.get("cancelled", () -> "fresh"));
        assertTrue(cache.stats().bytes() <= cache.stats().budgetBytes());
    }

    @Test void cancelledIndexIsDiscardedThenRebuiltAndReused() throws Exception {
        try (var workspace = new WorkspaceManager()) {
            workspace.open(AnalysisFixtures.abc(directory).toString());
            var project = workspace.requireProject();
            var token = new CancellationToken();
            AtomicBoolean cancel = new AtomicBoolean(true);
            project.configure(4096, () -> {
                workspace.refresh();
                if (project.xrefState().equals("BUILDING") && cancel.get()) token.cancel();
            });
            assertThrows(AnalysisException.class, () -> token.call(project::xrefs));
            assertEquals("NOT_BUILT", project.xrefState());
            assertEquals(0, project.cache().stats().entries());
            cancel.set(false);
            var built = project.xrefs();
            assertSame(built, project.xrefs());
            assertEquals(2, project.indexBuilds());
            assertEquals("READY", project.xrefState());
        }
    }

    @Test void immutableResultsAreReusedAndProjectSwitchClearsCaches() throws Exception {
        try (var service = new AnalysisService(new AnalysisLimits(4, 5000, 64 * 1024 * 1024))) {
            String path = AnalysisFixtures.abc(directory).toString();
            service.openArchive(path);
            var first = service.getBytecode("L_GLOBAL;", "ff");
            assertSame(first, service.getBytecode("L_GLOBAL;", "ff"));
            service.getXrefsToClass("L_GLOBAL;");
            service.getXrefsToClass("L_GLOBAL;");
            assertEquals(1, service.status().indexBuilds());
            assertTrue(service.status().cache().hits() > 0);
            assertTrue(service.status().cache().bytes() > 0);
            for (int i = 0; i < 5; i++) {
                service.openArchive(path);
                assertEquals(0, service.status().cache().bytes());
                assertEquals(0, service.status().indexBuilds());
                assertNotSame(first, service.getBytecode("L_GLOBAL;", "ff"));
            }
            service.closeArchive();
            assertNull(service.status().project());
            assertNull(service.status().cache());
        }
    }
}
