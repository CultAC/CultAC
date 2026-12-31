package ac.cult.cultac.network.packet;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.blocksim.engine.ClientClocks;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPacket;
import ac.cult.cultac.protocol.value.BlockPos;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.IntUnaryOperator;
import java.util.function.LongSupplier;
import org.jetbrains.annotations.ApiStatus;

/** Consumed world data; block states use the bundled model's numeric IDs. */
public final class WorldPackets {
    private WorldPackets() {}

    public record BlockUpdate(BlockPos position, int state) implements ClientboundPacket {
        private static final int STATE_COUNT = DataTables.defaults().registry().stateCount();

        public BlockUpdate {
            position = position.immutable();
            // Section updates use nullable IdMap.byId; Block.getId(null) is air.
            // Single-block decoding retains its separate byIdOrThrow contract.
            state = normalizeState(state);
        }

        static int normalizeState(int state) {
            return state < 0 || state >= STATE_COUNT ? 0 : state;
        }

        static boolean hasCompactStateIds() {
            return STATE_COUNT <= (1 << 20);
        }
    }

    public record SectionBlocksUpdate(List<BlockUpdate> updates) implements ClientboundPacket {
        public SectionBlocksUpdate {
            updates = updates instanceof PackedSectionUpdates ? updates : List.copyOf(updates);
        }

        /** ClientboundSectionBlocksUpdatePacket retains local coordinates and states until application. */
        public static SectionBlocksUpdate readSection(
                long section, int count, LongSupplier input, IntUnaryOperator states) {
            return new SectionBlocksUpdate(PackedSectionUpdates.read(section, count, input, states));
        }

        public int size() {
            return updates.size();
        }

        public int x(int index) {
            return updates instanceof PackedSectionUpdates packed
                    ? packed.x(index)
                    : updates.get(index).position().getX();
        }

        public int y(int index) {
            return updates instanceof PackedSectionUpdates packed
                    ? packed.y(index)
                    : updates.get(index).position().getY();
        }

        public int z(int index) {
            return updates instanceof PackedSectionUpdates packed
                    ? packed.z(index)
                    : updates.get(index).position().getZ();
        }

        public int state(int index) {
            return updates instanceof PackedSectionUpdates packed
                    ? packed.state(index)
                    : updates.get(index).state();
        }

        public void runUpdates(BlockUpdateConsumer consumer) {
            Objects.requireNonNull(consumer);
            if (updates instanceof PackedSectionUpdates packed) packed.runUpdates(consumer);
            else
                for (var update : updates)
                    consumer.accept(
                            update.position().getX(),
                            update.position().getY(),
                            update.position().getZ(),
                            update.state());
        }
    }

    @FunctionalInterface
    public interface BlockUpdateConsumer {
        void accept(int x, int y, int z, int state);
    }

    public record TimeUpdate(long gameTime, Map<String, ClientClocks.State> clocks) implements ClientboundPacket {
        public TimeUpdate {
            clocks = Map.copyOf(clocks);
        }
    }

    public record EnabledFeatures(Set<String> features) implements ClientboundPacket {
        public EnabledFeatures {
            features = Set.copyOf(features);
        }
    }

    /** Only peaceful difficulty affects the action contract; the lock is a settings/UI field. */
    public record Difficulty(boolean peaceful) implements ClientboundPacket {}

    /** Only recipe input membership affects client block interactions. */
    public record RecipeInputs(Map<String, Set<String>> itemSets) implements ClientboundPacket {
        public RecipeInputs {
            var copy = new HashMap<String, Set<String>>();
            itemSets.forEach((key, items) -> copy.put(key, Set.copyOf(items)));
            itemSets = Map.copyOf(copy);
        }
    }

    public record BiomeChunk(int x, int z, ByteBuffer sections, List<SectionSnapshot> decodedSections) {
        public BiomeChunk(int x, int z, ByteBuffer sections) {
            this(x, z, sections, null);
        }

        public BiomeChunk {
            sections = sections == null ? null : sections.asReadOnlyBuffer();
            decodedSections = decodedSections == null ? null : List.copyOf(decodedSections);
            if ((sections == null) == (decodedSections == null))
                throw new IllegalArgumentException("One section representation required");
        }

        @Override
        public ByteBuffer sections() {
            return sections == null ? SectionSnapshot.encode(decodedSections) : sections.asReadOnlyBuffer();
        }
    }

    public record ChunkBiomes(List<BiomeChunk> chunks) implements ClientboundPacket {
        public ChunkBiomes {
            chunks = List.copyOf(chunks);
        }
    }

    /** Owned client-visible block entity data, decoded at the platform boundary. */
    public record BlockEntityUpdate(BlockPos position, String type, NbtValue.Compound tag)
            implements ClientboundPacket {
        public BlockEntityUpdate {
            position = position.immutable();
            Objects.requireNonNull(type);
        }
    }

    /**
     * The sections arrive as an owned byte array or decoded: a translated chunk carries {@link #decodedSections()} and
     * no section bytes, and so does a native chunk whose sections the encoder decodes for an attached player in a
     * resolved dimension; a native column that does not decode keeps its bytes. Read-only views never retain the frame,
     * and each caller gets its own index. The consumer supplies its existing dimension's section count.
     *
     * @param motionBlocking the MOTION_BLOCKING heightmap words, or null; this constructor takes the array and its caller
     *     must not write it afterwards; the shorter constructors copy theirs
     * @param decodedSections the decoded sections, or null when the chunk carries section bytes; the world reader takes
     *     the block storage of natively decoded sections, see {@link SectionSnapshot#takeBlocks}
     */
    public record Chunk(
            int x,
            int z,
            ByteBuffer sections,
            List<BlockPos> tickerCandidates,
            List<BlockEntityUpdate> blockEntities,
            long[] motionBlocking,
            List<SectionSnapshot> decodedSections)
            implements ClientboundPacket {
        public Chunk(
                int x,
                int z,
                ByteBuffer sections,
                List<BlockPos> tickerCandidates,
                List<BlockEntityUpdate> blockEntities,
                long[] motionBlocking) {
            this(
                    x,
                    z,
                    sections,
                    tickerCandidates,
                    blockEntities,
                    motionBlocking == null ? null : motionBlocking.clone(),
                    null);
        }

        public Chunk(int x, int z, ByteBuffer sections, List<BlockPos> tickerCandidates) {
            this(x, z, sections, tickerCandidates, List.of(), null);
        }

        public Chunk {
            sections = sections == null ? null : sections.asReadOnlyBuffer();
            decodedSections = decodedSections == null ? null : List.copyOf(decodedSections);
            if ((sections == null) == (decodedSections == null))
                throw new IllegalArgumentException("One section representation required");
            tickerCandidates = List.copyOf(tickerCandidates);
            blockEntities = List.copyOf(blockEntities);
        }

        /**
         * The section bytes; for a decoded chunk an encoding of {@link #decodedSections()} made on each call, which is
         * not the wire bytes and shows the world reader's later writes to the storage it took. Call it on the event loop
         * during the event, and copy the bytes before keeping them.
         */
        @Override
        public ByteBuffer sections() {
            return sections == null ? SectionSnapshot.encode(decodedSections) : sections.asReadOnlyBuffer();
        }

        @Override
        public long[] motionBlocking() {
            return motionBlocking == null ? null : motionBlocking.clone();
        }

        /** {@link #motionBlocking()}'s values in this record's own array, which no caller may write. */
        @ApiStatus.Internal
        public long[] motionBlockingValues() {
            return motionBlocking;
        }
    }
}
