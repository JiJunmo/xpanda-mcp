package jmp0.abc.mcp.mapping;
import io.modelcontextprotocol.spec.McpSchema;
import jmp0.abc.analysis.AnalysisException;
import jmp0.abc.analysis.model.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.List;

public final class ToolErrorMapper {
    private static final Logger LOG = LoggerFactory.getLogger(ToolErrorMapper.class);
    private ToolErrorMapper() { }
    public static McpSchema.CallToolResult failure(Exception error) {
        String code = error instanceof AnalysisException analysis ? analysis.diagnostic().code() : "ANALYSIS_FAILED";
        List<String> candidates = error instanceof AnalysisException analysis ? analysis.candidates() : List.of();
        if (!(error instanceof AnalysisException)) LOG.error("Tool execution failed", error);
        return ToolResultMapper.map(new AnalysisResult<>("failed", null, null,
                List.of(new Diagnostic(code, error.getMessage(), null)), Coverage.empty(),
                new AnalysisResult.Failure(code, error.getMessage(), candidates)));
    }
    public static McpSchema.CallToolResult invalid(McpSchema.CallToolResult validation) {
        String message = ((McpSchema.TextContent) validation.content().get(0)).text();
        return failure(new AnalysisException("INVALID_ARGUMENT", message));
    }
}
