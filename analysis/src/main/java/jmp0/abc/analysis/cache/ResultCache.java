package jmp0.abc.analysis.cache;
import jmp0.abc.analysis.execution.CancellationToken;
import java.lang.reflect.RecordComponent;
import java.util.*;
import java.util.function.Supplier;

/** Project-local LRU of immutable DTOs/text. Never stores CFGs or ASTs. */
public final class ResultCache {
    public record Stats(long bytes, long budgetBytes, int entries, long hits, long misses) { }
    private record Entry(Object value, long bytes) { }
    private final long budget;
    private final Map<Object, Entry> entries = new LinkedHashMap<>(16, .75f, true);
    private long bytes, hits, misses;
    private volatile Stats stats;
    public ResultCache(long budget) { this.budget = budget; publish(); }
    public Stats stats() { return stats; }
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Supplier<T> compute) {
        CancellationToken.checkpoint();
        Entry cached = entries.get(key);
        if (cached != null) { hits++; publish(); return (T) cached.value(); }
        misses++; publish();
        T value = compute.get();
        CancellationToken.checkpoint();
        if (budget == 0) return value;
        long weight = weight(key) + weight(value) + 128;
        CancellationToken.checkpoint();
        if (weight <= budget) {
            var iterator = entries.values().iterator();
            while (bytes + weight > budget && iterator.hasNext()) { bytes -= iterator.next().bytes(); iterator.remove(); }
            entries.put(key, new Entry(value, weight)); bytes += weight; publish();
        }
        return value;
    }
    /** Conservative accounting for retained DTO content; not a JVM heap measurement. */
    private static long weight(Object value) {
        CancellationToken.checkpoint();
        if (value == null) return 8;
        if (value instanceof String text) return 64L + 2L * text.length();
        if (value instanceof Collection<?> list) {
            long total = 64L + 16L * list.size();
            for (Object item : list) total += weight(item);
            return total;
        }
        if (value.getClass().isRecord()) {
            long total = 64;
            try {
                for (RecordComponent component : value.getClass().getRecordComponents())
                    total += weight(component.getAccessor().invoke(value));
            } catch (ReflectiveOperationException error) { throw new IllegalArgumentException("Cache accepts public immutable records", error); }
            return total;
        }
        if (value instanceof Number || value instanceof Boolean || value instanceof Enum<?>) return 32;
        throw new IllegalArgumentException("Unsupported cached value " + value.getClass());
    }
    private void publish() { stats = new Stats(bytes, budget, entries.size(), hits, misses); }
    public void clear() { entries.clear(); bytes = 0; publish(); }
}
