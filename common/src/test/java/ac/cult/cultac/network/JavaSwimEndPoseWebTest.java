package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client swimming below cobwebs whose water the server turns to air. Player#updatePlayerPose grows the pose at the
 * end of the tick whose Entity#updateSwimming ends the swim, the next LivingEntity#aiStep ends in the grown box and
 * finds the web, and the Entity#move after it takes the web's multiplier.
 */
class JavaSwimEndPoseWebTest {
    private static final ServerboundPlayerInput SPRINT_FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final double FRICTION = 0.6F * 0.91F;
    private static final double SPRINT = (double) 0.98F * (double) 0.13F;
    /** LocalPlayer#modifyInput for a client Entity#isVisuallyCrawling. */
    private static final double CRAWL = (double) (0.98F * 0.3F) * (double) 0.13F;
    /** WebBlock#entityInside. */
    private static final double STUCK = 0.25;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_3"})
    void theWebAboveTheSwimSlowsTheSecondMoveOutOfIt(ClientVersion version) throws Exception {
        try (var f = swimmingBelowWebs(version)) {
            var walk = outOfTheSwim(f);
            assertExact(f.tick(walk.stuck(), true));
            assertExact(f.tick(walk.stuck(), true));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_3"})
    void moreThanTheUnslowedMoveFlags(ClientVersion version) throws Exception {
        try (var f = swimmingBelowWebs(version)) {
            var walk = outOfTheSwim(f);
            Vec3 free = walk.next(SPRINT);
            PredictionResult result = f.tick(free.add(0, 0, 0.08), true);
            assertFalse(result.isExempt(), describe(result));
            assertFalse(result.isExempt(), describe(result));
            assertFalse(result.getFlags().isEmpty(), describe(result));
        }
    }

    /** The first tick the engine knows out of the swim ends in the web, so every move after it is slowed. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_3"})
    void anUnslowedMoveAfterTheSwimIsKnownToHaveEndedFlags(ClientVersion version) throws Exception {
        try (var f = swimmingBelowWebs(version)) {
            var walk = outOfTheSwim(f);
            assertExact(f.tick(walk.stuck(), true));
            assertExact(f.tick(walk.stuck(), true));
            PredictionResult result = f.tick(walk.next(SPRINT), true);
            assertFalse(result.isExempt(), describe(result));
            assertFalse(result.getFlags().isEmpty(), describe(result));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_3"})
    void aSwimThatHoldsNeverMeetsTheWeb(ClientVersion version) throws Exception {
        try (var f = swimmingBelowWebs(version)) {
            for (int tick = 0; tick < 4; tick++) {
                PredictionResult result = f.tick(new Vec3(0.5, FLOOR_Y, 0.5), true);
                for (PredictionResult reality : result.getRealities())
                    assertNull(reality.getSimulationContext().getRequiredCurrentMoveStuckSpeed(), describe(result));
            }
        }
    }

    /** The crawling tick that ends the swim and the full input of the tick after it, both free of the web. */
    private static Walk outOfTheSwim(JavaTickFixture f) {
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 4; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), BlockIds.AIR.defaultState());
            }
        }
        var walk = new Walk();
        assertExact(f.tick(walk.next(CRAWL), true));
        assertExact(f.tick(walk.next(SPRINT), true));
        // The client has the air for certain once the block change's timing window closes.
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        return walk;
    }

    private static JavaTickFixture swimmingBelowWebs(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 4; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + 1, z), BlockIds.COBWEB.defaultState());
            }
        }
        f.water(new BlockPos(-2, FLOOR_Y, -2), new BlockPos(2, FLOOR_Y, 4));
        f.player.pose = Pose.SWIMMING;
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
        f.player.swimState.onClientTick(true, false, false);
        f.player.isSprinting = true;
        f.player.sprintState.onClientTick(true);
        f.input(SPRINT_FORWARD);
        return f;
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    /** A sprint along +z at yaw 0 on stone from rest. */
    private static final class Walk {
        double z = 0.5;
        double velocity;

        Vec3 next(double input) {
            z += velocity + input;
            velocity = (velocity + input) * FRICTION;
            return new Vec3(0.5, FLOOR_Y, z);
        }

        /** Entity#move scales the move by the stuck multiplier and zeroes the velocity. */
        Vec3 stuck() {
            z += (velocity + SPRINT) * STUCK;
            velocity = 0.0;
            return new Vec3(0.5, FLOOR_Y, z);
        }
    }
}
