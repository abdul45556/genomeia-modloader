package genomeia.modloader.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared registry of bytecode transformers, keyed by fully-qualified class name. */
public final class TransformerRegistry {
    private final Map<String, List<ClassTransformer>> byClass = new LinkedHashMap<>();

    public synchronized void register(String className, ClassTransformer transformer) {
        byClass.computeIfAbsent(className, k -> new ArrayList<>()).add(transformer);
    }

    public synchronized List<ClassTransformer> forClass(String className) {
        List<ClassTransformer> list = byClass.get(className);
        return list == null ? List.of() : List.copyOf(list);
    }

    public synchronized Map<String, Integer> registeredClassNames() {
        Map<String, Integer> out = new LinkedHashMap<>();
        byClass.forEach((k, v) -> out.put(k, v.size()));
        return Collections.unmodifiableMap(out);
    }
}
