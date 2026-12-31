package ac.cult.cultac.protocol;

import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.Packets;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** One eagerly validated runtime per exact server protocol. */
public final class ProtocolRuntime {
    private final ProtocolData data;
    private final List<PacketType<?>> catalog;
    private final int commandInputLimit;
    private final ResolvedPacket<?>[][][] bindings;
    private final Map<Class<?>, PacketType<?>> byRecord;
    private final Map<String, PacketType<?>> byKey;
    /** Each catalog type's slot by {@link PacketType#index()}; -1 for any other type. */
    private final int[] slots;

    private final boolean[] supported;
    private final int[][] encodeIds;
    private final int bindingCount;
    /** The runtimes {@link #forVersion} derived from this one. */
    private final Map<ProtocolVersion, ProtocolRuntime> derived = new ConcurrentHashMap<>();

    private ProtocolRuntime(ProtocolData data, List<PacketType<?>> catalog, int commandInputLimit) {
        this.data = data;
        this.catalog = catalog;
        this.commandInputLimit = commandInputLimit;
        bindings = new ResolvedPacket<?>[ConnectionPhase.values().length][PacketDirection.values().length][];
        for (ConnectionPhase phase : ConnectionPhase.values()) {
            for (PacketDirection direction : PacketDirection.values()) {
                bindings[phase.ordinal()][direction.ordinal()] =
                        new ResolvedPacket<?>[data.packets(phase, direction).size()];
            }
        }
        Map<Class<?>, PacketType<?>> records = new HashMap<>();
        Map<String, PacketType<?>> keys = new HashMap<>();
        int[] slots = new int[catalog.stream().mapToInt(PacketType::index).max().orElse(-1) + 1];
        Arrays.fill(slots, -1);
        boolean[] supported = new boolean[catalog.size()];
        int bindingCount = 0;
        for (int slot = 0; slot < catalog.size(); slot++) {
            PacketType<?> type = catalog.get(slot);
            if (keys.put(type.key(), type) != null
                    || (!type.isOpaque() && records.put(type.recordClass(), type) != null)) {
                throw new ProtocolResolutionException("Duplicate catalog key/record: " + type);
            }
            slots[type.index()] = slot;
            // The version's data decides which declared names exist; a family absent from it stays unsupported.
            List<String> present = type.wireNames(data);
            if (present.isEmpty()) continue;
            if (present.size() > 1 && !(type.codec() instanceof VariantCodec<?>)) {
                throw new ProtocolResolutionException(
                        "Renamed family " + type + " carries " + present + " on " + data.version());
            }
            type.codec().validate(data);
            for (String name : present) {
                for (ConnectionPhase phase : type.phases()) {
                    int id = data.packets(phase, type.direction()).id(name);
                    if (id < 0) {
                        throw new ProtocolResolutionException("Packet " + type + "/" + name + " is missing on "
                                + data.version() + "/" + phase + " but present in another declared phase");
                    }
                    ResolvedPacket<?>[] table =
                            bindings[phase.ordinal()][type.direction().ordinal()];
                    if (table[id] != null) {
                        throw new ProtocolResolutionException(
                                "Duplicate catalog ID " + id + " on " + phase + "/" + type.direction());
                    }
                    table[id] = resolve(
                            type,
                            new ProtocolContext(
                                    type,
                                    data,
                                    phase,
                                    name,
                                    commandInputLimit,
                                    type.wireNames().indexOf(name),
                                    bindingCount++),
                            slot);
                }
            }
            supported[slot] = true;
        }
        this.byRecord = Map.copyOf(records);
        this.byKey = Map.copyOf(keys);
        this.slots = slots;
        this.supported = supported;
        this.bindingCount = bindingCount;
        encodeIds = new int[ConnectionPhase.values().length][catalog.size()];
        for (ConnectionPhase phase : ConnectionPhase.values()) {
            for (int slot = 0; slot < catalog.size(); slot++) {
                encodeIds[phase.ordinal()][slot] = singleEncodeId(phase, catalog.get(slot));
            }
        }
    }

