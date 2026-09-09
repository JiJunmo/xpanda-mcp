package jmp0.abc.analysis.model;

import java.util.List;

public record ClassInfo(SymbolRef symbol, List<MethodInfo> methods) {
    public ClassInfo { methods = List.copyOf(methods); }
    public record MethodInfo(SymbolRef symbol, Integer argumentCount) { }
}
