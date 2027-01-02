package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.BlockTags;
import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.blocksim.engine.shapes.VoxelShape;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.runner.PredictionScratch;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.SwimSpaceShift;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.InsideBlockEffectScan;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** 26.1/26.2 Entity#checkInsideBlocks and the movement-affecting block callbacks. */
public final class JavaInsideBlockEffects {
    private JavaInsideBlockEffects() {}

    public record State(double fallDistance, Vec3 velocity, Vec3 stuckSpeed) {}

    /**
     * The velocity-independent bounds of one move's inside-block pass. Without {@code callbacks} no block of the pass
     * changes movement, and the scan holds only blocks a {@link JavaFallDistance.BlockPass} reads.
     */
    public record Scan(
            PacketEntity actor,
            Vec3 end,
            SimpleCollisionBox from,
            SimpleCollisionBox to,
            Vec3 movement,
            Vec3 originalMovement,
            boolean callbacks) {}

    /** Scan each possible pose, tracked first. A fluid hop needs the end box even without block callbacks. */
    public static List<Scan> scans(CultPlayer player, PredictionResult result, Vec3 movement, boolean probeHop) {
        Scan tracked = scan(player, result, movement, null, probeHop);
        Pose otherPose = result.getSimulationContext().getOtherPose();
        Scan other = otherPose == null ? null : scan(player, result, movement, otherPose, probeHop);
        return other == null ? Collections.singletonList(tracked) : Arrays.asList(tracked, other);
    }

    /**
     * Outside a hop probe, returns {@code null} when no block can change the velocity or, from 26.4,
     * the fall distance of this move in the given pose (null for the tracked pose).
     */
    private static Scan scan(
            CultPlayer player, PredictionResult result, Vec3 movement, Pose otherPose, boolean probeHop) {
        var context = result.getSimulationContext();
        PacketEntity actor =
                context.getVehicle() == null ? context.getEntities().getSelf() : context.getVehicle();
        if (actor.isDead || player.gamemode == GameMode.SPECTATOR) return null;
        Vec3 start = context.getStart();
        double endX = start.x + movement.x;
        double endY = start.y + movement.y;
        double endZ = start.z + movement.z;
        // PistonMovingBlockEntity applied the shove's block effects and removed its movement record.
        // The reported end includes that shove, but the travel scan starts where the shove ended.
        Vec3 shove = context.getPistonShoveBeforeTravel();
        if (shove != null) movement = movement.subtract(shove);
        Vec3 contextEnd = context.getEnd();
        PredictionScratch scratch = PredictionScratch.of(player);
        SimpleCollisionBox box = scratch == null ? new SimpleCollisionBox() : scratch.insideTo;
        SimpleCollisionBox to = (otherPose == null ? context.getToActualPose(box) : context.getToPose(box, otherPose))
                .offset(endX + -contextEnd.x, endY + -contextEnd.y, endZ + -contextEnd.z);
        SimpleCollisionBox from = (scratch == null ? new SimpleCollisionBox() : scratch.insideFrom)
                .set(to)
                .offset(movement.x * -1.0, movement.y * -1.0, movement.z * -1.0);
        boolean callbacks = InsideBlockEffectScan.mayHaveEffects(player, from, to, false);
        // The pass of a 26.4 client also reads the fluids and fall-resetting blocks it sweeps.
        if (!probeHop
                && !callbacks
                && !(JavaFallDistance.fallsInBlockPass(context.getVersion())
                        && InsideBlockEffectScan.mayAffectFall(player, from, to))) return null;
        return new Scan(
                actor,
                new Vec3(endX, endY, endZ),
                from.copy(),
                to.copy(),
                movement,
                attemptedMovement(result),
                callbacks);
    }

