package ac.cult.cultac.checks.impl.prediction.checks;

import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.Test;

import static org.junit.Assert.*;

public class HorizontalAnalyzerTest {
    private static final ClientVersion[] VERSIONS = {ClientVersion.V_1_8, ClientVersion.V_1_21_11, ClientVersion.V_26_3};
    private static final Vec3[] MOVEMENTS = {new Vec3(0.1, 0, 0), new Vec3(0, 0, -0.1), new Vec3(0.07, 0, -0.03)};
    private static final float[] YAWS = {0, 37.5f, -135, 720.25f, 1.0e6f, 1.17e7f, 1.18e7f, 1.2e7f, -1.18e7f, -1.2e7f,
            1.9e8f, -1.9e8f, 5.0e16f, -5.0e16f, 5.1e16f, -5.1e16f, 1.0e30f, -1.0e30f, Float.MAX_VALUE, -Float.MAX_VALUE};

    @Test public void noYawExplainsMovementWithLessInput() {
        for (ClientVersion version : VERSIONS) {
            for (float yaw : YAWS) {
                for (Vec3 movement : MOVEMENTS) {
                    double input = HorizontalAnalyzer.getBestTheoreticalPlayerInput(movement, yaw, version).length();
                    assertTrue(version + " yaw " + yaw + " input " + input, Double.isFinite(input));
                    assertTrue(version + " yaw " + yaw + " input " + input, input >= movement.length() * (1 - 1.0E-6));
                }
            }
        }
    }

    @Test
    public void diagonalInputPastTheSprintCircleFlags() {
        // Each axis is under 0.98 of the sprint speed, the diagonal is past the unit circle moveRelative allows
        assertTrue(HorizontalAnalyzer.getHorizontalInputFlagAmount(0.093, 0.093, 0.1f, 1.3, false) > 0);
        assertEquals(0, HorizontalAnalyzer.getHorizontalInputFlagAmount(0.09, 0.09, 0.1f, 1.3, false), 0);
    }

    @Test public void aForwardInputWithinAWideStartingRangeHasForwardImpulse() {
        for (ClientVersion version : new ClientVersion[]{ClientVersion.V_1_21_4, ClientVersion.V_26_3}) {
            SimpleCollisionBox wideOnX = new SimpleCollisionBox(-0.2, 0, 0, 0.2, 0, 0.001);
            assertEquals(0, HorizontalAnalyzer.distanceToForwardImpulse(wideOnX, farCorner(wideOnX), new Vec3(0, 0, 0.13), 0, version), 0);
            SimpleCollisionBox wideOnZ = new SimpleCollisionBox(0, 0, -0.2, 0.001, 0, 0.2);
            assertEquals(0, HorizontalAnalyzer.distanceToForwardImpulse(wideOnZ, farCorner(wideOnZ), new Vec3(-0.13, 0, 0), 90, version), 0);
        }
    }

    @Test public void aBackwardInputOutsideAWideStartingRangeIsItsDistanceToForwardImpulse() {
        for (ClientVersion version : new ClientVersion[]{ClientVersion.V_1_21_4, ClientVersion.V_26_3}) {
            SimpleCollisionBox wideOnX = new SimpleCollisionBox(-0.2, 0, 0, 0.2, 0, 0.001);
            assertEquals(0.13, HorizontalAnalyzer.distanceToForwardImpulse(wideOnX, farCorner(wideOnX), new Vec3(0, 0, -0.13), 0, version), 1.0E-6);
            SimpleCollisionBox narrow = new SimpleCollisionBox(-0.01, 0, -0.01, 0.01, 0, 0.01);
            assertEquals(0.06 / Math.sqrt(2), HorizontalAnalyzer.distanceToForwardImpulse(narrow, farCorner(narrow), new Vec3(0.09, 0, 0.01), 0, version), 1.0E-6);
        }
    }

    /** Entity#getInputVector of a 1.21.11 client indexes Mth's table by a double-scaled angle. */
    @Test public void aClippedInputIsMeasuredInTheClientsTable() {
        float yaw = 1206.134033203125f;
        float radians = yaw * (float) (Math.PI / 180.0);
        float sin = (float) Math.sin((int) ((long) (radians * 10430.378350470453D) & 65535L) / 10430.378350470453D);
        float cos = (float) Math.sin((int) ((long) (radians * 10430.378350470453D + 16384.0D) & 65535L) / 10430.378350470453D);
        double input = 0.0294;
        double residualX = input * cos - input * sin;
        double residualZ = input * cos + input * sin;
        CollideAxisData.CollideResult free = new CollideAxisData.CollideResult(false, 0);
        CollideAxisData collide = CollideAxisData.immutable(free, free, free, free);
        Vec3 target = new Vec3(residualX * 3, 0, residualZ * 3);
        double axis = HorizontalAnalyzer.minimumClippedInputAxis(
                residualX, residualZ, yaw, ClientVersion.V_1_21_11, collide, target, Vec3.ZERO);
        assertEquals(input, axis, 1.0E-12);
    }

    private static Vec3 farCorner(SimpleCollisionBox box) {
        return new Vec3(box.maxX, 0, box.maxZ);
    }
}
