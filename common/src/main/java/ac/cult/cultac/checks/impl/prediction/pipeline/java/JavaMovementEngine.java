package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.ClientHorizontalCollision;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.ItemUseTickResult;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionCarry;
import ac.cult.cultac.checks.impl.prediction.PredictionCommit;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.MovementEngine;
import ac.cult.cultac.checks.impl.prediction.runner.PredictionScratch;
import ac.cult.cultac.checks.impl.prediction.stage.MovementModifiers;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.CollisionModifier;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.MovementTrace;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ValidMovements;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldStageBuilder;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.data.PistonPushes;
import ac.cult.cultac.utils.data.ShulkerBoxShoveResult;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityStrider;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.latency.CompensatedWorldPistons;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BlockProperties;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.GeyserVelocity;
import ac.cult.cultac.utils.nmsutil.NextTickVelocityDeriver;
import ac.cult.cultac.utils.nmsutil.ReusableVelocitySet;
import ac.cult.cultac.utils.nmsutil.VelocityCandidates;
import java.util.AbstractSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

public final class JavaMovementEngine implements MovementEngine {
    public static final JavaMovementEngine INSTANCE = new JavaMovementEngine();
    /** The most states one tick carries into the next. */
    public static final int MAX_STATES = 128;

    private static final int MAX_MISSING_STATES = 16;
    private static final double MISSING_SLACK = 1.0E-6D;

    /** Java clients move in doubles, so a travel and shove that explain the reported end leave no offset above this. */
    private static final double EXACT_END = 1.0E-5D;
    private static final CollisionModifier.ProbeDimensions PROBE_DIMENSIONS =
            new CollisionModifier.ProbeDimensions(0.6F, 0.6F, 1.8F, SimpleCollisionBox.AxisEpsilon.JAVA);
    private static final CollisionModifier.ProbeDimensions CROUCHING_PROBE_DIMENSIONS =
            new CollisionModifier.ProbeDimensions(
                    0.6F, 0.6F, Pose.CROUCHING.height, SimpleCollisionBox.AxisEpsilon.JAVA);

    private JavaMovementEngine() {}

    @Override
    public WorldData buildWorld(
            WorldStageBuilder builder,
            CultPlayer player,
            SimulationContext context,
            PredictionResult lastPrediction,
            DesyncStatus lastOnGround) {
        return builder.generateWorldData(player, context, lastPrediction, lastOnGround);
    }

    @Override
    public List<PredVector> applyModifiers(
            MovementModifiers modifiers,
            CultPlayer player,
            Set<Vec3> startingVelocities,
            SimulationContext context,
            PredictionResult lastPrediction,
            boolean canTickSkip) {
        if (context.getProfileCarry() instanceof JavaPredictionCarry selected
                && !selected.states().isEmpty()
                && player.checkManager.getSimulationProcessor().getCurrentPredictionCarry()
                        instanceof JavaPredictionCarry committed
                && committed.actor() == mover(player, context)
                && hasMatchingVelocity(committed, startingVelocities)) {
            ReusableVelocitySet filtered = filteredVelocities(player);
            try {
                for (var state : selected.states())
                    if (startingVelocities.contains(state.velocity())) filtered.add(state.velocity());
                if (filtered.isEmpty()) return new ArrayList<>();
                return modifiedStarts(modifiers, player, filtered, context, lastPrediction, canTickSkip);
            } finally {
                filtered.clear();
            }
        }
        return modifiedStarts(modifiers, player, startingVelocities, context, lastPrediction, canTickSkip);
    }

    /** The entity whose Entity#move this context predicts; a carry another entity's move left holds none of its state. */
    private static PacketEntity mover(CultPlayer player, SimulationContext context) {
        return context.getVehicle() == null ? player.compensatedEntities.getSelf() : context.getVehicle();
    }

    /** An empty set that iterates as a fresh {@code HashSet} filled the same way: the player's scratch set, if any. */
    private static ReusableVelocitySet filteredVelocities(CultPlayer player) {
        PredictionScratch scratch = PredictionScratch.of(player);
        return scratch == null ? new ReusableVelocitySet() : scratch.filteredVelocities();
    }

    private static List<PredVector> modifiedStarts(
            MovementModifiers modifiers,
            CultPlayer player,
            Set<Vec3> startingVelocities,
            SimulationContext context,
            PredictionResult lastPrediction,
            boolean canTickSkip) {
        // Before 26.3 the shulker box block shoves run between the last travel and this one.
        PistonPushes pushes =
                context.getWorldData() == null ? null : context.getWorldData().getPistonPushes();
        ShulkerBoxShoveResult shove = pushes == null ? null : pushes.getShulkerBoxShoveResult();
        if (shove != null) {
            Set<Vec3> shoved = new LinkedHashSet<>(startingVelocities.size());
            for (Vec3 velocity : startingVelocities) shoved.add(shove.velocityAfter(velocity));
            startingVelocities = shoved;
        }
        return modifiers.applyModifers(player, startingVelocities, context, lastPrediction, canTickSkip);
    }

