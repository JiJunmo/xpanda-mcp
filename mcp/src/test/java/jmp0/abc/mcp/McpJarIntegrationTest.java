package jmp0.abc.mcp;

import jmp0.abc.analysis.fixtures.AnalysisFixtures;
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
import java.util.jar.JarFile;

import static jmp0.abc.mcp.McpJarProcess.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class McpJarIntegrationTest {
    private static final String CLASS = "L_GLOBAL;";
    private static final String INITIALIZER = "L_GLOBAL;->#16705585257253883735#";
    @TempDir Path directory;

    @Test
    void packagedServerContainsAnalysisWithoutGuiOrTestFixtures() throws Exception {
        try (JarFile jar = new JarFile(System.getProperty("mcp.test.jar"))) {
            assertNotNull(jar.getEntry("jmp0/abc/analysis/AnalysisService.class"));
            assertNotNull(jar.getEntry("io/modelcontextprotocol/server/McpServer.class"));
            assertNull(jar.getEntry("com/google/gson/Gson.class"), "Gson is only a test dependency now");
            for (String name : List.of("jmp0/abc/mcp/McpMain.class", "jmp0/abc/analysis/AnalysisService.class", "jmp0/abc/file/PandaFile.class")) {
                try (var input = new java.io.DataInputStream(jar.getInputStream(jar.getEntry(name)))) {
                    assertEquals(0xcafebabe, input.readInt());
                    input.readUnsignedShort();
                    assertEquals(61, input.readUnsignedShort(), name + " must target Java 17");
                }
            }
            assertFalse(jar.stream().anyMatch(entry -> entry.getName().startsWith("jmp0/abc/gui/")
                    || entry.getName().startsWith("com/formdev/")
                    || entry.getName().startsWith("org/fife/")
                    || entry.getName().startsWith("com/intellij/uiDesigner/")
                    || entry.getName().startsWith("jmp0/abc/analysis/fixtures/")));
        }
    }

    @Test
    void jarMergesSdkAndGraalServiceProvidersWithoutLosingEntries() throws Exception {
        try (JarFile jar = new JarFile(System.getProperty("mcp.test.jar"))) {
            for (String service : List.of("io.modelcontextprotocol.json.McpJsonMapperSupplier",
                    "io.modelcontextprotocol.json.schema.JsonSchemaValidatorSupplier",
                    "javax.script.ScriptEngineFactory", "com.oracle.truffle.api.TruffleLanguage$Provider",
                    "org.slf4j.spi.SLF4JServiceProvider")) {
                String path = "META-INF/services/" + service;
                Set<String> expected = new HashSet<>();
                var resources = getClass().getClassLoader().getResources(path);
                while (resources.hasMoreElements()) {
                    try (var input = resources.nextElement().openStream()) {
                        new String(input.readAllBytes(), StandardCharsets.UTF_8).lines()
                                .map(line -> line.split("#", 2)[0].trim()).filter(line -> !line.isEmpty()).forEach(expected::add);
                    }
                }
                assertFalse(expected.isEmpty(), "Missing runtime provider for " + service);
                var entry = jar.getEntry(path);
                assertNotNull(entry, "Missing merged descriptor " + path);
                try (var input = jar.getInputStream(entry)) {
                    List<String> actual = new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
                    assertEquals(expected, new HashSet<>(actual));
                    assertEquals(expected.size(), actual.size(), "Duplicate service entries in " + path);
                }
            }
        }
    }

    @Test
    void discoversSixteenToolsAndPreservesRequiredArguments() throws Exception {
        Transcript transcript = run(directory, initialize(),
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
                request("工具列表", "tools/list", Map.of()));
        assertEquals(2, transcript.messages().size(), "Initialized notification must not get a response");
        JsonObject initialized = transcript.result("init");
        assertEquals("2025-11-25", initialized.get("protocolVersion").getAsString());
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
            assertEquals("object", definition.getAsJsonObject("outputSchema").get("type").getAsString());
            assertEquals("object", schema.get("type").getAsString());
            Set<String> required = strings(schema.has("required")
                    ? schema.getAsJsonArray("required") : new JsonArray());
            assertTrue(schema.getAsJsonObject("properties").keySet().containsAll(required));
            assertNull(discovered.put(name, required), "Duplicate tool registration: " + name);
        }
        assertEquals(16, discovered.size());
        assertEquals(contract.keySet(), discovered.keySet());
        for (String name : contract.keySet()) assertEquals(strings(contract.getAsJsonArray(name)), discovered.get(name), name);
    }

    @Test
    void exercisesEveryToolAgainstTheBundledAbc() throws Exception {
        Path abc = AnalysisFixtures.abc(directory);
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
                tool(14, "search_symbol", Map.of("namePattern", "^ff$", "type", "method")),
                tool(15, "get_project_status", Map.of()), tool(16, "close_archive", Map.of()),
                tool(17, "get_project_tree", Map.of()));
        assertEquals(18, t.messages().size());
        for (int id = 1; id <= 16; id++) if (id != 11) t.success(id);
        assertEquals(2, t.data(1).get("classCount").getAsInt());
        assertEquals(Set.of(CLASS, "L_ESSlotNumberAnnotation;"), entries(t.success(2)));
        assertEquals("raw_abc", t.data(3).get("status").getAsString());
        assertEquals("pseudo", t.data(4).get("format").getAsString());
        assertFalse(t.data(4).get("nextStartLine").isJsonNull());
        assertTrue(t.success(5).contains("function ff("));
        assertFalse(t.success(5).contains("function gg("));
        assertTrue(t.success(6).contains("callrange"));
        assertTrue(t.success(6).contains("return"));
        assertTrue(t.success(7).contains(CLASS));
        assertTrue(t.success(8).contains("func_main_0"));
        assertFalse(t.data(9).getAsJsonArray("items").isEmpty());
        assertTrue(t.success(10).contains("#16705585257253883735#"));
        assertTrue(t.failure(11).contains("SYMBOL_NOT_FOUND"));
        assertTrue(t.data(12).getAsJsonArray("items").isEmpty());
        assertTrue(t.success(13).contains("md5 of admin is "));
        assertEquals("ff", t.data(14).getAsJsonArray("items").get(0).getAsJsonObject().get("name").getAsString());
        assertTrue(t.data(15).get("open").getAsBoolean());
        assertFalse(t.data(16).get("open").getAsBoolean());
        assertTrue(t.failure(17).contains("NO_PROJECT"));
        assertTrue(t.stderr().contains("Building global xref cache"), "Index diagnostics must remain available on stderr");
        assertTrue(t.stderr().contains("Xref cache built"));
        try (var entries = Files.list(directory)) {
            assertFalse(entries.anyMatch(Files::isDirectory), "MCP loading must not create GUI cache directories");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"hap", "zip"})
    void loadsArchivesAndReturnsUtf8Manifest(String extension) throws Exception {
        String manifest = "{\"module\":{\"name\":\"鸿蒙测试🧪\",\"description\":\"第一行\\n第二行\"}}";
        Path archive = AnalysisFixtures.archive(directory.resolve("中文 归档." + extension), manifest, true);
        Transcript t = run(directory, initialize(), tool(1, "open_archive", Map.of("path", archive.toString())),
                tool(2, "get_manifest_info", Map.of()), tool(3, "get_project_tree", Map.of()));
        assertEquals(4, t.messages().size());
        assertTrue(t.success(1).contains(archive.toString()));
        assertEquals(manifest, t.data(2).get("content").getAsString());
        assertTrue(entries(t.success(3)).contains(CLASS));
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "invalid-abc", "no-abc", "invalid-zip"})
    void failedOpenReportsToolErrorAndRetainsPreviousProject(String type) throws Exception {
        Path valid = AnalysisFixtures.abc(directory);
        Path bad = switch (type) {
            case "missing" -> directory.resolve("missing.abc");
            case "invalid-abc" -> Files.write(directory.resolve("bad.abc"), new byte[64]);
            case "no-abc" -> AnalysisFixtures.archive(directory.resolve("empty.hap"), "{}", false);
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
            JsonObject contract = JsonParser.parseReader(input).getAsJsonObject();
            for (String name : contract.keySet()) {
                Map<String, String> arguments = new HashMap<>();
                for (JsonElement required : contract.getAsJsonArray(name)) arguments.put(required.getAsString(), "unused");
                if (!Set.of("open_archive", "get_project_status", "close_archive").contains(name)) requests.add(tool(name, name, arguments));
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
        Path abc = AnalysisFixtures.abc(directory);
        String query = "不存在的符号🧪\n第二行";
        Transcript t = run(directory, initialize(), tool(1, "open_archive", Map.of("path", abc.toString())),
                tool(2, "search_classes", Map.of("keyword", query)),
                tool(3, "search_symbol", Map.of("namePattern", "^absent_symbol$")),
                tool(4, "search_text", Map.of("query", query)),
                tool(5, "get_xrefs_to_method", Map.of("className", CLASS, "methodName", "absent_symbol")));
        assertEquals(6, t.messages().size());
        for (int id = 2; id <= 4; id++) assertTrue(t.data(id).getAsJsonArray("items").isEmpty());
        assertTrue(t.failure(5).contains("SYMBOL_NOT_FOUND"));
    }

    @Test
    void reportsMalformedRequestsAndContinuesServing() throws Exception {
        Transcript t = run(directory, initialize(),
                request(1, "unknown/method", Map.of()),
                request(2, "tools/call", Map.of()),
                tool(3, "unknown_tool", Map.of()),
                tool(4, "open_archive", Map.of()),
                request(5, "tools/list", Map.of()));
        assertEquals(6, t.messages().size());
        assertEquals(-32601, t.response(1).getAsJsonObject("error").get("code").getAsInt());
        assertTrue(t.response(2).has("error")); // Detailed validation is part of the SDK migration.
        assertEquals(-32602, t.response(3).getAsJsonObject("error").get("code").getAsInt());
        assertFalse(t.failure(4).isBlank());
        assertEquals(16, t.result(5).getAsJsonArray("tools").size());
    }

    @Test
    void missingClassAndMethodAreToolFailures() throws Exception {
        Path abc = AnalysisFixtures.abc(directory);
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
        Path archive = AnalysisFixtures.archive(directory.resolve("without-manifest.hap"), null, true);
        Transcript t = run(directory, initialize(), tool(1, "open_archive", Map.of("path", archive.toString())),
                tool(2, "get_manifest_info", Map.of()));
        assertEquals(3, t.messages().size());
        assertEquals("missing", t.data(2).get("status").getAsString());
    }

    @Test
    void coreDecoderDiagnosticsDoNotPolluteProtocolOutput() throws Exception {
        Path abc = AnalysisFixtures.diagnosticAbc(directory);
        List<String> requests = new ArrayList<>();
        requests.add(initialize());
        requests.add(tool(1, "open_archive", Map.of("path", abc.toString())));
        // Produces enough diagnostics to fill an undrained stderr pipe on common platforms.
        for (int id = 2; id < 130; id++) {
            requests.add(tool(id, "get_bytecode", Map.of("className", CLASS, "methodName", "ff")));
        }
        Transcript t = run(directory, List.of("-Dxpanda.analysis.cacheBytes=0"), requests.toArray(String[]::new));
        assertEquals(130, t.messages().size());
        for (int id = 2; id < 130; id++) assertTrue(t.success(id).contains("ldsymbol"));
        assertTrue(t.stderr().contains("ldsymbol not recognized!"));
    }

    @Test
    void handshakeIsFlushedWhileTheConnectionRemainsOpen() throws Exception {
        assertHandshakeBeforeEof(directory);
    }

    @Test
    void installedDistributionRunsTheSameToolWorkflow() throws Exception {
        ProcessBuilder builder = new ProcessBuilder(System.getProperty("mcp.test.launcher")).directory(directory.toFile());
        builder.environment().put("JAVA_HOME", Path.of(System.getProperty("mcp.test.java")).getParent().getParent().toString());
        Path abc = AnalysisFixtures.abc(directory);
        Transcript t = runBuilder(builder, initialize(), request("list", "tools/list", Map.of()),
                tool(1, "open_archive", Map.of("path", abc.toString())),
                tool(2, "get_bytecode", Map.of("className", CLASS, "methodName", "ff")),
                tool(3, "close_archive", Map.of()));
        assertEquals(16, t.result("list").getAsJsonArray("tools").size());
        assertTrue(t.success(2).contains("callrange"));
        assertFalse(t.data(3).get("open").getAsBoolean());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void queryWorkflowDoesNotStartNodeOrJavascriptEngine(boolean nodeOnPath) throws Exception {
        Path bin = Files.createDirectory(directory.resolve("bin"));
        Path marker = directory.resolve("node-was-invoked");
        if (nodeOnPath) {
            Path node = Files.writeString(bin.resolve("node"), "#!/bin/sh\n: > '" + marker + "'\nexit 91\n");
            Files.setPosixFilePermissions(node, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        Path trace = directory.resolve("classes.log");
        Path abc = AnalysisFixtures.abc(directory);
        Transcript t = runWithEnvironment(directory, List.of("-Xlog:class+load=info:file=" + trace),
                Map.of("PATH", bin.toString()), initialize(),
                tool(1, "open_archive", Map.of("path", abc.toString())),
                tool(2, "get_bytecode", Map.of("className", CLASS, "methodName", "ff")),
                tool(3, "get_method_source", Map.of("className", CLASS, "methodName", "ff")),
                tool(4, "search_text", Map.of("query", "call")),
                tool(5, "get_xrefs_to_class", Map.of("className", CLASS)),
                tool(6, "close_archive", Map.of()));
        for (int id = 1; id <= 6; id++) t.success(id);
        assertFalse(Files.exists(marker), "MCP queries must not invoke Node");
        String loaded = Files.readString(trace);
        for (String engine : List.of("jmp0.abc.decompiler.codegen.JSBridge", "com.oracle.truffle.js.runtime.JSContext",
                "com.oracle.truffle.js.lang.JavaScriptLanguage"))
            assertFalse(loaded.contains(engine), engine + " should not load for these queries");
    }

    @Test
    void eofAndIgnoredNotificationsExitWithoutSpuriousResponses() throws Exception {
        assertTrue(run(directory).messages().isEmpty());
        Transcript t = run(directory, initialize(),
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/unknown\"}");
        assertEquals(1, t.messages().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"jsonrpc\":", "", "   ", "[]"})
    void sdkClosesMalformedInputWithoutLeakingDiagnostics(String input) throws Exception {
        Transcript t = run(directory, initialize(), input);
        assertEquals(1, t.messages().size(), "SDK stdio closes rather than returning a parse-error response");
        assertTrue(t.stderr().contains("Error processing inbound message"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25", "2099-01-01"})
    void negotiatesProtocolVersionsAndRespondsToPing(String version) throws Exception {
        Transcript t = run(directory, request("init", "initialize", Map.of("protocolVersion", version,
                        "capabilities", Map.of(), "clientInfo", Map.of("name", "negotiation-test", "version", "1"))),
                request("ping", "ping", Map.of()), request("list", "tools/list", Map.of()),
                tool("status", "get_project_status", Map.of()));
        assertEquals(version.equals("2099-01-01") ? "2025-11-25" : version,
                t.result("init").get("protocolVersion").getAsString());
        assertTrue(t.result("ping").isEmpty());
        boolean modern = t.result("init").get("protocolVersion").getAsString().compareTo("2025-06-18") >= 0;
        assertEquals(modern, t.result("list").getAsJsonArray("tools").get(0).getAsJsonObject().has("outputSchema"));
        assertEquals(modern, t.result("status").has("structuredContent"));
        assertFalse(t.data("status").get("open").getAsBoolean());
    }

    @Test
    void validatesMissingWrongTypeUnknownPropertiesAndEnumBeforeExecution() throws Exception {
        Transcript t = run(directory, initialize(),
                tool(1, "open_archive", Map.of()), tool(2, "open_archive", Map.of("path", 123)),
                tool(3, "get_project_tree", Map.of("unexpected", true)),
                tool(4, "search_symbol", Map.of("namePattern", "ff", "type", "unknown")),
                request(5, "ping", Map.of()));
        for (int id = 1; id <= 4; id++) assertTrue(t.failure(id).contains("input validation failed"));
        assertTrue(t.result(5).isEmpty());
    }

    private static Set<String> strings(JsonArray array) {
        Set<String> values = new HashSet<>();
        for (JsonElement value : array) values.add(value.getAsString());
        return values;
    }

    private static Set<String> entries(String text) {
        Set<String> values = new HashSet<>();
        for (JsonElement item : JsonParser.parseString(text).getAsJsonObject().getAsJsonObject("data").getAsJsonArray("items"))
            values.add(item.getAsJsonObject().get("className").getAsString());
        return values;
    }
}
