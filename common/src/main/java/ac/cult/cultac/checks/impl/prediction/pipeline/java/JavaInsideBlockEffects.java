package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.BlockTags;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.blocksim.engine.shapes.VoxelShape;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.BoatTransform;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.InsideBlockEffectScan;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import ac.cult.cultac.utils.nmsutil.VelocityCandidates;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;

/** Java Entity#checkInsideBlocks and the movement-affecting block callbacks. */
public final class JavaInsideBlockEffects {
    private JavaInsideBlockEffects() {}

    public record State(double fallDistance, Vec3 velocity, Vec3 stuckSpeed, boolean powderContact) {
        public State(double fallDistance, Vec3 velocity, Vec3 stuckSpeed) {
            this(fallDistance, velocity, stuckSpeed, false);
        }
    }

    /** handleRelativeFrictionAndCalculateMovement's powder branch, separate from onClimbable's ladder clamp. */
    public static boolean canClimbPowderSnow(CultPlayer player, SimulationContext context, Vec3 end) {
        PacketEntity actor = context.getVehicle() == null ? player.compensatedEntities.getSelf() : context.getVehicle();
        if (!JavaCollisionState.walksOnPowderSnow(player, actor)) return false;
        if (context.getVersion().isOlderThan(ClientVersion.V_1_21_5))
            return BlockIds.is(
                    player.compensatedWorld.getBlockStateIdAt(BlockPos.containing(end.x, end.y, end.z)),
                    BlockIds.POWDER_SNOW);
        // Entity#baseTick copies the preceding callbacks' flag, then clears the current contact flag.
        return context.getProfileCarry() instanceof JavaPredictionCarry carry
                && carry.actor() == actor
                && carry.powderContact();
    }

    /**
     * The velocity-independent bounds of an actor tick's inside-block passes. The first consumes
     * Entity#movementThisTick: the movements recorded earlier in the tick, then the scanned move from {@code from}
     * with {@code originalMovement}'s axis order. AbstractBoat#tick's second pass finds that queue empty and sweeps
     * from {@code oldFrom}, the box at Entity#oldPosition, to {@code to} without axis steps. {@code movement} is the
     * delta the scanned move covered, or null when it is not known. Without {@code callbacks} no block of the passes
     * changes movement, and the scan holds only blocks a {@link JavaFallDistance.BlockPass} reads.
     */
    public record Scan(
            PacketEntity actor,
            Vec3 end,
            SimpleCollisionBox from,
            SimpleCollisionBox to,
            Vec3 movement,
            Vec3 originalMovement,
            List<Segment> recordedBefore,
            SimpleCollisionBox oldFrom,
            boolean callbacks) {}

    /** A recorded movement's boxes, with the scan's dimensions. */
    public record Segment(SimpleCollisionBox from, SimpleCollisionBox to, Vec3 originalMovement) {}

    /** One Entity#move's recorded movement: its positions and the delta collision started from. */
    public record RecordedMove(Vec3 from, Vec3 to, Vec3 delta) {}

    /**
     * Returns {@code null} when no block of the pass can change a velocity or, from 26.4, the fall distance resolved
     * for this move.
     */
    public static Scan scan(CultPlayer player, PredictionResult result, Vec3 movement) {
        var context = result.getSimulationContext();
        Vec3 start = context.getStart();
        return travelScan(
                player, context, start, recordedStart(result), start.add(movement), attemptedMovement(result));
    }

    /** The box holding every block {@link #scan} and the travel's block effects read for {@code movement}. */
    public static SimpleCollisionBox reach(PredictionResult result, Vec3 movement) {
        var context = result.getSimulationContext();
        Vec3 start = context.getStart();
        Vec3 contextEnd = context.getEnd();
        SimpleCollisionBox to = context.getToActualPose(new SimpleCollisionBox())
                .offset(
                        start.x + movement.x - contextEnd.x,
                        start.y + movement.y - contextEnd.y,
                        start.z + movement.z - contextEnd.z);
        return to.copy()
                .offset(-movement.x, -movement.y, -movement.z)
                .union(to)
                .inflate(1.0, 1.0, 1.0);
    }

