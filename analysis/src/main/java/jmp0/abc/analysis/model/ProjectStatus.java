package jmp0.abc.analysis.model;
public record ProjectStatus(boolean open, ProjectInfo project, String xrefState,
                            jmp0.abc.analysis.execution.AnalysisExecutor.State execution,
                            jmp0.abc.analysis.cache.ResultCache.Stats cache, long indexBuilds) {
    public ProjectStatus(boolean open, ProjectInfo project, String xrefState) { this(open, project, xrefState, null, null, 0); }
    public ProjectStatus withExecution(jmp0.abc.analysis.execution.AnalysisExecutor.State execution) {
        return new ProjectStatus(open, project, xrefState, execution, cache, indexBuilds);
    }
}
