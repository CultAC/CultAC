package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.BlockSimulator;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.HolderSets;
import ac.cult.blocksim.data.InteractionRegistries;
import ac.cult.blocksim.data.ItemRegistry;
import ac.cult.cultac.network.packet.RegistryTags;
import ac.cult.cultac.protocol.ProtocolVersion;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Tag overlays, interaction registries and block simulators by the received content they were built from, for
 * connections that received the same content. The values are immutable, or fill lazily in a way racing threads may.
 */
final class SharedSimulations {
    private static final int CAPACITY = 32;

    static final Recent<TagContent, HolderSets.Overlay> TAGS = new Recent<>();
    static final Recent<Map<String, List<InteractionEntry>>, InteractionRegistries> INTERACTIONS = new Recent<>();
    static final Recent<SimulatorInputs, BlockSimulator> SIMULATORS = new Recent<>();

    private SharedSimulations() {}

    /** The most recently used values; a value two threads build at once is the first one stored for both. */
    static final class Recent<K, V> {
        private final Map<K, V> values = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > CAPACITY;
            }
        };

        V get(K key, Supplier<V> build) {
            synchronized (values) {
                var known = values.get(key);
                if (known != null) return known;
            }
            var built = build.get();
            synchronized (values) {
                var raced = values.putIfAbsent(key, built);
                return raced == null ? built : raced;
            }
        }
    }

    /**
     * Everything a tag overlay is built from. A null payload was never received. {@code payloads} compare in entry
     * order, which decides Via tag rename collisions; {@code biomeNames} resolve the biome payload's IDs.
     */
    record TagContent(
            ProtocolVersion source,
            ProtocolVersion client,
            DataTables defaults,
            List<RegistryTags.Payload> payloads,
            List<String> biomeNames,
            Map<String, List<String>> biomeTags) {
        @Override
        public boolean equals(Object other) {
            if (!(other instanceof TagContent that)
                    || source != that.source
                    || client != that.client
                    || defaults != that.defaults
                    || !biomeNames.equals(that.biomeNames)
                    || !biomeTags.equals(that.biomeTags)) return false;
            for (int i = 0; i < payloads.size(); i++) {
                var payload = payloads.get(i);
                var others = that.payloads.get(i);
                if (payload != others
                        && (payload == null || !ClientComponentRegistries.samePayload(payload, others))) return false;
            }
            return true;
        }

        @Override
        public int hashCode() {
            return Objects.hash(source, client, payloads, biomeNames, biomeTags);
        }
    }

    /** A received definition; null data references the bundled one. */
    record InteractionEntry(String name, ByteBuffer data) {}

    /** The registries and tags compare by identity: equal received content already shares one instance. */
    record SimulatorInputs(
            DataTables defaults,
            Set<String> features,
            ItemRegistry items,
            InteractionRegistries interactions,
            HolderSets.Overlay tags) {
        @Override
        public boolean equals(Object other) {
            return other instanceof SimulatorInputs that
                    && defaults == that.defaults
                    && items == that.items
                    && interactions == that.interactions
                    && tags == that.tags
                    && features.equals(that.features);
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    features,
                    System.identityHashCode(items),
                    System.identityHashCode(interactions),
                    System.identityHashCode(tags));
        }
    }
}
