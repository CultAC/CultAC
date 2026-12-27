package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

class JavaClimbPlumeTest {
    private static final double RISE = 0.1;
    private static final double CLIMB = (0.2 - 0.08) * 0.98F;
    private static final double LAUNCHED = CLIMB + 0.2F;
    private static final double NO_CLIMB = (RISE - 0.08) * 0.98F + 0.2F;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 1.25, 0.5);

    @Test
    void jumpOnVineReplacesTravelYBeforeThePlumeAddsItsImpulse() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 at = rise(f, true);
            for (int i = 0; i < 3; i++) {
                at = at.add(0, LAUNCHED, 0);
                assertExact(f.tick(at, false));
            }
            // Feet left the vine on the last move. Only the plume remains.
            assertExact(f.tick(at.add(0, (LAUNCHED - 0.08) * 0.98F + 0.2F, 0), false));
        }
    }

    @Test
    void theLaunchCapTestsOnlyTheCarryAfterClimbing() throws Exception {
        // Ordinary drag leaves (0.55 - 0.08) * 0.98F above the one-water cap. The climb leaves less.
        try (var f = new JavaTickFixture()) {
            Vec3 at = rise(f, true, 0.55);
            var carried = f.player.checkManager.getSimulationProcessor().getValidPlayerStartingVels();
            assertEquals(1, carried.size());
            assertEquals(LAUNCHED, carried.iterator().next().y, 1.0E-12);
            assertExact(f.tick(at.add(0, LAUNCHED, 0), false));
        }
    }

    @Test
    void aMotionPacketReplacesTheCombinedCarry() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 at = rise(f, true);
            f.pongThrough(f.velocity(new Vec3(0, 0.05, 0)));
            assertExact(f.tick(at.add(0, 0.05, 0), false));
            assertEquals(0, f.player.checkManager.getKnockbackHandler().violations);
        }
    }

    @Test
    void rejectsAnExtraRiseAndPartialOrMissingImpulses() throws Exception {
        for (double dy : new double[] {LAUNCHED + 0.01, LAUNCHED - 0.01, CLIMB, NO_CLIMB}) {
            try (var f = new JavaTickFixture()) {
                Vec3 at = rise(f, true);
                assertRejected(f.tick(at.add(0, dy, 0), false), "VerticalOffset");
            }
        }
    }

    @Test
    void withoutJumpOrWallThePlumeActsOnOrdinaryTravel() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 at = rise(f, false);
            assertExact(f.tick(at.add(0, NO_CLIMB, 0), false));
        }
        try (var f = new JavaTickFixture()) {
            Vec3 at = rise(f, false);
            assertRejected(f.tick(at.add(0, LAUNCHED, 0), false), "VerticalOffset");
        }
    }

    private static Vec3 rise(JavaTickFixture f, boolean jump) {
        return rise(f, jump, RISE);
    }

    private static Vec3 rise(JavaTickFixture f, boolean jump, double dy) {
        var world = f.player.compensatedWorld;
        int erupting = BlockProps.POTENT_SULFUR_STATE.with(BlockIds.POTENT_SULFUR.defaultState(), 3);
        world.updateBlock(new BlockPos(0, FLOOR_Y - 1, 0), erupting);
        world.updateBlock(new BlockPos(0, FLOOR_Y, 0), BlockIds.WATER.defaultState());
        world.updateBlock(new BlockPos(0, FLOOR_Y + 1, 0), BlockIds.VINE.defaultState());
        for (int i = 0; i < 3; i++) world.removeInvalidPistonLikeStuff(0);
        f.place(START, new Vec3(0, dy, 0));
        f.input(new ServerboundPlayerInput(false, false, false, false, jump, false, false));
        Vec3 at = START.add(0, dy, 0);
        assertExact(f.tick(at, false));
        return at;
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
