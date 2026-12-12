package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPredictionCarry;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client crouched in a one-block shaft presses one key for a single grounded tick and then mines the block
 * it stands on. Player#maybeBackOffFromEdge zeroes the mining tick's step while LivingEntity#travel has already added
 * that tick's input to deltaMovement, so the first falling tick moves the first tick's carry plus that input, times
 * friction, plus the crouched air input. Every start the first tick leaves reproduces the zeroed step.
 */
class JavaSneakMinedShaftFloorTest {

    @Test
    void theFallAfterOneForwardTickCarriesThatTicksInput() throws Exception {
        Shaft s = new Shaft(-53.877F);
        try (var f = s.settle(0.30000001192092896, 0.30000001192092896)) {
            f.input(new ServerboundPlayerInput(true, false, false, false, false, true, false));
            s.step(f, "press", 0.32374794838437587, 0.0, 0.31732966347747016, true);
            s.mineFloor(f);
            s.step(f, "mine", 0.32374794838437587, -0.07840000152587834, 0.31732966347747016, false);
            var carry = assertInstanceOf(
                    JavaPredictionCarry.class,
                    f.player.checkManager.getSimulationProcessor().getCurrentPredictionCarry());
            assertTrue(carry.states().size() <= 4, "mine: carried " + carry.states().size());
            s.step(f, "fall 1", 0.34854355178662466, -0.2336320060424768, 0.33542383211214527, false);
            s.step(f, "fall 2", 0.3758571386487151, -0.4641593749554431, 0.3553554562264304, false);
        }
    }

    @Test
    void movingTheUnsneakedAirInputOnTheFallIsRejected() throws Exception {
        Shaft s = new Shaft(245.14113F);
        try (var f = s.settle(0.30000001192092896, 0.30000001192092896)) {
            f.input(keys(false, true));
            s.step(f, "press", 0.31236080531141397, 0.0, 0.326675299016955, true);
            s.mineFloor(f);
            s.step(f, "mine", 0.31236080531141397, -0.07840000152587834, 0.326675299016955, false);
            // The carry plus the unsneaked right air input, 0.0196 at this yaw.
            PredictionResult fast = f.tick(
                    s.at(0.31236080531141397 + 0.018674, -0.2336320060424768, 0.326675299016955 + 0.040297), false);
            assertTrue(!exact(fast), describe(fast));
            JavaTickFixture.assertRejected(fast, "NoSneakSlow");
        }
    }

    private static ServerboundPlayerInput keys(boolean backward, boolean right) {
        return new ServerboundPlayerInput(false, backward, false, right, false, true, false);
    }

    /**
     * A one-block shaft at block (0, FLOOR_Y - 1, 0) and above, stone around it and under its floor block, open below
     * the floor block for four blocks. Positions are relative to the shaft's floor surface corner.
     */
    private record Shaft(float yaw) {
        Vec3 at(double px, double py, double pz) {
            return new Vec3(px, py + FLOOR_Y, pz);
        }

        JavaTickFixture settle(double px, double pz) throws Exception {
            var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
            for (int bx = -2; bx <= 2; bx++) {
                for (int bz = -2; bz <= 2; bz++) {
                    for (int by = -6; by <= 3; by++) {
                        boolean open = bx == 0 && bz == 0 && by != -1 && by >= -5;
                        block(f, bx, by, bz, open ? BlockIds.AIR.defaultState() : BlockIds.STONE.defaultState());
                    }
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.player.xRot = yaw;
            f.player.yRot = 90.0F;
            Vec3 start = at(px, 0.0, pz);
            f.place(start, Vec3.ZERO);
            f.input(new ServerboundPlayerInput(false, false, false, false, false, true, false));
            for (int tick = 0; tick < 2; tick++) {
                PredictionResult settled = f.tick(start, true);
                assertTrue(exact(settled), "settled: " + describe(settled));
            }
            return f;
        }

        void mineFloor(JavaTickFixture f) {
            block(f, 0, -1, 0, BlockIds.AIR.defaultState());
        }

        void step(JavaTickFixture f, String tick, double px, double py, double pz, boolean onGround) {
            PredictionResult result = f.tick(at(px, py, pz), onGround);
            assertTrue(exact(result), tick + ": " + describe(result));
        }

        private static void block(JavaTickFixture f, int bx, int by, int bz, int state) {
            f.player.compensatedWorld.updateBlock(new BlockPos(bx, by + FLOOR_Y, bz), state);
        }
    }
}
