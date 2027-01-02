package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.data.HolderSets;
import ac.cult.blocksim.data.nbt.BinaryNbt;
import ac.cult.blocksim.data.nbt.NbtJson;
import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.blocksim.engine.BlockPos;
import ac.cult.blocksim.entity.PaintingSize;
import ac.cult.blocksim.environment.BiomeWeather;
import ac.cult.blocksim.environment.ClientWorldDefaults;
import ac.cult.blocksim.environment.DimensionData;
import ac.cult.blocksim.environment.EnvironmentData;
import ac.cult.blocksim.environment.WorldRegistryJson;
import ac.cult.cultac.network.packet.RegistryTags;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.WireValueDecoder.RegistryEntry;
import ac.cult.cultac.utils.minecraft.ModelDimensions;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.stream.StreamSupport;

/** Connection-owned world definitions. Contents are immutable; tag reloads publish a new map. */
public final class ClientWorldRegistries {
    public static final String DIMENSIONS = "minecraft:dimension_type";
    public static final String BIOMES = "minecraft:worldgen/biome";
    public static final String TIMELINES = "minecraft:timeline";
    public static final String CLOCKS = "minecraft:world_clock";
    public static final String PAINTINGS = "minecraft:painting_variant";
    public static final List<String> REGISTRIES = List.of(DIMENSIONS, BIOMES, TIMELINES, CLOCKS, PAINTINGS);
    /** Older wires keep model defaults; these also keep the backend's own defined entries after them. */
    public static final Set<String> OLDER_RETAINED = Set.of(BIOMES, PAINTINGS);

    public record Definition(String key, ClientWorldDefaults.Entry value) {}

    public record Data(Map<String, List<Definition>> registries, Map<String, Map<String, List<String>>> tags) {
        public Data {
            var contents = new HashMap<String, List<Definition>>();
            registries.forEach((key, entries) -> contents.put(key, List.copyOf(entries)));
            registries = Map.copyOf(contents);
            var memberships = new HashMap<String, Map<String, List<String>>>();
            tags.forEach((key, payload) -> {
                var named = new HashMap<String, List<String>>();
                payload.forEach((name, entries) -> named.put(name, List.copyOf(entries)));
                memberships.put(key, Map.copyOf(named));
            });
            tags = Map.copyOf(memberships);
        }
    }

    private static final class ModelDefaults {
        static final Data VALUE = load();
        static final Contents CONTENTS = derive(VALUE);

        private static Data load() {
            var defaults = ClientWorldDefaults.defaults();
            var values = new HashMap<String, List<Definition>>();
            var tags = new HashMap<String, Map<String, List<String>>>();
            for (String registry : REGISTRIES) {
                values.put(
                        registry,
                        defaults.initialNames(registry).stream()
                                .map(name -> new Definition(name, defaults.resolve(registry, name)))
                                .toList());
                tags.put(registry, defaults.tags(registry));
            }
            return new Data(values, tags);
        }
    }

    public static Data modelDefaults() {
        return ModelDefaults.VALUE;
    }

    /** A captured dimension retains its original timeline registry across replacement. */
    private static final class TimelineGeneration {
        final Map<String, JsonElement> definitions;
        Map<String, List<String>> tags;

        TimelineGeneration(Map<String, JsonElement> definitions, Map<String, List<String>> tags) {
            this.definitions = definitions;
            this.tags = tags;
        }

        List<JsonElement> resolve(JsonElement holders) {
            if (holders == null) return List.of();
            List<String> names;
            if (holders.isJsonArray())
                names = StreamSupport.stream(holders.getAsJsonArray().spliterator(), false)
                        .map(value -> HolderSets.identifier(value.getAsString()))
                        .toList();
            else {
                String name = holders.getAsString();
                names = name.startsWith("#")
                        ? tags.get(HolderSets.identifier(name.substring(1)))
                        : List.of(HolderSets.identifier(name));
                if (names == null) throw new IllegalArgumentException("Missing received timeline tag " + name);
            }
            return names.stream()
                    .map(name -> Objects.requireNonNull(definitions.get(name), "Missing received timeline " + name))
                    .toList();
        }
    }

