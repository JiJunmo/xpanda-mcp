package jmp0.abc.util;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** Owns one child, drains output with bounded buffers and always terminates it on timeout/interruption. */
public final class BoundedProcess {
    private BoundedProcess() { }
    public static int run(ProcessBuilder builder, Duration timeout) throws IOException, InterruptedException {
        if (timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("Positive timeout required");
        Process child = builder.redirectErrorStream(true).start();
        child.getOutputStream().close();
        Thread drain = new Thread(() -> {
            try (var input = new java.io.InputStreamReader(child.getInputStream(), java.nio.charset.StandardCharsets.UTF_8)) {
                char[] buffer = new char[4096];
                int count, remaining = 16384;
                while ((count = input.read(buffer)) != -1) {
                    int emit = Math.min(count, remaining);
                    if (emit > 0) System.err.print(new String(buffer, 0, emit));
                    remaining -= emit;
                }
            } catch (IOException ignored) { }
        }, "xpanda-child-output");
        drain.setDaemon(true);
        drain.start();
        try {
            if (!child.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) throw new IOException("Child process time budget exceeded");
            return child.exitValue();
        } finally {
            if (child.isAlive()) {
                child.descendants().forEach(ProcessHandle::destroyForcibly);
                child.destroyForcibly();
            }
            // Preserve cancellation while still making a bounded attempt to reap the child.
            boolean interrupted = Thread.interrupted();
            try { child.waitFor(1, TimeUnit.SECONDS); drain.join(1000); }
            catch (InterruptedException error) { interrupted = true; }
            finally {
                child.getInputStream().close();
                child.getErrorStream().close();
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }
}
