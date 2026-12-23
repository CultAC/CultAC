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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client floats up in water with jump held, stopped by a ceiling, while Entity#getOnPosLegacy is a bed.
 * BedBlock#updateEntityMovementAfterFallOn bounces only a falling deltaMovement, so the rise the ceiling stops builds
 * up from tick to tick and shows once the ceiling is gone.
 */
class JavaBedCeilingFloatTest {
    private static final Vec3 UNDER_CEILING = new Vec3(0.5, FLOOR_Y + 2.5 - (double) 1.8F, 0.5);
    private static final int HELD_TICKS = 6;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void theHeldRiseBuildsUpOverTheBed(ClientVersion version) throws Exception {
        try (var f = underCeiling(version)) {
            double velocity = -0.005;
            for (int tick = 0; tick < HELD_TICKS; tick++) {
                PredictionResult held = f.tick(UNDER_CEILING, false);
                assertTrue(exact(held), "held " + tick + " " + describe(held));
                velocity = (velocity + 0.04F) * 0.8F - 0.005;
            }
            open(f);
            PredictionResult risen = f.tick(UNDER_CEILING.add(0, velocity + 0.04F, 0), false);
            assertTrue(exact(risen), "risen " + describe(risen));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void aRiseBeyondTheBuiltUpOneFlags(ClientVersion version) throws Exception {
        try (var f = underCeiling(version)) {
            for (int tick = 0; tick < HELD_TICKS; tick++) f.tick(UNDER_CEILING, false);
            open(f);
            assertRejected(f.tick(UNDER_CEILING.add(0, 0.25, 0), false), "VerticalOffset");
        }
    }

    private static JavaTickFixture underCeiling(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var registry = DataTables.defaults().registry();
        int bed = registry.with(registry.block("minecraft:red_bed").defaultState(), "part", "head");
        int slab = registry.with(registry.block("minecraft:stone_slab").defaultState(), "type", "top");
        f.water(new BlockPos(-3, FLOOR_Y + 1, -3), new BlockPos(3, FLOOR_Y + 4, 3));
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), bed);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 2, 0), slab);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.input(new ServerboundPlayerInput(false, false, false, false, true, false, false));
        f.place(UNDER_CEILING, new Vec3(0, -0.005, 0));
        return f;
    }

    private static void open(JavaTickFixture f) {
        f.water(new BlockPos(0, FLOOR_Y + 2, 0), new BlockPos(0, FLOOR_Y + 2, 0));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }
}
