package ac.cult.cultac.checks.impl.movement;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.CultProcessor;
import ac.cult.cultac.checks.impl.movement.timer.ItemUseBurst;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.NoFall;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaStriderFloat;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.BoatTransform;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.checks.impl.vehicle.VehicleC;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.checks.type.VehicleListener;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.update.VehiclePositionUpdate;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.data.SprintingState;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BlockProperties;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import java.util.List;
import java.util.Set;

public class VehiclePredictionRunner extends CultProcessor implements VehicleListener, ClientTickEndListener {
    // The collision result that replaced this packet's disproven onGround claim.
    private Boolean correctedOnGround;
    // This packet's onGround claim fits a landing on another entity.
    private boolean onEntity;
    private Vec3 correctedEnd;
    // The vehicle tick whose Entity#move left a known vertical deltaMovement, its vehicle and its client tick.
    private PredictionResult zeroVerticalCarry;
    private PacketEntity zeroVerticalCarryVehicle;
    private int zeroVerticalCarryTick;
    /** The last hand-over tick that left more than one vertical start open. */
    private int handOverStartsTick = Integer.MIN_VALUE;
    private Carry zeroVerticalCarryKind = Carry.NONE;
    // Every vertical deltaMovement Carry.SPEEDS leaves possible.
    private double[] verticalCarrySpeeds;
    // The vehicle whose vertical deltaMovement may be above 0 where a gathered border would have zeroed it.
    private PacketEntity verticalMayStayAboveZero;
    // A vehicle velocity the client applies by this transaction's answer.
    private int vehicleVelocitySettledTransaction;

