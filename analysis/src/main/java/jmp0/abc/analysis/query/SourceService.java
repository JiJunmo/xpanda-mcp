package jmp0.abc.analysis.query;
import jmp0.abc.analysis.model.*;
import jmp0.abc.analysis.workspace.AnalysisProject;
import jmp0.abc.disasm.PandaDisAssemblerFakeCodeHelper;
import jmp0.abc.disasm.block.PandaIRCFG;
import jmp0.abc.file.method.PandaMethod;
import java.util.*;

public final class SourceService {
    private final SymbolService symbols;
    public SourceService(SymbolService symbols) { this.symbols = symbols; }
    public SourceResult classSource(AnalysisProject project, String className) {
        return project.cache().get(List.of("class-source", project.symbols().info(symbols.findClass(project, className)).id()),
                () -> classSourceUncached(project, className));
    }
    private SourceResult classSourceUncached(AnalysisProject project, String className) {
        var clazz = symbols.findClass(project, className);
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<PandaIRCFG> cfgs = new ArrayList<>();
        int scanned = 0, succeeded = 0, failed = 0;
        for (PandaMethod method : clazz.getPandaMethods().values().stream()
                .sorted(Comparator.comparing(m -> m.getName().getContent())).toList()) {
            jmp0.abc.analysis.execution.CancellationToken.checkpoint();
            if (method.getMethodCode() == null) continue;
            scanned++;
            try {
                PandaIRCFG cfg = method.disAssemble();
                if (cfg == null) throw new IllegalStateException("No CFG for method with code");
                // Validate rendering for this method so a malformed method cannot hide usable methods.
                PandaDisAssemblerFakeCodeHelper.genFakeCode(clazz, new PandaIRCFG[]{cfg});
                cfgs.add(cfg); succeeded++;
            } catch (Exception e) {
                jmp0.abc.analysis.execution.CancellationToken.checkpoint();
                failed++;
                diagnostics.add(new Diagnostic("DISASSEMBLY_FAILED", e.toString(),
                        SymbolRef.method(clazz.getName().getContent(), method.getName().getContent())));
            }
        }
        String text = cfgs.isEmpty() ? "" : PandaDisAssemblerFakeCodeHelper.genFakeCode(clazz, cfgs.toArray(PandaIRCFG[]::new));
        return new SourceResult(SymbolRef.clazz(clazz.getName().getContent()), SourceResult.Format.PSEUDO,
                text, !cfgs.isEmpty(), diagnostics, new Coverage(scanned, succeeded, failed));
    }
    public SourceResult methodSource(AnalysisProject project, String className, String methodName, SourceResult.Format format) {
        var clazz = symbols.findClass(project, className);
        String id = project.symbols().info(project.symbols().method(clazz, methodName)).id();
        return project.cache().get(List.of("method-source", id, format), () -> methodSourceUncached(project, className, methodName, format));
    }
    private SourceResult methodSourceUncached(AnalysisProject project, String className, String methodName, SourceResult.Format format) {
        var clazz = symbols.findClass(project, className);
        PandaMethod method = project.symbols().method(clazz, methodName);
        SymbolRef symbol = SymbolRef.method(clazz.getName().getContent(), method.getName().getContent());
        jmp0.abc.analysis.execution.CancellationToken.checkpoint();
            if (method.getMethodCode() == null) return new SourceResult(symbol, format, "", false, List.of(), Coverage.empty());
        try {
            PandaIRCFG cfg = method.disAssemble();
            if (cfg == null) throw new IllegalStateException("No CFG for method with code");
            String code = format == SourceResult.Format.DISASSEMBLY ? cfg.toString()
                    : PandaDisAssemblerFakeCodeHelper.genFakeCode(clazz, new PandaIRCFG[]{cfg});
            return new SourceResult(symbol, format, code, true, List.of(), new Coverage(1, 1, 0));
        } catch (Exception e) {
                jmp0.abc.analysis.execution.CancellationToken.checkpoint();
            return new SourceResult(symbol, format, "", false,
                    List.of(new Diagnostic("DISASSEMBLY_FAILED", e.toString(), symbol)), new Coverage(1, 0, 1));
        }
    }
}
