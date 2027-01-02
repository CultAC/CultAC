package ac.cult.cultac.checks.impl.prediction.checks;

import ac.cult.cultac.bedrock.prediction.BedrockPredictionResult;
import ac.cult.cultac.bedrock.prediction.BedrockVerticalCollisionVerdict;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementEngine;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ExternalMovementUncertainty;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.MovementTrace;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.NumFormatter;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.PistonPushes;
import ac.cult.cultac.utils.data.ShulkerBoxShoveResult;
import ac.cult.cultac.utils.latency.CompensatedWorldPistons;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;

public class NoFall implements EngineCheck {
    private static final VanillaStepProof STEP_PROOF = new VanillaStepProof();

    @Override
    public void handleResult(CultPlayer player, PredictionResult result, PredictionResult lastResult) {
        BedrockPredictionResult bedrockResult = result.getProfileResult(BedrockPredictionResult.class);
        if (bedrockResult != null) {
            handleBedrockResult(player, result, bedrockResult.verticalCollisionVerdict());
            return;
        }

        CollideAxisData.CollideResult downCollide = result.getCollideAxisData().getYNeg();
        boolean canCollideDown = downCollide != null && downCollide.isLikelyCollide();

        if (result.getSimulationContext().getVehicle() != null) return;

        boolean flaggedNoFall = false;
        final NoFallPseudo noFallPseudo = player.checkManager.getNoFallPseudo();

        PistonPushes pushes = result.getSimulationContext().getWorldData().getPistonPushes();
        // From 26.3 the shulker box block shoves, and the piston shoves that reach the travel's end, are the packet's
        // last Entity#move calls, and the last sets onGround; one without a downward move clears it.
        boolean shoveMayEndMove = pushes != null
                && (!pushes.getShulkerBoxPush().isEmpty() && !pushes.isShulkerBoxShoveBeforeTravel()
                        || !pushes.getPistonPush().isEmpty()
                                && pistonShoveMayClearGround(player, result));
        ShulkerBoxShoveResult shoveEndsMove = null;
        if (shoveMayEndMove && pushes.getShulkerBoxShovesAfterTravel() != null) {
            // The prediction's trace holds what the shoves left, or nothing when none reached the player.
            MovementTrace trace = result.getValidMovements().getClosestTrace();
            shoveEndsMove = trace == null ? null : trace.shulkerBoxShove();
            shoveMayEndMove = shoveEndsMove != null;
        }
        if (canCollideDown && !shoveMayEndMove && !result.getSimulationContext().isOnGround()) {
            CompensatedWorldPistons.Shove pistonShove =
                    JavaMovementEngine.pistonShoveAfterTravel(player, result, lastResult);
            shoveMayEndMove = pistonShove != null && !pistonShove.onGround()
                    || player.compensatedWorld.mayLidPushAfterTravel(
                            result.getSimulationContext().getToActualPose());
        }

        SimpleCollisionBox valid = result.getValidMovements().getCollisionIgnoredMaxStartingVelExtents();
        double stuckSpeedY = result.getSimulationContext().getLastStuckSpeed().y;
        // Every Entity#move sets onGround from its own collision, so the travel lands by its own displacement:
        // the reported movement minus the position-only shove.
        double travelY = result.getTarget().y - result.getPositionOnlyDelta().y / stuckSpeedY;
        boolean desiredOnGround = canCollideDown;

        if (shoveEndsMove != null) {
            boolean reported = result.getSimulationContext().isOnGround();
            if (reported != shoveEndsMove.onGround()) {
                result.addFlag(noFallPseudo, () -> String.valueOf(reported), 0.1);
                flaggedNoFall = true;
            }
        } else if (result.getSimulationContext().isOnGround()
                && !endsOnFloor(downCollide, travelY, stuckSpeedY)
                && !landsOnTinyFall(player, result)
                && !STEP_PROOF.canStandAtDestination(player, result, lastResult)) {
            result.addFlag(noFallPseudo, () -> "true", 0.1);
            flaggedNoFall = true;
            desiredOnGround = false;
        }

        // The player is off the ground and can collide to the ground
        if (!result.getSimulationContext().isOnGround()
                && !shoveMayEndMove
                && canCollideDown
                && valid.maxY + 0.001 < travelY // And their valid Y is below their actual movement
                && (downCollide.inMovementSpace(stuckSpeedY) + 0.001 >= travelY // And they recovered by colliding
                        || stepsUpFromDownwardMove(result, valid))) {
            result.addFlag(noFallPseudo, () -> "false", 0.1);
            flaggedNoFall = true;
        }

        double validY = result.getAcceptedClosestToTarget().y;
        double targetY = result.getTarget().y;
        // > 0 resets fall damage, except for a player on a floor that rises by rounding alone, such as a floating boat.
        double heldRise = desiredOnGround
                        && result.getSimulationContext().isOnGround()
                        && result.getSimulationContext().getLastOnGround() == DesyncStatus.TRUE
                ? SimpleCollisionBox.COLLISION_EPSILON
                : 0.0D;
        boolean sent = player.checkManager.getSimulationProcessor().isPredictingReportedMove();
        if (validY <= 0
                && targetY > heldRise
                && (sent || !result.getSimulationContext().isOnGround())) {
            result.addFlag(
                    noFallPseudo,
                    () -> NumFormatter.formatNumberStandard(targetY) + " > "
                            + NumFormatter.formatNumberStandard(validY),
                    0.1);
            flaggedNoFall = true;
            result.setUnmovedRise(sent);
        }

        if (flaggedNoFall) {
            result.setDesiredOnGround(desiredOnGround);
        }
    }

