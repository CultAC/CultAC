package ac.cult.cultac.checks.impl.prediction.checks;

import ac.cult.cultac.checks.impl.prediction.ItemUseBurstResult;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.FluidPush;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.InsideBlock;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.MovementTrace;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.UncertaintyHelper;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import java.util.ArrayList;
import java.util.List;

/** LivingEntity.moveRelative's unit-circle normalization and LocalPlayer's scaled square input. */
public final class ItemUseInput {
    private static final double INVERSE_GOLDEN_RATIO = (Math.sqrt(5) - 1) / 2;
    private static final int GOLDEN_SECTION_STEPS = 80;
    private static final String INERTIA_THRESHOLD = "Inertia threshold";

    private ItemUseInput() {}

    public static ItemUseBurstResult residual(PredictionResult result) {
        return residual(result, base(result));
    }

    /**
     * The point the client's input moves from, and the radius of the disks of unknown direction that widen its input
     * set. Across {@link FluidPush}'s current, the disks crossed before it are undone into {@code reach}, as each moved
     * its whole radius towards the target; the resolved current shifts the point by {@code shiftX}, {@code shiftZ}, or
     * the current's own disk joins {@code reach} where it is not resolved. A resolved current on an entry tick keeps
     * {@link FluidPush.Current#carriedReach} for last tick's push. The widened set is convex, so its offset is
     * the point's offset less {@code reach}.
     */
    record Base(double x, double z, double shiftX, double shiftZ, double reach) {}

    static Base base(PredictionResult result) {
        Vec3 closest = result.getAcceptedClosestToTarget();
        FluidPush.Current current = closest instanceof PredVector vector ? FluidPush.currentAt(vector) : null;
        if (current != null) return base(result, current);
        Base unreached = beforeUnreachedWall(result, closest);
        return unreached != null ? unreached : new Base(closest.x, closest.z, 0, 0, 0);
    }

    /**
     * The point across the current of an accepted movement that Entity#collide clips at a wall the target stops short
     * of, or null. LivingEntity#travel adds the input before Entity#collide, so the input that keeps the client off the
     * wall moves from the whole velocity, not from the clip.
     */
    private static Base beforeUnreachedWall(PredictionResult result, Vec3 clipped) {
        MovementTrace trace = result.getValidMovements() == null
                ? null
                : result.getValidMovements().getClosestTrace();
        if (trace == null
                || !(trace.preCollisionMovement() instanceof PredVector whole)
                || HorizontalAnalyzer.preCollisionMovement(result) != whole) {
            return null;
        }
        FluidPush.Current current = FluidPush.currentAt(whole);
        if (current == null
                || !stopsShort(result.getTarget().x, clipped.x, whole.x)
                || !stopsShort(result.getTarget().z, clipped.z, whole.z)) {
            return null;
        }
        PredVector before = current.before();
        double[] disks = before.horizontalSteps(UncertaintyHelper.CIRCULAR);
        Vec3 push = FluidPush.resolvedCurrent(result.getPlayer(), result.getSimulationContext(), current);
        Vec3 kept = push == null ? Vec3.ZERO : unthresholded(result, before, push);
        double x = before.x - disks[0] + kept.x;
        double z = before.z - disks[1] + kept.z;
        double reach = disks[2] + (push == null ? current.radius() : current.carriedReach());
        return new Base(x, z, x - whole.x, z - whole.z, reach);
    }

    /** Whether the target ends before {@code clipped} on an axis whose movement {@code whole} is clipped there. */
    private static boolean stopsShort(double target, double clipped, double whole) {
        return whole == clipped
                || Math.signum(whole - clipped) * (clipped - target) > SimpleCollisionBox.COLLISION_EPSILON;
    }

