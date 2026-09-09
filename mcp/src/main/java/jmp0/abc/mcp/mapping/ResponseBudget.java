package jmp0.abc.mcp.mapping;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import jmp0.abc.analysis.AnalysisException;
import jmp0.abc.analysis.execution.CancellationToken;
import jmp0.abc.mcp.tools.ToolDefinition;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Shrinks pages and regenerates correct continuation positions, never truncates JSON. */
public final class ResponseBudget {
    private ResponseBudget() { }
    public static McpSchema.CallToolResult bound(McpSchema.CallToolResult result, int bytes) {
        try {
            if (McpJsonDefaults.getMapper().writeValueAsString(result).getBytes(StandardCharsets.UTF_8).length <= bytes - 512) return result;
        } catch (Exception error) { throw new IllegalStateException(error); }
        return ToolErrorMapper.failure(new AnalysisException("RESPONSE_TOO_LARGE", "Tool result exceeds the response byte budget."));
    }
    public static McpSchema.CallToolResult call(ToolDefinition definition, Map<String, Object> arguments, int bytes) throws Exception {
        Map<String, Object> args = new HashMap<>(arguments);
        for (;;) {
            CancellationToken.checkpoint();
            var result = ToolResultMapper.map(definition.handler().apply(args));
            if (McpJsonDefaults.getMapper().writeValueAsString(result).getBytes(StandardCharsets.UTF_8).length <= bytes - 512) return result;
            Map<?, ?> properties = (Map<?, ?>) definition.tool().inputSchema().get("properties");
            String field = properties.containsKey("maxLines") ? "maxLines" : properties.containsKey("limit") ? "limit" : null;
            int size = field == null ? 1 : ((Number) args.getOrDefault(field, 50)).intValue();
            if (size <= 1) throw new AnalysisException("RESPONSE_TOO_LARGE", "A single item, line or non-paged result exceeds the response byte budget.");
            args.put(field, Math.max(1, size / 2));
        }
    }
}
