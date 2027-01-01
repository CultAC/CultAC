package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.data.BlockDefinition;
import ac.cult.blocksim.data.BlockFamilies;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.FluidTags;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.blocksim.engine.BiomeLookup;
import ac.cult.blocksim.engine.BlockEntityData;
import ac.cult.blocksim.engine.ClientClocks;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.blocksim.environment.BooleanEnvironment;
import ac.cult.blocksim.environment.DimensionData;
import ac.cult.cultac.checks.impl.movement.GhostBlockMitigator;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.network.packet.WorldPackets.BlockEntityUpdate;
import ac.cult.cultac.network.packet.WorldPackets.SectionBlocksUpdate;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.RegistryNames;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockEvent;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.utils.collisions.ClientBlockShapes;
import ac.cult.cultac.utils.collisions.ViaClientBlockShapeMappings;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.*;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ClientBlockGeometry;
import ac.cult.cultac.utils.nmsutil.ClientBlockProperties;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import io.netty.buffer.ByteBuf;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

// Inspired by
// https://github.com/GeyserMC/Geyser/blob/master/connector/src/main/java/org/geysermc/connector/network/session/cache/ChunkCache.java
public class CompensatedWorld {
    private static final int MAX_PENDING_PREDICTIONS = 1024;
    private static final int MAX_ANSWERS = 16;
    private static final double UNVOUCHED_STEP = 0.28;
    private static final int MAX_REINTERN_CONTENT_COMPARISONS_PER_TICK = 10;
    private static final int MAX_REINTERN_HASH_CALCULATIONS_PER_TICK = 50;
    private static final int MAX_REINTERN_ATTEMPTED_COMPARISONS_PER_TICK = 100;
    private static final Comparator<PendingReinternCandidate> BY_LAST_MUTATED =
            Comparator.comparingLong(PendingReinternCandidate::lastMutatedNanos);
    private static final long[] NO_POSITIONS = {};
    public final CultPlayer player;
    private final Long2ObjectMap<CachedChunk> chunks;
    private final ClientChunkCacheState clientChunkCache = new ClientChunkCacheState(this);
    private final LongSet chunkPositions;
    // Changes whenever a chunk is added to or removed from chunks; every write to chunks bumps it.
    private long chunkEpoch;
    private long blockChanges;
    // 2x2 direct-mapped getChunk cache (null included), indexed by (chunkX & 1) | ((chunkZ & 1) << 1).
    private final long[] chunkCachePositions = new long[4];
    private final CachedChunk[] chunkCache = new CachedChunk[4];
    private int chunkCacheValidMask;
    private int chunkCacheInFlightMask;
    private final Long2ObjectOpenHashMap<InFlightColumn> inFlight = new Long2ObjectOpenHashMap<>();
    private boolean inFlightView;
    private CachedChunk keptFloor;
    private boolean readInFlight;
    private final LongOpenHashSet inFlightRead = new LongOpenHashSet();
    private boolean watchingInFlight;
    private boolean handledInFlight;
    private long inFlightSends;
    private long inFlightBoundsEpoch = -1L;
    private int inFlightMinX, inFlightMaxX, inFlightMinZ, inFlightMaxZ;
    private final Long2ObjectOpenHashMap<String> chunkDimensions = new Long2ObjectOpenHashMap<>();
    // Packet locations for blocks
    public final CompensatedWorldPistons pistons;
    private final CompensatedGeysers geysers = new CompensatedGeysers();
    private final CompensatedBlockEntities clientBlockEntities;
    private final ClientBlockGeometry geometry;
    private final ClientClocks clientClocks = new ClientClocks();
    private final ClientEnvironment clientEnvironment = new ClientEnvironment();
    private long clientGameTime;
    private long endedTickGameTime;
    private ClientBlockEntityPass lastBlockEntityPass = ClientBlockEntityPass.EMPTY;
    private Map<String, Set<String>> clientRecipeInputs = Map.of();
    // Initial ClientListenerCookie uses DEFAULT_FLAGS; ClientLevelData begins at NORMAL.
    private Set<String> clientEnabledFeatures = Set.of("minecraft:vanilla");
    private boolean clientPeaceful;
    // Blocks a Bedrock client's own predictions wrote that no server update has replaced since. Its predictions are
    // written straight into this world, and the client may not hold them: Geyser can refuse a use and restore the
    // block on the client without anything reaching this world.
    private final LongOpenHashSet bedrockClientWrites = new LongOpenHashSet();
    private final BedrockClientOnlyBlocks bedrockClientOnlyBlocks = new BedrockClientOnlyBlocks();
    // A local projectile hit is not a server update. A resync must still send the last server tilt.
    private final Long2IntOpenHashMap serverDripleaves = new Long2IntOpenHashMap(0);
    private final List<BlockPos> dripleavesHitAfterPlayer = new ArrayList<>(0);
    private final ClientOnlyBlocks clientOnly = new ClientOnlyBlocks();
    private boolean clientOnlyView;
    // The block of ClientOnlyBlocks#placed a movement of the client met, until one ends on the server's ground.
    private long restsOn;
    private boolean rests;
    private long restView;
    private boolean restViewOn;
    /** The predicted states {@link #setServerStateView} replaced, by position. */
    private final Long2IntOpenHashMap serverStateView = new Long2IntOpenHashMap();
    // The block lists of the unanswered or refused predictions a movement has met since the client was last placed.
    private final Set<List<BlockPos>> metUnanswered = Collections.newSetFromMap(new IdentityHashMap<>());
    // The block lists of the unanswered digs where a movement has entered the block the server holds, since the client
    // was last placed.
    private final Set<List<BlockPos>> enteredUnanswered = Collections.newSetFromMap(new IdentityHashMap<>());
    // Per position, the block list of an answered prediction the server left another state in place of, until the
    // client applies the acknowledgement. The ClientLevel holds the prediction until then.
    private final Long2ObjectOpenHashMap<List<BlockPos>> refusedUnapplied = new Long2ObjectOpenHashMap<>();
    // The positions of refusedUnapplied whose predicted block stands against no block the server holds.
    private final LongOpenHashSet refusedUnsupported = new LongOpenHashSet();
    // A view's exchange writes states the client or the server already holds: no block entity, piston or terrain
    // listener learns of it.
    private boolean viewWrite;
    private final Map<PendingReinternSection, PendingReinternState> pendingReinternSections = new LinkedHashMap<>();
    /** One tick end's reintern candidates, empty outside processPendingReinterns; owned by the packet thread. */
    private final List<PendingReinternCandidate> reinternCandidates = new ArrayList<>();
    // While known, no pending section was written before this: none is stable earlier than it plus the delay.
    private long earliestPendingMutatedNanos;
    private boolean earliestPendingMutatedKnown;
    // Every pending section's index lies in this range, which queuing widens and queuing into an empty map resets.
    private int lowestPendingSectionIndex, highestPendingSectionIndex;

    private final SectionPoolLeaseTracker sectionPoolLeases = new SectionPoolLeaseTracker();
    // 1.17 with datapacks, and 1.18, have negative world offset values
    private int minHeight = 0;
    private int maxHeight = 256;
    /** The part of the stored heights at which the client holds blocks; Geyser's narrower range on Bedrock. */
    private int clientMinHeight = 0;

    private int clientMaxHeight = 256;
    private String visibleDimension = "minecraft:overworld";
    private DimensionData visibleDimensionType;
    private int clientSeaLevel = 63;
    private long clientBiomeZoomSeed;
    private boolean fastLava;
    private boolean hasSkyLight = true;
    private ClientboundDimensionData lastClientboundDimension =
            new ClientboundDimensionData("minecraft:overworld", 0, 256);

    // When the player changes the blocks, they track what the server thinks the blocks are
    //
    // Pair of the block position and the owning list TO the actual block
    // The owning list is so that this info can be removed when the final list is processed
    private final Long2ObjectOpenHashMap<BlockPrediction> originalServerBlocks = new Long2ObjectOpenHashMap<>();
    // Server block states sent to the client but not yet acknowledged, for resynchronization.
    private final ServerBlockView serverBlockView = new ServerBlockView();
    // Blocks the client changed while placing or breaking blocks
    private List<BlockPos> currentlyChangedBlocks = new LinkedList<>();
    private final Map<Integer, PredictionBatch> serverIsCurrentlyProcessingThesePredictions = new LinkedHashMap<>();
    private int clientPredictionSequence;
    /** The sequence the client sent with its newest sequenced action; the server acknowledges this value. */
    private int clientWireSequence;
    /** The newest block-changed ack sequence sent to the client: the server answered every prediction up to it. */
    private int answeredPredictionSequence = -1;
    /** The last answers that reached a higher sequence, oldest first: the sequence and the ping written behind it. */
    private final ArrayDeque<Answer> answers = new ArrayDeque<>();
    /** BlockStatePredictionHandler#lastTeleportSequence: the prediction sequence when the client last took a teleport. */
    private int lastTeleportPredictionSequence = -1;

    private int level;
    private boolean clientboundUnresolved;
    private boolean levelUnresolved;
    private boolean isCurrentlyPredicting = false;
    // A prediction of an earlier client tick, which this tick's pick already sees.
    private boolean predictingEarlierTick;
    private @Nullable List<ReplacedBlock> replacedBlocks;
    private final UnsentSlotStart unsentSlotStart;
    private final DeclaredPlacements declaredPlacements;
    /** Cells of {@link #plantedCrop} by the sequence of their use. */
    private final Long2IntOpenHashMap unlitCrops = new Long2IntOpenHashMap();
    private boolean cropsRefused;
    private final Long2IntOpenHashMap selectionOriginalStates = new Long2IntOpenHashMap();
    private final Long2ObjectOpenHashMap<BlockEntityData> selectionOriginalBlockEntities =
            new Long2ObjectOpenHashMap<>();
    private boolean selectionSnapshotActive;
    private boolean readingSelectionSnapshot;
    private String selectionHeldItemKey;
    // Read and toggled only on this player's packet executor.
    private boolean debugBlockChanges;
    public boolean isRaining = false;
    private float clientRainLevel;
    /** Hears the columns and blocks this world applies; null when nothing listens. */
    private TerrainListener terrainListener;

    /** What this world applies to its columns and blocks, heard on this player's packet executor. */
    public interface TerrainListener {
        /** A column was loaded, loaded again or merged into. */
        void columnLoaded(int chunkX, int chunkZ);

        void columnUnloaded(int chunkX, int chunkZ);

        /** A block changed to the model block-state id {@code state}. */
        void blockChanged(int x, int y, int z, int state);
    }

    public CompensatedWorld(CultPlayer player) {
        this.player = player;
        this.geometry = new ClientBlockGeometry(this);
        this.clientBlockEntities = new CompensatedBlockEntities(player);
        this.pistons = new CompensatedWorldPistons(player, this);
        this.unsentSlotStart = new UnsentSlotStart(player);
        this.declaredPlacements = new DeclaredPlacements(player);
        chunks = new Long2ObjectOpenHashMap<>(81, 0.5f);
        chunkPositions = LongSets.unmodifiable(chunks.keySet());
    }

    public void terrainListener(TerrainListener listener) {
        terrainListener = listener;
    }

    public CompensatedGeysers getGeysers() {
        return geysers;
    }

    public ClientBlockGeometry geometry() {
        return geometry;
    }

    /**
     * A column sent to the client whose proof transaction is not answered yet, as it was sent; {@code order} counts the
     * columns sent before it.
     */
    private record InFlightColumn(
            CachedChunk chunk, String dimension, int transaction, int level, long order, boolean handled) {
        InFlightColumn withHandled(boolean handled) {
            return new InFlightColumn(chunk, dimension, transaction, level, order, handled);
        }
    }

    public static final class CachedChunk {
        private final CachedSection[] sections;
        private final int transaction;
        private int loadedTransaction;
        private MotionHeightmap motionHeightmap;
        private final List<WorldPackets.BlockEntityUpdate> blockEntities;
        private static final AtomicReferenceArray<int[]> UNIFORM_BIOMES = new AtomicReferenceArray<>(1024);
        private static final AtomicReferenceArray<int[]> UNIFORM_BLOCK_BIOMES = new AtomicReferenceArray<>(1024);
        /** Per section, the 4x4x4 noise cells a wire before 26.4 sends, or 26.4's cell per block. */
        private int[][] biomes;
        /** Per section, read-only paletted biome containers; mutually exclusive with {@link #biomes}. */
        private PalettedSection[] biomeSections;

        public CachedChunk(CachedSection[] sections, int transaction) {
            this(sections, transaction, List.of(), (int[][]) null);
        }

        public CachedChunk(
                CachedSection[] sections,
                int transaction,
                List<WorldPackets.BlockEntityUpdate> blockEntities,
                int[][] biomes) {
            this.sections = sections;
            this.transaction = transaction;
            this.loadedTransaction = transaction;
            this.blockEntities = List.copyOf(blockEntities);
            replaceBiomes(biomes);
        }

        /**
         * The biome of a section's 4x4x4 quart cell, which a client before 26.4 reads. Of a section that
         * {@link #holdsBlockBiomes} it is the block at the cell's low corner: what such a client is sent for a
         * per-block section is not known until ViaBackwards publishes its 26.4 data.
         */
        public int biomeAt(int section, int quartX, int quartY, int quartZ) {
            if (biomeSections != null) {
                PalettedSection cells = biomeSections[Math.clamp(section, 0, sections.length - 1)];
                return cells.size() == 4096
                        ? cells.get((quartY << 10) | (quartZ << 6) | (quartX << 2))
                        : cells.get((quartY << 4) | (quartZ << 2) | quartX);
            }
            if (biomes == null) throw new IllegalStateException("Chunk has no received biome palette");
            int[] cells = biomes[Math.clamp(section, 0, sections.length - 1)];
            return cells.length == 4096
                    ? cells[(quartY << 10) | (quartZ << 6) | (quartX << 2)]
                    : cells[(quartY << 4) | (quartZ << 2) | quartX];
        }

        /** Whether the sections hold a biome cell per block, as LevelChunkSection does from 26.4. */
        public boolean holdsBlockBiomes() {
            if (biomeSections != null) return biomeSections.length != 0 && biomeSections[0].size() == 4096;
            return biomes != null && biomes.length != 0 && biomes[0].length == 4096;
        }

        /**
         * LevelChunkSection#getBiome from 26.4: the cell of the block at section-relative {@code x}, {@code y} and
         * {@code z}. Only for a chunk that {@link #holdsBlockBiomes}.
         */
        public int blockBiomeAt(int section, int x, int y, int z) {
            if (biomeSections != null) return biomeSections[section].get((y << 8) | (z << 4) | x);
            if (biomes == null) throw new IllegalStateException("Chunk has no received biome palette");
            return biomes[section][(y << 8) | (z << 4) | x];
        }

        /** As the constructor, but takes ownership of {@code biomes} and every array in it. */
        public static CachedChunk received(
                CachedSection[] sections, int transaction, List<BlockEntityUpdate> blockEntities, int[][] biomes) {
            var chunk = new CachedChunk(sections, transaction, blockEntities, (int[][]) null);
            chunk.retainBiomes(biomes, true);
            return chunk;
        }

        /** As {@link #received(CachedSection[], int, List, int[][])}, storing paletted biome sections directly. */
        public static CachedChunk received(
                CachedSection[] sections,
                int transaction,
                List<BlockEntityUpdate> blockEntities,
                PalettedSection[] biomeSections) {
            var chunk = new CachedChunk(sections, transaction, blockEntities, (int[][]) null);
            chunk.retainBiomeSections(biomeSections, true);
            return chunk;
        }

        public void replaceBiomes(int[][] biomes) {
            retainBiomes(biomes, false);
        }

        public void replaceBiomes(PalettedSection[] biomeSections) {
            retainBiomeSections(biomeSections, false);
        }

        void replaceReceivedBiomes(PalettedSection[] biomeSections) {
            retainBiomeSections(biomeSections, true);
        }

        private void retainBiomes(int[][] biomes, boolean owned) {
            if (biomes == null) {
                this.biomes = null;
                this.biomeSections = null;
                return;
            }
            if (biomes.length != sections.length) throw new IllegalArgumentException("Biome section count mismatch");
            int[][] retained = owned ? biomes : new int[biomes.length][];
            // One wire fills a column, so every section has the same cell count: a cell per block, else noise cells.
            int cells = biomes.length != 0 && biomes[0].length == 4096 ? 4096 : 64;
            for (int i = 0; i < biomes.length; i++) {
                int[] values = biomes[i];
                if (values.length != cells)
                    throw new IllegalArgumentException("Biome section must contain " + cells + " values");
                retained[i] = isUniform(values) ? uniformBiomes(values[0], cells) : owned ? values : values.clone();
            }
            this.biomeSections = null;
            this.biomes = retained;
        }

        private void retainBiomeSections(PalettedSection[] biomeSections, boolean owned) {
            if (biomeSections == null) {
                this.biomes = null;
                this.biomeSections = null;
                return;
            }
            if (biomeSections.length != sections.length)
                throw new IllegalArgumentException("Biome section count mismatch");
            PalettedSection[] retained = owned ? biomeSections : new PalettedSection[biomeSections.length];
            int cells = biomeSections.length != 0 && biomeSections[0].size() == 4096 ? 4096 : 64;
            for (int i = 0; i < biomeSections.length; i++) {
                PalettedSection section = biomeSections[i];
                if (section.size() != cells)
                    throw new IllegalArgumentException("Biome section must contain " + cells + " values");
                section.validateCodes();
                retained[i] = section.isImmutableBiome() ? section : owned ? section : section.copy();
            }
            this.biomes = null;
            this.biomeSections = retained;
        }

        /** 64 copies of {@code biome}; arrays are shared between chunks, so no caller may write to them. */
        public static int[] uniformBiomes(int biome) {
            return uniformBiomes(biome, 64);
        }

        /**
         * {@code cells} copies of {@code biome}, for 64 or 4096 cells; arrays are shared between chunks, so no caller
         * may write to them.
         */
        public static int[] uniformBiomes(int biome, int cells) {
            var uniform = cells == 64 ? UNIFORM_BIOMES : UNIFORM_BLOCK_BIOMES;
            if (biome < 0 || biome >= uniform.length()) {
                int[] values = new int[cells];
                Arrays.fill(values, biome);
                return values;
            }
            int[] shared = uniform.get(biome);
            if (shared != null) return shared;
            int[] values = new int[cells];
            Arrays.fill(values, biome);
            return uniform.compareAndSet(biome, null, values) ? values : uniform.get(biome);
        }

        private static boolean isUniform(int[] values) {
            for (int i = 1; i < values.length; i++) if (values[i] != values[0]) return false;
            return true;
        }

        public int sectionCount() {
            return sections.length;
        }

        private int stateAtIndex(int index) {
            CachedSection section = getSection(index >>> 12);
            return section == null || section.isEmpty() ? 0 : section.getStateId(index);
        }

        private int heightmapScanHeight() {
            for (int i = sections.length - 1; i >= 0; i--)
                if (sections[i] != null && !sections[i].isEmpty()) return (i + 1) << 4;
            return 16;
        }

        private MotionHeightmap motionHeightmap() {
            if (motionHeightmap == null) motionHeightmap = new MotionHeightmap(sections.length << 4);
            return motionHeightmap;
        }

        public CachedSection getSection(int sectionIndex) {
            if (sectionIndex < 0 || sectionIndex >= sections.length) {
                return null;
            }
            return sections[sectionIndex];
        }

        public CachedSection getOrCreateSection(int sectionIndex) {
            if (sectionIndex < 0 || sectionIndex >= sections.length) {
                return null;
            }
            CachedSection section = sections[sectionIndex];
            if (section == null) {
                section = CachedSection.createAirSection();
                sections[sectionIndex] = section;
            }
            return section;
        }

