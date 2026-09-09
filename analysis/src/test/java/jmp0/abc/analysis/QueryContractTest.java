package jmp0.abc.analysis;

import jmp0.abc.analysis.fixtures.AnalysisFixtures;
import jmp0.abc.analysis.model.*;
import jmp0.abc.analysis.paging.CursorPager;
import jmp0.abc.analysis.query.QueryService;
import jmp0.abc.analysis.workspace.WorkspaceManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.IntStream;
import static jmp0.abc.analysis.model.AnalysisQuery.Operation.*;
import static org.junit.jupiter.api.Assertions.*;

class QueryContractTest {
    @TempDir Path directory;
    private static AnalysisQuery query(AnalysisQuery.Operation op, String text, String member, String filter,
                                       int limit, String cursor, int start, int lines) {
        return new AnalysisQuery(op, text, member, filter, null, null, new PageRequest(limit, cursor), new LineRequest(start, lines));
    }
    private static AnalysisQuery query(AnalysisQuery.Operation op, String text, String member, String filter, int limit, String cursor) {
        return query(op, text, member, filter, limit, cursor, 1, 50);
    }
    private static Page<?> page(AnalysisResult<?> result) { return (Page<?>) result.data(); }
    private static void error(String code, Runnable action) {
        assertEquals(code, assertThrows(AnalysisException.class, action::run).diagnostic().code());
    }

    @Test void allListPagesReconstructFullQueriesWithoutDuplicates() throws Exception {
        try (var service = new AnalysisService()) {
            service.openArchive(AnalysisFixtures.abc(directory).toString());
            for (var op : List.of(TREE, SEARCH_SYMBOL, SEARCH_CLASSES, SEARCH_TEXT, CLASS_XREFS, METHOD_XREFS, HIERARCHY)) {
                String text = switch (op) {
                    case SEARCH_SYMBOL -> ".*";
                    case SEARCH_CLASSES -> "GLOBAL";
                    case SEARCH_TEXT -> "call";
                    default -> "L_GLOBAL;";
                };
                Page<?> full = page(service.execute(query(op, text, "ff", "all", 200, null)));
                List<Object> actual = new ArrayList<>();
                String cursor = null;
                do {
                    Page<?> part = page(service.execute(query(op, text, "ff", "all", 1, cursor)));
                    assertEquals(part.items().size(), part.returnedCount());
                    assertEquals(full.totalCount(), part.totalCount());
                    actual.addAll(part.items());
                    cursor = part.nextCursor();
                    assertTrue(actual.size() <= full.totalCount());
                } while (cursor != null);
                assertEquals(full.items(), actual, op.toString());
                assertEquals(actual.size(), new HashSet<>(actual).size(), op.toString());
            }
            var refs = page(service.execute(query(CLASS_XREFS, "L_GLOBAL;", null, null, 200, null)));
            Map<String, Set<Integer>> positions = new HashMap<>();
            for (Object value : refs.items()) {
                Xref ref = (Xref) value;
                assertNotNull(ref.sourceId()); assertNotNull(ref.targetId());
                if (ref.instructionOffset() != null) positions.computeIfAbsent(ref.sourceId() + ref.targetId(), k -> new HashSet<>())
                        .add(ref.instructionOffset());
            }
            assertTrue(positions.values().stream().anyMatch(pcs -> pcs.size() > 1), "Distinct instruction references must survive");
        }
    }

