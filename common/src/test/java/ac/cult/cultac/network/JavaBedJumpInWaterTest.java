package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A client sinks onto a bed under water and holds jump. BedBlock#bounceUp turns the sink into a rise, and
 * LivingEntity#aiStep runs jumpInLiquid off the bed too, because the water is deep. The engine models the bounce without
 * that impulse; the next tick carries the whole rise the position shows.
 */
class JavaBedJumpInWaterTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final Vec3 BED = new Vec3(0.5, FLOOR_Y + 0.5625D, 0.5);
    private static final double SINK = -0.1D;
    private static final double RISE = swim(-SINK * 0.66F) + 0.04F;

    @Test
    void theJumpOffTheBedIsPartOfTheNextRise() throws Exception {
        try (var f = risen()) {
            PredictionResult next = f.tick(BED.add(0.0, RISE + swim(RISE) + 0.04F, 0.0), false);
            assertTrue(exact(next), describe(next));
        }
    }

    @Test
    void aFasterRiseFlags() throws Exception {
        try (var f = risen()) {
            assertRejected(f.tick(BED.add(0.0, RISE + swim(RISE) + 0.04F + 0.02D, 0.0), false), "VerticalOffset");
        }
    }

    /** The client after the first tick it rises off the bed. */
    private static JavaTickFixture risen() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        f.water(new BlockPos(-4, FLOOR_Y, -4), new BlockPos(4, FLOOR_Y + 5, 4));
        int bed = DataTables.defaults().registry().block("minecraft:white_bed").defaultState();
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), bed);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(BED.add(0.0, 0.05D, 0.0), new Vec3(0.0, SINK, 0.0));
        f.input(NONE);
        PredictionResult landing = f.tick(BED, true);
        assertTrue(exact(landing), "landing: " + describe(landing));
        f.input(JUMP);
        PredictionResult rise = f.tick(BED.add(0.0, RISE, 0.0), false);
        assertTrue(exact(rise), "rise: " + describe(rise));
        return f;
    }

    /** LivingEntity#travelInWater after a move of {@code y}. */
    private static double swim(double y) {
        return y * 0.8F - 0.08D / 16.0D;
    }
}
