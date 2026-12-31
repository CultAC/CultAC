package ac.cult.cultac.checks.impl.movement;

import ac.cult.blocksim.data.ItemDefinition;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.CultProcessor;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaRootGround;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.BoatTransform;
import ac.cult.cultac.checks.impl.vehicle.VehicleC;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.checks.type.VehicleListener;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.utils.anticheat.update.VehiclePositionUpdate;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.SprintingState;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.data.packetentity.PacketEntityStrider;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementEngine;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import java.util.List;
import java.util.Set;

public class VehiclePredictionRunner extends CultProcessor implements VehicleListener, ClientTickEndListener {
    // The collision result that replaced this packet's disproven onGround claim.
    private Boolean correctedOnGround;
    private float correctedYaw = Float.NaN;
    // The vehicle tick whose Entity#move left a known vertical deltaMovement, its vehicle and its client tick.
    private PredictionResult zeroVerticalCarry;
    private PacketEntity zeroVerticalCarryVehicle;
    private int zeroVerticalCarryTick;
    private Carry zeroVerticalCarryKind = Carry.NONE;
    // The vehicle whose Lithium vertical deltaMovement may exceed vanilla's.
    private PacketEntity lithiumVerticalAboveVanilla;
    // A vehicle velocity the client applies by this transaction's answer.
    private int vehicleVelocitySettledTransaction;

    /** The vehicle's position or deltaMovement changed outside Entity#move. */
    public void dropZeroVerticalCarry() {
        zeroVerticalCarry = null;
    }

    /** ClientPacketListener#handleSetEntityMotion replaces the vehicle's deltaMovement before the next ping's answer. */
    public void onVehicleVelocity() {
        int settled = player.lastTransactionSent.get() + 1;
        player.latencyUtils.addRealTimeTaskNow(() -> {
            zeroVerticalCarry = null;
            vehicleVelocitySettledTransaction = settled;
        });
    }

    /** The onGround a disproven claim of the last processed packet is replaced with, once; null if none. */
    public Boolean takeCorrectedOnGround() {
        Boolean corrected = correctedOnGround;
        correctedOnGround = null;
        return corrected;
    }

    /** The yaw the boat's tick gave it for the last processed packet when that packet claimed another, once. */
    public float takeCorrectedYaw() {
        float corrected = correctedYaw;
        correctedYaw = Float.NaN;
        return corrected;
    }

    public VehiclePredictionRunner(CultPlayer playerData) {
        super(playerData);
    }

