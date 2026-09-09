package jmp0.abc.analysis.execution;
import jmp0.abc.analysis.AnalysisException;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

/** Cooperative cancellation; a finished request may still own the engine. */
public final class CancellationToken {
    private static final ThreadLocal<CancellationToken> CURRENT = new ThreadLocal<>();
    private final AtomicReference<String> reason = new AtomicReference<>();
    private volatile long deadline = Long.MAX_VALUE;
    public void start(long timeoutMillis) {
        if (deadline == Long.MAX_VALUE) deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
    }
    public void cancel() { reason.compareAndSet(null, "CANCELLED"); }
    public String reason() {
        if (System.nanoTime() >= deadline) reason.compareAndSet(null, "TIMEOUT");
        return reason.get();
    }
    public void check() {
        String code = reason();
        if (code != null) throw new AnalysisException(code, code.equals("TIMEOUT") ? "Analysis time budget exceeded." : "Analysis request cancelled.");
    }
    public static CancellationToken current() { return CURRENT.get(); }
    public static void checkpoint() { if (CURRENT.get() != null) CURRENT.get().check(); }
    public <T> T call(Callable<T> operation) throws Exception {
        CancellationToken previous = CURRENT.get();
        CURRENT.set(this);
        try { check(); T result = operation.call(); check(); return result; }
        finally { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
    }
}
