package ac.cult.blocksim.data;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.ToIntBiFunction;

/** Transport metadata, independent of component equality and the simulation's values. */
public final class ComponentWireEncoding {
    private static final Class<?> MAP_0 = Map.of().getClass();
    private static final Class<?> MAP_1 = Map.of("a", "b").getClass();
    private static final Class<?> MAP_N = Map.of("a", "b", "c", "d").getClass();
    private final int protocol;
    private final byte[] bytes;
    private final Map<String, Map<Integer, String>> references;
    private final Map<String, Map<String, ComponentWireEncoding>> items;

    public ComponentWireEncoding(int protocol, byte[] bytes, Map<String, Map<Integer, String>> references) {
        this(protocol, bytes, references, Map.of());
    }

    public ComponentWireEncoding(int protocol, byte[] bytes, Map<String, Map<Integer, String>> references,
                                 Map<String, Map<String, ComponentWireEncoding>> items) {
        this(bytes.clone(), protocol, references, items);
    }

    private ComponentWireEncoding(byte[] bytes, int protocol, Map<String, Map<Integer, String>> references,
                                  Map<String, Map<String, ComponentWireEncoding>> items) {
        this.protocol = protocol;
        this.bytes = bytes;
        this.references = immutable(references);
        this.items = immutable(items);
    }

    /** As the constructor, keeping {@code bytes} itself: the caller hands the array over and never uses it again. */
    public static ComponentWireEncoding adopting(int protocol, byte[] bytes,
                                                 Map<String, Map<Integer, String>> references,
                                                 Map<String, Map<String, ComponentWireEncoding>> items) {
        return new ComponentWireEncoding(Objects.requireNonNull(bytes), protocol, references, items);
    }

    private static boolean isImmutable(Map<?, ?> map) {
        Class<?> type = map.getClass();
        return type == MAP_N || type == MAP_1 || type == MAP_0;
    }

    private static <K, V> Map<String, Map<K, V>> immutable(Map<String, Map<K, V>> source) {
        if (source.isEmpty()) return Map.of();
        if (isImmutable(source)) {
            boolean allImmutable = true;
            for (var value : source.values()) {
                if (!isImmutable(value)) {
                    allImmutable = false;
                    break;
                }
            }
            if (allImmutable) return source;
        }
        if (source.size() == 1) {
            var entry = source.entrySet().iterator().next();
            return Map.of(entry.getKey(), Map.copyOf(entry.getValue()));
        }
        var copy = HashMap.<String, Map<K, V>>newHashMap(source.size());
        source.forEach((key, value) -> copy.put(key, Map.copyOf(value)));
        return Map.copyOf(copy);
    }

    public byte[] bytes() { return bytes.clone(); }
    /** A fresh read-only view lets packet helpers copy directly into their output. */
    public ByteBuffer buffer() { return ByteBuffer.wrap(bytes).asReadOnlyBuffer(); }
    public Map<String, ComponentWireEncoding> item(String slot) { return items.getOrDefault(slot, Map.of()); }

    /** Raw holder IDs can only be reused while every referenced registry entry still agrees. */
    public boolean matches(int protocol, ToIntBiFunction<String, String> ids) {
        if (this.protocol != protocol) return false;
        for (var registry : references.entrySet())
            for (var entry : registry.getValue().entrySet())
                if (ids.applyAsInt(registry.getKey(), entry.getValue()) != entry.getKey()) return false;
        return true;
    }
}
