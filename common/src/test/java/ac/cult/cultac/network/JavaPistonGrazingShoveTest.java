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
 * PistonMovingBlockEntity#moveCollidedEntities shoves every client whose box overlaps the moving block's way, by any
 * amount: AABB#intersects has no tolerance. The client's half width is a float, so where it stands .3 before a face its
 * box is 1.2E-8 past it, and it is shoved by .01.
 */
class JavaPistonGrazingShoveTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double HALF = 0.6F / 2.0F;
    private static final BlockPos PISTON = new BlockPos(-2, FLOOR_Y + 1, 0);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aClientThatOnlyJustOverlapsTheWayIsShoved(ClientVersion version) throws Exception {
        for (float yaw : new float[] {20.0F, 70.0F, 157.5F}) {
            for (double start : new double[] {0.8, 1.3}) walk(version, yaw, start);
        }
    }

    private static void walk(ClientVersion version, float yaw, double start) throws Exception {
        int piston = REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "east");
        int stone = REGISTRY.block("minecraft:stone").defaultState();
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.player.compensatedWorld.updateBlock(PISTON, piston);
            f.player.compensatedWorld.updateBlock(PISTON.relative(Direction.EAST), stone);
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.player.xRot = yaw;
            f.player.yRot = 0.0F;
            Vec3 at = new Vec3(start, FLOOR_Y, 0.5);
            f.place(at, new Vec3(0, -0.08 * (double) 0.98F, 0));
            f.player.onGround = f.player.lastOnGround = true;
            for (int tick = 0; tick < 3; tick++) {
                PredictionResult still = f.tick(at, true);
                assertTrue(exact(still), describe(still));
            }
            double x = 0.0;
            double z = 0.0;
            double face = 0.0;
            boolean ground = true;
            boolean walks = false;
            for (int tick = 0; tick < 9; tick++) {
                if (tick == 2) {
                    JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 0, Direction.EAST.get3DDataValue(), piston);
                }
                if (tick == 4) settle(f, stone);
                if (x * x + z * z < 9.0E-6) x = z = 0.0;
                Vec3 input = walks ? ClientMoveInput.of(f, FORWARD, 1.0F, ground ? 0.1F : 0.02F, yaw) : Vec3.ZERO;
                x += input.x;
                z += input.z;
                double toX = Math.max(at.x + x, face + HALF);
                boolean cut = toX != at.x + x;
                Vec3 to = new Vec3(toX, FLOOR_Y, at.z + z);
                PredictionResult result = f.tick(to, true);
                assertTrue(
                        exact(result),
                        version + " yaw " + yaw + " start " + start + " tick " + tick + " " + describe(result));
                double friction = ground ? 0.6F * 0.91F : 0.91F;
                x = cut ? 0.0 : x * friction;
                z = z * friction;
                ground = true;
                at = to;
                // Level#tickBlockEntities: the block moves half its way in each of two passes.
                if (tick == 2 || tick == 3) {
                    face += 0.5;
                    if (at.x - HALF < face) {
                        at = new Vec3(at.x + Math.min(face - (at.x - HALF), 0.5) + 0.01, at.y, at.z);
                        ground = false;
                        if (!walks) f.input(FORWARD);
                        walks = true;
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
