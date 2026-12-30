package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.VerticalAnalyzer;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementEngine;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.NumFormatter;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.PistonPushes;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
import ac.cult.cultac.utils.latency.CompensatedWorldPistons;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import java.util.Collection;

public final class ExternalMovementUncertainty {
    // Entity#collide leaves a client it stops against a block this close to it.
    private static final double TOUCH = 1.0E-4;

    private ExternalMovementUncertainty() {}

    /**
     * Whether every push in {@code pushes} follows this packet's travel, which then starts from the Entity#onGround of
     * the last packet: from 26.3 Minecraft#tick runs Level#tickBlockEntities after the travel and before
     * LocalPlayer#sendChanges, while a shulker's Shulker#onPeekAmountChange runs among the entity ticks.
     */
    public static boolean pushesFollowTravel(CultPlayer player, PistonPushes pushes) {
        return !player.isBedrockMovement()
                && player.compensatedWorld.pistons.reportsAfterBlockEntities()
                && pushes.getShulkerPush().isEmpty()
                && !pushes.isShulkerBoxShoveBeforeTravel();
    }

    /** The part of the position-only move that follows the travel and Player#updatePlayerPose, from 26.3. */
    public static Vec3 shoveAfterTravel(CultPlayer player, PredictionResult result) {
        SimulationContext context = result.getSimulationContext();
        PistonPushes pushes =
                context.getWorldData() == null ? null : context.getWorldData().getPistonPushes();
        if (pushes == null || !pushesFollowTravel(player, pushes)) return Vec3.ZERO;
        Vec3 delta = result.getPositionOnlyDelta();
        MovementTrace trace = result.getValidMovements() == null
                ? null
                : result.getValidMovements().getClosestTrace();
        if (trace == null) return delta;
        return Riptide.lifted(context, trace.position())
                ? delta.subtract(0.0D, context.getRiptideGroundLift(), 0.0D)
                : liftFromFloor(player, context, trace, delta);
    }

    /**
     * {@code delta} with its lift measured from the floor that stopped the travel's fall. A lift a ceiling cuts is
     * shorter than the pass's, and its envelope alone puts the travel's end inside that floor.
     */
    private static Vec3 liftFromFloor(CultPlayer player, SimulationContext context, MovementTrace trace, Vec3 delta) {
        Vec3 movement = trace.preCollisionMovement();
        if (delta.y <= 0.0D || movement == null || movement.y >= 0.0D) return delta;
        Vec3 travel = Collisions.collide(player, context.getFromActualPose(), 0.0D, movement.y, 0.0D, false);
        double lift = context.getPacketMovement().y - travel.y;
        return lift >= 0.0D && lift < delta.y ? new Vec3(delta.x, lift, delta.z) : delta;
    }

    /** The reported box in the pose Player#updatePlayerPose left at the travel's end, before the shoves. */
    public static SimpleCollisionBox reportedBoxAfterTravel(CultPlayer player, PredictionResult result) {
        SimulationContext context = result.getSimulationContext();
        if (context.getVehicle() != null) return context.getToActualPose();
        Vec3 end = context.getEnd().subtract(shoveAfterTravel(player, result));
        return context.getToPose(
                new SimpleCollisionBox(),
                player.updatedPose(context.getWorldData().isSwimming(), end.x, end.y, end.z));
    }

    /**
     * Entity#onGround as the travel starts after the shoves within {@code push}: false when it was false already and
     * none goes down, as Entity#move leaves it false without a downward move, else open.
     */
    public static DesyncStatus groundAfterPush(
            CultPlayer player, SimulationContext context, DesyncStatus before, SimpleCollisionBox push) {
        return before == DesyncStatus.FALSE
                        && push.minY >= 0.0D
                        && context.getVehicle() == null
                        && !player.isBedrockMovement()
                        && JavaMovementEngine.contextUsesExactEffects(context)
                ? DesyncStatus.FALSE
                : DesyncStatus.UNKNOWN;
    }

