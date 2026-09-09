package jmp0.abc.analysis.workspace;

import jmp0.abc.analysis.AnalysisException;
import jmp0.abc.analysis.model.ProjectInfo;

/** Instance-owned workspace. Its operations must run through the service executor. */
public final class WorkspaceManager implements AutoCloseable {
    private final ArchiveLoader loader = new ArchiveLoader();
    private AnalysisProject current;
    private final long cacheBytes;
    private volatile jmp0.abc.analysis.model.ProjectStatus snapshot = new jmp0.abc.analysis.model.ProjectStatus(false, null, "NOT_BUILT");
    public WorkspaceManager() { this(jmp0.abc.analysis.execution.AnalysisLimits.defaults().cacheBytes()); }
    public WorkspaceManager(long cacheBytes) { this.cacheBytes = cacheBytes; }

    public ProjectInfo open(String path) {
        return open(path, null);
    }
    public ProjectInfo open(String path, String abcEntry) {
        AnalysisProject candidate = loader.load(path, abcEntry);
        try { jmp0.abc.analysis.execution.CancellationToken.checkpoint(); }
        catch (RuntimeException error) { candidate.close(); throw error; }
        candidate.configure(cacheBytes, this::refresh);
        AnalysisProject previous = current;
        current = candidate;
        if (previous != null) previous.close();
        refresh();
        return candidate.info();
    }

    public AnalysisProject requireProject() {
        if (current == null) throw new AnalysisException("NO_PROJECT", "No archive loaded. Call open_archive first.");
        return current;
    }
    public jmp0.abc.analysis.model.ProjectStatus status() {
        return snapshot;
    }
    public void refresh() {
        snapshot = current == null ? new jmp0.abc.analysis.model.ProjectStatus(false, null, "NOT_BUILT") :
                new jmp0.abc.analysis.model.ProjectStatus(true, current.info(), current.xrefState(), null, current.cache().stats(), current.indexBuilds());
    }

    @Override public void close() {
        if (current != null) current.close();
        current = null;
        refresh();
    }
}