    @Override
    public void onPlayerTickEnd(final PacketReceiveEvent event) {
        // LocalPlayer#sendChanges ends a controlling rider's tick with its sprint flag equal to the last command sent.
        // LocalPlayer#aiStep ends a passenger's tick with the flag cleared unless the input it sent holds forward
        // impulse (LocalPlayer#canStartSprinting, LocalPlayer#shouldStopRunSprinting).
        boolean riderSprinting = player.isClientSprinting();
        if (player.compensatedEntities.getSelf().inVehicle()
                && player.packetStateData.clientMovementInputKnown
                && !player.isBedrockMovement()) {
            riderSprinting &= player.boatData.nextVehicleKeys.forwardImpulse() > 0;
        }
        player.vehicleData.camelSprintingState = riderSprinting ? SprintingState.STARTED : SprintingState.STOPPED;
        PacketEntity root = player.compensatedEntities.vehicles.getVelocityMovementVehicle();
        if (root instanceof PacketEntityNautilus nautilus) {
            // End-of-tick interpolation runs every other nautilus's AbstractNautilus#tick but skips the locally
            // ticked root, so run that root's tail here, before the rider's release.
            if (player.compensatedEntities.vehicles.isLocallyTickedVelocityRoot(nautilus)) {
                nautilus.tickDashCooldown();
            }
            nautilus.tickPendingJump();
        }
        // ClientLevel#tickEntities runs Camel#tick for every camel, ridden or not.
        List<PacketEntityCamel> camels = player.compensatedEntities.camels();
        for (int i = 0, size = camels.size(); i < size; i++) {
            camels.get(i).tickDashCooldown();
        }
        PacketEntityHorse horse = player.compensatedEntities.vehicles.getClientVisibleHorseRoot();
        if (horse != null) {
            // MCP-Reborn AbstractHorse#tick ends with the standCounter/allowStandSliding tail after travel.
            // End-of-tick interpolation skips the locally ticked root, so run that tail here, before the
            // passenger's staged release.
            boolean locallyTicked = player.compensatedEntities.vehicles.isLocallyTickedVelocityRoot(horse);
            if (locallyTicked) {
                horse.tickStandTail();
            }
            // LocalPlayer#jumpableVehicle releases a camel rider's jump only while Camel#canJump holds after the
            // camel's tick, and Camel#canJump is false while the camel refuses to move. Camel#onPlayerJump then reads
            // the ground the camel's move and the cooldown the tickDashCooldown above left.
            if (horse instanceof PacketEntityCamel camel
                    && (camel.refuseToMove(player.compensatedWorld.endedTickGameTime()) || !camel.takesRidingJump())) {
                camel.dropRidingJump();
            }
            // MCP-Reborn ClientLevel#tickPassenger runs LocalPlayer#rideTick
            // after the root horse tick. LocalPlayer#aiStep therefore arms
            // playerJumpPendingScale for the next client horse tick, and
            // Minecraft#tick sends ClientTickEnd only after that passenger tick
            // has finished. Promote the staged release at the client-tick
            // boundary, but keep an older pending jump alive if no new release
            // happened this tick.
            if (horse.groundElsewhere) horse.nextHorseJump = 0.0D;
            if (horse.nextHorseJump > 0.0D) {
                final double stagedJump = horse.nextHorseJump;
                horse.horseJump = stagedJump;
                horse.nextHorseJump = 0.0D;
            }
            if (horse.nextAllowStandSliding) {
                horse.allowStandSliding = true;
                horse.nextAllowStandSliding = false;
            }
            // The same onPlayerJump calls standIfPossible(), which only stands a horse the client ticks itself.
            horse.promoteClientRidingJumpStand(locallyTicked);
        }

        promoteInputAfterClientTickEnd();
    }

    /** A ground claim the root's own move disproves where VehicleGround's bounds leave the ground open. */
    private void flagRootGround(PredictionResult result) {
        PredictionResult.Flag claim = result.getFlag(NoFallPseudo.class);
        if (claim == null || !claim.isRaised() || result.isExempt() || !player.shouldEnforceMovementSetbacks()) return;
        player.checkManager.getNoFallPseudo().flag(claim.getVerbose()::getString);
    }

