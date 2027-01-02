package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ExternalMovementUncertainty;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.FluidPush;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.Ladder;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.MovementTrace;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.UnknownCollisionProvider;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.ClientClassification;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.PistonPushes;
import ac.cult.cultac.utils.data.StuckEdgeData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.CompensatedWorldPistons;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.Set;

public final class VelocityCandidates {
    private static final String SWIM_PULL = "AquaticSwim";
    /** The reasons of the steps that give a rise all vanilla adds; any other fits Y to the reported end. */
    private static final Set<String> WHOLE_RISES = Set.of(
            VelocityTransformer.LIQUID_JUMP_REASON,
            VelocityTransformer.SPRINT_JUMP_REASON,
            VelocityTransformer.JUMP_REASON,
            SWIM_PULL);

    /** The vertical drag of an entity that is not living: AbstractBoat#floatBoat only adds gravity to its y. */
    private static final double BOAT_AIR_DRAG = 1.0D;
    private static final Vec3 NO_STUCK_SPEED = new Vec3(1.0D, 1.0D, 1.0D);
    /** How far past the end of a move the box is tested for a block it was stopped against. */
    private static final double CLIENT_ONLY_CONTACT = 1.0E-7D;
    /** Mth#equal's tolerance, with which Entity#move compares the move with the one asked for. */
    private static final double MOVE_EQUAL = 1.0E-5F;

    private VelocityCandidates() {}

    /**
     * On 26.3 the travel precedes this tick's piston pass. The probe includes the entire sweep, but an unshoved
     * level move cannot have lost horizontal velocity to a future face. Check the whole path in both axis orders
     * against the current shapes, leaving a possible stop wherever another unknown collider reaches it.
     */
    private static boolean clearBeforePistonPass(CultPlayer player, PredictionResult result, Vec3 moved) {
        SimulationContext context = result.getSimulationContext();
        if (moved.y != 0.0D
                || result.getCollideAxisData().getUnknown().isEmpty()
                || context.getVehicle() != null
                || !context.isOnGround()
                || context.isTestingPointThree()
                || !player.compensatedWorld.pistons.reportsAfterBlockEntities()
                || player.compensatedWorld.pistons.activePistons().isEmpty()
                || ExternalMovementUncertainty.mayShove(player, context, null)
                || result.getPositionOnlyDelta().lengthSqr() != 0.0D) return false;

        SimpleCollisionBox path = context.getFromMaximumExtent()
                .expandToCoordinate(moved.x, 0.0D, moved.z)
                .expand(2 * CLIENT_ONLY_CONTACT, 0.0D, 2 * CLIENT_ONLY_CONTACT);
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        player.compensatedWorld.pistons.addDynamicBlockCollisionUncertaintyBoxes(path, boxes);
        int sweeps = boxes.size();
        if (sweeps == 0) return false;
        boxes.clear();
        UnknownCollisionProvider.addMovementUnknownCollisions(
                player, context, context.getStart(), path, boxes, new SimpleCollisionBox(), new SimpleCollisionBox());
        return boxes.size() == sweeps && Collisions.isEmpty(player, path, path.minY);
    }


    public static List<PredictionResult> nextTickVelocityRealities(CultPlayer player, PredictionResult result) {
        // Do not carry current-tick alternatives into the next tick's velocity set.
        return List.of(result);
    }

    /**
     * Whether the tick started from the client's deltaMovement: no committed tick before it, one whose velocities hid
     * nothing, or one that bounds the client's horizontal deltaMovement under LivingEntity#aiStep's 0.003 for a start
     * the engine also has at zero; and no skipped ticks between.
     */
    private static boolean exactSneakEdgeStart(PredictionResult result, PredictionResult lastPrediction) {
        PredVector start = result.getInitialStartingVel();
        if (start == null || start.isTickSkip()) return false;
        if (lastPrediction == null || lastPrediction.isSneakEdgeExact()) return true;
        double bound = lastPrediction.getSneakEdgeSpeedBound();
        // LivingEntity#aiStep zeroes a player's horizontal deltaMovement whose horizontalDistanceSqr is under 9.0E-6.
        return bound * bound < 9.0E-6 && start.x == 0.0D && start.z == 0.0D;
    }

    /** A carry is the client's deltaMovement only when its tick started from deltaMovement. */
    private static void recordSneakEdge(
            PredictionResult result, PredictionResult lastPrediction, SneakEdgeBackoff.Carry edge, boolean exactStart) {
        boolean onEdge = result.getSimulationContext().getWorldData().getSneak().isOnEdge();
        boolean exact = edge.leavesExact(exactStart, onEdge);
        result.setSneakEdgeCarried(edge.carriesExactly(exactStart));
        result.setSneakEdgeExact(exact);
        if (exact) return;
        result.setSneakEdgeSpeedBound(SneakEdgeBackoff.nextSpeedBound(
                result, exactStart ? startSpeed(result) : lastPrediction.getSneakEdgeSpeedBound()));
    }

    /**
     * {@link PredictionResult#getSneakEdgeDelta} after the accepted move {@code moved}. The pushes of a tick precede
     * its travel, so Player#maybeBackOffFromEdge cuts them out of the position with the rest of the delta, on the side
     * of the drop alone and never past zero, and leaves deltaMovement whole for LivingEntity#travel's friction. An axis
     * whose move the edge can't have shortened shows its delta.
     */
    private static SimpleCollisionBox sneakEdgeDelta(
            PredictionResult result, PredictionResult lastPrediction, Vec3 moved) {
        SimulationContext context = result.getSimulationContext();
        StuckEdgeData edge = context.getWorldData().getSneak();
        PredVector start = result.getInitialStartingVel();
        if (context.getVehicle() != null || !edge.isOnEdge() || start == null) return null;
        // Entity#move zeroes deltaMovement with the stuck-speed multiplier it takes.
        if (consumedRequiredStuckSpeedThisMove(result)) return null;
        // ClientPacketListener#handleSetEntityMotion replaces the deltaMovement an earlier edge held.
        SimpleCollisionBox held =
                lastPrediction == null || start.isEntityMotion() ? null : lastPrediction.getSneakEdgeDelta();
        SimpleCollisionBox pushes = context.getWorldData().getEntityPushes();
        if (held == null && pushes == null) return null;
        SimpleCollisionBox added = null;
        for (Vec3 option : SneakEdgeBackoff.travelAdditions(result.getPlayer(), context, start)) {
            SimpleCollisionBox at = new SimpleCollisionBox(option.x, 0, option.z, option.x, 0, option.z);
            added = added == null ? at : added.union(at);
        }
        if (added == null) return null;
        boolean heldX = held != null && !Double.isNaN(held.minX);
        boolean heldZ = held != null && !Double.isNaN(held.minZ);
        double[] x = heldRange(
                moved.x,
                edge.isWest(),
                edge.isEast(),
                (heldX ? Math.min(held.minX, start.x) : start.x) + added.minX + (pushes == null ? 0.0D : pushes.minX),
                (heldX ? Math.max(held.maxX, start.x) : start.x) + added.maxX + (pushes == null ? 0.0D : pushes.maxX));
        double[] z = heldRange(
                moved.z,
                edge.isNorth(),
                edge.isSouth(),
                (heldZ ? Math.min(held.minZ, start.z) : start.z) + added.minZ + (pushes == null ? 0.0D : pushes.minZ),
                (heldZ ? Math.max(held.maxZ, start.z) : start.z) + added.maxZ + (pushes == null ? 0.0D : pushes.maxZ));
        if (x == null && z == null) return null;
        SimpleCollisionBox delta = travelled(
                result,
                new Vec3(x == null ? 0.0D : x[0], 0.0D, z == null ? 0.0D : z[0]),
                new Vec3(x == null ? 0.0D : x[1], 0.0D, z == null ? 0.0D : z[1]));
        if (x == null) delta.minX = delta.maxX = Double.NaN;
        if (z == null) delta.minZ = delta.maxZ = Double.NaN;
        return delta;
    }