    /** What the shulker box block shoves after this travel leave, from 26.3, when any reaches the player, else null. */
    public static ShulkerBoxShoveResult shulkerBoxShoveAfterTravel(PredictionResult result) {
        if (result.getValidMovements() == null) return null;
        MovementTrace trace = result.getValidMovements().getClosestTrace();
        return trace == null ? null : trace.shulkerBoxShove();
    }

    /**
     * The 26.3 piston shove that is this packet's last Entity#move: from where the closest trace's LivingEntity#travel
     * ends with one of the inputs the client's keys give, and the Entity#onGround that travel's vertical collision below
     * sets. Null unless that travel and shove give the reported end, or when a shulker shoves the player too.
     */
    public static CompensatedWorldPistons.Shove pistonShoveAfterTravel(
            CultPlayer player, PredictionResult result, PredictionResult lastResult) {
        SimulationContext context = result.getSimulationContext();
        PistonPushes pushes =
                context.getWorldData() == null ? null : context.getWorldData().getPistonPushes();
        if (pushes == null
                || pushes.getPistonPush().isEmpty()
                || !pushes.getShulkerPush().isEmpty()
                || !pushes.getShulkerBoxPush().isEmpty()
                || context.getVehicle() != null
                || result.getValidMovements() == null) return null;
        MovementTrace trace = result.getValidMovements().getClosestTrace();
        if (trace == null || trace.preCollisionMovement() == null) return null;
        List<Vec3> inputs = CollisionModifier.travelInputs(player, context, result, lastResult);
        if (inputs == null) return null;
        for (Vec3 input : inputs) {
            var shove = pistonShoveAfterTravel(player, context, trace.preCollisionMovement().add(input));
            if (shove != null) return shove;
        }
        return null;
    }

    /** The shove after Entity#move of this delta, only when both moves together reach the reported position. */
    public static CompensatedWorldPistons.Shove pistonShoveAfterTravel(
            CultPlayer player, SimulationContext context, Vec3 delta) {
        Vec3 travel = Collisions.collide(
                player,
                context.getFromActualPose(),
                delta.x,
                delta.y,
                delta.z,
                context.getLastOnGround().determineOptimistically());
        Vec3 applied = Collisions.appliedMove(delta, travel);
        Vec3 end = context.getStart().add(applied);
        Pose pose = player.updatedPose(context.getWorldData().isSwimming(), end.x, end.y, end.z);
        SimpleCollisionBox box = GetBoundingBox.getBoundingBoxFromPosAndSize(
                end.x, end.y, end.z, pose.width * context.getScale(), pose.height * context.getScale());
        CompensatedWorldPistons.Shove shove = player.compensatedWorld.pistons.shoveAfterTravel(
                box, applied, delta.y < 0.0D && delta.y != travel.y);
        return shove != null && end.add(shove.movement()).distanceToSqr(context.getEnd()) < EXACT_END * EXACT_END
                ? shove
                : null;
    }

    @Override
    public List<PredVector> startingVelocities(
            VelocityTransformer transformer, CultPlayer player, List<PredVector> input, SimulationContext context) {
        return transformer.generateMovementVectors(player, input);
    }

