package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.worldreader.PacketWorldReaderTwentySix;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.SectionSnapshot;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.latency.SectionPool;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client falls into a sea whose chunk section the pool already holds from a 26.x connection, received with
 * a fluid count of 0. Entity#updateFluidHeightAndDoFluidPushing scans every cell's FluidState and reads no section
 * fluid count, so the client is in water once its box reaches the water cells and LivingEntity#travel applies water
 * drag, vertical speed times 0.8F less gravity / 16. A 26.3 client in the same sea reads the received counts through
 * EntityFluidInteraction#hasFluidAndLoaded. Vertical values come from a capture, moved into the fixture's loaded
 * chunks with no horizontal input.
 */
class OlderClientPooledWaterTest {
    private static final String BIOME = "minecraft:worldgen/biome";
    private static final int STATES = DataTables.defaults().registry().stateCount();
    private static final int BIOMES = ModelRegistryNamesState.defaults().size(BIOME);
    private static final AtomicInteger LEVELS = new AtomicInteger();
    private static final int AIR = BlockIds.AIR.defaultState();
    private static final int STONE = BlockIds.STONE.defaultState();
    private static final int WATER = BlockIds.WATER.defaultState();
    /** The column holds stone below y 56, still water to y 62 and air above. */
    private static final int SEA_FLOOR = 56, SEA_TOP = 63;
    /** The sea column's chunk coordinates, clear of the fixture's floor. */
    private static final int SEA_CHUNK = 1;
    /** The X and Z offset of a column centre in the sea chunk. */
    private static final double CENTER = 8.5;

    /** The capture's start, its first move into the water cells and the water tick after it. */
    private static final double START_Y = 62.305438451751215;

    private static final double FIRST_MOVE = -0.6517088341626192;
    private static final double WATER_MOVE = -0.526367075099067;
    /** The air prediction for the second move, (FIRST_MOVE - 0.08) * 0.98F. */
    private static final double AIR_MOVE = -0.7170746714356028;

    @Test
    void anOlderClientFallsIntoPooledWaterWithWaterDrag() throws Exception {
        try (var f = JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            int fluids = loadSeaAfterAModelConnection(f, 0);
            fall(f, CENTER, WATER_MOVE, true);
            assertEquals(7 * 256, fluids, "the older section's fluid count is its contents'");
        }
    }

    @Test
    void anOlderClientFallsIntoPooledWaterWhoseReceivedCountExceedsItsContents() throws Exception {
        try (var f = JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            assertEquals(7 * 256, loadSeaAfterAModelConnection(f, 4096));
            fall(f, CENTER, WATER_MOVE, true);
        }
    }

    @Test
    void anOlderClientFallingThroughPooledWaterAtAirSpeedIsRejected() throws Exception {
        try (var f = JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            loadSeaAfterAModelConnection(f, 0);
            fall(f, CENTER, AIR_MOVE, false);
        }
    }

    @Test
    void anOlderClientFallsIntoUnpooledWaterWithWaterDrag() throws Exception {
        try (var f = JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            String level = level(f);
            var chunk = chunk(f, level, ProtocolVersion.V1_21_11, 0);
            assertEquals(-1, chunk.decodedSections().get(seaSection(f)).knownFluidCount(), "nothing pooled");
            apply(f, chunk);
            fall(f, CENTER, WATER_MOVE, true);
        }
    }

    /** A 26.x connection's read of the same section keeps the count its wire carried. */
    @Test
    void aModelReadKeepsTheReceivedCountBesideAnOlderOne() throws Exception {
        try (var f = JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            loadSeaAfterAModelConnection(f, 0);
            String level = f.player.compensatedWorld.getLastClientboundDimension().dimension();
            var model = chunk(f, level, ProtocolVersion.V26_3, 0);
            assertEquals(0, model.decodedSections().get(seaSection(f)).knownFluidCount());
        }
    }

