package ac.cult.cultac.network;

import ac.cult.cultac.utils.math.Vec3;

/** Player#maybeBackOffFromEdge over a flat floor, for computing a client's moves. */
final class ClientEdgeBackOff {
    private static final double HALF_WIDTH = 0.6F / 2.0F;
    private static final double STEP = 0.05;

    private ClientEdgeBackOff() {}

    /** Whether any floor is under a box with these horizontal sides. */
    @FunctionalInterface
    interface Floor {
        boolean holds(double minX, double minZ, double maxX, double maxZ);
    }

    /** The horizontal move left of {@code delta} for a sneaking player at {@code at}; y stays. */
    static Vec3 of(Floor floor, Vec3 at, Vec3 delta) {
        double x = delta.x;
        double z = delta.z;
        double stepX = Math.signum(x) * STEP;
        double stepZ = Math.signum(z) * STEP;
        while (x != 0.0 && falls(floor, at, x, 0.0)) x = shortened(x, stepX);
        while (z != 0.0 && falls(floor, at, 0.0, z)) z = shortened(z, stepZ);
        while (x != 0.0 && z != 0.0 && falls(floor, at, x, z)) {
            x = shortened(x, stepX);
            z = shortened(z, stepZ);
        }
        return new Vec3(x, delta.y, z);
    }

    private static double shortened(double move, double step) {
        return Math.abs(move) <= STEP ? 0.0 : move - step;
    }

    /** Player#canFallAtLeast. */
    private static boolean falls(Floor floor, Vec3 at, double x, double z) {
        return !floor.holds(
                at.x - HALF_WIDTH + 1.0E-7 + x,
                at.z - HALF_WIDTH + 1.0E-7 + z,
                at.x + HALF_WIDTH - 1.0E-7 + x,
                at.z + HALF_WIDTH - 1.0E-7 + z);
    }
}
