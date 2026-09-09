package jmp0.abc.mcp.tools;
import jmp0.abc.analysis.AnalysisService;
import jmp0.abc.analysis.model.*;
import jmp0.abc.mcp.mapping.OutputSchemas;
import java.util.*;
import static jmp0.abc.mcp.tools.ToolDefinition.*;
import static jmp0.abc.analysis.model.AnalysisQuery.Operation.*;
public final class ProjectTools {
    private ProjectTools() { }
    public static List<ToolDefinition> definitions(AnalysisService service) {
        return List.of(
            query(service, "open_archive", "Load one ABC from ABC/HAP/ZIP; multiple entries require abcEntry.",
                Map.of("path", string("Input file path"), "abcEntry", string("Exact ABC entry returned in error candidates")),
                List.of("path"), ProjectInfo.class, OPEN, "path", null, null),
            query(service, "get_project_tree", "Page through class descriptors and stable entity IDs.",
                paged(Map.of()), List.of(), OutputSchemas.page(SymbolInfo.class), TREE, null, null, null),
            query(service, "get_manifest_info", "Return the loaded module.json snapshot when available.",
                Map.of(), List.of(), ManifestInfo.class, MANIFEST, null, null, null),
            query(service, "get_project_status", "Return active project identity and reference index state.",
                Map.of(), List.of(), ProjectStatus.class, STATUS, null, null, null),
            query(service, "close_archive", "Release the active project and its indexes; safe when already closed.",
                Map.of(), List.of(), ProjectStatus.class, CLOSE, null, null, null));
    }
}
