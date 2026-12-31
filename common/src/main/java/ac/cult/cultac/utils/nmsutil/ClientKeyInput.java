package ac.cult.cultac.utils.nmsutil;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMoveCollision;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.data.ClientSprintState;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * The movement input a tick's keys add. KeyboardInput#tick builds the move vector from the keys the
 * client sends in PLAYER_INPUT, LocalPlayer#modifyInput scales it, and LivingEntity#travel adds it through
 * Entity#moveRelative and Entity#getInputVector.
 */
public final class ClientKeyInput {
    private ClientKeyInput() {}

    /**
     * LivingEntity#jumping as the travel reads it: LocalPlayer#applyInput's reported jump key, which LivingEntity#aiStep
     * clears while isImmobile, at receipt-proven health at most 0 or Player#isImmobile's sleeping.
     */
    public static boolean jumping(CultPlayer player) {
        return player.packetStateData.knownInput.jump()
                && player.compensatedEntities.getSelf().actionAlive
                && (player.isBedrockMovement() || !player.isInBed);
    }

    /**
     * LivingEntity#moveRelative's addition for {@code keys}: KeyboardInput#tick, LocalPlayer#modifyInput with
     * {@code itemUseMultiplier} and {@code movingSlowlyFactor}, and Entity#getInputVector at {@code speed}.
     * LocalPlayer#aiStep computes crouching from the previous keys before Input#tick. The caller supplies each
     * source-proven slow factor from movingSlowlyFactors, including forced crouching in obstructed space.
     */
    public static Vec3 travelInput(
            CultPlayer player,
            SimulationContext context,
            KnownInput keys,
            float itemUseMultiplier,
            float movingSlowlyFactor,
            float speed) {
        // LivingEntity#aiStep clears xxa/zza after applyInput when health <= 0. PLAYER_INPUT still reports the
        // held keys. Use receipt-proven health, not the legacy isDead flag which may precede the health packet.
        if (!player.compensatedEntities.getSelf().actionAlive || !player.isBedrockMovement() && player.isInBed)
            return Vec3.ZERO;
        return modifiedInput(context, keys, itemUseMultiplier, movingSlowlyFactor, speed);
    }

    private static Vec3 modifiedInput(
            SimulationContext context,
            KnownInput keys,
            float itemUseMultiplier,
            float movingSlowlyFactor,
            float speed) {
        return inputVector(context, movementInput(context, keys, itemUseMultiplier, movingSlowlyFactor), speed);
    }

    /** The xxa/zza LocalPlayer#applyInput stores, before Entity#getInputVector rotates and scales it. */
    public static Vec3 movementInput(
            SimulationContext context, KnownInput keys, float itemUseMultiplier, float movingSlowlyFactor) {
        Vec3 modified;
        if (context.getVersion().isOlderThan(ClientVersion.V_1_21_5)) {
            // KeyboardInput#tick scales raw key impulses first; LocalPlayer applies item use, then
            // LivingEntity#aiStep applies 0.98F. Square movement correction starts in 1.21.5.
            float x = keys.strafeImpulse() * movingSlowlyFactor;
            float z = keys.forwardImpulse() * movingSlowlyFactor;
            x *= itemUseMultiplier;
            z *= itemUseMultiplier;
            modified = new Vec3(x * 0.98F, 0, z * 0.98F);
        } else {
            modified = VelocityTransformer.getExactControllerModifiedInputStatic(
                    new Vec3(keys.strafeImpulse(), 0.0D, keys.forwardImpulse()), itemUseMultiplier, movingSlowlyFactor);
        }
        return modified;
    }

