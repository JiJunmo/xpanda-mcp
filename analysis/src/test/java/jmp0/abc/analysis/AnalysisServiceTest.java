package jmp0.abc.analysis;

import jmp0.abc.analysis.fixtures.AnalysisFixtures;
import jmp0.abc.analysis.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class AnalysisServiceTest {
    private static final String CLASS = "L_GLOBAL;";
    private static final SymbolRef INITIALIZER = SymbolRef.method(CLASS, "#16705585257253883735#");
    @TempDir Path directory;

    @Test
    void queriesWorkWithoutGuiOrProtocolLibraries() throws Exception {
        for (String unavailable : List.of("jmp0.abc.gui.data.PandaProjectInfo", "jmp0.abc.mcp.McpMain",
                "com.google.gson.JsonObject", "io.modelcontextprotocol.server.McpServer")) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName(unavailable));
        }
        Path abc = AnalysisFixtures.abc(directory);
        try (AnalysisService service = new AnalysisService()) {
            ProjectInfo project = service.openArchive(abc.toString());
            assertEquals(2, project.classCount());
            assertNull(project.abcEntry());
            assertEquals(64, project.sha256().length());
            assertEquals(Set.of(CLASS, "L_ESSlotNumberAnnotation;"), classNames(service));
            assertTrue(service.getClassInfo(CLASS).methods().stream()
                    .anyMatch(method -> method.symbol().name().equals("ff") && method.argumentCount() != null));
            SourceResult source = service.getMethodSource(CLASS, "ff");
            assertEquals(SourceResult.Format.PSEUDO, source.format());
            assertTrue(source.text().contains("function ff("));
            assertTrue(service.getClassSource(CLASS).text().contains("function md5("));
            assertEquals(SourceResult.Format.DISASSEMBLY, service.getBytecode(CLASS, "ff").format());
            assertTrue(service.getBytecode(CLASS, "ff").text().contains("callrange"));
            assertEquals(List.of(SymbolRef.method(CLASS, "ff")), service.searchSymbol("^ff$", "method").items());
            assertEquals(List.of(new ClassMatch(SymbolRef.clazz(CLASS), false)), service.searchClasses("GLOBAL").items());
            assertEquals(List.of(new ClassMatch(SymbolRef.clazz(CLASS), true)), service.searchClasses("md5 of admin").items());
            assertEquals(List.of(new TextMatch(TextMatch.Kind.STRING, INITIALIZER, "md5 of admin is ")),
                    service.searchText("md5 of admin is ", "string").items());
            assertTrue(service.searchText("callrange", "code").items().stream()
                    .anyMatch(match -> match.source().equals(SymbolRef.method(CLASS, "ff"))));
            var methodXrefs = service.getXrefsToMethod(CLASS, "ff");
            assertEquals(1, methodXrefs.items().size());
            Xref reference = methodXrefs.items().get(0);
            assertEquals(INITIALIZER, reference.source());
            assertEquals(SymbolRef.method(CLASS, "ff"), reference.target());
            assertEquals(Xref.Evidence.DIRECT, reference.evidence());
            assertNotNull(reference.sourceId());
            assertNotNull(reference.targetId());
            assertNotNull(reference.instructionOffset());
            assertTrue(service.getXrefsToField(CLASS, "absent").items().isEmpty());
            assertEquals(Set.of(INITIALIZER, SymbolRef.method(CLASS, "func_main_0")), service.getXrefsToClass(CLASS).items()
                    .stream().map(Xref::source).collect(Collectors.toSet()));
            assertNull(service.getInheritanceHierarchy(CLASS).parent());
            assertEquals(ManifestInfo.Status.RAW_ABC, service.getManifestInfo().status());
            assertThrows(UnsupportedOperationException.class, () -> methodXrefs.items().clear());
            assertThrows(UnsupportedOperationException.class, () -> service.getClassInfo(CLASS).methods().clear());
        }
        try (var entries = Files.list(directory)) { assertEquals(List.of(abc), entries.toList()); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"hap", "zip"})
    void archiveIsAnInMemorySnapshotWithoutSiblingDirectories(String extension) throws Exception {
        String manifest = "{\"module\":{\"name\":\"鸿蒙测试🧪\"}}";
        Path archive = AnalysisFixtures.archive(directory.resolve("中文 归档." + extension), manifest, true);
        try (AnalysisService service = new AnalysisService()) {
            assertEquals("ets/modules.abc", service.openArchive(archive.toString()).abcEntry());
            assertEquals(new ManifestInfo(ManifestInfo.Status.PRESENT, "module.json", manifest), service.getManifestInfo());
            try (var entries = Files.list(directory)) { assertEquals(List.of(archive), entries.toList()); }
            Files.delete(archive);
            assertEquals(manifest, service.getManifestInfo().content());
            assertTrue(classNames(service).contains(CLASS));
            assertTrue(service.getBytecode(CLASS, "ff").hasCode());
        }
        try (var entries = Files.list(directory)) { assertEquals(0, entries.count()); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "invalid-abc", "no-abc", "invalid-zip"})
    void failedOpenPreservesProjectAndBuiltReferences(String type) throws Exception {
        Path valid = AnalysisFixtures.abc(directory);
        Path invalid = switch (type) {
            case "missing" -> directory.resolve("missing.abc");
            case "invalid-abc" -> Files.write(directory.resolve("invalid.abc"), new byte[64]);
            case "no-abc" -> AnalysisFixtures.archive(directory.resolve("empty.hap"), "{}", false);
            case "invalid-zip" -> Files.writeString(directory.resolve("invalid.zip"), "bad zip");
            default -> throw new AssertionError(type);
        };
        try (AnalysisService service = new AnalysisService()) {
            ProjectInfo previous = service.openArchive(valid.toString());
            ListResult<Xref> refs = service.getXrefsToMethod(CLASS, "ff");
            AnalysisException error = assertThrows(AnalysisException.class, () -> service.openArchive(invalid.toString()));
            assertEquals(type.equals("missing") ? "FILE_NOT_FOUND" : "PARSE_FAILED", error.diagnostic().code());
            assertEquals(previous, service.getProjectInfo());
            assertEquals(refs, service.getXrefsToMethod(CLASS, "ff"));
            assertTrue(service.getBytecode(CLASS, "ff").hasCode());
        }
    }

    @Test
    void servicesAreIsolatedAndSwitchingReplacesAllProjectState() throws Exception {
        Path first = AnalysisFixtures.abc(directory);
        Path second = AnalysisFixtures.renamedAbc(directory);
        try (AnalysisService left = new AnalysisService(); AnalysisService right = new AnalysisService()) {
            ProjectInfo old = left.openArchive(first.toString());
            var snapshot = left.getXrefsToMethod(CLASS, "ff");
            assertFalse(snapshot.items().isEmpty());
            right.openArchive(second.toString());
            assertTrue(classNames(left).contains(CLASS));
            assertTrue(classNames(right).contains("L_SECOND;"));
            assertFalse(classNames(right).contains(CLASS));
            ProjectInfo replacement = left.openArchive(second.toString());
            assertNotEquals(old.id(), replacement.id());
            assertNotEquals(old.sha256(), replacement.sha256());
            assertTrue(left.getXrefsToMethod(CLASS, "ff").items().isEmpty());
            assertFalse(left.getXrefsToMethod("L_SECOND;", "ff").items().isEmpty());
            assertEquals(INITIALIZER, snapshot.items().get(0).source(), "Published DTOs survive project disposal");
            left.closeArchive();
            assertCode("NO_PROJECT", left::getProjectTree);
            assertTrue(right.getBytecode("L_SECOND;", "ff").hasCode());
            left.openArchive(first.toString());
            assertFalse(left.getXrefsToMethod(CLASS, "ff").items().isEmpty());
        }
    }

    @Test
    void reportsDomainFailuresAndEmptyResultsAsDifferentValues() throws Exception {
        try (AnalysisService service = new AnalysisService()) {
            assertCode("NO_PROJECT", service::getProjectTree);
            service.openArchive(AnalysisFixtures.abc(directory).toString());
            assertCode("SYMBOL_NOT_FOUND", () -> service.getClassInfo("Lmissing;"));
            assertCode("SYMBOL_NOT_FOUND", () -> service.getBytecode(CLASS, "missing"));
            assertTrue(service.searchSymbol("^absent$", "all").items().isEmpty());
            assertTrue(service.searchText("没有匹配🧪", "all").items().isEmpty());
            assertCode("INVALID_ARGUMENT", () -> service.searchSymbol("[", "all"));
        }
    }

    @Test
    void concurrentCallersReceiveConsistentResultsAndClosedServiceRejectsWork() throws Exception {
        AnalysisService service = new AnalysisService();
        var callers = Executors.newFixedThreadPool(6);
        try {
            service.openArchive(AnalysisFixtures.abc(directory).toString());
            List<Callable<String>> operations = IntStream.range(0, 24)
                    .<Callable<String>>mapToObj(i -> () -> service.getBytecode(CLASS, "ff").text()).toList();
            var results = callers.invokeAll(operations);
            String expected = results.get(0).get();
            for (var result : results) assertEquals(expected, result.get());
        } finally {
            callers.shutdownNow();
            service.close();
        }
        service.close();
        assertCode("SERVICE_CLOSED", service::getProjectTree);
        assertCode("SERVICE_CLOSED", () -> service.openArchive(directory.resolve("missing.abc").toString()));
    }

    private static Set<String> classNames(AnalysisService service) {
        return service.getProjectTree().items().stream().map(SymbolRef::className).collect(Collectors.toSet());
    }

    private static void assertCode(String code, Runnable operation) {
        assertEquals(code, assertThrows(AnalysisException.class, operation::run).diagnostic().code());
    }
}
