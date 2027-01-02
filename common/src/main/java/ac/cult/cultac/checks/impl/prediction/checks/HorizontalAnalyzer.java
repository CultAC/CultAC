package ac.cult.cultac.checks.impl.prediction.checks;

import ac.cult.cultac.bedrock.prediction.BedrockPredictionResult;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.ClientHorizontalCollision;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.ItemUseTickResult;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.RecordedInput;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoSneakSlow;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.OmniSprint;
import ac.cult.cultac.checks.impl.prediction.runner.TeleportGroundHold;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ExternalMovementUncertainty;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.MovementTrace;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.NumFormatter;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBoxPool;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.data.StuckEdgeData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.OptifineFastMath;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.FlightToggle;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.SneakEdgeBackoff;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;

public class HorizontalAnalyzer implements EngineCheck {
    public static final double HORIZONTAL_INPUT_UNCERTAINTY = 0.001D;
    private static final double MAX_ANGLE = 7.0D;
    // Key directions are 45 degrees apart.
    private static final double NO_KEY_ANGLE = 45.0D;
    // Read only within one handleResult call on the owning player's thread; never stored.
    private final SimpleCollisionBox crawlBox = new SimpleCollisionBox();
    private final double[] theoreticalInput = new double[2];
    private final ReportedKeyInput.Scratch keyInputScratch = new ReportedKeyInput.Scratch();

    public void handleResult(CultPlayer player, PredictionResult result, PredictionResult lastResult) {
        if (result.getProfileResult(BedrockPredictionResult.class) != null) {
            return;
        }
        PacketEntity vehicle = result.getSimulationContext().getVehicle();
        if (result.getSimulationContext().usesFallFlyingMovement()
                && !result.getSimulationContext().getWorldData().mustBeInLiquid()) {
            return;
        }
        if (vehicle != null) {
            return;
        }

        float playerSpeed = result.getSimulationContext().getMaxSpeed(player);
        // ClientSprintState decides whether the sprint speed is available for this tick's travel branches
        double sprintMultiplier =
                playerSpeed > 0 ? result.getSimulationContext().getMaxSprintInputSpeed(player, result.getInitialStartingVel()) / playerSpeed : 1.3D;

        Vec3 target = result.getTarget();

        // Let's check the speed of the player first as it's the simplest
        Vec3 closestForSpeed = result.getAcceptedClosestToTarget();
        double horizDiffX = target.x - closestForSpeed.x;
        double horizDiffZ = target.z - closestForSpeed.z;

        getBestTheoreticalPlayerInput(
                theoreticalInput,
                horizDiffX,
                horizDiffZ,
                result.getSimulationContext().getXRot(),
                result.getSimulationContext().getVersion()); // player inputs
        double minimumInputX = theoreticalInput[0];
        double minimumInputZ = theoreticalInput[1];

        // Entity#getInputVector scales the input by the speed, so it moves nothing at speed 0
        // Vec3#length of the input, whose y is 0.
        double inputScaledToSpeed = playerSpeed > 0
                ? Math.sqrt(minimumInputX * minimumInputX + 0.0D * 0.0D + minimumInputZ * minimumInputZ) / playerSpeed
                : 0;

        // To account for collisions, we need to figure out which way the player was moving to hit the collision
        // If a player was moving in positive X by 2.0 blocks/tick, and hit a block at 1.0 blocks away, they are fine.
        double absInputX = Math.abs(minimumInputX);
        double absInputZ = Math.abs(minimumInputZ);

        boolean wasOnGround = result.getSimulationContext().getLastOnGround().determineOptimistically();
        final Check speedOrStrafe = wasOnGround ? player.checkManager.getSpeed() : player.checkManager.getStrafe();

        // A player cannot move more than 0.98 "input" in a single direction
        // A player cannot move more than a total of 1 "input" in a single tick
        double speedFlagAmount = getHorizontalInputFlagAmount(
                absInputX,
                absInputZ,
                playerSpeed,
                sprintMultiplier,
                result.getSimulationContext().isInputLimitedToFluidSpeed(player));

        result.inputMiss(speedExcess(absInputX, absInputZ, playerSpeed * sprintMultiplier));
        if (speedFlagAmount > 0.0D) {
            result.addFlag(
                    speedOrStrafe,
                    () -> NumFormatter.formatNumberStandard(minimumInputX) + " "
                            + NumFormatter.formatNumberStandard(minimumInputZ),
                    speedFlagAmount);
        }

        double keysOffset = ReportedKeyInput.offset(player, result, lastResult, keyInputScratch);
        result.inputMiss(keyInputScratch.nearest());
        if (keysOffset > HORIZONTAL_INPUT_UNCERTAINTY) {
            KnownInput keys = player.packetStateData.knownInput;
            result.addFlag(
                    player.checkManager.getListener(InputKeys.class),
                    new RecordedInput(keysOffset, keys),
                    keysOffset);
        }

        // TODO: If we want to, require sent a sneaking packet in the last tick to allow tick skip exempt
        boolean isSlowed = result.getSimulationContext().isLastSneaking()
                && !result.getInitialStartingVel().isTickSkip();
        Vec3 from = result.getSimulationContext().getStart();

        // The logic is that if the player has collisions above this, they will simply go into swimming position
        SimpleCollisionBox oldBox = GetBoundingBox.getBoundingBoxFromPosAndSize(
                        crawlBox, from.x, from.y, from.z, 0.6f, 0.6f)
                .expand(-SimpleCollisionBox.COLLISION_EPSILON);
        if (!player.checkManager.getSimulationProcessor().getStepCollisionMemo().isEmpty(player, oldBox)) {
            isSlowed = false;
        }
        if (player.inVehicle()) isSlowed = false;
        // LocalPlayer#aiStep crouches only a player not flying before its toggle; a flyer still moves slowly crawling.
        Pose pose = result.getSimulationContext().getPose();
        if (FlightToggle.flyingBeforeAiStep(player) && pose != Pose.SWIMMING && pose != Pose.FALL_FLYING) {
            isSlowed = false;
        }
        // Entity#updateSwimming can start above the surface while the feet block still contains water.
        // LocalPlayer#aiStep then skips crouching even if it stops sprinting before travel. A previous
        // swimming or fall-flying pose can still slow the input through Entity#isVisuallyCrawling.
        if (isSlowed
                && pose != Pose.SWIMMING
                && pose != Pose.FALL_FLYING
                && result.getSimulationContext().getWorldData().isSwimming()
                && !result.getSimulationContext().getWorldData().isSwimMayHaveEnded()) {
            isSlowed = false;
        }
        // LocalPlayer#aiStep crouches only where the crouching pose fits blocks and entities such as boats
        // (Player#canPlayerFitWithinBlocksAndEntitiesWhen); a player that does not crouch is slowed only crawling.
        if (isSlowed
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_14)
                && pose != Pose.SWIMMING
                && !player.crouchCertainlyFits(from.x, from.y, from.z)) {
            isSlowed = false;
        }
        // LocalPlayer#aiStep crouches a player in water only when Entity#updateSwimming, which needs the sprint flag,
        // left it not swimming and the crouching pose fits; Entity#isVisuallyCrawling never slows it in water.
        if (isSlowed
                && result.getSimulationContext().getWorldData().getInWater() != DesyncStatus.FALSE
                && (player.sprintState.flagBeforeAiStep()
                        || !player.crouchCertainlyFits(from.x, from.y, from.z))) {
            isSlowed = false;
        }
        // FluidPush grants the on-foot current as a radius around the prediction, which does not keep the residual
        // inside the sneaking input square.
        if (result.getSimulationContext().getWorldData().getInFlowingLiquid() != DesyncStatus.FALSE) isSlowed = false;