    /**
     * Entity#onGround as the travel starts after a computed piston pass: false when the move holds a sideways shove of
     * a pass that ended without a downward collision, else {@link #groundAfterShoveUp}. {@code before} is the ground
     * the pass started with.
     */
    public static DesyncStatus groundAfterShove(
            CultPlayer player,
            SimulationContext context,
            DesyncStatus ground,
            DesyncStatus before,
            Collection<Vec3> velocities) {
        boolean sideways = context.getVehicle() == null && holdsSidewaysShove(player, context, velocities);
        if ((sideways || context.getVehicle() == null && holdsShoveUp(player, context, velocities))
                && !player.compensatedWorld.pistons.mayHaveMetEntity(context.getStart())) {
            context.setPistonShoveBeforeTravel(
                    player.compensatedWorld.pistons.unreportedMovement(context.getStart()));
        }
        if (sideways && before != DesyncStatus.FALSE && steppedUpBesideEntity(player, context)) {
            return DesyncStatus.UNKNOWN;
        }
        return sideways && player.compensatedWorld.pistons.clearedGround()
                ? DesyncStatus.FALSE
                : groundAfterShoveUp(player, context, ground, before, velocities);
    }

    /**
     * Starts the travel of the vehicle a Java client controls where the piston pass before it left it, when that pass
     * shoved it straight up and the travel ends the move from there.
     */
    public static void startTravelAfterShoveUp(
            CultPlayer player, SimulationContext context, Collection<Vec3> velocities) {
        CompensatedWorldPistons pistons = player.compensatedWorld.pistons;
        if (pistons.reportsAfterBlockEntities() || !pistons.hasTickEndPistons()) return;
        SimpleCollisionBox push = pistons.pushOnLastClientTick(context.getFromActualPose());
        if (push.maxY <= 0.0D
                || push.minY != 0.0D
                || push.minX != 0.0D
                || push.maxX != 0.0D
                || push.minZ != 0.0D
                || push.maxZ != 0.0D) return;
        Vec3 shove = new Vec3(0.0D, push.maxY, 0.0D);
        // PistonMovingBlockEntity#moveEntityByPiston is an Entity#move, which a block above the vehicle cuts.
        if (Collisions.collide(player, context.getFromActualPose(), 0.0D, shove.y, 0.0D, false).y != shove.y) return;
        // AbstractBoat#floatBoat takes gravity before Entity#move, LivingEntity#travel after it.
        double gravity = context.getVehicle().isBoat() ? context.getGravity() : 0.0D;
        for (Vec3 velocity : velocities) {
            if (holdsShoveUp(player, context, shove, velocity.y - gravity, context.getPacketMovement())) {
                context.setPistonShoveBeforeTravel(shove);
                return;
            }
        }
    }

    /**
     * Whether the last piston pass may have met an entity and the move is as high as the pass, or as an entity below
     * the box where the pass or the travel after it ends. The pass collides with blocks alone, and Entity#collide steps
     * a client on the ground up onto either.
     */
    public static boolean steppedUpBesideEntity(CultPlayer player, SimulationContext context) {
        double rise = context.getPacketMovement().y;
        Vec3 start = context.getStart();
        if (rise <= 0.0D || !player.compensatedWorld.pistons.mayHaveMetEntity(start)) return false;
        Vec3 pass = player.compensatedWorld.pistons.unreportedMovement(start);
        SimpleCollisionBox ends = context.getToActualPose();
        if (pass != null) {
            if (Math.abs(rise - pass.y) <= VerticalAnalyzer.ALLOWED_OFFSET) return true;
            ends.union(context.getFromActualPose().offset(pass.x, rise, pass.z));
        }
        return EntityPositionWorlds.mayStandOnEntity(player, start, ends);
    }

    /**
     * Whether the move goes further along a horizontal axis of the computed shove than a travel alone, or ends at a
     * block from the side only the shove takes the client to.
     */
    private static boolean holdsSidewaysShove(
            CultPlayer player, SimulationContext context, Collection<Vec3> velocities) {
        Vec3 shove = player.compensatedWorld.pistons.unreportedMovement(context.getStart());
        if (shove == null || shove.x == 0.0D && shove.z == 0.0D) return false;
        Vec3 moved = context.getPacketMovement();
        double x = 0.0D, z = 0.0D;
        for (Vec3 velocity : velocities) {
            x = Math.max(x, velocity.x * Math.signum(shove.x));
            z = Math.max(z, velocity.z * Math.signum(shove.z));
        }
        // LivingEntity#moveRelative on the ground with the sprint modifier, and jumpFromGround's sprint push.
        double input = context.getMoveRelativeSpeed(player, true, false, false) * 1.3D + 0.2D;
        return shove.x != 0.0D && moved.x * Math.signum(shove.x) > x + input
                || shove.z != 0.0D && moved.z * Math.signum(shove.z) > z + input
                || endsAtBlockItWasShovedPast(player, context, shove, moved);
    }

