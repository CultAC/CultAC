package ac.cult.cultac.bedrock.prediction.simulation.travel;

import ac.cult.cultac.bedrock.prediction.input.BedrockInputFrame;
import ac.cult.cultac.bedrock.prediction.model.BedrockEffectState;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockClimbState;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockLiquidVerticalMovement;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockWaterTravelMovement;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;
import ac.cult.cultac.bedrock.prediction.world.BedrockBlockFriction;
import ac.cult.cultac.bedrock.prediction.world.BedrockMovementContext;
import ac.cult.cultac.bedrock.prediction.world.StandingSurfaceState;
import ac.cult.cultac.bedrock.prediction.world.Surface;

public final class BedrockTravelHorizontalControl {
    private static final double DEFAULT_BLOCK_FRICTION = BedrockBlockFriction.DEFAULT;
    private static final double GROUND_CONTROL_NUMERATOR = 0.21600002D;
    private static final double DRY_AIR_TRAVEL_SPEED = 0.019999999552965164D;
    private static final double INPUT_FRICTION = 0.98D;
    private static final double GROUND_CONTROL =
            GROUND_CONTROL_NUMERATOR / (DEFAULT_BLOCK_FRICTION * DEFAULT_BLOCK_FRICTION * DEFAULT_BLOCK_FRICTION);
    private static final double AIR_CONTROL = DRY_AIR_TRAVEL_SPEED * INPUT_FRICTION;
    public static final double AIR_FRICTION = 0.91F;
    private static final float GROUND_FRICTION = groundFriction(DEFAULT_BLOCK_FRICTION);
    private static final float SOUL_SAND_NO_SOUL_SPEED_FRICTION_MULTIPLIER = 1.225F;

    private static final double SPRINTING_SPEED_ATTRIBUTE_MODIFIER = 0.3D;
    private static final double SPRINT_MOVEMENT_SPEED_MULTIPLIER = 1.0D + SPRINTING_SPEED_ATTRIBUTE_MODIFIER;

    private BedrockTravelHorizontalControl() {}

    public static Step resolveWaterTravel(
            BedrockMovementState current,
            BedrockInputFrame frame,
            BedrockMovementContext context,
            BedrockEffectState effectState,
            StandingSurfaceState standingSurfaceState,
            boolean sprintSpeedInput,
            float moveInputScale) {
        double swimSpeedMultiplier = context.worldState().fluidState().swimSpeedMultiplier();
        BedrockHorizontalSpeedControl.PreparedSpeed preparedSpeed = BedrockHorizontalSpeedControl.prepare(
                current,
                frame,
                context.attributeState(),
                context.equipmentState(),
                false,
                true,
                false);
        double horizontalInputLimit = scaledInputLimit(
                BedrockWaterTravelMovement.travelScale(
                        preparedSpeed.speed(),
                        context.attributeState().underwaterMovementSpeed(),
                        context.equipmentState().depthStriderLevel(),
                        current.collisionFlags().onGround(),
                        swimSpeedMultiplier),
                moveInputScale,
                false);
        double horizontalFriction = BedrockWaterTravelMovement.horizontalDrag(
                sprintSpeedInput,
                context.equipmentState().depthStriderLevel(),
                current.collisionFlags().onGround(),
                swimSpeedMultiplier,
                GROUND_FRICTION);
        return new Step(horizontalInputLimit, horizontalFriction);
    }

    public static Step resolveLavaTravel(
            BedrockMovementContext context,
            StandingSurfaceState standingSurfaceState,
            boolean navigationCanWalkInLava,
            float moveInputScale,
            boolean onGroundTravel) {
        double horizontalInputLimit =
                scaledInputLimit(lavaTravelScale(context.attributeState().lavaMovementSpeed()), moveInputScale, false);

        double horizontalFriction = navigationCanWalkInLava
                ? groundOrAirFriction(standingSurfaceState, onGroundTravel)
                // The vanilla lava-drag system applies 0.5 to the full velocity
                // for lava-travel entities unless navigation can walk in lava.
                : BedrockLiquidVerticalMovement.LAVA_FRICTION;
        return new Step(horizontalInputLimit, horizontalFriction);
    }