    /**
     * Entity#applyEffectsFromBlocks after a tick whose Entity#move recorded no movement: the single pass from
     * oldPosition to position, both at {@code result}'s end in the actual pose, applied to {@code fallDistance} and
     * {@code velocity}.
     */
    public static State atRest(CultPlayer player, PredictionResult result, double fallDistance, Vec3 velocity) {
        var context = result.getSimulationContext();
        PacketEntity actor =
                context.getVehicle() == null ? context.getEntities().getSelf() : context.getVehicle();
        if (actor.isDead || player.gamemode == GameMode.SPECTATOR) return new State(fallDistance, velocity, null);
        SimpleCollisionBox to = context.getToActualPose(new SimpleCollisionBox());
        SimpleCollisionBox from = to.copy();
        // Entity#applyEffectsFromBlocks reads the ClientLevel, which holds the predictions the server never got.
        boolean clientLevel = player.compensatedWorld.holdsClientOnly()
                && player.compensatedWorld.showClientLevel(to.copy().inflate(1.0, 1.0, 1.0));
        try {
            if (!InsideBlockEffectScan.mayHaveEffects(player, from, to, false))
                return new State(fallDistance, velocity, null);
            Scan scan = new Scan(actor, context.getEnd(), from, to, Vec3.ZERO, null, true);
            return resolve(player, result, scan, fallDistance, velocity, false, null);
        } finally {
            if (clientLevel) player.compensatedWorld.setClientOnlyView(false);
        }
    }

    /** The box holding every block {@link #scans}, {@link #resolve} and {@link #travelFall} read for {@code movement}. */
    public static SimpleCollisionBox reach(PredictionResult result, Vec3 movement) {
        var context = result.getSimulationContext();
        Vec3 start = context.getStart();
        Vec3 contextEnd = context.getEnd();
        SimpleCollisionBox to = context.getToActualPose(new SimpleCollisionBox());
        Pose otherPose = context.getOtherPose();
        if (otherPose != null) to.union(context.getToPose(new SimpleCollisionBox(), otherPose));
        to.offset(
                start.x + movement.x - contextEnd.x,
                start.y + movement.y - contextEnd.y,
                start.z + movement.z - contextEnd.z);
        return to.copy()
                .offset(movement.x * -1.0, movement.y * -1.0, movement.z * -1.0)
                .union(to)
                .inflate(1.0, 1.0, 1.0);
    }

    /** The actor tick's Entity#applyEffectsFromBlocks passes after the move {@code moved} of {@code result}. */
    public static State resolve(
            CultPlayer player, PredictionResult result, Scan scan, JavaFallDistance.Moved moved, Vec3 velocity) {
        return resolve(player, result, scan, moved, velocity, travelFall(player, result, moved));
    }

    /** {@link #resolve} with the first pass's fall bookkeeping {@code fall}, null before 26.4. */
    public static State resolve(
            CultPlayer player,
            PredictionResult result,
            Scan scan,
            JavaFallDistance.Moved moved,
            Vec3 velocity,
            JavaFallDistance.BlockPass fall) {
        return resolve(player, result, scan, moved.fallDistance(), velocity, moved.landed(), fall);
    }

    /**
     * The fall bookkeeping of the travel's pass from 26.4, with the fluids Entity#baseTick found. Null before 26.4,
     * and for an actor Entity#isAffectedByBlocks leaves out of the pass.
     */
    public static JavaFallDistance.BlockPass travelFall(
            CultPlayer player, PredictionResult result, JavaFallDistance.Moved moved) {
        SimulationContext context = result.getSimulationContext();
        if (!JavaFallDistance.fallsInBlockPass(context.getVersion())) return null;
        PacketEntity actor =
                context.getVehicle() == null ? context.getEntities().getSelf() : context.getVehicle();
        if (actor.isDead || player.gamemode == GameMode.SPECTATOR) return null;
        Vec3 start = context.getStart();
        return JavaFallDistance.BlockPass.of(
                start,
                start.add(moved.movement()),
                context.getWorldData().getInWater().determinePessimistically(),
                context.getWorldData().getInLava().determinePessimistically());
    }

