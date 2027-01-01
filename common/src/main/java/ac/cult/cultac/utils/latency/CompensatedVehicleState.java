package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.data.ItemDefinition;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVehicleControl;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVehiclePredictionState;
import ac.cult.cultac.bedrock.prediction.state.BedrockHorseProperties;
import ac.cult.cultac.checks.impl.bedrock.BedrockMovement;
import ac.cult.cultac.checks.impl.prediction.DebugHandler;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaLivingEntityPushes;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaRootGround;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.EntityPositionWorlds;
import ac.cult.cultac.manager.player.setback.VehicleTeleportTracker;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.NumFormatter;
import ac.cult.cultac.utils.anticheat.StringReturner;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.DisplayTracker;
import ac.cult.cultac.utils.data.RidingJumpCharge;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.data.VehicleTeleportData;
import ac.cult.cultac.utils.data.packetentity.ClientRootPaths;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.data.packetentity.PacketEntityRideable;
import ac.cult.cultac.utils.data.packetentity.PacketEntityStrider;
import ac.cult.cultac.utils.data.packetentity.PacketEntityTrackXRot;
import ac.cult.cultac.utils.debug.Debuggable;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import org.jetbrains.annotations.Nullable;

public final class CompensatedVehicleState implements Debuggable {
    private static final String DEBUG_NAME = "Buffer";
    private static final int VEHICLE_SWITCH_BUFFER_CLIENT_TICKS = 5;
    private static final double VEHICLE_SWITCH_BUFFER_MAX = 0.20D;
    private static final double VEHICLE_SWITCH_BUFFER_REFILL_PER_PREDICTION = 0.01D;
    private static final double VEHICLE_SWITCH_BUFFER_MAX_PER_CLIENT_TICK = 0.05D;
    private static final double VEHICLE_SWITCH_BUFFER_EPSILON = 1.0E-9D;

    private final CultPlayer player;
    private final CompensatedEntities entities;
    private final SimpleCollisionBox pushBox = new SimpleCollisionBox();
    private final SimpleCollisionBox pushOtherBox = new SimpleCollisionBox();
    private double vehicleSwitchBuffer;
    private double vehicleSwitchBufferSpentThisClientTick;
    private int lastVehicleSwitchClientTick = Integer.MIN_VALUE;
    private int lastVehicleSwitchBufferSpendClientTick = Integer.MIN_VALUE;

    @Nullable
    private Integer lastVehicleSwitchBufferVehicleId;

    @Nullable
    private PredictionResult lastVehicleSwitchBufferRefillPrediction;

    /** The root whose onGround a withheld tick left since its last accepted move. */
    @Nullable
    private PacketEntity withheldRoot;

    private int interpolationReportClientTick = Integer.MIN_VALUE;
    private int itemControlDecisionTick = Integer.MIN_VALUE;
    private PacketEntity itemControlRoot;
    private boolean itemControlDecision;
    private @Nullable PacketEntity mountedRoot;
    private int mountedTick;
    private boolean freeHandOnFoot;
    private boolean couldSteerAtMount;
    private final ClientRootPaths rootPaths;
    /** Whether this client tick claimed a slot. */
    private boolean slotClaimed;
    /** The item of the first slot the client tick {@link #firstClaimedTick} claimed. */
    private @Nullable ItemDefinition firstClaimed;

    private int firstClaimedTick = Integer.MIN_VALUE;
    /** Whether the slot claimed last stays the hand's until this client tick ends. */
    private boolean handSettled;
    /** Whether this client tick steered a mount with an item of the hotbar. */
    private boolean steeredWithItem;
    /** Whether this client tick claimed a slot where vanilla claims none. */
    private boolean impossibleClaim;
    /** Whether a movement packet is being applied as to a root the rider does not control. */
    private boolean handlesAsUncontrolled;

    @Nullable
    private Integer interpolationReportVehicleId;

    @Nullable
    private Vec3 interpolationReportTravel;

    @Nullable
    private Vec3 interpolationReportPhysicalEnd;

    @Nullable
    public Integer serverPlayerVehicle;

    @Nullable
    public int[] serverPlayerVehiclePassengers;

    @Nullable
    public Integer serverPlayerVehicleTransaction;

    /** Counts the sent mounts and dismounts of the local player; see {@link #serverVehicleSends()}. */
    private int serverVehicleSends;

    /** The most moves of a vehicle whose removal was sent that count as the client's. */
    private static final int MAX_REMOVED_VEHICLE_MOVES = 20;

    private @Nullable Integer removedVehicleId;
    private int removedVehicleTransaction;
    private int removedVehicleMovesLeft;

    private final SentRidingGraph sentRiding = new SentRidingGraph();
    /**
     * The proof of the mount a pending server dismount ends, or null. Until the client answers it,
     * ClientPacketListener#handleSetEntityPassengersPacket has not mounted it, so the dismount is not yet its state.
     */
    @Nullable
    private Integer dismountedMountTransaction;

    CompensatedVehicleState(CultPlayer player, CompensatedEntities entities) {
        this.player = player;
        this.entities = entities;
        this.rootPaths = new ClientRootPaths(player);
    }

    @Override
    public String debugName() {
        return DEBUG_NAME;
    }

    @Override
    public void debug(StringReturner details) {
        DebugHandler debugHandler =
                player.checkManager == null ? null : player.checkManager.getDebugHandler();
        if (debugHandler != null) {
            debugHandler.relayDebug(debugName(), details);
        }
    }

    public void onClientTickEnd() {
        PacketEntity steered = recordItemControlDecision(player.packetStateData.acceptedClientTick);
        PacketEntity root = getVelocityMovementVehicle();
        boolean rootTicked = root != null && entities.ticksInClientTick(root);
        if (!player.isBedrockMovement()
                && rootTicked
                && root.isLivingEntity()
                && !canClientAuthoritativelyMoveVisibleRoot(root)) {
            tickUncontrolledRootVelocity(root);
        }
        endRootPathsTick(steered, () -> tickUncontrolled(steered));

        entities.updatePassengerPositions();
    }

    /** The client tick of a root an item steers, in which the rider did not hold it. */
    private void tickUncontrolled(PacketEntity root) {
        ((PacketEntityRideable) root).baseTickAndInterpolate(player);
        tickUncontrolledRootVelocity(root);
    }

    /** Ends the client tick of the root's other states; {@code uncontrolled} is that of one the rider did not steer. */
    private void endRootPathsTick(@Nullable PacketEntity steered, Runnable uncontrolled) {
        if (steered == null) {
            if (rootPaths.left() == null) rootPaths.clear();
        }
        else if (itemControlDecision) rootPaths.controlledTick(steered);
        else rootPaths.uncontrolledTick(steered, beganSteering(steered) || couldSteerBeforeTick(steered), uncontrolled);
    }

