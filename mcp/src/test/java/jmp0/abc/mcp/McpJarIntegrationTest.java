package jmp0.abc.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static jmp0.abc.mcp.McpJarProcess.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class McpJarIntegrationTest {
    private static final String CLASS = "L_GLOBAL;";
    private static final String INITIALIZER = "L_GLOBAL;->#16705585257253883735#";
    @TempDir Path directory;

    @Test
    void discoversFourteenToolsAndPreservesRequiredArguments() throws Exception {
        Transcript transcript = run(directory, initialize(),
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
                request("工具列表", "tools/list", Map.of()));
        assertEquals(2, transcript.messages().size(), "Initialized notification must not get a response");
        JsonObject initialized = transcript.result("init");
        assertEquals("2024-11-05", initialized.get("protocolVersion").getAsString());
        assertEquals("xpanda-mcp", initialized.getAsJsonObject("serverInfo").get("name").getAsString());
        assertTrue(initialized.getAsJsonObject("capabilities").has("tools"));

        JsonObject contract;
        try (InputStreamReader input = new InputStreamReader(
                getClass().getResourceAsStream("/tool-contract.json"), StandardCharsets.UTF_8)) {
            contract = JsonParser.parseReader(input).getAsJsonObject();
        }
        Map<String, Set<String>> discovered = new HashMap<>();
        for (JsonElement item : transcript.result("工具列表").getAsJsonArray("tools")) {
            JsonObject definition = item.getAsJsonObject();
            String name = definition.get("name").getAsString();
            assertFalse(definition.get("description").getAsString().isBlank());
            JsonObject schema = definition.getAsJsonObject("inputSchema");
            assertEquals("object", schema.get("type").getAsString());
            Set<String> required = strings(schema.has("required")
                    ? schema.getAsJsonArray("required") : new JsonArray());
            assertTrue(schema.getAsJsonObject("properties").keySet().containsAll(required));
            assertNull(discovered.put(name, required), "Duplicate tool registration: " + name);
        }
        assertEquals(14, discovered.size());
        assertEquals(contract.keySet(), discovered.keySet());
        for (String name : contract.keySet()) assertEquals(strings(contract.getAsJsonArray(name)), discovered.get(name), name);
    }

    @Test
    void exercisesEveryToolAgainstTheBundledAbc() throws Exception {
        Path abc = McpFixtures.abc(directory);
        Transcript t = run(directory, initialize(),
                tool(1, "open_archive", Map.of("path", abc.toString())),
                tool(2, "get_project_tree", Map.of()),
                tool(3, "get_manifest_info", Map.of()),
                tool(4, "get_class_source", Map.of("className", CLASS)),
                tool(5, "get_method_source", Map.of("className", CLASS, "methodName", "ff")),
                tool(6, "get_bytecode", Map.of("className", CLASS, "methodName", "ff")),
                tool(7, "search_classes", Map.of("keyword", "GLOBAL")),
                tool(8, "get_class_info", Map.of("className", CLASS)),
                tool(9, "get_xrefs_to_class", Map.of("className", CLASS)),
                tool(10, "get_xrefs_to_method", Map.of("className", CLASS, "methodName", "ff")),
                tool(11, "get_xrefs_to_field", Map.of("className", CLASS, "fieldName", "absent")),
                tool(12, "get_inheritance_hierarchy", Map.of("className", CLASS)),
                tool(13, "search_text", Map.of("query", "md5 of admin is ", "searchIn", "string")),
                tool(14, "search_symbol", Map.of("namePattern", "^ff$", "type", "method")));
        assertEquals(15, t.messages().size());
        for (int id = 1; id <= 14; id++) t.success(id);
        assertTrue(t.success(1).contains("Total classes found: 2"));
        assertEquals(Set.of(CLASS, "L_ESSlotNumberAnnotation;"), entries(t.success(2)));
        assertTrue(t.success(3).contains("No manifest"));
        assertTrue(t.success(4).contains("function ff("));
        assertTrue(t.success(4).contains("function md5("));
        assertTrue(t.success(5).contains("function ff("));
        assertFalse(t.success(5).contains("function gg("));
        assertTrue(t.success(6).contains("callrange"));
        assertTrue(t.success(6).contains("return"));
        assertEquals(Set.of(CLASS), entries(t.success(7)));
        assertTrue(t.success(8).contains("- ff (Args:"));
        assertTrue(t.success(8).contains("- func_main_0 (Args:"));
        assertEquals(Set.of(CLASS + "->func_main_0", INITIALIZER), entries(t.success(9)));
        assertEquals(Set.of(INITIALIZER), entries(t.success(10)));
        assertTrue(t.success(11).contains("No cross-references"));
        assertTrue(t.success(12).contains("Parent: (none or unresolved)"));
        assertEquals(Set.of("[string] \"md5 of admin is \" referenced in " + INITIALIZER), entries(t.success(13)));
        assertEquals(Set.of("[method] " + CLASS + "->ff"), entries(t.success(14)));
        assertTrue(t.stderr().contains("Building global xref cache"), "Index diagnostics must remain available on stderr");
        assertTrue(t.stderr().contains("Xref cache built"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"hap", "zip"})
    void loadsArchivesAndReturnsUtf8Manifest(String extension) throws Exception {
        String manifest = "{\"module\":{\"name\":\"鸿蒙测试🧪\",\"description\":\"第一行\\n第二行\"}}";
        Path archive = McpFixtures.archive(directory.resolve("中文 归档." + extension), manifest, true);
        Transcript t = run(directory, initialize(), tool(1, "open_archive", Map.of("path", archive.toString())),
                tool(2, "get_manifest_info", Map.of()), tool(3, "get_project_tree", Map.of()));
        assertEquals(4, t.messages().size());
        assertTrue(t.success(1).contains(archive.toString()));
        String text = t.success(2);
        assertEquals(JsonParser.parseString(manifest), JsonParser.parseString(text.substring(text.indexOf('\n') + 1)));
        assertTrue(entries(t.success(3)).contains(CLASS));
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "invalid-abc", "no-abc", "invalid-zip"})
    void failedOpenReportsToolErrorAndRetainsPreviousProject(String type) throws Exception {
        Path valid = McpFixtures.abc(directory);
        Path bad = switch (type) {
            case "missing" -> directory.resolve("missing.abc");
            case "invalid-abc" -> Files.write(directory.resolve("bad.abc"), new byte[64]);
            case "no-abc" -> McpFixtures.archive(directory.resolve("empty.hap"), "{}", false);
            case "invalid-zip" -> Files.writeString(directory.resolve("bad.zip"), "not a ZIP");
            default -> throw new IllegalArgumentException(type);
        };
        Transcript t = run(directory, initialize(), tool(1, "open_archive", Map.of("path", valid.toString())),
                tool(2, "open_archive", Map.of("path", bad.toString())), tool(3, "get_project_tree", Map.of()));
        assertEquals(4, t.messages().size());
        t.success(1);
        assertFalse(t.failure(2).isBlank());
        assertTrue(entries(t.success(3)).contains(CLASS));
    }

    @Test
    void toolsRequireAProject() throws Exception {
        List<String> requests = new ArrayList<>();
        requests.add(initialize());
        try (InputStreamReader input = new InputStreamReader(
                getClass().getResourceAsStream("/tool-contract.json"), StandardCharsets.UTF_8)) {
            for (String name : JsonParser.parseReader(input).getAsJsonObject().keySet()) {
                if (!name.equals("open_archive")) requests.add(tool(name, name, Map.of()));
            }
        }
        Transcript t = run(directory, requests.toArray(String[]::new));
        assertEquals(14, t.messages().size());
        for (JsonObject response : t.messages()) {
            String id = response.get("id").getAsString();
            if (!id.equals("init")) assertTrue(t.failure(id).contains("No archive loaded"));
        }
    }

    @Test
    void emptyResultsAreSuccessfulAndPreserveUnicodeQuery() throws Exception {
        Path abc = McpFixtures.abc(directory);
        String query = "不存在的符号🧪\n第二行";
        Transcript t = run(directory, initialize(), tool(1, "open_archive", Map.of("path", abc.toString())),
                tool(2, "search_classes", Map.of("keyword", query)),
                tool(3, "search_symbol", Map.of("namePattern", "^absent_symbol$")),
                tool(4, "search_text", Map.of("query", query)),
                tool(5, "get_xrefs_to_method", Map.of("className", CLASS, "methodName", "absent_symbol")));
        assertEquals(6, t.messages().size());
        assertTrue(t.success(2).contains(query));
        assertTrue(t.success(3).contains("No symbols found"));
        assertTrue(t.success(4).contains(query));
        assertTrue(t.success(5).contains("No cross-references"));
    }

    @Test
    void reportsMalformedRequestsAndContinuesServing() throws Exception {
        Transcript t = run(directory, initialize(), "{\"jsonrpc\":",
                request(1, "unknown/method", Map.of()),
                request(2, "tools/call", Map.of()),
                tool(3, "unknown_tool", Map.of()),
                tool(4, "open_archive", Map.of()),
                request(5, "tools/list", Map.of()));
        assertEquals(7, t.messages().size());
        assertEquals(-32700, t.response(null).getAsJsonObject("error").get("code").getAsInt());
        assertEquals(-32601, t.response(1).getAsJsonObject("error").get("code").getAsInt());
        assertTrue(t.response(2).has("error")); // Detailed validation is part of the SDK migration.
        assertTrue(t.failure(3).contains("Unknown tool"));
        assertFalse(t.failure(4).isBlank());
        assertEquals(14, t.result(5).getAsJsonArray("tools").size());
    }

    @Test
    void missingClassAndMethodAreToolFailures() throws Exception {
        Path abc = McpFixtures.abc(directory);
        Transcript t = run(directory, initialize(), tool(1, "open_archive", Map.of("path", abc.toString())),
                tool(2, "get_class_source", Map.of("className", "Lmissing;")),
                tool(3, "get_method_source", Map.of("className", CLASS, "methodName", "missing")),
                tool(4, "get_bytecode", Map.of("className", CLASS, "methodName", "missing")));
        assertEquals(5, t.messages().size());
        assertTrue(t.failure(2).contains("Class not found"));
        assertTrue(t.failure(3).contains("Method not found"));
        assertTrue(t.failure(4).contains("Method not found"));
    }

    @Test
    void archiveWithoutManifestReturnsAnExplicitEmptyResult() throws Exception {
        Path archive = McpFixtures.archive(directory.resolve("without-manifest.hap"), null, true);
        Transcript t = run(directory, initialize(), tool(1, "open_archive", Map.of("path", archive.toString())),
                tool(2, "get_manifest_info", Map.of()));
        assertEquals(3, t.messages().size());
        assertTrue(t.success(2).contains("No module.json found"));
    }

    @Test
    void coreDecoderDiagnosticsDoNotPolluteProtocolOutput() throws Exception {
        Path abc = McpFixtures.diagnosticAbc(directory);
        List<String> requests = new ArrayList<>();
        requests.add(initialize());
        requests.add(tool(1, "open_archive", Map.of("path", abc.toString())));
        // Produces enough diagnostics to fill an undrained stderr pipe on common platforms.
        for (int id = 2; id < 130; id++) {
            requests.add(tool(id, "get_bytecode", Map.of("className", CLASS, "methodName", "ff")));
        }
        Transcript t = run(directory, requests.toArray(String[]::new));
        assertEquals(130, t.messages().size());
        for (int id = 2; id < 130; id++) assertTrue(t.success(id).contains("ldsymbol"));
        assertTrue(t.stderr().contains("ldsymbol not recognized!"));
    }

    @Test
    void handshakeIsFlushedWhileTheConnectionRemainsOpen() throws Exception {
        assertHandshakeBeforeEof(directory);
    }

    @Test
    void eofAndIgnoredNotificationsExitWithoutSpuriousResponses() throws Exception {
        assertTrue(run(directory).messages().isEmpty());
        Transcript t = run(directory, "", "   ",
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/unknown\"}");
        assertTrue(t.messages().isEmpty());
    }

    private static Set<String> strings(JsonArray array) {
        Set<String> values = new HashSet<>();
        for (JsonElement value : array) values.add(value.getAsString());
        return values;
    }

    private static Set<String> entries(String text) {
        return text.lines().map(String::strip).filter(line -> line.startsWith("- "))
                .map(line -> line.substring(2)).collect(Collectors.toSet());
    }
}
