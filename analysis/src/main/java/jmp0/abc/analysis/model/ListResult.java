package jmp0.abc.analysis.model;
import java.util.List;
public record ListResult<T>(List<T> items, boolean limitReached, List<Diagnostic> diagnostics, Coverage coverage) {
    public ListResult { items = List.copyOf(items); diagnostics = List.copyOf(diagnostics); }
    public ListResult(List<T> items, boolean limitReached, List<Diagnostic> diagnostics) {
        this(items, limitReached, diagnostics, Coverage.empty());
    }
    public static <T> ListResult<T> complete(List<T> items) { return new ListResult<>(items, false, List.of()); }
}