    /** The deltas {@code min} to {@code max} an edge may have shortened to {@code moved}; null when it shows the delta. */
    private static double[] heldRange(double moved, boolean below, boolean above, double min, double max) {
        boolean cutAbove = above && moved >= 0.0D;
        boolean cutBelow = below && moved <= 0.0D;
        if (!cutAbove && !cutBelow) return null;
        double greatest = cutAbove ? Math.max(moved, max) : moved;
        double least = cutBelow ? Math.min(moved, min) : moved;
        if (!cutBelow) least = CultMath.clamp(min, moved, greatest);
        if (!cutAbove) greatest = CultMath.clamp(max, least, moved);
        return new double[] {least, greatest};
    }

    /** The bounds LivingEntity#travel's friction leaves of the deltas from {@code min} to {@code max}. */
    private static SimpleCollisionBox travelled(PredictionResult result, Vec3 min, Vec3 max) {
        CultPlayer player = result.getPlayer();
        SimulationContext context = result.getSimulationContext();
        float speedFactor = BlockSpeedFactors.nextTickForResult(player, result);
        SimpleCollisionBox travelled = null;
        for (boolean onGround : context.getWorldData().getLastOnGround().getStates()) {
            for (Vec3 corner : new Vec3[] {min, max}) {
                for (Vec3 delta : TravelVelocityTransformer.transform(
                        player, onGround, context.getStart(), corner, result, speedFactor)) {
                    SimpleCollisionBox at = new SimpleCollisionBox(delta.x, 0, delta.z, delta.x, 0, delta.z);
                    travelled = travelled == null ? at : travelled.union(at);
                }
            }
        }
        return travelled;
    }

    /** The longest horizontal start of the result and its zero-flag realities. */
    private static double startSpeed(PredictionResult result) {
        double speed = Math.sqrt(result.getInitialStartingVel().horizontalDistanceSqr());
        List<PredictionResult> realities = result.getRealities();
        for (int i = 0, size = realities == null ? 0 : realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            if (reality.getFlagSeverity() != 0.0) continue;
            speed = Math.max(speed, Math.sqrt(reality.getInitialStartingVel().horizontalDistanceSqr()));
        }
        return speed;
    }

    /**
     * Adds the candidates to the empty {@code validPlayerStartingVels} and returns it. A {@code commit} derivation
     * records on {@code result} whether they are a sneaking edge's carried deltaMovement and whether they hide nothing
     * an edge's back-off kept.
     */
    static Set<Vec3> derive(
            PredictionResult result,
            PredictionResult lastPrediction,
            Vec3 diff,
            Set<Vec3> validPlayerStartingVels,
            boolean commit) {
        Vec3 committed = diff;
        Vec3 positionOnlyDelta = result.getValidMovements().getPositionOnlyDelta();
        if (positionOnlyDelta.lengthSqr() > 1.0E-14) {
            // MCP-Reborn has a few packet-visible Entity#move paths that do not
            // write their displacement to Entity#deltaMovement, such as piston,
            // shulker, shulker-box, and grounded riptide lift movement. Remove
            // only that per-reality displacement before deriving carried
            // next-tick velocity.
            diff = diff.subtract(positionOnlyDelta);
        }
        // Entity#restituteMovementAfterCollisions receives the movement which
        // survived collision resolution. Keep it separate from subsequent
        // transformations of deltaMovement and from the restitution result.
        double collisionMovementY = diff.y;

        CultPlayer player = result.getPlayer();
        double currentY = 0.0D;
        Vec3 withoutCurrent = null;
        Vec3 forgeLava = null;
        if (player != null) {
            Vec3 moved = diff;
            forgeLava = forgeLavaCurrent(player, result, diff);
            diff = applyPostMoveLivingFluidCurrent(player, result, diff);
            currentY = diff.y - moved.y;
            boolean exactStart = exactSneakEdgeStart(result, lastPrediction);
            // The current applyPostMoveLivingFluidCurrent adds reaches only a player that was out of water.
            boolean dryCurrent = !moved.equals(diff);
            SneakEdgeBackoff.Carry edge =
                    !hasUnknownStuckSpeed(lastPrediction) && !consumedRequiredStuckSpeedThisMove(result)
                            ? SneakEdgeBackoff.addDeltaMovements(
                                    result, lastPrediction, moved, validPlayerStartingVels, exactStart, dryCurrent)
                            : SneakEdgeBackoff.Carry.UNKNOWN;
            if (commit) {
                recordSneakEdge(result, lastPrediction, edge, exactStart);
                result.setSneakEdgeDelta(sneakEdgeDelta(result, lastPrediction, moved));
            }
            if (edge.found()) return validPlayerStartingVels;
            // A pre-move water state the engine cannot resolve leaves both LivingEntity#checkFallDamage branches open.
            if (!moved.equals(diff)
                    && result.getSimulationContext().getWorldData().getInWater() == DesyncStatus.UNKNOWN) {
                withoutCurrent = moved;
            }
        }

        boolean isX = result.getCollideAxisData().getX().isLikelyCollide();
        boolean isY = result.getCollideAxisData().getYPos() != null
                        && result.getCollideAxisData().getYPos().isLikelyCollide()
                || result.getCollideAxisData().getYNeg() != null
                        && result.getCollideAxisData().getYNeg().isLikelyCollide()
                || result.getValidMovements().isCanStep() && mayHaveClippedVertically(result);
        boolean isZ = result.getCollideAxisData().getZ().isLikelyCollide();
        if (player != null && !result.isClientOnlyWorld()) {
            if ((isX || isZ) && clearBeforePistonPass(player, result, committed)) {
                isX = false;
                isZ = false;
            }
            isX |= meetsClientOnlyBlock(player, result, committed, true);
            isZ |= meetsClientOnlyBlock(player, result, committed, false);
        }
        Vec3 handOverDelta = result.getHandOverDelta();
        if (handOverDelta != null) {
            isX = !CultMath.equal(handOverDelta.x, committed.x);
            isZ = !CultMath.equal(handOverDelta.z, committed.z);
        }

        // Before 1.21.2, BouncyBlock handles vertical bounce uncertainty. Do not
        // replace its falling/zero carry with a mandatory bounce from a probe.
        OptionalDouble requiredPostCollisionY = postCollisionY(player, result, collisionMovementY, currentY);
        if (requiredPostCollisionY.isPresent()) {
            diff = new Vec3(diff.x, requiredPostCollisionY.getAsDouble(), diff.z);
            if (withoutCurrent != null) {
                double y = postCollisionY(player, result, collisionMovementY, 0.0D).orElse(0.0D);
                withoutCurrent = new Vec3(withoutCurrent.x, y, withoutCurrent.z);
            }
            isY = false;
        }
        boolean stepped = requiredPostCollisionY.isEmpty()
                && result.getValidMovements().isCanStep()
                && result.getInitialStartingVel() != null
                && result.getRealities().stream()
                        .allMatch(r -> r.getValidMovements().isCanStep());
        if (stepped) {
            diff = new Vec3(diff.x, afterVerticalCollision(result, collisionMovementY, currentY), diff.z);
            if (withoutCurrent != null) {
                withoutCurrent = new Vec3(
                        withoutCurrent.x, afterVerticalCollision(result, collisionMovementY, 0.0D), withoutCurrent.z);
            }
            isY = false;
        } else if (requiredPostCollisionY.isEmpty()
                && player != null
                && landedOnFloor(result, diff, collisionMovementY)) {
            // Entity#move runs Block#updateEntityMovementAfterFallOn on every vertical clip, so the clipped move's y
            // never survives into deltaMovement.
            diff = new Vec3(diff.x, afterVerticalCollision(result, collisionMovementY, currentY), diff.z);
            if (withoutCurrent != null) {
                withoutCurrent = new Vec3(
                        withoutCurrent.x, afterVerticalCollision(result, collisionMovementY, 0.0D), withoutCurrent.z);
            }
            isY = false;
        }

        addVelocityCandidates(validPlayerStartingVels, diff, isX, isY, isZ);
        if (withoutCurrent != null) addVelocityCandidates(validPlayerStartingVels, withoutCurrent, isX, isY, isZ);
        if (forgeLava != null) addVelocityCandidates(validPlayerStartingVels, diff.add(forgeLava), isX, isY, isZ);
        addPostMoveDeltaMovementCandidates(validPlayerStartingVels, result, isX, isY, isZ, collisionMovementY, stepped);
        // Entity#move applies vertical restitution only if collision changed the actual Y movement.
        // A taller pose's ceiling probe cannot zero a full column rise and make jumpOutOfFluid test a lower box.
        if (isY
                && diff.y > 0
                && result.followsColumnHop(lastPrediction)
                && !result.getValidMovements().isCanStep()
                && result.getSimulationContext().getOtherPose() == null) {
            MovementTrace trace = result.getValidMovements().getClosestTrace();
            if (tracesVerticalClip(result, trace) && roundsRise(result, trace) && !meetsCeiling(result, trace))
                validPlayerStartingVels.removeIf(velocity -> velocity.y == 0.0D);
        }
        if (player != null) {
            addOtherShoves(validPlayerStartingVels, result, committed, isX, isY, isZ);
            addShovedFall(player, validPlayerStartingVels, result, committed, isX, isZ);
        }
        if (player != null) {
            addLandings(validPlayerStartingVels, result, diff, collisionMovementY, currentY, isX, isZ);
            if (withoutCurrent != null)
                addLandings(validPlayerStartingVels, result, withoutCurrent, collisionMovementY, 0.0D, isX, isZ);
            addFreeRise(validPlayerStartingVels, result, diff, collisionMovementY, isX, isZ);
        }
        if (player != null && mayMeetUnplacedEntity(result)) {
            addHorizontalStops(validPlayerStartingVels, preCollisionVelocity(result), committed);
        }

        if (hasUnknownStuckSpeed(lastPrediction)) {
            validPlayerStartingVels.add(Vec3.ZERO);
        }

        if (consumedRequiredStuckSpeedThisMove(result)) {
            // MCP-Reborn Entity#move applies Entity#stuckSpeedMultiplier to the
            // current move, then immediately clears both stuckSpeedMultiplier and
            // deltaMovement before collision resolution. Any next-tick carried
            // velocity must therefore be rebuilt from that zero base by later
            // vanilla logic such as LivingEntity#travelInWater,
            // LivingEntity#floatInWaterWhileRidden, or jumpOutOfFluid; it cannot
            // be derived directly from the full accepted packet delta.
            validPlayerStartingVels.clear();
            addStuckReset(validPlayerStartingVels, player, result, isX, isY, isZ);
        } else if (anotherMoveConsumedStuckSpeed(result)) {
            addStuckReset(validPlayerStartingVels, player, result, isX, isY, isZ);
        }

        return validPlayerStartingVels;
    }

