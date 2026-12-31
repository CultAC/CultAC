package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.cultac.checks.impl.prediction.ClientHorizontalCollision;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.ReportedKeyInput;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.events.packets.PacketWorldBorder;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBoxPool;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.VoxelShapeCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.data.PistonPushes;
import ac.cult.cultac.utils.data.ShulkerBoxShoveResult;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.latency.CompensatedBlockEntities;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.jetbrains.annotations.Nullable;

public class CollisionModifier implements UncertaintyHandler {
    /** The reason of the step that zeroes a clipped movement Entity#move's setPos guard keeps from moving. */
    public static final String SET_POS_GUARD = "Entity#move setPos guard";

    // Fixed global iteration orders, preserving the existing candidate order without per-probe lists.
    private static final Collisions.Axis[][] PROBE_ORDERS = {
        {Collisions.Axis.Y, Collisions.Axis.X, Collisions.Axis.Z},
        {Collisions.Axis.Y, Collisions.Axis.Z, Collisions.Axis.X},
        {Collisions.Axis.X, Collisions.Axis.Z, Collisions.Axis.Y},
        {Collisions.Axis.Z, Collisions.Axis.X, Collisions.Axis.Y}
    };
    // The player pose boxes by height (Entity#getDimensions): swimming, gliding and spinning share the lowest.
    private static final Pose[] CEILING_POSES = {Pose.SWIMMING, Pose.CROUCHING, Pose.STANDING};
    private static final int ALL_CEILING_POSES = (1 << CEILING_POSES.length) - 1;
    private static final int SWIMMING_CEILING_POSE = 1;
    private static final ProbeDimensions DEFAULT_PROBE_DIMENSIONS =
            new ProbeDimensions(0.6F, 0.6F, 1.8F, SimpleCollisionBox.AxisEpsilon.JAVA);

    // Probe scratch: one instance probes on one thread at a time, and none of these escapes a probe.
    private final List<SimpleCollisionBox> probeCollisions = new ArrayList<>();
    private final List<SimpleCollisionBox> probeUnknown = new ArrayList<>();
    private final SimpleCollisionBox probeBox = new SimpleCollisionBox();
    private final SimpleCollisionBox probeEntityBox = new SimpleCollisionBox();
    private final SimpleCollisionBox probeBlockQuery = new SimpleCollisionBox();
    private final SimpleCollisionBox probeEntityScratch = new SimpleCollisionBox();
    private final SimpleCollisionBox probeEntityRegion = new SimpleCollisionBox();
    private final SimpleCollisionBox probeGrabBox = new SimpleCollisionBox();
    private final SimpleCollisionBox probeStartBox = new SimpleCollisionBox();
    private final List<SimpleCollisionBox> probePistonBoxes = new ArrayList<>();
    private final List<SimpleCollisionBox> probeBesideBlocks = new ArrayList<>();
    private final SimpleCollisionBox probePoseBox = new SimpleCollisionBox();
    private final SimpleCollisionBox probePoseRegion = new SimpleCollisionBox();
    // The pose boxes, by bit in CEILING_POSES, whose ceiling faces the running probe records.
    private int probeCeilingPoses;
    private float probeCeilingScale;
    private final List<SimpleCollisionBox> probeCeilingColliders = new ArrayList<>();
    private final SimpleCollisionBox probeShortFallBox = new SimpleCollisionBox();
    private final List<SimpleCollisionBox> probeShortFallShapes = new ArrayList<>();
    private final AxisResult positiveResult = new AxisResult(0, false);
    private final AxisResult negativeResult = new AxisResult(0, false);
    // The Y step's two direction tests grow the same pose box against the same colliders.
    private boolean stepHeadroomKnown;
    private double stepHeadroom;
    // An axis step's tests and move depend only on its axis, position and movements within one probe.
    private final ResolvedSteps resolvedSteps = new ResolvedSteps();
    private final CollideAxisData.Reusable reusableResult = new CollideAxisData.Reusable();
    private boolean reuseNextResult;
    // Three-generation ring of probe results for Java ticks: each generation stays untouched while the previous tick's
    // committed prediction or an in-tick sibling prediction (e.g. withheld-position travel vs keyed travel) still reads
    // its CollideAxisData.
    public static final int RESULT_POOL_GENERATIONS = 3;
    private static final int RESULT_POOL_CAP = 64;
    @SuppressWarnings("unchecked")
    private final ArrayList<CollideAxisData.Reusable>[] resultPools = new ArrayList[RESULT_POOL_GENERATIONS];
    private ArrayList<CollideAxisData.Reusable> activeResultPool;
    private int activeResultPoolUsed;
    private static final int GATHER_MEMO_LIMIT = 256;
    /** Shapes#collide's distance below which any collider in the swept box stops the move. */
    private static final double SHAPES_COLLIDE_MIN_DISTANCE = 1.0E-7;
    /** The most a water current, 0.014, and a lava current, 0.007, add to an axis. */
    private static final double MAX_CURRENT = 0.014D + 0.007D;
    // The last block gather while the memo is open: its arguments' raw bits and its colliders, voxels in owned copies.
    private boolean gatherMemoOpen;
    private boolean gatherMemoValid;
    private final long[] gatherKey = new long[8];
    private boolean gatherWalks, gatherDescending, gatherFallingBlock;
    private final List<SimpleCollisionBox> gatherColliders = new ArrayList<>();
    private VoxelShapeCollisionBox[] gatherVoxels = new VoxelShapeCollisionBox[16];
    private final boolean javaTravelInput;

    public CollisionModifier() {
        this(true);
    }

    /** {@code javaTravelInput}: the setPos guard measures Java LivingEntity#travel's horizontal input. */
    public CollisionModifier(boolean javaTravelInput) {
        this.javaTravelInput = javaTravelInput;
    }

    @Override
    public MovementTrace handleMovementTrace(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastContext,
            MovementTrace trace,
            Vec3 end) {
        if (valid != null && valid.isTestingMaxStartingVelExtents(end)) {
            return trace;
        }

        // Entity#move records its attempted delta, after stuck scaling, for
        // checkInsideBlocks' axis order. Clipping can reverse the X/Z ordering.
        Vec3 stuckSpeed = trace.position().collisionStuckSpeedMultiplier(context);
        trace = trace.withPreCollisionMovement(
                stuckSpeed == null || stuckSpeed.x == 1.0D && stuckSpeed.y == 1.0D && stuckSpeed.z == 1.0D
                        ? trace.position()
                        : trace.position().multiply(stuckSpeed));
        List<CompensatedBlockEntities.ShulkerShove> shoves = shulkerBoxShovesAfterTravel(context);
        if (shoves == null || trace.shulkerBoxShove() != null) {
            MovementTrace collided = collide(result, context, trace, end);
            return end.equals(Vec3.ZERO)
                            && javaTravelInput
                            && keptInPlace(player, result, context, lastContext, collided)
                    ? collided.withPosition(collided.position().with(Vec3.ZERO, SET_POS_GUARD))
                    : collided;
        }
        List<Vec3> inputs = javaTravelInput ? travelInputs(player, context, result, lastContext) : null;
        if (inputs == null) {
            inputs = undecidedInputs(player, context, inputSource(result), trace, end, shoves);
            return leastOffset(player, result, context, trace, end, shoves, inputs);
        }
        // LivingEntity#travel adds one of these inputs; the shoves follow from where that travel ends.
        MovementTrace nearest = trace;
        double nearestDistance = Double.POSITIVE_INFINITY;
        for (Vec3 input : inputs) {
            Vec3 delta = trace.preCollisionMovement().add(input);
            Vec3 travel = travel(player, context, delta);
            MovementTrace shoved = shoveAfterTravel(player, context, trace, delta, travel, shoves);
            Vec3 moved = travelEnd(context, delta, travel).subtract(context.getStart());
            double distance = horizontalDistance(moved, shoved, end);
            if (distance < nearestDistance) {
                nearest = shoved;
                nearestDistance = distance;
            }
        }
        return collide(result, context, nearest, end);
    }

    /**
     * Whether Entity#move's setPos guard drops the short move of {@code collided} for the reported keys' input: walls
     * take that input whole, so the reported move shows none of it.
     */
    private static boolean keptInPlace(
            CultPlayer player,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastContext,
            MovementTrace collided) {
        Vec3 stuckSpeed = collided.position().collisionStuckSpeedMultiplier(context);
        Vec3 moved = stuckSpeed == null ? collided.position() : collided.position().multiply(stuckSpeed);
        if (collided.collisionBaseOffset().lengthSqr() > 1.0E-14
                || moved.lengthSqr() == 0.0D
                || moved.lengthSqr() > 1.0E-7D) return false;
        List<Vec3> inputs = ReportedKeyInput.unscaledTravelInputs(player, result, lastContext);
        if (inputs == null) return false;
        for (Vec3 input : inputs) {
            Vec3 delta = collided.preCollisionMovement().add(stuckSpeed == null ? input : input.multiply(stuckSpeed));
            if (travelEnd(context, delta, travel(player, context, delta)).equals(context.getStart())) return true;
        }
        return false;
    }

    /**
     * The collision of the travel of {@code inputs} that leaves the least offset within the input allowance, the
     * first of them on a tie.
     */
    private MovementTrace leastOffset(
            CultPlayer player,
            PredictionResult result,
            SimulationContext context,
            MovementTrace trace,
            Vec3 end,
            List<CompensatedBlockEntities.ShulkerShove> shoves,
            List<Vec3> inputs) {
        double radius = inputs.size() > 1 ? result.getHorizontalInputRadius() : 0.0D;
        MovementTrace least = null;
        double leastOffset = Double.POSITIVE_INFINITY;
        for (Vec3 input : inputs) {
            Vec3 delta = trace.preCollisionMovement().add(input);
            Vec3 travel = travel(player, context, delta);
            MovementTrace collided =
                    collide(result, context, shoveAfterTravel(player, context, trace, delta, travel, shoves), end);
            double offset = UncertaintyHelper.handleCircularInput(collided.position(), end, radius)
                    .distanceToSqr(end);
            if (offset < leastOffset) {
                least = collided;
                leastOffset = offset;
            }
        }
        return least;
    }

    /**
     * The inputs {@link ReportedKeyInput#travelInputs} gives, or no input for no keys held, which
     * Entity#getInputVector leaves at zero at any speed; null when the tick's state leaves the input undecided.
     */
    public static List<Vec3> travelInputs(
            CultPlayer player, SimulationContext context, PredictionResult result, PredictionResult lastResult) {
        List<Vec3> inputs = ReportedKeyInput.travelInputs(player, result, lastResult);
        if (inputs != null || context.getVehicle() != null) return inputs;
        ClientHorizontalCollision.Input input = ClientHorizontalCollision.input(result);
        KnownInput keys = input == null ? null : input.keys();
        return keys != null && keys.strafeImpulse() == 0.0F && keys.forwardImpulse() == 0.0F
                ? List.of(Vec3.ZERO)
                : null;
    }

