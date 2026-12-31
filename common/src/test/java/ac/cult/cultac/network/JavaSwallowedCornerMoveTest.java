package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.packet.PacketCodecUtil;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client walking into the corner of two walls inside a cobweb, whose fall a small velocity from the server has slowed.
 * Entity#move sets no position for a collided move whose square is at most 1.0E-7 when the walls took at least as much:
 * the client stays where it is, and the multiplier and its velocity are spent.
 */
class JavaSwallowedCornerMoveTest {
    private static final double WEB_Y = 0.05F;
    private static final double AT_WALL = 1.0 - 0.6F / 2.0F;
    private static final Vec3 SMALL_FALL = PacketCodecUtil.quantizeLpVec3(new Vec3(0, -0.006, 0));
    /** Yaw -45 walks to +x and +z. */
    private static final float INTO_CORNER = -45;

    private static final float OUT_OF_CORNER = 135;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theWallsSwallowTheShortFallOfAWalkIntoTheCorner(ClientVersion version) throws Exception {
        try (var f = fallingInWeb(version, INTO_CORNER, true)) {
            double y = f.player.y;
            assertExact(f.tick(new Vec3(AT_WALL, y, AT_WALL), false));
            y += RESTING_Y * WEB_Y;
            assertExact(f.tick(new Vec3(AT_WALL, y, AT_WALL), false));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void withoutAKeyTheShortFallMoves(ClientVersion version) throws Exception {
        try (var f = fallingInWeb(version, INTO_CORNER, false)) {
            assertRejected(f.tick(new Vec3(AT_WALL, f.player.y, AT_WALL), false), "VerticalOffset");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aWalkOutOfTheCornerIsNotSwallowed(ClientVersion version) throws Exception {
        try (var f = fallingInWeb(version, OUT_OF_CORNER, true)) {
            assertRejected(f.tick(new Vec3(AT_WALL, f.player.y, AT_WALL), false), "VerticalOffset");
        }
    }

    /** The full fall in the web is longer than the guard's limit. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void hoveringInTheCornerFlags(ClientVersion version) throws Exception {
        try (var f = inWeb(version, INTO_CORNER, true)) {
            assertRejected(f.tick(new Vec3(AT_WALL, f.player.y, AT_WALL), false), "VerticalOffset");
        }
    }

    private static JavaTickFixture fallingInWeb(ClientVersion version, float yaw, boolean forward) throws Exception {
        var f = inWeb(version, yaw, forward);
        f.entityMotion(f.player.entityID, SMALL_FALL);
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }

    private static JavaTickFixture inWeb(ClientVersion version, float yaw, boolean forward) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        for (int y = FLOOR_Y; y <= FLOOR_Y + 3; y++) {
            f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 0), BlockIds.COBWEB.defaultState());
            for (int side = -1; side <= 1; side++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(1, y, side), BlockIds.STONE.defaultState());
                f.player.compensatedWorld.updateBlock(new BlockPos(side, y, 1), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = yaw;
        f.player.yRot = 0;
        double y = FLOOR_Y + 1.5;
        f.place(new Vec3(AT_WALL, y, AT_WALL), new Vec3(0, RESTING_Y, 0));
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        y += RESTING_Y;
        assertExact(f.tick(new Vec3(AT_WALL, y, AT_WALL), false));
        y += (RESTING_Y - 0.08) * (double) 0.98F * WEB_Y;
        assertExact(f.tick(new Vec3(AT_WALL, y, AT_WALL), false));
        f.input(new ServerboundPlayerInput(forward, false, false, false, false, false, false));
        return f;
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
