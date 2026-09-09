package jmp0.abc.analysis.model;
/** Protocol-independent query options. text/member accept descriptors or returned entity IDs. */
public record AnalysisQuery(Operation operation, String text, String member, String filter, String abcEntry,
                            String signature, PageRequest page, LineRequest lines) {
    public AnalysisQuery {
        java.util.Objects.requireNonNull(operation, "operation");
        if (page == null) page = PageRequest.defaults();
        if (lines == null) lines = new LineRequest(1, 50);
        if (filter == null && (operation == Operation.SEARCH_SYMBOL || operation == Operation.SEARCH_TEXT)) filter = "all";
    }
    public enum Operation { OPEN, STATUS, CLOSE, TREE, MANIFEST, CLASS_INFO, CLASS_SOURCE, METHOD_SOURCE,
        BYTECODE, SEARCH_CLASSES, SEARCH_SYMBOL, SEARCH_TEXT, CLASS_XREFS, METHOD_XREFS, FIELD_XREFS, HIERARCHY }
}
