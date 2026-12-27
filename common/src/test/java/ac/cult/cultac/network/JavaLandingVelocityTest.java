package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The velocity a landing leaves when more than one starting velocity explains the move that ends in it. */
class JavaLandingVelocityTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double SNOW_TOP = FLOOR_Y + 0.625;
    private static final double LEDGE = FLOOR_Y + 1;
    private static final double[] FALLS = {-0.7, -0.45};
    private static final double DROP = 0.25;
    /** LivingEntity#travelInWater's moveRelative of the forward key. */
    private static final double INPUT = 0.98F * 0.02F;

    /**
     * A player sinking in water along a ledge lands on the snow below it and steps up. The move also fits a rise from
     * LivingEntity#jumpOutOfFluid, but the client landed, so the next tick starts from no vertical velocity.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aStepUpInWaterLeavesNoRise(ClientVersion version) throws Exception {
        try (var f = stepUp(version)) {
            PredictionResult walk = f.tick(new Vec3(0.5, LEDGE, 0.7 + INPUT + INPUT * 0.8F + INPUT), true);
            assertTrue(exact(walk), describe(walk));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aRiseFasterThanTheStepStillFlags(ClientVersion version) throws Exception {
        try (var f = stepUp(version)) {
            double rise = 0.3;
            assertRejected(
                    f.tick(new Vec3(0.5, LEDGE + rise, 0.7 + INPUT + INPUT * 0.8F + INPUT), false), "VerticalOffset");
        }
    }

    /** A client falls through lava onto slime at one of two speeds; each bounces with its own. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aSlimeBounceInLavaHoldsTheClientsOwnFall(ClientVersion version) throws Exception {
        for (double fall : FALLS) {
            try (var f = landInLava(version, BlockIds.SLIME_BLOCK.defaultState())) {
                double y = LEDGE + bounce(version, fall) * 0.5 - 0.02;
                PredictionResult result = f.tick(new Vec3(0.5, y, 0.5), false);
                assertTrue(exact(result), fall + " " + describe(result));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aSlimeBounceAboveBothFallsStillFlags(ClientVersion version) throws Exception {
        try (var f = landInLava(version, BlockIds.SLIME_BLOCK.defaultState())) {
            double y = LEDGE + bounce(version, FALLS[0]) * 0.5 - 0.02 + 0.35;
            assertRejected(f.tick(new Vec3(0.5, y, 0.5), false), "VerticalOffset");
        }
    }

    /** Stone leaves no bounce, whichever fall the client had. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void theSameRiseOffStoneFlags(ClientVersion version) throws Exception {
        try (var f = landInLava(version, BlockIds.STONE.defaultState())) {
            double y = LEDGE + bounce(version, FALLS[1]) * 0.5 - 0.02;
            assertRejected(f.tick(new Vec3(0.5, y, 0.5), false), "VerticalOffset");
        }
    }

    /** A player that walks along a wall off a ledge falls from the tick it leaves it, with nothing to land on. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aWalkOffALedgeAlongAWallKeepsFalling(ClientVersion version) throws Exception {
        try (var walk = new WallWalk(version)) {
            for (int tick = 0; tick < 3; tick++) walk.assertFalls();
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aFallAlongAWallThatRestartsFlags(ClientVersion version) throws Exception {
        try (var walk = new WallWalk(version)) {
            walk.fall = 0.0;
            assertRejected(walk.airborne(), "VerticalOffset");
        }
    }

    /** SlimeBlock#bounceUp, from 26.2 Entity#restituteMovementAfterCollisions with slime's restitution of 1. */
    private static double bounce(ClientVersion version, double fall) {
        if (version.isOlderThan(ClientVersion.V_26_2)) return -fall;
        double portion = -DROP / fall;
        return (portion * 0.08 - fall) * (1.0 + portion * (0.98F - 1.0));
    }

    private static JavaTickFixture landInLava(ClientVersion version, int floor) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                set(f, x, FLOOR_Y, z, floor);
                for (int y = 1; y <= 4; y++) set(f, x, FLOOR_Y + y, z, BlockIds.LAVA.defaultState());
            }
        }
        settle(f);
        f.place(new Vec3(0.5, LEDGE + DROP, 0.5), Vec3.ZERO);
        f.player
                .checkManager
                .getSimulationProcessor()
                .seedStartingVelocities(List.of(new Vec3(0, FALLS[0], 0), new Vec3(0, FALLS[1], 0)));
        PredictionResult landing = f.tick(new Vec3(0.5, LEDGE, 0.5), true);
        assertTrue(exact(landing), describe(landing));
        return f;
    }

    private static JavaTickFixture stepUp(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.water(new BlockPos(-3, FLOOR_Y, -3), new BlockPos(3, FLOOR_Y + 1, 3));
        var registry = DataTables.defaults().registry();
        set(f, 0, FLOOR_Y, 0, registry.with(registry.block("minecraft:snow").defaultState(), "layers", "6"));
        set(f, 0, FLOOR_Y, 1, BlockIds.STONE.defaultState());
        settle(f);
        double sink = -0.2;
        double nextSink = sink * 0.8F - 0.005;
        double y = SNOW_TOP - nextSink / 2;
        f.place(new Vec3(0.5, y - sink, 0.7), new Vec3(0, sink, 0));
        f.input(FORWARD);
        var against = new ServerboundMovePlayer(0.5, y, 0.7, 0.0F, 0.0F, false, true, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, against), f.player, against);
        f.tickEnd();
        PredictionResult sinking =
                f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertTrue(exact(sinking), describe(sinking));
        PredictionResult step = f.tick(new Vec3(0.5, LEDGE, 0.7 + INPUT), true);
        assertTrue(exact(step), describe(step));
        return f;
    }

    private static void set(JavaTickFixture f, int x, int y, int z, int state) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), state);
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /** A client walking along +x, pressed against a wall on +z, that has just moved past the ledge it stood on. */
    private static final class WallWalk implements AutoCloseable {
        final JavaTickFixture f;
        private final double airInput;
        private Vec3 at = new Vec3(1.2, LEDGE, 0.7);
        /** The x of deltaMovement after LivingEntity#travelInAir's friction, which it reads before the move. */
        private double carried;

        double fall = JavaTickFixture.RESTING_Y;

        WallWalk(ClientVersion version) throws Exception {
            f = new JavaTickFixture(ProtocolVersion.MODEL, version);
            for (int x = -2; x <= 6; x++) {
                if (x <= 0) set(f, x, FLOOR_Y, 0, BlockIds.STONE.defaultState());
                for (int y = 0; y <= 4; y++) set(f, x, FLOOR_Y + y, 1, BlockIds.STONE.defaultState());
            }
            settle(f);
            f.player.xRot = -45.0F;
            f.place(at, new Vec3(0.0, JavaTickFixture.RESTING_Y, 0.0));
            f.player.onGround = f.player.lastOnGround = true;
            f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
            f.input(FORWARD);
            airInput = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, -45.0F).x;
            double groundInput = ClientMoveInput.of(f, FORWARD, 1.0F, 0.1F, -45.0F).x;
            for (int tick = 0; tick < 3; tick++) {
                boolean ledge = tick < 2;
                assertExact(move(carried + groundInput, ledge ? 0.0 : fall, 0.6F * 0.91F, ledge));
            }
        }

        void assertFalls() {
            assertExact(airborne());
        }

        /** LivingEntity#travelInAir after the tick before: gravity and drag, then the move. */
        PredictionResult airborne() {
            fall = (fall - 0.08) * (double) 0.98F;
            return move(carried + airInput, fall, 0.91F, false);
        }

        private PredictionResult move(double x, double y, float friction, boolean onGround) {
            carried = x * friction;
            at = at.add(x, y, 0.0);
            var packet = new ServerboundMovePlayer(at.x, at.y, at.z, -45.0F, 0.0F, onGround, true, true, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
            f.tickEnd();
            return f.player.checkManager.getSimulationProcessor().getLastPrediction();
        }

        private static void assertExact(PredictionResult result) {
            assertTrue(exact(result), describe(result));
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