        if (isSlowed && !player.isFlying && player.usesModernJavaItemUse()) {
            result.setSneakingInputMultiplier(
                    (float) player.compensatedEntities.getSelf().sneakingSpeed.value());
        }

        if (isSlowed) {
            double maxDirLength = getSneakingMaxInputAxis(
                    playerSpeed,
                    sprintMultiplier,
                    player.compensatedEntities.getSelf().sneakingSpeed.value());
            MovementTrace trace = result.getValidMovements().getClosestTrace();
            SneakEdgeBackoff.Shifted backedOff =
                    trace == null ? null : trace.position().firstInLineage(SneakEdgeBackoff.Shifted.class);
            if (backedOff != null) {
                maxDirLength = Math.min(
                        maxDirLength,
                        getSneakingMaxInputAxis(
                                backedOff.inputSpeed(),
                                1.0D,
                                player.compensatedEntities.getSelf().sneakingSpeed.value()));
            }
            Vec3 clampRemoved = trace == null
                    ? null
                    : ClientHorizontalCollision.climbableClampRemoved(result.getSimulationContext(), trace);
            int climbX = climbClampedSide(clampRemoved, target.x);
            int climbZ = climbClampedSide(clampRemoved, target.z);
            double requiredAxis = Math.min(
                    Math.max(absInputX, absInputZ),
                    minimumClippedInputAxis(
                            climbX != 0 ? horizDiffX - clampRemoved.x : horizDiffX,
                            climbZ != 0 ? horizDiffZ - clampRemoved.z : horizDiffZ,
                            result.getSimulationContext().getXRot(),
                            result.getSimulationContext().getVersion(),
                            result.getCollideAxisData(),
                            target,
                            preCollisionMovement(result),
                            touchedFaces(player, result, Collisions.Axis.X) | faces(climbX),
                            touchedFaces(player, result, Collisions.Axis.Z) | faces(climbZ)));
            Vec3 shovedWhole = shovedPreCollisionMovement(result);
            if (shovedWhole != null) {
                Vec3 input = getBestTheoreticalPlayerInput(
                        target.subtract(shovedWhole),
                        result.getSimulationContext().getXRot(),
                        result.getSimulationContext().getVersion());
                requiredAxis = Math.min(requiredAxis, Math.max(Math.abs(input.x), Math.abs(input.z)));
            }
            speedFlagAmount = requiredAxis - maxDirLength;

            if (speedFlagAmount > 0.001) {
                result.inputMiss(speedFlagAmount);
                result.addFlag(
                        player.checkManager.getListener(NoSneakSlow.class),
                        () -> NumFormatter.formatNumberStandard(minimumInputX) + " "
                                + NumFormatter.formatNumberStandard(minimumInputZ),
                        speedFlagAmount);
            }
        }

        StuckEdgeData lastOnEdge = lastResult == null
                ? null
                : lastResult.getSimulationContext().getWorldData().getSneak();

        // From here on are checks we cannot do if the player doesn't have inputs, is sneaking, or is colliding with a
        // wall
        if (inputScaledToSpeed < 0.01
                || (lastOnEdge != null && lastOnEdge.isOnEdge())
                || (lastResult != null
                        && lastResult
                                .getSimulationContext()
                                .getWorldData()
                                .getClimbing()
                                .determineOptimistically())) return;

        SimpleCollisionBox starts = withClampedInput(
                result,
                result.getValidMovements().getCollisionIgnoredMaxStartingVelExtents(),
                playerSpeed * sprintMultiplier);
        double playerAngle = normalizeAngle(result.getSimulationContext().getXRot());
        ExternalMovementUncertainty.ShoveEnd shoveEnd =
                ExternalMovementUncertainty.afterShove(player, result, lastResult, starts);
        List<Vec3> cutInputs = shoveEnd.atBlock()
                ? ReportedKeyInput.travelInputsFrom(player, result, lastResult, shoveEnd.position())
                : null;
        TeleportGroundHold hold = player.checkManager.getSimulationProcessor().getGroundHold();
        boolean collidesX = result.getCollideAxisData().getX().isLikelyCollide()
                || hold.keptWall(result, Collisions.Axis.X) != 0;
        boolean collidesZ = result.getCollideAxisData().getZ().isLikelyCollide()
                || hold.keptWall(result, Collisions.Axis.Z) != 0;
        if (collidesX || collidesZ) {
            // angleToCutInput judges a cut input only at the blocks the shove's travel ends at.
            if (cutInputs != null
                    && (!collidesX || shoveEnd.blockX() != 0)
                    && (!collidesZ || shoveEnd.blockZ() != 0)) flagCutInput(player, result, cutInputs, shoveEnd, target);
            return;
        }