    /**
     * Where the travel's Entity#move began and recorded its movement from: the tick start, or where
     * AbstractBoat#floatBoat's water-entry setPos left the boat. Null when it recorded none: Entity#move records
     * movements from 1.21.5, and its setPos guard skips a move that collision shortened to nothing.
     */
    private static Vec3 recordedStart(PredictionResult result) {
        SimulationContext context = result.getSimulationContext();
        if (context.getVersion().isOlderThan(ClientVersion.V_1_21_5)) return null;
        if (result.getCollideAxisData() instanceof JavaMoveCollision move && !move.recordsMovement()) return null;
        PacketEntity vehicle = context.getVehicle();
        if (vehicle == null || !vehicle.isBoat()) return context.getStart();
        double snap = BoatTransform.setPosBeforeMove(
                context, result.getValidMovements().getClosestTrace());
        return snap == 0 ? context.getStart() : context.getStart().add(0, snap, 0);
    }

    /**
     * The travel's LivingEntity#aiStep pass. From 1.21.5 Entity#applyEffectsFromBlocks replays every movement
     * Entity#move recorded this tick, so it starts with {@link SimulationContext#getMovesBeforeTravel}.
     */
    public static Scan travelScan(
            CultPlayer player, SimulationContext context, Vec3 start, Vec3 end, Vec3 originalMovement) {
        return travelScan(player, context, start, start, end, originalMovement);
    }

    /**
     * {@link #travelScan} for an actor tick whose Entity#move need not begin at its Entity#oldPosition
     * {@code oldPosition}. {@code moveStart} is where that move began and recorded its movement from, after any setPos
     * before it such as AbstractBoat#floatBoat's water-entry snap, or null when it recorded none: its pass then falls
     * back to oldPosition, as AbstractBoat#tick's second pass always does.
     */
    public static Scan travelScan(
            CultPlayer player,
            SimulationContext context,
            Vec3 oldPosition,
            Vec3 moveStart,
            Vec3 end,
            Vec3 originalMovement) {
        return scan(
                player, context, oldPosition, moveStart, end, originalMovement, null, context.getMovesBeforeTravel());
    }

    /** The separate applyEffectsFromBlocks(from, to) pass of a piston's shove has no axis-order delta. */
    public static Scan scan(CultPlayer player, SimulationContext context, Vec3 start, Vec3 end, Vec3 originalMovement) {
        return scan(player, context, start, end, originalMovement, null);
    }

    /** A late block-entity callback uses the pose Player#updatePlayerPose left after travel. */
    public static Scan scan(
            CultPlayer player, SimulationContext context, Vec3 start, Vec3 end, Vec3 originalMovement, Pose pose) {
        return scan(player, context, start, end, originalMovement, pose, List.of());
    }

    /** {@link #scan(CultPlayer, SimulationContext, Vec3, Vec3, Vec3, Pose)} after the movements recorded before it. */
    public static Scan scan(
            CultPlayer player,
            SimulationContext context,
            Vec3 start,
            Vec3 end,
            Vec3 originalMovement,
            Pose pose,
            List<RecordedMove> recordedBefore) {
        return scan(player, context, start, start, end, originalMovement, pose, recordedBefore);
    }

