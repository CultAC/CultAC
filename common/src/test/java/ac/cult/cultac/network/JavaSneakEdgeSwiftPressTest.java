package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.SneakEdgeClient.SNEAK;
import static ac.cult.cultac.network.SneakEdgeClient.SNEAK_ALONG_EDGE;
import static ac.cult.cultac.network.SneakEdgeClient.SNEAK_BACK_ALONG_EDGE;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A crouched player with Swift Sneak III's sneaking speed stands at an edge without sending a position, then presses a
 * diagonal that leans toward the edge. The second pressed tick starts from the deltaMovement the edge carried, and
 * Entity#move moves that start plus the input through Player#maybeBackOffFromEdge, which takes whole 0.05 steps off
 * the edge axis; the position shows the start, the back-off and the input exactly. Moving further off the edge or
 * faster along it flags.
 */
class JavaSneakEdgeSwiftPressTest {
    private static final double SWIFT_SNEAK_III = 0.75;
    private static final double START_X = 9.29;
    private static final int IDLE = 4;
    private static final int PRESSED = 6;
    private static final double PAST = 0.01;

    enum Press {
        FORWARD_LEFT(SNEAK_ALONG_EDGE, -33.0F, 1.0),
        BACK_LEFT(SNEAK_BACK_ALONG_EDGE, 33.0F, -1.0);

        private final ServerboundPlayerInput keys;
        private final float yaw;
        private final double alongEdge;

        Press(ServerboundPlayerInput keys, float yaw, double alongEdge) {
            this.keys = keys;
            this.yaw = yaw;
            this.alongEdge = alongEdge;
        }
    }

    @ParameterizedTest
    @EnumSource(Press.class)
    void pressAtTheEdgeIsExact(Press press) throws Exception {
        try (var f = new JavaTickFixture()) {
            SneakEdgeClient client = press(f, press, PRESSED);
            for (SneakEdgeClient.Tick tick : client.ticks) assertTrue(exact(tick.result()), describe(tick.result()));
            PredictionResult firstPress = client.ticks.get(IDLE + 1).result();
            assertTrue(firstPress.isSneakEdgeCarried(), describe(firstPress));
        }
    }

    @ParameterizedTest
    @EnumSource(Press.class)
    void pressPastTheBackOffIsFlagged(Press press) throws Exception {
        try (var f = new JavaTickFixture()) {
            PredictionResult past = press(f, press, 1).tick(press.keys, true, PAST, 0.0);
            assertFalse(exact(past), describe(past));
        }
    }

    @ParameterizedTest
    @EnumSource(Press.class)
    void pressFasterAlongTheEdgeIsFlagged(Press press) throws Exception {
        try (var f = new JavaTickFixture()) {
            PredictionResult faster = press(f, press, 1).tick(press.keys, true, 0.0, press.alongEdge * PAST);
            assertFalse(exact(faster), describe(faster));
        }
    }

    private static SneakEdgeClient press(JavaTickFixture f, Press press, int ticks) {
        f.player.compensatedEntities.updateAttributes(
                f.player.entityID,
                List.of(new AttributeSnapshot(
                        "minecraft:sneaking_speed",
                        0.3,
                        List.of(new AttributeModifier(
                                "test:swift_sneak", SWIFT_SNEAK_III - 0.3, AttributeModifier.Operation.ADD_VALUE)))));
        SneakEdgeClient client = new SneakEdgeClient(f, START_X);
        client.sneakingSpeed((float) SWIFT_SNEAK_III);
        f.player.xRot = press.yaw;
        client.tick(SNEAK, true, 0.0);
        for (int i = 0; i < IDLE; i++) client.tick(SNEAK);
        for (int i = 0; i < ticks; i++) client.tick(press.keys);
        return client;
    }
}
