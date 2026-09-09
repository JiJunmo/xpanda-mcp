package jmp0.abc.analysis.index;
import jmp0.abc.analysis.model.*;
import jmp0.abc.analysis.workspace.AnalysisProject;
import jmp0.abc.disasm.param.PandaInstructionID;
import jmp0.abc.file.clazz.PandaClass;
import jmp0.abc.file.desc.Offset;
import jmp0.abc.file.desc.PandaString;
import jmp0.abc.file.method.PandaMethod;
import jmp0.abc.file.field.PandaField;
import java.util.*;

/** Records resolved ID references and string evidence at instruction positions. */
public final class XrefIndex {
    private final Map<SymbolRef, List<Xref>> references = new HashMap<>();
    private final Map<String, List<Usage>> strings = new TreeMap<>();
    private final Map<String, String> parents = new HashMap<>();
    private final Map<String, List<String>> children = new HashMap<>();
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final Map<Long, Boolean> methodOutcomes = new HashMap<>();
    private SymbolIndex symbols;
    private Coverage coverage = Coverage.empty();
    private boolean built;
    private record Usage(SymbolRef source, String sourceId, int pc) { }

    public void build(AnalysisProject project) {
        if (built) return;
        System.err.println("[analysis] Building global xref cache...");
        symbols = project.symbols();
        int scanned = 0, succeeded = 0, failed = 0;
        Set<Long> visited = new HashSet<>();
        for (PandaClass clazz : symbols.classes()) {
            jmp0.abc.analysis.execution.CancellationToken.checkpoint();
            String owner = clazz.getName().getContent();
            try {
                Offset offset = clazz.getSuperClassOff();
                if (offset != null && offset.getOffset().intValue() != 0
                        && project.file().resolveOffset(offset.getOffset()) instanceof PandaClass parent) {
                    String parentName = parent.getName().getContent();
                    parents.put(owner, parentName);
                    children.computeIfAbsent(parentName, key -> new ArrayList<>()).add(owner);
                    add(clazz, parent, Xref.Kind.EXTENDS, null);
                }
            } catch (Exception e) { jmp0.abc.analysis.execution.CancellationToken.checkpoint(); diagnostic("INHERITANCE_FAILED", e.toString(), SymbolRef.clazz(owner)); }
            if (clazz.getPandaMethods() == null) continue;
            for (PandaMethod method : clazz.getPandaMethods().values()) {
                jmp0.abc.analysis.execution.CancellationToken.checkpoint();
                if (method.getMethodCode() == null || !visited.add(method.getOffset().longValue())) continue;
                scanned++;
                int before = diagnostics.size();
                try {
                    var cfg = method.disAssemble();
                    if (cfg == null || cfg.getPandaIRBasicBlocks() == null) throw new IllegalStateException("No CFG for method with code");
                    for (var block : cfg.getPandaIRBasicBlocks()) {
                        if (block.getPandaInstructions() == null) continue;
                        for (var instruction : block.getPandaInstructions()) {
                            jmp0.abc.analysis.execution.CancellationToken.checkpoint();
                            if (instruction == null) continue;
                            for (var param : instruction.getParams()) {
                                if (param instanceof PandaInstructionID id) extract(id, method, instruction.getPC());
                            }
                        }
                    }
                } catch (Exception e) { jmp0.abc.analysis.execution.CancellationToken.checkpoint(); diagnostic("DISASSEMBLY_FAILED", e.toString(), SymbolRef.method(owner, method.getName().getContent())); }
                boolean success = diagnostics.size() == before;
                methodOutcomes.put(method.getOffset().longValue(), success);
                if (success) succeeded++; else failed++;
            }
        }
        coverage = new Coverage(scanned, succeeded, failed);
        built = true;
        System.err.println("[analysis] Xref cache built.");
    }
    private void extract(PandaInstructionID id, PandaMethod source, int pc) {
        SymbolRef sourceRef = ref(symbols.info(source));
        try {
            Object target = id.getObj();
            if (id.getType() == PandaInstructionID.TYPE.METHOD && target instanceof PandaMethod method && method.getParent() != null) {
                add(source, method, Xref.Kind.METHOD, pc); add(source, method.getParent(), Xref.Kind.CLASS, pc);
            } else if (id.getType() == PandaInstructionID.TYPE.FIELD && target instanceof PandaField field && field.getParent() != null) {
                add(source, field, Xref.Kind.FIELD, pc); add(source, field.getParent(), Xref.Kind.CLASS, pc);
            } else if (id.getType() == PandaInstructionID.TYPE.TYPE && target instanceof PandaClass clazz) {
                add(source, clazz, Xref.Kind.CLASS, pc);
            } else if (id.getType() == PandaInstructionID.TYPE.STRING && target instanceof PandaString text) {
                strings.computeIfAbsent(text.getContent(), key -> new ArrayList<>()).add(new Usage(sourceRef, symbols.info(source).id(), pc));
            } else if (target == null && Set.of(PandaInstructionID.TYPE.METHOD, PandaInstructionID.TYPE.FIELD,
                    PandaInstructionID.TYPE.TYPE, PandaInstructionID.TYPE.STRING).contains(id.getType())) {
                diagnostic("UNRESOLVED_REFERENCE", "Unresolved " + id.getType() + " at instruction " + pc, sourceRef);
            }
        } catch (Exception e) { jmp0.abc.analysis.execution.CancellationToken.checkpoint(); diagnostic("REFERENCE_FAILED", e.toString(), sourceRef); }
    }
    private static SymbolRef ref(SymbolInfo info) { return new SymbolRef(info.kind(), info.className(), info.name()); }
    private void add(Offset source, Offset target, Xref.Kind kind, Integer pc) {
        var from = symbols.info(source); var to = symbols.info(target);
        references.computeIfAbsent(ref(to), key -> new ArrayList<>()).add(
                new Xref(ref(from), ref(to), kind, Xref.Evidence.DIRECT, from.id(), to.id(), pc));
    }
    private void diagnostic(String code, String message, SymbolRef symbol) { diagnostics.add(new Diagnostic(code, message, symbol)); }
    public ListResult<Xref> classReferences(String name) {
        SymbolRef target = SymbolRef.clazz(name);
        List<Xref> result = new ArrayList<>(references.getOrDefault(target, List.of()));
        String shortName = shortName(name);
        if (!shortName.isEmpty()) addHeuristics(result, target, strings.getOrDefault(shortName, List.of()), Xref.Kind.CLASS);
        return result(result);
    }
    public ListResult<Xref> methodReferences(String owner, String name) {
        SymbolRef target = SymbolRef.method(owner, name);
        List<Xref> result = new ArrayList<>(references.getOrDefault(target, List.of()));
        Set<String> classUsages = new HashSet<>();
        for (Usage usage : strings.getOrDefault(shortName(owner), List.of())) classUsages.add(usage.sourceId());
        addHeuristics(result, target, strings.getOrDefault(name, List.of()).stream()
                .filter(usage -> classUsages.contains(usage.sourceId())).toList(), Xref.Kind.METHOD);
        return result(result);
    }
    public ListResult<Xref> fieldReferences(String owner, String name) {
        return result(references.getOrDefault(SymbolRef.field(owner, name), List.of()));
    }
    private void addHeuristics(List<Xref> result, SymbolRef target, List<Usage> usages, Xref.Kind kind) {
        if (symbols == null) return;
        for (SymbolInfo symbol : symbols.named(target)) for (Usage usage : usages)
            result.add(new Xref(usage.source(), target, kind, Xref.Evidence.HEURISTIC_STRING,
                    usage.sourceId(), symbol.id(), usage.pc()));
    }
    private ListResult<Xref> result(List<Xref> items) {
        return new ListResult<>(items.stream().distinct().sorted(Comparator.comparing(Xref::sourceId)
                .thenComparing(Xref::instructionOffset, Comparator.nullsFirst(Integer::compareTo))
                .thenComparing(x -> x.kind().name()).thenComparing(x -> x.evidence().name())
                .thenComparing(Xref::targetId)).toList(), false, diagnostics, coverage);
    }
    public Coverage coverage() { return coverage; }
    public Map<Long, Boolean> methodOutcomes() { return Map.copyOf(methodOutcomes); }
    public List<Diagnostic> diagnostics() { return List.copyOf(diagnostics); }
    public List<String> classesUsingString(String keyword) {
        Set<String> names = new TreeSet<>();
        for (var entry : stringsMatching(keyword).entrySet()) for (var usage : entry.getValue()) names.add(usage.className());
        return List.copyOf(names);
    }
    public Map<String, List<SymbolRef>> stringsMatching(String query) {
        Map<String, List<SymbolRef>> result = new TreeMap<>();
        for (var entry : strings.entrySet()) if (entry.getKey().toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT)))
            result.put(entry.getKey(), entry.getValue().stream().map(Usage::source).distinct().toList());
        return Collections.unmodifiableMap(result);
    }
    public Hierarchy hierarchy(String owner) {
        List<String> candidates = new ArrayList<>();
        if (parents.get(owner) == null) for (var entry : strings.entrySet()) {
            String text = entry.getKey();
            if ((text.endsWith("Ability") || text.endsWith("Model") || text.startsWith("Base"))
                    && entry.getValue().stream().anyMatch(usage -> usage.source().className().equals(owner))) candidates.add(text);
        }
        return new Hierarchy(owner, parents.get(owner), children.getOrDefault(owner, List.of()).stream().distinct().sorted().toList(), candidates, diagnostics);
    }
    public List<HierarchyLink> hierarchyLinks(PandaClass clazz) {
        String id = symbols.info(clazz).id();
        List<HierarchyLink> links = new ArrayList<>();
        for (var refs : references.values()) for (Xref ref : refs) {
            if (ref.kind() != Xref.Kind.EXTENDS) continue;
            if (id.equals(ref.sourceId())) links.add(new HierarchyLink("parent", ref.target().className(), ref.targetId(), "direct"));
            if (id.equals(ref.targetId())) links.add(new HierarchyLink("child", ref.source().className(), ref.sourceId(), "direct"));
        }
        if (links.stream().noneMatch(link -> link.relation().equals("parent"))) {
            Set<String> methods = new HashSet<>();
            if (clazz.getPandaMethods() != null) clazz.getPandaMethods().values().forEach(method -> methods.add(symbols.info(method).id()));
            for (var entry : strings.entrySet()) {
                String text = entry.getKey();
                if ((text.endsWith("Ability") || text.endsWith("Model") || text.startsWith("Base"))
                        && entry.getValue().stream().anyMatch(usage -> methods.contains(usage.sourceId())))
                    links.add(new HierarchyLink("parent_candidate", text, null, "heuristic_string"));
            }
        }
        return links.stream().distinct().sorted(Comparator.comparing(HierarchyLink::relation).thenComparing(HierarchyLink::className)
                .thenComparing(HierarchyLink::classId, Comparator.nullsFirst(String::compareTo))).toList();
    }
    private static String shortName(String value) {
        String name = value == null ? "" : value;
        if (name.startsWith("L")) name = name.substring(1);
        if (name.endsWith(";")) name = name.substring(0, name.length()-1);
        if (name.endsWith("&")) name = name.substring(0, name.length()-1);
        return name.substring(name.lastIndexOf('/')+1);
    }
    public void clear() {
        references.clear(); strings.clear(); parents.clear(); children.clear(); diagnostics.clear(); methodOutcomes.clear();
        symbols = null; coverage = Coverage.empty(); built = false;
    }
}