    /**
     * A clean candidate from the carried velocity beats a clean tick-skip start. Of two equally flagged candidates from
     * the same start (tick skip and packet velocities), the one nearer the client's move is the movement it ran; across
     * other starts the start-velocity sort order stands, including confirmed motion across stuck-speed contexts.
     */
    @Override
    public boolean isBetterCandidate(PredictionResult candidate, PredictionResult currentBest) {
        // A tick end proves LocalPlayer#tick ran each unsent tick, so the carried velocity is the client's
        // start; its Entity#move collisions drive SlimeBlock#bounceUp, SlimeBlock#stepOn and Entity#onGround.
        if (currentBest != null
                && candidate.getFlagSeverity() == 0.0
                && currentBest.getFlagSeverity() == 0.0
                && currentBest.getInitialStartingVel().isTickSkip()
                && !candidate.getInitialStartingVel().isTickSkip()) {
            return true;
        }
        // A glide fits the move more closely than the swim ElytraCheck leaves a current's width.
        if (currentBest != null
                && candidate.getFlagSeverity() == 0.0
                && currentBest.getFlagSeverity() == 0.0
                && candidate.isGliderSwam() != currentBest.isGliderSwam()) {
            return currentBest.isGliderSwam();
        }
        if (currentBest == null || candidate.getFlagSeverity() != currentBest.getFlagSeverity()) {
            return candidate.isBetterThan(currentBest);
        }
        if (!candidate.getInitialStartingVel().hasSameStartAs(currentBest.getInitialStartingVel())) {
            // Starting velocities are sorted within each context. Keep confirmed motion first across
            // contexts too, when the previous move may have left a stuck-speed multiplier.
            return candidate.getFlagSeverity() == 0.0
                    && !candidate.getInitialStartingVel().isTickSkip()
                    && (candidate.getSimulationContext().consumesStuckSpeed()
                            != currentBest.getSimulationContext().consumesStuckSpeed())
                    && VelocityCandidates.tookConfirmedMotionInsteadOfCarry(candidate, currentBest);
        }
        if (candidate.getFlagSeverity() == 0.0) {
            // LocalPlayer#modifyInput slows the input of an item in use, so of two clean moves the client ran the one
            // whose input is slowed.
            boolean unslowed = movesUnslowedDuringUse(candidate);
            if (unslowed != movesUnslowedDuringUse(currentBest)) return !unslowed;
            // The client handled the hook's pull before this tick, so of two clean moves it ran the one that starts
            // from the whole pull.
            boolean pulled = candidate.getInitialStartingVel().isRodPulled();
            if (pulled != currentBest.getInitialStartingVel().isRodPulled()) return pulled;
        }
        return candidate.selectionOffset() < currentBest.selectionOffset();
    }

    private static boolean movesUnslowedDuringUse(PredictionResult result) {
        ItemUseTickResult use = result.getItemUseResult();
        return use != null && use.deterministic(ItemUseTickResult.NUMERIC_EPSILON);
    }

    @Override
    public ValidMovements createValidMovements(
            PredVector initialStartingVelocity, CultPlayer player, PredictionResult result, boolean canStep) {
        return new ValidMovements(initialStartingVelocity, player, result, canStep);
    }

    @Override
    public CollideAxisData probeCollisions(
            CollisionModifier modifier,
            CultPlayer player,
            SimulationContext context,
            double minY,
            Vec3 target,
            Vec3 playerPos,
            PredVector initialStartingVelocity,
            SimpleCollisionBox attemptedMovementExtents,
            boolean canStep) {
        return modifier.probeCollisions(
                player,
                context,
                minY,
                target,
                playerPos,
                attemptedMovementExtents,
                probeDimensions(player, context),
                JavaFallDistance.beforeMove(player, context, initialStartingVelocity),
                !canStep,
                context.getHorizontalInputRadius(player, initialStartingVelocity),
                initialStartingVelocity);
    }

    /**
     * The box heights the collision probe spans. A crouching player moves its crouching box: Player#updatePlayerPose
     * sets the pose at the end of the tick before (1.21.11 to 26.3 Player#tick), and Entity#collide clips that
     * box, so a ceiling above it but within standing height never stops the move.
     */
    private static CollisionModifier.ProbeDimensions probeDimensions(CultPlayer player, SimulationContext context) {
        if (context.getVehicle() != null) return PROBE_DIMENSIONS;
        float maxHeight = context.getMaxHeight();
        if (context.getPose() == Pose.CROUCHING && collidesAtCrouchingPose(player.getClientVersion())) {
            maxHeight = Pose.CROUCHING.height * context.getScale();
        }
        if (context.getScale() == 1.0F) {
            return maxHeight == PROBE_DIMENSIONS.maxHeight() ? PROBE_DIMENSIONS : CROUCHING_PROBE_DIMENSIONS;
        }
        return new CollisionModifier.ProbeDimensions(
                context.getMaxWidth(), context.getMinHeight(), maxHeight, SimpleCollisionBox.AxisEpsilon.JAVA);
    }

    private static boolean collidesAtCrouchingPose(ClientVersion version) {
        return version.isNewerThanOrEquals(ClientVersion.V_1_21_11);
    }

    @Override
    public PredictionCommit commitNextTick(
            CultPlayer player,
            PredictionResult result,
            PredictionResult lastPrediction,
            Vec3 acceptedDiff,
            PredictionCarry currentCarry) {
        NextTickVelocityDeriver.Scratch scratch =
                player.checkManager.getSimulationProcessor().velocityScratch().take();
        try {
            PredictionCommit commit =
                    commitNextTick(player, result, lastPrediction, acceptedDiff, currentCarry, scratch);
            settleStriderTick(player, result, acceptedDiff);
            return commit;
        } finally {
            scratch.release();
        }
    }

