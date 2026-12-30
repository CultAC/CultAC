package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.crash.CrashF;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundInitializeBorder;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * ClientPacketListener#handleSetEntityMotion replaces the delta movement and Entity#move takes all of it, so a server
 * launch moves the client the whole launch in one tick.
 */
class ServerLaunchMoveTest {
    /** A self set_entity_motion an arena sent a standing player, followed in the same flush by the launch. */
    private static final Vec3 NUDGE = new Vec3(0.021424647500457805, 0.010010376609900451, -0.014649331624244644);

    private static final Vec3 LAUNCH = new Vec3(0, 36.47604223890618, 0);
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);

    /** LivingEntity#travelInAir: gravity, then the 0.98 vertical drag. */
    private static double fall(double y) {
        return (y - 0.08) * (double) 0.98F;
    }

    @Test
    void theClientMovesTheWholeLaunch() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(START, Vec3.ZERO);
            assertTrue(exact(f.tick(START, true)));
            f.velocity(NUDGE);
            f.pongThrough(f.velocity(LAUNCH));

            double crashBefore = crashViolations(f);
            Vec3 first = START.add(LAUNCH);
            PredictionResult launch = f.tick(first, false);
            assertTrue(exact(launch), describe(launch));

            double second = fall(LAUNCH.y);
            PredictionResult carry = f.tick(first.add(0, second, 0), false);
            assertTrue(exact(carry), describe(carry));

            PredictionResult next = f.tick(first.add(0, second + fall(second), 0), false);
            assertTrue(exact(next), describe(next));
            assertEquals(crashBefore, crashViolations(f));
            assertEquals(0.0, f.player.checkManager.getKnockbackHandler().getViolations());
        }
    }

    @Test
    void aLongMoveWithoutAVelocityStaysRefused() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(START, Vec3.ZERO);
            PredictionResult standing = f.tick(START, true);
            double crashBefore = crashViolations(f);
            f.move(START.add(LAUNCH), false);
            f.tickEnd();
            assertSame(standing, f.player.checkManager.getSimulationProcessor().getLastPrediction());
            assertTrue(crashViolations(f) > crashBefore);
        }
    }

    @Test
    void aCarryFromRefusedLongMovesLengthensNoMove() throws Exception {
        assertLongMovesRatchetNoMove(new Vec3(19.9, 0, 0), new Vec3(26.5, 0, 0));
    }

    @Test
    void aCarryFromRefusedVerticalMovesLengthensNoMove() throws Exception {
        assertLongMovesRatchetNoMove(new Vec3(0, 19.9, 0), new Vec3(0, 27.0, 0));
    }

    /** Flagged or desynced long moves with no server velocity, then a longer one. */
    private static void assertLongMovesRatchetNoMove(Vec3 step, Vec3 last) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(START, Vec3.ZERO);
            assertTrue(exact(f.tick(START, true)));
            Vec3 at = START;
            PredictionResult committed = null;
            for (int i = 0; i < 4; i++) {
                at = at.add(step);
                committed = f.tick(at, false);
                assertTrue(committed.isExempt() || !committed.getFlags().isEmpty());
            }
            double crashBefore = crashViolations(f);
            f.move(at.add(last), false);
            f.tickEnd();
            assertTrue(committed == f.player.checkManager.getSimulationProcessor().getLastPrediction());
            assertTrue(crashViolations(f) > crashBefore);
        }
    }

    @Test
    void aMoveFarPastTheLaunchStaysRefused() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(START, Vec3.ZERO);
            PredictionResult standing = f.tick(START, true);
            f.pongThrough(f.velocity(LAUNCH));
            double crashBefore = crashViolations(f);
            f.move(START.add(0, LAUNCH.y + 20.5, 0), false);
            f.tickEnd();
            assertSame(standing, f.player.checkManager.getSimulationProcessor().getLastPrediction());
            assertTrue(crashViolations(f) > crashBefore);
        }
    }

    @Test
    void theLaunchLengthInAnotherDirectionFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(START, Vec3.ZERO);
            assertTrue(exact(f.tick(START, true)));
            f.pongThrough(f.velocity(LAUNCH));
            PredictionResult sideways = f.tick(START.add(LAUNCH.y, 0, 0), false);
            assertFalse(sideways.isExempt(), describe(sideways));
            assertFalse(sideways.getFlags().isEmpty(), describe(sideways));
            assertTrue(f.player.checkManager.getKnockbackHandler().getViolations() > 0.0);
        }
    }

    @Test
    void ignoringTheLaunchFlagsAntiKb() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(START, Vec3.ZERO);
            assertTrue(exact(f.tick(START, true)));
            f.pongThrough(f.velocity(LAUNCH));
            f.tick(START, true);
            assertTrue(f.player.checkManager.getKnockbackHandler().getViolations() > 0.0);
        }
    }

    /** A launch along the ground into the world border: Entity#collide stops the box at the border's edge. */
    private static final Vec3 GROUND_LAUNCH = new Vec3(27.200634804370385, -0.07904535188915185, 36.81480803271684);
    /** The ground launch's start, moved by whole chunks next to the fixture's origin. */
    private static final Vec3 GROUND_START = new Vec3(7.3677368164062, FLOOR_Y, 5.97494506836);
    /** The border's south edge, as far past the start as the launch's recorded stop. */
    private static final double BORDER_EDGE_Z = 42.0;

    /** An air launch into the border's west edge: the launch, one carried tick, then the stop. */
    private static final Vec3 AIR_LAUNCH = new Vec3(-45.08185314045047, -0.22743087346639745, 6.295061954464993);
    private static final Vec3 AIR_START = new Vec3(1034.6992965861143, 82.79673560066871, 45002.10218461228);
    private static final double BORDER_EDGE_X = 927.0;

    @Test
    void aGroundLaunchStopsAtTheWorldBorder() throws Exception {
        try (var f = new JavaTickFixture()) {
            groundUnder(f);
            initializeBorder(f, 0.0, 0.0, 2.0 * BORDER_EDGE_Z);
            f.place(GROUND_START, Vec3.ZERO);
            assertTrue(exact(f.tick(GROUND_START, true)));
            f.pongThrough(f.velocity(GROUND_LAUNCH));
            double crashBefore = crashViolations(f);
            Vec3 stop = new Vec3(GROUND_START.x + GROUND_LAUNCH.x, FLOOR_Y, BORDER_EDGE_Z - 0.3);
            PredictionResult launch = f.tick(stop, true);
            assertTrue(exact(launch), describe(launch));
            assertEquals(crashBefore, crashViolations(f));
            assertEquals(0.0, f.player.checkManager.getKnockbackHandler().getViolations());
        }
    }

    @Test
    void aGroundLaunchThatStopsShortOfAnyColliderFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            groundUnder(f);
            f.place(GROUND_START, Vec3.ZERO);
            assertTrue(exact(f.tick(GROUND_START, true)));
            f.pongThrough(f.velocity(GROUND_LAUNCH));
            PredictionResult launch = f.tick(new Vec3(GROUND_START.x + GROUND_LAUNCH.x, FLOOR_Y, BORDER_EDGE_Z - 0.3), true);
            assertFalse(launch.isExempt(), describe(launch));
            assertFalse(launch.getFlags().isEmpty(), describe(launch));
        }
    }

    @Test
    void anAirLaunchCarriesIntoTheWorldBorder() throws Exception {
        try (var f = new JavaTickFixture()) {
            for (int x = (int) Math.floor(BORDER_EDGE_X / 16) - 1; x <= (int) Math.floor(AIR_START.x / 16) + 1; x++) {
                for (int z = 2811; z <= 2814; z++) f.player.compensatedWorld.ensureValidationChunkLoaded(x, z);
            }
            initializeBorder(f, BORDER_EDGE_X + 200.0, AIR_START.z, 400.0);
            f.place(AIR_START, Vec3.ZERO);
            f.pongThrough(f.velocity(AIR_LAUNCH));
            double crashBefore = crashViolations(f);
            Vec3 first = AIR_START.add(AIR_LAUNCH);
            PredictionResult launch = f.tick(first, false);
            assertTrue(exact(launch), describe(launch));
            Vec3 carried = new Vec3(AIR_LAUNCH.x * (double) 0.91F, fall(AIR_LAUNCH.y), AIR_LAUNCH.z * (double) 0.91F);
            Vec3 second = first.add(carried);
            PredictionResult carry = f.tick(second, false);
            assertTrue(exact(carry), describe(carry));
            Vec3 stop = new Vec3(BORDER_EDGE_X + 0.3, second.y + fall(carried.y), second.z + carried.z * (double) 0.91F);
            PredictionResult wall = f.tick(stop, false);
            assertTrue(exact(wall), describe(wall));
            assertEquals(crashBefore, crashViolations(f));
            assertEquals(0.0, f.player.checkManager.getKnockbackHandler().getViolations());
        }
    }

    /** Two hits into the corner of a world border at (-4, -4), from the ground. */
    private static final Vec3 CORNER_HIT_Z = new Vec3(-6.832082036257095, 0.39919428676066904, -29.329793078190807);
    private static final Vec3 CORNER_START_Z = new Vec3(19.1913891367491, FLOOR_Y, 18.72615309493);
    private static final Vec3 CORNER_HIT_X = new Vec3(-21.746200329609962, 0.40017090886895135, -20.839772935359825);
    private static final Vec3 CORNER_START_X = new Vec3(16.4023494079436, FLOOR_Y, 17.21742764814);
    private static final double CORNER_EDGE = -4.0;

    @Test
    void aHitIntoTheBorderCornerStopsAtItsNorthEdge() throws Exception {
        Vec3 stop = new Vec3(CORNER_START_Z.x + CORNER_HIT_Z.x, FLOOR_Y + CORNER_HIT_Z.y, CORNER_EDGE + 0.3);
        assertHitStopsAtTheBorderCorner(CORNER_START_Z, CORNER_HIT_Z, stop);
    }

    @Test
    void aHitIntoTheBorderCornerStopsAtItsWestEdge() throws Exception {
        Vec3 stop = new Vec3(CORNER_EDGE + 0.3, FLOOR_Y + CORNER_HIT_X.y, CORNER_START_X.z + CORNER_HIT_X.z);
        assertHitStopsAtTheBorderCorner(CORNER_START_X, CORNER_HIT_X, stop);
    }

    private static void assertHitStopsAtTheBorderCorner(Vec3 start, Vec3 hit, Vec3 stop) throws Exception {
        try (var f = new JavaTickFixture()) {
            for (int x = -1; x <= 2; x++) {
                for (int z = -1; z <= 2; z++) f.player.compensatedWorld.ensureValidationChunkLoaded(x, z);
            }
            for (int x = -4; x <= 24; x++) {
                for (int z = -4; z <= 24; z++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.STONE.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            initializeBorder(f, CORNER_EDGE + 100.0, CORNER_EDGE + 100.0, 200.0);
            f.place(start, Vec3.ZERO);
            assertTrue(exact(f.tick(start, true)));
            f.pongThrough(f.velocity(hit));
            double crashBefore = crashViolations(f);
            PredictionResult launch = f.tick(stop, false);
            assertTrue(exact(launch), describe(launch));
            assertEquals(crashBefore, crashViolations(f));
            assertEquals(0.0, f.player.checkManager.getKnockbackHandler().getViolations());
        }
    }

    /** A wind burst's motion and push, flushed together, carrying the player into a barrier roof and then a wall. */
    private static final Vec3 BURST_MOTION = new Vec3(-0.23713605566746065, 34.572727827626196, -0.006409082585605574);
    private static final Vec3 BURST_PUSH = new Vec3(-24.304855783247508, -9.412600269220476, -0.33986673272273216);
    private static final Vec3 BURST_START = new Vec3(37.783523697378, 208.3484730237211, 0.712784806075);
    private static final int ROOF_Y = 233;
    private static final int WALL_X = -4;

    @Test
    void aWindBurstStopsAtTheRoofAndThenTheWall() throws Exception {
        try (var f = new JavaTickFixture()) {
            barrierRoom(f, true);
            f.place(BURST_START, Vec3.ZERO);
            f.velocity(BURST_MOTION);
            f.explosion(BURST_PUSH);
            double crashBefore = crashViolations(f);
            Vec3 burst = BURST_MOTION.add(BURST_PUSH);
            Vec3 first = new Vec3(BURST_START.x + burst.x, ROOF_Y - (double) 1.8F, BURST_START.z + burst.z);
            PredictionResult roof = f.tick(first, false);
            assertTrue(exact(roof), describe(roof));
            Vec3 wall = new Vec3(WALL_X + 1.3, first.y + fall(0.0), first.z + burst.z * (double) 0.91F);
            PredictionResult stop = f.tick(wall, false);
            assertTrue(exact(stop), describe(stop));
            assertEquals(crashBefore, crashViolations(f));
            assertEquals(0.0, f.player.checkManager.getKnockbackHandler().getViolations());
        }
    }

    @Test
    void aWindBurstStoppedWhereNoRoofStandsFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            barrierRoom(f, false);
            f.place(BURST_START, Vec3.ZERO);
            f.velocity(BURST_MOTION);
            f.explosion(BURST_PUSH);
            Vec3 burst = BURST_MOTION.add(BURST_PUSH);
            PredictionResult roof =
                    f.tick(new Vec3(BURST_START.x + burst.x, ROOF_Y - (double) 1.8F, BURST_START.z + burst.z), false);
            assertFalse(roof.isExempt(), describe(roof));
            assertFalse(roof.getFlags().isEmpty(), describe(roof));
            assertTrue(f.player.checkManager.getKnockbackHandler().getViolations() > 0.0);
        }
    }

    /** A barrier wall at {@link #WALL_X} and, when {@code roofed}, a barrier roof at {@link #ROOF_Y} over the burst. */
    private static void barrierRoom(JavaTickFixture f, boolean roofed) {
        for (int x = -1; x <= 2; x++) {
            for (int z = -1; z <= 1; z++) f.player.compensatedWorld.ensureValidationChunkLoaded(x, z);
        }
        int barrier = DataTables.defaults().registry().block("minecraft:barrier").defaultState();
        for (int z = -3; z <= 3; z++) {
            for (int y = ROOF_Y - 5; y <= ROOF_Y; y++) f.player.compensatedWorld.updateBlock(new BlockPos(WALL_X, y, z), barrier);
            if (!roofed) continue;
            for (int x = WALL_X; x <= 40; x++) f.player.compensatedWorld.updateBlock(new BlockPos(x, ROOF_Y, z), barrier);
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /** Stone under the ground launch's path and the chunks it crosses. */
    private static void groundUnder(JavaTickFixture f) {
        for (int x = 0; x <= 2; x++) {
            for (int z = 0; z <= 3; z++) f.player.compensatedWorld.ensureValidationChunkLoaded(x, z);
        }
        for (int x = 0; x <= 40; x++) {
            for (int z = 0; z <= 45; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static void initializeBorder(JavaTickFixture f, double centerX, double centerZ, double size) {
        var packet = new ClientboundInitializeBorder(centerX, centerZ, size, size, 0L, 29_999_984);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.INITIALIZE_BORDER, packet, false);
        f.player.checkManager.getWorldBorder().onInitializeBorder(event, f.player, packet);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static double crashViolations(JavaTickFixture f) {
        return f.player.checkManager.getListener(CrashF.class).getViolations();
    }
}
