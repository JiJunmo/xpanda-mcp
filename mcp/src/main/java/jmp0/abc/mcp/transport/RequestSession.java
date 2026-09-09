package jmp0.abc.mcp.transport;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.*;
import jmp0.abc.analysis.execution.CancellationToken;
import reactor.core.publisher.Mono;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Decorates SDK-parsed messages with cancellation context; does not parse or frame JSON. */
final class RequestSession extends McpServerSession {
    static final String TOKEN = "xpanda.cancellation";
    private final McpServerSession delegate;
    private final Map<String, CancellationToken> requests = new ConcurrentHashMap<>();
    RequestSession(McpServerSession delegate, McpServerTransport transport) {
        super(delegate.getId(), Duration.ofSeconds(30), transport, null, Map.of(), Map.of());
        this.delegate = delegate;
    }
    private static String key(Object id) {
        return id instanceof Number ? "number:" + new java.math.BigDecimal(id.toString()).stripTrailingZeros().toPlainString() : "string:" + id;
    }
    @Override public Mono<Void> handle(McpSchema.JSONRPCMessage message) {
        if (message instanceof McpSchema.JSONRPCNotification notification && notification.method().equals("notifications/cancelled")) {
            if (notification.params() instanceof Map<?, ?> params && params.get("requestId") != null) {
                CancellationToken token = requests.get(key(params.get("requestId")));
                if (token != null) token.cancel();
            }
            return Mono.empty();
        }
        if (message instanceof McpSchema.JSONRPCRequest request && request.method().equals("tools/call")) {
            CancellationToken token = new CancellationToken();
            String id = key(request.id());
            // A reused in-flight ID must not overwrite another request's cancellation handle.
            requests.putIfAbsent(id, token);
            return delegate.handle(message).contextWrite(context -> context.put(McpTransportContext.KEY,
                    McpTransportContext.create(Map.of(TOKEN, token))))
                    .doFinally(signal -> requests.remove(id, token));
        }
        return delegate.handle(message);
    }
    private void cancelAll() { requests.values().forEach(CancellationToken::cancel); requests.clear(); }
    @Override public void close() { cancelAll(); delegate.close(); }
    @Override public Mono<Void> closeGracefully() { cancelAll(); return delegate.closeGracefully(); }
    @Override public Mono<Void> sendNotification(String method, Object params) { return delegate.sendNotification(method, params); }
}
