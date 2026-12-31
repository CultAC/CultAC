package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.misc.ClientBrand;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A lava current ends between two ticks. Forge 1.21.11's Entity#updateFluidHeightAndDoFluidPushing pushes by every fluid
 * the entity touches, whichever tag it is asked for, so the water push of LivingEntity#checkFallDamage adds lava's
 * current after the move, and half of it is left in the next one.
 */
class ForgeLavaCurrentTest {
    private static final double PUSH = 0.0023333333333333335;
    /** LivingEntity#travelInLava's moveRelative(0.02F) on a forward input. */
    private static final double INPUT = (double) 0.98F * (double) 0.02F;

    private static final BlockPos SOURCE = new BlockPos(0, FLOOR_Y, 0);
    private static final double FROM = 0.9;

    @Test
    void halfThePushAfterTheMoveIsCarried() throws Exception {
        try (var f = wading("forge")) {
            double velocity = settle(f, true);
            assertExact(end(f, velocity));
        }
    }

    @Test
    void aWholePushAfterTheMoveFlags() throws Exception {
        try (var f = wading("forge")) {
            double velocity = settle(f, true);
            assertFlags(end(f, velocity + PUSH));
        }
    }

    @Test
    void onlyForgesEntityPushesAfterTheMove() throws Exception {
        try (var f = wading("vanilla")) {
            assertExact(end(f, settle(f, false)));
        }
        try (var f = wading("vanilla")) {
            double velocity = settle(f, false);
            assertFlags(end(f, velocity + PUSH / 2));
        }
    }

    private double x;

    /** One tick with the current; the velocity it leaves, with the push after the move or without. */
    private double settle(JavaTickFixture f, boolean pushedAgain) {
        double move = PUSH + 0.01 + INPUT;
        x = FROM + move;
        assertExact(f.tick(new Vec3(x, FLOOR_Y, 0.5), true));
        return (move + (pushedAgain ? PUSH : 0.0)) * 0.5;
    }

    /** The source is gone before the tick that moves by {@code velocity} and the input. */
    private PredictionResult end(JavaTickFixture f, double velocity) {
        f.player.compensatedWorld.updateBlock(SOURCE, BlockIds.AIR.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        x += velocity + INPUT;
        return f.tick(new Vec3(x, FLOOR_Y, 0.5), true);
    }

    private static JavaTickFixture wading(String brand) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
        f.player.checkManager.getCheck(ClientBrand.class).restore(brand);
        for (int block = 0; block <= 1; block++) {
            for (int side = -1; side <= 1; side += 2) {
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(block, FLOOR_Y, side), BlockIds.STONE.defaultState());
            }
        }
        f.player.compensatedWorld.updateBlock(new BlockPos(-1, FLOOR_Y, 0), BlockIds.STONE.defaultState());
        f.player.compensatedWorld.updateBlock(SOURCE, BlockIds.LAVA.defaultState());
        f.player.compensatedWorld.updateBlock(
                new BlockPos(1, FLOOR_Y, 0),
                DataTables.defaults().registry().with(BlockIds.LAVA.defaultState(), "level", "2"));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = -90;
        f.player.yRot = 0;
        f.place(new Vec3(FROM, FLOOR_Y, 0.5), new Vec3(0.01, 0, 0));
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
        return f;
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    private static void assertFlags(PredictionResult result) {
        assertFalse(result.isExempt(), describe(result));
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }
}
