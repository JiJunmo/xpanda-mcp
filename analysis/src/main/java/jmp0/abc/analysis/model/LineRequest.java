package jmp0.abc.analysis.model;
import jmp0.abc.analysis.AnalysisException;
public record LineRequest(int startLine, int maxLines) {
    public LineRequest {
        if (startLine < 1 || maxLines < 1 || maxLines > 200)
            throw new AnalysisException("INVALID_ARGUMENT", "startLine must be >= 1; maxLines must be between 1 and 200.");
    }
}