    private static boolean climbsOverSlime(CultPlayer player, PredictionResult result, JavaFallDistance.Moved moved) {
        SimulationContext context = result.getSimulationContext();
        if (!BlockIds.is(context.getWorldData().getOnBlock(), BlockIds.SLIME_BLOCK)
                || context.getVehicle() != null || player.isFlying || context.isSneaking()
                || result.getPositionOnlyDelta().lengthSqr() != 0.0D) return false;
        Vec3 movement = moved.movement();
        Vec3 attempted = JavaInsideBlockEffects.attemptedMovement(result);
        // Entity#applyEffectsFromBlocks steps on the slime only from the ground.
        if (!JavaFallDistance.collidesBelow(attempted.y, moved)) return false;
        if (context.getKeys().jump() && VelocityTransformer.reportsJumping(player, context)) return true;
        if (!result.getCollideAxisData().couldCollideHorizontally()) return false;
        return result.getCollideAxisData().getX().isLikelyCollide() && !CultMath.equal(attempted.x, movement.x)
                || result.getCollideAxisData().getZ().isLikelyCollide() && !CultMath.equal(attempted.z, movement.z)
                // The accepted input stops at the wall the keys push into.
                || ClientHorizontalCollision.pushedIntoWall(result);
    }

    private static PredictionCommit commitNextTick(
            CultPlayer player,
            PredictionResult result,
            PredictionResult lastPrediction,
            Vec3 acceptedDiff,
            PredictionCarry currentCarry,
            NextTickVelocityDeriver.Scratch scratch) {
        if (result.getSimulationContext().getVehicle() != null)
            settleRiddenSupport(player, result, JavaFallDistance.movement(result, acceptedDiff));
        if (contextUsesExactEffects(result.getSimulationContext())) {
            var moved = JavaFallDistance.afterCollision(player, result, acceptedDiff);
            result.setJavaCommittedMove(moved);
            SimulationContext context = result.getSimulationContext();
            Vec3 end = context.getStart().add(moved.movement());
            // LivingEntity#handleRelativeFrictionAndCalculateMovement replaces Y after moving.
            // SlimeBlock#stepOn and the plume ticker read it after gravity and drag, before Ladder runs.
            result.setJavaClimbBoost(context.getWorldData().getClimbing() == DesyncStatus.TRUE
                    && !player.isInBed
                    && !context.getWorldData().maybeInLiquid()
                    && !context.usesFallFlyingMovement()
                    && (climbsOverSlime(player, result, moved)
                            || context.getKeys().jump()
                                    && VelocityTransformer.reportsJumping(player, context)
                                    && GeyserVelocity.playerInPlume(player, context, end)));
            Set<Vec3> velocities = NextTickVelocityDeriver.beforeBlockEffects(
                    player, result, lastPrediction, moved.movement(), scratch);
            var states = new ArrayList<JavaPredictionCarry.State>(velocities.size());
            boolean leftOut = false;
            List<Vec3> kept = context.isNoPhysics() ? keptStuckSpeeds(context, currentCarry) : null;
            // Entity#applyEffectsFromBlocks reads the ClientLevel, which holds the predictions the server never got.
            boolean clientLevel = player.compensatedWorld.holdsClientOnly()
                    && player.compensatedWorld.showClientLevel(JavaInsideBlockEffects.reach(result, moved.movement()));
            try {
                // LivingEntity.jumpOutOfFluid sets Y before the sulfur block entity tests its launch cap.
                // Resolve the hop here so the next tick cannot overwrite a launch with the bare hop.
                boolean exit = result.followsColumnHop(lastPrediction);
                boolean probeHop = exit
                        || context.getWorldData().getInWater() == DesyncStatus.TRUE
                                && result.getCollideAxisData().couldCollideHorizontally()
                                && GeyserVelocity.playerInPlume(player, context, end);
                boolean blockedByEntity = false;
                List<JavaInsideBlockEffects.Scan> scans =
                        JavaInsideBlockEffects.scans(player, result, moved.movement(), probeHop);
                List<Vec3> derived = List.copyOf(velocities);
                if (2 * scans.size() * derived.size() > MAX_STATES) derived = outermostFirst(derived, v -> v);
                eachState:
                for (JavaInsideBlockEffects.Scan scan : scans) {
                    // A wall or an entity that may or may not be met leaves both outcomes, the hop first.
                    var pending = new ArrayDeque<Vec3>(derived);
                    // LivingEntity#floatInWaterWhileRidden follows jumpOutOfFluid.
                    double floated = context.getVehicle() != null
                                    && context.getWorldData().isCanFloatWhileRidden()
                            ? MovementModifiers.RIDDEN_FLUID_HOP_ADDEND
                            : 0.0D;
                    double hopY = MovementModifiers.FLUID_HOP_Y + floated;
                    Vec3 unhopped = null;
                    while (unhopped != null || !pending.isEmpty()) {
                        if (states.size() >= MAX_STATES) {
                            leftOut = true;
                            break eachState;
                        }
                        boolean retried = unhopped != null;
                        Vec3 velocity = retried ? unhopped : pending.poll();
                        unhopped = null;
                        boolean hopped = false;
                        var wall = retried
                                ? JavaBubbleColumnHop.Wall.MISSED
                                : JavaBubbleColumnHop.wall(player, result, scan, velocity, probeHop);
                        if (wall != JavaBubbleColumnHop.Wall.MISSED) {
                            var probe =
                                    JavaBubbleColumnHop.probe(player, result, scan, velocity.add(0.0D, -floated, 0.0D));
                            boolean certain = wall == JavaBubbleColumnHop.Wall.HIT;
                            boolean mayBlock = probe == JavaBubbleColumnHop.Probe.POSSIBLE_ENTITY;
                            hopped = mayBlock || probe == JavaBubbleColumnHop.Probe.FREE;
                            if (hopped && (mayBlock || !certain)) unhopped = velocity;
                            if ((certain || hopped) && result.getJavaBubbleHops() == null)
                                result.setJavaBubbleHops(new LinkedHashSet<>());
                            blockedByEntity |= certain && probe == JavaBubbleColumnHop.Probe.ENTITY;
                        }
                        if (hopped) velocity = new Vec3(velocity.x, hopY, velocity.z);
                        Vec3 stepped = JavaInsideBlockEffects.stepOn(player, result, moved, velocity);
                        var fall = JavaInsideBlockEffects.travelFall(player, result, moved);
                        var effects = JavaInsideBlockEffects.resolve(player, result, scan, moved, stepped, fall);
                        // AbstractBoat#checkFallDamage of the first state's pass wrote the lastYd the boat keeps.
                        if (states.isEmpty()) result.setJavaBoatLastYd(fall == null ? null : fall.boatLastYd());
                        effects = afterActorTick(player, result.getSimulationContext(), moved.movement(), effects);
                        effects = GeyserVelocity.applyToState(player, result, end, effects);
                        ShulkerBoxShoveResult shove = shulkerBoxShoveAfterTravel(result);
                        if (shove != null)
                            effects = new JavaInsideBlockEffects.State(
                                    effects.fallDistance(),
                                    shove.velocityAfter(effects.velocity()),
                                    effects.stuckSpeed());
                        if (hopped) result.getJavaBubbleHops().add(effects.velocity());
                        if (kept == null) {
                            var state = new JavaPredictionCarry.State(
                                    effects.velocity(), effects.fallDistance(), effects.stuckSpeed());
                            if (!states.contains(state)) states.add(state);
                            continue;
                        }
                        for (Vec3 stuck : kept) {
                            var state =
                                    new JavaPredictionCarry.State(effects.velocity(), effects.fallDistance(), stuck);
                            if (!states.contains(state)) states.add(state);
                        }
                    }
                }
                // An occupied probe leaves the dragged rise. The next swim still needs jump for a liquid jump
                // or for an upward pull through a dry look sample, even on the first column tick.
                result.setBlockedColumnExit((exit || blockedByEntity)
                        && result.getJavaBubbleHops() != null
                        && result.getJavaBubbleHops().isEmpty());
            } finally {
                if (clientLevel) player.compensatedWorld.setClientOnlyView(false);
            }
            var stateList = List.copyOf(states);
            Vec3 required = stateList.isEmpty() ? null : stateList.getFirst().stuckSpeed();
            for (int i = 0; i < stateList.size(); i++)
                if (!java.util.Objects.equals(required, stateList.get(i).stuckSpeed())) {
                    required = null;
                    break;
                }
            // Contexts for subsequent ticks consume the complete per-candidate state below.
            result.getSimulationContext()
                    .getWorldData()
                    .setStuckSpeed(new ac.cult.cultac.utils.data.StuckSpeedData(required, null));
            var actor = result.getSimulationContext().getVehicle() == null
                    ? player.compensatedEntities.getSelf()
                    : result.getSimulationContext().getVehicle();
            var carry = new JavaPredictionCarry(
                    actor,
                    stateList.isEmpty()
                            ? moved.fallDistance()
                            : stateList.getFirst().fallDistance(),
                    stateList);
            return new PredictionCommit(carry, new StateVelocities(stateList), leftOut);
        }
        PredictionCarry carry = JavaFallDistance.commit(player, result, acceptedDiff);
        Set<Vec3> velocities = NextTickVelocityDeriver.findVelocitiesForNextTick(
                player, result, lastPrediction, acceptedDiff, scratch);
        if (velocities.size() <= MAX_STATES) return new PredictionCommit(carry, velocities);
        List<Vec3> kept = outermostFirst(List.copyOf(velocities), v -> v).subList(0, MAX_STATES);
        return new PredictionCommit(carry, new LinkedHashSet<>(kept), true);
    }

