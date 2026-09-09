package jmp0.abc.analysis.model;

/** Name-based location for the current engine; stable entity IDs are a later addition. */
public record SymbolRef(Kind kind, String className, String name) {
    public enum Kind { CLASS, METHOD, FIELD }

    public static SymbolRef clazz(String name) { return new SymbolRef(Kind.CLASS, name, name); }
    public static SymbolRef method(String owner, String name) { return new SymbolRef(Kind.METHOD, owner, name); }
    public static SymbolRef field(String owner, String name) { return new SymbolRef(Kind.FIELD, owner, name); }
}
