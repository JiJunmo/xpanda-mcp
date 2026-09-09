package jmp0.abc.mcp.tools;
import jmp0.abc.analysis.AnalysisService;
import jmp0.abc.analysis.model.*;
import jmp0.abc.mcp.mapping.OutputSchemas;
import java.util.*;
import static jmp0.abc.mcp.tools.ToolDefinition.*;
import static jmp0.abc.analysis.model.AnalysisQuery.Operation.*;
public final class XrefTools {
    private XrefTools() { }
    public static List<ToolDefinition> definitions(AnalysisService service) {
        return List.of(
            query(service, "get_xrefs_to_class", "Page class references with source/target IDs, instruction positions and evidence.",
                paged(classProperties()), List.of("className"), OutputSchemas.page(Xref.class), CLASS_XREFS, "className", null, null),
            query(service, "get_xrefs_to_method", "Page method references and heuristic evidence; not a complete call graph.",
                paged(methodProperties()), List.of("className", "methodName"), OutputSchemas.page(Xref.class), METHOD_XREFS, "className", "methodName", null),
            query(service, "get_xrefs_to_field", "Page field ID references with instruction positions.",
                paged(Map.of("className", string("Class descriptor or ID"), "fieldName", string("Field name or ID"))),
                List.of("className", "fieldName"), OutputSchemas.page(Xref.class), FIELD_XREFS, "className", "fieldName", null),
            query(service, "get_inheritance_hierarchy", "Page parent/child relations and heuristic parent candidates.",
                paged(classProperties()), List.of("className"), OutputSchemas.page(HierarchyLink.class), HIERARCHY, "className", null, null));
    }
}
