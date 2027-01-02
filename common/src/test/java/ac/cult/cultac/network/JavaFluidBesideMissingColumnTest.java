package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A fall into water. From 26.1 EntityFluidInteraction#hasFluidAndLoaded finds no fluid while a column next to the body is
 * missing. The columns west of x -16 are not loaded.
 */
@Execution(ExecutionMode.SAME_THREAD)
class JavaFluidBesideMissingColumnTest {
    private static final double FALL = -0.3;
    private static final double IN_AIR = (FALL - 0.08) * 0.98F;
    private static final double IN_WATER = FALL * 0.8F - 0.005;
    private static final double BESIDE = -15.5;
    private static final double AWAY = -12.5;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_1", "V_26_2", "V_26_3"})
    void waterBesideAMissingColumnStopsNoFall(ClientVersion version) throws Exception {
        PredictionResult fall = secondTick(version, BESIDE, IN_AIR);
        assertTrue(exact(fall), describe(fall));
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void waterStopsTheFallOnceTheColumnIsThere(ClientVersion version) throws Exception {
        PredictionResult fall = secondTick(version, BESIDE, IN_WATER);
        assertTrue(exact(fall), describe(fall));
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void waterAwayFromTheMissingColumnStopsTheFall(ClientVersion version) throws Exception {
        PredictionResult fall = secondTick(version, AWAY, IN_AIR);
        assertFalse(exact(fall), describe(fall));
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void noFallBesideTheMissingColumnHovers(ClientVersion version) throws Exception {
        PredictionResult hover = secondTick(version, BESIDE, -0.05);
        assertFalse(exact(hover), describe(hover));
    }

    /** Entity#touchingUnloadedChunk asks ClientLevel#hasChunk, which answers true for a missing column. */
    @Test
    void anOlderClientIsInTheWaterBesideAMissingColumn() throws Exception {
        PredictionResult fall = secondTick(ClientVersion.V_1_21_11, BESIDE, IN_AIR);
        assertFalse(exact(fall), describe(fall));
    }

    /** The move after the first tick in the water. */
    private static PredictionResult secondTick(ClientVersion version, double x, double y) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            int blockX = (int) Math.floor(x);
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++)
                    for (int dy = 0; dy < 4; dy++)
                        f.player.compensatedWorld.updateBlock(
                                new BlockPos(blockX + dx, FLOOR_Y + dy, dz), BlockIds.WATER.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            Vec3 at = new Vec3(x, FLOOR_Y + 3.0, 0.5);
            f.place(at, new Vec3(0, FALL, 0));
            at = at.add(0, FALL, 0);
            PredictionResult first = f.tick(at, false);
            assertTrue(exact(first), describe(first));
            return f.tick(at.add(0, y, 0), false);
        }
    }
}
