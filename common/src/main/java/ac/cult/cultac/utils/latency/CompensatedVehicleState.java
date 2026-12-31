package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.data.ItemDefinition;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVehiclePredictionState;
import ac.cult.cultac.bedrock.prediction.state.BedrockHorseProperties;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.BoatTransform;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.MovementTrace;
import ac.cult.cultac.manager.player.setback.VehicleTeleportTracker;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.NumFormatter;
import ac.cult.cultac.utils.anticheat.StringReturner;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.DisplayTracker;
import ac.cult.cultac.utils.data.PacketStateData;
import ac.cult.cultac.utils.data.RidingJumpCharge;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.data.packetentity.ItemSteeredRootStates;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.data.packetentity.PacketEntityRideable;
import ac.cult.cultac.utils.data.packetentity.PacketEntityTrackXRot;
import ac.cult.cultac.utils.debug.Debuggable;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.WaterCurrent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import org.jetbrains.annotations.Nullable;

public final class CompensatedVehicleState implements Debuggable {
    private static final String DEBUG_NAME = "Buffer";
    private static final int VEHICLE_SWITCH_BUFFER_CLIENT_TICKS = 5;
    /** Java clients move in doubles, so the state that made an own move leaves no more than this. */
    private static final double OWN_MOVE_EPSILON = 1.0E-5D;
    private static final double VEHICLE_SWITCH_BUFFER_MAX = 0.20D;
    private static final double VEHICLE_SWITCH_BUFFER_REFILL_PER_PREDICTION = 0.01D;
    private static final double VEHICLE_SWITCH_BUFFER_MAX_PER_CLIENT_TICK = 0.05D;
    private static final double VEHICLE_SWITCH_BUFFER_EPSILON = 1.0E-9D;
    private static final double SADDLE_HAND_OVER_REPORT_EPSILON = 1.0E-6D;
    /** One second of moves, whatever latency the client's answers claim. */
    private static final int MAX_REMOVED_VEHICLE_MOVES = 20;

    private final CultPlayer player;
    private final CompensatedEntities entities;
    private final SimpleCollisionBox pushBox = new SimpleCollisionBox();
    private final SimpleCollisionBox pushOtherBox = new SimpleCollisionBox();
    /** The riding links as sent, with the proof of each change, for {@link #ridingChangeUnanswered}. */
    private final SentRidingGraph sentRiding = new SentRidingGraph(true);

    private double vehicleSwitchBuffer;
    private double vehicleSwitchBufferSpentThisClientTick;
    private int lastVehicleSwitchClientTick = Integer.MIN_VALUE;
    private int lastVehicleSwitchBufferSpendClientTick = Integer.MIN_VALUE;

    @Nullable
    private Integer lastVehicleSwitchBufferVehicleId;

    @Nullable
    private PredictionResult lastVehicleSwitchBufferRefillPrediction;

    @Nullable
    private Integer saddleHandOverVehicleId;

    private int saddleHandOverLastClientTick;
    private int saddleHandOverTravelClientTick = Integer.MIN_VALUE;

    @Nullable
    private Vec3 saddleHandOverTravel;

    @Nullable
    private Vec3 saddleHandOverPhysicalEnd;

    private float saddleHandOverBoatYaw = Float.NaN;

    @Nullable
    public Integer serverPlayerVehicle;

    @Nullable
    public int[] serverPlayerVehiclePassengers;

    @Nullable
    public Integer serverPlayerVehicleTransaction;

    @Nullable
    private Integer removedVehicleId;

    private int removedVehicleTransaction;

    /** The judged moves the client may still send of {@link #removedVehicleId}. */
    private int removedVehicleMovesLeft;

    /** Counts the sent mounts and dismounts of the local player; see {@link #serverVehicleSends()}. */
    private int serverVehicleSends;

    /** The pig or strider the last ended client tick rode, whether that tick steered it, and its number. */
    @Nullable
    private PacketEntity itemSteerRoot;

    private boolean itemSteered;
    private int itemSteerTick = Integer.MIN_VALUE;
    private final ItemSteeredRootStates itemSteeredStates;
    /** Whether the slot at the last client tick's end can hold its steering item, by the claimed one while riding. */
    private boolean itemClaimed;
    /** Whether any slot claimed in this client tick does. */
    private boolean itemClaimedThisTick;
    /** Whether this client tick sent a move of the mount, and whether every one of them could steer it. */
    private boolean itemMoved;

    private boolean itemMovesSteer = true;

    /** Whether this client tick claimed a slot, and whether that slot stays the hand's until the tick ends. */
    private boolean slotClaimed;

    private boolean handSettled;
    /** Whether this client tick steered a mount without the item in the off hand. */
    private boolean steeredWithMainHand;
    /** Whether this client tick claimed a slot where the client claims none. */
    private boolean impossibleClaim;

    @Nullable
    private Integer dismountedMountTransaction;

    private int airborneVehicle = Integer.MIN_VALUE;

    CompensatedVehicleState(CultPlayer player, CompensatedEntities entities) {
        this.player = player;
        this.entities = entities;
        this.itemSteeredStates = new ItemSteeredRootStates(player);
    }

    public ItemSteeredRootStates itemSteeredStates() {
        return itemSteeredStates;
    }

    @Override
    public String debugName() {
        return DEBUG_NAME;
    }

    @Override
    public void debug(StringReturner details) {
        ac.cult.cultac.checks.impl.prediction.DebugHandler debugHandler =
                player.checkManager == null ? null : player.checkManager.getDebugHandler();
        if (debugHandler != null) {
            debugHandler.relayDebug(debugName(), details);
        }
    }

    public void onClientTickEnd() {
        endUncontrolledRootTick(getVelocityMovementVehicle());
        entities.updatePassengerPositions();
    }

    /** Ends the client tick of a root the client does not move, after its interpolation step and its currents. */
    void endUncontrolledRootTick(@Nullable PacketEntity root) {
        settleUncontrolledRoot(root);
        if (decaysAsUncontrolledRoot(root)) {
            decayUncontrolledRootVelocity(root);
        }
        itemSteeredStates.ticked(root);
    }

    /**
     * A root the client does not move rests on its tracked server position once its interpolation has ended. A pig or
     * strider stays where the last tick that steered it left it until a server move takes it on.
     */
    private void settleUncontrolledRoot(@Nullable PacketEntity root) {
        if (player.isBedrockMovement()
                || root == null
                || isItemControlledVehicleType(root)
                || clientTicksOwnRoot(root)
                || canServerPlayerVehicleBeLocalAuthoritative()
                || hasActiveInterpolationTarget(root)) return;
        snapToTrackedServerPosition(root);
        root.hangRestingBat(player);
    }

    /**
     * Pig and Strider#getControllingPassenger read the item the rider holds when the client ticks them, and
     * LocalPlayer#sendChanges sends a MoveVehicle in exactly the ticks that steer. The slot follows only with the next
     * tick's MultiPlayerGameMode#tick, so the tick's own packets decide, not the slot sent so far. Call at a client
     * tick's end before its entities are ticked.
     */
    public void recordItemSteering() {
        // The server can have seated the rider before the client handles it.
        PacketEntity riding = entities.playerEntity.getRiding();
        PacketEntity root = getVelocityMovementVehicle() == riding ? riding : null;
        itemSteerRoot = !player.isBedrockMovement() && isItemControlledVehicleType(root) ? root : null;
        if (itemSteerRoot == null) {
            if (root != null) itemSteeredStates.clear();
            startItemTick();
            return;
        }
        boolean eitherHand = mayHaveHeldSteeringItem(root);
        itemSteered = player.packetStateData.clientTickVehicleMoveThisClientTick && itemMoved && itemMovesSteer;
        itemClaimed = holdsSteeringItem(root);
        startItemTick();
        itemSteerTick = player.packetStateData.acceptedClientTick;
        if (!itemSteered) itemSteeredStates.tick(root, eitherHand, () -> tickUnsteeredRoot(root));
    }

    /** The client tick of {@code entity} outside any riding tree, on the other states its last rider left it in. */
    public void tickLeftRootStates(PacketEntity entity) {
        if (!itemSteeredStates.leftBy(entity)) return;
        itemSteeredStates.tickLeft(entity, () -> {
            stepAndPush(entity);
            tickRemoteLivingVelocity(entity);
        });
    }

    private void tickUnsteeredRoot(PacketEntity root) {
        stepAndPush(root);
        decayUncontrolledRootVelocity(root);
    }

