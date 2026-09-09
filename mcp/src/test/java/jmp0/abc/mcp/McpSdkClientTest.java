package jmp0.abc.mcp;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import jmp0.abc.analysis.fixtures.AnalysisFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.List;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class McpSdkClientTest {
    @TempDir Path directory;

    @Test
    void officialClientCompletesAnalysisAndRecoversFromToolErrorsAgainstJava17Jar() throws Exception {
        assertEquals(17, Runtime.version().feature(), "This compatibility test must run with the Java 17 toolchain");
        var parameters = ServerParameters.builder(System.getProperty("mcp.test.java"))
                .args("-Dfile.encoding=US-ASCII", "-jar", System.getProperty("mcp.test.jar")).build();
        var transport = new StdioClientTransport(parameters, McpJsonDefaults.getMapper());
        var diagnostics = new CopyOnWriteArrayList<String>();
        transport.setStdErrorHandler(diagnostics::add);
        try (var client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(10)).build()) {
            var initialized = client.initialize();
            assertEquals("2025-11-25", initialized.protocolVersion());
            assertEquals("xpanda-mcp", initialized.serverInfo().name());
            assertEquals(16, client.listTools().tools().size());
            Path archive = AnalysisFixtures.archive(directory.resolve("鸿蒙 样例.hap"), "{\"name\":\"测试🧪\"}", true);
            assertTrue(text(client.callTool(call("open_archive", Map.of("path", archive.toString())))).contains("\"classCount\":2"));
            assertTrue(text(client.callTool(call("get_manifest_info", Map.of()))).contains("测试🧪"));
            assertTrue(text(client.callTool(call("search_symbol", Map.of("namePattern", "^ff$", "type", "method")))).contains("\"name\":\"ff\""));
            assertTrue(text(client.callTool(call("get_method_source", Map.of("className", "L_GLOBAL;", "methodName", "ff")))).contains("function ff("));
            assertTrue(text(client.callTool(call("get_xrefs_to_method", Map.of("className", "L_GLOBAL;", "methodName", "ff")))).contains("#16705585257253883735#"));
            assertTrue(client.callTool(call("get_bytecode", Map.of("className", "L_GLOBAL;", "methodName", "missing"))).isError());
            assertTrue(client.callTool(call("open_archive", Map.of())).isError());
            assertTrue(text(client.callTool(call("get_project_tree", Map.of()))).contains("L_GLOBAL;"));
            assertNotNull(client.ping());
            assertTrue(client.closeGracefully());
        }
        assertTrue(diagnostics.stream().anyMatch(line -> line.contains("Building global xref cache")));
    }

    private static McpSchema.CallToolRequest call(String name, Map<String, Object> args) {
        return McpSchema.CallToolRequest.builder(name).arguments(args).build();
    }
    private static String text(McpSchema.CallToolResult result) {
        assertFalse(Boolean.TRUE.equals(result.isError()), result::toString);
        return ((McpSchema.TextContent) result.content().get(0)).text();
    }

    @Test
    void schemasPaginationIdsLifecycleAndPartialFailuresWorkEndToEnd() throws Exception {
        var parameters = ServerParameters.builder(System.getProperty("mcp.test.java"))
                .args("-jar", System.getProperty("mcp.test.jar")).build();
        var transport = new StdioClientTransport(parameters, McpJsonDefaults.getMapper());
        transport.setStdErrorHandler(line -> { });
        try (var client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(10)).build()) {
            client.initialize();
            Map<String, Map<String, Object>> schemas = new HashMap<>();
            for (var tool : client.listTools().tools()) {
                assertTrue(McpJsonDefaults.getSchemaValidator().validateSchema(tool.outputSchema()).valid());
                schemas.put(tool.name(), tool.outputSchema());
            }
            Set<String> exercised = new HashSet<>();
            java.util.function.BiFunction<String, Map<String, Object>, JsonObject> checked = (name, args) -> {
                exercised.add(name);
                var result = client.callTool(call(name, args));
                assertNotNull(result.structuredContent(), name);
                var validation = McpJsonDefaults.getSchemaValidator().validate(schemas.get(name), result.structuredContent());
                assertTrue(validation.valid(), name + ": " + validation.errorMessage());
                var json = JsonParser.parseString(((McpSchema.TextContent) result.content().get(0)).text()).getAsJsonObject();
                try {
                    assertEquals(json, JsonParser.parseString(McpJsonDefaults.getMapper().writeValueAsString(result.structuredContent())));
                } catch (Exception e) { throw new AssertionError(e); }
                assertEquals(json.get("status").getAsString().equals("failed"), Boolean.TRUE.equals(result.isError()));
                return json;
            };
            assertFalse(checked.apply("get_project_status", Map.of()).getAsJsonObject("data").get("open").getAsBoolean());
            assertEquals("NO_PROJECT", checked.apply("get_project_tree", Map.of()).getAsJsonObject("error").get("code").getAsString());
            String path = AnalysisFixtures.abc(directory).toString();
            checked.apply("open_archive", Map.of("path", path));
            checked.apply("get_manifest_info", Map.of());
            var tree = checked.apply("get_project_tree", Map.of("limit", 1)).getAsJsonObject("data");
            String staleCursor = tree.get("nextCursor").getAsString();
            assertEquals(1, checked.apply("get_project_tree", Map.of("cursor", staleCursor)).getAsJsonObject("data").get("returnedCount").getAsInt());
            List<com.google.gson.JsonElement> symbols = new ArrayList<>();
            String cursor = null;
            do {
                Map<String, Object> args = new HashMap<>(Map.of("namePattern", ".*", "limit", 2));
                if (cursor != null) args.put("cursor", cursor);
                JsonObject page = checked.apply("search_symbol", args).getAsJsonObject("data");
                page.getAsJsonArray("items").forEach(symbols::add);
                cursor = page.get("nextCursor").isJsonNull() ? null : page.get("nextCursor").getAsString();
            } while (cursor != null);
            var all = checked.apply("search_symbol", Map.of("namePattern", ".*", "limit", 200)).getAsJsonObject("data").getAsJsonArray("items");
            assertEquals(all.asList(), symbols);
            assertEquals(symbols.size(), new HashSet<>(symbols).size());
            var method = symbols.stream().map(e -> e.getAsJsonObject()).filter(e -> e.get("name").getAsString().equals("ff")).findFirst().orElseThrow();
            String methodId = method.get("id").getAsString();
            var clazz = symbols.stream().map(e -> e.getAsJsonObject()).filter(e -> e.get("name").getAsString().equals("L_GLOBAL;")).findFirst().orElseThrow();
            String classId = clazz.get("id").getAsString();
            checked.apply("get_class_info", Map.of("className", classId, "limit", 2));
            checked.apply("get_class_source", Map.of("className", classId));
            checked.apply("get_method_source", Map.of("className", classId, "methodName", methodId));
            List<String> lines = new ArrayList<>();
            Integer start = 1;
            do {
                JsonObject page = checked.apply("get_bytecode", Map.of("className", classId, "methodName", methodId,
                        "startLine", start, "maxLines", 3)).getAsJsonObject("data");
                page.getAsJsonArray("lines").forEach(line -> lines.add(line.getAsString()));
                start = page.get("nextStartLine").isJsonNull() ? null : page.get("nextStartLine").getAsInt();
            } while (start != null);
            var fullLines = checked.apply("get_bytecode", Map.of("className", classId, "methodName", methodId, "maxLines", 200))
                    .getAsJsonObject("data").getAsJsonArray("lines");
            assertEquals(fullLines.asList().stream().map(e -> e.getAsString()).toList(), lines);
            checked.apply("search_classes", Map.of("keyword", "GLOBAL"));
            checked.apply("search_text", Map.of("query", "call"));
            checked.apply("get_xrefs_to_class", Map.of("className", classId));
            checked.apply("get_xrefs_to_method", Map.of("className", classId, "methodName", methodId));
            checked.apply("get_xrefs_to_field", Map.of("className", classId, "fieldName", "missing"));
            checked.apply("get_inheritance_hierarchy", Map.of("className", classId));
            for (var symbol : symbols) {
                var field = symbol.getAsJsonObject();
                if (field.get("kind").getAsString().equals("field"))
                    checked.apply("get_xrefs_to_field", Map.of("className", field.get("className").getAsString(), "fieldName", field.get("id").getAsString()));
            }
            assertEquals("INVALID_ARGUMENT", checked.apply("get_project_tree", Map.of("limit", 201)).getAsJsonObject("error").get("code").getAsString());
            assertEquals("INVALID_ARGUMENT", checked.apply("search_symbol", Map.of("namePattern", "[")).getAsJsonObject("error").get("code").getAsString());
            assertEquals("UNSUPPORTED_FILTER", checked.apply("search_text", Map.of("query", "x", "searchIn", "comment")).getAsJsonObject("error").get("code").getAsString());
            assertEquals("UNSUPPORTED_FILTER", checked.apply("get_method_source", Map.of("className", classId, "methodName", methodId, "signature", "()"))
                    .getAsJsonObject("error").get("code").getAsString());
            checked.apply("open_archive", Map.of("path", path));
            assertEquals("INVALID_CURSOR", checked.apply("get_project_tree", Map.of("cursor", staleCursor)).getAsJsonObject("error").get("code").getAsString());
            String archive = AnalysisFixtures.multiArchive(directory).toString();
            assertEquals(2, checked.apply("open_archive", Map.of("path", archive)).getAsJsonObject("error").getAsJsonArray("candidates").size());
            checked.apply("open_archive", Map.of("path", archive, "abcEntry", "ets/第二个.abc"));
            assertTrue(checked.apply("get_project_tree", Map.of()).toString().contains("L_SECOND;"));
            checked.apply("open_archive", Map.of("path", AnalysisFixtures.failedMethodAbc(directory).toString()));
            var partial = checked.apply("get_xrefs_to_class", Map.of("className", "L_GLOBAL;"));
            assertEquals("partial", partial.get("status").getAsString());
            assertEquals(1, partial.getAsJsonObject("coverage").get("failed").getAsInt());
            assertEquals("failed", checked.apply("get_bytecode", Map.of("className", "L_GLOBAL;", "methodName", "ff")).get("status").getAsString());
            assertFalse(checked.apply("close_archive", Map.of()).getAsJsonObject("data").get("open").getAsBoolean());
            assertEquals(schemas.keySet(), exercised);
        }
    }
}
