package ac.cult.cultac.utils.collisions;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.player.BedrockClientBlockStates;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.util.viaversion.ViaVersionUtil;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ModelBlockStates;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBox;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import com.viaversion.viaversion.api.Via;
import com.viaversion.viaversion.api.data.MappingData;
import com.viaversion.viaversion.api.data.Mappings;
import com.viaversion.viaversion.api.protocol.Protocol;
import com.viaversion.viaversion.api.protocol.ProtocolPathEntry;
import com.viaversion.viaversion.protocols.v1_12_2to1_13.Protocol1_12_2To1_13;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntIterator;
import java.lang.reflect.Method;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntUnaryOperator;

public final class ViaClientBlockShapeMappings {
    private static final ClientVersion MINIMUM_SUPPORTED_VERSION = ClientVersion.V_1_21_2;
    private static final ClassValue<Optional<Method>> LEGACY_BLOCK_REWRITERS = new ClassValue<>() {
        @Override
        protected Optional<Method> computeValue(Class<?> type) {
            try {
                return Optional.of(type.getMethod("handleBlockId", int.class));
            } catch (NoSuchMethodException ignored) {
                return Optional.empty();
            }
        }
    };
    private static volatile Snapshot snapshot = Snapshot.empty();

    private ViaClientBlockShapeMappings() {}

    public static void initialize() {
        if (!ViaVersionUtil.isAvailable()) {
            snapshot = Snapshot.empty();
            return;
        }

        // ViaSponge registers its protocols (and ViaBackwards') when the server starts, after CultAC has started;
        // building now would find no protocol paths. Build when Via finishes init, before it accepts connections.
        if (Via.isLoaded() && !Via.getManager().isInitialized()) {
            snapshot = Snapshot.empty();
            try {
                Via.getManager().addEnableListener(RuntimeEnvironment.guard(ViaClientBlockShapeMappings::rebuild));
                return;
            } catch (RuntimeException initializedMeanwhile) {
                // Via finished init between the check and the call; its listener list is gone.
            }
        }
        rebuild();
    }

    private static void rebuild() {
        try {
            Snapshot built = build();
            snapshot = built;
            LogUtil.info("[ClientBlockShapes] Via replacement shape cache: "
                    + built.replacementCount() + " translated state mappings, "
                    + built.replacementCandidateMaterialCount() + " candidate materials across "
                    + built.versionCount() + " client versions.");
        } catch (Throwable throwable) {
            snapshot = Snapshot.empty();
            LogUtil.warn("[ClientBlockShapes] Failed to build Via replacement shape cache: " + throwable.getMessage());
        }
    }

    static Snapshot currentSnapshot() {
        return snapshot;
    }

    static Snapshot swapSnapshot(Snapshot next) {
        Snapshot previous = snapshot;
        snapshot = next;
        return previous;
    }

    static boolean hasJavaMovementAlternatives(ClientVersion version) {
        return snapshot.hasJavaMovementAlternatives(version);
    }

    static Optional<CollisionBox> movement(
            Snapshot current,
            CultPlayer player,
            ClientVersion version,
            int state,
            int x,
            int y,
            int z,
            double entityBottom) {
        Replacement replacement = current.replacement(version, state);
        if (replacement == null) {
            return Optional.empty();
        }

        CollisionBox latest =
                NativeBlockCollisionHelper.getCollisionBox(player, replacement.stateId(), x, y, z, entityBottom);
        return versionedOrLatest(version, replacement.stateId(), x, y, z, latest);
    }

    /** {@link #movement} under CollisionContext.empty(); see NativeBlockCollisionHelper#getContextFreeCollisionShape. */
    static Optional<CollisionBox> contextFreeMovement(
            Snapshot current, CultPlayer player, ClientVersion version, int state, int x, int y, int z) {
        Replacement replacement = current.replacement(version, state);
        if (replacement == null) {
            return Optional.empty();
        }

        CollisionBox latest =
                NativeBlockCollisionHelper.getContextFreeCollisionBox(player, replacement.stateId(), x, y, z);
        return versionedOrLatest(version, replacement.stateId(), x, y, z, latest);
    }

    private static Optional<CollisionBox> versionedOrLatest(
            ClientVersion version, int replacementState, int x, int y, int z, CollisionBox latest) {
        Optional<CollisionBox> versioned = VersionedJavaBlockShapes.movement(version, replacementState, x, y, z);
        return versioned
                .filter(shape -> !ClientBlockShapes.sameShape(latest, shape))
                .or(() -> Optional.of(latest));
    }

