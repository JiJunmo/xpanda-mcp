package jmp0.abc.analysis.model;

import java.util.List;

public record Hierarchy(String className, String parent, List<String> children,
                        List<String> heuristicParents, List<Diagnostic> diagnostics) {
    public Hierarchy {
        children = List.copyOf(children);
        heuristicParents = List.copyOf(heuristicParents);
        diagnostics = List.copyOf(diagnostics);
    }
}
