package ac.cult.cultac.utils.nmsutil;

import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;

/**
 * The movement input a tick's keys add. KeyboardInput#tick builds the move vector from the keys the
 * client sends in PLAYER_INPUT, LocalPlayer#modifyInput scales it, and LivingEntity#travel adds it through
 * Entity#moveRelative and Entity#getInputVector.
 */
public final class ClientKeyInput {
    private ClientKeyInput() {}

    /**
     * LivingEntity#moveRelative's addition for {@code keys}: KeyboardInput#tick, LocalPlayer#modifyInput with
     * {@code itemUseMultiplier} and {@code movingSlowlyFactor}, and Entity#getInputVector at {@code speed}.
     * LocalPlayer#aiStep computes crouching from the previous keys before Input#tick. Null when a pose the context does
     * not determine could slow the input.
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
        if (!player.compensatedEntities.getSelf().actionAlive) return Vec3.ZERO;
        Vec3 start = context.getStart();
        SimpleCollisionBox standing = GetBoundingBox.getBoundingBoxFromPosAndSize(
                        start.x,
                        start.y,
                        start.z,
                        Pose.STANDING.width * context.getScale(),
                        Pose.STANDING.height * context.getScale())
                .expand(-SimpleCollisionBox.COLLISION_EPSILON);
        // LocalPlayer#aiStep crouches where crouching fits and shift was held or standing does not fit.
        if (!Collisions.isEmpty(player, standing)) return null;

        Vec3 modified = VelocityTransformer.getExactControllerModifiedInputStatic(
                new Vec3(keys.strafeImpulse(), 0.0D, keys.forwardImpulse()), itemUseMultiplier, movingSlowlyFactor);
        return inputVector(context, modified, speed);
    }

    /**
     * {@link #travelInput} with the {@code movingSlowlyFactor} of the poses that fit: where neither standing nor
     * crouching fits, LocalPlayer#aiStep crouches nobody and the factor is the crawl's or 1. In water the SWIMMING
     * pose is no crawl.
     */
    public static Vec3 posedTravelInput(
            CultPlayer player,
            SimulationContext context,
            KnownInput keys,
            float itemUseMultiplier,
            float movingSlowlyFactor,
            float speed) {
        Vec3 input = travelInput(player, context, keys, itemUseMultiplier, movingSlowlyFactor, speed);
        if (input != null || context.getWorldData().getInWater().determineOptimistically()) return input;
        Vec3 start = context.getStart();
        if (player.mayPlayerFitWithinBlocksAndEntitiesWhen(Pose.CROUCHING, start.x, start.y, start.z)) return null;
        Vec3 modified = VelocityTransformer.getExactControllerModifiedInputStatic(
                new Vec3(keys.strafeImpulse(), 0.0D, keys.forwardImpulse()), itemUseMultiplier, movingSlowlyFactor);
        return inputVector(context, modified, speed);
    }

    /**
     * {@link #travelInput} for a player out of water, neither flying, swimming nor riding. In the SWIMMING pose
     * Player#updatePlayerPose gives a player that fits neither standing nor crouching, Entity#isVisuallyCrawling makes
     * LocalPlayer#isMovingSlowly true whatever the keys, so LocalPlayer#modifyInput scales the input by sneaking_speed.
     * Otherwise see {@link #standingOrCrouchingInput}.
     */
    public static Vec3 onFootTravelInput(
            CultPlayer player,
            SimulationContext context,
            KnownInput keys,
            float itemUseMultiplier,
            float movingSlowlyFactor,
            float speed) {
        if (context.getPose() == Pose.SWIMMING && player.compensatedEntities.getSelf().actionAlive) {
            float sneakingSpeed = (float) player.compensatedEntities.getSelf().sneakingSpeed.value();
            Vec3 modified = VelocityTransformer.getExactControllerModifiedInputStatic(
                    new Vec3(keys.strafeImpulse(), 0.0D, keys.forwardImpulse()), itemUseMultiplier, sneakingSpeed);
            return inputVector(context, modified, speed);
        }
        return standingOrCrouchingInput(player, context, keys, itemUseMultiplier, movingSlowlyFactor, speed);
    }

    /**
     * {@link #travelInput} for a player neither flying, swimming nor riding. Where the standing pose does not fit and
     * the crouching pose fits blocks and entities, LocalPlayer#aiStep crouches it whatever the keys, so
     * LocalPlayer#modifyInput scales the input by sneaking_speed. Null where neither pose fits.
     */
    private static Vec3 standingOrCrouchingInput(
            CultPlayer player,
            SimulationContext context,
            KnownInput keys,
            float itemUseMultiplier,
            float movingSlowlyFactor,
            float speed) {
        Vec3 input = travelInput(player, context, keys, itemUseMultiplier, movingSlowlyFactor, speed);
        if (input != null) return input;
        Vec3 start = context.getStart();
        if (!player.canPlayerFitWithinBlocksAndEntitiesWhen(Pose.CROUCHING, start.x, start.y, start.z)) return null;
        float sneakingSpeed = (float) player.compensatedEntities.getSelf().sneakingSpeed.value();
        Vec3 modified = VelocityTransformer.getExactControllerModifiedInputStatic(
                new Vec3(keys.strafeImpulse(), 0.0D, keys.forwardImpulse()), itemUseMultiplier, sneakingSpeed);
        return inputVector(context, modified, speed);
    }

