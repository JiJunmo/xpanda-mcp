package jmp0.abc.analysis.workspace;

import jmp0.abc.analysis.index.XrefIndex;
import jmp0.abc.analysis.model.ManifestInfo;
import jmp0.abc.analysis.model.ProjectInfo;
import jmp0.abc.file.PandaFile;

/** Internal engine state, confined to the owning service's executor. Never returned by the facade. */
public final class AnalysisProject implements AutoCloseable {
    private final ProjectInfo info;
    private PandaFile file;
    private ManifestInfo manifest;
    private XrefIndex xrefs;
    private jmp0.abc.analysis.index.SymbolIndex symbols;
    private jmp0.abc.analysis.cache.ResultCache cache = new jmp0.abc.analysis.cache.ResultCache(0);
    private Runnable stateChanged = () -> { };
    private boolean building;
    private long indexBuilds;
    public void configure(long cacheBytes, Runnable listener) {
        cache = new jmp0.abc.analysis.cache.ResultCache(cacheBytes); stateChanged = listener;
    }
    public jmp0.abc.analysis.cache.ResultCache cache() { return cache; }
    public long indexBuilds() { return indexBuilds; }

    AnalysisProject(ProjectInfo info, PandaFile file, ManifestInfo manifest) {
        this.info = info;
        this.file = file;
        this.manifest = manifest;
    }

    public ProjectInfo info() { return info; }
    public PandaFile file() {
        if (file == null) throw new IllegalStateException("Project is closed.");
        return file;
    }
    public ManifestInfo manifest() { file(); return manifest; }
    public jmp0.abc.analysis.index.SymbolIndex symbols() {
        if (symbols == null) symbols = new jmp0.abc.analysis.index.SymbolIndex(info, file());
        return symbols;
    }
    public String xrefState() {
        if (building) return "BUILDING";
        if (xrefs == null) return "NOT_BUILT";
        if (xrefs.coverage().failed() > 0 && xrefs.coverage().succeeded() == 0) return "FAILED";
        return xrefs.diagnostics().isEmpty() ? "READY" : "PARTIAL";
    }
    public XrefIndex xrefs() {
        if (xrefs == null) {
            building = true; indexBuilds++; stateChanged.run();
            XrefIndex candidate = new XrefIndex();
            try {
                candidate.build(this);
                jmp0.abc.analysis.execution.CancellationToken.checkpoint();
                xrefs = candidate;
            } catch (RuntimeException error) { candidate.clear(); throw error; }
            finally { building = false; stateChanged.run(); }
        }
        return xrefs;
    }

    @Override public void close() {
        cache.clear();
        if (xrefs != null) xrefs.clear();
        xrefs = null;
        if (symbols != null) symbols.clear();
        symbols = null;
        manifest = null;
        file = null;
    }
}