    static Optional<CollisionBox> visual(
            CultPlayer player, ClientVersion version, int state, int x, int y, int z) {
        Replacement replacement = snapshot.replacement(version, state);
        if (replacement == null) {
            return Optional.empty();
        }

        CollisionBox latest = NativeBlockCollisionHelper.getSelectionBox(player, replacement.stateId(), x, y, z);
        Optional<CollisionBox> versioned = VersionedJavaBlockShapes.visual(version, replacement.stateId(), x, y, z);
        return versioned
                .filter(shape -> !ClientBlockShapes.sameShape(latest, shape))
                .or(() -> Optional.of(latest));
    }

    /**
     * Returns the current-server state that ViaVersion maps back from the state
     * visible to this client. This is the same round trip used by the baseline
     * FastBreak check and is needed even when the replacement has an identical
     * collision shape but different mining properties. A Bedrock client holds the stand-in its bridge sends.
     */
    public static int clientBlockStateId(CultPlayer player, int state) {
        if (player == null) return state;
        if (player.bedrockState != null) return BedrockClientBlockStates.clientBlockStateId(player, state);
        Replacement replacement = snapshot.replacement(player.getClientVersion(), state);
        return replacement == null ? state : replacement.stateId();
    }

    public static boolean replacesBlockStates(CultPlayer player) {
        if (player == null) return false;
        if (player.bedrockState != null) return BedrockClientBlockStates.replacesBlockStates(player);
        return snapshot.replacesBlockStates(player.getClientVersion());
    }

    private static Snapshot build() {
        EnumMap<ClientVersion, VersionMappings> mappings = new EnumMap<>(ClientVersion.class);
        // The host's ViaVersion translates between the protocols it knows; the model can be newer than all of them.
        // Its replacements are then found among the states of the newest protocol it knows and carried to the model's
        // states of the same name.
        ProtocolVersion base = newestHostProtocol();
        if (base == null) return new Snapshot(mappings);
        int baseProtocol = base.protocol();
        ModelBlockStates baseStates =
                base == ProtocolVersion.MODEL ? null : ModelBlockStates.load(base, ProtocolVersion.MODEL);
        int baseStateCount =
                baseStates == null ? DataTables.defaults().registry().stateCount() : baseStates.sourceCount();
        IntUnaryOperator toModel = baseStates == null ? state -> state : baseStates::toModel;

        for (ClientVersion version : ClientVersion.values()) {
            if (version.isOlderThan(MINIMUM_SUPPORTED_VERSION) || version.getProtocolVersion() >= baseProtocol) {
                continue;
            }

            // Connection paths run client -> server, but block-state mappings
            // translate clientbound packets, in the opposite direction/order.
            List<ProtocolPathEntry> clientConnection =
                    Via.getManager().getProtocolManager().getProtocolPath(version.getProtocolVersion(), baseProtocol);
            List<ProtocolPathEntry> serverConnection =
                    Via.getManager().getProtocolManager().getProtocolPath(baseProtocol, version.getProtocolVersion());
            if (clientConnection == null || serverConnection == null) {
                continue;
            }

            VersionMappings versionMappings = buildVersionMappings(
                    serverConnection.reversed(), clientConnection.reversed(), baseStateCount, toModel);
            if (!versionMappings.isEmpty()) {
                mappings.put(version, versionMappings);
            }
        }

        return new Snapshot(mappings);
    }

    /** The newest protocol up to the model that the host's ViaVersion has registered, or null when it has none. */
    private static ProtocolVersion newestHostProtocol() {
        ProtocolVersion newest = null;
        for (ProtocolVersion version : ProtocolVersion.values()) {
            if (version.protocol() <= ProtocolVersion.MODEL.protocol()
                    && (newest == null || version.protocol() > newest.protocol())
                    && com.viaversion.viaversion.api.protocol.version.ProtocolVersion.isRegistered(
                            version.protocol())) {
                newest = version;
            }
        }
        return newest;
    }

    private static VersionMappings buildVersionMappings(
            List<ProtocolPathEntry> toServer,
            List<ProtocolPathEntry> toClient,
            int baseStateCount,
            IntUnaryOperator toModel) {
        // Via loads mapping data asynchronously; a registered path does not mean
        // its mappings are ready. Finish both directions before caching states.
        for (ProtocolPathEntry entry : toServer) {
            Via.getManager()
                    .getProtocolManager()
                    .completeMappingDataLoading(entry.protocol().getClass());
        }
        for (ProtocolPathEntry entry : toClient) {
            Via.getManager()
                    .getProtocolManager()
                    .completeMappingDataLoading(entry.protocol().getClass());
        }
        return replacements(
                baseStateCount,
                representedCurrentStates(toServer),
                state -> mapStateId(state, toClient),
                state -> mapStateId(state, toServer),
                toModel);
    }

