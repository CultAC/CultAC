package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * A 1.21.11 player wading out of a rise in two-block-deep water presses shift over the floor's x = -8 edge. The rise
 * left a deltaMovement y of 0.0407: LocalPlayer#aiStep's goDownInWater takes 0.04F off it and LivingEntity#aiStep zeroes
 * the rest, so Player#maybeBackOffFromEdge reads a y of 0 and holds the player at the edge while the deltaMovement keeps
 * the velocity toward the drop. Releasing shift on the floor moves on that velocity.
 */
class JavaSneakEdgeWaterThresholdTest {
    private static final ServerboundPlayerInput WADE =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput WADE_SHIFT =
            new ServerboundPlayerInput(true, false, false, false, false, true, true);
    private static final Vec3 RISING_START =
            new Vec3(-0.11625211108798794, 0.05712479886627334, 0.002360009603899016);

    @Test
    void aShiftThatZeroesTheRiseHoldsTheEdgeAndReleasesTheHiddenVelocity() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            holdEdge(f);
            f.input(WADE);
            assertExact(f, 80.32247161865234F, 25.508068084716797F, -270.34811850681155, 62.0, 389.9018017973934, true);
            assertExact(f, 79.01071166992188F, 26.091045379638672F, -270.4072660559761, 61.995, 389.90891137102716, false);
        }
    }

    /** The release moving 0.03 further toward the drop than the velocity the edge hid, past an un-slowed input too. */
    @Test
    void aReleaseBeyondTheHiddenVelocityFlagsSpeed() throws Exception {
        PredictionResult release = releaseBeyond(0.03);
        assertTrue(
                release.getFlags().stream().anyMatch(flag -> flag.getCheck().getCheckName().equals("Speed")),
                describe(release));
    }

    /** The release moving 0.01 further, which only an input shift does not slow reaches. */
    @Test
    void aReleaseOnAnUnslowedInputFlags() throws Exception {
        PredictionResult release = releaseBeyond(0.01);
        assertFalse(release.getFlags().isEmpty(), describe(release));
    }

    private static PredictionResult releaseBeyond(double extraX) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            holdEdge(f);
            f.input(WADE);
            rotate(f, 80.32247161865234F, 25.508068084716797F);
            return f.tick(recorded(-270.34811850681155 - extraX, 62.0, 389.9018017973934), true);
        }
    }

    private static void holdEdge(JavaTickFixture f) {
        pool(f);
        f.place(recorded(-270.15732790831186, 62.36437599669266, 389.86405438856093), RISING_START);
        f.input(WADE);
        assertExact(f, 85.71525573730469F, 23.28546714782715F, -270.2931251015944, 62.42150079812155, 389.86788062494935, false);
        f.input(WADE_SHIFT);
        assertExact(f, 84.76786804199219F, 24.123497009277344F, -270.2931251015944, 62.42150079812155, 389.8727299310239, false);
        assertExact(f, 83.96623992919922F, 24.70647430419922F, -270.2931251015944, 62.376500799015616, 389.87722777828606, false);
        assertExact(f, 83.41967010498047F, 24.997962951660156F, -270.2931251015944, 62.2955008000885, 389.88149993032874, false);
        assertExact(f, 83.34679412841797F, 24.997962951660156F, -270.2931251015944, 62.18570080087528, 389.88559936593225, false);
        assertExact(f, 83.01885223388672F, 24.997962951660156F, -270.2931251015944, 62.05286080108986, 389.8895936535421, false);
        assertExact(f, 82.54515838623047F, 25.107271194458008F, -270.2931251015944, 62.0, 389.8935524788089, true);
        assertExact(f, 81.52489471435547F, 25.21657943725586F, -270.29823460396676, 62.0, 389.8975862176184, true);
    }

    /** Two blocks of still water over the floor, and over a water-filled drop beyond its x = -8 edge. */
    private static void pool(JavaTickFixture f) {
        for (int x = -12; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                water(f, x, FLOOR_Y, z);
                water(f, x, FLOOR_Y + 1, z);
                if (x < -8) {
                    for (int y = FLOOR_Y - 3; y < FLOOR_Y; y++) water(f, x, y, z);
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static void water(JavaTickFixture f, int x, int y, int z) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.WATER.defaultState());
    }

    private static void assertExact(
            JavaTickFixture f, float yaw, float pitch, double x, double y, double z, boolean onGround) {
        rotate(f, yaw, pitch);
        PredictionResult result = f.tick(recorded(x, y, z), onGround);
        assertTrue(exact(result), describe(result));
    }

    private static void rotate(JavaTickFixture f, float yaw, float pitch) {
        f.player.xRot = yaw;
        f.player.yRot = pitch;
    }

    /** A recorded position moved onto the fixture: its floor top 62 becomes FLOOR_Y and its edge x = -270 becomes -8. */
    private static Vec3 recorded(double x, double y, double z) {
        return new Vec3(x + 262.0, y - 62.0 + FLOOR_Y, z - 390.0);
    }
}
