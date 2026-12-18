package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.ClientHorizontalCollision;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A player standing flush with a wall on its -X side walks forward at a slight angle. Entity#move sets
 * horizontalCollision only when Entity#collide changed an axis of the attempted movement, so a move that drifts off
 * the flush wall leaves it false, and a move into the wall that the collision stops on it sets it.
 */
class JavaWallDriftCollisionTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final Vec3 FLUSH = new Vec3(0.30000001192092896, FLOOR_Y, 0.5);

    @Test
    void aMoveDriftingOffAFlushWallIsNotAHardCollision() throws Exception {
        try (var f = new JavaTickFixture()) {
            float yaw = -10.0F;
            Vec3 input = walk(f, yaw);
            assertTrue(input.x > 0.0, "the input leads away from the wall");
            PredictionResult away = f.tick(FLUSH.add(input.x, 0.0, input.z), true);
            assertTrue(exact(away), describe(away));
            assertEquals(DesyncStatus.FALSE, ClientHorizontalCollision.hard(away), describe(away));
        }
    }

    @Test
    void aMoveTheWallStopsIsAHardCollision() throws Exception {
        try (var f = new JavaTickFixture()) {
            float yaw = 10.0F;
            Vec3 input = walk(f, yaw);
            assertTrue(input.x < 0.0, "the input leads into the wall");
            PredictionResult blocked = f.tick(FLUSH.add(0.0, 0.0, input.z), true);
            assertTrue(exact(blocked), describe(blocked));
            assertEquals(DesyncStatus.TRUE, ClientHorizontalCollision.hard(blocked), describe(blocked));
        }
    }

    /** The wall, a standing tick flush with it, then the forward key at {@code yaw}; the input that tick moves by. */
    private static Vec3 walk(JavaTickFixture f, float yaw) throws Exception {
        for (int z = -2; z <= 2; z++) {
            for (int y = FLOOR_Y; y <= FLOOR_Y + 1; y++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(-1, y, z), BlockIds.STONE.defaultState());
            }
        }
        f.player.xRot = yaw;
        f.player.yRot = 0.0F;
        f.place(FLUSH, Vec3.ZERO);
        PredictionResult standing = f.tick(FLUSH, true);
        assertTrue(exact(standing), describe(standing));
        f.input(FORWARD);
        return ClientMoveInput.of(f, FORWARD, 1.0F, 0.1F, yaw);
    }
}
