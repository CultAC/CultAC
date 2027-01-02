package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VerticalOffset;
import ac.cult.cultac.checks.impl.prediction.runner.TeleportGroundHold;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetChunkCacheCenter;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetChunkCacheRadius;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import ac.cult.cultac.utils.latency.PalettedSection;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.function.BiPredicate;
import org.junit.jupiter.api.Test;

/**
 * A client teleported into a column it has not been sent yet. LivingEntity#travel falls in air there, yet a client that
 * kept the destination's terrain stands on it until the column arrives, and on the accept tick a client can keep the
 * onGround it held before the teleport. Holding still there raises no ground or vertical flag, and the server still
 * receives onGround=false; any other move is judged as before.
 */
class TeleportDestinationColumnInFlightTest {
    private static final Vec3 ORIGIN = new Vec3(0.5, FLOOR_Y, 0.5);
    /** A destination in a column the fixture never loads. */
    private static final Vec3 FAR = new Vec3(8 * 16 + 0.5, FLOOR_Y, 8 * 16 + 0.5);

    /** LocalPlayer#sendPosition sends no position while the player holds still: a tick end alone, or a Rot. */
    @Test
    void holdingStillWithoutAPositionWhileTheColumnIsInFlightRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(FAR)) {
            f.tickEnd();
            assertNoPositionHeld(f, "tick end");
            var rot = new ServerboundMovePlayer(0, 0, 0, f.player.xRot, f.player.yRot, true, false, false, true);
            PacketReceiveEvent<ServerboundMovePlayer> event = f.event(ServerboundPackets.MOVE_PLAYER, rot);
            f.listener.onMovePlayer(event, f.player, rot);
            f.tickEnd();
            assertNoPositionHeld(f, "rot");
            assertFalse(event.getPacket().onGround(), "the server received the claimed ground");
            f.tickEnd();
            assertNoPositionHeld(f, "second tick end");
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "a setback was sent");
        }
    }

    /** Entity#move stops a velocity's fall on the floor the client kept, and LocalPlayer#sendPosition sends nothing. */
    @Test
    void aFallVelocityOnKeptTerrainIsTaken() throws Exception {
        for (boolean longFall : new boolean[] {false, true}) {
            try (var f = longFall ? teleportedAfterAFall() : teleportedTo(FAR)) {
                move(f, FAR, false);
                move(f, FAR, true);
                f.pongThrough(f.velocity(new Vec3(0, -0.0783739241897089, 0)));
                f.tickEnd();
                assertEquals(0, f.player.checkManager.getKnockbackHandler().violations, "long fall " + longFall);
            }
        }
    }

    @Test
    void aPushIgnoredOnKeptTerrainFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            standOnKeptTerrain(f, FAR);
            f.pongThrough(f.velocity(new Vec3(0.5, -0.0783739241897089, 0)));
            f.tickEnd();
            assertTrue(f.player.checkManager.getKnockbackHandler().violations > 0);
        }
    }

    /** Entity#collide stops the input toward the wall the client stands against and leaves the one along it. */
    @Test
    void walkingAlongAWallOfKeptTerrainRaisesNoFlag() throws Exception {
        double along = GROUND_WALK / 0.98 * Math.sqrt(0.5);
        PredictionResult walk = firstMoveAtWall(0.0D, along, true);
        assertTrue(walk.getFlags().isEmpty(), describe(walk));
        assertFalse(firstMoveAtWall(0.05D, along, true).getFlags().isEmpty(), "short of the block");
        assertFalse(firstMoveAtWall(0.0D, along, false).getFlags().isEmpty(), "without the client's collision");
        assertFalse(firstMoveAtWall(0.0D, 1.3 * along, true).getFlags().isEmpty(), "faster than the keys");
    }

    /** The first move after a teleport to {@code gap} short of a block's side, with the keys toward and along it. */
    private static PredictionResult firstMoveAtWall(double gap, double along, boolean collides) throws Exception {
        return firstMoveAtWall(new Vec3(Math.floor(FAR.x) + 1 - 0.6F / 2.0D - gap, FAR.y, FAR.z), along, collides, false);
    }

    /** The side of a block in a column the server sent as air stops nobody. */
    @Test
    void walkingAlongAWallInASentColumnFlags() throws Exception {
        double along = GROUND_WALK / 0.98 * Math.sqrt(0.5);
        Vec3 at = new Vec3(9 * 16 - 0.6F / 2.0D, FAR.y, FAR.z + 4);
        PredictionResult unsent = firstMoveAtWall(at, along, true, false);
        assertTrue(unsent.getFlags().isEmpty(), describe(unsent));
        assertFalse(firstMoveAtWall(at, along, true, true).getFlags().isEmpty(), "the wall's column is sent");
    }

    private static PredictionResult firstMoveAtWall(Vec3 at, double along, boolean collides, boolean wallSent)
            throws Exception {
        try (var f = teleportedTo(at)) {
            if (wallSent) applyColumn(f, at.add(1, 0, 0), false);
            f.input(new ServerboundPlayerInput(true, false, true, false, false, false, false));
            Vec3 to = at.add(0, 0, along);
            var packet = new ServerboundMovePlayer(
                    to.x, to.y, to.z, f.player.xRot, f.player.yRot, false, collides, true, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
            f.tickEnd();
            return f.player.checkManager.getSimulationProcessor().getLastPrediction();
        }
    }

    /** Teleported in the middle of a fall longer than the default safe_fall_distance. */
    private static JavaTickFixture teleportedAfterAFall() throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        settle(f);
        Vec3 top = ORIGIN.add(0, 20, 0);
        f.place(top, Vec3.ZERO);
        for (int tick = 1; tick <= 12; tick++) f.tick(top.add(0, fall(tick), 0), false);
        f.teleport(FAR, new RelativeFlag(0));
        return f;
    }

    /** A full-speed ground walk after a held claim made in cobwebs moves four times what the kept multiplier allows. */
    @Test
    void anUnscaledWalkAfterAHeldClaimFromCobwebsFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Vec3 destination = heldAfterStandingInWebs(f);
            f.input(BACK_SPRINT);
            f.player.xRot = -753.19287109375F;
            f.player.yRot = 7.90708065032959F;
            Vec3 unscaled = destination.add(-0.0037552516897 * 4, -0.00392000013471 * 20, -0.005740879727 * 4);
            assertFalse(move(f, unscaled, false).result().getFlags().isEmpty());
        }
    }

    /** A fall ends at a floor's height only where its speed reaches it. */
    @Test
    void aFallFasterThanGravityOntoUnsentTerrainFlags() throws Exception {
        Vec3 above = FAR.add(0, 1, 0);
        try (var f = teleportedTo(above)) {
            move(f, above, false);
            PredictionResult landing = move(f, FAR, true).result();
            assertFalse(landing.getFlags().isEmpty(), describe(landing));
        }
    }

    /** One client tick of LivingEntity#travel on stone from rest with one input key held, not sprinting. */
    private static final double GROUND_WALK = (double) 0.98F * (0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F)));
    /** The horizontal velocity a ground walk tick on stone leaves for the next tick. */
    private static final double GROUND_WALK_CARRY = GROUND_WALK * (double) (0.6F * 0.91F);
    /** A destination on the corner of four columns. */
    private static final Vec3 CORNER = new Vec3(8 * 16, FLOOR_Y, 8 * 16);
    /** A destination whose box rests on the last row of blocks of the column west of it. */
    private static final Vec3 EDGE = new Vec3(8 * 16 + 0.29, FLOOR_Y, 8 * 16 + 8.5);

    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput BACK_SPRINT =
            new ServerboundPlayerInput(false, true, false, false, false, false, true);
    private static final ServerboundPlayerInput LEFT =
            new ServerboundPlayerInput(false, false, true, false, false, false, false);

    /** The columns under a client that walks on kept terrain are sent and later proven, in and after the window. */
    @Test
    void walkingOnKeptTerrainWhileItsColumnIsSentAndProvenRaisesNoFlag() throws Exception {
        for (Vec3 from : new Vec3[] {FAR, CORNER.add(0.5, 0, -0.5)}) {
            for (int sent = 1; sent <= TeleportGroundHold.MAX_TICKS + 3; sent++) {
                for (int inFlight = 0; inFlight <= 3; inFlight++) {
                    for (boolean again : new boolean[] {false, true}) {
                        String when = from + " sent at " + sent + " proven after " + inFlight + " again " + again;
                        walkWhileTheColumnsArrive(from, sent, inFlight, again, when);
                    }
                }
            }
        }
    }

    /** Walks along +z from standing on kept terrain; with {@code again}, a teleport to {@code from} is accepted first. */
    private static void walkWhileTheColumnsArrive(Vec3 from, int sent, int inFlight, boolean again, String when)
            throws Exception {
        try (var f = teleportedTo(from)) {
            standOnKeptTerrain(f, from);
            if (again) {
                f.teleport(from, new RelativeFlag(0));
                standOnKeptTerrain(f, from);
            }
            f.input(FORWARD);
            Vec3 at = from;
            double speed = 0.0D;
            int proof = 0;
            for (int tick = 1; tick <= sent + inFlight + 4; tick++) {
                if (tick == sent) proof = sendFloorsAround(f, from, true);
                if (tick == sent + inFlight) prove(f, proof);
                speed = speed * GROUND_DRAG + GROUND_WALK;
                at = at.add(0, 0, speed);
                PredictionResult walk = move(f, at, true).result();
                assertTrue(walk.getFlags().isEmpty(), when + " tick " + tick + " " + describe(walk));
            }
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations, when);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), when);
        }
    }

    /** A slab, a path or a snow layer of kept terrain holds the client at a level between two blocks. */
    @Test
    void walkingOnKeptTerrainBelowAWholeBlockRaisesNoFlag() throws Exception {
        for (double part : new double[] {0.0625, 0.375, 0.5, 0.9375}) {
            Vec3 destination = FAR.add(0, part, 0);
            try (var f = teleportedTo(destination)) {
                standOnKeptTerrain(f, destination);
                for (int tick = 0; tick <= TeleportGroundHold.MAX_TICKS; tick++) {
                    PredictionResult standing = move(f, destination, true).result();
                    assertTrue(standing.getFlags().isEmpty(), part + " tick " + tick + " " + describe(standing));
                }
                f.input(FORWARD);
                PredictionResult walk = move(f, destination.add(0, 0, GROUND_WALK), true).result();
                assertTrue(walk.getFlags().isEmpty(), part + " " + describe(walk));
            }
        }
    }

    /** No vanilla block ends 0.3 above its bottom, and a client can only have walked at the destination's own level. */
    @Test
    void aClaimBetweenBlocksWithoutAFloorFlags() throws Exception {
        for (double[] levels : new double[][] {{0.3, 0.3}, {0.5, 0.375}}) {
            Vec3 destination = FAR.add(0, levels[0], 0);
            try (var f = teleportedTo(destination)) {
                move(f, destination, false);
                for (int tick = 0; tick < TeleportGroundHold.MAX_TICKS; tick++) move(f, FAR.add(0, levels[1], 0), true);
                PredictionResult claim = move(f, FAR.add(0, levels[1], 0), true).result();
                assertFalse(claim.getFlags().isEmpty(), describe(claim));
            }
        }
    }

    /** The ping behind a column arrives after every column of its server tick; the client already lands on the first. */
    @Test
    void landingOnASentColumnLongBeforeItsProofRaisesNoFlag() throws Exception {
        PredictionResult landing = fallTwoBlocks(true, FLOOR_Y);
        assertTrue(landing.getFlags().isEmpty(), describe(landing));
        assertTrue(landing.isInFlightWorld(), describe(landing));
    }

    @Test
    void stoppingAFallWhereTheSentColumnHasNoFloorFlags() throws Exception {
        PredictionResult overAir = fallTwoBlocks(false, FLOOR_Y);
        assertFalse(overAir.getFlags().isEmpty(), describe(overAir));
        PredictionResult aboveTheFloor = fallTwoBlocks(true, FLOOR_Y + 0.25);
        assertFalse(aboveTheFloor.getFlags().isEmpty(), describe(aboveTheFloor));
    }

    /** A fall from rest two blocks above a sent column, for six ticks, and a ground claim at {@code landing}. */
    private static PredictionResult fallTwoBlocks(boolean floor, double landing) throws Exception {
        Vec3 above = FAR.add(0, 2, 0);
        try (var f = teleportedTo(above)) {
            sendFloorsAround(f, FAR, floor);
            move(f, above, false);
            for (int tick = 1; tick <= 6; tick++) {
                PredictionResult falling = move(f, above.add(0, fall(tick), 0), false).result();
                assertTrue(falling.getFlags().isEmpty(), "tick " + tick + " " + describe(falling));
            }
            return move(f, new Vec3(FAR.x, landing, FAR.z), true).result();
        }
    }

    private static void standOnKeptTerrain(JavaTickFixture f, Vec3 at) {
        assertTrue(move(f, at, false).result().getFlags().isEmpty(), "accept tick");
        assertHeld(f, move(f, at, true), "standing");
    }

    /** Sends the column under {@code at} and the next one along +z; the later one's proof transaction. */
    private static int sendFloorsAround(JavaTickFixture f, Vec3 at, boolean floor) {
        sendColumn(f, chunk(at.x), chunk(at.z), (x, z) -> floor);
        return sendColumn(f, chunk(at.x), chunk(at.z) + 1, (x, z) -> floor);
    }

    private static final double GROUND_DRAG = 0.6F * 0.91F;

    @Test
    void aGroundWalkOverASentColumnWithAirUnderTheBoxFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> false);
            assertGroundWalkFlags(f);
        }
    }

    /** Entity#collide resolves Y first, so the first step still lands on the floor's edge; the next is over air. */
    @Test
    void walkingPastTheSentFloorsEdgeIntoAirFlags() throws Exception {
        try (var f = teleportedTo(EDGE)) {
            sendColumn(f, 7, 8, (x, z) -> x == 15);
            sendColumn(f, 8, 8, (x, z) -> false);
            assertLandsAndWalks(f, EDGE, LEFT, new Vec3(GROUND_WALK, 0, 0));
            double second = GROUND_WALK_CARRY + GROUND_WALK;
            Vec3 past = EDGE.add(GROUND_WALK + second, 0, 0);
            PredictionResult overAir = move(f, past, true).result();
            assertFalse(overAir.isInFlightWorld() && !overAir.isGroundHeld(), describe(overAir));
            Vec3 further = past.add(second * (double) (0.6F * 0.91F) + GROUND_WALK, 0, 0);
            PredictionResult result = move(f, further, true).result();
            assertFalse(result.getFlags().isEmpty(), describe(result));
            assertFalse(result.isGroundHeld(), describe(result));
        }
    }

    /** The distance LivingEntity#travel falls from rest in {@code ticks} ticks of air. */
    private static double fall(int ticks) {
        double velocity = 0.0D, distance = 0.0D;
        for (int tick = 0; tick < ticks; tick++) {
            velocity = (velocity - 0.08D) * (double) 0.98F;
            distance += velocity;
        }
        return distance;
    }

    @Test
    void aSentColumnLeavesTheInFlightViewWithItsLevel() throws Exception {
        try (var f = new JavaTickFixture()) {
            CompensatedWorld world = f.player.compensatedWorld;
            sendColumn(f, 8, 8, (x, z) -> true);
            world.clearChunksForDimension(world.getVisibleDimension());
            assertFalse(world.hasInFlightColumn(8, 8));
            sendColumn(f, 8, 8, (x, z) -> true);
            world.onClientLogin();
            assertFalse(world.hasInFlightColumn(8, 8));
            sendColumn(f, 8, 8, (x, z) -> true);
            world.setUnresolvedDimension("minecraft:the_nether");
            assertFalse(world.hasInFlightColumn(8, 8));
        }
    }

    /**
     * A destination 0.3 above a cobweb's top in the column the fixture never loads: the third tick of a fall enters
     * it.
     */
    private static final Vec3 ABOVE_WEB = new Vec3(8 * 16 + 0.5, FLOOR_Y + 1.3, 8 * 16 + 0.5);

    /**
     * Entity#makeStuckInBlock for WebBlock#entityInside; LivingEntity#aiStep resolves it in applyEffectsFromBlocks
     * after the tick's move, so the move after the one that enters the web takes it.
     */
    private static final Vec3 WEB_STUCK = new Vec3(0.25, 0.05F, 0.25);

    @Test
    void fallingOnThroughACobwebOfAColumnProvenAfterItsSlowdownFlags() throws Exception {
        try (var f = teleportedTo(ABOVE_WEB)) {
            int proof = sendColumnWithWeb(f, true);
            Vec3 entered = fallIntoWeb(f);
            prove(f, proof);
            Vec3 stuck = entered.add(0, stuckFall(fall(3) - fall(2)), 0);
            PredictionResult first = move(f, stuck, false).result();
            assertTrue(first.getFlags().isEmpty(), describe(first));
            PredictionResult through = move(f, stuck.add(0, (0.0D - 0.08D) * (double) 0.98F, 0), false).result();
            assertFalse(through.getFlags().isEmpty(), describe(through));
        }
    }

    @Test
    void theCobwebSlowdownFromAColumnSentAfterTheMoveThatEntersItFlags() throws Exception {
        try (var f = teleportedTo(ABOVE_WEB)) {
            sendColumnWithWeb(f, false);
            Vec3 entered = fallIntoWeb(f);
            prove(f, sendColumnWithWeb(f, true));
            PredictionResult stuck = move(f, entered.add(0, stuckFall(fall(3) - fall(2)), 0), false).result();
            assertFalse(stuck.getFlags().isEmpty(), describe(stuck));
        }
    }

    /** The accept tick, then three ticks of fall from rest; the third ends inside the web. Returns where it ends. */
    private static Vec3 fallIntoWeb(JavaTickFixture f) {
        PredictionResult accept = move(f, ABOVE_WEB, false).result();
        assertTrue(accept.getFlags().isEmpty(), "accept tick " + describe(accept));
        for (int tick = 1; tick <= 3; tick++) {
            PredictionResult result = move(f, ABOVE_WEB.add(0, fall(tick), 0), false).result();
            assertTrue(result.getFlags().isEmpty(), "tick " + tick + " " + describe(result));
        }
        return ABOVE_WEB.add(0, fall(3), 0);
    }

    /** The move LivingEntity#travel makes from vertical velocity {@code velocity} while stuck in a web. */
    private static double stuckFall(double velocity) {
        return (velocity - 0.08D) * (double) 0.98F * WEB_STUCK.y;
    }

    /**
     * The column under {@link #ABOVE_WEB}, sent behind its own proof ping and not yet answered, with a cobweb in the
     * block one level under the destination's feet when {@code web}, else air; its proof transaction.
     */
    private static int sendColumnWithWeb(JavaTickFixture f, boolean web) {
        CompensatedWorld world = f.player.compensatedWorld;
        CachedSection[] sections = new CachedSection[16];
        if (web) {
            PalettedSection states = PalettedSection.blocks();
            states.getAndSet(CachedChunk.index(0, FLOOR_Y & 15, 0), BlockIds.COBWEB.defaultState());
            sections[(FLOOR_Y - world.getMinHeight()) >> 4] = CachedSection.received(states, 1, 0);
        }
        int proof = f.player.sendTrailingTransaction();
        world.addToCache(
                new CachedChunk(sections, proof), "minecraft:overworld", proof, chunk(ABOVE_WEB.x), chunk(ABOVE_WEB.z));
        return proof;
    }

    /**
     * The first tick after the accept moves by the teleport's zeroed velocity; the second falls onto the sent floor and
     * claims its ground; the third walks from rest with ground acceleration by {@code walk}.
     */
    private static void assertLandsAndWalks(JavaTickFixture f, Vec3 at, ServerboundPlayerInput keys, Vec3 walk) {
        PredictionResult accept = move(f, at, false).result();
        assertTrue(accept.getFlags().isEmpty(), "accept tick " + describe(accept));
        Move landing = move(f, at, true);
        assertTrue(landing.result().getFlags().isEmpty(), "landing " + describe(landing.result()));
        assertFalse(landing.result().isGroundHeld(), "landing " + describe(landing.result()));
        assertTrue(landing.result().isInFlightWorld(), "landing " + describe(landing.result()));
        assertTrue(landing.event().getPacket().onGround(), "landing: the floor's ground was rewritten");
        assertEquals(DesyncStatus.TRUE, f.player.checkManager.getSimulationProcessor().getLastOnGround());
        f.input(keys);
        PredictionResult walking = move(f, at.add(walk), true).result();
        assertTrue(walking.getFlags().isEmpty(), "walk " + describe(walking));
        assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "a setback was sent");
        assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
    }

    /** A ground claim at the destination and a walk with ground acceleration where the engine's worlds hold air. */
    private static void assertGroundWalkFlags(JavaTickFixture f) {
        move(f, FAR, false);
        PredictionResult claim = move(f, FAR, true).result();
        assertFalse(claim.isInFlightWorld() && claim.getFlags().isEmpty() && !claim.isGroundHeld(), describe(claim));
        f.input(FORWARD);
        PredictionResult walking = move(f, FAR.add(0, 0, GROUND_WALK), true).result();
        assertFalse(walking.getFlags().isEmpty(), describe(walking));
        assertFalse(walking.isGroundHeld(), describe(walking));
    }

    private static int chunk(double coordinate) {
        return (int) Math.floor(coordinate) >> 4;
    }

    /**
     * A column sent behind its own proof ping, not yet answered, with a stone floor under the level {@link
     * JavaTickFixture#FLOOR_Y} at each local x, z {@code floor} accepts; its proof transaction.
     */
    private static int sendColumn(JavaTickFixture f, int chunkX, int chunkZ, BiPredicate<Integer, Integer> floor) {
        CompensatedWorld world = f.player.compensatedWorld;
        CachedSection[] sections = new CachedSection[16];
        int floorY = FLOOR_Y - 1;
        PalettedSection states = PalettedSection.blocks();
        int count = 0;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                if (!floor.test(x, z)) continue;
                states.getAndSet(CachedChunk.index(x, floorY & 15, z), BlockIds.STONE.defaultState());
                count++;
            }
        }
        if (count > 0) sections[(floorY - world.getMinHeight()) >> 4] = CachedSection.received(states, count, 0);
        int proof = f.player.sendTrailingTransaction();
        world.addToCache(new CachedChunk(sections, proof), "minecraft:overworld", proof, chunkX, chunkZ);
        return proof;
    }

    /** The client answers {@code proof} and a later ping. */
    private static void prove(JavaTickFixture f, int proof) {
        f.pongThrough(proof);
        f.pongThrough(f.player.sendTrailingTransaction());
    }

    private static void assertHeld(JavaTickFixture f, Move move, String tick) {
        PredictionResult result = move.result();
        assertFalse(result.isExempt(), tick + " " + describe(result));
        assertTrue(result.getFlags().isEmpty(), tick + " " + describe(result));
        assertTrue(result.isGroundHeld(), tick + " " + describe(result));
        assertFalse(move.event().getPacket().onGround(), tick + ": the server received the claimed ground");
        assertEquals(
                DesyncStatus.FALSE,
                f.player.checkManager.getSimulationProcessor().getLastOnGround(),
                tick);
        assertEquals(0, f.player.checkManager.getNoFallPseudo().violations, tick);
        assertEquals(0, f.player.checkManager.getVerticalOffset().violations, tick);
    }

    private static void assertNoPositionHeld(JavaTickFixture f, String tick) {
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertFalse(result.isExempt(), tick + " " + describe(result));
        assertTrue(result.getFlags().isEmpty(), tick + " " + describe(result));
        assertTrue(result.isGroundHeld(), tick + " " + describe(result));
        assertEquals(0, f.player.checkManager.getNoFallPseudo().violations, tick);
        assertEquals(0, f.player.checkManager.getVerticalOffset().violations, tick);
    }

    /**
     * A 1.21.11 client with Speed II stands on ground inside two cobwebs eating a golden apple, is teleported into the
     * air and makes the held claim. Returns the destination.
     */
    private static Vec3 heldAfterStandingInWebs(JavaTickFixture f) {
        f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
        f.player.compensatedEntities.updateAttributes(
                f.player.entityID,
                List.of(new AttributeSnapshot(
                        "minecraft:movement_speed",
                        0.10000000149011612,
                        List.of(new AttributeModifier(
                                "minecraft:effect.speed", 0.4, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL)))));
        for (int y = FLOOR_Y; y <= FLOOR_Y + 1; y++) {
            f.player.compensatedWorld.updateBlock(new BlockPos(3, y, 1), BlockIds.COBWEB.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        Vec3 inWebs = new Vec3(3.300000011921, FLOOR_Y, 1.568040564342);
        f.place(inWebs, Vec3.ZERO);
        f.player.xRot = -728.4010009765625F;
        f.player.yRot = -4.289340496063232F;
        for (int tick = 0; tick < 3; tick++) {
            PredictionResult standing = move(f, inWebs, true).result();
            assertTrue(standing.getFlags().isEmpty(), "standing " + describe(standing));
        }
        var food = ItemUtil.modelItems().stack("minecraft:golden_apple", 1);
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, food);
        f.player.clientItemUse.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), true);

        Vec3 destination = new Vec3(2.6303781920424, FLOOR_Y + 3.08459271341495, 7.264537456787);
        f.teleport(f.player.sendTrailingTransaction(), destination, new RelativeFlag(0), 0, 0, 0, 0);
        f.player.xRot = -732.1707153320312F;
        f.player.yRot = -1.495251178741455F;
        assertHeld(f, move(f, destination, true), "accept tick");
        return destination;
    }

    @Test
    void shrinkBeforeCenterDropsTheFloorSevenChunksAway() throws Exception {
        PredictionResult fall = fallAfterResize(7, false);
        assertTrue(JavaTickFixture.exact(fall), describe(fall));
    }

    @Test
    void shrinkKeepsTheInclusiveBoundaryAndTheRecenteredFloor() throws Exception {
        assertRejected(fallAfterResize(6, false), "VerticalOffset");
        assertRejected(fallAfterResize(7, true), "VerticalOffset");
    }

    private static PredictionResult fallAfterResize(int distance, boolean centerFirst) throws Exception {
        try (var f = new JavaTickFixture()) {
            settle(f);
            Vec3 target = new Vec3(0.5, FLOOR_Y, (6 + distance) * 16 + 0.5);
            radius(f, 8);
            center(f, 0, 6);
            applyColumn(f, target, true);
            f.teleport(target, new RelativeFlag(0));
            if (centerFirst) center(f, 0, 6 + distance);
            radius(f, 3);
            if (!centerFirst) center(f, 0, 6 + distance);
            f.pongThrough(f.player.lastTransactionSent.get());
            move(f, target, true);
            return move(f, target.add(0, RESTING_Y, 0), false).result();
        }
    }

    private static void center(JavaTickFixture f, int x, int z) {
        var packet = new ClientboundSetChunkCacheCenter(x, z);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_CHUNK_CACHE_CENTER, packet, false);
        new BasePacketWorldReader().onChunkCacheCenter(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    private static void radius(JavaTickFixture f, int radius) {
        var packet = new ClientboundSetChunkCacheRadius(radius);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_CHUNK_CACHE_RADIUS, packet, false);
        new BasePacketWorldReader().onChunkCacheRadius(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    /** A client standing on the floor at the origin, its ground sent. */
    private static void settle(JavaTickFixture f) {
        f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
        f.place(ORIGIN, Vec3.ZERO);
        f.tick(ORIGIN, true);
    }

    private static JavaTickFixture teleportedTo(Vec3 target) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        settle(f);
        f.teleport(target, new RelativeFlag(0));
        return f;
    }

    /** The column under {@code at}, with or without a stone floor, applied and then proven by a later answered ping. */
    private static void applyColumn(JavaTickFixture f, Vec3 at, boolean floor) {
        CompensatedWorld world = f.player.compensatedWorld;
        CachedSection[] sections = new CachedSection[16];
        if (floor) {
            int floorY = FLOOR_Y - 1;
            PalettedSection states = PalettedSection.blocks();
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    states.getAndSet(CachedChunk.index(x, floorY & 15, z), BlockIds.STONE.defaultState());
                }
            }
            sections[(floorY - world.getMinHeight()) >> 4] = CachedSection.received(states, 16 * 16, 0);
        }
        int proof = f.player.sendTrailingTransaction();
        world.addToCache(
                new CachedChunk(sections, proof),
                "minecraft:overworld",
                proof,
                (int) Math.floor(at.x) >> 4,
                (int) Math.floor(at.z) >> 4);
        f.pongThrough(proof);
        f.pongThrough(f.player.sendTrailingTransaction());
    }

    private static Move move(JavaTickFixture f, Vec3 to, boolean onGround) {
        PacketReceiveEvent<ServerboundMovePlayer> event = f.move(to, onGround);
        f.tickEnd();
        return new Move(f.player.checkManager.getSimulationProcessor().getLastPrediction(), event);
    }

    private record Move(PredictionResult result, PacketReceiveEvent<ServerboundMovePlayer> event) {}
}
