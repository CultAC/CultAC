package ac.cult.cultac.checks.impl.prediction.stage.world;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.CarriedPush;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.*;
import ac.cult.cultac.utils.debug.DebugText;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;

@AllArgsConstructor
@Getter
public class WorldData implements DebugText.Recordable {
    @Setter
    DesyncStatus lastOnGround;

    @Setter
    DesyncStatus inWater;

    @Setter
    DesyncStatus inLava;

    DesyncStatus touchingLava;

    @Setter
    DesyncStatus inFlowingLiquid;

    @Setter
    boolean mightBeInBlock;

    /** The x step of the deltaMovement LocalPlayer#moveTowardsClosestSpace sets before travel; 0 if it sets none. */
    int closestSpaceStepX;

    /** The z step of the deltaMovement LocalPlayer#moveTowardsClosestSpace sets before travel; 0 if it sets none. */
    int closestSpaceStepZ;

    /**
     * The neighbors LocalPlayer#moveTowardsClosestSpace may step towards: one bit per {@link #ESCAPE_WEST},
     * {@link #ESCAPE_EAST}, {@link #ESCAPE_NORTH} and {@link #ESCAPE_SOUTH} free beside a suffocating corner.
     */
    int closestSpaceEscapes;

    public static final int ESCAPE_WEST = 1;
    public static final int ESCAPE_EAST = 2;
    public static final int ESCAPE_NORTH = 4;
    public static final int ESCAPE_SOUTH = 8;

    boolean canJump;
    boolean canFluidHop;
    boolean canFloatWhileRidden;
    boolean couldFloatWhileRidden;
    DesyncStatus climbingAtStart;

    @Setter
    DesyncStatus climbing;

    int numColliding;

    @Setter
    int numCollidingTickingAfterPlayer;

    /** The riders outside the player's riding trees among {@link #numCollidingTickingAfterPlayer}. */
    @Setter
    int numRidersTickingAfterPlayer;

    int numPushing;
    int numCarriedPushing;
    CarriedPush carriedPush;

    /** The x/z range of the entity pushes in this travel's start, taken while shift was held; null if none. */
    SimpleCollisionBox entityPushes;

    /** The part of {@link #entityPushesAfterPlayer} from the riders in {@link #numRidersTickingAfterPlayer}. */
    @Setter
    SimpleCollisionBox riderPushesAfterPlayer;

    /** The x/z range of the entity pushes of this client tick after this travel, as {@link #entityPushes}. */
    @Setter
    SimpleCollisionBox entityPushesAfterPlayer;

    /** Whether Entity#push may move the player: not while it certainly carries a passenger (Entity#isVehicle). */
    boolean pushable;

    // Default model state identifies the supporting block, independent of its properties.
    @Setter
    int onBlock;

    StuckEdgeData sneak;
    BubbleColumnData bubbleColumn;
    PistonPushes pistonPushes;

    @Setter
    StuckSpeedData stuckSpeed;

    DesyncStatus honeySlide;
    DesyncStatus onHoneyBlock;

    @Setter
    MainSupportingBlockData mainSupportingBlockPos;

    SimpleCollisionBox fishingRodPulls;

    /** The x/z range of the pushes taken while the level loaded, carried into the first loaded travel; null if none. */
    SimpleCollisionBox loadingLevelPushes;

    /** The previous client tick's ground state, before this tick's pushes or riptide mark it unknown. */
    DesyncStatus carriedOnGround;

    /** Entity#isEyeInFluid(WATER) after this tick's Entity#baseTick. */
    boolean eyeInWater;

    /**
     * Entity#isEyeInFluid(WATER) as this tick leaves it: {@link #eyeInWater}, or the sample LivingEntity#checkFallDamage
     * takes after the travel.
     */
    @Setter
    boolean eyeLeftInWater;

    /** Whether the eye of the pose a swim that may have ended left is in the other fluid, so the client's is open. */
    boolean eyeOpen;

    /** LocalPlayer#isUnderWater during this tick: the previous tick's {@link #eyeLeftInWater}. */
    boolean underwater;

    /** Entity#isSwimming after this tick's Entity#updateSwimming; true if the client may swim. */
    boolean swimming;

    /**
     * Whether this tick's Entity#updateSwimming may have ended a swim {@link #swimming} keeps: the client held the swim
     * and the engine leaves open whether that update found water.
     */
    boolean swimMayHaveEnded;

    /**
     * Ticks since the last one that may have ended the swim in which a client out of it samples a dry eye: 1 after the
     * first, 2 once LocalPlayer#aiStep has read that eye in water and so stopped its sprint.
     */
    int dryTicksOutOfSwim;

    /** Entity#isInWater where this tick's riptide release found a swimming player; null without such a release. */
    DesyncStatus waterAtRelease;

    /** A vehicle's Entity#isInWater after this tick's Entity#baseTick, from the blocks the client holds this tick. */
    boolean vehicleInWater;

    /** Whether LivingEntity#checkAutoSpinAttack may find a LivingEntity after this tick's travel. */
    boolean spinAttackTarget;

    /**
     * Whether that LivingEntity may be a RemotePlayer: Player#attack reaches Player#causeExtraKnockback only through
     * Entity#hurtOrSimulate, and RemotePlayer is the one LivingEntity whose hurtClient returns true.
     */
    boolean spinAttackPlayer;

    /** Whether this tick's Entity#applyEffectsFromBlocks may set Entity#isInPowderSnow, next tick's wasInPowderSnow. */
    boolean inPowderSnow;

    /**
     * Whether Entity#getFluidHeight(WATER) after this tick's Entity#baseTick is above 0.4, at least
     * Entity#getFluidJumpThreshold, in every pose extent the client may hold: LivingEntity#aiStep then runs
     * jumpInLiquid for a held jump on the ground too.
     */
    boolean aboveWaterJumpThreshold;