    /**
     * Whether a piston shove without a downward move may be the reported move's last. The travel ends at the reported
     * end less the position-only shove, inside the movement threshold LocalPlayer#sendPosition withholds, and
     * Player#tick sets the pose there before the shoves.
     */
    public static boolean pistonShoveMayClearGround(CultPlayer player, PredictionResult result) {
        Vec3 shoved = ExternalMovementUncertainty.shoveAfterTravel(player, result);
        SimpleCollisionBox reported = ExternalMovementUncertainty.reportedBoxAfterTravel(player, result);
        SimpleCollisionBox travelled = reported.copy().offset(-shoved.x, -shoved.y, -shoved.z).expand(-2.0E-4);
        return player.compensatedWorld.pistons.shovesWithoutDownwardMove(
                result.getSimulationContext().getFromActualPose(), travelled, reported);
    }

    /**
     * A travel above the floor it could land on, and above every Y the player requested, that only Entity#collide's
     * step-up explains. Every requested Y is downward, so the step follows a collision that stopped the downward move:
     * Entity#move sets verticalCollisionBelow, then onGround, and Entity#checkFallDamage lands the fall. A client that
     * reports this move airborne skips that landing on the server, which then resets the fall for the upward move.
     */
    private static boolean stepsUpFromDownwardMove(PredictionResult result, SimpleCollisionBox valid) {
        return result.getValidMovements().isCanStep() && valid.maxY < 0.0D;
    }

    /**
     * Entity#move sets onGround only when collision stops a downward move, which leaves the travel on the floor it hit.
     * A travel that ends above the nearest floor the move could reach hit none, however far the move could have gone.
     * The 0.001 is the recovered-fall check's: it holds Entity#move's setPos guard, which keeps the player where it was
     * for a clip within sqrt(1.0E-7), and a position LocalPlayer#sendPosition withheld within 2.0E-4.
     */
    private static boolean endsOnFloor(CollideAxisData.CollideResult downCollide, double travelY, double stuckSpeedY) {
        // The clip and the target are both stored divided by Entity#stuckSpeedMultiplier.
        return downCollide != null
                && downCollide.isLikelyCollide()
                && travelY * stuckSpeedY <= downCollide.inMovementSpace(stuckSpeedY) + 0.001;
    }

    /**
     * Shapes#collide returns 0 for a distance under 1.0E-7 as soon as one shape meets the moved box, whichever side it
     * is on, and Entity#move takes that for a floor. LivingEntity#jumpInLiquid leaves such a fall in lava, where the
     * sink ends at -0.04 and the jump adds 0.04F.
     */
    private static boolean landsOnTinyFall(CultPlayer player, PredictionResult result) {
        Vec3 move = result.getAcceptedClosestToTarget();
        if (!(move.y < 0.0D && move.y > -SimpleCollisionBox.COLLISION_EPSILON) || result.getTarget().y != 0.0D) {
            return false;
        }
        SimulationContext context = result.getSimulationContext();
        boolean onGround = context.getLastOnGround() == DesyncStatus.TRUE;
        return Collisions.collide(player, context.getFromActualPose(), move.x, move.y, move.z, onGround).y == 0.0D;
    }

    private static void handleBedrockResult(
            CultPlayer player, PredictionResult result, BedrockVerticalCollisionVerdict verdict) {
        if (verdict == BedrockVerticalCollisionVerdict.MANUFACTURED_COLLISION) {
            result.addFlag(player.checkManager.getListener(NoFallPseudo.class), () -> "manufactured_collision", 0.1D);
        } else if (verdict == BedrockVerticalCollisionVerdict.MANUFACTURED_NON_COLLISION) {
            result.addFlag(
                    player.checkManager.getListener(NoFallPseudo.class), () -> "manufactured_non_collision", 0.1D);
        }
    }
}
