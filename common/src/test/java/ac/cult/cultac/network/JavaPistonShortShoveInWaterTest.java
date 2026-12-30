package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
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
 * A client in water walks against a block that a piston pushes at its head. Entity#move with MoverType.PISTON leaves it
 * 0.01 past the block, and LivingEntity#travelInWater then moves it back against the block, where Entity#collide cuts
 * the deltaMovement and the key input together.
 */
class JavaPistonShortShoveInWaterTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double HALF = 0.6F / 2.0F;
    // LivingEntity#getFluidFallingAdjustedMovement takes a sixteenth of the gravity.
    private static final double SINK = -0.08 / 16.0;
    private static final BlockPos PISTON = new BlockPos(-2, FLOOR_Y + 1, 0);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theWaterTravelAfterAShoveEndsAtTheBlock(ClientVersion version) throws Exception {
        for (float yaw : new float[] {20.0F, 70.0F, 157.5F}) {
            for (int start = 0; start <= 20; start++) walk(version, yaw, 0.8 + 0.03 * start);
        }
    }

    private static void walk(ClientVersion version, float yaw, double start) throws Exception {
        int piston = REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "east");
        int stone = REGISTRY.block("minecraft:stone").defaultState();
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.player.compensatedWorld.updateBlock(PISTON, piston);
            f.player.compensatedWorld.updateBlock(PISTON.relative(Direction.EAST), stone);
            f.water(new BlockPos(-7, FLOOR_Y, -7), new BlockPos(7, FLOOR_Y, 7));
            f.player.xRot = yaw;
            f.player.yRot = 0.0F;
            Vec3 at = new Vec3(start, FLOOR_Y, 0.5);
            f.place(at, new Vec3(0, SINK, 0));
            for (int tick = 0; tick < 3; tick++) {
                PredictionResult still = f.tick(at, true);
                assertTrue(exact(still), describe(still));
            }
            f.input(FORWARD);
            double x = 0.0;
            double z = 0.0;
            double face = 0.0;
            for (int tick = 0; tick < 7; tick++) {
                if (tick == 3) {
                    JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 0, Direction.EAST.get3DDataValue(), piston);
                }
                if (tick == 5) settle(f, stone);
                Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, yaw);
                x += input.x;
                z += input.z;
                double toX = Math.max(at.x + x, face + HALF);
                boolean cut = toX != at.x + x;
                Vec3 to = new Vec3(toX, FLOOR_Y, at.z + z);
                PredictionResult result = f.tick(to, true);
                assertTrue(
                        exact(result),
                        version + " yaw " + yaw + " start " + start + " tick " + tick + " " + describe(result));
                x = cut ? 0.0 : x * 0.8F;
                z *= 0.8F;
                at = to;
                // Level#tickBlockEntities: the block moves half its way in each of two passes.
                if (tick == 3 || tick == 4) {
                    face += 0.5;
                    if (at.x - HALF < face) {
                        at = new Vec3(at.x + Math.min(face - (at.x - HALF), 0.5) + 0.01, at.y, at.z);
                    }
                }
            }
        }
    }

    /** The blocks the server sends once the piston has extended. */
    private static void settle(JavaTickFixture f, int moved) {
        BlockPos head = PISTON.relative(Direction.EAST);
        f.player.compensatedWorld.updateBlock(
                head, REGISTRY.with(REGISTRY.block("minecraft:piston_head").defaultState(), "facing", "east"));
        f.player.compensatedWorld.updateBlock(head.relative(Direction.EAST), moved);
    }
}
