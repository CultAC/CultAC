package ac.cult.cultac.codec;

import ac.cult.cultac.protocol.*;
import ac.cult.cultac.protocol.data.*;
import ac.cult.cultac.protocol.wire.NbtSkipper;
import ac.cult.cultac.protocol.wire.RegistryValueCodec;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.shaded.vialib.ViaManagerImpl;
import ac.cult.shaded.vialib.api.data.MappingData;
import ac.cult.shaded.vialib.api.minecraft.RegistryType;
import ac.cult.shaded.vialib.api.minecraft.item.Item;
import ac.cult.shaded.vialib.api.protocol.ProtocolPathEntry;
import ac.cult.shaded.vialib.api.type.Type;
import ac.cult.shaded.vialib.api.type.Types;
import ac.cult.shaded.vialib.api.type.types.version.*;
import ac.cult.shaded.vialib.exception.InformativeException;
import ac.cult.shaded.vialib.nbt.tag.CompoundTag;
import ac.cult.shaded.vialib.protocol.packet.PacketWrapperImpl;
import ac.cult.shaded.vialib.rewriter.TagRewriter;
import ac.cult.shaded.vialib.util.Key;
import io.netty.buffer.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** One-time type initialization, then concurrent reads without private player connections. */
public final class PrivateCodecService implements WireValueDecoder {
    private final ViaManagerImpl manager;

    private record Versions(ProtocolVersion source, ProtocolVersion target) {}

    private final Map<Versions, ModelIdMappings> mappings = new ConcurrentHashMap<>();
    private static final int VERSIONS = ProtocolVersion.values().length;
    private static final int TAG_REGISTRY_COUNT = 4;
    private static final int TAG_CACHE_MAX_SIZE = 128;
    private static final int MAX_CACHED_TAG_ENTRIES = 4_096;
    private static final int MAX_CACHED_TAG_MEMBERS = 32_768;
    private static final int MAX_CACHED_TAG_SURVIVAL_KEYS = 64;
    private static final int[] EMPTY_INT_ARRAY = new int[0];
    private static final String[] EMPTY_STRING_ARRAY = new String[0];
    private static final String[][] EMPTY_STRING_MATRIX = new String[0][];
    /** {@link #mappings}' values by source and target ordinal, read before the map. */
    private final AtomicReferenceArray<ModelIdMappings> mappingsByOrdinal =
            new AtomicReferenceArray<>(VERSIONS * VERSIONS);

