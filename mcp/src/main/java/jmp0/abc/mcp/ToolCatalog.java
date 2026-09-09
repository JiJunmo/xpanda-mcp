package jmp0.abc.mcp;

import io.modelcontextprotocol.json.McpJsonDefaults;
import jmp0.abc.analysis.AnalysisService;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Generates documentation and machine-readable schemas from the runtime registry. */
public final class ToolCatalog {
    private static final String START = "<!-- MCP-TOOLS:START -->";
    private static final String END = "<!-- MCP-TOOLS:END -->";
    private ToolCatalog() { }
    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !Set.of("check", "write").contains(args[0]))
            throw new IllegalArgumentException("Usage: ToolCatalog check|write README.md output-directory");
        try (var analysis = new AnalysisService()) {
            var tools = McpServerFactory.definitions(analysis).stream().map(definition -> definition.tool()).toList();
            StringBuilder table = new StringBuilder(START + "\n\n");
            table.append("| 工具 | 必填参数 | 可选参数 | 注册描述 |\n| --- | --- | --- | --- |\n");
            for (var tool : tools) {
                var schema = tool.inputSchema();
                var required = (List<?>) schema.get("required");
                var properties = (Map<?, ?>) schema.get("properties");
                List<String> optional = properties.keySet().stream().map(Object::toString).filter(key -> !required.contains(key)).sorted().toList();
                table.append("| `").append(tool.name()).append("` | ").append(names(required))
                        .append(" | ").append(names(optional)).append(" | ").append(tool.description().replace("|", "\\|")).append(" |\n");
            }
            table.append("\n").append(END);
            Path readme = Path.of(args[1]);
            String content = Files.readString(readme, StandardCharsets.UTF_8);
            int start = content.indexOf(START), end = content.indexOf(END);
            if (start < 0 || end < start) throw new IllegalArgumentException("README is missing tool catalog markers");
            String updated = content.substring(0, start) + table + content.substring(end + END.length());
            Path output = Path.of(args[2]);
            Files.createDirectories(output);
            Files.writeString(output.resolve("tools.json"), McpJsonDefaults.getMapper().writeValueAsString(Map.of("tools", tools)) + "\n");
            if (args[0].equals("write")) Files.writeString(readme, updated, StandardCharsets.UTF_8);
            else if (!content.equals(updated)) throw new IllegalStateException("README tool catalog is stale; run :mcp:updateToolDocs");
        }
    }
    private static String names(Collection<?> values) {
        return values.isEmpty() ? "无" : values.stream().map(value -> "`" + value + "`").collect(java.util.stream.Collectors.joining(", "));
    }
}