    /**
     * LivingEntity#canStandOnFluid for the fluid at the actor's starting block, for which LivingEntity#travel takes
     * travelInAir whatever fluid the body touches.
     */
    boolean standsOnStartFluid;

    /** Every field, as the Cult Log prints them. A new field belongs here too; CultLogContentTest checks. */
    @Override
    public void appendTo(DebugText.Builder sb) {
        sb.append("WorldData(lastOnGround=").append(lastOnGround);
        sb.append(", inWater=").append(inWater);
        sb.append(", inLava=").append(inLava);
        sb.append(", touchingLava=").append(touchingLava);
        sb.append(", inFlowingLiquid=").append(inFlowingLiquid);
        sb.append(", mightBeInBlock=").append(mightBeInBlock);
        sb.append(", closestSpaceStepX=").append(closestSpaceStepX);
        sb.append(", closestSpaceStepZ=").append(closestSpaceStepZ);
        sb.append(", closestSpaceEscapes=").append(closestSpaceEscapes);
        sb.append(", canJump=").append(canJump);
        sb.append(", canFluidHop=").append(canFluidHop);
        sb.append(", canFloatWhileRidden=").append(canFloatWhileRidden);
        sb.append(", couldFloatWhileRidden=").append(couldFloatWhileRidden);
        sb.append(", climbingAtStart=").append(climbingAtStart);
        sb.append(", climbing=").append(climbing);
        sb.append(", numColliding=").append(numColliding);
        sb.append(", numCollidingTickingAfterPlayer=").append(numCollidingTickingAfterPlayer);
        sb.append(", numRidersTickingAfterPlayer=").append(numRidersTickingAfterPlayer);
        sb.append(", numPushing=").append(numPushing);
        sb.append(", numCarriedPushing=").append(numCarriedPushing);
        sb.append(", carriedPush=").append(carriedPush);
        sb.append(", entityPushes=").append(entityPushes);
        sb.append(", riderPushesAfterPlayer=").append(riderPushesAfterPlayer);
        sb.append(", entityPushesAfterPlayer=").append(entityPushesAfterPlayer);
        sb.append(", pushable=").append(pushable);
        sb.append(", onBlock=").append(onBlock);
        sb.append(", sneak=").append(sneak);
        sb.append(", bubbleColumn=").append(bubbleColumn);
        sb.append(", pistonPushes=").append(pistonPushes);
        sb.append(", stuckSpeed=").append(stuckSpeed);
        sb.append(", honeySlide=").append(honeySlide);
        sb.append(", onHoneyBlock=").append(onHoneyBlock);
        sb.append(", mainSupportingBlockPos=").append(mainSupportingBlockPos);
        sb.append(", fishingRodPulls=").append(fishingRodPulls);
        sb.append(", loadingLevelPushes=").append(loadingLevelPushes);
        sb.append(", carriedOnGround=").append(carriedOnGround);
        sb.append(", eyeInWater=").append(eyeInWater);
        sb.append(", eyeLeftInWater=").append(eyeLeftInWater);
        sb.append(", eyeOpen=").append(eyeOpen);
        sb.append(", underwater=").append(underwater);
        sb.append(", swimming=").append(swimming);
        sb.append(", swimMayHaveEnded=").append(swimMayHaveEnded);
        sb.append(", dryTicksOutOfSwim=").append(dryTicksOutOfSwim);
        sb.append(", waterAtRelease=").append(waterAtRelease);
        sb.append(", vehicleInWater=").append(vehicleInWater);
        sb.append(", spinAttackTarget=").append(spinAttackTarget);
        sb.append(", spinAttackPlayer=").append(spinAttackPlayer);
        sb.append(", inPowderSnow=").append(inPowderSnow);
        sb.append(", aboveWaterJumpThreshold=").append(aboveWaterJumpThreshold);
        sb.append(", standsOnStartFluid=").append(standsOnStartFluid);
        sb.append(')');
    }

    @Override
    public String toString() {
        return DebugText.print(this);
    }

    /** A shallow copy: carry contexts share its sub-objects and boxes, so none may be mutated in place. */
    public WorldData copy() {
        return new WorldData(
                lastOnGround,
                inWater,
                inLava,
                touchingLava,
                inFlowingLiquid,
                mightBeInBlock,
                closestSpaceStepX,
                closestSpaceStepZ,
                closestSpaceEscapes,
                canJump,
                canFluidHop,
                canFloatWhileRidden,
                couldFloatWhileRidden,
                climbingAtStart,
                climbing,
                numColliding,
                numCollidingTickingAfterPlayer,
                numRidersTickingAfterPlayer,
                numPushing,
                numCarriedPushing,
                carriedPush,
                entityPushes,
                riderPushesAfterPlayer,
                entityPushesAfterPlayer,
                pushable,
                onBlock,
                sneak,
                bubbleColumn,
                pistonPushes,
                stuckSpeed,
                honeySlide,
                onHoneyBlock,
                mainSupportingBlockPos,
                fishingRodPulls,
                loadingLevelPushes,
                carriedOnGround,
                eyeInWater,
                eyeLeftInWater,
                eyeOpen,
                underwater,
                swimming,
                swimMayHaveEnded,
                dryTicksOutOfSwim,
                waterAtRelease,
                vehicleInWater,
                spinAttackTarget,
                spinAttackPlayer,
                inPowderSnow,
                aboveWaterJumpThreshold,
                standsOnStartFluid);
    }

    public boolean mustBeInLiquid() {
        return inWater.determinePessimistically() || inLava.determinePessimistically();
    }

    public boolean maybeInLiquid() {
        return inWater.determineOptimistically() || inLava.determineOptimistically();
    }
}
