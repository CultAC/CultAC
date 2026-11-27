package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 26.1 client stands on a floor with solid blocks around its feet and head and is knocked up. Entity#collide
 * resolves Y first from the start box and skips every shape that box already overlaps, so nothing clips the rise and
 * the knockback rises under gravity alone. Velocity, inputs and heights are a capture's, shifted onto the fixture's
 * floor.
 */
class JavaKnockbackRiseInsideBlocksTest {
    private static final ServerboundPlayerInput SPRINT =
            new ServerboundPlayerInput(false, false, false, false, false, false, true);
    private static final Vec3 KNOCKBACK = new Vec3(0.3785021058414211, 0.36080083012879194, -0.12934139046572668);
    private static final double START_X = 0.38389484694;
    private static final double WALL_X = 1 - 0.30000001192092896;
    private static final double Z = 0.30000001192092896;
    private static final double KNOCKED = 0.36080083012879527;
    private static final double SECOND = 0.27518481888206736;
    private static final double THIRD = 0.1912811262272811;

    @Test
    void aKnockbackFromInsideBlocksKeepsItsRise() throws Exception {
        try (var f = buried()) {
            knock(f);
            check(f, "rise", FLOOR_Y + KNOCKED + SECOND);
            check(f, "rise2", FLOOR_Y + KNOCKED + SECOND + THIRD);
        }
    }

    /** Nothing above the blocks the box overlaps: a second full knockback rise is flight. */
    @Test
    void aSecondKnockbackRiseFromInsideBlocksStillFlags() throws Exception {
        try (var f = buried()) {
            knock(f);
            assertRejected(f.tick(new Vec3(WALL_X, FLOOR_Y + 2 * KNOCKED, Z), false), "VerticalOffset");
        }
    }

    /**
     * Nothing above the blocks the box overlaps: a client that stops its rise and holds that height has no ceiling
     * to rest under, so holding it again flags.
     */
    @Test
    void aHeldHoverAfterAKnockbackFromInsideBlocksStillFlags() throws Exception {
        try (var f = buried()) {
            knock(f);
            f.tick(new Vec3(WALL_X, FLOOR_Y + KNOCKED, Z), false);
            assertRejected(f.tick(new Vec3(WALL_X, FLOOR_Y + KNOCKED, Z), false), "VerticalOffset");
        }
    }

    /**
     * A ceiling two blocks above the floor clips the knockback, so Block#updateEntityMovementAfterFallOn zeroes the
     * rise: the client falls from rest, and one that keeps rising flags.
     */
    @Test
    void aKnockbackClippedByACeilingFallsFromRest() throws Exception {
        try (var f = underACeiling()) {
            f.pongThrough(f.velocity(new Vec3(0, KNOCKBACK.y, 0)));
            double pressed = FLOOR_Y + 2 - (double) 1.8F;
            check(f, "clipped", f.tick(new Vec3(START_X, pressed, Z), false));
            check(f, "fall", f.tick(new Vec3(START_X, pressed - 0.0784000015258789, Z), false));
        }
    }

    @Test
    void aKnockbackClippedByACeilingCannotHoverUnderIt() throws Exception {
        try (var f = underACeiling()) {
            f.pongThrough(f.velocity(new Vec3(0, KNOCKBACK.y, 0)));
            double pressed = FLOOR_Y + 2 - (double) 1.8F;
            check(f, "clipped", f.tick(new Vec3(START_X, pressed, Z), false));
            assertRejected(f.tick(new Vec3(START_X, pressed, Z), false), "VerticalOffset");
        }
    }

    private static JavaTickFixture buried() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_1);
        f.place(new Vec3(START_X, FLOOR_Y, Z), Vec3.ZERO);
        f.input(SPRINT);
        check(f, "standing", f.tick(new Vec3(START_X, FLOOR_Y, Z), true));
        // The capture's blocks form around a player already standing there.
        layer(f, 0);
        layer(f, 1);
        settle(f);
        check(f, "buried", f.tick(new Vec3(START_X, FLOOR_Y, Z), true));
        return f;
    }

    private static JavaTickFixture underACeiling() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_1);
        layer(f, 2);
        settle(f);
        f.place(new Vec3(START_X, FLOOR_Y, Z), Vec3.ZERO);
        f.input(SPRINT);
        check(f, "standing", f.tick(new Vec3(START_X, FLOOR_Y, Z), true));
        return f;
    }

    private static void knock(JavaTickFixture f) {
        f.pongThrough(f.velocity(KNOCKBACK));
        check(f, "knocked", f.tick(new Vec3(WALL_X, FLOOR_Y + KNOCKED, Z), false));
    }

    private static void layer(JavaTickFixture f, int dy) {
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + dy, z), BlockIds.STONE.defaultState());
            }
        }
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static void check(JavaTickFixture f, String tick, double y) {
        check(f, tick, f.tick(new Vec3(WALL_X, y, Z), false));
    }

    private static void check(JavaTickFixture f, String tick, PredictionResult result) {
        assertTrue(exact(result), tick + ": " + describe(result));
    }
}