    /**
     * Inputs within the input allowance for a travel whose input the tick's state leaves undecided: none, and the one
     * whose travel ends where the shoves it meets settle, when such a one is found.
     */
    private static List<Vec3> undecidedInputs(
            CultPlayer player,
            SimulationContext context,
            PredictionResult inputSource,
            MovementTrace trace,
            Vec3 end,
            List<CompensatedBlockEntities.ShulkerShove> shoves) {
        Vec3 movement = trace.preCollisionMovement();
        Vec3 aim = end;
        for (int pass = 0; pass < 3; pass++) {
            Vec3 input = horizontalInputTowards(movement, aim, inputSource);
            if (input == Vec3.ZERO) break;
            Vec3 delta = movement.add(input);
            Vec3 travel = travel(player, context, delta);
            Vec3 shove = shoveMovement(shoveAfterTravel(player, context, trace, delta, travel, shoves));
            Vec3 next = new Vec3(end.x - shove.x, end.y, end.z - shove.z);
            if (next.equals(aim)) return List.of(Vec3.ZERO, input);
            aim = next;
        }
        return List.of(Vec3.ZERO);
    }

    private static Vec3 shoveMovement(MovementTrace trace) {
        ShulkerBoxShoveResult shove = trace.shulkerBoxShove();
        return shove == null ? Vec3.ZERO : shove.movement();
    }

    /** The horizontal distance between {@code end} and the {@code travel} followed by {@code trace}'s shove. */
    private static double horizontalDistance(Vec3 travel, MovementTrace trace, Vec3 end) {
        Vec3 shove = shoveMovement(trace);
        return Math.hypot(travel.x + shove.x - end.x, travel.z + shove.z - end.z);
    }

    /**
     * Entity#collide's clip of {@code delta}, input included, from the packet's start, which Entity#onGround as the
     * travel starts lets step up.
     */
    private static Vec3 travel(CultPlayer player, SimulationContext context, Vec3 delta) {
        return Collisions.collide(
                player,
                context.getFromActualPose(),
                delta.x,
                delta.y,
                delta.z,
                context.getLastOnGround().determineOptimistically());
    }

    /** Where Entity#move's setPos leaves the player after the {@code travel} of {@code delta}. */
    private static Vec3 travelEnd(SimulationContext context, Vec3 delta, Vec3 travel) {
        double travelLength = travel.lengthSqr();
        return travelLength > 1.0E-7D || delta.lengthSqr() - travelLength < 1.0E-7D
                ? context.getStart().add(travel)
                : context.getStart();
    }

    /**
     * {@code trace} moved by the shulker box block shoves after its {@code travel} of {@code delta}: the shoves start
     * from the travel's end and from the onGround its vertical collision below sets.
     */
    private static MovementTrace shoveAfterTravel(
            CultPlayer player,
            SimulationContext context,
            MovementTrace trace,
            Vec3 delta,
            Vec3 travel,
            List<CompensatedBlockEntities.ShulkerShove> shoves) {
        Vec3 stuckSpeed = context.getLastStuckSpeed();
        Vec3 end = travelEnd(context, delta, travel);
        boolean onGround = delta.y < 0.0D && delta.y != travel.y;
        // Player#tick ends with updatePlayerPose (26.3 :284), at the travel's end, before Level#tickBlockEntities.
        Pose pose = player.updatedPose(context.getWorldData().isSwimming(), end.x, end.y, end.z);
        ShulkerBoxShoveResult shove =
                player.compensatedWorld.shoveByShulkerBoxes(context, shoves, end, pose, onGround, true);
        if (shove == null) return trace;
        Vec3 movement = shove.movement();
        return new MovementTrace(
                trace.position(),
                trace.positionOnlyDelta().add(movement),
                trace.collisionBaseOffset()
                        .add(movement.multiply(1.0D / stuckSpeed.x, 1.0D / stuckSpeed.y, 1.0D / stuckSpeed.z)),
                trace.preCollisionVelocity(),
                trace.preCollisionMovement(),
                shove);
    }

    private MovementTrace collide(PredictionResult result, SimulationContext context, MovementTrace trace, Vec3 end) {
        Vec3 collisionBaseOffset = trace.collisionBaseOffset();
        if (collisionBaseOffset.lengthSqr() <= 1.0E-14) {
            return trace.withPosition(transformWithCollisions(
                    context, result.getCollideAxisData(), trace.position(), end, inputSource(result)));
        }

        // Piston/shulker shoves are separate position-only Entity#move calls.
        // Collision clipping applies to the player's movement vector, then the
        // already-proven external base displacement is re-applied once.
        Vec3 movementOnlyTarget = withoutPositionRounding(end.subtract(collisionBaseOffset), context.getEnd());
        PredVector clippedMovement = transformWithCollisions(
                context, result.getCollideAxisData(), trace.position(), movementOnlyTarget, inputSource(result));
        return trace.withPosition(clippedMovement.add(collisionBaseOffset, "external movement collision base"));
    }

    @Override
    public PredVector handleUncertainty(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastContext,
            PredVector start,
            Vec3 end) {
        if (valid != null && valid.isTestingMaxStartingVelExtents(end)) return start;

        return transformWithCollisions(context, result.getCollideAxisData(), start, end, inputSource(result));
    }

    /**
     * Zeroes each axis of {@code movement} smaller than one ulp of the reported position there: Entity#setPos adds the
     * shove to the travel's end, and that rounding is all a stationary travel leaves after the shove is subtracted.
     */
    private static Vec3 withoutPositionRounding(Vec3 movement, Vec3 position) {
        if (position == null) return movement;
        boolean x = Math.abs(movement.x) < Math.ulp(position.x);
        boolean y = Math.abs(movement.y) < Math.ulp(position.y);
        boolean z = Math.abs(movement.z) < Math.ulp(position.z);
        return x || y || z ? new Vec3(x ? 0.0D : movement.x, y ? 0.0D : movement.y, z ? 0.0D : movement.z) : movement;
    }

    private PredictionResult inputSource(PredictionResult result) {
        return javaTravelInput ? result : null;
    }

    /**
     * Clips {@code start} like Entity#collide, then applies Entity#move's setPos guard. The guard sees the
     * horizontal input that {@code inputSource}'s circular input allowance adds towards {@code end}; a null
     * {@code inputSource} means no input.
     */
    public static PredVector transformWithCollisions(
            SimulationContext context,
            CollideAxisData collide,
            PredVector start,
            Vec3 end,
            PredictionResult inputSource) {
        if (collide instanceof EntityWorldCollisions entityWorlds) {
            // The client holds each entity at one position, so one world clips the whole move.
            PredVector nearest = null;
            double nearestDistance = Double.POSITIVE_INFINITY;
            for (CollideAxisData world : entityWorlds.worlds()) {
                PredVector moved = transformWithCollisions(context, world, start, end, inputSource);
                double distance = moved.distanceToSqr(end);
                if (nearest == null || distance < nearestDistance) {
                    nearest = moved;
                    nearestDistance = distance;
                }
            }
            return nearest;
        }
        PredVector attempted = start;
        if (!isJavaVehicleMove(context)) {
            start = clampWithinCollisions(collide, start, end);
        } else if (collide.getUnknown().isEmpty()) {
            start = clipExactly(collide, start);
        } else {
            start = clipWithinBlocks(collide, start, end);
        }
        Vec3 stuckSpeed = attempted.collisionStuckSpeedMultiplier(context);
        if (applyEntityMovePositionCommitGuard(attempted, start, stuckSpeed) == start) return start;
        // LivingEntity#travel adds moveRelative's input before Entity#move; the guard measures the full delta.
        Vec3 input = horizontalInputTowards(start, end, inputSource);
        if (input != Vec3.ZERO
                && applyEntityMovePositionCommitGuard(attempted.add(input), start.add(input), stuckSpeed)
                        != Vec3.ZERO) {
            return start;
        }
        return start.with(Vec3.ZERO, SET_POS_GUARD);
    }

    /** Whether {@code context} moves a vehicle a Java client controls, which Entity#collide clips axis by axis. */
    public static boolean isJavaVehicleMove(SimulationContext context) {
        return context.getVehicle() != null && context.getBedrockInput() == null;
    }

    private static Vec3 horizontalInputTowards(Vec3 movement, Vec3 end, PredictionResult inputSource) {
        if (inputSource == null || inputSource.getSimulationContext() == null) return Vec3.ZERO;
        double dx = end.x - movement.x;
        double dz = end.z - movement.z;
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (!Double.isFinite(distance) || distance < 1.0E-5F) return Vec3.ZERO;
        double radius = inputSource.getHorizontalInputRadius();
        if (!(radius > 0.0D)) return Vec3.ZERO;
        double scale = Math.min(radius, distance) / distance;
        return new Vec3(dx * scale, 0.0D, dz * scale);
    }

    private static Vec3 applyEntityMovePositionCommitGuard(
            Vec3 attemptedMovement, Vec3 clippedMovement, Vec3 stuckSpeed) {
        double mx = stuckSpeed == null ? 1.0D : stuckSpeed.x;
        double my = stuckSpeed == null ? 1.0D : stuckSpeed.y;
        double mz = stuckSpeed == null ? 1.0D : stuckSpeed.z;
        double ax = attemptedMovement.x * mx, ay = attemptedMovement.y * my, az = attemptedMovement.z * mz;
        double cx = clippedMovement.x * mx, cy = clippedMovement.y * my, cz = clippedMovement.z * mz;
        double clippedLengthSqr = cx * cx + cy * cy + cz * cz;
        if (clippedLengthSqr <= 1.0E-7D && ax * ax + ay * ay + az * az - clippedLengthSqr >= 1.0E-7D) {
            return Vec3.ZERO;
        }

        return clippedMovement;
    }

    private static PredVector clampWithinCollisions(CollideAxisData collide, PredVector start, Vec3 end) {
        // Collisions mean that movement from the start of the collision to the max extent is possible
        if (isValidCollision(collide.getX(), start.x, end.x)) {
            double clamped = CultMath.clamp(end.x, start.x, collide.getX().getResult());
            start = start.withXYZOrSelf(clamped, start.y, start.z, "collide x");
        }

        if (isValidCollision(collide.getZ(), start.z, end.z)) {
            double clamped = CultMath.clamp(end.z, start.z, collide.getZ().getResult());
            start = start.withXYZOrSelf(start.x, start.y, clamped, "collide z");
        }

        if (collide.getYNeg() != null
                && collide.getYNeg().isLikelyCollide()
                && start.y < 0
                && start.y < collide.getYNeg().getResult()
                // VoxelShape#collideX keeps a floor up to 1e-7 above the feet, so a fall can clip slightly upward.
                && end.y <= Math.max(SimpleCollisionBox.COLLISION_EPSILON, collide.getYNeg().getResult())) {
            // Entity#collide moves along Y first, so a fall that meets a face in every probe stops on one of them.
            double face = collide.getFloorFace();
            double farthest = Double.isNaN(face) ? start.y : Math.max(start.y, Math.min(0.0D, face));
            double clamped = CultMath.clamp(end.y, farthest, collide.getYNeg().getResult());
            start = start.withY(clamped, "collide -y");
        }

        if (collide.getYPos() != null
                && collide.getYPos().isLikelyCollide()
                && start.y > 0
                && start.y > collide.getYPos().getResult()
                // Mirrored: a ceiling up to 1e-7 below the head can clip a rise slightly downward. The probe raises its
                // box to the ceiling, so its own result shows none of that overlap; the pose boxes' faces do.
                && end.y >= Math.min(-SimpleCollisionBox.COLLISION_EPSILON, collide.getYPos().getResult())) {
            if (collide.hasCeilingFaces()) {
                // Entity#collide moves along Y first: a rise ends at the ceiling face of the client's pose box.
                double clipped = collide.closestCeilingEnd(start.y, end.y);
                if (clipped != start.y) start = start.withY(clipped, "collide +y");
            } else if (end.y < start.y) {
                double clamped = CultMath.clamp(end.y, start.y, collide.getYPos().getResult());
                start = start.withY(clamped, "collide +y");
            }
        }
        return start;
    }