    private int singleEncodeId(ConnectionPhase phase, PacketType<?> type) {
        var names = type.wireNames();
        var packets = data.packets(phase, type.direction());
        for (int i = 0; i < names.size(); i++) {
            int candidateId = packets.id(names.get(i));
            var candidate = binding(phase, type.direction(), candidateId);
            if (candidate != null && candidate.type() == type) return candidateId;
        }
        return -1;
    }

    /** The first of a non-variant family's names bound to it in {@code phase}; -1 when none is. */
    int encodeId(ConnectionPhase phase, PacketType<?> type) {
        int slot = slotOrAbsent(type);
        return slot < 0 ? -1 : encodeIds[phase.ordinal()][slot];
    }

    private static <R> ResolvedPacket<R> resolve(PacketType<R> type, ProtocolContext context, int slot) {
        return new ResolvedPacket<>(type, context, slot);
    }

    public static ProtocolRuntime create(ProtocolData data) {
        return create(data, Packets.all());
    }

    /** Immutable host codec configuration, shared by every connection using this runtime. */
    public static ProtocolRuntime create(ProtocolData data, int commandInputLimit) {
        return create(data, Packets.all(), commandInputLimit);
    }

    public static ProtocolRuntime create(ProtocolData data, List<PacketType<?>> catalog) {
        return create(data, catalog, 32767);
    }

    public static ProtocolRuntime create(ProtocolData data, List<PacketType<?>> catalog, int commandInputLimit) {
        if (catalog.isEmpty()) throw new ProtocolResolutionException("Empty packet catalog");
        return new ProtocolRuntime(data, List.copyOf(catalog), commandInputLimit);
    }

    public ProtocolData data() {
        return data;
    }

    /** The same catalog and host limits resolved against another wire version's data. */
    public ProtocolRuntime forData(ProtocolData other) {
        return other == data ? this : new ProtocolRuntime(other, catalog, commandInputLimit);
    }

    /** {@link #forData} on {@code version}'s data, built once and shared by every caller of this runtime. */
    public ProtocolRuntime forVersion(ProtocolVersion version) {
        if (version == data.version()) return this;
        var known = derived.get(version);
        return known != null
                ? known
                : derived.computeIfAbsent(version, missing -> forData(ProtocolData.load(missing)));
    }

    /** Every declared family, supported on this version or not. */
    public List<PacketType<?>> catalog() {
        return catalog;
    }

    public boolean supports(PacketType<?> type) {
        int slot = slotOrAbsent(type);
        return slot >= 0 && supported[slot];
    }

    public boolean contains(PacketType<?> type) {
        return slotOrAbsent(type) >= 0;
    }

    /** Dense index of a catalog type in this runtime, or -1 when absent from the catalog. */
    public int slotOrAbsent(PacketType<?> type) {
        int index = type.index();
        return index < slots.length ? slots[index] : -1;
    }

    public PacketType<?> typeForKey(String key) {
        return byKey.get(key);
    }
    /** Catalog metadata, including a declared type absent on this version; null means not in the catalog. */
    public PacketType<?> typeForRecord(Class<?> type) {
        return byRecord.get(type);
    }

    /** Dense index of a catalog type in this runtime, for per-type tables that frame lookups reach through {@link ResolvedPacket#slot()}. */
    public int slot(PacketType<?> type) {
        int slot = slotOrAbsent(type);
        if (slot < 0) throw new IllegalArgumentException("Foreign packet family: " + type);
        return slot;
    }

    /** One past the largest {@link #slot}; every catalog type has a slot, supported on this version or not. */
    public int slotCount() {
        return catalog.size();
    }

    /** Number of distinct {@link ProtocolContext} bindings registered in this runtime. */
    public int bindingCount() {
        return bindingCount;
    }

