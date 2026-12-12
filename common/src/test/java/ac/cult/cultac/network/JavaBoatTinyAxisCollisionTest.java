package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import java.util.List;
import org.junit.jupiter.api.Test;

class JavaBoatTinyAxisCollisionTest {
    private static final double GAP = 0.0625;
    private static final double HORIZONTAL_CARRY = 0.125;

    /** Shapes#collide zeroes an axis distance under 1.0E-7 before it visits each shape, not once for the list. */
    @Test
    void checksTheStrictThresholdBeforeEachShape() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            var actor = SimpleCollisionBox.between(0, 70, 0, 1, 71, 1);
            var lateral = SimpleCollisionBox.between(0, 70, 1 + GAP, 1, 71, 2);
            var below = SimpleCollisionBox.between(0, 69, 0, 1, 70 - 5.0E-8, 1);
            assertAll(
                    () -> assertEquals(-5.0E-8, collideY(f, actor, -5.0E-8, List.of()), "empty sweep"),
                    () -> assertEquals(0.0, collideY(f, actor, -5.0E-8, List.of(lateral)), "before the first shape"),
                    () -> assertEquals(-1.0E-7, collideY(f, actor, -1.0E-7, List.of(lateral)), "exact threshold"),
                    () -> assertEquals(
                            below.maxY - actor.minY, collideY(f, actor, -0.25, List.of(below)), "last shape's clip"),
                    () -> assertEquals(
                            0.0, collideY(f, actor, -0.25, List.of(below, lateral)), "before the second shape"));
        }
    }

    private static double collideY(
            JavaTickFixture f, SimpleCollisionBox actor, double dy, List<SimpleCollisionBox> colliders) {
        Vec3 movement = new Vec3(0, dy, HORIZONTAL_CARRY);
        return Collisions.collideWithAdditionalCollisionBoxes(
                        f.player,
                        actor,
                        movement.x,
                        movement.y,
                        movement.z,
                        Collisions.getAxisStepOrder(movement),
                        false,
                        colliders,
                        false)
                .y;
    }
}