        if (sprintHasForwardImpulse(result.getSimulationContext())) {
            double sprintOffset = distanceToForwardImpulse(
                    starts,
                    closestForSpeed,
                    target,
                    result.getSimulationContext().getXRot(),
                    result.getSimulationContext().getVersion());
            if (sprintOffset > HORIZONTAL_INPUT_UNCERTAINTY) {
                result.inputMiss(sprintOffset);
                result.addFlag(
                        player.checkManager.getListener(OmniSprint.class),
                        () -> NumFormatter.formatNumberStandard(sprintOffset),
                        sprintOffset);
            }
        }

        final Check angleCheck = player.checkManager.getAngleCheck();
        if (cutInputs != null) {
            flagCutInput(player, result, cutInputs, shoveEnd, target);
        } else if (starts.isHorizEmpty()) {
            double absX = Math.abs(minimumInputX);
            double absZ = Math.abs(minimumInputZ);

            double distToValid = Math.min(Math.min(Math.abs(absX - absZ), absX), absZ);
            if (distToValid > 0.01) { // More lenient than it must be.
                result.addFlag(
                        angleCheck,
                        () -> "1: " + NumFormatter.formatNumberStandard(distToValid),
                        distToValid / 500); // Not that bad to flag
            }
        } else {
            // Angle check - make sure the player isn't moving in (0.8, 0.2) for example
            AngleResult angleResult =
                    getAngleRange(openAtBlocks(shoveEnd, result.getHorizontalInputRadius()), target, playerAngle);
            double distanceToValid =
                    minDistanceToValidMovementAngle(angleResult.getMinAngle(), angleResult.getMaxAngle());

            if (distanceToValid > MAX_ANGLE) { // Highly lenient but sane threshold
                result.addFlag(
                        angleCheck,
                        () -> "2: " + NumFormatter.formatNumberStandard(distanceToValid),
                        distanceToValid / 500); // Not that bad to flag
            }
        }
    }

    private static void flagCutInput(
            CultPlayer player,
            PredictionResult result,
            List<Vec3> inputs,
            ExternalMovementUncertainty.ShoveEnd shoveEnd,
            Vec3 target) {
        double distanceToKeys = angleToCutInput(inputs, shoveEnd, target);
        if (distanceToKeys <= MAX_ANGLE) return;
        result.addFlag(
                player.checkManager.getAngleCheck(),
                () -> "3: " + NumFormatter.formatNumberStandard(distanceToKeys),
                distanceToKeys / 500);
    }

    static boolean sprintHasForwardImpulse(SimulationContext context) {
        if (context.getIsSprinting() != DesyncStatus.TRUE) return false;
        if (!context.getWorldData().isSwimming()) return true;
        return context.getLastOnGround() == DesyncStatus.FALSE && !context.isSneaking() && !context.isLastSneaking();
    }

    static double distanceToForwardImpulse(
            SimpleCollisionBox starts, Vec3 closest, Vec3 target, float yaw, ClientVersion version) {
        if (target.x >= starts.minX && target.x <= starts.maxX && target.z >= starts.minZ && target.z <= starts.maxZ) {
            return 0.0D;
        }
        float radians = yaw * 0.017453292f;
        double vanilla = distanceToForwardImpulse(
                starts, closest, target, VanillaMath.sin(version, radians), VanillaMath.cos(version, radians));
        if (vanilla == 0.0D) return 0.0D;
        return Math.min(
                vanilla,
                distanceToForwardImpulse(
                        starts, closest, target, OptifineFastMath.sin(radians), OptifineFastMath.cos(radians)));
    }

    private static double distanceToForwardImpulse(
            SimpleCollisionBox starts, Vec3 closest, Vec3 target, float sin, float cos) {
        double scale = (double) sin * sin + (double) cos * cos;
        if (scale == 0) return Float.MAX_VALUE;
        double closestX = target.x - closest.x;
        double closestZ = target.z - closest.z;
        double fromClosest = distanceToForwardCone(
                (closestX * cos + closestZ * sin) / scale, (closestZ * cos - closestX * sin) / scale);
        if (fromClosest == 0.0D) return 0.0D;
        double lowX = target.x - starts.maxX;
        double highX = target.x - starts.minX;
        double lowZ = target.z - starts.maxZ;
        double highZ = target.z - starts.minZ;
        double s0 = (lowX * cos + lowZ * sin) / scale;
        double f0 = (lowZ * cos - lowX * sin) / scale;
        double s1 = (highX * cos + lowZ * sin) / scale;
        double f1 = (lowZ * cos - highX * sin) / scale;
        double s2 = (highX * cos + highZ * sin) / scale;
        double f2 = (highZ * cos - highX * sin) / scale;
        double s3 = (lowX * cos + highZ * sin) / scale;
        double f3 = (highZ * cos - lowX * sin) / scale;
        return Math.min(
                fromClosest,
                Math.min(
                        Math.min(segmentToForwardCone(s0, f0, s1, f1), segmentToForwardCone(s1, f1, s2, f2)),
                        Math.min(segmentToForwardCone(s2, f2, s3, f3), segmentToForwardCone(s3, f3, s0, f0))));
    }

    private static double segmentToForwardCone(double as, double af, double bs, double bf) {
        double toA = distanceToForwardCone(as, af);
        if (toA == 0.0D) return 0.0D;
        double toB = distanceToForwardCone(bs, bf);
        if (toB == 0.0D) return 0.0D;
        double ds = bs - as;
        double df = bf - af;
        if (crossesBoundary(as, af, ds, df, 1.0D) || crossesBoundary(as, af, ds, df, -1.0D)) return 0.0D;
        double lengthSqr = ds * ds + df * df;
        double along = lengthSqr == 0.0D ? 0.0D : CultMath.clamp(-(as * ds + af * df) / lengthSqr, 0.0D, 1.0D);
        double toApex = Math.hypot(as + along * ds, af + along * df);
        return Math.min(Math.min(toA, toB), toApex);
    }

    private static boolean crossesBoundary(double as, double af, double ds, double df, double side) {
        double denominator = ds - df * side;
        if (denominator == 0.0D) return false;
        double along = -(as - af * side) / denominator;
        double ray = (af * ds - as * df) / denominator;
        return along >= 0.0D && along <= 1.0D && ray >= 0.0D;
    }

    private static double distanceToForwardCone(double strafe, double forward) {
        if (forward >= Math.abs(strafe)) return 0.0D;
        double best = Math.sqrt(strafe * strafe + forward * forward);
        for (int side = -1; side <= 1; side += 2) {
            double along = (side * strafe + forward) / Math.sqrt(2.0D);
            if (along <= 0.0D) continue;
            double offX = strafe - along * side / Math.sqrt(2.0D);
            double offZ = forward - along / Math.sqrt(2.0D);
            best = Math.min(best, Math.sqrt(offX * offX + offZ * offZ));
        }
        return best;
    }

    /** The flag amount for the horizontal input {@code (absX, 0, absZ)}. */
    static double getHorizontalInputFlagAmount(
            double absX, double absZ, double playerSpeed, double sprintMultiplier, boolean fluidSpeed) {
        double magnitude = Math.sqrt(absX * absX + absZ * absZ);
        // Entity#getInputVector scales the input by the speed, so it moves nothing at speed 0
        if (playerSpeed == 0) {
            return magnitude > ItemUseTickResult.NUMERIC_EPSILON ? magnitude : 0.0D;
        }
        if (magnitude > playerSpeed * (sprintMultiplier + HORIZONTAL_INPUT_UNCERTAINTY)) {
            return magnitude;
        }
        double sprinting = fluidSpeed ? 1.0D : sprintMultiplier;
        double maxSpeedInOneDirection = playerSpeed * sprinting * 0.98D;
        double axisExcess = Math.max(absX - maxSpeedInOneDirection, absZ - maxSpeedInOneDirection);
        return axisExcess > HORIZONTAL_INPUT_UNCERTAINTY ? axisExcess : 0.0D;
    }

    /** How far an input lies past {@code maxSpeed} in length, or past 0.98 of it along one key axis. */
    static double speedExcess(double absX, double absZ, double maxSpeed) {
        return Math.max(Math.hypot(absX, absZ) - maxSpeed, Math.max(absX, absZ) - maxSpeed * 0.98D);
    }

    // LocalPlayer#modifyInput scales the normalized input by 0.98F and sneaking_speed
    static double getSneakingMaxInputAxis(double playerSpeed, double sprintMultiplier, double sneakingSpeed) {
        return playerSpeed * sprintMultiplier * 0.98D * sneakingSpeed;
    }

    public static double minDistanceToValidMovementAngle(double angleMin, double angleMax) {
        double minDistance = Double.MAX_VALUE;
        for (int i = -180; i <= 180; i += 45) {
            double clamped = CultMath.clamp(i, angleMin, angleMax);
            double distance = Math.abs(clamped - i);
            if (distance < minDistance) minDistance = distance;
        }
        return minDistance;
    }

    /** The shoved starts, open by {@code input} against each block the travel ends at. */
    private static SimpleCollisionBox openAtBlocks(ExternalMovementUncertainty.ShoveEnd end, double input) {
        if (!end.atBlock()) return end.starts();
        SimpleCollisionBox open = end.starts().copy();
        if (end.blockX() > 0) open.minX -= input;
        if (end.blockX() == -1 || end.blockX() == 2) open.maxX += input;
        if (end.blockZ() > 0) open.minZ -= input;
        if (end.blockZ() == -1 || end.blockZ() == 2) open.maxZ += input;
        return open;
    }

    /**
     * The least angle in degrees any of {@code inputs} must turn by to end at {@code target}, at most {@link
     * #NO_KEY_ANGLE}. Entity#collide cuts only the part of an input toward the block, so its part along the block is
     * the one the client moved.
     */
    static double angleToCutInput(List<Vec3> inputs, ExternalMovementUncertainty.ShoveEnd end, Vec3 target) {
        SimpleCollisionBox starts = end.starts();
        boolean x = end.blockX() != 0;
        int block = x ? end.blockX() : end.blockZ();
        double sign = block == -1 ? -1.0D : 1.0D;
        double toward = x
                ? block == -1 ? starts.minX - target.x : target.x - starts.maxX
                : block == -1 ? starts.minZ - target.z : target.z - starts.maxZ;
        if (block == 2) toward = Double.NEGATIVE_INFINITY;
        double low = x ? target.z - starts.maxZ : target.x - starts.maxX;
        double high = x ? target.z - starts.minZ : target.x - starts.minX;
        int beside = x ? end.blockZ() : 0;
        if (beside == -1 || beside == 2) low = Double.NEGATIVE_INFINITY;
        if (beside > 0) high = Double.POSITIVE_INFINITY;

        double best = NO_KEY_ANGLE;
        for (Vec3 input : inputs) {
            double length = Math.sqrt(input.x * input.x + input.z * input.z);
            if (low > length + HORIZONTAL_INPUT_UNCERTAINTY || high < -length - HORIZONTAL_INPUT_UNCERTAINTY) continue;
            if (length == 0.0D) {
                if (toward <= HORIZONTAL_INPUT_UNCERTAINTY) return 0.0D;
                continue;
            }
            // 0 is straight at the block, 90 along it and 180 straight away from it.
            double from = Math.toDegrees(Math.atan2(x ? input.z : input.x, sign * (x ? input.x : input.z)));
            double lowest = Math.toDegrees(Math.asin(CultMath.clamp(low / length, -1.0D, 1.0D)));
            double highest = Math.toDegrees(Math.asin(CultMath.clamp(high / length, -1.0D, 1.0D)));
            for (int away = 0; away < 2; away++) {
                double angle = away == 0 ? from : from < 0 ? -180.0D - from : 180.0D - from;
                double nearest = CultMath.clamp(angle, lowest, highest);
                double reach = length * Math.cos(Math.toRadians(nearest));
                if ((away == 0 ? reach : -reach) + HORIZONTAL_INPUT_UNCERTAINTY < toward) continue;
                best = Math.min(best, Math.abs(angle - nearest));
            }
        }
        return best;
    }

    private double normalizeAngle(double angle) {
        angle = angle % 360;
        if (angle < 0) angle += 360;
        return angle;
    }

    private AngleResult getAngleRange(SimpleCollisionBox startingPoint, Vec3 target, double playerAngle) {
        double minAngle = Double.MAX_VALUE;
        double maxAngle = -Double.MAX_VALUE;

        double x = startingPoint.minX;
        while (true) {
            double z = startingPoint.minZ;
            while (true) {
                double angle = Math.atan2(target.z - z, target.x - x);
                angle = radiansToDegrees(angle);
                angle = normalizeAngle(angle);

                double diffToPlayerAngle = angleDistance(angle, playerAngle);
                minAngle = Math.min(minAngle, diffToPlayerAngle);
                maxAngle = Math.max(maxAngle, diffToPlayerAngle);

                if (z == startingPoint.maxZ) break;
                z = startingPoint.maxZ;
            }
            if (x == startingPoint.maxX) break;
            x = startingPoint.maxX;
        }

        return new AngleResult(minAngle, maxAngle);
    }

    public static double angleDistance(double angle1, double angle2) {
        double distance = angle1 - angle2;
        if (distance < -180) {
            distance += 360;
        } else if (distance > 180) {
            distance -= 360;
        }
        return distance;
    }

    @AllArgsConstructor
    @Data
    private static class AngleResult {
        double minAngle;
        double maxAngle;
    }

    public static double radiansToDegrees(double radians) {
        double degrees = radians * 180 / Math.PI;
        degrees -= 90; // Minecraft's rotation doesn't match how math works
        if (degrees < 0) degrees += 360;
        return degrees;
    }

    // Entity#collide clips the velocity plus the input at a wall. On an axis whose pre-collision movement reaches
    // past the probed wall, the input is the residual from that movement, not from the clip; on an axis the move ends
    // flush against a wall, any further input towards it is clipped too, so the input there is a one-sided range. A
    // move Entity#collide leaves whole is the pre-collision movement plus the input, whatever the selected movement
    // clipped. Return the smallest largest input axis over those inputs, or MAX_VALUE when no axis reaches a wall
    // and the selected movement clipped nothing.
    static double minimumClippedInputAxis(
            double residualX,
            double residualZ,
            float yaw,
            ClientVersion version,
            CollideAxisData collide,
            Vec3 target,
            Vec3 preCollisionMovement) {
        return minimumClippedInputAxis(residualX, residualZ, yaw, version, collide, target, preCollisionMovement, 0, 0);
    }

    /** {@code touchedX} and {@code touchedZ} are {@link #touchedFaces} on axes the probe gives no side. */
    static double minimumClippedInputAxis(
            double residualX,
            double residualZ,
            float yaw,
            ClientVersion version,
            CollideAxisData collide,
            Vec3 target,
            Vec3 preCollisionMovement,
            int touchedX,
            int touchedZ) {
        return minimumClippedInput(
                residualX,
                residualZ,
                yaw,
                version,
                collide,
                target,
                preCollisionMovement,
                touchedX,
                touchedZ,
                MAX_INPUT_AXIS);
    }

    /**
     * The faces on {@code axis}, bit {@link #POSITIVE_FACE} and bit {@link #NEGATIVE_FACE}, that the box of the
     * accepted move ends against and that the move on that axis goes toward, when the probe likely collides on that
     * axis without a side, or at a face the move passes. Entity#collide clips any further move into such a face to
     * nothing, and clips a move toward a face to no less than -1.0E-7 (VoxelShape#collideX, VoxelShape.java:265-266).
     * It clips x and z in the box it has moved on y, so a rise takes the move over a face the probe meets at the
     * start's height, to a wall that the later of the two axes may leave before the move ends.
     */
    static int touchedFaces(CultPlayer player, PredictionResult result, Collisions.Axis axis) {
        CollideAxisData collide = result.getCollideAxisData();
        CollideAxisData.CollideResult axisCollide =
                collide == null ? null : axis == Collisions.Axis.X ? collide.getX() : collide.getZ();
        if (axisCollide == null || !axisCollide.isLikelyCollide()) {
            return player == null
                    ? 0
                    : faces(player.checkManager.getSimulationProcessor().getGroundHold().keptWall(result, axis));
        }
        if (axisCollide.getSide() == 0) return flushFaces(player, result, axis) | flushFacesAtEnd(player, result, axis);
        double moved = axis == Collisions.Axis.X ? result.getTarget().x : result.getTarget().z;
        double past = axisCollide.getSide() * (moved - axisCollide.getResult());
        if (!(past > SimpleCollisionBox.COLLISION_EPSILON)) return 0;
        int clipped = endsPast(axisCollide, result, axis) ? faces(axisCollide.getSide()) : 0;
        return clipped | flushFaces(player, result, axis);
    }

    /** Whether the target passes the probed face and ends with the accepted move, which Entity#collide clipped. */
    private static boolean endsPast(
            CollideAxisData.CollideResult collide, PredictionResult result, Collisions.Axis axis) {
        Vec3 end = result.getAcceptedClosestToTarget();
        Vec3 whole = preCollisionMovement(result);
        if (end == null || whole == null) return false;
        Vec3 target = result.getTarget();
        double moved = axis == Collisions.Axis.X ? target.x : target.z;
        double accepted = axis == Collisions.Axis.X ? end.x : end.z;
        double wanted = axis == Collisions.Axis.X ? whole.x : whole.z;
        return reachesPast(collide, moved)
                && Math.abs(moved - accepted) <= SimpleCollisionBox.COLLISION_EPSILON
                && collide.getSide() * (wanted - accepted) > SimpleCollisionBox.COLLISION_EPSILON;
    }

    /**
     * The faces on {@code axis}, bit {@link #POSITIVE_FACE} and bit {@link #NEGATIVE_FACE}, that the box of the
     * accepted move ends against and that the move on that axis goes toward or stops at.
     */
    static int flushFaces(CultPlayer player, PredictionResult result, Collisions.Axis axis) {
        MovementTrace trace = result.getValidMovements() == null
                ? null
                : result.getValidMovements().getClosestTrace();
        if (player == null || result.getSimulationContext() == null || trace == null) return 0;
        return flushFaces(
                player,
                result.getSimulationContext().getFromActualPose().copy().offset(trace.position()),
                axis == Collisions.Axis.X ? trace.position().x : trace.position().z,
                axis);
    }

    /**
     * {@link #flushFaces(CultPlayer, PredictionResult, Collisions.Axis)} where the reported travel ends: the accepted
     * move lacks the key input that took the travel to a face the probe could not place.
     */
    private static int flushFacesAtEnd(CultPlayer player, PredictionResult result, Collisions.Axis axis) {
        MovementTrace trace = result.getValidMovements() == null
                ? null
                : result.getValidMovements().getClosestTrace();
        if (player == null || result.getSimulationContext() == null || trace == null) return 0;
        Vec3 end = result.getSimulationContext().getPacketMovement();
        Vec3 shove = trace.collisionBaseOffset();
        Vec3 travel = end.subtract(shove);
        if (player.compensatedWorld.pistons.reportsAfterBlockEntities()) end = travel;
        return flushFaces(
                player,
                result.getSimulationContext().getFromActualPose().copy().offset(end),
                axis == Collisions.Axis.X ? travel.x : travel.z,
                axis);
    }

    private static int flushFaces(CultPlayer player, SimpleCollisionBox box, double moved, Collisions.Axis axis) {
        double probe = SimpleCollisionBox.COLLISION_EPSILON;
        CollisionBoxPool pool = CollisionBoxPool.current();
        int mark = pool.mark();
        int boxMark = pool.markBoxes();
        try {
            List<SimpleCollisionBox> colliders = player.entityCollisionBoxes();
            SimpleCollisionBox query = axis == Collisions.Axis.X
                    ? pool.copyOf(box).expand(2 * probe, 0.0D, 0.0D)
                    : pool.copyOf(box).expand(0.0D, 0.0D, 2 * probe);
            Collisions.getCollisionBoxes(player, query, colliders, false, box.minY, pool);
            int faces = 0;
            if (moved >= -probe
                    && Collisions.collideAxis(probe, box, colliders, axis, SimpleCollisionBox.AxisEpsilon.JAVA)
                            != probe) {
                faces |= POSITIVE_FACE;
            }
            if (moved <= probe
                    && Collisions.collideAxis(-probe, box, colliders, axis, SimpleCollisionBox.AxisEpsilon.JAVA)
                            != -probe) {
                faces |= NEGATIVE_FACE;
            }
            return faces;
        } finally {
            pool.release(mark);
            pool.releaseBoxes(boxMark);
        }
    }

    /**
     * {@code starts} with the part of the input that LivingEntity#handleOnClimbable's clamp hides, which it takes off the
     * sum of the starting velocity and the input.
     */
    private static SimpleCollisionBox withClampedInput(
            PredictionResult result, SimpleCollisionBox starts, double inputSpeed) {
        MovementTrace trace = result.getValidMovements().getClosestTrace();
        Vec3 removed = trace == null
                ? null
                : ClientHorizontalCollision.climbableClampRemoved(result.getSimulationContext(), trace);
        int x = climbClampedSide(removed, result.getTarget().x);
        int z = climbClampedSide(removed, result.getTarget().z);
        if (x == 0 && z == 0) return starts;
        SimpleCollisionBox widened = starts.copy();
        double awayX = x == 0 ? 0.0D : Math.min(Math.abs(removed.x), inputSpeed);
        double awayZ = z == 0 ? 0.0D : Math.min(Math.abs(removed.z), inputSpeed);
        widened.minX -= x > 0 ? inputSpeed : awayX;
        widened.maxX += x < 0 ? inputSpeed : awayX;
        widened.minZ -= z > 0 ? inputSpeed : awayZ;
        widened.maxZ += z < 0 ? inputSpeed : awayZ;
        return widened;
    }

    /**
     * The side of an axis whose move ends at LivingEntity#handleOnClimbable's 0.15F bound, which clamps the delta after
     * LivingEntity#travel adds the input: any further input toward that side is clamped away, so the input there is a
     * one-sided range from the movement with only the clamp's own step undone. 0 without a clamp or off the bound.
     */
    private static int climbClampedSide(Vec3 clampRemoved, double movement) {
        if (clampRemoved == null
                || Math.abs(Math.abs(movement) - (double) 0.15F) > SimpleCollisionBox.COLLISION_EPSILON) return 0;
        return movement > 0 ? 1 : -1;
    }

    /** A convex cost of an input-space vector. */
    interface InputCost {
        double at(double x, double z);

        /** The smallest cost of {@code (x + t * dx, z + t * dz)} over {@code t >= 0}. */
        double minimumAlong(double x, double z, double dx, double dz);
    }

    private static final InputCost MAX_INPUT_AXIS = new InputCost() {
        @Override
        public double at(double x, double z) {
            return Math.max(Math.abs(x), Math.abs(z));
        }

        @Override
        public double minimumAlong(double x, double z, double dx, double dz) {
            return minimumMaxAxisAlong(x, z, dx, dz);
        }
    };

    private static double minimumClippedInput(
            double residualX,
            double residualZ,
            float yaw,
            ClientVersion version,
            CollideAxisData collide,
            Vec3 target,
            Vec3 preCollisionMovement,
            int touchedX,
            int touchedZ,
            InputCost cost) {
        InputClip clip = InputClip.of(
                residualX, residualZ, yaw, version, collide, target, preCollisionMovement, touchedX, touchedZ);
        return clip == null ? Double.MAX_VALUE : clip.minimum(cost);
    }

    /**
     * The inputs Entity#collide leaves possible for one accepted move: its residual, the whole move when the selected
     * movement was clipped, and the one-sided ranges towards the walls the move ends flush against. It holds no world
     * or result state, so it can be evaluated after the tick.
     */
    public static final class InputClip {
        private final double residualX;
        private final double residualZ;
        private final double wholeX;
        private final double wholeZ;
        private final boolean clipped;
        private final int facesX;
        private final int facesZ;
        private final float yaw;
        private final ClientVersion version;

        private InputClip(
                double residualX,
                double residualZ,
                double wholeX,
                double wholeZ,
                boolean clipped,
                int facesX,
                int facesZ,
                float yaw,
                ClientVersion version) {
            this.residualX = residualX;
            this.residualZ = residualZ;
            this.wholeX = wholeX;
            this.wholeZ = wholeZ;
            this.clipped = clipped;
            this.facesX = facesX;
            this.facesZ = facesZ;
            this.yaw = yaw;
            this.version = version;
        }

        /**
         * The clip of the result's accepted move for input moving from {@code baseX}, {@code baseZ}, with the shift
         * that point carries over the accepted movement before Entity#collide, or null when no wall clips its input.
         */
        static InputClip of(PredictionResult result, double baseX, double baseZ, double shiftX, double shiftZ) {
            if (result.getCollideAxisData() == null) return null;
            Vec3 target = result.getTarget();
            Vec3 preCollision = preCollisionMovement(result);
            return of(
                    target.x - baseX,
                    target.z - baseZ,
                    result.getSimulationContext().getXRot(),
                    result.getSimulationContext().getVersion(),
                    result.getCollideAxisData(),
                    target,
                    preCollision == null ? null : preCollision.add(shiftX, 0, shiftZ),
                    touchedFaces(result.getPlayer(), result, Collisions.Axis.X),
                    touchedFaces(result.getPlayer(), result, Collisions.Axis.Z));
        }

        private static InputClip of(
                double residualX,
                double residualZ,
                float yaw,
                ClientVersion version,
                CollideAxisData collide,
                Vec3 target,
                Vec3 preCollisionMovement,
                int touchedX,
                int touchedZ) {
            int facesX = faces(flushSide(collide.getX(), target.x)) | touchedX;
            int facesZ = faces(flushSide(collide.getZ(), target.z)) | touchedZ;
            boolean pastX = preCollisionMovement != null && reachesPast(collide.getX(), preCollisionMovement.x);
            boolean pastZ = preCollisionMovement != null && reachesPast(collide.getZ(), preCollisionMovement.z);
            double wholeX = preCollisionMovement == null ? residualX : target.x - preCollisionMovement.x;
            double wholeZ = preCollisionMovement == null ? residualZ : target.z - preCollisionMovement.z;
            boolean clipped = wholeX != residualX || wholeZ != residualZ;
            if (facesX == 0 && facesZ == 0 && !pastX && !pastZ && !clipped) return null;
            if (pastX) residualX = target.x - preCollisionMovement.x;
            if (pastZ) residualZ = target.z - preCollisionMovement.z;
            return new InputClip(residualX, residualZ, wholeX, wholeZ, clipped, facesX, facesZ, yaw, version);
        }

        /** The smallest {@code cost} over the inputs the clip leaves possible. */
        double minimum(InputCost cost) {
            double best = Double.MAX_VALUE;
            float radians = yaw * 0.017453292f;
            float[][] tables = {
                {VanillaMath.sin(version, radians), VanillaMath.cos(version, radians)},
                {OptifineFastMath.sin(radians), OptifineFastMath.cos(radians)}
            };
            for (float[] table : tables) {
                float sin = table[0], cos = table[1];
                double scale = (double) sin * sin + (double) cos * cos;
                if (scale == 0) continue;
                double x = (residualX * cos + residualZ * sin) / scale;
                double z = (residualZ * cos - residualX * sin) / scale;
                best = Math.min(best, cost.at(x, z));
                if (clipped) {
                    best = Math.min(
                            best,
                            cost.at((wholeX * cos + wholeZ * sin) / scale, (wholeZ * cos - wholeX * sin) / scale));
                }
                // A world X/Z unit rotates to these input-space directions
                for (int side = -1; side <= 1; side += 2) {
                    int face = faces(side);
                    if ((facesX & face) != 0)
                        best = Math.min(best, cost.minimumAlong(x, z, side * cos, -side * sin));
                    if ((facesZ & face) != 0)
                        best = Math.min(best, cost.minimumAlong(x, z, side * sin, side * cos));
                }
            }
            return best;
        }
    }

    static final int POSITIVE_FACE = 1;
    static final int NEGATIVE_FACE = 2;

    private static int faces(int side) {
        return side > 0 ? POSITIVE_FACE : side < 0 ? NEGATIVE_FACE : 0;
    }

    /** Whether {@code movement} reaches past the probed wall, where Entity#collide would clip it. */
    private static boolean reachesPast(CollideAxisData.CollideResult collide, double movement) {
        return collide != null
                && collide.isLikelyCollide()
                && collide.getSide() * (movement - collide.getResult()) > 0.0D;
    }

    /**
     * The movement the collision clipped, without the stuck speed like the target and the probe, or null when a piston
     * or shulker shove moved the player separately.
     */
    static Vec3 preCollisionMovement(PredictionResult result) {
        MovementTrace trace = result.getValidMovements() == null
                ? null
                : result.getValidMovements().getClosestTrace();
        return trace == null || trace.collisionBaseOffset().lengthSqr() > 1.0E-14
                ? null
                : withoutStuckSpeed(result, trace);
    }

    /** {@link #preCollisionMovement} of a move a piston or shulker shoved, with the shove; null without one. */
    private static Vec3 shovedPreCollisionMovement(PredictionResult result) {
        MovementTrace trace = result.getValidMovements() == null
                ? null
                : result.getValidMovements().getClosestTrace();
        if (trace == null || trace.collisionBaseOffset().lengthSqr() <= 1.0E-14) return null;
        Vec3 movement = withoutStuckSpeed(result, trace);
        return movement == null ? null : movement.add(trace.collisionBaseOffset());
    }

    private static Vec3 withoutStuckSpeed(PredictionResult result, MovementTrace trace) {
        if (trace.preCollisionMovement() == null) return null;
        Vec3 stuck = trace.position().collisionStuckSpeedMultiplier(result.getSimulationContext());
        if (stuck == null || stuck.x == 1.0D && stuck.y == 1.0D && stuck.z == 1.0D) {
            return trace.preCollisionMovement();
        }
        return trace.preCollisionMovement().multiply(1 / stuck.x, 1 / stuck.y, 1 / stuck.z);
    }

    private static int flushSide(CollideAxisData.CollideResult collide, double movement) {
        if (collide == null || !collide.isLikelyCollide()) return 0;
        if (Math.abs(movement - collide.getResult()) > SimpleCollisionBox.COLLISION_EPSILON) return 0;
        return collide.getSide();
    }

    // max(|x + t * dx|, |z + t * dz|) over t >= 0 is piecewise linear and convex, so its minimum is at t = 0 or at a
    // point where either term is zero or both are equal in magnitude.
    private static double minimumMaxAxisAlong(double x, double z, double dx, double dz) {
        double[] candidates = {0, -x / dx, -z / dz, (z - x) / (dx - dz), -(x + z) / (dx + dz)};
        double best = Double.MAX_VALUE;
        for (double t : candidates) {
            if (!(t >= 0) || Double.isInfinite(t)) continue;
            best = Math.min(best, Math.max(Math.abs(x + t * dx), Math.abs(z + t * dz)));
        }
        return best;
    }

    public static Vec3 getBestTheoreticalPlayerInput(Vec3 wantedMovement, float f2, ClientVersion version) {
        return getBestTheoreticalPlayerInput(wantedMovement.x, wantedMovement.z, f2, version);
    }

    public static Vec3 getBestTheoreticalPlayerInput(double wantedX, double wantedZ, float f2, ClientVersion version) {
        float radians = f2 * 0.017453292f;
        float correctSin = VanillaMath.sin(version, radians);
        float correctCos = VanillaMath.cos(version, radians);
        float shitSin = OptifineFastMath.sin(radians);
        float shitCos = OptifineFastMath.cos(radians);
        double correctScale = rotationScale(correctSin, correctCos);
        double shitScale = rotationScale(shitSin, shitCos);

        if (correctScale == 0 || shitScale == 0) {
            if (correctScale != 0) return invertInputRotation(wantedX, wantedZ, correctSin, correctCos, correctScale);
            if (shitScale != 0) return invertInputRotation(wantedX, wantedZ, shitSin, shitCos, shitScale);
            return unreachableInput(wantedX, wantedZ);
        }

        double correctX = inputX(wantedX, wantedZ, correctSin, correctCos, correctScale);
        double correctZ = inputZ(wantedX, wantedZ, correctSin, correctCos, correctScale);
        double shitX = inputX(wantedX, wantedZ, shitSin, shitCos, shitScale);
        double shitZ = inputZ(wantedX, wantedZ, shitSin, shitCos, shitScale);

        // Only a table saturated by a huge yaw shrinks its rotation, so the other table needs less input
        double correctLength = correctX * correctX + correctZ * correctZ;
        double shitLength = shitX * shitX + shitZ * shitZ;
        boolean correct;
        if (Math.abs(correctLength - shitLength) > 1.0E-3 * Math.max(correctLength, shitLength)) {
            correct = correctLength < shitLength;
        } else {
            correct = distanceToValidInput(correctX, correctZ) < distanceToValidInput(shitX, shitZ);
        }
        return correct ? new Vec3(correctX, 0, correctZ) : new Vec3(shitX, 0, shitZ);
    }

    /**
     * {@link #getBestTheoreticalPlayerInput(double, double, float, ClientVersion)}'s x and z written into {@code out[0]}
     * and {@code out[1]}.
     */
    static void getBestTheoreticalPlayerInput(
            double[] out, double wantedX, double wantedZ, float f2, ClientVersion version) {
        float radians = f2 * 0.017453292f;
        float correctSin = VanillaMath.sin(version, radians);
        float correctCos = VanillaMath.cos(version, radians);
        float shitSin = OptifineFastMath.sin(radians);
        float shitCos = OptifineFastMath.cos(radians);
        double correctScale = rotationScale(correctSin, correctCos);
        double shitScale = rotationScale(shitSin, shitCos);

        if (correctScale == 0 || shitScale == 0) {
            if (correctScale != 0) {
                invertInputRotation(out, wantedX, wantedZ, correctSin, correctCos, correctScale);
            } else if (shitScale != 0) {
                invertInputRotation(out, wantedX, wantedZ, shitSin, shitCos, shitScale);
            } else {
                unreachableInput(out, wantedX, wantedZ);
            }
            return;
        }

        double correctX = inputX(wantedX, wantedZ, correctSin, correctCos, correctScale);
        double correctZ = inputZ(wantedX, wantedZ, correctSin, correctCos, correctScale);
        double shitX = inputX(wantedX, wantedZ, shitSin, shitCos, shitScale);
        double shitZ = inputZ(wantedX, wantedZ, shitSin, shitCos, shitScale);

        double correctLength = correctX * correctX + correctZ * correctZ;
        double shitLength = shitX * shitX + shitZ * shitZ;
        boolean correct;
        if (Math.abs(correctLength - shitLength) > 1.0E-3 * Math.max(correctLength, shitLength)) {
            correct = correctLength < shitLength;
        } else {
            correct = distanceToValidInput(correctX, correctZ) < distanceToValidInput(shitX, shitZ);
        }
        out[0] = correct ? correctX : shitX;
        out[1] = correct ? correctZ : shitZ;
    }

    // Entity#getInputVector rotates input by [[cos, -sin], [sin, cos]], a rotation scaled by sin^2 + cos^2.
    // The trig tables only keep that scale at 1 for sane yaws; huge yaws saturate the table index and shrink it
    // towards 0, so dividing it back out is required for the leftover movement to map to the input that caused it.
    // A scale of 0 means no input moves the player at this yaw.
    private static double rotationScale(float sin, float cos) {
        return (double) sin * sin + (double) cos * cos;
    }

    private static Vec3 invertInputRotation(double movementX, double movementZ, float sin, float cos, double scale) {
        return new Vec3(
                inputX(movementX, movementZ, sin, cos, scale), 0, inputZ(movementX, movementZ, sin, cos, scale));
    }

    private static void invertInputRotation(
            double[] out, double movementX, double movementZ, float sin, float cos, double scale) {
        out[0] = inputX(movementX, movementZ, sin, cos, scale);
        out[1] = inputZ(movementX, movementZ, sin, cos, scale);
    }

    private static double inputX(double movementX, double movementZ, float sin, float cos, double scale) {
        return (movementX * cos + movementZ * sin) / scale;
    }

    private static double inputZ(double movementX, double movementZ, float sin, float cos, double scale) {
        return (movementZ * cos - movementX * sin) / scale;
    }

    private static Vec3 unreachableInput(double movementX, double movementZ) {
        double length = Math.sqrt(movementX * movementX + movementZ * movementZ);
        if (length == 0) return Vec3.ZERO;
        // Finite so the flag severity stays usable by setbacks
        return new Vec3(movementX / length * Float.MAX_VALUE, 0, movementZ / length * Float.MAX_VALUE);
    }

    private static void unreachableInput(double[] out, double movementX, double movementZ) {
        double length = Math.sqrt(movementX * movementX + movementZ * movementZ);
        out[0] = length == 0 ? Vec3.ZERO.x : movementX / length * Float.MAX_VALUE;
        out[1] = length == 0 ? Vec3.ZERO.z : movementZ / length * Float.MAX_VALUE;
    }

    private static double distanceToValidInput(double inputX, double inputZ) {
        double absX = Math.abs(inputX);
        double absZ = Math.abs(inputZ);
        return Math.min(Math.min(Math.abs(absX - absZ), absX), absZ);
    }
}
