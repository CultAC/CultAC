package ac.cult.cultac.utils.visibility;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ConvexRegionTest {
    @Test
    void subtractingAPlaneThroughVerticesPreservesItsExactBoundary() {
        for (boolean strict : new boolean[] {false, true}) {
            var region = square().subtract(List.of(plane(1, 1, 0, strict)));
            assertEquals(1, region.size());
            var outside = region.getFirst();
            for (double[] point : new double[][] {{-1, 1}, {0, 0}, {1, -1}}) {
                assertEquals(strict, contains(outside, point[0], point[1]));
            }
            double tiny = Math.scalb(1, -45);
            assertTrue(contains(outside, tiny, 0));
            assertFalse(contains(outside, -tiny, 0));
            assertTrue(contains(outside, 1, 1));
            assertFalse(contains(outside, -1, -1));
        }
    }

    @Test
    void unchangedClosedVerticesStillRetainEveryOpenEdge() {
        var region = square().clip(plane(-1, 0, 0, true)); // x > 0
        region = region.clip(plane(0, 1, -1, true)); // y < 1, same closed vertices
        var outside = region.subtract(List.of(plane(0, -1, 0, false))).getFirst(); // y < 0
        double tiny = Math.scalb(1, -45);
        assertTrue(contains(outside, tiny, -tiny));
        assertFalse(contains(outside, 0, -tiny));
        assertFalse(contains(outside, tiny, 0));
        assertFalse(contains(region, 1, 1));
        assertTrue(contains(region, 1, 1 - tiny));
    }

    @Test
    void subtractingFromLinesAndPointsDoesNotInventOrDiscardBoundaryHits() {
        var line = square().clip(plane(1, 0, 0, false)).clip(plane(-1, 0, 0, false));
        var outside = line.subtract(List.of(plane(0, 1, 0, false))).getFirst();
        assertTrue(contains(outside, 0, Math.scalb(1, -45)));
        assertFalse(contains(outside, 0, 0));
        assertFalse(contains(outside, Math.scalb(1, -45), 1));
        var point = line.clip(plane(0, 1, 0, false)).clip(plane(0, -1, 0, false));
        assertTrue(point.subtract(List.of(plane(1, 0, 0, false))).isEmpty());
        assertTrue(contains(point.subtract(List.of(plane(1, 0, 0, true))).getFirst(), 0, 0));
    }

    @Test
    void halfPlaneSignsMatchReducedArithmeticOnEdgeValues() {
        double limit = Math.scalb(1.0, 62);
        List<ExactFraction> values = new ArrayList<>();
        for (int sign : new int[] {1, -1}) {
            for (ExactFraction value : List.of(
                    ExactFraction.ONE,
                    q(.1),
                    q(1).divide(q(3)),
                    q(Math.scalb(1.0, 61)).add(q(Math.scalb(1.0, 61) - 1024)).add(q(1023)),
                    q(limit),
                    q(1).divide(q(limit)),
                    q(.1).multiply(q(.7)),
                    q(.3).divide(q(.7)).multiply(q(65.62).subtract(q(64))),
                    q(Double.MAX_VALUE),
                    q(Double.MIN_VALUE))) values.add(sign > 0 ? value : value.negate());
        }
        values.add(ExactFraction.ZERO);
        for (var a : values)
            for (var x : values)
                for (var b : values)
                    for (var y : values) {
                        var sum = a.multiply(x).add(b.multiply(y));
                        for (var c : List.of(sum.negate(), sum.negate().add(values.get(5)), values.get(3)))
                            assertSameSign(a, x, b, y, c);
                    }
        for (var a : values)
            for (var x : values)
                for (var c : values) {
                    assertSameSign(a, x, values.get(2), values.get(6), c);
                    assertSameSign(a, x, ExactFraction.ZERO, values.get(0), c);
                }
    }

    @Test
    void halfPlaneSignsMatchReducedArithmeticOnRandomGeometry() {
        var random = new Random(0x51647);
        for (int i = 0; i < 200_000; i++) {
            var a = coordinate(random);
            var x = random.nextBoolean()
                    ? coordinate(random)
                    : coordinate(random).divide(coordinate(random));
            var b = random.nextInt(4) == 0 ? ExactFraction.ZERO : coordinate(random);
            var y = random.nextBoolean()
                    ? coordinate(random)
                    : coordinate(random).multiply(coordinate(random));
            var c = a.multiply(x).add(b.multiply(y)).negate();
            switch (random.nextInt(4)) {
                case 0 -> {}
                case 1 -> c = c.add(q(Math.scalb(random.nextGaussian(), -random.nextInt(120))));
                case 2 -> c = coordinate(random).multiply(coordinate(random));
                default -> c = c.multiply(q(1 + Math.scalb(random.nextGaussian(), -50)));
            }
            assertSameSign(a, x, b, y, c);
        }
    }

    @Test
    void subtractMatchesClippingByTheNegatedPlaneOnEdgeCases() {
        var square = square();
        var line = square.clip(plane(1, 0, 0, false)).clip(plane(-1, 0, 0, false));
        var point = line.clip(plane(0, 1, 0, false)).clip(plane(0, -1, 0, false));
        var open = square.clip(plane(-1, 0, 0, true)).clip(plane(0, 1, -1, true));
        var zero = ExactFraction.ZERO;
        for (var region : List.of(square, line, point, open)) {
            for (boolean strict : new boolean[] {false, true}) {
                for (var plane : List.of(
                        plane(1, 1, 0, strict),
                        plane(1, 0, -1, strict),
                        plane(1, 0, 1, strict),
                        plane(0, -1, -1, strict),
                        plane(1, 0, 0, strict),
                        plane(0, 1, 0, strict),
                        plane(1, 1, -2, strict),
                        plane(1, 1, 2, strict),
                        plane(.1, -.7, 1. / 3, strict),
                        new ConvexRegion.HalfPlane(zero, zero, zero, strict),
                        new ConvexRegion.HalfPlane(zero, zero, ExactFraction.ONE, strict),
                        new ConvexRegion.HalfPlane(zero, zero, ExactFraction.MINUS_ONE, strict))) {
                    assertSubtractParity(region, List.of(plane));
                    assertSubtractParity(region, List.of(plane, plane(-1, 1, 0, !strict), plane(0, 1, -.5, strict)));
                }
            }
        }
    }

    @Test
    void subtractMatchesClippingByTheNegatedPlaneOnRandomRegions() {
        var random = new Random(0x2C0B1);
        for (int i = 0; i < 20_000; i++) {
            var region = randomRegion(random);
            if (region == null) continue;
            for (var part : assertSubtractParity(region, randomShadow(random, region)))
                assertSubtractParity(part, randomShadow(random, part));
        }
    }

    private static ConvexRegion randomRegion(Random random) {
        var x = List.of(coordinate(random), coordinate(random));
        var y = List.of(coordinate(random), coordinate(random));
        boolean xOrder = x.get(0).compareTo(x.get(1)) <= 0, yOrder = y.get(0).compareTo(y.get(1)) <= 0;
        ConvexRegion region = ConvexRegion.rectangle(
                x.get(xOrder ? 0 : 1), y.get(yOrder ? 0 : 1), x.get(xOrder ? 1 : 0), y.get(yOrder ? 1 : 0));
        for (int n = random.nextInt(4); n > 0 && region != null; n--)
            region = region.clip(randomPlane(random, region, random.nextBoolean()));
        return region;
    }

    private static List<ConvexRegion.HalfPlane> randomShadow(Random random, ConvexRegion region) {
        List<ConvexRegion.HalfPlane> shadow = new ArrayList<>();
        boolean strict = random.nextInt(4) == 0;
        for (int n = 1 + random.nextInt(5); n > 0; n--) shadow.add(randomPlane(random, region, strict));
        return shadow;
    }

    /** A plane through a vertex, an edge point or a random offset, with zero, dyadic or fractional normals. */
    private static ConvexRegion.HalfPlane randomPlane(Random random, ConvexRegion region, boolean strict) {
        var a = random.nextInt(6) == 0 ? ExactFraction.ZERO : coordinate(random);
        var b = random.nextInt(6) == 0 ? ExactFraction.ZERO : coordinate(random);
        if (random.nextInt(4) == 0) a = a.divide(coordinate(random).add(q(1. / 7)));
        List<ConvexRegion.Point> vertices = vertices(region);
        var vertex = vertices.get(random.nextInt(vertices.size()));
        var through = switch (random.nextInt(3)) {
            case 0 -> vertex;
            case 1 -> vertex.interpolate(vertices.get(random.nextInt(vertices.size())), q(random.nextInt(9) / 8.0));
            default -> new ConvexRegion.Point(coordinate(random), coordinate(random));
        };
        var c = a.multiply(through.x()).add(b.multiply(through.y())).negate();
        return new ConvexRegion.HalfPlane(a, b, c, strict);
    }

    /** Asserts {@link ConvexRegion#subtract} equals clipping by each plane's explicitly negated complement. */
    private static List<ConvexRegion> assertSubtractParity(ConvexRegion region, List<ConvexRegion.HalfPlane> shadow) {
        List<ConvexRegion> expected = new ArrayList<>();
        ConvexRegion remaining = region;
        for (var plane : shadow) {
            var complement = new ConvexRegion.HalfPlane(
                    plane.a().negate(), plane.b().negate(), plane.c().negate(), !plane.strict());
            var part = remaining.clip(complement);
            if (part != null) expected.add(part);
            remaining = remaining.clip(plane);
            if (remaining == null) break;
        }
        var actual = region.subtract(shadow);
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            List<ConvexRegion.Point> expectedVertices = vertices(expected.get(i)),
                    actualVertices = vertices(actual.get(i));
            assertEquals(expectedVertices.size(), actualVertices.size());
            for (int j = 0; j < expectedVertices.size(); j++) {
                assertIdentical(
                        expectedVertices.get(j).x(), actualVertices.get(j).x());
                assertIdentical(
                        expectedVertices.get(j).y(), actualVertices.get(j).y());
            }
            List<ConvexRegion.HalfPlane> expectedBoundaries = boundaries(expected.get(i)),
                    actualBoundaries = boundaries(actual.get(i));
            assertEquals(expectedBoundaries.size(), actualBoundaries.size());
            for (int j = 0; j < expectedBoundaries.size(); j++) {
                var want = unflipped(expectedBoundaries.get(j));
                var plane = actualBoundaries.get(j);
                var got = unflipped(plane);
                assertIdentical(want.a(), got.a());
                assertIdentical(want.b(), got.b());
                assertIdentical(want.c(), got.c());
                assertEquals(want.strict(), got.strict());
                for (var vertex : actualVertices) assertEquals(want.signum(vertex), plane.signum(vertex));
            }
        }
        return actual;
    }

    private static ConvexRegion.HalfPlane unflipped(ConvexRegion.HalfPlane plane) {
        return plane.flipped()
                ? new ConvexRegion.HalfPlane(
                        plane.a().negate(), plane.b().negate(), plane.c().negate(), plane.strict())
                : plane;
    }

    private static void assertIdentical(ExactFraction expected, ExactFraction actual) {
        assertEquals(0, expected.compareTo(actual));
        assertEquals(expected.lowerBound(), actual.lowerBound());
        assertEquals(expected.upperBound(), actual.upperBound());
    }

    private static List<ConvexRegion.Point> vertices(ConvexRegion region) {
        return field(region, "vertices");
    }

    private static List<ConvexRegion.HalfPlane> boundaries(ConvexRegion region) {
        return field(region, "openBoundaries");
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(ConvexRegion region, String name) {
        try {
            var field = ConvexRegion.class.getDeclaredField(name);
            field.setAccessible(true);
            return (T) field.get(region);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** A box coordinate relative to an eye, as the occlusion geometry derives them. */
    private static ExactFraction coordinate(Random random) {
        double eye = (random.nextDouble() - .5) * Math.scalb(1.0, random.nextInt(26));
        double box = Math.floor(eye) + random.nextInt(9) - 4 + random.nextInt(17) / 16.0;
        var value = q(box).subtract(q(eye));
        return random.nextInt(8) == 0 ? value.negate() : value;
    }

    private static void assertSameSign(
            ExactFraction a, ExactFraction x, ExactFraction b, ExactFraction y, ExactFraction c) {
        int expected = a.multiply(x).add(b.multiply(y)).add(c).signum();
        assertEquals(expected, ExactFraction.signumOfSum(a, x, b, y, c));
        assertEquals(expected, new ConvexRegion.HalfPlane(a, b, c, false).signum(new ConvexRegion.Point(x, y)));
    }

    private static ConvexRegion square() {
        return ConvexRegion.rectangle(q(-1), q(-1), q(1), q(1));
    }

    private static boolean contains(ConvexRegion region, double x, double y) {
        for (var plane : List.of(
                plane(1, 0, -x, false), plane(-1, 0, x, false), plane(0, 1, -y, false), plane(0, -1, y, false))) {
            region = region.clip(plane);
            if (region == null) return false;
        }
        return true;
    }

    private static ConvexRegion.HalfPlane plane(double a, double b, double c, boolean strict) {
        return new ConvexRegion.HalfPlane(q(a), q(b), q(c), strict);
    }

    private static ExactFraction q(double value) {
        return ExactFraction.of(value);
    }
}