    private static Base base(PredictionResult result, FluidPush.Current current) {
        PredVector before = current.before();
        double[] disks = before.horizontalSteps(UncertaintyHelper.CIRCULAR);
        double x = before.x - disks[0];
        double z = before.z - disks[1];
        Vec3 push = FluidPush.resolvedCurrent(result.getPlayer(), result.getSimulationContext(), current);
        if (push == null) return new Base(x, z, 0, 0, disks[2] + current.radius());
        Vec3 kept = unthresholded(result, before, push);
        double pushX = unclipped(result, Collisions.Axis.X, kept.x);
        double pushZ = unclipped(result, Collisions.Axis.Z, kept.z);
        return new Base(x + pushX, z + pushZ, pushX, pushZ, disks[2] + current.carriedReach());
    }

    /**
     * The push less what LivingEntity#aiStep zeroes: Entity#baseTick adds the current to the carried velocity before
     * aiStep's movement threshold, which from 1.21.5 zeroes x and z together for a player whose pushed velocity is
     * under it, so a start {@code before}'s lineage zeroed there holds none of the current.
     */
    private static Vec3 unthresholded(PredictionResult result, PredVector before, Vec3 push) {
        ClientVersion version = result.getSimulationContext().getVersion();
        if (version.isOlderThan(ClientVersion.V_1_21_5)) return push;
        if (!before.reasonMovedAxisSince(INERTIA_THRESHOLD, null, true)
                && !before.reasonMovedAxisSince(INERTIA_THRESHOLD, null, false)) {
            return push;
        }
        Vec3 carried = before.vectorBeforeFirstReason(INERTIA_THRESHOLD);
        PredVector tested =
                VelocityTransformer.applyMovementThreshold(new PredVector(carried.add(push)), version, true);
        return tested.x == 0 && tested.z == 0 ? new Vec3(0, push.y, 0) : push;
    }

    /**
     * The points the client's input may move from. Where the closest candidate is {@link InsideBlock}'s cut of its
     * escape box, they are the velocities LocalPlayer#moveTowardsClosestSpace leaves, which keeps each axis or sets
     * it to a 0.1 step, and never a point between them; otherwise {@link #base}. Entity#baseTick's current is in the
     * velocity before that push, so a kept axis starts from its {@link #base} across the current and a set axis holds
     * none of it.
     */
    static List<Base> bases(PredictionResult result) {
        Base base = base(result);
        Vec3 closest = result.getAcceptedClosestToTarget();
        InsideBlock.Pushed pushed =
                closest instanceof PredVector vector ? vector.firstInLineage(InsideBlock.Pushed.class) : null;
        if (pushed == null || closest.x != pushed.x || closest.z != pushed.z) return List.of(base);
        PredVector before = pushed.before();
        FluidPush.Current current = FluidPush.currentAt(before);
        if (current == null && before.horizontalSteps(UncertaintyHelper.CIRCULAR)[2] != 0) return List.of(base);
        Base kept = current == null ? new Base(before.x, before.z, 0, 0, 0) : base(result, current);
        double[] stepsX = pushed.outcomesX();
        double[] stepsZ = pushed.outcomesZ();
        List<Base> bases = new ArrayList<>(stepsX.length * stepsZ.length);
        for (int i = 0; i < stepsX.length; i++) {
            for (int j = 0; j < stepsZ.length; j++) {
                // An outcome's first value is the axis the push leaves alone.
                bases.add(new Base(
                        i == 0 ? kept.x() : stepsX[i],
                        j == 0 ? kept.z() : stepsZ[j],
                        i == 0 ? kept.shiftX() : 0,
                        j == 0 ? kept.shiftZ() : 0,
                        i == 0 || j == 0 ? kept.reach() : 0));
            }
        }
        return bases;
    }

    /**
     * The push on {@code axis}, or zero where it goes into a face the accepted move ends flush against: Entity#collide
     * clips the push with the rest of the delta movement there, so the target carries none of it.
     */
    private static double unclipped(PredictionResult result, Collisions.Axis axis, double push) {
        if (push == 0) return 0;
        int face = push > 0 ? HorizontalAnalyzer.POSITIVE_FACE : HorizontalAnalyzer.NEGATIVE_FACE;
        return (HorizontalAnalyzer.flushFaces(result.getPlayer(), result, axis) & face) != 0 ? 0 : push;
    }