    public static Step resolveNormalTravel(
            BedrockMovementState current,
            BedrockInputFrame frame,
            BedrockMovementContext context,
            BedrockEffectState effectState,
            StandingSurfaceState standingSurfaceState,
            BedrockClimbState climb,
            boolean inPowderSnow,
            boolean sprintSpeedInput,
            float moveInputScale,
            boolean onGroundTravel) {
        BedrockHorizontalSpeedControl.PreparedSpeed preparedSpeed = BedrockHorizontalSpeedControl.prepare(
                current,
                frame,
                context.attributeState(),
                context.equipmentState(),
                !onGroundTravel,
                false,
                false);
        float travelSpeed = current.isHorse() && preparedSpeed.dryAirTravelSpeed()
                ? preparedSpeed.inputRadiusSpeed()
                : normalTravelSpeed(standingSurfaceState, climb, onGroundTravel, inPowderSnow, preparedSpeed);
        double horizontalInputLimit = scaledInputLimit(
                travelSpeed, moveInputScale, sprintSpeedInput && !preparedSpeed.horizontalAttributeSpeed());
        double horizontalFriction = (float) groundOrAirFriction(standingSurfaceState, onGroundTravel)
                * context.attributeState().frictionModifier();
        return new Step(horizontalInputLimit, horizontalFriction);
    }

    private static float normalTravelSpeed(
            StandingSurfaceState standingSurfaceState,
            BedrockClimbState climb,
            boolean onGroundTravel,
            boolean inPowderSnow,
            BedrockHorizontalSpeedControl.PreparedSpeed preparedSpeed) {
        float speed = preparedSpeed.inputRadiusSpeed();
        if (preparedSpeed.dryAirTravelSpeed()) {
            return speed * (float) GROUND_CONTROL;
        }
        double blockFriction = standingSurfaceState.blockFriction();
        if (onGroundTravel && standingSurfaceState.hasSurface(Surface.SOUL_SAND)) {
            return groundTravelSpeed(
                    speed,
                    preparedSpeed.soulSpeedEnchantFlagPresent()
                            ? blockFriction
                            : (float) blockFriction * SOUL_SAND_NO_SOUL_SPEED_FRICTION_MULTIPLIER);
        }
        if (climb.climbable().horizontalControl() || inPowderSnow && onGroundTravel) {
            return speed * (float) GROUND_CONTROL;
        }
        return onGroundTravel ? groundTravelSpeed(speed, blockFriction) : speed * (float) AIR_CONTROL;
    }

    /**
     * The client scales the speed by the cube of the default ground friction over the block's, each step rounded to a
     * float. In doubles, or scaling three times, the result is a few float steps off on ice and soul sand.
     */
    private static float groundTravelSpeed(float speed, double blockFriction) {
        float ratio = GROUND_FRICTION / groundFriction(blockFriction);
        return speed * (ratio * ratio * ratio);
    }

    private static double groundOrAirFriction(StandingSurfaceState standingSurfaceState, boolean onGroundTravel) {
        return onGroundTravel ? groundFriction(standingSurfaceState.blockFriction()) : AIR_FRICTION;
    }

    /** The friction the client keeps on a block: its block friction times the air friction, a float product. */
    private static float groundFriction(double blockFriction) {
        return (float) blockFriction * (float) AIR_FRICTION;
    }

    public static float waterHorizontalDrag(
            BedrockMovementContext context, boolean sprintingWaterDrag, boolean onGround) {
        return BedrockWaterTravelMovement.horizontalDrag(
                sprintingWaterDrag,
                context.equipmentState().depthStriderLevel(),
                onGround,
                context.worldState().fluidState().swimSpeedMultiplier(),
                GROUND_FRICTION);
    }

    private static double scaledInputLimit(double baseLimit, float moveInputScale, boolean sprintSpeedInput) {
        double horizontalInputLimit = baseLimit * moveInputScale;
        return sprintSpeedInput ? horizontalInputLimit * SPRINT_MOVEMENT_SPEED_MULTIPLIER : horizontalInputLimit;
    }

    public static float lavaTravelScale(float lavaMovementSpeed) {

        return lavaMovementSpeed;
    }

    public record Step(double horizontalInputLimit, double horizontalFriction) {}
}
