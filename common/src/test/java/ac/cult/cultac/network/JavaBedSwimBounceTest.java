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
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A sprint-swimmer dives onto a bed under water and swims up again. Player#travel pulls the vertical delta toward the
 * look before Entity#move clips it at the bed, BedBlock#bounceUp reverses the whole pulled delta at 0.66F, and
 * LivingEntity#travelInWater slows it by 0.8F; every later pull starts from that velocity.
 */
class JavaBedSwimBounceTest {
    private static final ServerboundPlayerInput SWIM =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final float YAW = -90.0F;
    private static final double BED_TOP = FLOOR_Y + 0.5625;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void theSwimmerRisesFromTheBedWithTheBounceOfItsPulledDelta(ClientVersion version) throws Exception {
        try (var f = pool(version)) {
            new Dive(f).run(0.0);
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void aHigherRiseFlags(ClientVersion version) throws Exception {
        try (var f = pool(version)) {
            assertRejected(new Dive(f).run(0.06), "VerticalOffset");
        }
    }

    private static final class Dive {
        private final JavaTickFixture f;
        private final Vec3 input;
        private double x = 0.5;
        private double y = FLOOR_Y + 1.3;
        private double velocityX;
        private double velocityY;

        Dive(JavaTickFixture f) {
            this.f = f;
            this.input = ClientMoveInput.of(f, SWIM, 1.0F, 0.02F, YAW);
        }

        /** Dives until the bed stops the swimmer, then rises six ticks; the last one by {@code extraY} more. */
        PredictionResult run(double extraY) {
            f.player.yRot = 60.0F;
            boolean landed = false;
            for (int tick = 0; tick < 30 && !landed; tick++) {
                landed = swim();
                PredictionResult result = f.tick(new Vec3(x, y, 0.5), landed);
                assertTrue(exact(result), "dive " + tick + " " + describe(result));
            }
            assertTrue(landed, "the dive never reached the bed");
            f.player.yRot = -30.0F;
            for (int tick = 0; tick < 5; tick++) {
                assertTrue(!swim(), "landed again");
                PredictionResult result = f.tick(new Vec3(x, y, 0.5), false);
                assertTrue(exact(result), "rise " + tick + " " + describe(result));
            }
            swim();
            return f.tick(new Vec3(x, y + extraY, 0.5), false);
        }

        private boolean swim() {
            double lookY =
                    ReachUtils.getLook(f.player, YAW, f.player.yRot).getY();
            double deltaY = velocityY + (lookY - velocityY) * (lookY < -0.2 ? 0.085 : 0.06);
            double deltaX = velocityX + input.x;
            x += deltaX;
            velocityX = deltaX * 0.9F;
            boolean landed = y + deltaY < BED_TOP;
            y = landed ? BED_TOP : y + deltaY;
            velocityY = (landed ? -deltaY * 0.66F : deltaY) * 0.8F;
            return landed;
        }
    }

    /** Water over a floor of beds, the player swimming in it. */
    private static JavaTickFixture pool(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var registry = DataTables.defaults().registry();
        int bed = registry.with(registry.block("minecraft:green_bed").defaultState(), "part", "head");
        f.water(new BlockPos(-4, FLOOR_Y + 1, -4), new BlockPos(12, FLOOR_Y + 6, 4));
        for (int x = -4; x <= 12; x++) {
            for (int z = -4; z <= 4; z++) f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), bed);
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = YAW;
        f.place(new Vec3(0.5, FLOOR_Y + 1.3, 0.5), Vec3.ZERO);
        f.input(SWIM);
        f.command(PlayerCommandAction.START_SPRINTING);
        return f;
    }
}