    /** Entity#collide: the move along each axis stops at the first shape in its way. */
    private static PredVector clipExactly(CollideAxisData collide, PredVector movement) {
        movement = movement.withXYZOrSelf(movement.x, clipY(collide, movement.y), movement.z, "collide y");
        movement = movement.withXYZOrSelf(clip(collide.getX(), movement.x), movement.y, movement.z, "collide x");
        return movement.withXYZOrSelf(movement.x, movement.y, clip(collide.getZ(), movement.z), "collide z");
    }

    /**
     * {@link #clipExactly} against the blocks, where {@code collide} leaves out entity shapes Entity#collide may also
     * meet: those only stop an axis sooner, so each axis ends between its start and where the blocks stop it.
     */
    private static PredVector clipWithinBlocks(CollideAxisData collide, PredVector movement, Vec3 end) {
        PredVector blocks = clipExactly(collide, movement);
        return blocks.withXYZOrSelf(
                towardsStart(end.x, blocks.x),
                towardsStart(end.y, blocks.y),
                towardsStart(end.z, blocks.z),
                "collide unknown entities");
    }

    private static double towardsStart(double end, double limit) {
        return CultMath.clamp(end, Math.min(0.0D, limit), Math.max(0.0D, limit));
    }

    private static double clipY(CollideAxisData collide, double movement) {
        CollideAxisData.CollideResult floor = collide.getYNeg();
        if (movement < 0.0D && floor != null && floor.isLikelyCollide() && movement < floor.getResult()) {
            return floor.getResult();
        }
        CollideAxisData.CollideResult ceiling = collide.getYPos();
        if (movement > 0.0D && ceiling != null && ceiling.isLikelyCollide() && movement > ceiling.getResult()) {
            return ceiling.getResult();
        }
        return movement;
    }

    /** {@code movement} along one horizontal axis, stopped at the shape {@code data} found on its side. */
    private static double clip(CollideAxisData.CollideResult data, double movement) {
        if (!data.isLikelyCollide() || Math.signum(movement) != data.getSide()) return movement;
        return Math.abs(movement) < Math.abs(data.getResult()) ? movement : data.getResult();
    }

    private static boolean isValidCollision(CollideAxisData.CollideResult data, double start, double end) {
        if (!data.isLikelyCollide()) return false;
        // The player wouldn't hit the collision yet with their regular velocity
        if (Math.abs(start) < Math.abs(data.getResult())) return false;
        // The signs are correct for a collision to occur in this direction
        // TODO: Differentiate between positive and negative collisions
        return true;
    }

    // Let's rely on the player onGround
    // When moving in a direction, try to expand the bounding box by the movement amount by running collisions
    // This expansion is done before EACH time we run an axis collision
    // If we can expand in that direction, then do so.
    // We then take this expanded bounding box then run collisions again and note the minimum collision amount
    // - To test collisions in the next direction, we take the minimum extent of the bounding box and move it.
    //
    // We should probe collisions in all directions that we care about, really.
    // - When the player isn't moving in a direction, we should probe collision epsilon in both pos and negative
    // - When the player could technically move in both pos and negative Y, probe both! (for stepping)
    public CollideAxisData probeCollisions(
            CultPlayer player,
            SimulationContext context,
            double minY,
            Vec3 target,
            Vec3 playerPos,
            SimpleCollisionBox attemptedMovementExtents) {
        return probeCollisions(
                player,
                context,
                minY,
                target,
                playerPos,
                attemptedMovementExtents,
                DEFAULT_PROBE_DIMENSIONS);
    }

    public CollideAxisData probeCollisions(
            CultPlayer player,
            SimulationContext context,
            double minY,
            Vec3 target,
            Vec3 playerPos,
            SimpleCollisionBox attemptedMovementExtents,
            ProbeDimensions dimensions) {
        return probeCollisions(
                player,
                context,
                minY,
                target,
                playerPos,
                attemptedMovementExtents,
                dimensions,
                JavaCollisionState.current(player));
    }

    public CollideAxisData probeCollisions(
            CultPlayer player,
            SimulationContext context,
            double minY,
            Vec3 target,
            Vec3 playerPos,
            SimpleCollisionBox attemptedMovementExtents,
            ProbeDimensions dimensions,
            JavaCollisionState actor) {
        return probeCollisions(
                player, context, minY, target, playerPos, attemptedMovementExtents, dimensions, actor, false, 0.0D);
    }

    public CollideAxisData probeCollisions(
            CultPlayer player,
            SimulationContext context,
            double minY,
            Vec3 target,
            Vec3 playerPos,
            SimpleCollisionBox attemptedMovementExtents,
            ProbeDimensions dimensions,
            JavaCollisionState actor,
            boolean followCandidateVerticalMovement,
            double horizontalInputReach) {
        return probeCollisions(
                player,
                context,
                minY,
                target,
                playerPos,
                attemptedMovementExtents,
                dimensions,
                actor,
                followCandidateVerticalMovement,
                horizontalInputReach,
                null);
    }

    /**
     * Probes the collisions around the attempted movement. {@code horizontalInputReach} is how far input the
     * attempted extents leave out can carry the movement on X and Z; {@code candidate} is the input-free movement
     * the extents hold, null when unknown.
     */
    public CollideAxisData probeCollisions(
            CultPlayer player,
            SimulationContext context,
            double minY,
            Vec3 target,
            Vec3 playerPos,
            SimpleCollisionBox attemptedMovementExtents,
            ProbeDimensions dimensions,
            JavaCollisionState actor,
            boolean followCandidateVerticalMovement,
            double horizontalInputReach,
            PredVector candidate) {
        boolean reuse = reuseNextResult;
        reuseNextResult = false;
        CollisionBoxPool pool = CollisionBoxPool.current();
        int mark = pool.mark();
        try {
            return probeCollisions(
                    player,
                    context,
                    minY,
                    target,
                    playerPos,
                    attemptedMovementExtents,
                    dimensions,
                    actor,
                    followCandidateVerticalMovement,
                    horizontalInputReach,
                    candidate,
                    pool,
                    reuse);
        } finally {
            probeCollisions.clear();
            pool.release(mark);
        }
    }

    /** The shulker box block shoves a client from 26.3 applies after this travel: PistonPushes's, when set. */
    private static List<CompensatedBlockEntities.ShulkerShove> shulkerBoxShovesAfterTravel(SimulationContext context) {
        WorldData worldData = context.getWorldData();
        PistonPushes pushes = worldData == null ? null : worldData.getPistonPushes();
        return pushes == null ? null : pushes.getShulkerBoxShovesAfterTravel();
    }

    /**
     * The shulker box shove a client before 26.3 applies between its reported position and this travel: PistonPushes's,
     * when set and moving the player.
     */
    private static Vec3 shoveBeforeTravel(SimulationContext context) {
        WorldData worldData = context.getWorldData();
        PistonPushes pushes = worldData == null ? null : worldData.getPistonPushes();
        ShulkerBoxShoveResult shove = pushes == null ? null : pushes.getShulkerBoxShoveResult();
        if (shove != null) return shove.movement().lengthSqr() == 0.0D ? null : shove.movement();
        Vec3 stuckSpeed = context.getLastStuckSpeed();
        return pushes == null
                        || present(pushes.getShulkerPush())
                        || stuckSpeed.x != 1.0D
                        || stuckSpeed.y != 1.0D
                        || stuckSpeed.z != 1.0D
                ? null
                : context.getPistonShoveBeforeTravel();
    }

    /**
     * Makes the next probe write its plain block result into this modifier's scratch, which the probe after it
     * overwrites; the caller reads that result before probing again and keeps no reference to it.
     */
    public void reuseNextResult(boolean reuse) {
        reuseNextResult = reuse;
    }

    /** True while a tick-scoped result pool is open on this probe. */
    public boolean hasOpenResultPool() {
        return activeResultPool != null;
    }

    /**
     * Opens generation {@code generation} ({@code 0 <= generation < RESULT_POOL_GENERATIONS}) for probes in the current
     * prediction, resetting its cursor. Callers must pass a generation not referenced by any live prediction and close
     * it via {@link #closeResultPool()}.
     */
    public void openResultPool(int generation) {
        ArrayList<CollideAxisData.Reusable> pool = resultPools[generation];
        if (pool == null) resultPools[generation] = pool = new ArrayList<>();
        activeResultPool = pool;
        activeResultPoolUsed = 0;
    }

    public void closeResultPool() {
        activeResultPool = null;
        activeResultPoolUsed = 0;
    }

    CollideAxisData.Reusable nextPooledResult() {
        if (activeResultPool == null || activeResultPoolUsed >= RESULT_POOL_CAP) return null;
        int slot = activeResultPoolUsed++;
        if (slot < activeResultPool.size()) return activeResultPool.get(slot);
        CollideAxisData.Reusable created = new CollideAxisData.Reusable();
        activeResultPool.add(created);
        return created;
    }

    /**
     * With {@code enabled}, serves a probe whose block gather has the same raw arguments as the last one from that
     * gather's colliders until {@link #closeGatherMemo}. A hit is exact only while the gather's other inputs (world,
     * border, the player's last position, sneaking and held items) stay fixed, as they do within one Java prediction
     * whose border diameter reads no clock.
     */
    public void openGatherMemo(boolean enabled) {
        closeGatherMemo();
        gatherMemoOpen = enabled;
    }

    public void closeGatherMemo() {
        gatherMemoOpen = false;
        gatherMemoValid = false;
        gatherColliders.clear();
    }

