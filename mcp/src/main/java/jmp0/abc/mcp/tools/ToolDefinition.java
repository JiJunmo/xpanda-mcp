package jmp0.abc.mcp.tools;
import io.modelcontextprotocol.spec.McpSchema;
import jmp0.abc.analysis.AnalysisService;
import jmp0.abc.analysis.model.*;
import jmp0.abc.mcp.mapping.OutputSchemas;
import java.lang.reflect.Type;
import java.util.*;
import java.util.function.Function;

public record ToolDefinition(McpSchema.Tool tool, Function<Map<String, Object>, AnalysisResult<?>> handler) {
    public static ToolDefinition of(String name, String description, Map<String, Object> properties,
            List<String> required, Type output, Function<Map<String, Object>, AnalysisResult<?>> handler) {
        Map<String, Object> schema = Map.of("type", "object", "properties", properties, "required", required, "additionalProperties", false);
        return new ToolDefinition(McpSchema.Tool.builder(name, schema).description(description)
                .outputSchema(OutputSchemas.envelope(output)).build(), handler);
    }
    public static ToolDefinition query(AnalysisService service, String name, String description,
            Map<String, Object> properties, List<String> required, Type output, AnalysisQuery.Operation operation,
            String primary, String member, String filter) {
        return of(name, description, properties, required, output, args -> service.execute(new AnalysisQuery(operation,
                primary == null ? null : value(args, primary), member == null ? null : value(args, member),
                filter == null ? null : (String) args.getOrDefault(filter, "all"), value(args, "abcEntry"), value(args, "signature"),
                new PageRequest(integer(args, "limit", 50), value(args, "cursor")),
                new LineRequest(integer(args, "startLine", 1), integer(args, "maxLines", 50)))));
    }
    public static Map<String, Object> string(String description) { return Map.of("type", "string", "description", description); }
    public static Map<String, Object> choice(String description, String... choices) {
        return Map.of("type", "string", "description", description, "enum", List.of(choices));
    }
    public static String value(Map<String, Object> args, String key) { return (String) args.get(key); }
    private static int integer(Map<String, Object> args, String key, int fallback) { return args.containsKey(key) ? ((Number) args.get(key)).intValue() : fallback; }
    public static Map<String, Object> classProperties() { return Map.of("className", string("Exact class descriptor or returned class ID")); }
    public static Map<String, Object> methodProperties() {
        return Map.of("className", string("Class descriptor or ID"), "methodName", string("Method name or returned method ID"),
                "signature", string("Unsupported; returns UNSUPPORTED_FILTER. Use a method ID instead."));
    }
    public static Map<String, Object> paged(Map<String, Object> properties) {
        Map<String, Object> schema = new LinkedHashMap<>(properties);
        schema.put("limit", Map.of("type", "integer", "minimum", 1, "maximum", 200, "default", 50));
        schema.put("cursor", string("Continuation cursor from the same project and query"));
        return schema;
    }
    public static Map<String, Object> lines(Map<String, Object> properties) {
        Map<String, Object> schema = new LinkedHashMap<>(properties);
        schema.put("startLine", Map.of("type", "integer", "minimum", 1, "maximum", Integer.MAX_VALUE, "default", 1));
        schema.put("maxLines", Map.of("type", "integer", "minimum", 1, "maximum", 200, "default", 50));
        return schema;
    }
}
