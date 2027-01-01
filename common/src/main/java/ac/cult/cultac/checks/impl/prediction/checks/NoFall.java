package ac.cult.cultac.checks.impl.prediction.checks;

import ac.cult.cultac.bedrock.prediction.BedrockPredictionResult;
import ac.cult.cultac.bedrock.prediction.BedrockVerticalCollisionVerdict;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.movement.VehiclePredictionRunner;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.ElytraPseudo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VerticalOffset;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMoveCollision;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementEngine;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPassAfterTravel;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaRootGround;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.NumFormatter;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;

public class NoFall implements EngineCheck {
    /** LivingEntity#travelInAir's first fall from rest under Slow Falling, the shortest a vanished floor starts. */
    private static final double SLOWEST_FALL = 0.01D * 0.98F;

    @Override
    public void handleResult(CultPlayer player, PredictionResult result, PredictionResult lastResult) {
        BedrockPredictionResult bedrockResult = result.getProfileResult(BedrockPredictionResult.class);
        if (bedrockResult != null) {
            handleBedrockResult(player, result, bedrockResult.verticalCollisionVerdict());
            return;
        }

        CollideAxisData.CollideResult downCollide = result.getCollideAxisData().getYNeg();
        boolean canCollideDown = downCollide != null && downCollide.isLikelyCollide();

        if (result.getSimulationContext().getVehicle() != null) {
            handleVehicleResult(player, result);
            return;
        }

        boolean flaggedNoFall = false;
        final NoFallPseudo noFallPseudo = player.checkManager.getNoFallPseudo();

        // From 26.3 the block-entity pass after the travel can hold the packet's last Entity#move, which sets onGround.
        JavaPassAfterTravel pass = JavaMovementEngine.passAfterTravel(result);
        boolean passEndsMove = pass != null && pass.result().moved();

        // A forward move's Entity#move set onGround to its own verticalCollisionBelow (1.21.11 Entity.java:739-741),
        // and sendPosition reports it. Before 1.21.2 the packet can close several unsent ticks.
        JavaMoveCollision forward = result.getCollideAxisData() instanceof JavaMoveCollision move
                        && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2)
                ? move
                : null;

        SimpleCollisionBox valid = result.getValidMovements().getCollisionIgnoredMaxStartingVelExtents();
        double stuckSpeedY = result.getSimulationContext().getLastStuckSpeed().y;
        // Every Entity#move sets onGround from its own collision, so the travel lands by its own displacement:
        // the reported movement minus the position-only shove.
        double travelY = result.getTarget().y - result.getPositionOnlyDelta().y / stuckSpeedY;
        boolean desiredOnGround = canCollideDown;

        if (passEndsMove) {
            boolean reported = result.getSimulationContext().isOnGround();
            if (reported != pass.result().state().onGround()) {
                result.addFlag(noFallPseudo, () -> String.valueOf(reported), 0.1);
                flaggedNoFall = true;
            }
        } else if (forward != null) {
            boolean reported = result.getSimulationContext().isOnGround();
            desiredOnGround = forward.verticalCollisionBelow();
            if (reported != desiredOnGround) {
                if (!reported && fallsPastFloor(result, forward)) {
                    result.setDesiredOnGround(true);
                } else {
                    boolean raised = reported || !followsCountedTravel(player, result, forward);
                    result.setEndedOffFloor(!reported && endsOffFloor(result, forward));
                    result.addFlag(noFallPseudo, () -> String.valueOf(reported), 0.1, raised);
                    flaggedNoFall = true;
                }
            } else if (reported
                    && !endsOnFloor(downCollide, travelY, stuckSpeedY)
                    && !canStandAtDestination(player, result)) {
                // The move that collided below ended on the floor it hit. A claim sent from above that floor is not
                // that move's, and Entity#checkFallDamage would clear the server's fall distance for it.
                result.addFlag(noFallPseudo, () -> "true", 0.1);
                flaggedNoFall = true;
                result.setClaimedAboveFloor(true);
                desiredOnGround = false;
            }
        } else if (result.getSimulationContext().isOnGround()
                && !endsOnFloor(downCollide, travelY, stuckSpeedY)
                && !canStandAtDestination(player, result)) {
            result.addFlag(noFallPseudo, () -> "true", 0.1);
            flaggedNoFall = true;
            result.setClaimedAboveFloor(true);
            desiredOnGround = false;
        }