    private static Scan scan(
            CultPlayer player,
            SimulationContext context,
            Vec3 oldPosition,
            Vec3 moveStart,
            Vec3 end,
            Vec3 originalMovement,
            Pose pose,
            List<RecordedMove> recordedBefore) {
        PacketEntity actor =
                context.getVehicle() == null ? context.getEntities().getSelf() : context.getVehicle();
        if (!actor.actionAlive || player.gamemode == GameMode.SPECTATOR) return null;
        SimpleCollisionBox to = pose == null || context.getVehicle() != null
                ? context.getToActualPose().offset(end.subtract(context.getEnd()))
                : boxAt(context, pose, end);
        SimpleCollisionBox oldFrom = to.copy().offset(oldPosition.subtract(end));
        // Entity#applyEffectsFromBlocks sweeps oldPosition -> position without axis steps when nothing was recorded.
        SimpleCollisionBox from = moveStart == null || moveStart.equals(oldPosition)
                ? oldFrom
                : to.copy().offset(moveStart.subtract(end));
        List<Segment> segments = recordedBefore.isEmpty() ? List.of() : new ArrayList<>(recordedBefore.size());
        // Entity#checkInsideBlocks makes each movement's boxes at its own positions, with the scan's dimensions.
        Pose dimensions = context.getVehicle() == null ? pose : null;
        for (RecordedMove move : recordedBefore)
            segments.add(new Segment(
                    boxAt(context, dimensions, move.from()), boxAt(context, dimensions, move.to()), move.delta()));
        return scan(
                player,
                actor,
                end,
                from,
                to,
                moveStart == null ? null : end.subtract(moveStart),
                moveStart == null ? null : originalMovement,
                segments,
                oldFrom);
    }

    private static SimpleCollisionBox boxAt(SimulationContext context, Pose pose, Vec3 position) {
        if (pose == null) return context.getActualPoseAt(position);
        return GetBoundingBox.getBoundingBoxFromPosAndSize(
                position.x, position.y, position.z, pose.width * context.getScale(), pose.height * context.getScale());
    }

    /** Entity#applyEffectsFromBlocks for an explicit actor, independent of the local player's abilities and pose. */
    public static Scan scan(
            CultPlayer player,
            PacketEntity actor,
            Vec3 end,
            SimpleCollisionBox from,
            SimpleCollisionBox to,
            Vec3 originalMovement) {
        return scan(player, actor, end, from, to, null, originalMovement, List.of(), from);
    }

    private static Scan scan(
            CultPlayer player,
            PacketEntity actor,
            Vec3 end,
            SimpleCollisionBox from,
            SimpleCollisionBox to,
            Vec3 movement,
            Vec3 originalMovement,
            List<Segment> recordedBefore,
            SimpleCollisionBox oldFrom) {
        // Entity#checkInsideBlocks stops at !isAlive(): the DATA_HEALTH_ID the client has handled, which
        // LivingEntity#isImmobile also reads. SET_HEALTH's leading ping, which sets isDead, does not prove it.
        if (!actor.actionAlive) return null;
        boolean effects = InsideBlockEffectScan.mayHaveEffects(player, from, to, false);
        for (int i = 0; !effects && i < recordedBefore.size(); i++) {
            Segment segment = recordedBefore.get(i);
            effects = InsideBlockEffectScan.mayHaveEffects(player, segment.from(), segment.to(), false);
        }
        // Only AbstractBoat#tick's later pass sweeps from oldPosition.
        if (!effects && oldFrom != from && actorTickPasses(actor) > 1)
            effects = InsideBlockEffectScan.mayHaveEffects(player, oldFrom, to, false);
        if (effects) return new Scan(actor, end, from, to, movement, originalMovement, recordedBefore, oldFrom, true);
        // The first pass of a 26.4 client also reads the fluids and fall-resetting blocks it sweeps.
        if (player.isBedrockMovement() || !JavaFallDistance.fallsInBlockPass(player.getClientVersion())) return null;
        boolean fall = InsideBlockEffectScan.mayAffectFall(player, from, to);
        for (int i = 0; !fall && i < recordedBefore.size(); i++) {
            Segment segment = recordedBefore.get(i);
            fall = InsideBlockEffectScan.mayAffectFall(player, segment.from(), segment.to());
        }
        // AbstractBoat#tick's later pass resets on the blocks its sweep from oldPosition crosses.
        if (!fall && oldFrom != from && actorTickPasses(actor) > 1)
            fall = InsideBlockEffectScan.mayAffectFall(player, oldFrom, to);
        return fall ? new Scan(actor, end, from, to, movement, originalMovement, recordedBefore, oldFrom, false) : null;
    }

