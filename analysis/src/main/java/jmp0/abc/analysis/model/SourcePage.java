package jmp0.abc.analysis.model;
import java.util.List;
public record SourcePage(SymbolInfo symbol, String format, List<String> lines, int startLine,
                         int returnedLineCount, int totalLines, Integer nextStartLine) {
    public SourcePage { lines = List.copyOf(lines); }
}