    /**
     * {@link #standingOrCrouchingInput} for a player in water that Entity#updateSwimming left not swimming. Where
     * neither the standing nor the crouching pose fits, LocalPlayer#aiStep does not crouch it and
     * Entity#isVisuallyCrawling is false in water, so LocalPlayer#modifyInput leaves the keys unslowed. Null where the
     * crouching pose may fit.
     */
    public static Vec3 wadingTravelInput(
            CultPlayer player,
            SimulationContext context,
            KnownInput keys,
            float itemUseMultiplier,
            float movingSlowlyFactor,
            float speed) {
        Vec3 input = standingOrCrouchingInput(player, context, keys, itemUseMultiplier, movingSlowlyFactor, speed);
        if (input != null) return input;
        Vec3 start = context.getStart();
        if (player.mayPlayerFitWithinBlocksAndEntitiesWhen(Pose.CROUCHING, start.x, start.y, start.z)) return null;
        Vec3 modified = VelocityTransformer.getExactControllerModifiedInputStatic(
                new Vec3(keys.strafeImpulse(), 0.0D, keys.forwardImpulse()), itemUseMultiplier, 1.0F);
        return inputVector(context, modified, speed);
    }

    /**
     * {@link #travelInput} for a player Entity#updateSwimming left swimming in water, where no pose slows the input:
     * LocalPlayer#aiStep never crouches a swimming player, and Entity#isVisuallyCrawling is false in water.
     */
    public static Vec3 swimmingTravelInput(
            CultPlayer player, SimulationContext context, KnownInput keys, float itemUseMultiplier, float speed) {
        if (!player.compensatedEntities.getSelf().actionAlive) return Vec3.ZERO;
        Vec3 modified = VelocityTransformer.getExactControllerModifiedInputStatic(
                new Vec3(keys.strafeImpulse(), 0.0D, keys.forwardImpulse()), itemUseMultiplier, 1.0F);
        return inputVector(context, modified, speed);
    }

    /**
     * Whether {@link #travelInput} gives an input rather than null in this context, whatever the keys, multipliers and
     * speed. {@code standing} is working space.
     */
    public static boolean decidesTravelInput(CultPlayer player, SimulationContext context, SimpleCollisionBox standing) {
        return decidesTravelInput(player, context, context.getStart(), standing);
    }

    /** {@link #decidesTravelInput(CultPlayer, SimulationContext, SimpleCollisionBox)} for a travel from {@code start}. */
    public static boolean decidesTravelInput(
            CultPlayer player, SimulationContext context, Vec3 start, SimpleCollisionBox standing) {
        if (!player.compensatedEntities.getSelf().actionAlive) return true;
        GetBoundingBox.getBoundingBoxFromPosAndSize(
                        standing,
                        start.x,
                        start.y,
                        start.z,
                        Pose.STANDING.width * context.getScale(),
                        Pose.STANDING.height * context.getScale())
                .expand(-SimpleCollisionBox.COLLISION_EPSILON);
        return Collisions.isEmpty(player, standing);
    }

    /**
     * {@link #travelInput}'s x and z written into {@code out[at]} and {@code out[at + 1]}, in a context
     * {@link #decidesTravelInput} accepts.
     */
    public static void travelInput(
            double[] out,
            int at,
            CultPlayer player,
            SimulationContext context,
            KnownInput keys,
            float itemUseMultiplier,
            float movingSlowlyFactor,
            float speed) {
        if (!player.compensatedEntities.getSelf().actionAlive) {
            out[at] = Vec3.ZERO.x;
            out[at + 1] = Vec3.ZERO.z;
            return;
        }
        Vec3 modified = VelocityTransformer.getExactControllerModifiedInputStatic(
                new Vec3(keys.strafeImpulse(), 0.0D, keys.forwardImpulse()), itemUseMultiplier, movingSlowlyFactor);
        inputVector(out, at, context, modified, speed);
    }

    /** {@link #inputVector(SimulationContext, Vec3, float)}'s x and z written into {@code out}. */
    private static void inputVector(double[] out, int at, SimulationContext context, Vec3 input, float speed) {
        double lengthSqr = input.lengthSqr();
        if (lengthSqr < 1.0E-7D) {
            out[at] = Vec3.ZERO.x;
            out[at + 1] = Vec3.ZERO.z;
            return;
        }
        double x = input.x;
        double z = input.z;
        if (lengthSqr > 1.0D) {
            // Vec3#normalize.
            double length = input.length();
            x = length < 1.0E-5F ? Vec3.ZERO.x : x / length;
            z = length < 1.0E-5F ? Vec3.ZERO.z : z / length;
        }
        double movementX = x * speed;
        double movementZ = z * speed;
        float yawRadians = context.getXRot() * ((float) Math.PI / 180F);
        float sin = context.getTrig().clientSin(yawRadians);
        float cos = context.getTrig().clientCos(yawRadians);
        out[at] = movementX * cos - movementZ * sin;
        out[at + 1] = movementZ * cos + movementX * sin;
    }

    /** Entity#getInputVector. */
    private static Vec3 inputVector(SimulationContext context, Vec3 input, float speed) {
        double lengthSqr = input.lengthSqr();
        if (lengthSqr < 1.0E-7D) return Vec3.ZERO;
        Vec3 movement = (lengthSqr > 1.0D ? input.normalize() : input).scale(speed);
        float yawRadians = context.getXRot() * ((float) Math.PI / 180F);
        float sin = context.getTrig().clientSin(yawRadians);
        float cos = context.getTrig().clientCos(yawRadians);
        return new Vec3(movement.x * cos - movement.z * sin, movement.y, movement.z * cos + movement.x * sin);
    }
}
