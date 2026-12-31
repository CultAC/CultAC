package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A client that skips the first zero-vector Entity#move after its bounding box changes. After a teleport that sets no
 * velocity, its first tick keeps the onGround and the stuck speed multiplier from before the teleport, and the next tick
 * starts from them: it walks with ground acceleration, or spends the multiplier on its first fall. Both that tick and
 * the vanilla one raise no flag; anything further still flags, and so does the same after a correction.
 */
class TeleportSkippedZeroMoveTest {
    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 ABOVE_FLOOR = new Vec3(2.5, FLOOR_Y + 3, 2.5);
    private static final Vec3 FURTHER = new Vec3(3.5, FLOOR_Y + 3, 4.5);
    // WebBlock#entityInside: makeStuckInBlock(state, new Vec3(0.25, 0.05F, 0.25)).
    private static final double COBWEB_Y = 0.05F;
    // LpVec3 round-trip at scale one for one web-slowed fall.
    private static final double MOTION_Y = Math.round((1.0 + RESTING_Y * COBWEB_Y) * 16383.0) / 16383.0 - 1.0;
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final double JUMP_POWER = 0.42F;

    @Test
    void droppingTheConfirmedMotionOnTheFollowingFallFlags() throws Exception {
        try (var f = inCobweb()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            assertClean(move(f, ABOVE_FLOOR, false), "accept tick");
            f.pongThrough(f.velocity(new Vec3(0, MOTION_Y, 0)));
            Vec3 at = ABOVE_FLOOR.add(0, MOTION_Y, 0);
            assertClean(move(f, at, false), "motion");
            var dropped = move(f, at.add(0, RESTING_Y, 0), false);
            assertTrue(dropped.hasEffectiveFlags(), describe(dropped));
            assertEquals(-MOTION_Y * 0.98F, dropped.getOffset(), 1e-10);
        }
    }

    @Test
    void aKeptMultiplierScalesConfirmedMotionAndClearsItsCarry() throws Exception {
        try (var f = inCobweb()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            assertClean(move(f, ABOVE_FLOOR, true), "held ground");
            double motion = -4096.0 / 16383.0;
            f.pongThrough(f.velocity(new Vec3(0, motion, 0)));
            Vec3 at = ABOVE_FLOOR.add(0, motion * COBWEB_Y, 0);
            assertClean(move(f, at, false), "scaled motion");
            assertClean(move(f, at.add(0, RESTING_Y, 0), false), "fall from rest");
        }
    }

    @Test
    void aSecondLateMultiplierFlags() throws Exception {
        try (var f = inCobweb()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            move(f, ABOVE_FLOOR, true);
            Vec3 at = ABOVE_FLOOR.add(0, RESTING_Y * COBWEB_Y, 0);
            assertClean(move(f, at, false), "late multiplier");
            assertFlags(move(f, at.add(0, RESTING_Y * COBWEB_Y, 0), false), "second late multiplier");
        }
    }

    @Test
    void anOlderClientsLateMultiplierFlags() throws Exception {
        try (var f = inCobweb(ProtocolVersion.V1_21_9, ClientVersion.V_1_21_9)) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            move(f, ABOVE_FLOOR, false);
            assertFlags(move(f, ABOVE_FLOOR.add(0, RESTING_Y * COBWEB_Y, 0), false), "late multiplier");
        }
    }

    @Test
    void aJumpAfterASecondHeldClaimWithoutTheGroundBeforeFlags() throws Exception {
        try (var f = onFloor()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            assertClean(move(f, ABOVE_FLOOR, false), "accept tick");
            f.teleport(FURTHER, new RelativeFlag(0));
            move(f, FURTHER, true);
            f.input(JUMP);
            assertFlags(move(f, FURTHER.add(0, JUMP_POWER, 0), false), "jump");
        }
    }

    private static JavaTickFixture onFloor() throws Exception {
        JavaTickFixture f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
        f.place(STANDING, Vec3.ZERO);
        f.tick(STANDING, true);
        return f;
    }

    private static JavaTickFixture inCobweb() throws Exception {
        return inCobweb(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
    }

    /** A client standing on the floor inside a cobweb, its last tick's move scaled by the web. */
    private static JavaTickFixture inCobweb(ProtocolVersion protocol, ClientVersion client) throws Exception {
        JavaTickFixture f = new JavaTickFixture(protocol, client);
        f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
        int cobweb = DataTables.defaults().registry().block("minecraft:cobweb").defaultState();
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), cobweb);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(STANDING, new Vec3(0, RESTING_Y, 0));
        f.tick(STANDING, true);
        f.tick(STANDING, true);
        f.tick(STANDING, true);
        return f;
    }

    private static PredictionResult move(JavaTickFixture f, Vec3 to, boolean onGround) {
        f.move(to, onGround);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    private static void assertClean(PredictionResult result, String tick) {
        assertFalse(result.isExempt(), tick + " " + describe(result));
        assertTrue(result.getFlags().isEmpty(), tick + " " + describe(result));
        assertTrue(result.getOffset() <= 1e-5, tick + " " + describe(result));
    }

    private static void assertFlags(PredictionResult result, String tick) {
        assertFalse(result.getFlags().isEmpty(), tick + " " + describe(result));
    }
}