    /**
     * {@link Collisions#getCollisionBoxes} into {@code collisions}. No reader of a probe's colliders changes one, so a hit
     * hands out the memo's own.
     */
    private void gatherBlocks(
            CultPlayer player,
            SimpleCollisionBox query,
            List<SimpleCollisionBox> collisions,
            double entityBottom,
            JavaCollisionState actor,
            CollisionBoxPool pool) {
        if (!gatherMemoOpen || actor == null) {
            Collisions.getCollisionBoxes(player, query, collisions, false, entityBottom, actor, pool);
            return;
        }
        PacketWorldBorder border = player.checkManager.getWorldBorder();
        if (!border.hasClockIndependentDiameterNow()) {
            gatherMemoValid = false;
            Collisions.getCollisionBoxes(player, query, collisions, false, entityBottom, actor, pool);
            return;
        }
        long minX = Double.doubleToRawLongBits(query.minX);
        long minY = Double.doubleToRawLongBits(query.minY);
        long minZ = Double.doubleToRawLongBits(query.minZ);
        long maxX = Double.doubleToRawLongBits(query.maxX);
        long maxY = Double.doubleToRawLongBits(query.maxY);
        long maxZ = Double.doubleToRawLongBits(query.maxZ);
        long bottom = Double.doubleToRawLongBits(entityBottom);
        long fall = Double.doubleToRawLongBits(actor.fallDistance());
        long[] key = gatherKey;
        if (gatherMemoValid
                && key[0] == minX
                && key[1] == minY
                && key[2] == minZ
                && key[3] == maxX
                && key[4] == maxY
                && key[5] == maxZ
                && key[6] == bottom
                && key[7] == fall
                && gatherWalks == actor.walksOnPowderSnow()
                && gatherDescending == actor.descending()
                && gatherFallingBlock == actor.fallingBlock()) {
            for (int i = 0, size = gatherColliders.size(); i < size; i++) collisions.add(gatherColliders.get(i));
            return;
        }
        gatherMemoValid = false;
        gatherColliders.clear();
        int clockReads = border.clockDependentReads();
        Collisions.getCollisionBoxes(player, query, collisions, false, entityBottom, actor, pool);
        if (collisions.size() > GATHER_MEMO_LIMIT || border.clockDependentReads() != clockReads) return;
        // Pooled voxels die with the probe's mark, so the memo holds copies; other colliders are the gather's own.
        int voxels = 0;
        for (int i = 0, size = collisions.size(); i < size; i++) {
            SimpleCollisionBox collider = collisions.get(i);
            if (collider instanceof VoxelShapeCollisionBox voxel) {
                if (voxels == gatherVoxels.length) gatherVoxels = Arrays.copyOf(gatherVoxels, voxels * 2);
                VoxelShapeCollisionBox copy = gatherVoxels[voxels];
                if (copy == null) gatherVoxels[voxels] = copy = voxel.copy();
                collider = copy.copyFrom(voxel);
                voxels++;
            }
            gatherColliders.add(collider);
        }
        key[0] = minX;
        key[1] = minY;
        key[2] = minZ;
        key[3] = maxX;
        key[4] = maxY;
        key[5] = maxZ;
        key[6] = bottom;
        key[7] = fall;
        gatherWalks = actor.walksOnPowderSnow();
        gatherDescending = actor.descending();
        gatherFallingBlock = actor.fallingBlock();
        gatherMemoValid = true;
    }

    /**
     * Native colliders come from {@code pool}; none of them outlives this call. With {@code reuse}, a plain block result
     * is {@link #reusableResult}.
     */
    private CollideAxisData probeCollisions(
            CultPlayer player,
            SimulationContext context,
            double minY,
            Vec3 target,
            Vec3 playerPos,
            SimpleCollisionBox attemptedMovementExtents,
            ProbeDimensions dimensions,
            JavaCollisionState actor,
            boolean followCandidateVerticalMovement,
            double horizontalInputReach,
            PredVector candidate,
            CollisionBoxPool pool,
            boolean reuse) {
        double rise = getAttemptedAxisMovement(
                Collisions.Axis.Y, target.y, attemptedMovementExtents, context.getLastStuckSpeed(), true);
        probeCeilingPoses = rise > axisEpsilon(dimensions.epsilon(), Collisions.Axis.Y)
                ? ceilingPoses(player, context, dimensions, playerPos)
                : 0;
        // Start with player bounding box
        SimpleCollisionBox grabBoxesBB = context.getFromMaximumExtent(probeGrabBox);

        Vec3 stuckSpeed = context.getLastStuckSpeed();

        Vec3 shove = shoveBeforeTravel(context);
        Vec3 clientShove = shove == null ? null : shove.multiply(stuckSpeed.x, stuckSpeed.y, stuckSpeed.z);
        if (shove != null) {
            // The travel's Entity#move starts where the shove left the player.
            playerPos = playerPos.add(clientShove);
            grabBoxesBB.offset(clientShove);
            target = target.subtract(shove);
            minY -= shove.y;
            if (attemptedMovementExtents != null)
                attemptedMovementExtents = attemptedMovementExtents.copy().offset(-shove.x, -shove.y, -shove.z);
        }

        double candidateY = target.y * stuckSpeed.y;
        Vec3 beforeCollision = target;
        target = context.getPacketMovement();
        if (clientShove != null) target = target.subtract(clientShove);
        minY *= stuckSpeed.y;

        if (attemptedMovementExtents != null) {
            expandToAttemptedMovement(grabBoxesBB, attemptedMovementExtents, stuckSpeed);
            // Entity#collide gathers entities along the attempted movement, which a step does not raise.
            probeEntityRegion.set(grabBoxesBB);
            expandToPacketMovement(grabBoxesBB, target);
        } else {
            grabBoxesBB.expandToCoordinate(target.x, 0, target.z);
            if (minY < 0 || target.y < 0) grabBoxesBB.minY += Math.min(target.y, minY / stuckSpeed.y);
            if (target.y > 0) grabBoxesBB.maxY += target.y;
        }
        grabBoxesBB.expand(maxEpsilon(dimensions.epsilon()));
        // Entity#collide gathers block shapes through expandTowards(movement), and that movement carries the input.
        SimpleCollisionBox blockQuery = horizontalInputReach > 0.0D
                ? probeBlockQuery
                        .set(grabBoxesBB)
                        .expand(horizontalInputReach * stuckSpeed.x, 0.0D, horizontalInputReach * stuckSpeed.z)
                : grabBoxesBB;

        List<SimpleCollisionBox> collisions = probeCollisions;
        collisions.clear();
        gatherBlocks(player, blockQuery, collisions, playerPos.y, actor, pool);

        List<SimpleCollisionBox> found = probeUnknown;
        found.clear();
        UnknownCollisionProvider.addMovementUnknownCollisions(
                player, context, playerPos, grabBoxesBB, found, probeEntityBox, probeEntityScratch);

        // slight optimization
        if (!found.isEmpty()) found.removeIf(unknownBox -> !unknownBox.isIntersected(grabBoxesBB));

        if (!found.isEmpty()) {
            SimpleCollisionBox region = attemptedMovementExtents == null
                    ? probeEntityRegion.set(blockQuery)
                    : probeEntityRegion.expand(maxEpsilon(dimensions.epsilon()));
            if (attemptedMovementExtents != null && horizontalInputReach > 0.0D) {
                region.expand(horizontalInputReach * stuckSpeed.x, 0.0D, horizontalInputReach * stuckSpeed.z);
            }
            EntityPositionWorlds.withStepEntities(player, region);
            List<List<SimpleCollisionBox>> worlds = EntityPositionWorlds.of(player, context, playerPos, region);
            if (worlds == null && isJavaVehicleMove(context)) {
                CollideAxisData blocks = probeAxes(
                        context,
                        minY,
                        candidateY,
                        target,
                        beforeCollision,
                        playerPos,
                        attemptedMovementExtents,
                        dimensions,
                        followCandidateVerticalMovement,
                        collisions,
                        nextPooledResult());
                blocks.setUnknown(List.copyOf(found));
                return blocks;
            }
            if (worlds == null
                    && shove == null
                    && context.getVehicle() == null
                    && !player.isBedrockMovement()
                    && (!pushedBeforeTravel(player, context) || pistonsFollowTravel(player, context))) {
                CollideAxisData beside = collideBesideMovingPistons(
                        player,
                        context,
                        found,
                        grabBoxesBB,
                        minY,
                        candidateY,
                        target,
                        beforeCollision,
                        playerPos,
                        attemptedMovementExtents,
                        dimensions,
                        followCandidateVerticalMovement,
                        horizontalInputReach,
                        collisions,
                        actor,
                        pool);
                if (beside != null) return beside;
            }
            if (worlds == null
                    && !player.isBedrockMovement()
                    && !context.getLastOnGround().determineOptimistically()
                    && (!pushedBeforeTravel(player, context)
                            || knownSidewaysPass(player, context, shove, grabBoxesBB, found))) {
                // Entity#collide moves an airborne player along Y first, against shapes over its starting footprint.
                // A computed sideways piston pass has already moved that footprint before the travel.
                SimpleCollisionBox start = context.getFromMaximumExtent(probeStartBox);
                if (clientShove != null) start.offset(clientShove);
                if (!overlapsFootprint(found, start)) {
                    CollideAxisData blocks = probeAxes(
                            context,
                            minY,
                            candidateY,
                            target,
                            beforeCollision,
                            playerPos,
                            attemptedMovementExtents,
                            dimensions,
                            followCandidateVerticalMovement,
                            collisions,
                            null);
                    return new CollideAxisData(
                            new CollideAxisData.CollideResult(true, 0),
                            blocks.getYPos(),
                            blocks.getYNeg(),
                            new CollideAxisData.CollideResult(true, 0),
                            List.copyOf(found));
                }
            }
            if (worlds == null) {
                return new CollideAxisData(
                        new CollideAxisData.CollideResult(true, 0),
                        new CollideAxisData.CollideResult(true, 0),
                        new CollideAxisData.CollideResult(true, 0),
                        new CollideAxisData.CollideResult(true, 0),
                        List.copyOf(found));
            }
            if (!EntityPositionWorlds.noEntities(worlds)) {
                // Entity#collide stops the move against the blocks and each entity's box at once.
                int blocks = collisions.size();
                List<CollideAxisData> results = new ArrayList<>(worlds.size());
                for (int w = 0; w < worlds.size(); w++) {
                    collisions.addAll(worlds.get(w));
                    results.add(probeAxes(
                            context,
                            minY,
                            candidateY,
                            target,
                            beforeCollision,
                            playerPos,
                            attemptedMovementExtents,
                            dimensions,
                            followCandidateVerticalMovement,
                            collisions,
                            nextPooledResult()));
                    collisions.subList(blocks, collisions.size()).clear();
                }
                return EntityWorldCollisions.of(results, worlds);
            }
        }
        CollideAxisData blocks = probeAxes(
                context,
                minY,
                candidateY,
                target,
                beforeCollision,
                playerPos,
                attemptedMovementExtents,
                dimensions,
                followCandidateVerticalMovement,
                collisions,
                reuse ? reusableResult : nextPooledResult());
        if (shapesCollideStopsFall(player, context, playerPos, candidate, stuckSpeed, dimensions, actor)) {
            blocks.combineYNeg(true, 0.0D);
        }
        return blocks;
    }

    /**
     * Shapes#collide returns 0 for a distance under 1.0E-7 once Entity#collide's swept box holds a shape, and
     * Entity#move sets verticalCollisionBelow from it. Entity#collide sweeps the box along the one movement it
     * collides, {@code candidate} plus the fluid current Entity#baseTick added, which FluidPush leaves out of it, and
     * the travel input the keys give, so only a shape that box intersects stops it.
     * Without known keys only the start box swept along Y counts: every such movement's swept box contains it.
     */
    private boolean shapesCollideStopsFall(
            CultPlayer player,
            SimulationContext context,
            Vec3 playerPos,
            PredVector candidate,
            Vec3 stuckSpeed,
            ProbeDimensions dimensions,
            JavaCollisionState actor) {
        if (candidate == null || !(Math.abs(candidate.y) <= MAX_CURRENT + SHAPES_COLLIDE_MIN_DISTANCE)) return false;
        if (context.getVehicle() != null || player.isBedrockMovement()) return false;
        Vec3 current = travelledCurrent(player, context, candidate);
        double y = (candidate.y + current.y) * stuckSpeed.y;
        if (!(y < 0.0D) || y <= -SHAPES_COLLIDE_MIN_DISTANCE) return false;
        List<Vec3> inputs = ReportedKeyInput.liquidTravelInputs(player, context, candidate);
        if (inputs == null || inputs.isEmpty()) {
            return sweptBoxHoldsShape(player, context, playerPos, 0.0D, y, 0.0D, dimensions, actor);
        }
        for (int i = 0, size = inputs.size(); i < size; i++) {
            Vec3 input = inputs.get(i);
            double x = (candidate.x + current.x + input.x) * stuckSpeed.x;
            double z = (candidate.z + current.z + input.z) * stuckSpeed.z;
            if (sweptBoxHoldsShape(player, context, playerPos, x, y, z, dimensions, actor)) return true;
        }
        return false;
    }

