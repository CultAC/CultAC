package ac.cult.cultac.protocol;

import ac.cult.cultac.protocol.data.ModelIdMappings;
import io.netty.buffer.ByteBuf;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Stateless value codecs. No private Via or vanilla objects cross this boundary. */
public interface WireValueDecoder extends AutoCloseable {
    ModelIdMappings mappings(ProtocolVersion source, ProtocolVersion target);

    Map<String, List<String>> tags(
            String registry,
            Map<String, List<String>> tags,
            ProtocolVersion source,
            ProtocolVersion client,
            ProtocolVersion target);

    /** Values projected into the model schema. Other components are retained in their source codec shape. */
    Set<String> PROJECTED_COMPONENTS = Set.of(
            "tool",
            "food",
            "consumable",
            "equippable",
            "glider",
            "enchantments",
            "use_cooldown",
            "damage",
            "max_damage",
            "bundle_contents",
            "can_place_on",
            "can_break",
            "writable_book_content",
            "custom_data",
            "block_state",
            "block_entity_data",
            "entity_data",
            "potion_contents",
            "dyed_color",
            "block_transformer",
            "creative_slot_lock",
            "map_post_processing",
            "map_id",
            "painting_variant",
            "pot_decorations",
            "max_stack_size");

    /** Names in received registry order; a missing name is an unsupported value, never a guessed ID. */
    interface Registries {
        String name(String registry, int id);

        int id(String registry, String name);

        /** Platform-authored values keep registry names while their schema follows the source version. */
        default boolean preserveIdentifiers() {
            return false;
        }
    }

    /** Detached component bytes and the source registry references used by their codec. */
    final class ComponentEncoding {
        private static final Class<?> MAP_0 = Map.of().getClass();
        private static final Class<?> MAP_1 = Map.of("a", "b").getClass();
        private static final Class<?> MAP_N = Map.of("a", "b", "c", "d").getClass();

        private final int protocol;
        private final byte[] bytes;
        private final Map<String, Map<Integer, String>> references;
        private final Map<String, Map<String, ComponentEncoding>> items;

        public ComponentEncoding(
                int protocol,
                byte[] bytes,
                Map<String, Map<Integer, String>> references,
                Map<String, Map<String, ComponentEncoding>> items) {
            this(protocol, bytes.clone(), immutable(references), immutable(items), true);
        }

        public ComponentEncoding(int protocol, byte[] bytes, Map<String, Map<Integer, String>> references) {
            this(protocol, bytes.clone(), immutable(references), Map.of(), true);
        }

        private ComponentEncoding(
                int protocol,
                byte[] bytes,
                Map<String, Map<Integer, String>> references,
                Map<String, Map<String, ComponentEncoding>> items,
                boolean trusted) {
            this.protocol = protocol;
            this.bytes = bytes;
            this.references = references;
            this.items = items;
        }

        /** As the constructor, keeping {@code bytes} itself: the caller hands the array over and never uses it again. */
        public static ComponentEncoding adopting(
                int protocol,
                byte[] bytes,
                Map<String, Map<Integer, String>> references,
                Map<String, Map<String, ComponentEncoding>> items) {
            return new ComponentEncoding(
                    protocol,
                    Objects.requireNonNull(bytes),
                    immutable(references),
                    immutable(items),
                    true);
        }

        public int protocol() {
            return protocol;
        }

        public byte[] bytes() {
            return bytes.clone();
        }

        /** The owned backing array for read-only handoff; callers must never mutate it. */
        public byte[] sharedBytes() {
            return bytes;
        }

        public Map<String, Map<Integer, String>> references() {
            return references;
        }

        public Map<String, Map<String, ComponentEncoding>> items() {
            return items;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            return other instanceof ComponentEncoding encoding
                    && protocol == encoding.protocol
                    && Arrays.equals(bytes, encoding.bytes)
                    && references.equals(encoding.references)
                    && items.equals(encoding.items);
        }

        @Override
        public int hashCode() {
            int result = Integer.hashCode(protocol);
            result = 31 * result + Arrays.hashCode(bytes);
            result = 31 * result + references.hashCode();
            result = 31 * result + items.hashCode();
            return result;
        }

        @Override
        public String toString() {
            return "ComponentEncoding[protocol="
                    + protocol
                    + ", bytes="
                    + Arrays.toString(bytes)
                    + ", references="
                    + references
                    + ", items="
                    + items
                    + "]";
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
    }

    /**
     * A HashedStack: item and count, and the data component type IDs its HashedPatchMap adds and removes. The hashes
     * are not values.
     */
    record HashedItemValue(int id, int count, Set<Integer> addedTypes, Set<Integer> removedTypes) {
        public HashedItemValue {
            addedTypes = Set.copyOf(addedTypes);
            removedTypes = Set.copyOf(removedTypes);
        }
    }

    /** Complete patch plus source-defined details that its persistent codec omits. Both own their bytes. */
    record ItemValue(
            int id,
            int count,
            byte[] components,
            byte[] componentLayouts,
            Map<String, ComponentEncoding> componentEncodings,
            ComponentEncoding wirePatch) {
        public ItemValue {
            components = components == null ? null : components.clone();
            componentLayouts = componentLayouts == null ? null : componentLayouts.clone();
            componentEncodings = Map.copyOf(componentEncodings);
        }

        public ItemValue(int id, int count, byte[] components) {
            this(id, count, components, null);
        }

        public ItemValue(int id, int count, byte[] components, byte[] layouts) {
            this(id, count, components, layouts, Map.of());
        }

        public ItemValue(
                int id, int count, byte[] components, byte[] layouts, Map<String, ComponentEncoding> encodings) {
            this(id, count, components, layouts, encodings, null);
        }

        @Override
        public byte[] components() {
            return components == null ? null : components.clone();
        }

        @Override
        public byte[] componentLayouts() {
            return componentLayouts == null ? null : componentLayouts.clone();
        }
    }

