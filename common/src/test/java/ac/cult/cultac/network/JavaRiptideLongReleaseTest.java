package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.crash.CrashF;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * TridentItem#releaseUsing pushes the player by the trident's trident_spin_attack_strength, 1.5 plus 0.75 per riptide
 * level above the first, and Entity#move takes the whole delta: a high riptide level moves the client the whole push
 * on its release tick.
 */
class JavaRiptideLongReleaseTest {
    private static final int RIPTIDE = 100;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 CARRIED = new Vec3(0.0, (0.0 - 0.08) * 0.98F, 0.0);
    private static final float LIFT = 1.1999999F;

    @ParameterizedTest
    @CsvSource({"0.0, -90.0", "-766.0487060546875, -41.10004806518555"})
    void theClientMovesTheWholePush(float yaw, float pitch) throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 pushed = release(f, RIPTIDE, yaw, pitch);
            double crashBefore = crashViolations(f);
            PredictionResult result = f.tick(START.add(new Vec3(0, LIFT, 0)).add(pushed), false);
            assertTrue(exact(result), describe(result));
            assertEquals(crashBefore, crashViolations(f));
        }
    }

    @ParameterizedTest
    @CsvSource({"0.0, -90.0", "-766.0487060546875, -41.10004806518555"})
    void aMoveFarPastThePushStaysRefused(float yaw, float pitch) throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 pushed = release(f, RIPTIDE, yaw, pitch);
            Vec3 beyond = pushed.normalize().scale(pushed.length() + 1.2 + 20.5);
            assertRefused(f, START.add(beyond));
        }
    }

    @ParameterizedTest
    @CsvSource({"0.0, -90.0", "-766.0487060546875, -41.10004806518555"})
    void aLowerLevelReleaseRefusesTheLongMove(float yaw, float pitch) throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 pushed = release(f, 3, yaw, pitch);
            Vec3 claimed = push(RIPTIDE, yaw, pitch).add(CARRIED);
            assertRefused(f, START.add(new Vec3(0, LIFT, 0)).add(claimed));
            assertTrue(pushed.length() < 20.0);
        }
    }

    @ParameterizedTest
    @CsvSource({"0.0, -90.0", "-766.0487060546875, -41.10004806518555"})
    void theLongMoveWithoutAReleaseStaysRefused(float yaw, float pitch) throws Exception {
        try (var f = new JavaTickFixture()) {
            release(f, 0, yaw, pitch);
            Vec3 claimed = push(RIPTIDE, yaw, pitch).add(CARRIED);
            assertRefused(f, START.add(new Vec3(0, LIFT, 0)).add(claimed));
        }
    }

    private static void assertRefused(JavaTickFixture f, Vec3 to) {
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        double crashBefore = crashViolations(f);
        f.move(to, false);
        f.tickEnd();
        assertSame(before, f.player.checkManager.getSimulationProcessor().getLastPrediction());
        assertTrue(crashViolations(f) > crashBefore);
    }

    /** A certain release of {@code level} from the floor; the pushed velocity the tick moves by. */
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
