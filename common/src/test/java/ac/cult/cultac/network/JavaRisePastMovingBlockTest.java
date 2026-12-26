package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Knockback lifts a player and carries it against a block that a piston raised, too high to step onto. Entity#collide
 * stops the move along Z alone, so Entity#move keeps the rise and LivingEntity#travelInAir takes gravity and drag off
 * it, though the double sum of height and rise lies a rounding step over the rise itself.
 */
class JavaRisePastMovingBlockTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double RISE = 0.4;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void theRiseGoesOnAfterTheFirstTick(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Vec3 at = risen(f);
            PredictionResult next = f.tick(at.add(0, (RISE - 0.08) * 0.98F, 0), false);
            assertTrue(exact(next), describe(next));
        }
    }

    @Test
    void theFullRiseASecondTimeIsRejected() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Vec3 at = risen(f);
            assertRejected(f.tick(at.add(0, RISE, 0), false), "VerticalOffset");
        }
    }

    /** Plays the knockback tick into the raised block, a moving block until this tick ends; the position it ends at. */
    private static Vec3 risen(JavaTickFixture f) throws Exception {
        BlockPos base = new BlockPos(0, FLOOR_Y - 2, 1);
        int piston = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "up");
        f.player.compensatedWorld.updateBlock(base, piston);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        Vec3 floor = new Vec3(0.5, FLOOR_Y, 0.2);
        f.place(floor, new Vec3(0, -0.08 * (double) 0.98F, 0));
        f.player.onGround = f.player.lastOnGround = true;
        assertTrue(exact(f.tick(floor, true)));

        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.UP.get3DDataValue(), piston);
        assertTrue(exact(f.tick(floor, true)));
        assertTrue(exact(f.tick(floor, true)));
        f.pongThrough(f.velocity(new Vec3(0, RISE, 1.2)));
        Vec3 at = new Vec3(floor.x, floor.y + RISE, 1.0 - 0.6F / 2.0F);
        assertTrue(at.y - floor.y > RISE, "the sum rounds up");
        PredictionResult knocked = f.tick(at, false);
        assertTrue(exact(knocked), "knocked " + describe(knocked));
        return at;
    }
}
