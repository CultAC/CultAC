package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Angle;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 26.3 client standing in a row of snow blocks with only the north side free, its box against the row's western
 * block: LocalPlayer#moveTowardsClosestSpace sets Z to -0.1, and walking backward and right then drives X into that
 * block, which Entity#collide clips to zero. The box touches the block, so the collision probe finds the clip on X.
 */
class InsideBlockWallContactTest {
    private static final ServerboundPlayerInput BACKWARD_RIGHT =
            new ServerboundPlayerInput(false, true, false, true, false, false, false);
    private static final float YAW = 734.0998F;
    private static final float PITCH = 46.34997F;
    private static final double CONTACT_X = 0.30000001192092896;
    private static final double START_Z = -2.9261382695242095;

    @Test
    void aPushAlongTheWallKeepsTheClippedInputOffAngle() throws Exception {
        try (var f = new JavaTickFixture()) {
            PredictionResult result = step(f, CONTACT_X);
            assertTrue(exact(result), describe(result));
            assertFalse(result.hasFlag(Angle.class), describe(result));
        }
    }

    @Test
    void aBoxClearOfTheWallMovesNoInputIntoIt() throws Exception {
        // The 1/65536 grid puts the box 3.05E-6 off the block, beyond the probe's 1.0E-7.
        try (var f = new JavaTickFixture()) {
            PredictionResult result = step(f, 19661.0 / 65536.0);
            assertTrue(result.hasFlag(Angle.class), describe(result));
        }
    }

    /** A standing tick, then the push tick once the snow is in place; the push replaces the carried Z. */
    private static PredictionResult step(JavaTickFixture f, double x) throws Exception {
        setField(CultPlayer.class, f.player, "resolvedClientVersion", ClientVersion.V_26_3);
        f.player.xRot = YAW;
        f.player.yRot = PITCH;
        Vec3 start = new Vec3(x, FLOOR_Y, START_Z);
        f.place(start, Vec3.ZERO);
        PredictionResult standing = f.tick(start, true);
        assertTrue(exact(standing), describe(standing));
        snow(f);
        f.input(BACKWARD_RIGHT);
        Vec3 input = ClientMoveInput.of(f, BACKWARD_RIGHT, 1.0F, 0.1F, YAW);
        assertTrue(input.x < 0, "the input drives X into the block");
        return f.tick(start.add(0.0, 0.0, -0.1 + input.z), true);
    }

    /** The engine's blocks at seq 8146, X shifted by -10974 and Y by +1: snow in the row, air to the north. */
    private static void snow(JavaTickFixture f) {
        int snow = DataTables.defaults().registry().block("minecraft:snow_block").defaultState();
        for (int x = -1; x <= 1; x++) {
            for (int z = -3; z <= -2; z++) f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), snow);
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }
}