    public static State resolve(
            CultPlayer player, PredictionResult result, Scan scan, double distance, Vec3 velocity, boolean landed) {
        return resolve(player, result.getSimulationContext(), scan, distance, velocity, landed);
    }

    public static State resolve(
            CultPlayer player, SimulationContext context, Scan scan, double distance, Vec3 velocity, boolean landed) {
        return resolve(
                player,
                context,
                scan,
                distance,
                velocity,
                landed,
                true,
                false,
                context == null ? null : context.getMovementPatch(),
                null);
    }

    /**
     * The actor tick's Entity#applyEffectsFromBlocks passes after the move of {@code result}: each pass runs
     * SlimeBlock#stepOn on the ground before the inside-block callbacks, and AbstractBoat#tick runs two passes.
     */
    public static State resolveAfterMove(
            CultPlayer player, PredictionResult result, Scan scan, JavaFallDistance.Moved moved, Vec3 velocity) {
        return resolveAfterMove(player, result, scan, moved, velocity, travelFall(result, moved));
    }

    /** {@link #resolveAfterMove} with the first pass's fall bookkeeping {@code fall}, null before 26.4. */
    public static State resolveAfterMove(
            CultPlayer player,
            PredictionResult result,
            Scan scan,
            JavaFallDistance.Moved moved,
            Vec3 velocity,
            JavaFallDistance.BlockPass fall) {
        return resolveAfterMove(
                player,
                result.getSimulationContext(),
                scan,
                moved.fallDistance(),
                velocity,
                moved.landed(),
                stepsOnSlime(player, result, moved),
                fall);
    }

    /**
     * The fall bookkeeping of the travel's pass from 26.4: the movements Entity#move recorded before the travel, then
     * the travel's own from where it began, with the fluids Entity#baseTick found. Null before 26.4.
     */
    public static JavaFallDistance.BlockPass travelFall(PredictionResult result, JavaFallDistance.Moved moved) {
        SimulationContext context = result.getSimulationContext();
        if (!JavaFallDistance.fallsInBlockPass(context.getVersion())) return null;
        Vec3 start = context.getStart();
        Vec3 from = recordedStart(result);
        return JavaFallDistance.BlockPass.afterTravel(
                context.getMovesBeforeTravel(),
                from == null ? start : from,
                start.add(moved.movement()),
                moved.touchingWater(),
                moved.touchingLava());
    }

    /** {@link #resolveAfterMove} for a move no prediction ran, given whether its pass steps on slime. */
    static State resolveAfterMove(
            CultPlayer player,
            SimulationContext context,
            Scan scan,
            double fallDistance,
            Vec3 velocity,
            boolean landed,
            boolean slime,
            JavaFallDistance.BlockPass fall) {
        if (scan == null) {
            PacketEntity actor =
                    context.getVehicle() == null ? context.getEntities().getSelf() : context.getVehicle();
            for (int pass = 0; slime && pass < actorTickPasses(actor); pass++) velocity = slimeStepOn(velocity);
            // SlimeBlock#stepOn leaves the Y the first pass's checkFallDamage reads.
            if (fall != null) fallDistance = fall.finish(actor, fallDistance, landed, velocity.y);
            return new State(fallDistance, velocity, null);
        }
        return resolve(
                player, context, scan, fallDistance, velocity, landed, true, slime, context.getMovementPatch(), fall);
    }

    /** AbstractBoat#tick invokes applyEffectsFromBlocks twice; every other actor tick once. */
    private static int actorTickPasses(PacketEntity actor) {
        return actor.isBoat() ? 2 : 1;
    }

    /**
     * PistonMovingBlockEntity#moveEntityByPiston's one block pass, outside AbstractBoat#tick's repeated pass;
     * {@code landed} is the Entity#onGround the piston's Entity#move left.
     */
    public static State resolveBlockEntityMove(
            CultPlayer player, SimulationContext context, Scan scan, double distance, Vec3 velocity, boolean landed) {
        return resolveBlockEntityMove(
                player, context, scan, distance, velocity, landed, context == null ? null : context.getMovementPatch());
    }

