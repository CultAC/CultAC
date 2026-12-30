package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client falls onto slime and bounces. Through 26.1 SlimeBlock#bounceUp turns the whole fall around; from 26.2
 * Entity#restituteMovementAfterCollisions weighs the part of the tick after the landing.
 */
class JavaSlimeBounceTest {
    private static final double GRAVITY = 0.08;
    private static final double DRAG = 0.98F;
    private static final double FALL = -0.5;
    private static final double HEIGHT = 0.3;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_3"})
    void theBounceIsExactAndAHigherOneIsNot(ClientVersion version) throws Exception {
        double landed = HEIGHT / -FALL;
        double turned = version.isNewerThanOrEquals(ClientVersion.V_26_2)
                ? (landed * GRAVITY - FALL) * (1.0 + landed * (DRAG - 1.0))
                : -FALL;
        double rise = (turned - GRAVITY) * DRAG;
        PredictionResult bounce = risesBy(version, rise);
        assertTrue(exact(bounce), describe(bounce));
        assertFalse(exact(risesBy(version, rise + 0.02)), "higher");
        assertFalse(exact(risesBy(version, rise - 0.02)), "lower");
    }

    private static PredictionResult risesBy(ClientVersion version, double rise) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, FLOOR_Y - 1, z), BlockIds.SLIME_BLOCK.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.place(new Vec3(0.5, FLOOR_Y + HEIGHT, 0.5), new Vec3(0, FALL, 0));
            PredictionResult landing = f.tick(new Vec3(0.5, FLOOR_Y, 0.5), true);
            assertTrue(exact(landing), describe(landing));
            return f.tick(new Vec3(0.5, FLOOR_Y + rise, 0.5), false);
        }
    }
}
