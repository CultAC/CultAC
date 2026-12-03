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
        return (lastOnEdge == null || !lastOnEdge.isOnEdge())
                && !context.getWorldData().getSneak().isOnEdge();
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
        if (replaced != null && replaced.isKnockback() && !thisEdge.isOnEdge()) return start;

        if ((lastOnEdge != null && lastOnEdge.isOnEdge()) || thisEdge.isOnEdge()) {
            if (carried(lastResult, start)) {
                double[] shift = SneakEdgeBackoff.backOffShift(player, context, result.getInitialStartingVel(), start);
                if (shift != null) {
                    return start.withXYZOrSelf(
                            start.x + CultMath.clamp(end.x - start.x, shift[0], shift[1]),
                            start.y,
                            start.z + CultMath.clamp(end.z - start.z, shift[2], shift[3]),
                            "Sneaking back-off");
                }
            } else {
                start = withHiddenVelocity(player, result, context, lastResult, lastOnEdge, start, end);
            }

            // Player#maybeBackOffFromEdge leaves a rising delta whole.
            PredVector initial = result.getInitialStartingVel();
            if (initial != null && initial.y > 0) return start;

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
        return lastResult != null && lastResult.isSneakEdgeCarried() && !start.isTickSkip();
    }

    /** The start widened by the velocity Player#maybeBackOffFromEdge may have hidden in deltaMovement. */
    private static PredVector withHiddenVelocity(
            CultPlayer player,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            StuckEdgeData lastOnEdge,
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
        collide.minY = start.y;
        collide.maxY = start.y;
        return start.with(VectorUtils.cutBoxToVector(end, collide), "Sneaking hidden");
    }
}