    private void stepAndPush(PacketEntity mount) {
        mount.recordAiStepInterpolation();
        Vec3 beforeStep = mount.clientPhysicalPositionExact ? mount.clientPhysicalPosition : null;
        mount.onMovement(player, true);
        pushUnsteeredMountByCurrents(mount, beforeStep);
    }

    private void startItemTick() {
        itemClaimedThisTick = false;
        itemMoved = false;
        itemMovesSteer = true;
    }

    /** Call when the client claims a slot: a tick can claim one at its start and another for an attack or a use. */
    public void onSlotClaimed() {
        PacketEntity root = getVelocityMovementVehicle();
        if (isItemControlledVehicleType(root)) itemClaimedThisTick |= holdsSteeringItem(root);
        if (!settlesHandInTick()) return;
        if (handSettled || steeredWithMainHand) impossibleClaim = true;
        // MultiPlayerGameMode#tick claims one slot; only an attack or a use, after the hotbar keys, claims another.
        handSettled |= slotClaimed;
        slotClaimed = true;
        correctWhatFollowsTheMove();
    }

    /**
     * Call for every packet received. MultiPlayerGameMode#ensureHasSentCarriedItem claims the slot before an attack, a
     * use, a release and the end of a dig. #startDestroyBlock and #stopDestroyBlock claim none.
     */
    public void onActionReceived(Object packet) {
        boolean claims = packet instanceof ServerboundInteract
                || packet instanceof ServerboundUseItem
                || packet instanceof ServerboundUseItemOn
                || packet instanceof ServerboundPlayerAction dig
                        && (dig.action() == PlayerAction.RELEASE_USE_ITEM
                                || dig.action() == PlayerAction.STAB
                                || dig.action() == PlayerAction.STOP_DESTROY_BLOCK);
        if (!claims || !settlesHandInTick()) return;
        handSettled = true;
        correctWhatFollowsTheMove();
    }

    /** Minecraft#tick runs handleKeybinds, with each claim and action, before the entities' tick moves the mount. */
    private void correctWhatFollowsTheMove() {
        if (steeredWithMainHand) player.getSetbackTeleportUtil().executeForceResync("slot used after the mount moved");
    }

