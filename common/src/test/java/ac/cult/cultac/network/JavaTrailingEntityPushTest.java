package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPlayerTeam;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Entity#push from a pushable entity of the player's size that stands where the player stood one tick earlier and
 * ticks after it: the push lands in the next tick's start.
 */
class JavaTrailingEntityPushTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput SPRINT_KEY =
            new ServerboundPlayerInput(false, false, false, false, false, false, true);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final Vec3 GROUND = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final double STANDING_Y = (0 - 0.08) * 0.98F;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;

    private static final double WALK_STEP = (double) 0.98F * (double) (0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F)));

    /** A steady drift of a 1.21.11 client holding no key. */
    private static final Vec3[] STEADY = {
        new Vec3(0.01212909610919155, 0, -0.003022728009732134),
        new Vec3(0.012129096108438375, 0, -0.0030227280095438402),
        new Vec3(0.01212909610785573, 0, -0.003022728009398179),
        new Vec3(0.012129096107400983, 0, -0.003022728009284492),
        new Vec3(0.012129096107059922, 0, -0.003022728009199227),
    };

    @Test
    void aClientHoldingNoKeyDriftsByThePushOfTheEntityWhereItStood() throws Exception {
        try (var f = onGround(STEADY[0])) {
            Vec3 at = GROUND;
            for (Vec3 move : STEADY) {
                at = at.add(move);
                assertExact(f.tick(at, true));
            }
        }
    }

    @Test
    void a26_3ClientHoldingNoKeyDriftsByThePushOfTheEntityWhereItStood() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(GROUND, new Vec3(STEADY[0].x, STANDING_Y, STEADY[0].z));
            f.input(NONE);
            Vec3 at = GROUND;
            for (Vec3 move : STEADY) {
                at = at.add(move);
                assertExact(f.tick(at, true));
            }
        }
    }

    @Test
    void theTickThatPressesSprintCarriesThePushOfTheTickBefore() throws Exception {
        try (var f = onGround(STEADY[0])) {
            Vec3 at = GROUND.add(STEADY[0]);
            assertExact(f.tick(at, true));
            f.input(SPRINT_KEY);
            Vec3 move = pushed(STEADY[0], GROUND_FRICTION);
            at = at.add(move);
            assertExact(f.tick(at, true));
            assertExact(f.tick(at.add(move.multiply(GROUND_FRICTION, 0, GROUND_FRICTION)), true));
        }
    }

    @Test
    void aPushedMoveAfterATickWithAMovementKey() throws Exception {
        try (var f = onGround(Vec3.ZERO)) {
            f.input(FORWARD);
            Vec3 move = new Vec3(0, 0, WALK_STEP);
            Vec3 at = GROUND.add(move);
            assertExact(f.tick(at, true));
            f.input(NONE);
            assertFlagged(f.tick(at.add(pushed(move, GROUND_FRICTION)), true));
        }
    }

    @Test
    void aDriftFromRest() throws Exception {
        try (var f = onGround(Vec3.ZERO)) {
            assertExact(f.tick(GROUND, true));
            assertFlagged(f.tick(GROUND.add(STEADY[0]), true));
        }
    }

    @Test
    void aPushAcrossTheLastMove() throws Exception {
        try (var f = onGround(STEADY[0])) {
            Vec3 at = GROUND.add(STEADY[0]);
            assertExact(f.tick(at, true));
            Vec3 slid = STEADY[0].multiply(GROUND_FRICTION, 0, GROUND_FRICTION);
            Vec3 push = pushed(STEADY[0], GROUND_FRICTION).subtract(slid);
            Vec3 across = slid.add(-push.z, 0, push.x);
            assertFlagged(f.tick(at.add(across), true));
        }
    }

    @Test
    void aPushedMoveOnATeamThatNeverCollides() throws Exception {
        try (var f = onGround(STEADY[0])) {
            joinTeam(f, "never");
            Vec3 at = GROUND.add(STEADY[0]);
            assertExact(f.tick(at, true));
            assertFlagged(f.tick(at.add(pushed(STEADY[0], GROUND_FRICTION)), true));
        }
    }

    private static void joinTeam(JavaTickFixture f, String rule) {
        f.player.compensatedEntities.teamCollision.apply(
                new ClientboundSetPlayerTeam("team", 0, rule, List.of(f.player.getName())));
    }

    /** A 1.21.11 client standing on stone, holding no key, whose next move starts from {@code move}. */
    private static JavaTickFixture onGround(Vec3 move) throws Exception {
        JavaTickFixture f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        f.place(GROUND, new Vec3(move.x, STANDING_Y, move.z));
        f.input(NONE);
        return f;
    }

    /** The next move after {@code move}: its friction plus Entity#push from where it started. */
    private static Vec3 pushed(Vec3 move, double friction) {
        double absMax = Math.max(Math.abs(move.x), Math.abs(move.z));
        double root = Math.sqrt(absMax);
        double scale = Math.min(1.0D, 1.0D / root);
        return new Vec3(
                move.x * friction + move.x / root * scale * 0.05F,
                0,
                move.z * friction + move.z / root * scale * 0.05F);
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    private static void assertFlagged(PredictionResult result) {
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }
}
