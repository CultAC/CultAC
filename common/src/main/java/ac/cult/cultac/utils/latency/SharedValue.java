package ac.cult.cultac.utils.latency;

import com.google.common.collect.Interner;
import com.google.common.collect.Interners;
import java.util.function.Function;

/**
 * An immutable value derived only from its key, one instance for every connection whose received data makes an equal
 * key. Held weakly here, so an owner keeps the SharedValue itself for as long as it uses the value.
 */
final class SharedValue<K extends Record, V> {
    private static final Interner<SharedValue<?, ?>> DERIVED = Interners.newWeakInterner();
    private static final Interner<Object> RECEIVED = Interners.newWeakInterner();

    private final K key;
    private final int hash;
    private V value;

    private SharedValue(K key) {
        this.key = key;
        hash = key.hashCode();
    }

    /** {@code derive} reads nothing but the key and returns an immutable value. A failure is not kept. */
    @SuppressWarnings("unchecked") // Each key record has one derivation, so an equal key holds a V.
    static <K extends Record, V> SharedValue<K, V> of(K key, Function<K, V> derive) {
        var shared = (SharedValue<K, V>) DERIVED.intern(new SharedValue<K, V>(key));
        synchronized (shared) {
            if (shared.value == null) shared.value = derive.apply(shared.key);
        }
        return shared;
    }

    /** The one instance kept of equal immutable received data; {@code T}'s equality covers all of its content. */
    @SuppressWarnings("unchecked")
    static <T> T received(T data) {
        return (T) RECEIVED.intern(data);
    }

    V get() {
        return value;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SharedValue<?, ?> shared && hash == shared.hash && key.equals(shared.key);
    }

    @Override
    public int hashCode() {
        return hash;
    }

    /** Compares an immutable shared table by instance, where comparing its content costs more than deriving again. */
    record Instance<T>(T value) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Instance<?> instance && instance.value == value;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(value);
        }
    }
}