    private record ContentsKey(
            SharedValue.Instance<Data> defaults,
            ProtocolVersion source,
            Map<String, List<RegistryEntry>> received,
            Map<String, RegistryTags.Payload> tags) {}

    /** Immutable definitions and the values derived from them. */
    private record Contents(
            Data data,
            Map<String, JsonElement> timelines,
            Map<String, PaintingSize> paintings,
            String initialPainting) {}

    private final Data defaults;
    private final ClientWorldView view;
    private SharedValue<ContentsKey, Contents> contents;
    private Data data;
    private TimelineGeneration timelines;
    private Map<String, PaintingSize> paintings;
    private String initialPainting;
    private BuiltEnvironment lastEnvironment;

    /** An environment a binding built, and every input its build read besides the view. */
    private record BuiltEnvironment(
            Definition entry,
            Data data,
            TimelineGeneration timelines,
            Map<String, List<String>> timelineTags,
            EnvironmentData value) {}

    public ClientWorldRegistries(Data defaults) {
        this(defaults, ClientWorldView.RECEIVED);
    }

    public ClientWorldRegistries(Data defaults, ClientWorldView view) {
        this.defaults = defaults;
        this.view = view;
        publish(unshared(defaults));
    }

    public Data snapshot() {
        return data;
    }

    /** Rain eligibility for the client's biome {@code biome} (see {@link #biome}), from its climate. */
    public boolean canRain(String biome, BlockPos pos, int seaLevel) {
        var definition = view.biomeDefinition(biome, receivedBiome(biome));
        if (definition == null) throw new IllegalArgumentException("Missing received biome " + biome);
        return BiomeWeather.canRain(definition.data(), pos, seaLevel);
    }

    /** The biome the client uses for the received biome {@code key} in a level of {@code dimension}. */
    public String biome(String key, DimensionData dimension) {
        return view.biome(key, dimension);
    }

    /** The heights at which the client can hold blocks in a level of {@code dimension}. */
    public ClientWorldView.Heights heights(DimensionData dimension) {
        return view.heights(dimension, data.registries().get(DIMENSIONS));
    }

    private ClientWorldDefaults.Entry receivedBiome(String key) {
        for (var definition : data.registries().get(BIOMES))
            if (definition.key().equals(key)) return definition.value();
        return null;
    }

    /** One generation's definitions and tags with the values derived from them; publishing cannot fail. */
    record Generation(
            Data data,
            TimelineGeneration timelines,
            Map<String, PaintingSize> paintings,
            String initialPainting,
            SharedValue<ContentsKey, Contents> contents) {}

    /** Called at finish_configuration, after split packets have been collected in ID order. */
    public void finish(
            Map<String, List<RegistryEntry>> received,
            ProtocolVersion source,
            Map<String, RegistryTags.Payload> tags,
            boolean contentsReceived) {
        publish(stage(received, source, tags, contentsReceived));
    }

