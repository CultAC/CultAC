package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JavaPistonCornerCarryTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput BACK =
            new ServerboundPlayerInput(false, true, false, false, false, true, false);

    private static int piston(String facing) {
        return REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", facing);
    }

    @Test
    void horizontalExtendingHeadKeepsItsTransverseGrid() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            var geometry = f.player.compensatedWorld.geometry();
            var pos = new BlockPos(0, FLOOR_Y, 0);
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                int state = BlockProps.FACING.with(BlockIds.PISTON_HEAD.defaultState(), direction.get3DDataValue());
                var head = geometry.collision(state, pos);
                for (float progress : new float[] {0, 0.25F, 0.5F, 0.75F, 0.875F, 1}) {
                    var moved = geometry.movingPiston(state, pos, direction, true, true, progress, null);
                    if (direction.getStepX() == 0) assertArrayEquals(head.coordinates(0), moved.coordinates(0));
                    if (direction.getStepZ() == 0) assertArrayEquals(head.coordinates(2), moved.coordinates(2));
                }
            }
        }
    }

    // The first half-block pass misses both faces. During the next pass both shoves land the player
    // 0.01 beyond the corner, hiding the travel that LivingEntity#travelInAir carries into the landing.
    @ParameterizedTest
    @ValueSource(floats = {135, 130, 140})
    void backingAwayFromTwoExtendingPistonsKeepsBothAxes(float yaw) throws Exception {
        corner(yaw, false, false);
        corner(yaw, false, true);
    }

    @ParameterizedTest
    @ValueSource(floats = {135, 130, 140})
    void backingAwayFromTwoExtendingHeadsKeepsBothAxes(float yaw) throws Exception {
        corner(yaw, true, false);
        corner(yaw, true, true);
    }

    private void corner(float yaw, boolean heads, boolean unslowed) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            int base = heads ? -1 : -2;
            BlockPos north = new BlockPos(1, FLOOR_Y, base), west = new BlockPos(base, FLOOR_Y, 0);
            f.player.compensatedWorld.updateBlock(north, piston("south"));
            f.player.compensatedWorld.updateBlock(west, piston("east"));
            if (!heads) {
                f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y, -1), BlockIds.STONE.defaultState());
                f.player.compensatedWorld.updateBlock(new BlockPos(-1, FLOOR_Y, 0), BlockIds.STONE.defaultState());
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            Vec3 at = new Vec3(0.9, FLOOR_Y, 0.9);
            f.place(at, new Vec3(0, -0.08 * (double) 0.98F, 0));
            f.player.onGround = f.player.lastOnGround = true;
            f.input(SHIFT);
            for (int tick = 0; tick < 3; tick++) check(f.tick(at, true));
            JavaPistonSlimeLaunchTest.blockEvent(f, west, 0, Direction.EAST.get3DDataValue(), piston("east"));
            JavaPistonSlimeLaunchTest.blockEvent(f, north, 0, Direction.SOUTH.get3DDataValue(), piston("south"));
            double edge = 0.5 + 0.6F / 2 + 0.01;
            Vec3 reset = new Vec3(edge + 0.003, FLOOR_Y, edge);
            JavaShulkerLidPushTest.serverTeleport(f, reset, new RelativeFlag(0), reset);
            f.player.xRot = yaw;
            f.input(BACK);
            Vec3 ground = ClientMoveInput.of(f, BACK, 0.3F, 0.1F, yaw);
            Vec3 air = ClientMoveInput.of(f, BACK, 0.3F, 0.02F, yaw);
            check(f.tick(reset.add(ground), false));
            Vec3 corner = new Vec3(edge + 0.5, FLOOR_Y, edge + 0.5);
            check(f.tick(corner, false));
            Vec3 carry = ground.scale(0.6F * 0.91F).add(air).scale(0.91F);
            Vec3 input = unslowed ? ClientMoveInput.of(f, BACK, 1.0F, 0.02F, yaw) : air;
            PredictionResult landed = f.tick(corner.add(carry).add(input), true);
            if (unslowed) JavaTickFixture.assertRejected(landed, "NoSneakSlow");
            else check(landed);
        }
    }

    private static void check(PredictionResult r) {
        assertTrue(exact(r), describe(r));
    }
}
