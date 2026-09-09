package jmp0.abc.mcp.mapping;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.spec.McpSchema;
import jmp0.abc.analysis.model.AnalysisResult;
import java.util.List;
import java.util.Map;

/** Text and structured content carry the same JSON value. */
public final class ToolResultMapper {
    private ToolResultMapper() { }
    public static McpSchema.CallToolResult map(AnalysisResult<?> result) {
        try {
            var mapper = McpJsonDefaults.getMapper();
            @SuppressWarnings("unchecked")
            Map<String, Object> structured = (Map<String, Object>) value(result);
            String json = mapper.writeValueAsString(structured);
            return McpSchema.CallToolResult.builder().structuredContent(structured)
                    .content(List.of(McpSchema.TextContent.builder(json).build())).isError(result.status().equals("failed")).build();
        } catch (Exception e) { throw new IllegalStateException("Cannot serialize analysis result", e); }
    }
    private static Object value(Object object) throws ReflectiveOperationException {
        if (object == null) return null;
        if (object instanceof Enum<?> enumeration) return enumeration.name().toLowerCase(java.util.Locale.ROOT);
        if (object instanceof List<?> items) {
            var values = new java.util.ArrayList<Object>();
            for (Object item : items) values.add(value(item));
            return values;
        }
        if (object.getClass().isRecord()) {
            Map<String, Object> fields = new java.util.LinkedHashMap<>();
            for (var component : object.getClass().getRecordComponents()) fields.put(component.getName(), value(component.getAccessor().invoke(object)));
            return fields;
        }
        return object;
    }
}