    public static State resolveBlockEntityMove(
            CultPlayer player,
            SimulationContext context,
            Scan scan,
            double distance,
            Vec3 velocity,
            boolean landed,
            JavaMovementPatch patch) {
        return resolveBlockEntityMove(player, context, scan, distance, velocity, landed, patch, null, null);
    }

    /**
     * {@link #resolveBlockEntityMove} with the pass's fall bookkeeping {@code fall} for {@code actor}, null where the
     * pass keeps none: before 26.4, and for an entity the client does not control.
     */
    static State resolveBlockEntityMove(
            CultPlayer player,
            SimulationContext context,
            Scan scan,
            double distance,
            Vec3 velocity,
            boolean landed,
            JavaMovementPatch patch,
            PacketEntity actor,
            JavaFallDistance.BlockPass fall) {
        if (scan == null && fall != null)
            return new State(fall.finish(actor, distance, landed, velocity.y), velocity, null);
        return resolve(player, context, scan, distance, velocity, landed, false, false, patch, fall);
    }

    private static State resolve(
            CultPlayer player,
            SimulationContext context,
            Scan scan,
            double distance,
            Vec3 velocity,
            boolean landed,
            boolean actorTick,
            boolean slime,
            JavaMovementPatch patch,
            JavaFallDistance.BlockPass fall) {
        if (scan == null) return new State(distance, velocity, null);
        // A scan without callbacks holds only what the fall bookkeeping reads, which a settled one ignores.
        if (!scan.callbacks() && !slime && (fall == null || fall.settled()))
            return new State(
                    fall == null ? distance : fall.finish(scan.actor(), distance, landed, velocity.y), velocity, null);
        ClientVersion version = context == null ? player.getClientVersion() : context.getVersion();
        PacketEntity actor = scan.actor();
        Vec3 originalMovement = axisOrderMovement(
                zeroesCollidedAxes(version, context, actor), scan.originalMovement(), scan.movement(), velocity);
        boolean shulker = actor.type == EntityTypeIds.SHULKER;
        State[] current = {new State(distance, shulker ? Vec3.ZERO : velocity, null)};
        Vec3 end = scan.end();
        SimpleCollisionBox to = scan.to();
        SimpleCollisionBox from = scan.from();
        boolean living = actor.isLivingEntity();
        boolean stuckAllowed = actor != player.compensatedEntities.getSelf() || !player.isFlying;
        // These virtual makeStuckInBlock overrides also bypass Entity's fall-distance reset.
        boolean acceptsStuck = stuckAllowed && !EntityTypeUtil.isType(actor.type, "wither");
        boolean acceptsWeb = actor.type != EntityTypeIds.SPIDER && !EntityTypeUtil.isType(actor.type, "cave_spider");
        boolean powderAllowed = !living
                || BlockIds.is(
                        player.compensatedWorld.getBlockStateIdAt(BlockPos.containing(end.x, end.y, end.z)),
                        BlockIds.POWDER_SNOW);
        // AbstractBoat#tick invokes applyEffectsFromBlocks twice. The first consumes the recorded movements; the
        // second finds none and sweeps oldPosition -> position without axis steps, which after floatBoat's setPos
        // starts below the recorded move.
        int passes = actorTick ? actorTickPasses(actor) : 1;
        for (int pass = 0; pass < passes; pass++) {
            // Entity#applyEffectsFromBlocks runs Block#stepOn before this pass's inside-block callbacks.
            if (slime) {
                State state = current[0];
                current[0] = new State(
                        state.fallDistance(), slimeStepOn(state.velocity()), state.stuckSpeed(), state.powderContact());
            }
            // Only the first pass of an actor tick accumulates: AbstractBoat#tick's second one does not, and its
            // Entity#checkInsideBlocks still runs Entity#onInsideBlock, which resets.
            JavaFallDistance.BlockPass falls = pass == 0 ? fall : null;
            Collisions.InsideBlockVisitor visitor = (segmentFrom, segmentTo, pos, precise) -> {
                int block = player.compensatedWorld.getBlockStateIdAt(pos);
                int effects = InsideBlockEffectScan.effects(block);
                boolean resetting = fall != null && BlockTags.FALL_DAMAGE_RESETTING.test(block);
                boolean fluid = falls != null && falls.sweepsFluid(player, segmentFrom, segmentTo, pos, block);
                if (effects == 0) {
                    // BlockBehaviour#getEntityInsideCollisionShape is the full cube, and no other callback moves.
                    if (resetting && JavaFallDistance.BlockPass.centerPasses(segmentFrom, segmentTo, pos)) {
                        State state = current[0];
                        current[0] = new State(0, state.velocity(), state.stuckSpeed(), state.powderContact());
                    }
                    return resetting || fluid;
                }
                boolean powder = (effects & InsideBlockEffectScan.POWDER) != 0;
                boolean web = (effects & InsideBlockEffectScan.WEB) != 0;
                boolean berry = (effects & InsideBlockEffectScan.BERRY) != 0;
                boolean honey = (effects & InsideBlockEffectScan.HONEY) != 0;
                boolean bubble = (effects & InsideBlockEffectScan.BUBBLE) != 0;
                // Through 1.21.4 PowderSnowBlock keeps BlockBehaviour#getEntityInsideCollisionShape's Shapes.block().
                VoxelShape shape = powder && version.isNewerThanOrEquals(ClientVersion.V_1_21_5)
                        ? JavaCollisionState.of(player, actor, current[0].fallDistance())
                                .powderSnowShape(pos.getY(), end.y)
                        : Shapes.block();
                if (shape.isEmpty()) shape = Shapes.block(); // PowderSnowBlock#getEntityInsideCollisionShape
                boolean inside = shape == Shapes.block() || intersects(segmentFrom, segmentTo, shape, pos);
                if (!inside) return fluid;
                State state = current[0];
                Vec3 speed = null;
                if (acceptsStuck) {
                    if (powder && powderAllowed) speed = new Vec3(0.9F, 1.5, 0.9F);
                    if (web && acceptsWeb)
                        speed = Collisions.getCobwebStuckSpeed(
                                living,
                                actor.potionsMap != null && actor.potionsMap.containsKey(MovementEffect.WEAVING));
                    if (berry && actor.type != EntityTypeIds.FOX && actor.type != EntityTypeIds.BEE)
                        speed = Collisions.getSweetBerryBushStuckSpeed(living);
                }
                if (speed != null) state = new State(0, state.velocity(), speed, state.powderContact());
                // PowderSnowBlock sets FREEZE even when the feet block prevents its stuck multiplier.
                if (powder) state = new State(state.fallDistance(), state.velocity(), state.stuckSpeed(), true);
                if (honey && slides(end, pos, to.maxX - to.minX, landed, state.velocity().y)) {
                    state = new State(0, slideVelocity(state.velocity()), state.stuckSpeed(), state.powderContact());
                }
                if (bubble && (precise || !JavaMovementPatch.preciseBubbles(version, patch)) && stuckAllowed) {
                    int above = player.compensatedWorld.getBlockStateIdAt(pos.above());
                    boolean surface = version.isOlderThan(ClientVersion.V_1_21_5)
                            ? DataTables.defaults().registry().facts(above).has(StateFacts.AIR)
                            : player.compensatedWorld
                                            .geometry()
                                            .collision(above, pos)
                                            .isEmpty()
                                    && ClientFluidQueries.modelFluid(above).isEmpty();
                    // AbstractBoat overrides the surface callback without changing client velocity.
                    if (!surface || !actor.isBoat()) {
                        if (context != null
                                || version.isOlderThan(ClientVersion.V_26_3)
                                || actor.type == EntityTypeIds.FISHING_BOBBER) {
                            state = bubble(state, surface, BlockProps.DRAG.booleanValue(block));
                        } else if (!surface) {
                            // 26.3 still resets fall distance when a non-authoritative remote actor enters a column.
                            state = new State(0, state.velocity(), state.stuckSpeed(), state.powderContact());
                        }
                    }
                }
                // Entity#onInsideBlock follows the block's own entityInside.
                if (resetting && JavaFallDistance.BlockPass.centerPasses(segmentFrom, segmentTo, pos))
                    state = new State(0, state.velocity(), state.stuckSpeed(), state.powderContact());
                // Shulker's velocity setter is a no-op; the next block callback reads ZERO again.
                current[0] = shulker
                        ? new State(state.fallDistance(), Vec3.ZERO, state.stuckSpeed(), state.powderContact())
                        : state;
                return true;
            };
            // Entity#checkInsideBlocks shares Entity#visitedBlocks across the movements of one pass.
            LongSet visited = new LongOpenHashSet();
            if (pass == 0) {
                for (Segment recorded : scan.recordedBefore())
                    visitMovement(
                            version, recorded.from(), recorded.to(), recorded.originalMovement(), visited, visitor);
                visitMovement(version, from, to, originalMovement, visited, visitor);
            } else {
                visitMovement(version, scan.oldFrom(), to, null, visited, visitor);
            }
            if (falls != null) {
                State state = current[0];
                current[0] = new State(
                        falls.finish(actor, state.fallDistance(), landed, state.velocity().y),
                        state.velocity(),
                        state.stuckSpeed(),
                        state.powderContact());
            }
        }
        return current[0];
    }

