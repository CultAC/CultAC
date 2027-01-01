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
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client that lands from a fast glide with shift held and slides more than a block a tick.
 * Player#maybeBackOffFromEdge shortens the move at the floor's end at any speed, and Entity#deltaMovement keeps the
 * whole velocity. The floor ends at x = 0 south of z = -1 and goes on north of it.
 */
class JavaSneakEdgeFastTest {
    private static final double GROUNDED = -0.0784000015258789;

    private static final double FRICTION = 0.6F * 0.91F;

    private static final double SLIDE = 1.75;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theVelocityTheEdgeHidesMovesTheNextTick(ClientVersion version) throws Exception {
        PredictionResult result = slide(version, 0.0);
        assertTrue(exact(result), describe(result));
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aMovePastTheHiddenVelocityFlags(ClientVersion version) throws Exception {
        PredictionResult result = slide(version, 0.06);
        assertFalse(result.isExempt(), describe(result));
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }

    private static PredictionResult slide(ClientVersion version, double past) throws Exception {
        try (var f = floor(version)) {
            f.player.xRot = 0;
            Vec3 at = new Vec3(-0.5, FLOOR_Y, -0.2);
            f.place(at, new Vec3(SLIDE, GROUNDED, -0.6));
            f.input(new ServerboundPlayerInput(false, false, false, false, false, true, false));

            // The box leaves the floor at x = 0.3.
            double moved = SLIDE;
            while (at.x - 0.3F + 1.0E-7 + moved >= 0) moved -= 0.05;
            at = at.add(moved, 0, -0.6);
            PredictionResult cut = f.tick(at, true);
            assertTrue(exact(cut), "cut " + describe(cut));
            return f.tick(at.add(SLIDE * FRICTION + past, 0, -0.6 * FRICTION), true);
        }
    }

    private static JavaTickFixture floor(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        for (int x = 0; x <= 8; x++) {
            for (int z = -1; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        return f;
    }
}