        // The player is off the ground and can collide to the ground
        if (!result.getSimulationContext().isOnGround()
                && !passEndsMove
                && forward == null
                && canCollideDown
                && valid.maxY + 0.001 < travelY // And their valid Y is below their actual movement
                && downCollide.inMovementSpace(stuckSpeedY) + 0.001 >= travelY) { // And they recovered by colliding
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
            result.setDesiredOnGround(passEndsMove ? pass.result().state().onGround() : desiredOnGround);
        }
    }

    /**
     * From 1.21.4 ServerboundMoveVehiclePacket#fromEntity reports the root's Entity#onGround after its tick, and
     * ServerGamePacketListenerImpl#handleMoveVehicle applies it to the root's ground and fall damage.
     */
    private static void handleVehicleResult(CultPlayer player, PredictionResult result) {
        if (!player.packetStateData.vehicleMovementOnGroundPresent) return;
        Boolean moved = JavaRootGround.after(player, result);
        if (moved == null) return;
        boolean reported = player.packetStateData.vehicleMovementReportedOnGround;
        if (reported == moved || VehiclePredictionRunner.groundFollowsBorderGather(player, result, reported)) return;
        JavaPassAfterTravel pass = JavaMovementEngine.passAfterTravel(result);
        boolean raised = reported
                || pass != null && pass.result().moved()
                || !(result.getCollideAxisData() instanceof JavaMoveCollision move)
                || !followsCountedTravel(player, result, move);
        result.addFlag(
                player.checkManager.getListener(NoFallPseudo.class), () -> String.valueOf(reported), 0.1, raised);
        result.setDesiredOnGround(moved);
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
     * Whether the travel is the whole fall {@code move} asked for, past the floor that stopped it. Entity#move makes
     * that travel, and reports it airborne, only where the client holds no such floor: the fall is what no move
     * explains, and the report follows from it. The server still lands it on the floor.
     */
    private static boolean fallsPastFloor(PredictionResult result, JavaMoveCollision move) {
        double travelled = travelledY(result);
        return Math.abs(travelled - move.attempted().y) <= 0.001 && move.collided().y - travelled >= SLOWEST_FALL;
    }

    /**
     * Whether the travel ended off the floor {@code move} hit and a movement check counts it. Entity#move sets onGround
     * from its own collision, so the airborne report belongs to that same wrong travel. The checks before this one in
     * {@link PredCheckRunner} have already judged the movement.
     */
    private static boolean followsCountedTravel(CultPlayer player, PredictionResult result, JavaMoveCollision move) {
        if (!endsOffFloor(result, move)) return false;
        boolean flagged = false;
        for (PredictionResult.Flag flag : result.getFlags()) {
            Check check = flag.getCheck();
            if (!(check instanceof VerticalOffset || check instanceof ElytraPseudo || check instanceof VehicleOffset)) {
                continue;
            }
            if (check.canRecordFlags()) return true;
            flagged = true;
        }
        OffsetHandler offset = player.checkManager.getOffsetHandler();
        return flagged && offset.canRecordFlags() && !offset.accepts(result);
    }

    private static boolean endsOffFloor(PredictionResult result, JavaMoveCollision move) {
        return Math.abs(travelledY(result) - move.collided().y) > 0.001;
    }

    private static double travelledY(PredictionResult result) {
        return result.getTarget().y * result.getSimulationContext().getLastStuckSpeed().y
                - result.getPositionOnlyDelta().y;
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

    /** A block, or an entity at any position the client may hold it, directly under the destination box. */
    private static boolean canStandAtDestination(CultPlayer player, PredictionResult result) {
        SimpleCollisionBox destination = result.getSimulationContext().getToCubeCollision();
        return player.checkManager
                .getSimulationProcessor()
                .getStepCollisionMemo()
                .collidesDirectlyBelow(player, destination);
    }
}