    /**
     * Notes whether the client tick that ends moved an item-controlled root; {@code tick} is the one it counts for.
     * Returns that root, or null when the tick decides nothing.
     */
    private @Nullable PacketEntity recordItemControlDecision(int tick) {
        PacketEntity root = getVelocityMovementVehicle();
        boolean loadingLevel = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_4)
                && !player.packetStateData.playerLoadedIntoLevel;
        // ClientLevel#tickEntities skips a root outside tickingEntities (its chunk is not loaded on the client), and
        // with it every passenger: neither LivingEntity#aiStep nor LocalPlayer#sendChanges ran, so the tick neither
        // decays the root's delta movement nor proves who controls it.
        boolean rootTicked = root != null && entities.ticksInClientTick(root);
        boolean decides =
                !player.isBedrockMovement() && !loadingLevel && rootTicked && isItemControlledVehicleType(root);
        if (decides) {
            // Only a loaded player's sendChanges guarantees a MoveVehicle for an item-controlled root.
            itemControlDecisionTick = tick;
            itemControlRoot = root;
            itemControlDecision = player.packetStateData.clientTickVehicleMoveThisClientTick;
        }
        return decides ? root : null;
    }

    /**
     * ClientLevel#tickPassenger runs the Entity#rideTick of a boat the local player drives while that boat rides
     * another entity. Its unreported tick runs in the recursive entity traversal.
     */
    public boolean isRiddenDrivenBoat(@Nullable PacketEntity boat) {
        return !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2)
                && boat != null
                && boat.isBoat()
                && boat.getRiding() != null
                && !boat.passengers.isEmpty()
                && boat.passengers.getFirst() == entities.playerEntity;
    }

    /**
     * The client tick of a living root the client does not move. LivingEntity#aiStep scales the delta movement by
     * 0.98 while the root is not interpolating, then zeroes each component below 0.003. Every release does this for
     * every living type, such as a happy ghast without its harness or staying still: through 1.21.4 behind
     * !isEffectiveAi, then behind !canSimulateMovement. A pig or strider also takes Entity#baseTick's fluid currents
     * first, and a strider runs Strider#floatStrider last.
     */
    private void tickUncontrolledRootVelocity(PacketEntity root) {
        boolean interpolating = aiStepInterpolates(root);
        // Strider#tick runs floatStrider after LivingEntity#tick whoever controls it. On a lava surface it grounds
        // the strider; below one it halves the delta movement and adds 0.05Y.
        PacketEntityStrider strider =
                root instanceof PacketEntityStrider s && s.isInLavaAfterBaseTick(player) ? s : null;
        boolean surfaced = strider != null && strider.floatsOnLavaSurface(player);
        boolean buoyed = strider != null && !surfaced;
        root.deltaMovement = uncontrolledTick(root, root.deltaMovement, interpolating, buoyed);
        List<Vec3> velocities = new ArrayList<>();
        SimulationProcessor simulation = player.checkManager.getSimulationProcessor();
        Vec3 difference = simulation.getCarriedDifference();
        boolean differs = !difference.equals(Vec3.ZERO);
        for (Vec3 velocity : simulation.getValidPlayerStartingVels()) {
            Vec3 ticked = uncontrolledTick(root, velocity, interpolating, buoyed);
            if (differs && velocities.isEmpty())
                difference = ticked.subtract(
                        uncontrolledTick(root, velocity.subtract(difference), interpolating, buoyed));
            if (!velocities.contains(ticked)) velocities.add(ticked);
        }
        simulation.seedStartingVelocities(velocities, difference);
        if (surfaced) {
            root.onGround = true;
            player.checkManager.getSimulationProcessor().applyVehiclePacketGround(root, true);
        }
    }

    /**
     * The same LivingEntity#aiStep damping, after a mount's fluid currents, for a remote living entity outside any
     * riding tree, after its interpolation step this client tick. Its delta movement is what a later mount inherits
     * until the server sends another. Riders and vehicles keep their own rules: Entity#rideTick zeroes a rider, and
     * travelRidden zeroes a root a player steers.
     */
    public void tickRemoteLivingVelocity(PacketEntity entity) {
        if (!entity.isLivingEntity()
                || entity.type == EntityTypeIds.PLAYER
                || player.isBedrockMovement()
                || entity.getRiding() != null
                || !entity.passengers.isEmpty()) return;
        Vec3 before = entity.deltaMovement;
        boolean buoyed = entity instanceof PacketEntityStrider strider
                && strider.isInLavaAfterBaseTick(player)
                && !strider.floatsOnLavaSurface(player);
        if (!buoyed && entity.withBaseTickCurrents(player, before).equals(Vec3.ZERO)) return;
        boolean interpolating = aiStepInterpolates(entity);
        entity.deltaMovement = uncontrolledTick(entity, before, interpolating, buoyed);
        Vec3 reported = entity.reportedDeltaMovement;
        if (!reported.equals(Vec3.ZERO))
            entity.reportedDeltaMovement = entity.deltaMovement.equals(Vec3.ZERO)
                    ? Vec3.ZERO
                    : entity.deltaMovement.subtract(
                            uncontrolledTick(entity, before.subtract(reported), interpolating, buoyed));
    }

    /**
     * LivingEntity#pushEntities at the end of a riderless horse's aiStep this client tick, after
     * {@link #tickRemoteLivingVelocity}. ClientLevel#getPushableEntities offers only the local player, whose box must
     * intersect the horse's, and Entity#push gives the horse (AbstractHorse#isPushable: not a vehicle) its share of the
     * impulse.
     */
    public void pushRiderlessHorseByLocalPlayer(PacketEntity entity) {
        if (!(entity instanceof PacketEntityHorse)
                || player.isBedrockMovement()
                || entity.getRiding() != null
                || !entity.passengers.isEmpty()
                || entity.isDead) return;
        Vec3 push = localPlayerPushOn(entity, 0.0D, 0.0D);
        if (push != null) entity.deltaMovement = entity.deltaMovement.add(push);
    }

    /**
     * AbstractBoat#tick of a boat the client does not control: it zeroes the delta movement, then pushes the boat and
     * the local player apart when the player's box meets the boat's inflated by (0.2F, -0.01F, 0.2F), stands no higher
     * than it (AbstractBoat#push) and the boat has no rider (Entity#push). EntitySelector#pushableBy offers a client's
     * boat no other entity. Read from 1.21.1.
     */
    public void tickUncontrolledBoat(PacketEntity boat) {
        if (player.isBedrockMovement()
                || player.getClientVersion().isOlderThan(ClientVersion.V_1_21)
                || !boat.passengers.isEmpty() && canClientAuthoritativelyMoveVisibleRoot(boat)) return;
        Vec3 push = boat.getRiding() == null && boat.passengers.isEmpty()
                ? localPlayerPushOn(boat, 0.2F, -0.01F)
                : null;
        boat.deltaMovement = push == null ? Vec3.ZERO : push;
        boat.reportedDeltaMovement = Vec3.ZERO;
        // A rider who steers the boat from its next tick on starts from that motion as well.
        if (boat == getVelocityMovementVehicle())
            player.checkManager.getSimulationProcessor().seedVehicleStartingVelocity(boat.deltaMovement);
    }

    /**
     * Entity#push(Entity) of the local player against {@code entity} as {@code entity}'s tick runs it with its box
     * inflated by {@code inflateXZ} and {@code inflateY}: the
     * impulse on {@code entity}, or null when the boxes do not intersect or neither takes it. The player is where its
     * last travel left it when {@code entity} ticks after it in ClientLevel#tickEntities, else where it began the
     * tick, with the noPhysics its last Player#tick assigned; a passenger is on its seat ({@link #seatWhenPushedBy}).
     */
    private @Nullable Vec3 localPlayerPushOn(PacketEntity entity, double inflateXZ, double inflateY) {
        boolean before = entities.clientTickOrder(entity) < entities.clientTickOrder(entities.getSelf());
        if (!entity.clientPhysicalPositionExact
                || player.isDead()
                || player.gamemode == GameMode.SPECTATOR
                || (before && player.packetStateData.localPlayerNoPhysics)
                || !JavaLivingEntityPushes.pushedByLiving(player)) return null;
        // EntitySelector#pushableBy reads both Entity#getTeam answers.
        if (!entities.teamCollision.allows(
                ClientEntityTeams.teamOf(player, entity), entities.teamCollision.teamOf(player.getName()))) return null;
        Vec3 from;
        if (entities.getSelf().getRiding() != null) from = seatWhenPushedBy(entity);
        else if (before) from = player.packetStateData.localPlayerTickStartPosition;
        else from = new Vec3(player.x, player.y, player.z);
        if (from == null) return null;
        // LivingEntity#isPushable through Player#onClimbable, which Abilities#flying turns off.
        if (!player.isFlying && Collisions.onClimbable(player, from.x, from.y, from.z)) return null;
        Vec3 at = entity.clientPhysicalPosition;
        SimpleCollisionBox self = GetBoundingBox.getPlayerBoundingBox(pushBox, player, from.x, from.y, from.z);
        SimpleCollisionBox box =
                GetBoundingBox.getPacketEntityBoundingBox(pushOtherBox, player, at.x, at.y, at.z, entity);
        if (entity.isBoat() && self.minY > box.minY) return null;
        box.expand(inflateXZ, inflateY, inflateXZ);
        if (!self.intersects(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ)) return null;
        return JavaLivingEntityPushes.impulse(from, at);
    }

    /**
     * The local passenger's position when riderless {@code entity} pushes it. ClientLevel#tickPassenger seats it with
     * Entity#positionRider right after its root vehicle ticks, so {@code entity} ticking after that root finds the
     * seat on the root's new position and one ticking before it the seat the last Entity#rideTick left; before any
     * ride tick the passenger stays where it mounted. Null while the seat is not one position.
     */
    private @Nullable Vec3 seatWhenPushedBy(PacketEntity entity) {
        PacketEntity self = entities.getSelf();
        PacketEntity vehicle = self.getRiding();
        if (entities.clientTickOrder(entity) > entities.clientTickOrder(self)) {
            Vec3 seat = null;
            for (SimpleCollisionBox box : entities.ridingPositionCandidates(vehicle)) {
                Vec3 candidate = BoundingBoxSize.getRidingOffsetFromVehicle(vehicle, self, player, box);
                if (seat == null) seat = candidate;
                else if (!seat.equals(candidate)) return null;
            }
            return seat;
        }
        List<Vec3> seats = entities.lastRideTickSeats();
        if (entities.lastRideTickSeat() == null) return new Vec3(player.x, player.y, player.z);
        return seats.size() == 1 ? seats.getFirst() : null;
    }

    /** Through 26.2 aiStep tests the active path BEFORE stepping it; 26.3 tests AFTER Entity#commonTick. */
    private boolean aiStepInterpolates(PacketEntity entity) {
        return player.getClientVersion().isOlderThan(ClientVersion.V_26_3)
                ? entity.interpolatedThisClientTick(player) || hasActiveInterpolationTarget(entity)
                : hasActiveInterpolationTarget(entity);
    }

    private Vec3 uncontrolledTick(PacketEntity root, Vec3 velocity, boolean interpolating, boolean buoyed) {
        // Entity#baseTick pushes the root with the fluid currents before LivingEntity#aiStep.
        velocity = uncontrolledLivingAiStep(root.withBaseTickCurrents(player, velocity), interpolating);
        return buoyed ? velocity.scale(0.5D).add(0.0D, 0.05D, 0.0D) : velocity;
    }

    private static Vec3 uncontrolledLivingAiStep(Vec3 velocity, boolean interpolating) {
        double scale = interpolating ? 1.0D : 0.98D;
        double x = velocity.x * scale;
        double y = velocity.y * scale;
        double z = velocity.z * scale;
        if (Math.abs(x) < 0.003D) x = 0.0D;
        if (Math.abs(y) < 0.003D) y = 0.0D;
        if (Math.abs(z) < 0.003D) z = 0.0D;
        if (x == 0.0D && y == 0.0D && z == 0.0D) return Vec3.ZERO;
        return Double.compare(x, velocity.x) == 0
                        && Double.compare(y, velocity.y) == 0
                        && Double.compare(z, velocity.z) == 0
                ? velocity
                : new Vec3(x, y, z);
    }

    public void updateServerControlledSafeSetbackPositionOnTickEnd() {
        if (player.packetStateData.vehicleMovedThisClientTick) {
            return;
        }

        PacketEntity root = getVelocityMovementVehicle();
        if (root == null
                || serverPlayerVehicle == null
                || serverPlayerVehicle != root.getEntityId()
                || passengerIndex(root) < 0
                || canServerPlayerVehicleBeLocalAuthoritative()) {
            return;
        }

        TrackerData tracked = entities.getTrackedEntity(root.getEntityId());
        if (tracked == null || player.lastTransactionReceived.get() < tracked.getLastTransactionHung()) {
            return;
        }

        Vec3 safePosition = currentExactServerControlledPosition(root);
        if (safePosition != null) {
            player.getSetbackTeleportUtil().proveSafeVehiclePosition(root.getEntityId(), safePosition);
        }
    }

    public boolean applyClientboundVehicleVelocity(@Nullable PacketEntity vehicle, Vec3 velocity) {
        return applyClientboundVehicleVelocity(vehicle, velocity, List.of(velocity), Vec3.ZERO);
    }

    /** Each velocity the client can hold, the first standing for the vehicle's own delta movement. */
    public boolean applyClientboundVehicleVelocities(@Nullable PacketEntity vehicle, List<Vec3> velocities) {
        return applyClientboundVehicleVelocity(vehicle, velocities.getFirst(), velocities, Vec3.ZERO);
    }

    private boolean applyClientboundVehicleVelocity(
            @Nullable PacketEntity vehicle, Vec3 velocity, Collection<Vec3> startingVelocities, Vec3 difference) {
        if (vehicle == null || vehicle != getVelocityMovementVehicle()) return false;
        setVehicleVelocity(vehicle, velocity, startingVelocities, difference);
        rootPaths.always(vehicle, () -> setVehicleVelocity(vehicle, velocity, startingVelocities, difference));
        return true;
    }

    private void setVehicleVelocity(
            PacketEntity vehicle, Vec3 velocity, Collection<Vec3> startingVelocities, Vec3 difference) {
        vehicle.deltaMovement = velocity;
        if (player.isBedrockMovement()
                && BedrockVehicleControl.isSupported(vehicle)) {
            BedrockVehiclePredictionState.applyVelocity(vehicle, velocity);
        } else {
            player.checkManager.getSimulationProcessor().seedStartingVelocities(startingVelocities, difference);
        }
    }

    /**
     * ClientPacketListener#handleAddEntityMotion on the vehicle the player moves: each delta movement it can hold gains
     * the impulse.
     */
    public boolean addClientboundVehicleVelocity(@Nullable PacketEntity vehicle, Vec3 impulse) {
        if (vehicle == null || vehicle != getVelocityMovementVehicle()) return false;
        addVehicleVelocity(vehicle, impulse);
        rootPaths.always(vehicle, () -> addVehicleVelocity(vehicle, impulse));
        return true;
    }

    private void addVehicleVelocity(PacketEntity vehicle, Vec3 impulse) {
        var startingVelocities = player.checkManager.getSimulationProcessor().getValidPlayerStartingVels().stream()
                .map(candidate -> candidate.add(impulse))
                .toList();
        setVehicleVelocity(
                vehicle,
                vehicle.deltaMovement.add(impulse),
                startingVelocities,
                player.checkManager.getSimulationProcessor().getCarriedDifference());
    }

    /** Apply at the acknowledged event boundary, after earlier passenger updates. */
    public void applyBoatBubbleColumnEvent(int entityId, byte event) {
        // Geyser does not translate these Java boat events.
        if (player.isBedrockMovement()) return;
        PacketEntity boat = entities.getEntity(entityId);
        if ((event != 71 && event != 72)
                || boat == null
                || !EntityTypeUtil.isBoat(boat.type)
                || boat.passengers.isEmpty()
                || boat.passengers.getFirst() != entities.getSelf()) return;

        // RC1 AbstractBoat#handleBubbleColumnEffect requires a direct local player
        // controller. Event 71 adds -0.7 Y; event 72 replaces Y, preserving X/Z.
        Vec3 velocity = bubbleColumnVelocity(boat.deltaMovement, event);
        var startingVelocities = player.checkManager.getSimulationProcessor().getValidPlayerStartingVels().stream()
                .map(candidate -> bubbleColumnVelocity(candidate, event))
                .toList();
        Vec3 difference = player.checkManager.getSimulationProcessor().getCarriedDifference();
        if (event == 72) difference = difference.with(Direction.Axis.Y, 0.0D);
        if (!applyClientboundVehicleVelocity(boat, velocity, startingVelocities, difference)) {
            boat.deltaMovement = velocity;
        }
    }

    private static Vec3 bubbleColumnVelocity(Vec3 velocity, byte event) {
        return new Vec3(velocity.x, event == 71 ? velocity.y - 0.7D : 0.6D, velocity.z);
    }

    public void applyAcceptedVehicleTeleportEntityState(
            int entityId,
            Vec3 position,
            float yaw,
            float pitch,
            @Nullable Boolean onGround,
            Vec3 deltaMovement,
            boolean interpolates) {
        PacketEntity entity = entities.getEntity(entityId);
        if (entity == null) return;
        rootPaths.clear();

        if (player.isBedrockMovement() && entity == entities.playerEntity.getRiding()) {
            player.checkManager
                    .getListener(BedrockMovement.class)
                    .onVehicleTeleport();
        }

        if (player.isBedrockMovement() && BedrockHorseProperties.supports(entity.type) && onGround == null) {
            onGround = false;
        }
        if (interpolates) {
            if (entity instanceof PacketEntityTrackXRot xRotEntity) {
                xRotEntity.packetYaw = yaw;
                xRotEntity.steps = 3;
            }
            entity.onBundleTransaction(false, true, position.x, position.y, position.z, yaw, pitch, player);
            entity.deltaMovement = deltaMovement;
            entity.reportedDeltaMovement = Vec3.ZERO;
            if (onGround != null) {
                entity.onGround = onGround;
                onServerGround(entity);
            }
        } else {
            applyAcceptedVehiclePositionState(entityId, position, yaw, pitch, deltaMovement);
            if (onGround != null) {
                entity.onGround = onGround;
                onServerGround(entity);
            }
            // ClientPacketListener#setValuesFromPositionPacket sets the yaw AbstractBoat#controlBoat turns next tick.
            if (entity.isBoat() && entity == entities.getSelf().getRiding()) player.boatYawBeforeTurn = yaw;
        }

        if (player.isBedrockMovement()
                && BedrockVehicleControl.isSupported(entity)) {
            BedrockVehiclePredictionState.rebase(
                    entity, player.getSetbackTeleportUtil().bedrockTeleports().getActiveBedrockCoordinateFrame());
        } else if (entity == getVelocityMovementVehicle()) {
            player.checkManager.getSimulationProcessor().seedVehicleStartingVelocity(deltaMovement);
        }
    }

    public void applyAcceptedVehiclePositionState(
            int entityId, Vec3 position, float yaw, float pitch, Vec3 deltaMovement) {
        PacketEntity entity = entities.getEntity(entityId);
        if (entity == null) return;
        rootPaths.clear();
        if (player.isBedrockMovement() && BedrockHorseProperties.supports(entity.type)) {
            var frame = player.getSetbackTeleportUtil().bedrockTeleports().getActiveBedrockCoordinateFrame();
            var local = frame.toLocal(position);
            position = frame.toWorld(new Vec3((float) local.x, (float) local.y, (float) local.z));
        }
        entity.setPositionRaw(
                position,
                GetBoundingBox.getPacketEntityBoundingBox(player, position.x, position.y, position.z, entity),
                yaw,
                pitch);
        if (entity == getVelocityMovementVehicle()) {
            entity.deltaMovement = deltaMovement;
            entity.reportedDeltaMovement = Vec3.ZERO;
        }
    }

    public void applyAcceptedVehiclePositionState(
            int entityId, Vec3 position, float yaw, float pitch, Vec3 deltaMovement, boolean onGround) {
        applyAcceptedVehiclePositionState(entityId, position, yaw, pitch, deltaMovement);
        PacketEntity entity = entities.getEntity(entityId);
        if (entity != null) entity.onGround = onGround;
        onServerGround(entity);
    }

    public void applyAcceptedVehicleCorrection(PacketEntity vehicle, VehicleTeleportData correction) {
        rootPaths.clear();
        if (correction.getApplication() == VehicleTeleportData.Application.MOVE_VEHICLE_SNAP) {
            Vec3 codecBase = vehicle.desyncClientPos;
            applyVehiclePacketPosition(
                    vehicle, correction.getPosition(), vehicle.onGround, correction.getYaw(), correction.getPitch());
            // absSnapTo/absMoveTo and interpolation.cancel do not write ClientPacketListener's VecDeltaCodec base.
            vehicle.desyncClientPos = codecBase;
            vehicle.oldPacketLocation = null;
            if (vehicle instanceof PacketEntityTrackXRot yawTrackedRoot) {
                yawTrackedRoot.packetYaw = correction.getYaw();
                yawTrackedRoot.interpYaw = correction.getYaw();
                yawTrackedRoot.steps = 0;
            }
            if (vehicle.isBoat() && vehicle == entities.getSelf().getRiding()) {
                player.boatYawBeforeTurn = correction.getYaw();
            }
        }
        // A no-snap echo serializes the active target without changing the physical transform or interpolation.
        player.getSetbackTeleportUtil().proveSafeVehiclePosition(vehicle.getEntityId(), vehicle.clientPhysicalPosition);
    }

    public void applyVehiclePacketPosition(
            PacketEntity vehicle, Vec3 to, boolean onGround, float physicalYaw, float physicalPitch) {
        if (vehicle == null) {
            return;
        }

        vehicle.setPositionRaw(
                to,
                GetBoundingBox.getPacketEntityBoundingBox(player, to.x, to.y, to.z, vehicle),
                physicalYaw,
                physicalPitch);
        vehicle.onGround = onGround;
    }

    /** {@link #applyVehiclePacketPosition} for a LocalPlayer#tick move of a root the client controls. */
    public void applyControlledVehicleMove(
            PacketEntity vehicle, Vec3 to, boolean onGround, float physicalYaw, float physicalPitch) {
        if (vehicle == null) {
            return;
        }

        Vec3 physical = hasCurrentInterpolationReport(vehicle) ? interpolationReportPhysicalEnd : to;
        if (hasCurrentInterpolationReport(vehicle) && reportsInterpolationRotation(vehicle)) {
            if (vehicle.isBoat()) physicalYaw = vehicle.clientPhysicalYaw;
            else if (vehicle instanceof PacketEntityHappyGhast ghast) physicalYaw = ghast.getRiddenTickYaw(player.xRot);
        }
        vehicle.moveLocallyControlledRoot(
                physical,
                GetBoundingBox.getPacketEntityBoundingBox(player, physical.x, physical.y, physical.z, vehicle),
                physicalYaw,
                physicalPitch);
        vehicle.onGround = onGround;
        withheldRoot = null;
        if (vehicle instanceof PacketEntityHorse horse) horse.groundElsewhere = false;
    }

    /**
     * A client tick of the root that a Cult setback withheld still ran its LivingEntity#travel.
     * ServerboundMoveVehiclePacket#fromEntity reports the Entity#onGround that travel left, and
     * ClientPacketListener#handleMoveVehicle's absSnapTo keeps it for the root's first travel after the setback.
     * AbstractBoat#tick takes its status from the world instead.
     */
    public void applyWithheldTickGround(PacketEntity root, boolean onGround) {
        if (root.isBoat()) return;
        withheldRoot = root;
        root.onGround = onGround;
        player.checkManager.getSimulationProcessor().applyVehiclePacketGround(root, onGround);
    }

    /**
     * Settles the onGround a horse leaves an answered correction with, which AbstractHorse#tickRidden and the next
     * travel read: the one its last tick on the client left, and the ground the horse stands on where it was moved to.
     * {@code setback} knows that ground from the move that reached the position. A move_vehicle of the server's own
     * leaves the onGround alone.
     */
    public void settleCorrectedGround(PacketEntity root, @Nullable SetBackData setback) {
        boolean withheld = hasWithheldTicks(root);
        withheldRoot = null;
        if (player.isBedrockMovement() || !(root instanceof PacketEntityHorse horse) || setback == null && !withheld)
            return;
        DesyncStatus proven = setback == null ? null : setback.getHorseOnGround();
        if (proven != null) {
            horse.groundElsewhere = false;
            horse.onGround &= proven.determinePessimistically();
            player.checkManager.getSimulationProcessor().setCorrectedRootGround(horse.onGround);
            return;
        }
        horse.groundElsewhere = horse.onGround && !isSupported(horse);
        if (horse.groundElsewhere) horse.horseJump = 0;
    }

    /** Whether Entity#collide cuts a fall of Entity#checkSupportingBlock's reach short. */
    private boolean isSupported(PacketEntity root) {
        Vec3 at = root.clientPhysicalPosition;
        SimpleCollisionBox box = GetBoundingBox.getPacketEntityBoundingBox(player, at.x, at.y, at.z, root);
        Vec3 fall = new Vec3(0, -1.0E-6, 0);
        JavaCollisionState actor = JavaCollisionState.of(player, root, 0);
        List<SimpleCollisionBox> entities =
                EntityPositionWorlds.colliders(player, root, at, box.copy().expandToCoordinate(fall.x, fall.y, fall.z));
        return Collisions.collideEntity(player, box, fall, false, 0, actor, entities).y > fall.y;
    }

    /** Whether ticks of {@code root} have been withheld since its last accepted move. */
    public boolean hasWithheldTicks(PacketEntity root) {
        return withheldRoot == root;
    }

    /** The server set the onGround of {@code entity}, in place of the one its last tick left. */
    public void onServerGround(@Nullable PacketEntity entity) {
        if (withheldRoot == entity) withheldRoot = null;
        if (entity instanceof PacketEntityHorse horse) horse.groundElsewhere = false;
    }

    /**
     * The number of mounts and dismounts of the local player sent so far. A receipt-time clear compares it with the
     * count at its own send to tell whether a later mount or dismount has replaced the state it was sent against.
     */
    public int serverVehicleSends() {
        return serverVehicleSends;
    }

    public void setServerVehicle(int vehicleId, int[] passengers, int transaction) {
        serverVehicleSends++;
        PacketEntity vehicle = entities.getEntity(vehicleId);
        if (player.isBedrockMovement() && (serverPlayerVehicle == null || serverPlayerVehicle != vehicleId)) {
            player.getSetbackTeleportUtil().vehicleTeleports().clearVehicleTeleports();
        }
        retireVehicleResponsesOnReceipt(transaction);
        // Rebuilding passengers does not interrupt the same first passenger's control of this root.
        // Keep its attachment proof; the full passenger graph still updates at this packet's receipt boundary.
        boolean unchangedAttachment = serverPlayerVehicle != null
                && serverPlayerVehicle == vehicleId
                && (Arrays.equals(serverPlayerVehiclePassengers, passengers)
                        || (serverPlayerVehiclePassengers != null
                                && serverPlayerVehiclePassengers.length > 0
                                && passengers.length > 0
                                && serverPlayerVehiclePassengers[0] == player.entityID
                                && passengers[0] == player.entityID));
        serverPlayerVehicle = vehicleId;
        serverPlayerVehiclePassengers = passengers.clone();
        if (!unchangedAttachment) {
            serverPlayerVehicleTransaction = transaction;
        }
        if (canLocalClientAuthoritativelyMoveMountedVehicle(vehicle, passengers)) {
            markVehicleSwitchBufferWindow(vehicle);
        }
    }

    public void setServerVehicleDismount(int vehicleId, int transaction) {
        serverVehicleSends++;
        retireVehicleResponsesOnReceipt(transaction);
        PacketEntity vehicle = entities.getEntity(vehicleId);
        if (canClientAuthoritativelyMoveVisibleRoot(vehicle)) {
            markVehicleSwitchBufferWindow(vehicle);
        }
        if (serverPlayerVehicle == null || serverPlayerVehicle != vehicleId) {
            dismountedMountTransaction = null;
        } else if (serverPlayerVehiclePassengers != null) {
            dismountedMountTransaction = serverPlayerVehicleTransaction;
        }
        serverPlayerVehicle = vehicleId;
        serverPlayerVehiclePassengers = null;
        serverPlayerVehicleTransaction = transaction;
    }

    public void clearServerVehicle(int vehicleId, int transaction) {
        if (serverPlayerVehicle != null
                && serverPlayerVehicle == vehicleId
                && serverPlayerVehicleTransaction != null
                && serverPlayerVehicleTransaction == transaction) {
            clearServerVehicle();
        }
    }

    public void clearServerVehicle() {
        serverPlayerVehicle = null;
        serverPlayerVehiclePassengers = null;
        serverPlayerVehicleTransaction = null;
        dismountedMountTransaction = null;
        VehicleTeleportTracker teleports = player.getSetbackTeleportUtil().vehicleTeleports();
        if (player.isBedrockMovement()) {
            teleports.clearVehicleTeleports();
        } else {
            teleports.forgetSnapNudges();
            teleports.retireVehicleTeleports(player.lastTransactionReceived.get());
            teleports.forgetSnapNudges();
        }
    }

    /**
     * The server sent the removal of the vehicle it last seated the player on, which the client handles before it
     * answers {@code transaction}. A sent dismount stays pending until its own transaction.
     */
    public void serverVehicleRemovalSent(int vehicleId, int transaction) {
        removedVehicleId = vehicleId;
        removedVehicleTransaction = transaction;
        removedVehicleMovesLeft = MAX_REMOVED_VEHICLE_MOVES;
        if (!hasPendingServerDismount()) clearServerVehicle();
    }

    /** Whether the client still rides {@code vehicle}, whose removal the server has sent. */
    public boolean ridesRemovedVehicle(@Nullable PacketEntity vehicle) {
        return !player.isBedrockMovement()
                && vehicle != null
                && vehicle == entities.playerEntity.getRiding()
                && removedVehicleId != null
                && removedVehicleId == vehicle.getEntityId()
                && player.lastTransactionReceived.get() < removedVehicleTransaction;
    }

    /**
     * Takes one of the moves a client may still make of {@code vehicle} before it handles its sent removal; false when
     * it has made them all.
     */
    public boolean takeRemovedVehicleMove(@Nullable PacketEntity vehicle) {
        return !ridesRemovedVehicle(vehicle) || removedVehicleMovesLeft-- > 0;
    }

    private void retireVehicleResponsesOnReceipt(int transaction) {
        if (!player.isBedrockMovement()) {
            // handleMoveVehicle answers before the trailing ping. Sending a later mount cannot discard those
            // in-flight answers; receipt retires only earlier entries, leaving later mounts' responses intact.
            player.latencyUtils.addRealTimeTask(transaction, () -> player.getSetbackTeleportUtil()
                    .vehicleTeleports()
                    .retireVehicleTeleports(transaction));
        }
    }

    /** The tracked entity the server last seated the player on. */
    @Nullable
    public PacketEntity serverVehicleEntity() {
        return serverPlayerVehicle == null ? null : entities.getEntity(serverPlayerVehicle);
    }

    public PacketEntity getVelocityMovementVehicle() {
        if (!player.isBedrockMovement()) return entities.playerEntity.getRiding();
        PacketEntity serverVehicle = serverVehicleEntity();
        return serverVehicle == null ? entities.playerEntity.getRiding() : serverVehicle;
    }

    public void markItemControlledVehicleControlSwitch() {
        if (!player.isBedrockMovement()) return;
        PacketEntity vehicle = possibleItemControlledVehicle();
        if (vehicle != null && hasSaddle(vehicle)) {
            markVehicleSwitchBufferWindow(vehicle);
        }
    }

    /**
     * Call after the saddle or harness of {@code vehicle} changes, or Mob#isSaddled's other inputs
     * ({@link ac.cult.cultac.utils.data.packetentity.ClientSaddle}), with whether the local player controlled it
     * before. The vehicle's getControllingPassenger reads them each time, so the change moves control at the client's
     * next tick, as a mount does.
     */
    public void markSaddleControlSwitch(PacketEntity vehicle, boolean controlledBefore) {
        boolean controlled = canClientAuthoritativelyMoveVisibleRoot(vehicle);
        if (controlled != controlledBefore) {
            markVehicleSwitchBufferWindow(vehicle);
        }
    }

    /**
     * From 1.21.5 MoveVehicle reports the handler's target rotation while an active path remains.
     * tickRidden still turns the actual root before travel; the rider's preceding Rot supplies the controller.
     */
    public boolean reportsInterpolationRotation(@Nullable PacketEntity vehicle) {
        return !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5)
                && player.packetStateData.isVehicleMovementFromClientTick()
                && vehicle != null
                && hasActiveInterpolationTarget(vehicle);
    }

    public float controlledTravelYaw(@Nullable PacketEntity vehicle, float reportedYaw) {
        if (!reportsInterpolationRotation(vehicle)) return reportedYaw;
        // BoatTransform computes controlBoat's turn using its exact post-float deltaRotation.
        if (vehicle.isBoat() || refusesRiddenRotation(vehicle)) return vehicle.clientPhysicalYaw;
        if (vehicle instanceof PacketEntityNautilus)
            return vehicle.clientPhysicalYaw + CultMath.wrapDegrees(player.xRot - vehicle.clientPhysicalYaw) * 0.5F;
        // HappyGhast's engine applies its gradual turn to this controller yaw.
        return player.xRot;
    }

    public float controlledTravelPitch(@Nullable PacketEntity vehicle, float reportedPitch) {
        if (!reportsInterpolationRotation(vehicle)) return reportedPitch;
        return vehicle.isBoat() ? vehicle.clientPhysicalPitch : riddenPitch(vehicle);
    }

    /** The pitch a living root's tickRidden turns it to before travel: getRiddenRotation's half of the rider's. */
    public float riddenPitch(PacketEntity vehicle) {
        return refusesRiddenRotation(vehicle) ? vehicle.clientPhysicalPitch : player.yRot * 0.5F;
    }

    private boolean refusesRiddenRotation(PacketEntity vehicle) {
        return vehicle instanceof PacketEntityCamel camel
                && camel.refuseToMove(player.compensatedWorld.clientGameTime());
    }

    /**
     * ServerboundMoveVehiclePacket#fromEntity sends Entity#getClientPositionAndRotation, which is the interpolation
     * target while the root still follows the server path; the root itself moved by its own travel from the
     * interpolated position, and AbstractInterpolationHandler#adjustInterpolationTargetFromDeltas carries that travel
     * into the target on the next tick.
     */
    private void acceptInterpolationReport(PredictionResult result, @Nullable PacketEntity vehicle) {
        if (vehicle == null || result.getJavaReportedMovement() == null) return;
        Vec3 start = result.getSimulationContext().getStart();
        Vec3 travel = result.getAcceptedClosestToTarget()
                .multiply(result.getSimulationContext().getLastStuckSpeed());
        interpolationReportClientTick = player.packetStateData.acceptedClientTick;
        interpolationReportVehicleId = vehicle.getEntityId();
        interpolationReportTravel = new Vec3(travel.x, travel.y, travel.z);
        interpolationReportPhysicalEnd = start.add(interpolationReportTravel);
    }

    /** The client ran the tick whose end the timer rejects: its next tick starts with none of that tick's state. */
    public void onRejectedTickEnd() {
        if (lastVehicleSwitchClientTick != Integer.MIN_VALUE) lastVehicleSwitchClientTick--;
        lastVehicleSwitchBufferSpendClientTick = Integer.MIN_VALUE;
        interpolationReportTravel = null;
        // The count stays the same for the next tick, so the decision counts as one of the tick before.
        PacketEntity steered = recordItemControlDecision(player.packetStateData.acceptedClientTick - 1);
        if (steered != null && !itemControlDecision) {
            Vec3 tickStart = steered.clientPhysicalPosition;
            tickUncontrolled(steered);
            if (steered instanceof PacketEntityStrider strider) strider.walkUnsteered(tickStart);
        }
        PacketEntity vehicle = getVelocityMovementVehicle();
        if (steered == null
                && vehicle != null
                && vehicle.isLivingEntity()
                && entities.ticksInClientTick(vehicle)
                && !canClientAuthoritativelyMoveVisibleRoot(vehicle)) {
            tickUncontrolledRootVelocity(vehicle);
        }
        endRootPathsTick(steered, () -> tickUncontrolled(steered));
        mountedRoot = null;
        firstClaimedTick = Integer.MIN_VALUE;
        PacketEntity root = entities.playerEntity.getRiding();
        if (root == null) return;
        root.onRejectedTickEnd(player);
        rootPaths.always(root, () -> root.onRejectedTickEnd(player));
    }

    private boolean hasCurrentInterpolationReport(PacketEntity vehicle) {
        return interpolationReportTravel != null
                && interpolationReportClientTick == player.packetStateData.acceptedClientTick
                && interpolationReportVehicleId != null
                && interpolationReportVehicleId == vehicle.getEntityId();
    }

    /**
     * The movement to commit for {@code result} in place of {@code acceptedMovement}: the root's own travel when its
     * move reported the interpolation target.
     */
    public Vec3 committedVehicleMovement(PredictionResult result, Vec3 acceptedMovement) {
        PacketEntity vehicle = result == null || result.getSimulationContext() == null
                ? null
                : result.getSimulationContext().getVehicle();
        return vehicle != null && hasCurrentInterpolationReport(vehicle) ? interpolationReportTravel : acceptedMovement;
    }

    public void markVehicleSwitchMovementPacketBoundary() {
        if (!player.isBedrockMovement()) return;
        markItemControlledVehicleMovementPacketBoundary();
    }

    private void markItemControlledVehicleMovementPacketBoundary() {
        PacketEntity vehicle = possibleItemControlledVehicle();
        if (vehicle == null || !hasSaddle(vehicle)) return;

        markVehicleSwitchBufferWindow(vehicle);
    }

    public boolean canOpenVehicleSwitchBufferForMovementPacket(@Nullable PacketEntity vehicle) {
        return player.isBedrockMovement()
                && (hasUnprovenCurrentTickItemControl(vehicle)
                        || canPossiblySwitchToItemControlThisClientTick(vehicle));
    }

    public boolean isVehicleSwitchBufferActiveFor(@Nullable PacketEntity vehicle) {
        return vehicle != null
                && isVehicleSwitchBufferActive()
                && lastVehicleSwitchBufferVehicleId != null
                && lastVehicleSwitchBufferVehicleId == vehicle.getEntityId();
    }

    public boolean forceResyncVehicleSwitchBuffer(@Nullable PacketEntity vehicle, String reason) {
        if (!isVehicleSwitchBufferActiveFor(vehicle)) {
            return false;
        }

        player.getSetbackTeleportUtil().executeForceResync(reason);
        return player.getSetbackTeleportUtil().isPendingSetback();
    }

    public void consumeVehicleSwitchPredictionOffset(PredictionResult result) {
        if (player.isBedrockMovement() || result == null || result.isTeleport()) {
            return;
        }

        PacketEntity vehicle = result.getSimulationContext() == null
                ? null
                : result.getSimulationContext().getVehicle();
        acceptInterpolationReport(result, vehicle);
        // A path-target packet has an exact source position independent of control input timing.
        if (result.getJavaReportedMovement() != null) return;
        if (!isVehicleSwitchBufferActiveFor(vehicle)) {
            return;
        }

        refillVehicleSwitchBuffer(result);
        if (!wouldFlagPrediction(result)) {
            return;
        }

        double offset = vehicleSwitchBufferOffset(result);
        // Rounding in an otherwise exact vertical move must not exempt an unrelated input/speed flag.
        if (offset <= VEHICLE_SWITCH_BUFFER_EPSILON) {
            return;
        }

        resetVehicleSwitchBufferTickSpend();
        double remainingThisTick =
                Math.max(0.0D, VEHICLE_SWITCH_BUFFER_MAX_PER_CLIENT_TICK - vehicleSwitchBufferSpentThisClientTick);
        double bufferBefore = vehicleSwitchBuffer;
        double tickSpendBefore = vehicleSwitchBufferSpentThisClientTick;
        double consumed = Math.min(offset, Math.min(vehicleSwitchBuffer, remainingThisTick));
        vehicleSwitchBuffer -= consumed;
        vehicleSwitchBufferSpentThisClientTick += consumed;

        if (consumed > 0.0D) {
            debug(() -> "vehicleSwitch take buffer=" + formatDebug(bufferBefore)
                    + " -> " + formatDebug(vehicleSwitchBuffer)
                    + " tickSpend=" + formatDebug(tickSpendBefore)
                    + " -> " + formatDebug(vehicleSwitchBufferSpentThisClientTick)
                    + " needed=" + formatDebug(offset)
                    + " took=" + formatDebug(consumed)
                    + " tick=" + player.packetStateData.acceptedClientTick);
        }

        if (consumed + VEHICLE_SWITCH_BUFFER_EPSILON < offset) {
            debug(() -> "vehicleSwitch ran_out buffer=" + formatDebug(bufferBefore)
                    + " -> " + formatDebug(vehicleSwitchBuffer)
                    + " needed=" + formatDebug(offset)
                    + " took=" + formatDebug(consumed)
                    + " missing=" + formatDebug(offset - consumed)
                    + " tick=" + player.packetStateData.acceptedClientTick);
            player.getSetbackTeleportUtil().executeForceResync("vehicle-switch-buffer-exhausted");
            boolean setbackActive = player.getSetbackTeleportUtil().isPendingSetback();
            debug(() -> "vehicleSwitch resync reason=\"vehicle-switch-buffer-exhausted\" pending=" + setbackActive
                    + " tick=" + player.packetStateData.acceptedClientTick);
            if (setbackActive) {
                result.exempt();
            }
            return;
        }

        result.exempt();
    }

    /**
     * LocalPlayer#jumpableVehicle with a getJumpCooldown of 0 for the client's tick: a saddled AbstractHorse the player
     * controls. Unknown while a mount, dismount or control switch may be in flight, and for a camel or nautilus.
     */
    public RidingJumpCharge.Jumpable ridingJumpable() {
        PacketEntity vehicle = entities.playerEntity.getRiding();
        PacketEntity serverVehicle = serverVehicleEntity();
        if (vehicle == null) {
            return serverVehicle == null ? RidingJumpCharge.Jumpable.NO : RidingJumpCharge.Jumpable.UNKNOWN;
        }
        if (serverVehicle != vehicle
                || !hasClientObservedServerVehicle()
                || hasPendingServerDismount()
                || isVehicleSwitchBufferActiveFor(vehicle)
                || vehicle instanceof PacketEntityCamel
                || vehicle instanceof PacketEntityNautilus) {
            return RidingJumpCharge.Jumpable.UNKNOWN;
        }
        return vehicle instanceof PacketEntityHorse && mayLocalPlayerControl(vehicle)
                ? RidingJumpCharge.Jumpable.YES
                : RidingJumpCharge.Jumpable.NO;
    }

    @Nullable
    public PacketEntityHorse getClientVisibleHorseRoot() {
        if (entities.playerEntity.getRiding() instanceof PacketEntityHorse horse) return horse;
        PacketEntity vehicle = serverVehicleEntity();
        return vehicle instanceof PacketEntityHorse horse && canServerPlayerVehicleBeLocalAuthoritative()
                ? horse
                : null;
    }

    public boolean canServerPlayerVehicleBeLocalAuthoritative() {
        PacketEntity vehicle = serverVehicleEntity();
        // Until its dismount's proof, passengerIndex reads the client-visible passengers, which still seat the player.
        return (hasClientObservedServerVehicle() || hasPendingServerDismount())
                && vehicle != null
                && passengerIndex(vehicle) == 0
                && canLocalClientAuthoritativelyMove(vehicle);
    }

    public boolean canServerPlayerVehicleBeLocalAuthoritativeForMovementPacket(boolean fromClientTick) {
        PacketEntity vehicle = serverVehicleEntity();
        return vehicle != null
                && passengerIndex(vehicle) == 0
                && (fromClientTick && !player.isBedrockMovement() && isItemControlledVehicleType(vehicle)
                        ? hasSaddle(vehicle)
                        : canLocalClientAuthoritativelyMove(vehicle))
                && !(fromClientTick && player.isBedrockMovement() && hasUnprovenCurrentTickItemControl(vehicle))
                && (hasClientObservedServerVehicle() || fromClientTick);
    }

    /**
     * Whether the Java client's own movement tick moves this velocity root, so end-of-tick interpolation skips it and
     * VehiclePredictionRunner runs its per-tick tail instead.
     */
    public boolean isLocallyTickedVelocityRoot(@Nullable PacketEntity vehicle) {
        if (!player.isBedrockMovement() && isItemControlledVehicleType(vehicle))
            return vehicle == getVelocityMovementVehicle()
                    && player.packetStateData.clientTickVehicleMoveThisClientTick;
        return !player.isBedrockMovement()
                && vehicle != null
                && vehicle == getVelocityMovementVehicle()
                && (canClientAuthoritativelyMoveVisibleRoot(vehicle)
                        || player.packetStateData.clientTickVehicleMoveThisClientTick);
    }

    public boolean canClientAuthoritativelyMoveVisibleRoot(@Nullable PacketEntity vehicle) {
        return vehicle != null
                && (player.isBedrockMovement()
                                ? passengerIndex(vehicle)
                                : vehicle.passengers.indexOf(entities.playerEntity))
                        == 0
                && canLocalClientAuthoritativelyMove(vehicle);
    }

    /** Authority for the root that produced this packet, from the acknowledged Java passenger graph. */
    public boolean canClientAuthoritativelyMoveVehicleForMovementPacket(
            @Nullable PacketEntity vehicle, boolean fromClientTick) {
        if (player.isBedrockMovement())
            return canServerPlayerVehicleBeLocalAuthoritativeForMovementPacket(fromClientTick);
        return vehicle != null
                && vehicle.passengers.indexOf(entities.playerEntity) == 0
                && (fromClientTick && isItemControlledVehicleType(vehicle)
                        ? hasSaddle(vehicle)
                        : canLocalClientAuthoritativelyMove(vehicle));
    }

    /**
     * Whether the local player, as the client-visible first passenger, could be this vehicle's controller. Only
     * server-sent state decides this, never the client's movement packets. A saddled pig or strider counts whatever
     * item is held, because the held item is the client's choice and can trail the real slot by a tick.
     */
    public boolean mayLocalPlayerControl(@Nullable PacketEntity vehicle) {
        if (vehicle == null || vehicle.passengers.indexOf(entities.playerEntity) != 0) return false;
        return isItemControlledVehicleType(vehicle) ? hasSaddle(vehicle) : canLocalClientAuthoritativelyMove(vehicle);
    }

    /**
     * LocalPlayer#vehicleCanSprint: Entity#canSprint on a vehicle the local player controls. Only Camel (and CamelHusk,
     * which extends it) and Player override canSprint, and no player has a controlling passenger.
     */
    public boolean vehicleCanSprint(@Nullable PacketEntity vehicle) {
        return vehicle != null && EntityTypeUtil.isCamelFamily(vehicle.type) && mayLocalPlayerControl(vehicle);
    }

    public boolean canClientEchoLocalAuthoritativeMoveVehiclePacket(@Nullable PacketEntity vehicle) {
        // Packet-handler echoes require local authority too. During tick prediction the paired packet proves
        // the item-controlled root's authority; at tick end absence proves server interpolation instead.
        if (!player.isBedrockMovement() && isItemControlledVehicleType(vehicle))
            return canClientAuthoritativelyMoveVisibleRoot(vehicle);
        return vehicle != null
                && passengerIndex(vehicle) == 0
                && !"cushion"
                        .equals(EntityTypeUtil.getKey(vehicle.type)
                                .getPath());
    }

    /**
     * The vehicle the server last seated the local player first on, while the client has not proven its add_entity;
     * else null. {@link #canClientEchoLocalAuthoritativeMoveVehiclePacket} needs the entity that proof adds.
     */
    public @Nullable Integer unprovenServerVehicleOfFirstPassenger() {
        Integer vehicle = serverPlayerVehicle;
        if (vehicle == null
                || serverPlayerVehiclePassengers == null
                || serverPlayerVehiclePassengers.length == 0
                || serverPlayerVehiclePassengers[0] != player.entityID
                || entities.getEntity(vehicle) != null) return null;
        TrackerData sent = entities.getTrackedEntity(vehicle);
        if (sent == null
                || (sent instanceof DisplayTracker display && display.getClientTickOrder() != 0L)
                || "cushion".equals(EntityTypeUtil.getKey(sent.getEntityType()).getPath())) return null;
        return vehicle;
    }

    /**
     * Whether the client must send ServerboundMoveVehiclePacket each tick for {@code vehicle}, the entity it rides.
     * LocalPlayer#sendChanges sends it when Entity#getRootVehicle is Entity#isLocalInstanceAuthoritative, which needs a
     * controlling passenger that is the local player; otherwise the passenger only sends its Rot. Every controller is
     * its vehicle's first passenger, so a vehicle that itself rides another entity never has the player controlling
     * the root. A pig or strider is controlled only while its rider holds the stick, which the client chooses, so
     * neither is ever required to.
     */
    public boolean mustEchoMoveVehicle(@Nullable PacketEntity vehicle) {
        return vehicle != null
                && vehicle.getRiding() == null
                && !isItemControlledVehicleType(vehicle)
                && canClientAuthoritativelyMoveVisibleRoot(vehicle);
    }

    /**
     * Whether the server applies a checked ServerboundMoveVehiclePacket to the client's {@code vehicle}.
     * ServerGamePacketListenerImpl#handleMoveVehicle moves
     * the player's Entity#getRootVehicle, whatever entity the packet was sent for, and only while its controlling
     * passenger is the player. As the server sent it, the player rides that vehicle first and the vehicle rides
     * nothing.
     */
    public boolean serverMovesVehicleFor(@Nullable PacketEntity vehicle) {
        return serverPlayerVehicle != null
                && vehicle != null
                && vehicle.getEntityId() == serverPlayerVehicle
                && serverPlayerVehiclePassengers != null
                && serverPlayerVehiclePassengers.length > 0
                && serverPlayerVehiclePassengers[0] == player.entityID
                && !ridesRemovedVehicle(vehicle)
                && !sentRiding.rides(serverPlayerVehicle);
    }

    /** Records a sent set_passengers, which the client applies once it answers the packet's proof. */
    public void onSentPassengers(int vehicleId, int[] passengers) {
        sentRiding.setPassengers(vehicleId, passengers);
    }

    /** Records the client discarding {@code entityId}: a sent remove_entities, or a new entity added under its ID. */
    public void onSentRemoval(int entityId) {
        sentRiding.remove(entityId);
    }

    /** A login or a level change: ClientLevel holds no entities, so no riding link survives. */
    public void clearSentRiding() {
        sentRiding.clear();
    }

    /**
     * Whether {@code entityId} rides another entity once the client has handled every packet sent so far, which is
     * when it handles the next one. ClientPacketListener#handleMoveVehicle only moves, and echoes, a player's
     * Entity#getRootVehicle, so it ignores a vehicle that rides another entity.
     */
    public boolean ridesAnotherEntityAsSent(int entityId) {
        return sentRiding.rides(entityId);
    }

    /**
     * The passengers {@code vehicleId} carries, in seat order, once the client has handled every packet sent so far;
     * null while it carries none.
     */
    public int[] passengersAsSent(int vehicleId) {
        return sentRiding.passengersOf(vehicleId);
    }

    /**
     * The vehicle {@code entityId} rides once the client has handled every packet sent so far; only meaningful while
     * {@link #ridesAnotherEntityAsSent} holds.
     */
    public int vehicleAsSent(int entityId) {
        return sentRiding.vehicleOf(entityId);
    }

    /** Entity#getRootVehicle of {@code entityId} once the client has handled every packet sent so far. */
    public int rootAsSent(int entityId) {
        return sentRiding.rootOf(entityId);
    }

    /**
     * Whether the local player is a passenger of {@code vehicleId} itself once the client has handled every packet
     * sent so far, which is when it handles the next one.
     */
    public boolean ridesAsSent(int vehicleId) {
        return sentRiding.ridesDirectly(player.entityID, vehicleId);
    }

    /**
     * The local player's Entity#getRootVehicle once the client has handled every packet sent so far, which is when it
     * handles the next one; null while it then rides nothing.
     */
    @Nullable
    public PacketEntity rootVehicleAsSent() {
        int root = sentRiding.rootOf(player.entityID);
        return root == player.entityID ? null : entities.getEntity(root);
    }

    private boolean canPossiblySwitchToItemControlThisClientTick(@Nullable PacketEntity vehicle) {
        if (vehicle == null || passengerIndex(vehicle) != 0 || !hasSaddle(vehicle)) {
            return false;
        }
        if (hasUnprovenCurrentTickItemControl(vehicle)) {
            return false;
        }
        if (vehicle.type == EntityTypeIds.PIG) {
            return player.getInventory()
                    .hasClientSelectableHandItem(ItemTypes.CARROT_ON_A_STICK);
        }
        if (vehicle.type == EntityTypeIds.STRIDER) {
            return player.getInventory()
                    .hasClientSelectableHandItem(ItemTypes.WARPED_FUNGUS_ON_A_STICK);
        }
        return false;
    }

    private boolean hasUnprovenCurrentTickItemControl(@Nullable PacketEntity vehicle) {
        return player.packetStateData.carriedItemChangedThisClientTick && isCurrentItemControlledVehicle(vehicle);
    }

    public boolean canLocalClientAuthoritativelyMoveMountedVehicle(@Nullable PacketEntity vehicle, int[] passengers) {
        return vehicle != null
                && passengers.length > 0
                && passengers[0] == player.entityID
                && canLocalClientAuthoritativelyMove(vehicle);
    }

    /**
     * The resync is a ClientboundMoveVehicle, which the client neither applies nor echoes for a stacked vehicle. A
     * Bedrock client keeps a vehicle it already predicts where it has it when its rider is taken off and put back, and
     * the server's position for that vehicle is only what the client reported earlier, so nothing places it.
     */
    public boolean shouldProtocolResyncOnMount(@Nullable PacketEntity vehicle, int[] passengers) {
        return canLocalClientAuthoritativelyMoveMountedVehicle(vehicle, passengers)
                && !ridesAnotherEntityAsSent(vehicle.getEntityId())
                && !(player.isBedrockMovement()
                        && vehicle
                                == BedrockVehicleControl
                                        .controlledVehicle(player));
    }

    public boolean hasClientObservedServerVehicle() {
        return serverPlayerVehicle != null
                && serverPlayerVehicleTransaction != null
                && player.lastTransactionReceived.get() >= serverPlayerVehicleTransaction;
    }

    public boolean hasPendingServerDismount() {
        return serverPlayerVehicle != null
                && serverPlayerVehiclePassengers == null
                && serverPlayerVehicleTransaction != null;
    }

    /** Whether the local player was last sent as the first passenger of {@code vehicleId}. */
    public boolean isServerPlayerFirstPassengerOf(int vehicleId) {
        return serverPlayerVehicle != null
                && serverPlayerVehicle == vehicleId
                && serverPlayerVehiclePassengers != null
                && serverPlayerVehiclePassengers.length > 0
                && serverPlayerVehiclePassengers[0] == player.entityID;
    }

    /** Whether the ping of the mount the server now has the player in follows the ping {@code transaction}. */
    public boolean seatedAgainAfter(int transaction) {
        return containsLocalPlayer(serverPlayerVehiclePassengers)
                && serverPlayerVehicleTransaction != null
                && serverPlayerVehicleTransaction > transaction;
    }

    /** Whether the server last seated the local player behind another passenger. */
    public boolean isServerSeatBehindAnother() {
        return containsLocalPlayer(serverPlayerVehiclePassengers) && serverPlayerVehiclePassengers[0] != player.entityID;
    }

    /** Whether {@code passengers} is the list the server last seated the player in on {@code vehicleId}. */
    public boolean isServerPassengerListOf(int vehicleId, int[] passengers) {
        return isServerPlayerPassengerOf(vehicleId) && Arrays.equals(serverPlayerVehiclePassengers, passengers);
    }

    public boolean isServerPlayerPassengerOf(int vehicleId) {
        return serverPlayerVehicle != null
                && serverPlayerVehicle == vehicleId
                && containsLocalPlayer(serverPlayerVehiclePassengers);
    }

    /**
     * Returns whether either Cult's immediate server timeline or its
     * transaction-delayed client timeline still has the local player mounted.
     *
     * <p>The server vehicle marker is installed before the client can process a
     * mount. Conversely, entity removal clears that marker immediately, unless
     * a sent dismount of that vehicle is still pending, while the compensated
     * passenger graph cannot be ejected until the trailing
     * transaction proves that the client processed the removal. Both sides of
     * that boundary must reject ordinary non-rotation player movement.</p>
     */
    public boolean hasPlayerPassengerState() {
        return entities.playerEntity.inVehicle()
                || containsLocalPlayer(serverPlayerVehiclePassengers)
                || hasPendingServerDismount();
    }

    /**
     * Whether the client is mounted or still awaiting its server dismount.
     * Before the client processes a mount, its movement is ordinary LocalPlayer#tick movement.
     */
    public boolean hasClientPlayerPassengerState() {
        return entities.playerEntity.inVehicle() || hasClientVisiblePendingDismount();
    }

    /**
     * Whether a server dismount is pending and the client has processed the mount it ends. Until
     * ClientPacketListener#handleSetEntityPassengersPacket mounts it, LocalPlayer#tick sends walking ticks, and the
     * mount's player_position, sent before its set_passengers, is answered as an ordinary teleport.
     */
    public boolean hasClientVisiblePendingDismount() {
        return hasPendingServerDismount()
                && (dismountedMountTransaction == null
                        || player.lastTransactionReceived.get() >= dismountedMountTransaction);
    }

    private boolean containsLocalPlayer(@Nullable int[] passengers) {
        if (passengers == null) return false;
        for (int passenger : passengers) {
            if (passenger == player.entityID) return true;
        }
        return false;
    }

    private static boolean containsId(@Nullable int[] passengers, int entityId) {
        if (passengers == null) return false;
        for (int passenger : passengers) {
            if (passenger == entityId) return true;
        }
        return false;
    }

    public void applyClientVisibleDismount() {
        PacketEntity previousRoot = entities.playerEntity.getRiding();
        entities.playerEntity.eject();
        clearServerVehicle();
        seedStartingVelocityIfRootChanged(previousRoot);
    }

    /**
     * A Bedrock client handles a teleport of itself on foot: it stops riding first, so its vehicle control ends at
     * the teleport while the server may still seat it, until a later passenger link seats it again.
     */
    public void applyClientTeleportDismount() {
        PacketEntity previousRoot = entities.playerEntity.getRiding();
        if (previousRoot == null) return;
        entities.playerEntity.eject();
        if (serverPlayerVehicle != null && serverPlayerVehicle == previousRoot.getEntityId()) clearServerVehicle();
        seedStartingVelocityIfRootChanged(previousRoot);
    }

    public int passengerIndex(PacketEntity vehicle) {
        if (serverPlayerVehicle != null
                && serverPlayerVehicle == vehicle.getEntityId()
                && serverPlayerVehiclePassengers != null) {
            for (int i = 0; i < serverPlayerVehiclePassengers.length; i++) {
                if (serverPlayerVehiclePassengers[i] == player.entityID) return i;
            }
            return -1;
        }
        return vehicle.passengers.indexOf(entities.playerEntity);
    }

    public boolean applyVehiclePassengers(int vehicleId, int[] passengerIds) {
        PacketEntity previousRoot = entities.playerEntity.getRiding();
        PacketEntity vehicle = entities.getEntity(vehicleId);
        if (vehicle == null) return false;
        // ClientPacketListener#handleSetEntityPassengersPacket moves no entity: a vehicle seated in a committed riding
        // tree keeps its seat, and so does every rider outside it, until their next Entity#rideTick.
        boolean vehicleSeated = !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && vehicle.getRiding() != null
                && !entities.isUntrackedRider(vehicle);
        List<PacketEntity> keptSeats = new ArrayList<>(0);
        for (PacketEntity passenger : vehicle.passengers) {
            if (!containsId(passengerIds, passenger.getEntityId())) entities.settleDroppedRider(passenger);
            else if (!player.isBedrockMovement() && passenger != entities.playerEntity) {
                // A lazy rider can become part of the local tree in this update. Its ordinary position readers
                // must then inherit the committed seat, rather than the spawn position its storage still holds.
                if (entities.isUntrackedRider(passenger)) {
                    passenger.setPassengerPosition(player, entities.currentMovementBox(passenger));
                }
                keptSeats.add(passenger);
            }
        }
        // The client ejects and relinks without moving retained riders. Preserve their lazy position and packet
        // interpolation too: our ordinary eject/mount paths discard those only when a rider changes vehicles.
        List<PacketEntity> previousPassengers = List.copyOf(vehicle.passengers);
        for (PacketEntity passenger : previousPassengers) {
            if (!keptSeats.contains(passenger)) passenger.eject();
        }
        for (int passengerId : passengerIds) {
            PacketEntity passenger = entities.getEntity(passengerId);
            if (passenger == null || passenger == vehicle) continue;
            // Entity#startRiding refuses a vehicle the passenger already rides or one that rides the passenger.
            if (passenger.getRiding() == vehicle || entities.ridesIndirectly(vehicle, passenger)) continue;
            boolean fromRidingNothing = passenger.getRiding() == null && !previousPassengers.contains(passenger);
            // Its stopRiding moves nothing on the client: a rider sent straight from another vehicle leaves it from
            // its last seat there, as when that vehicle's own set_passengers comes first.
            if (passenger.getRiding() != null) entities.settleIfUntrackedRider(passenger);
            passenger.mount(vehicle);
            passenger.onMounted(fromRidingNothing, player.packetStateData.acceptedClientTick);
            // Entity#startRiding moves nobody: the vehicle's next tick seats its new rider.
            if (!player.isBedrockMovement() && passenger != entities.playerEntity) keptSeats.add(passenger);
            // A boat retains its exact pre-mount position until Entity#rideTick ends.
            if (player.isBedrockMovement() || !passenger.isBoat()) passenger.markPositionInexact();
        }
        if (previousRoot == null && entities.playerEntity.getRiding() != null) entities.localPlayerMounted();
        else if (previousRoot != null && entities.playerEntity.getRiding() == null) entities.localPlayerDismounted();
        if (!keptSeats.isEmpty()) {
            vehicle.passengers.sort(Comparator.comparingInt(passenger -> {
                for (int i = 0; i < passengerIds.length; i++) {
                    if (passengerIds[i] == passenger.getEntityId()) return i;
                }
                return Integer.MAX_VALUE;
            }));
        }
        if (vehicleSeated) {
            entities.updatePassengerPositionsBelow(vehicle, keptSeats);
        } else {
            entities.updatePassengerPositions(keptSeats);
        }
        seedStartingVelocityIfRootChanged(previousRoot);
        if (player.isBedrockMovement() && previousRoot == null && !containsLocalPlayer(passengerIds)) {
            player.getSetbackTeleportUtil().vehicleTeleports().transferBedrockVehicleSetback(vehicleId);
        }
        return true;
    }

    void seedStartingVelocityIfRootChanged(@Nullable PacketEntity previousRoot) {
        PacketEntity currentRoot = entities.playerEntity.getRiding();
        if (sameRoot(previousRoot, currentRoot)) {
            return;
        }

        if (player.bedrockState != null) {
            player.bedrockState.movementCorrections.clear();
            player.checkManager
                    .getListener(BedrockMovement.class)
                    .onVehicleMountSwitch();
        }

        withheldRoot = null;
        player.getSetbackTeleportUtil().vehicleTeleports().forgetReportedPlace();
        boolean gotOff = previousRoot != null && currentRoot == null && isItemControlledVehicleType(previousRoot);
        if (gotOff && !player.isBedrockMovement())
            rootPaths.leave(previousRoot, () -> keepLeftRootVelocity(previousRoot));
        mountedRoot = currentRoot;
        mountedTick = player.packetStateData.acceptedClientTick;
        couldSteerAtMount = freeHandOnFoot
                && previousRoot == null
                && isItemControlledVehicleType(currentRoot)
                && canPossiblySwitchToItemControlThisClientTick(currentRoot);
        markVehicleSwitchBufferWindow(currentRoot == null ? previousRoot : currentRoot);
        keepLeftRootVelocity(previousRoot);
        SimulationProcessor simulation = player.checkManager.getSimulationProcessor();
        // The left root keeps the charged part with the velocity it leaves with; any other velocity it holds has none.
        if (previousRoot != null)
            previousRoot.reportedDeltaMovement =
                    simulation.getValidPlayerStartingVels().contains(previousRoot.deltaMovement)
                            ? simulation.getCarriedDifference()
                            : Vec3.ZERO;
        if (currentRoot == null) simulation.seedStartingVelocity(entities.playerEntity.deltaMovement);
        else seedMountedRoot(currentRoot);
        if (!gotOff) rootPaths.mount(currentRoot, () -> seedMountedRoot(currentRoot));
        if (player.isBedrockMovement() && previousRoot != null && currentRoot == null) {
            player.getSetbackTeleportUtil()
                    .vehicleTeleports()
                    .transferBedrockVehicleSetback(previousRoot.getEntityId());
        }
    }

    private void seedMountedRoot(PacketEntity root) {
        player.checkManager
                .getSimulationProcessor()
                .seedStartingVelocities(List.of(root.deltaMovement), root.reportedDeltaMovement);
    }

    /** The client tick of {@code entity} outside any riding tree, on the other states its last rider left it in. */
    public void tickLeftRootStates(PacketEntity entity) {
        if (entity != rootPaths.left()) return;
        rootPaths.tickLeft(entity, () -> {
            ((PacketEntityRideable) entity).baseTickAndInterpolate(player);
            tickRemoteLivingVelocity(entity);
        });
    }

    /** The root the local player got off while it can be in other states. */
    public @Nullable PacketEntity leftRoot() {
        return rootPaths.left();
    }

    /**
     * While the player rides a living root, the simulation's starting velocities are that root's delta movement.
     * Entity#removeVehicle and Entity#removePassenger leave the vehicle's delta movement alone, so the root keeps the
     * velocity its last tick left; its own aiStep damps it from there, and a later mount starts from it.
     */
    private void keepLeftRootVelocity(@Nullable PacketEntity previousRoot) {
        if (previousRoot == null
                || player.isBedrockMovement()
                || !previousRoot.isLivingEntity()
                || player.getClientVersion().isOlderThan(ClientVersion.V_1_21_11)) return;
        Vec3 unique = null;
        for (Vec3 velocity : player.checkManager.getSimulationProcessor().getValidPlayerStartingVels()) {
            if (unique != null && !unique.equals(velocity)) return;
            unique = velocity;
        }
        if (unique != null) previousRoot.deltaMovement = unique;
    }

    private void markVehicleSwitchBufferWindow(@Nullable PacketEntity vehicle) {
        lastVehicleSwitchClientTick = player.packetStateData.acceptedClientTick;
        lastVehicleSwitchBufferVehicleId = vehicle == null ? null : vehicle.getEntityId();
        resetVehicleSwitchBufferTickSpend();
    }

    private boolean isVehicleSwitchBufferActive() {
        int currentTick = player.packetStateData.acceptedClientTick;
        return lastVehicleSwitchClientTick != Integer.MIN_VALUE
                && currentTick - lastVehicleSwitchClientTick < VEHICLE_SWITCH_BUFFER_CLIENT_TICKS;
    }

    private void refillVehicleSwitchBuffer(PredictionResult result) {
        if (lastVehicleSwitchBufferRefillPrediction == result) {
            return;
        }

        lastVehicleSwitchBufferRefillPrediction = result;
        vehicleSwitchBuffer =
                Math.min(VEHICLE_SWITCH_BUFFER_MAX, vehicleSwitchBuffer + VEHICLE_SWITCH_BUFFER_REFILL_PER_PREDICTION);
    }

    private boolean wouldFlagPrediction(PredictionResult result) {
        return !result.isExempt()
                && (result.getFlagSeverity() > 0.0D || !result.getFlags().isEmpty());
    }

    private void resetVehicleSwitchBufferTickSpend() {
        int currentTick = player.packetStateData.acceptedClientTick;
        if (lastVehicleSwitchBufferSpendClientTick != currentTick) {
            lastVehicleSwitchBufferSpendClientTick = currentTick;
            vehicleSwitchBufferSpentThisClientTick = 0.0D;
        }
    }

    private double vehicleSwitchBufferOffset(PredictionResult result) {
        PacketEntity vehicle = result.getSimulationContext() == null
                ? null
                : result.getSimulationContext().getVehicle();
        if (isItemControlledVehicleType(vehicle) && result.getValidMovements() != null) {
            return result.getTarget()
                    .subtract(result.getAcceptedClosestToTarget())
                    .length();
        }
        return result.getOffset();
    }

    private String formatDebug(double value) {
        return "[" + NumFormatter.formatNumberDebug(value) + "]";
    }

    @Nullable
    private Vec3 currentExactServerControlledPosition(PacketEntity vehicle) {
        if (vehicle.clientPhysicalPosition != null && vehicle.clientPhysicalPositionExact) {
            return vehicle.clientPhysicalPosition;
        }
        if (!hasActiveInterpolationTarget(vehicle)) {
            return vehicle.desyncClientPos;
        }
        return null;
    }

    private boolean sameRoot(@Nullable PacketEntity previousRoot, @Nullable PacketEntity currentRoot) {
        if (previousRoot == null || currentRoot == null) {
            return previousRoot == currentRoot;
        }

        return previousRoot.getEntityId() == currentRoot.getEntityId();
    }

    @Nullable
    private PacketEntity possibleItemControlledVehicle() {
        PacketEntity vehicle = entities.playerEntity.getRiding();
        if (vehicle == null && serverPlayerVehicle != null) vehicle = entities.getEntity(serverPlayerVehicle);
        return isItemControlledVehicleType(vehicle) ? vehicle : null;
    }

    private boolean isCurrentItemControlledVehicle(@Nullable PacketEntity vehicle) {
        return isItemControlledVehicleType(vehicle) && passengerIndex(vehicle) == 0;
    }

    private boolean isItemControlledVehicleType(@Nullable PacketEntity vehicle) {
        return vehicle != null && (vehicle.type == EntityTypeIds.PIG || vehicle.type == EntityTypeIds.STRIDER);
    }

    /** Whether the client seated the player on {@code vehicle}, which an item steers, since its last tick. */
    private boolean mountedSinceTick(PacketEntity vehicle) {
        return mountedRoot == vehicle
                && mountedTick == player.packetStateData.acceptedClientTick
                && isItemControlledVehicleType(vehicle)
                && !player.isBedrockMovement()
                && !player.packetStateData.carriedItemClaimedThisClientTick
                && !player.packetStateData.receivedMovementThisClientTick;
    }

    /**
     * On foot Minecraft#handleKeybinds can take the stick after the slot claim. ClientPacketListener then ignores
     * a sync of the newly controlled root even if the wheel switches back before MultiPlayerGameMode#tick.
     * Only the first tick can start with this hand. Later ticks have the previous root's control decision.
     */
    private boolean couldSteerBeforeTick(PacketEntity vehicle) {
        return couldSteerAtMount && mountedRoot == vehicle && mountedTick == player.packetStateData.acceptedClientTick;
    }

    /** Whether {@code vehicle} is a root the local player steers with the item it holds. */
    public boolean isSteeredWithItem(PacketEntity vehicle) {
        return isItemControlledVehicleType(vehicle)
                && !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2)
                && hasSaddle(vehicle)
                && vehicle.riding == null
                && vehicle.passengers.indexOf(entities.playerEntity) == 0;
    }

    /**
     * Applies a movement packet the client handled to {@code vehicle} with {@code apply}. Between two client ticks the
     * rider can have changed the held item of a pig or strider before or after it, so the other outcome is kept too:
     * {@code replay} applies the packet to a state of {@code vehicle} alone and leaves its riders where they are.
     */
    public void handleRootMovement(PacketEntity vehicle, Runnable apply, Runnable replay) {
        boolean betweenTicks = itemControlRoot == vehicle
                        && itemControlDecisionTick == player.packetStateData.acceptedClientTick - 1
                        && itemControlDecisionHolds()
                || mountedSinceTick(vehicle);
        if (canClientAuthoritativelyMoveVisibleRoot(vehicle)) {
            apply.run();
            if (betweenTicks) rootPaths.leftOut(vehicle, () -> applyToUncontrolled(replay));
            return;
        }
        if (betweenTicks) rootPaths.beforeApplied(vehicle);
        apply.run();
        rootPaths.applied(vehicle, () -> applyToUncontrolled(replay));
    }

    /** Whether {@link #replayOnOtherRootStates} has a state of {@code vehicle} to run on. */
    public boolean hasOtherRootStates(PacketEntity vehicle) {
        return rootPaths.hasOthers(vehicle);
    }

    /** Runs {@code replay}, which the client does to {@code vehicle} whoever steers it, on each of its other states. */
    public void replayOnOtherRootStates(PacketEntity vehicle, Runnable replay) {
        rootPaths.always(vehicle, replay);
    }

    private void applyToUncontrolled(Runnable replay) {
        handlesAsUncontrolled = true;
        try {
            replay.run();
        } finally {
            handlesAsUncontrolled = false;
        }
    }

    /**
     * Before {@code vehicle}'s first tick move is judged: leaves it in the state whose travel makes that move, when the
     * order in which the client handled the server's movement and changed the held item left more than one.
     */
    public void settleRootPaths(PacketEntity vehicle, Vec3 to, boolean onGround, float yaw, float pitch) {
        if (!isItemControlledVehicleType(vehicle)) return;
        boolean playerOnGround = player.onGround;
        try {
            rootPaths.settle(
                    vehicle,
                    holdsSteeringItem(vehicle) || couldSteerBeforeTick(vehicle),
                    new SteeredTravel(to, onGround, yaw, pitch));
        } finally {
            player.onGround = playerOnGround;
        }
    }

    /**
     * Runs the tick of a move an unanswered correction withholds from the server: the client ticked {@code vehicle}
     * before ClientPacketListener#handleMoveVehicle, which leaves it on its path when the correction names the path's
     * target. A move its travel does not make leaves it where the path's step put it.
     */
    public boolean runWithheldTick(PacketEntity vehicle, Vec3 to, boolean onGround, float yaw, float pitch) {
        if (!isItemControlledVehicleType(vehicle)) return false;
        settleRootPaths(vehicle, to, onGround, yaw, pitch);
        boolean playerOnGround = player.onGround;
        try {
            var travel = new SteeredTravel(to, onGround, yaw, pitch);
            if (!travel.explains(vehicle)) return false;
            travel.finish(vehicle);
            return true;
        } finally {
            player.onGround = playerOnGround;
        }
    }

    /** The controlled tick that ends with the root reporting {@code to}. */
    private final class SteeredTravel implements ClientRootPaths.Travel {
        private final SimulationProcessor simulation = player.checkManager.getSimulationProcessor();
        private final Vec3 to;
        private final boolean onGround;
        private final float yaw;
        private final float pitch;
        private Vec3 from;
        private PredictionResult travel;

        private SteeredTravel(Vec3 to, boolean onGround, float yaw, float pitch) {
            this.to = to;
            this.onGround = onGround;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        @Override
        public boolean explains(PacketEntity root) {
            ((PacketEntityRideable) root).baseTickAndInterpolate(player);
            from = root.clientPhysicalPosition;
            if (from == null) return false;
            player.onGround = root.onGround;
            player.packetStateData.vehicleMovementStartOnGround = root.onGround;
            travel = simulation.probeVehicleMove(
                    from, to, controlledTravelYaw(root, yaw), controlledTravelPitch(root, pitch));
            return simulation.explainsVehicleMove(travel, onGround);
        }

        @Override
        public boolean reportsTarget(PacketEntity root) {
            return travel.getJavaReportedMovement() != null;
        }

        @Override
        public void finish(PacketEntity root) {
            boolean ground = groundAfter(root);
            simulation.commitProbe(travel, to.subtract(from), ground);
            Vec3 end = from.add(travel.getAcceptedClosestToTarget()
                    .multiply(travel.getSimulationContext().getLastStuckSpeed()));
            root.moveLocallyControlledRoot(
                    end,
                    GetBoundingBox.getPacketEntityBoundingBox(player, end.x, end.y, end.z, root),
                    controlledTravelYaw(root, yaw),
                    controlledTravelPitch(root, pitch));
            root.onGround = ground;
        }

        /** Through 1.21.3 ServerboundMoveVehiclePacket carries no ground, so the root keeps the one its move set. */
        private boolean groundAfter(PacketEntity root) {
            if (player.packetStateData.vehicleMovementOnGroundPresent) return onGround;
            Boolean moved = JavaRootGround.after(player, travel);
            return moved == null ? root.onGround : moved;
        }
    }

    /** Call when the client claims a slot. */
    public void onSlotClaimed() {
        if (handSettled || steeredWithItem) impossibleClaim = true;
        if (!slotClaimed) {
            firstClaimed = player.getInventory().getClientSelectedHeldItem().getItem();
            firstClaimedTick = player.packetStateData.acceptedClientTick;
        }
        // MultiPlayerGameMode#tick claims one slot; only an attack or a use, after the hotbar keys, claims another.
        handSettled |= slotClaimed;
        slotClaimed = true;
        correctWhatFollowsTheMove();
    }

    /** Call when the client sends an action before which MultiPlayerGameMode#ensureHasSentCarriedItem claims its slot. */
    public void onSlotUsed() {
        handSettled = true;
        correctWhatFollowsTheMove();
    }

    /** MultiPlayerGameMode#startDestroyBlock and #stopDestroyBlock claim no slot. */
    static boolean usesSlot(PlayerAction action) {
        return action == PlayerAction.RELEASE_USE_ITEM
                || action == PlayerAction.STAB
                || action == PlayerAction.STOP_DESTROY_BLOCK;
    }

    /** Call for a cancelled {@code packet}: the client claims a slot with every action it sends. */
    public void onEarlyCancel(Object packet) {
        if (packet instanceof ServerboundSetCarriedItem) onSlotClaimed();
        else if (packet instanceof ServerboundInteract
                || packet instanceof ServerboundUseItem
                || packet instanceof ServerboundUseItemOn
                || packet instanceof ServerboundPlayerAction action && usesSlot(action.action())) onSlotUsed();
    }

    /** Minecraft#tick runs handleKeybinds, with every claim and action, before the entities' tick that moves the mount. */
    private void correctWhatFollowsTheMove() {
        if (steeredWithItem) player.getSetbackTeleportUtil().executeForceResync("slot used after the mount moved");
    }

    /** Call when a client tick ended. */
    public void tickEnded() {
        freeHandOnFoot = !player.isBedrockMovement() && !handSettled && entities.playerEntity.getRiding() == null;
        slotClaimed = handSettled = steeredWithItem = impossibleClaim = false;
    }

    /**
     * Whether the client can have steered {@code vehicle} with the move at hand. The wheel turns between two ticks and
     * Minecraft#handleKeybinds selects a slot after MultiPlayerGameMode#tick claimed one, so a rider can steer any
     * number of ticks with an item no claimed slot holds. An attack or a use claims the slot after the hotbar keys, and
     * nothing claims one after the entities' tick.
     */
    public boolean steersWithItem(PacketEntity vehicle) {
        if (player.isBedrockMovement()
                || !isItemControlledVehicleType(vehicle)
                || player.getInventory().getOffHand().getItem() == steeringItem(vehicle)) return true;
        steeredWithItem = true;
        return !impossibleClaim
                && (holdsSteeringItem(vehicle)
                        || !handSettled && player.getInventory().hasClientSelectableHandItem(steeringItem(vehicle)));
    }

    private static ItemDefinition steeringItem(PacketEntity vehicle) {
        return vehicle.type == EntityTypeIds.PIG
                ? ItemTypes.CARROT_ON_A_STICK
                : ItemTypes.WARPED_FUNGUS_ON_A_STICK;
    }

    /**
     * Whether the hand MultiPlayerGameMode#tick last reported steers {@code vehicle}: once the tick's movement arrives,
     * the hand its client tick began with, since a tick that begins with another hand reports it first.
     */
    private boolean holdsSteeringItem(PacketEntity vehicle) {
        return player.getInventory().hasClientSelectedHandItem(steeringItem(vehicle));
    }

    /** Whether the hand this client tick began with steers {@code vehicle}: MultiPlayerGameMode#tick claims it first. */
    private boolean beganSteering(PacketEntity vehicle) {
        return firstClaimedTick == player.packetStateData.acceptedClientTick
                ? firstClaimed == steeringItem(vehicle)
                : holdsSteeringItem(vehicle);
    }

    /**
     * Whether the last tick-end control decision still names the item the client holds. It holds at that tick end and
     * for the packets the client handles before its next tick: Minecraft#runTick runs ClientPacketListener before
     * Minecraft#tick, whose MultiPlayerGameMode#tick reports a changed slot first. That claim, the tick's movement or
     * a server change to the hands ({@link #onServerHandChange()}) ends it.
     */
    private boolean itemControlDecisionHolds() {
        int tick = player.packetStateData.acceptedClientTick;
        return itemControlDecisionTick == tick
                || itemControlDecisionTick == tick - 1
                        && !player.packetStateData.carriedItemClaimedThisClientTick
                        && !player.packetStateData.receivedMovementThisClientTick;
    }

    /**
     * Call when a handled server packet sets the selected slot or changes the item in either hand. The client applies
     * it as it handles the packet (ClientPacketListener#handleSetHeldSlot, #handleContainerSetSlot,
     * #handleContainerContent, #handleSetPlayerInventory, #handleSetEquipment), and Pig and
     * Strider#getControllingPassenger read Player#isHolding again for each later entity packet. The tick-end decision
     * no longer names the held item, so the current hands decide until the next tick end.
     */
    public void onServerHandChange() {
        freeHandOnFoot = false;
        itemControlRoot = null;
    }

    private boolean canLocalClientAuthoritativelyMove(PacketEntity vehicle) {
        if (handlesAsUncontrolled) return false;
        if (!player.isBedrockMovement() && isItemControlledVehicleType(vehicle)) {
            if (player.packetStateData.clientTickVehicleMoveThisClientTick
                    || player.packetStateData.isVehicleMovementFromClientTick()) return hasSaddle(vehicle);
            if (itemControlRoot == vehicle && itemControlDecisionHolds())
                return hasSaddle(vehicle) && itemControlDecision;
        }
        if ("cushion"
                .equals(EntityTypeUtil.getKey(vehicle.type)
                        .getPath())) return false;
        if (vehicle.type == EntityTypeIds.PIG) {
            return hasSaddle(vehicle)
                    && player.getInventory()
                            .hasClientSelectedHandItem(ItemTypes.CARROT_ON_A_STICK);
        }
        if (vehicle.type == EntityTypeIds.STRIDER) {
            return hasSaddle(vehicle)
                    && player.getInventory()
                            .hasClientSelectedHandItem(
                                    ItemTypes.WARPED_FUNGUS_ON_A_STICK);
        }
        if (vehicle instanceof PacketEntityHorse horse) return horse.hasSaddle;
        if (vehicle instanceof PacketEntityNautilus nautilus) return nautilus.hasSaddle;
        if (vehicle instanceof PacketEntityHappyGhast happyGhast)
            return happyGhast.isWearingBodyArmor() && !happyGhast.staysStill;
        // Callers check the controlling passenger, using the incoming list for a mount.
        // AbstractBoat is the only other getControllingPassenger override that can return
        // a player; Entity#getControllingPassenger (e.g. minecarts) and Mob's return no player.
        return EntityTypeUtil.isBoat(vehicle.type);
    }

    private boolean hasSaddle(PacketEntity vehicle) {
        return vehicle instanceof PacketEntityRideable rideable && rideable.hasSaddle;
    }

    private boolean hasActiveInterpolationTarget(PacketEntity vehicle) {
        return vehicle.newPacketLocation != null && vehicle.newPacketLocation.hasActiveInterpolationTarget();
    }
}