    @Test void cursorsRejectChangedQueriesReopenedProjectsAndTampering() throws Exception {
        try (var service = new AnalysisService()) {
            String path = AnalysisFixtures.abc(directory).toString();
            service.openArchive(path);
            String cursor = page(service.execute(query(SEARCH_SYMBOL, ".*", null, "all", 1, null))).nextCursor();
            assertNotNull(cursor);
            error("INVALID_CURSOR", () -> service.execute(query(SEARCH_SYMBOL, "ff", null, "all", 1, cursor)));
            error("INVALID_CURSOR", () -> service.execute(query(SEARCH_SYMBOL, ".*", null, "method", 1, cursor)));
            error("INVALID_CURSOR", () -> service.execute(query(SEARCH_SYMBOL, ".*", null, "all", 1, "x" + cursor)));
            service.openArchive(path);
            error("INVALID_CURSOR", () -> service.execute(query(SEARCH_SYMBOL, ".*", null, "all", 1, cursor)));
        }
    }

    @Test void paginatorReturnsMoreThanOldSearchCapsAndAcceptsChangingPageSize() {
        var pager = new CursorPager();
        var expected = IntStream.range(0, 451).boxed().toList();
        var actual = new ArrayList<Integer>();
        String cursor = null;
        do {
            var part = pager.page("project", List.of("query"), expected, new PageRequest(cursor == null ? 50 : 200, cursor));
            actual.addAll(part.items()); cursor = part.nextCursor();
        } while (cursor != null);
        assertEquals(expected, actual);
        error("INVALID_ARGUMENT", () -> new PageRequest(201, null));
        error("INVALID_ARGUMENT", () -> new LineRequest(0, 50));
    }

    @Test void idsResolveAndSourcePagesReconstructExactOutput() throws Exception {
        try (var service = new AnalysisService()) {
            service.openArchive(AnalysisFixtures.abc(directory).toString());
            SymbolInfo clazz = (SymbolInfo) page(service.execute(query(SEARCH_SYMBOL, "^L_GLOBAL;$", null, "class", 50, null))).items().get(0);
            ClassDetails details = (ClassDetails) service.execute(query(CLASS_INFO, clazz.id(), null, null, 200, null)).data();
            List<Object> methods = new ArrayList<>();
            String cursor = null;
            do {
                ClassDetails part = (ClassDetails) service.execute(query(CLASS_INFO, clazz.id(), null, null, 2, cursor)).data();
                methods.addAll(part.methods().items()); cursor = part.methods().nextCursor();
            } while (cursor != null);
            assertEquals(details.methods().items(), methods);
            SymbolInfo method = details.methods().items().stream().map(MethodInfo::symbol).filter(s -> s.name().equals("ff")).findFirst().orElseThrow();
            for (var op : List.of(BYTECODE, METHOD_SOURCE, CLASS_SOURCE)) {
                String expected = switch (op) {
                    case BYTECODE -> service.getBytecode("L_GLOBAL;", "ff").text();
                    case METHOD_SOURCE -> service.getMethodSource("L_GLOBAL;", "ff").text();
                    default -> service.getClassSource("L_GLOBAL;").text();
                };
                List<String> lines = new ArrayList<>();
                Integer start = 1;
                do {
                    SourcePage part = (SourcePage) service.execute(query(op, clazz.id(), method.id(), null, 50, null, start, 7)).data();
                    assertEquals(op == BYTECODE ? "disassembly" : "pseudo", part.format());
                    lines.addAll(part.lines()); start = part.nextStartLine();
                } while (start != null);
                assertEquals(expected.replace("\r\n", "\n"), String.join("\n", lines));
            }
            var before = clazz.id();
            service.openArchive(AnalysisFixtures.abc(directory).toString());
            assertEquals(before, ((ClassDetails) service.execute(query(CLASS_INFO, before, null, null, 50, null)).data()).symbol().id());
        }
    }