    /** A bucket pickup and place and a server update in the pooled sea keep its cells reading as fluid. */
    @Test
    void anOlderClientSwimsAfterBlockChangesInThePooledSea() throws Exception {
        try (var f = JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            loadSeaAfterAModelConnection(f, 0);
            int base = SEA_CHUNK * 16;
            var world = f.player.compensatedWorld;
            world.updateBlock(new BlockPos(base + 2, 62, base + 2), AIR);
            world.updateBlock(new BlockPos(base + 2, 62, base + 2), WATER);
            world.updateBlock(new BlockPos(base + 3, 60, base + 3), STONE);
            settle(f);
            assertTrue(world.getChunk(SEA_CHUNK, SEA_CHUNK).getSection(seaSection(f)).hasFluid());
            fall(f, CENTER, WATER_MOVE, true);
        }
    }

    /**
     * A 26.3 client trusts the section count LevelChunkSection#read keeps, and EntityFluidInteraction#hasFluidAndLoaded
     * finds no fluid in the sections around its box, so it falls through the water cells at air speed.
     */
    @Test
    void aModelClientFallsThroughWaterItsReceivedCountLeavesOut() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            loadModelSea(f);
            airFall(f, CENTER);
        }
    }

    /** As above, but swimming there does not match the client. */
    @Test
    void aModelClientSwimmingWhereItsReceivedCountLeavesOutWaterIsRejected() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            loadModelSea(f);
            double x = SEA_CHUNK * 16 + CENTER, z = SEA_CHUNK * 16 + 8.5;
            f.player.xRot = 0;
            f.player.yRot = 0;
            f.place(new Vec3(x, START_Y, z), new Vec3(0, FIRST_MOVE, 0));
            double y = START_Y + FIRST_MOVE;
            assertTrue(exact(f.tick(new Vec3(x, y, z), false)));
            PredictionResult second = f.tick(new Vec3(x, y + WATER_MOVE, z), false);
            assertFalse(exact(second), "water speed with no counted fluid: " + describe(second));
        }
    }

    /**
     * EntityFluidInteraction#hasFluidAndLoaded reads the sections one cell past the box in X and Z: water counted in the
     * neighbouring column's section lets the 26.3 client scan its own cells, and its eye in them.
     */
    @Test
    void aModelClientSwimsWhereTheNeighbouringColumnCountsFluid() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            loadModelSea(f);
            countWaterBesideTheSea(f);
            var under = fall(f, 0.5, WATER_MOVE, true);
            assertTrue(under.getSimulationContext().getWorldData().isEyeInWater(), "eye in water");
        }
    }

    /** The eye's column alone reaches no counted section; the body's box beside it does. */
    @Test
    void aModelClientsEyeIsReadBehindTheGateOnItsWholeBody() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            loadModelSea(f);
            countWaterBesideTheSea(f);
            var under = fall(f, 1.05, WATER_MOVE, true);
            assertTrue(under.getSimulationContext().getWorldData().isEyeInWater(), "eye in water");
        }
    }

    /** Two cells from the neighbouring column, its counted section is out of the client's reach. */
    @Test
    void aModelClientTwoCellsFromTheCountedColumnFallsAtAirSpeed() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            loadModelSea(f);
            countWaterBesideTheSea(f);
            airFall(f, 2.5);
        }
    }

    /** A 26.3 section counts block changes from its received count, as LevelChunkSection#setBlockState does. */
    @Test
    void aModelClientCountsBlockChangesFromItsReceivedCount() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            loadModelSea(f);
            int base = SEA_CHUNK * 16;
            var world = f.player.compensatedWorld;
            world.updateBlock(new BlockPos(base + 2, 62, base + 2), AIR);
            settle(f);
            assertFalse(world.getChunk(SEA_CHUNK, SEA_CHUNK).getSection(seaSection(f)).hasFluid());
            world.updateBlock(new BlockPos(base + 2, 62, base + 2), WATER);
            world.updateBlock(new BlockPos(base + 3, 63, base + 3), WATER);
            settle(f);
            assertTrue(world.getChunk(SEA_CHUNK, SEA_CHUNK).getSection(seaSection(f)).hasFluid());
            fall(f, CENTER, WATER_MOVE, true);
        }
    }

    /** The 26.3 sea column, its sea section received with a fluid count of 0. */
    private static void loadModelSea(JavaTickFixture f) {
        String level = level(f);
        apply(f, chunk(f, level, ProtocolVersion.V26_3, 0));
        assertFalse(f.player.compensatedWorld.getChunk(SEA_CHUNK, SEA_CHUNK).getSection(seaSection(f)).hasFluid());
    }

    /** One water cell far from the sea's edge in the section of the column west of it, which counts it. */
    private static void countWaterBesideTheSea(JavaTickFixture f) {
        f.player.compensatedWorld.updateBlock(new BlockPos(SEA_CHUNK * 16 - 14, 60, SEA_CHUNK * 16 + 8), WATER);
        settle(f);
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /** Three ticks at air speed: gravity then 0.98F drag. */
    private static void airFall(JavaTickFixture f, double offsetX) {
        double x = SEA_CHUNK * 16 + offsetX, z = SEA_CHUNK * 16 + 8.5;
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.place(new Vec3(x, START_Y, z), new Vec3(0, FIRST_MOVE, 0));
        double y = START_Y + FIRST_MOVE;
        PredictionResult first = f.tick(new Vec3(x, y, z), false);
        assertTrue(exact(first), "first move: " + describe(first));
        double move = AIR_MOVE;
        for (int tick = 0; tick < 2; tick++) {
            y += move;
            PredictionResult result = f.tick(new Vec3(x, y, z), false);
            assertTrue(exact(result), "air move " + tick + ": " + describe(result));
            assertEquals(DesyncStatus.FALSE, result.getSimulationContext().getWorldData().getInWater());
            move = (move - 0.08) * 0.98F;
        }
    }

    /**
     * The 26.x read of the sea column with {@code modelFluids} as the sea section's count, applied to the world so the
     * pool holds it, then the 1.21.11 read of the same column applied over it; the 1.21.11 sea section's fluid count.
     */
    private static int loadSeaAfterAModelConnection(JavaTickFixture f, int modelFluids) {
        String level = level(f);
        apply(f, chunk(f, level, ProtocolVersion.V26_3, modelFluids));
        var sea = f.player.compensatedWorld.getChunk(SEA_CHUNK, SEA_CHUNK).getSection(seaSection(f));
        assertEquals(modelFluids > 0, sea.hasFluid(), "the 26.x section keeps the server's count");
        var older = chunk(f, level, ProtocolVersion.V1_21_11, 0);
        int fluids = older.decodedSections().get(seaSection(f)).knownFluidCount();
        apply(f, older);
        return fluids;
    }

    /**
     * Two ticks into the sea at {@code offsetX} in the sea chunk and one under it; the second moves {@code secondMove}.
     * The tick under water, or the second tick when it is not {@code water}.
     */
    private static PredictionResult fall(JavaTickFixture f, double offsetX, double secondMove, boolean water) {
        f.player.xRot = 0;
        f.player.yRot = 0;
        double x = SEA_CHUNK * 16 + offsetX, z = SEA_CHUNK * 16 + CENTER;
        f.place(new Vec3(x, START_Y, z), new Vec3(0, FIRST_MOVE, 0));
        double y = START_Y + FIRST_MOVE;
        PredictionResult first = f.tick(new Vec3(x, y, z), false);
        assertTrue(exact(first), "first move: " + describe(first));
        y += secondMove;
        PredictionResult second = f.tick(new Vec3(x, y, z), false);
        if (!water) {
            assertFalse(exact(second), "air speed in water: " + describe(second));
            return second;
        }
        assertTrue(exact(second), "water move: " + describe(second));
        assertEquals(DesyncStatus.TRUE, first.getSimulationContext().getWorldData().getInWater(), "first move");
        assertEquals(DesyncStatus.TRUE, second.getSimulationContext().getWorldData().getInWater(), "second move");
        double third = secondMove * 0.8F - 0.08 / 16;
        PredictionResult under = f.tick(new Vec3(x, y + third, z), false);
        assertTrue(exact(under), "move under water: " + describe(under));
        return under;
    }

    /** The index of the section that holds y 48 to 63, the water and the air row over it. */
    private static int seaSection(JavaTickFixture f) {
        return (SEA_TOP - f.player.compensatedWorld.getLastClientboundDimension().minHeight()) >> 4;
    }

    private static String level(JavaTickFixture f) {
        String level = "test:pooled-water-" + LEVELS.incrementAndGet();
        var world = f.player.compensatedWorld;
        var overworld = f.player.getWorldRegistries().dimension("minecraft:overworld");
        world.setLastClientboundDimension(level, overworld.dimension());
        world.setDimension(level, overworld);
        return level;
    }

    /** The sea column as {@code version}'s wire frames it, decoded against the pools of {@code level}. */
    private static WorldPackets.Chunk chunk(JavaTickFixture f, String level, ProtocolVersion version, int seaFluids) {
        int count = f.player.compensatedWorld.getLastClientboundSectionCount();
        int minY = f.player.compensatedWorld.getLastClientboundDimension().minHeight();
        int seaSection = seaSection(f);
        IntUnaryOperator identity = id -> id;
        var sections = new ArrayList<SectionSnapshot>(count);
        for (int i = 0; i < count; i++) {
            int[] states = new int[4096];
            for (int y = 0; y < 16; y++) {
                int worldY = minY + i * 16 + y;
                int state = worldY < SEA_FLOOR ? STONE : worldY < SEA_TOP ? WATER : AIR;
                for (int cell = 0; cell < 256; cell++) states[y << 8 | cell] = state;
            }
            ByteBuf wire = Unpooled.buffer();
            try {
                int nonEmpty = 0, fluids = 0;
                for (int state : states) {
                    if (state != AIR) nonEmpty++;
                    if (state == WATER) fluids++;
                }
                wire.writeShort(nonEmpty);
                if (version.atLeast(ProtocolVersion.V26_1)) wire.writeShort(i == seaSection ? seaFluids : fluids);
                container(wire, states);
                wire.writeByte(0);
                Wire.writeVarInt(wire, 0);
                sections.add(SectionSnapshot.read(
                        wire,
                        version,
                        STATES,
                        STATES,
                        BIOMES,
                        BIOMES,
                        identity,
                        identity,
                        SectionPool.existing(level, SEA_CHUNK, i, SEA_CHUNK)));
            } finally {
                wire.release();
            }
        }
        return new WorldPackets.Chunk(SEA_CHUNK, SEA_CHUNK, null, List.<BlockPos>of(), List.of(), null, sections);
    }

    /** The world reader on {@code chunk}, its pings answered and the load settled past the block-change timing. */
    @SuppressWarnings("unchecked")
    private static void apply(JavaTickFixture f, WorldPackets.Chunk chunk) {
        var player = f.player;
        var type = (PacketType<WorldPackets.Chunk>)
                f.fixture.registrar.runtime().typeForKey("clientbound.level_chunk_with_light");
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, chunk, false);
        new PacketWorldReaderTwentySix().handleMapChunk(player, event, chunk);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(player.lastTransactionSent.get());
        assertNotNull(player.compensatedWorld.getChunk(chunk.x(), chunk.z()));
        for (int tick = 0; tick < 3; tick++) player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /** A block container as a vanilla server writes it: first-seen palette at the minimal width, or one entry. */
    private static void container(ByteBuf out, int[] values) {
        var palette = new LinkedHashMap<Integer, Integer>();
        for (int value : values) palette.putIfAbsent(value, palette.size());
        if (palette.size() == 1) {
            out.writeByte(0);
            Wire.writeVarInt(out, values[0]);
            return;
        }
        int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
        out.writeByte(bits);
        Wire.writeVarInt(out, palette.size());
        for (int value : palette.keySet()) Wire.writeVarInt(out, value);
        int perWord = 64 / bits;
        long[] words = new long[(values.length + perWord - 1) / perWord];
        for (int i = 0; i < values.length; i++) words[i / perWord] |= (long) palette.get(values[i]) << (i % perWord * bits);
        for (long word : words) out.writeLong(word);
    }
}
