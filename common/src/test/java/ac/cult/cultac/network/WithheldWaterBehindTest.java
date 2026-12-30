package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Entity#baseTick reads the water of a refused bucket at the position the tick starts from. A falling client whose box
 * the travel then takes out of the water still loses speed to it in LivingEntity#travelInWater.
 */
class WithheldWaterBehindTest {
    private static final double FALL = -0.15;
    private static final double SPEED = 0.19;
    private static final double INTO_THE_WATER = 0.03;
    private static final BlockPos WATER = new BlockPos(1, FLOOR_Y + 3, 1);

    @ParameterizedTest
    @CsvSource({"-1, 0", "1, 0", "0, -1", "0, 1"})
    void theWaterLeftBehindSlowsTheFall(int x, int z) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            Vec3 left = leaveTheWater(f, x, z, true);
            PredictionResult result = f.tick(slowed(left, x, z), false);
            assertTrue(exact(result), describe(result));
        }
    }

    @ParameterizedTest
    @CsvSource({"-1, 0", "1, 0", "0, -1", "0, 1"})
    void theSameFallWithoutWaterFlags(int x, int z) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            Vec3 left = leaveTheWater(f, x, z, false);
            assertRejected(f.tick(slowed(left, x, z), false), "VerticalOffset");
        }
    }

    /** Falls along (x, z) out of the block of {@link #WATER}, whose side the box starts in. */
    private static Vec3 leaveTheWater(JavaTickFixture f, int x, int z, boolean water) {
        double reach = 0.5 + 0.3 - INTO_THE_WATER;
        Vec3 start = new Vec3(1.5 + x * reach, FLOOR_Y + 3.4, 1.5 + z * reach);
        Vec3 velocity = new Vec3(x * SPEED, FALL, z * SPEED);
        f.place(start, velocity);
        if (water) f.player.compensatedWorld.holdClientOnly(WATER, BlockIds.WATER.defaultState(), 1);
        Vec3 end = start.add(velocity);
        PredictionResult result = f.tick(end, false);
        assertTrue(exact(result), describe(result));
        return end;
    }

    private static Vec3 slowed(Vec3 from, int x, int z) {
        double speed = SPEED * 0.8F;
        return from.add(x * speed, FALL * 0.8F - 0.08 / 16.0, z * speed);
    }
}