    /**
     * The replacements of one client version. {@code toClient} and {@code toServer} translate among the
     * {@code baseStateCount} states of the protocol the host's ViaVersion was asked about, and {@code represented}
     * holds those of them a client state translates to; {@code toModel} names each of them as a model state.
     */
    static VersionMappings replacements(
            int baseStateCount,
            BitSet represented,
            IntUnaryOperator toClient,
            IntUnaryOperator toServer,
            IntUnaryOperator toModel) {
        var replacements = new Int2ObjectOpenHashMap<Replacement>();
        Set<Integer> needsReplacementByMaterial = new HashSet<>();

        for (int currentId = 0; currentId < baseStateCount; currentId++) {
            if (represented.get(currentId)) {
                continue;
            }

            int modelId = toModel.applyAsInt(currentId);
            needsReplacementByMaterial.add(DataTables.defaults().registry().blockIndex(modelId));

            int clientState = toClient.applyAsInt(currentId);
            if (clientState < 0) {
                continue;
            }

            int normalizedReplacement = toServer.applyAsInt(clientState);
            if (normalizedReplacement < 0 || normalizedReplacement == currentId) {
                continue;
            }

            int replacementState = normalizedReplacement < baseStateCount ? normalizedReplacement : 0;
            if (replacementState == currentId) continue;
            replacements.put(modelId, new Replacement(toModel.applyAsInt(replacementState)));
        }

        return new VersionMappings(Int2ObjectMaps.unmodifiable(replacements), Set.copyOf(needsReplacementByMaterial));
    }

    static BitSet representedCurrentStates(List<ProtocolPathEntry> toServer) {
        BitSet represented = new BitSet();
        int initialStateCount = initialStateCount(toServer);
        if (initialStateCount <= 0) {
            return represented;
        }

        for (int stateId = 0; stateId < initialStateCount; stateId++) {
            int currentState = mapStateId(stateId, toServer);
            if (currentState >= 0) {
                represented.set(currentState);
            }
        }
        return represented;
    }

    private static int initialStateCount(List<ProtocolPathEntry> path) {
        for (ProtocolPathEntry entry : path) {
            Mappings mappings = blockStateMappings(entry.protocol());
            if (mappings != null) {
                return mappings.size();
            }
        }
        return 0;
    }

    static int mapStateId(int stateId, List<ProtocolPathEntry> path) {
        int mapped = stateId;
        for (ProtocolPathEntry entry : path) {
            MappingData mappingData = entry.protocol().getMappingData();
            if (entry.protocol() instanceof Protocol1_12_2To1_13) {
                // Flattening is stored as BLOCK mappings in this forward
                // protocol. WorldPacketRewriter1_13#toNewId uses this table,
                // then retries without metadata, then falls back to air.
                Mappings flattening = mappingData.getBlockMappings();
                int next = flattening.getNewId(Math.max(0, mapped));
                if (next < 0) next = flattening.getNewId(mapped & ~15);
                mapped = next < 0 ? 0 : next;
                continue;
            }
            if (mappingData == null || blockStateMappings(entry.protocol()) == null) {
                // Pre-flattening ViaBackwards and ViaRewind translate numeric
                // id/data through LegacyBlockItemRewriter#handleBlockId, not
                // MappingData#getNewBlockStateId. Use that packet rewriter.
                mapped = mapLegacyBlock(entry.protocol(), mapped);
                continue;
            }

            int next;
            try {
                next = mappingData.getNewBlockStateId(mapped);
            } catch (RuntimeException exception) {
                return -1;
            }
            if (next < 0) {
                return -1;
            }
            mapped = next;
        }
        return mapped;
    }

    private static int mapLegacyBlock(Protocol<?, ?, ?, ?> protocol, int stateId) {
        Object rewriter = protocol.getItemRewriter();
        if (rewriter == null) return stateId;
        Optional<Method> method = LEGACY_BLOCK_REWRITERS.get(rewriter.getClass());
        if (method.isEmpty()) return stateId;
        try {
            return ((Number) method.get().invoke(rewriter, stateId)).intValue();
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(
                    "Cannot translate legacy block state with "
                            + protocol.getClass().getName(),
                    exception);
        }
    }

    private static Mappings blockStateMappings(Protocol<?, ?, ?, ?> protocol) {
        MappingData mappingData = protocol.getMappingData();
        if (mappingData == null) {
            return null;
        }
        try {
            return protocol instanceof Protocol1_12_2To1_13
                    ? mappingData.getBlockMappings()
                    : mappingData.getBlockStateMappings();
        } catch (RuntimeException exception) {
            return null;
        }
    }

    static final class Snapshot {
        private static final int VERSION_COUNT = ClientVersion.values().length;

        static {
            if (VERSION_COUNT > Long.SIZE) {
                throw new IllegalStateException("ClientVersion count exceeds bitmask width: " + VERSION_COUNT);
            }
        }

