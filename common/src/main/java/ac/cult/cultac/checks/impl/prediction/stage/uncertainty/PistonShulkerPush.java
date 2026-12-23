package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.MovementModifiers;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.PistonPushes;
import ac.cult.cultac.utils.data.ShulkerBoxShoveResult;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.VectorUtils;
import java.util.List;
import java.util.Set;

public class PistonShulkerPush implements UncertaintyHandler {

    @Override
    public boolean skipsContext(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        return !ExternalMovementUncertainty.mayShove(player, context, lastResult);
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
        MovementTrace transformed =
                handleMovementTrace(player, valid, result, context, lastResult, MovementTrace.start(start), end);
        Vec3 collisionBaseOffset = transformed.collisionBaseOffset();
        return collisionBaseOffset.lengthSqr() <= 1.0E-14
                ? transformed.position()
                : transformed.position().add(collisionBaseOffset, "Piston/Shulker Push");
    }

    @Override
    public MovementTrace handleMovementTrace(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            MovementTrace trace,
            Vec3 end) {
        if (!ExternalMovementUncertainty.mayShove(player, context, lastResult)) return trace;
        PredVector start = trace.position();
        ExternalMovementUncertainty.Snapshot snapshot =
                ExternalMovementUncertainty.capture(player, context, lastResult);
        SimpleCollisionBox expanded = snapshot.combinedTargetEnvelopeCopy();

        if (expanded.isEmpty()) return trace;

        PistonPushes pushes = context.getWorldData().getPistonPushes();
        // CollisionModifier moves the travel's end by the shulker box block shoves after it.
        if (pushes.getShulkerBoxShovesAfterTravel() != null) return trace;
        Boolean groundAfterShove = pushes.onGroundAfterShoveBeforeTravel();
        if (groundAfterShove != null || !ExternalMovementUncertainty.pushesFollowTravel(player, pushes)) {
            result.getSimulationContext()
                    .getWorldData()
                    .setLastOnGround(
                            groundAfterShove == null
                                    ? ExternalMovementUncertainty.groundAfterPush(
                                            player,
                                            context,
                                            result.getSimulationContext()
                                                    .getWorldData()
                                                    .getLastOnGround(),
                                            expanded)
                                    : DesyncStatus.fromBoolean(groundAfterShove));
        }

        // Clients before 26.3 report a block-entity pass's shove and launch together, before the next travel.
        if (start.hasReason(MovementModifiers.SLIME_BLOCK_LAUNCH)
                && !player.isBedrockMovement()
                && !player.compensatedWorld.pistons.reportsAfterBlockEntities()) {
            shoveAlongLaunch(context, snapshot.currentPistonTargetEnvelope(), expanded);
        }
        ShulkerBoxShoveResult shulkerBoxShove = pushes.getShulkerBoxShoveResult();
        if (shulkerBoxShove != null)
            expanded = new SimpleCollisionBox(shulkerBoxShove.movement(), shulkerBoxShove.movement());

        expanded.offset(start);
        Vec3 aim = end;
        if (shulkerBoxShove == null
                && !player.isBedrockMovement()
                && player.compensatedWorld.pistons.reportsAfterBlockEntities()) {
            boolean atTravelEnd = (valid == null || !valid.isTestingMaxStartingVelExtents(end))
                    && !context.consumesStuckSpeed()
                    && snapshot.lastPistonTargetEnvelope().isEmpty()
                    && snapshot.lastShulkerTargetEnvelope().isEmpty()
                    && snapshot.currentShulkerTargetEnvelope().isEmpty();
            Shove shove = travelledShove(player, result, context, lastResult, start, expanded, end, atTravelEnd);
            if (shove != null) {
                aim = shove.aim();
                expanded = shove.envelope();
            }
        }
        Vec3 cut = VectorUtils.cutBoxToVector(aim, expanded);
        PredVector moved = start.withXYZ(cut.x, cut.y, cut.z, "Piston/Shulker Push");
        Vec3 targetSpaceOffset = moved.subtract(start);

        if (valid == null || !valid.isTestingMaxStartingVelExtents(end)) {
            // MCP-Reborn PistonMovingBlockEntity#moveEntityByPiston and
            // ShulkerBoxBlockEntity#moveCollidedEntities call Entity#move with
            // MoverType.PISTON or MoverType.SHULKER. That changes position but
            // does not assign the shove displacement to Entity#deltaMovement;
            // only collision axis zeroing and block speed factor can affect the
            // existing velocity.
            // Entity#move applies Entity#stuckSpeedMultiplier to every MoverType
            // except PISTON, then clears the multiplier. Cult compares the accepted
            // target in pre-stuck coordinates, so convert the position-only shove
            // back to raw client movement before deriving next tick velocity.
            Vec3 stuckSpeed = context.getLastStuckSpeed();
            Vec3 positionOnlyDelta = targetSpaceOffset.multiply(stuckSpeed.x, stuckSpeed.y, stuckSpeed.z);
            trace = trace.addPositionOnlyDelta(positionOnlyDelta);
        }
        return trace.addCollisionBaseOffset(targetSpaceOffset);
    }

