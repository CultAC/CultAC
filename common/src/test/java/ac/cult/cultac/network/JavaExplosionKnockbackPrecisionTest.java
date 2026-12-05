package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.packet.PacketCodecUtil;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * An explosion's knockback on a host older than 26.4. Its explode packet carries the knockback as doubles, which a
 * client through 26.3 adds to its delta movement as sent. A 26.4 client's explode packet has none: ViaVersion sends it
 * as an add_entity_motion, whose LpVec3 rounds each axis to 15 bits.
 */
class JavaExplosionKnockbackPrecisionTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 KNOCKBACK = new Vec3(0.3217, 0.0, -0.1933);

    @Test
    void a26_4ClientTakesTheKnockbackAsItsImpulseRoundsIt() throws Exception {
        Vec3 rounded = PacketCodecUtil.quantizeLpVec3(KNOCKBACK);
        assertTrue(rounded.subtract(KNOCKBACK).length() > 1.0E-6, "the knockback survives the rounding unchanged");
        try (var f = JavaTickFixture.olderHost(ProtocolVersion.V26_3, ClientVersion.V_26_4)) {
            assertTaken(f, rounded);
        }
    }

    @Test
    void a26_3ClientTakesTheKnockbackAsSent() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            assertTaken(f, KNOCKBACK);
        }
    }

    /** The standing client's next tick moves by {@code taken}: Entity#move of the delta movement it now holds. */
    private static void assertTaken(JavaTickFixture f, Vec3 taken) throws Exception {
        f.place(START, Vec3.ZERO);
        f.input(NONE);
        f.explosion(KNOCKBACK);
        PredictionResult result = f.tick(START.add(taken), true);
        double offset =
                result.getTarget().subtract(result.getAcceptedClosestToTarget()).length();
        assertTrue(
                offset < 1.0E-7 && result.getFlags().isEmpty() && !result.isExempt(), offset + " " + describe(result));
        assertEquals(0.0, f.player.checkManager.getExplosionHandler().violations);
    }
}