    /**
     * Whether the travel's Entity#checkInsideBlocks visits a nether portal block. NetherPortalBlock keeps
     * BlockBehaviour#getEntityInsideCollisionShape's Shapes.block(), so every portal block the pass visits runs
     * entityInside. The pass replays the movements Entity#move recorded before travel, then the context's move, in the
     * box of the context's pose, stepping the move's axes in the Direction#axisStepOrder of {@code originalMovement}.
     */
    public static boolean visitsNetherPortal(CultPlayer player, SimulationContext context, Vec3 originalMovement) {
        ClientVersion version = context.getVersion();
        boolean[] portal = {false};
        Collisions.InsideBlockVisitor visitor = (from, to, pos, precise) -> {
            if (!BlockIds.is(player.compensatedWorld.getBlockStateIdAt(pos), BlockIds.NETHER_PORTAL)) return false;
            portal[0] = true;
            return true;
        };
        LongSet visited = new LongOpenHashSet();
        for (RecordedMove move : context.getMovesBeforeTravel())
            visitMovement(
                    version,
                    context.getActualPoseAt(move.from()),
                    context.getActualPoseAt(move.to()),
                    move.delta(),
                    visited,
                    visitor);
        visitMovement(
                version, context.getFromActualPose(), context.getToActualPose(), originalMovement, visited, visitor);
        return portal[0];
    }