    /**
     * Whether the client reported its position inside a block that now stands there, and {@code moved} goes along
     * {@code shove} and ends touching that block's far side. Entity#collide lets no travel through a block, so the
     * client came to that side by the shove, which the moving block it comes from does not stop.
     */
    private static boolean endsAtBlockItWasShovedPast(
            CultPlayer player, SimulationContext context, Vec3 shove, Vec3 moved) {
        SimpleCollisionBox end = context.getFromActualPose().offset(moved.x, moved.y, moved.z);
        double x = Math.signum(shove.x);
        double z = Math.signum(shove.z);
        boolean touches = moved.x * x > TOUCH && meets(player, end, -x * TOUCH, 0.0D)
                || moved.z * z > TOUCH && meets(player, end, 0.0D, -z * TOUCH);
        return touches
                && !Collisions.isEmpty(
                        player, context.getFromActualPose().expand(-SimpleCollisionBox.COLLISION_EPSILON));
    }

    private static boolean meets(CultPlayer player, SimpleCollisionBox box, double x, double z) {
        Vec3 moved = Collisions.collide(player, box, x, 0.0D, z, false);
        return moved.x != x || moved.z != z;
    }

    /**
     * Entity#onGround as the travel starts after a piston pass computed to shove the player up, which clears it. Open
     * where the pass left a player on the ground in place: the travel then stands, jumps or steps up from there.
     */
    private static DesyncStatus groundAfterShoveUp(
            CultPlayer player,
            SimulationContext context,
            DesyncStatus ground,
            DesyncStatus before,
            Collection<Vec3> velocities) {
        if (ground != DesyncStatus.FALSE
                || before == DesyncStatus.FALSE
                || context.getVehicle() != null
                || !player.compensatedWorld.pistons.shovedUp()
                || player.compensatedWorld.pistons.mayHaveMetEntity(context.getStart())) return ground;
        if (player.compensatedWorld.pistons.unreportedMovement(context.getStart()) == null) return ground;
        return !holdsShoveUp(player, context, velocities) && movesFromGround(player, context, velocities)
                ? DesyncStatus.UNKNOWN
                : ground;
    }

    private static boolean holdsShoveUp(CultPlayer player, SimulationContext context, Collection<Vec3> velocities) {
        Vec3 shove = player.compensatedWorld.pistons.unreportedMovement(context.getStart());
        if (shove == null || shove.y <= 0.0D) return false;
        if (player.compensatedWorld.pistons.endedFall(context.getStart())
                && holdsShoveUp(player, context, shove, 0.0D, context.getPacketMovement())) return true;
        for (Vec3 velocity : velocities) {
            if (holdsShoveUp(player, context, shove, velocity.y, context.getPacketMovement())) return true;
        }
        return false;
    }

    /** Whether a travel by {@code velocityY} from where {@code shove} left the player ends the move {@code moved}. */
    static boolean holdsShoveUp(
            CultPlayer player, SimulationContext context, Vec3 shove, double velocityY, Vec3 moved) {
        SimpleCollisionBox shoved = context.getFromActualPose().offset(shove.x, shove.y, shove.z);
        return endsAt(player, shoved, velocityY, moved.subtract(shove), false);
    }

    private static boolean movesFromGround(CultPlayer player, SimulationContext context, Collection<Vec3> velocities) {
        Vec3 moved = context.getPacketMovement();
        if (Math.abs(moved.y) <= VerticalAnalyzer.ALLOWED_OFFSET) return true;
        double jump = player.compensatedEntities.getSelf().jumpStrength;
        if (context.getJumpAmplifier() != null) jump += 0.1F * (context.getJumpAmplifier() + 1);
        SimpleCollisionBox from = context.getFromActualPose();
        if (endsAt(player, from, jump, moved, true)) return true;
        for (Vec3 velocity : velocities) {
            if (endsAt(player, from, velocity.y, moved, true)) return true;
        }
        return false;
    }

