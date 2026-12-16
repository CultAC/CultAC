package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.crash.CrashF;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * TridentItem#releaseUsing pushes the player by the trident's trident_spin_attack_strength, 1.5 plus 0.75 per riptide
 * level above the first, then on the ground moves it up by Entity#move(SELF, (0, 1.1999999F, 0)) before the tick's
 * travel: the tick's reported move is the lift plus the travel, far over twenty blocks at a high riptide level.
 */
class JavaRiptideLongReleaseTest {
    private static final int RIPTIDE = 100;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 CARRIED = new Vec3(0.0, (0.0 - 0.08) * 0.98F, 0.0);
    private static final Vec3 LIFT = new Vec3(0, 1.1999999F, 0);

    @ParameterizedTest
    @CsvSource({
        "true, 0.0, -90.0",
        "true, -766.0487060546875, -41.10004806518555",
        "false, -766.0487060546875, -41.10004806518555"
    })
    void theClientMovesTheLiftAndTheWholePush(boolean modern, float yaw, float pitch) throws Exception {
        try (var f = fixture(modern)) {
            Vec3 pushed = release(f, RIPTIDE, yaw, pitch);
            double crashBefore = crashViolations(f);
            PredictionResult result = f.tick(START.add(LIFT).add(pushed), false);
            assertTrue(exact(result), describe(result));
            assertEquals(crashBefore, crashViolations(f));
        }
    }

    @ParameterizedTest
    @CsvSource({"true, 0.0, -90.0", "false, -766.0487060546875, -41.10004806518555"})
    void aMoveOneBlockPastTheLiftedPushStaysRefused(boolean modern, float yaw, float pitch) throws Exception {
        try (var f = fixture(modern)) {
            Vec3 lifted = LIFT.add(release(f, RIPTIDE, yaw, pitch));
            assertRefused(f, START.add(lifted.normalize().scale(lifted.length() + 1.0)));
        }
    }

    @ParameterizedTest
    @CsvSource({"true, 0.0, -90.0", "false, -766.0487060546875, -41.10004806518555"})
    void aLowerLevelReleaseRefusesTheLongMove(boolean modern, float yaw, float pitch) throws Exception {
        try (var f = fixture(modern)) {
            release(f, 3, yaw, pitch);
            assertRefused(f, START.add(LIFT).add(CARRIED.add(push(RIPTIDE, yaw, pitch))));
        }
    }

    @ParameterizedTest
    @CsvSource({"true, 0.0, -90.0", "false, -766.0487060546875, -41.10004806518555"})
    void theLongMoveWithoutAReleaseStaysRefused(boolean modern, float yaw, float pitch) throws Exception {
        try (var f = fixture(modern)) {
            release(f, 0, yaw, pitch);
            assertRefused(f, START.add(LIFT).add(CARRIED.add(push(RIPTIDE, yaw, pitch))));
        }
    }

    private static JavaTickFixture fixture(boolean modern) throws Exception {
        return modern
                ? new JavaTickFixture()
                : new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
    }

    private static void assertRefused(JavaTickFixture f, Vec3 to) {
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        double crashBefore = crashViolations(f);
        f.move(to, false);
        f.tickEnd();
        assertSame(before, f.player.checkManager.getSimulationProcessor().getLastPrediction());
        assertTrue(crashViolations(f) > crashBefore);
    }

    /** A certain grounded release of {@code level}; the pushed velocity the tick travels by. */
    private static Vec3 release(JavaTickFixture f, int level, float yaw, float pitch) {
        f.player.xRot = yaw;
        f.player.yRot = pitch;
        f.place(START, CARRIED);
        f.player.packetStateData.riptideLevel = level;
        f.player.packetStateData.riptideReleaseCertain = true;
        f.player.riptideSpinAttackTicks = level == 0 ? 0 : 20;
        return level == 0 ? CARRIED : zeroTiny(CARRIED.add(push(level, yaw, pitch)));
    }

    /** LivingEntity#aiStep zeroes each axis under 0.003. */
    private static Vec3 zeroTiny(Vec3 v) {
        return new Vec3(
                Math.abs(v.x) < 0.003 ? 0 : v.x, Math.abs(v.y) < 0.003 ? 0 : v.y, Math.abs(v.z) < 0.003 ? 0 : v.z);
    }

    /** TridentItem#releaseUsing: the look scaled to the spin attack strength. */
    private static Vec3 push(int level, float yaw, float pitch) {
        float strength = 3.0F * ((1.0F + level) / 4.0F);
        float yRot = yaw * (float) (Math.PI / 180.0);
        float xRot = pitch * (float) (Math.PI / 180.0);
        float xd = -VanillaMath.sin(yRot) * VanillaMath.cos(xRot);
        float yd = -VanillaMath.sin(xRot);
        float zd = VanillaMath.cos(yRot) * VanillaMath.cos(xRot);
        float dist = (float) Math.sqrt(xd * xd + yd * yd + zd * zd);
        return new Vec3(xd * (strength / dist), yd * (strength / dist), zd * (strength / dist));
    }

    private static double crashViolations(JavaTickFixture f) {
        return f.player.checkManager.getListener(CrashF.class).getViolations();
    }
}
