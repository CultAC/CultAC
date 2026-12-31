package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A server velocity pushes a sneaking player along a wall it touches. The corner of a hole lies under the wall, so only
 * the whole delta, z included, reaches it: Player#maybeBackOffFromEdge shortens x too, and Entity#collide then takes z.
 */
class JavaSneakEdgeBehindWallTest {
    private static final double X = 4.9;
    private static final double WALL = 2.0;
    private static final Vec3 FROM = new Vec3(X, FLOOR_Y, WALL - (double) (0.6F / 2.0F));
    private static final Vec3 VELOCITY = new Vec3(0.6, -0.0784000015258789, 1.2);
    private static final double FRICTION = 0.6F * 0.91F;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_3"})
    void theCornerUnderTheWallShortensTheMove(ClientVersion version) throws Exception {
        try (var f = pushed(version)) {
            Vec3 held = FROM.add(backedOff(), 0.0, 0.0);
            assertExact(f.tick(held, true));
            // The velocity the corner held stays in deltaMovement, and the floor beside the wall holds the next move.
            assertExact(f.tick(held.add(VELOCITY.x * FRICTION, 0.0, 0.0), true));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_3"})
    void everyOtherLengthFlags(ClientVersion version) throws Exception {
        for (double off : new double[] {-0.03, 0.03, 0.05, 0.28}) {
            try (var f = pushed(version)) {
                PredictionResult result = f.tick(FROM.add(backedOff() + off, 0.0, 0.0), true);
                assertFalse(result.isExempt(), describe(result));
                assertFalse(result.getFlags().isEmpty(), off + " " + describe(result));
            }
        }
    }

    private static JavaTickFixture pushed(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        for (int x = 0; x <= 8; x++) {
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(x, FLOOR_Y + 1, (int) WALL), BlockIds.STONE.defaultState());
            for (int z = (int) WALL; z <= 8 && x >= 5; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(FROM, new Vec3(0, -0.0784000015258789, 0));
        f.player.xRot = 0;
        f.input(new ServerboundPlayerInput(false, false, false, false, false, true, false));
        for (int tick = 0; tick < 2; tick++) assertExact(f.tick(FROM, true));
        f.pongThrough(f.velocity(VELOCITY));
        return f;
    }

    /** Player#maybeBackOffFromEdge's loop on x: 0.05 at a time until the box reaches over the hole's edge at x = 5. */
    private static double backedOff() {
        double x = VELOCITY.x;
        while (X - 0.3 + 1.0E-7 + x >= 5.0) x -= 0.05;
        return x;
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