    /** The generation {@link #finish} publishes, built without changing this connection's registries. */
    Generation stage(
            Map<String, List<RegistryEntry>> received,
            ProtocolVersion source,
            Map<String, RegistryTags.Payload> tags,
            boolean contentsReceived) {
        if (!contentsReceived) {
            // RegistryDataCollector.loadOnlyTags keeps the registries and replaces only the supplied tag sets.
            var next = data;
            for (var entry : tags.entrySet())
                if (REGISTRIES.contains(entry.getKey())) next = withTags(next, entry.getKey(), entry.getValue());
            return new Generation(next, timelines, paintings, initialPainting, contents);
        }
        var worldEntries = new HashMap<>(received);
        worldEntries.keySet().retainAll(REGISTRIES);
        var worldTags = new HashMap<String, RegistryTags.Payload>();
        for (String registry : REGISTRIES) {
            var payload = tags.get(registry);
            if (payload != null && !payload.isEmpty()) worldTags.put(registry, SharedValue.received(payload));
        }
        var shared = SharedValue.of(
                new ContentsKey(
                        new SharedValue.Instance<>(defaults), source, Map.copyOf(worldEntries), Map.copyOf(worldTags)),
                ClientWorldRegistries::contents);
        var value = shared.get();
        return new Generation(
                value.data(),
                new TimelineGeneration(value.timelines(), value.data().tags().getOrDefault(TIMELINES, Map.of())),
                value.paintings(),
                value.initialPainting(),
                shared);
    }

    private static Contents contents(ContentsKey key) {
        var defaults = key.defaults().value();
        var received = key.received();
        var source = key.source();
        var registries = new HashMap<String, List<Definition>>();
        for (String registry : REGISTRIES) {
            var entries = received.get(registry);
            List<Definition> values;
            if (source.isModel())
                values = entries == null
                        ? List.of()
                        : entries.stream()
                                .map(entry -> decode(registry, entry, source))
                                .toList();
            else values = older(defaults, registry, entries, source);
            registries.put(registry, values);
        }
        var data = new Data(registries, source.isModel() ? Map.of() : olderTags(defaults, received));
        for (var entry : key.tags().entrySet()) data = withTags(data, entry.getKey(), entry.getValue());
        var derived = derive(data);
        var paintings = received.get(PAINTINGS);
        // Painting.defineSynchedData reads the client's first received variant.
        if (!source.isModel()
                && paintings != null
                && !paintings.isEmpty()
                && derived.paintings()
                        .containsKey(HolderSets.identifier(paintings.getFirst().name())))
            return new Contents(
                    data,
                    derived.timelines(),
                    derived.paintings(),
                    paintings.getFirst().name());
        return derived;
    }

    /** Model defaults; a dynamic family whose contents arrived starts untagged, as the client's fresh registry. */
    private static Map<String, Map<String, List<String>>> olderTags(
            Data defaults, Map<String, List<RegistryEntry>> received) {
        var tags = new HashMap<>(defaults.tags());
        for (String registry : OLDER_RETAINED) if (received.containsKey(registry)) tags.put(registry, Map.of());
        return tags;
    }

    void publish(Generation generation) {
        data = generation.data();
        timelines = generation.timelines();
        timelines.tags = data.tags().getOrDefault(TIMELINES, Map.of());
        paintings = generation.paintings();
        initialPainting = generation.initialPainting();
        contents = generation.contents();
        lastEnvironment = null;
    }

    /**
     * Publishes this connection's defaults after a generation failed to stage. Dimension IDs keep the client's
     * {@code dimensions} order; a name without a default definition resolves to nothing, never to another type.
     */
    void fallback(List<String> dimensions) {
        var data = defaults;
        if (dimensions != null) {
            var known = new HashMap<String, Definition>();
            for (var definition : defaults.registries().get(DIMENSIONS)) known.put(definition.key(), definition);
            var registries = new HashMap<>(defaults.registries());
            registries.put(
                    DIMENSIONS,
                    dimensions.stream()
                            .map(name -> known.getOrDefault(HolderSets.identifier(name), new Definition(name, null)))
                            .toList());
            data = new Data(registries, defaults.tags());
        }
        publish(unshared(data));
    }