    /** The vehicle's deltaMovement changed outside Entity#move. */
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
        player.latencyUtils.addRealTimeTask(settled, () -> verticalMayStayAboveZero = null);
    }
    private float correctedYaw = Float.NaN;

    /** The onGround a disproven claim of the last processed packet is replaced with, once; null if none. */
    public Boolean takeCorrectedOnGround() {
        Boolean corrected = correctedOnGround;
        correctedOnGround = null;
        return corrected;
    }

    /** Whether the last processed packet's ground came from an entity under the ridden boat, once. */
    public boolean takeOnEntity() {
        boolean taken = onEntity;
        onEntity = false;
        return taken;
    }

    /** The yaw the root's tick gave it for the last processed packet when that packet claimed another, once. */
    public float takeCorrectedYaw() {
        float corrected = correctedYaw;
        correctedYaw = Float.NaN;
        return corrected;
    }

    /** Where the vehicle's own move ended when the last processed packet reported a place in a block past it, once. */
    public Vec3 takeCorrectedEnd() {
        Vec3 corrected = correctedEnd;
        correctedEnd = null;
        return corrected;
    }

    public VehiclePredictionRunner(CultPlayer playerData) {
        super(playerData);
    }

    @Override
    public void onPlayerTickEnd(final PacketReceiveEvent event) {
        endClientTick(false);
    }

    /** The client ran the tick whose end the timer rejects, which acceptedClientTick does not count. */
    public void onRejectedTickEnd() {
        zeroVerticalCarryTick--;
        handOverStartsTick--;
        endClientTick(true);
    }

    private void endClientTick(boolean rejected) {
        long period = ItemUseBurst.periodNanos(player.packetStateData.serverTickRate, false);
        player.vehicleData.tickClock = Math.min(
                System.nanoTime(),
                Math.max(player.vehicleData.tickClock + period, player.getPlayerClockAtLeast()));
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
            nautilus.tickClientState(rejected);
        }
        // ClientLevel#tickEntities runs Camel#tick for every camel, ridden or not.
        List<PacketEntityCamel> camels = player.compensatedEntities.camels();
        for (int i = 0, size = camels.size(); i < size; i++) {
            camels.get(i).tickDashCooldown(rejected);
        }
        endHorseTick();

        promoteInputAfterClientTickEnd();
    }

    /** The ground the camel's own tick left, which Camel#onPlayerJump reads, also when its move was withheld. */
    private boolean tickEndedOnGround(PacketEntityCamel camel) {
        Boolean withheldGround = player.packetStateData.withheldVehicleGround;
        return withheldGround != null ? withheldGround : camel.onGround;
    }

    private void endHorseTick() {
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
                    && (camel.refuseToMove(player.compensatedWorld.endedTickGameTime())
                            || !camel.takesRidingJump(tickEndedOnGround(camel)))) {
                camel.dropRidingJump();
            }
            // MCP-Reborn ClientLevel#tickPassenger runs LocalPlayer#rideTick
            // after the root horse tick. LocalPlayer#aiStep therefore arms
            // playerJumpPendingScale for the next client horse tick, and
            // Minecraft#tick sends ClientTickEnd only after that passenger tick
            // has finished. Promote the staged release at the client-tick
            // boundary, but keep an older pending jump alive if no new release
            // happened this tick.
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
    }

    /** Whether {@code reality} gives the reported descent without the floor that {@code floor} stops at. */
    private static boolean endsAboveFloor(
            PredictionResult reality, SimpleCollisionBox valid, CollideAxisData.CollideResult floor) {
        double y = reality.getTarget().y;
        double stop = floor.inMovementSpace(reality.getSimulationContext().getLastStuckSpeed().y);
        return y > stop + SimpleCollisionBox.COLLISION_EPSILON
                && y >= valid.minY - SimpleCollisionBox.COLLISION_EPSILON
                && y <= valid.maxY + SimpleCollisionBox.COLLISION_EPSILON;
    }

    @Override
    public void process(final VehiclePositionUpdate vehicleUpdate) {
        correctedOnGround = null;
        onEntity = false;
        correctedEnd = null;
        PredictionResult previous = player.checkManager.getSimulationProcessor().getLastPrediction();
        PredictionResult carried = zeroVerticalCarry;
        Carry carriedKind = zeroVerticalCarryKind;
        double[] carriedSpeeds = verticalCarrySpeeds;
        zeroVerticalCarry = null;
        correctedYaw = Float.NaN;
        // We previously didn't do vehicle setbacks because vehicle netcode sucks
        // But the only solution is to fix mojang's bugs, as otherwise bypasses and falses will occur
        PredictionResult result = player.checkManager.getSimulationProcessor().onVehiclePositionUpdate(vehicleUpdate);

        if (result == null) {
            return;
        }
        // Only LocalPlayer#tick moves of a root this client controls reach here.
        PacketEntity riding = result.getSimulationContext().getVehicle();
        if (riding != null) {
            correctedEnd = VehicleMoveEnd.beforeCollider(player, riding, result, vehicleUpdate.getTo());
            if (correctedEnd != null) {
                player.getSetbackTeleportUtil().setStagedPosition(correctedEnd);
                // An exempt move raises no flag that could return the rider to that end.
                if (result.isExempt()) player.getSetbackTeleportUtil().executeForceResync("vehicle end");
            }
        }
        if (riding instanceof PacketEntityCamel camel) {
            camel.lastPredictedInLiquid = result.getSimulationContext()
                            .getWorldData()
                            .getInWater()
                            .determineOptimistically()
                    || result.getSimulationContext().getWorldData().getInLava().determineOptimistically();
        }

        evaluateItemControlledVehicle(riding);

        boolean isStriderInLava = player.isBedrockMovement()
                && riding != null
                && riding.isStrider()
                && result.getSimulationContext().getWorldData().getInLava().determineOptimistically();

        CollideAxisData.CollideResult downCollide = result.getCollideAxisData().getYNeg();
        boolean canCollideDown = downCollide != null && downCollide.isLikelyCollide();

        DesyncStatus lastOnGround = null;
        boolean mayEndAboveFloor = false;
        // Such a move names the interpolation target, not where the root's own travel ended.
        boolean handOver = riding != null && player.compensatedEntities.vehicles.isSaddleHandOverTravelFor(riding);

        for (PredictionResult reality : result.getRealities()) {
            SimpleCollisionBox valid = reality.getValidMovements().getCollisionIgnoredMaxStartingVelExtents();
            if ((!canCollideDown && !reality.getValidMovements().isCanStep() && !isStriderInLava) || valid.minY >= 0) {
                // Entity#move can report ground only after a downward collision. A nonnegative
                // maximum is insufficient: another valid pre-collision Y may still descend.
                lastOnGround = lastOnGround == null ? DesyncStatus.FALSE : lastOnGround.addBoolean(false);
            }

            // Entity#collide's step raises a falling move, so Entity#move sets verticalCollisionBelow.
            if (!handOver
                    && reality.getValidMovements().isCanStep()
                    && valid.maxY < 0.0D
                    && valid.maxY + 0.001 < reality.getTarget().y
                    && reality.getTarget().y > 0.0D) {
                lastOnGround = lastOnGround == null ? DesyncStatus.TRUE : lastOnGround.addBoolean(true);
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
            mayEndAboveFloor |= canCollideDown && endsAboveFloor(reality, valid, downCollide);
        }
        // Entity#move leaves a root whose own descent ends above the floor off the ground, however close to it another
        // possible move, which the floor stops, comes.
        if (mayEndAboveFloor && lastOnGround == DesyncStatus.TRUE) lastOnGround = DesyncStatus.UNKNOWN;

        int tick = player.packetStateData.acceptedClientTick;
        boolean known = carried != null
                && carried == previous
                && zeroVerticalCarryVehicle == riding
                && zeroVerticalCarryTick + 1 == tick;
        Carry carry = known ? carriedKind : Carry.NONE;
        StillBoat still = riding == null
                        || !riding.isBoat()
                        || handOver
                        || player.isBedrockMovement()
                        || !vehicleUpdate.isHasOnGround()
                ? null
                : StillBoat.judge(
                        player,
                        result,
                        carry == Carry.SPEEDS ? carriedSpeeds : carry == Carry.ZERO ? new double[] {0.0D} : null);
        SimpleCollisionBox epsilonMoves = movementsBelowCollisionEpsilon(result, riding, carry == Carry.ZERO, handOver);
        if (still != null) {
            boolean above = !still.gathered() && verticalMayStayAboveZero == riding;
            lastOnGround = above && still.ground() == DesyncStatus.TRUE ? DesyncStatus.UNKNOWN : still.ground();
            verticalMayStayAboveZero = above ? riding : null;
            double[] speeds = still.speedsAfter(vehicleUpdate.isOnGround());
            player.checkManager.getSimulationProcessor().addVerticalStarts(speeds);
            if (!above
                    && player.lastTransactionReceived.get() >= vehicleVelocitySettledTransaction
                    && !VehicleColliderGather.nearBubbleColumn(player, result)) {
                zeroVerticalCarry = result;
                zeroVerticalCarryVehicle = riding;
                zeroVerticalCarryTick = tick;
                zeroVerticalCarryKind = speeds.length == 1 && speeds[0] == 0.0D ? Carry.ZERO : Carry.SPEEDS;
                verticalCarrySpeeds = speeds;
            }
        } else if (epsilonMoves != null) {
            DesyncStatus gather = VehicleColliderGather.gathers(player, result, epsilonMoves);
            DesyncStatus border = gather == DesyncStatus.UNKNOWN
                    ? VehicleColliderGather.borderAlone(player, result, epsilonMoves)
                    : DesyncStatus.FALSE;
            // The client sent its position back unchanged after a distance that changes it: it collected a shape.
            if (!handOver && border != DesyncStatus.FALSE && everyRealityMovesVertically(result)) {
                gather = DesyncStatus.TRUE;
                border = DesyncStatus.FALSE;
            }
            lastOnGround = groundBelowCollisionEpsilon(lastOnGround, gather, carry, epsilonMoves);
            if (gather != DesyncStatus.FALSE && riding.isBoat() && handOver) {
                // The report picks the start whose distance is nearest to the target, whichever the last gather left.
                if (handOverStartsTick + 1 == tick || result.getInitialStartingVel().y != 0.0D) {
                    lastOnGround = DesyncStatus.UNKNOWN;
                }
                handOverStartsTick = tick;
                // The committed deltaMovement is the root's own distance, which a gather zeroes.
                player.checkManager.getSimulationProcessor().addVerticalStarts(new double[] {0.0D});
            }
            if (gather != DesyncStatus.TRUE && riding.isBoat() && !handOver) {
                // The height shows none of these distances, and without a gather the deltaMovement keeps them.
                player.checkManager
                        .getSimulationProcessor()
                        .addVerticalStarts(new double[] {epsilonMoves.minY, epsilonMoves.maxY});
            }
            // A gather zeroes the vertical deltaMovement, and without one it stays at or below 0 only from a start and
            // a distance that are, as AbstractBoat#floatBoat is monotone in the vertical speed it starts from.
            boolean above = gather != DesyncStatus.TRUE
                    && (verticalMayStayAboveZero == riding
                            || border != DesyncStatus.FALSE && epsilonMoves.maxY > 0.0D);
            verticalMayStayAboveZero = above ? riding : null;
            Carry left = Carry.NONE;
            if (gather == DesyncStatus.TRUE) left = Carry.ZERO;
            else if (border == DesyncStatus.TRUE && !above) left = Carry.AT_MOST_ZERO;
            if (left != Carry.NONE
                    && player.lastTransactionReceived.get() >= vehicleVelocitySettledTransaction
                    && !VehicleColliderGather.nearBubbleColumn(player, result)) {
                zeroVerticalCarry = result;
                zeroVerticalCarryVehicle = riding;
                zeroVerticalCarryTick = tick;
                zeroVerticalCarryKind = left;
            }
        } else if (riding != null
                && (!handOver && Math.abs(result.getTarget().y) >= SimpleCollisionBox.COLLISION_EPSILON
                        || StillBoat.stopsVertically(result.getCollideAxisData()))) {
            // The move or the stop gives the vertical deltaMovement.
            verticalMayStayAboveZero = null;
        } else if (riding != null && result.getTarget().y == 0.0D) {
            // A candidate past the collision epsilon keeps its rise without a gather.
            SimpleCollisionBox moves = validMovements(result);
            if (moves != null
                    && moves.maxY > 0.0D
                    && VehicleColliderGather.borderAlone(player, result, moves) != DesyncStatus.FALSE) {
                verticalMayStayAboveZero = riding;
            }
        }

        if (riding != null
                && riding.isBoat()
                && !handOver
                && !player.isBedrockMovement()
                && VehicleColliderGather.mayRiseToEntity(player, result)) {
            player.checkManager.getSimulationProcessor().addVerticalStarts(new double[] {0.0D});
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
        // Strider#tick runs floatStrider after the travel's Entity#move, so its ground replaces the collision's.
        DesyncStatus floated = JavaStriderFloat.grounds(
                player,
                result.getSimulationContext(),
                result.getSimulationContext().getEnd());
        if (floated == DesyncStatus.TRUE || floated.isDesync() && nextLastOnGround == DesyncStatus.FALSE) {
            nextLastOnGround = floated;
        }
        // From 26.3 the report follows the piston blocks, and a shove that is not downward clears onGround.
        if (riding != null
                && nextLastOnGround == DesyncStatus.TRUE
                && NoFall.pistonShoveMayClearGround(player, result)) {
            nextLastOnGround = DesyncStatus.UNKNOWN;
        }
        if (riding != null && vehicleUpdate.isHasOnGround()) {
            boolean reported = vehicleUpdate.isOnGround();
            // The down collision holds block shapes only.
            onEntity = reported
                    && riding.isBoat()
                    && nextLastOnGround == DesyncStatus.FALSE
                    && !player.isBedrockMovement()
                    && VehicleColliderGather.mayLandOnEntity(player, result);
            DesyncStatus ground = onEntity ? DesyncStatus.UNKNOWN : nextLastOnGround;
            player.checkManager.getCheck(VehicleGround.class).onGroundClaim(reported, ground);
            // Every locally authoritative root sends Entity#move's post-tick onGround, so a claim disproven
            // by the collision is neither the state Paper should read nor the state the next tick starts from.
            if (VehicleGround.disproves(reported, ground)) {
                correctedOnGround = nextLastOnGround.determinePessimistically();
            }
            // MCP-Reborn LocalPlayer#tick sends ServerboundMoveVehiclePacket.fromEntity(rootVehicle)
            // after the root tick, and ServerboundMoveVehiclePacket#fromEntity copies the
            // root entity's post-tick Entity#onGround exactly on protocol versions
            // which carry that field. The next tick starts from this carried state.
            if (correctedOnGround == null && !onEntity) {
                nextLastOnGround = DesyncStatus.fromBoolean(reported);
            }
        }
        player.checkManager.getSimulationProcessor().setLastOnGround(nextLastOnGround);
        if (riding != null && nextLastOnGround == DesyncStatus.FALSE) {
            clearSupport(player, result);
        }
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
            boolean reportsOwnYaw = !reportsInterpolationRotation(riding);
            float claimed = reportsOwnYaw ? vehicleUpdate.getXRot() : Float.NaN;
            float yaw = reportsOwnYaw && riding.clientPhysicalYawCurrent
                    ? BoatTransform.acceptedBoatYaw(player, result, claimed)
                    : Float.NaN;
            if (!Float.isNaN(yaw) && Float.compare(yaw, claimed) != 0) correctedYaw = yaw;
            BoatTransform.commitAcceptedBoatTickState(player, result, Float.isNaN(yaw) ? claimed : yaw);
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
            nautilus.takeRidingJump();
        }

        if (riding instanceof PacketEntityCamel camel && camel.actionAlive) {
            // LocalPlayer#aiStep set zza from the keys this tick's root reads.
            camel.tickRidden(player.boatData.vehicleForward > 0.0F, player.compensatedWorld.clientGameTime());
            // Camel#tick then stands a sitting camel up at once in water; Entity#baseTick set isInWater at the start.
            if (camel.isCamelSitting()
                    && result.getSimulationContext().getWorldData().isVehicleInWater()) {
                camel.standUpInstantly(player.compensatedWorld.clientGameTime());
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
                horse.takeRidingJump();
            }
        }
    }

    /** Whether the rider has the item its pig or strider needs, for a move of it that is judged or refused. */
    public void evaluateItemControlledVehicle(PacketEntity riding) {
        // VehicleC is a Java-only check. This direct callback bypasses the
        // CheckManager dispatch routes, so preserve their Bedrock support gate
        // explicitly here.
        if (player.isBedrockMovement()) {
            return;
        }

        ac.cult.blocksim.data.ItemDefinition requiredItem;
        if (riding != null && riding.type == EntityTypeIds.PIG) {
            requiredItem = ac.cult.cultac.utils.inventory.ItemTypes.CARROT_ON_A_STICK;
        } else if (riding != null && riding.type == EntityTypeIds.STRIDER) {
            requiredItem = ac.cult.cultac.utils.inventory.ItemTypes.WARPED_FUNGUS_ON_A_STICK;
        } else {
            return;
        }

        VehicleC vehicleC = player.checkManager.getCheck(VehicleC.class);
        // mojang is stupid and sends held item a tick behind
        // TODO: just buffer this?
        if (player.getInventory().hasClientSelectableHandItem(requiredItem)) {
            vehicleC.reward();
        } else {
            vehicleC.flag();
        }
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
        player.boatData.useNextInputForBoatTick();
        PacketEntity self = player.compensatedEntities.getSelf();
        PacketEntity riding = self.getRiding();
        if (riding != null && riding.isBoat() && !riding.passengers.isEmpty() && riding.passengers.get(0) == self) {
            riding.boatInput = player.boatData.vehicleKeys;
        }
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
     * Entity#setOnGroundWithMovement's checkSupportingBlock empties mainSupportingBlockPos on a move that leaves the
     * root off the ground, so the next tick starts with no supporting block whichever candidate explained this move.
     */
    private static void clearSupport(CultPlayer player, PredictionResult result) {
        WorldData world = result.getSimulationContext().getWorldData();
        MainSupportingBlockData support = world.getMainSupportingBlockPos();
        if (support == null || !support.isOnGround()) return;
        MainSupportingBlockData none = new MainSupportingBlockData(null, false);
        world.setMainSupportingBlockPos(none);
        world.setOnBlock(BlockProperties.getOnPos(player, none, result.getSimulationContext().getEnd()));
    }

    /**
     * Whether every reality's vertical distance changes the root's height, in the one direction its valid distances
     * share. {@code pos + distance} rounds to {@code pos} for a distance under half its last place.
     */
    private static boolean everyRealityMovesVertically(PredictionResult result) {
        List<PredictionResult> realities = result.getRealities();
        for (int i = 0, size = realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            double from = reality.getSimulationContext().getStart().y;
            SimpleCollisionBox valid = reality.getValidMovements().getCollisionIgnoredMaxStartingVelExtents();
            if (!(from + valid.maxY < from || from + valid.minY > from)) return false;
        }
        return true;
    }

    /** The valid pre-collision movements of every reality; null without one. */
    private static SimpleCollisionBox validMovements(PredictionResult result) {
        List<PredictionResult> realities = result.getRealities();
        SimpleCollisionBox moves = null;
        for (int i = 0, size = realities == null ? 0 : realities.size(); i < size; i++) {
            SimpleCollisionBox valid =
                    realities.get(i).getValidMovements().getCollisionIgnoredMaxStartingVelExtents();
            moves = moves == null ? valid.copy() : moves.union(valid);
        }
        return moves;
    }

    /**
     * The valid pre-collision movements of every reality, when the reported move is exactly 0 vertically and every
     * valid vertical distance lies in (-1.0E-7, 1.0E-7), the range Shapes#collide returns 0 for once Entity#collide
     * gathers a collider; else null. A boat's tick with a {@code zeroCarry} leaves out the realities that start from
     * another vertical deltaMovement, where one starts from 0: the client holds none of the others. A {@code handOver}
     * tick reports the interpolation target, not the root's own move, so its valid distances alone count.
     */
    private SimpleCollisionBox movementsBelowCollisionEpsilon(
            PredictionResult result, PacketEntity riding, boolean zeroCarry, boolean handOver) {
        if (riding == null || player.isBedrockMovement()) return null;
        List<PredictionResult> realities = result.getRealities();
        if (realities == null || realities.isEmpty()) return null;
        boolean fromZero = zeroCarry && riding.isBoat() && anyStartsFromZero(realities);
        SimpleCollisionBox moves = null;
        for (int i = 0, size = realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            if (fromZero && reality.getInitialStartingVel().y != 0.0D) continue;
            // Entity#move multiplies the delta by a stuck speed before Entity#collide.
            if (reality.getSimulationContext().consumesStuckSpeed()) return null;
            if (!handOver && reality.getTarget().y != 0.0D) return null;
            SimpleCollisionBox valid = reality.getValidMovements().getCollisionIgnoredMaxStartingVelExtents();
            if (!(valid.minY > -SimpleCollisionBox.COLLISION_EPSILON
                    && valid.maxY < SimpleCollisionBox.COLLISION_EPSILON)) return null;
            moves = moves == null ? valid.copy() : moves.union(valid);
        }
        return moves;
    }

    private static boolean anyStartsFromZero(List<PredictionResult> realities) {
        for (int i = 0, size = realities.size(); i < size; i++) {
            if (realities.get(i).getInitialStartingVel().y == 0.0D) return true;
        }
        return false;
    }

    /**
     * The vertical deltaMovement the last tick's collision left: none known, exactly 0, at most 0, or one of
     * {@link #verticalCarrySpeeds}.
     */
    private enum Carry {
        NONE,
        ZERO,
        AT_MOST_ZERO,
        SPEEDS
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

    /** From 1.21.5 MoveVehicle reports the handler's target rotation while an active path remains. */
    private boolean reportsInterpolationRotation(PacketEntity vehicle) {
        return !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5)
                && player.packetStateData.isVehicleMovementFromClientTick()
                && vehicle.newPacketLocation != null
                && vehicle.newPacketLocation.hasActiveInterpolationTarget();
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
