package jmp0.abc.analysis.query;
import jmp0.abc.analysis.AnalysisException;
import jmp0.abc.analysis.model.*;
import jmp0.abc.analysis.workspace.AnalysisProject;
import jmp0.abc.file.clazz.PandaClass;
import java.util.*;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Produces complete deterministic datasets. Public paging slices these without losing matches. */
public final class SearchService {
    private final SymbolService symbols;
    public SearchService(SymbolService symbols) { this.symbols = symbols; }
    public static Pattern pattern(String expression) {
        try { return Pattern.compile(expression, Pattern.CASE_INSENSITIVE); }
        catch (PatternSyntaxException e) { throw new AnalysisException("INVALID_ARGUMENT", "Invalid regular expression: " + e.getDescription()); }
    }
    public static void filter(String value, String... supported) {
        if (!List.of(supported).contains(value)) throw new AnalysisException("UNSUPPORTED_FILTER", "Unsupported filter: " + value);
    }
    public ListResult<ClassMatch> classes(AnalysisProject project, String keyword) {
        return project.cache().get(List.of("search-classes", keyword), () -> classesUncached(project, keyword));
    }
    private ListResult<ClassMatch> classesUncached(AnalysisProject project, String keyword) {
        String lower = keyword.toLowerCase(Locale.ROOT);
        Map<String, ClassMatch> matches = new TreeMap<>();
        for (PandaClass clazz : symbols.classes(project)) {
            jmp0.abc.analysis.execution.CancellationToken.checkpoint();
            String name = clazz.getName().getContent();
            if (name.toLowerCase(Locale.ROOT).contains(lower)) matches.put(name, new ClassMatch(SymbolRef.clazz(name), false));
        }
        var xrefs = project.xrefs();
        for (String name : xrefs.classesUsingString(keyword)) matches.putIfAbsent(name, new ClassMatch(SymbolRef.clazz(name), true));
        return new ListResult<>(new ArrayList<>(matches.values()), false, xrefs.diagnostics(), xrefs.coverage());
    }
    public ListResult<SymbolRef> symbols(AnalysisProject project, String expression, String type) {
        filter(type, "all", "class", "method", "field");
        Pattern pattern = pattern(expression);
        return ListResult.complete(project.symbols().all().stream()
                .filter(s -> type.equals("all") || s.kind().name().equalsIgnoreCase(type))
                .filter(s -> pattern.matcher(s.name()).find())
                .sorted(Comparator.comparing(SymbolInfo::className).thenComparing(SymbolInfo::name).thenComparing(SymbolInfo::id))
                .map(s -> new SymbolRef(s.kind(), s.className(), s.name())).toList());
    }
    public ListResult<TextMatch> text(AnalysisProject project, String query, String searchIn) {
        return project.cache().get(List.of("search-text", query, searchIn), () -> textUncached(project, query, searchIn));
    }
    private ListResult<TextMatch> textUncached(AnalysisProject project, String query, String searchIn) {
        filter(searchIn, "string", "code", "all");
        List<TextMatch> matches = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        Coverage coverage = Coverage.empty();
        Map<Long, Boolean> outcomes = new HashMap<>();
        String lower = query.toLowerCase(Locale.ROOT);
        if (!searchIn.equals("code")) {
            var xrefs = project.xrefs();
            coverage = xrefs.coverage();
            outcomes.putAll(xrefs.methodOutcomes());
            diagnostics.addAll(xrefs.diagnostics());
            for (var entry : xrefs.stringsMatching(query).entrySet()) for (SymbolRef source : entry.getValue())
                matches.add(new TextMatch(TextMatch.Kind.STRING, source, entry.getKey()));
        }
        if (!searchIn.equals("string")) {
            Set<Long> visited = new HashSet<>();
            for (PandaClass clazz : symbols.classes(project)) {
            jmp0.abc.analysis.execution.CancellationToken.checkpoint();
                if (clazz.isClassExternal()) continue;
                String owner = clazz.getName().getContent();
                try {
                    if (clazz.getPandaClassModuleData() != null) {
                        for (var item : clazz.getPandaClassModuleData().getImports()) if (item.toString().toLowerCase(Locale.ROOT).contains(lower))
                            matches.add(new TextMatch(TextMatch.Kind.MODULE_IMPORT, SymbolRef.clazz(owner), item.toString()));
                        for (var item : clazz.getPandaClassModuleData().getExports()) if (item.toString().toLowerCase(Locale.ROOT).contains(lower))
                            matches.add(new TextMatch(TextMatch.Kind.MODULE_EXPORT, SymbolRef.clazz(owner), item.toString()));
                    }
                } catch (Exception e) { jmp0.abc.analysis.execution.CancellationToken.checkpoint(); diagnostics.add(new Diagnostic("MODULE_FAILED", e.toString(), SymbolRef.clazz(owner))); }
                for (var method : clazz.getPandaMethods().values()) {
                    jmp0.abc.analysis.execution.CancellationToken.checkpoint();
                    long offset = method.getOffset().longValue();
                    if (method.getMethodCode() == null || !visited.add(offset)) continue;
                    SymbolRef source = SymbolRef.method(owner, method.getName().getContent());
                    try {
                        var cfg = method.disAssemble();
                        if (cfg == null) throw new IllegalStateException("No CFG for method with code");
                        if (cfg.toString().toLowerCase(Locale.ROOT).contains(lower)) matches.add(new TextMatch(TextMatch.Kind.BYTECODE, source, null));
                        outcomes.putIfAbsent(offset, true);
                    } catch (Exception e) { jmp0.abc.analysis.execution.CancellationToken.checkpoint(); outcomes.put(offset, false); diagnostics.add(new Diagnostic("DISASSEMBLY_FAILED", e.toString(), source)); }
                }
            }
            // Count methods once when both the string index and code scan were needed.
            int succeeded = (int) outcomes.values().stream().filter(Boolean::booleanValue).count();
            coverage = new Coverage(outcomes.size(), succeeded, outcomes.size() - succeeded);
        }
        return new ListResult<>(matches.stream().distinct().sorted(Comparator.comparing((TextMatch m) -> m.kind().name())
                .thenComparing(m -> m.source().className()).thenComparing(m -> m.source().name())
                .thenComparing(m -> Objects.toString(m.text(), ""))).toList(), false, diagnostics.stream().distinct().toList(), coverage);
    }
}