    private static State resolve(
            CultPlayer player,
            PredictionResult result,
            Scan scan,
            double distance,
            Vec3 velocity,
            boolean landed,
            JavaFallDistance.BlockPass fall) {
        var context = result.getSimulationContext();
        if (scan == null) {
            if (fall == null) return new State(distance, velocity, null);
            PacketEntity actor =
                    context.getVehicle() == null ? context.getEntities().getSelf() : context.getVehicle();
            return new State(fall.finish(actor, distance, landed, velocity.y), velocity, null);
        }
        // A scan without callbacks holds only what the fall bookkeeping reads, which a settled one ignores.
        if (!scan.callbacks() && (fall == null || fall.settled(distance)))
            return new State(
                    fall == null ? distance : fall.finish(scan.actor(), distance, landed, velocity.y), velocity, null);
        Vec3 originalMovement = axisOrderMovement(
                zeroesCollidedAxes(player, context), scan.originalMovement(), scan.movement(), velocity);
        State[] current = {new State(distance, velocity, null)};
        PacketEntity actor = scan.actor();
        Vec3 end = scan.end();
        SimpleCollisionBox to = scan.to();
        SimpleCollisionBox from = scan.from();
        boolean living = actor.isLivingEntity();
        boolean stuckAllowed = context.getVehicle() != null || !player.isFlying;
        boolean powderAllowed = !living
                || BlockIds.is(
                        player.compensatedWorld.getBlockStateIdAt(BlockPos.containing(end.x, end.y, end.z)),
                        BlockIds.POWDER_SNOW);
        // AbstractBoat#tick invokes applyEffectsFromBlocks twice. The second pass
        // has no recorded axis-dependent movement and uses oldPosition -> position.
        int passes = actor.isBoat() ? 2 : 1;
        for (int pass = 0; pass < passes; pass++) {
            // Only the first pass of an actor tick accumulates: AbstractBoat#tick's second one does not, and its
            // Entity#checkInsideBlocks still runs Entity#onInsideBlock, which resets.
            JavaFallDistance.BlockPass falls = pass == 0 ? fall : null;
            Collisions.visitInsideBlocks26Dot2(
                    from, to, pass == 0 ? originalMovement : null, (segmentFrom, segmentTo, pos, precise) -> {
                        int block = player.compensatedWorld.getBlockStateIdAt(pos);
                        int effects = InsideBlockEffectScan.effects(block);
                        boolean resetting = fall != null && BlockTags.FALL_DAMAGE_RESETTING.test(block);
                        boolean fluid = falls != null && falls.sweepsFluid(player, segmentFrom, segmentTo, pos, block);
                        if (effects == 0) {
                            // BlockBehaviour#getEntityInsideCollisionShape is the full cube, and no other callback
                            // moves.
                            if (resetting && JavaFallDistance.BlockPass.centerPasses(segmentFrom, segmentTo, pos)) {
                                State state = current[0];
                                current[0] = new State(0, state.velocity(), state.stuckSpeed());
                            }
                            return resetting || fluid;
                        }
                        boolean powder = (effects & InsideBlockEffectScan.POWDER) != 0;
                        boolean web = (effects & InsideBlockEffectScan.WEB) != 0;
                        boolean berry = (effects & InsideBlockEffectScan.BERRY) != 0;
                        boolean honey = (effects & InsideBlockEffectScan.HONEY) != 0;
                        boolean bubble = (effects & InsideBlockEffectScan.BUBBLE) != 0;
                        VoxelShape shape = powder
                                ? JavaCollisionState.of(player, actor, current[0].fallDistance())
                                        .powderSnowShape(pos.getY(), end.y)
                                : Shapes.block();
                        if (shape.isEmpty()) shape = Shapes.block(); // PowderSnowBlock#getEntityInsideCollisionShape
                        boolean inside = shape == Shapes.block() || intersects(segmentFrom, segmentTo, shape, pos);
                        if (!inside) return fluid;
                        State state = current[0];
                        Vec3 speed = null;
                        if (stuckAllowed) {
                            if (powder && powderAllowed) speed = new Vec3(0.9F, 1.5, 0.9F);
                            if (web) speed = Collisions.getCobwebStuckSpeed(player);
                            if (berry && actor.type != EntityTypeIds.FOX && actor.type != EntityTypeIds.BEE)
                                speed = Collisions.getSweetBerryBushStuckSpeed(living);
                        }
                        if (speed != null) state = new State(0, state.velocity(), speed);
                        if (honey && slides(end, pos, to.maxX - to.minX, landed, state.velocity().y)) {
                            state = new State(0, slideVelocity(state.velocity()), state.stuckSpeed());
                        }
                        if (bubble && precise && (context.getVehicle() != null || !player.isFlying)) {
                            int above = player.compensatedWorld.getBlockStateIdAt(pos.above());
                            boolean surface = player.compensatedWorld
                                            .geometry()
                                            .collision(above, pos)
                                            .isEmpty()
                                    && ClientFluidQueries.modelFluid(above).isEmpty();
                            // AbstractBoat overrides the surface callback without changing client velocity.
                            if (!surface || !actor.isBoat()) {
                                state = bubble(state, surface, BlockProps.DRAG.booleanValue(block));
                            }
                        }
                        // Entity#onInsideBlock follows the block's own entityInside.
                        if (resetting && JavaFallDistance.BlockPass.centerPasses(segmentFrom, segmentTo, pos))
                            state = new State(0, state.velocity(), state.stuckSpeed());
                        current[0] = state;
                        return true;
                    });
            if (falls != null) {
                State state = current[0];
                current[0] = new State(
                        falls.finish(actor, state.fallDistance(), landed, state.velocity().y),
                        state.velocity(),
                        state.stuckSpeed());
            }
        }
        return current[0];
    }