    /**
     * {@code items} with those of the lowest and highest velocity on each axis first, so that the kept ones of a cut
     * list span the ones left out.
     */
    public static <T> List<T> outermostFirst(List<T> items, Function<T, Vec3> velocity) {
        if (items.isEmpty()) return items;
        int[] outermost = new int[6];
        for (int i = 1, size = items.size(); i < size; i++) {
            for (int side = 0; side < outermost.length; side++) {
                double speed = speed(velocity.apply(items.get(i)), side);
                if (speed > speed(velocity.apply(items.get(outermost[side])), side)) outermost[side] = i;
            }
        }
        Set<Integer> order = new LinkedHashSet<>();
        for (int index : outermost) order.add(index);
        for (int i = 0, size = items.size(); i < size; i++) order.add(i);
        List<T> ordered = new ArrayList<>(items.size());
        for (int index : order) ordered.add(items.get(index));
        return ordered;
    }

    private static double speed(Vec3 velocity, int side) {
        double speed = side < 2 ? velocity.x : side < 4 ? velocity.y : velocity.z;
        return side % 2 == 0 ? speed : -speed;
    }

    /** The velocity of the one state {@code context} carries, zero when it carries none or several. */
    public static Vec3 carriedVelocity(SimulationContext context) {
        return context.getProfileCarry() instanceof JavaPredictionCarry carry
                        && carry.states().size() == 1
                ? carry.states().getFirst().velocity()
                : Vec3.ZERO;
    }

