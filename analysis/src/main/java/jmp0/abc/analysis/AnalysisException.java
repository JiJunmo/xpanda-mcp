package jmp0.abc.analysis;

import jmp0.abc.analysis.model.Diagnostic;

public final class AnalysisException extends RuntimeException {
    private final Diagnostic diagnostic;
    private java.util.List<String> candidates = java.util.List.of();

    public AnalysisException(String code, String message) { this(code, message, null); }

    public AnalysisException(String code, String message, Throwable cause) {
        super(message, cause);
        diagnostic = new Diagnostic(code, message, null);
    }

    public Diagnostic diagnostic() { return diagnostic; }
    public java.util.List<String> candidates() { return candidates; }
    public AnalysisException withCandidates(java.util.List<String> values) {
        candidates = java.util.List.copyOf(values);
        return this;
    }
}
