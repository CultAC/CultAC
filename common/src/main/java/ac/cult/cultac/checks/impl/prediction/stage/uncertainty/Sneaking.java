package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ClientSprintState;
import ac.cult.cultac.utils.data.StuckEdgeData;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.VectorUtils;
import ac.cult.cultac.utils.nmsutil.BlockProperties;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.SneakEdgeBackoff;

public class Sneaking implements UncertaintyHandler {
    @Override
    public boolean skipsContext(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        StuckEdgeData lastOnEdge = lastResult == null
                ? null
                : lastResult.getSimulationContext().getWorldData().getSneak();
        StuckEdgeData thisEdge = context.getWorldData().getSneak();
        return (lastOnEdge == null || !lastOnEdge.isOnEdge()) && !thisEdge.isOnEdge() && !thisEdge.isGap();
    }

    @Override
    public PredVector handleUncertainty(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            PredVector start,
            Vec3 end) {
        StuckEdgeData lastOnEdge = lastResult == null
                ? null
                : lastResult.getSimulationContext().getWorldData().getSneak();
        StuckEdgeData thisEdge = result.getSimulationContext().getWorldData().getSneak();
        // ClientPacketListener#handleSetEntityMotion replaces deltaMovement, so no velocity an earlier edge hid remains.
        PredVector replaced = result.getInitialStartingVel();
        if (replaced != null && replaced.isKnockback() && !thisEdge.isOnEdge()) {
            return leavesMove(start, result.getTarget())
                    ? reproducing(player, result, context, lastResult, start)
                    : start;
        }

        if (thisEdge.isGap() && (lastOnEdge == null || !lastOnEdge.isOnEdge())) {
            if (lastResult == null || start.isTickSkip()) return start;
            // A gap can hold the same axis for several ticks. VelocityCandidates keeps the deltas that
            // reproduced the previous gap's move even when the start was uncertain. Test each one against
            // this tick's keys and require its back-off and collision to reproduce the move again.
            if (!lastResult.isSneakEdgeExact() && (lastOnEdge == null || !lastOnEdge.isGap())) return start;
            return reproducing(player, result, context, lastResult, start);
        }

        if ((lastOnEdge != null && lastOnEdge.isOnEdge()) || thisEdge.isOnEdge()) {
            SimpleCollisionBox pushes = hiddenPushes(lastResult, start);
            if (carried(lastResult, start)) {
                double[] shift =
                        SneakEdgeBackoff.backOffShift(
                                    player, context, lastResult, result.getInitialStartingVel(), start, end);
                if (shift != null) {
                    PredVector shifted = SneakEdgeBackoff.shifted(start, shift);
                    return pushes == null ? shifted : withHiddenPushes(
                                    player,
                                    context,
                                    lastResult,
                                    result.getInitialStartingVel(),
                                    shifted,
                                    start,
                                    pushes,
                                    end);
                }
            } else {
                if (hidesNothing(lastResult, lastOnEdge, start)) {
                    double[] shift =
                            SneakEdgeBackoff.backOffShift(
                                    player, context, lastResult, result.getInitialStartingVel(), start, end);
                    if (shift != null && SneakEdgeBackoff.reproducesMove(shift)) {
                        return SneakEdgeBackoff.shifted(start, shift);
                    }
                }
                start = withHiddenVelocity(player, result, context, lastResult, lastOnEdge, pushes, start, end);
            }

            // Player#maybeBackOffFromEdge leaves a rising delta whole.
            PredVector initial = result.getInitialStartingVel();
            if (initial != null && SneakEdgeBackoff.deltaRises(player, context, initial)) return start;

            boolean isNorth = thisEdge.isNorth() || (lastOnEdge != null && lastOnEdge.isNorth());
            boolean isSouth = thisEdge.isSouth() || (lastOnEdge != null && lastOnEdge.isSouth());
            boolean isEast = thisEdge.isEast() || (lastOnEdge != null && lastOnEdge.isEast());
            boolean isWest = thisEdge.isWest() || (lastOnEdge != null && lastOnEdge.isWest());

            if (isNorth && start.z <= 0) { // -Z
                double bestZ = CultMath.clamp(end.z, start.z, 0);
                start = start.withZ(bestZ, "Sneaking");
            }
            if (isSouth && start.z >= 0) { // +Z
                double bestZ = CultMath.clamp(end.z, 0, start.z);
                start = start.withZ(bestZ, "Sneaking");
            }
            if (isWest && start.x <= 0) { // -X
                double bestX = CultMath.clamp(end.x, start.x, 0);
                start = start.withX(bestX, "Sneaking");
            }
            if (isEast && start.x >= 0) { // +X
                double bestX = CultMath.clamp(end.x, 0, start.x);
                start = start.withX(bestX, "Sneaking");
            }
        }

        return start;
    }