    /**
     * The states between the {@code kept} ones whose travel makes the move {@code result} was judged for, those nearest
     * a kept one first.
     */
    public static List<JavaPredictionCarry.State> missingStates(PredictionResult result, Collection<Vec3> kept) {
        record Missing(JavaPredictionCarry.State state, double distanceSqr) {}
        double[] outermost = new double[6];
        Arrays.fill(outermost, Double.NEGATIVE_INFINITY);
        for (Vec3 velocity : kept) {
            for (int side = 0; side < outermost.length; side++) {
                outermost[side] = Math.max(outermost[side], speed(velocity, side));
            }
        }
        List<Missing> missing = new ArrayList<>();
        for (PredictionResult reality : result.getAnyReality()) {
            PredVector start = reality.getInitialStartingVel();
            if (start.isTickSkip()
                    || reality.getValidMovements() == null
                    || reality.getValidMovements().getClosestTrace() == null) continue;
            Vec3 target = reality.getTarget();
            Vec3 reached = reality.getLegacyLikePredictionVector();
            Vec3 unclipped = unclippedTravel(reality);
            Vec3 shift = new Vec3(
                    missingSpeed(target.x, reached.x, unclipped.x),
                    missingSpeed(target.y, reached.y, unclipped.y),
                    missingSpeed(target.z, reached.z, unclipped.z));
            if (shift.lengthSqr() == 0.0D) continue;
            Vec3 carriedStart = start.carriedStart();
            Vec3 shifted = new Vec3(carriedStart.x + shift.x, carriedStart.y + shift.y, carriedStart.z + shift.z);
            var state = reality.getSimulationContext().getProfileCarry() instanceof JavaPredictionCarry carry
                            && carry.states().size() == 1
                    ? carry.states().getFirst()
                    : new JavaPredictionCarry.State(shifted, 0.0D, null);
            // LivingEntity#jumpFromGround keeps a faster rise, whatever slower one the kept state had.
            for (Vec3 velocity : new Vec3[] {shifted, new Vec3(shifted.x, start.y + shift.y, shifted.z)}) {
                boolean between = true;
                for (int side = 0; side < outermost.length; side++) {
                    between &= speed(velocity, side) <= outermost[side] + MISSING_SLACK;
                }
                if (between) {
                    missing.add(new Missing(
                            new JavaPredictionCarry.State(velocity, state.fallDistance(), state.stuckSpeed()),
                            shift.lengthSqr()));
                }
            }
        }
        missing.sort(Comparator.comparingDouble(Missing::distanceSqr));
        List<JavaPredictionCarry.State> nearest = new ArrayList<>();
        for (Missing candidate : missing) {
            if (nearest.size() == MAX_MISSING_STATES) break;
            if (nearest.stream().noneMatch(state -> sameStart(state, candidate.state()))) nearest.add(candidate.state());
        }
        return nearest;
    }