    private static void addStuckReset(
            Set<Vec3> candidates,
            CultPlayer player,
            PredictionResult result,
            boolean canZeroX,
            boolean canZeroY,
            boolean canZeroZ) {
        Vec3 current = stuckResetCurrent(player, result);
        addVelocityCandidates(candidates, current, canZeroX, canZeroY, canZeroZ);
        if (!current.equals(Vec3.ZERO)
                && result.getSimulationContext().getWorldData().getInWater() == DesyncStatus.UNKNOWN) {
            candidates.add(Vec3.ZERO);
        }
    }

    /** ClientPacketListener#handleSetEntityMotion replaces deltaMovement before Entity#move takes a multiplier. */
    public static boolean tookConfirmedMotionInsteadOfCarry(PredictionResult move, PredictionResult other) {
        var motion = move.getSimulationContext().getConfirmedSelfMotion();
        return motion != null
                && move.getInitialStartingVel().hasPacketModifier(motion)
                && !other.getInitialStartingVel().isEntityMotion();
    }

    /** Whether a clean move beside the committed one took a stuck-speed multiplier the committed one did not. */
    private static boolean anotherMoveConsumedStuckSpeed(PredictionResult result) {
        List<PredictionResult> realities = result.getRealities();
        for (int i = 0, size = realities == null ? 0 : realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            if (reality.getFlagSeverity() == 0.0
                    && consumedRequiredStuckSpeedThisMove(reality)
                    && !tookConfirmedMotionInsteadOfCarry(result, reality)) return true;
        }
        return false;
    }

    /**
     * The current LivingEntity#checkFallDamage adds to the deltaMovement Entity#move zeroed for the stuck-speed
     * multiplier: the reset precedes collision and checkFallDamage in 1.21.11 and 26.3 Entity#move.
     */
    private static Vec3 stuckResetCurrent(CultPlayer player, PredictionResult result) {
        if (player == null || !player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) {
            return Vec3.ZERO;
        }
        return applyPostMoveLivingFluidCurrent(player, result, Vec3.ZERO);
    }

    /**
     * Adds the carry of {@code moved} for each zero-flag reality that lands where the result ends. The clipped move
     * hides the fall it started with, and Entity#move sets the y of deltaMovement from that fall and the block below:
     * none on most blocks, a bounce of its own on a bouncy one. Entity#collide steps after its vertical clip, so a step
     * up lands as well and its rise never reaches deltaMovement. A ceiling hides a rise the same way, which slime and
     * beds keep whole before 26.2.
     */
    private static void addLandings(
            Set<Vec3> candidates,
            PredictionResult result,
            Vec3 moved,
            double clippedY,
            double currentY,
            boolean isX,
            boolean isZ) {
        List<PredictionResult> realities = result.getRealities();
        for (int i = 0, size = realities == null ? 0 : realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            if (reality == result
                    || reality.getFlagSeverity() != 0.0
                    || !steppedUp(reality, clippedY)
                            && (!(preCollisionVelocity(reality).y < 0.0D) || !clipsFall(reality))
                            && !clipsRise(reality)) continue;
            double landed = afterVerticalCollision(reality, clippedY, currentY);
            addVelocityCandidates(candidates, new Vec3(moved.x, landed, moved.z), isX, false, isZ);
        }
    }

    /**
     * Adds the carry of {@code moved} with its whole rise where a zero-flag reality rises that far on its own. A step up
     * or a ceiling a moving block may hold ends a rise at any height, and leaves the result none of it.
     */
    private static void addFreeRise(
            Set<Vec3> candidates, PredictionResult result, Vec3 moved, double risen, boolean isX, boolean isZ) {
        if (!(risen > 0.0D)) return;
        List<PredictionResult> realities = result.getRealities();
        for (int i = 0, size = realities == null ? 0 : realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            if (reality == result
                    || reality.getFlagSeverity() != 0.0
                    || reality.getInitialStartingVel().isTickSkip()
                    || consumedRequiredStuckSpeedThisMove(reality)
                    || !risesFreely(reality, risen)) continue;
            addVelocityCandidates(candidates, new Vec3(moved.x, risen, moved.z), isX, false, isZ);
            return;
        }
    }

    private static boolean risesFreely(PredictionResult reality, double risen) {
        MovementTrace trace = reality.getValidMovements().getClosestTrace();
        if (trace == null
                || trace.preCollisionMovement() == null
                || reality.getValidMovements().isCanStep()
                || Math.abs(risen - trace.preCollisionMovement().y) > SimpleCollisionBox.COLLISION_EPSILON) {
            return false;
        }
        if (!trace.position().movedYOnlyFor(WHOLE_RISES)) return false;
        // AquaticUpdateSwim takes any share of the pull, Player#travel all of it.
        PredVector pulled = trace.position().latestWithReason(SWIM_PULL);
        if (pulled == null) return true;
        double carried = pulled.y - trace.position().additionOfReason(SWIM_PULL).y;
        double whole = SneakEdgeBackoff.swimPull(reality.getPlayer(), reality.getSimulationContext(), carried);
        return Math.abs(pulled.y - whole) <= SimpleCollisionBox.COLLISION_EPSILON;
    }

