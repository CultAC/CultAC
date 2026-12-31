package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementEngine;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPredictionCarry;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** One tick carries a limited number of states into the next. */
class JavaStateLimitTest {
    private static final ServerboundPlayerInput NO_KEYS =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 EDGE = new Vec3(SneakEdgeClient.EDGE_X, FLOOR_Y, 0.5);
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    private static final int STARTS = 600;

    @Test
    void aMoveFromAnyStartIsNotFlagged() throws Exception {
        for (int start = 0; start < STARTS; start += 66) {
            try (var f = heldAtEdge()) {
                PredictionResult move = f.tick(EDGE.add(speed(start) * GROUND_FRICTION, 0.0, 0.0), true);
                assertTrue(!move.isExempt() && move.getFlags().isEmpty(), start + " " + describe(move));
            }
        }
    }

    @Test
    void aMovePastEveryStartFlags() throws Exception {
        try (var f = heldAtEdge()) {
            assertRejected(f.tick(EDGE.add(speed(2 * STARTS) * GROUND_FRICTION, 0.0, 0.0), true), "Speed");
        }
    }

    /** A sneaking edge that hides which of {@link #STARTS} speeds the player has, then the key's release. */
    private static JavaTickFixture heldAtEdge() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_1);
        f.place(EDGE, Vec3.ZERO);
        f.input(SneakEdgeClient.SNEAK);
        f.tick(EDGE, true);
        List<Vec3> starts = new ArrayList<>();
        for (int i = 0; i < STARTS; i++) starts.add(new Vec3(speed(i), -0.0784000015258789, 0.0));
        var processor = f.player.checkManager.getSimulationProcessor();
        processor.seedStartingVelocities(starts);
        PredictionResult held = f.tick(EDGE, true);
        assertTrue(held.getFlags().isEmpty(), describe(held));
        var carry = assertInstanceOf(JavaPredictionCarry.class, processor.getCurrentPredictionCarry());
        assertTrue(
                carry.states().size() <= JavaMovementEngine.MAX_STATES,
                "carried " + carry.states().size());
        f.input(NO_KEYS);
        return f;
    }

    private static double speed(int start) {
        return 0.05 + start * 0.0005;
    }
}
