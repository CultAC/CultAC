package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client sneaking at the floor's x = 9 edge that the server teleports up and then sets moving.
 * ClientPacketListener#handleSetEntityMotion replaces deltaMovement, so nothing Player#maybeBackOffFromEdge hid on the
 * earlier edge ticks survives into the next one, and Player#isAboveGround is false for a box falling with more than
 * maxUpStep of air below it, so that tick backs off nothing.
 */
class JavaSneakEdgeServerVelocityTest {
    private static final ServerboundPlayerInput SNEAK =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput SNEAK_FORWARD_RIGHT =
            new ServerboundPlayerInput(true, false, false, true, false, true, false);
    // Forward and right at this yaw move toward -x, away from the edge, and +z along it.
    private static final float YAW = -22.5F;
    // JavaTickFixture's floor ends at x = 9; the player's box overhangs it by 0.299.
    private static final double EDGE_X = 9.299;
    private static final double Z = 0.5;
    private static final float SNEAKING_SPEED = 0.3F;
    private static final float GROUND_SPEED = 0.1F;
    private static final float AIR_SPEED = 0.02F;
    private static final Vec3 VELOCITY = new Vec3(0.9, -0.1674, 1.6);

    @Test
    void aServerVelocityAfterATeleportOffTheEdgeMovesWithTheSneakingInput() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Vec3 lifted = teleportedOffTheEdge(f);
            PredictionResult result = f.tick(lifted.add(VELOCITY.add(input(f, SNEAKING_SPEED, AIR_SPEED))), false);
            assertTrue(exact(result), describe(result));
        }
    }

    @Test
    void aServerVelocityAfterATeleportOffTheEdgeWithAnUnsneakedInputIsRejected() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Vec3 lifted = teleportedOffTheEdge(f);
            assertRejected(f.tick(lifted.add(VELOCITY.add(input(f, 1.0F, AIR_SPEED))), false), "NoSneakSlow");
        }
    }

    @Test
    void aServerVelocityOnTheEdgeIsStillBackedOff() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Vec3 edge = new Vec3(EDGE_X, FLOOR_Y, Z);
            sneakAtTheEdge(f, edge);
            Vec3 velocity = new Vec3(0.2, 0.0, 0.0);
            f.pongThrough(f.velocity(velocity));
            f.input(SNEAK_FORWARD_RIGHT);
            Vec3 delta = velocity.add(input(f, SNEAKING_SPEED, GROUND_SPEED));
            PredictionResult result = f.tick(edge.add(0.0, 0.0, delta.z), true);
            assertTrue(exact(result), describe(result));
        }
    }

    /**
     * Two sneaking ticks at the edge, a teleport 1.2 up, the tick Player#maybeBackOffFromEdge holds on every side from
     * the onGround the teleport leaves, then a proven velocity.
     */
    private static Vec3 teleportedOffTheEdge(JavaTickFixture f) {
        Vec3 edge = new Vec3(EDGE_X, FLOOR_Y, Z);
        sneakAtTheEdge(f, edge);
        Vec3 lifted = edge.add(0.0, 1.2, 0.0);
        f.teleport(f.player.sendTrailingTransaction(), lifted, new RelativeFlag(0), YAW, YAW);
        f.input(SNEAK_FORWARD_RIGHT);
        PredictionResult held = f.tick(lifted, false);
        assertTrue(exact(held), "teleport tick " + describe(held));
        f.pongThrough(f.velocity(VELOCITY));
        return lifted;
    }

    private static void sneakAtTheEdge(JavaTickFixture f, Vec3 edge) {
        f.place(edge, new Vec3(0, -0.0784000015258789, 0));
        f.player.xRot = f.player.lastTickXRot = YAW;
        f.input(SNEAK);
        for (int tick = 0; tick < 2; tick++) {
            PredictionResult still = f.tick(edge, true);
            assertTrue(exact(still), "still " + tick + " " + describe(still));
        }
    }

    private static Vec3 input(JavaTickFixture f, float movingSlowlyFactor, float speed) {
        return ClientMoveInput.of(f, SNEAK_FORWARD_RIGHT, movingSlowlyFactor, speed, YAW);
    }
}
