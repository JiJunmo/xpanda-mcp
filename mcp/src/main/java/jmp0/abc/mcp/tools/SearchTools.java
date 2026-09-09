package jmp0.abc.mcp.tools;
import jmp0.abc.analysis.AnalysisService;
import jmp0.abc.analysis.model.*;
import jmp0.abc.mcp.mapping.OutputSchemas;
import java.util.*;
import static jmp0.abc.mcp.tools.ToolDefinition.*;
import static jmp0.abc.analysis.model.AnalysisQuery.Operation.*;
public final class SearchTools {
    private SearchTools() { }
    public static List<ToolDefinition> definitions(AnalysisService service) {
        return List.of(
            query(service, "search_classes", "Page class name and string usage matches.",
                paged(Map.of("keyword", string("Case-insensitive substring"))), List.of("keyword"), OutputSchemas.page(ClassSearchItem.class),
                SEARCH_CLASSES, "keyword", null, null),
            query(service, "search_symbol", "Page all matching class, method or field symbols using a regular expression.",
                paged(Map.of("namePattern", string("Regular expression"), "type", choice("Default: all", "all", "class", "method", "field"))),
                List.of("namePattern"), OutputSchemas.page(SymbolInfo.class), SEARCH_SYMBOL, "namePattern", null, "type"),
            query(service, "search_text", "Page string, instruction or module text matches. comment returns UNSUPPORTED_FILTER.",
                paged(Map.of("query", string("Case-insensitive substring"), "searchIn", choice("Default: all", "all", "code", "string", "comment"))),
                List.of("query"), OutputSchemas.page(TextMatch.class), SEARCH_TEXT, "query", null, "searchIn"));
    }
}
