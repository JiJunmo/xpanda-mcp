package jmp0.abc.mcp.tools;
import jmp0.abc.analysis.AnalysisService;
import jmp0.abc.analysis.model.*;
import java.util.*;
import static jmp0.abc.mcp.tools.ToolDefinition.*;
import static jmp0.abc.analysis.model.AnalysisQuery.Operation.*;
public final class SourceTools {
    private SourceTools() { }
    public static List<ToolDefinition> definitions(AnalysisService service) {
        return List.of(
            query(service, "get_class_source", "Read FakeCode pseudo source by line; nextStartLine continues the result.",
                lines(classProperties()), List.of("className"), SourcePage.class, CLASS_SOURCE, "className", null, null),
            query(service, "get_method_source", "Read a method's FakeCode pseudo source by line.",
                lines(methodProperties()), List.of("className", "methodName"), SourcePage.class, METHOD_SOURCE, "className", "methodName", null),
            query(service, "get_bytecode", "Read Ark disassembly by line; offsets and source kind are preserved.",
                lines(methodProperties()), List.of("className", "methodName"), SourcePage.class, BYTECODE, "className", "methodName", null),
            query(service, "get_class_info", "Page through method IDs, names and argument counts for a class.",
                paged(classProperties()), List.of("className"), ClassDetails.class, CLASS_INFO, "className", null, null));
    }
}