    /** The fluid current LivingEntity#aiStep's movement threshold leaves in the delta of {@code candidate}'s travel. */
    private static Vec3 travelledCurrent(CultPlayer player, SimulationContext context, PredVector candidate) {
        if (context.getWorldData().getInFlowingLiquid() == DesyncStatus.FALSE) return Vec3.ZERO;
        Vec3 carried = candidate.carriedStart();
        Vec3 current = FluidPush.resolvedCurrent(player, context, carried);
        if (current == null) return Vec3.ZERO;
        double x = carried.x + current.x;
        double z = carried.z + current.z;
        return x * x + z * z < 9.0E-6D ? new Vec3(0.0D, current.y, 0.0D) : current;
    }

    /** Entity#collide sweeps the box of the pose the client ticks in; the probe starts from the lowest one. */
    private boolean sweptBoxHoldsShape(
            CultPlayer player,
            SimulationContext context,
            Vec3 playerPos,
            double x,
            double y,
            double z,
            ProbeDimensions dimensions,
            JavaCollisionState actor) {
        SimpleCollisionBox swept = GetBoundingBox.getBoundingBoxFromPosAndSize(
                probeShortFallBox,
                playerPos.x,
                playerPos.y,
                playerPos.z,
                dimensions.width(),
                CultMath.clamp(
                        context.getPose().height * context.getScale(),
                        dimensions.initialHeight(),
                        dimensions.maxHeight()));
        swept.expandToCoordinate(x, y, z);
        probeShortFallShapes.clear();
        return Collisions.getCollisionBoxes(player, swept, probeShortFallShapes, true, playerPos.y, actor);
    }

    /** Fills {@code into} when given, a new result otherwise. */
    private CollideAxisData probeAxes(
            SimulationContext context,
            double minY,
            double candidateY,
            Vec3 target,
            Vec3 beforeCollision,
            Vec3 playerPos,
            SimpleCollisionBox attemptedMovementExtents,
            ProbeDimensions dimensions,
            boolean followCandidateVerticalMovement,
            List<SimpleCollisionBox> collisions,
            CollideAxisData.Reusable into) {
        Vec3 stuckSpeed = context.getLastStuckSpeed();
        List<SimpleCollisionBox> unknown = List.of();
        CollideAxisData result = into == null ? new CollideAxisData(null, null, null, null, unknown) : into.reset();

        // TODO: This is stupid, DO WE CARE ABOUT COLLISIONS WHEN UNKNOWN?
        List<SimpleCollisionBox> collisionsMinusUnknown;
        if (unknown.isEmpty()) {
            collisionsMinusUnknown = collisions;
        } else {
            collisionsMinusUnknown = new ArrayList<>(collisions);
            collisionsMinusUnknown.removeIf(box -> {
                for (SimpleCollisionBox e : unknown) {
                    if (e.isIntersected(box)) return true;
                }
                return false;
            });
        }

        boolean groundedOrder = context.getLastOnGround().determineOptimistically();
        boolean vehicle = isJavaVehicleMove(context);
        boolean javaFaces = dimensions.epsilon().equals(SimpleCollisionBox.AxisEpsilon.JAVA);
        // Entity#collide moves along Y, then along X and Z in Direction#axisStepOrder of the move before collision.
        int stepOrder = Math.abs(beforeCollision.x) < Math.abs(beforeCollision.z) ? 1 : 0;
        resolvedSteps.clear();
        long faceX = 0L, faceY = 0L, faceZ = 0L, faceReach = 0L;
        boolean facesRecorded = false;

        // Brute force the current-client axis order possibilities exposed by the server-observable movement envelope.
        for (int orderIndex = 0; orderIndex < PROBE_ORDERS.length; orderIndex++) {
            if (vehicle ? orderIndex != stepOrder : orderIndex >= 2 && !groundedOrder) continue;
            var order = PROBE_ORDERS[orderIndex];
            double iterX = playerPos.x, iterY = playerPos.y, iterZ = playerPos.z;
            for (Collisions.Axis axis : order) {
                double movement = getAxisOfVector(target, axis);
                double positiveMovement =
                        getAttemptedAxisMovement(axis, movement, attemptedMovementExtents, stuckSpeed, true);
                double negativeMovement =
                        getAttemptedAxisMovement(axis, movement, attemptedMovementExtents, stuckSpeed, false);
                double multiplier = 1 / getAxisOfVector(stuckSpeed, axis); // TODO: How do we stuck speed collision?

                // Keep the downward reach for landing/step discovery separate
                // from the position used for the following horizontal axes.
                if (axis == Collisions.Axis.Y) {
                    negativeMovement =
                            getAttemptedAxisMovement(axis, minY, attemptedMovementExtents, stuckSpeed, false);
                    movement = followCandidateVerticalMovement ? candidateY : minY;
                }
                AxisResult pos;
                AxisResult neg;
                double moved = 0;
                ResolvedStep step =
                        resolvedSteps.find(axis, iterX, iterY, iterZ, positiveMovement, negativeMovement, movement);
                if (step != null) {
                    pos = step.positive(positiveResult);
                    neg = step.negative(negativeResult);
                    movement = step.movement;
                    moved = step.moved;
                } else {
                    double requested = movement;
                    stepHeadroomKnown = false;
                    pos = testInAxisAndDirection(
                            context,
                            collisions,
                            unknown,
                            iterX,
                            iterY,
                            iterZ,
                            axis,
                            positiveMovement,
                            true,
                            dimensions,
                            positiveResult);
                    neg = testInAxisAndDirection(
                            context,
                            collisions,
                            unknown,
                            iterX,
                            iterY,
                            iterZ,
                            axis,
                            negativeMovement,
                            false,
                            dimensions,
                            negativeResult);

                    if (axis == Collisions.Axis.Y && followCandidateVerticalMovement && movement != 0.0D) {
                        AxisResult vertical = movement < 0 ? neg : pos;
                        if (vertical != null && vertical.isCollide()) {
                            movement = movement < 0
                                    ? Math.max(movement, vertical.getResult())
                                    : Math.min(movement, vertical.getResult());
                        }
                    }

                    // Entity#collideWithShapes advances by the resolved candidate
                    // before the next axis. Neither the envelope's minY nor an
                    // unvalidated packet Y proves the height of an X/Z contact.
                    if (movement != 0) {
                        moved = moveBoundingBoxForAxis(
                                context, collisionsMinusUnknown, axis, movement, iterX, iterY, iterZ, dimensions);
                    }
                    resolvedSteps.record(
                            axis,
                            iterX,
                            iterY,
                            iterZ,
                            positiveMovement,
                            negativeMovement,
                            requested,
                            pos,
                            neg,
                            movement,
                            moved);
                }

                if (axis == Collisions.Axis.Y && pos != null && probeCeilingPoses != 0 && !vehicle) {
                    long x = Double.doubleToRawLongBits(iterX);
                    long y = Double.doubleToRawLongBits(iterY);
                    long z = Double.doubleToRawLongBits(iterZ);
                    long reach = Double.doubleToRawLongBits(positiveMovement);
                    if (!facesRecorded || x != faceX || y != faceY || z != faceZ || reach != faceReach) {
                        recordCeilingFaces(
                                result, collisions, iterX, iterY, iterZ, positiveMovement, multiplier, dimensions);
                        facesRecorded = true;
                        faceX = x;
                        faceY = y;
                        faceZ = z;
                        faceReach = reach;
                    }
                }

                if (movement != 0) {
                    iterX += axis == Collisions.Axis.X ? moved : 0;
                    iterY += axis == Collisions.Axis.Y ? moved : 0;
                    iterZ += axis == Collisions.Axis.Z ? moved : 0;
                }

                switch (axis) {
                    case X:
                        AxisResult x =
                                selectHorizontalAxisResult(pos, neg, positiveMovement, negativeMovement, movement);
                        if (x != null) result.combineX(didCollide(pos, neg), x.getResult() * multiplier, side(x, pos));
                        break;
                    case Z:
                        AxisResult z =
                                selectHorizontalAxisResult(pos, neg, positiveMovement, negativeMovement, movement);
                        if (z != null) result.combineZ(didCollide(pos, neg), z.getResult() * multiplier, side(z, pos));
                        break;
                    // We care about both positive and negative for Y axis (for stepping) - special case
                    case Y:
                        if (pos != null) result.combineYPos(pos.isCollide(), pos.getResult() * multiplier);
                        if (neg == null) break;
                        if (javaFaces) result.combineYNegFace(neg.isCollide(), neg.getResult() * multiplier);
                        else result.combineYNeg(neg.isCollide(), neg.getResult() * multiplier);
                        break;
                }
            }
        }

        return result;
    }

    /**
     * The axis steps one probe resolved, kept per axis in the order recorded: a probe looks each axis up once per order,
     * so no axis records more steps than there are orders.
     */
    static final class ResolvedSteps {
        private final ResolvedStep[][] byAxis =
                new ResolvedStep[Collisions.Axis.values().length][PROBE_ORDERS.length];
        private final int[] counts = new int[byAxis.length];

        void clear() {
            Arrays.fill(counts, 0);
        }

        /** The first step recorded since {@link #clear} with this axis and the same raw bits, or null. */
        ResolvedStep find(
                Collisions.Axis axis,
                double x,
                double y,
                double z,
                double positiveMovement,
                double negativeMovement,
                double movement) {
            int count = counts[axis.ordinal()];
            if (count == 0) return null;
            ResolvedStep[] steps = byAxis[axis.ordinal()];
            long xBits = Double.doubleToRawLongBits(x);
            long yBits = Double.doubleToRawLongBits(y);
            long zBits = Double.doubleToRawLongBits(z);
            long positiveBits = Double.doubleToRawLongBits(positiveMovement);
            long negativeBits = Double.doubleToRawLongBits(negativeMovement);
            long movementBits = Double.doubleToRawLongBits(movement);
            for (int i = 0; i < count; i++) {
                ResolvedStep step = steps[i];
                if (step.x == xBits
                        && step.y == yBits
                        && step.z == zBits
                        && step.positiveMovement == positiveBits
                        && step.negativeMovement == negativeBits
                        && step.requestedMovement == movementBits) {
                    return step;
                }
            }
            return null;
        }