    /** Whether the client's own packets end its ticks and nothing but hotbar keys changes the slot within one. */
    private boolean settlesHandInTick() {
        return !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_4);
    }

    /** Call when a client tick ended, also when a timer rejects its end. */
    public void onSlotTickEnd() {
        slotClaimed = false;
        handSettled = false;
        steeredWithMainHand = false;
        impossibleClaim = false;
    }

    /** Whether the rider may have held the item of {@code root} between the last client tick and this one. */
    private boolean mayHaveHeldSteeringItem(PacketEntity root) {
        return itemSteered || itemClaimed || itemClaimedThisTick || holdsSteeringItem(root);
    }

    /** Whether a client tick can send the move of {@code root} it sent; call once for each such move. */
    public boolean steersWithItem(PacketEntity root) {
        if (!isItemControlledVehicleType(root) || player.isBedrockMovement()) return true;
        boolean steers = maySteerWithItem(root);
        itemMoved = true;
        itemMovesSteer &= steers;
        return steers;
    }

    /**
     * Whether the client can have steered {@code root} with the move at hand. Minecraft#handleKeybinds selects a slot
     * after MultiPlayerGameMode#tick claimed one. An attack or a use claims the slot after the hotbar keys, and nothing
     * claims one after the entities' tick.
     */
    private boolean maySteerWithItem(PacketEntity root) {
        if (player.getInventory().getOffHand().getItem() == steeringItem(root)) return true;
        steeredWithMainHand = true;
        return !impossibleClaim && (holdsSteeringItem(root) || !handSettled && canHoldSteeringItem(root));
    }

    private static ItemDefinition steeringItem(PacketEntity root) {
        return root.type == EntityTypeIds.PIG
                ? ac.cult.cultac.utils.inventory.ItemTypes.CARROT_ON_A_STICK
                : ac.cult.cultac.utils.inventory.ItemTypes.WARPED_FUNGUS_ON_A_STICK;
    }

    private boolean holdsSteeringItem(PacketEntity root) {
        return player.getInventory().hasClientSelectedHandItem(steeringItem(root));
    }

    /**
     * Whether the last ended tick still tells who steers {@code vehicle}: at its end, and for the packets the client
     * handles before its next tick, until that tick claims a slot or moves or the server changes the hands.
     */
    private boolean itemSteeringHolds(PacketEntity vehicle) {
        PacketStateData state = player.packetStateData;
        return itemSteerRoot == vehicle
                && (itemSteerTick == state.acceptedClientTick
                        || itemSteerTick == state.acceptedClientTick - 1
                                && !state.carriedItemClaimedThisClientTick
                                && !state.receivedMovementThisClientTick);
    }

    /** Call when a server packet the client handled changes its selected slot or a hand: the hands decide again. */
    public void onServerHandChange() {
        itemSteerRoot = null;
    }

    /**
     * Call before a client tick's move of {@code root}. A pig or strider whose rider takes the item back in hand goes
     * on along the server path it followed meanwhile, as a mount saddled on its way does.
     */
    public void onControlledTickMove(PacketEntity root, Vec3 report, boolean onGround, float yaw, float pitch) {
        if (player.isBedrockMovement() || !isItemControlledVehicleType(root)) return;
        player.checkManager.getSimulationProcessor().endUnsentPositions();
        boolean eitherHand = mayHaveHeldSteeringItem(root);
        itemSteeredStates.settle(root, eitherHand, new ItemSteeredTravel(report, onGround, yaw, pitch));
        startSaddleHandOver(root);
    }

    /**
     * Call after {@link #onControlledTickMove} and the path's step for a tick whose move an unanswered correction
     * withholds. ClientPacketListener#handleMoveVehicle leaves the ground such ticks end with, and leaves a root on its
     * path, with their travel, when the correction names the path's target. A root that did not make the move stays, as
     * the correction places it. The ground a move claims has to be under the engine's root before the tick or after
     * it.
     */
    public void endWithheldTick(PacketEntity root, Vec3 report, boolean claimsGround, float yaw, float pitch) {
        SimulationProcessor simulation = player.checkManager.getSimulationProcessor();
        Vec3 from = root.clientPhysicalPosition;
        ItemSteeredTravel travel = new ItemSteeredTravel(report, claimsGround, yaw, pitch);
        boolean made = travel.sends(root);
        boolean onGround = claimsGround
                && (root.onGround
                        || simulation.standsOnBlock(root, from)
                        || made
                                && simulation.standsOnBlock(
                                        root, simulation.hiddenTravelEnd(from, report, travel.yaw(root), pitch)));
        if (made) new ItemSteeredTravel(report, onGround, yaw, pitch).finish(root);
        else setServerGround(root, onGround);
    }

    /** The tick a pig's or strider's rider sends {@code report} for, from each state the root can be in. */
    private final class ItemSteeredTravel implements ItemSteeredRootStates.Travel {
        private final Vec3 report;
        private final boolean onGround;
        private final float yaw;
        private final float pitch;

        private ItemSteeredTravel(Vec3 report, boolean onGround, float yaw, float pitch) {
            this.report = report;
            this.onGround = onGround;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        /** Pig and Strider#tickRidden turn the root to the rider, while a move on a path names the path's rotation. */
        private float yaw(PacketEntity root) {
            return hasActiveServerPath(root) ? player.xRot : yaw;
        }

        @Override
        public boolean makes(PacketEntity root) {
            Integer handOverVehicle = saddleHandOverVehicleId;
            int handOverTick = saddleHandOverLastClientTick;
            try {
                startSaddleHandOver(root);
                root.interpolateBeforeLocalTravel(player);
                return sends(root);
            } finally {
                saddleHandOverVehicleId = handOverVehicle;
                saddleHandOverLastClientTick = handOverTick;
            }
        }

        /** Whether the travel of {@code root}, after its path's step, sends the reported move. */
        private boolean sends(PacketEntity root) {
            player.packetStateData.vehicleMovementStartOnGround = root.onGround;
            if (hasActiveServerPath(root)) return reportsHandOverTarget(root, report);
            Vec3 from = root.clientPhysicalPosition;
            return from != null
                    && player.checkManager.getSimulationProcessor().vehicleMoveMissedBy(from, report, yaw, pitch)
                            < OWN_MOVE_EPSILON;
        }

        @Override
        public boolean namesTarget(PacketEntity root) {
            // ServerboundMoveVehiclePacket#fromEntity names it while a step is left.
            return hasActiveServerPath(root);
        }

        @Override
        public void finish(PacketEntity root) {
            Vec3 from = root.clientPhysicalPosition;
            float yaw = yaw(root);
            Vec3 end = from.add(player.checkManager
                    .getSimulationProcessor()
                    .endHiddenTravel(from, report, onGround, yaw, pitch));
            root.moveLocallyControlledRoot(
                    GetBoundingBox.getPacketEntityBoundingBox(player, end.x, end.y, end.z, root), yaw, pitch);
            setServerGround(root, onGround);
        }
    }

    /** Whether {@link #endUncontrolledRootTick} takes this root's LivingEntity#aiStep damping. */
    private boolean decaysAsUncontrolledRoot(@Nullable PacketEntity root) {
        return !player.isBedrockMovement()
                && root != null
                && root.isLivingEntity()
                && !isRiderlessRoot(root)
                && !clientTicksOwnRoot(root);
    }

    /** Whether the client's entity has no rider and rides nothing, as also until the client handles a sent mount. */
    private static boolean isRiderlessRoot(PacketEntity entity) {
        return entity.getRiding() == null && entity.passengers.isEmpty();
    }

    /**
     * LivingEntity#aiStep of a living root the client does not move: it scales the delta movement by 0.98 while the
     * root is not interpolating, then zeroes each component below 0.003. Every release does this for every living
     * type: through 1.21.4 behind !isEffectiveAi, then behind !canSimulateMovement.
     */
    private void decayUncontrolledRootVelocity(PacketEntity root) {
        boolean interpolating = aiStepInterpolates(root);
        root.deltaMovement = uncontrolledLivingAiStep(root.deltaMovement, interpolating);
        // Until the client handles the mount, its tick is LocalPlayer's own travel, not a passenger's.
        if (root != entities.playerEntity.getRiding()) return;
        List<Vec3> velocities = new ArrayList<>();
        for (Vec3 velocity : player.checkManager.getSimulationProcessor().getValidPlayerStartingVels()) {
            Vec3 decayed = uncontrolledLivingAiStep(velocity, interpolating);
            if (!velocities.contains(decayed)) velocities.add(decayed);
        }
        player.checkManager.getSimulationProcessor().seedStartingVelocities(velocities);
    }

    /**
     * The same LivingEntity#aiStep damping for a remote living entity outside any riding tree, after its interpolation
     * step this client tick. Its delta movement is what a later mount inherits until the server sends another. Riders
     * and vehicles keep their own rules: Entity#rideTick zeroes a rider, and travelRidden zeroes a root a player steers.
     * A root with riders takes its single aiStep from {@link #onClientTickEnd}.
     */
    public void tickRemoteLivingVelocity(PacketEntity entity) {
        Vec3 velocity = entity.deltaMovement;
        if (velocity == Vec3.ZERO
                || !entity.isLivingEntity()
                || entity.type == EntityTypeIds.PLAYER
                || player.isBedrockMovement()
                || velocity.equals(Vec3.ZERO)
                || !isRiderlessRoot(entity)) return;
        entity.deltaMovement = uncontrolledLivingAiStep(velocity, aiStepInterpolates(entity));
    }

    /**
     * Entity#baseTick's push by the currents a mount's box touches, before {@link #uncontrolledLivingAiStep}. It is in
     * the delta movement of a mount no player steers too, whose first steered travel moves it by all of it. The box is
     * the one before the interpolation step, {@code beforeStep}, through 26.2 and the one after it from 26.3.
     */
    public void pushUnsteeredMountByCurrents(PacketEntity entity, @Nullable Vec3 beforeStep) {
        if (player.isBedrockMovement() || !isPushedMount(entity)) return;
        boolean carriesSelf = entity == entities.playerEntity.getRiding();
        if (!carriesSelf && !isRiderlessRoot(entity) || entity.riding != null) return;
        if (entity.passengers.size() > 1 && entity.passengers.get(0) != entities.playerEntity) return;
        Vec3 at = player.getClientVersion().isOlderThan(ClientVersion.V_26_3)
                ? beforeStep
                : entity.clientPhysicalPositionExact ? entity.clientPhysicalPosition : null;
        if (at == null) return;
        SimpleCollisionBox box = GetBoundingBox.getPacketEntityBoundingBox(pushBox, player, at.x, at.y, at.z, entity);
        Vec3 unpushed = entity.unpushedDeltaMovement();
        Vec3 velocity = WaterCurrent.withNonPlayerCurrents(player, box, entity.deltaMovement);
        entity.setPushedDeltaMovement(
                velocity,
                unpushed == entity.deltaMovement
                        ? velocity
                        : WaterCurrent.withNonPlayerCurrents(player, box, unpushed));
        if (!carriesSelf) return;
        List<Vec3> velocities = new ArrayList<>();
        for (Vec3 start : player.checkManager.getSimulationProcessor().getValidPlayerStartingVels()) {
            Vec3 pushed = WaterCurrent.withNonPlayerCurrents(player, box, start);
            if (!velocities.contains(pushed)) velocities.add(pushed);
        }
        player.checkManager.getSimulationProcessor().seedStartingVelocities(velocities);
    }

    private static boolean isPushedMount(PacketEntity entity) {
        return entity instanceof PacketEntityHorse
                || entity instanceof PacketEntityHappyGhast
                || entity instanceof PacketEntityRideable;
    }

    /**
     * LivingEntity#pushEntities at the end of a riderless horse's aiStep this client tick, after
     * {@link #tickRemoteLivingVelocity}, with {@code unpushed} its delta movement before that step without the local
     * player's pushes, or null when they are the same. ClientLevel#getPushableEntities offers only the local player,
     * whose box must intersect the horse's, and Entity#push gives the horse (AbstractHorse#isPushable: not a vehicle)
     * its share of the impulse.
     * EntitySelector#pushableBy's team rules are not tracked, so the delta without these pushes stays possible.
     */
    public void pushRiderlessHorseByLocalPlayer(PacketEntity entity, @Nullable Vec3 unpushed) {
        if (!(entity instanceof PacketEntityHorse)
                || player.isBedrockMovement()
                || player.getClientVersion().isOlderThan(ClientVersion.V_1_21_11)) return;
        if (!isRiderlessRoot(entity) || entity.isDead) {
            entity.setPushedDeltaMovement(entity.deltaMovement, entity.deltaMovement);
            return;
        }
        Vec3 unpushedAfterStep = unpushed == null
                ? entity.deltaMovement
                : uncontrolledLivingAiStep(unpushed, aiStepInterpolates(entity));
        Vec3 push = localPlayerPushOn(entity, 0.0D, 0.0D);
        Vec3 pushed = push == null ? entity.deltaMovement : entity.deltaMovement.add(push);
        entity.setPushedDeltaMovement(pushed, unpushedAfterStep);
    }

    /**
     * AbstractBoat#tick of a boat the client does not control: it zeroes the delta movement, then pushes the boat and
     * the local player apart when the player's box meets the boat's inflated by (0.2F, -0.01F, 0.2F), stands no higher
     * than it (AbstractBoat#push) and the boat has no rider (Entity#push). EntitySelector#pushableBy offers a client's
     * boat no other entity. The delta without the push stays possible, as for a horse.
     */
    public void tickUncontrolledBoat(PacketEntity boat) {
        if (player.isBedrockMovement()
                || player.getClientVersion().isOlderThan(ClientVersion.V_1_21_11)
                || (!boat.passengers.isEmpty() && canClientAuthoritativelyMoveVisibleRoot(boat))) return;
        Vec3 push = isRiderlessRoot(boat) ? localPlayerPushOn(boat, 0.2F, -0.01F) : null;
        boat.setPushedDeltaMovement(push == null ? Vec3.ZERO : push, Vec3.ZERO);
    }

    /**
     * Entity#push(Entity) of the local player against {@code entity} as {@code entity}'s tick runs it with its box
     * inflated by {@code inflateXZ} and {@code inflateY}: the impulse on {@code entity}, or null when the boxes do not
     * intersect or neither takes it. The player is where its last travel left it when {@code entity} ticks after it in
     * ClientLevel#tickEntities, else where it began the tick.
     */
    private @Nullable Vec3 localPlayerPushOn(PacketEntity entity, double inflateXZ, double inflateY) {
        if (!entity.clientPhysicalPositionExact
                || player.isDead()
                || player.gamemode == GameMode.SPECTATOR
                || entities.getSelf().getRiding() != null) return null;
        boolean before = entities.clientTickOrder(entity) < entities.getSelf().getClientTickOrder()
                && player.packetStateData.receivedMovementThisClientTick;
        double px = before ? player.lastX : player.x;
        double py = before ? player.lastY : player.y;
        double pz = before ? player.lastZ : player.z;
        Vec3 at = entity.clientPhysicalPosition;
        SimpleCollisionBox self = GetBoundingBox.getPlayerBoundingBox(pushBox, player, px, py, pz);
        SimpleCollisionBox box =
                GetBoundingBox.getPacketEntityBoundingBox(pushOtherBox, player, at.x, at.y, at.z, entity);
        if (entity.isBoat() && self.minY > box.minY) return null;
        box.expand(inflateXZ, inflateY, inflateXZ);
        if (!self.intersects(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ)) return null;
        double x = at.x - px;
        double z = at.z - pz;
        double max = Math.max(Math.abs(x), Math.abs(z));
        if (max < 0.01F) return null;
        max = Math.sqrt(max);
        x /= max;
        z /= max;
        double scale = Math.min(1.0D, 1.0D / max);
        return new Vec3(x * scale * 0.05F, 0.0D, z * scale * 0.05F);
    }

    /** Through 26.2 aiStep tests the active path BEFORE stepping it; 26.3 tests AFTER Entity#commonTick. */
    private boolean aiStepInterpolates(PacketEntity entity) {
        return player.getClientVersion().isOlderThan(ClientVersion.V_26_3)
                ? entity.aiStepInterpolatedBeforeStep()
                : hasActiveInterpolationTarget(entity);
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
        return applyClientboundVehicleVelocity(vehicle, velocity, List.of(velocity));
    }

    /** As {@link #applyClientboundVehicleVelocity}, for a packet that can have left any of {@code velocities}. */
    public boolean applyClientboundVehicleVelocities(@Nullable PacketEntity vehicle, List<Vec3> velocities) {
        if (!applyClientboundVehicleVelocity(vehicle, velocities.get(0), velocities)) return false;
        player.checkManager.getSimulationProcessor().replaceCarriedVelocities(vehicle, velocities);
        return true;
    }

    private boolean applyClientboundVehicleVelocity(
            @Nullable PacketEntity vehicle, Vec3 velocity, Collection<Vec3> startingVelocities) {
        if (vehicle == null || vehicle != getVelocityMovementVehicle()) return false;
        vehicle.deltaMovement = velocity;
        if (player.isBedrockMovement()
                && ac.cult.cultac.bedrock.prediction.integration.BedrockVehicleControl.isSupported(vehicle)) {
            BedrockVehiclePredictionState.applyVelocity(vehicle, velocity);
        } else if (movesPlayer(vehicle)) {
            player.checkManager.getSimulationProcessor().seedStartingVelocities(startingVelocities);
        }
        return true;
    }

    /**
     * Whether {@code vehicle}'s delta movement is the one the simulation moves the player by. Until the client handles
     * the set_passengers that seats it, its tick is LocalPlayer's own travel; {@link #seedStartingVelocityIfRootChanged}
     * takes the vehicle's delta movement at the seat.
     */
    private boolean movesPlayer(PacketEntity vehicle) {
        return player.isBedrockMovement() || vehicle == entities.playerEntity.getRiding();
    }

    /** Entity#push on the vehicle the local player controls adds {@code push} to its delta movement. */
    public void applyVehiclePush(PacketEntity vehicle, Vec3 push) {
        var startingVelocities = player.checkManager.getSimulationProcessor().getValidPlayerStartingVels().stream()
                .map(candidate -> candidate.add(push))
                .toList();
        applyClientboundVehicleVelocity(vehicle, vehicle.deltaMovement.add(push), startingVelocities);
    }

    /**
     * ClientPacketListener#handleAddEntityMotion on the vehicle the player moves: each delta movement it can hold gains
     * the impulse.
     */
    public boolean addClientboundVehicleVelocity(@Nullable PacketEntity vehicle, Vec3 impulse) {
        if (vehicle == null || vehicle != getVelocityMovementVehicle()) return false;
        var startingVelocities = player.checkManager.getSimulationProcessor().getValidPlayerStartingVels().stream()
                .map(candidate -> candidate.add(impulse))
                .toList();
        return applyClientboundVehicleVelocity(vehicle, vehicle.deltaMovement.add(impulse), startingVelocities);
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
        if (!applyClientboundVehicleVelocity(boat, velocity, startingVelocities)) {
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

        if (player.isBedrockMovement() && entity == entities.playerEntity.getRiding()) {
            player.checkManager
                    .getListener(ac.cult.cultac.checks.impl.bedrock.BedrockMovement.class)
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
            if (onGround != null) {
                setServerGround(entity, onGround);
            }
        } else {
            applyAcceptedVehiclePositionState(entityId, position, yaw, pitch, deltaMovement);
            if (onGround != null) {
                setServerGround(entity, onGround);
            }
            // ClientPacketListener#setValuesFromPositionPacket sets the yaw AbstractBoat#controlBoat turns next tick.
            if (entity.isBoat() && entity == entities.getSelf().getRiding()) player.boatYawBeforeTurn = yaw;
        }

        if (player.isBedrockMovement()
                && ac.cult.cultac.bedrock.prediction.integration.BedrockVehicleControl.isSupported(entity)) {
            BedrockVehiclePredictionState.rebase(
                    entity, player.getSetbackTeleportUtil().bedrockTeleports().getActiveBedrockCoordinateFrame());
        } else if (entity == getVelocityMovementVehicle() && movesPlayer(entity)) {
            player.checkManager.getSimulationProcessor().seedVehicleStartingVelocity(deltaMovement);
        }
    }

    /**
     * Whether this client's ClientPacketListener#handleMoveVehicle moves the vehicle only to a target more than 1.0E-5
     * from its interpolation target, or its position when none runs, as the 1.21.2 to 26.4.1 handlers do
     * (Entity#lerpTargetX/Y/Z to 1.21.4, Entity#getInterpolation or Entity#position to 26.2, Entity#getClientPosition
     * from 26.3). Geyser places the vehicle itself.
     */
    public boolean comparesMoveVehicleWithClientPosition() {
        return !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2);
    }

    /**
     * Whether ClientPacketListener#handleMoveVehicle sets the vehicle's yaw to the packet's, modulo 360, before its
     * echo when it moves the vehicle ({@link #moveVehicleSnaps}), as the 1.14.4 to 26.4.1 handlers do
     * (Entity#absMoveTo, then Entity#absSnapTo from 1.21.5).
     */
    public boolean snapsMoveVehicleYaw() {
        return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_14_4);
    }

    /**
     * Whether ClientPacketListener#handleMoveVehicle moves {@code root} to {@code target}: where
     * {@link #comparesMoveVehicleWithClientPosition()}, it cancels the interpolation and snaps only to a target more
     * than 1.0E-5 from Entity#getClientPosition, the interpolation target while one runs.
     */
    public boolean moveVehicleSnaps(PacketEntity root, Vec3 target) {
        if (!comparesMoveVehicleWithClientPosition()) return true;
        Vec3 clientPosition = hasActiveInterpolationTarget(root)
                ? root.newPacketLocation.targetPosition()
                : root.clientPhysicalPosition;
        return clientPosition == null || target.distanceTo(clientPosition) > 1.0E-5F;
    }

    /** {@link #applyAcceptedVehicleTeleportEntityState} for a ClientboundMoveVehicle the client handled. */
    public void applyAcceptedMoveVehicleEntityState(
            int entityId, Vec3 position, float yaw, float pitch, @Nullable Boolean onGround, Vec3 deltaMovement) {
        PacketEntity entity = entities.getEntity(entityId);
        if (entity == null || moveVehicleSnaps(entity, position)) {
            applyAcceptedVehicleTeleportEntityState(entityId, position, yaw, pitch, onGround, deltaMovement, false);
            return;
        }
        if (entity == getVelocityMovementVehicle()) {
            entity.deltaMovement = deltaMovement;
            if (movesPlayer(entity))
                player.checkManager.getSimulationProcessor().seedVehicleStartingVelocity(deltaMovement);
        }
    }

    public void applyAcceptedVehiclePositionState(
            int entityId, Vec3 position, float yaw, float pitch, Vec3 deltaMovement) {
        PacketEntity entity = entities.getEntity(entityId);
        if (entity == null) return;
        if (player.isBedrockMovement() && BedrockHorseProperties.supports(entity.type)) {
            var frame = player.getSetbackTeleportUtil().bedrockTeleports().getActiveBedrockCoordinateFrame();
            var local = frame.toLocal(position);
            position = frame.toWorld(new Vec3((float) local.x, (float) local.y, (float) local.z));
        }
        entity.setPositionRaw(
                GetBoundingBox.getPacketEntityBoundingBox(player, position.x, position.y, position.z, entity),
                yaw,
                pitch);
        if (entity == getVelocityMovementVehicle()) {
            entity.deltaMovement = deltaMovement;
        }
    }

    public void applyAcceptedVehiclePositionState(
            int entityId, Vec3 position, float yaw, float pitch, Vec3 deltaMovement, boolean onGround) {
        applyAcceptedVehiclePositionState(entityId, position, yaw, pitch, deltaMovement);
        PacketEntity entity = entities.getEntity(entityId);
        if (entity != null) entity.onGround = onGround;
    }

    public void applyVehiclePacketPosition(
            PacketEntity vehicle, Vec3 to, boolean onGround, float physicalYaw, float physicalPitch) {
        if (vehicle == null) {
            return;
        }

        vehicle.setPositionRaw(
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

        boolean handOver = isSaddleHandOverTravelFor(vehicle);
        Vec3 physical = handOver ? saddleHandOverPhysicalEnd : to;
        float yaw = handOver && !Float.isNaN(saddleHandOverBoatYaw) ? saddleHandOverBoatYaw : physicalYaw;
        vehicle.moveLocallyControlledRoot(
                GetBoundingBox.getPacketEntityBoundingBox(player, physical.x, physical.y, physical.z, vehicle),
                yaw,
                physicalPitch);
        vehicle.onGround = onGround;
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
        if (serverPlayerVehicle == null || serverPlayerVehicle != vehicleId) {
            VehicleTeleportTracker answers = player.getSetbackTeleportUtil().vehicleTeleports();
            if (player.isBedrockMovement()) {
                answers.clearVehicleTeleports();
            } else {
                player.latencyUtils.addRealTimeTask(
                        transaction, () -> answers.dropAnswersOf(left -> left != vehicleId, transaction));
            }
        }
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
        forgetServerVehicle();
        player.getSetbackTeleportUtil().vehicleTeleports().clearVehicleTeleports();
    }

    /**
     * The server sent the removal of the vehicle it last seated the player on, which the client handles before it
     * answers {@code transaction}. A Java client answers the moves sent before it until it handles the removal, which
     * then calls {@link VehicleTeleportTracker#dropAnswersOf}. A sent dismount stays pending until its own
     * transaction; the client ejected the player before this.
     */
    public void serverVehicleRemovalSent(int vehicleId, int transaction) {
        removedVehicleId = vehicleId;
        removedVehicleTransaction = transaction;
        removedVehicleMovesLeft = MAX_REMOVED_VEHICLE_MOVES;
        if (hasPendingServerDismount()) return;
        if (player.isBedrockMovement()) clearServerVehicle();
        else forgetServerVehicle();
    }

    /**
     * The client handled the removal of {@code vehicleId}, sent when {@link #serverVehicleSends()} was {@code sends}. A
     * seat or dismount the server sent since is of a new entity.
     */
    public void vehicleRemovalHandled(int vehicleId, int sends) {
        if (serverPlayerVehicle != null && serverPlayerVehicle == vehicleId && serverVehicleSends == sends) {
            clearServerVehicle();
        }
    }

    /**
     * Whether the server has sent the removal of {@code vehicle}, on which it last seated the player, and the client
     * has not answered it. The seat itself may still be unanswered.
     */
    public boolean removalSentOf(PacketEntity vehicle) {
        return !player.isBedrockMovement()
                && removedVehicleId != null
                && removedVehicleId == vehicle.getEntityId()
                && player.lastTransactionReceived.get() < removedVehicleTransaction;
    }

    /** Whether the client still moves {@code vehicle}, whose removal and the player's next seat the server has sent. */
    public boolean movesReplacedVehicle(@Nullable PacketEntity vehicle) {
        return ridesRemovedVehicle(vehicle) && containsLocalPlayer(serverPlayerVehiclePassengers);
    }

    /**
     * Whether the client steers {@code vehicle}, whose removal the server has sent, until it handles that removal. A
     * client that withholds its answer gets {@link #MAX_REMOVED_VEHICLE_MOVES} moves.
     */
    public boolean drivesRemovedVehicle(@Nullable PacketEntity vehicle) {
        return removedVehicleMovesLeft > 0
                && ridesRemovedVehicle(vehicle)
                && vehicle == getVelocityMovementVehicle()
                && canClientAuthoritativelyMoveVisibleRoot(vehicle);
    }

    /** A move of the removed vehicle was judged. */
    public void removedVehicleMoved() {
        removedVehicleMovesLeft--;
    }

    private boolean ridesRemovedVehicle(@Nullable PacketEntity vehicle) {
        return vehicle != null && removalSentOf(vehicle) && vehicle == entities.playerEntity.getRiding();
    }

    private void forgetServerVehicle() {
        serverPlayerVehicle = null;
        serverPlayerVehiclePassengers = null;
        serverPlayerVehicleTransaction = null;
        dismountedMountTransaction = null;
    }

    /** The tracked entity the server last seated the player on. */
    @Nullable
    public PacketEntity serverVehicleEntity() {
        return serverPlayerVehicle == null ? null : entities.getEntity(serverPlayerVehicle);
    }

    public PacketEntity getVelocityMovementVehicle() {
        PacketEntity serverVehicle = serverVehicleEntity();
        return serverVehicle == null ? entities.playerEntity.getRiding() : serverVehicle;
    }

    public void markItemControlledVehicleControlSwitch() {
        PacketEntity vehicle = possibleItemControlledVehicle();
        if (vehicle != null && hasSaddle(vehicle)) {
            markVehicleSwitchBufferWindow(vehicle);
        }
    }

    /**
     * Call after the saddle or harness of {@code vehicle} or HappyGhast#staysStill changes, or Mob#isSaddled's inputs
     * ({@link ac.cult.cultac.utils.data.packetentity.ClientSaddle}), with whether the local player controlled it
     * before. The vehicle's getControllingPassenger reads them each time, so the change moves control at the client's
     * next tick, as a mount does.
     */
    public void markSaddleControlSwitch(PacketEntity vehicle, boolean controlledBefore) {
        boolean controlled = canClientAuthoritativelyMoveVisibleRoot(vehicle);
        if (controlled != controlledBefore) {
            markVehicleSwitchBufferWindow(vehicle);
        }
        if (controlled && !controlledBefore) {
            startSaddleHandOver(vehicle);
        }
    }

    /**
     * ClientPacketListener#handleTeleportEntity starts an interpolation path to a target within 64 blocks on every
     * entity the level ticks, also on the root its player steers.
     */
    public void onTeleportPathStarted(PacketEntity root) {
        if (steersRoot(root)) startSaddleHandOver(root);
    }

    /** A packet the client took an onGround from, in place of the one its last tick left. */
    public void setServerGround(PacketEntity entity, boolean onGround) {
        entity.onGround = onGround;
        if (onGround) {
            if (airborneVehicle == entity.getEntityId()) airborneVehicle = Integer.MIN_VALUE;
        } else if (entity == entities.playerEntity.getRiding()) {
            airborneVehicle = entity.getEntityId();
        }
    }

    /** The client ticked {@code root}, whose Entity#move left it with the claimed onGround. */
    public void onTickMoveGround(PacketEntity root, boolean onGround) {
        airborneVehicle = onGround ? Integer.MIN_VALUE : root.getEntityId();
    }

    /** Whether {@code root} is off the ground on the client: by its last tick there, or by a packet handled since. */
    public boolean clientHoldsAirborne(PacketEntity root) {
        return airborneVehicle == root.getEntityId();
    }

    /** Whether the client has seated its player on {@code root} and moves it itself. */
    public boolean steersRoot(PacketEntity root) {
        return !player.isBedrockMovement()
                && root == entities.playerEntity.getRiding()
                && canClientAuthoritativelyMoveVisibleRoot(root);
    }

    /**
     * Control passes to the client while the root still follows a server path. The client stops reading server
     * moves for a root it controls (ClientPacketListener#handleMoveEntity), so that path ends after its queued ticks.
     */
    private void startSaddleHandOver(PacketEntity vehicle) {
        if (!hasActiveServerPath(vehicle)) {
            return;
        }
        int lastClientTick =
                player.packetStateData.acceptedClientTick + vehicle.newPacketLocation.remainingPathTicks();
        if (isSaddleHandOverActiveFor(vehicle) && saddleHandOverLastClientTick >= lastClientTick) {
            return;
        }
        saddleHandOverVehicleId = vehicle.getEntityId();
        saddleHandOverLastClientTick = lastClientTick;
    }

    /**
     * The yaw the root travels at: a living root's tickRidden turns it to the controller's yaw before
     * LivingEntity#travel, a happy ghast's and a nautilus' a part of the way, while a move sent during the hand-over
     * carries the interpolation target's rotation. A boat has no tickRidden.
     */
    public float saddleHandOverTravelYaw(@Nullable PacketEntity vehicle, float reportedYaw) {
        if (!isSaddleHandOverActiveFor(vehicle) || isHandOverBoat(vehicle) || !hasActiveServerPath(vehicle)) {
            return reportedYaw;
        }
        if (vehicle instanceof PacketEntityHappyGhast ghast) return ghast.getRiddenTickYaw(player.xRot);
        if (vehicle instanceof PacketEntityNautilus nautilus) return nautilus.getRiddenTickYaw(player.xRot);
        return player.xRot;
    }

    /** The pitch a living root's tickRidden turns it to before travel: getRiddenRotation's half of the rider's. */
    public float riddenPitch(PacketEntity vehicle) {
        return vehicle instanceof PacketEntityCamel camel
                        && camel.refuseToMove(player.compensatedWorld.clientGameTime())
                ? vehicle.clientPhysicalPitch
                : player.yRot * 0.5F;
    }

    /** The client ran the tick whose end the timer rejected, which acceptedClientTick does not count. */
    public void onRejectedTickEnd() {
        int clientTick = player.packetStateData.acceptedClientTick;
        for (PacketEntity entity : entities.entityMap.values()) entity.onRejectedTickEnd(clientTick);
        if (lastVehicleSwitchClientTick != Integer.MIN_VALUE) lastVehicleSwitchClientTick--;
        lastVehicleSwitchBufferSpendClientTick = Integer.MIN_VALUE;
        if (itemSteerRoot != null) itemSteerTick--;
        if (saddleHandOverVehicleId == null) return;
        saddleHandOverLastClientTick--;
        saddleHandOverTravelClientTick--;
    }

    private boolean isSaddleHandOverActiveFor(@Nullable PacketEntity vehicle) {
        return vehicle != null
                && saddleHandOverVehicleId != null
                && saddleHandOverVehicleId == vehicle.getEntityId()
                && player.packetStateData.acceptedClientTick <= saddleHandOverLastClientTick;
    }

    /**
     * ServerboundMoveVehiclePacket#fromEntity sends Entity#getClientPositionAndRotation, which is the interpolation
     * target while the root still follows the server path; the root itself moved by its own travel from the
     * interpolated position, and AbstractInterpolationHandler#adjustInterpolationTargetFromDeltas carries that travel
     * into the target on the next tick.
     */
    private void acceptSaddleHandOverMove(PredictionResult result, @Nullable PacketEntity vehicle) {
        if (vehicle == null || result.getSimulationContext().getStart() == null) return;
        Vec3 start = result.getSimulationContext().getStart();
        if (!reportsHandOverTarget(vehicle, start.add(result.getTarget()))) return;
        Vec3 travel = acceptHandOverTravel(result);
        saddleHandOverTravelClientTick = player.packetStateData.acceptedClientTick;
        saddleHandOverTravel = new Vec3(travel.x, travel.y, travel.z);
        saddleHandOverPhysicalEnd = start.add(saddleHandOverTravel);
        saddleHandOverBoatYaw =
                isHandOverBoat(vehicle) ? BoatTransform.predictedBoatYaw(player, result) : Float.NaN;
    }

    /** Whether {@code report}, the position of a move of {@code vehicle}, is the target of the path it still follows. */
    public boolean reportsHandOverTarget(@Nullable PacketEntity vehicle, Vec3 report) {
        return isSaddleHandOverActiveFor(vehicle)
                && hasActiveServerPath(vehicle)
                && report.distanceTo(vehicle.newPacketLocation.targetPosition()) <= SADDLE_HAND_OVER_REPORT_EPSILON;
    }

    /**
     * The root's own travel under {@code result}, whose move reported the interpolation target. That report says
     * nothing about the travel, so it is Entity#collide's answer to the delta movement and the held keys' input.
     * {@code result} commits that travel.
     */
    public Vec3 acceptHandOverTravel(PredictionResult result) {
        result.removeFlags(VehicleOffset.class);
        Vec3 travel = handOverTravel(result);
        result.setProfilePredictionVector(travel);
        return travel;
    }

    private Vec3 handOverTravel(PredictionResult result) {
        SimulationContext context = result.getSimulationContext();
        PredVector start = result.getInitialStartingVel();
        MovementTrace trace = result.getValidMovements().getClosestTrace();
        // Without the held keys, the input nearest the report stands in for them.
        boolean known = context.getVehicle().isBoat() || start.hasReason(VelocityTransformer.RIDEABLE_INPUT_REASON);
        if (!known) {
            Vec3 closest = result.getAcceptedClosestToTarget();
            return new Vec3(closest.x, closest.y, closest.z);
        }
        Vec3 delta = trace.preCollisionMovement();
        result.setHandOverDelta(delta);
        return Collisions.collideWithStepComparison(
                        player,
                        context.getFromActualPose(),
                        delta.x,
                        delta.y,
                        delta.z,
                        Collisions.getAxisStepOrder(delta),
                        List.of(),
                        context.getLastOnGround().determineOptimistically())
                .movement();
    }

    /** Whether the last client tick's move of {@code vehicle} reported the target of the path it still follows. */
    public boolean reportedHandOverTargetLastTick(PacketEntity vehicle) {
        return saddleHandOverTravel != null
                && saddleHandOverTravelClientTick + 1 == player.packetStateData.acceptedClientTick
                && isSaddleHandOverActiveFor(vehicle)
                && hasActiveServerPath(vehicle);
    }

    /** The travel {@link #reportedHandOverTargetLastTick} left the root with. */
    public Vec3 lastHandOverTravel() {
        return saddleHandOverTravel;
    }

    /** Leaves the root where {@code travel} took it in place of {@link #lastHandOverTravel()}. */
    public void replaceHandOverTravel(PacketEntity vehicle, Vec3 travel) {
        saddleHandOverPhysicalEnd = saddleHandOverPhysicalEnd.subtract(saddleHandOverTravel).add(travel);
        saddleHandOverTravel = travel;
        Vec3 end = saddleHandOverPhysicalEnd;
        vehicle.moveLocallyControlledRoot(
                GetBoundingBox.getPacketEntityBoundingBox(player, end.x, end.y, end.z, vehicle),
                vehicle.clientPhysicalYaw,
                vehicle.clientPhysicalPitch);
    }

    /**
     * A boat whose InterpolationHandler steps before floatBoat: from AbstractBoat#tick on 1.21.11 to 26.2, from
     * Entity#commonTick from 26.3. controlBoat turns the interpolated yaw by deltaRotation while the move reports the
     * target's.
     */
    private boolean isHandOverBoat(PacketEntity vehicle) {
        return vehicle.isBoat() && (vehicle.usesAiStepInterpolationHandler() || isLinearHandlerBoat(vehicle));
    }

    /**
     * A boat from 26.3: AbstractBoat#createInterpolationHandler gives it a three-step LinearInterpolationHandler, which
     * ClientLevel#tickNonPassenger steps through Entity#commonTick also while its rider controls it.
     */
    private boolean isLinearHandlerBoat(PacketEntity vehicle) {
        return vehicle.isBoat()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3);
    }

    /** Whether this client tick's move of {@code vehicle} reported the target of the path it still follows. */
    public boolean isSaddleHandOverTravelFor(PacketEntity vehicle) {
        return saddleHandOverTravel != null
                && saddleHandOverTravelClientTick == player.packetStateData.acceptedClientTick
                && saddleHandOverVehicleId != null
                && saddleHandOverVehicleId == vehicle.getEntityId();
    }

    /**
     * The movement to commit for {@code result} in place of {@code acceptedMovement}: the root's own travel when its
     * move reported the interpolation target.
     */
    public Vec3 committedVehicleMovement(PredictionResult result, Vec3 acceptedMovement) {
        PacketEntity vehicle = result == null || result.getSimulationContext() == null
                ? null
                : result.getSimulationContext().getVehicle();
        return vehicle != null && isSaddleHandOverTravelFor(vehicle) ? saddleHandOverTravel : acceptedMovement;
    }

    public void markVehicleSwitchMovementPacketBoundary() {
        markItemControlledVehicleMovementPacketBoundary();
    }

    private void markItemControlledVehicleMovementPacketBoundary() {
        PacketEntity vehicle = possibleItemControlledVehicle();
        if (vehicle == null || !hasSaddle(vehicle)) return;

        markVehicleSwitchBufferWindow(vehicle);
    }

    public boolean canOpenVehicleSwitchBufferForMovementPacket(@Nullable PacketEntity vehicle) {
        return hasUnprovenCurrentTickItemControl(vehicle) || canPossiblySwitchToItemControlThisClientTick(vehicle);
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
        acceptSaddleHandOverMove(result, vehicle);
        if (!isVehicleSwitchBufferActiveFor(vehicle)) {
            return;
        }

        refillVehicleSwitchBuffer(result);
        if (!wouldFlagPrediction(result)) {
            return;
        }

        double offset = vehicleSwitchBufferOffset(result);
        if (offset <= 0.0D) {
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

    /**
     * Whether the client goes on moving {@code vehicle} while a set_passengers the server sent since, on this or
     * another vehicle, waits for its answer.
     */
    public boolean stillControls(PacketEntity vehicle) {
        return !player.isBedrockMovement()
                && !hasClientObservedServerVehicle()
                && vehicle == entities.playerEntity.getRiding()
                && vehicle.passengers.indexOf(entities.playerEntity) == 0
                && canLocalClientAuthoritativelyMove(vehicle);
    }

    public boolean canServerPlayerVehicleBeLocalAuthoritativeForMovementPacket(boolean fromClientTick) {
        PacketEntity vehicle = serverVehicleEntity();
        return vehicle != null
                && passengerIndex(vehicle) == 0
                && canLocalClientAuthoritativelyMove(vehicle)
                && !(fromClientTick && hasUnprovenCurrentTickItemControl(vehicle))
                && (hasClientObservedServerVehicle() || fromClientTick);
    }

    /**
     * Whether the Java client's own movement tick moves this velocity root, so end-of-tick interpolation skips it and
     * VehiclePredictionRunner runs its per-tick tail instead.
     */
    public boolean isLocallyTickedVelocityRoot(@Nullable PacketEntity vehicle) {
        return !player.isBedrockMovement()
                && vehicle != null
                && vehicle == getVelocityMovementVehicle()
                && (clientTicksOwnRoot(vehicle)
                        || player.packetStateData.clientTickVehicleMoveThisClientTick);
    }

    public boolean canClientAuthoritativelyMoveVisibleRoot(@Nullable PacketEntity vehicle) {
        return vehicle != null && passengerIndex(vehicle) == 0 && canLocalClientAuthoritativelyMove(vehicle);
    }

    /**
     * {@link #canClientAuthoritativelyMoveVisibleRoot} in the client's own ticks: a rider on a back seat follows the
     * server's path until it handles the passengers that seat it first. Its answer to a move sent with those passengers
     * arrives ahead of their proof.
     */
    public boolean clientTicksOwnRoot(@Nullable PacketEntity vehicle) {
        return canClientAuthoritativelyMoveVisibleRoot(vehicle)
                && vehicle.passengers.indexOf(entities.playerEntity) <= 0;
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
        // MCP-Reborn Entity#isLocalInstanceAuthoritative only requires the root
        // vehicle's controlling passenger to be the local player. Pig/strider
        // item control gates movement inputs, not MoveVehicle packet emission.
        return vehicle != null
                && passengerIndex(vehicle) == 0
                && !"cushion"
                        .equals(ac.cult.cultac.utils.nmsutil.EntityTypeUtil.getKey(vehicle.type)
                                .getPath());
    }

    /**
     * The vehicle the server last seated the local player first on, while the client has not proven its add_entity;
     * else null. {@link #canClientEchoLocalAuthoritativeMoveVehiclePacket} needs the entity that proof adds.
     */
    /**
     * Records a sent set_passengers, which the client applies once it answers the packet's proof.
     * ClientPacketListener#handleSetEntityPassengersPacket ignores a vehicle the client does not hold, and starts only
     * the listed passengers it holds riding.
     */
    public void onSentPassengers(int vehicleId, int[] passengers) {
        if (!heldAsSent(vehicleId)) return;
        int held = 0;
        for (int passenger : passengers) if (heldAsSent(passenger)) held++;
        if (held == passengers.length) {
            sentRiding.setPassengers(vehicleId, passengers);
            return;
        }
        int[] kept = new int[held];
        int count = 0;
        for (int passenger : passengers) if (heldAsSent(passenger)) kept[count++] = passenger;
        sentRiding.setPassengers(vehicleId, kept);
    }

    /** Whether the client holds {@code entityId} once it has handled every packet sent so far. */
    private boolean heldAsSent(int entityId) {
        return entityId == player.entityID || entities.isSentEntity(entityId);
    }

    /** Records the client discarding {@code entityId}: a sent remove_entities, or a new entity added under its ID. */
    public void onSentRemoval(int entityId) {
        sentRiding.remove(entityId);
    }

    /** A login or a level change: ClientLevel holds no entities, so no riding link survives. */
    public void clearSentRiding() {
        sentRiding.clear();
    }

    /** The client holds every riding change recorded so far once it answers {@code transaction}. */
    public void sentRidingChangesProvenAt(int transaction) {
        sentRiding.provenAt(transaction, player.lastTransactionReceived.get());
    }

    /**
     * Whether the client may not yet hold the last change sent to what {@code entityId} rides: until it answers that
     * change's proof it rides either what it rode before the change or what it rides after it.
     */
    public boolean ridingChangeUnanswered(int entityId) {
        return sentRiding.changeUnanswered(entityId, player.lastTransactionReceived.get());
    }

    @Nullable
    public Integer unprovenServerVehicleOfFirstPassenger() {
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
     * Whether the client must send ServerboundMoveVehiclePacket each tick. LocalPlayer#sendChanges sends it when the
     * root vehicle is Entity#isLocalInstanceAuthoritative, which needs a controlling passenger that is the local
     * player; otherwise the passenger only sends its Rot. A pig or strider is controlled only while its rider holds the
     * stick, which the client chooses, so neither is ever required to.
     */
    public boolean mustEchoMoveVehicle(@Nullable PacketEntity root) {
        return root != null
                && passengerIndex(root) == 0
                && !isItemControlledVehicleType(root)
                && canLocalClientAuthoritativelyMove(root);
    }

    private boolean canPossiblySwitchToItemControlThisClientTick(@Nullable PacketEntity vehicle) {
        if (vehicle == null || passengerIndex(vehicle) != 0 || !hasSaddle(vehicle)) {
            return false;
        }
        return !hasUnprovenCurrentTickItemControl(vehicle) && canHoldSteeringItem(vehicle);
    }

    /** Whether the client has the item that steers {@code vehicle} in its off hand or hotbar. */
    private boolean canHoldSteeringItem(PacketEntity vehicle) {
        if (vehicle.type == EntityTypeIds.PIG) {
            return player.getInventory()
                    .hasClientSelectableHandItem(ac.cult.cultac.utils.inventory.ItemTypes.CARROT_ON_A_STICK);
        }
        if (vehicle.type == EntityTypeIds.STRIDER) {
            return player.getInventory()
                    .hasClientSelectableHandItem(ac.cult.cultac.utils.inventory.ItemTypes.WARPED_FUNGUS_ON_A_STICK);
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

    public boolean shouldProtocolResyncOnMount(@Nullable PacketEntity vehicle, int[] passengers) {
        return canLocalClientAuthoritativelyMoveMountedVehicle(vehicle, passengers);
    }

    public boolean hasClientObservedServerVehicle() {
        return serverPlayerVehicle != null
                && serverPlayerVehicleTransaction != null
                && player.lastTransactionReceived.get() >= serverPlayerVehicleTransaction;
    }

    /**
     * Whether the client can have handled the set_passengers of the server's vehicle: it has answered the ping before
     * the packet, whose own proof follows it.
     */
    public boolean mayClientHaveServerVehicle() {
        return serverPlayerVehicle != null
                && serverPlayerVehicleTransaction != null
                && player.lastTransactionReceived.get() >= serverPlayerVehicleTransaction - 1;
    }

    /** Whether the ping of the mount the server now has the player in follows the ping {@code transaction}. */
    public boolean seatedAgainAfter(int transaction) {
        return containsLocalPlayer(serverPlayerVehiclePassengers)
                && serverPlayerVehicleTransaction != null
                && serverPlayerVehicleTransaction > transaction;
    }

    public boolean hasPendingServerDismount() {
        return serverPlayerVehicle != null
                && serverPlayerVehiclePassengers == null
                && serverPlayerVehicleTransaction != null;
    }

    /** Whether the last set_passengers of {@code vehicleId} the server sent already took the player off it. */
    public boolean hasPendingServerDismountOf(int vehicleId) {
        return hasPendingServerDismount() && serverPlayerVehicle == vehicleId;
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

    /** Whether a server dismount is pending and the client has processed the mount it ends. */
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
        player.boatData.endWithheldTurn(player);
        clearServerVehicle();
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
        boolean steeredBefore = previousRoot != null && previousRoot.passengers.indexOf(entities.playerEntity) == 0;
        PacketEntity vehicle = entities.getEntity(vehicleId);
        if (vehicle == null) return false;
        for (PacketEntity passenger : vehicle.passengers) {
            if (!containsId(passengerIds, passenger.getEntityId())) entities.settleDroppedRider(passenger);
        }
        PacketEntity.HeldSeat[] stood = new PacketEntity.HeldSeat[passengerIds.length];
        if (!player.isBedrockMovement()) {
            // Entity#startRiding moves nobody: a rider keeps its place until the vehicle's next tick seats it.
            for (int i = 0; i < passengerIds.length; i++) {
                PacketEntity passenger = entities.getEntity(passengerIds[i]);
                if (passenger != null) stood[i] = entities.placeOf(passenger);
            }
        }
        List<Vec3> held = entities.heldPositions();
        List<PacketEntity> previousPassengers = List.copyOf(vehicle.passengers);
        for (PacketEntity passenger : previousPassengers) passenger.eject();
        for (int i = 0; i < passengerIds.length; i++) {
            PacketEntity passenger = entities.getEntity(passengerIds[i]);
            if (passenger == null || passenger == vehicle) continue;
            // Entity#startRiding refuses a vehicle the passenger already rides or one that rides the passenger.
            if (passenger.getRiding() == vehicle || entities.ridesIndirectly(vehicle, passenger)) continue;
            boolean fromRidingNothing = passenger.getRiding() == null && !previousPassengers.contains(passenger);
            // Its other riders move up only in that vehicle's next tick.
            if (passenger.getRiding() != null && !player.isBedrockMovement())
                entities.holdRiderSeats(passenger.getRiding());
            passenger.mount(vehicle);
            if (passenger.isBoat() && vehicle.isMinecart() && !player.isBedrockMovement()) {
                entities.recordCartBoatShape(passenger, vehicle);
            }
            passenger.onMounted(fromRidingNothing, player.packetStateData.acceptedClientTick);
            if (fromRidingNothing) entities.startUntrackedRiderInterpolation(passenger);
            // The seat is placed before the client's next ride tick confirms it.
            passenger.markPositionInexact();
            if (stood[i] != null) entities.holdWhereItStood(passenger, stood[i]);
        }
        PacketEntity riding = entities.playerEntity.getRiding();
        if (riding != null && riding != previousRoot) {
            entities.seatChanged(held);
            entities.localPlayerMounted(previousRoot != null);
        } else if (previousRoot != null && riding == null) {
            entities.localPlayerDismounted();
        }
        entities.updatePassengerPositions();
        seedStartingVelocityIfRootChanged(previousRoot);
        PacketEntity root = entities.playerEntity.getRiding();
        boolean steers = root != null && root.passengers.indexOf(entities.playerEntity) == 0;
        if (root != previousRoot || steers != steeredBefore) player.boatData.endWithheldTurn(player);
        // ServerboundMoveVehiclePacket#fromEntity reports a newly controlled root's interpolation target while it runs.
        // A rider also takes control of the root it already rides, once the passenger before it leaves.
        if (!player.isBedrockMovement()
                && root != null
                && (root != previousRoot || !steeredBefore)
                && canClientAuthoritativelyMoveVisibleRoot(root)) {
            startSaddleHandOver(root);
        }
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
                    .getListener(ac.cult.cultac.checks.impl.bedrock.BedrockMovement.class)
                    .onVehicleMountSwitch();
        }

        airborneVehicle = Integer.MIN_VALUE;
        boolean gotOff =
                currentRoot == null && !player.isBedrockMovement() && isItemControlledVehicleType(previousRoot);
        if (gotOff) {
            itemSteeredStates.leave(
                    previousRoot, mayHaveHeldSteeringItem(previousRoot), () -> keepLeftRootVelocity(previousRoot));
        }
        // A key can have selected another slot than the claimed one by the last tick on foot, which tells no hand.
        itemClaimed = isItemControlledVehicleType(currentRoot) && canHoldSteeringItem(currentRoot);
        markVehicleSwitchBufferWindow(currentRoot == null ? previousRoot : currentRoot);
        keepLeftRootVelocity(previousRoot);
        Vec3 rootDeltaMovement = currentRoot == null ? entities.playerEntity.deltaMovement : currentRoot.deltaMovement;
        Vec3 unpushed = currentRoot == null ? rootDeltaMovement : currentRoot.unpushedDeltaMovement();
        player.checkManager
                .getSimulationProcessor()
                .seedStartingVelocities(
                        unpushed == rootDeltaMovement
                                ? List.of(rootDeltaMovement)
                                : List.of(rootDeltaMovement, unpushed));
        if (!gotOff) {
            itemSteeredStates.mount(
                    currentRoot,
                    () -> player.checkManager
                            .getSimulationProcessor()
                            .seedStartingVelocities(List.of(currentRoot.deltaMovement)));
        }
        if (player.isBedrockMovement() && previousRoot != null && currentRoot == null) {
            player.getSetbackTeleportUtil()
                    .vehicleTeleports()
                    .transferBedrockVehicleSetback(previousRoot.getEntityId());
        }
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

    private void snapToTrackedServerPosition(PacketEntity vehicle) {
        TrackerData tracked = entities.getTrackedEntity(vehicle.getEntityId());
        if (tracked == null || player.lastTransactionReceived.get() < tracked.getLastTransactionHung()) return;
        vehicle.setPositionRaw(
                GetBoundingBox.getPacketEntityBoundingBox(
                        player, tracked.getX(), tracked.getY(), tracked.getZ(), vehicle),
                tracked.getXRot(),
                tracked.getYRot());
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

    /** Whether {@code vehicle} is the pig or strider the player rides first and steers with a held item. */
    public boolean isSteeredWithItem(PacketEntity vehicle) {
        return !player.isBedrockMovement()
                && vehicle == entities.playerEntity.getRiding()
                && isCurrentItemControlledVehicle(vehicle);
    }

    private boolean isItemControlledVehicleType(@Nullable PacketEntity vehicle) {
        return vehicle != null && (vehicle.type == EntityTypeIds.PIG || vehicle.type == EntityTypeIds.STRIDER);
    }

    private boolean canLocalClientAuthoritativelyMove(PacketEntity vehicle) {
        if (!player.isBedrockMovement() && isItemControlledVehicleType(vehicle) && itemSteeringHolds(vehicle)) {
            return itemSteered && hasSaddle(vehicle);
        }
        if ("cushion"
                .equals(ac.cult.cultac.utils.nmsutil.EntityTypeUtil.getKey(vehicle.type)
                        .getPath())) return false;
        if (vehicle.type == EntityTypeIds.PIG) {
            return hasSaddle(vehicle)
                    && player.getInventory()
                            .hasClientSelectedHandItem(ac.cult.cultac.utils.inventory.ItemTypes.CARROT_ON_A_STICK);
        }
        if (vehicle.type == EntityTypeIds.STRIDER) {
            return hasSaddle(vehicle)
                    && player.getInventory()
                            .hasClientSelectedHandItem(
                                    ac.cult.cultac.utils.inventory.ItemTypes.WARPED_FUNGUS_ON_A_STICK);
        }
        if (vehicle instanceof PacketEntityHorse horse) return horse.hasSaddle;
        if (vehicle instanceof PacketEntityNautilus nautilus) return nautilus.hasSaddle;
        if (vehicle instanceof PacketEntityHappyGhast happyGhast)
            return happyGhast.hasBodyArmor && !happyGhast.staysStill;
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

    /** Whether the root still follows a server path that its handler keeps stepping under a rider. */
    private boolean hasActiveServerPath(PacketEntity vehicle) {
        return hasActiveInterpolationTarget(vehicle)
                && (vehicle.newPacketLocation.usesSteppedInterpolation()
                        || ((vehicle.usesLinearInterpolationHandler() || isLinearHandlerBoat(vehicle))
                                && vehicle.newPacketLocation.followsInterpolationHandler()
                                && !vehicle.holdsSpawnLocation())
                        || vehicle.hasActiveAiStepInterpolation());
    }
}
