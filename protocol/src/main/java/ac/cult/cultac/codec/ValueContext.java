package ac.cult.cultac.codec;

import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.WireValueDecoder;
import ac.cult.cultac.protocol.data.ModelIdMappings;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.shaded.vialib.api.connection.UserConnection;
import ac.cult.shaded.vialib.api.data.MappingData;
import ac.cult.shaded.vialib.api.minecraft.codec.CodecContext;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredDataKey;
import ac.cult.shaded.vialib.api.protocol.Protocol;
import ac.cult.shaded.vialib.util.Key;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Borrowed read-only registry snapshot, scoped to one decode. */
final class ValueContext implements CodecContext, CodecContext.RegistryAccess {
    /** Qualified registries and parsed keys depend only on their string; each map keeps at most this many. */
    private static final int MAX_SHARED = 4096;

    private static final Map<String, String> QUALIFIED = new ConcurrentHashMap<>();
    private static final Map<String, Key> KEYS = new ConcurrentHashMap<>();
    /** Boxed registry ids, shared by every context; ids outside it box through Integer#valueOf. */
    private static final Integer[] IDS = ids(2048);

    private final WireValueDecoder.Registries names;
    private final ProtocolVersion version;
    private final ModelIdMappings mappings;
    private Map<String, Map<Integer, String>> references;

    ValueContext(WireValueDecoder.Registries names, ProtocolVersion version, ModelIdMappings mappings) {
        this.names = names;
        this.version = version;
        this.mappings = mappings;
    }

    ProtocolVersion version() {
        return version;
    }

    @Override
    public RegistryAccess registryAccess() {
        return this;
    }

    @Override
    public boolean mapped() {
        return false;
    }

    @Override
    public boolean isSupported(StructuredDataKey<?> key) {
        return true;
    }

    @Override
    public UserConnection connection() {
        throw new UnsupportedOperationException("Stateless value codec");
    }

    @Override
    public Protocol<?, ?, ?, ?> protocol() {
        throw new UnsupportedOperationException("Stateless value codec");
    }

    @Override
    public Key item(int id) {
        return registryKey("item", id);
    }

    @Override
    public Key attributeModifier(int id) {
        return registryKey("attribute", id);
    }

    @Override
    public Key dataComponentType(int id) {
        return registryKey("data_component_type", id);
    }

    @Override
    public Key entity(int id) {
        return registryKey("entity_type", id);
    }

    @Override
    public Key blockEntity(int id) {
        return registryKey("block_entity_type", id);
    }

    @Override
    public Key sound(int id) {
        return registryKey("sound_event", id);
    }

    private static String registry(MappingData.MappingType type) {
        return switch (type) {
            case ITEM -> "item";
            case BLOCK -> "block";
            case SOUND -> "sound_event";
            case ENTITY_TYPE -> "entity_type";
        };
    }

    @Override
    public Key key(MappingData.MappingType type, int id) {
        return registryKey(registry(type), id);
    }

    @Override
    public int id(MappingData.MappingType type, String name) {
        return names.id("minecraft:" + registry(type), Key.namespaced(name));
    }

    static String qualified(String name) {
        String cached = QUALIFIED.get(name);
        if (cached == null) {
            cached = Key.namespaced(name);
            if (QUALIFIED.size() < MAX_SHARED) QUALIFIED.put(name, cached);
        }
        return cached;
    }

    @Override
    public Key registryKey(String registry, int id) {
        String qualified = qualified(registry);
        String name = names.name(qualified, id);
        if (references == null) references = new HashMap<>();
        references.computeIfAbsent(qualified, key -> new HashMap<>()).put(boxed(id), name);
        return key(modelName(qualified, name));
    }

    private static Integer boxed(int id) {
        return id >= 0 && id < IDS.length ? IDS[id] : Integer.valueOf(id);
    }

    private static Integer[] ids(int count) {
        Integer[] ids = new Integer[count];
        for (int id = 0; id < count; id++) ids[id] = id;
        return ids;
    }

    private static Key key(String name) {
        if (name == null) return Key.of(name);
        Key key = KEYS.get(name);
        if (key == null) {
            key = Key.of(name);
            if (KEYS.size() < MAX_SHARED) KEYS.put(name, key);
        }
        return key;
    }

    ValueContext fork() {
        return new ValueContext(names, version, mappings);
    }

    /** The live references; a {@link WireValueDecoder.ComponentEncoding} built from them copies them. */
    Map<String, Map<Integer, String>> references() {
        return references == null ? Map.of() : references;
    }

    /** Adds the references {@code fork} recorded, as if its reads had used this context. */
    void include(ValueContext fork) {
        if (fork.references == null || fork.references.isEmpty()) return;
        if (references == null) references = new HashMap<>();
        for (var entry : fork.references.entrySet()) {
            references.computeIfAbsent(entry.getKey(), key -> new HashMap<>()).putAll(entry.getValue());
        }
    }

    String modelName(String registry, String name) {
        if (names.preserveIdentifiers()) return name;
        var source = ModelRegistryData.load(version);
        var model = ModelRegistryData.load(ProtocolVersion.MODEL);
        return switch (registry) {
            case "minecraft:item", "minecraft:block", "minecraft:entity_type" -> {
                int id = source.registry(registry).id(name);
                int mapped = switch (registry) {
                    case "minecraft:item" -> mappings.item(id);
                    case "minecraft:block" -> mappings.block(id);
                    default -> mappings.entity(id);
                };
                yield model.registry(registry).name(mapped);
            }
            case "minecraft:sound_event" ->
                model.registry(registry)
                        .name(mappings.sound(source.registry(registry).id(name)));
            default -> name; // Dynamic holders already use received registry order and model names.
        };
    }

    @Override
    public RegistryAccess withMapped(boolean mapped) {
        return this;
    }
}
