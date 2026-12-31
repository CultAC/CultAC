package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client sinks through a cobweb while its box touches falling water on one side and falling lava on another.
 * Entity#updateInWaterStateAndDoFluidPushing (1.21.11) and EntityFluidInteraction#applyCurrentTo (26.2, 26.3) push it
 * down by the water's current and then by the lava's, which grows to the minimum push for a client standing still.
 */
class JavaLavaBesideWaterCurrentTest {
    private static final double SINK = -0.08 / 16.0;
    private static final double WATER = -0.014;
    private static final double MINIMUM_PUSH = -0.0045000000000000005;
    private static final double STUCK_Y = 0.05F;
    private static final double X = 0.72;
    private static final double Z = 0.72;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void bothCurrentsPushTheSinkingClient(ClientVersion version) throws Exception {
        try (var f = sinking(version, true)) {
            for (int tick = 0; tick < 3; tick++) {
                PredictionResult result = sink(f, SINK + WATER + MINIMUM_PUSH);
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSecondLavaPushStillFlags(ClientVersion version) throws Exception {
        try (var f = sinking(version, true)) {
            assertRejected(sink(f, SINK + WATER + 2 * MINIMUM_PUSH), "VerticalOffset");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theLavaPushWithoutLavaStillFlags(ClientVersion version) throws Exception {
        try (var f = sinking(version, false)) {
            assertRejected(sink(f, SINK + WATER + MINIMUM_PUSH), "VerticalOffset");
        }
    }

    /** Three ticks into the cobweb, whose multiplier zeroes deltaMovement each tick. */
    private static JavaTickFixture sinking(ClientVersion version, boolean lava) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var registry = DataTables.defaults().registry();
        for (int x = -1; x <= 2; x++) {
            for (int z = -1; z <= 2; z++) set(f, x, z, BlockIds.STONE.defaultState());
        }
        set(f, 0, 0, BlockIds.COBWEB.defaultState());
        set(f, 1, 0, registry.with(BlockIds.WATER.defaultState(), "level", "8"));
        set(f, 0, 1, lava ? registry.with(BlockIds.LAVA.defaultState(), "level", "8") : BlockIds.AIR.defaultState());
        set(f, 1, 1, BlockIds.AIR.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        double push = WATER + (lava ? MINIMUM_PUSH : 0.0);
        f.place(new Vec3(X, FLOOR_Y + 0.5, Z), new Vec3(0, SINK, 0));
        double free = SINK + push;
        PredictionResult entry = f.tick(new Vec3(X, f.player.y + free, Z), false);
        assertTrue(exact(entry), "entry " + describe(entry));
        PredictionResult first = sink(f, free * 0.8F + SINK + push);
        assertTrue(exact(first), "first " + describe(first));
        PredictionResult second = sink(f, free);
        assertTrue(exact(second), "second " + describe(second));
        return f;
    }

    private static PredictionResult sink(JavaTickFixture f, double delta) {
        return f.tick(new Vec3(X, f.player.y + delta * STUCK_Y, Z), false);
    }

    private static void set(JavaTickFixture f, int x, int z, int state) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), state);
    }
}
