package jmp0.abc.analysis.model;
/** ID binds selected ABC identity, entity kind and core entity offset. */
public record SymbolInfo(String id, SymbolRef.Kind kind, String className, String name, long offset) { }
