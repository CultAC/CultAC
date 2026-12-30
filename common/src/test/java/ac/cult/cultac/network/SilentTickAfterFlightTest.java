package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client that lands from flight and sneaks at an edge. Player#maybeBackOffFromEdge keeps it in place, so its ticks send
 * no position, and LivingEntity#travel still slows its deltaMovement in each of them.
 */
class SilentTickAfterFlightTest {
    /** The floor ends at z 9, half the player's width before this. */
    private static final Vec3 EDGE = new Vec3(0.5, FLOOR_Y, 9.2999);

    private static final double SPEED = 0.29;
    private static final double FRICTION = (double) (0.6F * 0.91F);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void slowsInEverySilentTickAfterLanding(ClientVersion version) throws Exception {
        for (int silent = 3; silent <= 5; silent++) {
            double slowed = SPEED * Math.pow(FRICTION, silent + 1);
            PredictionResult leaves = leavesTheEdge(version, silent, slowed);
            assertTrue(JavaTickFixture.exact(leaves), silent + " " + JavaTickFixture.describe(leaves));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void rejectsAFasterMoveAfterLanding(ClientVersion version) throws Exception {
        PredictionResult leaves = leavesTheEdge(version, 3, SPEED * Math.pow(FRICTION, 4) + 0.15);
        assertFalse(leaves.getFlags().isEmpty(), JavaTickFixture.describe(leaves));
    }

    private static PredictionResult leavesTheEdge(ClientVersion version, int silent, double move) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.player.packetStateData.playerLoadedIntoLevel = true;
            CreativeFlightTest.grantFlight(f, true);
            f.place(EDGE.add(0, 0, -SPEED), new Vec3(0, 0, SPEED));
            // LocalPlayer#aiStep ends a flight that touches the floor after its travel and before the move is sent.
            f.abilities(false);
            assertTrue(f.tick(EDGE, true).getFlags().isEmpty(), "lands");
            f.input(shift(true));
            for (int tick = 0; tick < silent; tick++) f.tickEnd();
            f.input(shift(false));
            return f.tick(EDGE.add(0, 0, move), true);
        }
    }

    private static ServerboundPlayerInput shift(boolean held) {
        return new ServerboundPlayerInput(false, false, false, false, false, held, false);
    }
}