    private static boolean sameStart(JavaPredictionCarry.State first, JavaPredictionCarry.State second) {
        return first.velocity().distanceToSqr(second.velocity()) <= MISSING_SLACK * MISSING_SLACK
                && first.fallDistance() == second.fallDistance()
                && Objects.equals(first.stuckSpeed(), second.stuckSpeed());
    }

    /** What the start lacks on an axis whose move ended at {@code reached}. */
    private static double missingSpeed(double target, double reached, double unclipped) {
        return Math.abs(target - reached) <= MISSING_SLACK ? 0.0D : target - unclipped;
    }

    /** Whether something clipped the move of {@code result} on an axis, so that it hides the start's speed there. */
    public static boolean hidesStart(PredictionResult result) {
        for (PredictionResult reality : result.getRealities()) {
            if (reality.getValidMovements() == null
                    || reality.getValidMovements().getClosestTrace() == null
                    || reality.getLegacyLikePredictionVector().distanceToSqr(unclippedTravel(reality))
                            > MISSING_SLACK * MISSING_SLACK) return true;
        }
        return false;
    }

    /** The attempted movement before Entity#stuckSpeedMultiplier scales it, like the target. */
    private static Vec3 unclippedTravel(PredictionResult result) {
        Vec3 attempted = JavaInsideBlockEffects.attemptedMovement(result);
        Vec3 stuck = result.getValidMovements()
                .getClosestTrace()
                .position()
                .collisionStuckSpeedMultiplier(result.getSimulationContext());
        return new Vec3(attempted.x / stuck.x, attempted.y / stuck.y, attempted.z / stuck.z);
    }

    /**
     * The multipliers the client can hold after a noPhysics move. Entity#move returns before it reads the multiplier and
     * Entity#isAffectedByBlocks is false, so the move is the same for every carried state and rules none of them out.
     */
    private static List<Vec3> keptStuckSpeeds(SimulationContext context, PredictionCarry carry) {
        List<Vec3> kept = new ArrayList<>(2);
        if (carry instanceof JavaPredictionCarry java
                && java.actor() == context.getEntities().getSelf()) {
            for (JavaPredictionCarry.State state : java.states())
                if (!kept.contains(state.stuckSpeed())) kept.add(state.stuckSpeed());
        }
        if (kept.isEmpty()) kept.add(context.getRequiredCurrentMoveStuckSpeed());
        return kept;
    }

    /**
     * Entity#move's setOnGroundWithMovement on the root vehicle: checkSupportingBlock runs on the move's own
     * verticalCollisionBelow, set when collision changes a downward move's y (a landing or a step up), and
     * getBlockSpeedFactor, the effect block and the next travel's friction read the supporting block it stores. The
     * world data's support, built before the move, holds the vehicle's starting ground.
     */
    private static void settleRiddenSupport(CultPlayer player, PredictionResult result, Vec3 movement) {
        SimulationContext context = result.getSimulationContext();
        double requestedY = VelocityCandidates.preCollisionVelocity(result).y * context.getLastStuckSpeed().y;
        boolean collidedBelow = requestedY < 0.0 && !JavaFallDistance.sameMoveY(movement.y, requestedY);
        MainSupportingBlockData support = player.checkManager
                .getSimulationProcessor()
                .mainSupportingBlockAfter(
                        context.getToMaxPose(), context.getEnd().subtract(context.getStart()), collidedBelow);
        WorldData world = context.getWorldData();
        world.setMainSupportingBlockPos(support);
        world.setOnBlock(BlockProperties.getOnPos(player, support, context.getEnd()));
    }

    /**
     * Strider#floatStrider's Entity#setOnGround(true) after the travel and its callbacks: checkSupportingBlock then
     * keeps the block the travel left, which is none unless it landed. The strider's next tick reads the lava contact
     * this one leaves.
     */
    private static void settleStriderTick(CultPlayer player, PredictionResult result, Vec3 acceptedDiff) {
        SimulationContext context = result.getSimulationContext();
        if (!(context.getVehicle() instanceof PacketEntityStrider strider)) return;
        Vec3 end = context.getStart().add(JavaFallDistance.movement(result, acceptedDiff));
        strider.leaveTick(player.packetStateData.acceptedClientTick, JavaStriderFloat.inLava(player, context, end));
        WorldData world = context.getWorldData();
        MainSupportingBlockData support = world.getMainSupportingBlockPos();
        if (!support.isOnGround()
                && JavaStriderFloat.grounds(player, context, end).determinePessimistically())
            world.setMainSupportingBlockPos(new MainSupportingBlockData(support.getBlockPos(), true));
    }

