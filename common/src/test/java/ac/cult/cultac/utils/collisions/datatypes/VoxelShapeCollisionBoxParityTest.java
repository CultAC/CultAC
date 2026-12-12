package ac.cult.cultac.utils.collisions.datatypes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import ac.cult.blocksim.data.Box;
import ac.cult.blocksim.engine.shapes.BooleanOp;
import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.blocksim.engine.shapes.VoxelShape;
import ac.cult.cultac.utils.nmsutil.Collisions;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class VoxelShapeCollisionBoxParityTest {
    private static final double EPS = Shapes.EPSILON;

    @Test
    void fullBlockSingleCellAndMultiCellCollideAndOverlapAreBitIdentical() {
        VoxelShape slab = Shapes.create(0, 0, 0, 1, 0.5, 1);
        VoxelShape custom = Shapes.create(0.1, 0.2, 0.3, 0.7, 0.8, 0.9);
        VoxelShape stairs =
                Shapes.join(Shapes.create(0, 0, 0, 1, 0.5, 1), Shapes.create(0.5, 0.5, 0, 1, 1, 1), BooleanOp.OR);
        List<VoxelShape> shapes = List.of(Shapes.block(), slab, custom, stairs);
        double[] distances = {
            -10.0,
            -0.5,
            -Math.nextUp(EPS),
            -EPS,
            -Math.nextDown(EPS),
            -1e-8,
            -0.0,
            0.0,
            1e-8,
            Math.nextDown(EPS),
            EPS,
            Math.nextUp(EPS),
            0.5,
            10.0,
            Double.NEGATIVE_INFINITY,
            Double.POSITIVE_INFINITY,
            Double.NaN
        };
        double[][] offsets = {
            {0.0, 0.0, 0.0},
            {-0.0, -0.0, -0.0},
            {4.0, 64.0, -12.0},
            {30_000_000.0, 256.0, -30_000_000.0},
            {0.125, -0.25, 0.5},
            {Double.MAX_VALUE, -Double.MAX_VALUE, 0.0},
            {Double.NaN, 0.0, 0.0},
            {0.0, Double.POSITIVE_INFINITY, 0.0}
        };

        // Explicit -0.0 sign parity for full-block fast path.
        VoxelShapeCollisionBox negZeroFull = new VoxelShapeCollisionBox(Shapes.block(), true).offset(-0.0, -0.0, -0.0);
        VoxelShape movedNegZero = Shapes.block().move(-0.0, -0.0, -0.0);
        for (double max : new double[] {0.0, -0.0, -EPS, EPS}) {
            SimpleCollisionBox actorX = SimpleCollisionBox.between(max - 0.6, 0.1, 0.1, max, 0.9, 0.9);
            SimpleCollisionBox actorY = SimpleCollisionBox.between(0.1, max - 0.6, 0.1, 0.9, max, 0.9);
            SimpleCollisionBox actorZ = SimpleCollisionBox.between(0.1, 0.1, max - 0.6, 0.9, 0.9, max);
            for (double distance : distances) {
                assertSameBits(
                        movedNegZero.collide(
                                0,
                                actorX.minX,
                                actorX.minY,
                                actorX.minZ,
                                actorX.maxX,
                                actorX.maxY,
                                actorX.maxZ,
                                distance),
                        negZeroFull.collideX(actorX, distance, SimpleCollisionBox.AxisEpsilon.JAVA));
                assertSameBits(
                        movedNegZero.collide(
                                1,
                                actorY.minX,
                                actorY.minY,
                                actorY.minZ,
                                actorY.maxX,
                                actorY.maxY,
                                actorY.maxZ,
                                distance),
                        negZeroFull.collideY(actorY, distance, SimpleCollisionBox.AxisEpsilon.JAVA));
                assertSameBits(
                        movedNegZero.collide(
                                2,
                                actorZ.minX,
                                actorZ.minY,
                                actorZ.minZ,
                                actorZ.maxX,
                                actorZ.maxY,
                                actorZ.maxZ,
                                distance),
                        negZeroFull.collideZ(actorZ, distance, SimpleCollisionBox.AxisEpsilon.JAVA));
            }
        }

        // Repeated offset and voxelShape() materialization must drop the [0, 1] unit-cube fast path.
        VoxelShapeCollisionBox doubleOffset = new VoxelShapeCollisionBox(Shapes.block(), true)
                .offset(10.0, 20.0, 30.0)
                .offset(1.0, 2.0, 3.0);
        VoxelShape movedDouble = Shapes.block().move(10.0, 20.0, 30.0).move(1.0, 2.0, 3.0);
        SimpleCollisionBox probe = SimpleCollisionBox.between(10.4, 22.1, 33.1, 10.9, 22.9, 33.9);
        assertSameBits(
                movedDouble.collide(0, probe.minX, probe.minY, probe.minZ, probe.maxX, probe.maxY, probe.maxZ, 0.5),
                doubleOffset.collideX(probe, 0.5, SimpleCollisionBox.AxisEpsilon.JAVA));
        assertEquals(true, doubleOffset.isCollided(SimpleCollisionBox.between(11.0, 22.0, 33.0, 12.0, 23.0, 34.0)));
        assertEquals(false, doubleOffset.isCollided(SimpleCollisionBox.between(1.0, 2.0, 3.0, 2.0, 3.0, 4.0)));

        VoxelShapeCollisionBox materialized = new VoxelShapeCollisionBox(Shapes.block(), true).offset(5.0, 6.0, 7.0);
        VoxelShape matShape = materialized.voxelShape();
        SimpleCollisionBox matProbe = SimpleCollisionBox.between(4.4, 6.1, 7.1, 4.9, 6.9, 7.9);
        assertSameBits(
                matShape.collide(
                        0,
                        matProbe.minX,
                        matProbe.minY,
                        matProbe.minZ,
                        matProbe.maxX,
                        matProbe.maxY,
                        matProbe.maxZ,
                        0.5),
                materialized.collideX(matProbe, 0.5, SimpleCollisionBox.AxisEpsilon.JAVA));

        // Pool reset parity: reusing a pooled full-block collider for a slab and back.
        CollisionBoxPool pool = CollisionBoxPool.current();
        int mark = pool.mark();
        try {
            VoxelShapeCollisionBox pooled = pool.voxel(Shapes.block(), true).offset(4.0, 64.0, -12.0);
            SimpleCollisionBox poolProbe = SimpleCollisionBox.between(3.4, 64.6, -11.9, 3.9, 64.9, -11.1);
            assertSameBits(4.0 - 3.9, pooled.collideX(poolProbe, 0.5, SimpleCollisionBox.AxisEpsilon.JAVA));
            pooled.reset(slab, false).offset(4.0, 64.0, -12.0);
            assertSameBits(0.5, pooled.collideX(poolProbe, 0.5, SimpleCollisionBox.AxisEpsilon.JAVA));
        } finally {
            pool.release(mark);
        }

        Random rng = new Random(0xB04C011L);
        int cases = 0;
        for (VoxelShape shape : shapes) {
            boolean full = shape == Shapes.block();
            for (double[] off : offsets) {
                double ox = off[0], oy = off[1], oz = off[2];
                VoxelShape moved = shape.move(ox, oy, oz);
                VoxelShapeCollisionBox view = new VoxelShapeCollisionBox(shape, full).offset(ox, oy, oz);
                boolean finiteOff = Double.isFinite(ox) && Double.isFinite(oy) && Double.isFinite(oz);
                for (int trial = 0; trial < 48; trial++) {
                    double[] lo = new double[3];
                    double[] hi = new double[3];
                    for (int axis = 0; axis < 3; axis++) {
                        double offset = axis == 0 ? ox : axis == 1 ? oy : oz;
                        double base = shape.coordinateAt(axis, rng.nextInt(shape.coordinateCount(axis)))
                                + (Double.isFinite(offset) ? offset : 0.0);
                        double delta = (trial % 7 - 3) * (EPS / 2);
                        double width = axis == 1 ? 1.8 : 0.6;
                        if ((trial & 1) == 0) {
                            lo[axis] = base + delta;
                            hi[axis] = lo[axis] + width;
                        } else {
                            hi[axis] = base + delta;
                            lo[axis] = hi[axis] - width;
                        }
                    }
                    SimpleCollisionBox actor = SimpleCollisionBox.between(lo[0], lo[1], lo[2], hi[0], hi[1], hi[2]);
                    if (finiteOff) {
                        Box expectedBox = moved.boxes().getFirst();
                        if (moved.boxes().size() == 1) {
                            SimpleCollisionBox refBox = SimpleCollisionBox.between(
                                    expectedBox.minX(),
                                    expectedBox.minY(),
                                    expectedBox.minZ(),
                                    expectedBox.maxX(),
                                    expectedBox.maxY(),
                                    expectedBox.maxZ());
                            assertEquals(refBox.isCollided(actor), view.isCollided(actor));
                            assertEquals(refBox.isIntersected(actor), view.isIntersected(actor));
                        }
                    }
                    for (double distance : distances) {
                        assertSameBits(
                                moved.collide(
                                        0,
                                        actor.minX,
                                        actor.minY,
                                        actor.minZ,
                                        actor.maxX,
                                        actor.maxY,
                                        actor.maxZ,
                                        distance),
                                view.collideX(actor, distance, SimpleCollisionBox.AxisEpsilon.JAVA));
                        assertSameBits(
                                moved.collide(
                                        1,
                                        actor.minX,
                                        actor.minY,
                                        actor.minZ,
                                        actor.maxX,
                                        actor.maxY,
                                        actor.maxZ,
                                        distance),
                                view.collideY(actor, distance, SimpleCollisionBox.AxisEpsilon.JAVA));
                        assertSameBits(
                                moved.collide(
                                        2,
                                        actor.minX,
                                        actor.minY,
                                        actor.minZ,
                                        actor.maxX,
                                        actor.maxY,
                                        actor.maxZ,
                                        distance),
                                view.collideZ(actor, distance, SimpleCollisionBox.AxisEpsilon.JAVA));
                        cases += 3;
                    }
                }
            }
        }
        if (cases < 75_000) fail("Expected at least 75,000 parity cases, ran " + cases);
    }

    @Test
    void fastFullBlockValidatesInvalidBoundsAndCollideAxisHandlesMixedAndEmptyLists() {
        VoxelShapeCollisionBox full = new VoxelShapeCollisionBox(Shapes.block(), true).offset(1, 2, 3);
        SimpleCollisionBox nanBox = new SimpleCollisionBox(Double.NaN, 0, 0, 1, 1, 1);
        SimpleCollisionBox invertedBox = new SimpleCollisionBox(2, 0, 0, 1, 1, 1);
        for (SimpleCollisionBox bad : List.of(nanBox, invertedBox)) {
            assertThrows(
                    IllegalArgumentException.class, () -> full.collideX(bad, 0.5, SimpleCollisionBox.AxisEpsilon.JAVA));
            assertThrows(
                    IllegalArgumentException.class, () -> full.collideY(bad, 0.5, SimpleCollisionBox.AxisEpsilon.JAVA));
            assertThrows(
                    IllegalArgumentException.class, () -> full.collideZ(bad, 0.5, SimpleCollisionBox.AxisEpsilon.JAVA));
        }

        SimpleCollisionBox actor = SimpleCollisionBox.between(0.2, 2.1, 3.1, 0.8, 2.9, 3.9);
        assertSameBits(
                0.5,
                Collisions.collideAxis(0.5, actor, List.of(), Collisions.Axis.X, SimpleCollisionBox.AxisEpsilon.JAVA));
        List<SimpleCollisionBox> mixed = List.of(
                full,
                new VoxelShapeCollisionBox(Shapes.create(0, 0, 0, 1, 0.5, 1)).offset(2, 2, 3),
                new SimpleCollisionBox(1.5, 2.0, 3.0, 2.5, 3.0, 4.0));
        assertSameBits(
                1.0 - 0.8,
                Collisions.collideAxis(0.5, actor, mixed, Collisions.Axis.X, SimpleCollisionBox.AxisEpsilon.JAVA));
    }

    @Test
    void copyFromUpdatesFastUnitCubeAcrossFullAndSlabTransitions() {
        VoxelShape slab = Shapes.create(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
        VoxelShapeCollisionBox full = new VoxelShapeCollisionBox(Shapes.block(), true).offset(1, 2, 3);
        VoxelShapeCollisionBox nonFull = new VoxelShapeCollisionBox(slab, false).offset(1, 2, 3);
        VoxelShapeCollisionBox slot = new VoxelShapeCollisionBox(Shapes.block(), true).offset(0, 0, 0);

        SimpleCollisionBox upperActor = SimpleCollisionBox.between(0.2, 2.6, 3.1, 0.8, 2.9, 3.9);
        SimpleCollisionBox overlapActor = SimpleCollisionBox.between(1.2, 2.6, 3.1, 1.8, 2.9, 3.9);

        slot.copyFrom(full);
        assertSameBits(
                1.0 - 0.8, slot.collideX(upperActor, 0.5, SimpleCollisionBox.AxisEpsilon.JAVA));
        assertTrue(slot.isIntersected(overlapActor));

        slot.copyFrom(nonFull);
        assertSameBits(
                0.5, slot.collideX(upperActor, 0.5, SimpleCollisionBox.AxisEpsilon.JAVA));
        assertFalse(slot.isIntersected(overlapActor));

        slot.copyFrom(full);
        assertSameBits(
                1.0 - 0.8, slot.collideX(upperActor, 0.5, SimpleCollisionBox.AxisEpsilon.JAVA));
        assertTrue(slot.isIntersected(overlapActor));
    }

    private static void assertSameBits(double expected, double actual) {
        if (Double.doubleToRawLongBits(expected) != Double.doubleToRawLongBits(actual)) {
            fail("expected=" + expected + " (0x" + Long.toHexString(Double.doubleToRawLongBits(expected)) + ") actual="
                    + actual + " (0x" + Long.toHexString(Double.doubleToRawLongBits(actual)) + ")");
        }
    }
}