        public int getTransaction() {
            return transaction;
        }

        /** The transaction from which the client has held a column at this position without a gap. */
        public int getLoadedTransaction() {
            return loadedTransaction;
        }

        public void setSection(int sectionIndex, CachedSection section) {
            if (sectionIndex < 0 || sectionIndex >= sections.length) {
                return;
            }
            sections[sectionIndex] = section;
        }

        public static int index(int x, int y, int z) {
            return (y << 8) | (z << 4) | x;
        }
    }

    /**
     * A sent level's wire heights, and the part of them at which its client holds blocks: all of them for a Java
     * client, the Bedrock dimension's for a Bedrock client.
     */
    public record ClientboundDimensionData(
            String dimension, int minHeight, int maxHeight, int clientMinHeight, int clientMaxHeight) {
        public ClientboundDimensionData(String dimension, int minHeight, int maxHeight) {
            this(dimension, minHeight, maxHeight, minHeight, maxHeight);
        }

        public int sectionCount() {
            return (maxHeight - minHeight) >> 4;
        }

        /** Whether the client holds the blocks of wire section {@code index}. */
        public boolean clientHoldsSection(int index) {
            int bottom = minHeight + (index << 4);
            return bottom >= clientMinHeight && bottom + 16 <= clientMaxHeight;
        }
    }

    public static final class CachedSection {
        public static final AtomicLong mutableCopyCounter = new AtomicLong(0);
        private static final long[] COUNT_WEIGHTS = countWeights();
        private static final String CANONICAL_AIR_WRITE = "The canonical air section is never written";

        private final PalettedSection states;
        private int nonEmptyBlockCount;
        private int fluidCount;
        /** The fluid count of these contents, which a received count may differ from; -1 until counted. */
        private int countedFluidCount = -1;

        private volatile boolean shared;
        private long lastMutatedNanos;
        private int poolReferences;
        private int cachedContentHash;
        private volatile boolean cachedContentHashValid;

        public CachedSection(PalettedSection states) {
            this(states, false);
        }

        public CachedSection(PalettedSection states, boolean shared) {
            this.states = states.owned();
            this.shared = shared;
            this.lastMutatedNanos = System.nanoTime();
            recalcCounts();
        }

        /**
         * A received section with the counts its chunk packet carried, which the client's LevelChunkSection.read keeps
         * without recounting. Wires before 26.1 carry no fluid count: a negative {@code fluidCount} is counted here. Air
         * without blocks or fluid by those counts gives the canonical air section every pool interns it to: it is
         * {@link #isShared}, and {@link #setStateId} and {@link #setLastMutatedNanos} on it throw, so a writer replaces
         * it first.
         */
        public static CachedSection received(PalettedSection states, int nonEmptyBlockCount, int fluidCount) {
            CachedSection air = SectionPool.canonicalAir();
            if (nonEmptyBlockCount == 0
                    && (fluidCount < 0 ? air.fluidCount : fluidCount) <= 0
                    && states.sameSingle(air.states)) return air;
            return new CachedSection(states, nonEmptyBlockCount, fluidCount);
        }

        private CachedSection(PalettedSection states, int nonEmptyBlockCount, int fluidCount) {
            this.states = states.owned();
            this.lastMutatedNanos = System.nanoTime();
            if (fluidCount < 0) recalcCounts();
            else this.fluidCount = fluidCount;
            this.nonEmptyBlockCount = nonEmptyBlockCount;
        }

        public CachedSection translatedStateIds(IntUnaryOperator mapper) {
            var translated = states.translated(id -> stateIdOrAir(mapper.applyAsInt(id)));
            return translated == states ? this : new CachedSection(translated);
        }

        public boolean hasOnlyKnownStateIds() {
            return states.localPaletteWithin(DataTables.defaults().registry().stateCount());
        }

        public boolean isShared() {
            return shared;
        }

        public void markShared() {
            this.shared = true;
        }

        void markPrivate() {
            this.shared = false;
        }

        int poolReferences() {
            return poolReferences;
        }

        void retainPoolReference() {
            poolReferences++;
        }

        int releasePoolReference() {
            if (poolReferences > 0) {
                poolReferences--;
            }
            return poolReferences;
        }

        void clearPoolReferences() {
            poolReferences = 0;
        }

        public CachedSection mutableCopy() {
            mutableCopyCounter.incrementAndGet();
            // An exact copy: its counts are this section's.
            var copy = new CachedSection(states.copy(), nonEmptyBlockCount, fluidCount);
            copy.countedFluidCount = countedFluidCount;
            return copy;
        }

        public static CachedSection createAirSection() {
            return new CachedSection(PalettedSection.blocks());
        }

        public int getStateId(int index) {
            return states.get(index & 4095);
        }

        public int setStateId(int index, int state) {
            if (this == SectionPool.canonicalAir()) throw new IllegalStateException(CANONICAL_AIR_WRITE);
            int replacement = stateIdOrAir(state);
            int previous = states.getAndSet(index & 4095, replacement);
            decrementCounts(previous);
            incrementCounts(replacement);
            this.lastMutatedNanos = System.nanoTime();
            this.cachedContentHashValid = false;
            return previous;
        }

        public boolean isEmpty() {
            return nonEmptyBlockCount == 0;
        }

        public boolean isCanonicalAir() {
            return this == SectionPool.canonicalAir();
        }

        /** False only when no index holds a state matching {@code predicate}. */
        public boolean maybeHas(IntPredicate predicate) {
            return states.maybeHas(predicate);
        }

        public boolean hasFluid() {
            return fluidCount > 0;
        }

        int fluidCount() {
            return fluidCount;
        }

        /** The fluid count of these contents, counted on the first call; callers hold the lock of a pool holding it. */
        int countedFluidCount() {
            if (countedFluidCount < 0) countedFluidCount = (int) (counts(states) >>> 32);
            return countedFluidCount;
        }

        public long getLastMutatedNanos() {
            return lastMutatedNanos;
        }

        public void setLastMutatedNanos(long nanos) {
            if (this == SectionPool.canonicalAir()) throw new IllegalStateException(CANONICAL_AIR_WRITE);
            this.lastMutatedNanos = nanos;
        }

        PalettedSection states() {
            return states;
        }

        /** Writes the block states as the pinned 26.3 chunk packet section does, in model ids. */
        public void writeStates(ByteBuf output) {
            states.write(output);
        }

        /** The bytes {@link #writeStates(ByteBuf)} writes. */
        public int statesBytes() {
            return states.writtenBytes();
        }

        /** As {@link #writeStates(ByteBuf)}, into {@code into} from {@code offset}; returns the index past the last byte. */
        public int writeStates(byte[] into, int offset) {
            return states.write(into, offset);
        }

        boolean hasCachedContentHash() {
            return cachedContentHashValid;
        }

        int cachedContentHash() {
            return cachedContentHash;
        }

        void cacheContentHash(int hash) {
            this.cachedContentHash = hash;
            this.cachedContentHashValid = true;
        }

        static boolean isNotAir(int state) {
            return !facts(state).has(StateFacts.AIR);
        }

        private static StateFacts facts(int state) {
            return DataTables.defaults().registry().facts(state);
        }

        private static long[] countWeights() {
            int states = DataTables.defaults().registry().stateCount();
            long[] weights = new long[states];
            for (int state = 0; state < states; state++) {
                StateFacts facts = facts(state);
                if (!facts.has(StateFacts.AIR))
                    weights[state] = facts.fluid().equals("minecraft:empty") ? 1 : 1 | 1L << 32;
            }
            return weights;
        }

        private void recalcCounts() {
            long counts = counts(states);
            nonEmptyBlockCount = (int) counts;
            fluidCount = (int) (counts >>> 32);
            countedFluidCount = fluidCount;
        }

        /** The non-air block count of {@code states} in the low 32 bits, its fluid count in the high 32. */
        private static long counts(PalettedSection states) {
            long counts = states.weightSumWithin(COUNT_WEIGHTS);
            if (counts >= 0) return counts;
            long[] sum = new long[1];
            PalettedSection.CountConsumer add = (state, count) -> {
                var facts = facts(state);
                if (!facts.has(StateFacts.AIR))
                    sum[0] += facts.fluid().equals("minecraft:empty") ? count : count + ((long) count << 32);
            };
            int lone = states.loneEntry();
            if (lone >= 0) add.accept(lone, states.size());
            else states.forEachCountWithin(DataTables.defaults().registry().stateCount(), add);
            return sum[0];
        }

        private void decrementCounts(int state) {
            var facts = facts(state);
            if (!facts.has(StateFacts.AIR)) {
                nonEmptyBlockCount--;
                if (!facts.fluid().equals("minecraft:empty")) {
                    fluidCount--;
                    if (countedFluidCount >= 0) countedFluidCount--;
                }
            }
        }

        private void incrementCounts(int state) {
            var facts = facts(state);
            if (!facts.has(StateFacts.AIR)) {
                nonEmptyBlockCount++;
                if (!facts.fluid().equals("minecraft:empty")) {
                    fluidCount++;
                    if (countedFluidCount >= 0) countedFluidCount++;
                }
            }
        }
    }

    public void startPredicting() {
        this.isCurrentlyPredicting = true;
    }

    /** Reopens the batch of the action predicted last, so an action predicted again ends with the same sequence. */
    public void resumePredicting() {
        this.isCurrentlyPredicting = true;
        PredictionBatch batch = serverIsCurrentlyProcessingThesePredictions.remove(clientPredictionSequence);
        if (batch != null) this.currentlyChangedBlocks = batch.blocks();
    }

    /** Minecraft#pick precedes all local block predictions in handleKeybinds. */
    public void beginSelectionSnapshot() {
        if (!selectionSnapshotActive) {
            var held = player.getInventory().getClientSelectedHeldItem();
            selectionHeldItemKey = held == null || held.isEmpty() ? "minecraft:air" : held.itemKey();
        }
        selectionSnapshotActive = true;
    }

    public String selectionHeldItemKey() {
        return readingSelectionSnapshot ? selectionHeldItemKey : null;
    }

    public boolean isReadingSelectionSnapshot() {
        return readingSelectionSnapshot;
    }

    public <T> T withSelectionHeldItemKey(String key, Supplier<T> query) {
        String previous = selectionHeldItemKey;
        selectionHeldItemKey = key;
        try {
            return query.get();
        } finally {
            selectionHeldItemKey = previous;
        }
    }

    public <T> T withSelectionSnapshot(Supplier<T> query) {
        boolean previous = readingSelectionSnapshot;
        readingSelectionSnapshot = true;
        try {
            return query.get();
        } finally {
            readingSelectionSnapshot = previous;
        }
    }

    public void endSelectionSnapshot() {
        selectionOriginalStates.clear();
        selectionOriginalBlockEntities.clear();
        selectionSnapshotActive = false;
        selectionHeldItemKey = null;
    }

    public void toggleBlockChangeDebug() {
        debugBlockChanges = !debugBlockChanges;
        player.sendMessage(Component.text("[places] ", NamedTextColor.AQUA)
                .append(Component.text(
                        "Block changes " + (debugBlockChanges ? "enabled" : "disabled") + ".", NamedTextColor.GRAY)));
    }

    /** BlockStatePredictionHandler#startPredicting; a vanilla client sends the new counter as {@code wireSequence}. */
    public void advanceClientPredictionSequence(int wireSequence) {
        if (player.isBedrockMovement()) return;
        clientPredictionSequence++;
        clientWireSequence = wireSequence;
    }

    /** ClientPacketListener#handleMovePlayer -> BlockStatePredictionHandler#onTeleport. */
    public void onClientTeleport() {
        metUnanswered.clear();
        enteredUnanswered.clear();
        if (!tracksTeleportSequence()) return;
        lastTeleportPredictionSequence = clientWireSequence;
    }

