package jmp0.abc.analysis.query;
import jmp0.abc.analysis.AnalysisException;
import jmp0.abc.analysis.model.*;
import jmp0.abc.analysis.paging.CursorPager;
import jmp0.abc.analysis.workspace.*;
import jmp0.abc.file.desc.Offset;
import java.util.*;

/** Applies query contracts and pagination within the same serialized project operation. */
public final class QueryService {
    private final CursorPager pager = new CursorPager();
    private final SymbolService symbols = new SymbolService();
    private final SourceService sources = new SourceService(symbols);
    private final SearchService searches = new SearchService(symbols);

    public AnalysisResult<?> execute(WorkspaceManager workspace, AnalysisQuery query) {
        if (Set.of(AnalysisQuery.Operation.OPEN, AnalysisQuery.Operation.CLOSE, AnalysisQuery.Operation.STATUS).contains(query.operation()))
            return executeUncached(workspace, query);
        return workspace.requireProject().cache().get(List.of("query", query), () -> executeUncached(workspace, query));
    }
    private AnalysisResult<?> executeUncached(WorkspaceManager workspace, AnalysisQuery query) {
        if (query.operation() == AnalysisQuery.Operation.OPEN) {
            ProjectInfo opened = workspace.open(query.text(), query.abcEntry());
            return AnalysisResult.success(opened.id(), opened);
        }
        if (query.operation() == AnalysisQuery.Operation.CLOSE) {
            workspace.close(); return AnalysisResult.success(null, workspace.status());
        }
        if (query.operation() == AnalysisQuery.Operation.STATUS) {
            var status = workspace.status();
            return AnalysisResult.success(status.open() ? status.project().id() : null, status);
        }
        AnalysisProject project = workspace.requireProject();
        if (query.signature() != null) throw new AnalysisException("UNSUPPORTED_FILTER", "signature is not supported; use a returned method ID.");
        return switch (query.operation()) {
            case MANIFEST -> AnalysisResult.success(project.info().id(), project.manifest());
            case TREE -> page(project, query, project.symbols().classes().stream().map(project.symbols()::info)
                    .sorted(symbolOrder()).toList(), List.of(), Coverage.empty());
            case SEARCH_SYMBOL -> {
                SearchService.filter(query.filter(), "all", "class", "method", "field");
                var pattern = SearchService.pattern(query.text());
                var values = project.symbols().all().stream()
                        .filter(s -> query.filter().equals("all") || s.kind().name().equalsIgnoreCase(query.filter()))
                        .filter(s -> pattern.matcher(s.name()).find()).sorted(symbolOrder()).toList();
                yield page(project, query, values, List.of(), Coverage.empty());
            }
            case SEARCH_CLASSES -> {
                var result = searches.classes(project, query.text());
                List<ClassSearchItem> items = new ArrayList<>();
                for (var match : result.items()) for (var symbol : project.symbols().named(match.symbol()))
                    items.add(new ClassSearchItem(symbol, match.viaStringLiteral() ? "heuristic_string" : "name"));
                items.sort(Comparator.comparing(ClassSearchItem::symbol, symbolOrder()));
                yield page(project, query, items, result.diagnostics(), result.coverage());
            }
            case SEARCH_TEXT -> {
                var result = searches.text(project, query.text(), query.filter());
                yield page(project, query, result.items(), result.diagnostics(), result.coverage());
            }
            case CLASS_INFO -> {
                var clazz = project.symbols().clazz(query.text());
                var methods = clazz.getPandaMethods().values().stream().map(method -> new MethodInfo(project.symbols().info(method),
                        method.getMethodCode() == null ? null : method.getMethodCode().getNumArgs().intValue()))
                        .sorted(Comparator.comparing(MethodInfo::symbol, symbolOrder())).toList();
                yield AnalysisResult.success(project.info().id(), new ClassDetails(project.symbols().info(clazz),
                        pager.page(project.info().id(), key(query), methods, query.page())));
            }
            case CLASS_SOURCE, METHOD_SOURCE, BYTECODE -> {
                var clazz = project.symbols().clazz(query.text());
                SourceResult result;
                SymbolInfo symbol;
                if (query.operation() == AnalysisQuery.Operation.CLASS_SOURCE) {
                    result = sources.classSource(project, query.text()); symbol = project.symbols().info(clazz);
                } else {
                    var method = project.symbols().method(clazz, query.member()); symbol = project.symbols().info(method);
                    result = sources.methodSource(project, query.text(), query.member(), query.operation() == AnalysisQuery.Operation.BYTECODE
                            ? SourceResult.Format.DISASSEMBLY : SourceResult.Format.PSEUDO);
                }
                List<String> lines = result.text().isEmpty() ? List.of() : Arrays.asList(result.text().replace("\r\n", "\n").split("\n", -1));
                int start = query.lines().startLine() - 1;
                if (start > lines.size()) throw new AnalysisException("INVALID_ARGUMENT", "startLine is beyond the end of the source.");
                int end = (int) Math.min((long) lines.size(), (long) start + query.lines().maxLines());
                yield result(project, new SourcePage(symbol, result.format().name().toLowerCase(Locale.ROOT), lines.subList(start, end),
                        start + 1, end - start, lines.size(), end < lines.size() ? end + 1 : null), result.diagnostics(), result.coverage());
            }
            case CLASS_XREFS, METHOD_XREFS, FIELD_XREFS -> {
                var clazz = project.symbols().clazz(query.text());
                String owner = clazz.getName().getContent();
                Offset target;
                ListResult<Xref> refs;
                if (query.operation() == AnalysisQuery.Operation.CLASS_XREFS) {
                    target = clazz; refs = project.xrefs().classReferences(owner);
                } else if (query.operation() == AnalysisQuery.Operation.METHOD_XREFS) {
                    var method = project.symbols().method(clazz, query.member()); target = method;
                    refs = project.xrefs().methodReferences(owner, method.getName().getContent());
                } else {
                    var field = project.symbols().field(clazz, query.member()); target = field;
                    refs = project.xrefs().fieldReferences(owner, field.getName().getContent());
                }
                String id = project.symbols().info(target).id();
                yield page(project, query, refs.items().stream().filter(xref -> id.equals(xref.targetId())).toList(), refs.diagnostics(), refs.coverage());
            }
            case HIERARCHY -> {
                var clazz = project.symbols().clazz(query.text());
                var xrefs = project.xrefs();
                yield page(project, query, xrefs.hierarchyLinks(clazz), xrefs.diagnostics(), xrefs.coverage());
            }
            default -> throw new IllegalArgumentException("Unsupported operation: " + query.operation());
        };
    }
    private static Comparator<SymbolInfo> symbolOrder() {
        return Comparator.comparing(SymbolInfo::className).thenComparing(SymbolInfo::name)
                .thenComparing(s -> s.kind().name()).thenComparingLong(SymbolInfo::offset);
    }
    private static List<String> key(AnalysisQuery query) {
        return List.of(query.operation().name(), Objects.toString(query.text(), ""), Objects.toString(query.member(), ""),
                Objects.toString(query.filter(), ""), "sort-v1");
    }
    private <T> AnalysisResult<Page<T>> page(AnalysisProject project, AnalysisQuery query, List<T> items,
                                            List<Diagnostic> diagnostics, Coverage coverage) {
        return result(project, pager.page(project.info().id(), key(query), items, query.page()), diagnostics, coverage);
    }
    private <T> AnalysisResult<T> result(AnalysisProject project, T data, List<Diagnostic> diagnostics, Coverage coverage) {
        String status = coverage.status();
        if (status.equals("complete") && !diagnostics.isEmpty()) status = "partial";
        return new AnalysisResult<>(status, project.info().id(), data, diagnostics, coverage,
                status.equals("failed") ? new AnalysisResult.Failure("ANALYSIS_FAILED", "No methods were analyzed successfully.", List.of()) : null);
    }
}