    /** The entry's wire bytes are {@code length} bytes of the decoded buffer from its absolute index {@code offset}. */
    record MetadataValue(int index, String kind, Object value, int offset, int length) {}

    /** Receives a {@link MetadataValue}'s components without the record, in wire order. */
    interface MetadataSink {
        void accept(int index, String kind, Object value, int offset, int length);
    }

    /** Builds the consumer's owned NBT tree directly, without a serialized transport copy. */
    interface NbtFactory<T> {
        T read(byte[] networkNbt);

        T number(int type, Number value);

        T text(String value);

        T array(int type, List<Long> values);

        T sequence(List<T> values);

        /** The factory may keep {@code values}, which the caller never changes afterwards. */
        T compound(Map<String, T> values);
    }

    record DecodedItem<T>(
            int id,
            int count,
            T components,
            T componentLayouts,
            Map<String, ComponentEncoding> componentEncodings,
            ComponentEncoding wirePatch) {
        public DecodedItem {
            componentEncodings = Map.copyOf(componentEncodings);
        }
    }

    private static <T> DecodedItem<T> decoded(ItemValue item, NbtFactory<T> factory) {
        byte[] components = item.components(), layouts = item.componentLayouts();
        return new DecodedItem<>(
                item.id(),
                item.count(),
                components == null ? null : factory.read(components),
                layouts == null ? null : factory.read(layouts),
                item.componentEncodings(),
                item.wirePatch());
    }

    /** Unnamed network NBT, or null for a known-pack reference. Owns its bytes. */
    record RegistryEntry(String name, byte[] data) {
        public RegistryEntry {
            data = data == null ? null : data.clone();
        }

        @Override
        public byte[] data() {
            return data == null ? null : data.clone();
        }
    }

    record RegistryValues(String registry, List<RegistryEntry> entries) {
        public RegistryValues {
            entries = List.copyOf(entries);
        }
    }

    /** Writes a changed component from its portable persistent encoding, using the target schema. */
    void writeComponent(ProtocolVersion version, ByteBuf output, String component, byte[] value, Registries registries);

    ItemValue item(ProtocolVersion version, ByteBuf input, boolean creative, Registries registries);

    default <T> DecodedItem<T> item(
            ProtocolVersion version, ByteBuf input, boolean creative, Registries registries, NbtFactory<T> factory) {
        return decoded(item(version, input, creative, registries), factory);
    }

    /**
     * A stack in {@code item}'s non-creative framing, decoded, or offered for reuse once the same structure checks
     * have accepted it where the decoder supports that.
     */
    default <T, R> R item(
            ProtocolVersion version,
            ByteBuf input,
            Registries registries,
            NbtFactory<T> factory,
            ItemReuse<T, R> reuse) {
        int start = input.readerIndex();
        var item = item(version, input, false, registries, factory);
        return reuse.decoded(item, input, start, input.readerIndex());
    }

    /**
     * The id and count of a stack in {@code item}'s non-creative framing, consumed whole. The same structure checks step
     * over its components, and no component is decoded, so what only their decode refuses passes.
     */
    ItemValue itemOnly(ProtocolVersion version, ByteBuf input);

    /** Values for accepted stacks: a held value for a stack the input repeats, otherwise one per decoded stack. */
    interface ItemReuse<T, R> {
        /**
         * What {@link #decoded} returned for the stack {@code input} continues with, consuming it, or null to check and
         * decode the stack. Offered before any check: the checks read no byte past the stack they accept.
         */
        R reuse(ByteBuf input);

        /** The value of a stack decoded from {@code start}; {@code input} is positioned after it. */
        R decoded(DecodedItem<T> item, ByteBuf input, int start, int end);
    }

    ItemValue itemCost(ProtocolVersion version, ByteBuf input, boolean optional, Registries registries);

    default <T> DecodedItem<T> itemCost(
            ProtocolVersion version, ByteBuf input, boolean optional, Registries registries, NbtFactory<T> factory) {
        return decoded(itemCost(version, input, optional, registries), factory);
    }

    HashedItemValue hashedItem(ProtocolVersion version, ByteBuf input);

    List<MetadataValue> metadata(ProtocolVersion version, ByteBuf input, Registries registries);

    default <T> List<MetadataValue> metadata(
            ProtocolVersion version, ByteBuf input, Registries registries, NbtFactory<T> factory) {
        return metadata(version, input, registries).stream()
                .map(value -> value.kind().equals("item")
                        ? new MetadataValue(
                                value.index(),
                                value.kind(),
                                decoded((ItemValue) value.value(), factory),
                                value.offset(),
                                value.length())
                        : value)
                .toList();
    }

    /** As {@link #metadata(ProtocolVersion, ByteBuf, Registries, NbtFactory)}, handing each value to {@code sink}. */
    default <T> void metadata(
            ProtocolVersion version, ByteBuf input, Registries registries, NbtFactory<T> factory, MetadataSink sink) {
        for (var value : metadata(version, input, registries, factory))
            sink.accept(value.index(), value.kind(), value.value(), value.offset(), value.length());
    }

    RegistryValues registry(ByteBuf input);

    /** What players write in {@code version}'s values, for taking it out of a packet before it leaves the server. */
    PlayerTextCodec playerText(ProtocolVersion version);

    int floatSerializer(ProtocolVersion version);

    @Override
    void close();
}
