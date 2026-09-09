package jmp0.abc.analysis.execution;
public record AnalysisLimits(int queueCapacity, long timeoutMillis, long cacheBytes) {
    public AnalysisLimits {
        if (queueCapacity < 1 || queueCapacity > 256 || timeoutMillis < 1 || timeoutMillis > 3_600_000 || cacheBytes < 0)
            throw new IllegalArgumentException("Invalid analysis resource limits");
    }
    public static AnalysisLimits defaults() {
        return new AnalysisLimits(Integer.getInteger("xpanda.analysis.queueCapacity", 16),
                Long.getLong("xpanda.analysis.timeoutMillis", 30_000L),
                Long.getLong("xpanda.analysis.cacheBytes", 64L * 1024 * 1024));
    }
}
