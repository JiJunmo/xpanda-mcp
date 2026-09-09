package jmp0.abc.mcp;

import io.modelcontextprotocol.server.McpAsyncServer;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.spec.McpSchema;
import jmp0.abc.analysis.AnalysisService;
import jmp0.abc.mcp.mapping.ToolErrorMapper;
import jmp0.abc.mcp.tools.*;
import jmp0.abc.mcp.transport.StdioLifecycle;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

public final class McpServerFactory {
    private McpServerFactory() { }
    public static RunningServer start(StdioLifecycle transport, AnalysisService analysis) {
        return start(transport, definitions(analysis), analysis.limits());
    }
    // Enables transport concurrency tests with a deterministic blocking tool.
    static RunningServer start(StdioLifecycle transport, List<ToolDefinition> tools) {
        return start(transport, tools, jmp0.abc.analysis.execution.AnalysisLimits.defaults());
    }
    static RunningServer start(StdioLifecycle transport, List<ToolDefinition> tools, jmp0.abc.analysis.execution.AnalysisLimits limits) {
        int capacity = limits.queueCapacity() + 1;
        Scheduler queries = Schedulers.newBoundedElastic(capacity, 1, "mcp-tools");
        var admission = new java.util.concurrent.Semaphore(capacity);
        int responseBytes = Integer.getInteger("xpanda.mcp.maxResponseBytes", 65536);
        if (responseBytes < 4096) throw new IllegalArgumentException("Response budget must be at least 4096 bytes");
        try {
            var builder = McpServer.async(transport).serverInfo("xpanda-mcp", "1.0.0")
                    .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build()).validateToolInputs(false);
            var names = new HashSet<String>();
            for (ToolDefinition definition : tools) {
                if (!names.add(definition.tool().name())) throw new IllegalArgumentException("Duplicate tool: " + definition.tool().name());
                builder.toolCall(definition.tool(), (exchange, request) -> Mono.deferContextual(context -> {
                    boolean status = definition.tool().name().equals("get_project_status");
                    if (!status && !admission.tryAcquire())
                        return Mono.just(ToolErrorMapper.failure(new jmp0.abc.analysis.AnalysisException("BUSY", "MCP analysis admission is full.")));
                    var transportContext = context.getOrDefault(io.modelcontextprotocol.common.McpTransportContext.KEY,
                            io.modelcontextprotocol.common.McpTransportContext.EMPTY);
                    var token = (jmp0.abc.analysis.execution.CancellationToken) transportContext.get("xpanda.cancellation");
                    if (token == null) token = new jmp0.abc.analysis.execution.CancellationToken();
                    token.start(limits.timeoutMillis());
                    var requestToken = token;
                    Mono<McpSchema.CallToolResult> operation = Mono.fromCallable(() -> requestToken.call(() -> {
                            // Use SDK validation here so validation failures share the structured result contract.
                            var arguments = request.arguments() == null ? java.util.Map.<String, Object>of() : request.arguments();
                            var invalid = io.modelcontextprotocol.util.ToolInputValidator.validate(definition.tool(), arguments, true,
                                    io.modelcontextprotocol.json.McpJsonDefaults.getSchemaValidator());
                            return invalid == null ? jmp0.abc.mcp.mapping.ResponseBudget.call(definition, arguments, responseBytes)
                                    : ToolErrorMapper.invalid(invalid);
                        }));
                    if (!status) operation = operation.subscribeOn(queries);
                    return operation.doFinally(signal -> { if (!status) admission.release(); });
                }).onErrorResume(Exception.class, error -> Mono.just(ToolErrorMapper.failure(error)))
                        .map(result -> jmp0.abc.mcp.mapping.ResponseBudget.bound(result, responseBytes)));
            }
            return new RunningServer(builder.build(), queries, transport);
        } catch (RuntimeException e) {
            queries.dispose();
            throw e;
        }
    }
    public static List<ToolDefinition> definitions(AnalysisService analysis) {
        List<ToolDefinition> definitions = new ArrayList<>();
        definitions.addAll(ProjectTools.definitions(analysis));
        definitions.addAll(SourceTools.definitions(analysis));
        definitions.addAll(SearchTools.definitions(analysis));
        definitions.addAll(XrefTools.definitions(analysis));
        return List.copyOf(definitions);
    }
    public record RunningServer(McpAsyncServer server, Scheduler queries, StdioLifecycle transport) implements AutoCloseable {
        public void awaitDisconnect() throws InterruptedException { transport.awaitDisconnect(); }
        @Override public void close() {
            try { server.closeGracefully().block(Duration.ofSeconds(5)); }
            finally { queries.dispose(); }
        }
    }
}
