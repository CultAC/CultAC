package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.data.BlockFamilies;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.FluidTags;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.blocksim.engine.BlockEntityData;
import ac.cult.blocksim.engine.SimFluidState;
import ac.cult.cultac.checks.impl.movement.GhostBlockMitigator;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.events.packets.PacketWorldBorder;
import ac.cult.cultac.network.packet.WorldPackets.BlockEntityUpdate;
import ac.cult.cultac.network.packet.WorldPackets.SectionBlocksUpdate;
import ac.cult.cultac.network.packet.WorldPackets.TimeUpdate;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.blockplace.BlockSimulatorWorldView;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import ac.cult.cultac.utils.collisions.ClientBlockShapes;
import ac.cult.cultac.utils.collisions.ViaClientBlockShapeMappings;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.*;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ClientBlockGeometry;
import ac.cult.cultac.utils.nmsutil.ClientBlockProperties;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.ClientShapeBoxes;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import io.netty.buffer.ByteBuf;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.IntPredicate;
import java.util.function.LongPredicate;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

// Inspired by
// https://github.com/GeyserMC/Geyser/blob/master/connector/src/main/java/org/geysermc/connector/network/session/cache/ChunkCache.java
public class CompensatedWorld {
    private static final int CARPET =
            DataTables.defaults().registry().block("minecraft:white_carpet").defaultState();
    private static final int RECENT_CLIENT_COLLISION_CHANGE_TICKS = 3;
    private static final int RECENT_CLIENT_FLUID_CHANGE_TICKS = 3;
    private static final int RECENT_CHANGE_TRIM_PEAK = 64;
    private static final int MAX_PENDING_PREDICTIONS = 1024;
    private static final int MAX_ANSWERS = 16;
    private static final double UNVOUCHED_STEP = 0.28;
    private static final int MAX_REINTERN_CONTENT_COMPARISONS_PER_TICK = 10;
    private static final int MAX_REINTERN_HASH_CALCULATIONS_PER_TICK = 50;
    private static final int MAX_REINTERN_ATTEMPTED_COMPARISONS_PER_TICK = 100;
    private static final Comparator<PendingReinternCandidate> BY_LAST_MUTATED =
            Comparator.comparingLong(PendingReinternCandidate::lastMutatedNanos);
    private static final byte RECENT_FLUID_WATER = 1;
    private static final byte RECENT_FLUID_LAVA = 1 << 1;
    private static final byte RECENT_FLUID_UNTIMED = 1 << 2;
    private static final long[] NO_POSITIONS = {};
    public final CultPlayer player;
    private final Long2ObjectMap<CachedChunk> chunks;
    private final LongSet chunkPositions;
    // Changes whenever a chunk is added to or removed from chunks; every write to chunks bumps it.
    private long chunkEpoch;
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
    private final Long2ObjectOpenHashMap<String> chunkDimensions = new Long2ObjectOpenHashMap<>();
    // Packet locations for blocks
    public Set<ShulkerData> openShulkerBoxes = new HashSet<>();
    public final CompensatedWorldPistons pistons;
    /** The pushes of a pass with no push source; push consumers only read them. */
    private final PistonPushes noPushes;
    private final CompensatedGeysers geysers = new CompensatedGeysers();
    private final CompensatedBlockEntities clientBlockEntities;
    private final ClientBlockGeometry geometry;
    private final ac.cult.blocksim.engine.ClientClocks clientClocks = new ac.cult.blocksim.engine.ClientClocks();
    private final ClientEnvironment clientEnvironment = new ClientEnvironment();
    private long clientGameTime;
    private long endedTickGameTime;
    /** How many ticks before its proof the client may have handled the last set_time. */
    private int clientTimeLead;
    /** A set_time the client may have handled, and the ticks since it could; null without one. */
    private @Nullable TimeUpdate arrivingTime;

    private int arrivingTimeTicks;

    /** Whether Level#tickBlockEntities runs in the client tick that ended last. */
    private boolean blockEntitiesTickThisClientTick;
    private Map<String, Set<String>> clientRecipeInputs = Map.of();
    // Initial ClientListenerCookie uses DEFAULT_FLAGS; ClientLevelData begins at NORMAL.
    private Set<String> clientEnabledFeatures = Set.of("minecraft:vanilla");
    private boolean clientPeaceful;
    private final Long2IntOpenHashMap recentClientCollisionChanges = new Long2IntOpenHashMap();
    private final Long2IntOpenHashMap recentClientFluidChanges = new Long2IntOpenHashMap();
    private final Long2ByteOpenHashMap recentClientFluidChangeKinds = new Long2ByteOpenHashMap();
    private int recentClientCollisionPeak;
    private int recentClientFluidPeak;
    // Blocks a Bedrock client's own predictions wrote that no server update has replaced since. Its predictions are
    // written straight into this world, and the client may not hold them: Geyser can refuse a use and restore the
    // block on the client without anything reaching this world.
    private final LongOpenHashSet bedrockClientWrites = new LongOpenHashSet();
    // A local projectile hit is not a server update. A resync must still send the last server tilt.
    private final Long2IntOpenHashMap serverDripleaves = new Long2IntOpenHashMap(0);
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
    // Per position, the newest update sent before the acknowledgement that ended its prediction. The client holds
    // every older one back until that acknowledgement, which leaves this one's state.
    private final Long2LongOpenHashMap answeredWith = new Long2LongOpenHashMap();
    // A view's exchange writes states the client or the server already holds: no block entity, piston or terrain
    // listener learns of it.
    private boolean viewWrite;
    private final Long2ObjectLinkedOpenHashMap<PendingReinternState> pendingReinternSections =
            new Long2ObjectLinkedOpenHashMap<>();
    private @Nullable Map<PendingReinternSection, PendingReinternState> overflowPendingReinternSections;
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
    private ac.cult.blocksim.environment.DimensionData visibleDimensionType;
    private int clientSeaLevel = 63;
    private long clientBiomeZoomSeed;
    private boolean fastLava;
    private boolean hasSkyLight = true;
    // Outbound packet order. A teleport does not move ClientChunkCache's center.
    private int cacheCenterX;
    private int cacheCenterZ;
    private int cacheRadius = storageRadius(3);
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
    /** Cells of {@link #plantedCrop} and {@link #refusedPlacement} by the sequence of their use. */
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
        SimpleCollisionBox empty = new SimpleCollisionBox();
        this.noPushes = new PistonPushes(empty, empty, empty, Collections.emptySet());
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
        private CachedSection[] sections;
        /** Whether other players' columns hold {@link #sections}, which are then never written. */
        private boolean sectionsShared;

