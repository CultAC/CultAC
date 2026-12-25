package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A player walking east in the air falls inside a full block with only its north side free. LocalPlayer#aiStep's
 * moveTowardsClosestSpace sets Z to -0.1 before LivingEntity#aiStep tests the movement threshold. From 1.21.5 that
 * tests the horizontal length, which the pushed axis alone exceeds, so X keeps a velocity it cuts without the push.
 */
class JavaClosestSpaceThresholdTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final float EAST = -90;
    // Player#getFlyingSpeed off the ground without a sprint.
    private static final float AIR_SPEED = 0.02F;
    private static final int ROW = FLOOR_Y + 5;
    private static final Vec3 START = new Vec3(0.4, ROW + 0.93, 0.6);
    private static final Vec3 EARLIER = new Vec3(0.0031, -0.1, 0.0);
    // LivingEntity#travelInAir leaves 0.91F of the horizontal velocity, and 0.98F of the vertical less gravity.
    private static final double SLOW_X = EARLIER.x * 0.91F;
    private static final double FALL = (EARLIER.y - 0.08) * 0.98F;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_5", "V_1_21_11", "V_26_2", "V_26_3"})
    void thePushKeepsASlowVelocityOnTheOtherAxis(ClientVersion version) throws Exception {
        try (var f = falling(version, true)) {
            PredictionResult result = step(f, new Vec3(SLOW_X, FALL, -0.1));
            assertTrue(exact(result), describe(result));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aVelocityPastTheKeptOneFlags(ClientVersion version) throws Exception {
        try (var f = falling(version, true)) {
            PredictionResult result = step(f, new Vec3(SLOW_X + 0.003, FALL, -0.1));
            assertFalse(exact(result), describe(result));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_5", "V_1_21_11", "V_26_2", "V_26_3"})
    void aSlowVelocityWithoutAPushIsCut(ClientVersion version) throws Exception {
        try (var f = falling(version, false)) {
            PredictionResult cut = step(f, new Vec3(0, FALL, 0));
            assertTrue(exact(cut), describe(cut));
        }
        for (double z : new double[] {0, -0.1}) {
            try (var f = falling(version, false)) {
                PredictionResult kept = step(f, new Vec3(SLOW_X, FALL, z));
                assertFalse(exact(kept), describe(kept));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_1_21_4"})
    void aPerAxisThresholdCutsTheSlowAxisBesideThePush(ClientVersion version) throws Exception {
        try (var f = falling(version, true)) {
            PredictionResult cut = step(f, new Vec3(0, FALL, -0.1));
            assertTrue(exact(cut), describe(cut));
        }
    }

    /** Falls to {@link #START}, then stands walled in to the west, east and south, and north unless {@code openNorth}. */
    private static JavaTickFixture falling(ClientVersion version, boolean openNorth) throws Exception {
        var f = new JavaTickFixture();
        setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.xRot = EAST;
        f.input(NONE);
        f.place(START.subtract(EARLIER), EARLIER);
        PredictionResult entering = f.tick(START, false);
        assertTrue(exact(entering), describe(entering));
        stone(f, 0, 0);
        stone(f, -1, 0);
        stone(f, 1, 0);
        stone(f, 0, 1);
        if (!openNorth) stone(f, 0, -1);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        return f;
    }

    /** One client tick from the velocity {@code start} with the forward key held. */
    private static PredictionResult step(JavaTickFixture f, Vec3 start) throws Exception {
        f.input(FORWARD);
        return f.tick(START.add(start).add(ClientMoveInput.of(f, FORWARD, 1.0F, AIR_SPEED, EAST)), false);
    }

    private static void stone(JavaTickFixture f, int x, int z) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, ROW, z), BlockIds.STONE.defaultState());
    }
}