    /**
     * Adds the carry of each zero-flag reality that explains {@code moved} with another position-only displacement than
     * the result: what the client's own travel was, and so its deltaMovement, depends on which share a piston shoved.
     */
    private static void addOtherShoves(
            Set<Vec3> candidates, PredictionResult result, Vec3 moved, boolean isX, boolean isY, boolean isZ) {
        if (result.getSimulationContext().getVehicle() != null) return;
        Vec3 shoved = result.getPositionOnlyDelta();
        List<PredictionResult> realities = result.getRealities();
        for (int i = 0, size = realities == null ? 0 : realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            if (reality == result || reality.getFlagSeverity() != 0.0) continue;
            if (consumedRequiredStuckSpeedThisMove(reality)) continue;
            Vec3 other = reality.getPositionOnlyDelta();
            if (other.distanceToSqr(shoved) <= 1.0E-14) continue;
            addVelocityCandidates(candidates, moved.subtract(other), isX, isY, isZ);
        }
    }

    /**
     * Adds the whole fall where the result clips it to match a shove up that ends the move. A shove ends at the moving
     * block's top wherever the travel left the player, and leaves deltaMovement alone unless a block above cuts it.
     */
    private static void addShovedFall(
            CultPlayer player, Set<Vec3> candidates, PredictionResult result, Vec3 moved, boolean isX, boolean isZ) {
        Vec3 shoved = result.getPositionOnlyDelta();
        if (!(shoved.y > 0.0D)
                || result.getSimulationContext().getVehicle() != null
                || consumedRequiredStuckSpeedThisMove(result)
                || !player.compensatedWorld.pistons.reportsAfterBlockEntities()) return;
        double fall = preCollisionVelocity(result).y;
        if (fall < moved.y - shoved.y && moved.y - fall <= CompensatedWorldPistons.MAX_PISTON_MOVEMENT_PER_TICK) {
            addVelocityCandidates(
                    candidates, new Vec3(moved.x - shoved.x, fall, moved.z - shoved.z), isX, false, isZ);
        }
    }

    /** Whether the reality needs Entity#collide's step up to rise by {@code movedY}. */
    private static boolean steppedUp(PredictionResult reality, double movedY) {
        return reality.getValidMovements().isCanStep()
                && movedY > preCollisionVelocity(reality).y + SimpleCollisionBox.COLLISION_EPSILON;
    }

    /** Whether Entity#collide clipped the reality's fall onto a collider's top. */
    private static boolean clipsFall(PredictionResult reality) {
        MovementTrace trace = reality.getValidMovements().getClosestTrace();
        return tracesVerticalClip(reality, trace)
                && trace.position().y != trace.preCollisionMovement().y
                && restsOnCollider(reality, trace);
    }

    /** Whether a ceiling stopped the reality's rise. */
    private static boolean clipsRise(PredictionResult reality) {
        MovementTrace trace = reality.getValidMovements().getClosestTrace();
        return !reality.getValidMovements().isCanStep()
                && tracesVerticalClip(reality, trace)
                && trace.preCollisionMovement().y > 0.0D
                && trace.position().y < trace.preCollisionMovement().y
                && meetsCeiling(reality, trace);
    }

    static boolean hasUnknownStuckSpeed(PredictionResult lastPrediction) {
        return lastPrediction != null
                && lastPrediction
                                .getSimulationContext()
                                .getWorldData()
                                .getStuckSpeed()
                                .getUnknownStuckSpeedMultiplier()
                        != null;
    }

    private static Vec3 applyPostMoveLivingFluidCurrent(
            CultPlayer player, PredictionResult result, Vec3 postMoveDelta) {
        SimulationContext context = result.getSimulationContext();
        PacketEntity vehicle = context == null ? null : context.getVehicle();
        // From 26.4 LivingEntity#checkFallDamage refreshes no fluid: Entity#baseTick's update stands until the next tick.
        if (context == null
                || vehicle != null && (EntityTypeUtil.isBoat(vehicle.type) || vehicle instanceof PacketEntityHappyGhast)
                || player.getClientVersion() == ClientVersion.V_1_21_4
                || WaterCurrent.sumsImpulses(player)
                || context.getWorldData().getInWater().determinePessimistically()) {
            return postMoveDelta;
        }

        // Entity#move updates the position, then LivingEntity#checkFallDamage
        // pushes the entity by the water current at its post-move box when it
        // was not in water before the move. The current does not affect the
        // packet-visible move which just completed; it does affect deltaMovement
        // before block speed and travel drag derive the next tick.
        // The current's 0.003 minimum-push test reads deltaMovement before Entity#move zeroes collided axes.
        return addFluidCurrent(player, context, postMoveDelta, preCollisionDeltaMovement(result, postMoveDelta));
    }