        void record(
                Collisions.Axis axis,
                double x,
                double y,
                double z,
                double positiveMovement,
                double negativeMovement,
                double requestedMovement,
                AxisResult pos,
                AxisResult neg,
                double movement,
                double moved) {
            int a = axis.ordinal();
            ResolvedStep[] steps = byAxis[a];
            if (counts[a] == steps.length) return;
            ResolvedStep step = steps[counts[a]];
            if (step == null) {
                step = new ResolvedStep();
                steps[counts[a]] = step;
            }
            counts[a]++;
            step.x = Double.doubleToRawLongBits(x);
            step.y = Double.doubleToRawLongBits(y);
            step.z = Double.doubleToRawLongBits(z);
            step.positiveMovement = Double.doubleToRawLongBits(positiveMovement);
            step.negativeMovement = Double.doubleToRawLongBits(negativeMovement);
            step.requestedMovement = Double.doubleToRawLongBits(requestedMovement);
            step.hasPositive = pos != null;
            step.positiveCollide = pos != null && pos.collide;
            step.positiveResult = pos == null ? 0 : pos.result;
            step.hasNegative = neg != null;
            step.negativeCollide = neg != null && neg.collide;
            step.negativeResult = neg == null ? 0 : neg.result;
            step.movement = movement;
            step.moved = moved;
        }
    }

    static final class ResolvedStep {
        private long x, y, z;
        private long positiveMovement, negativeMovement, requestedMovement;
        private boolean hasPositive, positiveCollide, hasNegative, negativeCollide;
        private double positiveResult, negativeResult;
        double movement, moved;

        AxisResult positive(AxisResult out) {
            return restore(out, hasPositive, positiveCollide, positiveResult);
        }

        AxisResult negative(AxisResult out) {
            return restore(out, hasNegative, negativeCollide, negativeResult);
        }

        private static AxisResult restore(AxisResult out, boolean present, boolean collide, double result) {
            if (!present) return null;
            out.result = result;
            out.collide = collide;
            return out;
        }
    }

    private static boolean didCollide(AxisResult pos, AxisResult neg) {
        return pos != null && pos.isCollide() || neg != null && neg.isCollide();
    }

    private static int side(AxisResult selected, AxisResult pos) {
        return selected.isCollide() ? (selected == pos ? 1 : -1) : 0;
    }

    private AxisResult selectHorizontalAxisResult(
            AxisResult pos, AxisResult neg, double positiveMovement, double negativeMovement, double packetMovement) {
        if (pos == null) return neg;
        if (neg == null) return pos;

        if (pos.isCollide() != neg.isCollide()) {
            return pos.isCollide() ? pos : neg;
        }

        if (packetMovement > SimpleCollisionBox.COLLISION_EPSILON) return pos;
        if (packetMovement < -SimpleCollisionBox.COLLISION_EPSILON) return neg;

        double positiveReach = Math.max(0.0D, positiveMovement);
        double negativeReach = Math.max(0.0D, -negativeMovement);
        if (positiveReach > negativeReach + SimpleCollisionBox.COLLISION_EPSILON) return pos;
        if (negativeReach > positiveReach + SimpleCollisionBox.COLLISION_EPSILON) return neg;

        return Math.abs(pos.getResult()) <= Math.abs(neg.getResult()) ? pos : neg;
    }

    private double getAttemptedAxisMovement(
            Collisions.Axis axis,
            double fallback,
            SimpleCollisionBox attemptedMovementExtents,
            Vec3 stuckSpeed,
            boolean positive) {
        if (attemptedMovementExtents == null) {
            return fallback;
        }

        double attempted = switch (axis) {
            case X -> positive ? attemptedMovementExtents.maxX : attemptedMovementExtents.minX;
            case Y -> positive ? attemptedMovementExtents.maxY : attemptedMovementExtents.minY;
            case Z -> positive ? attemptedMovementExtents.maxZ : attemptedMovementExtents.minZ;
        };
        attempted *= getAxisOfVector(stuckSpeed, axis);

        if (positive) {
            return Math.max(fallback, attempted);
        }
        return Math.min(fallback, attempted);
    }

    private void expandToAttemptedMovement(
            SimpleCollisionBox sweepBox, SimpleCollisionBox attemptedMovementExtents, Vec3 stuckSpeed) {
        sweepBox.expandToCoordinate(
                attemptedMovementExtents.minX * stuckSpeed.x, 0, attemptedMovementExtents.minZ * stuckSpeed.z);
        sweepBox.expandToCoordinate(
                attemptedMovementExtents.maxX * stuckSpeed.x, 0, attemptedMovementExtents.maxZ * stuckSpeed.z);

        if (attemptedMovementExtents.minY < 0) {
            sweepBox.minY += attemptedMovementExtents.minY * stuckSpeed.y;
        }
        if (attemptedMovementExtents.maxY > 0) {
            sweepBox.maxY += attemptedMovementExtents.maxY * stuckSpeed.y;
        }
    }

    private void expandToPacketMovement(SimpleCollisionBox sweepBox, Vec3 target) {
        sweepBox.expandToCoordinate(target.x, 0, target.z);
        if (target.y < 0) {
            sweepBox.minY += target.y;
        }
        if (target.y > 0) {
            sweepBox.maxY += target.y;
        }
    }

    private double moveBoundingBoxForAxis(
            SimulationContext context,
            List<SimpleCollisionBox> collisions,
            Collisions.Axis axis,
            double amount,
            double x,
            double y,
            double z,
            ProbeDimensions dimensions) {
        // Move the position for the next axis (with the smallest bounding box possible)
        // This is needed to stop people from slightly clipping into walls to avoid taking knockback (Clip AntiKB)
        float width = context.getVehicle() == null ? dimensions.width() : context.getMaxWidth();
        float height = context.getVehicle() == null ? dimensions.initialHeight() : context.getMaxHeight();
        SimpleCollisionBox oldBox = GetBoundingBox.getBoundingBoxFromPosAndSize(probeBox, x, y, z, width, height);
        return Collisions.collideAxis(amount, oldBox, collisions, axis, dimensions.epsilon());
    }

    private double getAxisOfVector(Vec3 vec, Collisions.Axis axis) {
        switch (axis) {
            case X:
                return vec.x;
            case Y:
                return vec.y;
            case Z:
                return vec.z;
        }
        throw new IllegalStateException("Unknown axis " + axis);
    }

    /**
     * Shapes#collide along +Y for each pose box in {@link #probeCeilingPoses} at the position, recorded into
     * {@code result} as that box's ceiling face, or as none when nothing within {@code positiveMovement} stops it.
     */
    private void recordCeilingFaces(
            CollideAxisData result,
            List<SimpleCollisionBox> collisions,
            double x,
            double y,
            double z,
            double positiveMovement,
            double multiplier,
            ProbeDimensions dimensions) {
        double reach = positiveMovement + axisEpsilon(dimensions.epsilon(), Collisions.Axis.Y);
        float scale = probeCeilingScale;
        List<SimpleCollisionBox> colliders = ceilingColliders(collisions, x, y, z, reach, dimensions.width(), scale);
        for (int pose = 0; pose < CEILING_POSES.length; pose++) {
            if ((probeCeilingPoses & 1 << pose) == 0) continue;
            float height = CEILING_POSES[pose].height * scale;
            SimpleCollisionBox box =
                    GetBoundingBox.getBoundingBoxFromPosAndSize(probePoseBox, x, y, z, dimensions.width(), height);
            double face =
                    Collisions.collideAxisEachShape(reach, box, colliders, Collisions.Axis.Y, dimensions.epsilon());
            result.combineCeilingFace(pose, Double.compare(face, reach) != 0 ? face * multiplier : Double.NaN);
        }
    }

    /**
     * {@code collisions}, for two or more pose boxes without the unit cubes whose bottom face lies at or below every
     * pose box's top less Shapes.EPSILON: each of them returns {@code reach} to every pose box.
     */
    private List<SimpleCollisionBox> ceilingColliders(
            List<SimpleCollisionBox> collisions, double x, double y, double z, double reach, float width, float scale) {
        // A unit cube answers 0.0 to a distance under Shapes.EPSILON and throws on a box with bad bounds.
        if (Integer.bitCount(probeCeilingPoses) < 2 || !(reach >= Shapes.EPSILON)) return collisions;
        double lowestTop = Double.POSITIVE_INFINITY;
        for (int pose = 0; pose < CEILING_POSES.length; pose++) {
            if ((probeCeilingPoses & 1 << pose) == 0) continue;
            SimpleCollisionBox box = GetBoundingBox.getBoundingBoxFromPosAndSize(
                    probePoseBox, x, y, z, width, CEILING_POSES[pose].height * scale);
            if (!(box.minX <= box.maxX && box.minY <= box.maxY && box.minZ <= box.maxZ)) return collisions;
            lowestTop = Math.min(lowestTop, box.maxY);
        }
        double face = lowestTop - Shapes.EPSILON;
        List<SimpleCollisionBox> kept = probeCeilingColliders;
        kept.clear();
        for (int i = 0; i < collisions.size(); i++) {
            SimpleCollisionBox collider = collisions.get(i);
            if (!(collider instanceof VoxelShapeCollisionBox voxel && voxel.isUnitCubeWithBottomAtOrBelow(face))) {
                kept.add(collider);
            }
        }
        return kept;
    }

    /**
     * The pose boxes, by bit in {@link #CEILING_POSES}, Entity#collide may move this tick for a Java player outside a
     * vehicle; 0 where the probe records none. Player#updatePlayerPose picks the pose at the end of the tick before
     * (1.21.11 to 26.3 Player#tick): the desired pose when Player#canPlayerFitWithinBlocksAndEntitiesWhen fits it,
     * else crouching, else swimming, and keeps the old pose where not even the swimming box fits. The desired pose
     * reads Entity#isSwimming, LivingEntity#isFallFlying, LivingEntity#isAutoSpinAttack and the shift key.
     */
    private int ceilingPoses(
            CultPlayer player, SimulationContext context, ProbeDimensions dimensions, Vec3 playerPos) {
        if (context.getVehicle() != null
                || player.isBedrockMovement()
                || !dimensions.epsilon().equals(SimpleCollisionBox.AxisEpsilon.JAVA)
                || player.getClientVersion().isOlderThan(ClientVersion.V_1_14)) {
            return 0;
        }
        float scale = context.getScale();
        if (!travelsAtScale(player, scale)) return 0;
        if (dimensions.width() != Pose.STANDING.width * scale
                || dimensions.initialHeight() != Pose.SWIMMING.height * scale) {
            return 0;
        }
        probeCeilingScale = scale;
        int carried = 0;
        for (int pose = 0; pose < CEILING_POSES.length; pose++) {
            float height = CEILING_POSES[pose].height * scale;
            if (height >= dimensions.initialHeight() && height <= dimensions.maxHeight()) carried |= 1 << pose;
        }
        int modelled = modelledPose(player, context, playerPos, scale);
        return (carried & modelled) != 0 ? carried & modelled : carried;
    }