    /**
     * Whether a collision may have cut {@code start} by more than Player#maybeBackOffFromEdge's step on an axis. The
     * drop that backs off the whole delta then lies further out than the move shows.
     */
    private static boolean leavesMove(PredVector start, Vec3 move) {
        return Math.abs(start.x) - Math.abs(move.x) > SneakEdgeBackoff.STEP
                || Math.abs(start.z) - Math.abs(move.z) > SneakEdgeBackoff.STEP;
    }

    /** {@code start} backed off where that and this tick's keys reproduce the accepted move, else {@code start}. */
    private static PredVector reproducing(
            CultPlayer player,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            PredVector start) {
        // Player#maybeBackOffFromEdge reads the delta itself, without the unsent move PointThree adds to it. The
        // shift is the accepted move's for every end tested, which keeps the extents around the shifted start.
        Vec3 delta = start.vectorBeforeFirstReason(UncertaintyHelper.CIRCULAR);
        PredVector exact = start.withXYZOrSelf(delta.x, start.y, delta.z, "Sneaking gap");
        double[] shift = SneakEdgeBackoff.backOffShift(
                player, context, lastResult, result.getInitialStartingVel(), exact, result.getTarget());
        return shift != null && SneakEdgeBackoff.reproducesMove(shift)
                ? SneakEdgeBackoff.shifted(exact, shift)
                : start;
    }

    /** Whether this handler takes {@code start} as the deltaMovement SneakEdgeBackoff carried. */
    static boolean startsCarried(PredictionResult result, PredictionResult lastResult, PredVector start) {
        StuckEdgeData lastOnEdge = lastResult == null
                ? null
                : lastResult.getSimulationContext().getWorldData().getSneak();
        StuckEdgeData thisEdge = result.getSimulationContext().getWorldData().getSneak();
        if ((lastOnEdge == null || !lastOnEdge.isOnEdge()) && !thisEdge.isOnEdge()) return false;
        PredVector replaced = result.getInitialStartingVel();
        if (replaced != null && replaced.isKnockback() && !thisEdge.isOnEdge()) return false;
        return carried(lastResult, start);
    }

    /** A start carried from SneakEdgeBackoff is the client's deltaMovement; skipped ticks may have hidden more. */
    private static boolean carried(PredictionResult lastResult, PredVector start) {
        if (lastResult == null || start.isTickSkip()) return false;
        SneakEdgeBackoff.OpenWaterCarries openWater = lastResult.getSneakEdgeOpenWater();
        return lastResult.isSneakEdgeCarried() || openWater != null && openWater.starts(start.carriedStart());
    }

    /**
     * The carried start with the pushes an earlier edge kept in deltaMovement that move it nearest the end, backed off
     * as Player#maybeBackOffFromEdge backs off the whole delta; {@code shifted}, the back-off without them, when none
     * comes nearer.
     */
    private static PredVector withHiddenPushes(
            CultPlayer player,
            SimulationContext context,
            PredictionResult lastResult,
            PredVector initial,
            PredVector shifted,
            PredVector start,
            SimpleCollisionBox pushes,
            Vec3 end) {
        PredVector nearest = shifted;
        double nearestDistance = Double.POSITIVE_INFINITY;
        for (Vec3 added : SneakEdgeBackoff.travelAdditions(player, context, start)) {
            nearestDistance = Math.min(nearestDistance, distance(shifted, added, end));
        }
        for (Vec3 added : SneakEdgeBackoff.travelAdditions(player, context, start)) {
            for (double x : hiddenPushes(end.x - start.x - added.x, pushes.minX, pushes.maxX)) {
                for (double z : hiddenPushes(end.z - start.z - added.z, pushes.minZ, pushes.maxZ)) {
                    if (x == 0.0D && z == 0.0D) continue;
                    PredVector pushed =
                            start.withXYZ(start.x + x, start.y, start.z + z, "Sneaking hidden pushes");
                    double[] shift =
                            SneakEdgeBackoff.backOffShift(player, context, lastResult, initial, pushed, end);
                    if (shift == null) continue;
                    PredVector backedOff = SneakEdgeBackoff.shifted(pushed, shift);
                    double distance = distance(backedOff, added, end);
                    if (distance >= nearestDistance) continue;
                    nearest = backedOff;
                    nearestDistance = distance;
                }
            }
        }
        return nearest;
    }

