package jmp0.abc.analysis.model;
public record Xref(SymbolRef source, SymbolRef target, Kind kind, Evidence evidence,
                   String sourceId, String targetId, Integer instructionOffset) {
    public enum Kind { CLASS, METHOD, FIELD, EXTENDS }
    public enum Evidence { DIRECT, HEURISTIC_STRING }
    public Xref(SymbolRef source, SymbolRef target, Kind kind, Evidence evidence) {
        this(source, target, kind, evidence, null, null, null);
    }
}