    @Override
    public void process(final VehiclePositionUpdate vehicleUpdate) {
        correctedOnGround = null;
        correctedYaw = Float.NaN;
        PredictionResult previous = player.checkManager.getSimulationProcessor().getLastPrediction();
        PredictionResult carried = zeroVerticalCarry;
        Carry carriedKind = zeroVerticalCarryKind;
        zeroVerticalCarry = null;
        PredictionResult result = player.checkManager.getSimulationProcessor().onVehiclePositionUpdate(vehicleUpdate);

        if (result == null) {
            return;
        }
        // Only LocalPlayer#tick moves of a root this client controls reach here.
        PacketEntity riding = result.getSimulationContext().getVehicle();
        if (riding instanceof PacketEntityCamel camel) {
            camel.lastPredictedInLiquid = result.getSimulationContext().getWorldData().mayBeInLiquid();
        }

        if (riding instanceof PacketEntityStrider strider) {
            var moved = result.getJavaCommittedMove();
            if (moved != null) strider.commitFluidHeights(moved.fluidHeights());
            var pass = JavaMovementEngine.passAfterTravel(result);
            if (pass != null) {
                strider.commitFluidHeights(pass.result().fluidHeights());
                strider.shovedBeforeReport(player, vehicleUpdate.getTo(), pass.movement());
            }
        }
        evaluateItemControlledVehicle(riding);

        CollideAxisData.CollideResult downCollide = result.getCollideAxisData().getYNeg();
        boolean canCollideDown = downCollide != null && downCollide.isLikelyCollide();

        DesyncStatus lastOnGround = null;

        for (PredictionResult reality : result.getRealities()) {
            // From 26.3 Minecraft#tick runs block entities before LocalPlayer#sendChanges. Their Entity#move
            // replaces travel's ground even for a horizontal piston shove, so judge the last move of this reality.
            var pass = JavaMovementEngine.passAfterTravel(reality);
            if (pass != null && pass.result().moved()) {
                boolean ground = JavaRootGround.after(player, reality);
                lastOnGround =
                        lastOnGround == null ? DesyncStatus.fromBoolean(ground) : lastOnGround.addBoolean(ground);
                continue;
            }
            // Strider#floatStrider runs after the travel and sets the ground whether or not Entity#move landed.
            if (JavaRootGround.floatStriderGrounds(player, reality)) {
                lastOnGround = lastOnGround == null ? DesyncStatus.TRUE : lastOnGround.addBoolean(true);
                continue;
            }
            SimpleCollisionBox valid = reality.getValidMovements().getCollisionIgnoredMaxStartingVelExtents();
            if (!canCollideDown || valid.minY >= 0) {
                // Entity#move can report ground only after a downward collision. A nonnegative
                // maximum is insufficient: another valid pre-collision Y may still descend.
                lastOnGround = lastOnGround == null ? DesyncStatus.FALSE : lastOnGround.addBoolean(false);
            }

            // Entity#move refreshes onGround after every downward collision, including consecutive
            // grounded ticks. A client's previous onGround claim cannot suppress this proof.
            if (canCollideDown
                    && valid.maxY + 0.001 < reality.getTarget().y // And their valid Y is below their actual movement
                    && downCollide.inMovementSpace(
                                            reality.getSimulationContext().getLastStuckSpeed().y)
                                    + 0.001
                            >= reality.getTarget().y) { // And they recovered by colliding
                // Must be on the ground
                lastOnGround = lastOnGround == null ? DesyncStatus.TRUE : lastOnGround.addBoolean(true);
            }
        }

        SimpleCollisionBox epsilonMoves = movementsBelowCollisionEpsilon(result, riding);
        if (epsilonMoves != null) {
            DesyncStatus gather = VehicleColliderGather.gathers(player, result, epsilonMoves);
            int tick = player.packetStateData.acceptedClientTick;
            boolean zeroCarry = carried != null
                    && carried == previous
                    && zeroVerticalCarryVehicle == riding
                    && zeroVerticalCarryTick + 1 == tick;
            Carry carry = zeroCarry ? carriedKind : Carry.NONE;
            lastOnGround = groundBelowCollisionEpsilon(lastOnGround, gather, carry, epsilonMoves);
            DesyncStatus vanillaGather =
                    gather == DesyncStatus.UNKNOWN && VehicleColliderGather.mayRunLithium(player, result)
                            ? VehicleColliderGather.gathersAsVanilla(player, result, epsilonMoves)
                            : gather;
            // A gather zeroes the vertical deltaMovement; without one the client keeps its distance. Lithium's stays at
            // or below vanilla's only if both gather the same blocks and entities and AbstractBoat#floatBoat is
            // monotone in the vertical speed it starts from.
            boolean lithiumAbove = gather != DesyncStatus.TRUE
                    && (lithiumVerticalAboveVanilla == riding
                            || vanillaGather != DesyncStatus.FALSE && epsilonMoves.maxY > 0.0D);
            lithiumVerticalAboveVanilla = lithiumAbove ? riding : null;
            Carry left = Carry.NONE;
            if (gather == DesyncStatus.TRUE) left = Carry.ZERO;
            else if (vanillaGather == DesyncStatus.TRUE && !lithiumAbove) left = Carry.AT_MOST_ZERO;
            if (left != Carry.NONE
                    && player.lastTransactionReceived.get() >= vehicleVelocitySettledTransaction
                    && !VehicleColliderGather.nearBubbleColumn(player, result)) {
                zeroVerticalCarry = result;
                zeroVerticalCarryVehicle = riding;
                zeroVerticalCarryTick = tick;
                zeroVerticalCarryKind = left;
            }
        } else if (riding != null
                && result.getTarget().y == 0.0D
                && VehicleColliderGather.mayRunLithium(player, result)) {
            // A move clipped to 0 past the collision epsilon may be a border only vanilla gathers.
            lithiumVerticalAboveVanilla = riding;
        }

        DesyncStatus nextLastOnGround = lastOnGround == null ? DesyncStatus.UNKNOWN : lastOnGround;
        if (riding instanceof PacketEntityCamel camel
                && camel.refuseToMove(player.compensatedWorld.endedTickGameTime())
                && result.getTarget().lengthSqr() <= 1.0E-14
                && result.getAcceptedClosestToTarget().lengthSqr() <= 1.0E-14) {
            // The 26.3 seated-camel capture has both onGround values on stationary ticks. Entity#move
            // sets onGround from its requested Y, so a zero request and a downward move clipped to
            // zero have the same packet position. Geometry alone cannot distinguish those requests.
            nextLastOnGround = DesyncStatus.UNKNOWN;
        }
        if (riding != null && vehicleUpdate.isHasOnGround()) {
            boolean reported = vehicleUpdate.isOnGround();
            player.checkManager.getCheck(VehicleGround.class).onGroundClaim(reported, nextLastOnGround);
            // Every locally authoritative root sends Entity#move's post-tick onGround, so a claim disproven
            // by the collision is neither the state Paper should read nor the state the next tick starts from.
            if (VehicleGround.disproves(reported, nextLastOnGround)) {
                correctedOnGround = nextLastOnGround.determinePessimistically();
            } else {
                flagRootGround(result);
            }
            // MCP-Reborn LocalPlayer#tick sends ServerboundMoveVehiclePacket.fromEntity(rootVehicle)
            // after the root tick, and ServerboundMoveVehiclePacket#fromEntity copies the
            // root entity's post-tick Entity#onGround exactly on protocol versions
            // which carry that field. The next tick starts from this carried state. Where the
            // root's own move set a different ground, the prediction staged it.
            if (correctedOnGround == null) {
                nextLastOnGround = DesyncStatus.fromBoolean(player.packetStateData.desiredOnGroundOr(reported));
            }
        } else if (riding != null && !vehicleUpdate.isHasOnGround()) {
            Boolean ground = unreportedRootGround(result);
            if (ground != null) nextLastOnGround = DesyncStatus.fromBoolean(ground);
        }
        player.checkManager.getSimulationProcessor().setLastOnGround(nextLastOnGround);
        if (riding != null && nextLastOnGround == DesyncStatus.FALSE)
            player.checkManager.getSimulationProcessor().leaveSupport();
        if (riding instanceof PacketEntityHorse && vehicleUpdate.isHasOnGround()) {
            player.getSetbackTeleportUtil().setStagedHorseOnGround(nextLastOnGround);
        }
        if (riding != null && !vehicleUpdate.isHasOnGround() && !nextLastOnGround.isDesync()) {
            // Older MoveVehicle packets omit onGround. Carry ground transitions
            // proved by Entity#move's downward collision instead of overwriting
            // the entity with the packet accessor's absent-field default.
            riding.onGround = nextLastOnGround.determinePessimistically();
        }

        if (riding != null && riding.isBoat()) {
            // AbstractBoat stores status, waterLevel, lastYd, nullifyNextY, and
            // deltaRotation on the root entity. A packet accepted from
            // LocalPlayer#tick proves that AbstractBoat#tick completed, so carry
            // those exact post-tick fields into the next vehicle prediction.
            // ServerboundMoveVehiclePacket#fromEntity reports the yaw AbstractBoat#controlBoat left, unless it
            // reports an interpolation target's rotation.
            boolean reportsOwnYaw = !player.compensatedEntities.vehicles.reportsInterpolationRotation(riding);
            float claimed = reportsOwnYaw ? vehicleUpdate.getXRot() : Float.NaN;
            float yaw = reportsOwnYaw && riding.clientPhysicalYawCurrent
                    ? BoatTransform.acceptedBoatYaw(player, result, claimed)
                    : Float.NaN;
            if (!Float.isNaN(yaw) && Float.compare(yaw, claimed) != 0) correctedYaw = yaw;
            BoatTransform.commitAcceptedBoatTickState(player, result, Float.isNaN(yaw) ? claimed : yaw);
        } else if (riding != null && (riding.type == EntityTypeIds.PIG || riding.type == EntityTypeIds.STRIDER)) {
            // Keep the root's Entity#deltaMovement in sync when later passive ticks or block-entity moves read it.
            Vec3 velocity = uniqueVelocity(player.checkManager.getSimulationProcessor().getValidPlayerStartingVels());
            if (velocity != null) riding.deltaMovement = velocity;
        } else if (riding instanceof PacketEntityHappyGhast) {
            Vec3 velocity =
                    uniqueVelocity(player.checkManager.getSimulationProcessor().getValidPlayerStartingVels());
            if (velocity != null) {
                riding.deltaMovement = velocity;
            }
        } else if (riding instanceof PacketEntityNautilus nautilus) {
            Vec3 velocity =
                    uniqueVelocity(player.checkManager.getSimulationProcessor().getValidPlayerStartingVels());
            if (velocity != null) {
                riding.deltaMovement = velocity;
            }
            if (nautilus.pendingJumpScale > 0.0F) {
                nautilus.pendingJumpScale = 0.0F;
                nautilus.executeRidersJump();
            }
        }

        if (riding instanceof PacketEntityCamel camel && camel.actionAlive) {
            EntityPose pose = camel.actionPose;
            // Camel#tickRidden stood the camel up before the travel, which the prediction moved standing.
            if (result.getSimulationContext().isRiddenStandUp()) {
                camel.standUp(player.compensatedWorld.clientGameTime());
            }
            // Camel#tick then stands a sitting camel up at once in water; Entity#baseTick set isInWater at the start.
            if (camel.isCamelSitting()
                    && result.getSimulationContext().getWorldData().isVehicleInWater()) {
                camel.standUpInstantly(player.compensatedWorld.clientGameTime());
            }
            // Entity#setPose refreshes the dimensions at once.
            if (camel.actionPose != pose) {
                camel.refreshDimensions(player);
                player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, player.x, player.y, player.z);
            }
        }