    /** Whether Entity#collide leaves {@code moved}'s height of a travel by {@code velocityY} that goes as far. */
    private static boolean endsAt(
            CultPlayer player, SimpleCollisionBox from, double velocityY, Vec3 moved, boolean onGround) {
        double y = Collisions.collide(player, from, moved.x, velocityY, moved.z, onGround).y;
        return Math.abs(y - moved.y) <= VerticalAnalyzer.ALLOWED_OFFSET;
    }

    public static Snapshot capture(PredictionResult result, PredictionResult lastResult) {
        return capture(result.getPlayer(), result.getSimulationContext(), lastResult);
    }

    /**
     * False exactly when every push box {@link #capture(CultPlayer, SimulationContext, PredictionResult)} reads is
     * empty.
     */
    public static boolean mayShove(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        PistonPushes lastPush = lastPushes(lastResult);
        PistonPushes currentPush = context.getWorldData().getPistonPushes();
        return !reportsPistonPassOnce(player) && present(lastPush, true)
                || present(lastPush, false) && !reportsShulkerStepOnce(player)
                || present(currentPush, true)
                || present(currentPush, false)
                || currentPush != null && !currentPush.getShulkerBoxPush().isEmpty();
    }

    private static boolean reportsPistonPassOnce(CultPlayer player) {
        return !player.isBedrockMovement();
    }

    /**
     * Whether the current packet's shulker push alone holds the Shulker#onPeekAmountChange calls the packet carries:
     * {@link PacketEntityShulker#push(SimpleCollisionBox, SimpleCollisionBox)} answers for the last client tick's
     * step, taken after its travel, and for this one's.
     */
    static boolean reportsShulkerStepOnce(CultPlayer player) {
        return PacketEntityShulker.reportsEachStep(player);
    }

    private static boolean present(PistonPushes pushes, boolean piston) {
        if (pushes == null) return false;
        SimpleCollisionBox box = piston ? pushes.getPistonPush() : pushes.getShulkerPush();
        return box != null && !box.isEmpty();
    }

    private static PistonPushes lastPushes(PredictionResult lastResult) {
        return lastResult == null
                        || lastResult.getSimulationContext() == null
                        || lastResult.getSimulationContext().getWorldData() == null
                ? null
                : lastResult.getSimulationContext().getWorldData().getPistonPushes();
    }

    public static Snapshot capture(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        PistonPushes lastPush = lastPushes(lastResult);
        PistonPushes currentPush = context.getWorldData().getPistonPushes();

        SimpleCollisionBox lastPiston = reportsPistonPassOnce(player)
                ? emptyBox()
                : scalePistonPushForStuckSpeedTarget(push(lastPush, true), context);
        SimpleCollisionBox lastShulker =
                present(lastPush, false) && !reportsShulkerStepOnce(player) ? push(lastPush, false) : emptyBox();
        // Minecraft#tick runs ClientLevel#tickEntities, then ClientLevel#tickBlockEntities,
        // and only after that sends ServerboundClientTickEndPacket. Cult's
        // CompensatedWorld already phases 1.21.5+ piston boxes to that tick-end
        // boundary before exposing them through WorldData#getPistonPushes(), so
        // the current envelope here is the exact shove visible to the packet
        // presently under prediction, not a future block-entity phase.
        SimpleCollisionBox currentPiston = scalePistonPushForStuckSpeedTarget(push(currentPush, true), context);
        // A packet carries the shulker box block shoves its own WorldData holds and no other packet's.
        SimpleCollisionBox currentShulker = push(currentPush, false);
        if (currentPush != null && !currentPush.getShulkerBoxPush().isEmpty())
            currentShulker.union(currentPush.getShulkerBoxPush());

        SimpleCollisionBox combined = null;
        combined = union(combined, lastPiston);
        combined = union(combined, lastShulker);
        combined = union(combined, currentPiston);
        combined = union(combined, currentShulker);
        if (combined == null) {
            combined = emptyBox();
        }

        return new Snapshot(
                lastPiston,
                lastShulker,
                currentPiston,
                currentShulker,
                combined,
                multiplyEnvelope(combined, context.getLastStuckSpeed()));
    }

