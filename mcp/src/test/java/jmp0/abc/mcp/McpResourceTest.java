package jmp0.abc.mcp;
import com.google.gson.*;
import jmp0.abc.analysis.execution.*;
import jmp0.abc.analysis.model.*;
import jmp0.abc.analysis.paging.CursorPager;
import jmp0.abc.mcp.mapping.*;
import jmp0.abc.mcp.tools.ToolDefinition;
import jmp0.abc.mcp.transport.StdioLifecycle;
import org.junit.jupiter.api.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import static jmp0.abc.mcp.McpJarProcess.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class McpResourceTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory;
    @Test void sourceBudgetMaintainsExactLineContinuation() throws Exception {
        try (var service = new jmp0.abc.analysis.AnalysisService()) {
            service.openArchive(jmp0.abc.analysis.fixtures.AnalysisFixtures.abc(directory).toString());
            String expected = service.getClassSource("L_GLOBAL;").text();
            var definition = jmp0.abc.mcp.tools.SourceTools.definitions(service).stream()
                    .filter(tool -> tool.tool().name().equals("get_class_source")).findFirst().orElseThrow();
            List<String> lines = new ArrayList<>();
            Integer start = 1;
            do {
                var result = ResponseBudget.call(definition, Map.of("className", "L_GLOBAL;", "startLine", start), 4096);
                var data = JsonParser.parseString(((io.modelcontextprotocol.spec.McpSchema.TextContent) result.content().get(0)).text())
                        .getAsJsonObject().getAsJsonObject("data");
                data.getAsJsonArray("lines").forEach(line -> lines.add(line.getAsString()));
                start = data.get("nextStartLine").isJsonNull() ? null : data.get("nextStartLine").getAsInt();
            } while (start != null);
            assertEquals(expected.replace("\r\n", "\n"), String.join("\n", lines));
            assertTrue(service.status().cache().hits() > 0);
        }
    }
    @Test void cancellationBusyAndStatusWorkWhilePhysicalEngineIsStillRunning() throws Exception {
        var limits = new AnalysisLimits(1, 5000, 0);
        var executor = new AnalysisExecutor(limits);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var blocked = ToolDefinition.of("blocked", "Controlled engine task", Map.of(), List.of(), String.class,
                args -> executor.execute(() -> {
                    entered.countDown(); release.await();
                    return AnalysisResult.success(null, "done");
                }));
        var status = ToolDefinition.of("get_project_status", "Nonblocking state", Map.of(), List.of(), AnalysisExecutor.State.class,
                args -> AnalysisResult.success(null, executor.state()));
        try (var wire = new Wire(List.of(blocked, status), limits)) {
            wire.send(initialize()); wire.read();
            wire.send("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            wire.send(tool("running", "blocked", Map.of()));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            wire.send(tool("queued", "blocked", Map.of()));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (executor.state().queued() != 1 && System.nanoTime() < deadline) Thread.sleep(5);
            assertEquals(1, executor.state().queued());
            wire.send(tool("overflow", "blocked", Map.of()));
            var busy = wire.read();
            assertEquals("overflow", busy.get("id").getAsString());
            assertTrue(busy.toString().contains("BUSY"));
            wire.send("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":\"running\"}}");
            var cancelled = wire.read();
            assertEquals("running", cancelled.get("id").getAsString());
            assertTrue(cancelled.toString().contains("CANCELLED"));
            wire.send(tool("status", "get_project_status", Map.of()));
            var state = wire.read().getAsJsonObject("result").getAsJsonObject("structuredContent").getAsJsonObject("data");
            assertTrue(state.get("running").getAsBoolean());
            assertTrue(state.get("stopping").getAsBoolean());
            wire.send(request("ping", "ping", Map.of()));
            assertEquals("ping", wire.read().get("id").getAsString());
            release.countDown();
            assertEquals("queued", wire.read().get("id").getAsString());
        } finally { release.countDown(); executor.close(); }
    }

    @Test void shrinkingPagesPreservesAllItemsAndContinuation() throws Exception {
        List<String> expected = IntStream.range(0, 80).mapToObj(i -> i + "中文🧪".repeat(50)).toList();
        var pager = new CursorPager();
        var definition = ToolDefinition.of("pages", "Large Unicode pages", ToolDefinition.paged(Map.of()), List.of(),
                OutputSchemas.page(String.class), args -> AnalysisResult.success("project", pager.page("project", List.of("query"), expected,
                        new PageRequest(((Number) args.getOrDefault("limit", 50)).intValue(), (String) args.get("cursor")))));
        List<String> actual = new ArrayList<>();
        String cursor = null;
        do {
            Map<String, Object> args = new HashMap<>();
            if (cursor != null) args.put("cursor", cursor);
            var result = ResponseBudget.call(definition, args, 4096);
            String serialized = io.modelcontextprotocol.json.McpJsonDefaults.getMapper().writeValueAsString(result);
            assertTrue(serialized.getBytes(StandardCharsets.UTF_8).length <= 4096 - 512);
            var data = JsonParser.parseString(((io.modelcontextprotocol.spec.McpSchema.TextContent) result.content().get(0)).text())
                    .getAsJsonObject().getAsJsonObject("data");
            assertTrue(data.get("returnedCount").getAsInt() < 50);
            data.getAsJsonArray("items").forEach(item -> actual.add(item.getAsString()));
            cursor = data.get("nextCursor").isJsonNull() ? null : data.get("nextCursor").getAsString();
        } while (cursor != null);
        assertEquals(expected, actual);
        var huge = ToolDefinition.of("huge", "One oversized value", Map.of(), List.of(), String.class,
                args -> AnalysisResult.success(null, "x".repeat(10000)));
        assertEquals("RESPONSE_TOO_LARGE", assertThrows(jmp0.abc.analysis.AnalysisException.class,
                () -> ResponseBudget.call(huge, Map.of(), 4096)).diagnostic().code());
        var boundedError = ResponseBudget.bound(ToolErrorMapper.failure(new jmp0.abc.analysis.AnalysisException("BAD", "x".repeat(10000))), 4096);
        assertTrue(boundedError.isError());
        assertTrue(boundedError.toString().contains("RESPONSE_TOO_LARGE"));
    }

    private static final class Wire implements AutoCloseable {
        private final PipedOutputStream client = new PipedOutputStream();
        private final PipedInputStream serverInput = new PipedInputStream(client, 65536);
        private final PipedOutputStream serverOutput = new PipedOutputStream();
        private final PipedInputStream clientInput = new PipedInputStream(serverOutput, 65536);
        private final Writer writer = new OutputStreamWriter(client, StandardCharsets.UTF_8);
        private final BufferedReader reader = new BufferedReader(new InputStreamReader(clientInput, StandardCharsets.UTF_8));
        private final ExecutorService reads = Executors.newSingleThreadExecutor();
        private final McpServerFactory.RunningServer server;
        Wire(List<ToolDefinition> tools, AnalysisLimits limits) throws IOException {
            server = McpServerFactory.start(new StdioLifecycle(serverInput, serverOutput), tools, limits);
        }
        void send(String request) throws IOException { writer.write(request + "\n"); writer.flush(); }
        JsonObject read() throws Exception {
            String line = reads.submit(reader::readLine).get(3, TimeUnit.SECONDS);
            assertNotNull(line); return JsonParser.parseString(line).getAsJsonObject();
        }
        @Override public void close() throws Exception {
            writer.close(); server.close(); reader.close(); serverInput.close(); serverOutput.close(); reads.shutdownNow();
        }
    }
}