    /**
     * Whether the client's box this tick is {@code scale} (the scale the last tick end installed). From 1.21.11,
     * ClientPacketListener#handleUpdateAttributes only sets the attribute and LivingEntity#tick's
     * refreshDirtyAttributes resizes the box after travel, as the engine does. From 1.20.5 to 1.21.10 it holds where
     * the acknowledged scale is the scale of this and the last prediction; before 1.20.5 the client box is unscaled.
     */
    private static boolean travelsAtScale(CultPlayer player, float scale) {
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) return true;
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_20_5)) return scale == 1.0F;
        if (player.getScale() != scale) return false;
        PredictionResult last = player.checkManager.getSimulationProcessor().getLastPrediction();
        return last == null || last.getSimulationContext() == null || last.getSimulationContext().getScale() == scale;
    }

    private int modelledPose(CultPlayer player, SimulationContext context, Vec3 playerPos, float scale) {
        // Player#updatePlayerPose keeps the pose of a swim the last tick certainly kept.
        if (context.getPose() == Pose.SWIMMING
                && context.getOtherPose() == null
                && player.swimState.swimming()
                && !player.swimState.mayHaveEnded()
                && !player.swimState.swumByServer()) {
            return SWIMMING_CEILING_POSE;
        }
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_21_11)
                || player.isInBed
                || player.gamemode == GameMode.SPECTATOR
                || player.swimState.swimming()
                || context.getWorldData() == null
                || context.getWorldData().isSwimming()
                || player.isGliding
                || context.isGliding()
                || lastPredictionGlided(player)
                || player.isRiptidePose
                || player.riptideSpinAttackTicks > 0
                || player.packetStateData.riptideLevel > 0
                || player.packetStateData.riptideAlternativeLevel > 0
                || poseEntityNear(player, playerPos, scale)) {
            return ALL_CEILING_POSES;
        }
        // A swim that may have ended before Player#updatePlayerPose leaves either box.
        int poses = ceilingPose(context.getPose());
        return poses == 0 ? ALL_CEILING_POSES : poses | ceilingPose(context.getOtherPose());
    }

    /** The bit of {@code pose} in {@link #CEILING_POSES}, or 0 for one it does not hold. */
    private static int ceilingPose(@Nullable Pose pose) {
        for (int i = 0; i < CEILING_POSES.length; i++) if (CEILING_POSES[i] == pose) return 1 << i;
        return 0;
    }

    private static boolean lastPredictionGlided(CultPlayer player) {
        PredictionResult last = player.checkManager.getSimulationProcessor().getLastPrediction();
        return last != null && last.getSimulationContext() != null && last.getSimulationContext().isGliding();
    }

    /** Whether an entity Player#canPlayerFitWithinBlocksAndEntitiesWhen reads may be within a block of the player. */
    private boolean poseEntityNear(CultPlayer player, Vec3 playerPos, float scale) {
        List<PacketEntity> candidates = player.compensatedEntities.poseCollisionCandidates();
        if (candidates.isEmpty()) return false;
        SimpleCollisionBox region = GetBoundingBox.getBoundingBoxFromPosAndSize(
                        probePoseRegion,
                        playerPos.x,
                        playerPos.y,
                        playerPos.z,
                        Pose.STANDING.width * scale,
                        Pose.STANDING.height * scale)
                .expand(1.0D);
        for (int c = 0, size = candidates.size(); c < size; c++) {
            PacketEntity entity = candidates.get(c);
            for (int i = 0, count = entity.possibleMovementCollisionBoxCandidateCount(); i < count; i++) {
                if (entity.possibleMovementCollisionBoxCandidate(i, probePoseBox).isIntersected(region)) return true;
            }
        }
        return false;
    }

    private AxisResult testInAxisAndDirection(
            SimulationContext context,
            List<SimpleCollisionBox> collisions,
            List<SimpleCollisionBox> unknown,
            double posX,
            double posY,
            double posZ,
            Collisions.Axis axis,
            double amount,
            boolean isPositive,
            ProbeDimensions dimensions,
            AxisResult out) {
        // Nothing to do (in opposite dir, not counting less than epsilon - floating point means you can move 1e16
        // upwards while colliding downwards
        double axisEpsilon = axisEpsilon(dimensions.epsilon(), axis);
        if (Math.abs(amount) > axisEpsilon && isPositive != (Math.signum(amount) == 1)) return null;

        boolean isVehicle = context.getVehicle() != null;

        // WHY CAN MOJANG NOT HANDLE THE SIMPLEST OF THINGS CORRECTLY
        // START HANDLING OF POTENTIALLY UNKNOWN CLIENT SIDED BLOCKS
        if (!unknown.isEmpty()) {
            float maximumWidth = context.getVehicle() == null ? dimensions.width() : context.getMaxWidth();
            float maximumHeight = context.getVehicle() == null ? dimensions.maxHeight() : context.getMaxHeight();
            SimpleCollisionBox biggestBoxPossible =
                    GetBoundingBox.getBoundingBoxFromPosAndSize(posX, posY, posZ, maximumWidth, maximumHeight);
            biggestBoxPossible.expand(0.1); // For good measure.
            for (SimpleCollisionBox box : unknown) {
                if (box.isCollided(biggestBoxPossible)) {
                    return new AxisResult(0, true);
                }
            }
            // We only care about finding the first collision
            collisions = new ArrayList<>(collisions);
            collisions.addAll(unknown);
        }
        // END HANDLING OF POTENTIALLY UNKNOWN CLIENT SIDE BLOCKS

        // We should at least probe by collision epsilon...
        // This also means that 0 is transformed into the collision epsilon. This is intentional.
        double epsilon = isPositive ? axisEpsilon : -axisEpsilon;
        amount += epsilon;

        SimpleCollisionBox playerBox = GetBoundingBox.getBoundingBoxFromPosAndSize(
                probeBox, posX, posY, posZ, dimensions.width(), dimensions.initialHeight());
        if (!isVehicle) {
            expandUpwards(
                    playerBox,
                    collisions,
                    axis,
                    epsilon,
                    dimensions.maxHeight() - dimensions.initialHeight(),
                    dimensions.epsilon());
        } else {
            // No desync's with vehicle bounding box (that we can control)
            playerBox = GetBoundingBox.getBoundingBoxFromPosAndSize(
                    probeBox, posX, posY, posZ, context.getMaxWidth(), context.getMaxHeight());
        }

        // Now, after all of this bounding box fuckery is done, we can finally test for a collision!
        // Each shape's own clip: Java's Shapes#collide keeps one within 1.0E-7 of the box only when it reads that shape last.
        double result = axis == Collisions.Axis.Y && dimensions.epsilon().equals(SimpleCollisionBox.AxisEpsilon.JAVA)
                ? Collisions.collideAxisEachShape(amount, playerBox, collisions, axis, dimensions.epsilon())
                : Collisions.collideAxis(amount, playerBox, collisions, axis, dimensions.epsilon());
        boolean collided = Double.compare(result, amount) != 0;

        if (!collided) { // We didn't collide in this axis, reduce by epsilon // TODO: DRY YOU FUCKING DONKEY
            result -= epsilon;
        }

        out.result = result;
        out.collide = collided;
        return out;
    }

    private void expandUpwards(
            SimpleCollisionBox playerBox,
            List<SimpleCollisionBox> collisions,
            Collisions.Axis axis,
            double epsilon,
            double amount,
            SimpleCollisionBox.AxisEpsilon collisionEpsilon) {
        // TODO: Define minimum bounding box extent (for 1.8 players and such to not by 0.6)
        // Expand the player box upwards by their unknown hitbox amount
        double axisAmount = axis == Collisions.Axis.Y ? amount : 0;
        double result;
        if (axis != Collisions.Axis.Y) {
            // Every collider clips a zero move to +0.0.
            result = 0.0D;
        } else if (stepHeadroomKnown) {
            result = stepHeadroom;
        } else {
            result = Collisions.collideAxis(axisAmount, playerBox, collisions, axis, collisionEpsilon);
            stepHeadroom = result;
            stepHeadroomKnown = true;
        }
        boolean collided = Double.compare(result, axisAmount) != 0;
        double x = axis == Collisions.Axis.X ? result : 0;
        double y = axis == Collisions.Axis.Y ? result : amount;
        double z = axis == Collisions.Axis.Z ? result : 0;
        if (!collided) { // We didn't collide in this axis, reduce by epsilon
            switch (axis) {
                case X -> x -= epsilon;
                case Y -> y -= epsilon;
                case Z -> z -= epsilon;
            }
        }
        playerBox.expandToCoordinate(x, y, z); // Height uncertainty for bounding box
    }

    @AllArgsConstructor
    @Data
    static class AxisResult {
        double result;
        boolean collide;
    }

    private static double axisEpsilon(SimpleCollisionBox.AxisEpsilon epsilon, Collisions.Axis axis) {
        return switch (axis) {
            case X -> epsilon.x();
            case Y -> epsilon.y();
            case Z -> epsilon.z();
        };
    }

    /** Whether a piston or shulker push may move the player between its reported position and this travel. */
    private static boolean pushedBeforeTravel(CultPlayer player, SimulationContext context) {
        PistonPushes pushes = pushes(context);
        if (pushes != null && (present(pushes.getPistonPush()) || present(pushes.getShulkerPush()))) return true;
        PredictionResult last = player.checkManager.getSimulationProcessor().getLastPrediction();
        PistonPushes lastPushes = last == null || last.getSimulationContext() == null
                ? null
                : pushes(last.getSimulationContext());
        return lastPushes != null && present(lastPushes.getShulkerPush());
    }

    /** Whether the only pushes of the packet are the piston shoves the client takes after this travel. */
    private static boolean pistonsFollowTravel(CultPlayer player, SimulationContext context) {
        PistonPushes pushes = pushes(context);
        PredictionResult last = player.checkManager.getSimulationProcessor().getLastPrediction();
        PistonPushes lastPushes = last == null || last.getSimulationContext() == null
                ? null
                : pushes(last.getSimulationContext());
        return pushes != null
                && ExternalMovementUncertainty.pushesFollowTravel(player, pushes)
                && !present(pushes.getShulkerBoxPush())
                && (lastPushes == null || !present(lastPushes.getShulkerPush()));
    }

    private static PistonPushes pushes(SimulationContext context) {
        WorldData worldData = context.getWorldData();
        return worldData == null ? null : worldData.getPistonPushes();
    }

    private static boolean present(SimpleCollisionBox push) {
        return push != null && !push.isEmpty();
    }

    /**
     * The collisions of a move whose only unknown colliders are moving pistons, when an axis is cleared; null
     * when none is. Entity#collide clips a move along each axis without flipping its sign, so a reported move along
     * an axis, less any shove after the travel, is the sign of the requested one; an axis clears when no moving piston
     * shape can stop it (CompensatedWorldPistons#mayStopMove) and no block can stop it at any height and offset the
     * move and a step-up (Entity#collide) can hold it at. A cleared axis takes the blocks' own result.
     */
    private CollideAxisData collideBesideMovingPistons(
            CultPlayer player,
            SimulationContext context,
            List<SimpleCollisionBox> found,
            SimpleCollisionBox grabBoxesBB,
            double minY,
            double candidateY,
            Vec3 target,
            Vec3 beforeCollision,
            Vec3 playerPos,
            SimpleCollisionBox attemptedMovementExtents,
            ProbeDimensions dimensions,
            boolean followCandidateVerticalMovement,
            double horizontalInputReach,
            List<SimpleCollisionBox> collisions,
            JavaCollisionState actor,
            CollisionBoxPool pool) {
        List<SimpleCollisionBox> pistons = probePistonBoxes;
        pistons.clear();
        player.compensatedWorld.addDynamicBlockCollisionUncertaintyBoxes(grabBoxesBB, pistons);
        if (pistons.size() != found.size()) return null;

        SimpleCollisionBox from = context.getFromMaximumExtent(probeStartBox);
        SimpleCollisionBox requested = new SimpleCollisionBox(
                beforeCollision.x, beforeCollision.y, beforeCollision.z,
                beforeCollision.x, beforeCollision.y, beforeCollision.z);
        if (attemptedMovementExtents != null) requested.union(attemptedMovementExtents);
        requested.minY = Math.min(requested.minY, minY);
        boolean clearX = clearsBesideMovingPistons(
                player, context, from, grabBoxesBB, Collisions.Axis.X, target, requested, horizontalInputReach,
                playerPos, actor, pool);
        boolean clearZ = clearsBesideMovingPistons(
                player, context, from, grabBoxesBB, Collisions.Axis.Z, target, requested, horizontalInputReach,
                playerPos, actor, pool);
        // For a shove after travel, Entity#collide tests the fall first at the original footprint.
        // With nothing below the feet, neither the airborne travel nor a sideways shove can step.
        PistonPushes pushes = pushes(context);
        SimpleCollisionBox push = pushes == null ? null : pushes.getPistonPush();
        boolean clearFall = present(push)
                && push.minY == 0.0D
                && push.maxY == 0.0D
                && !context.getLastOnGround().determineOptimistically()
                && !extendsBelow(found, from.minY)
                && !extendsBelow(collisions, from.minY);
        if (!clearX && !clearZ && !clearFall) return null;
        CollideAxisData blocks = probeAxes(
                context,
                minY,
                candidateY,
                target,
                beforeCollision,
                playerPos,
                null,
                dimensions,
                followCandidateVerticalMovement,
                collisions,
                null);
        boolean atWall = clearX != clearZ
                && !ExternalMovementUncertainty.mayShove(
                        player, context, player.checkManager.getSimulationProcessor().getLastPrediction())
                && !player.compensatedWorld.hasOpenShulkerCollision(grabBoxesBB)
                && !context.getLastOnGround().determineOptimistically()
                && target.y >= 0.0D
                && stopsAtBlock(
                        player,
                        context,
                        grabBoxesBB,
                        target,
                        clearX ? blocks.getZ() : blocks.getX(),
                        clearX ? Collisions.Axis.Z : Collisions.Axis.X,
                        collisions);
        return new CollideAxisData(
                clearX || atWall ? blocks.getX() : new CollideAxisData.CollideResult(true, 0),
                new CollideAxisData.CollideResult(true, 0),
                clearFall ? blocks.getYNeg() : new CollideAxisData.CollideResult(true, 0),
                clearZ || atWall ? blocks.getZ() : new CollideAxisData.CollideResult(true, 0),
                List.copyOf(found));
    }

    private static boolean extendsBelow(List<SimpleCollisionBox> boxes, double feet) {
        for (int i = 0; i < boxes.size(); i++) {
            if (boxes.get(i).minY < feet) return true;
        }
        return false;
    }

    /**
     * An airborne travel without a step or shove moves Y first. Keep the signed block face on the other
     * axis when the piston cannot stop it and the shortest pose reaches that face in either horizontal order.
     */
    private boolean stopsAtBlock(
            CultPlayer player,
            SimulationContext context,
            SimpleCollisionBox query,
            Vec3 target,
            CollideAxisData.CollideResult block,
            Collisions.Axis axis,
            List<SimpleCollisionBox> collisions) {
        double moved = getAxisOfVector(target, axis);
        if (block == null
                || block.getSide() * moved <= Shapes.EPSILON
                || getAxisOfVector(context.getLastStuckSpeed(), axis) != 1.0D
                || Math.abs(block.getResult() - moved) > Shapes.EPSILON) return false;
        SimpleCollisionBox box = context.getFromMinimumExtent(probeBox);
        if (player.compensatedWorld.pistons.mayStopMove(query, box, axis, moved > 0, Math.abs(moved))) return false;
        double reach = block.getResult() + block.getSide() * Shapes.EPSILON;
        box.offset(0, target.y, 0);
        var epsilon = SimpleCollisionBox.AxisEpsilon.JAVA;
        if (Collisions.collideAxisEachShape(reach, box, collisions, axis, epsilon) != block.getResult()) return false;
        box.offset(axis == Collisions.Axis.Z ? target.x : 0, 0, axis == Collisions.Axis.X ? target.z : 0);
        return Collisions.collideAxisEachShape(reach, box, collisions, axis, epsilon) == block.getResult();
    }

    /**
     * Whether neither a moving piston nor a block can stop the reported move along horizontal {@code axis}. The blocks
     * are those past the start box's leading face within the requested reach, beside the other axis's requested reach,
     * between the floor the move starts on (else its lowest move) and the top raised by the higher of its rise and
     * Player#maxUpStep.
     */
    private boolean clearsBesideMovingPistons(
            CultPlayer player,
            SimulationContext context,
            SimpleCollisionBox from,
            SimpleCollisionBox grabBoxesBB,
            Collisions.Axis axis,
            Vec3 target,
            SimpleCollisionBox requested,
            double horizontalInputReach,
            Vec3 playerPos,
            JavaCollisionState actor,
            CollisionBoxPool pool) {
        boolean alongX = axis == Collisions.Axis.X;
        double low = alongX ? target.x : target.z, high = low;
        PistonPushes pushes = pushes(context);
        if (pushes != null && present(pushes.getPistonPush())) {
            low -= alongX ? pushes.getPistonPush().maxX : pushes.getPistonPush().maxZ;
            high -= alongX ? pushes.getPistonPush().minX : pushes.getPistonPush().minZ;
        }
        if (low <= 1.0E-7 && high >= -1.0E-7) return false;
        boolean positive = low > 0.0D;
        double move = positive ? high : low;
        double reach = (alongX
                        ? Math.max(Math.abs(requested.minX), Math.abs(requested.maxX))
                        : Math.max(Math.abs(requested.minZ), Math.abs(requested.maxZ)))
                + horizontalInputReach
                + Math.abs(move);
        if (player.compensatedWorld.pistons.mayStopMove(grabBoxesBB, from, axis, positive, reach)) return false;

        double across = (alongX
                        ? Math.max(Math.abs(requested.minZ), Math.abs(requested.maxZ))
                        : Math.max(Math.abs(requested.minX), Math.abs(requested.maxX)))
                + horizontalInputReach
                + Math.abs(alongX ? target.z : target.x);
        double lowest = from.minY + Math.min(0.0D, Math.min(requested.minY, target.y));
        double top = from.maxY + Math.max(player.getMaxUpStep(), Math.max(0.0D, Math.max(requested.maxY, target.y)));
        double face = positive ? (alongX ? from.maxX : from.maxZ) : (alongX ? from.minX : from.minZ);
        double nearFace = positive ? face - 1.0E-7 : face - reach;
        double farFace = positive ? face + reach : face + 1.0E-7;
        SimpleCollisionBox band = alongX
                ? new SimpleCollisionBox(
                        nearFace, lowest, from.minZ - across, farFace, top, from.maxZ + across)
                : new SimpleCollisionBox(
                        from.minX - across, lowest, nearFace, from.maxX + across, top, farFace);
        List<SimpleCollisionBox> blocks = probeBesideBlocks;
        blocks.clear();
        Collisions.getCollisionBoxes(player, band, blocks, false, playerPos.y, actor, pool);

        double bottom = lowest;
        for (int i = 0, size = blocks.size(); i < size; i++) {
            SimpleCollisionBox box = blocks.get(i);
            if (Math.abs(box.maxY - from.minY) <= 1.0E-7
                    && box.minX < from.maxX
                    && box.maxX > from.minX
                    && box.minZ < from.maxZ
                    && box.maxZ > from.minZ) {
                bottom = from.minY;
                break;
            }
        }
        for (int i = 0, size = blocks.size(); i < size; i++) {
            SimpleCollisionBox box = blocks.get(i);
            if (box.maxY <= bottom + 1.0E-7 || box.minY >= top - 1.0E-7) continue;
            if (liesBeside(box, from, alongX)) continue;
            double min = alongX ? box.minX : box.minZ, max = alongX ? box.maxX : box.maxZ;
            if (positive ? max > face - 1.0E-7 && min < farFace : min < face + 1.0E-7 && max > nearFace) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether {@code box} lies past {@code from} across the axis and over it along the axis. Entity#collide clips the
     * move across the axis onto such a box when it runs first, and has not moved across when it runs last, so
     * the box never stops the move along the axis.
     */
    private static boolean liesBeside(SimpleCollisionBox box, SimpleCollisionBox from, boolean alongX) {
        boolean over = alongX
                ? box.minX < from.maxX - 1.0E-7 && box.maxX > from.minX + 1.0E-7
                : box.minZ < from.maxZ - 1.0E-7 && box.maxZ > from.minZ + 1.0E-7;
        return over
                && (alongX
                        ? box.minZ >= from.maxZ - 1.0E-7 || box.maxZ <= from.minZ + 1.0E-7
                        : box.minX >= from.maxX - 1.0E-7 || box.maxX <= from.minX + 1.0E-7);
    }

    /** Only the computed piston pass moves the start, and only piston sweeps remain unknown. */
    private boolean knownSidewaysPass(
            CultPlayer player,
            SimulationContext context,
            Vec3 shove,
            SimpleCollisionBox query,
            List<SimpleCollisionBox> found) {
        if (shove == null || shove.y != 0.0D || !shove.equals(context.getPistonShoveBeforeTravel())) return false;
        PistonPushes pushes = pushes(context);
        if (pushes == null || present(pushes.getShulkerBoxPush()) || present(pushes.getShulkerPush())) return false;
        // The piston sweeps are a subset of the unknowns gathered with this same query.
        probePistonBoxes.clear();
        player.compensatedWorld.pistons.addDynamicBlockCollisionUncertaintyBoxes(query, probePistonBoxes);
        return probePistonBoxes.size() == found.size();
    }

    /** Whether any of {@code boxes} overlaps {@code box} along both X and Z, so that a vertical move can meet it. */
    private static boolean overlapsFootprint(List<SimpleCollisionBox> boxes, SimpleCollisionBox box) {
        for (int i = 0, size = boxes.size(); i < size; i++) {
            SimpleCollisionBox other = boxes.get(i);
            if (other.minX < box.maxX && other.maxX > box.minX && other.minZ < box.maxZ && other.maxZ > box.minZ) {
                return true;
            }
        }
        return false;
    }

    private static double maxEpsilon(SimpleCollisionBox.AxisEpsilon epsilon) {
        return Math.max(epsilon.x(), Math.max(epsilon.y(), epsilon.z()));
    }

    public record ProbeDimensions(
            float width, float initialHeight, float maxHeight, SimpleCollisionBox.AxisEpsilon epsilon) {
        public ProbeDimensions {
            if (width <= 0.0F || initialHeight <= 0.0F || maxHeight < initialHeight) {
                throw new IllegalArgumentException("invalid collision probe dimensions");
            }
            epsilon = java.util.Objects.requireNonNull(epsilon, "epsilon");
        }
    }
}
