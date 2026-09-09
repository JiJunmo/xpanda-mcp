package jmp0.abc.analysis.model;
import jmp0.abc.analysis.AnalysisException;
public record PageRequest(int limit, String cursor) {
    public PageRequest {
        if (limit < 1 || limit > 200) throw new AnalysisException("INVALID_ARGUMENT", "limit must be between 1 and 200.");
    }
    public static PageRequest defaults() { return new PageRequest(50, null); }
}