        private final int transaction;
        private int loadedTransaction;
        private MotionHeightmap motionHeightmap;
        /** The packet's block entities until the column lands. */
        private List<ac.cult.cultac.network.packet.WorldPackets.BlockEntityUpdate> blockEntities;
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
                List<ac.cult.cultac.network.packet.WorldPackets.BlockEntityUpdate> blockEntities,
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
                ownSections()[sectionIndex] = section;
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
            ownSections()[sectionIndex] = section;
        }

        /** {@link #sections}, held by this column alone. */
        private CachedSection[] ownSections() {
            if (sectionsShared) {
                sections = sections.clone();
                sectionsShared = false;
            }
            return sections;
        }

        /** Holds the arrays other players hold of this landed column where theirs say the same. */
        private void shareArrays(String dimension, int chunkX, int chunkZ) {
            sections = SectionPoolRegistry.sharedSections(dimension, chunkX, chunkZ, sections);
            sectionsShared = true;
            if (biomeSections == null) return;
            for (PalettedSection section : biomeSections) if (!section.isImmutableBiome()) return;
            biomeSections = SectionPoolRegistry.sharedBiomes(dimension, chunkX, chunkZ, biomeSections);
        }

        public void mergeSections(CachedSection[] toMerge) {
            CachedSection[] sections = ownSections();
            for (int i = 0; i < Math.min(sections.length, toMerge.length); i++) {
                if (toMerge[i] != null) sections[i] = toMerge[i];
            }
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
        public static final java.util.concurrent.atomic.AtomicLong mutableCopyCounter =
                new java.util.concurrent.atomic.AtomicLong(0);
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
        private long cachedWireFingerprint;
        private boolean cachedWireFingerprintValid;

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

        public CachedSection translatedStateIds(java.util.function.IntUnaryOperator mapper) {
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

        /** The state at every index of a single-entry local palette; -1 for any other section. */
        public int singleValue() {
            return states.singleValue();
        }

        public int setStateId(int index, int state) {
            if (this == SectionPool.canonicalAir()) throw new IllegalStateException(CANONICAL_AIR_WRITE);
            int replacement = stateIdOrAir(state);
            int previous = states.getAndSet(index & 4095, replacement);
            decrementCounts(previous);
            incrementCounts(replacement);
            this.lastMutatedNanos = System.nanoTime();
            this.cachedContentHashValid = false;
            this.cachedWireFingerprintValid = false;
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

        /** Canonical wire fingerprint of these contents, cached lazily; callers hold the lock of a pool holding it. */
        long wireFingerprint() {
            if (!cachedWireFingerprintValid) {
                cachedWireFingerprint = states.wireFingerprint();
                cachedWireFingerprintValid = true;
            }
            return cachedWireFingerprint;
        }

        static boolean isNotAir(int state) {
            return !facts(state).has(StateFacts.AIR);
        }

        private static ac.cult.blocksim.data.StateFacts facts(int state) {
            return ac.cult.blocksim.data.DataTables.defaults().registry().facts(state);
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
                if (!facts.has(ac.cult.blocksim.data.StateFacts.AIR))
                    sum[0] += facts.fluid().equals("minecraft:empty") ? count : count + ((long) count << 32);
            };
            int lone = states.loneEntry();
            if (lone >= 0) add.accept(lone, states.size());
            else states.forEachCountWithin(DataTables.defaults().registry().stateCount(), add);
            return sum[0];
        }

        private void decrementCounts(int state) {
            var facts = facts(state);
            if (!facts.has(ac.cult.blocksim.data.StateFacts.AIR)) {
                nonEmptyBlockCount--;
                if (!facts.fluid().equals("minecraft:empty")) {
                    fluidCount--;
                    if (countedFluidCount >= 0) countedFluidCount--;
                }
            }
        }

        private void incrementCounts(int state) {
            var facts = facts(state);
            if (!facts.has(ac.cult.blocksim.data.StateFacts.AIR)) {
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

    public <T> T withSelectionHeldItemKey(String key, java.util.function.Supplier<T> query) {
        String previous = selectionHeldItemKey;
        selectionHeldItemKey = key;
        try {
            return query.get();
        } finally {
            selectionHeldItemKey = previous;
        }
    }

    public <T> T withSelectionSnapshot(java.util.function.Supplier<T> query) {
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
        pistons.positionSet();
        metUnanswered.clear();
        enteredUnanswered.clear();
        if (!tracksTeleportSequence()) return;
        lastTeleportPredictionSequence = clientWireSequence;
    }

    public void onClientPositionSet() {
        clientBlockEntities.positionSet();
    }

    public Vec3 lastTickShulkerBoxShove() {
        ShulkerBoxShoveResult result = lastTickShulkerBoxShoves();
        return result == null ? Vec3.ZERO : result.movement();
    }

    /**
     * What the last client tick's ShulkerBoxBlockEntity#moveCollidedEntities calls did to the player after its last
     * packet; null when none reached it.
     */
    public ShulkerBoxShoveResult lastTickShulkerBoxShoves() {
        List<CompensatedBlockEntities.ShulkerShove> shoves = shulkerBoxShoves();
        if (shoves.isEmpty() || pistons.reportsAfterBlockEntities()) return null;
        var last = player.checkManager.getSimulationProcessor().getLastPrediction();
        SimulationContext context = last == null ? null : last.getSimulationContext();
        if (context == null || context.getVehicle() != null || context.getWorldData() == null) return null;
        Pose pose = player.updatedPose(context.getWorldData().isSwimming(), player.x, player.y, player.z);
        return shoveByShulkerBoxes(
                context, shoves, new Vec3(player.x, player.y, player.z), pose, player.onGround, false);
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
        stackedPickup = null;
        originalServerBlocks.clear();
        serverIsCurrentlyProcessingThesePredictions.clear();
        clientOnly.clear();
        rests = false;
        metUnanswered.clear();
        enteredUnanswered.clear();
        answeredWith.clear();
        refusedUnapplied.clear();
        refusedUnsupported.clear();
        unsentSlotStart.clear();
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

    /** Whether the update {@code id} for {@code position} was sent before the one {@link #serverAnswered} applied. */
    private boolean answeredAfter(long position, long id) {
        if (answeredWith.isEmpty()) return false;
        long newest = answeredWith.get(position);
        if (newest == 0L) return false;
        if (id < newest) return true;
        answeredWith.remove(position);
        return false;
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
        Vec3 at = player.pickPosition();
        var setbacks = player.getSetbackTeleportUtil();
        if (!setbacks.shouldBlockMovement() && !setbacks.isPendingSetback()) return at;
        SetBackData required = setbacks.getRequiredSetBack();
        if (required == null) return null;
        Vec3 target = required.getTeleportData().getLocation();
        boolean near = at.y <= target.y && at.distanceToSqr(target) < UNVOUCHED_STEP * UNVOUCHED_STEP;
        return near && Collisions.isEmpty(player, pickBox().expand(-SimpleCollisionBox.COLLISION_EPSILON)) ? at : null;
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
     * A predicted use wrote a crop or a mushroom at {@code pos}. Its canSurvive reads the client's light, which is
     * unknown. Until the client applies the acknowledgement of that use it holds either the plant or the block before it.
     */
    public void plantedCrop(BlockPos pos) {
        if (!player.isBedrockMovement()) refusedPlacement(pos, clientWireSequence);
    }

    /** The client may hold the block before the placement the use of {@code sequence} predicted at {@code pos}. */
    public void refusedPlacement(BlockPos pos, int sequence) {
        unlitCrops.put(pos.asLong(), sequence);
    }

    /**
     * A predicted break wrote {@code pos}. A client that refused the plant of {@link #plantedCrop} there dug the block
     * before it, and holds that one until the acknowledgement of the break.
     */
    public void brokeCrop(BlockPos pos) {
        unlitCrops.replace(pos.asLong(), clientWireSequence);
    }

    /**
     * Whether the server has sent no column at {@code pos}. A client that kept its terrain there acts on blocks this
     * world reads as air.
     */
    public boolean lacksColumn(BlockPos pos) {
        return getChunk(pos.getX() >> 4, pos.getZ() >> 4) == null;
    }

    /** Whether the client may have refused a placement of {@link #plantedCrop} or {@link #refusedPlacement}. */
    public boolean mayRefuseUnlitCrops() {
        return !unlitCrops.isEmpty();
    }

    /** {@code query} in the level of a client that refused every placement {@link #mayRefuseUnlitCrops} asks about. */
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
            if (!answeredAfter(position, id) && queuedLevel == level) handleServerBlockUpdate(x, y, z, state, transaction);
            serverBlockView.applied(position, id);
        });
    }

    public void queueServerBlockUpdates(SectionBlocksUpdate update, int transaction) {
        int count = update.size();
        if (count == 0) return;
        serverBlockView.ensureCapacity(count);
        long baseId = serverBlockView.lastIssuedId();
        for (int i = 0; i < count; i++) {
            serverBlockView.sent(
                    BlockPos.asLong(update.x(i), update.y(i), update.z(i)),
                    ViaClientBlockShapeMappings.clientBlockStateId(player, stateIdOrAir(update.state(i))));
        }
        int queuedLevel = level;
        player.latencyUtils.addRealTimeTask(transaction, () -> {
            for (int i = 0; i < count; i++) {
                int x = update.x(i);
                int y = update.y(i);
                int z = update.z(i);
                long position = BlockPos.asLong(x, y, z);
                long id = baseId + i + 1;
                if (!answeredAfter(position, id) && queuedLevel == level) {
                    handleServerBlockUpdate(x, y, z, update.state(i), transaction);
                }
                serverBlockView.applied(position, id);
            }
        });
    }

    /** A login or dimension change was sent; earlier server blocks no longer describe the client's world. */
    public void serverWorldChangeSent() {
        setChunkCacheCenter(0, 0);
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
        return sent != ServerBlockView.UNKNOWN ? sent : getServerBlockStateIdAt(pos);
    }

    public static final int UNKNOWN_SERVER_STATE = ServerBlockView.UNKNOWN;

    public void handleServerBlockUpdate(BlockPos pos, int state, int transaction) {
        handleServerBlockUpdate(pos.getX(), pos.getY(), pos.getZ(), state, transaction);
    }

    public void handleServerBlockUpdate(int x, int y, int z, int state, int transaction) {
        // Geyser forwards it, but a Bedrock BlockSource#setBlock refuses a Y outside its dimension's heights.
        if (player.isBedrockMovement() && !clientHoldsBlockAt(y)) return;
        long position = BlockPos.asLong(x, y, z);
        bedrockClientWrites.remove(position);
        if (!serverDripleaves.isEmpty()) serverDripleaves.remove(position);
        updateBlock(x, y, z, state);
    }

    /** Whether a Bedrock client's own prediction wrote this block and no server update has replaced it since. */
    public boolean isBedrockClientWritten(int x, int y, int z) {
        return bedrockClientWrites.contains(BlockPos.asLong(x, y, z));
    }

    private void forgetClientWrites(int chunkX, int chunkZ) {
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
                    if (stackedPickup != null && stackedPickup.batch == toApplyBlocks) stackedPickup = null;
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

    /** The player's box where a shove after its last movement packet left it. */
    private SimpleCollisionBox pickBox() {
        Vec3 at = player.pickPosition();
        if (at.x == player.x && at.y == player.y && at.z == player.z) return player.boundingBox;
        return player.boundingBox.copy().offset(at.x - player.x, at.y - player.y, at.z - player.z);
    }

    /** Entity#isColliding of the client with {@code state} at {@code pos}. */
    private boolean clientIsInside(BlockPos pos, int state) {
        return ClientBlockShapes.movement(player, state, pos.getX(), pos.getY(), pos.getZ())
                .isIntersected(pickBox());
    }

    /** ClientLevel#syncBlockState left {@code state} at {@code vector3i} in place of the client's prediction. */
    private void clientSyncedBlock(BlockPos vector3i, int state, Vec3 playerPosition, boolean snapsBack) {
        if (playerPosition == null) {
            // Fuck you player. You tried teleporting and then causing an illegal block change to try to validate
            // your illegal teleport.
            final ac.cult.cultac.manager.player.SetbackTeleportUtil setbackUtil = player.getSetbackTeleportUtil();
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
            pistons.positionSet();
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
        var binding = ClientBlockActions.binding(player);
        var view = new BlockSimulatorWorldView(
                this, player.checkManager.getListener(PacketWorldBorder.class), binding.states());
        var level = binding.simulator().level(view, binding.tags(), ClientBlockActions.rules(player));
        level.setBlock(
                new ac.cult.blocksim.engine.BlockPos(pos.getX(), pos.getY(), pos.getZ()),
                binding.states().toModel(state),
                3);
        for (var write : level.writes()) {
            updateBlock(write.pos().x(), write.pos().y(), write.pos().z(), binding.states().toHost(write.newState()));
        }
    }

    public void ensureValidationChunkLoaded(int chunkX, int chunkZ) {
        long chunkPosition = chunkPositionToLong(chunkX, chunkZ);
        if (chunks.containsKey(chunkPosition)) {
            return;
        }

        int sectionCount = lastClientboundDimension.sectionCount();
        sectionPoolLeases.retain(visibleDimension, chunkX, chunkZ, sectionCount);
        chunks.put(chunkPosition, new CachedChunk(new CachedSection[sectionCount], player.lastTransactionSent.get()));
        chunksChanged();
        chunkDimensions.put(chunkPosition, visibleDimension);
    }

    public void markForBlockPrediction(BlockPos pos) {
        if (player.isBedrockMovement()) return;
        currentlyChangedBlocks.add(pos);
    }

    // FlowingFluid#getShape caches the first height even across connections. Both clips filled the same
    // bucket. Keep the alternative only for this exact singleton prediction, until a write or its ack.
    private record StackedPickup(BlockPos upper, BlockPos lower, SimFluidState water, List<BlockPos> batch) {}
    private StackedPickup stackedPickup;

    public void expectStackedPickup(BlockPos upper, BlockPos lower, SimFluidState water) {
        if (!isCurrentlyPredicting || !currentlyChangedBlocks.isEmpty()
                || waterChangedRecently(lower) || waterChangedRecently(upper)
                || hasPendingBlockPrediction(upper) || hasPendingBlockPrediction(lower)
                || getBlockStateIdAt(upper) != BlockIds.WATER.defaultState()
                || getBlockStateIdAt(lower) != BlockIds.WATER.defaultState()) return;
        stackedPickup = new StackedPickup(upper, lower, water, currentlyChangedBlocks);
    }

    /** The exact Player#travel sample of a reported swim with neither jump nor descent input. */
    public boolean stackedSwimSample(Vec3 from) {
        if (stackedPickup == null || player.clientFluidShapes.waterShapeKnown()
                || !player.packetStateData.clientMovementInputKnown
                || player.packetStateData.knownInput.jump() || player.packetStateData.knownInput.shift()
                || player.packetStateData.riptideLevel > 0 || !player.swimState.swimming()
                || !player.checkManager.getSimulationProcessor().isPredictingReportedMove()) return false;
        var pickup = stackedPickup;
        var upper = pickup.upper;
        if (upper.x() != Math.floor(from.x) || upper.z() != Math.floor(from.z)
                || upper.y() != Math.floor(from.y + 1.0 - 0.1)) return false;
        var pending = originalServerBlocks.get(upper.asLong());
        return pending != null && pending.getForBlockUpdate() == pickup.batch && pickup.batch.size() == 1
                && pending.getOriginalBlockId() == BlockIds.WATER.defaultState()
                && !hasPendingBlockPrediction(pickup.lower);
    }

    public boolean canCompareStackedPickup(Vec3 from) {
        return stackedSwimSample(from)
                && getBlockStateIdAt(stackedPickup.upper) == BlockIds.AIR.defaultState()
                && getBlockStateIdAt(stackedPickup.lower) == BlockIds.WATER.defaultState();
    }

    /** Exchange only the two water states, like setServerStateView. No second inventory action or new sequence. */
    public void showLowerPickup(boolean lower) {
        var pickup = stackedPickup;
        viewWrite = true;
        try {
            BlockPos wet = lower ? pickup.upper : pickup.lower;
            BlockPos dry = lower ? pickup.lower : pickup.upper;
            // Transfer the pickup's own change with it. Leave independent server timing evidence alone.
            long from = wet.asLong();
            long to = dry.asLong();
            if (recentClientFluidChangeKinds.get(from) == RECENT_FLUID_WATER
                    && !recentClientFluidChanges.containsKey(to)) {
                recentClientFluidChanges.put(to, recentClientFluidChanges.remove(from));
                recentClientFluidChangeKinds.put(to, recentClientFluidChangeKinds.remove(from));
            }
            applyBlockChangeRawDANGER(wet.x(), wet.y(), wet.z(), BlockIds.WATER.defaultState(), wet);
            applyBlockChangeRawDANGER(dry.x(), dry.y(), dry.z(), BlockIds.AIR.defaultState(), dry);
        } finally {
            viewWrite = false;
        }
    }

    public void resolveStackedPickup(boolean lower) {
        var pickup = stackedPickup;
        if (lower) {
            // BlockStatePredictionHandler retains the same position and sequence for reconciliation.
            var pending = originalServerBlocks.remove(pickup.upper.asLong());
            if (refusedUnapplied.get(pickup.upper.asLong()) == pickup.batch) {
                refusedUnapplied.remove(pickup.upper.asLong());
                refusedUnapplied.put(pickup.lower.asLong(), pickup.batch);
            }
            pending.setBlockPosition(pickup.lower);
            pickup.batch.set(0, pickup.lower);
            originalServerBlocks.put(pickup.lower.asLong(), pending);
            // showLowerPickup exchanged the two states in the view only.
            if (terrainListener != null) {
                terrainListener.blockChanged(
                        pickup.upper.x(), pickup.upper.y(), pickup.upper.z(), BlockIds.WATER.defaultState());
                terrainListener.blockChanged(
                        pickup.lower.x(), pickup.lower.y(), pickup.lower.z(), BlockIds.AIR.defaultState());
            }
        }
        player.clientFluidShapes.observedWaterShape(pickup.water, lower);
        stackedPickup = null;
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
    public void applyClientWeather(ac.cult.cultac.protocol.value.GameEventType event, float level) {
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
        if (chunk == null) return;
        if (chunk.motionHeightmap().fits(received))
            chunk.motionHeightmap.share(SectionPoolRegistry.sharedHeights(dimension, x, z, received));
        else
            chunk.motionHeightmap.prime(chunk.heightmapScanHeight(), chunk::stateAtIndex, motionBlockingPredicate());
    }

    private java.util.function.IntPredicate motionBlockingPredicate() {
        var data = ac.cult.blocksim.data.DataTables.defaults();
        var source =
                player.user.getCultConnection().dispatcher().runtime().data().version();
        var client = player.isBedrockMovement()
                ? source
                : ac.cult.cultac.protocol.ProtocolVersion.of(
                        player.getClientVersion().getProtocolVersion());
        if (!client.atLeast(ac.cult.cultac.protocol.ProtocolVersion.V26_3)) {
            // Through 26.2, BlockStateBase.blocksMotion uses legacy solidity with these two exceptions.
            return state -> !data.registry().facts(state).fluid().equals("minecraft:empty")
                    || data.registry().facts(state).has(ac.cult.blocksim.data.StateFacts.SOLID)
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

    public boolean wasClientCollisionChangedRecently(BlockPos pos) {
        return recentClientCollisionChanges.containsKey(pos.asLong());
    }

    public boolean hasRecentClientCollisionChanges(SimpleCollisionBox queryBox) {
        int minX = CultMath.floor(queryBox.minX);
        int minY = CultMath.floor(queryBox.minY);
        int minZ = CultMath.floor(queryBox.minZ);
        int maxX = CultMath.ceil(queryBox.maxX) - 1;
        int maxY = CultMath.ceil(queryBox.maxY) - 1;
        int maxZ = CultMath.ceil(queryBox.maxZ) - 1;
        BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    mutablePos.set(x, y, z);
                    if (wasClientCollisionChangedRecently(mutablePos)) {
                        return true;
                    }
                }
            }
        }

        return false;
    }

    public boolean hasRecentClientFluidChanges(SimpleCollisionBox queryBox) {
        return hasRecentClientFluidChanges(queryBox, (byte) (RECENT_FLUID_WATER | RECENT_FLUID_LAVA));
    }

    public boolean hasRecentClientWaterChanges(SimpleCollisionBox queryBox) {
        return hasRecentClientFluidChanges(queryBox, RECENT_FLUID_WATER);
    }

    /** {@link #hasRecentClientWaterChanges} for the block at {@code pos} alone. */
    public boolean waterChangedRecently(BlockPos pos) {
        long key = pos.asLong();
        return recentClientFluidChanges.containsKey(key)
                && (recentClientFluidChangeKinds.get(key) & RECENT_FLUID_WATER) != 0;
    }

    public boolean hasRecentClientLavaChanges(SimpleCollisionBox queryBox) {
        return hasRecentClientFluidChanges(queryBox, RECENT_FLUID_LAVA);
    }

    /**
     * Whether a recent water change in the box reached the client at a tick this world does not hold. A change the
     * client predicted for its own action in the current tick applies in Minecraft#handleKeybinds, before that tick's
     * Entity#baseTick, so it alone leaves the timing held.
     */
    public boolean hasUntimedRecentClientWaterChanges(SimpleCollisionBox queryBox) {
        return hasRecentClientFluidChanges(queryBox, RECENT_FLUID_WATER, RECENT_FLUID_UNTIMED);
    }

    private boolean hasRecentClientFluidChanges(SimpleCollisionBox queryBox, byte mask) {
        return hasRecentClientFluidChanges(queryBox, mask, (byte) 0);
    }

    private boolean hasRecentClientFluidChanges(SimpleCollisionBox queryBox, byte mask, byte required) {
        int minX = CultMath.floor(queryBox.minX);
        int minY = CultMath.floor(queryBox.minY);
        int minZ = CultMath.floor(queryBox.minZ);
        int maxX = CultMath.ceil(queryBox.maxX) - 1;
        int maxY = CultMath.ceil(queryBox.maxY) - 1;
        int maxZ = CultMath.ceil(queryBox.maxZ) - 1;
        BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    long key = mutablePos.set(x, y, z).asLong();
                    byte kinds = recentClientFluidChangeKinds.get(key);
                    if (recentClientFluidChanges.containsKey(key)
                            && (kinds & mask) != 0
                            && (kinds & required) == required) {
                        return true;
                    }
                }
            }
        }

        return false;
    }

    public void addDynamicBlockCollisionUncertaintyBoxes(SimpleCollisionBox queryBox, List<SimpleCollisionBox> boxes) {
        pistons.addDynamicBlockCollisionUncertaintyBoxes(queryBox, boxes);
        if (openShulkerBoxes.isEmpty()) return;

        for (ShulkerData data : openShulkerBoxes) {
            if (!data.isAnimationActive() || ridesUntracked(data)) {
                continue;
            }

            SimpleCollisionBox box = openShulkerCollisionBox(data);
            if (box.isCollided(queryBox)) {
                boxes.add(box);
            }
        }
    }

    public boolean hasOpenShulkerCollision(SimpleCollisionBox queryBox) {
        for (ShulkerData data : openShulkerBoxes) {
            if (data.isAnimationActive()
                    && !ridesUntracked(data)
                    && openShulkerCollisionBox(data).isCollided(queryBox)) {
                return true;
            }
        }

        return false;
    }

    // A shulker entity riding outside the own riding tree has no simulated position.
    private boolean ridesUntracked(ShulkerData data) {
        return data.entity != null && player.compensatedEntities.isUntrackedRider(data.entity);
    }

    private SimpleCollisionBox openShulkerCollisionBox(ShulkerData data) {
        if (data.entity instanceof PacketEntityShulker shulker) {
            return shulker.boundingBox(data.getCollision().copy());
        }
        Direction facing = data.getFacing(player);
        return data.getCollision().copy().expandToCoordinate(facing.getModX(), facing.getModY(), facing.getModZ());
    }

    void markRecentClientCollisionChange(BlockPos pos) {
        recentClientCollisionChanges.put(pos.asLong(), RECENT_CLIENT_COLLISION_CHANGE_TICKS);
    }

    private void markRecentClientFluidChange(BlockPos pos, int oldState, int newState) {
        byte kinds = recentFluidChangeKinds(oldState, newState);
        if (kinds == 0) {
            return;
        }

        long key = pos.asLong();
        if (!isCurrentlyPredicting || predictingEarlierTick) {
            kinds |= RECENT_FLUID_UNTIMED;
        } else if (recentClientFluidChanges.containsKey(key)) {
            kinds |= (byte) (recentClientFluidChangeKinds.get(key) & RECENT_FLUID_UNTIMED);
        }
        recentClientFluidChanges.put(key, RECENT_CLIENT_FLUID_CHANGE_TICKS);
        recentClientFluidChangeKinds.put(key, kinds);
    }

    private void markRecentClientCollisionChange(BlockPos pos, int oldState, int newState) {
        if (BlockIds.is(oldState, BlockIds.MOVING_PISTON)
                || BlockIds.is(newState, BlockIds.MOVING_PISTON)
                || !collisionShapesMatch(pos, oldState, newState)) {
            markRecentClientCollisionChange(pos);
        }
    }

    private boolean collisionShapesMatch(BlockPos pos, int oldState, int newState) {
        if (oldState == newState) return true;
        boolean readsActor = JavaCollisionState.readsActor(oldState) || JavaCollisionState.readsActor(newState);
        var oldFixed = geometry().staticCollision(oldState);
        var newFixed = geometry().staticCollision(newState);
        if (!readsActor && oldFixed != null && newFixed != null)
            return ClientShapeBoxes.sameCachedShape(oldFixed, newFixed);
        var point = new ac.cult.blocksim.engine.BlockPos(pos.getX(), pos.getY(), pos.getZ());
        var actor = readsActor ? JavaCollisionState.current(player) : null;
        var context = NativeBlockCollisionHelper.entityContext(player, player.y);
        var comparison = ClientShapeBoxes.comparison(
                NativeBlockCollisionHelper.getCollisionShape(player, oldState, point, player.y, actor, context));
        return comparison.matches(
                NativeBlockCollisionHelper.getCollisionShape(player, newState, point, player.y, actor, context));
    }

    private byte recentFluidChangeKinds(int oldState, int newState) {
        var oldFluid = ClientFluidQueries.modelFluid(oldState);
        var newFluid = ClientFluidQueries.modelFluid(newState);
        if (oldFluid.equals(newFluid)) {
            return 0;
        }

        byte result = 0;
        if (FluidTags.WATER.test(oldFluid) || FluidTags.WATER.test(newFluid)) {
            result |= RECENT_FLUID_WATER;
        }
        if (FluidTags.LAVA.test(oldFluid) || FluidTags.LAVA.test(newFluid)) {
            result |= RECENT_FLUID_LAVA;
        }
        return result;
    }

    private void tickRecentClientCollisionChanges() {
        if (recentClientCollisionChanges.isEmpty()) return;
        recentClientCollisionPeak = Math.max(recentClientCollisionPeak, recentClientCollisionChanges.size());
        var iterator = recentClientCollisionChanges.long2IntEntrySet().fastIterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            int ticks = entry.getIntValue() - 1;
            if (ticks <= 0) iterator.remove();
            else entry.setValue(ticks);
        }
        recentClientCollisionPeak = trimAfterBurst(recentClientCollisionChanges, recentClientCollisionPeak);
    }

    private void tickRecentClientFluidChanges() {
        if (recentClientFluidChanges.isEmpty()) return;
        recentClientFluidPeak = Math.max(recentClientFluidPeak, recentClientFluidChanges.size());
        var iterator = recentClientFluidChanges.long2IntEntrySet().fastIterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            int ticks = entry.getIntValue() - 1;
            if (ticks <= 0) {
                recentClientFluidChangeKinds.remove(entry.getLongKey());
                iterator.remove();
            } else entry.setValue(ticks);
        }
        recentClientFluidPeak = trimAfterBurst(recentClientFluidChanges, recentClientFluidPeak);
    }

    /**
     * Rehashes a recent-change table down once it holds an eighth of its largest size. The iterator visits every
     * slot of the table on each client tick and removing through it never shrinks the table.
     *
     * @return the peak to carry on: the current size after a rehash, otherwise {@code peak}
     */
    private static int trimAfterBurst(Long2IntOpenHashMap changes, int peak) {
        if (peak < RECENT_CHANGE_TRIM_PEAK || changes.size() * 8 > peak) return peak;
        changes.trim();
        return changes.size();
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
        if (stackedPickup != null && (stackedPickup.lower.equals(asVector)
                || stackedPickup.upper.equals(asVector) && stackedPickup.batch != currentlyChangedBlocks)) {
            stackedPickup = null;
        }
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

        player.checkManager.getSimulationProcessor().handleBlockChange(asVector, original);
        player.checkManager.getSimulationProcessor().handleBlockChange(asVector, newState);
        markRecentClientCollisionChange(asVector, original, newState);
        markRecentClientFluidChange(asVector, original, newState);

        if (isCurrentlyPredicting) player.compensatedEntities.clientItems.predictedBlockChange(x, y, z);
        applyBlockChangeRawDANGER(x, y, z, newState, asVector);
        geysers.updateBlock(asVector, serverState, newState);
        if (debugBlockChanges && isCurrentlyPredicting && getBlockStateIdAt(asVector) == newState) {
            String state =
                    ac.cult.blocksim.data.DataTables.defaults().registry().serialize(newState);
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
                            && ac.cult.blocksim.data.DataTables.defaults()
                                    .registry()
                                    .facts(combinedState)
                                    .has(ac.cult.blocksim.data.StateFacts.AIR));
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
            pistons.handleBlockStateApplied(position, combinedState);
            if (terrainListener != null) terrainListener.blockChanged(x, y, z, combinedState);
        }
    }

    public void removeInvalidPistonLikeStuff() {
        removeInvalidPistonLikeStuff(0);
    }

    public void onClientTickEnd() {
        endedTickGameTime = clientGameTime;
        blockEntitiesTickThisClientTick = !player.isBedrockMovement() && clientRunsNormally();
        if (blockEntitiesTickThisClientTick) tickClientTime();
        clientEnvironment.tick();
        removeInvalidPistonLikeStuff();
        processPendingReinterns();
    }

    /** ClientLevel#tickTime of a client tick whose end the timer rejected. */
    public void onRejectedTickEnd() {
        if (player.isBedrockMovement()) return;
        endedTickGameTime = clientGameTime;
        if (clientRunsNormally()) tickClientTime();
        clientEnvironment.tick();
    }

    private void tickClientTime() {
        clientClocks.tick(++clientGameTime);
        if (arrivingTime != null) arrivingTimeTicks++;
    }

    /**
     * Level#tickBlockEntities of the client tick that ended, after its LocalPlayer#tick: the tick-end handlers
     * simulate the travel of a tick that sent no movement, so it must run after them.
     */
    public void tickClientBlockEntities() {
        if (blockEntitiesTickThisClientTick) {
            clientBlockEntities.tick();
        } else {
            clientBlockEntities.skipTick();
        }
        pistons.settleShovedEntities();
    }

    /**
     * TickRateManager#runsNormally for the client tick in progress: Minecraft#tick sets it from the frozen state and
     * the remaining steps before taking a step.
     */
    public boolean clientRunsNormally() {
        return !player.packetStateData.serverTicksFrozen || player.packetStateData.serverFrozenTickStepsRemaining > 0;
    }

    private boolean hasPendingReinterns() {
        return !pendingReinternSections.isEmpty()
                || (overflowPendingReinternSections != null && !overflowPendingReinternSections.isEmpty());
    }

    private static boolean fitsPackedPendingReintern(int chunkX, int sectionIndex, int chunkZ) {
        return (chunkX >> 23) == (chunkX >> 31)
                && (chunkZ >> 23) == (chunkZ >> 31)
                && (sectionIndex & ~0xFFFF) == 0;
    }

    private static long packPendingReintern(int chunkX, int sectionIndex, int chunkZ) {
        return ((long) chunkX << 40) | (((long) chunkZ & 0xFFFFFFL) << 16) | (sectionIndex & 0xFFFFL);
    }

    private static int unpackPendingChunkX(long packed) {
        return (int) (packed >> 40);
    }

    private static int unpackPendingChunkZ(long packed) {
        return (int) (packed << 24 >> 40);
    }

    private static int unpackPendingSectionIndex(long packed) {
        return (int) (packed & 0xFFFFL);
    }

    private void processPendingReinterns() {
        if (!hasPendingReinterns()) return;

        long now = System.nanoTime();
        if (earliestPendingMutatedKnown && now - earliestPendingMutatedNanos < SectionPool.STABILITY_DELAY_NANOS)
            return;
        earliestPendingMutatedKnown = false;
        CachedSection oldest = null;
        if (!pendingReinternSections.isEmpty()) {
            var iterator = pendingReinternSections.long2ObjectEntrySet().fastIterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                long packed = entry.getLongKey();
                PendingReinternState state = entry.getValue();
                CachedChunk column = getChunk(unpackPendingChunkX(packed), unpackPendingChunkZ(packed));
                if (column == null) {
                    iterator.remove();
                    continue;
                }

                CachedSection section = column.getSection(unpackPendingSectionIndex(packed));
                if (section == null || section.isShared() || section != state.section()) {
                    iterator.remove();
                    continue;
                }

                if (oldest == null || section.getLastMutatedNanos() < oldest.getLastMutatedNanos()) oldest = section;
            }
        }
        if (overflowPendingReinternSections != null && !overflowPendingReinternSections.isEmpty()) {
            Iterator<Map.Entry<PendingReinternSection, PendingReinternState>> iterator =
                    overflowPendingReinternSections.entrySet().iterator();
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
            if (!pendingReinternSections.isEmpty()) {
                var iterator = pendingReinternSections.long2ObjectEntrySet().fastIterator();
                while (iterator.hasNext()) {
                    var entry = iterator.next();
                    long packed = entry.getLongKey();
                    int chunkX = unpackPendingChunkX(packed);
                    int sectionIndex = unpackPendingSectionIndex(packed);
                    int chunkZ = unpackPendingChunkZ(packed);
                    PendingReinternState state = entry.getValue();
                    CachedSection section = state.section();
                    candidates.add(new PendingReinternCandidate(
                            packed,
                            null,
                            chunkX,
                            sectionIndex,
                            chunkZ,
                            state,
                            getChunk(chunkX, chunkZ),
                            section,
                            section.getLastMutatedNanos()));
                }
            }
            if (overflowPendingReinternSections != null && !overflowPendingReinternSections.isEmpty()) {
                for (Map.Entry<PendingReinternSection, PendingReinternState> entry :
                        overflowPendingReinternSections.entrySet()) {
                    PendingReinternSection key = entry.getKey();
                    PendingReinternState state = entry.getValue();
                    CachedSection section = state.section();
                    candidates.add(new PendingReinternCandidate(
                            0L,
                            key,
                            key.chunkX,
                            key.sectionIndex,
                            key.chunkZ,
                            state,
                            getChunk(key.chunkX, key.chunkZ),
                            section,
                            section.getLastMutatedNanos()));
                }
            }

            candidates.sort(BY_LAST_MUTATED);
            boolean emptyHoldOnlyAir = emptySectionsHoldOnlyAir();
            for (PendingReinternCandidate candidate : candidates) {
                CachedSection section = candidate.section();
                if (!SectionPool.isStableForReintern(section, now)) {
                    break;
                }

                String dimension = dimensionForChunk(candidate.chunkX(), candidate.chunkZ());
                SectionPool pool = SectionPool.forChunk(
                        dimension, candidate.chunkX(), candidate.sectionIndex(), candidate.chunkZ());
                SectionPool.ReinternResult result = pool.tryReinternRetained(
                        section, candidate.state().nextComparisonIndex(), comparisonBudget, emptyHoldOnlyAir);
                if (!result.complete()) {
                    candidate.state().nextComparisonIndex = result.nextComparisonIndex();
                    break;
                }

                CachedSection reinterned = result.section();
                if (reinterned != section) {
                    candidate.column().setSection(candidate.sectionIndex(), reinterned);
                }
                if (candidate.overflowKey() == null) {
                    pendingReinternSections.remove(candidate.packedKey());
                } else {
                    overflowPendingReinternSections.remove(candidate.overflowKey());
                }
            }
        } finally {
            candidates.clear();
        }
    }

    private void queuePendingReintern(int chunkX, int sectionIndex, int chunkZ, CachedSection section) {
        if (earliestPendingMutatedKnown && section.getLastMutatedNanos() - earliestPendingMutatedNanos < 0)
            earliestPendingMutatedNanos = section.getLastMutatedNanos();
        if (!hasPendingReinterns()) {
            lowestPendingSectionIndex = highestPendingSectionIndex = sectionIndex;
        } else if (sectionIndex < lowestPendingSectionIndex) {
            lowestPendingSectionIndex = sectionIndex;
        } else if (sectionIndex > highestPendingSectionIndex) {
            highestPendingSectionIndex = sectionIndex;
        }
        if (fitsPackedPendingReintern(chunkX, sectionIndex, chunkZ)) {
            long key = packPendingReintern(chunkX, sectionIndex, chunkZ);
            var pending = pendingReinternSections.get(key);
            if (pending == null) pendingReinternSections.put(key, new PendingReinternState(section, 0));
            else {
                pending.section = section;
                pending.nextComparisonIndex = 0;
            }
            return;
        }
        if (overflowPendingReinternSections == null) overflowPendingReinternSections = new LinkedHashMap<>();
        var key = new PendingReinternSection(chunkX, sectionIndex, chunkZ);
        var pending = overflowPendingReinternSections.get(key);
        if (pending == null) overflowPendingReinternSections.put(key, new PendingReinternState(section, 0));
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
        if (!pendingReinternSections.isEmpty() && fitsPackedPendingReintern(chunkX, 0, chunkZ)) {
            if (highestPendingSectionIndex - lowestPendingSectionIndex >= pendingReinternSections.size()) {
                var iterator = pendingReinternSections.long2ObjectEntrySet().fastIterator();
                while (iterator.hasNext()) {
                    long packed = iterator.next().getLongKey();
                    if (unpackPendingChunkX(packed) == chunkX && unpackPendingChunkZ(packed) == chunkZ) {
                        iterator.remove();
                    }
                }
            } else {
                int lo = Math.max(0, lowestPendingSectionIndex);
                int hi = Math.min(0xFFFF, highestPendingSectionIndex);
                for (int sectionIndex = lo; sectionIndex <= hi; sectionIndex++) {
                    pendingReinternSections.remove(packPendingReintern(chunkX, sectionIndex, chunkZ));
                }
            }
        }
        if (overflowPendingReinternSections != null && !overflowPendingReinternSections.isEmpty()) {
            overflowPendingReinternSections.keySet().removeIf(key -> key.chunkX == chunkX && key.chunkZ == chunkZ);
        }
    }

    private void removePendingReinternSection(int chunkX, int sectionIndex, int chunkZ) {
        if (fitsPackedPendingReintern(chunkX, sectionIndex, chunkZ)) {
            pendingReinternSections.remove(packPendingReintern(chunkX, sectionIndex, chunkZ));
        } else if (overflowPendingReinternSections != null) {
            overflowPendingReinternSections.remove(new PendingReinternSection(chunkX, sectionIndex, chunkZ));
        }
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
            long packedKey,
            @Nullable PendingReinternSection overflowKey,
            int chunkX,
            int sectionIndex,
            int chunkZ,
            PendingReinternState state,
            CachedChunk column,
            CachedSection section,
            long lastMutatedNanos) {}

    public void removeInvalidPistonLikeStuff(int transactionId) {
        if (transactionId == 0) {
            // End-of-client-tick path: advance time-based state instead of
            // pruning by transaction watermark.
            tickClientWorldState();
        } else {
            // Transaction path: drop entries the client has provably seen.
            pistons.removeSentBefore(transactionId);
            if (!openShulkerBoxes.isEmpty())
                openShulkerBoxes.removeIf(box -> box.isClosing() && box.lastTransactionSent < transactionId);
        }
        pruneOrphanedShulkerBoxes();
    }

    private void tickClientWorldState() {
        tickRecentClientCollisionChanges();
        tickRecentClientFluidChanges();
        pistons.tickClientTickEnd();
        if (!openShulkerBoxes.isEmpty()) openShulkerBoxes.removeIf(ShulkerData::tickIfGuaranteedFinished);
    }

    // Drop shulker boxes whose backing block or entity no longer exists.
    private void pruneOrphanedShulkerBoxes() {
        if (openShulkerBoxes.isEmpty()) return;
        openShulkerBoxes.removeIf(box -> box.blockPos != null
                ? !ClientBlockProperties.isShulkerBox(player.compensatedWorld.getBlockStateIdAt(box.blockPos))
                : !player.compensatedEntities.entityMap.containsValue(box.entity));
    }

    public void clearPistonLikeState() {
        pistons.clear();
        openShulkerBoxes.clear();
        recentClientCollisionChanges.clear();
        recentClientFluidChanges.clear();
        recentClientFluidChangeKinds.clear();
    }

    /**
     * {@code onGround}: Entity#onGround as the packet's start reports it. {@code lastPushes}: the last packet's, or
     * null.
     */
    public PistonPushes tickPlayerInPistonPushingArea(
            SimulationContext context, boolean onGround, PistonPushes lastPushes) {
        // Occurs on player login
        if (player.boundingBox == null) return new PistonPushes(new SimpleCollisionBox(), Collections.emptySet());

        List<CompensatedBlockEntities.ShulkerShove> shulkerBoxShoves = shulkerBoxShoves();
        if (openShulkerBoxes.isEmpty() && pistons.hasNoPushSources() && shulkerBoxShoves.isEmpty()) return noPushes;

        SimpleCollisionBox queryBox = pistons.createPistonQueryBox(context);
        SimpleCollisionBox shoveQuery = pistons.createPistonShoveQueryBox(context, queryBox);
        double shoveMaxX = shoveQuery.maxX, shoveMaxY = shoveQuery.maxY, shoveMaxZ = shoveQuery.maxZ;
        PistonPushes pistonResult = pistons.tickPlayerInPistonPushingArea(
                shoveQuery,
                pistons.reportsAfterBlockEntities() ? context.getToMaxPose() : null,
                pistons.createLaunchedBox(context));
        // The shulker test reads the query grown by every piston shove the pass found.
        if (shoveQuery != queryBox) {
            queryBox.expand(shoveQuery.maxX - shoveMaxX, shoveQuery.maxY - shoveMaxY, shoveQuery.maxZ - shoveMaxZ);
        }
        SimpleCollisionBox shulkerPushes = accumulateShulkerPushes(queryBox);

        SimpleCollisionBox pistonPush = pistonResult.getPistonPush();
        // From 26.3 LocalPlayer#sendPosition reports onGround after Level#tickBlockEntities.
        // Entity#move clears it on every horizontal piston move, even a clipped one. If no other
        // shove can follow and set it, the grounded packet carries the travel alone. In particular,
        // a head retracting above a crawling player cannot take any of its velocity away.
        if (!pistonPush.isEmpty()
                && pistonPush.minY == 0.0D
                && pistonPush.maxY == 0.0D
                && pistons.reportsAfterBlockEntities()
                && context.getVehicle() == null
                && context.isOnGround()
                && shulkerPushes.isEmpty()
                && shulkerBoxShoves.isEmpty()
                && player.checkManager.getSimulationProcessor().isPredictingReportedMove()) {
            pistonPush = new SimpleCollisionBox();
        }
        SimpleCollisionBox combinedPushes = pistonPush.copy().union(shulkerPushes);
        PistonPushes pushes =
                new PistonPushes(combinedPushes, pistonPush, shulkerPushes, pistonResult.getSlimeBlockLaunches());
        if (!shulkerBoxShoves.isEmpty()) shoveByShulkerBoxes(context, onGround, lastPushes, shulkerBoxShoves, pushes);
        return pushes;
    }

    /**
     * ShulkerBoxBlockEntity#moveCollidedEntities calls this packet carries. Before 26.3, LocalPlayer#sendPosition
     * runs before ClientLevel#tickBlockEntities, so the packet carries the last client tick's calls; from 26.3,
     * Minecraft#tick sends the position after them, so it carries the next client tick's calls.
     */
    private List<CompensatedBlockEntities.ShulkerShove> shulkerBoxShoves() {
        if (player.isBedrockMovement()) return List.of();
        boolean next = pistons.reportsAfterBlockEntities(), runsNormally = clientRunsNormally();
        if (!clientBlockEntities.mayShove(next, runsNormally)) return List.of();
        List<CompensatedBlockEntities.ShulkerShove> shoves = new ArrayList<>(1);
        clientBlockEntities.shulkerShoves(next, runsNormally, shoves);
        return shoves;
    }

    /**
     * The shulker box block shoves this packet carries. Before 26.3 they move the player from the packet's start; from
     * 26.3 from its travel's end. PistonMovingBlockEntity#moveCollidedEntities calls of this packet and
     * Shulker#onPeekAmountChange calls of this packet or the last also move the player; without them, each call's
     * result follows from the one before.
     */
    private void shoveByShulkerBoxes(
            SimulationContext context,
            boolean onGround,
            PistonPushes lastPushes,
            List<CompensatedBlockEntities.ShulkerShove> shoves,
            PistonPushes pushes) {
        // PistonShulkerPush replays the last packet's shulker entity moves in this one.
        boolean exact = pushes.getPistonPush().isEmpty()
                && pushes.getShulkerPush().isEmpty()
                && (lastPushes == null || lastPushes.getShulkerPush().isEmpty());
        SimpleCollisionBox envelope = new SimpleCollisionBox();
        if (!pistons.reportsAfterBlockEntities()) {
            ShulkerBoxShoveResult result =
                    shoveByShulkerBoxes(context, shoves, context.getStart(), context.getPose(), onGround, false);
            if (result == null) return;
            envelope.unionX(result.movement().x);
            envelope.unionY(result.movement().y);
            envelope.unionZ(result.movement().z);
            pushes.setShulkerBoxPush(envelope);
            pushes.setShulkerBoxShoveBeforeTravel(true);
            if (exact) pushes.setShulkerBoxShoveResult(result);
            else pushes.getPush().union(envelope);
            return;
        }
        SimpleCollisionBox reach = exact
                ? context.getFromMaximumExtent()
                        .union(context.getToMaximumExtent())
                        .expand(1.0D)
                : shoveReach(context, shoves, pushes, lastPushes);
        List<CompensatedBlockEntities.ShulkerShove> reaching = new ArrayList<>(shoves.size());
        double x = 0.0D, y = 0.0D, z = 0.0D;
        for (CompensatedBlockEntities.ShulkerShove shove : shoves) {
            if (!intersects(reach, shove.area())) continue;
            reaching.add(shove);
            x += shove.x();
            y += shove.y();
            z += shove.z();
            envelope.unionX(x);
            envelope.unionY(y);
            envelope.unionZ(z);
        }
        if (reaching.isEmpty()) return;
        pushes.setShulkerBoxPush(envelope);
        if (exact) pushes.setShulkerBoxShovesAfterTravel(List.copyOf(reaching));
        else pushes.getPush().union(envelope);
    }

    /**
     * Where the local player's box can be when a call of {@code shoves} tests it: the packet's end, before the call's
     * own and every later move of the pass, Entity#move(MoverType.SHULKER_BOX),
     * PistonMovingBlockEntity#moveCollidedEntities and Shulker#onPeekAmountChange (26.3 :256). Entity#collide can stop
     * each of those moves anywhere from zero to its whole movement.
     */
    private static SimpleCollisionBox shoveReach(
            SimulationContext context,
            List<CompensatedBlockEntities.ShulkerShove> shoves,
            PistonPushes pushes,
            PistonPushes lastPushes) {
        double[] low = new double[3];
        double[] high = new double[3];
        for (SimpleCollisionBox push : new SimpleCollisionBox[] {
            pushes.getPistonPush(), pushes.getShulkerPush(), lastPushes == null ? null : lastPushes.getShulkerPush()
        }) {
            if (push == null || push.isEmpty()) continue;
            low[0] = Math.min(low[0], push.minX);
            low[1] = Math.min(low[1], push.minY);
            low[2] = Math.min(low[2], push.minZ);
            high[0] = Math.max(high[0], push.maxX);
            high[1] = Math.max(high[1], push.maxY);
            high[2] = Math.max(high[2], push.maxZ);
        }
        for (CompensatedBlockEntities.ShulkerShove shove : shoves) {
            double[] movement = {shove.x(), shove.y(), shove.z()};
            for (int axis = 0; axis < 3; axis++) {
                low[axis] += Math.min(0.0D, movement[axis]);
                high[axis] += Math.max(0.0D, movement[axis]);
            }
        }
        SimpleCollisionBox end = context.getToMaximumExtent();
        return new SimpleCollisionBox(
                end.minX - high[0],
                end.minY - high[1],
                end.minZ - high[2],
                end.maxX - low[0],
                end.maxY - low[1],
                end.maxZ - low[2]);
    }

    /**
     * ShulkerBoxBlockEntity#moveCollidedEntities for each of {@code shoves} in Level#tickBlockEntities order: the
     * local player's Entity#move(MoverType.SHULKER_BOX) when its box of {@code pose}, from {@code position} after the
     * calls before, intersects the call's area. Each move starts from the Entity#onGround the last left,
     * {@code onGround} first. Null when no call reaches the player. From 26.3 ({@code restitution})
     * Entity#restituteMovementAfterCollisions zeroes the vertical velocity only after a vertical move or a horizontal
     * collision (Entity#move, 26.1 :800-808, 26.3 :820-821).
     */
    public ShulkerBoxShoveResult shoveByShulkerBoxes(
            SimulationContext context,
            List<CompensatedBlockEntities.ShulkerShove> shoves,
            Vec3 position,
            Pose pose,
            boolean onGround,
            boolean restitution) {
        boolean vehicle = context.getVehicle() != null;
        float width = vehicle ? context.getMaxWidth() : pose.width * context.getScale();
        float height = vehicle ? context.getMaxHeight() : pose.height * context.getScale();
        Vec3 start = position;
        boolean reached = false, zeroX = false, zeroY = false, zeroZ = false, horizontalCollision = false;
        Vec3 lastMovement = Vec3.ZERO;
        for (CompensatedBlockEntities.ShulkerShove shove : shoves) {
            SimpleCollisionBox box =
                    GetBoundingBox.getBoundingBoxFromPosAndSize(position.x, position.y, position.z, width, height);
            if (!intersects(box, shove.area())) continue;
            reached = true;
            Vec3 movement = Collisions.collide(player, box, shove.x(), shove.y(), shove.z(), onGround);
            double movementLength = movement.lengthSqr();
            double deltaLength = shove.x() * shove.x() + shove.y() * shove.y() + shove.z() * shove.z();
            if (movementLength > 1.0E-7D || deltaLength - movementLength < 1.0E-7D) position = position.add(movement);
            // Mth#equal
            boolean xCollision = !(Math.abs(movement.x - shove.x()) < 1.0E-5F);
            boolean zCollision = !(Math.abs(movement.z - shove.z()) < 1.0E-5F);
            boolean verticalCollision = shove.y() != movement.y;
            onGround = verticalCollision && shove.y() < 0.0D;
            horizontalCollision = xCollision || zCollision;
            lastMovement = movement;
            zeroX |= xCollision;
            zeroZ |= zCollision;
            if (verticalCollision && (!restitution || shove.y() != 0.0D || xCollision || zCollision)) zeroY = true;
        }
        if (!reached) return null;
        return new ShulkerBoxShoveResult(
                position.subtract(start), zeroX, zeroY, zeroZ, onGround, horizontalCollision, lastMovement);
    }

    private static boolean intersects(SimpleCollisionBox box, SimpleCollisionBox area) {
        return box.minX < area.maxX
                && box.maxX > area.minX
                && box.minY < area.maxY
                && box.maxY > area.minY
                && box.minZ < area.maxZ
                && box.maxZ > area.minZ;
    }

    /**
     * Whether a shulker that ticks after the player may have pushed it to {@code end} in the client tick this packet
     * reports, from 26.3, where Minecraft#tick sends the position after ClientLevel#tickEntities.
     */
    public boolean mayLidPushAfterTravel(SimpleCollisionBox end) {
        if (openShulkerBoxes.isEmpty() || !pistons.reportsAfterBlockEntities() || player.isBedrockMovement())
            return false;
        long self = player.compensatedEntities.clientTickOrder(player.compensatedEntities.getSelf());
        for (ShulkerData data : openShulkerBoxes) {
            if (data.entity instanceof PacketEntityShulker shulker
                    && !ridesUntracked(data)
                    && player.compensatedEntities.clientTickOrder(shulker) > self
                    && shulker.mayPushTo(data.getCollision(), end)) return true;
        }
        return false;
    }

    /**
     * Whether Shulker#onPeekAmountChange of a shulker that ticks after the player may have pushed it from {@code end},
     * the last position it reported: before 26.3 LocalPlayer#sendPosition runs before the later entities' ticks. With
     * {@code down} only a lid that opens downward counts, whose push alone can set Entity#onGround.
     */
    public boolean mayLidHavePushedSinceReport(SimpleCollisionBox end, boolean down) {
        if (openShulkerBoxes.isEmpty() || pistons.reportsAfterBlockEntities() || player.isBedrockMovement())
            return false;
        long self = player.compensatedEntities.clientTickOrder(player.compensatedEntities.getSelf());
        for (ShulkerData data : openShulkerBoxes) {
            if (data.entity instanceof PacketEntityShulker shulker
                    && !ridesUntracked(data)
                    && player.compensatedEntities.clientTickOrder(shulker) > self
                    && (!down || shulker.facing == Direction.UP)
                    && shulker.pushedLastTick(data.getCollision(), end)) return true;
        }
        return false;
    }

    // Expands the query box by every colliding open shulker box lid and
    // accumulates the resulting entity push direction.
    private SimpleCollisionBox accumulateShulkerPushes(SimpleCollisionBox queryBox) {
        SimpleCollisionBox shulkerPushes = new SimpleCollisionBox();
        for (ShulkerData data : openShulkerBoxes) {
            if (!data.canPushEntities() || ridesUntracked(data)) {
                continue;
            }

            Direction pushDirection = data.getFacing(player);
            double push;
            if (data.entity instanceof PacketEntityShulker shulker && PacketEntityShulker.reportsEachStep(player)) {
                push = shulker.push(data.getCollision(), queryBox);
            } else {
                push = queryBox.isCollided(openShulkerCollisionBox(data)) ? 1.0D : 0.0D;
            }
            if (push > 0.0D) {
                double x = pushDirection.getModX() * push;
                double y = pushDirection.getModY() * push;
                double z = pushDirection.getModZ() * push;
                queryBox.expand(Math.abs(x), Math.abs(y), Math.abs(z));
                shulkerPushes.expandToCoordinate(x, y, z);
            }
        }
        return shulkerPushes;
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
        try {
            CachedChunk column =
                    ownerRead ? getChunk(x >> 4, z >> 4) : chunks.get(chunkPositionToLong(x >> 4, z >> 4));

            y -= minHeight;
            if (column == null || y < 0 || (y >> 4) >= column.sectionCount()) return 0;

            CachedSection section = column.getSection(y >> 4);
            if (section != null
                    && section != SectionPool.canonicalAir()
                    && !(section.isEmpty() && emptySectionsHoldOnlyAir()))
                return section.getStateId(CachedChunk.index(x & 0xF, y & 0xF, z & 0xF));
        } catch (Exception ignored) {
        }

        return 0;
    }

    /**
     * Whether a section holding part of the inclusive block range, or of the cells beside it in X and Z, has fluid, as
     * 26.1+ EntityFluidInteraction#hasFluidAndLoaded asks for the fluid interaction box before it scans it, by the
     * counts its chunk packet carried. Where those are the counts of the cells, false proves every cell in the range
     * reads without fluid: cells of unloaded columns and outside the height read as air. While the selection snapshot
     * is read, cells can hold original states their sections no longer do, so nothing is ruled out.
     */
    public boolean mayHaveFluid(int x0, int y0, int z0, int x1, int y1, int z1) {
        if (x0 > x1 || y0 > y1 || z0 > z1) return false;
        if (readingSelectionSnapshot) return true;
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

    /**
     * Whether the client may miss a column around {@code box}, the deflated body: from 26.1
     * EntityFluidInteraction#hasFluidAndLoaded then leaves the body without any fluid. Up to 1.21.11
     * Entity#touchingUnloadedChunk asks ClientLevel#hasChunk, which answers true for every column.
     */
    public boolean mayMissFluidColumn(SimpleCollisionBox box) {
        if (player.isBedrockMovement() || player.getClientVersion().isOlderThan(ClientVersion.V_26_1)) return false;
        int chunkX0 = (CultMath.floor(box.minX) - 1) >> 4, chunkX1 = CultMath.ceil(box.maxX) >> 4;
        int chunkZ0 = (CultMath.floor(box.minZ) - 1) >> 4, chunkZ1 = CultMath.ceil(box.maxZ) >> 4;
        int received = player.lastTransactionReceived.get();
        for (int chunkZ = chunkZ0; chunkZ <= chunkZ1; chunkZ++) {
            for (int chunkX = chunkX0; chunkX <= chunkX1; chunkX++) {
                CachedChunk column = getChunk(chunkX, chunkZ);
                if (column == null || column.getLoadedTransaction() >= received) return true;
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
     * Shows every column the server has not sent as one layer of blocks whose top is {@code level}, with air above and
     * below: the floor of a client standing at that level on terrain it kept from an earlier visit. Shows none at a
     * level {@link #floorWithTop} has no block for. Off outside a prediction that asks for it.
     */
    public void showKeptFloor(double level) {
        int floorY = CultMath.ceil(level) - 1;
        int state = floorWithTop(level);
        if (state == 0 || floorY < minHeight || floorY >= maxHeight) return;
        PalettedSection states = PalettedSection.blocks();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                states.getAndSet(CachedChunk.index(x, floorY & 15, z), state);
            }
        }
        CachedSection[] sections = new CachedSection[getHeight() >> 4];
        sections[(floorY - minHeight) >> 4] = CachedSection.received(states, 16 * 16, 0);
        keptFloor = new CachedChunk(sections, 0);
        chunksChanged();
    }

    /**
     * A block whose collision box covers its whole column and ends at {@code level}, or air when vanilla has none:
     * stone at a whole level, snow layers at an eighth, a carpet or farmland a sixteenth above or below a whole level.
     */
    public static int floorWithTop(double level) {
        double sixteenths = (level - Math.floor(level)) * 16.0D;
        if (sixteenths == 0.0D) return BlockIds.STONE.defaultState();
        if (sixteenths == 1.0D) return CARPET;
        if (sixteenths == 15.0D) return BlockIds.FARMLAND.defaultState();
        if (sixteenths % 2.0D != 0.0D) return 0;
        return BlockProps.LAYERS.with(BlockIds.SNOW.defaultState(), (int) (sixteenths / 2.0D) + 1);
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

    /**
     * {minX, maxX, minZ, maxZ} over the stored columns, with minX above maxX when none is stored. {@link #getChunk} is
     * null for every column outside them.
     */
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

    /** Whether the client has applied the column at the chunk position and no load or unload of it is in flight. */
    public boolean isColumnProven(int chunkX, int chunkZ) {
        CachedChunk column = getChunk(chunkX, chunkZ);
        return column != null
                && column.getTransaction() < player.lastTransactionReceived.get()
                && !serverBlockView.isUnknown(chunkX, chunkZ);
    }

    public boolean isChunkLoaded(int chunkX, int chunkZ) {
        if (keptFloor != null || inFlightView && !inFlight.isEmpty()) return getChunk(chunkX, chunkZ) != null;
        long chunkPosition = chunkPositionToLong(chunkX, chunkZ);
        if (handledInFlight && !inFlight.isEmpty()) {
            InFlightColumn sent = inFlightOver(chunkPosition, chunks.get(chunkPosition));
            if (sent != null && sent.handled()) return true;
        }
        int slot = (chunkX & 1) | ((chunkZ & 1) << 1);
        if ((chunkCacheValidMask & (1 << slot)) != 0
                && chunkCachePositions[slot] == chunkPosition
                && chunkCache[slot] != null) return true;
        return chunks.containsKey(chunkPosition);
    }

    /** isChunkLoaded for readers that may run off the connection owner: it never reads the last column. */
    public boolean peekChunkLoaded(int chunkX, int chunkZ) {
        return chunks.containsKey(chunkPositionToLong(chunkX, chunkZ));
    }

    public void putChunk(int chunkX, int chunkZ, CachedChunk chunk) {
        chunks.put(chunkPositionToLong(chunkX, chunkZ), chunk);
        chunksChanged();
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

    public long chunkEpoch() {
        return chunkEpoch;
    }

    public ac.cult.blocksim.engine.BlockEntityData getClientBlockEntityData(BlockPos pos) {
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

    public void applyPredictedBlockEntityData(BlockPos pos, ac.cult.blocksim.engine.BlockEntityData data) {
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

    /** The latest {@link #clientGameTime} of a client that may have handled a set_time before its proof. */
    public long latestClientGameTime() {
        long latest = clientGameTime + clientTimeLead;
        return arrivingTime == null ? latest : Math.max(latest, arrivingTime.gameTime() + arrivingTimeTicks);
    }

    /** The earliest {@link #clientGameTime} of a client that may have handled a set_time before its proof. */
    public long earliestClientGameTime() {
        return arrivingTime == null ? clientGameTime : Math.min(clientGameTime, arrivingTime.gameTime());
    }

    /** The client answered the last ping before {@code packet}, so it may handle the packet from here on. */
    public void onClientTimeMayArrive(TimeUpdate packet) {
        arrivingTime = packet;
        arrivingTimeTicks = 0;
    }

    /** ClientPacketListener.handleSetTime updates clocks before invalidating attributes. */
    public void applyClientTime(TimeUpdate packet) {
        clientTimeLead = arrivingTime == packet ? arrivingTimeTicks : 0;
        if (arrivingTime == packet) arrivingTime = null;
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
        clientTimeLead = 0;
        arrivingTime = null;
        clientPeaceful = false;
        clientRainLevel = 0.0F;
    }

    public void applyClientRecipeInputs(ac.cult.cultac.network.packet.WorldPackets.RecipeInputs packet) {
        clientRecipeInputs = packet.itemSets();
    }

    public void applyClientFeatures(ac.cult.cultac.network.packet.WorldPackets.EnabledFeatures packet) {
        clientEnabledFeatures = packet.features();
    }

    public void applyClientDifficulty(ac.cult.cultac.network.packet.WorldPackets.Difficulty packet) {
        clientPeaceful = packet.peaceful();
    }

    public boolean clientCanSpawn(ac.cult.blocksim.entity.EntityTypes.Type type) {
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

    public ac.cult.blocksim.environment.BooleanEnvironment.Values clientEnvironmentAt(BlockPos pos) {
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
        var names = player.user.getCultConnection().require(ac.cult.cultac.protocol.data.RegistryNames.class);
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
        var quart = ac.cult.blocksim.engine.BiomeLookup.quartAt(clientBiomeZoomSeed, pos.getX(), pos.getY(), pos.getZ());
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

    public void applyClientBlockEntityData(
            String dimension, ac.cult.cultac.network.packet.WorldPackets.BlockEntityUpdate packet) {
        int x = packet.position().getX() >> 4, z = packet.position().getZ() >> 4;
        if (isChunkLoaded(x, z) && dimension.equals(visibleDimension) && dimension.equals(dimensionForChunk(x, z))) {
            pistons.receiveBlockEntityData(packet);
            clientBlockEntities.receive(packet, getBlockStateIdAt(packet.position()));
        }
    }

    public void applyClientBlockEvent(
            String dimension, ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockEvent packet) {
        var pos = new BlockPos(
                packet.position().x(), packet.position().y(), packet.position().z());
        if (!isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)
                || !dimension.equals(visibleDimension)
                || !dimension.equals(dimensionForChunk(pos.getX() >> 4, pos.getZ() >> 4))) return;
        int state = getBlockStateIdAt(pos);
        // Preserve the current-block check using the generated model block IDs.
        if (ac.cult.blocksim.data.DataTables.defaults().registry().blockIndex(state) == packet.blockId())
            clientBlockEntities.blockEvent(pos, state, packet.action(), packet.parameter());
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
            CachedChunk previous = chunks.get(chunkPosition);
            String previousDimension = chunkDimensions.get(chunkPosition);
            if (previous != null && dimension.equals(previousDimension) && previous.getTransaction() > transaction) {
                return;
            }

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
            chunk.shareArrays(dimension, chunkX, chunkZ);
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
                geysers.replaceChunk(chunkX, chunkZ, geyserTickers);
                pistons.forgetChunk(chunkX, chunkZ);
                clientBlockEntities.forgetChunk(chunkX, chunkZ);
                forgetClientWrites(chunkX, chunkZ);
                clientOnly.forgetChunk(chunkX, chunkZ);
                for (var entity : chunk.blockEntities) applyClientBlockEntityData(dimension, entity);
                player.checkManager.getSimulationProcessor().handleColumnLanded(chunkX, chunkZ, lastBeforeSend);
            }
            chunk.blockEntities = List.of();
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

    public void mergeIntoCache(CachedChunk existingColumn, CachedSection[] toMerge, int chunkX, int chunkZ) {
        mergeIntoCache(existingColumn, toMerge, visibleDimension, player.lastTransactionSent.get(), chunkX, chunkZ);
    }

    public void mergeIntoCache(
            CachedChunk existingColumn,
            CachedSection[] toMerge,
            String dimension,
            int transaction,
            int chunkX,
            int chunkZ) {
        long chunkPosition = chunkPositionToLong(chunkX, chunkZ);
        String previousDimension = chunkDimensions.get(chunkPosition);
        if (dimension.equals(previousDimension) && existingColumn.getTransaction() > transaction) {
            return;
        }

        chunkDimensions.putIfAbsent(chunkPosition, dimension);
        internChunkSections(toMerge, dimension, chunkX, chunkZ);
        removePendingReinternSections(toMerge, chunkX, chunkZ);
        releaseMergedChunkSections(existingColumn, toMerge, dimension, chunkX, chunkZ);
        existingColumn.mergeSections(toMerge);
        preservePendingPredictions(existingColumn, chunkX, chunkZ);
        if (terrainListener != null) terrainListener.columnLoaded(chunkX, chunkZ);
    }

    private void removePendingReinternSections(CachedSection[] sections, int chunkX, int chunkZ) {
        for (int sectionIndex = 0; sectionIndex < sections.length; sectionIndex++) {
            if (sections[sectionIndex] != null) {
                removePendingReinternSection(chunkX, sectionIndex, chunkZ);
            }
        }
    }

    private void internChunkSections(CachedChunk chunk, String dimension, int chunkX, int chunkZ) {
        internChunkSections(chunk.ownSections(), dimension, chunkX, chunkZ);
    }

    private SectionPool[] internPoolScratch;

    private void internChunkSections(CachedSection[] sections, String dimension, int chunkX, int chunkZ) {
        boolean emptyHoldOnlyAir = emptySectionsHoldOnlyAir();
        SectionPool[] pools = SectionPool.forSections(dimension, chunkX, chunkZ, sections, internPoolScratch);
        internPoolScratch = pools;
        try {
            for (int sectionIndex = 0; sectionIndex < sections.length; sectionIndex++) {
                CachedSection section = sections[sectionIndex];
                if (section != null) {
                    sections[sectionIndex] = pools[sectionIndex].internRetained(section, emptyHoldOnlyAir);
                }
            }
        } finally {
            Arrays.fill(pools, 0, sections.length, null);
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

    private void releaseMergedChunkSections(
            CachedChunk existingColumn, CachedSection[] toMerge, String dimension, int chunkX, int chunkZ) {
        for (int sectionIndex = 0;
                sectionIndex < Math.min(existingColumn.sectionCount(), toMerge.length);
                sectionIndex++) {
            if (toMerge[sectionIndex] != null) {
                CachedSection previous = existingColumn.getSection(sectionIndex);
                if (previous != null) {
                    SectionPool.releaseSectionReference(dimension, chunkX, sectionIndex, chunkZ, previous);
                }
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

    public double getLavaFluidLevelAt(ac.cult.cultac.protocol.value.BlockPos pos) {
        return getLavaFluidLevelAt(pos.getX(), pos.getY(), pos.getZ());
    }

    public double getLavaFluidLevelAt(int x, int y, int z) {
        var fluidState = ClientFluidQueries.modelFluid(getBlockStateIdAt(x, y, z));
        if (!FluidTags.LAVA.test(fluidState)) return 0;
        if (FluidTags.LAVA.test(ClientFluidQueries.modelFluid(getBlockStateIdAt(x, y + 1, z)))) return 1;
        return fluidState.amount() / 9f;
    }

    public double getWaterFluidLevelAt(ac.cult.cultac.protocol.value.BlockPos position) {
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

            CachedChunk removed = chunks.remove(chunkPosition);
            chunksChanged();
            chunkDimensions.remove(chunkPosition);
            removePendingReinternSections(chunkX, chunkZ);
            if (removed != null) {
                releaseChunkSections(removed, dimension, chunkX, chunkZ);
                sectionPoolLeases.release(dimension, chunkX, chunkZ, removed.sectionCount());
            } else {
                sectionPoolLeases.release(dimension, chunkX, chunkZ);
            }
            if (dimension.equals(visibleDimension)) {
                geysers.removeChunk(chunkX, chunkZ);
                pistons.forgetChunk(chunkX, chunkZ);
                clientBlockEntities.forgetChunk(chunkX, chunkZ);
                forgetClientWrites(chunkX, chunkZ);
                clientOnly.forgetChunk(chunkX, chunkZ);
            }
            if (removed != null && terrainListener != null) terrainListener.columnUnloaded(chunkX, chunkZ);
        });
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

    public void setLastClientboundDimension(String dimension, ac.cult.blocksim.environment.DimensionData type) {
        int minY = type.minY();
        var held = clientHeights(type);
        lastClientboundDimension =
                new ClientboundDimensionData(dimension, minY, minY + type.height(), held.min(), held.max());
        clientboundUnresolved = false;
    }

    /** The heights of a level of {@code type} at which the client holds blocks; empty when none. */
    private ClientWorldView.Heights clientHeights(ac.cult.blocksim.environment.DimensionData type) {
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

    public void setDimension(String dimension, ac.cult.blocksim.environment.DimensionData.Binding binding) {
        var type = binding.dimension();
        if (!visibleDimension.equals(dimension)) {
            serverDripleaves.clear();
            clientBlockEntities.clear();
            clientGameTime = 0;
            clientTimeLead = 0;
            arrivingTime = null;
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

    public ac.cult.blocksim.environment.DimensionData getVisibleDimensionType() {
        return visibleDimensionType;
    }

    public boolean hasFastLava() {
        return fastLava;
    }

    public void setChunkCacheCenter(int x, int z) {
        cacheCenterX = x;
        cacheCenterZ = z;
    }

    private static int storageRadius(int viewDistance) {
        return Math.max(2, viewDistance) + 3;
    }

    public boolean setChunkCacheRadius(int viewDistance) {
        int radius = storageRadius(viewDistance);
        if (radius == cacheRadius) return false;
        cacheRadius = radius;
        return true;
    }

    /**
     * ClientChunkCache#updateViewRadius copies only columns inside the new square around the center at
     * this packet. Earlier column writes land before this task, later writes (even on the same proof)
     * must survive. A center packet alone changes no storage.
     */
    public void resizeChunkCacheLater(int transaction) {
        int x = cacheCenterX;
        int z = cacheCenterZ;
        int radius = cacheRadius;
        int queuedLevel = level;
        String dimension = lastClientboundDimension.dimension();
        player.latencyUtils.addRealTimeTask(transaction, () -> {
            if (queuedLevel != level) return;
            clearColumns(dimension, position -> Math.abs(chunkXFromPosition(position) - x) > radius
                    || Math.abs(chunkZFromPosition(position) - z) > radius);
        });
    }

    public void clearChunksForDimension(String dimension) {
        if (inFlight.values().removeIf(sent -> sent.dimension().equals(dimension))) chunksChanged();
        clearColumns(dimension, position -> true);
    }

    private void clearColumns(String dimension, LongPredicate remove) {
        var iterator = Long2ObjectMaps.fastIterator(chunks);
        while (iterator.hasNext()) {
            var entry = iterator.next();
            long chunkPosition = entry.getLongKey();
            String chunkDimension = chunkDimensions.get(chunkPosition);
            if (!dimension.equals(chunkDimension) || !remove.test(chunkPosition)) {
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
        TerrainListener listener = terrainListener;
        long[] cleared = listener == null ? null : new long[chunks.size()];
        int count = 0;
        for (Map.Entry<Long, CachedChunk> entry : chunks.entrySet()) {
            long chunkPosition = entry.getKey();
            if (cleared != null) cleared[count++] = chunkPosition;
            String dimension = chunkDimensions.getOrDefault(chunkPosition, visibleDimension);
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
        if (overflowPendingReinternSections != null) overflowPendingReinternSections.clear();
        geysers.clear();
        clientBlockEntities.clear();
        bedrockClientWrites.clear();
        serverDripleaves.clear();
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
        return state >= 0
                        && state
                                < ac.cult.blocksim.data.DataTables.defaults()
                                        .registry()
                                        .stateCount()
                ? state
                : 0;
    }
}
