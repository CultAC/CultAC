package ac.cult.cultac.utils.visibility;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

class OcclusionGeometryTest {
    private static final Vec3 EYE = Vec3.ZERO;
    private static final SimpleCollisionBox TARGET = box(-1, -1, 4, 1, 1, 5);

    @Test
    void claimedBackFaceHasNoVisiblePointsEvenWithoutAWall() {
        assertFalse(OcclusionGeometry.visiblePoints(EYE, TARGET, Direction.NORTH, List.of())
                .isEmpty());
        assertTrue(OcclusionGeometry.visiblePoints(EYE, TARGET, Direction.SOUTH, List.of())
                .isEmpty());
    }

    @Test
    void reachMustIntersectTheRemainingVisibleRegion() {
        var target = box(2, -2, 0, 2, 2, 4);
        var coverNearPart = box(1, -4, -1, 1.5, 4, 1);
        assertTrue(OcclusionGeometry.hasVisiblePoint(EYE, target, null, List.of(coverNearPart), null, 5));
        assertFalse(OcclusionGeometry.hasVisiblePoint(EYE, target, null, List.of(coverNearPart), null, 2.1));
        assertFalse(OcclusionGeometry.hasVisiblePoint(EYE, target, null, List.of(), null, 2));
    }

    @Test
    void aFaceOverrideMaskMustCrossTheRayBeforeTheOutline() {
        assertTrue(
                OcclusionGeometry.hasVisiblePoint(EYE, TARGET, null, List.of(), List.of(box(-1, -1, 2, 1, 1, 2)), 10));
        assertFalse(
                OcclusionGeometry.hasVisiblePoint(EYE, TARGET, null, List.of(), List.of(box(-1, -1, 8, 1, 1, 8)), 10));
    }

    @Test
    void aFaceFlushWithTheBlockerIsCoveredButAnEntityCanWinTheTie() {
        var eye = new Vec3(-1, .5, 0);
        var face = box(0, 0, 1, 1, 1, 1);
        var wall = List.of(box(0, 0, 1, 1, 1, 2));
        assertEquals(Boolean.FALSE, OcclusionProofs.visible(eye, face, null, wall, null, 5, false));
        assertTrue(OcclusionGeometry.visiblePoints(eye, face, null, wall).isEmpty());
        assertFalse(OcclusionGeometry.hasVisiblePoint(eye, face, null, wall, null, 5));
        assertTrue(OcclusionGeometry.hasEntityVisiblePoint(eye, face, wall, 5));

        var gap = List.of(box(0, 0, 1, Math.nextDown(1.0), 1, 2));
        assertTrue(OcclusionGeometry.hasVisiblePoint(eye, face, null, gap, null, 5));
        assertTrue(OcclusionGeometry.hasVisiblePoint(new Vec3(.5, .5, 1), face, null, wall, null, 5));
    }

    private static SimpleCollisionBox box(double x0, double y0, double z0, double x1, double y1, double z1) {
        return new SimpleCollisionBox(x0, y0, z0, x1, y1, z1);
    }
}