    private final Map<TagCacheKey, Map<String, List<String>>> tagCache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<TagCacheKey, Map<String, List<String>>> eldest) {
            return size() > TAG_CACHE_MAX_SIZE;
        }
    };
    private final AtomicReferenceArray<TagEmptinessSummary> tagEmptiness =
            new AtomicReferenceArray<>(TAG_REGISTRY_COUNT * VERSIONS * VERSIONS);
    private final Map<ProtocolVersion, PlayerTextCodec> playerText = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public PrivateCodecService() {
        manager = ModernProtocols.open();
    }

    /**
     * Via's cached protocol path, ordered from backend toward client for clientbound values. Via knows a version by
     * the one whose tables it reads; between two versions with the same tables there is nothing to translate.
     */
    private List<ProtocolPathEntry> path(ProtocolVersion source, ProtocolVersion target) {
        source = source.tables();
        target = target.tables();
        if (source == target) return List.of();
        var path = manager.getProtocolManager()
                .getProtocolPath(
                        ac.cult.shaded.vialib.api.protocol.version.ProtocolVersion.getProtocol(target.protocol()),
                        ac.cult.shaded.vialib.api.protocol.version.ProtocolVersion.getProtocol(source.protocol()));
        if (path == null) throw new ProtocolResolutionException("Missing Via path " + source + " -> " + target);
        return path.reversed();
    }

    @Override
    public ModelIdMappings mappings(ProtocolVersion source, ProtocolVersion target) {
        checkOpen();
        if (source == null || target == null) return computeMappings(source, target);
        // Versions with the same tables have one mapping.
        source = source.tables();
        target = target.tables();
        int slot = source.ordinal() * VERSIONS + target.ordinal();
        var known = mappingsByOrdinal.get(slot);
        if (known != null) return known;
        var computed = computeMappings(source, target);
        mappingsByOrdinal.compareAndSet(slot, null, computed);
        return computed;
    }

    private ModelIdMappings computeMappings(ProtocolVersion source, ProtocolVersion target) {
        return mappings.computeIfAbsent(new Versions(source, target), versions -> {
            var original = ModelRegistryData.load(source);
            var destination = ModelRegistryData.load(target);
            var path = path(source, target);
            var ids = new HashMap<String, int[]>();
            for (var key : List.of("blockstates", "blocks", "items", "entities", "sounds")) {
                String registry = switch (key) {
                    case "blocks" -> "minecraft:block";
                    case "items" -> "minecraft:item";
                    case "entities" -> "minecraft:entity_type";
                    default -> "minecraft:sound_event";
                };
                int count = key.equals("blockstates")
                        ? original.blockStates().size()
                        : original.registry(registry).size();
                int targetCount = key.equals("blockstates")
                        ? destination.blockStates().size()
                        : destination.registry(registry).size();
                var values = new int[count];
                for (int id = 0; id < count; id++) {
                    int mapped = id;
                    for (var edge : path) {
                        if (mapped == -1) break; // Removed members never enter the following edge.
                        MappingData data = edge.protocol().getMappingData();
                        if (data == null) continue;
                        mapped = switch (key) {
                            case "blockstates" ->
                                data.getBlockStateMappings() == null ? mapped : data.getNewBlockStateId(mapped);
                            case "blocks" -> data.getBlockMappings() == null ? mapped : data.getNewBlockId(mapped);
                            case "items" -> data.getItemMappings() == null ? mapped : data.getNewItemId(mapped);
                            case "entities" ->
                                data.getEntityMappings() == null
                                        ? mapped
                                        : data.getEntityMappings().getNewId(mapped);
                            default -> data.getSoundMappings() == null ? mapped : data.getNewSoundId(mapped);
                        };
                    }
                    int minimum = key.equals("blocks") || key.equals("entities") ? -1 : 0;
                    if (mapped < minimum || mapped >= targetCount)
                        throw new ProtocolResolutionException("Invalid Via " + key + " mapping " + source + " -> "
                                + target + ": " + id + " -> " + mapped);
                    values[id] = mapped;
                }
                ids.put(key, values);
            }
            return new ModelIdMappings(ids);
        });
    }

    private static final class TagEmptinessSummary {
        final boolean emptyInputIsEmpty;
        final boolean registryRemoved;
        final RegistryType type;
        final List<ProtocolPathEntry> edges;
        final Map<String, Boolean> keySurvives = new ConcurrentHashMap<>();

        TagEmptinessSummary(
                boolean emptyInputIsEmpty, boolean registryRemoved, RegistryType type, List<ProtocolPathEntry> edges) {
            this.emptyInputIsEmpty = emptyInputIsEmpty;
            this.registryRemoved = registryRemoved;
            this.type = type;
            this.edges = edges;
        }
    }

    private static final class TagCacheKey {
        private final String registry;
        private final ProtocolVersion source;
        private final ProtocolVersion client;
        private final ProtocolVersion target;
        private final int hash;
        // Lookup keys borrow the caller's map without copying; stored keys own flat immutable arrays.
        private final Map<String, List<String>> lookup;
        private final String[] keys;
        private final String[][] members;

        private TagCacheKey(
                String registry,
                ProtocolVersion source,
                ProtocolVersion client,
                ProtocolVersion target,
                Map<String, List<String>> lookup) {
            this.registry = registry;
            this.source = source;
            this.client = client;
            this.target = target;
            this.lookup = lookup;
            this.keys = null;
            this.members = null;
            int h = registry.hashCode();
            h = 31 * h + source.ordinal();
            h = 31 * h + client.ordinal();
            h = 31 * h + target.ordinal();
            h = 31 * h + lookup.size();
            for (var entry : lookup.entrySet()) {
                h = 31 * h + Objects.hashCode(entry.getKey());
                List<String> list = entry.getValue();
                if (list == null) {
                    h = 31 * h;
                } else {
                    int n = list.size();
                    h = 31 * h + n;
                    if (list instanceof RandomAccess) {
                        for (int i = 0; i < n; i++) h = 31 * h + Objects.hashCode(list.get(i));
                    } else {
                        for (String member : list) h = 31 * h + Objects.hashCode(member);
                    }
                }
            }
            this.hash = h;
        }

        private TagCacheKey(
                String registry,
                ProtocolVersion source,
                ProtocolVersion client,
                ProtocolVersion target,
                int hash,
                String[] keys,
                String[][] members) {
            this.registry = registry;
            this.source = source;
            this.client = client;
            this.target = target;
            this.hash = hash;
            this.lookup = null;
            this.keys = keys;
            this.members = members;
        }

        TagCacheKey snapshot() {
            int size = lookup.size();
            if (size > MAX_CACHED_TAG_ENTRIES) return null;
            var copiedKeys = size == 0 ? EMPTY_STRING_ARRAY : new String[size];
            var copiedMembers = size == 0 ? EMPTY_STRING_MATRIX : new String[size][];
            int totalMembers = 0;
            int i = 0;
            for (var entry : lookup.entrySet()) {
                List<String> list = entry.getValue();
                int count = list.size();
                totalMembers += count;
                if (totalMembers > MAX_CACHED_TAG_MEMBERS) return null;
                copiedKeys[i] = entry.getKey();
                if (count == 0) {
                    copiedMembers[i] = EMPTY_STRING_ARRAY;
                } else {
                    var array = new String[count];
                    if (list instanceof RandomAccess) {
                        for (int j = 0; j < count; j++) array[j] = list.get(j);
                    } else {
                        int j = 0;
                        for (String member : list) array[j++] = member;
                    }
                    copiedMembers[i] = array;
                }
                i++;
            }
            return new TagCacheKey(registry, source, client, target, hash, copiedKeys, copiedMembers);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof TagCacheKey other)) return false;
            if (hash != other.hash
                    || source != other.source
                    || client != other.client
                    || target != other.target
                    || !registry.equals(other.registry)) return false;
            if (keys != null && other.keys != null) {
                if (keys.length != other.keys.length) return false;
                for (int i = 0; i < keys.length; i++) {
                    if (!keys[i].equals(other.keys[i]) || !Arrays.equals(members[i], other.members[i])) return false;
                }
                return true;
            }
            if (lookup != null && other.keys != null) return mapEqualsArrays(lookup, other.keys, other.members);
            if (keys != null && other.lookup != null) return mapEqualsArrays(other.lookup, keys, members);
            return mapsEqualInOrder(lookup, other.lookup);
        }

        private static boolean mapEqualsArrays(Map<String, List<String>> map, String[] keys, String[][] members) {
            if (map.size() != keys.length) return false;
            int i = 0;
            for (var entry : map.entrySet()) {
                if (!keys[i].equals(entry.getKey())) return false;
                if (!listEqualsArray(entry.getValue(), members[i])) return false;
                i++;
            }
            return true;
        }

        private static boolean listEqualsArray(List<String> list, String[] array) {
            if (list == null || list.size() != array.length) return false;
            if (list instanceof RandomAccess) {
                for (int i = 0; i < array.length; i++) {
                    if (!array[i].equals(list.get(i))) return false;
                }
                return true;
            }
            int i = 0;
            for (String member : list) {
                if (!array[i++].equals(member)) return false;
            }
            return true;
        }

        private static boolean mapsEqualInOrder(Map<String, List<String>> left, Map<String, List<String>> right) {
            if (left.size() != right.size()) return false;
            var leftIt = left.entrySet().iterator();
            var rightIt = right.entrySet().iterator();
            while (leftIt.hasNext()) {
                var a = leftIt.next();
                var b = rightIt.next();
                if (!Objects.equals(a.getKey(), b.getKey()) || !Objects.equals(a.getValue(), b.getValue()))
                    return false;
            }
            return true;
        }
    }

    private static int tagRegistryIndex(String registry) {
        return switch (registry) {
            case "minecraft:block" -> 0;
            case "minecraft:item" -> 1;
            case "minecraft:fluid" -> 2;
            case "minecraft:entity_type" -> 3;
            default -> -1;
        };
    }

    @Override
    public Map<String, List<String>> tags(
            String registry,
            Map<String, List<String>> tags,
            ProtocolVersion source,
            ProtocolVersion client,
            ProtocolVersion target) {
        checkOpen();
        if (tagRegistryIndex(registry) < 0)
            throw new IllegalArgumentException("Unsupported action tag registry " + registry);
        if (sameTables(source, client) && sameTables(client, target))
            return Collections.unmodifiableMap(new LinkedHashMap<>(tags));
        Objects.requireNonNull(source);
        Objects.requireNonNull(client);
        Objects.requireNonNull(target);
        source = source.tables();
        client = client.tables();
        target = target.tables();
        Objects.requireNonNull(tags);
        if (tags.size() > MAX_CACHED_TAG_ENTRIES) return computeTags(registry, tags, source, client, target);
        var lookup = new TagCacheKey(registry, source, client, target, tags);
        Map<String, List<String>> cached;
        synchronized (tagCache) {
            cached = tagCache.get(lookup);
        }
        if (cached != null) return cached;
        var computed = computeTags(registry, tags, source, client, target);
        var stored = lookup.snapshot();
        if (stored == null) return computed;
        synchronized (tagCache) {
            if (closed) return computed;
            var existing = tagCache.get(stored);
            if (existing != null) return existing;
            tagCache.put(stored, computed);
            return computed;
        }
    }

    private Map<String, List<String>> computeTags(
            String registry,
            Map<String, List<String>> tags,
            ProtocolVersion source,
            ProtocolVersion client,
            ProtocolVersion target) {
        String stripped = Key.stripMinecraftNamespace(registry);
        var type = RegistryType.getByKey(stripped);
        var original = ModelRegistryData.load(source).registry(registry);
        var destination = ModelRegistryData.load(target).registry(registry);
        // Only typed tag values enter this wrapper. No connection, packet translation or sends.
        var wrapper = new PacketWrapperImpl(-1, null, null);
        wrapper.write(Types.VAR_INT, tags.size());
        for (var entry : tags.entrySet()) {
            wrapper.write(Types.STRING, Key.namespaced(entry.getKey()));
            List<String> members = entry.getValue();
            int count = members.size();
            int[] ids = count == 0 ? EMPTY_INT_ARRAY : new int[count];
            if (members instanceof RandomAccess) {
                for (int i = 0; i < count; i++) {
                    String member = members.get(i);
                    int id = original.id(Key.namespaced(member));
                    if (id < 0) throw new ProtocolResolutionException("Unknown " + registry + " tag member " + member);
                    ids[i] = id;
                }
            } else {
                int i = 0;
                for (String member : members) {
                    int id = original.id(Key.namespaced(member));
                    if (id < 0) throw new ProtocolResolutionException("Unknown " + registry + " tag member " + member);
                    ids[i++] = id;
                }
            }
            wrapper.write(Types.VAR_INT_ARRAY_PRIMITIVE, ids);
        }
        wrapper.resetReader();
        var edges = new ArrayList<>(path(source, client));
        edges.addAll(path(client, target));
        try {
            for (var edge : edges) {
                var rewriter = (TagRewriter<?>) edge.protocol().getTagRewriter();
                if (rewriter == null)
                    throw new ProtocolResolutionException("Missing Via tag rewriter "
                            + edge.protocol().getClass().getName());
                if (rewriter.shouldRemoveRegistry(stripped)) {
                    wrapper = new PacketWrapperImpl(-1, null, null);
                    wrapper.write(Types.VAR_INT, 0);
                } else rewriter.handle(wrapper, type);
                wrapper.resetReader();
            }
            int size = wrapper.read(Types.VAR_INT);
            if (size == 0) return Collections.emptyMap();
            var result = LinkedHashMap.<String, List<String>>newLinkedHashMap(size);
            for (int index = 0; index < size; index++) {
                String key = Key.namespaced(wrapper.read(Types.STRING));
                int[] mapped = wrapper.read(Types.VAR_INT_ARRAY_PRIMITIVE);
                List<String> members;
                if (mapped.length == 0) {
                    members = List.of();
                } else {
                    var resolved = new String[mapped.length];
                    for (int i = 0; i < mapped.length; i++) resolved[i] = destination.name(mapped[i]);
                    members = List.of(resolved);
                }
                // Native tag decoding retains the last occurrence's value and position.
                result.remove(key);
                result.put(key, members);
            }
            return Collections.unmodifiableMap(result);
        } catch (InformativeException failure) {
            throw new ProtocolResolutionException("Cannot project Via tags for " + registry, failure);
        }
    }

    /** Whether projecting {@code tagKeys} (with valid source members) from {@code source} to {@code client} is empty. */
    public boolean tagsEmpty(String registry, Set<String> tagKeys, ProtocolVersion source, ProtocolVersion client) {
        checkOpen();
        int registryIndex = tagRegistryIndex(registry);
        if (registryIndex < 0) throw new IllegalArgumentException("Unsupported action tag registry " + registry);
        Objects.requireNonNull(tagKeys);
        if (sameTables(source, client)) return tagKeys.isEmpty();
        Objects.requireNonNull(source);
        Objects.requireNonNull(client);
        source = source.tables();
        client = client.tables();
        var summary = tagEmptinessSummary(registry, registryIndex, source, client);
        if (!summary.emptyInputIsEmpty) return false;
        if (tagKeys.isEmpty() || summary.registryRemoved) return true;
        String stripped = Key.stripMinecraftNamespace(registry);
        for (String key : tagKeys) {
            Boolean cached = summary.keySurvives.get(key);
            if (cached != null) {
                if (cached) return false;
                continue;
            }
            boolean survives = countProjectedTags(registry, stripped, summary.type, summary.edges, key) > 0;
            if (summary.keySurvives.size() < MAX_CACHED_TAG_SURVIVAL_KEYS) {
                summary.keySurvives.putIfAbsent(key, survives);
            }
            if (survives) return false;
        }
        return true;
    }

    private TagEmptinessSummary tagEmptinessSummary(
            String registry, int registryIndex, ProtocolVersion source, ProtocolVersion client) {
        int slot = (registryIndex * VERSIONS + source.ordinal()) * VERSIONS + client.ordinal();
        var cached = tagEmptiness.get(slot);
        if (cached != null) return cached;
        String stripped = Key.stripMinecraftNamespace(registry);
        var type = RegistryType.getByKey(stripped);
        var edges = path(source, client);
        boolean emptyInputIsEmpty = countProjectedTags(registry, stripped, type, edges, null) == 0;
        boolean registryRemoved =
                emptyInputIsEmpty && countProjectedTags(registry, stripped, type, edges, "cult:__empty_probe__") == 0;
        var computed = new TagEmptinessSummary(emptyInputIsEmpty, registryRemoved, type, edges);
        if (!closed && tagEmptiness.compareAndSet(slot, null, computed)) return computed;
        var existing = tagEmptiness.get(slot);
        return existing != null ? existing : computed;
    }

    private int countProjectedTags(
            String registry, String stripped, RegistryType type, List<ProtocolPathEntry> edges, String singleKey) {
        var wrapper = new PacketWrapperImpl(-1, null, null);
        if (singleKey == null) {
            wrapper.write(Types.VAR_INT, 0);
        } else {
            wrapper.write(Types.VAR_INT, 1);
            wrapper.write(Types.STRING, Key.namespaced(singleKey));
            wrapper.write(Types.VAR_INT_ARRAY_PRIMITIVE, EMPTY_INT_ARRAY);
        }
        wrapper.resetReader();
        try {
            for (var edge : edges) {
                var rewriter = (TagRewriter<?>) edge.protocol().getTagRewriter();
                if (rewriter == null)
                    throw new ProtocolResolutionException("Missing Via tag rewriter "
                            + edge.protocol().getClass().getName());
                if (rewriter.shouldRemoveRegistry(stripped)) {
                    wrapper = new PacketWrapperImpl(-1, null, null);
                    wrapper.write(Types.VAR_INT, 0);
                } else rewriter.handle(wrapper, type);
                wrapper.resetReader();
            }
            return wrapper.read(Types.VAR_INT);
        } catch (InformativeException failure) {
            throw new ProtocolResolutionException("Cannot project Via tags for " + registry, failure);
        }
    }

    static VersionedTypesHolder types(ProtocolVersion version) {
        return switch (version) {
            case V1_21_3 -> VersionedTypes.V1_21_2;
            case V1_21_4 -> VersionedTypes.V1_21_4;
            case V1_21_5 -> VersionedTypes.V1_21_5;
            case V1_21_6, V1_21_7 -> VersionedTypes.V1_21_6;
            case V1_21_9 -> VersionedTypes.V1_21_9;
            case V1_21_11 -> VersionedTypes.V1_21_11;
            case V26_1 -> VersionedTypes.V26_1;
            case V26_2 -> VersionedTypes.V26_2;
            case V26_3 -> VersionedTypes.V26_3;
            case V26_4, V26_4_1 -> Protocol26_3To26_4.TYPES;
        };
    }

    /** Whether nothing is translated between the two: one version, or two that read the same tables. */
    private static boolean sameTables(ProtocolVersion first, ProtocolVersion second) {
        return first == second || first != null && second != null && first.tables() == second.tables();
    }

    private void checkOpen() {
        if (closed) throw new IllegalStateException("Value codecs are closed");
    }

    @Override
    public void writeComponent(
            ProtocolVersion version, ByteBuf output, String component, byte[] value, Registries registries) {
        checkOpen();
        int id = ModelRegistryData.load(version)
                .registry("minecraft:data_component_type")
                .id(component);
        var key = id < 0 ? null : types(version).structuredData().key(id);
        if (key == null) throw new ProtocolResolutionException("Unknown component in " + version + ": " + component);
        var input = Unpooled.wrappedBuffer(value);
        try {
            var tag = Types.TAG.read(input);
            if (input.isReadable()) throw new ProtocolResolutionException("Unread component NBT: " + component);
            ComponentWrites.write(output, key, tag, version, registries);
        } finally {
            input.release();
        }
    }

    private record ItemInput(Item item, byte[] patch) {}

    @Override
    public ItemValue item(ProtocolVersion version, ByteBuf input, boolean creative, Registries registries) {
        var decoded = readItem(version, input, creative);
        return item(decoded.item(), registries, version, decoded.patch());
    }

    @Override
    public <T> DecodedItem<T> item(
            ProtocolVersion version, ByteBuf input, boolean creative, Registries registries, NbtFactory<T> factory) {
        var decoded = readItem(version, input, creative);
        return item(decoded.item(), registries, version, decoded.patch(), factory);
    }

    @Override
    public <T, R> R item(
            ProtocolVersion version,
            ByteBuf input,
            Registries registries,
            NbtFactory<T> factory,
            ItemReuse<T, R> reuse) {
        checkOpen();
        R reused = reuse.reuse(input);
        if (reused != null) return reused;
        var type = types(version);
        var scan = ArrayReadView.of(input);
        var scanned = ScannedComponents.of(type.item(), type.structuredData());
        if (scanned == null) ItemStructureGuard.scanItemStack(type, version, scan, false);
        else ItemStructureGuard.scanItemStack(type, version, scan, scanned);
        int start = input.readerIndex(), end = scan.readerIndex();
        var decoded = readScanned(scanned == null ? type.item() : scanned.item(), input, false);
        return reuse.decoded(item(decoded.item(), registries, version, decoded.patch(), factory), input, start, end);
    }

    @Override
    public ItemValue itemOnly(ProtocolVersion version, ByteBuf input) {
        checkOpen();
        var scan = ArrayReadView.of(input);
        ItemStructureGuard.scanItemStack(types(version), version, scan, false);
        int count = Wire.readVarInt(input), id = count <= 0 ? 0 : Wire.readVarInt(input);
        input.readerIndex(scan.readerIndex());
        return id == 0 ? new ItemValue(0, 0, null) : new ItemValue(id, count, null);
    }

    private ItemInput readItem(ProtocolVersion version, ByteBuf input, boolean creative) {
        checkOpen();
        var type = types(version);
        boolean lengthPrefixed = creative && version.atLeast(ProtocolVersion.V1_21_5);
        // The structure budget runs on a view: an oversized item must never reach the readers below.
        ItemStructureGuard.scanItemStack(type, version, ArrayReadView.of(input), lengthPrefixed);
        // 1.21.5 introduced the length-prefixed creative component codec.
        return readScanned(lengthPrefixed ? type.lengthPrefixedItem() : type.item(), input, creative);
    }

    private static ItemInput readScanned(Type<Item> reader, ByteBuf input, boolean creative) {
        int start = input.readerIndex();
        Item item = reader.read(input);
        // Keep the creative count domain used by the inventory view. The backend
        // validates persistent fields of unused components on the original frame.
        if (creative && item != null && !item.isEmpty() && item.amount() > 99)
            throw new MalformedPacketException("Creative item count exceeds 99");
        if (creative || item == null || item.isEmpty()) return new ItemInput(item, null);
        // Trusted stacks frame count and item ID separately from the component patch.
        // Slot corrections can change the count and resend this patch untouched.
        var header = ArrayReadView.duplicate(input).readerIndex(start);
        Types.VAR_INT.readPrimitive(header);
        Types.VAR_INT.readPrimitive(header);
        return new ItemInput(
                item, ByteBufUtil.getBytes(input, header.readerIndex(), input.readerIndex() - header.readerIndex()));
    }

    private ItemValue item(Item item, Registries registries, ProtocolVersion version) {
        return item(item, registries, version, null);
    }

    private ItemValue item(Item item, Registries registries, ProtocolVersion version, byte[] wirePatch) {
        if (item == null || item.isEmpty()) return new ItemValue(0, 0, null);
        var context = new ValueContext(registries, version, mappings(version, ProtocolVersion.MODEL));
        var values = ComponentValues.components(item, context);
        ByteBuf output = Unpooled.buffer();
        try {
            Types.COMPOUND_TAG.write(output, values.patch());
            byte[] components = ByteBufUtil.getBytes(output);
            byte[] layoutBytes = null;
            var layouts = values.layouts();
            if (layouts != null && !layouts.isEmpty()) {
                output.clear();
                Types.COMPOUND_TAG.write(output, layouts);
                layoutBytes = ByteBufUtil.getBytes(output);
            }
            // Via's component writers preserve fields that the persistent NBT codec omits.
            var encodings = values.encodings(scratchCapacity(wirePatch));
            return new ItemValue(
                    item.identifier(),
                    item.amount(),
                    components,
                    layoutBytes,
                    encodings,
                    wirePatch == null
                            ? null
                            : ComponentEncoding.adopting(
                                    version.protocol(), wirePatch, context.references(), Map.of()));
        } finally {
            output.release();
        }
    }

    private <T> DecodedItem<T> item(
            Item item, Registries registries, ProtocolVersion version, byte[] wirePatch, NbtFactory<T> factory) {
        if (item == null || item.isEmpty()) return new DecodedItem<>(0, 0, null, null, Map.of(), null);
        if (item.dataContainer().data().isEmpty()) {
            return new DecodedItem<>(
                    item.identifier(),
                    item.amount(),
                    factory.compound(Map.of()),
                    null,
                    Map.of(),
                    wirePatch == null
                            ? null
                            : ComponentEncoding.adopting(version.protocol(), wirePatch, Map.of(), Map.of()));
        }
        var context = new ValueContext(registries, version, mappings(version, ProtocolVersion.MODEL));
        var values = ComponentValues.components(item, context);
        var encodings = values.encodings(scratchCapacity(wirePatch));
        var layouts = values.layouts();
        return new DecodedItem<>(
                item.identifier(),
                item.amount(),
                PortableNbt.read(values.patch(), factory),
                layouts == null || layouts.isEmpty() ? null : PortableNbt.read(layouts, factory),
                encodings,
                wirePatch == null
                        ? null
                        : ComponentEncoding.adopting(version.protocol(), wirePatch, context.references(), Map.of()));
    }

    /** A capacity hint for the encodings scratch: the patch length when known, else netty's default. */
    private static int scratchCapacity(byte[] wirePatch) {
        return wirePatch == null ? 256 : wirePatch.length;
    }

    @Override
    public HashedItemValue hashedItem(ProtocolVersion version, ByteBuf input) {
        checkOpen();
        var item = Types.HASHED_ITEM.read(input);
        if (item.isEmpty()) return new HashedItemValue(0, 0, Set.of(), Set.of());
        return new HashedItemValue(
                item.identifier(), item.amount(), item.dataHashesById().keySet(), item.removedDataIds());
    }

    @Override
    public ItemValue itemCost(ProtocolVersion version, ByteBuf input, boolean optional, Registries registries) {
        checkOpen();
        var types = types(version);
        ItemStructureGuard.scanItemCost(types, version, ArrayReadView.of(input), optional);
        return item((optional ? types.optionalItemCost() : types.itemCost()).read(input), registries, version);
    }

    @Override
    public <T> DecodedItem<T> itemCost(
            ProtocolVersion version, ByteBuf input, boolean optional, Registries registries, NbtFactory<T> factory) {
        checkOpen();
        var types = types(version);
        ItemStructureGuard.scanItemCost(types, version, ArrayReadView.of(input), optional);
        return item(
                (optional ? types.optionalItemCost() : types.itemCost()).read(input),
                registries,
                version,
                null,
                factory);
    }

    record MetadataTypes(
            int floatingPoint,
            int pose,
            int optionalInt,
            int painting,
            int particle,
            int particles,
            int optionalUuid) {}

    private static final AtomicReferenceArray<MetadataTypes> METADATA_TYPES =
            new AtomicReferenceArray<>(ProtocolVersion.values().length);

    private static MetadataTypes metadataTypes(ProtocolVersion version) {
        int slot = version.ordinal();
        var cached = METADATA_TYPES.get(slot);
        if (cached != null) return cached;
        var computed = metadataTypes(types(version));
        return METADATA_TYPES.compareAndSet(slot, null, computed) ? computed : METADATA_TYPES.get(slot);
    }

    static MetadataTypes metadataTypes(VersionedTypesHolder types) {
        return switch (types.entityDataTypes()) {
            case ac.cult.shaded.vialib.api.minecraft.entitydata.types.EntityDataTypes1_21_2 values ->
                new MetadataTypes(
                        values.floatType.typeId(),
                        values.poseType.typeId(),
                        values.optionalVarIntType.typeId(),
                        values.paintingVariantType.typeId(),
                        values.particleType.typeId(),
                        values.particlesType.typeId(),
                        values.optionalUUIDType.typeId());
            case ac.cult.shaded.vialib.api.minecraft.entitydata.types.EntityDataTypes1_21_5 values ->
                new MetadataTypes(
                        values.floatType.typeId(),
                        values.poseType.typeId(),
                        values.optionalVarIntType.typeId(),
                        values.paintingVariantType.typeId(),
                        values.particleType.typeId(),
                        values.particlesType.typeId(),
                        values.optionalUUIDType.typeId());
            case ac.cult.shaded.vialib.api.minecraft.entitydata.types.EntityDataTypes1_21_9 values ->
                new MetadataTypes(
                        values.floatType.typeId(),
                        values.poseType.typeId(),
                        values.optionalVarIntType.typeId(),
                        values.paintingVariantType.typeId(),
                        values.particleType.typeId(),
                        values.particlesType.typeId(),
                        values.optionalUUIDType.typeId());
            case ac.cult.shaded.vialib.api.minecraft.entitydata.types.EntityDataTypes1_21_11 values ->
                new MetadataTypes(
                        values.floatType.typeId(),
                        values.poseType.typeId(),
                        values.optionalVarIntType.typeId(),
                        values.paintingVariantType.typeId(),
                        values.particleType.typeId(),
                        values.particlesType.typeId(),
                        values.optionalUUIDType.typeId());
            case ac.cult.shaded.vialib.api.minecraft.entitydata.types.EntityDataTypes26_1 values ->
                new MetadataTypes(
                        values.floatType.typeId(),
                        values.poseType.typeId(),
                        values.optionalVarIntType.typeId(),
                        values.paintingVariantType.typeId(),
                        values.particleType.typeId(),
                        values.particlesType.typeId(),
                        values.optionalUUIDType.typeId());
            case ac.cult.shaded.vialib.api.minecraft.entitydata.types.EntityDataTypes26_3 values ->
                new MetadataTypes(
                        values.floatType.typeId(),
                        values.poseType.typeId(),
                        values.optionalVarIntType.typeId(),
                        values.paintingVariantType.typeId(),
                        values.particleType.typeId(),
                        values.particlesType.typeId(),
                        values.optionalUUIDType.typeId());
            default -> throw new IllegalStateException("Unsupported entity metadata schema");
        };
    }

    @Override
    public int floatSerializer(ProtocolVersion version) {
        return metadataTypes(version).floatingPoint();
    }

    @Override
    public List<MetadataValue> metadata(ProtocolVersion version, ByteBuf input, Registries registries) {
        return metadata(version, input, registries, null);
    }

    @Override
    public <T> List<MetadataValue> metadata(
            ProtocolVersion version, ByteBuf input, Registries registries, NbtFactory<T> factory) {
        var values = new MetadataValues();
        metadata(version, input, registries, factory, values);
        return values.list();
    }

    private static final class MetadataValues implements MetadataSink {
        private MetadataValue first, second;
        private ArrayList<MetadataValue> result;

        @Override
        public void accept(int index, String kind, Object value, int offset, int length) {
            var decoded = new MetadataValue(index, kind, value, offset, length);
            if (first == null) first = decoded;
            else if (second == null) second = decoded;
            else {
                if (result == null) {
                    result = new ArrayList<>();
                    result.add(first);
                    result.add(second);
                }
                result.add(decoded);
            }
        }

        List<MetadataValue> list() {
            if (result != null) return List.copyOf(result);
            if (second != null) return List.of(first, second);
            return first != null ? List.of(first) : List.of();
        }
    }

    @Override
    public <T> void metadata(
            ProtocolVersion version, ByteBuf input, Registries registries, NbtFactory<T> factory, MetadataSink sink) {
        checkOpen();
        var types = types(version);
        var serializers = metadataTypes(version);
        int pose = serializers.pose(), optional = serializers.optionalInt();
        int optionalUuid = serializers.optionalUuid();
        int painting = serializers.painting();
        int particle = serializers.particle(), particles = serializers.particles();
        var values = types.entityDataTypes().values();
        for (int index; (index = input.readUnsignedByte()) != 255; ) {
            int start = input.readerIndex() - 1;
            int id = Types.VAR_INT.readPrimitive(input);
            if (id < 0 || id >= values.length) throw new MalformedPacketException("Unknown metadata serializer " + id);
            String kind = "unused";
            if (id == 0 || id == 1 || id == 2 || id == 3 || id == 8) kind = "value";
            else if (id == pose) kind = "pose";
            else if (id == optional) kind = "optional_int";
            else if (id == optionalUuid) kind = "optional_uuid";
            else if (id == 7) kind = "item";
            else if (id == 12) kind = "direction";
            else if (id == painting) kind = "painting_variant";
            else if (id == 11) kind = "optional_position";
            else if (id == particle) kind = "particle";
            else if (id == particles) kind = "particles";
            Object value = null;
            if (kind.equals("unused")) {
                skipUnusedMetadata(input, values[id].type());
            } else if (kind.equals("particle")) {
                skipParticle(version, types, input);
            } else if (kind.equals("particles")) {
                skipParticles(version, types, input);
            } else if (kind.equals("painting_variant")) {
                // Via's PaintingVariant.TYPE1_21_2 framing is shared by all supported versions.
                int reference = Types.VAR_INT.readPrimitive(input) - 1;
                if (reference != -1) value = registries.name("minecraft:painting_variant", reference);
                else {
                    value = new int[] {Types.VAR_INT.readPrimitive(input), Types.VAR_INT.readPrimitive(input)};
                    skipUnusedMetadata(input, Types.STRING); // Asset ID does not affect the bounds.
                    skipUnusedMetadata(input, Types.TRUSTED_OPTIONAL_TAG); // Title.
                    skipUnusedMetadata(input, Types.TRUSTED_OPTIONAL_TAG); // Author.
                }
            } else if (kind.equals("item")) {
                var scan = ArrayReadView.of(input);
                var scanned = values[id].type() == types.item()
                        ? ScannedComponents.of(types.item(), types.structuredData())
                        : null;
                if (scanned == null) ItemStructureGuard.scanItemStack(types, version, scan, false);
                else ItemStructureGuard.scanItemStack(types, version, scan, scanned);
                value = scanned == null || factory == null ? null : componentless(input, factory);
                if (value == null) {
                    var item = (Item) (scanned == null ? values[id].type() : scanned.item()).read(input);
                    value = factory == null
                            ? item(item, registries, version)
                            : item(item, registries, version, null, factory);
                }
            } else {
                value = values[id].type().read(input);
                if (kind.equals("optional_position") && value != null) {
                    var position = (ac.cult.shaded.vialib.api.minecraft.BlockPosition) value;
                    value = new int[] {position.x(), position.y(), position.z()};
                }
            }
            sink.accept(index, kind, value, start, input.readerIndex() - start);
        }
    }

    /**
     * The stack at {@code input}'s reader index, which the structure scan accepted in {@code ItemType1_20_5} framing,
     * consumed and decoded as {@link #item(Item, Registries, ProtocolVersion, byte[], NbtFactory)} decodes it, when it
     * is empty or has no component patch; null, consuming nothing, for any other stack.
     */
    private static <T> DecodedItem<T> componentless(ByteBuf input, NbtFactory<T> factory) {
        int start = input.readerIndex();
        int count = Wire.readVarInt(input);
        if (count <= 0) return new DecodedItem<>(0, 0, null, null, Map.of(), null);
        int id = Wire.readVarInt(input);
        if (Wire.readVarInt(input) == 0 && Wire.readVarInt(input) == 0)
            return id == 0
                    ? new DecodedItem<>(0, 0, null, null, Map.of(), null)
                    : new DecodedItem<>(id, count, factory.compound(Map.of()), null, Map.of(), null);
        input.readerIndex(start);
        return null;
    }

    /** Metadata batches may hold this many particles; vanilla sends a handful. */
    private static final int MAX_METADATA_PARTICLES = 1024;

    private static final Map<ProtocolVersion, Integer> ITEM_PARTICLES = new ConcurrentHashMap<>();

    static int itemParticle(ProtocolVersion version) {
        return ITEM_PARTICLES.computeIfAbsent(
                version,
                value -> ModelRegistryData.load(value)
                        .registry("minecraft:particle_type")
                        .id("minecraft:item"));
    }

    /**
     * The item particle embeds a full stack, so it is consumed by the structure budget instead
     * of the particle reader. Every other particle consumes bounded arguments through that reader.
     */
    private static void skipParticle(ProtocolVersion version, VersionedTypesHolder types, ByteBuf input) {
        var probe = input.duplicate();
        if (Wire.readVarInt(probe) == itemParticle(version)) {
            Wire.readVarInt(input); // Consume the type the probe matched.
            ItemStructureGuard.scanItemStack(types, version, input, false);
        } else {
            types.particle().read(input);
        }
    }

    private static void skipParticles(ProtocolVersion version, VersionedTypesHolder types, ByteBuf input) {
        int count = Wire.readVarInt(input);
        if (count < 0) throw new MalformedPacketException("Negative metadata particle count");
        if (count > MAX_METADATA_PARTICLES)
            throw new PacketResourceLimitException(
                    "Metadata particle count " + count + " exceeds " + MAX_METADATA_PARTICLES);
        for (int index = 0; index < count; index++) skipParticle(version, types, input);
    }

    /** Only traverse unused fields; retain their bytes for the health/hand metadata rewrites. */
    private static void skipUnusedMetadata(ByteBuf input, Type<?> type) {
        if (type == Types.VAR_INT) Types.VAR_INT.readPrimitive(input);
        else if (type == Types.VAR_LONG) Types.VAR_LONG.readPrimitive(input);
        else if (type == Types.STRING) input.skipBytes(Wire.readLength(input, Wire.MAX_STRING_LENGTH * 3));
        else if (type == Types.ROTATIONS || type == Types.VECTOR3F) input.skipBytes(12);
        else if (type == Types.QUATERNION) input.skipBytes(16);
        else if (type == Types.BLOCK_POSITION1_14) input.skipBytes(8);
        else if (type == Types.OPTIONAL_UUID) {
            if (input.readBoolean()) input.skipBytes(16);
        } else if (type == Types.OPTIONAL_GLOBAL_POSITION) {
            if (input.readBoolean()) {
                skipUnusedMetadata(input, Types.STRING); // Dimension identifier.
                input.skipBytes(8);
            }
        } else if (type == Types.VILLAGER_DATA) {
            Types.VAR_INT.readPrimitive(input);
            Types.VAR_INT.readPrimitive(input);
            Types.VAR_INT.readPrimitive(input);
        } else if (type == Types.TRUSTED_TAG || type == Types.COMPOUND_TAG) NbtSkipper.skip(input, 512);
        else if (type == Types.TRUSTED_OPTIONAL_TAG) {
            if (input.readBoolean()) NbtSkipper.skip(input, 512);
        } else type.read(input); // Via supplies boundaries for particle arguments and other complex values.
    }

    @Override
    public PlayerTextCodec playerText(ProtocolVersion version) {
        checkOpen();
        return playerText.computeIfAbsent(version, PlayerTextValues::new);
    }

    @Override
    public RegistryValues registry(ByteBuf input) {
        checkOpen();
        return RegistryValueCodec.read(input);
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            // ModernProtocols caches only read-only mappings/types for the plugin lifetime.
            // Its workers are stopped after initialization; each facade owns its own cache.
            mappings.clear();
            for (int i = 0; i < mappingsByOrdinal.length(); i++) mappingsByOrdinal.set(i, null);
            synchronized (tagCache) {
                tagCache.clear();
            }
            for (int i = 0; i < tagEmptiness.length(); i++) tagEmptiness.set(i, null);
        }
    }
}