    /**
     * The xxa/zza the last LocalPlayer#applyInput may have stored with {@code keys} held, the legal one first. A move
     * that is its start velocity uncut tells which slow multipliers the client traveled with; after any other tick each
     * one it may travel with stays possible.
     */
    public static List<Vec3> storedMovementInputs(
            CultPlayer player, SimulationContext context, @Nullable PredictionResult move, KnownInput keys) {
        ClientItemUseState.Snapshot use = context.getItemUse();
        List<Float> itemUses = use.travelMultipliers();
        float[] slows = movingSlowlyFactors(player, context);
        var inputs = new ArrayList<Vec3>(4);
        inputs.add(movementInput(context, keys, use.legalMultiplier(), slows[0]));
        for (float slow : slows) {
            for (float itemUse : itemUses) {
                Vec3 input = movementInput(context, keys, itemUse, slow);
                if (!inputs.contains(input)) inputs.add(input);
            }
        }
        if (inputs.size() == 1 || move == null || !showsItsInput(move)) return inputs;
        PredVector start = move.getInitialStartingVel();
        Vec3 nearestInput = null;
        double nearest = Double.MAX_VALUE;
        for (float speed : moveRelativeSpeeds(player, context, start)) {
            for (Vec3 input : inputs) {
                double distance = inputVector(context, input, speed).distanceToSqr(start.getTravelInput());
                if (distance >= nearest) continue;
                nearest = distance;
                nearestInput = input;
            }
        }
        return nearestInput == null ? inputs : List.of(nearestInput);
    }

    /** Whether nothing between LivingEntity#moveRelative and the reported end hid the input: no clamp, edge or wall. */
    private static boolean showsItsInput(PredictionResult move) {
        PredVector start = move.getInitialStartingVel();
        if (start == null || move.getSimulationContext().isWithheldPosition()) return false;
        Vec3 travelled = start.getTravelInput();
        if (travelled == null || travelled.lengthSqr() == 0) return false;
        var trace = move.getValidMovements().getClosestTrace();
        return trace != null
                && Math.abs(trace.position().x - start.x) < 1.0E-9
                && Math.abs(trace.position().z - start.z) < 1.0E-9;
    }

    /**
     * LocalPlayer#modifyInput's slow multipliers: LocalPlayer#isMovingSlowly is crouching or Entity#isVisuallyCrawling,
     * which out of water is a SWIMMING pose or, through LivingEntity#isVisuallySwimming, a FALL_FLYING pose without
     * fall flying. Player#updatePlayerPose sets the pose only after LocalPlayer#aiStep, which crouches a player whose
     * previous keys held shift only where the crouching pose fits blocks and entities
     * (Player#canPlayerFitWithinBlocksAndEntitiesWhen).
     */
    public static float[] movingSlowlyFactors(CultPlayer player, SimulationContext context) {
        float sneaking =
                (float) player.compensatedEntities.getSelf().sneakingSpeed.value();
        return switch (movingSlowly(player, context)) {
            case TRUE -> new float[] {sneaking};
            case FALSE -> new float[] {1.0F};
            case UNKNOWN -> new float[] {sneaking, 1.0F};
        };
    }

    /** LocalPlayer#isMovingSlowly as this tick's aiStep reads it, which {@link #movingSlowlyFactors} applies. */
    public static DesyncStatus movingSlowly(CultPlayer player, SimulationContext context) {
        boolean visuallySwimming =
                context.getPose() == Pose.SWIMMING || context.getPose() == Pose.FALL_FLYING && !context.isGliding();
        // isVisuallyCrawling reads the isInWater this tick's Entity#baseTick left.
        // Forge 26.1 uses the same isInWaterOrSwimmable test here and in updateSwimming.
        if (visuallySwimming && !context.getWorldData().isInWater()
                && !(context.getWorldData().isSwimming() && player.loaderFluids.continuesDrySwim())) {
            return DesyncStatus.TRUE;
        }
        return crouching(player, context);
    }

