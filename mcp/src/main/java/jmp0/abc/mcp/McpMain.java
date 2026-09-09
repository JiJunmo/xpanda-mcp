package jmp0.abc.mcp;

import jmp0.abc.analysis.AnalysisService;
import jmp0.abc.mcp.transport.StdioLifecycle;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

public final class McpMain {
    private McpMain() { }
    public static void main(String[] args) throws InterruptedException {
        System.setErr(new PrintStream(System.err, true, StandardCharsets.UTF_8));
        System.setProperty("org.slf4j.simpleLogger.logFile", "System.err");
        try (AnalysisService analysis = new AnalysisService();
             McpServerFactory.RunningServer server = McpServerFactory.start(new StdioLifecycle(System.in, System.out), analysis)) {
            server.awaitDisconnect();
        }
    }
}
