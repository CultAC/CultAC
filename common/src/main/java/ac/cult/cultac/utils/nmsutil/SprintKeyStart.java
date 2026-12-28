package ac.cult.cultac.utils.nmsutil;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaFallDistance;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.enums.Pose;

/**
 * LocalPlayer#aiStep's start from the held sprint key. With the sprint flag clear, canStartSprinting and the key run
 * setSprinting(true) before the stop checks, so a tick that ends without the flag stopped it again in the same aiStep
 * (ClientSprintState#onClientTick).
 *
 * <p>From 1.21.11 to 26.4 the key starts sprinting on foot unless the player lacks forward impulse, is blind, has
 * food at or below 6 without mayfly, is in shallow water, uses an item, is fall flying, is crouching or is crawling
 * (canStartSprinting).
 */
public final class SprintKeyStart {
    private SprintKeyStart() {}

    /** Whether this client tick's LocalPlayer#aiStep certainly ran setSprinting(true) from the held sprint key. */
    public static boolean certain(CultPlayer player) {
        // PLAYER_INPUT reports the keys KeyboardInput#tick read for this aiStep, sprint included.
        return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && player.cameraEntity.isSelf()
                && player.packetStateData.knownInput.sprint()
                && allowed(player);
    }

    /** Whether canStartSprinting certainly allows this client tick's LocalPlayer#aiStep a sprint on foot. */
    public static boolean allowed(CultPlayer player) {
        if (player.isBedrockMovement() || player.inVehicle()) return false;
        // ClientInput#hasForwardImpulse.
        if (player.packetStateData.knownInput.forwardImpulse() <= 0) return false;
        // isSprintingPossible: Player#isMobilityRestricted and hasEnoughFoodToDoExhaustiveManoeuvres.
        if (player.compensatedEntities.hasPotionEffect(MovementEffect.BLINDNESS) || player.food <= 6 && !player.canFly)
            return false;
        // isSlowDueToUsingItem and isFallFlying, which this aiStep may only set later.
        if (player.clientItemUse.possiblyUsing() || player.isGliding) return false;
        // isInShallowWater, which Entity#baseTick refreshed at the movement start.
        if (possiblyInWater(player)) return false;
        // isMovingSlowly: isVisuallyCrawling is the swimming pose out of water, or the fall flying pose a glide that
        // ended since Player#updatePlayerPose leaves, and crouching was decided this aiStep.
        return player.pose != Pose.SWIMMING && player.pose != Pose.FALL_FLYING && !possiblyCrouching(player);
    }

    /**
     * Entity#wasTouchingWater after this tick's baseTick: the last move's flag, or water in any block the player's box
     * overlaps at the movement start, a superset of Entity#updateFluidHeightAndDoFluidPushing's deflated box.
     */
    private static boolean possiblyInWater(CultPlayer player) {
        PredictionResult last = player.checkManager.getSimulationProcessor().getLastPrediction();
        JavaFallDistance.Moved moved = last == null ? null : last.getJavaCommittedMove();
        return moved != null && moved.touchingWater() != DesyncStatus.FALSE || RiptideUtil.isTouchingWater(player);
    }

    /**
     * LocalPlayer#aiStep's crouching check before KeyboardInput#tick: never while flying, else the previous tick's
     * shift key or a standing box that no longer fits.
     */
    private static boolean possiblyCrouching(CultPlayer player) {
        if (FlightToggle.flyingBeforeAiStep(player)) return false;
        return player.packetStateData.lastTickShift
                || !player.canPlayerFitWithinBlocksAndEntitiesWhen(Pose.STANDING, player.x, player.y, player.z);
    }
}
