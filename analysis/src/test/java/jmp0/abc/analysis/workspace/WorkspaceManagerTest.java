package jmp0.abc.analysis.workspace;

import jmp0.abc.analysis.AnalysisException;
import jmp0.abc.analysis.fixtures.AnalysisFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class WorkspaceManagerTest {
    @TempDir Path directory;

    @Test
    void replacementAndCloseClearOwnedIndexesAndReleaseEngineReferences() throws Exception {
        Path first = AnalysisFixtures.abc(directory);
        Path second = AnalysisFixtures.renamedAbc(directory);
        try (WorkspaceManager workspace = new WorkspaceManager()) {
            workspace.open(first.toString());
            AnalysisProject previous = workspace.requireProject();
            var index = previous.xrefs();
            var published = index.methodReferences("L_GLOBAL;", "ff");
            assertFalse(published.items().isEmpty());
            workspace.open(second.toString());
            assertThrows(IllegalStateException.class, previous::file);
            assertThrows(IllegalStateException.class, previous::manifest);
            assertTrue(index.methodReferences("L_GLOBAL;", "ff").items().isEmpty());
            assertTrue(index.stringsMatching("").isEmpty());
            assertFalse(published.items().isEmpty());

            AnalysisProject current = workspace.requireProject();
            var currentIndex = current.xrefs();
            assertFalse(currentIndex.methodReferences("L_SECOND;", "ff").items().isEmpty());
            workspace.close();
            assertThrows(AnalysisException.class, workspace::requireProject);
            assertThrows(IllegalStateException.class, current::file);
            assertTrue(currentIndex.methodReferences("L_SECOND;", "ff").items().isEmpty());
        }
        try (var entries = Files.list(directory)) { assertEquals(2, entries.count()); }
    }
}
