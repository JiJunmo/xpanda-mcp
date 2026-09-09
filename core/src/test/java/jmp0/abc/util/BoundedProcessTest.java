package jmp0.abc.util;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class BoundedProcessTest {
    @TempDir Path directory;
    public static class Child {
        public static void main(String[] args) throws Exception {
            Files.writeString(Path.of(args[0]), Long.toString(ProcessHandle.current().pid()));
            if (args[1].equals("wait")) Thread.sleep(60_000);
            else System.out.print("x".repeat(131072));
        }
    }
    private ProcessBuilder command(Path pid, String mode) {
        return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), Child.class.getName(), pid.toString(), mode);
    }
    @Test void timeoutReapsChild() throws Exception {
        Path pid = directory.resolve("pid");
        assertThrows(java.io.IOException.class, () -> BoundedProcess.run(command(pid, "wait"), Duration.ofMillis(500)));
        assertFalse(ProcessHandle.of(Long.parseLong(Files.readString(pid))).map(ProcessHandle::isAlive).orElse(false));
    }
    @Test void interruptionReapsChildAndLargeOutputDoesNotBlock() throws Exception {
        Path pid = directory.resolve("pid");
        var executor = Executors.newSingleThreadExecutor();
        var entered = new CountDownLatch(1);
        try {
            var future = executor.submit(() -> {
                entered.countDown();
                assertThrows(InterruptedException.class, () -> BoundedProcess.run(command(pid, "wait"), Duration.ofSeconds(5)));
            });
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!Files.exists(pid) && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue(Files.exists(pid));
            executor.shutdownNow();
            future.get(2, TimeUnit.SECONDS);
            assertFalse(ProcessHandle.of(Long.parseLong(Files.readString(pid))).map(ProcessHandle::isAlive).orElse(false));
            assertEquals(0, BoundedProcess.run(command(directory.resolve("output-pid"), "output"), Duration.ofSeconds(3)));
        } finally { executor.shutdownNow(); }
    }
}
