package jmp0.abc.mcp.mapping;
import jmp0.abc.analysis.model.*;
import java.lang.reflect.*;
import java.util.*;

/** Derives output schemas from Java records, including nested generic pages. */
public final class OutputSchemas {
    private OutputSchemas() { }
    public static Type page(Type item) { return parameterized(Page.class, item); }
    private static Type parameterized(Class<?> raw, Type argument) {
        return new ParameterizedType() {
            public Type[] getActualTypeArguments() { return new Type[]{argument}; }
            public Type getRawType() { return raw; }
            public Type getOwnerType() { return null; }
        };
    }
    public static Map<String, Object> envelope(Type data) {
        return schema(parameterized(AnalysisResult.class, data), Map.of());
    }
    private static Map<String, Object> schema(Type type, Map<TypeVariable<?>, Type> bindings) {
        if (type instanceof TypeVariable<?> variable) return schema(bindings.get(variable), bindings);
        Map<TypeVariable<?>, Type> resolved = new HashMap<>(bindings);
        Class<?> raw;
        if (type instanceof ParameterizedType parameterized) {
            raw = (Class<?>) parameterized.getRawType();
            if (raw == List.class) return Map.of("type", "array", "items", schema(parameterized.getActualTypeArguments()[0], bindings));
            for (int i = 0; i < raw.getTypeParameters().length; i++) resolved.put(raw.getTypeParameters()[i], parameterized.getActualTypeArguments()[i]);
        } else if (type instanceof Class<?> clazz) raw = clazz;
        else throw new IllegalArgumentException("Unsupported schema type: " + type);
        if (raw == String.class) return Map.of("type", "string");
        if (raw == boolean.class || raw == Boolean.class) return Map.of("type", "boolean");
        if (raw == int.class || raw == Integer.class || raw == long.class || raw == Long.class) return Map.of("type", "integer");
        if (raw.isEnum()) return Map.of("type", "string", "enum", Arrays.stream(raw.getEnumConstants()).map(e -> ((Enum<?>) e).name().toLowerCase(Locale.ROOT)).toList());
        if (!raw.isRecord()) throw new IllegalArgumentException("Output must be a supported record: " + raw);
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        for (RecordComponent component : raw.getRecordComponents()) {
            Map<String, Object> field = schema(component.getGenericType(), resolved);
            if (raw == AnalysisResult.class && component.getName().equals("status"))
                field = Map.of("type", "string", "enum", List.of("complete", "partial", "failed"));
            else if (!component.getType().isPrimitive())
                field = Map.of("anyOf", List.of(field, Map.of("type", "null")));
            properties.put(component.getName(), field); required.add(component.getName());
        }
        return Map.of("type", "object", "properties", properties, "required", required, "additionalProperties", false);
    }
}