    /** BlockStatePredictionHandler#lastTeleportSequence exists from 26.1; older clients always snap back. */
    private boolean tracksTeleportSequence() {
        return !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_1);
    }

    public void resetClientPredictions() {
        player.blockActionReconciler.reset();
        endSelectionSnapshot();
        clientPredictionSequence = 0;
        clientWireSequence = 0;
        answeredPredictionSequence = -1;
        answers.clear();
        lastTeleportPredictionSequence = -1;
        isCurrentlyPredicting = false;
        currentlyChangedBlocks.clear();
        originalServerBlocks.clear();
        serverIsCurrentlyProcessingThesePredictions.clear();
        clientOnly.clear();
        rests = false;
        metUnanswered.clear();
        enteredUnanswered.clear();
        refusedUnapplied.clear();
        refusedUnsupported.clear();
        unsentSlotStart.clear();
        player.clientSideCrystals.clear();
        declaredPlacements.clear();
        unlitCrops.clear();
    }

    /** {@link #handlePredictionConfirmation(int, int)} behind a ping of its own. */
    public boolean handlePredictionConfirmation(int prediction) {
        player.sendTransaction();
        return handlePredictionConfirmation(prediction, player.lastTransactionSent.get());
    }

    /**
     * An acknowledgement of {@code prediction} is written to the client ahead of the ping {@code transaction}. True
     * when it leaves the server's state in place of a predicted one a movement has met, other than the block of
     * {@link #restOn}: the caller resyncs the client once the acknowledgement is written.
     */
    public boolean handlePredictionConfirmation(int prediction, int transaction) {
        if (prediction > answeredPredictionSequence) {
            if (answers.size() >= MAX_ANSWERS) answers.removeFirst();
            answers.addLast(new Answer(prediction, transaction));
        }
        answeredPredictionSequence = Math.max(answeredPredictionSequence, prediction);
        unsentSlotStart.answered(prediction, transaction);
        declaredPlacements.answered(prediction, transaction);
        boolean refusedUnderClient = false;
        // The server acknowledges the sequence each action carried; a vanilla client sends its prediction counter
        // there, so a batch ends at the acknowledgement of its own sequence. Every batch is scanned.
        for (Iterator<PredictionBatch> it =
                        serverIsCurrentlyProcessingThesePredictions.values().iterator();
                it.hasNext(); ) {
            PredictionBatch batch = it.next();
            if (batch.wireSequence() <= prediction) {
                boolean met = metUnanswered.remove(batch.blocks());
                boolean entered = enteredUnanswered.remove(batch.blocks());
                refusedUnderClient |= serverAnswered(batch, transaction, met, entered);
                applyBlockChanges(batch.blocks(), transaction, prediction);
                it.remove();
            }
        }
        endGhostPositionsUpTo(prediction, transaction);
        if (refusedUnderClient) {
            metUnanswered.clear();
            enteredUnanswered.clear();
        }
        return refusedUnderClient;
    }

    public boolean handlePredictionConfirmation(int prediction, CultPlayer.TrackedTransaction transaction) {
        return handlePredictionConfirmation(prediction, transaction.transaction());
    }

    /**
     * ClientLevel#handleBlockChangedAck leaves each position of an acknowledged prediction with the newest state the
     * server sent before the acknowledgement, once the client processes it; until the ping {@code transaction} is
     * answered the client holds its prediction, and so does the world. Where that state is not the predicted one, the
     * server's world never held the prediction: the position is in {@link #refusedUnapplied} until that answer. A
     * block placed against one the server holds that a movement has {@code met} is the one of {@link #restOn}. True
     * when a movement has {@code met} such a position holding a block that stands against no block the server holds,
     * or the client already rests on another. ClientLevel#syncBlockState moves the client out of a refused dig only if
     * its box is inside the restored block when it applies the answer, which {@link #meetsRefusalUnderClient} reads
     * from the movement; true for a refused dig of a batch a movement {@code entered} before the answer, a move the
     * server rejected.
     */
    private boolean serverAnswered(PredictionBatch answered, int transaction, boolean met, boolean entered) {
        if (player.isBedrockMovement() || !player.getSetbackTeleportUtil().resyncsClient()) return false;
        boolean refused = false;
        boolean returned = false;
        for (BlockPos pos : answered.blocks()) {
            long position = pos.asLong();
            BlockPrediction prediction = originalServerBlocks.get(position);
            if (prediction == null || prediction.getForBlockUpdate() != answered.blocks()) continue;
            if (refusedUnapplied.get(position) == answered.blocks()) continue;
            int server = getServerSentBlockStateIdAt(pos);
            int predicted = getBlockStateIdAt(pos);
            if (server == UNKNOWN_SERVER_STATE || server == predicted) continue;
            refused = true;
            refusedUnapplied.put(position, answered.blocks());
            if (isAir(predicted)) {
                returned |= entered;
                continue;
            }
            if (!rests && standsAgainstServerBlock(pos)) {
                if (met) restOn(position);
                continue;
            }
            refusedUnsupported.add(position);
            returned |= met;
        }
        if (refused) player.latencyUtils.addRealTimeTask(transaction, () -> clientApplied(answered.blocks()));
        return returned;
    }

    /** The client applied the acknowledgement that ended the prediction of {@code blocks}. */
    private void clientApplied(List<BlockPos> blocks) {
        metUnanswered.remove(blocks);
        for (BlockPos pos : blocks) {
            long position = pos.asLong();
            if (refusedUnapplied.get(position) != blocks) continue;
            refusedUnapplied.remove(position);
            refusedUnsupported.remove(position);
        }
    }

    /** Whether the position of {@link #refusedUnapplied} still holds the prediction of {@code blocks}. */
    private boolean holdsRefused(long position, List<BlockPos> blocks) {
        BlockPrediction prediction = originalServerBlocks.get(position);
        return prediction != null && prediction.getForBlockUpdate() == blocks;
    }

    /**
     * MultiPlayerGameMode#useItemOn places a block against the one it clicked. Whether a block the server holds shares
     * a face with {@code pos}; one predicted for a use the server has not answered is none.
     */
    private boolean standsAgainstServerBlock(BlockPos pos) {
        for (int face = 0; face < 6; face++) {
            int x = pos.getX() + (face == 0 ? -1 : face == 1 ? 1 : 0);
            int y = pos.getY() + (face == 2 ? -1 : face == 3 ? 1 : 0);
            int z = pos.getZ() + (face == 4 ? -1 : face == 5 ? 1 : 0);
            BlockPrediction pending = originalServerBlocks.get(BlockPos.asLong(x, y, z));
            int state = pending == null ? getBlockStateIdAt(x, y, z) : stateIdOrAir(pending.getOriginalBlockId());
            if (!isAir(state)) return true;
        }
        return false;
    }

    private static boolean isAir(int state) {
        return DataTables.defaults().registry().facts(state).has(StateFacts.AIR);
    }

    /**
     * Whether the movement from {@code from} to {@code to}, or one before it since the client was last placed, met a
     * block predicted for an action the server has not answered, or one of {@link #refusedUnapplied}. The server's
     * world may not hold that block, so where such a movement leads is no setback target.
     */
    public boolean meetsUnansweredPrediction(Vec3 from, Vec3 to) {
        if (serverIsCurrentlyProcessingThesePredictions.isEmpty() && refusedUnapplied.isEmpty()) return false;
        SimpleCollisionBox movement = movementBox(from, to);
        for (var refused : refusedUnapplied.long2ObjectEntrySet()) {
            List<BlockPos> blocks = refused.getValue();
            long position = refused.getLongKey();
            if (metUnanswered.contains(blocks) || !holdsRefused(position, blocks)) continue;
            if (movement.isIntersected(new SimpleCollisionBox(BlockPos.of(position)))) metUnanswered.add(blocks);
        }
        for (PredictionBatch batch : serverIsCurrentlyProcessingThesePredictions.values()) {
            if (metUnanswered.contains(batch.blocks())) continue;
            for (BlockPos pos : batch.blocks()) {
                BlockPrediction prediction = originalServerBlocks.get(pos.asLong());
                if (prediction == null || prediction.getForBlockUpdate() != batch.blocks()) continue;
                if (!movement.isIntersected(new SimpleCollisionBox(pos))) continue;
                metUnanswered.add(batch.blocks());
                break;
            }
        }
        return !metUnanswered.isEmpty();
    }

    /**
     * Whether the movement from {@code from} to {@code to} meets a position of {@link #refusedUnapplied} the server's
     * world holds nothing to stand on at: one whose predicted state stands against no block the server holds, or a
     * second one besides the block of {@link #restOn}. The first other one it meets becomes the block of
     * {@link #restOn}. The client returns to the server's position from any of them, and from a refused dig whose
     * block the server holds when the client's box, {@code fromBody} at the start and {@code toBody} at the end,
     * enters that block's collision shape (see {@link #insideServerBlock}). A dig the server has not answered that the
     * movement enters that way is in {@link #enteredUnanswered}.
     */
    public boolean meetsRefusalUnderClient(
            Vec3 from, Vec3 to, Supplier<SimpleCollisionBox> fromBody, Supplier<SimpleCollisionBox> toBody) {
        if (refusedUnapplied.isEmpty() && serverIsCurrentlyProcessingThesePredictions.isEmpty()) return false;
        SimpleCollisionBox start = null;
        SimpleCollisionBox end = null;
        for (PredictionBatch batch : serverIsCurrentlyProcessingThesePredictions.values()) {
            if (enteredUnanswered.contains(batch.blocks())) continue;
            for (BlockPos pos : batch.blocks()) {
                BlockPrediction prediction = originalServerBlocks.get(pos.asLong());
                if (prediction == null || prediction.getForBlockUpdate() != batch.blocks()) continue;
                if (!isAir(getBlockStateIdAt(pos))) continue;
                if (start == null) {
                    start = fromBody.get();
                    end = toBody.get();
                }
                if (!insideServerBlock(pos, start, end)) continue;
                enteredUnanswered.add(batch.blocks());
                break;
            }
        }
        if (refusedUnapplied.isEmpty()) return false;
        SimpleCollisionBox movement = movementBox(from, to);
        for (var refused : refusedUnapplied.long2ObjectEntrySet()) {
            long position = refused.getLongKey();
            if (!holdsRefused(position, refused.getValue())) continue;
            BlockPos pos = BlockPos.of(position);
            if (isAir(getBlockStateIdAt(pos))) {
                if (start == null) {
                    start = fromBody.get();
                    end = toBody.get();
                }
                if (insideServerBlock(pos, start, end)) return true;
                continue;
            }
            if (!movement.isIntersected(new SimpleCollisionBox(pos))) continue;
            if (refusedUnsupported.contains(position) || rests && restsOn != position) return true;
            restOn(position);
        }
        return false;
    }

    /**
     * Whether the client's box moving from {@code start} to {@code end} enters the collision shape of the state the
     * server holds at {@code pos}: Entity#isColliding at either end, which a box touching a face does not meet, or
     * AABB#collidedAlongVector between them.
     */
    private boolean insideServerBlock(BlockPos pos, SimpleCollisionBox start, SimpleCollisionBox end) {
        CollisionBox shape = NativeBlockCollisionHelper.getCollisionBox(
                player, serverHolds(pos), pos.getX(), pos.getY(), pos.getZ(), Math.min(start.minY, end.minY));
        if (shape.isIntersected(start) || shape.isIntersected(end)) return true;
        List<SimpleCollisionBox> parts = new ArrayList<>();
        shape.downCast(parts);
        return start.collidedAlongVector(end.getCenter().subtract(start.getCenter()), parts);
    }

    /**
     * The server handles a packet after every update it has sent, so its newest sent state is the one it holds; while
     * that is unknown, the retained state.
     */
    private int serverHolds(BlockPos pos) {
        int sent = getServerSentBlockStateIdAt(pos);
        return sent != UNKNOWN_SERVER_STATE ? sent : stateIdOrAir(getServerBlockStateIdAt(pos));
    }

    private static SimpleCollisionBox movementBox(Vec3 from, Vec3 to) {
        SimpleCollisionBox movement = new SimpleCollisionBox(from, to).sort();
        movement.expandMax(0.33, 1.83, 0.33);
        movement.expandMin(-0.33, -0.03, -0.33);
        return movement;
    }

    /** ClientLevel#handleBlockChangedAck: the client has ended every prediction up to this sequence. */
    private void endGhostPositionsUpTo(int prediction, int transaction) {
        if (player.isBedrockMovement()) return;
        player.latencyUtils.addRealTimeTask(transaction, () -> {
            player.getGhostBlockMitigator().onClientAck(prediction);
            boolean snapsBack = !tracksTeleportSequence() || lastTeleportPredictionSequence < prediction;
            for (var ended : clientOnly.endUpTo(prediction)) clientEndedHold(ended, snapsBack);
            declaredPlacements.endUpTo(prediction);
            unlitCrops.values().removeIf(sequence -> sequence <= prediction);
        });
    }

    /**
     * ClientLevel#syncBlockState for a state only the client held; the world kept the server's. Entity#rideTick seats a
     * rider again in the same tick.
     */
    private void clientEndedHold(ClientOnlyBlocks.Ended ended, boolean snapsBack) {
        BlockPos pos = BlockPos.of(ended.position());
        int state = getBlockStateIdAt(pos);
        if (!snapsBack || player.inVehicle() || state == ended.state() || !clientIsInside(pos, state)) return;
        clientSyncedBlock(pos, state, ended.origin(), true);
    }

    /**
     * The position a prediction made now keeps. While a correction is in flight nothing vouches for where the client
     * went, so only a free position less than one tick's sprint from the correction's, and no higher, is kept.
     */
    private @Nullable Vec3 predictionOrigin() {
        Vec3 at = new Vec3(player.x, player.y, player.z);
        var setbacks = player.getSetbackTeleportUtil();
        if (!setbacks.shouldBlockMovement() && !setbacks.isPendingSetback()) return at;
        SetBackData required = setbacks.getRequiredSetBack();
        if (required == null) return null;
        Vec3 target = required.getTeleportData().getLocation();
        boolean near = at.y <= target.y && at.distanceToSqr(target) < UNVOUCHED_STEP * UNVOUCHED_STEP;
        SimpleCollisionBox inside = player.boundingBox.copy().expand(-SimpleCollisionBox.COLLISION_EPSILON);
        return near && Collisions.isEmpty(player, inside) ? at : null;
    }

    /**
     * The client wrote {@code state} with the prediction of a use that carried {@code sequence} and that the server
     * does not receive. The world keeps the server's state at {@code pos}.
     */
    public void holdClientOnly(BlockPos pos, int state, int sequence) {
        if (player.isBedrockMovement()) return;
        long position = pos.asLong();
        // A later click of this client tick selects with the pick taken before this write, as for a forwarded use.
        if (selectionSnapshotActive && !selectionOriginalStates.containsKey(position)) {
            boolean held = !clientOnlyView && clientOnly.holds(position);
            selectionOriginalStates.put(position, held ? clientOnly.state(position) : getBlockStateIdAt(pos));
            if (!selectionOriginalBlockEntities.containsKey(position))
                selectionOriginalBlockEntities.put(position, clientBlockEntities.stored(pos));
        }
        BlockPrediction pending = originalServerBlocks.get(position);
        clientOnly.hold(
                position,
                ViaClientBlockShapeMappings.clientBlockStateId(player, stateIdOrAir(state)),
                sequence,
                false,
                pending == null ? predictionOrigin() : pending.getPlayerPosition());
    }

    /** Ends the hold {@link #holdClientOnly} made at {@code pos} with {@code sequence}, unless a later one replaced it. */
    public void forgetClientOnly(BlockPos pos, int sequence) {
        long position = pos.asLong();
        if (clientOnly.holds(position) && clientOnly.sequence(position) == sequence) clientOnly.forget(position);
    }

    /**
     * A predicted use wrote a crop at {@code pos}. Its CropBlock#canSurvive reads the client's light, which is unknown.
     * Until the client applies the acknowledgement of that use it holds either the crop or the block before it.
     */
    public void plantedCrop(BlockPos pos) {
        if (!player.isBedrockMovement()) unlitCrops.put(pos.asLong(), clientWireSequence);
    }

    /** Whether the client may have refused a crop of {@link #plantedCrop}. */
    public boolean mayRefuseUnlitCrops() {
        return !unlitCrops.isEmpty();
    }

    /** {@code query} in the level of a client that refused every crop of {@link #plantedCrop}. */
    public <T> T withoutUnlitCrops(java.util.function.Supplier<T> query) {
        boolean previous = cropsRefused;
        cropsRefused = true;
        try {
            return query.get();
        } finally {
            cropsRefused = previous;
        }
    }

    /** Whether the movement from {@code from} to {@code to} meets the block at {@code pos}. */
    public boolean movementMeets(BlockPos pos, Vec3 from, Vec3 to) {
        return movementBox(from, to).isIntersected(new SimpleCollisionBox(pos));
    }

    /** Whether the client holds a block state the server does not have. */
    public boolean holdsClientOnly() {
        return !clientOnly.isEmpty();
    }

    /**
     * Whether the client holds a block at {@code pos} where the server holds none. A position of
     * {@link #refusedUnapplied} holds the client's prediction in the world, and the server the state of
     * {@link #serverHolds}.
     */
    public boolean holdsBlockServerLacks(BlockPos pos) {
        long position = pos.asLong();
        if (clientOnly.holds(position) && isAir(getBlockStateIdAt(pos))) return true;
        List<BlockPos> refused = refusedUnapplied.get(position);
        if (refused == null || !holdsRefused(position, refused) || isAir(getBlockStateIdAt(pos))) return false;
        return isAir(serverHolds(pos));
    }

    /**
     * Whether the client holds a block at {@code pos} that a placement can be made against, where the server holds
     * air or a liquid: blocks BlockPlaceContext places into, not against.
     */
    public boolean holdsSupportServerLacks(BlockPos pos) {
        long position = pos.asLong();
        return clientOnly.holds(position)
                && !isAirOrLiquid(clientOnly.state(position))
                && isAirOrLiquid(getBlockStateIdAt(pos));
    }

    private static boolean isAirOrLiquid(int state) {
        var registry = DataTables.defaults().registry();
        int defaultState = registry.block(state).defaultState();
        var facts = registry.facts(defaultState);
        return facts.has(StateFacts.AIR)
                || BlockFamilies.LIQUID.test(defaultState) && facts.has(StateFacts.FLUID_SOURCE);
    }

    /**
     * The blocks of {@link ClientOnlyBlocks#placed} the movement from {@code from} to {@code to} meets: the client
     * stands on such a block until it applies the acknowledgement. After {@link #restOn}, that block alone.
     */
    public long[] placedBlocksMeeting(Vec3 from, Vec3 to) {
        LongSet placed = clientOnly.placed();
        if (placed.isEmpty() || rests && !placed.contains(restsOn)) return NO_POSITIONS;
        SimpleCollisionBox movement = new SimpleCollisionBox(from, to).sort();
        movement.expandMax(0.33, 1.83, 0.33);
        movement.expandMin(-0.33, -0.03, -0.33);
        if (rests) {
            return movement.isIntersected(new SimpleCollisionBox(BlockPos.of(restsOn)))
                    ? new long[] {restsOn}
                    : NO_POSITIONS;
        }
        LongArrayList met = new LongArrayList();
        for (LongIterator held = placed.iterator(); held.hasNext(); ) {
            long position = held.nextLong();
            if (movement.isIntersected(new SimpleCollisionBox(BlockPos.of(position)))) met.add(position);
        }
        return met.toLongArray();
    }

    /** Whether a state only the client holds lies in a block the movement from {@code from} to {@code to} meets. */
    public boolean holdsClientOnlyMeeting(Vec3 from, Vec3 to) {
        if (clientOnly.isEmpty()) return false;
        SimpleCollisionBox movement = movementBox(from, to);
        return clientOnly.holdsWithin(
                (int) Math.floor(movement.minX),
                (int) Math.floor(movement.minY),
                (int) Math.floor(movement.minZ),
                (int) Math.floor(movement.maxX),
                (int) Math.floor(movement.maxY),
                (int) Math.floor(movement.maxZ));
    }

    /** A movement met the block of {@link ClientOnlyBlocks#placed} at {@code position}. */
    public void restOn(long position) {
        rests = true;
        restsOn = position;
    }

    /** Whether the client holds the block of {@link #restOn}. */
    public boolean holdsRestBlock() {
        return rests && (clientOnly.placed().contains(restsOn) || refusedUnapplied.containsKey(restsOn));
    }

    /** A movement ended on the ground of the states the server holds. */
    public void standsOnServerGround() {
        rests = false;
    }

    /**
     * Shows the states only the client holds in place of the server's, as the ClientLevel has them. Off outside a
     * prediction that asks for it; no state is held or ended while it is on, except that a block prediction written at
     * a held position replaces the hold and keeps the server's state as its original.
     */
    public void setClientOnlyView(boolean view) {
        if (clientOnlyView == view) return;
        clientOnlyView = view;
        if (clientOnly.isEmpty()) return;
        viewWrite = true;
        try {
            clientOnly.exchange(this::exchangeClientOnly);
        } finally {
            viewWrite = false;
        }
    }

    /** Whether {@link #setClientOnlyView} shows the states only the client holds. */
    public boolean showsClientOnly() {
        return clientOnlyView;
    }

    /**
     * Shows the ClientLevel, with the states only the client holds, when one lies in a block {@code box} touches and no
     * other view already decides the states shown. The caller ends a view this turned on with
     * {@link #setClientOnlyView}{@code (false)}.
     */
    public boolean showClientLevel(SimpleCollisionBox box) {
        if (clientOnlyView || clientOnly.isEmpty() || restViewOn || !serverStateView.isEmpty()) return false;
        if (!clientOnly.holdsWithin(
                (int) Math.floor(box.minX),
                (int) Math.floor(box.minY),
                (int) Math.floor(box.minZ),
                (int) Math.floor(box.maxX),
                (int) Math.floor(box.maxY),
                (int) Math.floor(box.maxZ))) return false;
        setClientOnlyView(true);
        return true;
    }

    /** The state the ClientLevel holds at {@code pos}: the state only the client holds there, else the world's. */
    public int clientLevelStateAt(BlockPos pos) {
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        boolean shown = showClientLevel(new SimpleCollisionBox(x, y, z, x, y, z));
        try {
            return getBlockStateIdAt(pos);
        } finally {
            if (shown) setClientOnlyView(false);
        }
    }

    /** {@link #setClientOnlyView} for the state at {@code position} alone. */
    public void setRestView(long position, boolean view) {
        if (restViewOn == view) return;
        restViewOn = view;
        if (view) restView = position;
        viewWrite = true;
        try {
            clientOnly.exchange(restView, this::exchangeClientOnly);
        } finally {
            viewWrite = false;
        }
    }

    /** {@link #setRestView(long, boolean)} for the block the client rests on. */
    public void setRestView(boolean view) {
        setRestView(restsOn, view && rests);
    }

    private int exchangeClientOnly(long position, int state) {
        BlockPos pos = BlockPos.of(position);
        if (!clientHoldsBlockAt(pos.getY()) || getChunk(pos.getX() >> 4, pos.getZ() >> 4) == null) return state;
        int shown = getBlockStateIdAt(pos);
        applyBlockChangeRawDANGER(pos.getX(), pos.getY(), pos.getZ(), state, pos);
        return shown;
    }

    /**
     * Shows the server's state at every position whose prediction the client has not ended. Off outside a prediction
     * that asks for it; no prediction is made or ended while it is on.
     */
    public void setServerStateView(boolean view) {
        if (view == !serverStateView.isEmpty()) return;
        viewWrite = true;
        try {
            if (view) {
                for (BlockPrediction pending : originalServerBlocks.values()) {
                    BlockPos pos = pending.getBlockPosition();
                    int server = stateIdOrAir(pending.getOriginalBlockId());
                    int predicted = getBlockStateIdAt(pos);
                    if (predicted == server || getChunk(pos.getX() >> 4, pos.getZ() >> 4) == null) continue;
                    serverStateView.put(pos.asLong(), predicted);
                    applyBlockChangeRawDANGER(pos.getX(), pos.getY(), pos.getZ(), server, pos);
                }
            } else {
                for (var shown : serverStateView.long2IntEntrySet()) {
                    BlockPos pos = BlockPos.of(shown.getLongKey());
                    applyBlockChangeRawDANGER(pos.getX(), pos.getY(), pos.getZ(), shown.getIntValue(), pos);
                }
                serverStateView.clear();
            }
        } finally {
            viewWrite = false;
        }
    }

    /**
     * The server does not receive the action whose prediction {@link #stopPredicting} filed under {@code batch}, the
     * {@link #clientPredictionSequence} it was predicted at. Its positions get the server's states back and keep the
     * predicted ones as states only the client holds.
     */
    public void withholdPrediction(int batch) {
        PredictionBatch withheld = serverIsCurrentlyProcessingThesePredictions.remove(batch);
        if (withheld == null) return;
        boolean met = metUnanswered.remove(withheld.blocks());
        enteredUnanswered.remove(withheld.blocks());
        boolean changed = false;
        for (BlockPos pos : withheld.blocks()) {
            BlockPrediction prediction = originalServerBlocks.get(pos.asLong());
            if (prediction == null || prediction.getForBlockUpdate() != withheld.blocks()) continue;
            originalServerBlocks.remove(pos.asLong());
            int predicted = getBlockStateIdAt(pos);
            int server = stateIdOrAir(prediction.getOriginalBlockId());
            player.getGhostBlockMitigator().handleNewBlock(pos);
            if (predicted == server) continue;
            applyBlockChangeRawDANGER(pos.getX(), pos.getY(), pos.getZ(), server, pos);
            geysers.updateBlock(pos, predicted, server);
            clientOnly.hold(
                    pos.asLong(), predicted, withheld.wireSequence(), false, prediction.getPlayerPosition());
            changed = true;
        }
        if (met && changed) {
            metUnanswered.clear();
            player.getSetbackTeleportUtil().executeForceResync("withheld place");
        }
    }

    /** BlockStatePredictionHandler#currentSequence: the client's local block prediction counter. */
    public int clientPredictionSequence() {
        return clientPredictionSequence;
    }

    /** The sequence the client sent with its newest sequenced action. */
    public int clientWireSequence() {
        return clientWireSequence;
    }

    public void handleServerBlockUpdate(BlockPos pos, int state, CultPlayer.TrackedTransaction transaction) {
        queueServerBlockUpdate(pos.getX(), pos.getY(), pos.getZ(), state, transaction.transaction());
    }

    /** Records a block update at send time and applies it once the client has processed it. */
    public void queueServerBlockUpdate(int x, int y, int z, int state, int transaction) {
        long position = BlockPos.asLong(x, y, z);
        long id = serverBlockView.sent(
                position, ViaClientBlockShapeMappings.clientBlockStateId(player, stateIdOrAir(state)));
        int queuedLevel = level;
        player.latencyUtils.addRealTimeTask(transaction, () -> {
            if (queuedLevel == level)
                handleServerBlockUpdate(x, y, z, state, transaction);
            serverBlockView.applied(position, id);
        });
    }

    public void queueServerBlockUpdates(SectionBlocksUpdate update, int transaction) {
        long[] ids = new long[update.size()];
        int[] sent = {0};
        update.runUpdates((x, y, z, state) -> ids[sent[0]++] = serverBlockView.sent(
                BlockPos.asLong(x, y, z), ViaClientBlockShapeMappings.clientBlockStateId(player, stateIdOrAir(state))));
        int queuedLevel = level;
        player.latencyUtils.addRealTimeTask(transaction, () -> {
            int[] applied = {0};
            update.runUpdates((x, y, z, state) -> {
                long position = BlockPos.asLong(x, y, z);
                long id = ids[applied[0]++];
                if (queuedLevel == level) {
                    handleServerBlockUpdate(x, y, z, state, transaction);
                }
                serverBlockView.applied(position, id);
            });
        });
    }

    /** A login or dimension change was sent; earlier server blocks no longer describe the client's world. */
    public void serverWorldChangeSent() {
        serverBlockView.worldChangeSent();
        player.latencyUtils.addRealTimeTaskNext(serverBlockView::worldChangeApplied);
    }

    /**
     * The newest block state the server has sent for this position, excluding client predictions, or
     * {@link #UNKNOWN_SERVER_STATE} while the column or world is unloaded or being replaced.
     * Resynchronization packets are written after everything already sent, so they must use this.
     */
    public int getServerSentBlockStateIdAt(BlockPos pos) {
        int chunkX = pos.getX() >> 4;
        int chunkZ = pos.getZ() >> 4;
        if (serverBlockView.isUnknown(chunkX, chunkZ) || !isChunkLoaded(chunkX, chunkZ)) return UNKNOWN_SERVER_STATE;
        int sent = serverBlockView.sentState(pos.asLong());
        if (sent != ServerBlockView.UNKNOWN) return sent;
        int underneath = bedrockClientOnlyBlocks.serverState(pos.asLong());
        return underneath != BedrockClientOnlyBlocks.NONE ? underneath : getServerBlockStateIdAt(pos);
    }

    public static final int UNKNOWN_SERVER_STATE = ServerBlockView.UNKNOWN;

    public void handleServerBlockUpdate(BlockPos pos, int state, int transaction) {
        handleServerBlockUpdate(pos.getX(), pos.getY(), pos.getZ(), state, transaction);
    }

    public void handleServerBlockUpdate(int x, int y, int z, int state, int transaction) {
        // Geyser forwards it, but a Bedrock BlockSource#setBlock refuses a Y outside its dimension's heights. Geyser
        // keeps a moving piston's block to itself: the client holds whatever Geyser's own piston updates left there.
        if (player.isBedrockMovement() && (!clientHoldsBlockAt(y) || BlockIds.is(state, BlockIds.MOVING_PISTON)))
            return;
        // The client keeps its own block until its translator sends the server's again.
        if (bedrockClientOnlyBlocks.keepsServerUpdate(BlockPos.asLong(x, y, z), state)) return;
        long position = BlockPos.asLong(x, y, z);
        bedrockClientWrites.remove(position);
        if (!serverDripleaves.isEmpty()) serverDripleaves.remove(position);
        updateBlock(x, y, z, state);
    }

    /**
     * A block update the Bedrock client's translator sent on its own account, which the client has processed.
     * {@code state} is the block the client now holds; {@code serverBlock} whether that is the block the server
     * last sent for the position, as opposed to one only this client has.
     */
    public void handleBedrockClientBlockUpdate(BlockPos pos, int state, boolean serverBlock) {
        if (!clientHoldsBlockAt(pos.getY())) return;
        long position = pos.asLong();
        if (serverBlock) bedrockClientOnlyBlocks.removed(position);
        else bedrockClientOnlyBlocks.placed(position, getServerBlockStateIdAt(pos));
        bedrockClientWrites.remove(position);
        updateBlock(pos.getX(), pos.getY(), pos.getZ(), state);
    }

    /**
     * The Bedrock client broke the block here itself, which no packet reports. It holds air until the server sends
     * the block or its chunk again.
     */
    public void handleBedrockClientBlockBreak(int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        bedrockClientOnlyBlocks.broken(pos.asLong(), getServerBlockStateIdAt(pos));
        updateBlock(x, y, z, BlockIds.AIR.defaultState());
    }

    /** Whether a Bedrock client's own prediction wrote this block and no server update has replaced it since. */
    public boolean isBedrockClientWritten(int x, int y, int z) {
        return bedrockClientWrites.contains(BlockPos.asLong(x, y, z));
    }

    private void forgetClientWrites(int chunkX, int chunkZ) {
        bedrockClientOnlyBlocks.forgetChunk(chunkX, chunkZ);
        forgetClientWrites(bedrockClientWrites, chunkX, chunkZ);
        if (!serverDripleaves.isEmpty()) forgetClientWrites(serverDripleaves.keySet(), chunkX, chunkZ);
    }

    private static void forgetClientWrites(LongSet positions, int chunkX, int chunkZ) {
        if (positions.isEmpty()) return;
        positions.removeIf((long position) -> {
            BlockPos pos = BlockPos.of(position);
            return pos.getX() >> 4 == chunkX && pos.getZ() >> 4 == chunkZ;
        });
    }

    /** Whether the client's current level can hold a block at {@code y}. */
    private boolean clientHoldsBlockAt(int y) {
        return y >= clientMinHeight && y < clientMaxHeight;
    }

    private void applyBlockChanges(List<BlockPos> toApplyBlocks, int transaction, int sequence) {
        // The transaction is sent after the block-ack packet in the same clientbound bundle.
        // Vanilla processes bundle sub-packets in order on the client thread, then replies to
        // the ping, so this marker means the ack and any bundled block updates are applied.
        player.latencyUtils.addRealTimeTask(transaction, () -> {
            // BlockStatePredictionHandler#endPredictionsUpTo: no snap back after a teleport since the prediction.
            boolean snapsBack = !tracksTeleportSequence() || lastTeleportPredictionSequence < sequence;
            toApplyBlocks.forEach(vector3i -> {
                BlockPrediction predictionData = originalServerBlocks.get(vector3i.asLong());

                // We are the last to care about this prediction, remove it to stop memory leak
                // Block changes are allowed to execute out of order, because it actually doesn't matter
                if (predictionData != null && predictionData.getForBlockUpdate() == toApplyBlocks) {
                    originalServerBlocks.remove(vector3i.asLong());
                    handleAck(
                            vector3i,
                            predictionData.getOriginalBlockId(),
                            predictionData.getPlayerPosition(),
                            snapsBack);
                }
            });
        });
    }

    private void handleAck(BlockPos vector3i, int originalBlockId, Vec3 playerPosition, boolean snapsBack) {
        // make sure that this "delayed" block update is always known to the ghost block mitigator
        final GhostBlockMitigator mitigator = player.getGhostBlockMitigator();
        mitigator.handleNewBlock(vector3i);

        // If we need to change the world block state
        int state = stateIdOrAir(originalBlockId);
        if (getBlockStateIdAt(vector3i) != state) {
            updateBlock(vector3i.getX(), vector3i.getY(), vector3i.getZ(), state);
            // A later use the server did not receive keeps the client's one pending entry for the position.
            clientSyncedBlock(vector3i, state, playerPosition, snapsBack && !clientOnly.holds(vector3i.asLong()));
        }
    }

    /** Entity#isColliding of the client with {@code state} at {@code pos}. */
    private boolean clientIsInside(BlockPos pos, int state) {
        return ClientBlockShapes.movement(player, state, pos.getX(), pos.getY(), pos.getZ())
                .isIntersected(player.boundingBox);
    }

    /** ClientLevel#syncBlockState left {@code state} at {@code vector3i} in place of the client's prediction. */
    private void clientSyncedBlock(BlockPos vector3i, int state, Vec3 playerPosition, boolean snapsBack) {
        if (playerPosition == null) {
            // A null position means a teleport preceded this block ack; resync so an illegal block change cannot
            // validate it.
            final SetbackTeleportUtil setbackUtil = player.getSetbackTeleportUtil();
            setbackUtil.executeForceResync("block ack");
        } else if (snapsBack && clientIsInside(vector3i, state)) {
            // The player will teleport themselves if they get stuck in the reverted block
            player.lastX = player.x;
            player.lastY = player.y;
            player.lastZ = player.z;
            player.x = playerPosition.x;
            player.y = playerPosition.y;
            player.z = playerPosition.z;
            player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, player.x, player.y, player.z);
            // ClientLevel#syncBlockState snaps with Entity#absSnapTo and sends nothing: the client picks its next
            // use-on or dig from here, before any movement reports it.
            player.packetStateData.clientSidePosition = playerPosition;
        }
    }

    /**
     * A block a prediction wrote: the state and block entity the world held before it, the block only the client held
     * there, and the pending prediction it took over, if any.
     */
    record ReplacedBlock(
            BlockPos pos,
            int state,
            @Nullable BlockEntityData blockEntity,
            ClientOnlyBlocks.@Nullable Held clientOnly,
            @Nullable BlockPrediction earlier) {}

    /** The blocks the open prediction replaces from here to {@link #stopPredicting}, each write in order. */
    List<ReplacedBlock> trackReplacedBlocks() {
        replacedBlocks = new ArrayList<>(1);
        return replacedBlocks;
    }

    /**
     * The client never wrote the prediction filed under {@code localSequence}, whose writes replaced {@code replaced}:
     * its level still holds those blocks, and an earlier prediction it took over is pending again. The caller proves
     * that the client applied no server packet since the prediction.
     */
    void withdrawPrediction(int localSequence, List<ReplacedBlock> replaced) {
        PredictionBatch batch = serverIsCurrentlyProcessingThesePredictions.remove(localSequence);
        if (batch != null) {
            metUnanswered.remove(batch.blocks());
            enteredUnanswered.remove(batch.blocks());
        }
        for (ReplacedBlock block : replaced.reversed()) {
            BlockPos pos = block.pos();
            if (block.earlier() == null) originalServerBlocks.remove(pos.asLong());
            else originalServerBlocks.put(pos.asLong(), block.earlier());
            ClientOnlyBlocks.Held held = block.clientOnly();
            if (held != null) {
                clientOnly.hold(pos.asLong(), held.state(), held.sequence(), held.placed(), held.origin());
            }
            int predicted = getBlockStateIdAt(pos);
            player.getGhostBlockMitigator().handleNewBlock(pos);
            if (predicted == block.state()) continue;
            applyBlockChangeRawDANGER(pos.getX(), pos.getY(), pos.getZ(), block.state(), pos);
            clientBlockEntities.restore(pos, block.state(), block.blockEntity());
            geysers.updateBlock(pos, predicted, block.state());
        }
    }

    public void stopPredicting(int wireSequence) {
        this.isCurrentlyPredicting = false; // We aren't in a block place or use item
        replacedBlocks = null;

        if (this.currentlyChangedBlocks.isEmpty()) return; // Nothing to change

        List<BlockPos> toApplyBlocks =
                this.currentlyChangedBlocks; // We must now track the client applying the server predicted blocks
        this.currentlyChangedBlocks = new LinkedList<>(); // Reset variable without changing original

        // Only a client whose actions go unacknowledged reaches this; its oldest prediction reverts to the server.
        if (serverIsCurrentlyProcessingThesePredictions.size() >= MAX_PENDING_PREDICTIONS) {
            Iterator<PredictionBatch> oldest =
                    serverIsCurrentlyProcessingThesePredictions.values().iterator();
            PredictionBatch batch = oldest.next();
            metUnanswered.remove(batch.blocks());
            enteredUnanswered.remove(batch.blocks());
            applyBlockChanges(batch.blocks(), player.lastTransactionSent.get() + 1, batch.wireSequence());
            oldest.remove();
        }
        // Keyed by the local counter so a repeated wire sequence cannot replace a pending batch.
        serverIsCurrentlyProcessingThesePredictions.put(
                clientPredictionSequence, new PredictionBatch(wireSequence, toApplyBlocks));
    }

    public UnsentSlotStart unsentSlotStart() {
        return unsentSlotStart;
    }

    public DeclaredPlacements declaredPlacements() {
        return declaredPlacements;
    }

    /** Puts {@code state} in place of the one a pending prediction wrote at {@code pos}; its answer still ends it. */
    void replacePrediction(BlockPos pos, int state) {
        BlockPrediction prediction = originalServerBlocks.get(pos.asLong());
        if (prediction == null || isCurrentlyPredicting) return;
        predictInto(prediction.getForBlockUpdate(), prediction.getSequence(), true, () -> updateBlock(pos, state));
    }

    /**
     * Predicts {@code action}, which the client took in an earlier tick under the counter {@code localSequence} and the
     * wire sequence {@code wireSequence}, so this tick's pick sees it. An acknowledgement of that sequence written ahead
     * of the ping {@code answeredBy} ends it at that ping, as {@link #handlePredictionConfirmation(int, int)} would
     * have; {@link UnsentSlotStart#NOT_ANSWERED} leaves it to the acknowledgement still to come.
     */
    public void predictEarlierAction(int localSequence, int wireSequence, int answeredBy, Runnable action) {
        predictPastAction(localSequence, wireSequence, answeredBy, true, action);
    }

    /**
     * Predicts {@code action} for a use the client shows only now to have succeeded, under the counter and the wire
     * sequence it was sent with. The server may have answered it already: the client's own change then ends at that
     * answer's ping, and is not predicted once the client has handled it. Returns whether it was predicted.
     */
    public boolean repeatPrediction(int localSequence, int wireSequence, Runnable action) {
        int answeredBy = answeredBy(wireSequence);
        int received = player.lastTransactionReceived.get();
        // A counter not reached yet belongs to a level the client has left.
        if (isCurrentlyPredicting
                || localSequence > clientPredictionSequence
                || answeredBy != UnsentSlotStart.NOT_ANSWERED && received >= answeredBy) return false;
        predictPastAction(localSequence, wireSequence, answeredBy, false, action);
        return true;
    }

    /**
     * The ping behind the first answer that covers {@code wireSequence}, the last one received where that answer is no
     * longer kept, or {@link UnsentSlotStart#NOT_ANSWERED}.
     */
    private int answeredBy(int wireSequence) {
        if (wireSequence > answeredPredictionSequence) return UnsentSlotStart.NOT_ANSWERED;
        Answer oldest = answers.peekFirst();
        if (oldest == null || answers.size() >= MAX_ANSWERS && wireSequence <= oldest.sequence()) {
            return player.lastTransactionReceived.get();
        }
        for (Answer answer : answers) if (answer.sequence() >= wireSequence) return answer.transaction();
        return player.lastTransactionReceived.get();
    }

    /** {@link #predictEarlierAction} for an action of this client tick, whose pick came before it. */
    void predictActionOfThisTick(int localSequence, int wireSequence, int answeredBy, Runnable action) {
        predictPastAction(localSequence, wireSequence, answeredBy, false, action);
    }

    private void predictPastAction(
            int localSequence, int wireSequence, int answeredBy, boolean earlierTick, Runnable action) {
        if (isCurrentlyPredicting) return;
        PredictionBatch pending = serverIsCurrentlyProcessingThesePredictions.get(localSequence);
        if (pending != null) {
            predictInto(pending.blocks(), wireSequence, earlierTick, action);
            return;
        }
        List<BlockPos> blocks = new LinkedList<>();
        predictInto(blocks, wireSequence, earlierTick, action);
        if (blocks.isEmpty()) return;
        PredictionBatch batch = new PredictionBatch(wireSequence, blocks);
        if (answeredBy == UnsentSlotStart.NOT_ANSWERED) {
            serverIsCurrentlyProcessingThesePredictions.put(localSequence, batch);
            return;
        }
        serverAnswered(batch, answeredBy, false, false);
        applyBlockChanges(blocks, answeredBy, wireSequence);
    }

    private void predictInto(List<BlockPos> blocks, int wireSequence, boolean earlierTick, Runnable action) {
        List<BlockPos> current = currentlyChangedBlocks;
        int currentWire = clientWireSequence;
        currentlyChangedBlocks = blocks;
        clientWireSequence = wireSequence;
        isCurrentlyPredicting = true;
        predictingEarlierTick = earlierTick;
        try {
            action.run();
        } finally {
            isCurrentlyPredicting = false;
            predictingEarlierTick = false;
            currentlyChangedBlocks = current;
            clientWireSequence = currentWire;
        }
    }

    /** The highest sequence among predictions no acknowledgement has ended, or -1 when there are none. */
    public int highestUnacknowledgedPredictionSequence() {
        int highest = -1;
        for (PredictionBatch batch : serverIsCurrentlyProcessingThesePredictions.values()) {
            highest = Math.max(highest, batch.wireSequence());
        }
        return highest;
    }

    /** The positions of every prediction no acknowledgement has ended. */
    public List<BlockPos> unacknowledgedPredictionPositions() {
        List<BlockPos> positions = new ArrayList<>();
        for (PredictionBatch batch : serverIsCurrentlyProcessingThesePredictions.values()) {
            positions.addAll(batch.blocks());
        }
        return positions;
    }

    private record PredictionBatch(int wireSequence, List<BlockPos> blocks) {}

    private record Answer(int sequence, int transaction) {}

    public static long chunkPositionToLong(int x, int z) {
        return ((x & 0xFFFFFFFFL) << 32L) | (z & 0xFFFFFFFFL);
    }

    private static int chunkXFromPosition(long chunkPosition) {
        return (int) (chunkPosition >> 32);
    }

    private static int chunkZFromPosition(long chunkPosition) {
        return (int) chunkPosition;
    }

    public void updateBlock(BlockPos pos, int state) {
        updateBlock(pos.getX(), pos.getY(), pos.getZ(), state);
    }

    /**
     * Level#setBlockAndUpdate on the client's own world outside a prediction: the write, and the neighbor shape
     * updates no client guard skips. The writes stay until the server's block updates replace them.
     */
    public void setClientBlockAndUpdate(BlockPos pos, int state) {
        ClientPistonLevel.of(this).setBlock(pos, state, 3);
    }

    public void ensureValidationChunkLoaded(int chunkX, int chunkZ) {
        if (!clientChunkCache.load(chunkX, chunkZ)) return;
        long chunkPosition = chunkPositionToLong(chunkX, chunkZ);
        if (chunks.containsKey(chunkPosition)) {
            return;
        }

        int sectionCount = lastClientboundDimension.sectionCount();
        sectionPoolLeases.retain(visibleDimension, chunkX, chunkZ, sectionCount);
        chunks.put(chunkPosition, new CachedChunk(new CachedSection[sectionCount], player.lastTransactionSent.get()));
        chunksChanged();
        chunkDimensions.put(chunkPosition, visibleDimension);
        if (player.compensatedEntities != null) player.compensatedEntities.onClientChunkTicking(chunkX, chunkZ, true);
    }

    public void markForBlockPrediction(BlockPos pos) {
        if (player.isBedrockMovement()) return;
        currentlyChangedBlocks.add(pos);
    }

    public boolean hasPendingBlockPrediction(BlockPos pos) {
        return originalServerBlocks.containsKey(pos.asLong());
    }

    public boolean hasPendingBlockPredictions() {
        return !originalServerBlocks.isEmpty();
    }

    /**
     * Whether the client still shows its own prediction at {@code pos} although the ack answering it was sent, so
     * {@link #getServerSentBlockStateIdAt} holds the server's verdict on it.
     */
    public boolean hasAnsweredBlockPrediction(BlockPos pos) {
        BlockPrediction pending = originalServerBlocks.get(pos.asLong());
        return pending != null && pending.getSequence() <= answeredPredictionSequence;
    }

    /** Retained server state, excluding local predictions and projectile hits. */
    public int getServerBlockStateIdAt(BlockPos pos) {
        long position = pos.asLong();
        if (!serverDripleaves.isEmpty()) {
            int state = serverDripleaves.getOrDefault(position, UNKNOWN_SERVER_STATE);
            if (state != UNKNOWN_SERVER_STATE) return state;
        }
        BlockPrediction pending = originalServerBlocks.get(position);
        return pending == null ? getBlockStateIdAt(pos) : pending.getOriginalBlockId();
    }

    /** ClientPacketListener.handleGameEvent and Level.setRainLevel (26.3). */
    public void applyClientWeather(GameEventType event, float level) {
        switch (event) {
            case START_RAINING -> {
                clientRainLevel = 0.0F;
                isRaining = true;
            }
            case STOP_RAINING -> {
                clientRainLevel = 1.0F;
                isRaining = false;
            }
            case RAIN_LEVEL_CHANGE -> {
                clientRainLevel = Math.clamp(level, 0.0F, 1.0F);
                isRaining = level > 0.2F;
            }
            default -> {}
        }
    }

    private boolean clientIsRaining() {
        // Keep the existing coarse isRaining view for movement; actions use the
        // native received level and dimension weather restrictions.
        return hasSkyLight
                && visibleDimensionType != null
                && !visibleDimensionType.hasCeiling()
                && !visibleDimension.equals("minecraft:the_end")
                && clientRainLevel > 0.2;
    }

    /** Level.precipitationAt (26.3), retaining only the inputs needed by trident use. */
    public boolean clientIsRainingAt(BlockPos pos) {
        if (!clientIsRaining() || clientMotionBlockingHeightAt(pos.getX(), pos.getZ()) > pos.getY()) return false;
        // The Bedrock bridge keeps the heightmap test alone.
        if (!player.isBedrockMovement() && !clientCanSeeSkyAboveMotionBlocking(pos)) return false;
        return player.getWorldRegistries()
                .canRain(
                        clientBiomeKeyAt(pos),
                        new ac.cult.blocksim.engine.BlockPos(pos.getX(), pos.getY(), pos.getZ()),
                        clientSeaLevel);
    }

    /**
     * BlockAndLightGetter#canSeeSky, sky light 15, at a position no lower than its column's MOTION_BLOCKING height.
     * ChunkSkyLightSources gives full sky light to every position below no occluded edge. Above that height the only
     * shape LightEngine#getOcclusionShape occludes with is a snow layer's, which leaves its own block full sky light
     * and stands on a motion-blocking block. An edge there occludes exactly when its lower block dampens light
     * (BlockBehaviour#getLightDampening): powder snow and cobwebs stop rain from reaching the blocks they fill.
     */
    private boolean clientCanSeeSkyAboveMotionBlocking(BlockPos pos) {
        CachedChunk column = getChunk(pos.getX() >> 4, pos.getZ() >> 4);
        if (column == null) return true;
        var registry = DataTables.defaults().registry();
        int top = minHeight + column.heightmapScanHeight();
        for (int y = Math.max(pos.getY(), minHeight); y < top; y++) {
            var facts = registry.facts(getBlockStateIdAt(pos.getX(), y, pos.getZ()));
            if (facts.has(StateFacts.SOLID_RENDER) || !facts.has(StateFacts.PROPAGATES_SKYLIGHT)) return false;
        }
        return true;
    }

    /** Level.getHeight(MOTION_BLOCKING): first available Y, including missing/out-of-world fallbacks. */
    public int clientMotionBlockingHeightAt(int x, int z) {
        if (x < -30000000 || x >= 30000000 || z < -30000000 || z >= 30000000) return clientSeaLevel + 1;
        var chunk = getChunk(x >> 4, z >> 4);
        return minHeight
                + (chunk == null || chunk.motionHeightmap == null
                        ? 0
                        : chunk.motionHeightmap.get((x & 15) | ((z & 15) << 4)));
    }

    public void applyClientMotionHeightmap(String dimension, int x, int z, long[] received) {
        if (!dimension.equals(visibleDimension) || !dimension.equals(dimensionForChunk(x, z))) return;
        var chunk = getChunk(x, z);
        if (chunk != null && !chunk.motionHeightmap().load(received))
            chunk.motionHeightmap.prime(chunk.heightmapScanHeight(), chunk::stateAtIndex, motionBlockingPredicate());
    }

    private IntPredicate motionBlockingPredicate() {
        var data = DataTables.defaults();
        var source =
                player.user.getCultConnection().dispatcher().runtime().data().version();
        var client = player.isBedrockMovement()
                ? source
                : ProtocolVersion.of(player.getClientVersion().getProtocolVersion());
        if (!client.atLeast(ProtocolVersion.V26_3)) {
            // Through 26.2, BlockStateBase.blocksMotion uses legacy solidity with these two exceptions.
            return state -> !data.registry().facts(state).fluid().equals("minecraft:empty")
                    || data.registry().facts(state).has(StateFacts.SOLID)
                            && !data.registry().block(state).key().equals("minecraft:cobweb")
                            && !data.registry().block(state).key().equals("minecraft:bamboo_sapling");
        }
        String key = "block:minecraft:blocks_motion_in_heightmap";
        Set<String> blocks = data.tags().getOrDefault(key, Set.of());
        if (player.registryState != null) {
            blocks = player.registryState
                    .blockSimulatorTags(source, client, data)
                    .tags()
                    .getOrDefault(key, blocks);
        }
        Set<String> opaqueBlocks = blocks;
        return state -> opaqueBlocks.contains(data.registry().block(state).key())
                || !data.registry().facts(state).fluid().equals("minecraft:empty");
    }

    public record PendingPrediction(BlockPos position, int sequence, int retained, int predicted) {}

    /** Immutable observations for the opt-in client snapshot comparison. */
    public List<PendingPrediction> pendingPredictionSnapshot() {
        return originalServerBlocks.values().stream()
                .map(prediction -> new PendingPrediction(
                        prediction.getBlockPosition(),
                        prediction.getSequence(),
                        prediction.getOriginalBlockId(),
                        prediction.getPredictedBlockId()))
                .toList();
    }

    /** {@link #tiltDripleaf} once the local player's own tick, which comes before the projectile's, is predicted. */
    public void tiltDripleafAfterPlayer(int x, int y, int z) {
        dripleavesHitAfterPlayer.add(new BlockPos(x, y, z));
    }

    public void finishProjectileHits() {
        if (dripleavesHitAfterPlayer.isEmpty()) return;
        for (BlockPos leaf : dripleavesHitAfterPlayer) tiltDripleaf(leaf.getX(), leaf.getY(), leaf.getZ());
        dripleavesHitAfterPlayer.clear();
    }

    /** BigDripleafBlock#onProjectileHit sets Tilt.FULL on the client. The reset is a server block tick. */
    public void tiltDripleaf(int x, int y, int z) {
        int state = getBlockStateIdAt(x, y, z);
        if (!BlockProps.TILT.has(state)) return;
        int tilted = BlockProps.TILT.with(state, 3);
        if (tilted == state) return;
        long position = BlockPos.asLong(x, y, z);
        if (!clientOnly.holds(position) && !originalServerBlocks.containsKey(position))
            serverDripleaves.putIfAbsent(position, state);
        updateClientLevelBlock(x, y, z, tilted);
    }

    /**
     * A block the client's own level sets without a prediction or a server update, as PistonBaseBlock#triggerEvent and
     * PistonMovingBlockEntity do. ClientLevel#setBlock writes it over a pending prediction and leaves the state the
     * server verified there, which BlockStatePredictionHandler#endPredictionsUpTo puts back at the acknowledgement.
     */
    int updateClientLevelBlock(int x, int y, int z, int newState) {
        long position = BlockPos.asLong(x, y, z);
        BlockPrediction pending =
                isCurrentlyPredicting || player.isBedrockMovement() ? null : originalServerBlocks.remove(position);
        try {
            return updateBlock(x, y, z, newState);
        } finally {
            if (pending != null) originalServerBlocks.put(position, pending);
        }
    }

    public int updateBlock(int x, int y, int z, int newState) {
        newState = ViaClientBlockShapeMappings.clientBlockStateId(player, stateIdOrAir(newState));
        BlockPos asVector = new BlockPos(x, y, z);
        BlockPrediction prediction = originalServerBlocks.get(asVector.asLong());
        int original = getBlockStateIdAt(asVector);
        if (isCurrentlyPredicting && selectionSnapshotActive && !predictingEarlierTick) {
            selectionOriginalStates.putIfAbsent(asVector.asLong(), original);
            if (!selectionOriginalBlockEntities.containsKey(asVector.asLong()))
                selectionOriginalBlockEntities.put(asVector.asLong(), clientBlockEntities.stored(asVector));
        }

        if (isCurrentlyPredicting && player.isBedrockMovement()) bedrockClientWrites.add(asVector.asLong());
        int serverState = isCurrentlyPredicting && clientOnlyView && clientOnly.holds(asVector.asLong())
                ? clientOnly.state(asVector.asLong())
                : original;
        if (isCurrentlyPredicting && !player.isBedrockMovement()) {
            if (replacedBlocks != null) {
                replacedBlocks.add(new ReplacedBlock(
                        asVector,
                        serverState,
                        clientBlockEntities.stored(asVector),
                        clientOnly.holds(asVector.asLong())
                                ? clientOnly.held(
                                        asVector.asLong(),
                                        clientOnlyView ? original : clientOnly.state(asVector.asLong()))
                                : null,
                        prediction == null
                                ? null
                                : new BlockPrediction(
                                        prediction.getForBlockUpdate(),
                                        prediction.getBlockPosition(),
                                        prediction.getOriginalBlockId(),
                                        prediction.getPredictedBlockId(),
                                        prediction.getPlayerPosition(),
                                        prediction.getSequence())));
            }
            if (prediction == null) {
                originalServerBlocks.put(
                        asVector.asLong(),
                        new BlockPrediction(
                                currentlyChangedBlocks,
                                asVector,
                                serverState,
                                newState,
                                clientOnly.holds(asVector.asLong())
                                        ? clientOnly.origin(asVector.asLong())
                                        : predictionOrigin(),
                                clientWireSequence)); // Remember server controlled block type
            } else {
                prediction.setForBlockUpdate(
                        currentlyChangedBlocks); // Block existing there was placed by client, mark block to have a new
                // prediction
                prediction.setPredictedBlockId(newState);
                prediction.setSequence(clientWireSequence);
            }
            currentlyChangedBlocks.add(asVector);
        }
        if (isCurrentlyPredicting) clientOnly.forget(asVector.asLong());

        final GhostBlockMitigator ghostBlockMitigator = player.getGhostBlockMitigator();

        if (!isCurrentlyPredicting && prediction != null) {
            // Reconciliation must not overwrite the local predicted state while the prediction is still pending.
            // Only update the stored rollback target; the actual local block stays client-predicted until
            // confirmation handling decides whether to keep it or restore the original server state.
            prediction.setOriginalBlockId(newState);
            ghostBlockMitigator.handleUpdateServerBlockState(asVector, newState);
            return original;
        }

        ghostBlockMitigator.handleNewBlock(asVector);

        // This works because of how we optimized wrappedblockstate (avoid messing with inner tick predictions)
        if (getBlockStateIdAt(asVector) == newState) return original;

        if (isCurrentlyPredicting) player.compensatedEntities.clientItems.predictedBlockChange(x, y, z);
        applyBlockChangeRawDANGER(x, y, z, newState, asVector);
        geysers.updateBlock(asVector, serverState, newState);
        if (debugBlockChanges && isCurrentlyPredicting && getBlockStateIdAt(asVector) == newState) {
            String state = DataTables.defaults().registry().serialize(newState);
            if (state.startsWith("minecraft:")) state = state.substring("minecraft:".length());
            player.sendMessage(Component.text("[places] ", NamedTextColor.AQUA)
                    .append(Component.text(x + ", " + y + ", " + z, NamedTextColor.GRAY))
                    .append(Component.text(" → ", NamedTextColor.DARK_GRAY))
                    .append(Component.text(state, NamedTextColor.GREEN)));
        }
        return original;
    }

    public void applyBlockChangeRawDANGER(int x, int y, int z, int combinedState) {
        applyBlockChangeRawDANGER(x, y, z, combinedState, null);
    }

    /** Reuse updateBlock's owned immutable position; standalone writes still create their own callback input. */
    private void applyBlockChangeRawDANGER(int x, int y, int z, int combinedState, BlockPos position) {
        if (!clientHoldsBlockAt(y)) return;
        combinedState = ViaClientBlockShapeMappings.clientBlockStateId(player, stateIdOrAir(combinedState));
        int chunkX = x >> 4;
        int chunkZ = z >> 4;
        CachedChunk column = getChunk(chunkX, chunkZ);

        // Apply 1.17 expanded world offset
        int offsetY = y - minHeight;

        if (column != null) {
            int sectionIndex = offsetY >> 4;
            CachedSection section = column.getOrCreateSection(sectionIndex);
            if (section == null) return;
            // LevelChunk#setBlockState drops an air write into a section whose count is 0 and keeps its contents.
            if (section.isEmpty()
                    && emptySectionsHoldOnlyAir()
                    && DataTables.defaults().registry().facts(combinedState).has(StateFacts.AIR)) return;
            if (section.isShared()) {
                section = prepareSectionForWrite(chunkX, sectionIndex, chunkZ, section);
                column.setSection(sectionIndex, section);
            }

            int index = CachedChunk.index(x & 0xF, offsetY & 0xF, z & 0xF);
            int previous = section.getStateId(index);
            boolean heightmapChange = previous != combinedState
                    && !(section.isEmpty()
                            && DataTables.defaults()
                                    .registry()
                                    .facts(combinedState)
                                    .has(StateFacts.AIR));
            if (position == null) position = new BlockPos(x, y, z);
            if (!viewWrite) clientBlockEntities.stateChanged(position, previous, combinedState);
            section.setStateId(index, combinedState);
            if (heightmapChange)
                column.motionHeightmap()
                        .update(
                                (x & 15) | ((z & 15) << 4),
                                offsetY,
                                combinedState,
                                column::stateAtIndex,
                                motionBlockingPredicate());
            queuePendingReintern(chunkX, sectionIndex, chunkZ, section);
            if (viewWrite) return;
            blockChanges++;
            pistons.handleBlockStateApplied(position, combinedState);
            if (terrainListener != null) terrainListener.blockChanged(x, y, z, combinedState);
        }
    }

    /** {@link #removeInvalidPistonLikeStuff()} for callers that name a transaction, which the piston step does not read. */
    public void removeInvalidPistonLikeStuff(int transaction) {
        removeInvalidPistonLikeStuff();
    }

    /** The end of a client tick: the moving pistons take their step. */
    public void removeInvalidPistonLikeStuff() {
        pistons.tickClientTickEnd();
    }

    public void onClientTickEnd() {
        // Minecraft#tick sends the tick end after Level#tickBlockEntities: record that pass before advancing past it.
        lastBlockEntityPass = player.isBedrockMovement() ? ClientBlockEntityPass.EMPTY : nextBlockEntityPass();
        endedTickGameTime = clientGameTime;
        if (!player.isBedrockMovement() && clientRunsNormally()) {
            clientClocks.tick(++clientGameTime);
            clientBlockEntities.tick();
        }
        clientEnvironment.tick();
        removeInvalidPistonLikeStuff();
        processPendingReinterns();
    }

    /**
     * ClientLevel#tickTime of a client tick whose end the timer rejected. Returns the Level#tickBlockEntities pass that ran
     * before it.
     */
    public ClientBlockEntityPass onRejectedTickEnd() {
        if (player.isBedrockMovement()) return ClientBlockEntityPass.EMPTY;
        ClientBlockEntityPass pass = nextBlockEntityPass();
        endedTickGameTime = clientGameTime;
        if (clientRunsNormally()) clientClocks.tick(++clientGameTime);
        clientEnvironment.tick();
        return pass;
    }

    /** A pass mover with its Level#blockEntityTickers position. */
    record OrderedMover(long order, ClientBlockEntityPass.Mover mover) {}

    /**
     * A PistonMovingBlockEntity#tick that settles its block, with its Level#blockEntityTickers position and the
     * Level#setBlock writes it makes.
     */
    record OrderedFinal(
            long order,
            BlockPos pos,
            int movingState,
            int movedState,
            Direction direction,
            boolean extending,
            boolean source,
            int finalState,
            List<ClientBlockEntityPass.Write> writes) {}

    /** A shulker box's ShulkerBoxBlockEntity#updateAnimation with its Level#blockEntityTickers position. */
    record OrderedLid(long order, BlockPos pos, BlockEntityData before, BlockEntityData after) {}

    long nextBlockEntityTickerOrder() {
        return clientBlockEntities.nextTickerOrder();
    }

    /**
     * The Level#tickBlockEntities the client tick in progress runs: Minecraft#tick runs it after ClientLevel#tickEntities
     * in every tick whose TickRateManager#runsNormally holds, at the game time ClientLevel#tickTime advances afterwards.
     */
    public ClientBlockEntityPass nextBlockEntityPass() {
        if (player.isBedrockMovement() || !clientRunsNormally()) return ClientBlockEntityPass.EMPTY;
        List<OrderedMover> ordered = new ArrayList<>(0);
        // In ticker order, the order the block entities' tickers are walked.
        List<OrderedLid> orderedLids = new ArrayList<>(0);
        List<OrderedFinal> orderedFinals = new ArrayList<>(0);
        pistons.addPassMovers(ordered);
        clientBlockEntities.addPassMovers(ordered, orderedLids);
        if (ordered.isEmpty() && orderedLids.isEmpty()) return new ClientBlockEntityPass(List.of(), clientGameTime);
        // Only a mover's replay reads a settled block.
        if (!ordered.isEmpty()) pistons.addPassFinals(orderedFinals);
        ordered.sort(Comparator.comparingLong(OrderedMover::order));
        List<ClientBlockEntityPass.Mover> movers = new ArrayList<>(ordered.size());
        for (OrderedMover mover : ordered) movers.add(mover.mover());
        List<ClientBlockEntityPass.Lid> lids = new ArrayList<>(orderedLids.size());
        int before = 0;
        for (OrderedLid lid : orderedLids) {
            // A box's update runs before its own moveCollidedEntities and after every earlier ticker's moves.
            while (before < ordered.size() && ordered.get(before).order() < lid.order()) before++;
            lids.add(new ClientBlockEntityPass.Lid(lid.pos(), lid.before(), lid.after(), before));
        }
        // A settling ticker replaces its MOVING_PISTON between the moves of the tickers either side of it.
        orderedFinals.sort(Comparator.comparingLong(OrderedFinal::order));
        List<ClientBlockEntityPass.Final> finals = new ArrayList<>(orderedFinals.size());
        before = 0;
        for (OrderedFinal settled : orderedFinals) {
            while (before < ordered.size() && ordered.get(before).order() < settled.order()) before++;
            finals.add(new ClientBlockEntityPass.Final(
                    settled.pos(),
                    settled.movingState(),
                    settled.movedState(),
                    settled.direction(),
                    settled.extending(),
                    settled.source(),
                    settled.finalState(),
                    before,
                    settled.writes()));
        }
        return new ClientBlockEntityPass(movers, lids, finals, clientGameTime);
    }

    /**
     * Starts replaying {@code pass} for the collisions of what its client tick ran before or during it: until the scope
     * closes, each moving piston collides at the progress the replay gives it and each shulker box lid as it was before
     * its update, rather than as this model, which may have advanced past the pass, has them now.
     */
    public BlockEntityReplay beginBlockEntityReplay(ClientBlockEntityPass pass) {
        if (pass.isEmpty() && pass.lids().isEmpty()) return BlockEntityReplay.NONE;
        return new BlockEntityReplay(pistons.beginReplay(pass), clientBlockEntities.beginReplay(pass.lids()));
    }

    /** ShulkerBoxBlockEntity#updateAnimation ran {@code lid}: the replay collides with its box after it from here on. */
    public void advanceLidReplay(ClientBlockEntityPass.Lid lid) {
        clientBlockEntities.advanceReplay(lid);
    }

    /** PistonMovingBlockEntity#tick settled {@code settled}: the replay reads its final state from here on. */
    public void advanceFinalReplay(ClientBlockEntityPass.Final settled) {
        pistons.advanceFinalReplay(settled);
    }

    /** A block-entity pass replay; closing it restores the replay it began inside, or none. */
    public static final class BlockEntityReplay implements AutoCloseable {
        static final BlockEntityReplay NONE = new BlockEntityReplay(null, null);
        private final CompensatedWorldPistons.ReplayScope pistons;
        private final CompensatedBlockEntities.LidReplay lids;

        private BlockEntityReplay(
                CompensatedWorldPistons.ReplayScope pistons, CompensatedBlockEntities.LidReplay lids) {
            this.pistons = pistons;
            this.lids = lids;
        }

        @Override
        public void close() {
            if (lids != null) lids.close();
            if (pistons != null) pistons.close();
        }
    }

    /** The Level#tickBlockEntities of the client tick whose tick end was processed last. */
    public ClientBlockEntityPass lastBlockEntityPass() {
        return lastBlockEntityPass;
    }

    /**
     * TickRateManager#runsNormally for the client tick in progress: Minecraft#tick sets it from the frozen state and
     * the remaining steps before taking a step.
     */
    public boolean clientRunsNormally() {
        return !player.packetStateData.serverTicksFrozen || player.packetStateData.serverFrozenTickStepsRemaining > 0;
    }

    private void processPendingReinterns() {
        if (pendingReinternSections.isEmpty()) return;

        long now = System.nanoTime();
        if (earliestPendingMutatedKnown && now - earliestPendingMutatedNanos < SectionPool.STABILITY_DELAY_NANOS)
            return;
        earliestPendingMutatedKnown = false;
        CachedSection oldest = null;
        Iterator<Map.Entry<PendingReinternSection, PendingReinternState>> iterator =
                pendingReinternSections.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<PendingReinternSection, PendingReinternState> entry = iterator.next();
            PendingReinternSection key = entry.getKey();
            PendingReinternState state = entry.getValue();
            CachedChunk column = getChunk(key.chunkX, key.chunkZ);
            if (column == null) {
                iterator.remove();
                continue;
            }

            CachedSection section = column.getSection(key.sectionIndex);
            if (section == null || section.isShared() || section != state.section()) {
                iterator.remove();
                continue;
            }

            if (oldest == null || section.getLastMutatedNanos() < oldest.getLastMutatedNanos()) oldest = section;
        }
        // Candidates run oldest write first and stop at the first unstable one.
        if (oldest == null) return;
        if (!SectionPool.isStableForReintern(oldest, now)) {
            earliestPendingMutatedNanos = oldest.getLastMutatedNanos();
            earliestPendingMutatedKnown = true;
            return;
        }

        SectionPool.ComparisonBudget comparisonBudget = SectionPool.ComparisonBudget.limited(
                MAX_REINTERN_CONTENT_COMPARISONS_PER_TICK,
                MAX_REINTERN_HASH_CALCULATIONS_PER_TICK,
                MAX_REINTERN_ATTEMPTED_COMPARISONS_PER_TICK);
        List<PendingReinternCandidate> candidates = reinternCandidates;
        try {
            for (Map.Entry<PendingReinternSection, PendingReinternState> entry : pendingReinternSections.entrySet()) {
                PendingReinternSection key = entry.getKey();
                PendingReinternState state = entry.getValue();
                CachedSection section = state.section();
                candidates.add(new PendingReinternCandidate(
                        key, state, getChunk(key.chunkX, key.chunkZ), section, section.getLastMutatedNanos()));
            }

            candidates.sort(BY_LAST_MUTATED);
            boolean emptyHoldOnlyAir = emptySectionsHoldOnlyAir();
            for (PendingReinternCandidate candidate : candidates) {
                CachedSection section = candidate.section();
                if (!SectionPool.isStableForReintern(section, now)) {
                    break;
                }

                String dimension = dimensionForChunk(candidate.key().chunkX, candidate.key().chunkZ);
                SectionPool pool = SectionPool.forChunk(
                        dimension, candidate.key().chunkX, candidate.key().sectionIndex, candidate.key().chunkZ);
                SectionPool.ReinternResult result = pool.tryReinternRetained(
                        section, candidate.state().nextComparisonIndex(), comparisonBudget, emptyHoldOnlyAir);
                if (!result.complete()) {
                    candidate.state().nextComparisonIndex = result.nextComparisonIndex();
                    break;
                }

                CachedSection reinterned = result.section();
                if (reinterned != section) {
                    candidate.column().setSection(candidate.key().sectionIndex, reinterned);
                }
                pendingReinternSections.remove(candidate.key());
            }
        } finally {
            candidates.clear();
        }
    }

    private void queuePendingReintern(int chunkX, int sectionIndex, int chunkZ, CachedSection section) {
        if (earliestPendingMutatedKnown && section.getLastMutatedNanos() - earliestPendingMutatedNanos < 0)
            earliestPendingMutatedNanos = section.getLastMutatedNanos();
        var key = new PendingReinternSection(chunkX, sectionIndex, chunkZ);
        if (pendingReinternSections.isEmpty()) {
            lowestPendingSectionIndex = highestPendingSectionIndex = sectionIndex;
        } else if (sectionIndex < lowestPendingSectionIndex) {
            lowestPendingSectionIndex = sectionIndex;
        } else if (sectionIndex > highestPendingSectionIndex) {
            highestPendingSectionIndex = sectionIndex;
        }
        var pending = pendingReinternSections.get(key);
        if (pending == null) pendingReinternSections.put(key, new PendingReinternState(section, 0));
        else {
            pending.section = section;
            pending.nextComparisonIndex = 0;
        }
    }

    private CachedSection prepareSectionForWrite(int chunkX, int sectionIndex, int chunkZ, CachedSection section) {
        if (section.isEmpty()
                && !section.hasFluid()
                && !(emptySectionsHoldOnlyAir() && section.maybeHas(CachedSection::isNotAir))) {
            return CachedSection.createAirSection();
        }

        String dimension = dimensionForChunk(chunkX, chunkZ);
        if (SectionPool.tryMakeExclusiveForMutation(dimension, chunkX, sectionIndex, chunkZ, section)) {
            return section;
        }
        SectionPool.releaseSectionReference(dimension, chunkX, sectionIndex, chunkZ, section);
        return section.mutableCopy();
    }

    /** LevelChunk#getBlockState and #setBlockState read a section whose received count reached 0 as air. */
    private boolean emptySectionsHoldOnlyAir() {
        return !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11);
    }

    /** Whether {@link #getBlockStateIdAt} reads every cell of {@code section} as air. */
    public boolean readsAsAir(CachedSection section) {
        return section.isEmpty() && emptySectionsHoldOnlyAir();
    }

    public String dimensionForChunk(int chunkX, int chunkZ) {
        return chunkDimensions.getOrDefault(chunkPositionToLong(chunkX, chunkZ), visibleDimension);
    }

    private void removePendingReinternSections(int chunkX, int chunkZ) {
        if (pendingReinternSections.isEmpty()) return;
        if (highestPendingSectionIndex - lowestPendingSectionIndex >= pendingReinternSections.size()) {
            pendingReinternSections.keySet().removeIf(key -> key.chunkX == chunkX && key.chunkZ == chunkZ);
            return;
        }
        for (int sectionIndex = lowestPendingSectionIndex; sectionIndex <= highestPendingSectionIndex; sectionIndex++) {
            removePendingReinternSection(chunkX, sectionIndex, chunkZ);
        }
    }

    private void removePendingReinternSection(int chunkX, int sectionIndex, int chunkZ) {
        pendingReinternSections.remove(new PendingReinternSection(chunkX, sectionIndex, chunkZ));
    }

    private record PendingReinternSection(int chunkX, int sectionIndex, int chunkZ) {}

    private static final class PendingReinternState {
        private CachedSection section;
        private int nextComparisonIndex;

        PendingReinternState(CachedSection section, int nextComparisonIndex) {
            this.section = section;
            this.nextComparisonIndex = nextComparisonIndex;
        }

        CachedSection section() {
            return section;
        }

        int nextComparisonIndex() {
            return nextComparisonIndex;
        }
    }

    private record PendingReinternCandidate(
            PendingReinternSection key,
            PendingReinternState state,
            CachedChunk column,
            CachedSection section,
            long lastMutatedNanos) {}

    public void clearPistonLikeState() {
        pistons.clear();
        lastBlockEntityPass = ClientBlockEntityPass.EMPTY;
        if (player.bedrockState != null) {
            player.bedrockState.shulkerBoxLids.clear();
            player.bedrockState.pistonBlocks.clear();
        }
    }

    public int getBlockStateIdAt(BlockPos pos) {
        return getBlockStateIdAt(pos.getX(), pos.getY(), pos.getZ());
    }

    public int getBlockStateIdAt(int x, int y, int z) {
        return blockStateIdAt(x, y, z, true);
    }

    /** getBlockStateIdAt for readers that may run off the connection owner: it never reads or keeps the last column. */
    public int peekBlockStateIdAt(int x, int y, int z) {
        return blockStateIdAt(x, y, z, false);
    }

    private int blockStateIdAt(int x, int y, int z, boolean ownerRead) {
        if (cropsRefused) {
            long position = new BlockPos(x, y, z).asLong();
            BlockPrediction crop = unlitCrops.containsKey(position) ? originalServerBlocks.get(position) : null;
            if (crop != null) return stateIdOrAir(crop.getOriginalBlockId());
        }
        // A view opened inside a pick exchanges the states of the world, which the pick's originals only hide.
        if (readingSelectionSnapshot && !viewWrite) {
            long position = new BlockPos(x, y, z).asLong();
            if (selectionOriginalStates.containsKey(position)) return selectionOriginalStates.get(position);
        }
        int replayed = pistons.replayStateAt(x, y, z);
        if (replayed >= 0) return replayed;
        try {
            CachedChunk column = ownerRead
                    ? getChunk(x >> 4, z >> 4)
                    : clientChunkCache.contains(x >> 4, z >> 4)
                            ? chunks.get(chunkPositionToLong(x >> 4, z >> 4))
                            : null;

            y -= minHeight;
            if (column == null || y < 0 || (y >> 4) >= column.sectionCount()) return 0;

            CachedSection section = column.getSection(y >> 4);
            if (section == null || section == SectionPool.canonicalAir()) return 0;
            if (!readsAsAir(section)) return section.getStateId(CachedChunk.index(x & 0xF, y & 0xF, z & 0xF));
        } catch (Exception ignored) {
        }

        return 0;
    }

    /**
     * Whether {@link #getBlockStateIdAt} reads a state of {@code block} anywhere in the box. Visits only the columns
     * getChunk returns and the sections whose palette may hold the block.
     */
    public boolean containsBlock(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, BlockDefinition block) {
        IntPredicate matches = state -> BlockIds.is(state, block);
        if (readingSelectionSnapshot) {
            for (var entry : selectionOriginalStates.long2IntEntrySet()) {
                BlockPos at = BlockPos.of(entry.getLongKey());
                if (matches.test(entry.getIntValue())
                        && at.getX() >= minX
                        && at.getX() <= maxX
                        && at.getY() >= minY
                        && at.getY() <= maxY
                        && at.getZ() >= minZ
                        && at.getZ() <= maxZ) return true;
            }
        }
        int minChunkX = minX >> 4, maxChunkX = maxX >> 4, minChunkZ = minZ >> 4, maxChunkZ = maxZ >> 4;
        long columns = ((long) maxChunkX - minChunkX + 1) * ((long) maxChunkZ - minChunkZ + 1);
        if (columns > chunks.size()) {
            for (long key : chunks.keySet()) {
                int chunkX = chunkXFromPosition(key), chunkZ = chunkZFromPosition(key);
                if (chunkX >= minChunkX
                        && chunkX <= maxChunkX
                        && chunkZ >= minChunkZ
                        && chunkZ <= maxChunkZ
                        && columnContains(chunkX, chunkZ, minX, minY, minZ, maxX, maxY, maxZ, matches)) return true;
            }
            return false;
        }
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++)
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++)
                if (columnContains(chunkX, chunkZ, minX, minY, minZ, maxX, maxY, maxZ, matches)) return true;
        return false;
    }

    private boolean columnContains(
            int chunkX, int chunkZ, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, IntPredicate matches) {
        CachedChunk column = getChunk(chunkX, chunkZ);
        if (column == null) return false;
        // getBlockStateIdAt reads air below the column and from its top section up.
        long low = Math.max((long) minY - minHeight, 0);
        long high = Math.min((long) maxY - minHeight, column.sectionCount() * 16L - 1);
        int fromX = Math.max(minX, chunkX << 4), toX = Math.min(maxX, chunkX << 4 | 15);
        int fromZ = Math.max(minZ, chunkZ << 4), toZ = Math.min(maxZ, chunkZ << 4 | 15);
        for (long sectionY = low >> 4; sectionY <= high >> 4; sectionY++) {
            CachedSection section = column.getSection((int) sectionY);
            if (section == null || !section.maybeHas(matches) || readsAsAir(section)) continue;
            int fromY = (int) Math.max(low, sectionY << 4), toY = (int) Math.min(high, sectionY << 4 | 15);
            for (int x = fromX; x <= toX; x++)
                for (int y = fromY; y <= toY; y++)
                    for (int z = fromZ; z <= toZ; z++) {
                        if (readingSelectionSnapshot
                                && selectionOriginalStates.containsKey(BlockPos.asLong(x, y + minHeight, z))) continue;
                        if (matches.test(section.getStateId(CachedChunk.index(x & 0xF, y & 0xF, z & 0xF)))) return true;
                    }
        }
        return false;
    }

    /**
     * LevelChunk#getBlockState of the stored column, which ClientChunkCache's view range does not hide: a
     * block-entity ticker reads its own chunk. {@code -1} when no column is stored at the position.
     */
    int storedBlockStateIdAt(BlockPos pos) {
        CachedChunk column = chunks.get(chunkPositionToLong(pos.getX() >> 4, pos.getZ() >> 4));
        if (column == null) return -1;
        int y = pos.getY() - minHeight;
        if (y < 0 || (y >> 4) >= column.sectionCount()) return 0;
        CachedSection section = column.getSection(y >> 4);
        return section == null || section == SectionPool.canonicalAir() || readsAsAir(section)
                ? 0
                : section.getStateId(CachedChunk.index(pos.getX() & 0xF, y & 0xF, pos.getZ() & 0xF));
    }

    /**
     * Whether a section holding part of the inclusive block range, or of the cells beside it in X and Z, has fluid, as
     * 26.1+ EntityFluidInteraction#hasFluidAndLoaded asks for the fluid interaction box before it scans it, by the
     * counts its chunk packet carried. Where those are the counts of the cells, false proves every cell in the range
     * reads without fluid: cells of unloaded columns and outside the height read as air. While the selection snapshot
     * is read, cells can hold original states their sections no longer do, so nothing is ruled out; a block-entity
     * pass replay's states are read cell by cell.
     */
    public boolean mayHaveFluid(int x0, int y0, int z0, int x1, int y1, int z1) {
        if (x0 > x1 || y0 > y1 || z0 > z1) return false;
        if (readingSelectionSnapshot) return true;
        return sectionsMayHaveFluid(x0, y0, z0, x1, y1, z1) || replayMayReadFluid(x0, y0, z0, x1, y1, z1);
    }

    /** Whether {@link CompensatedWorldPistons#replayStateAt} may read a fluid in the range, whatever its sections hold. */
    private boolean replayMayReadFluid(int x0, int y0, int z0, int x1, int y1, int z1) {
        // An entity's box spans a few cells; a larger range keeps its cell scan.
        if (((long) x1 - x0 + 1) * ((long) y1 - y0 + 1) * ((long) z1 - z0 + 1) > 4096) return true;
        for (int x = x0; x <= x1; x++)
            for (int y = y0; y <= y1; y++)
                for (int z = z0; z <= z1; z++) {
                    int replayed = pistons.replayStateAt(x, y, z);
                    if (replayed > 0 && !ClientFluidQueries.modelFluid(replayed).isEmpty()) return true;
                }
        return false;
    }

    private boolean sectionsMayHaveFluid(int x0, int y0, int z0, int x1, int y1, int z1) {
        long top = (long) y1 - minHeight;
        if (top < 0) return false;
        int chunkX0 = (int) (((long) x0 - 1) >> 4), chunkX1 = (int) (((long) x1 + 1) >> 4);
        int chunkZ0 = (int) (((long) z0 - 1) >> 4), chunkZ1 = (int) (((long) z1 + 1) >> 4);
        // An entity's box spans a few columns; a larger range keeps its cell scan rather than a column walk.
        if ((long) chunkX1 - chunkX0 >= 8 || (long) chunkZ1 - chunkZ0 >= 8) return true;
        int section0 = (int) (Math.max(0L, (long) y0 - minHeight) >> 4);
        long section1 = top >> 4;
        for (int chunkZ = chunkZ0; chunkZ <= chunkZ1; chunkZ++) {
            for (int chunkX = chunkX0; chunkX <= chunkX1; chunkX++) {
                CachedChunk column = getChunk(chunkX, chunkZ);
                if (column == null) continue;
                int last = (int) Math.min(section1, column.sectionCount() - 1);
                for (int section = section0; section <= last; section++) {
                    CachedSection cached = column.getSection(section);
                    if (cached != null && cached.hasFluid()) return true;
                }
            }
        }
        return false;
    }

    public int getHeight() {
        return maxHeight - minHeight;
    }

    public int getMinY() {
        return minHeight;
    }

    public CachedChunk getChunk(int chunkX, int chunkZ) {
        long chunkPosition = chunkPositionToLong(chunkX, chunkZ);
        int slot = (chunkX & 1) | ((chunkZ & 1) << 1);
        int bit = 1 << slot;
        if ((chunkCacheValidMask & bit) != 0 && chunkCachePositions[slot] == chunkPosition) {
            if ((chunkCacheInFlightMask & bit) != 0) {
                readInFlight = true;
                if (watchingInFlight) inFlightRead.add(chunkPosition);
            }
            return chunkCache[slot];
        }
        if (!clientChunkCache.contains(chunkX, chunkZ)) {
            InFlightColumn sent = inFlight.isEmpty() ? null : inFlightOver(chunkPosition, null);
            if (sent == null) return null;
            if (sent.handled()) return sent.chunk();
            readInFlight = true;
            if (watchingInFlight) inFlightRead.add(chunkPosition);
            return inFlightView ? sent.chunk() : null;
        }
        CachedChunk chunk = chunks.get(chunkPosition);
        InFlightColumn sent = inFlight.isEmpty() ? null : inFlightOver(chunkPosition, chunk);
        boolean unhandled = sent != null && !sent.handled();
        if (unhandled) {
            readInFlight = true;
            if (watchingInFlight) inFlightRead.add(chunkPosition);
        }
        if (sent != null && (inFlightView || sent.handled())) chunk = sent.chunk();
        if (chunk == null && sent == null) chunk = keptFloor;
        chunkCachePositions[slot] = chunkPosition;
        chunkCache[slot] = chunk;
        chunkCacheValidMask |= bit;
        if (unhandled) chunkCacheInFlightMask |= bit;
        else chunkCacheInFlightMask &= ~bit;
        return chunk;
    }

    /**
     * {@link #getChunk} is null for every chunk X below this. A walk over a block range's columns starts no lower, so
     * its length follows the client's view and not the range.
     */
    public int minViewChunkX() {
        int min = clientChunkCache.minX();
        return inFlightBounds() ? Math.min(min, inFlightMinX) : min;
    }

    /** {@link #getChunk} is null for every chunk X above this. */
    public int maxViewChunkX() {
        int max = clientChunkCache.maxX();
        return inFlightBounds() ? Math.max(max, inFlightMaxX) : max;
    }

    /** {@link #getChunk} is null for every chunk Z below this. */
    public int minViewChunkZ() {
        int min = clientChunkCache.minZ();
        return inFlightBounds() ? Math.min(min, inFlightMinZ) : min;
    }

    /** {@link #getChunk} is null for every chunk Z above this. */
    public int maxViewChunkZ() {
        int max = clientChunkCache.maxZ();
        return inFlightBounds() ? Math.max(max, inFlightMaxZ) : max;
    }

    /**
     * Whether the in-flight view shows a sent column, with the inclusive chunk bounds of those columns in the
     * inFlightMin/Max fields. A client that has handled a column has handled the cache center sent before it, so the
     * view range covers each column it shows.
     */
    private boolean inFlightBounds() {
        if (!(inFlightView || handledInFlight) || inFlight.isEmpty()) return false;
        if (inFlightBoundsEpoch != chunkEpoch) {
            inFlightBoundsEpoch = chunkEpoch;
            inFlightMinX = inFlightMinZ = Integer.MAX_VALUE;
            inFlightMaxX = inFlightMaxZ = Integer.MIN_VALUE;
            for (var entry : inFlight.long2ObjectEntrySet()) {
                InFlightColumn sent = entry.getValue();
                if (sent.level() != level || !sent.dimension().equals(visibleDimension)) continue;
                if (!inFlightView && !sent.handled()) continue;
                int x = chunkXFromPosition(entry.getLongKey()), z = chunkZFromPosition(entry.getLongKey());
                inFlightMinX = Math.min(inFlightMinX, x);
                inFlightMaxX = Math.max(inFlightMaxX, x);
                inFlightMinZ = Math.min(inFlightMinZ, z);
                inFlightMaxZ = Math.max(inFlightMaxZ, z);
            }
        }
        return inFlightMinX <= inFlightMaxX;
    }

    /**
     * The column sent for the position while its proof is in flight, when it is newer than {@code stored}, in the
     * client's current level; null for none.
     */
    private InFlightColumn inFlightOver(long chunkPosition, CachedChunk stored) {
        InFlightColumn sent = inFlight.get(chunkPosition);
        if (sent == null || sent.level() != level || !sent.dimension().equals(visibleDimension)) return null;
        if (stored != null && stored.getTransaction() >= sent.transaction()) return null;
        return sent;
    }

    /**
     * Clears the mark {@link #readInFlight} reports. Until the next call, every read of a position with a sent column
     * in flight sets it, whether or not the view shows that column.
     */
    public void watchInFlight() {
        readInFlight = false;
        inFlightRead.clear();
        watchingInFlight = true;
    }

    /** Ends the watch {@link #watchInFlight} starts; {@link #readInFlight} still reports reads after it. */
    public void stopWatchingInFlight() {
        watchingInFlight = false;
        inFlightRead.clear();
    }

    /**
     * The send order of the oldest unhandled sent column read since {@link #watchInFlight} among those in the chunk
     * range, or among all of them when none is in the range; -1 for none.
     */
    public long oldestInFlightRead(int minChunkX, int maxChunkX, int minChunkZ, int maxChunkZ) {
        long oldest = -1L, oldestInRange = -1L;
        var positions = inFlightRead.iterator();
        while (positions.hasNext()) {
            long chunkPosition = positions.nextLong();
            InFlightColumn sent = inFlight.get(chunkPosition);
            if (sent == null || sent.handled() || sent.level() != level) continue;
            if (!sent.dimension().equals(visibleDimension)) continue;
            if (oldest < 0 || sent.order() < oldest) oldest = sent.order();
            int chunkX = chunkXFromPosition(chunkPosition), chunkZ = chunkZFromPosition(chunkPosition);
            if (chunkX < minChunkX || chunkX > maxChunkX || chunkZ < minChunkZ || chunkZ > maxChunkZ) continue;
            if (oldestInRange < 0 || sent.order() < oldestInRange) oldestInRange = sent.order();
        }
        return oldestInRange >= 0 ? oldestInRange : oldest;
    }

    /**
     * The client holds the sent column of send order {@code order}, and every column sent before it, as it handles
     * packets in order: from now on every view shows those columns as sent, and reading them sets no
     * {@link #readInFlight} mark.
     */
    public void handledInFlightThrough(long order) {
        if (order < 0) return;
        boolean changed = false;
        for (var entry : inFlight.long2ObjectEntrySet()) {
            InFlightColumn sent = entry.getValue();
            if (sent.handled() || sent.order() > order || sent.level() != level) continue;
            if (!sent.dimension().equals(visibleDimension)) continue;
            entry.setValue(sent.withHandled(true));
            changed = true;
        }
        if (!changed) return;
        handledInFlight = true;
        chunksChanged();
    }

    /** Whether a read since {@link #watchInFlight} touched a position whose sent column is in flight. */
    public boolean readInFlight() {
        return readInFlight;
    }

    /**
     * Shows each column the server sent whose proof is in flight in place of the stored one, as a client that has
     * already handled the packets holds it. Off outside a prediction that asks for it.
     */
    public void setInFlightView(boolean view) {
        if (inFlightView == view) return;
        inFlightView = view;
        chunksChanged();
    }

    /**
     * Shows every column the server has not sent as one layer of stone whose top is {@code level}, with air above and
     * below: the floor of a client standing at that level on terrain it kept from an earlier visit. Off outside a
     * prediction that asks for it.
     */
    public void showKeptFloor(int level) {
        int floorY = level - 1;
        if (floorY < minHeight || floorY >= maxHeight) return;
        PalettedSection states = PalettedSection.blocks();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                states.getAndSet(CachedChunk.index(x, floorY & 15, z), BlockIds.STONE.defaultState());
            }
        }
        CachedSection[] sections = new CachedSection[getHeight() >> 4];
        sections[(floorY - minHeight) >> 4] = CachedSection.received(states, 16 * 16, 0);
        keptFloor = new CachedChunk(sections, 0);
        chunksChanged();
    }

    public void hideKeptFloor() {
        if (keptFloor == null) return;
        keptFloor = null;
        chunksChanged();
    }

    /** Whether a column sent for the chunk position is in flight in the client's current level. */
    public boolean hasInFlightColumn(int chunkX, int chunkZ) {
        if (inFlight.isEmpty()) return false;
        long chunkPosition = chunkPositionToLong(chunkX, chunkZ);
        return inFlightOver(chunkPosition, chunks.get(chunkPosition)) != null;
    }

    /** Whether a walk over these chunk ranges is long enough to bound by {@link #storedChunkBounds} first. */
    public static boolean isWideColumnWalk(int firstChunkX, int lastChunkX, int firstChunkZ, int lastChunkZ) {
        return lastChunkX >= firstChunkX
                && lastChunkZ >= firstChunkZ
                && ((long) lastChunkX - firstChunkX + 1) * ((long) lastChunkZ - firstChunkZ + 1) > 4096;
    }

    /** {minX, maxX, minZ, maxZ} over the stored columns, with minX above maxX when none is stored. */
    public int[] storedChunkBounds() {
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (long key : chunks.keySet()) {
            int chunkX = chunkXFromPosition(key), chunkZ = chunkZFromPosition(key);
            minX = Math.min(minX, chunkX);
            maxX = Math.max(maxX, chunkX);
            minZ = Math.min(minZ, chunkZ);
            maxZ = Math.max(maxZ, chunkZ);
        }
        return new int[] {minX, maxX, minZ, maxZ};
    }

    public boolean isChunkLoaded(int chunkX, int chunkZ) {
        if (keptFloor != null || inFlightView && !inFlight.isEmpty()) return getChunk(chunkX, chunkZ) != null;
        long chunkPosition = chunkPositionToLong(chunkX, chunkZ);
        if (handledInFlight && !inFlight.isEmpty()) {
            InFlightColumn sent = inFlightOver(
                    chunkPosition, clientChunkCache.contains(chunkX, chunkZ) ? chunks.get(chunkPosition) : null);
            if (sent != null && sent.handled()) return true;
        }
        int slot = (chunkX & 1) | ((chunkZ & 1) << 1);
        if ((chunkCacheValidMask & (1 << slot)) != 0
                && chunkCachePositions[slot] == chunkPosition
                && chunkCache[slot] != null) return true;
        if (!clientChunkCache.contains(chunkX, chunkZ)) return false;
        return chunks.containsKey(chunkPosition);
    }

    public boolean isClientEntityTickingChunk(int x, int z) {
        return clientChunkCache.ticks(x, z);
    }

    /**
     * Changes whenever {@link #isClientEntityTickingChunk} may answer differently for a chunk; negative while no
     * version tracks it.
     */
    public long clientEntityTickingVersion() {
        return clientChunkCache.tickingVersion();
    }

    void entityChunkTicking(int x, int z, boolean ticking) {
        if (player.compensatedEntities != null) player.compensatedEntities.onClientChunkTicking(x, z, ticking);
    }

    public void initializeClientChunkCache(int radius) {
        if (!player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_14))
            clientChunkCache.initialize(radius);
        chunksChanged();
    }

    public void clientChunkCacheCenter(int x, int z) {
        if (!player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_14))
            clientChunkCache.center(x, z);
        chunksChanged();
    }

    public void clientChunkCacheRadius(int radius) {
        if (!player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_14))
            clientChunkCache.radius(radius);
        chunksChanged();
    }

    /** isChunkLoaded for readers that may run off the connection owner: it never reads the last column. */
    public boolean peekChunkLoaded(int chunkX, int chunkZ) {
        return clientChunkCache.contains(chunkX, chunkZ) && chunks.containsKey(chunkPositionToLong(chunkX, chunkZ));
    }

    public void putChunk(int chunkX, int chunkZ, CachedChunk chunk) {
        if (!clientChunkCache.load(chunkX, chunkZ)) return;
        CachedChunk previous = chunks.put(chunkPositionToLong(chunkX, chunkZ), chunk);
        chunksChanged();
        if (previous == null && player.compensatedEntities != null)
            player.compensatedEntities.onClientChunkTicking(chunkX, chunkZ, true);
    }

    /** Every write to chunks calls this before anything reads chunks again. */
    private void chunksChanged() {
        chunkEpoch++;
        if (chunkCacheValidMask != 0) {
            chunkCacheValidMask = 0;
            chunkCacheInFlightMask = 0;
            chunkCache[0] = null;
            chunkCache[1] = null;
            chunkCache[2] = null;
            chunkCache[3] = null;
        }
    }

    /** The positions of the received chunks, read-only, in the map's iteration order. */
    public LongSet chunkPositions() {
        return chunkPositions;
    }

    /** Two equal readings enclose no change of a block and no chunk that came or went. */
    public long changes() {
        return blockChanges + chunkEpoch;
    }

    public long chunkEpoch() {
        return chunkEpoch;
    }

    public BlockEntityData getClientBlockEntityData(BlockPos pos) {
        long key = pos.asLong();
        if (readingSelectionSnapshot && selectionOriginalBlockEntities.containsKey(key)) {
            var original = selectionOriginalBlockEntities.get(key);
            return original != null ? original : clientBlockEntities.prototype(getBlockStateIdAt(pos));
        }
        return clientBlockEntities.snapshot(pos, getBlockStateIdAt(pos));
    }

    /** The data held for the block entity at {@code pos}, or {@code null} when none is held. */
    public BlockEntityData storedClientBlockEntityData(BlockPos pos) {
        return clientBlockEntities.stored(pos);
    }

    public void applyPredictedBlockEntityData(BlockPos pos, BlockEntityData data) {
        clientBlockEntities.predict(pos, getBlockStateIdAt(pos), data);
    }

    /** ClientLevel#getGameTime after the last client tick end. */
    public long clientGameTime() {
        return clientGameTime;
    }

    /** ClientLevel#getGameTime during the client tick whose tick end was processed last. */
    public long endedTickGameTime() {
        return endedTickGameTime;
    }

    /** ClientPacketListener.handleSetTime updates clocks before invalidating attributes. */
    public void applyClientTime(WorldPackets.TimeUpdate packet) {
        clientGameTime = packet.gameTime();
        clientClocks.handleUpdates(clientGameTime, packet.clocks());
        clientEnvironment.tick();
    }

    /** Configuration creates a new ClientPacketListener and its clock manager. */
    public void resetClientClocks() {
        clientClocks.reset();
    }

    /**
     * Counts client levels. A level-specific task captures this when queued and does nothing once a login has
     * replaced its level.
     */
    public int level() {
        return level;
    }

    /** Login creates fresh level data even when the dimension key is unchanged. */
    public void onClientLogin() {
        level++;
        inFlight.clear();
        chunksChanged();
        clientGameTime = 0;
        clientPeaceful = false;
        clientRainLevel = 0.0F;
    }

    public void applyClientRecipeInputs(WorldPackets.RecipeInputs packet) {
        clientRecipeInputs = packet.itemSets();
    }

    public void applyClientFeatures(WorldPackets.EnabledFeatures packet) {
        clientEnabledFeatures = packet.features();
    }

    public void applyClientDifficulty(WorldPackets.Difficulty packet) {
        clientPeaceful = packet.peaceful();
    }

    public boolean clientCanSpawn(EntityTypes.Type type) {
        return type.canSpawn(clientEnabledFeatures, clientPeaceful);
    }

    public boolean clientHasFeature(String key) {
        return clientEnabledFeatures.contains(key);
    }

    public Set<String> clientFeatures() {
        return clientEnabledFeatures;
    }

    public Set<String> clientRecipeInputs(String key) {
        return clientRecipeInputs.getOrDefault(key, Set.of());
    }

    public BooleanEnvironment.Values clientEnvironmentAt(BlockPos pos) {
        var chunk = getChunk(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) throw new IllegalStateException("Missing client chunk " + pos);
        int y = Math.clamp(pos.getY(), minHeight, maxHeight - 1);
        // From 26.4 EnvironmentAttributeSystem.BiomeLayer reads LevelReader#getBiome at the block.
        if (chunk.holdsBlockBiomes())
            return clientEnvironment.at(
                    chunk.blockBiomeAt((y - minHeight) >> 4, pos.getX() & 15, y & 15, pos.getZ() & 15));
        return clientEnvironment.at(
                chunk.biomeAt((y - minHeight) >> 4, (pos.getX() >> 2) & 3, (y >> 2) & 3, (pos.getZ() >> 2) & 3));
    }

    public String clientBiomeKeyAt(BlockPos pos) {
        var names = player.user.getCultConnection().require(RegistryNames.class);
        // From 26.4 LevelReader#getBiome reads the block's own cell of its chunk, with no biome zoom, and
        // ClientLevel#getUncachedBiome gives plains for a missing chunk.
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_4)) {
            var column = getChunk(pos.getX() >> 4, pos.getZ() >> 4);
            if (column == null || column.holdsBlockBiomes()) {
                String received;
                if (column == null)
                    received = names.name(
                            "minecraft:worldgen/biome", names.id("minecraft:worldgen/biome", "minecraft:plains"));
                else {
                    int y = Math.clamp(pos.getY(), minHeight, maxHeight - 1);
                    received = names.name(
                            "minecraft:worldgen/biome",
                            column.blockBiomeAt((y - minHeight) >> 4, pos.getX() & 15, y & 15, pos.getZ() & 15));
                }
                return player.getWorldRegistries().biome(received, visibleDimensionType);
            }
        }
        var quart = BiomeLookup.quartAt(clientBiomeZoomSeed, pos.getX(), pos.getY(), pos.getZ());
        var chunk = getChunk(quart.x() >> 2, quart.z() >> 2);
        String received;
        // LevelReader.getNoiseBiome delegates missing chunks to ClientLevel.getUncachedNoiseBiome.
        if (chunk == null)
            received = names.name("minecraft:worldgen/biome", names.id("minecraft:worldgen/biome", "minecraft:plains"));
        else {
            int quartY = Math.clamp(quart.y(), minHeight >> 2, (maxHeight - 1) >> 2);
            int biomeId = chunk.biomeAt(((quartY << 2) - minHeight) >> 4, quart.x() & 3, quartY & 3, quart.z() & 3);
            received = names.name("minecraft:worldgen/biome", biomeId);
        }
        return player.getWorldRegistries().biome(received, visibleDimensionType);
    }

    public void applyClientBiomes(String dimension, int x, int z, int[][] biomes) {
        if (!dimension.equals(visibleDimension) || !dimension.equals(dimensionForChunk(x, z))) return;
        var chunk = getChunk(x, z);
        if (chunk != null) chunk.replaceBiomes(biomes);
    }

    public void applyClientBiomes(String dimension, int x, int z, PalettedSection[] biomes) {
        if (!dimension.equals(visibleDimension) || !dimension.equals(dimensionForChunk(x, z))) return;
        var chunk = getChunk(x, z);
        if (chunk != null) chunk.replaceBiomes(biomes);
    }

    @ApiStatus.Internal
    public void applyReceivedClientBiomes(String dimension, int x, int z, PalettedSection[] biomes) {
        if (!dimension.equals(visibleDimension) || !dimension.equals(dimensionForChunk(x, z))) return;
        var chunk = getChunk(x, z);
        if (chunk != null) chunk.replaceReceivedBiomes(biomes);
    }

    public void applyClientBlockEntityData(String dimension, WorldPackets.BlockEntityUpdate packet) {
        int x = packet.position().getX() >> 4, z = packet.position().getZ() >> 4;
        if (isChunkLoaded(x, z) && dimension.equals(visibleDimension) && dimension.equals(dimensionForChunk(x, z))) {
            pistons.receiveBlockEntityData(packet);
            clientBlockEntities.receive(packet, getBlockStateIdAt(packet.position()));
        }
    }

    public void applyClientBlockEvent(String dimension, ClientboundBlockEvent packet) {
        var pos = new BlockPos(
                packet.position().x(), packet.position().y(), packet.position().z());
        if (!isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)
                || !dimension.equals(visibleDimension)
                || !dimension.equals(dimensionForChunk(pos.getX() >> 4, pos.getZ() >> 4))) return;
        int state = getBlockStateIdAt(pos);
        // Preserve the current-block check using the generated model block IDs.
        if (DataTables.defaults().registry().blockIndex(state) != packet.blockId()) return;
        clientBlockEntities.blockEvent(pos, state, packet.action(), packet.parameter());
        // Geyser forwards a shulker box's viewer count (event type 1) as block event data 1 for any viewer and 0
        // for none, which opens or closes the Bedrock lid.
        if (player.isBedrockMovement() && packet.action() == 1 && ClientBlockProperties.isShulkerBox(state))
            player.bedrockState.shulkerBoxLids.blockEvent(pos.asLong(), packet.parameter() > 0);
    }

    public void addToCache(CachedChunk chunk, int chunkX, int chunkZ) {
        addToCache(chunk, visibleDimension, chunkX, chunkZ);
    }

    public void addToCache(CachedChunk chunk, String dimension, int chunkX, int chunkZ) {
        addToCache(chunk, dimension, player.lastTransactionSent.get(), chunkX, chunkZ);
    }

    public void addToCache(CachedChunk chunk, String dimension, int transaction, int chunkX, int chunkZ) {
        addToCache(chunk, dimension, transaction, chunkX, chunkZ, List.of());
    }

    public void addToCache(
            CachedChunk chunk,
            String dimension,
            int transaction,
            int chunkX,
            int chunkZ,
            List<BlockPos> geyserTickers) {
        addToCache(chunk, dimension, transaction, chunkX, chunkZ, geyserTickers, null);
    }

    public void addToCache(
            CachedChunk chunk,
            String dimension,
            int transaction,
            int chunkX,
            int chunkZ,
            List<BlockPos> geyserTickers,
            long[] motionBlocking) {
        long chunkPosition = chunkPositionToLong(chunkX, chunkZ);
        serverBlockView.columnSent(chunkX, chunkZ);
        int queuedLevel = level;
        inFlight.put(
                chunkPosition, new InFlightColumn(chunk, dimension, transaction, queuedLevel, inFlightSends++, false));
        chunksChanged();
        PredictionResult lastBeforeSend = player.checkManager.getSimulationProcessor().getLastPrediction();
        player.latencyUtils.addRealTimeTask(transaction, () -> {
            serverBlockView.columnApplied(chunkX, chunkZ);
            landInFlight(chunkPosition, transaction);
            if (queuedLevel != level) return;
            CachedChunk previous = getChunk(chunkX, chunkZ);
            String previousDimension = chunkDimensions.get(chunkPosition);
            if (previous != null && dimension.equals(previousDimension) && previous.getTransaction() > transaction) {
                return;
            }
            if (dimension.equals(visibleDimension) && !clientChunkCache.load(chunkX, chunkZ)) return;

            // ClientChunkCache reuses a LevelChunk. A packet that omits this heightmap
            // leaves its previous values intact even when the section data is replaced.
            if (previous != null
                    && dimension.equals(previousDimension)
                    && previous.sectionCount() == chunk.sectionCount())
                chunk.motionHeightmap = previous.motionHeightmap;
            // ClientChunkCache#replaceWithPacketData refills the loaded LevelChunk: the column never unloads.
            if (previous != null && dimension.equals(previousDimension))
                chunk.loadedTransaction = previous.loadedTransaction;

            sectionPoolLeases.retain(dimension, chunkX, chunkZ, chunk.sectionCount());
            internChunkSections(chunk, dimension, chunkX, chunkZ);
            removePendingReinternSections(chunkX, chunkZ);
            previous = chunks.put(chunkPosition, chunk);
            chunksChanged();
            previousDimension = chunkDimensions.put(chunkPosition, dimension);
            if (previous != null) {
                String releaseDimension = previousDimension == null ? dimension : previousDimension;
                releaseChunkSections(previous, releaseDimension, chunkX, chunkZ);
                if (previous.sectionCount() != chunk.sectionCount() || !releaseDimension.equals(dimension)) {
                    sectionPoolLeases.release(releaseDimension, chunkX, chunkZ, previous.sectionCount());
                }
            }
            if (motionBlocking != null) applyClientMotionHeightmap(dimension, chunkX, chunkZ, motionBlocking);
            preservePendingPredictions(chunk, chunkX, chunkZ);
            if (dimension.equals(visibleDimension)) {
                entityChunkTicking(chunkX, chunkZ, true);
                geysers.replaceChunk(chunkX, chunkZ, geyserTickers);
                pistons.forgetChunk(chunkX, chunkZ);
                clientBlockEntities.forgetChunk(chunkX, chunkZ);
                forgetClientWrites(chunkX, chunkZ);
                clientOnly.forgetChunk(chunkX, chunkZ);
                for (var entity : chunk.blockEntities) applyClientBlockEntityData(dimension, entity);
                player.checkManager.getSimulationProcessor().handleColumnLanded(chunkX, chunkZ, lastBeforeSend);
            }
            if (terrainListener != null) terrainListener.columnLoaded(chunkX, chunkZ);
        });
    }

    /** The client handled the column sent with {@code transaction}: one in flight sent no later is in the world. */
    private void landInFlight(long chunkPosition, int transaction) {
        InFlightColumn sent = inFlight.get(chunkPosition);
        if (sent == null || sent.transaction() > transaction) return;
        inFlight.remove(chunkPosition);
        chunksChanged();
    }

    private void internChunkSections(CachedChunk chunk, String dimension, int chunkX, int chunkZ) {
        internChunkSections(chunk.sections, dimension, chunkX, chunkZ);
    }

    private void internChunkSections(CachedSection[] sections, String dimension, int chunkX, int chunkZ) {
        boolean emptyHoldOnlyAir = emptySectionsHoldOnlyAir();
        SectionPool[] pools = SectionPool.forSections(dimension, chunkX, chunkZ, sections);
        for (int sectionIndex = 0; sectionIndex < sections.length; sectionIndex++) {
            CachedSection section = sections[sectionIndex];
            if (section != null) {
                sections[sectionIndex] = pools[sectionIndex].internRetained(section, emptyHoldOnlyAir);
            }
        }
    }

    private void releaseChunkSections(CachedChunk chunk, String dimension, int chunkX, int chunkZ) {
        releaseChunkSections(chunk.sections, dimension, chunkX, chunkZ);
    }

    private void releaseChunkSections(CachedSection[] sections, String dimension, int chunkX, int chunkZ) {
        for (int sectionIndex = 0; sectionIndex < sections.length; sectionIndex++) {
            CachedSection section = sections[sectionIndex];
            if (section != null) {
                SectionPool.releaseSectionReference(dimension, chunkX, sectionIndex, chunkZ, section);
            }
        }
    }

    private void preservePendingPredictions(CachedChunk chunk, int chunkX, int chunkZ) {
        // ClientChunkCache#replaceWithPacketData shows the chunk's block and leaves the retained server state as is.
        if (originalServerBlocks.isEmpty() || player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) {
            return;
        }

        for (BlockPrediction prediction : originalServerBlocks.values()) {
            BlockPos position = prediction.getBlockPosition();
            if ((position.getX() >> 4) != chunkX || (position.getZ() >> 4) != chunkZ) {
                continue;
            }

            int serverState = getCachedChunkStateId(chunk, position);
            if (serverState != -1) {
                prediction.setOriginalBlockId(serverState);
            }

            setCachedChunkState(chunk, position, prediction.getPredictedBlockId());
        }
    }

    private int getCachedChunkStateId(CachedChunk chunk, BlockPos position) {
        int offsetY = position.getY() - minHeight;
        int sectionIndex = offsetY >> 4;
        if (sectionIndex < 0 || sectionIndex >= chunk.sectionCount()) {
            return -1;
        }

        CachedSection section = chunk.getSection(sectionIndex);
        if (section == null) {
            return 0;
        }
        return section.getStateId(CachedChunk.index(position.getX() & 0xF, offsetY & 0xF, position.getZ() & 0xF));
    }

    private void setCachedChunkState(CachedChunk chunk, BlockPos position, int state) {
        if (!clientHoldsBlockAt(position.getY())) return;
        int offsetY = position.getY() - minHeight;
        int sectionIndex = offsetY >> 4;
        CachedSection section = chunk.getOrCreateSection(sectionIndex);
        if (section == null) return;
        if (section.isShared()) {
            section = prepareSectionForWrite(position.getX() >> 4, sectionIndex, position.getZ() >> 4, section);
            chunk.setSection(sectionIndex, section);
        }
        section.setStateId(CachedChunk.index(position.getX() & 0xF, offsetY & 0xF, position.getZ() & 0xF), state);
        queuePendingReintern(position.getX() >> 4, sectionIndex, position.getZ() >> 4, section);
    }

    public double getFluidLevelAt(int x, int y, int z) {
        return Math.max(getWaterFluidLevelAt(x, y, z), getLavaFluidLevelAt(x, y, z));
    }

    public boolean isWaterSourceBlock(int x, int y, int z) {
        return ClientFluidQueries.modelFluid(getBlockStateIdAt(x, y, z)).isSourceOfType("minecraft:water");
    }

    public double getLavaFluidLevelAt(BlockPos pos) {
        return getLavaFluidLevelAt(pos.getX(), pos.getY(), pos.getZ());
    }

    public double getLavaFluidLevelAt(int x, int y, int z) {
        var fluidState = ClientFluidQueries.modelFluid(getBlockStateIdAt(x, y, z));
        if (!FluidTags.LAVA.test(fluidState)) return 0;
        if (FluidTags.LAVA.test(ClientFluidQueries.modelFluid(getBlockStateIdAt(x, y + 1, z)))) return 1;
        return fluidState.amount() / 9f;
    }

    public double getWaterFluidLevelAt(BlockPos position) {
        return getWaterFluidLevelAt(position.getX(), position.getY(), position.getZ());
    }

    public double getWaterFluidLevelAt(double x, double y, double z) {
        return getWaterFluidLevelAt(CultMath.floor(x), CultMath.floor(y), CultMath.floor(z));
    }

    public double getWaterFluidLevelAt(int x, int y, int z) {
        var fluidState = ClientFluidQueries.modelFluid(getBlockStateIdAt(x, y, z));
        if (!FluidTags.WATER.test(fluidState)) return 0;

        // If water has water above it, it's block height is 1, even if it's waterlogged
        if (FluidTags.WATER.test(ClientFluidQueries.modelFluid(getBlockStateIdAt(x, y + 1, z)))) {
            return 1;
        }

        return fluidState.amount() / 9f;
    }

    public void removeChunkLater(int chunkX, int chunkZ) {
        removeChunkLater(visibleDimension, chunkX, chunkZ, player.lastTransactionSent.get());
    }

    public void removeChunkLater(int chunkX, int chunkZ, int transaction) {
        removeChunkLater(visibleDimension, chunkX, chunkZ, transaction);
    }

    public void removeChunkLater(String dimension, int chunkX, int chunkZ, int transaction) {
        long chunkPosition = chunkPositionToLong(chunkX, chunkZ);
        serverBlockView.columnSent(chunkX, chunkZ);
        if (inFlight.remove(chunkPosition) != null) chunksChanged();
        int queuedLevel = level;
        player.latencyUtils.addRealTimeTask(transaction, () -> {
            serverBlockView.columnApplied(chunkX, chunkZ);
            if (queuedLevel != level) return;
            String currentDimension = chunkDimensions.get(chunkPosition);
            if (currentDimension != null && !dimension.equals(currentDimension)) {
                sectionPoolLeases.release(dimension, chunkX, chunkZ);
                return;
            }

            CachedChunk current = chunks.get(chunkPosition);
            if (current != null && current.getTransaction() > transaction) {
                return;
            }
            if (dimension.equals(visibleDimension) && !clientChunkCache.drop(chunkX, chunkZ)) return;
            unloadCachedChunk(dimension, chunkX, chunkZ);
        });
    }

    void unloadClientChunk(int chunkX, int chunkZ) {
        unloadCachedChunk(visibleDimension, chunkX, chunkZ);
    }

    /** Cache resizing loses terrain references without running ClientLevel#unload or its entity callbacks. */
    void discardChunkGeometry(int chunkX, int chunkZ) {
        long position = chunkPositionToLong(chunkX, chunkZ);
        CachedChunk removed = chunks.remove(position);
        chunksChanged();
        String dimension = chunkDimensions.getOrDefault(position, visibleDimension);
        chunkDimensions.remove(position);
        removePendingReinternSections(chunkX, chunkZ);
        if (removed != null) {
            releaseChunkSections(removed, dimension, chunkX, chunkZ);
            sectionPoolLeases.release(dimension, chunkX, chunkZ, removed.sectionCount());
            if (terrainListener != null) terrainListener.columnUnloaded(chunkX, chunkZ);
        }
    }

    private void unloadCachedChunk(String dimension, int chunkX, int chunkZ) {
        discardChunkGeometry(chunkX, chunkZ);
        sectionPoolLeases.release(dimension, chunkX, chunkZ);
        if (dimension.equals(visibleDimension)) {
            entityChunkTicking(chunkX, chunkZ, false);
            geysers.removeChunk(chunkX, chunkZ);
            pistons.forgetChunk(chunkX, chunkZ);
            clientBlockEntities.forgetChunk(chunkX, chunkZ);
            forgetClientWrites(chunkX, chunkZ);
            clientOnly.forgetChunk(chunkX, chunkZ);
        }
    }

    public int getMinHeight() {
        return minHeight;
    }

    public int getLastClientboundSectionCount() {
        return lastClientboundDimension.sectionCount();
    }

    public ClientboundDimensionData getLastClientboundDimension() {
        return lastClientboundDimension;
    }

    public boolean isLastClientboundDimensionChange(String dimension) {
        return !lastClientboundDimension.dimension().equals(dimension);
    }

    public void setLastClientboundDimension(String dimension, DimensionData type) {
        int minY = type.minY();
        var held = clientHeights(type);
        lastClientboundDimension =
                new ClientboundDimensionData(dimension, minY, minY + type.height(), held.min(), held.max());
        clientboundUnresolved = false;
    }

    /** The heights of a level of {@code type} at which the client holds blocks; empty when none. */
    private ClientWorldView.Heights clientHeights(DimensionData type) {
        var shown = player.getWorldRegistries().heights(type);
        int min = Math.max(type.minY(), shown.min());
        return new ClientWorldView.Heights(min, Math.max(min, Math.min(type.minY() + type.height(), shown.max())));
    }

    /**
     * Records a sent level whose dimension type the published generation cannot name. Its chunks have no known
     * geometry, so they stay out of the model until a later login or respawn resolves its type.
     */
    public void setLastClientboundUnresolved(String dimension) {
        var last = lastClientboundDimension;
        lastClientboundDimension = new ClientboundDimensionData(
                dimension, last.minHeight(), last.maxHeight(), last.clientMinHeight(), last.clientMaxHeight());
        clientboundUnresolved = true;
    }

    /** True while the last sent level's dimension type is unknown; its chunk geometry must not be used. */
    public boolean isClientboundUnresolved() {
        return clientboundUnresolved;
    }

    /** The client's current level, whose dimension type is unknown, holds nothing in the model. */
    public void setUnresolvedDimension(String dimension) {
        if (!visibleDimension.equals(dimension)) {
            serverDripleaves.clear();
            dripleavesHitAfterPlayer.clear();
            clientBlockEntities.clear();
            if (!inFlight.isEmpty()) chunksChanged();
        }
        visibleDimension = dimension;
        levelUnresolved = true;
    }

    /** True while the client's current level has an unknown dimension type. */
    public boolean isLevelUnresolved() {
        return levelUnresolved;
    }

    public void setDimension(String dimension, DimensionData.Binding binding) {
        var type = binding.dimension();
        if (!visibleDimension.equals(dimension)) {
            serverDripleaves.clear();
            dripleavesHitAfterPlayer.clear();
            clientBlockEntities.clear();
            clientGameTime = 0;
            clientRainLevel = 0.0F;
            if (!inFlight.isEmpty()) chunksChanged();
        }
        visibleDimension = dimension;
        visibleDimensionType = type;
        levelUnresolved = false;
        minHeight = type.minY();
        maxHeight = minHeight + type.height();
        var held = clientHeights(type);
        clientMinHeight = held.min();
        clientMaxHeight = held.max();
        fastLava = type.hasFastLava();
        hasSkyLight = type.hasSkyLight();
        clientEnvironment.configure(binding.environment().get(), clientClocks);
    }

    public String getVisibleDimension() {
        return visibleDimension;
    }

    public int clientSeaLevel() {
        return clientSeaLevel;
    }

    public void clientSeaLevel(int seaLevel) {
        clientSeaLevel = seaLevel;
    }

    public long clientBiomeZoomSeed() {
        return clientBiomeZoomSeed;
    }

    public void clientBiomeZoomSeed(long seed) {
        clientBiomeZoomSeed = seed;
    }

    public boolean hasFastLava() {
        return fastLava;
    }

    public void clearChunksForDimension(String dimension) {
        if (inFlight.values().removeIf(sent -> sent.dimension().equals(dimension))) chunksChanged();
        if (dimension.equals(visibleDimension)) {
            clientChunkCache.clearLevel();
            chunksChanged();
        }
        Iterator<Map.Entry<Long, CachedChunk>> iterator = chunks.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Long, CachedChunk> entry = iterator.next();
            long chunkPosition = entry.getKey();
            String chunkDimension = chunkDimensions.get(chunkPosition);
            if (!dimension.equals(chunkDimension)) {
                continue;
            }

            int chunkX = chunkXFromPosition(chunkPosition);
            int chunkZ = chunkZFromPosition(chunkPosition);
            chunkDimensions.remove(chunkPosition);

            releaseChunkSections(entry.getValue(), chunkDimension, chunkX, chunkZ);
            sectionPoolLeases.release(
                    chunkDimension, chunkX, chunkZ, entry.getValue().sectionCount());
            removePendingReinternSections(chunkX, chunkZ);
            if (dimension.equals(visibleDimension)) {
                player.compensatedEntities.onClientChunkTicking(chunkX, chunkZ, false);
                geysers.removeChunk(chunkX, chunkZ);
                pistons.forgetChunk(chunkX, chunkZ);
                clientBlockEntities.forgetChunk(chunkX, chunkZ);
                forgetClientWrites(chunkX, chunkZ);
                clientOnly.forgetChunk(chunkX, chunkZ);
            }
            iterator.remove();
            chunksChanged();
            if (terrainListener != null) terrainListener.columnUnloaded(chunkX, chunkZ);
        }
    }

    public void clearChunks() {
        clientChunkCache.clearLevel();
        TerrainListener listener = terrainListener;
        long[] cleared = listener == null ? null : new long[chunks.size()];
        int count = 0;
        for (Map.Entry<Long, CachedChunk> entry : chunks.entrySet()) {
            long chunkPosition = entry.getKey();
            if (cleared != null) cleared[count++] = chunkPosition;
            String dimension = chunkDimensions.getOrDefault(chunkPosition, visibleDimension);
            if (player.compensatedEntities != null)
                player.compensatedEntities.onClientChunkTicking(
                        chunkXFromPosition(chunkPosition), chunkZFromPosition(chunkPosition), false);
            releaseChunkSections(
                    entry.getValue(), dimension, chunkXFromPosition(chunkPosition), chunkZFromPosition(chunkPosition));
            pistons.forgetChunk(chunkXFromPosition(chunkPosition), chunkZFromPosition(chunkPosition));
        }
        sectionPoolLeases.clear();
        chunks.clear();
        inFlight.clear();
        chunksChanged();
        chunkDimensions.clear();
        pendingReinternSections.clear();
        geysers.clear();
        clientBlockEntities.clear();
        bedrockClientWrites.clear();
        bedrockClientOnlyBlocks.clear();
        serverDripleaves.clear();
        dripleavesHitAfterPlayer.clear();
        clientOnly.clear();
        rests = false;
        if (cleared != null) {
            for (long position : cleared)
                listener.columnUnloaded(chunkXFromPosition(position), chunkZFromPosition(position));
        }
    }

    public boolean hasRetainedSectionPoolChunk(int chunkX, int chunkZ) {
        return sectionPoolLeases.hasRetainedChunk(visibleDimension, chunkX, chunkZ);
    }

    public boolean hasRetainedChunk(int chunkX, int chunkZ) {
        return hasRetainedSectionPoolChunk(chunkX, chunkZ);
    }

    public int cachedChunkCount() {
        return chunks.size();
    }

    public SectionPoolLeaseTracker sectionPoolLeases() {
        return sectionPoolLeases;
    }

    public int getMaxHeight() {
        return maxHeight;
    }

    private static int stateIdOrAir(int state) {
        return state >= 0 && state < DataTables.defaults().registry().stateCount() ? state : 0;
    }
}
