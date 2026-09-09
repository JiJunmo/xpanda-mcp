package jmp0.abc.analysis;

import jmp0.abc.analysis.execution.AnalysisExecutor;
import jmp0.abc.analysis.model.*;
import jmp0.abc.analysis.query.SearchService;
import jmp0.abc.analysis.query.SourceService;
import jmp0.abc.analysis.query.SymbolService;
import jmp0.abc.analysis.workspace.AnalysisProject;
import jmp0.abc.analysis.workspace.WorkspaceManager;

import java.util.function.Function;

/** Public facade: independent workspace, serialized engine access, immutable Java results only. */
public final class AnalysisService implements AutoCloseable {
    private final AnalysisExecutor executor;
    private final WorkspaceManager workspace;
    private final jmp0.abc.analysis.execution.AnalysisLimits limits;
    public AnalysisService() { this(jmp0.abc.analysis.execution.AnalysisLimits.defaults()); }
    public AnalysisService(jmp0.abc.analysis.execution.AnalysisLimits limits) {
        this.limits = limits;
        executor = new AnalysisExecutor(limits);
        workspace = new WorkspaceManager(limits.cacheBytes());
    }
    public jmp0.abc.analysis.execution.AnalysisLimits limits() { return limits; }
    public ProjectStatus status() { return workspace.status().withExecution(executor.state()); }
    private final SymbolService symbols = new SymbolService();
    private final SourceService sources = new SourceService(symbols);
    private final SearchService searches = new SearchService(symbols);
    private final jmp0.abc.analysis.query.QueryService queries = new jmp0.abc.analysis.query.QueryService();

    public AnalysisResult<?> execute(AnalysisQuery query) {
        if (query.operation() == AnalysisQuery.Operation.STATUS) {
            ProjectStatus status = status();
            return AnalysisResult.success(status.project() == null ? null : status.project().id(), status);
        }
        return executor.execute(() -> {
            try { return queries.execute(workspace, query); }
            finally { workspace.refresh(); }
        });
    }

    public ProjectInfo openArchive(String path) { return executor.execute(() -> workspace.open(path)); }
    public ProjectInfo getProjectInfo() { return query(AnalysisProject::info); }
    public ListResult<SymbolRef> getProjectTree() { return query(symbols::projectTree); }
    public ManifestInfo getManifestInfo() { return query(AnalysisProject::manifest); }
    public ClassInfo getClassInfo(String className) { return query(project -> symbols.classInfo(project, className)); }
    public SourceResult getClassSource(String className) { return query(project -> sources.classSource(project, className)); }

    public SourceResult getMethodSource(String className, String methodName) {
        return query(project -> sources.methodSource(project, className, methodName, SourceResult.Format.PSEUDO));
    }

    public SourceResult getBytecode(String className, String methodName) {
        return query(project -> sources.methodSource(project, className, methodName, SourceResult.Format.DISASSEMBLY));
    }

    public ListResult<ClassMatch> searchClasses(String keyword) { return query(project -> searches.classes(project, keyword)); }
    public ListResult<SymbolRef> searchSymbol(String pattern, String type) {
        return query(project -> searches.symbols(project, pattern, type));
    }
    public ListResult<TextMatch> searchText(String query, String searchIn) {
        return query(project -> searches.text(project, query, searchIn));
    }
    public ListResult<Xref> getXrefsToClass(String className) { return query(project -> project.xrefs().classReferences(className)); }
    public ListResult<Xref> getXrefsToMethod(String className, String methodName) {
        return query(project -> project.xrefs().methodReferences(className, methodName));
    }
    public ListResult<Xref> getXrefsToField(String className, String fieldName) {
        return query(project -> project.xrefs().fieldReferences(className, fieldName));
    }
    public Hierarchy getInheritanceHierarchy(String className) { return query(project -> project.xrefs().hierarchy(className)); }

    /** Releases the active project; the service can open another archive afterwards. */
    public void closeArchive() { executor.execute(() -> { workspace.close(); return null; }); }

    private <T> T query(Function<AnalysisProject, T> operation) {
        return executor.execute(() -> {
            try { return operation.apply(workspace.requireProject()); }
            finally { workspace.refresh(); }
        });
    }

    @Override public void close() { executor.close(workspace::close); }
}
