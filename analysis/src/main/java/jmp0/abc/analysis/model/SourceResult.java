package jmp0.abc.analysis.model;
import java.util.List;
public record SourceResult(SymbolRef symbol, Format format, String text, boolean hasCode,
                           List<Diagnostic> diagnostics, Coverage coverage) {
    public SourceResult { diagnostics = List.copyOf(diagnostics); }
    public SourceResult(SymbolRef symbol, Format format, String text, boolean hasCode, List<Diagnostic> diagnostics) {
        this(symbol, format, text, hasCode, diagnostics, Coverage.empty());
    }
    public enum Format { PSEUDO, DISASSEMBLY }
}