    /**
     * An older connection's published generation: received dimensions, otherwise model defaults followed by
     * {@link #olderAppended} entries. A tags-only configuration passes the retained received generation.
     */
    private static List<Definition> older(
            Data defaults, String registry, List<RegistryEntry> entries, ProtocolVersion source) {
        if (registry.equals(DIMENSIONS))
            return entries == null
                    ? defaults.registries().get(registry)
                    : entries.stream()
                            .map(entry -> decode(registry, entry, source))
                            .toList();
        var base = defaults.registries().get(registry);
        if (entries == null || !OLDER_RETAINED.contains(registry)) return base;
        var defined = new LinkedHashMap<String, RegistryEntry>();
        for (var entry : entries) if (entry.data() != null) defined.putIfAbsent(entry.name(), entry);
        var result = new ArrayList<Definition>(base.size() + defined.size());
        // A painting's size is version-stable, so a received override replaces its default in place.
        for (var definition : base) {
            var override = registry.equals(PAINTINGS) ? defined.get(definition.key()) : null;
            result.add(override == null ? definition : decode(registry, override, source));
        }
        for (String name : olderAppended(registry, List.copyOf(defined.keySet())))
            result.add(decode(registry, defined.get(name), source));
        return List.copyOf(result);
    }

    /**
     * Defined (data-carrying) received names absent from the model defaults, in received order. Model names
     * and definitions both append exactly these, so their IDs agree.
     */
    public static List<String> olderAppended(String registry, List<String> defined) {
        if (!OLDER_RETAINED.contains(registry) || defined.isEmpty()) return List.of();
        var model = new HashSet<>(ClientWorldDefaults.defaults().initialNames(registry));
        var result = new LinkedHashSet<String>();
        for (String name : defined) if (!model.contains(name)) result.add(name);
        return List.copyOf(result);
    }

    private static Definition decode(String registry, RegistryEntry entry, ProtocolVersion source) {
        byte[] raw = entry.data();
        if (raw == null)
            return new Definition(entry.name(), ClientWorldDefaults.defaults().resolve(registry, entry.name()));
        var nbt = (NbtValue.Compound) BinaryNbt.read(raw);
        JsonObject json = registry.equals(DIMENSIONS)
                ? WorldRegistryJson.dimension(nbt)
                : NbtJson.encode(nbt).getAsJsonObject();
        String encoded = registry.equals(DIMENSIONS)
                ? ModelDimensions.project(entry.name(), json.toString(), source, ProtocolVersion.MODEL)
                : json.toString();
        return new Definition(entry.name(), new ClientWorldDefaults.Entry(nbt, encoded));
    }

    private static Generation unshared(Data data) {
        var value = data == modelDefaults() ? ModelDefaults.CONTENTS : derive(data);
        return new Generation(
                data,
                new TimelineGeneration(value.timelines(), data.tags().getOrDefault(TIMELINES, Map.of())),
                value.paintings(),
                value.initialPainting(),
                null);
    }

    private static Contents derive(Data next) {
        var timelines = new HashMap<String, JsonElement>();
        for (var entry : next.registries().get(TIMELINES))
            timelines.put(entry.key(), JsonParser.parseString(entry.value().json()));
        var sizes = new HashMap<String, PaintingSize>();
        for (var entry : next.registries().getOrDefault(PAINTINGS, List.of())) {
            var fields = entry.value().data().values();
            sizes.put(
                    entry.key(),
                    new PaintingSize(
                            ((NbtValue.Numeric) fields.get("width")).value().intValue(),
                            ((NbtValue.Numeric) fields.get("height")).value().intValue()));
        }
        var variants = next.registries().getOrDefault(PAINTINGS, List.of());
        return new Contents(
                next,
                Map.copyOf(timelines),
                Map.copyOf(sizes),
                variants.isEmpty() ? null : variants.getFirst().key());
    }

    /** Painting.defineSynchedData uses Registry.getAny: the client's first received variant. */
    public PaintingSize initialPainting() {
        if (initialPainting == null) throw new NoSuchElementException("No painting variants");
        return painting(initialPainting);
    }

    public PaintingSize painting(String key) {
        String name = HolderSets.identifier(key);
        return Objects.requireNonNull(
                view.painting(name, paintings.get(name)), "Missing received painting variant " + key);
    }