        private static final Snapshot EMPTY = new Snapshot(new EnumMap<>(ClientVersion.class));

        private final EnumMap<ClientVersion, VersionMappings> versions;
        private final VersionMappings[] replacementsByVersion;
        private final long replacesBlockStatesMask;
        private final long javaMovementAlternativesMask;
        private final long[][] viaReplacementBitsByVersion;
        private final long[][] javaMovementCandidateBitsByVersion;

        Snapshot(EnumMap<ClientVersion, VersionMappings> versions) {
            this.versions = versions;
            VersionMappings[] byVersion = new VersionMappings[VERSION_COUNT];
            long[][] viaBitsByVersion = new long[VERSION_COUNT][];
            long[][] movementBitsByVersion = new long[VERSION_COUNT][];
            long replacesMask = 0L;
            long movementMask = 0L;
            for (ClientVersion version : ClientVersion.values()) {
                int ordinal = version.ordinal();
                long versionBit = 1L << ordinal;
                VersionMappings mappings = versions.get(version);
                long[] viaBits = null;
                if (mappings != null && !mappings.replacements().isEmpty()) {
                    byVersion[ordinal] = mappings;
                    replacesMask |= versionBit;
                    viaBits = buildViaBits(mappings.replacements());
                    viaBitsByVersion[ordinal] = viaBits;
                }
                long[] versionedBits = VersionedJavaBlockShapes.movementCandidateBits(version);
                if (viaBits != null || versionedBits != null) {
                    movementMask |= versionBit;
                    movementBitsByVersion[ordinal] = mergeBits(viaBits, versionedBits);
                }
            }
            this.replacementsByVersion = byVersion;
            this.replacesBlockStatesMask = replacesMask;
            this.javaMovementAlternativesMask = movementMask;
            this.viaReplacementBitsByVersion = viaBitsByVersion;
            this.javaMovementCandidateBitsByVersion = movementBitsByVersion;
        }

        static Snapshot empty() {
            return EMPTY;
        }

        boolean replacesBlockStates(ClientVersion version) {
            return (replacesBlockStatesMask & (1L << version.ordinal())) != 0L;
        }

        boolean hasJavaMovementAlternatives(ClientVersion version) {
            return (javaMovementAlternativesMask & (1L << version.ordinal())) != 0L;
        }

        boolean hasJavaMovementCandidate(ClientVersion version, int state) {
            long[] bits = javaMovementCandidateBitsByVersion[version.ordinal()];
            if (bits == null) return false;
            int word = state >>> 6;
            return word < bits.length && (bits[word] & (1L << state)) != 0L;
        }

        Replacement replacement(ClientVersion version, int currentStateId) {
            if (currentStateId < 0) return null;
            int ordinal = version.ordinal();
            long[] bits = viaReplacementBitsByVersion[ordinal];
            if (bits == null) return null;
            int word = currentStateId >>> 6;
            if (word >= bits.length || (bits[word] & (1L << currentStateId)) == 0L) return null;
            return replacementsByVersion[ordinal].replacements().get(currentStateId);
        }

        int replacementCount() {
            int count = 0;
            for (VersionMappings mappings : versions.values()) {
                count += mappings.replacements().size();
            }
            return count;
        }

        int versionCount() {
            return versions.size();
        }

        int replacementCandidateMaterialCount() {
            int count = 0;
            for (VersionMappings mappings : versions.values()) {
                count += mappings.needsReplacementMaterials().size();
            }
            return count;
        }

        private static long[] buildViaBits(Int2ObjectMap<Replacement> replacements) {
            int maxState = -1;
            IntIterator iterator = replacements.keySet().iterator();
            while (iterator.hasNext()) {
                int state = iterator.nextInt();
                if (state > maxState) {
                    maxState = state;
                }
            }
            if (maxState < 0) {
                return null;
            }
            long[] bits = new long[(maxState >>> 6) + 1];
            iterator = replacements.keySet().iterator();
            while (iterator.hasNext()) {
                int state = iterator.nextInt();
                if (state >= 0) {
                    bits[state >>> 6] |= 1L << state;
                }
            }
            return bits;
        }

        private static long[] mergeBits(long[] first, long[] second) {
            if (first == null) return second;
            if (second == null) return first;
            long[] merged = new long[Math.max(first.length, second.length)];
            System.arraycopy(first, 0, merged, 0, first.length);
            for (int i = 0; i < second.length; i++) {
                merged[i] |= second[i];
            }
            return merged;
        }
    }

    record VersionMappings(Int2ObjectMap<Replacement> replacements, Set<Integer> needsReplacementMaterials) {
        boolean isEmpty() {
            return replacements.isEmpty() && needsReplacementMaterials.isEmpty();
        }
    }

    record Replacement(int stateId) {}
}