    /** A shove aim and the envelope it is cut to. */
    private record Shove(Vec3 aim, SimpleCollisionBox envelope) {}

    /**
     * The end less the travel's key input nearest {@code end}, with the envelope that holds the shove to it on every
     * axis it shoves; null when none does. From 26.3 Minecraft#tick shoves after LivingEntity#travel, so the shove is
     * the end less the whole travel, input included, and Entity#move with MoverType.PISTON leaves that input in
     * Entity#deltaMovement. PistonMovingBlockEntity#moveCollidedEntities sizes the shove from Entity#getBoundingBox
     * where the travel ends, so with {@code atTravelEnd} an aim {@code envelope} misses is held to the piston pushes
     * at that travel's end, and an aim past them to the pushes at the travel's end of their cut.
     */
    private static Shove travelledShove(
            CultPlayer player,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            PredVector start,
            SimpleCollisionBox envelope,
            Vec3 end,
            boolean atTravelEnd) {
        List<Vec3> inputs = CollisionModifier.travelInputs(player, context, result, lastResult);
        if (inputs == null) return null;
        Shove nearest = null;
        double nearestSqr = Double.POSITIVE_INFINITY;
        for (int i = 0, size = inputs.size(); i < size; i++) {
            Vec3 input = inputs.get(i);
            if (input.x == 0.0D && input.z == 0.0D) continue;
            double sqr = input.x * input.x + input.z * input.z;
            if (sqr >= nearestSqr) continue;
            Vec3 aim = new Vec3(end.x - input.x, end.y, end.z - input.z);
            SimpleCollisionBox held = null;
            if (holdsShovedAxes(envelope, aim)) {
                held = envelope;
            } else if (atTravelEnd) {
                SimpleCollisionBox pushes = pushesAtTravelEnd(player, context, start, aim);
                if (pushes != null && !holdsShovedAxes(pushes, aim)) {
                    pushes = pushesAtTravelEnd(player, context, start, VectorUtils.cutBoxToVector(aim, pushes));
                }
                held = pushes;
            }
            if (held != null) {
                nearest = new Shove(aim, held);
                nearestSqr = sqr;
            }
        }
        return nearest;
    }

    /**
     * The horizontal piston pushes, offset by {@code start}, of the player's box where a travel ends that the shove to
     * {@code aim} carries to the reported end; null when none reaches it or one moves it vertically.
     */
    private static SimpleCollisionBox pushesAtTravelEnd(
            CultPlayer player, SimulationContext context, PredVector start, Vec3 aim) {
        SimpleCollisionBox travelEnd =
                context.getToActualPose().offset(start.x - aim.x, 0.0D, start.z - aim.z);
        SimpleCollisionBox pushes = player.compensatedWorld
                .pistons
                .tickPlayerInPistonPushingArea(travelEnd)
                .getPistonPush();
        if (pushes.isEmpty() || pushes.minY != 0.0D || pushes.maxY != 0.0D) return null;
        return pushes.offset(start);
    }

    /** Whether {@code envelope} holds {@code aim} on X and Z wherever it shoves along them, and shoves along one. */
    private static boolean holdsShovedAxes(SimpleCollisionBox envelope, Vec3 aim) {
        boolean shovesX = envelope.maxX > envelope.minX, shovesZ = envelope.maxZ > envelope.minZ;
        return (shovesX || shovesZ)
                && (!shovesX || aim.x >= envelope.minX && aim.x <= envelope.maxX)
                && (!shovesZ || aim.z >= envelope.minZ && aim.z <= envelope.maxZ);
    }

    /**
     * PistonMovingBlockEntity#moveCollidedEntities launches an entity off a slime block in the pass that shoves it by
     * getMovement plus 0.01, so a launched start moves exactly the current shove along the launch axis.
     */
    private static void shoveAlongLaunch(
            SimulationContext context, SimpleCollisionBox currentPush, SimpleCollisionBox envelope) {
        Set<Direction> launches = context.getWorldData().getPistonPushes().getSlimeBlockLaunches();
        if (launches.size() != 1 || currentPush.isEmpty()) return;
        Direction launch = launches.iterator().next();
        if (launch.getModX() != 0) {
            envelope.minX = envelope.maxX = launch.getModX() > 0 ? currentPush.maxX : currentPush.minX;
        } else if (launch.getModY() != 0) {
            envelope.minY = envelope.maxY = launch.getModY() > 0 ? currentPush.maxY : currentPush.minY;
        } else {
            envelope.minZ = envelope.maxZ = launch.getModZ() > 0 ? currentPush.maxZ : currentPush.minZ;
        }
    }
}