    static ItemUseBurstResult residual(PredictionResult result, Base base) {
        var context = result.getSimulationContext();
        Vec3 target = result.getTarget();
        Vec3 input = HorizontalAnalyzer.getBestTheoreticalPlayerInput(
                target.x - base.x(), target.z - base.z(), context.getXRot(), context.getVersion());
        return new ItemUseBurstResult(
                input.x,
                input.z,
                context.getMaxSprintInputSpeed(result.getPlayer(), result.getInitialStartingVel()),
                result.getSneakingInputMultiplier(),
                context.getVersion(),
                base.reach(),
                HorizontalAnalyzer.InputClip.of(result, base.x(), base.z(), base.shiftX(), base.shiftZ()));
    }

    private static double offset(double x, double z, ItemUseBurstResult input, float multiplier) {
        double offset = offset(x, z, input.speed(), multiplier, input.sneak(), input.version());
        return input.reach() == 0 ? offset : Math.max(0, offset - input.reach());
    }

    /**
     * The input's offset from the slowed input set widened by {@code reach}, of the nearest input Entity#collide leaves
     * possible: a wall the move ends flush against clips any further input towards it.
     */
    public static double offset(ItemUseBurstResult input, float multiplier) {
        double free = offset(input.x(), input.z(), input, multiplier);
        if (free == 0 || input.clip() == null) return free;
        HorizontalAnalyzer.InputCost cost = new HorizontalAnalyzer.InputCost() {
            @Override
            public double at(double x, double z) {
                return offset(x, z, input, multiplier);
            }

            @Override
            public double minimumAlong(double x, double z, double dx, double dz) {
                // The cost is a distance to a convex set within input.speed() of zero, so it grows past this bound.
                double high = Math.hypot(x, z) + input.speed() + at(x, z);
                double low = 0;
                for (int i = 0; i < GOLDEN_SECTION_STEPS; i++) {
                    double first = high - (high - low) * INVERSE_GOLDEN_RATIO;
                    double second = low + (high - low) * INVERSE_GOLDEN_RATIO;
                    if (at(x + first * dx, z + first * dz) <= at(x + second * dx, z + second * dz)) high = second;
                    else low = first;
                }
                double t = (low + high) / 2;
                return Math.min(at(x, z), at(x + t * dx, z + t * dz));
            }
        };
        return Math.min(free, input.clip().minimum(cost));
    }

    public static double offset(double x, double z, double speed, float multiplier) {
        return offset(x, z, speed, multiplier, 1F, ClientVersion.V_1_21_5);
    }

    static double offset(double x, double z, double speed, float multiplier, float sneak, ClientVersion version) {
        // Vanilla performs the scale in float before moveRelative multiplies by speed.
        // Both legacy unnormalized keyboard diagonals and modern square reshaping
        // have this axis bound, with the final vector limited to the unit circle.
        float inputScale = version.isOlderThan(ClientVersion.V_1_21_5)
                ? (sneak * multiplier) * 0.98F
                : (0.98F * multiplier) * sneak;
        double axis = inputScale * speed;
        double clampedX = Math.max(-axis, Math.min(axis, x));
        double clampedZ = Math.max(-axis, Math.min(axis, z));
        if (Math.hypot(clampedX, clampedZ) <= speed) return Math.hypot(x - clampedX, z - clampedZ);
        double length = Math.hypot(x, z);
        double circleX = x * speed / length;
        double circleZ = z * speed / length;
        if (Math.abs(circleX) <= axis && Math.abs(circleZ) <= axis) return length - speed;
        // The nearest point is one of the square/circle intersections, not a
        // radial rescaling of the square projection (which can overstate error).
        double other = Math.sqrt(Math.max(0, speed * speed - axis * axis));
        return Math.min(
                Math.hypot(Math.abs(x) - axis, Math.abs(z) - other),
                Math.hypot(Math.abs(x) - other, Math.abs(z) - axis));
    }
}