    /**
     * Where a piston pass leaves the client and the starts of the travel after it, and the blocks that travel ends at: -1 or 1 for the
     * side of the axis, 2 for both sides and 0 for none.
     */
    public record ShoveEnd(Vec3 position, SimpleCollisionBox starts, int blockX, int blockZ) {
        public boolean atBlock() {
            return blockX != 0 || blockZ != 0;
        }
    }

    /**
     * {@code starts} where the computed piston pass before the travel leaves them: Entity#move with MoverType.PISTON
     * moves the position alone, so the key input points from there. Where the travel ends at a block, Entity#collide
     * cut the input toward it.
     */
    public static ShoveEnd afterShove(
            CultPlayer player, PredictionResult result, PredictionResult lastResult, SimpleCollisionBox starts) {
        SimulationContext context = result.getSimulationContext();
        ShoveEnd unshoved = new ShoveEnd(context.getStart(), starts, 0, 0);
        MovementTrace trace = result.getValidMovements().getClosestTrace();
        if (trace == null || trace.collisionBaseOffset().horizontalDistanceSqr() == 0.0D) return unshoved;
        CompensatedWorldPistons pistons = player.compensatedWorld.pistons;
        if (pistons.reportsAfterBlockEntities()) return beforeShove(player, context, trace, starts, unshoved);
        Vec3 shove = pistons.unreportedMovement(context.getStart());
        if (shove == null || pistons.mayHaveMetEntity(context.getStart())) return unshoved;
        Snapshot snapshot = capture(player, context, lastResult);
        if (!snapshot.lastShulkerTargetEnvelope().isEmpty()
                || !snapshot.currentShulkerTargetEnvelope().isEmpty()) return unshoved;
        // The target is in the scale of the stuck speed, which MoverType.PISTON is not multiplied by.
        double scale = context.getTargetScalarHoriz();
        SimpleCollisionBox shoved = starts.copy().offset(shove.x * scale, 0.0D, shove.z * scale);
        Vec3 moved = context.getPacketMovement();
        // Where the pose is swimming ReportedKeyInput#travelInputsFrom takes the client as crawling or not.
        Pose pose = context.getPose() == Pose.SWIMMING ? Pose.STANDING : context.getPose();
        SimpleCollisionBox end = GetBoundingBox.getBoundingBoxFromPosAndSize(
                context.getStart().x + moved.x,
                context.getStart().y + moved.y,
                context.getStart().z + moved.z,
                pose.width * context.getScale(),
                pose.height * context.getScale());
        return new ShoveEnd(
                context.getStart().add(shove),
                shoved,
                side(meets(player, end, -TOUCH, 0.0D), meets(player, end, TOUCH, 0.0D)),
                side(meets(player, end, 0.0D, -TOUCH), meets(player, end, 0.0D, TOUCH)));
    }

    /**
     * The travel of a client that reports after block entities: it starts where the client reported, and the shove of
     * {@code trace} follows it. The blocks are the ones at the travel's end, which the shove may have left.
     * {@code unshoved} where no block ends the travel.
     */
    private static ShoveEnd beforeShove(
            CultPlayer player,
            SimulationContext context,
            MovementTrace trace,
            SimpleCollisionBox starts,
            ShoveEnd unshoved) {
        Vec3 stuck = context.getLastStuckSpeed();
        if (stuck.x != 1.0D || stuck.z != 1.0D || !pushesFollowTravel(player, context.getWorldData().getPistonPushes()))
            return unshoved;
        Vec3 shove = trace.collisionBaseOffset();
        Vec3 travelled = context.getPacketMovement().subtract(shove);
        SimpleCollisionBox end = context.getFromActualPose().copy().offset(travelled.x, travelled.y, travelled.z);
        ShoveEnd before = new ShoveEnd(
                context.getStart(),
                starts.copy().offset(shove.x, 0.0D, shove.z),
                side(meets(player, end, -TOUCH, 0.0D), meets(player, end, TOUCH, 0.0D)),
                side(meets(player, end, 0.0D, -TOUCH), meets(player, end, 0.0D, TOUCH)));
        return before.atBlock() ? before : unshoved;
    }

    private static int side(boolean negative, boolean positive) {
        return negative && positive ? 2 : positive ? 1 : negative ? -1 : 0;
    }