    /** {@link #visitsNetherPortal} for {@code result}'s travel, ordered by the delta Entity#move recorded. */
    public static boolean visitsNetherPortal(CultPlayer player, PredictionResult result) {
        return visitsNetherPortal(player, result.getSimulationContext(), attemptedMovement(result));
    }

    /** One movement of Entity#checkInsideBlocks; {@code originalMovement} is null for a movement without axis steps. */
    private static void visitMovement(
            ClientVersion version,
            SimpleCollisionBox from,
            SimpleCollisionBox to,
            Vec3 originalMovement,
            LongSet visited,
            Collisions.InsideBlockVisitor visitor) {
        if (version.isOlderThan(ClientVersion.V_1_21_9)) {
            Collisions.visitInsideBlocksBefore1Dot21Dot9(
                    from,
                    to,
                    version.isNewerThanOrEquals(ClientVersion.V_1_21_5) ? originalMovement : null,
                    version.isOlderThan(ClientVersion.V_1_21_4),
                    visited,
                    visitor);
        } else {
            Collisions.visitInsideBlocks26Dot2(from, to, originalMovement, visited, visitor);
        }
    }

    /**
     * SlimeBlock#stepOn, which Entity#applyEffectsFromBlocks runs before the inside-block callbacks when Entity#move
     * left the actor on the ground ({@link JavaFallDistance#collidesBelow}): below 0.1 vertical speed it scales the
     * carried horizontal velocity by 0.4 + |y| * 0.2, ahead of the next tick's LivingEntity#aiStep movement threshold
     * and ridden input.
     */
    public static Vec3 stepOn(CultPlayer player, PredictionResult result, JavaFallDistance.Moved moved, Vec3 velocity) {
        return stepsOnSlime(player, result, moved) ? slimeStepOn(velocity) : velocity;
    }