    private static double distance(PredVector start, Vec3 added, Vec3 end) {
        return Math.hypot(end.x - start.x - added.x, end.z - start.z - added.z);
    }

    /** What {@code start} may miss of the deltaMovement an earlier edge held; null when nothing. */
    private static SimpleCollisionBox hiddenPushes(PredictionResult lastResult, PredVector start) {
        SimpleCollisionBox held = lastResult == null || start.isEntityMotion() ? null : lastResult.getSneakEdgeDelta();
        if (held == null) return null;
        SimpleCollisionBox pushes = new SimpleCollisionBox(0, 0, 0, 0, 0, 0);
        if (!Double.isNaN(held.minX)) {
            pushes.minX = Math.min(0.0D, held.minX - start.x);
            pushes.maxX = Math.max(0.0D, held.maxX - start.x);
        }
        if (!Double.isNaN(held.minZ)) {
            pushes.minZ = Math.min(0.0D, held.minZ - start.z);
            pushes.maxZ = Math.max(0.0D, held.maxZ - start.z);
        }
        return pushes;
    }

    /** The pushes within the range that leave {@code missing} whole or after one step of the back-off. */
    private static double[] hiddenPushes(double missing, double min, double max) {
        if (min == 0.0D && max == 0.0D) return new double[] {0.0D};
        return new double[] {
            0.0D,
            CultMath.clamp(missing, min, max),
            CultMath.clamp(missing + SneakEdgeBackoff.STEP, min, max),
            CultMath.clamp(missing - SneakEdgeBackoff.STEP, min, max)
        };
    }

    /** A start the last tick derived away from an edge is the client's whole deltaMovement. */
    private static boolean hidesNothing(PredictionResult lastResult, StuckEdgeData lastOnEdge, PredVector start) {
        return lastResult != null
                && lastResult.isSneakEdgeExact()
                && (lastOnEdge == null || !lastOnEdge.isOnEdge())
                && !start.isTickSkip();
    }

    /** The start widened by the velocity Player#maybeBackOffFromEdge may have hidden in deltaMovement. */
    private static PredVector withHiddenVelocity(
            CultPlayer player,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            StuckEdgeData lastOnEdge,
            SimpleCollisionBox pushes,
            PredVector start,
            Vec3 end) {
        float blockUnderPlayer =
                BlockProperties.getFriction(player, context.getLastTickMainSupportingBlockData(), start);
        double friction = blockUnderPlayer * 0.91f;

        // So, this velocity is built up while on the ground, but due to buggy sneaking behaviour
        // we should assume that the player gained all their velocity when on the ground.
        DesyncStatus lastOnGround = result.getSimulationContext().getLastOnGround();
        result.getSimulationContext().getWorldData().setLastOnGround(DesyncStatus.UNKNOWN);
        // Get the speed when the player is on the ground
        // The hidden velocity built up before this tick's attack, under the modifier held then.
        double maxSpeed = context.getHorizontalInputAllowance(player, ClientSprintState.Outcome.PRIOR);
        result.getSimulationContext().getWorldData().setLastOnGround(lastOnGround);

        Vec3 from = result.getSimulationContext().getStart();
        SimpleCollisionBox oldBox = GetBoundingBox.getBoundingBoxFromPosAndSize(from.x, from.y, from.z, 0.6f, 0.6f);
        boolean isSlowed = Collisions.isEmpty(player, oldBox);

        // Thanks Physiq for this terminal velocity formula
        double multiplier = lastOnEdge != null && lastOnEdge.isZeroHorizBug()
                ? 1.3
                : isSlowed
                        ? player.compensatedEntities.getSelf().sneakingSpeed.value()
                        : 1;
        double sprintingMovementHidden = (friction * maxSpeed * multiplier) / (1 - friction);

        SimpleCollisionBox collide = new SimpleCollisionBox(start, start);

        SimpleCollisionBox hiddenMovement = lastResult == null ? null : lastResult.getRealitiesExtent();
        if (hiddenMovement != null) {
            hiddenMovement.maxY = start.y;
            hiddenMovement.minY = start.y;
            collide = collide.union(hiddenMovement);
        }

        collide.expand(sprintingMovementHidden);
        if (pushes != null && !SneakEdgeBackoff.backsOff(player, context, end)) {
            collide.minX += pushes.minX;
            collide.maxX += pushes.maxX;
            collide.minZ += pushes.minZ;
            collide.maxZ += pushes.maxZ;
        }
        collide.minY = start.y;
        collide.maxY = start.y;
        return start.with(VectorUtils.cutBoxToVector(end, collide), "Sneaking hidden");
    }
}
