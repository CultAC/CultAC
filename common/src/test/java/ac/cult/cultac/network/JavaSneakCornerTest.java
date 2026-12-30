package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A player sneaking diagonally past a block corner. Entity#collideWithShapes moves along the axes in
 * Direction#axisStepOrder of the move before collision, so the longer axis carries the box beside the block and the
 * shorter one stops at its face, while the opposite order would pass the corner untouched.
 */
class JavaSneakCornerTest {
    private static final float SPEED = 0.1F;
    private static final float SNEAK_FACTOR = 0.3F;
    private static final double FRICTION = 0.6F * 0.91F;
    private static final double FALL = -0.0784000015258789;

    // Z moves first, then X stops at the west face of a block whose north face is at z = 1.
    private static final float EAST_YAW = -60.0F;
    private static final ServerboundPlayerInput SNEAK_FORWARD_RIGHT =
            new ServerboundPlayerInput(true, false, false, true, false, true, true);
    private static final double EAST_FACE_X = 1.0 - 0.3F;
    private static final double EAST_CORNER_Z = 1.0;

    // X moves first, then Z stops at the south face of a block whose east face is at x = 1.
    private static final float NORTH_YAW = -25.0F;
    private static final ServerboundPlayerInput SNEAK_BACK_RIGHT =
            new ServerboundPlayerInput(false, true, false, true, false, true, false);
    private static final double NORTH_FACE_Z = 0.0 + 0.3F;
    private static final double NORTH_CORNER_X = 1.0;

    @Test
    void sneakingIntoACornerAfterTheLongerAxisIsSneakSlowed() throws Exception {
        try (var f = new JavaTickFixture()) {
            PredictionResult result = east(f, null);
            assertTrue(exact(result), describe(result));
        }
    }

    @Test
    void walkingIntoACornerAfterTheLongerAxisWhileSneakingIsRejected() throws Exception {
        try (var f = new JavaTickFixture()) {
            assertRejected(east(f, 1.0F), "NoSneakSlow");
        }
    }

    @Test
    void sneakingIntoACornerAfterTheLongerXAxisIsSneakSlowed() throws Exception {
        try (var f = new JavaTickFixture()) {
            PredictionResult result = north(f, null);
            assertTrue(exact(result), describe(result));
        }
    }

    /**
     * The second tick of a sneak from rest: the first tick's move, slowed by the ground, plus the keys' input. Each
     * axis starts half its move short of the corner. {@code movingSlowlyFactor} other than the sneak factor is the move
     * the keys make at that factor.
     */
    private static PredictionResult east(JavaTickFixture f, Float movingSlowlyFactor) throws Exception {
        for (int z = 1; z <= 8; z++) stone(f, 1, z);
        settle(f);
        Vec3 carried = carried(f, SNEAK_FORWARD_RIGHT, EAST_YAW);
        Vec3 sneak = carried.add(ClientMoveInput.of(f, SNEAK_FORWARD_RIGHT, SNEAK_FACTOR, SPEED, EAST_YAW));
        Vec3 start = new Vec3(EAST_FACE_X - sneak.x / 2, FLOOR_Y, EAST_CORNER_Z - 0.3 - sneak.z / 2);
        float factor = movingSlowlyFactor == null ? SNEAK_FACTOR : movingSlowlyFactor;
        Vec3 delta = carried.add(ClientMoveInput.of(f, SNEAK_FORWARD_RIGHT, factor, SPEED, EAST_YAW));
        assertTrue(Math.abs(delta.x) < Math.abs(delta.z) && start.z + 0.3 + delta.z > EAST_CORNER_Z);
        Vec3 move = new Vec3(Math.min(delta.x, EAST_FACE_X - start.x), 0.0, delta.z);
        return tick(f, start, new Vec3(carried.x, FALL, carried.z), EAST_YAW, SNEAK_FORWARD_RIGHT, move);
    }

    private static PredictionResult north(JavaTickFixture f, Float movingSlowlyFactor) throws Exception {
        for (int[] block : new int[][] {{0, -1}, {-1, -1}, {-1, 0}, {-1, -2}, {0, -2}, {1, -2}}) {
            stone(f, block[0], block[1]);
        }
        settle(f);
        Vec3 carried = carried(f, SNEAK_BACK_RIGHT, NORTH_YAW);
        Vec3 sneak = carried.add(ClientMoveInput.of(f, SNEAK_BACK_RIGHT, SNEAK_FACTOR, SPEED, NORTH_YAW));
        Vec3 start = new Vec3(NORTH_CORNER_X + 0.3 - sneak.x / 2, FLOOR_Y, NORTH_FACE_Z - sneak.z / 2);
        float factor = movingSlowlyFactor == null ? SNEAK_FACTOR : movingSlowlyFactor;
        Vec3 delta = carried.add(ClientMoveInput.of(f, SNEAK_BACK_RIGHT, factor, SPEED, NORTH_YAW));
        assertTrue(Math.abs(delta.x) >= Math.abs(delta.z) && start.x - 0.3 + delta.x < NORTH_CORNER_X);
        Vec3 move = new Vec3(delta.x, 0.0, Math.max(delta.z, NORTH_FACE_Z - start.z));
        return tick(f, start, new Vec3(carried.x, FALL, carried.z), NORTH_YAW, SNEAK_BACK_RIGHT, move);
    }

    private static Vec3 carried(JavaTickFixture f, ServerboundPlayerInput keys, float yaw) {
        return ClientMoveInput.of(f, keys, SNEAK_FACTOR, SPEED, yaw).scale(FRICTION);
    }

    private static PredictionResult tick(
            JavaTickFixture f, Vec3 start, Vec3 velocity, float yaw, ServerboundPlayerInput keys, Vec3 move)
            throws Exception {
        f.place(start, velocity);
        f.player.xRot = f.player.lastTickXRot = yaw;
        setField(SimulationProcessor.class, f.player.checkManager.getSimulationProcessor(), "lastSneaking", true);
        f.input(keys);
        return f.tick(start.add(move.x, 0.0, move.z), true);
    }

    private static void stone(JavaTickFixture f, int x, int z) {
        for (int y = FLOOR_Y; y <= FLOOR_Y + 2; y++) {
            f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.STONE.defaultState());
        }
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }
}
