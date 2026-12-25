package ac.cult.cultac.checks.impl.movement;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;
import java.util.Arrays;
import java.util.List;

/**
 * A boat's tick that left its height unchanged although one of its vertical distances is past the collision epsilon.
 * The height shows neither a distance Shapes#collide returned 0 for, which leaves the vertical deltaMovement at 0, nor
 * one Entity#move held back with setPos, which leaves the deltaMovement alone. Each vertical deltaMovement the boat may
 * start from gives its own ground and its own deltaMovement for the next tick.
 */
final class StillBoat {
    /** Entity#move sets no position for a cut move of at most this length, squared. */
    private static final double SET_POS_GUARD = 1.0E-7D;

    private static final int MOST_SPEEDS = 8;

    private final double[] onGround = new double[MOST_SPEEDS];
    private final double[] offGround = new double[MOST_SPEEDS];
    private int grounded;
    private int airborne;
    private boolean gathered = true;
    private boolean overflows;

    private StillBoat() {}

    /**
     * The tick judged from {@code starts}, every vertical deltaMovement the boat may have started from; null where
     * they are unknown. Returns null for a tick this class does not describe.
     */
    static StillBoat judge(CultPlayer player, PredictionResult result, double[] starts) {
        List<PredictionResult> realities = result.getRealities();
        if (realities == null || realities.isEmpty()) return null;
        boolean narrowed = starts != null && anyStartsFrom(realities, starts);
        boolean pastEpsilon = narrowed && !(starts.length == 1 && starts[0] == 0.0D);
        SimpleCollisionBox small = null;
        for (int i = 0, size = realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            if (reality.getTarget().y != 0.0D || reality.getSimulationContext().consumesStuckSpeed()) return null;
            if (narrowed && !startsFrom(reality, starts)) continue;
            SimpleCollisionBox valid = reality.getValidMovements().getCollisionIgnoredMaxStartingVelExtents();
            boolean past = !belowEpsilon(valid.minY) || !belowEpsilon(valid.maxY);
            if (past && stopsVertically(reality.getCollideAxisData())) return null;
            pastEpsilon |= past;
            if (belowEpsilon(valid.minY) || belowEpsilon(valid.maxY)) {
                small = small == null ? valid.copy() : small.union(valid);
            }
        }
        if (!pastEpsilon) return null;

        DesyncStatus gather = DesyncStatus.TRUE;
        boolean nearBorder = false;
        if (small != null) {
            small.minY = Math.max(small.minY, -SimpleCollisionBox.COLLISION_EPSILON);
            small.maxY = Math.min(small.maxY, SimpleCollisionBox.COLLISION_EPSILON);
            gather = VehicleColliderGather.gathers(player, result, small);
            nearBorder = gather == DesyncStatus.UNKNOWN
                    && VehicleColliderGather.borderAlone(player, result, small) != DesyncStatus.FALSE;
        }
        StillBoat still = new StillBoat();
        for (int i = 0, size = realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            if (narrowed && !startsFrom(reality, starts)) continue;
            SimpleCollisionBox valid = reality.getValidMovements().getCollisionIgnoredMaxStartingVelExtents();
            still.add(reality, valid, valid.minY, gather, nearBorder);
            if (valid.maxY != valid.minY) still.add(reality, valid, valid.maxY, gather, nearBorder);
        }
        return still.overflows || still.grounded + still.airborne == 0 ? null : still;
    }

    private void add(
            PredictionResult reality,
            SimpleCollisionBox valid,
            double distance,
            DesyncStatus gather,
            boolean nearBorder) {
        boolean still = reality.getTarget().lengthSqr() == 0.0D;
        if (!belowEpsilon(distance)) {
            // A distance past the epsilon changes the height unless Entity#move held it back with a cut one.
            if (still
                    && distance * distance <= SET_POS_GUARD
                    && horizontal(valid, false) >= SET_POS_GUARD) addAirborne(distance);
            return;
        }
        // Only a collider cuts a move that long to none, or a distance that changes the height.
        double from = reality.getSimulationContext().getStart().y;
        boolean cut = still && horizontal(valid, true) > SET_POS_GUARD || nearBorder && from + distance != from;
        if (gather != DesyncStatus.FALSE || cut) {
            if (distance < 0.0D) addGrounded();
            else addAirborne(0.0D);
        }
        if (gather != DesyncStatus.TRUE && !cut) {
            gathered = false;
            addAirborne(distance);
        }
    }

    private void addGrounded() {
        grounded = add(onGround, grounded, 0.0D);
    }

    private void addAirborne(double speed) {
        airborne = add(offGround, airborne, speed);
    }

    private int add(double[] speeds, int count, double speed) {
        for (int i = 0; i < count; i++) {
            if (speeds[i] == speed) return count;
        }
        if (count == MOST_SPEEDS) {
            overflows = true;
            return count;
        }
        speeds[count] = speed;
        return count + 1;
    }

    /** Whether Entity#collide gathered a collider whichever start the boat had. */
    boolean gathered() {
        return gathered;
    }

    DesyncStatus ground() {
        if (airborne == 0) return DesyncStatus.TRUE;
        return grounded == 0 ? DesyncStatus.FALSE : DesyncStatus.UNKNOWN;
    }

    /** The vertical deltaMovements the boat may keep after it reported {@code claim} as its onGround. */
    double[] speedsAfter(boolean claim) {
        if (claim && grounded > 0) return Arrays.copyOf(onGround, grounded);
        return airborne > 0 ? Arrays.copyOf(offGround, airborne) : Arrays.copyOf(onGround, grounded);
    }

    private static boolean belowEpsilon(double distance) {
        return Math.abs(distance) < SimpleCollisionBox.COLLISION_EPSILON;
    }

    /** The least, or the greatest, squared horizontal length of the {@code valid} movements. */
    private static double horizontal(SimpleCollisionBox valid, boolean least) {
        double x = length(valid.minX, valid.maxX, least);
        double z = length(valid.minZ, valid.maxZ, least);
        return x * x + z * z;
    }

    private static double length(double min, double max, boolean least) {
        return least ? Math.max(0.0D, Math.max(min, -max)) : Math.max(Math.abs(min), Math.abs(max));
    }

    private static boolean anyStartsFrom(List<PredictionResult> realities, double[] starts) {
        for (int i = 0, size = realities.size(); i < size; i++) {
            if (startsFrom(realities.get(i), starts)) return true;
        }
        return false;
    }

    private static boolean startsFrom(PredictionResult reality, double[] starts) {
        for (double start : starts) {
            if (reality.getInitialStartingVel().y == start) return true;
        }
        return false;
    }

    private static boolean stopsVertically(CollideAxisData collide) {
        return stops(collide.getYNeg()) || stops(collide.getYPos());
    }

    private static boolean stops(CollideAxisData.CollideResult collide) {
        return collide != null && collide.isLikelyCollide();
    }
}