    private static DesyncStatus crouching(CultPlayer player, SimulationContext context) {
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_14)) {
            return DesyncStatus.fromBoolean(context.isLastSneaking());
        }
        // LocalPlayer#aiStep computes this before reading the new keys. These gates
        // apply to a held shift as well as crouching forced by the available space.
        if (FlightToggle.flyingBeforeAiStep(player)
                || context.getWorldData().isSwimming()
                || context.getVehicle() != null) return DesyncStatus.FALSE;
        Vec3 from = context.getStart();
        double feet = poseCheckY(player.checkManager.getSimulationProcessor().getLastPrediction(), from);
        // LocalPlayer#aiStep also crouches without shift when standing does not fit. This precedes
        // Input#tick and Player#updatePlayerPose, so the starting pose can still be STANDING.
        boolean forced = !context.isLastSneaking();
        if (forced
                && (player.isInBed
                        || player.canPlayerFitWithinBlocksAndEntitiesWhen(Pose.STANDING, from.x, feet, from.z))) {
            return DesyncStatus.FALSE;
        }
        if (player.canPlayerFitWithinBlocksAndEntitiesWhen(Pose.CROUCHING, from.x, feet, from.z)) {
            return forced && player.mayPlayerFitWithinBlocksAndEntitiesWhen(Pose.STANDING, from.x, feet, from.z)
                    ? DesyncStatus.UNKNOWN
                    : DesyncStatus.TRUE;
        }
        return player.mayPlayerFitWithinBlocksAndEntitiesWhen(Pose.CROUCHING, from.x, feet, from.z)
                ? DesyncStatus.UNKNOWN
                : DesyncStatus.FALSE;
    }

    /**
     * VoxelShape#collideX can end a downward move on an entity face even when the reported feet are just inside it.
     * LocalPlayer#aiStep tests the pose where Entity#move placed the feet, before the next input.
     */
    public static double poseCheckY(PredictionResult last, Vec3 from) {
        if (last == null
                || !(last.getCollideAxisData() instanceof JavaMoveCollision move)
                || !move.verticalCollisionBelow()
                || !move.recordsMovement()
                || move.entities().isEmpty()) return from.y;
        var context = last.getSimulationContext();
        if (context == null || context.getVehicle() != null || !from.equals(context.getEnd())) return from.y;
        double feet = context.getStart().y + move.collided().y;
        if (feet <= from.y || feet - from.y >= SimpleCollisionBox.COLLISION_EPSILON) return from.y;
        for (SimpleCollisionBox box : move.entities()) {
            if (box.maxY == feet) return feet;
        }
        return from.y;
    }

    /**
     * Every LivingEntity#moveRelative addition the reported keys give {@code candidate}'s travel: one per
     * LivingEntity#getFrictionInfluencedSpeed or Player#getFlyingSpeed the tick's ground, fluid and sprint states
     * allow, LocalPlayer#modifyInput slow factor and item-use multiplier. Empty when a pose the context does not
     * determine could slow the input.
     */
    public static List<Vec3> travelInputs(CultPlayer player, SimulationContext context, PredVector candidate) {
        // Player#isImmobile includes sleeping; LivingEntity#aiStep clears xxa/zza after applyInput.
        if (!player.isBedrockMovement() && player.isInBed) return List.of(Vec3.ZERO);
        // LivingEntity#travelFallFlying updates deltaMovement directly and never calls moveRelative.
        if (context.usesFallFlyingMovement() && !context.getWorldData().isInLiquid()) return List.of(Vec3.ZERO);
        KnownInput keys = player.packetStateData.knownInput;
        ClientItemUseState.Snapshot use = context.getItemUse();
        List<Float> itemUses = use.travelMultipliers();
        float[] slows = movingSlowlyFactors(player, context);
        List<Vec3> inputs = new ArrayList<>(2);
        for (float speed : moveRelativeSpeeds(player, context, candidate)) {
            for (float slow : slows) {
                for (float itemUse : itemUses) {
                    Vec3 input = travelInput(player, context, keys, itemUse, slow, speed);
                    if (input == null) return List.of();
                    if (!inputs.contains(input)) inputs.add(input);
                }
            }
        }
        return inputs;
    }

    /**
     * The exact LivingEntity#moveRelative inputs {@code candidate}'s travel may add: those of the reported keys when
     * {@code reportedKeys}, and every KeyboardInput direction otherwise. While a use certainly slows the client
     * (a legal multiplier below 1), the unslowed input of the same keys stays a candidate too: NoSlow, not the
     * simulation, owns the offset of a move that ignored the slowdown.
     */
    public static List<Vec3> exactTravelInputs(
            CultPlayer player, SimulationContext context, PredVector candidate, boolean reportedKeys) {
        return exactInputs(player, context, candidate, reportedKeys, false);
    }

    /**
     * LocalPlayer#isHorizontalCollisionMinor reads xxa/zza even when travelFallFlying never calls moveRelative, or
     * its speed is zero. Rotate those same modified keys at unit speed, independently of travel's acceleration.
     */
    public static List<Vec3> collisionInputs(
            CultPlayer player, SimulationContext context, PredVector candidate, boolean reportedKeys) {
        return exactInputs(player, context, candidate, reportedKeys, true);
    }

    private static List<Vec3> exactInputs(
            CultPlayer player,
            SimulationContext context,
            PredVector candidate,
            boolean reportedKeys,
            boolean collisionInput) {
        // Before 1.21.5 travelFallFlying still glides on a climbable and never calls moveRelative.
        // From 1.21.5 usesFallFlyingMovement excludes the certain travelInAir branch; an unknown climbable
        // can still supply both source branches below.
        boolean gliding =
                context.usesFallFlyingMovement() && !context.getWorldData().isInLiquid();
        DesyncStatus climbing = context.getWorldData().getClimbingAtStart();
        if (!collisionInput
                && gliding
                && (context.getVersion().isOlderThan(ClientVersion.V_1_21_5) || !climbing.determineOptimistically()))
            return List.of(Vec3.ZERO);
        // LivingEntity#aiStep clears xxa/zza after applyInput when health <= 0.
        if (!player.compensatedEntities.getSelf().actionAlive || !player.isBedrockMovement() && player.isInBed)
            return List.of(Vec3.ZERO);
        ClientItemUseState.Snapshot use = context.getItemUse();
        List<Float> itemUses = use.travelMultipliers();
        if (use.legalMultiplier() < 1.0F && !itemUses.contains(1.0F)) {
            itemUses = new ArrayList<>(itemUses);
            itemUses.add(1.0F);
        }
        float[] slows = movingSlowlyFactors(player, context);
        List<Float> speeds = collisionInput ? List.of(1.0F) : moveRelativeSpeeds(player, context, candidate);
        var inputs = new ArrayList<Vec3>(4);
        if (!collisionInput && gliding && climbing.isDesync()) inputs.add(Vec3.ZERO);
        if (reportedKeys) {
            addInputs(inputs, context, player.packetStateData.knownInput, speeds, slows, itemUses);
            return inputs;
        }
        for (int forward = -1; forward <= 1; forward++) {
            for (int strafe = -1; strafe <= 1; strafe++) {
                var keys = new KnownInput(forward > 0, forward < 0, strafe > 0, strafe < 0, false, false, false);
                addInputs(inputs, context, keys, speeds, slows, itemUses);
            }
        }
        return inputs;
    }

    private static void addInputs(
            List<Vec3> inputs,
            SimulationContext context,
            KnownInput keys,
            List<Float> speeds,
            float[] slows,
            List<Float> itemUses) {
        for (float speed : speeds) {
            for (float slow : slows) {
                for (float itemUse : itemUses) {
                    Vec3 input = modifiedInput(context, keys, itemUse, slow, speed);
                    if (!inputs.contains(input)) inputs.add(input);
                }
            }
        }
    }

    /** The LivingEntity#moveRelative additions the reported keys give a travel on foot that starts from the ground. */
    public static List<Vec3> groundInputs(CultPlayer player, SimulationContext context) {
        List<Float> speeds = new ArrayList<>(2);
        for (float speed : context.getGroundMoveRelativeSpeeds(player, ClientSprintState.Outcome.ANY)) speeds.add(speed);
        List<Float> itemUses = new ArrayList<>(context.getItemUse().travelMultipliers());
        if (!itemUses.contains(1.0F)) itemUses.add(1.0F);
        List<Vec3> inputs = new ArrayList<>(2);
        addInputs(
                inputs,
                context,
                player.packetStateData.knownInput,
                speeds,
                movingSlowlyFactors(player, context),
                itemUses);
        return inputs;
    }

    /** All KeyboardInput movement directions, independently of the keys the player reported. */
    public static List<Vec3> possibleTravelInputs(CultPlayer player, SimulationContext context, PredVector candidate) {
        if (!player.isBedrockMovement() && player.isInBed) return List.of(Vec3.ZERO);
        if (context.usesFallFlyingMovement() && !context.getWorldData().isInLiquid()) return List.of(Vec3.ZERO);
        if (!player.compensatedEntities.getSelf().actionAlive) return List.of(Vec3.ZERO);
        ClientItemUseState.Snapshot use = context.getItemUse();
        List<Float> itemUses = use.travelMultipliers();
        float[] slows = movingSlowlyFactors(player, context);
        var inputs = new ArrayList<Vec3>();
        for (int forward = -1; forward <= 1; forward++) {
            for (int strafe = -1; strafe <= 1; strafe++) {
                var keys = new KnownInput(forward > 0, forward < 0, strafe > 0, strafe < 0, false, false, false);
                for (float speed : moveRelativeSpeeds(player, context, candidate)) {
                    for (float slow : slows) {
                        for (float itemUse : itemUses) {
                            Vec3 input = modifiedInput(context, keys, itemUse, slow, speed);
                            if (!inputs.contains(input)) inputs.add(input);
                        }
                    }
                }
            }
        }
        return inputs;
    }

    /**
     * The moveRelative speeds of {@code candidate}'s travel: in LivingEntity#travelInAir on the ground and in
     * LivingEntity#travelInWater, one per getSpeed() its sprint modifier outcome allows. Player#isAffectedByFluids is
     * false in flight, so a flyer travels in air even in water or lava, and LivingEntity#getFrictionInfluencedSpeed
     * reads getSpeed() on the ground before Player#getFlyingSpeed. A flyer is on the ground for the travel after
     * LocalPlayer#aiStep's double-tap takeoff: jumpFromGround keeps onGround.
     */
    private static List<Float> moveRelativeSpeeds(CultPlayer player, SimulationContext context, PredVector candidate) {
        WorldData world = context.getWorldData();
        List<Float> speeds = new ArrayList<>(2);
        boolean water = world.isInWater();
        boolean lava = world.isInLava();
        boolean flying = player.isFlying;
        boolean inAir = context.getVehicle() == null && (flying || !water && !lava);
        ClientSprintState.Outcome outcome = context.getSprintOutcome(player, candidate);
        for (boolean onGround : world.getLastOnGround().getStates()) {
            if (inAir && onGround && context.isSprintModifier()) {
                for (float speed : context.getGroundMoveRelativeSpeeds(player, outcome))
                    if (!speeds.contains(speed)) speeds.add(speed);
            } else if (inAir && !onGround && !flying) {
                // Player#getFlyingSpeed reads the sprint flag.
                for (boolean sprinting : context.getIsSprinting().getStates()) {
                    float speed = sprinting ? 0.025999999F : 0.02F;
                    if (!speeds.contains(speed)) speeds.add(speed);
                }
            } else {
                for (float speed : context.getMoveRelativeSpeeds(player, onGround, water, lava, outcome))
                    if (!speeds.contains(speed)) speeds.add(speed);
            }
        }
        return speeds;
    }

    /** Entity#getInputVector. */
    public static Vec3 inputVector(SimulationContext context, Vec3 input, float speed) {
        double lengthSqr = input.lengthSqr();
        if (lengthSqr < 1.0E-7D) return Vec3.ZERO;
        Vec3 movement = (lengthSqr > 1.0D ? input.normalize() : input).scale(speed);
        float yawRadians = context.getXRot() * ((float) Math.PI / 180F);
        float sin = context.getTrig().sin(yawRadians);
        float cos = context.getTrig().cos(yawRadians);
        return new Vec3(movement.x * cos - movement.z * sin, movement.y, movement.z * cos + movement.x * sin);
    }
}