    /** Only fitting sizes matter to local consumption; artwork selection stays random in the client. */
    public List<PaintingSize> placeablePaintings() {
        return data.tags().getOrDefault(PAINTINGS, Map.of()).getOrDefault("minecraft:placeable", List.of()).stream()
                .map(this::painting)
                .toList();
    }

    public void applyTags(String registry, RegistryTags.Payload payload) {
        data = withTags(data, registry, payload);
        if (registry.equals(TIMELINES)) timelines.tags = data.tags().getOrDefault(TIMELINES, Map.of());
        lastEnvironment = null;
    }

    private static Data withTags(Data data, String registry, RegistryTags.Payload payload) {
        var entries = data.registries().get(registry);
        if (entries == null) return data;
        var named = new HashMap<String, List<String>>();
        payload.entries()
                .forEach((name, ids) -> named.put(
                        name,
                        ids.stream()
                                // TagNetworkSerialization drops unknown IDs and retains list order and duplicates.
                                .filter(id -> id >= 0 && id < entries.size())
                                .map(id -> entries.get(id).key())
                                .toList()));
        var tags = new HashMap<>(data.tags());
        tags.put(registry, Map.copyOf(named));
        return new Data(data.registries(), tags);
    }

    public DimensionData.Binding dimension(int id) {
        var entries = data.registries().get(DIMENSIONS);
        if (id < 0 || id >= entries.size()) throw new IllegalArgumentException("Missing received dimension ID " + id);
        return dimension(entries.get(id));
    }

    /** The dimension with every value a level uses already read, so data CultAC cannot model throws here. */
    public DimensionData.Binding readableDimension(int id) {
        var binding = dimension(id);
        var type = binding.dimension();
        type.minY();
        type.height();
        type.hasFastLava();
        type.hasSkyLight();
        binding.environment().get();
        return binding;
    }

    public DimensionData.Binding dimension(String key) {
        String name = HolderSets.identifier(key);
        return dimension(data.registries().get(DIMENSIONS).stream()
                .filter(entry -> entry.key().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Missing received dimension " + key)));
    }

    private DimensionData.Binding dimension(Definition entry) {
        if (entry.value() == null) throw new IllegalArgumentException("Unresolvable received dimension " + entry.key());
        var dimension = new DimensionData(
                entry.key(), entry.value().data(), entry.value().json());
        var capturedTimelines = timelines;
        var json = JsonParser.parseString(dimension.json()).getAsJsonObject();
        return new DimensionData.Binding(dimension, () -> {
            var last = lastEnvironment;
            if (last != null
                    && last.entry() == entry
                    && last.data() == data
                    && last.timelines() == capturedTimelines
                    && last.timelineTags() == capturedTimelines.tags) {
                // One reuse covers the readable check and the apply after it; an unused build stays until the next one.
                lastEnvironment = null;
                return last.value();
            }
            var biomeAttributes = new HashMap<Integer, JsonObject>();
            var biomes = data.registries().get(BIOMES);
            for (int id = 0; id < biomes.size(); id++) {
                var received = biomes.get(id);
                String biome = view.biome(received.key(), dimension);
                var definition = view.biomeDefinition(
                        biome, biome.equals(received.key()) ? received.value() : receivedBiome(biome));
                if (definition == null) throw new IllegalArgumentException("Missing received biome " + biome);
                biomeAttributes.put(
                        id, attributes(JsonParser.parseString(definition.json()).getAsJsonObject()));
            }
            var environment = new EnvironmentData(
                    attributes(json), biomeAttributes, capturedTimelines.resolve(json.get("timelines")));
            lastEnvironment = new BuiltEnvironment(entry, data, capturedTimelines, capturedTimelines.tags, environment);
            return environment;
        });
    }

    private static JsonObject attributes(JsonObject definition) {
        return definition.has("attributes") ? definition.getAsJsonObject("attributes") : new JsonObject();
    }
}
