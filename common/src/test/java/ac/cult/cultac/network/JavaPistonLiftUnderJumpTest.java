package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A piston lifts the floor block under a jumping player. PistonMovingBlockEntity#moveCollidedEntities moves only a box
 * the block's sweep intersects, and its Entity#move leaves deltaMovement alone.
 */
class JavaPistonLiftUnderJumpTest {
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aJumpGoesOnOverTheLift(ClientVersion version) throws Exception {
        StringBuilder bad = new StringBuilder();
        for (int event = 0; event < 14; event++) {
            for (double x : new double[] {0.5, 1.2, 1.29, 1.31}) play(version, event, x, bad);
        }
        assertEquals("", bad.toString());
    }

    /**
     * From 26.3 the report follows the piston pass, so the same rise can be a fall the block lifted. The jump goes on
     * from its own speed all the same.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aJumpAcrossTheLiftKeepsItsArc(ClientVersion version) throws Exception {
        StringBuilder bad = new StringBuilder();
        for (int event = 0; event < 4; event++) {
            for (double x = 1.0; x < 2.4; x += 0.1) cross(version, event, x, bad);
        }
        assertEquals("", bad.toString());
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiseAboveTheArcFlags(ClientVersion version) throws Exception {
        for (double extra : new double[] {0.02, 0.1, 0.25}) {
            StringBuilder bad = new StringBuilder();
            cross(version, 1, 1.0, extra, bad);
            assertTrue(bad.toString().contains(" tick 3 "), extra + bad.toString());
        }
    }

    private static void cross(ClientVersion version, int event, double startX, StringBuilder bad) throws Exception {
        cross(version, event, startX, 0, bad);
    }

    /** {@code extra} is what the fourth tick rises above the jump's arc. */
    private static void cross(ClientVersion version, int event, double startX, double extra, StringBuilder bad)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var registry = DataTables.defaults().registry();
            int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "up");
            BlockPos base = new BlockPos(0, FLOOR_Y - 2, 0);
            f.player.compensatedWorld.updateBlock(base, piston);
            f.player.compensatedWorld.updateBlock(base.relative(Direction.UP), BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            double x = startX;
            double y = FLOOR_Y;
            double velocityX = -0.35;
            double velocityY = 0.42F;
            f.place(new Vec3(x, y, 0.5), new Vec3(velocityX, -0.08 * (double) 0.98F, 0));
            for (int tick = 0; tick < 6; tick++) {
                if (tick == event) JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, 1, piston);
                f.input(tick == 0 ? JUMP : NONE);
                x += velocityX;
                y += velocityY + (tick == 3 ? extra : 0);
                velocityX *= tick == 0 ? 0.6F * 0.91F : 0.91F;
                velocityY = (velocityY - 0.08) * (double) 0.98F;
                double top = FLOOR_Y + Math.min(1, 0.5 * Math.max(0, tick - event + 1));
                if (x - 0.3 < 1 && y < top) return;
                PredictionResult result = f.tick(new Vec3(x, y, 0.5), false);
                if (!exact(result)) {
                    bad.append("\nevent ").append(event).append(" x ").append(startX).append(" tick ").append(tick)
                            .append(" to ").append(x).append(',').append(y).append(' ')
                            .append(describe(result));
                    return;
                }
            }
        }
    }

    private static void play(ClientVersion version, int event, double x, StringBuilder bad) throws Exception {
        boolean reportsAfterPass = version.isNewerThanOrEquals(ClientVersion.V_26_3);
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var registry = DataTables.defaults().registry();
            int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "up");
            BlockPos base = new BlockPos(0, FLOOR_Y - 2, 0);
            f.player.compensatedWorld.updateBlock(base, piston);
            f.player.compensatedWorld.updateBlock(base.relative(Direction.UP), BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            boolean over = x - 0.3 < 1.0;
            double y = FLOOR_Y;
            double velocity = -0.08 * (double) 0.98F;
            boolean ground = true;
            f.place(new Vec3(x, y, 0.5), new Vec3(0, velocity, 0));
            int pass = 0;
            for (int tick = 0; tick < 18; tick++) {
                if (tick == event) JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, 1, piston);
                f.input(tick == 0 ? JUMP : NONE);
                if (tick == 0) velocity = 0.42F;
                double floor = !over ? FLOOR_Y : tick <= event ? FLOOR_Y : FLOOR_Y + Math.min(1, 0.5 * pass);
                double sent = y;
                // Entity#collide against the block where its last pass left it.
                double to = Math.max(y + velocity, y >= floor - 1.0E-7 ? floor : FLOOR_Y);
                ground = to != y + velocity;
                if (ground) velocity = 0;
                y = to;
                velocity = (velocity - 0.08) * (double) 0.98F;
                double travelled = y;
                boolean travelGround = ground;
                if (tick >= event && pass < 2) {
                    pass++;
                    double top = FLOOR_Y + 0.5 * pass;
                    if (over && y < top && y + 1.8 > top - 0.5) {
                        y += Math.min(top - y, 0.5) + 0.01;
                        ground = false;
                    }
                }
                double report = reportsAfterPass ? y : travelled;
                PredictionResult result = f.tick(new Vec3(x, report, 0.5), reportsAfterPass ? ground : travelGround);
                if (!exact(result)) {
                    bad.append("\nevent ").append(event).append(" x ").append(x).append(" tick ").append(tick)
                            .append(" from ").append(sent).append(" to ").append(report).append(' ')
                            .append(describe(result));
                    return;
                }
            }
        }
    }
}
