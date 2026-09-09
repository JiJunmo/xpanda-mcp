package jmp0.abc.analysis.index;
import jmp0.abc.analysis.AnalysisException;
import jmp0.abc.analysis.model.*;
import jmp0.abc.file.PandaFile;
import jmp0.abc.file.clazz.PandaClass;
import jmp0.abc.file.method.PandaMethod;
import jmp0.abc.file.field.PandaField;
import jmp0.abc.file.desc.Offset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

public final class SymbolIndex {
    private final String identity;
    private final Map<String, Offset> entities = new LinkedHashMap<>();
    private final Map<String, List<Offset>> names = new HashMap<>();
    private final Map<String, SymbolInfo> descriptions = new LinkedHashMap<>();
    private final List<PandaClass> classes;
    public SymbolIndex(ProjectInfo project, PandaFile file) {
        try {
            identity = "abc:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    (project.sha256() + ":" + Objects.toString(project.abcEntry(), "")).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException(e); }
        Map<Long, PandaClass> unique = new TreeMap<>();
        for (var index : file.getIndexHeaders()) for (PandaClass clazz : index.getPandaClasses())
            unique.putIfAbsent(clazz.getOffset().longValue(), clazz);
        classes = new ArrayList<>(unique.values());
        for (PandaClass clazz : classes) {
            add(clazz);
            if (clazz.getPandaMethods() != null) clazz.getPandaMethods().values().forEach(this::add);
            if (clazz.getPandaFields() != null) for (PandaField field : clazz.getPandaFields()) add(field);
        }
    }
    private void add(Offset entity) {
        jmp0.abc.analysis.execution.CancellationToken.checkpoint();
        SymbolInfo info = info(entity);
        if (entities.putIfAbsent(info.id(), entity) == null) {
            descriptions.put(info.id(), info);
            String owner = entity instanceof PandaMethod method && method.getParent() != null ? method.getParent().getOffset().toString()
                    : entity instanceof PandaField field && field.getParent() != null ? field.getParent().getOffset().toString() : "";
            names.computeIfAbsent(info.kind() + ":" + owner + ":" + info.name(), key -> new ArrayList<>()).add(entity);
        }
    }
    public List<PandaClass> classes() { return List.copyOf(classes); }
    public SymbolInfo info(Offset entity) {
        SymbolRef.Kind kind;
        String owner;
        String name;
        if (entity instanceof PandaClass clazz) {
            kind = SymbolRef.Kind.CLASS; owner = clazz.getName().getContent(); name = owner;
        } else if (entity instanceof PandaMethod method) {
            kind = SymbolRef.Kind.METHOD; owner = method.getParent() == null ? "" : method.getParent().getName().getContent();
            name = method.getName().getContent();
        } else if (entity instanceof PandaField field) {
            kind = SymbolRef.Kind.FIELD; owner = field.getParent() == null ? "" : field.getParent().getName().getContent();
            name = field.getName().getContent();
        } else throw new IllegalArgumentException("Not a symbol");
        long offset = entity.getOffset().longValue();
        return new SymbolInfo(identity + ":" + kind.name().toLowerCase(Locale.ROOT) + ":" + Long.toHexString(offset), kind, owner, name, offset);
    }
    public PandaClass clazz(String nameOrId) {
        if (nameOrId != null && nameOrId.startsWith("abc:")) return (PandaClass) byId(nameOrId, SymbolRef.Kind.CLASS);
        return (PandaClass) choose(names.getOrDefault("CLASS::" + nameOrId, List.of()), "Class not found: " + nameOrId);
    }
    public PandaMethod method(PandaClass owner, String nameOrId) {
        if (nameOrId != null && nameOrId.startsWith("abc:")) {
            PandaMethod method = (PandaMethod) byId(nameOrId, SymbolRef.Kind.METHOD);
            if (method.getParent() == null || !method.getParent().getOffset().equals(owner.getOffset()))
                throw new AnalysisException("SYMBOL_NOT_FOUND", "Method ID does not belong to the selected class.");
            return method;
        }
        return (PandaMethod) choose(names.getOrDefault("METHOD:" + owner.getOffset() + ":" + nameOrId, List.of()),
                "Method not found: " + nameOrId + " in class " + owner.getName().getContent());
    }
    public PandaField field(PandaClass owner, String nameOrId) {
        if (nameOrId != null && nameOrId.startsWith("abc:")) {
            PandaField field = (PandaField) byId(nameOrId, SymbolRef.Kind.FIELD);
            if (field.getParent() == null || !field.getParent().getOffset().equals(owner.getOffset()))
                throw new AnalysisException("SYMBOL_NOT_FOUND", "Field ID does not belong to the selected class.");
            return field;
        }
        return (PandaField) choose(names.getOrDefault("FIELD:" + owner.getOffset() + ":" + nameOrId, List.of()), "Field not found: " + nameOrId);
    }
    private Offset byId(String id, SymbolRef.Kind kind) {
        Offset entity = entities.get(id);
        if (entity == null || info(entity).kind() != kind) throw new AnalysisException("SYMBOL_NOT_FOUND", "Symbol ID not found in the selected ABC: " + id);
        return entity;
    }
    private <T extends Offset> T choose(List<T> matches, String missing) {
        if (matches.isEmpty()) throw new AnalysisException("SYMBOL_NOT_FOUND", missing);
        if (matches.size() > 1) throw new AnalysisException("AMBIGUOUS_SYMBOL", "Multiple symbols match; query using one of the candidate IDs.")
                .withCandidates(matches.stream().map(this::info).map(SymbolInfo::id).toList());
        return matches.get(0);
    }
    public List<SymbolInfo> named(SymbolRef ref) {
        return descriptions.values().stream().filter(info -> info.kind() == ref.kind()
                && info.className().equals(ref.className()) && info.name().equals(ref.name())).toList();
    }
    public List<SymbolInfo> all() { return List.copyOf(descriptions.values()); }
    public void clear() { entities.clear(); descriptions.clear(); names.clear(); classes.clear(); }
}
