package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A client rising out of a sheet of level 4 lava, whose surface is the block Y plus 0.44444445F. 1.21.2 to 1.21.11's
 * Entity#updateFluidHeightAndDoFluidPushing adds the two in float and compares the sum with the deflated box's minY;
 * 26.1's EntityFluidInteraction#update adds them in double. Between the two sums the old client is out of the lava and
 * the new one is in it.
 */
class JavaLavaSurfaceExitTest {
    /** The deflated minY lies above the float surface and below the double one. */
    private static final double BETWEEN_SUMS = FLOOR_Y + 0.4434432D;
    /** The deflated minY lies below both sums. */
    private static final double BELOW_FLOAT_SUM = FLOOR_Y + 0.4434420D;

    private static final double RISE = 0.02D;
    private static final double GRAVITY = 0.08D;

    @Test
    void anOldClientBetweenTheSumsTravelsInAir() throws Exception {
        assertTrue(exact(secondTick(ClientVersion.V_1_21_11, BETWEEN_SUMS, airVelocity())));
    }

    @Test
    void anOldClientBetweenTheSumsDoesNotTravelInLava() throws Exception {
        assertFalse(exact(secondTick(ClientVersion.V_1_21_11, BETWEEN_SUMS, lavaVelocity())));
    }

    @Test
    void anOldClientBelowTheFloatSumTravelsInLava() throws Exception {
        PredictionResult result = secondTick(ClientVersion.V_1_21_11, BELOW_FLOAT_SUM, lavaVelocity());
        assertTrue(exact(result), describe(result));
        assertFalse(exact(secondTick(ClientVersion.V_1_21_11, BELOW_FLOAT_SUM, airVelocity())));
    }

    @Test
    void aNewClientBetweenTheSumsTravelsInLava() throws Exception {
        PredictionResult result = secondTick(ClientVersion.V_26_3, BETWEEN_SUMS, lavaVelocity());
        assertTrue(exact(result), describe(result));
        assertFalse(exact(secondTick(ClientVersion.V_26_3, BETWEEN_SUMS, airVelocity())));
    }

    /** LivingEntity#travelInAir: gravity, then the 0.98F drag. */
    private static double airVelocity() {
        return (RISE - GRAVITY) * (double) 0.98F;
    }

    /** LivingEntity#travelInLava in shallow lava, rising: 0.8F drag, getFluidFallingAdjustedMovement, gravity / 4. */
    private static double lavaVelocity() {
        return RISE * (double) 0.8F - GRAVITY / 16.0D - GRAVITY / 4.0D;
    }

    /** Rises by {@link #RISE} from {@code y}, then moves by {@code velocity}; the second tick's prediction. */
    private static PredictionResult secondTick(ClientVersion client, double y, double velocity) throws Exception {
        try (var f = new JavaTickFixture()) {
            setField(CultPlayer.class, f.player, "resolvedClientVersion", client);
            int lava = DataTables.defaults().registry().with(BlockIds.LAVA.defaultState(), "level", "4");
            for (int x = -8; x <= 8; x++) {
                for (int z = -8; z <= 8; z++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), lava);
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            Vec3 position = new Vec3(0.5, y, 0.5);
            f.place(position, new Vec3(0.0, RISE, 0.0));
            position = position.add(0.0, RISE, 0.0);
            PredictionResult first = f.tick(position, false);
            assertTrue(exact(first), client + " first tick: " + describe(first));
            return f.tick(position.add(0.0, velocity, 0.0), false);
        }
    }
}
