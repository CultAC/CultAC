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

    private static final double WEB_Y = 0.05F;
    private static final double RISE_FROM = FLOOR_Y + 0.2;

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

    /**
     * While the water may still be there the slowed move also fits an unslowed one in water. Entity#move zeroed the
     * deltaMovement of the client it slowed, and the next move falls from rest.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aFallTheWebSlowedGoesOnFromRest(ClientVersion version) throws Exception {
        for (double rise = 0.03; rise < 0.06; rise += 0.0031) {
            try (var f = risingBelowWebs(version, rise)) {
                double y = slowedFall(f, rise);
                for (int tick = 0; tick < 3; tick++) {
                    y += fall(0.0) * WEB_Y;
                    PredictionResult result = f.tick(new Vec3(0.5, y, 0.5), false);
                    assertTrue(exact(result), rise + " " + describe(result));
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void hoveringInTheWebAfterASlowedFallFlags(ClientVersion version) throws Exception {
        try (var f = risingBelowWebs(version, 0.04)) {
            double y = slowedFall(f, 0.04);
            PredictionResult result = f.tick(new Vec3(0.5, y + 0.001, 0.5), false);
            assertFalse(result.isExempt(), describe(result));
            assertFalse(result.getFlags().isEmpty(), describe(result));
        }
    }

    /** The water goes under a rising swimmer: the last rise, the first fall, and the fall the web slows. */
    private static double slowedFall(JavaTickFixture f, double rise) {
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 4; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), BlockIds.AIR.defaultState());
            }
        }
        double y = RISE_FROM + rise;
        assertExact(f.tick(new Vec3(0.5, y, 0.5), false));
        double velocity = fall(rise);
        y += velocity;
        assertExact(f.tick(new Vec3(0.5, y, 0.5), false));
        y += fall(velocity) * WEB_Y;
        assertExact(f.tick(new Vec3(0.5, y, 0.5), false));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        return y;
    }

    /** LivingEntity#travelInAir's gravity and drag. */
    private static double fall(double velocity) {
        return (velocity - 0.08) * (double) 0.98F;
    }

    private static JavaTickFixture risingBelowWebs(ClientVersion version, double rise) throws Exception {
        var f = swimmingBelowWebs(version);
        f.player.yRot = -80;
        f.place(new Vec3(0.5, RISE_FROM, 0.5), new Vec3(0.0, rise, 0.0));
        // LocalPlayer#aiStep stops the sprint after Entity#updateSwimming read it.
        f.player.isSprinting = false;
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        return f;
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