    /**
     * {@code carry} plus, for each state, the stuck state that {@code last}'s move resolves against the current
     * world: LivingEntity#aiStep's applyEffectsFromBlocks sets Entity#stuckSpeedMultiplier from the world the client
     * has when it ends that tick, which can hold a block update the model applies only after it.
     */
    public static JavaPredictionCarry withStuckStatesFromCurrentWorld(
            CultPlayer player, PredictionResult last, JavaPredictionCarry carry) {
        JavaFallDistance.Moved moved = last.getJavaCommittedMove();
        if (moved == null) return carry;
        List<JavaPredictionCarry.State> states = new ArrayList<>(carry.states());
        for (JavaInsideBlockEffects.Scan scan : JavaInsideBlockEffects.scans(player, last, moved.movement(), false)) {
            if (scan == null) continue;
            for (JavaPredictionCarry.State state : carry.states()) {
                var effects = JavaInsideBlockEffects.resolve(player, last, scan, moved, state.velocity());
                if (effects.stuckSpeed() == null || effects.stuckSpeed().equals(state.stuckSpeed())) continue;
                var stuck =
                        new JavaPredictionCarry.State(state.velocity(), effects.fallDistance(), effects.stuckSpeed());
                if (!states.contains(stuck)) states.add(stuck);
            }
        }
        return states.size() == carry.states().size()
                ? carry
                : new JavaPredictionCarry(carry.actor(), carry.fallDistance(), states);
    }

    private static JavaInsideBlockEffects.State afterActorTick(
            CultPlayer player, SimulationContext context, Vec3 movement, JavaInsideBlockEffects.State state) {
        // Strider#tick -> floatStrider is AFTER LivingEntity's inside-block callbacks.
        if (!JavaStriderFloat.buoys(player, context, context.getStart().add(movement))) return state;
        return new JavaInsideBlockEffects.State(
                state.fallDistance(), state.velocity().scale(0.5).add(0, 0.05, 0), state.stuckSpeed());
    }

    private static boolean hasMatchingVelocity(JavaPredictionCarry carry, Set<Vec3> velocities) {
        List<JavaPredictionCarry.State> states = carry.states();
        for (int i = 0; i < states.size(); i++)
            if (velocities.contains(states.get(i).velocity())) return true;
        return false;
    }

    public static boolean contextUsesExactEffects(SimulationContext context) {
        return context != null && supportsExactEffects(context.getVersion());
    }

    public static boolean supportsExactEffects(ClientVersion version) {
        // 1.21.11 Entity#checkInsideBlocks already uses the same axis-ordered,
        // step-based callbacks after travel/landing as 26.1 and 26.2. In particular,
        // powder snow's inside shape must observe the fall distance at that step.
        return version.isNewerThanOrEquals(ClientVersion.V_1_21_11);
    }

    /**
     * The distinct velocities of a list of states in first-seen order, as a {@link LinkedHashSet} adding each state's
     * velocity in turn holds them. The states list must not change while the set is read.
     */
    static final class StateVelocities extends AbstractSet<Vec3> {
        private final List<JavaPredictionCarry.State> states;
        private final int size;

        StateVelocities(List<JavaPredictionCarry.State> states) {
            this.states = states;
            int size = 0;
            for (int i = 0; i < states.size(); i++) if (firstAt(i)) size++;
            this.size = size;
        }

        /** Whether no state before {@code index} has the velocity of the state at {@code index}. */
        private boolean firstAt(int index) {
            Vec3 velocity = states.get(index).velocity();
            for (int i = 0; i < index; i++)
                if (Objects.equals(velocity, states.get(i).velocity())) return false;
            return true;
        }

        @Override
        public int size() {
            return size;
        }

        @Override
        public boolean isEmpty() {
            return size == 0;
        }

        @Override
        public Iterator<Vec3> iterator() {
            return new Iterator<>() {
                private int next = advance(0);

                private int advance(int from) {
                    while (from < states.size() && !firstAt(from)) from++;
                    return from;
                }

                @Override
                public boolean hasNext() {
                    return next < states.size();
                }

                @Override
                public Vec3 next() {
                    if (next >= states.size()) throw new NoSuchElementException();
                    Vec3 velocity = states.get(next).velocity();
                    next = advance(next + 1);
                    return velocity;
                }
            };
        }
    }
}