    static Vec3 addFluidCurrent(CultPlayer player, SimulationContext context, Vec3 postMoveDelta, Vec3 moving) {
        PacketEntity vehicle = context.getVehicle();
        Vec3 delta = postMoveDelta;
        if (vehicle == null || vehicle.isLivingEntity()) {
            Vec3 water = WaterCurrent.calculateWaterCurrent(player, context, context.getEnd(), moving);
            delta = addFinite(delta, water);
            moving = addFinite(moving, water);
        }
        // Before 26.1 checkFallDamage runs updateInWaterStateAndDoWaterCurrentPushing, which pushes water only.
        // From 26.1 it runs updateFluidInteraction, which pushes the lava the move ends in, entered by that move or not.
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_1)) {
            delta = addFinite(delta, WaterCurrent.calculateLavaCurrent(player, context, context.getEnd(), moving));
        }
        return delta;
    }

    /**
     * The lava current after the move, or null. Forge 1.21.11's Entity#updateFluidHeightAndDoFluidPushing pushes by every
     * fluid the entity touches, whichever tag it is asked for, so the water push of LivingEntity#checkFallDamage adds
     * lava's current too.
     */
    private static Vec3 forgeLavaCurrent(CultPlayer player, PredictionResult result, Vec3 postMoveDelta) {
        SimulationContext context = result.getSimulationContext();
        if (context == null
                || player.getClientVersion() != ClientVersion.V_1_21_11
                || context.getVehicle() != null
                || !context.getWorldData().getInLava().determineOptimistically()
                || context.getWorldData().getInWater().determinePessimistically()
                || ClientClassification.brandType(player.getBrand()) != ClientClassification.Type.FORGE) {
            return null;
        }
        return WaterCurrent.calculateLavaCurrent(
                player, context, context.getEnd(), preCollisionDeltaMovement(result, postMoveDelta));
    }

    /**
     * Entity#deltaMovement while Entity#move runs checkFallDamage: the selected velocity plus the accepted
     * LivingEntity#moveRelative input, or zero when the move consumed a stuck-speed multiplier.
     */
    private static Vec3 preCollisionDeltaMovement(PredictionResult result, Vec3 fallback) {
        if (consumedRequiredStuckSpeedThisMove(result)) {
            return Vec3.ZERO;
        }
        if (result.getValidMovements() == null
                || result.getValidMovements().getClosestTrace() == null
                || result.getAcceptedClosestToTarget() == null) {
            return fallback;
        }
        MovementTrace trace = result.getValidMovements().getClosestTrace();
        Vec3 velocity = trace.preCollisionVelocity();
        SimulationContext context = result.getSimulationContext();
        if (context.getVehicle() == null
                && context.getWorldData().getInFlowingLiquid() != DesyncStatus.FALSE
                && !result.getPlayer().isBedrockMovement()
                && result.getPlayer().getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_1)) {
            // checkFallDamage tests the velocity including baseTick's current and moveRelative, before
            // restitution. A large enough move rules out the minimum even at a wall. A short move ending
            // at a wall can hide velocity or input in FluidPush's disk, so keep the pre-collision estimate.
            FluidPush.Current current = FluidPush.currentAt(trace.position());
            if (current != null && current.before().x == velocity.x && current.before().z == velocity.z) {
                Vec3 moved = result.getLegacyLikePredictionVector();
                if (!FluidCurrent.belowMinimumPushThreshold(moved.x, moved.z)) return moved;
                CollideAxisData collide = result.getCollideAxisData();
                // Player#maybeBackOffFromEdge can also shorten the move without changing deltaMovement,
                // including over gaps narrower than a back-off step.
                // An unresolved entity shape can hide a clipped axis without recording a face.
                StuckEdgeData edge = context.getWorldData().getSneak();
                if (collide.getUnknown().isEmpty()
                        && !edge.isOnEdge()
                        && !edge.isGap()
                        && !endsAtWall(collide.getX(), moved.x)
                        && !endsAtWall(collide.getZ(), moved.z)) return moved;
            }
        }
        return velocity.add(acceptedInput(result));
    }

    private static boolean endsAtWall(CollideAxisData.CollideResult axis, double moved) {
        return axis.isLikelyCollide()
                && (Math.abs(axis.getResult() - moved) <= CLIENT_ONLY_CONTACT
                        || Math.abs(axis.farthestFace(axis.getSide()) - moved) <= CLIENT_ONLY_CONTACT);
    }

    /** The accepted LivingEntity#moveRelative input: the circular allowance the closest movement used. */
    private static Vec3 acceptedInput(PredictionResult result) {
        return result.getLegacyLikePredictionVector().subtract(result.getAcceptedClosestToTarget());
    }

    private static Vec3 addFinite(Vec3 delta, Vec3 current) {
        return current != null && Double.isFinite(current.x) && Double.isFinite(current.y) && Double.isFinite(current.z)
                ? delta.add(current)
                : delta;
    }

    /**
     * The y a bounce or a rise leaves. {@code currentY} is the push LivingEntity#checkFallDamage adds to deltaMovement
     * before Entity#move reads it for the bounce.
     */
    private static OptionalDouble postCollisionY(
            CultPlayer player, PredictionResult result, double clippedY, double currentY) {
        if (player == null) return OptionalDouble.empty();
        OptionalDouble bounce = requiredPacketVisibleSlimeBounceY(result, clippedY, currentY);
        return bounce.isPresent() ? bounce : risingMoveY(player, result, clippedY, currentY);
    }

    private static OptionalDouble requiredPacketVisibleSlimeBounceY(
            PredictionResult result, double clippedY, double currentY) {
        if (result.getInitialStartingVel() == null
                || result.getCollideAxisData().getYNeg() == null
                || !result.getCollideAxisData().getYNeg().isLikelyCollide()) {
            return OptionalDouble.empty();
        }

        SimulationContext context = result.getSimulationContext();
        if (context == null || context.getVehicle() != null || context.isSneaking() || context.getWorldData() == null) {
            return OptionalDouble.empty();
        }

        int onBlock = context.getWorldData().getOnBlock();
        CultPlayer player = result.getPlayer();
        boolean use26Dot2 = player != null && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_2);
        boolean bed = player != null && carriesBedBounce(player) && ClientBlockProperties.isBed(onBlock);
        if (use26Dot2 ? !isBouncyBlock(onBlock) : !BlockIds.is(onBlock, BlockIds.SLIME_BLOCK) && !bed) {
            return OptionalDouble.empty();
        }

        double deltaY = use26Dot2 ? preCollisionVelocity(result).y : travelledDeltaY(player, result);
        if (deltaY >= 0.0D) {
            return OptionalDouble.empty();
        }
        deltaY += currentY;

        double bounceY;
        if (use26Dot2) {
            // MCP-Reborn 26.2 Entity#restituteMovementAfterCollisions (Entity.java:803-844)
            double gravity = effectiveGravity(player);
            if (suppressesBounceAtGravity(player.getClientVersion(), deltaY, gravity)
                    || BlockIds.is(onBlock, BlockIds.HONEY_BLOCK)) {
                // Below the effective-gravity impact speed (or inside
                // #suppresses_bounce) restitution is zero, which zeroes y.
                return mayHaveClippedVertically(result) ? OptionalDouble.of(0.0D) : OptionalDouble.empty();
            }
            bounceY = restitutedBounceY(
                    player, deltaY, clippedY, gravity, blockBounciness(onBlock, livingMover(context)));
        } else {
            // 1.21.11 and 26.1 SlimeBlock#bounceUp, BedBlock#bounceUp (0.66F for a living entity).
            bounceY = bed ? -deltaY * 0.66F : -deltaY;
        }
        double packetVisibleThreshold = player == null ? 2.0E-4D : player.getMovementThreshold();
        return bounceY > packetVisibleThreshold && mayHaveClippedVertically(result)
                ? OptionalDouble.of(bounceY)
                : OptionalDouble.empty();
    }

    /**
     * The y Entity#move received: Player#travel pulls a swimmer's delta toward its look after LivingEntity#aiStep's
     * jumpInLiquid and before the move.
     */
    private static double travelledDeltaY(CultPlayer player, PredictionResult result) {
        SimulationContext context = result.getSimulationContext();
        double deltaY = preCollisionVelocity(result).y;
        return player != null
                        && !player.isBedrockMovement()
                        && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                        && context.getVehicle() == null
                        && context.getWorldData().isSwimming()
                ? SneakEdgeBackoff.swimPull(player, context, deltaY)
                : deltaY;
    }

    /**
     * Whether the velocity {@link #derive} carries out of a landing on a bed holds BedBlock#bounceUp: a 1.21.11 or 26.1
     * client's. From 26.2 Entity#restituteMovementAfterCollisions bounces it.
     */
    public static boolean carriesBedBounce(CultPlayer player) {
        return !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && player.getClientVersion().isOlderThan(ClientVersion.V_26_2);
    }

    /**
     * Before 26.2, SlimeBlock and BedBlock#updateEntityMovementAfterFallOn bounce only a falling deltaMovement
     * (SlimeBlock#bounceUp), so Entity#move keeps a rising one whether or not a ceiling clipped the move. Every other
     * Entity#getOnPosLegacy block runs Block#updateEntityMovementAfterFallOn, which zeroes the y of a clipped rising
     * move. A rise no ceiling clipped shows its delta in {@code movedY}, which a delta modelled from an uncertain fluid
     * may miss.
     */
    private static OptionalDouble risingMoveY(
            CultPlayer player, PredictionResult result, double movedY, double currentY) {
        SimulationContext context = result.getSimulationContext();
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_2)
                || result.getInitialStartingVel() == null
                || context == null) {
            return OptionalDouble.empty();
        }
        int onBlock = context.getWorldData().getOnBlock();
        if (!suppressesBounce(context)
                && (BlockIds.is(onBlock, BlockIds.SLIME_BLOCK) || ClientBlockProperties.isBed(onBlock))) {
            double deltaY = travelledDeltaY(player, result);
            if (deltaY <= 0.0D) return OptionalDouble.empty();
            if (!tracesVerticalClip(result, result.getValidMovements().getClosestTrace()))
                return OptionalDouble.of(deltaY + currentY);
            if (clippedVertically(result)) {
                return OptionalDouble.of(
                        applyPostVerticalCollisionBlockVelocity(result, false, deltaY + currentY, movedY));
            }
            return movedY > 0.0D ? OptionalDouble.of(movedY + currentY) : OptionalDouble.empty();
        }
        if (preCollisionVelocity(result).y <= 0.0D) return OptionalDouble.empty();
        return clippedVertically(result) ? OptionalDouble.of(0.0D) : OptionalDouble.empty();
    }

    /** Whether Entity#collide changed the accepted move's vertical movement, {@code delta.y != movement.y}. */
    private static boolean clippedVertically(PredictionResult result) {
        MovementTrace trace = result.getValidMovements().getClosestTrace();
        return tracesVerticalClip(result, trace)
                && trace.position().y != trace.preCollisionMovement().y
                && (!roundsRise(result, trace) && (!exactPoseRise(result) || !shortensRise(trace))
                        || meetsCeiling(result, trace));
    }

    /**
     * Whether {@code trace}'s accepted rise is the one before collision but for the rounding of the reported heights
     * it is the difference of. A step up leaves a rise of its own height.
     */
    private static boolean roundsRise(PredictionResult result, MovementTrace trace) {
        SimulationContext context = result.getSimulationContext();
        PistonPushes pushes = context.getWorldData().getPistonPushes();
        double rise = trace.preCollisionMovement().y;
        double height = Math.max(Math.abs(context.getStart().y), Math.abs(context.getEnd().y));
        return rise > 0.0D
                && Math.abs(trace.position().y - rise) <= Math.ulp(height)
                && context.getVehicle() == null
                && (pushes == null || pushes.getShulkerBoxShoveResult() == null);
    }

    /**
     * Whether a 1.21.11 or 26.1 client's rise is decided by its own pose box: Entity#collide resolves Y first
     * (Direction#axisStepOrder) from Entity#getBoundingBox, the box Player#updatePlayerPose left last tick, unless a
     * shulker box shove moved that box first or a stepping move changes Y on its own.
     */
    private static boolean exactPoseRise(PredictionResult result) {
        CultPlayer player = result.getPlayer();
        SimulationContext context = result.getSimulationContext();
        PistonPushes pushes = context.getWorldData().getPistonPushes();
        ClientVersion version = player.getClientVersion();
        return (version == ClientVersion.V_1_21_11 || version == ClientVersion.V_26_1)
                && context.getVehicle() == null
                && (pushes == null || pushes.getShulkerBoxShoveResult() == null)
                && !result.getValidMovements().isCanStep();
    }

    /** Whether {@code trace}'s accepted rise is one Entity#collide can leave: it never lengthens a move. */
    private static boolean shortensRise(MovementTrace trace) {
        return trace.position().y < trace.preCollisionMovement().y;
    }

    /**
     * Whether a block or a possible entity box stops the pose box within {@code trace}'s rise before collision.
     * Entity#collide resolves Y first from the start box and clips a rise onto a collider's bottom, and Entity#move
     * reads a vertical collision where that clip changed the move.
     */
    private static boolean meetsCeiling(PredictionResult result, MovementTrace trace) {
        CultPlayer player = result.getPlayer();
        SimpleCollisionBox start = result.getSimulationContext().getFromActualPose().copy();
        double rise = trace.preCollisionMovement().y;
        return Collisions.collideWithAdditionalCollisionBoxes(
                                player, start, 0.0D, rise, 0.0D, player.entityCollisionBoxes(), false)
                        .y
                != rise;
    }

    /**
     * The onGround the accepted move leaves: Entity#move's verticalCollisionBelow, {@code delta.y != movement.y &&
     * delta.y < 0.0}, which a locally authoritative entity sets on every move. UNKNOWN when the trace cannot show the
     * clip.
     */
    public static DesyncStatus verticalCollisionBelow(PredictionResult result) {
        MovementTrace trace =
                result.getValidMovements() == null ? null : result.getValidMovements().getClosestTrace();
        if (!tracesVerticalClip(result, trace)) return DesyncStatus.UNKNOWN;
        double delta = trace.preCollisionMovement().y;
        return DesyncStatus.fromBoolean(delta < 0.0D && trace.position().y != delta);
    }

    /**
     * Whether Entity#collide clipped the fall onto a collider's top where the client's move ended and that landing
     * changes the carry {@code diff} offers. A +0.0 move whose collision leaves +0.0 already yields that carry alone.
     */
    private static boolean landedOnFloor(PredictionResult result, Vec3 diff, double collisionMovementY) {
        MovementTrace trace = result.getValidMovements().getClosestTrace();
        if (!clippedVertically(result)
                || trace.preCollisionMovement().y >= 0.0D
                || trace.position().y != result.getTarget().y) {
            return false;
        }
        if (Double.compare(diff.y, 0.0D) == 0
                && collidedVertically(result)
                && Double.compare(afterVerticalCollision(result, collisionMovementY), 0.0D) == 0) {
            return false;
        }
        return restsOnCollider(result, trace);
    }

    /** Whether {@code trace} holds Entity#collide's vertical movement: an unshifted move at full vertical speed. */
    private static boolean tracesVerticalClip(PredictionResult result, MovementTrace trace) {
        if (trace == null
                || trace.preCollisionMovement() == null
                || trace.collisionBaseOffset().lengthSqr() > 1.0E-14) {
            return false;
        }
        Vec3 stuck = trace.position().collisionStuckSpeedMultiplier(result.getSimulationContext());
        return stuck == null || stuck.y == 1.0D;
    }

    /**
     * Whether Entity#collide may have changed the accepted move's vertical movement. Entity#move sets
     * verticalCollision only when it did (Entity.java:800, 770 in 26.2, {@code delta.y != movement.y}), and
     * Entity#restituteMovementAfterCollisions bounces only on a vertical collision.
     */
    private static boolean mayHaveClippedVertically(PredictionResult result) {
        MovementTrace trace = result.getValidMovements().getClosestTrace();
        if (!tracesVerticalClip(result, trace)) return true;
        return trace.position().y != trace.preCollisionMovement().y && restsOnCollider(result, trace);
    }

    /**
     * Whether the box of {@code trace}'s move rests on a block or a possible entity box after its vertical part, which
     * Entity#collide resolves first (Direction#axisStepOrder), or at the client's end, where a step leaves it: the
     * trace holds no LivingEntity#moveRelative input, which can alone take a step over its ledge. Entity#collide
     * clips a downward move only onto a collider's top, so after that clip the box cannot move down at all. The probe
     * continues the clipped move from 1.21.11: a query reaching only the collision epsilon below the
     * box can miss the collider it touches, as BlockCollisions keeps only shapes the query overlaps.
     */
    private static boolean restsOnCollider(PredictionResult result, MovementTrace trace) {
        CultPlayer player = result.getPlayer();
        SimulationContext context = result.getSimulationContext();
        if (player == null || context == null) {
            return true;
        }
        ClientVersion version = player.getClientVersion();
        double probe = version.isNewerThanOrEquals(ClientVersion.V_1_21_11)
                ? Math.min(trace.preCollisionMovement().y - trace.position().y, -SimpleCollisionBox.COLLISION_EPSILON)
                : -SimpleCollisionBox.COLLISION_EPSILON;
        SimpleCollisionBox start = context.getFromActualPose();
        Vec3 moved = context.getEnd().subtract(context.getStart());
        double y = trace.position().y;
        return stopsFall(player, start.copy().offset(moved.x, y, moved.z), probe)
                || stopsFall(player, start.copy().offset(0.0D, y, 0.0D), probe);
    }

    private static boolean stopsFall(CultPlayer player, SimpleCollisionBox box, double fall) {
        return Collisions.collideWithAdditionalCollisionBoxes(
                                player, box, 0.0D, fall, 0.0D, player.entityCollisionBoxes(), false)
                        .y
                > -SimpleCollisionBox.COLLISION_EPSILON;
    }

    /** Whether a boat's move may meet an entity whose place the client's handled packets leave open. */
    private static boolean mayMeetUnplacedEntity(PredictionResult result) {
        PacketEntity vehicle = result.getSimulationContext().getVehicle();
        return vehicle != null
                && vehicle.isBoat()
                && !result.getPlayer().isBedrockMovement()
                && !result.getCollideAxisData().getUnknown().isEmpty();
    }

    /**
     * The deltaMovement Entity#move received. LivingEntity#travelFallFlying and AbstractBoat#tick replace it before
     * the move in every version (1.21.11 LivingEntity.java:2357, AbstractBoat.java:233-239), so a gliding or boat
     * tick never carries the velocity it started from.
     */
    public static Vec3 preCollisionVelocity(PredictionResult result) {
        return result.getValidMovements().getClosestTrace().preCollisionVelocity();
    }

    private static boolean isBouncyBlock(int onBlock) {
        if (onBlock < 0) return false;
        // Blocks registered with a bounceRestitution in the 26.2 client
        // registry (MCP-Reborn Blocks.java): slime (1.0) and beds (0.75).
        return BlockIds.is(onBlock, BlockIds.SLIME_BLOCK)
                || BlockIds.is(onBlock, BlockIds.SHELF_MUSHROOM)
                || (ClientBlockProperties.isBed(onBlock) && !BlockIds.is(onBlock, BlockIds.STRAW_BED));
    }

    /** {@code Block#getBounceRestitution}. */
    public static float blockBounceRestitution(int block) {
        return BlockIds.is(block, BlockIds.SLIME_BLOCK) ? 1.0F : isBouncyBlock(block) ? 0.75F : 0.0F;
    }

    private static double blockBounciness(int onBlock, boolean living) {
        // MCP-Reborn 26.2 Entity#getBlockBounciness: non-living entities (such as
        // boats and minecarts) only receive 80% of the block's restitution.
        double restitution = blockBounceRestitution(onBlock);
        return living ? restitution : restitution * 0.8D;
    }

    /** Entity#isSuppressingBounce of the client's own movement: its shift key. */
    private static boolean suppressesBounce(SimulationContext context) {
        return context.getVehicle() == null && context.isSneaking();
    }

    private static boolean livingMover(SimulationContext context) {
        PacketEntity vehicle = context.getVehicle();
        return vehicle == null || vehicle.isLivingEntity();
    }

    private static double restitutedBounceY(
            CultPlayer player, double deltaY, double clippedY, double gravity, double blockRestitution) {
        double restitution = Math.max(player.compensatedEntities.getEntityInControl().bounciness, blockRestitution);
        double airDrag = Friction.computeModifiedFriction(
                0.98F, (float) player.compensatedEntities.getEntityInControl().airDragModifier);
        return restitutedBounceY(deltaY, clippedY, gravity, airDrag, restitution);
    }

    public static double restitutedBounceY(
            double deltaY, double clippedY, double gravity, double airDrag, double restitution) {
        // MCP-Reborn 26.2 Entity#restituteMovementAfterCollisions uses this raw
        // ratio. It deliberately does not clamp it: collision resolution can
        // return movement opposite to deltaMovement when resolving an overlap.
        double portionWithMovement = deltaY == 0.0D ? 0.0D : clippedY / deltaY;
        double effectiveDrag = CultMath.lerp(portionWithMovement, 1.0D, airDrag);
        return (portionWithMovement * gravity - deltaY) * effectiveDrag * restitution;
    }

    static boolean suppressesBounceAtGravity(ClientVersion version, double deltaY, double gravity) {
        // 26.3 Entity#restituteMovementAfterCollisions includes exact equality.
        return version.isNewerThanOrEquals(ClientVersion.V_26_3) ? -deltaY <= gravity : -deltaY < gravity;
    }

    /** Entity#getGravity of the boat the player drives, whose AbstractBoat#getDefaultGravity is 0.04. */
    private static double boatGravity(CultPlayer player) {
        return player.compensatedEntities.getEntityInControl().hasGravity ? 0.04D : 0.0D;
    }

    private static double effectiveGravity(CultPlayer player) {
        // MCP-Reborn LivingEntity#getEffectiveGravity: slow falling while falling
        // caps gravity at 0.01; the base value is the gravity attribute (0.08).
        double gravity = player.compensatedEntities.getEntityInControl().gravity;
        if (player.compensatedEntities.getSlowFallingAmplifier() != null) {
            gravity = Math.min(gravity, 0.01D);
        }
        return gravity;
    }

    private static boolean consumedRequiredStuckSpeedThisMove(PredictionResult result) {
        SimulationContext context = result.getSimulationContext();
        if (context == null) {
            return false;
        }

        Vec3 lastStuckSpeed = context.getLastStuckSpeed();
        return lastStuckSpeed != null && lastStuckSpeed.distanceToSqr(NO_STUCK_SPEED) > 1.0E-14;
    }

    /**
     * Whether the box {@code movement} moved ends against a block only the client holds, on one horizontal axis in the
     * direction it moved there. Entity#move collides in the ClientLevel, which keeps the states
     * MultiPlayerGameMode#useItemOn predicted until the client applies the server's answer, and zeroes the deltaMovement
     * of each axis Entity#collide shortened. Entity#collide never stops a box against a shape it already overlaps, so
     * the box must end clear of the client's blocks and meet one only past its end.
     */
    private static boolean meetsClientOnlyBlock(
            CultPlayer player, PredictionResult result, Vec3 movement, boolean xAxis) {
        double along = xAxis ? movement.x : movement.z;
        CompensatedWorld world = player.compensatedWorld;
        SimulationContext context = result.getSimulationContext();
        if (along == 0.0D
                || context.getVehicle() != null
                || !world.holdsClientOnly()
                || !player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) return false;
        Vec3 start = context.getStart();
        Vec3 end = context.getEnd();
        double step = Math.copySign(CLIENT_ONLY_CONTACT, along);
        SimpleCollisionBox ended = context.getToActualPose(new SimpleCollisionBox())
                .offset(start.x + movement.x - end.x, start.y + movement.y - end.y, start.z + movement.z - end.z);
        SimpleCollisionBox touching = ended.copy().offset(xAxis ? step : 0.0D, 0.0D, xAxis ? 0.0D : step);
        if (!world.showClientLevel(touching)) return false;
        boolean clientHit;
        try {
            clientHit = !Collisions.isEmpty(player, touching) && Collisions.isEmpty(player, ended);
        } finally {
            world.setClientOnlyView(false);
        }
        return clientHit && Collisions.isEmpty(player, touching);
    }

    /**
     * Entity#move zeroes the delta movement on each horizontal axis whose move is not the one it asked for. An entity
     * whose place is open may have stopped the axis or not, so the velocities found without a stop stay.
     */
    private static void addHorizontalStops(Set<Vec3> candidates, Vec3 request, Vec3 moved) {
        boolean stopsX = Math.abs(request.x - moved.x) > MOVE_EQUAL;
        boolean stopsZ = Math.abs(request.z - moved.z) > MOVE_EQUAL;
        if (!stopsX && !stopsZ) return;
        for (Vec3 velocity : List.copyOf(candidates)) addVelocityCandidates(candidates, velocity, stopsX, false, stopsZ);
    }

    private static void addVelocityCandidates(
            Set<Vec3> candidates, Vec3 diff, boolean canZeroX, boolean canZeroY, boolean canZeroZ) {
        for (int mask = 0; mask < 8; mask++) {
            if (((mask & 1) != 0 && !canZeroX) || ((mask & 2) != 0 && !canZeroY) || ((mask & 4) != 0 && !canZeroZ)) {
                continue;
            }
            // Zeroing an axis that is already +0.0 repeats the vector of the smaller mask added before it.
            if (((mask & 1) != 0 && Double.compare(diff.x, 0.0D) == 0)
                    || ((mask & 2) != 0 && Double.compare(diff.y, 0.0D) == 0)
                    || ((mask & 4) != 0 && Double.compare(diff.z, 0.0D) == 0)) {
                continue;
            }

            candidates.add(
                    mask == 0
                            ? (diff.getClass() == Vec3.class ? diff : new Vec3(diff.x, diff.y, diff.z))
                            : new Vec3(
                                    (mask & 1) != 0 ? 0 : diff.x,
                                    (mask & 2) != 0 ? 0 : diff.y,
                                    (mask & 4) != 0 ? 0 : diff.z));
        }
    }

    private static void addPostMoveDeltaMovementCandidates(
            Set<Vec3> candidates,
            PredictionResult result,
            boolean canZeroX,
            boolean canZeroY,
            boolean canZeroZ,
            double clippedY,
            boolean stepped) {
        if (result.getInitialStartingVel() == null) {
            return;
        }

        // MCP-Reborn Entity#move does not generally replace deltaMovement with
        // the packet-visible displacement. It zeros collided horizontal axes
        // after collision, lets the landed block update vertical motion, applies
        // block speed factor, then LivingEntity#travelInWater/#travelInAir apply
        // drag/gravity to that stored deltaMovement for the next tick. A fully
        // collided or movement-thresholded packet can therefore have a zero
        // displacement while still carrying a non-zero next-tick root velocity.
        // LivingEntity#travelFallFlying has already replaced deltaMovement
        // before Entity#move. Carry that velocity on uncollided axes as well;
        // carrying the initial vector would retain a stale pre-elytra candidate.
        // In LivingEntity#handleRelativeFrictionAndCalculateMovement,
        // LivingEntity#moveRelative adds the input to deltaMovement and
        // LivingEntity#handleOnClimbable then clamps it on a climbable, both
        // before Entity#move, so the carried velocity holds the accepted input,
        // clamped while climbing. The travelFallFlying glide adds no input; its
        // carried velocity is the accepted glide movement.
        Vec3 carried = preCollisionVelocity(result);
        Vec3 postMoveDelta = carried;
        Vec3 input = null;
        if (result.getValidMovements().getClosestTrace() != null && result.getAcceptedClosestToTarget() != null) {
            input = acceptedInput(result);
            postMoveDelta = postMoveDelta.add(input);
        }
        CultPlayer player = result.getPlayer();
        SimulationContext context = result.getSimulationContext();
        DesyncStatus climbing = player == null ? DesyncStatus.FALSE : Ladder.clampsDeltaMovement(context);
        if (climbing != DesyncStatus.TRUE) {
            addPostMoveDeltaMovementCandidates(
                    candidates, result, postMoveDelta, canZeroX, canZeroY, canZeroZ, clippedY, stepped);
        }
        if (climbing != DesyncStatus.FALSE) {
            // On a climbable the accepted input extends Ladder's clamp of the carried velocity.
            Vec3 climbingDelta = Ladder.handleOnClimbable(player, context, carried);
            if (input != null) climbingDelta = climbingDelta.add(input);
            addPostMoveDeltaMovementCandidates(
                    candidates,
                    result,
                    Ladder.handleOnClimbable(player, context, climbingDelta),
                    canZeroX,
                    canZeroY,
                    canZeroZ,
                    clippedY,
                    stepped);
        }
    }

    /** Adds what Entity#move leaves of the deltaMovement {@code postMoveDelta} it moved by. */
    private static void addPostMoveDeltaMovementCandidates(
            Set<Vec3> candidates,
            PredictionResult result,
            Vec3 postMoveDelta,
            boolean canZeroX,
            boolean canZeroY,
            boolean canZeroZ,
            double clippedY,
            boolean stepped) {
        CultPlayer player = result.getPlayer();
        boolean use26Dot2 = player != null && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_2);
        if (use26Dot2) {
            // MCP-Reborn 26.2 Entity#restituteMovementAfterCollisions reflects
            // collided horizontal axes as -v * bounciness instead of zeroing them
            // (zero at the default bounciness attribute of 0.0).
            SimulationContext context = result.getSimulationContext();
            double bounciness =
                    suppressesBounce(context) ? 0.0D : player.compensatedEntities.getEntityInControl().bounciness;
            if (canZeroX) {
                postMoveDelta = new Vec3(-postMoveDelta.x * bounciness, postMoveDelta.y, postMoveDelta.z);
            }
            if (canZeroZ) {
                postMoveDelta = new Vec3(postMoveDelta.x, postMoveDelta.y, -postMoveDelta.z * bounciness);
            }
        }
        if (stepped || collidedVertically(result)) {
            postMoveDelta = new Vec3(
                    postMoveDelta.x,
                    applyPostVerticalCollisionBlockVelocity(
                            result, postMoveDelta.y < 0.0D, postMoveDelta.y, clippedY),
                    postMoveDelta.z);
            canZeroY = false;
        }
        addVelocityCandidates(candidates, postMoveDelta, canZeroX, canZeroY, canZeroZ);
    }

    /** Whether {@code result}'s move likely collided vertically. */
    public static boolean collidedVertically(PredictionResult result) {
        return result.getCollideAxisData().getYPos() != null
                        && result.getCollideAxisData().getYPos().isLikelyCollide()
                || result.getCollideAxisData().getYNeg() != null
                        && result.getCollideAxisData().getYNeg().isLikelyCollide();
    }

    /** Entity#move's vertical deltaMovement once {@code result}'s vertical collision clipped it to {@code movedY}. */
    public static double afterVerticalCollision(PredictionResult result, double movedY) {
        return afterVerticalCollision(result, movedY, 0.0D);
    }

    private static double afterVerticalCollision(PredictionResult result, double movedY, double currentY) {
        double deltaY = preCollisionVelocity(result).y;
        return applyPostVerticalCollisionBlockVelocity(result, deltaY < 0.0D, deltaY + currentY, movedY);
    }

    private static double applyPostVerticalCollisionBlockVelocity(
            PredictionResult result, boolean below, double deltaY, double clippedY) {
        SimulationContext context = result.getSimulationContext();
        return afterVerticalCollision(
                result.getPlayer(),
                context.getWorldData().getOnBlock(),
                suppressesBounce(context),
                livingMover(context),
                below,
                deltaY,
                clippedY);
    }

    /**
     * Entity#move's vertical deltaMovement after a vertical collision clipped {@code deltaY} to {@code clippedY} with
     * {@code onBlock} at Entity#getOnPosLegacy.
     */
    public static double afterVerticalCollision(
            CultPlayer player, int onBlock, boolean suppressingBounce, boolean living, double deltaY, double clippedY) {
        return afterVerticalCollision(player, onBlock, suppressingBounce, living, deltaY < 0.0D, deltaY, clippedY);
    }

    /**
     * Entity#move's vertical deltaMovement {@code deltaY} after a vertical collision clipped the move to
     * {@code clippedY}; {@code below} is Entity#verticalCollisionBelow, whether the move went down.
     */
    public static double afterVerticalCollision(
            CultPlayer player,
            int onBlock,
            boolean suppressingBounce,
            boolean living,
            boolean below,
            double deltaY,
            double clippedY) {
        if (player != null && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_2)) {
            // MCP-Reborn 26.2 Entity#restituteMovementAfterCollisions (Entity.java:803-844):
            // sneaking zeroes restitution; otherwise a downward collision bounces
            // with the higher of the bounciness attribute and the block restitution,
            // while a ceiling collision restitutes with the bounciness attribute.
            if (suppressingBounce) {
                return 0.0D;
            }

            double gravity = living ? effectiveGravity(player) : boatGravity(player);
            double bounciness = player.compensatedEntities.getEntityInControl().bounciness;
            double restitution = bounciness;
            if (below) {
                // #suppresses_bounce (vanilla: honey block) and the impact-speed
                // gate both force restitution to zero.
                if (suppressesBounceAtGravity(player.getClientVersion(), deltaY, gravity)
                        || BlockIds.is(onBlock, BlockIds.HONEY_BLOCK)) {
                    restitution = 0.0D;
                } else {
                    restitution = Math.max(restitution, blockBounciness(onBlock, living));
                }
            }
            if (restitution <= 0.0D) {
                return 0.0D;
            }
            return living
                    ? restitutedBounceY(player, deltaY, clippedY, gravity, restitution)
                    : restitutedBounceY(deltaY, clippedY, gravity, BOAT_AIR_DRAG, restitution);
        }

        if (suppressingBounce) {
            return 0.0D;
        }

        if (deltaY < 0.0D) {
            // SlimeBlock#bounceUp, BedBlock#bounceUp: LivingEntity 1.0, any other entity 0.8.
            double factor = living ? 1.0D : 0.8D;
            if (BlockIds.is(onBlock, BlockIds.SLIME_BLOCK)) {
                return -deltaY * factor;
            }

            if (ClientBlockProperties.isBed(onBlock)) {
                return -deltaY * 0.66F * factor;
            }
        }

        if (BlockIds.is(onBlock, BlockIds.SLIME_BLOCK) || ClientBlockProperties.isBed(onBlock)) {
            return deltaY;
        }

        return 0.0D;
    }
}