    /**
     * SlimeBlock#stepOn, which Entity#applyEffectsFromBlocks runs before the inside-block callbacks when Entity#move
     * left the actor on the ground ({@link JavaFallDistance#collidesBelow}): below 0.1 vertical speed it scales the
     * carried horizontal velocity by 0.4 + |y| * 0.2, ahead of the next tick's LivingEntity#aiStep movement threshold
     * and ridden input.
     */
    public static Vec3 stepOn(CultPlayer player, PredictionResult result, JavaFallDistance.Moved moved, Vec3 velocity) {
        SimulationContext context = result.getSimulationContext();
        if (!carriesStepOn(player, context)
                || !BlockIds.is(context.getWorldData().getOnBlock(), BlockIds.SLIME_BLOCK)
                // Entity#isSteppingCarefully: the client's shift key, or the vehicle's shared crouching flag.
                || (context.getVehicle() == null
                        ? context.isSneaking()
                        : (context.getVehicle().actionSharedFlags & 2) != 0)
                || !JavaFallDistance.collidesBelow(requestedY(player, result, moved), moved)) return velocity;
        double absDeltaY = Math.abs(velocity.y);
        if (absDeltaY >= 0.1) return velocity;
        double scale = 0.4 + absDeltaY * 0.2;
        return velocity.multiply(scale, 1.0, scale);
    }

    /**
     * The y Entity#move requests. LivingEntity#aiStep adds no jumpInLiquid without the jump key, so the delta of a client
     * that reports none holds no part of {@link SwimSpaceShift}'s rise, and a floor under it is a collision below.
     */
    private static double requestedY(CultPlayer player, PredictionResult result, JavaFallDistance.Moved moved) {
        var trace = result.getValidMovements().getClosestTrace();
        if (trace.preCollisionMovement() instanceof PredVector requested
                && requested.hasReason(SwimSpaceShift.REASON)
                && VelocityTransformer.reportsJumping(player, result.getSimulationContext())
                && !player.packetStateData.knownInput.jump()
                && moved.movement().y <= 0.0D
                // LivingEntity#aiStep zeroes a smaller y before the move.
                && trace.preCollisionVelocity().y <= -0.003D) return trace.preCollisionVelocity().y;
        return attemptedMovement(result).y;
    }

    /**
     * Whether the velocity carried out of {@code context}'s move holds {@link #stepOn}: a Java client's own or its
     * living vehicle's.
     */
    public static boolean carriesStepOn(CultPlayer player, SimulationContext context) {
        return !player.isBedrockMovement()
                && JavaMovementEngine.contextUsesExactEffects(context)
                && (context.getVehicle() == null || context.getVehicle().isLivingEntity());
    }