    public ResolvedPacket<?> binding(ConnectionPhase phase, PacketDirection direction, int id) {
        var table = bindings[phase.ordinal()][direction.ordinal()];
        return id >= 0 && id < table.length ? table[id] : null;
    }

    public record ResolvedPacket<R>(
            PacketType<R> type,
            ProtocolContext context,
            int slot,
            boolean requiresModelValues,
            boolean readsEntirePayload,
            boolean checksForwardsUndecoded) {
        public ResolvedPacket(PacketType<R> type, ProtocolContext context, int slot) {
            this(
                    type,
                    context,
                    slot,
                    type.requiresModelValues(),
                    type.readsEntirePayload(),
                    type.checksForwardsUndecoded());
        }
    }

    /** Decode an isolated view positioned after its packet ID. The view is consumed. */
    public Object decode(ConnectionPhase phase, PacketDirection direction, int id, ByteBuf input) {
        return decode(phase, direction, id, input, CodecState.EMPTY);
    }

    public Object decode(ConnectionPhase phase, PacketDirection direction, int id, ByteBuf input, CodecState state) {
        var bound = binding(phase, direction, id);
        if (bound == null) throw new ProtocolResolutionException("No consumed codec for " + direction + "/" + id);
        return decode(bound, input, state);
    }

    public Object decode(ResolvedPacket<?> bound, ByteBuf input, CodecState state) {
        try {
            Object record = bound.type().codec().read(input, state.bind(bound.context()));
            if (record == null) {
                if (state.requiresValues())
                    throw new ProtocolResolutionException("Unavailable value for " + bound.type());
                return null;
            }
            if (!bound.type().recordClass().isInstance(record)) {
                throw new ProtocolResolutionException("Wrong decoded record for " + bound.type());
            }
            if (bound.readsEntirePayload() && input.isReadable()) {
                throw new MalformedPacketException("Trailing bytes on " + bound.type());
            }
            return record;
        } catch (IndexOutOfBoundsException truncated) {
            throw new MalformedPacketException("Truncated " + bound.type(), truncated);
        }
    }

    /** Writes both ID and payload; failures restore the destination writer index. */
    public <R> void encode(ConnectionPhase phase, PacketType<R> type, R packet, ByteBuf output) {
        encode(phase, type, packet, output, CodecState.EMPTY);
    }

    public <R> void encode(ConnectionPhase phase, PacketType<R> type, R packet, ByteBuf output, CodecState state) {
        if (!supports(type)) throw new UnsupportedOnVersionException("Unsupported type " + type);
        if (!type.writable()) throw new UnsupportedOnVersionException("Read-only packet " + type);
        int id = -1;
        ResolvedPacket<?> bound = null;
        if (type.codec() instanceof VariantCodec<R> variants) {
            String name = type.wireNames().get(variants.variantOf(packet));
            id = data.packets(phase, type.direction()).id(name);
            bound = binding(phase, type.direction(), id);
        } else {
            id = encodeId(phase, type);
            bound = binding(phase, type.direction(), id);
        }
        if (bound == null || bound.type() != type) {
            throw new UnsupportedOnVersionException(type + " is unavailable in " + phase);
        }
        int start = output.writerIndex();
        try {
            Wire.writeVarInt(output, id);
            type.codec().write(output, state.bind(bound.context()), packet);
        } catch (RuntimeException | Error failure) {
            output.writerIndex(start);
            throw failure;
        }
    }

    /** Resolve authored records against this runtime's existing catalog; creates no codec or routing state. */
    @SuppressWarnings("unchecked") // The catalog validates that each record class owns exactly one type.
    public <R> PacketType<R> writableType(R packet) {
        PacketType<?> type = packet instanceof Opaque opaque ? opaque.type() : typeForRecord(packet.getClass());
        if (type == null || !contains(type) || !type.writable()) {
            throw new UnsupportedOnVersionException(
                    "No writable catalog entry for " + packet.getClass().getName());
        }
        return (PacketType<R>) type;
    }
}
