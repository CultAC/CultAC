package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.ReportedKeyInput;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementEngine;
import ac.cult.cultac.checks.impl.prediction.stage.MovementModifiers;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.PistonPushes;
import ac.cult.cultac.utils.data.ShulkerBoxShoveResult;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.VectorUtils;
import ac.cult.cultac.utils.nmsutil.Collisions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class PistonShulkerPush implements UncertaintyHandler {
    private static final Vec3 NO_STUCK_SPEED = new Vec3(1.0D, 1.0D, 1.0D);
    /** Java clients move in doubles, so a travel that explains the rest of a move leaves no more than this. */
    private static final double EXACT = 1.0E-5D;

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

        if (shulkerBoxShove == null && (valid == null || !valid.isTestingMaxStartingVelExtents(end))) {
            Vec3 shove = computedShove(player, result, context, snapshot, start, end);
            if (shove != null) return trace.addPositionOnlyDelta(shove).addCollisionBaseOffset(shove);
            boolean certain = player.compensatedWorld == null
                    || !player.compensatedWorld.pistons.mayHaveMetEntity(context.getStart());
            if (certain && movesWithoutShove(player, result, context, snapshot, start, end)) return trace;
            Vec3 pass = certain ? computedPass(player, context, snapshot) : null;
            Vec3 held = context.getPistonShoveBeforeTravel();
            if (pass != null && held != null) {
                expanded.minX = expanded.maxX = held.x;
                expanded.minZ = expanded.maxZ = held.z;
            }
            if (pass != null && (pass.y > 0.0D || player.compensatedWorld.pistons.endedFall(context.getStart()))) {
                // The travel starts where the pass left the client.
                expanded.minY = expanded.maxY =
                        ExternalMovementUncertainty.holdsShoveUp(player, context, pass, start.y, end) ? pass.y : 0.0D;
            }
        }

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
        SimpleCollisionBox shulkerPush = snapshot.currentShulkerTargetEnvelope();
        if (shulkerBoxShove == null
                && !shulkerPush.isEmpty()
                && snapshot.currentPistonTargetEnvelope().isEmpty()
                && ExternalMovementUncertainty.reportsShulkerStepOnce(player)) {
            cut = new Vec3(
                    ontoLid(start.x, aim.x, cut.x, shulkerPush.minX, shulkerPush.maxX),
                    ontoLid(start.y, aim.y, cut.y, shulkerPush.minY, shulkerPush.maxY),
                    ontoLid(start.z, aim.z, cut.z, shulkerPush.minZ, shulkerPush.maxZ));
        }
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

    /**
     * The piston pass computed from the last reported position, when a travel from {@code start} explains the rest of
     * the move to {@code end}. Entity#move with MoverType.PISTON leaves Entity#deltaMovement alone, so the whole rest,
     * the key input included, is the travel the next tick's velocity comes from. Null when a shulker shoves too, when a
     * stuck multiplier scales the travel, or when the rest is no travel and {@link #handleMovementTrace} falls back to
     * the envelope of every shove.
     */
    private static Vec3 computedShove(
            CultPlayer player,
            PredictionResult result,
            SimulationContext context,
            ExternalMovementUncertainty.Snapshot snapshot,
            PredVector start,
            Vec3 end) {
        Vec3 shove = computedPass(player, context, snapshot);
        if (shove == null) return null;
        Vec3 rest = end.subtract(shove);
        double input = result.getHorizontalInputRadius() + EXACT;
        // Entity#collide steps a falling travel up what it meets.
        boolean travelsY = shove.y > 0.0D
                ? ExternalMovementUncertainty.holdsShoveUp(player, context, shove, start.y, end)
                : travels(start.y, rest.y, EXACT)
                        || start.y < 0.0D && rest.y > 0.0D && rest.y <= player.getMaxUpStep() + EXACT;
        return travels(start.x, rest.x, input) && travels(start.z, rest.z, input) && travelsY ? shove : null;
    }

    private static Vec3 computedPass(
            CultPlayer player, SimulationContext context, ExternalMovementUncertainty.Snapshot snapshot) {
        return computesPass(player, context, snapshot)
                ? player.compensatedWorld.pistons.unreportedMovement(context.getStart())
                : null;
    }

    private static boolean computesPass(
            CultPlayer player, SimulationContext context, ExternalMovementUncertainty.Snapshot snapshot) {
        return player.compensatedWorld != null
                && player.compensatedWorld.pistons.shovesUnreported()
                && context.getVehicle() == null
                && snapshot.lastShulkerTargetEnvelope().isEmpty()
                && snapshot.currentShulkerTargetEnvelope().isEmpty()
                && NO_STUCK_SPEED.equals(context.getLastStuckSpeed());
    }

    /**
     * Whether a travel from {@code start} alone gives the move, whose key input then stays in Entity#deltaMovement:
     * where the pass is computed, a client that does not have it was not shoved.
     */
    private static boolean movesWithoutShove(
            CultPlayer player,
            PredictionResult result,
            SimulationContext context,
            ExternalMovementUncertainty.Snapshot snapshot,
            PredVector start,
            Vec3 end) {
        if (!computesPass(player, context, snapshot) || start.hasReason(MovementModifiers.SLIME_BLOCK_LAUNCH)) {
            return false;
        }
        double input = result.getHorizontalInputRadius() + EXACT;
        return travels(start.x, end.x, input) && travels(start.z, end.z, input) && travels(start.y, end.y, EXACT);
    }

    /** Whether Entity#collide can leave {@code moved} of {@code velocity} and up to {@code added} either way. */
    private static boolean travels(double velocity, double moved, double added) {
        return moved >= Math.min(0.0D, velocity) - added && moved <= Math.max(0.0D, velocity) + added;
    }

    /**
     * {@code cut} on one axis, or, where {@code start} travels back onto the lid that pushed the player, {@code start}
     * plus the push that ends at {@code end}: Shulker#onPeekAmountChange runs before the travel, and Entity#collide then
     * stops the travel on the lid.
     */
    private static double ontoLid(double start, double end, double cut, double minPush, double maxPush) {
        if (start < 0.0D && end - start > maxPush && maxPush > 0.0D) return start + CultMath.clamp(end, 0.0D, maxPush);
        if (start > 0.0D && end - start < minPush && minPush < 0.0D) return start + CultMath.clamp(end, minPush, 0.0D);
        return cut;
    }

    /** A shove aim and the envelope it is cut to. */
    private record Shove(Vec3 aim, SimpleCollisionBox envelope) {}

    /**
     * The end less one of the travel's key inputs, with the envelope that holds the shove to it on every axis it shoves;
     * null when none does. The keys give one input for each speed and slowdown the client may move at, and the one taken
     * leaves the least of the move unexplained on the axis no shove moves, then is the most slowed, then the shortest, or
     * the longest of a client that holds the sprint flag and its speed modifier. From 26.3 Minecraft#tick shoves after
     * LivingEntity#travel, so the shove is the end less the whole travel, input included, and Entity#move with
     * MoverType.PISTON leaves that input in Entity#deltaMovement. PistonMovingBlockEntity#moveCollidedEntities sizes the
     * shove from Entity#getBoundingBox where the travel ends, so with {@code atTravelEnd} an aim {@code envelope} misses
     * is held to the piston pushes at that travel's end, and an aim past them to the pushes at the travel's end of their
     * cut.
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
        List<Float> slowdowns = new ArrayList<>();
        List<Vec3> inputs = ReportedKeyInput.travelInputs(player, result, lastResult, slowdowns);
        if (inputs == null) return null;
        Shove best = null;
        boolean sprints = context.isSprintModifier() && context.getIsSprinting() == DesyncStatus.TRUE;
        double bestMiss = 0.0D;
        double bestSqr = 0.0D;
        float bestSlowdown = 1.0F;
        for (int i = 0, size = inputs.size(); i < size; i++) {
            Vec3 input = inputs.get(i);
            if (atTravelEnd) {
                var shove = JavaMovementEngine.pistonShoveAfterTravel(player, context, start.add(input));
                if (shove != null && shove.movement().y > 0.0D) {
                    Vec3 shifted = start.add(shove.movement());
                    return new Shove(shifted, new SimpleCollisionBox(shifted, shifted));
                }
            }
            if (input.x == 0.0D && input.z == 0.0D) {
                // With no moveRelative input, the incoming velocity alone can carry the player farther into
                // the sweep. Use only the shove computed after that travel, including both moves' collisions.
                if (!atTravelEnd || holdsShovedAxes(envelope, end) || start.horizontalDistanceSqr() == 0.0D) continue;
                var shove = JavaMovementEngine.pistonShoveAfterTravel(player, context, start);
                if (shove == null || shove.movement().y != 0.0D) continue;
                Vec3 shifted = start.add(shove.movement());
                if (Math.abs(shifted.x - end.x) <= EXACT && Math.abs(shifted.z - end.z) <= EXACT) {
                    return new Shove(end, new SimpleCollisionBox(shifted, shifted));
                }
                continue;
            }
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
            if (held == null) continue;
            double miss = missOffShovedAxes(player, context, held, start, input, end);
            double sqr = input.x * input.x + input.z * input.z;
            float slowdown = slowdowns.get(i);
            boolean closer = best == null || miss < bestMiss - EXACT;
            boolean preferred = slowdown < bestSlowdown
                    || slowdown == bestSlowdown && (sprints ? sqr > bestSqr : sqr < bestSqr);
            if (closer || miss <= bestMiss + EXACT && preferred) {
                best = new Shove(aim, held);
                bestMiss = miss;
                bestSqr = sqr;
                bestSlowdown = slowdown;
            }
        }
        return best;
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

    /**
     * Whether {@code envelope} holds {@code aim} on X and Z wherever it shoves along them, and shoves along one. An aim
     * without a shove is the start less a rounding error, at the envelope's edge.
     */
    private static boolean holdsShovedAxes(SimpleCollisionBox envelope, Vec3 aim) {
        boolean shovesX = envelope.maxX > envelope.minX, shovesZ = envelope.maxZ > envelope.minZ;
        return (shovesX || shovesZ)
                && (!shovesX || aim.x >= envelope.minX - EXACT && aim.x <= envelope.maxX + EXACT)
                && (!shovesZ || aim.z >= envelope.minZ - EXACT && aim.z <= envelope.maxZ + EXACT);
    }

    /**
     * How far the travel of {@code start} and {@code input}, clipped by Entity#collide, ends from {@code end} on X or Z
     * where {@code envelope} does not shove along it.
     */
    private static double missOffShovedAxes(
            CultPlayer player,
            SimulationContext context,
            SimpleCollisionBox envelope,
            PredVector start,
            Vec3 input,
            Vec3 end) {
        Vec3 travel = Collisions.collide(
                player,
                context.getFromActualPose(),
                start.x + input.x,
                start.y,
                start.z + input.z,
                context.getLastOnGround().determineOptimistically());
        double missX = envelope.maxX > envelope.minX ? 0.0D : Math.abs(end.x - travel.x);
        double missZ = envelope.maxZ > envelope.minZ ? 0.0D : Math.abs(end.z - travel.z);
        return Math.max(missX, missZ);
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