    /**
     * Entity#move's recorded delta for Direction#axisStepOrder: the selected velocity plus the accepted
     * LivingEntity#moveRelative input, stuck-scaled, before collision.
     */
    static Vec3 attemptedMovement(PredictionResult result) {
        var trace = result.getValidMovements().getClosestTrace();
        Vec3 input = result.getLegacyLikePredictionVector().subtract(result.getAcceptedClosestToTarget());
        Vec3 stuck = trace.position().collisionStuckSpeedMultiplier(result.getSimulationContext());
        return trace.preCollisionMovement().add(input.multiply(stuck));
    }

    /**
     * The movement whose {@code Direction#axisStepOrder} Entity#checkInsideBlocks replays for the move that leaves
     * {@code carry}. When Entity#move leaves a collided horizontal axis's deltaMovement at zero, a carry with both
     * horizontal axes nonzero comes from a move that collided on neither and recorded the {@code moved} delta. A
     * carry ordered unlike the moved delta did not come from that recorded move and keeps the attempted order.
     */
    static Vec3 axisOrderMovement(boolean zeroesCollidedAxes, Vec3 attempted, Vec3 moved, Vec3 carry) {
        if (attempted == null
                || !zeroesCollidedAxes
                || carry.x == 0.0
                || carry.z == 0.0
                || xStepsLast(carry) != xStepsLast(moved)) return attempted;
        return new Vec3(moved.x, attempted.y, moved.z);
    }

    /**
     * 1.21.11 Entity#move zeroes a collided horizontal axis; from 26.2 Entity#restituteMovementAfterCollisions sets it
     * to -v * bounciness, zero when the bounciness attribute is zero or a player not riding is sneaking.
     */
    private static boolean zeroesCollidedAxes(CultPlayer player, SimulationContext context) {
        return player.getClientVersion().isOlderThan(ClientVersion.V_26_2)
                || context.getVehicle() == null && context.isSneaking()
                || player.compensatedEntities.getEntityInControl().bounciness == 0.0;
    }

    /** Direction#axisStepOrder: YZX when |x| < |z|, else YXZ. */
    private static boolean xStepsLast(Vec3 movement) {
        return Math.abs(movement.x) < Math.abs(movement.z);
    }

    static boolean intersects(SimpleCollisionBox from, SimpleCollisionBox to, VoxelShape shape, BlockPos pos) {
        SimpleCollisionBox box =
                SimpleCollisionBox.between(from.minX, from.minY, from.minZ, from.maxX, from.maxY, from.maxZ);
        return box.collidedAlongVector(
                new Vec3(to.minX - from.minX, to.minY - from.minY, to.minZ - from.minZ),
                NativeBlockCollisionHelper.toBoxes(shape.move(pos.getX(), pos.getY(), pos.getZ())));
    }

    static boolean slides(Vec3 end, BlockPos pos, double width, boolean landed, double velocityY) {
        return !landed
                && end.y <= pos.getY() + 0.9375 - 1.0E-7
                && oldDeltaY(velocityY) < -0.08
                && (Math.abs(pos.getX() + 0.5 - end.x) + 1.0E-7 > 0.4375 + width / 2
                        || Math.abs(pos.getZ() + 0.5 - end.z) + 1.0E-7 > 0.4375 + width / 2);
    }

    private static double oldDeltaY(double y) {
        return y / 0.98F + 0.08;
    }

    static Vec3 slideVelocity(Vec3 velocity) {
        double scale = oldDeltaY(velocity.y) < -0.13 ? -0.05 / oldDeltaY(velocity.y) : 1;
        return new Vec3(velocity.x * scale, (-0.05 - 0.08) * 0.98F, velocity.z * scale);
    }

    static State bubble(State state, boolean surface, boolean down) {
        double y = down
                ? Math.max(surface ? -0.9 : -0.3, state.velocity().y - 0.03)
                : Math.min(surface ? 1.8 : 0.7, state.velocity().y + (surface ? 0.1 : 0.06));
        return new State(
                surface ? state.fallDistance() : 0,
                new Vec3(state.velocity().x, y, state.velocity().z),
                state.stuckSpeed());
    }
}
