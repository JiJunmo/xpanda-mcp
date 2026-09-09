package jmp0.abc.analysis.model;
import java.util.List;
public record AnalysisResult<T>(String status, String projectId, T data,
                                List<Diagnostic> diagnostics, Coverage coverage, Failure error) {
    public AnalysisResult { diagnostics = List.copyOf(diagnostics); }
    public record Failure(String code, String message, List<String> candidates) {
        public Failure { candidates = List.copyOf(candidates); }
    }
    public static <T> AnalysisResult<T> success(String projectId, T data) {
        return new AnalysisResult<>("complete", projectId, data, List.of(), Coverage.empty(), null);
    }
}