    @Test void failedMethodPreservesOtherResultsAndReportsCoverage() throws Exception {
        try (var service = new AnalysisService()) {
            service.openArchive(AnalysisFixtures.failedMethodAbc(directory).toString());
            for (var op : List.of(CLASS_SOURCE, CLASS_XREFS, SEARCH_TEXT)) {
                var result = service.execute(query(op, op == SEARCH_TEXT ? "call" : "L_GLOBAL;", null, "code", 200, null));
                assertEquals("partial", result.status(), op.toString());
                assertEquals(1, result.coverage().failed());
                assertTrue(result.coverage().succeeded() > 0);
                assertEquals(result.coverage().scanned(), result.coverage().succeeded() + result.coverage().failed());
                assertFalse(result.diagnostics().isEmpty());
                if (result.data() instanceof Page<?> page) assertFalse(page.items().isEmpty());
                else assertFalse(((SourcePage) result.data()).lines().isEmpty());
            }
            var failed = service.execute(query(BYTECODE, "L_GLOBAL;", "ff", null, 50, null));
            assertEquals("failed", failed.status());
            assertEquals(new Coverage(1, 0, 1), failed.coverage());
            assertEquals("ANALYSIS_FAILED", failed.error().code());
        }
    }

    @Test void archiveSelectionAndUnsupportedOptionsAreExplicit() throws Exception {
        try (var workspace = new WorkspaceManager()) {
            var old = workspace.open(AnalysisFixtures.abc(directory).toString());
            String archive = AnalysisFixtures.multiArchive(directory).toString();
            var missing = assertThrows(AnalysisException.class, () -> workspace.open(archive));
            assertEquals("ARCHIVE_ENTRY_REQUIRED", missing.diagnostic().code());
            assertEquals(List.of("ets/first.abc", "ets/第二个.abc"), missing.candidates());
            assertEquals(old, workspace.status().project());
            error("ARCHIVE_ENTRY_REQUIRED", () -> workspace.open(archive, "missing.abc"));
            var selected = workspace.open(archive, "ets/第二个.abc");
            assertEquals("ets/第二个.abc", selected.abcEntry());
            assertEquals("L_SECOND;", workspace.requireProject().symbols().clazz("L_SECOND;").getName().getContent());
            var queries = new QueryService();
            error("UNSUPPORTED_FILTER", () -> queries.execute(workspace, query(SEARCH_TEXT, "x", null, "comment", 50, null)));
            error("INVALID_ARGUMENT", () -> queries.execute(workspace, query(SEARCH_SYMBOL, "[", null, "all", 50, null)));
            error("UNSUPPORTED_FILTER", () -> queries.execute(workspace, new AnalysisQuery(METHOD_SOURCE, "L_SECOND;", "ff", null,
                    null, "ignored", PageRequest.defaults(), new LineRequest(1, 50))));
            workspace.close();
            assertFalse(workspace.status().open());
        }
    }

    @Test void ambiguousNamesReturnDistinctResolvableIds() throws Exception {
        try (var workspace = new WorkspaceManager()) {
            workspace.open(AnalysisFixtures.abc(directory).toString());
            var project = workspace.requireProject();
            // Model a duplicate descriptor retained by the core, without changing its parser.
            var classes = Arrays.stream(project.file().getIndexHeaders()).flatMap(index -> Arrays.stream(index.getPandaClasses()))
                    .collect(java.util.stream.Collectors.toMap(c -> c.getOffset(), c -> c, (a, b) -> a)).values();
            var content = jmp0.abc.file.desc.PandaString.class.getDeclaredField("content");
            content.setAccessible(true);
            for (var clazz : classes) content.set(clazz.getName(), "L同名类;");
            var queries = new QueryService();
            var ambiguous = assertThrows(AnalysisException.class,
                    () -> queries.execute(workspace, query(CLASS_INFO, "L同名类;", null, null, 50, null)));
            assertEquals("AMBIGUOUS_SYMBOL", ambiguous.diagnostic().code());
            assertEquals(2, new HashSet<>(ambiguous.candidates()).size());
            for (String id : ambiguous.candidates()) {
                var result = (ClassDetails) queries.execute(workspace, query(CLASS_INFO, id, null, null, 50, null)).data();
                assertEquals(id, result.symbol().id());
                assertEquals("L同名类;", result.symbol().name());
            }
        }
    }
}
