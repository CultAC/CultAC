package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 26.3 client sneaks in still water while rising just over 0.04. LocalPlayer#aiStep runs
 * LivingEntity#goDownInWater, which subtracts 0.04 from deltaMovement y, before LivingEntity#aiStep zeroes a y under
 * 0.003, so the sink leaves no vertical movement.
 */
class JavaWaterSneakThresholdTest {
    private static final ServerboundPlayerInput SNEAK =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput IDLE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final double START_Y = FLOOR_Y + 1;
    private static final double SINK = 0.04F;
    // The sink leaves a y under the threshold.
    private static final double JUST_OVER_SINK = SINK + 0.0012;
    // The sink leaves a y over the threshold.
    private static final double OVER_SINK = SINK + 0.01;

    @Test
    void aSneakThatSinksUnderTheThresholdLeavesNoVerticalMovement() throws Exception {
        try (JavaTickFixture f = inWater(JUST_OVER_SINK, SNEAK)) {
            PredictionResult still = f.tick(new Vec3(0.5, START_Y, 0.5), false);
            assertTrue(exact(still), describe(still));
        }
    }

    @Test
    void aSneakOverTheThresholdOrNoSneakStillMovesVertically() throws Exception {
        try (JavaTickFixture f = inWater(JUST_OVER_SINK, SNEAK)) {
            PredictionResult faster = f.tick(new Vec3(0.5, START_Y - 0.01, 0.5), false);
            assertFalse(exact(faster), describe(faster));
        }
        try (JavaTickFixture f = inWater(OVER_SINK, SNEAK)) {
            PredictionResult still = f.tick(new Vec3(0.5, START_Y, 0.5), false);
            assertFalse(exact(still), describe(still));
        }
        try (JavaTickFixture f = inWater(OVER_SINK, SNEAK)) {
            PredictionResult sunk = f.tick(new Vec3(0.5, START_Y + (OVER_SINK - SINK), 0.5), false);
            assertTrue(exact(sunk), describe(sunk));
        }
        try (JavaTickFixture f = inWater(JUST_OVER_SINK, IDLE)) {
            PredictionResult still = f.tick(new Vec3(0.5, START_Y, 0.5), false);
            assertFalse(exact(still), describe(still));
        }
    }

    /** Floats in a column of still water one block above the floor, rising at {@code velocityY}. */
    private static JavaTickFixture inWater(double velocityY, ServerboundPlayerInput keys) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        for (int x = -1; x <= 1; x++)
            for (int z = -1; z <= 1; z++)
                for (int y = FLOOR_Y; y <= FLOOR_Y + 4; y++)
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.WATER.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(new Vec3(0.5, START_Y, 0.5), new Vec3(0.0, velocityY, 0.0));
        f.input(keys);
        return f;
    }
}
