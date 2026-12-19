package ac.cult.blocksim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import ac.cult.blocksim.data.Box;
import ac.cult.blocksim.engine.shapes.BooleanOp;
import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.blocksim.engine.shapes.VoxelShape;
import java.util.BitSet;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class VoxelShapeCollideParityTest {
    private static final double EPS = Shapes.EPSILON;

    @Test
    void collideTranslatedAxisMethodsMatchMaterializedMoveAcrossAdversarialAndRandomInputs() {
        List<VoxelShape> shapes = testShapes();
        double[] distances = {
            -10.0, -1.0, -0.2, -Math.nextUp(EPS), -EPS, -Math.nextDown(EPS), -1e-8, -1e-16, -0.0,
            0.0, 1e-16, 1e-8, Math.nextDown(EPS), EPS, Math.nextUp(EPS), 0.2, 1.0, 10.0,
            Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NaN
        };
        double[][] offsets = {
            {0.0, 0.0, 0.0},
            {-0.0, -0.0, -0.0},
            {4.0, 64.0, -12.0},
            {30_000_000.0, 256.0, -30_000_000.0},
            {0.125, -0.3333333333333333, 0.75},
            {Double.MAX_VALUE, -Double.MAX_VALUE, 0.0},
            {Double.NaN, 0.0, 0.0},
            {0.0, Double.POSITIVE_INFINITY, 0.0},
            {0.0, 0.0, Double.NEGATIVE_INFINITY}
        };

        // Explicit -0.0 face/gap sign cases where 0.0 + (-0.0) must remain +0.0.
        for (double maxX : new double[] {0.0, -0.0, -EPS, EPS}) {
            double minX = maxX - 0.6;
            for (double distance : distances) {
                assertCollideParity(Shapes.block(), 0, minX, 0.1, 0.1, maxX, 0.9, 0.9, distance, -0.0, -0.0, -0.0);
                assertCollideParity(Shapes.block(), 1, 0.1, minX, 0.1, 0.9, maxX, 0.9, distance, -0.0, -0.0, -0.0);
                assertCollideParity(Shapes.block(), 2, 0.1, 0.1, minX, 0.9, 0.9, maxX, distance, -0.0, -0.0, -0.0);
            }
        }

        Random rng = new Random(0xC0111DE5L);
        int cases = 0;
        for (VoxelShape shape : shapes) {
            for (double[] off : offsets) {
                double ox = off[0], oy = off[1], oz = off[2];
                for (int trial = 0; trial < 24; trial++) {
                    double[] lo = new double[3];
                    double[] hi = new double[3];
                    for (int axis = 0; axis < 3; axis++) {
                        double offset = axis == 0 ? ox : axis == 1 ? oy : oz;
                        double base = shape.coordinateAt(axis, rng.nextInt(shape.coordinateCount(axis)))
                                + (Double.isFinite(offset) ? offset : 0.0);
                        double delta = switch (trial % 8) {
                            case 0 -> -EPS;
                            case 1 -> -Math.nextDown(EPS);
                            case 2 -> -1e-16;
                            case 3 -> 0.0;
                            case 4 -> 1e-16;
                            case 5 -> Math.nextDown(EPS);
                            case 6 -> EPS;
                            default -> (rng.nextDouble() - 0.5) * 2.0;
                        };
                        double width = trial == 23 ? 0.0 : (axis == 1 ? 1.8 : 0.6);
                        if ((trial & 1) == 0) {
                            lo[axis] = base + delta;
                            hi[axis] = Math.max(lo[axis], lo[axis] + width);
                        } else {
                            hi[axis] = base + delta;
                            lo[axis] = Math.min(hi[axis], hi[axis] - width);
                        }
                    }
                    for (int axis = 0; axis < 3; axis++) {
                        for (double distance : distances) {
                            assertCollideParity(shape, axis, lo[0], lo[1], lo[2], hi[0], hi[1], hi[2], distance, ox, oy, oz);
                            cases++;
                        }
                    }
                }
            }
        }
        if (cases < 100_000) fail("Expected at least 100,000 parity cases, ran " + cases);
    }

    @Test
    void collideTranslatedValidatesInvalidBoundsIdentically() {
        double[][] invalidBoxes = {
            {Double.NaN, 0, 0, 1, 1, 1},
            {0, Double.NaN, 0, 1, 1, 1},
            {0, 0, Double.NaN, 1, 1, 1},
            {0, 0, 0, Double.NaN, 1, 1},
            {0, 0, 0, 1, Double.NaN, 1},
            {0, 0, 0, 1, 1, Double.NaN},
            {2, 0, 0, 1, 1, 1},
            {0, 2, 0, 1, 1, 1},
            {0, 0, 2, 1, 1, 1}
        };
        for (VoxelShape shape : List.of(Shapes.empty(), Shapes.block(), Shapes.create(0, 0, 0, 1, 0.5, 1))) {
            for (double[] b : invalidBoxes) {
                IllegalArgumentException ref = assertThrows(
                        IllegalArgumentException.class,
                        () -> shape.collide(0, b[0], b[1], b[2], b[3], b[4], b[5], 0.5));
                IllegalArgumentException ex = assertThrows(
                        IllegalArgumentException.class,
                        () -> shape.collideTranslatedX(b[0], b[1], b[2], b[3], b[4], b[5], 0.5, 1, 2, 3));
                IllegalArgumentException ey = assertThrows(
                        IllegalArgumentException.class,
                        () -> shape.collideTranslatedY(b[0], b[1], b[2], b[3], b[4], b[5], 0.5, 1, 2, 3));
                IllegalArgumentException ez = assertThrows(
                        IllegalArgumentException.class,
                        () -> shape.collideTranslatedZ(b[0], b[1], b[2], b[3], b[4], b[5], 0.5, 1, 2, 3));
                assertEquals(ref.getMessage(), ex.getMessage());
                assertEquals(ref.getMessage(), ey.getMessage());
                assertEquals(ref.getMessage(), ez.getMessage());
            }
        }
    }

    @Test
    void intersectsAabbMatchesJoinIsNotEmptyAcrossSingleAndMultiCellShapes() {
        List<VoxelShape> shapes = testShapes();
        double[][] offsets = {
            {0.0, 0.0, 0.0},
            {-0.0, -0.0, -0.0},
            {4.0, 64.0, -12.0},
            {30_000_000.0, 256.0, -30_000_000.0},
            {1e15, -1e15, 0.0},
            {0.013, -0.021, 0.037}
        };
        double[] widths = {EPS / 2, EPS, Math.nextUp(EPS), 2 * EPS, 0.2, 1.8};
        Random rng = new Random(0x147E25EC7L);
        for (VoxelShape shape : shapes) {
            if (shape.isEmpty()) continue;
            for (double[] off : offsets) {
                VoxelShape moved = shape.move(off[0], off[1], off[2]);
                for (int trial = 0; trial < 48; trial++) {
                    double[] lo = new double[3];
                    double[] hi = new double[3];
                    for (int axis = 0; axis < 3; axis++) {
                        double face = shape.coordinateAt(axis, rng.nextInt(shape.coordinateCount(axis))) + off[axis];
                        double delta = (trial % 9 - 4) * (EPS / 2);
                        double width = widths[rng.nextInt(widths.length)];
                        if ((trial & 1) == 0) {
                            lo[axis] = face + delta;
                            hi[axis] = lo[axis] + width;
                        } else {
                            hi[axis] = face + delta;
                            lo[axis] = hi[axis] - width;
                        }
                    }
                    VoxelShape query = Shapes.create(lo[0], lo[1], lo[2], hi[0], hi[1], hi[2]);
                    boolean expected = Shapes.joinIsNotEmpty(moved, query, BooleanOp.AND);
                    boolean actualShape = shape.intersectsAabb(query, off[0], off[1], off[2], true);
                    boolean actualRaw = shape.intersectsAabb(lo[0], lo[1], lo[2], hi[0], hi[1], hi[2], off[0], off[1], off[2], true);
                    assertEquals(expected, actualShape);
                    assertEquals(expected, actualRaw);
                }
            }
        }
    }

    private static void assertCollideParity(
            VoxelShape shape,
            int axis,
            double minX,
            double minY,
            double minZ,
            double maxX,
            double maxY,
            double maxZ,
            double distance,
            double ox,
            double oy,
            double oz) {
        double expected = referenceCollideTranslated(shape, axis, minX, minY, minZ, maxX, maxY, maxZ, distance, ox, oy, oz);
        double actualAxis = switch (axis) {
            case 0 -> shape.collideTranslatedX(minX, minY, minZ, maxX, maxY, maxZ, distance, ox, oy, oz);
            case 1 -> shape.collideTranslatedY(minX, minY, minZ, maxX, maxY, maxZ, distance, ox, oy, oz);
            default -> shape.collideTranslatedZ(minX, minY, minZ, maxX, maxY, maxZ, distance, ox, oy, oz);
        };
        double actualDispatch = shape.collideTranslated(axis, minX, minY, minZ, maxX, maxY, maxZ, distance, ox, oy, oz);
        if (Double.doubleToRawLongBits(expected) != Double.doubleToRawLongBits(actualAxis)) {
            fail("Axis mismatch axis=" + axis + " expected=" + expected + " actual=" + actualAxis
                    + " dist=" + distance + " off=(" + ox + "," + oy + "," + oz + ")");
        }
        if (Double.doubleToRawLongBits(expected) != Double.doubleToRawLongBits(actualDispatch)) {
            fail("Dispatch mismatch axis=" + axis + " expected=" + expected + " actual=" + actualDispatch);
        }
    }

    private static double referenceCollideTranslated(
            VoxelShape shape,
            int axis,
            double minX,
            double minY,
            double minZ,
            double maxX,
            double maxY,
            double maxZ,
            double distance,
            double ox,
            double oy,
            double oz) {
        Box.validateBounds(minX, minY, minZ, maxX, maxY, maxZ);
        if (shape.isEmpty()) return distance;
        if (Math.abs(distance) < EPS) return 0.0;
        return shape.move(ox, oy, oz).collide(axis, minX, minY, minZ, maxX, maxY, maxZ, distance);
    }

    private static List<VoxelShape> testShapes() {
        VoxelShape hole = Shapes.create(0.25, 0, 0.25, 0.75, 1, 0.75);
        VoxelShape ring = Shapes.join(Shapes.block(), hole, BooleanOp.ONLY_FIRST);
        VoxelShape stairs = Shapes.join(
                Shapes.create(0, 0, 0, 1, 0.5, 1),
                Shapes.create(0.5, 0.5, 0, 1, 1, 1),
                BooleanOp.OR);
        BitSet subEpsCells = new BitSet();
        subEpsCells.set(0);
        subEpsCells.set(2);
        VoxelShape subEps = Shapes.fromGrid(new double[][] {{0, 5e-8, 0.5, 1}, {0, 1}, {0, 1}}, false, subEpsCells);
        return List.of(
                Shapes.empty(),
                Shapes.block(),
                Shapes.create(0, 0, 0, 1, 0.5, 1),
                Shapes.create(0, 0.5, 0, 1, 1, 1),
                Shapes.create(0, 0, 0, 1, 0.0625, 1),
                Shapes.create(0.1, 0.2, 0.3, 0.7, 0.8, 0.9),
                ring,
                stairs,
                subEps);
    }
}