    private static SimpleCollisionBox push(PistonPushes pushes, boolean piston) {
        if (pushes == null) {
            return emptyBox();
        }
        SimpleCollisionBox box = piston ? pushes.getPistonPush() : pushes.getShulkerPush();
        return box == null ? emptyBox() : box.copy();
    }

    private static SimpleCollisionBox scalePistonPushForStuckSpeedTarget(
            SimpleCollisionBox push, SimulationContext context) {
        if (push.isEmpty()) {
            return push;
        }

        // MCP-Reborn PistonMovingBlockEntity#moveEntityByPiston calls
        // Entity#move(MoverType.PISTON), and Entity#move explicitly does not
        // apply stuckSpeedMultiplier for MoverType.PISTON. Since
        // SimulationContext#target is divided by the last stuck-speed multiplier,
        // piston displacement must be expressed in that same pre-stuck space.
        double horizontalScalar = context.getTargetScalarHoriz();
        double verticalScalar = context.getTargetScalarVert();
        push.minX *= horizontalScalar;
        push.maxX *= horizontalScalar;
        push.minY *= verticalScalar;
        push.maxY *= verticalScalar;
        push.minZ *= horizontalScalar;
        push.maxZ *= horizontalScalar;
        return push.sort();
    }

    private static SimpleCollisionBox union(SimpleCollisionBox expanded, SimpleCollisionBox next) {
        if (next.isEmpty()) {
            return expanded;
        }
        return expanded == null ? next.copy() : expanded.union(next);
    }

    private static SimpleCollisionBox multiplyEnvelope(SimpleCollisionBox box, Vec3 scale) {
        if (box.isEmpty()) {
            return emptyBox();
        }

        double minX = box.minX * scale.x;
        double maxX = box.maxX * scale.x;
        double minY = box.minY * scale.y;
        double maxY = box.maxY * scale.y;
        double minZ = box.minZ * scale.z;
        double maxZ = box.maxZ * scale.z;

        return new SimpleCollisionBox(
                Math.min(minX, maxX),
                Math.min(minY, maxY),
                Math.min(minZ, maxZ),
                Math.max(minX, maxX),
                Math.max(minY, maxY),
                Math.max(minZ, maxZ));
    }

    private static SimpleCollisionBox emptyBox() {
        return new SimpleCollisionBox();
    }

    public static String formatBox(SimpleCollisionBox box) {
        if (box.isEmpty()) {
            return "empty";
        }
        return "x=[" + format(box.minX) + "," + format(box.maxX) + "]"
                + " y=[" + format(box.minY) + "," + format(box.maxY) + "]"
                + " z=[" + format(box.minZ) + "," + format(box.maxZ) + "]";
    }

    public static String formatVector(Vec3 vector) {
        return format(vector.x) + " " + format(vector.y) + " " + format(vector.z);
    }

    private static String format(double value) {
        return NumFormatter.formatNumberStandard(value).trim();
    }

    public record Snapshot(
            SimpleCollisionBox lastPistonTargetEnvelope,
            SimpleCollisionBox lastShulkerTargetEnvelope,
            SimpleCollisionBox currentPistonTargetEnvelope,
            SimpleCollisionBox currentShulkerTargetEnvelope,
            SimpleCollisionBox combinedTargetEnvelope,
            SimpleCollisionBox combinedClientPositionOnlyEnvelope) {
        public boolean hasExternalMove() {
            return !combinedTargetEnvelope.isEmpty();
        }

        public Vec3 maxAbsTargetDelta() {
            return maxAbs(combinedTargetEnvelope);
        }

        public Vec3 maxAbsClientPositionOnlyDelta() {
            return maxAbs(combinedClientPositionOnlyEnvelope);
        }

        public SimpleCollisionBox combinedTargetEnvelopeCopy() {
            return combinedTargetEnvelope.copy();
        }

        private Vec3 maxAbs(SimpleCollisionBox box) {
            if (box.isEmpty()) {
                return Vec3.ZERO;
            }
            return new Vec3(
                    Math.max(Math.abs(box.minX), Math.abs(box.maxX)),
                    Math.max(Math.abs(box.minY), Math.abs(box.maxY)),
                    Math.max(Math.abs(box.minZ), Math.abs(box.maxZ)));
        }
    }
}
