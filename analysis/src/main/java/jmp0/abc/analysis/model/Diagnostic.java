package jmp0.abc.analysis.model;

/** Analysis facts, independent of protocol error codes and presentation. */
public record Diagnostic(String code, String message, SymbolRef symbol) { }
