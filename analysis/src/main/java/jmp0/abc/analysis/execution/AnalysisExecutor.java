package jmp0.abc.analysis.execution;

import jmp0.abc.analysis.AnalysisException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded admission and one physical worker, even after a waiting request times out. */
public final class AnalysisExecutor implements AutoCloseable {
    private final ThreadPoolExecutor worker;
    private final AnalysisLimits limits;
    private final AtomicLong accepted = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private volatile Task<?> active;
    private volatile boolean closed;
    private final CompletableFuture<Void> cleanupDone = new CompletableFuture<>();
    private volatile Runnable cleanup = () -> { };
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "xpanda-deadlines"); thread.setDaemon(true); return thread;
    });
    public AnalysisExecutor() { this(AnalysisLimits.defaults()); }
    public AnalysisExecutor(AnalysisLimits limits) {
        this.limits = limits;
        worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(limits.queueCapacity()),
                runnable -> { Thread thread = new Thread(runnable, "xpanda-analysis"); thread.setDaemon(true); return thread; }) {
            @Override protected void terminated() {
                Thread.interrupted(); // shutdown interrupts an idle worker; cleanup owns its own lifetime.
                deadlines.shutdown();
                try { cleanup.run(); cleanupDone.complete(null); }
                catch (Throwable error) { cleanupDone.completeExceptionally(error); }
            }
        };
        deadlines.scheduleWithFixedDelay(() -> {
            Task<?> running = active;
            if (running != null) running.expire();
            for (Runnable queued : worker.getQueue()) {
                Task<?> task = (Task<?>) queued;
                if (task.expire()) worker.remove(task);
            }
        }, 20, 20, TimeUnit.MILLISECONDS);
    }
    public record State(boolean running, boolean stopping, int queued, int queueCapacity, long timeoutMillis,
                        long accepted, long rejected) { }
    public State state() {
        Task<?> task = active;
        return new State(task != null, task != null && task.token.reason() != null, worker.getQueue().size(),
                limits.queueCapacity(), limits.timeoutMillis(), accepted.get(), rejected.get());
    }
    public <T> T execute(Callable<T> operation) {
        Task<T> task = enqueue(operation);
        try {
            while (true) {
                task.token.check();
                try { return task.result.get(20, TimeUnit.MILLISECONDS); }
                catch (TimeoutException ignored) { }
            }
        } catch (InterruptedException error) {
            task.token.cancel();
            Thread.currentThread().interrupt();
            throw new AnalysisException("WAIT_INTERRUPTED", "Interrupted while waiting; analysis is stopping cooperatively.", error);
        } catch (ExecutionException error) { throw propagate(error.getCause()); }
        finally { if (task.token.reason() != null) worker.remove(task); }
    }
    public synchronized <T> Future<T> submit(Callable<T> operation) { return enqueue(operation).result; }
    private synchronized <T> Task<T> enqueue(Callable<T> operation) {
        if (closed) throw new AnalysisException("SERVICE_CLOSED", "Analysis service is closed.");
        CancellationToken token = CancellationToken.current();
        if (token == null) token = new CancellationToken();
        token.start(limits.timeoutMillis());
        token.check();
        Task<T> task = new Task<>(operation, token);
        try { worker.execute(task); accepted.incrementAndGet(); }
        catch (RejectedExecutionException error) {
            rejected.incrementAndGet();
            throw new AnalysisException("BUSY", "Analysis queue is full; retry after current work finishes.");
        }
        return task;
    }
    private final class Task<T> implements Runnable {
        final Callable<T> operation;
        final CancellationToken token;
        final CompletableFuture<T> result = new CompletableFuture<>() {
            @Override public boolean cancel(boolean interrupt) {
                if (isDone()) return false;
                token.cancel();
                return super.cancel(false);
            }
        };
        Task(Callable<T> operation, CancellationToken token) { this.operation = operation; this.token = token; }
        boolean expire() {
            try { token.check(); return false; }
            catch (AnalysisException error) { result.completeExceptionally(error); return true; }
        }
        @Override public void run() {
            active = this;
            try { result.complete(token.call(operation)); }
            catch (Throwable error) { result.completeExceptionally(error); }
            finally { active = null; }
        }
    }
    /** Drain accepted work; cleanup never races a worker that has not actually stopped. */
    public void close(Runnable cleanup) {
        synchronized (this) {
            if (!closed) { closed = true; this.cleanup = cleanup; worker.shutdown(); }
        }
        boolean interrupted = false;
        try {
            while (true) {
                try { cleanupDone.get(); return; }
                catch (InterruptedException error) { interrupted = true; }
                catch (ExecutionException error) { throw propagate(error.getCause()); }
            }
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
    @Override public void close() { close(() -> { }); }
    private static RuntimeException propagate(Throwable cause) {
        if (cause instanceof RuntimeException error) return error;
        if (cause instanceof Error error) throw error;
        return new AnalysisException("ANALYSIS_FAILED", cause.getMessage(), cause);
    }
}
