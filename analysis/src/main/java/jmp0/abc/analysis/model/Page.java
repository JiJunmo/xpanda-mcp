package jmp0.abc.analysis.model;
import java.util.List;
public record Page<T>(List<T> items, int returnedCount, int totalCount, String nextCursor) {
    public Page { items = List.copyOf(items); }
}
