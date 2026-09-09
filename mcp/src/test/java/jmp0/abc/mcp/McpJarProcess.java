package jmp0.abc.mcp;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStream;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the packaged application, with independent readers to avoid pipe deadlocks. */
final class McpJarProcess {
    private static final Gson JSON = new Gson();

    static String request(Object id, String method, Map<String, ?> params) {
        return JSON.toJson(Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
    }

    static String initialize() {
        return request("init", "initialize", Map.of(
                "protocolVersion", "2025-11-25", "capabilities", Map.of(),
                "clientInfo", Map.of("name", "jar-regression", "version", "1")));
    }

    static String tool(Object id, String name, Map<String, ?> arguments) {
        return request(id, "tools/call", Map.of("name", name, "arguments", arguments));
    }

    static Transcript run(Path directory, String... requests) throws Exception {
        return run(directory, List.of(), requests);
    }
    static Transcript run(Path directory, List<String> javaOptions, String... requests) throws Exception {
        return runWithEnvironment(directory, javaOptions, Map.of(), requests);
    }
    static Transcript runWithEnvironment(Path directory, List<String> javaOptions, Map<String, String> environment, String... requests) throws Exception {
        ProcessBuilder builder = command(directory, javaOptions);
        builder.environment().putAll(environment);
        return runBuilder(builder, requests);
    }
    static Transcript runBuilder(ProcessBuilder builder, String... requests) throws Exception {
        Process process = builder.start();
        ExecutorService readers = Executors.newFixedThreadPool(2);
        try {
            BlockingQueue<String> received = new LinkedBlockingQueue<>();
            Future<String> stdout = readers.submit(() -> {
                StringBuilder all = new StringBuilder();
                try (BufferedReader output = new BufferedReader(new InputStreamReader(process.getInputStream(),
                        StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)))) {
                    String line;
                    while ((line = output.readLine()) != null) {
                        all.append(line).append('\n');
                        received.add(line);
                    }
                }
                return all.toString();
            });
            Future<String> stderr = readers.submit(() -> readUtf8(process.getErrorStream()));
            try (OutputStreamWriter input = new OutputStreamWriter(
                    process.getOutputStream(), StandardCharsets.UTF_8)) {
                for (String request : requests) {
                    input.write(request);
                    input.write('\n');
                    input.flush();
                    JsonObject message = null;
                    try { message = JsonParser.parseString(request).getAsJsonObject(); }
                    catch (RuntimeException ignored) { /* Malformed input tests expect SDK disconnection. */ }
                    if (message != null && message.has("id")) {
                        assertNotNull(received.poll(10, TimeUnit.SECONDS), "No response while stdin is open: " + request);
                        if (message.has("method") && message.get("method").getAsString().equals("initialize")) {
                            input.write("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}\n");
                            input.flush();
                        }
                    }
                }
            }
            assertTrue(process.waitFor(15, TimeUnit.SECONDS), "MCP process did not exit after stdin EOF");
            String output = stdout.get(3, TimeUnit.SECONDS);
            String diagnostics = stderr.get(3, TimeUnit.SECONDS);
            assertEquals(0, process.exitValue(), () -> "MCP failed:\n" + diagnostics);

            List<JsonObject> messages = new ArrayList<>();
            for (String line : output.lines().toList()) {
                assertFalse(line.isBlank(), "Blank diagnostic line leaked into protocol stdout");
                JsonElement parsed = assertDoesNotThrow(() -> JsonParser.parseString(line),
                        () -> "Non-JSON stdout: " + line);
                assertTrue(parsed.isJsonObject(), () -> "Non-object stdout: " + line);
                JsonObject message = parsed.getAsJsonObject();
                assertEquals("2.0", message.get("jsonrpc").getAsString());
                assertTrue(message.has("id"), () -> "Response missing id: " + line);
                assertTrue(message.has("result") ^ message.has("error"),
                        () -> "Expected exactly one of result/error: " + line);
                if (message.has("error")) {
                    JsonObject error = message.getAsJsonObject("error");
                    assertTrue(error.get("code").getAsJsonPrimitive().isNumber());
                    assertTrue(error.get("message").getAsJsonPrimitive().isString());
                }
                messages.add(message);
            }
            return new Transcript(List.copyOf(messages), diagnostics);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(3, TimeUnit.SECONDS);
            }
            readers.shutdownNow();
            assertTrue(readers.awaitTermination(3, TimeUnit.SECONDS), "Pipe readers did not terminate");
        }
    }

    static void assertHandshakeBeforeEof(Path directory) throws Exception {
        Process process = command(directory)
                .redirectError(directory.resolve("live-handshake.stderr").toFile()).start();
        ExecutorService reader = Executors.newSingleThreadExecutor();
        try {
            BufferedReader output = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), StandardCharsets.UTF_8));
            Future<String> response = reader.submit(output::readLine);
            // Keep stdin open while waiting: buffered output must not require EOF to flush.
            try (OutputStreamWriter input = new OutputStreamWriter(
                    process.getOutputStream(), StandardCharsets.UTF_8)) {
                input.write(initialize() + "\n");
                input.flush();
                String line = response.get(5, TimeUnit.SECONDS);
                assertNotNull(line, "Process exited without responding to initialize");
                JsonObject message = JsonParser.parseString(line).getAsJsonObject();
                assertEquals("init", message.get("id").getAsString());
                assertTrue(message.has("result"));
                assertTrue(process.isAlive(), "Server should keep serving while stdin is open");
            }
            assertTrue(process.waitFor(5, TimeUnit.SECONDS), "MCP process did not exit after EOF");
            assertEquals(0, process.exitValue());
            assertNull(output.readLine(), "Unexpected extra response after EOF");
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(3, TimeUnit.SECONDS);
            }
            reader.shutdownNow();
            assertTrue(reader.awaitTermination(3, TimeUnit.SECONDS), "Handshake reader did not terminate");
        }
    }

    static ProcessBuilder command(Path directory) {
        return command(directory, List.of());
    }
    private static ProcessBuilder command(Path directory, List<String> javaOptions) {
        // Force a non-UTF-8 default: the protocol must choose UTF-8 explicitly.
        var args = new ArrayList<>(List.of(System.getProperty("mcp.test.java"),
                "-Dfile.encoding=US-ASCII", "-Dstdout.encoding=US-ASCII",
                "-jar", System.getProperty("mcp.test.jar")));
        args.addAll(1, javaOptions);
        return new ProcessBuilder(args).directory(directory.toFile());
    }

    private static String readUtf8(InputStream stream) throws Exception {
        try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT))) {
            StringBuilder text = new StringBuilder();
            char[] buffer = new char[4096];
            int count;
            while ((count = reader.read(buffer)) != -1) text.append(buffer, 0, count);
            return text.toString();
        }
    }

    record Transcript(List<JsonObject> messages, String stderr) {
        JsonObject response(Object id) {
            JsonElement expected = JSON.toJsonTree(id);
            List<JsonObject> matches = messages.stream()
                    .filter(message -> expected.equals(message.get("id"))).toList();
            assertEquals(1, matches.size(), () -> "Expected one response for " + expected + ": " + messages);
            return matches.get(0);
        }

        JsonObject result(Object id) {
            JsonObject response = response(id);
            assertFalse(response.has("error"), response::toString);
            return response.getAsJsonObject("result");
        }

        String success(Object id) {
            JsonObject result = result(id);
            assertFalse(result.has("isError") && result.get("isError").getAsBoolean(), result::toString);
            return text(result);
        }

        String failure(Object id) {
            JsonObject result = result(id);
            assertTrue(result.has("isError") && result.get("isError").getAsBoolean(), result::toString);
            return text(result);
        }

        JsonObject data(Object id) {
            return JsonParser.parseString(success(id)).getAsJsonObject().getAsJsonObject("data");
        }

        private String text(JsonObject result) {
            assertFalse(result.getAsJsonArray("content").isEmpty());
            JsonObject content = result.getAsJsonArray("content").get(0).getAsJsonObject();
            assertEquals("text", content.get("type").getAsString());
            String text = content.get("text").getAsString();
            if (result.has("structuredContent")) assertEquals(JsonParser.parseString(text), result.get("structuredContent"));
            return text;
        }
    }
}
