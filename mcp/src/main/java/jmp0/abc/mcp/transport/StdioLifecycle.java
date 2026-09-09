package jmp0.abc.mcp.transport;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.*;
import reactor.core.publisher.Mono;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/** Adds a disconnect signal. Framing, parsing and session routing remain in the SDK. */
public final class StdioLifecycle implements McpServerTransportProvider {
    private final StdioServerTransportProvider delegate;
    private final CountDownLatch disconnected = new CountDownLatch(1);
    private volatile boolean structuredOutputs = true;
    public StdioLifecycle(InputStream input, OutputStream output) {
        delegate = new StdioServerTransportProvider(McpJsonDefaults.getMapper(), input, output);
    }
    @Override public void setSessionFactory(McpServerSession.Factory factory) {
        delegate.setSessionFactory(transport -> {
            McpServerTransport wrapped = new McpServerTransport() {
            @Override public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message) {
                if (message instanceof McpSchema.JSONRPCResponse response) {
                    if (response.result() instanceof McpSchema.InitializeResult initialized)
                        structuredOutputs = initialized.protocolVersion().compareTo("2025-06-18") >= 0;
                    if (!structuredOutputs && response.result() != null) {
                        var result = McpJsonDefaults.getMapper().convertValue(response.result(), new TypeRef<java.util.Map<String, Object>>() { });
                        result.remove("structuredContent");
                        if (result.get("tools") instanceof java.util.List<?> tools)
                            for (Object tool : tools) if (tool instanceof java.util.Map<?, ?> definition) definition.remove("outputSchema");
                        return transport.sendMessage(McpSchema.JSONRPCResponse.result(response.id(), result));
                    }
                }
                return transport.sendMessage(message);
            }
            @Override public <T> T unmarshalFrom(Object data, TypeRef<T> type) { return transport.unmarshalFrom(data, type); }
            @Override public List<String> protocolVersions() { return transport.protocolVersions(); }
            @Override public Mono<Void> closeGracefully() {
                return transport.closeGracefully().doFinally(signal -> disconnected.countDown());
            }
            @Override public void close() {
                try { transport.close(); }
                finally { disconnected.countDown(); }
            }
            };
            return new RequestSession(factory.create(wrapped), wrapped);
        });
    }
    public void awaitDisconnect() throws InterruptedException { disconnected.await(); }
    @Override public List<String> protocolVersions() { return delegate.protocolVersions(); }
    @Override public Mono<Void> notifyClients(String method, Object params) { return delegate.notifyClients(method, params); }
    @Override public Mono<Void> notifyClient(String sessionId, String method, Object params) {
        return delegate.notifyClient(sessionId, method, params);
    }
    @Override public Mono<Void> closeGracefully() { return delegate.closeGracefully(); }
}
