package jmp0.abc.mcp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import jmp0.abc.mcp.tools.ToolDefinition;
import jmp0.abc.mcp.transport.StdioLifecycle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static jmp0.abc.mcp.McpJarProcess.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class McpConcurrencyTest {
    @Test
    void protocolRemainsResponsiveWhileToolIsBlockedAndDisconnectIsObservable() throws Exception {
        var clientOutput = new PipedOutputStream();
        var serverInput = new PipedInputStream(clientOutput, 65536);
        var serverOutput = new PipedOutputStream();
        var clientInput = new PipedInputStream(serverOutput, 65536);
        var reads = Executors.newSingleThreadExecutor();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var tool = ToolDefinition.of("blocked", "Deterministic test operation", Map.of(), List.of(), String.class, args -> {
            entered.countDown();
            try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
            catch (InterruptedException e) { throw new IllegalStateException(e); }
            return jmp0.abc.analysis.model.AnalysisResult.success(null, "done");
        });
        var transport = new StdioLifecycle(serverInput, serverOutput);
        try (var server = McpServerFactory.start(transport, List.of(tool));
             var input = new OutputStreamWriter(clientOutput, StandardCharsets.UTF_8);
             var output = new BufferedReader(new InputStreamReader(clientInput, StandardCharsets.UTF_8))) {
            send(input, initialize());
            assertEquals("init", response(reads.submit(output::readLine).get(5, TimeUnit.SECONDS)).get("id").getAsString());
            send(input, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            send(input, tool("slow", "blocked", Map.of()));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            send(input, request("ping", "ping", Map.of()));
            JsonObject ping = response(reads.submit(output::readLine).get(5, TimeUnit.SECONDS));
            assertEquals("ping", ping.get("id").getAsString());
            assertTrue(ping.getAsJsonObject("result").isEmpty());
            send(input, request("list", "tools/list", Map.of()));
            assertEquals("list", response(reads.submit(output::readLine).get(5, TimeUnit.SECONDS)).get("id").getAsString());
            // Cancellation delivery must not break the session; engine cancellation is step five.
            send(input, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":\"slow\"}}");
            release.countDown();
            assertEquals("slow", response(reads.submit(output::readLine).get(5, TimeUnit.SECONDS)).get("id").getAsString());
            input.close();
            reads.submit(() -> { server.awaitDisconnect(); return null; }).get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            clientOutput.close();
            serverInput.close();
            serverOutput.close();
            clientInput.close();
            reads.shutdownNow();
        }
    }
    private static void send(Writer input, String message) throws IOException { input.write(message + "\n"); input.flush(); }
    private static JsonObject response(String line) {
        assertNotNull(line);
        return JsonParser.parseString(line).getAsJsonObject();
    }
}