    /** Whether each Entity#applyEffectsFromBlocks pass after the move of {@code result} runs SlimeBlock#stepOn. */
    private static boolean stepsOnSlime(CultPlayer player, PredictionResult result, JavaFallDistance.Moved moved) {
        SimulationContext context = result.getSimulationContext();
        return carriesStepOn(player, context)
                && BlockIds.is(context.getWorldData().getOnBlock(), BlockIds.SLIME_BLOCK)
                // Entity#isSteppingCarefully: the client's shift key, or the vehicle's shared crouching flag.
                && !(context.getVehicle() == null
                        ? context.isSneaking()
                        : (context.getVehicle().actionSharedFlags & 2) != 0)
                && JavaFallDistance.collidesBelow(attemptedMovement(result).y, moved);
    }

    /** SlimeBlock#stepOn on the actor's deltaMovement. */
    private static Vec3 slimeStepOn(Vec3 velocity) {
        double absDeltaY = Math.abs(velocity.y);
        if (absDeltaY >= 0.1) return velocity;
        double scale = 0.4 + absDeltaY * 0.2;
        return velocity.multiply(scale, 1.0, scale);
    }

    /**
     * Whether the velocity carried out of {@code context}'s move holds {@link #stepOn}: Entity#applyEffectsFromBlocks
     * runs it for a Java client and for any vehicle it controls, boats included.
     */
    public static boolean carriesStepOn(CultPlayer player, SimulationContext context) {
        if (JavaRiddenTravel.clearsWithoutTravel(context)) return false;
        return !player.isBedrockMovement() && context.getVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2);
    }

    public static boolean carriesStepOn(CultPlayer player, PredictionResult result) {
        return carriesStepOn(player, result.getSimulationContext())
                && (JavaMovementEngine.contextUsesExactEffects(result.getSimulationContext())
                        || VelocityCandidates.hasEngineTrace(result));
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
                || moved == null
                || !zeroesCollidedAxes
                || carry.x == 0.0
                || carry.z == 0.0
                || xStepsLast(carry) != xStepsLast(moved)) return attempted;
        return new Vec3(moved.x, attempted.y, moved.z);
    }

    /**
     * Up to 26.1 Entity#move zeroes a collided horizontal axis; from 26.2 Entity#restituteMovementAfterCollisions sets
     * it to -v * bounciness, zero when the bounciness attribute is zero or a player not riding is sneaking.
     */
    private static boolean zeroesCollidedAxes(ClientVersion version, SimulationContext context, PacketEntity actor) {
        if (version.isNewerThanOrEquals(ClientVersion.V_1_21_11) && version.isOlderThan(ClientVersion.V_26_2)) {
            return true;
        }
        return version.isNewerThanOrEquals(ClientVersion.V_26_2)
                && (actor.bounciness == 0.0 || context != null && context.getVehicle() == null && context.isSneaking());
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

    public static State bubble(State state, boolean surface, boolean down) {
        double y = down
                ? Math.max(surface ? -0.9 : -0.3, state.velocity().y - 0.03)
                : Math.min(surface ? 1.8 : 0.7, state.velocity().y + (surface ? 0.1 : 0.06));
        return new State(
                surface ? state.fallDistance() : 0,
                new Vec3(state.velocity().x, y, state.velocity().z),
                state.stuckSpeed(),
                state.powderContact());
    }
}
