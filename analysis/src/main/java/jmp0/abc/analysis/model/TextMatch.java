package jmp0.abc.analysis.model;

public record TextMatch(Kind kind, SymbolRef source, String text) {
    public enum Kind { STRING, MODULE_IMPORT, MODULE_EXPORT, BYTECODE }
}