        // For performance reasons - and to make debugging less painful - don't try spamming jumps
        PacketEntityHorse horse = player.compensatedEntities.vehicles.getClientVisibleHorseRoot();
        if (horse != null) {
            boolean consumedHorseJump = horse.horseJump > 0.0D
                    && result.getSimulationContext().getLastOnGround().determinePessimistically();
            if (consumedHorseJump) {
                // MCP-Reborn AbstractHorse#tickRidden clears
                // playerJumpPendingScale on every grounded ridden horse tick,
                // regardless of whether executeRidersJump runs or the horse is
                // already jumping. So a client-grounded tick provably consumes
                // the currently active pending jump scale.
                horse.horseJump = 0.0D;
                if (horse instanceof PacketEntityCamel camel) {
                    camel.dashCooldown = 55;
                    camel.dashing = true;
                }
            }
        }
    }

    /**
     * Through 1.21.3 ServerboundMoveVehiclePacket carries no ground, so the root keeps the one its own move set. From
     * 1.21.4 handleMoveVehicle applies the packet's ground, so where the packet carries one it is staged to match.
     */
    private Boolean unreportedRootGround(PredictionResult result) {
        if (result.isExempt() || player.getClientVersion().isOlderThan(ClientVersion.V_1_21_2)) return null;
        Boolean ground = JavaRootGround.after(player, result);
        if (ground != null) player.packetStateData.stageDesiredOnGround(ground);
        return ground;
    }

    public void evaluateItemControlledVehicle(PacketEntity riding) {
        // VehicleC is a Java-only check. This direct callback bypasses the
        // CheckManager dispatch routes, so preserve their Bedrock support gate
        // explicitly here.
        if (player.isBedrockMovement()) {
            return;
        }

        ItemDefinition requiredItem;
        if (riding != null && riding.type == EntityTypeIds.PIG) {
            requiredItem = ItemTypes.CARROT_ON_A_STICK;
        } else if (riding != null && riding.type == EntityTypeIds.STRIDER) {
            requiredItem = ItemTypes.WARPED_FUNGUS_ON_A_STICK;
        } else {
            return;
        }

        VehicleC vehicleC = player.checkManager.getCheck(VehicleC.class);
        // Vanilla sends the held-item slot change a tick behind.
        if (player.getInventory().hasClientSelectableHandItem(requiredItem)) {
            vehicleC.reward();
        } else {
            vehicleC.flag();
        }
    }

    /** LocalPlayer#rideTick handed the boat its keys in the tick whose end the timer rejected. */
    public void onRejectedBoatTickEnd() {
        promoteInputAfterClientTickEnd();
    }

    private void promoteInputAfterClientTickEnd() {
        PacketEntity root = player.compensatedEntities.vehicles.getVelocityMovementVehicle();
        if (!usesStagedVehicleInput(root)) {
            return;
        }

        // ClientLevel ticks the local-authoritative root before LocalPlayer#rideTick.
        // LocalPlayer#tick sends changed input, Rot, and MoveVehicle from inside
        // that rideTick, and Minecraft sends ClientTickEnd only after level ticking
        // has finished. Tick-end is therefore the first packet proving the latest
        // raw input has been copied into the controlled root for the next root tick.
        // A boat's keys are its own PacketEntity#boatInput (BoatData#onClientTickEnd).
        player.boatData.useNextInputForVehicleTick();
    }

    public static boolean usesStagedVehicleInput(PacketEntity root) {
        return root != null
                && (EntityTypeUtil.isBoat(root.type)
                        || EntityTypeUtil.isHorseFamily(root.type)
                        || root.type == EntityTypeIds.PIG
                        || root.type == EntityTypeIds.STRIDER
                        || root instanceof PacketEntityHappyGhast
                        || root instanceof PacketEntityNautilus);
    }

    /**
     * The valid pre-collision movements of every reality, when the reported move is exactly 0 vertically, every valid
     * vertical distance lies in (-1.0E-7, 1.0E-7), the range Shapes#collide returns 0 for once Entity#collide gathers a
     * collider, and the travel's Entity#move sets the root's ground; else null.
     */
    private SimpleCollisionBox movementsBelowCollisionEpsilon(PredictionResult result, PacketEntity riding) {
        if (riding == null || player.isBedrockMovement()) return null;
        return movementsBelowCollisionEpsilon(player, result.getRealities(), 0.0D);
    }

    /**
     * Whether a vehicle candidate's onGround of {@code reported} may differ from vanilla's Entity#move for the border
     * alone: {@link #movementsBelowCollisionEpsilon} holds for the candidate, its move may descend, and either
     * Entity#collide's gather depends on the size of a border the client lerps on its clock, or {@code reported} is
     * false and vanilla's Entity#collide may gather the border where Lithium's does not.
     */
    public static boolean groundFollowsBorderGather(CultPlayer player, PredictionResult candidate, boolean reported) {
        if (player.isBedrockMovement()) return false;
        boolean clockLerp = player.checkManager.getWorldBorder().holdsClockLerp();
        if (!clockLerp && (reported || !VehicleColliderGather.mayRunLithium(player, candidate))) return false;
        // A client that gathers nothing keeps a vertical distance Shapes#collide would have returned 0 for.
        SimpleCollisionBox moves = movementsBelowCollisionEpsilon(
                player, List.of(candidate), clockLerp ? 0.0D : SimpleCollisionBox.COLLISION_EPSILON);
        if (moves == null) return false;
        DesyncStatus gather = VehicleColliderGather.gathers(player, candidate, moves);
        if (gather != DesyncStatus.UNKNOWN) return false;
        if (!clockLerp && !VehicleColliderGather.mayGatherBorderAsVanilla(player, candidate, moves)) return false;
        return groundBelowCollisionEpsilon(DesyncStatus.FALSE, gather, Carry.NONE, moves) == DesyncStatus.UNKNOWN;
    }

    private static SimpleCollisionBox movementsBelowCollisionEpsilon(
            CultPlayer player, List<PredictionResult> realities, double reportedLimit) {
        if (realities == null || realities.isEmpty()) return null;
        SimpleCollisionBox moves = null;
        for (int i = 0, size = realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            // Entity#move multiplies the delta by a stuck speed before Entity#collide.
            if (Math.abs(reality.getTarget().y) > reportedLimit
                    || reality.getSimulationContext().consumesStuckSpeed()) return null;
            var pass = JavaMovementEngine.passAfterTravel(reality);
            if ((pass != null && pass.result().moved()) || JavaRootGround.floatStriderGrounds(player, reality))
                return null;
            SimpleCollisionBox valid = reality.getValidMovements().getCollisionIgnoredMaxStartingVelExtents();
            if (!(valid.minY > -SimpleCollisionBox.COLLISION_EPSILON
                    && valid.maxY < SimpleCollisionBox.COLLISION_EPSILON)) return null;
            moves = moves == null ? valid.copy() : moves.union(valid);
        }
        return moves;
    }

    /** The vertical deltaMovement the last tick's collision left: none known, exactly 0, or at most 0 (Lithium). */
    private enum Carry {
        NONE,
        ZERO,
        AT_MOST_ZERO
    }

    /**
     * Entity#move's onGround for a move {@link #movementsBelowCollisionEpsilon} holds for: verticalCollisionBelow, which
     * a distance in (-1.0E-7, 0) sets whenever Entity#collide gathers a collider. With the gather and a zero carry the
     * sign of the valid distances gives it; with an at-most-zero carry only negative valid distances do. {@code
     * collision} is the result without the gather.
     */
    private static DesyncStatus groundBelowCollisionEpsilon(
            DesyncStatus collision, DesyncStatus gather, Carry carry, SimpleCollisionBox moves) {
        if (gather == DesyncStatus.FALSE) return collision;
        if (gather == DesyncStatus.TRUE && carry == Carry.ZERO) {
            if (moves.maxY < 0.0D) return DesyncStatus.TRUE;
            return moves.minY >= 0.0D ? DesyncStatus.FALSE : DesyncStatus.UNKNOWN;
        }
        if (carry == Carry.AT_MOST_ZERO) {
            return gather == DesyncStatus.TRUE && moves.maxY < 0.0D ? DesyncStatus.TRUE : DesyncStatus.UNKNOWN;
        }
        return moves.minY < 0.0D ? DesyncStatus.UNKNOWN : collision;
    }

    private Vec3 uniqueVelocity(Set<Vec3> velocities) {
        Vec3 unique = null;
        for (Vec3 velocity : velocities) {
            if (unique == null) {
                unique = velocity;
            } else if (unique.distanceToSqr(velocity) > 1.0E-12D) {
                return null;
            }
        }
        return unique;
    }
}
