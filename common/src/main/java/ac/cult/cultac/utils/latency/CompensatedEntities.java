package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsM;
import ac.cult.cultac.checks.impl.movement.timer.ItemUseBurst;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.packet.InventoryPackets.EquipmentEntry;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ClientSprintState;
import ac.cult.cultac.utils.data.DisplayTracker;
import ac.cult.cultac.utils.data.FishingRodPull;
import ac.cult.cultac.utils.data.ReachInterpolationData;
import ac.cult.cultac.utils.data.ShulkerData;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.data.packetentity.*;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.lists.EvictingQueue;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.ints.Int2ObjectFunction;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import org.jetbrains.annotations.Nullable;

public class CompensatedEntities {
    public final ClientPlayerModes clientPlayerModes = new ClientPlayerModes();
    private static final String SPRINTING_MODIFIER_ID = "minecraft:sprinting";
    /** LivingEntity#SPEED_MODIFIER_SPRINTING, which LivingEntity#setSprinting adds to movement_speed. */
    public static final AttributeModifier SPRINTING_SPEED_MODIFIER =
            new AttributeModifier(SPRINTING_MODIFIER_ID, 0.3F, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);

    public static final String SNOW_MODIFIER_ID = "minecraft:powder_snow";
    private static final Set<String> SPRINTING_MODIFIER_IDS = Set.of(SPRINTING_MODIFIER_ID);
    public static final Set<String> EXCLUDED_MODIFIER_IDS = Set.of(SPRINTING_MODIFIER_ID, SNOW_MODIFIER_ID);
    private static final String ATTRIBUTE_NAMESPACE = "minecraft:";
    private static final long LOCAL_PLAYER_CLIENT_TICK_ORDER = 0L;
    // Box extents of one position differ from the entity's size by rounding alone.
    private static final double ONE_POSITION_EPSILON = 1.0E-9D;
    // Client ticks whose end has been processed, counting the one whose entities are ticking.
    private long clientTicks;
    public final EntityMap entityMap = new EntityMap();
    public final Int2ObjectOpenHashMap<TrackerData> serverPositionsMap = new Int2ObjectOpenHashMap<>(40, 0.7f);
    // Dropped items stay out of entityMap: action queries read only where the client may hold them.
    public final ClientItemPositions clientItems = new ClientItemPositions();
    // Removed spawns the client had not proven: it may hold them from its spawn until it proves the removal.
    private final Int2ObjectOpenHashMap<UnprovenRemoval> unprovenRemovals = new Int2ObjectOpenHashMap<>();
    public final CompensatedVehicleState vehicles;
    public final UntrackedDisplays displays;
    public List<FishingRodPull> fishingRodPulls = new EvictingQueue<>(100); // sanity limit to prevent leaks.
    private long nextClientEntityTickOrder = 1L;
    // The entityMap values in the order addEntity put them.
    private final ArrayList<PacketEntity> addOrder = new ArrayList<>();
    // While addOrderMapped is set and entityMap.mutations equals addOrderMappedAt, every addOrder entry is the
    // entityMap value at its id; every addOrder write unsets addOrderMapped.
    private boolean addOrderMapped;
    private int addOrderMappedAt;
    // The sum of passengers.size() over entityMap values.
    private int trackedPassengers;
    // Working space of one positionPassenger or recordRideTickSeat call.
    private final SimpleCollisionBox seatVehicleBox = new SimpleCollisionBox();
    private final SimpleCollisionBox seatVehicleScratch = new SimpleCollisionBox();
    private final SimpleCollisionBox seatBox = new SimpleCollisionBox();
    // Working space of one tickClientEntities call.
    private final ArrayList<PacketEntity> tickRoots = new ArrayList<>();
    private final ArrayList<PacketEntity> rootsAfterSelf = new ArrayList<>();
    private @Nullable Consumer<PacketEntity> rootsAfterSelfTick;
    private boolean rootsAfterSelfFrozen;
    // Type-filtered entityMap values in entityMap iteration order, current while typeViewsAt matches the map.
    private int typeViewsAt = -1;
    private List<PacketEntity> pushOrCollideCandidates = List.of();
    private List<PacketEntity> boats = List.of();
    private List<PacketEntityCamel> camels = List.of();
    private List<PacketEntityEnderDragon> enderDragons = List.of();
    private List<PacketEntity> poseCollisionCandidates = List.of();
    private List<PacketEntity> unknownCollisionCandidates = List.of();
    // Refilled in place by refreshTypeViews.
    private final ArrayList<PacketEntity> collisionOrPlayerCandidates = new ArrayList<>();

    CultPlayer player;

    public TrackerData selfTrackedEntity;
    public PacketEntitySelf playerEntity;
    // ClientboundLogin packets sent; ClientPacketListener#handleLogin discards every entity the earlier ones made.
    public int loginsSent;
    private Vec3 rideTickSeat;
    // Where a packet handler's Entity#positionRider seated the local player since that ride tick, else null.
    private @Nullable Vec3 handlerSeat;
    private boolean seatReplacedByTeleport;
    private List<Vec3> pickSeats = List.of();
    private boolean awaitsFirstSeat;
    // Two pings written this far apart are taken to be answered in two frames; PacketProcessor#processQueuedPackets
    // drains its queue until it is empty, which has no upper bound of its own.
    private static final long FRAME_NANOS = 1_000_000_000L;
    // System#nanoTime at the mount's pong, and at the first later pong of a frame that owed a client tick; 0 for none.
    private long mountAnsweredAt;
    private long tickOwedAt;
    // The longest client tick since the mount.
    private long mountTickNanos;
    // Where the client held the local player before a mount that has seated it nowhere yet, else null.
    private @Nullable Vec3 heldBeforeMount;
    private @Nullable PacketEntity answeredTeleport;
    // The riders whose riderInterpolation follows their client InterpolationHandler.
    private final ArrayList<PacketEntity> interpolatingRiders = new ArrayList<>();
    // The distance from the player within which an idle rider's seat is followed.
    private static final double NEAR_RIDER_DISTANCE = 8.0D;
    private final SimpleCollisionBox nearPlayerBox = new SimpleCollisionBox();
    private final SimpleCollisionBox nearRiderBox = new SimpleCollisionBox();
    private final SimpleCollisionBox nearRiderScratch = new SimpleCollisionBox();
    // The riders given a heldSeat, until a ride tick below their vehicle.
    private final ArrayList<PacketEntity> heldRiders = new ArrayList<>();
    private int activeHeldSeats;
    // The entities whose scale the client handled since their last tick, and those of them the ending tick ticks.
    private final ArrayList<PacketEntity> resizing = new ArrayList<>();
    private final ArrayList<PacketEntity> tickedResizing = new ArrayList<>();
    private PacketEntity pickSeatsVehicle;
    // Until the client answers this transaction, it may hold no passenger on the local player.
    private int selfPassengersMayEmptyUntil = Integer.MIN_VALUE;
    // The passengers the last set_passengers for the local player named.
    private List<Integer> sentSelfPassengers = List.of();

    public CompensatedEntities(CultPlayer player) {
        this.player = player;
        this.playerEntity = new PacketEntitySelf(player);
        this.vehicles = new CompensatedVehicleState(player, this);
        this.displays = new UntrackedDisplays(player, this);
        resetClientTickOrder();
        this.selfTrackedEntity = new TrackerData(0, 0, 0, 0, 0, EntityTypeIds.PLAYER, player.lastTransactionSent.get());
    }

    public void resetClientTickOrder() {
        nextClientEntityTickOrder = 1L;
        playerEntity.setClientTickOrder(LOCAL_PLAYER_CLIENT_TICK_ORDER);
    }

    /** ClientLevel#addEntity appends a LocalPlayer replacing one in a retained level after every entity there. */
    public void appendSelfToClientTickOrder() {
        playerEntity.setClientTickOrder(nextClientEntityTickOrder++);
    }

    /** A replacement ClientLevel cannot retain remote entities or their queued values. */
    public void clearClientLevel() {
        clearEntityMap();
        fishingRodPulls.clear();
        resetClientTickOrder();
    }

    public void tick() {
        this.playerEntity.setPositionRaw(player.boundingBox);
        updatePassengerPositions();
    }

    /** Drops every tracked entity, keeping their riding links. */
    public void clearEntityMap() {
        for (PacketEntity entity : entityMap.values()) untrack(entity);
        for (PacketEntity rider : heldRiders) rider.heldSeat = null;
        heldRiders.clear();
        activeHeldSeats = 0;
        resizing.clear();
        tickedResizing.clear();
        entityMap.clear();
        clientItems.levelDropHandled();
        addOrder.clear();
        addOrderMapped = false;
        player.compensatedFireworks.clearLevel();
        player.clientSideProjectiles.clearLevel();
    }

    /** The entities passing {@link PacketEntity#mayPushOrCollide()}, in entityMap iteration order. Read only. */
    public List<PacketEntity> pushOrCollideCandidates() {
        if (entityMap.viewCount(EntityMap.PUSH_OR_COLLIDE) <= 0) return pushOrCollideCandidates = List.of();
        refreshTypeViews();
        return pushOrCollideCandidates;
    }

    /** The boats, in entityMap iteration order. Read only. */
    public List<PacketEntity> boats() {
        if (entityMap.viewCount(EntityMap.BOATS) <= 0) return boats = List.of();
        refreshTypeViews();
        return boats;
    }

    /** The camels, in entityMap iteration order. Read only. */
    public List<PacketEntityCamel> camels() {
        if (entityMap.viewCount(EntityMap.CAMELS) <= 0) return camels = List.of();
        refreshTypeViews();
        return camels;
    }

    /** The ender dragons, in entityMap iteration order. Read only. */
    public List<PacketEntityEnderDragon> enderDragons() {
        if (entityMap.viewCount(EntityMap.ENDER_DRAGONS) <= 0) return enderDragons = List.of();
        refreshTypeViews();
        return enderDragons;
    }

    /** The boats, shulkers and happy ghasts, in entityMap iteration order. Read only. */
    public List<PacketEntity> poseCollisionCandidates() {
        if (entityMap.viewCount(EntityMap.POSE_COLLISION) <= 0) return poseCollisionCandidates = List.of();
        refreshTypeViews();
        return poseCollisionCandidates;
    }

    /** The boats, shulkers and {@link PacketEntityHappyGhast}s, in entityMap iteration order. Read only. */
    public List<PacketEntity> unknownCollisionCandidates() {
        if (entityMap.viewCount(EntityMap.UNKNOWN_COLLISION) <= 0) return unknownCollisionCandidates = List.of();
        refreshTypeViews();
        return unknownCollisionCandidates;
    }

    /**
     * The boats, shulkers, {@link PacketEntityHappyGhast}s and {@link PacketEntityPlayer}s, in entityMap iteration
     * order. Read only, and only until the next entityMap change: the next view read after it refills the list.
     */
    public List<PacketEntity> collisionOrPlayerCandidates() {
        if (entityMap.viewCount(EntityMap.COLLISION_OR_PLAYER) <= 0) {
            collisionOrPlayerCandidates.clear();
            return List.of();
        }
        refreshTypeViews();
        return collisionOrPlayerCandidates;
    }

    // Builds only the views with a nonzero count; the getters return List.of() for the others.
    private void refreshTypeViews() {
        if (typeViewsAt == entityMap.viewMutations) return;
        ArrayList<PacketEntity> pushOrCollide = presized(EntityMap.PUSH_OR_COLLIDE);
        ArrayList<PacketEntity> boatList = presized(EntityMap.BOATS);
        int camelCount = entityMap.viewCount(EntityMap.CAMELS);
        ArrayList<PacketEntityCamel> camelList = camelCount <= 0 ? null : new ArrayList<>(camelCount);
        int dragonCount = entityMap.viewCount(EntityMap.ENDER_DRAGONS);
        ArrayList<PacketEntityEnderDragon> dragonList = dragonCount <= 0 ? null : new ArrayList<>(dragonCount);
        ArrayList<PacketEntity> pose = presized(EntityMap.POSE_COLLISION);
        ArrayList<PacketEntity> unknown = presized(EntityMap.UNKNOWN_COLLISION);
        ArrayList<PacketEntity> collisionOrPlayer = collisionOrPlayerCandidates;
        collisionOrPlayer.clear();
        boolean anyCollisionOrPlayer = entityMap.viewCount(EntityMap.COLLISION_OR_PLAYER) > 0;
        for (PacketEntity entity : entityMap.values()) {
            if (pushOrCollide != null && entity.mayPushOrCollide()) pushOrCollide.add(entity);
            boolean boat = entity.isBoat();
            boolean shulker = entity.type == EntityTypeIds.SHULKER;
            if (boatList != null && boat) boatList.add(entity);
            if (camelList != null && entity instanceof PacketEntityCamel camel) camelList.add(camel);
            if (dragonList != null && entity instanceof PacketEntityEnderDragon dragon) dragonList.add(dragon);
            if (pose != null && (boat || shulker || entity.isHappyGhast())) pose.add(entity);
            boolean collision = boat || shulker || entity instanceof PacketEntityHappyGhast;
            if (unknown != null && collision) unknown.add(entity);
            if (anyCollisionOrPlayer && (collision || entity instanceof PacketEntityPlayer))
                collisionOrPlayer.add(entity);
        }
        pushOrCollideCandidates = pushOrCollide == null ? List.of() : pushOrCollide;
        boats = boatList == null ? List.of() : boatList;
        camels = camelList == null ? List.of() : camelList;
        enderDragons = dragonList == null ? List.of() : dragonList;
        poseCollisionCandidates = pose == null ? List.of() : pose;
        unknownCollisionCandidates = unknown == null ? List.of() : unknown;
        typeViewsAt = entityMap.viewMutations;
    }

    @Nullable
    private ArrayList<PacketEntity> presized(int view) {
        int count = entityMap.viewCount(view);
        return count <= 0 ? null : new ArrayList<>(count);
    }

    private void track(PacketEntity entity) {
        entity.setTracker(this);
        trackedPassengers += entity.passengers.size();
    }

    private void untrack(PacketEntity entity) {
        if (entity.getTracker() != this) return;
        entity.setTracker(null);
        trackedPassengers -= entity.passengers.size();
        if (entity instanceof PacketEntityRavager ravager) {
            player.checkManager.getExplosionHandler().onCountdownEnd(ravager);
        }
    }

    /** Called when an entity clears its heldSeat so {@link #activeHeldSeats} stays current. */
    public void onHeldSeatCleared() {
        if (activeHeldSeats > 0 && --activeHeldSeats == 0) {
            heldRiders.clear();
        }
    }

    /** Called when PacketEntity#mount adds a passenger to an entity in this tracker's entityMap. */
    public void onPassengerAdded() {
        trackedPassengers++;
    }

    /** Called when PacketEntity#eject removes a passenger from an entity in this tracker's entityMap. */
    public void onPassengerRemoved() {
        trackedPassengers--;
    }

    /**
     * Positions the riders of the local player's own riding trees and the {@link #isSeatedShulker} ones, the only
     * riders whose positions are simulated: every other rider is untracked (see
     * {@link #isUntrackedRider(PacketEntity)}).
     */
    public void updatePassengerPositions() {
        if (trackedPassengers == 0) return;
        PacketEntity selfRoot = selfRidingRoot();
        PacketEntity serverRoot = serverVehicleRoot();
        if (selfRoot != null) positionTree(selfRoot);
        if (serverRoot != null && serverRoot != selfRoot) positionTree(serverRoot);
        List<PacketEntity> colliders = unknownCollisionCandidates();
        for (int i = 0, size = colliders.size(); i < size; i++) {
            PacketEntity collider = colliders.get(i);
            PacketEntity vehicle = collider.getRiding();
            if (vehicle != null && vehicle != selfRoot && vehicle != serverRoot && isSeatedShulker(collider)) {
                positionPassenger(vehicle, collider);
            }
        }
    }

    /**
     * Whether {@code entity} is a shulker seated on a root vehicle other than the local Java player.
     * Shulker#canBeCollidedWith admits every living shulker, riding or not, so Entity#collide stops the local player on
     * it at its seat.
     */
    private boolean isSeatedShulker(PacketEntity entity) {
        if (entity.type != EntityTypeIds.SHULKER) return false;
        PacketEntity vehicle = entity.getRiding();
        return vehicle != null
                && vehicle != playerEntity
                && vehicle.getRiding() == null
                && !player.isBedrockMovement();
    }

    private void positionTree(PacketEntity root) {
        for (PacketEntity passenger : root.passengers) {
            tickPassenger(root, passenger);
        }
    }

    /**
     * The root of the local player's riding chain while it rides an entity this player tracks, else null. The
     * riders below it form the own riding tree.
     */
    @Nullable
    public PacketEntity selfRidingRoot() {
        PacketEntity vehicle = playerEntity.getRiding();
        return vehicle == null ? null : trackedRoot(vehicle);
    }

    /**
     * The root above the vehicle the server last put the local player on, which the client may not show it riding
     * yet; its riders are simulated too, so a vehicle switch reads a positioned vehicle.
     */
    @Nullable
    public PacketEntity serverVehicleRoot() {
        Integer vehicleId = vehicles.serverPlayerVehicle;
        if (vehicleId == null) return null;
        PacketEntity vehicle = entityMap.get(vehicleId.intValue());
        return vehicle == null ? null : trackedRoot(vehicle);
    }

    @Nullable
    private PacketEntity trackedRoot(PacketEntity vehicle) {
        PacketEntity root = rootOf(vehicle);
        return root != null && entityMap.get(root.getEntityId()) == root ? root : null;
    }

    /**
     * Whether {@code entity} rides outside the local player's own riding trees and is no {@link #isSeatedShulker}. Its
     * position is not simulated, so nothing may read its boxes or position: checks and collision skip it until it
     * dismounts.
     */
    public boolean isUntrackedRider(PacketEntity entity) {
        if (entity.getRiding() == null || isSeatedShulker(entity)) return false;
        if (playerEntity.getRiding() == null && vehicles.serverPlayerVehicle == null) return true;
        return isUntrackedRider(entity, selfRidingRoot(), serverVehicleRoot());
    }

    /**
     * {@link #isUntrackedRider(PacketEntity)} given {@link #selfRidingRoot()} and {@link #serverVehicleRoot()} read
     * since the last riding, server vehicle or entityMap change.
     */
    public boolean isUntrackedRider(
            PacketEntity entity, @Nullable PacketEntity selfRidingRoot, @Nullable PacketEntity serverVehicleRoot) {
        if (entity.getRiding() == null || isSeatedShulker(entity)) return false;
        // Every root, and a cycle's null, differs from two null roots.
        if (selfRidingRoot == null && serverVehicleRoot == null) return true;
        PacketEntity root = rootOf(entity);
        return root == null || root != selfRidingRoot && root != serverVehicleRoot;
    }

    /**
     * Before an untracked rider leaves its vehicle: anchors it at the seat its vehicle chain gives it now, the
     * position the client leaves the vehicle from, so its normal tracking resumes from there and not from wherever
     * it was when it stopped being simulated. Call it before any rider of the same change leaves: the seat depends
     * on the vehicle's passenger list. A followed InterpolationHandler that still runs moves the rider on from the seat.
     */
    public void settleIfUntrackedRider(PacketEntity rider) {
        if (!isUntrackedRider(rider)) return;
        SimpleCollisionBox seat = untrackedRiderSeat(rider, 0);
        if (seat == null) {
            rider.markPositionInexact();
            return;
        }
        rider.settleAtSeat(player, seat);
        keepRunningHandler(rider, seat);
    }

    // Entity#stopRiding leaves the rider's InterpolationHandler alone.
    private void keepRunningHandler(PacketEntity rider, SimpleCollisionBox seat) {
        RiderInterpolation handler = rider.riderInterpolation;
        if (handler != null && handler.knowsPushPlace()) handler.leave(player, rider, seat);
    }

    /**
     * Before a rider leaves its vehicle by a passenger list that omits it or by the vehicle's removal: anchors it where
     * Entity#stopRiding leaves it on the client, the seat it holds now. Call it before any rider of the same change
     * leaves.
     */
    public void settleDroppedRider(PacketEntity rider) {
        if (isUntrackedRider(rider)) {
            settleIfUntrackedRider(rider);
        } else if (!player.isBedrockMovement() && rider != playerEntity) {
            // No tick has seated it since it was held.
            if (rider.heldSeat != null) rider.setPassengerPosition(player, rider.heldSeat.box());
            rider.settleAtCommittedSeat(player);
            // setPassengerPosition leaves a stepped path of the rider's own running.
            if (rider.newPacketLocation == null || !rider.newPacketLocation.usesSteppedInterpolation()) {
                keepRunningHandler(rider, rider.getPossibleMovementCollisionBoxes().copy());
            }
        }
    }

    /**
     * Before the client moves {@code vehicle} outside its tick: Entity#snapTo and Entity#setPos move the vehicle alone,
     * so each untracked rider keeps the seat it holds now until {@link #seatHeldRiders}. A vehicle outside the loaded
     * chunks snaps to every position sync and has no such tick (ClientLevel#tickEntities).
     */
    public void holdRiderSeats(PacketEntity vehicle) {
        for (PacketEntity rider : vehicle.passengers) {
            holdSeatOf(rider);
        }
    }

    private void holdSeatOf(PacketEntity rider) {
        // A rider above a held one is held too or takes its seat from the held one.
        if (rider.heldSeat != null || !isUntrackedRider(rider)) return;
        SimpleCollisionBox seat = untrackedRiderSeat(rider, 0);
        SimpleCollisionBox pushBox = untrackedRiderPushBox(rider);
        if (seat == null || pushBox == null) return;
        holdSeat(rider, new PacketEntity.HeldSeat(seat, pushBox));
        holdRiderSeats(rider);
    }

    private void holdSeat(PacketEntity rider, PacketEntity.HeldSeat seat) {
        boolean wasNull = rider.heldSeat == null;
        rider.heldSeat = seat;
        if (wasNull) {
            if (!heldRiders.contains(rider)) heldRiders.add(rider);
            activeHeldSeats++;
            if (heldRiders.size() > activeHeldSeats * 2 + 16) compactHeldRiders();
        }
    }

    private void compactHeldRiders() {
        for (int i = heldRiders.size() - 1; i >= 0; i--) {
            if (heldRiders.get(i).heldSeat == null) heldRiders.remove(i);
        }
        activeHeldSeats = heldRiders.size();
    }

    /** Whether no client tick seats the passengers of {@code vehicle}: ClientLevel does not tick its root. */
    public boolean seatsNoPassengers(PacketEntity vehicle) {
        PacketEntity root = vehicle.getRiding() == null ? vehicle : rootOf(vehicle);
        return root != null && !isTicking(root);
    }

    /** Where {@code entity} stands or sits now, for {@link #holdWhereItStood}. */
    public PacketEntity.HeldSeat placeOf(PacketEntity entity) {
        if (entity.heldSeat != null) return entity.heldSeat;
        SimpleCollisionBox box = currentMovementBox(entity).copy();
        SimpleCollisionBox pushBox = isUntrackedRider(entity) ? untrackedRiderPushBox(entity) : null;
        return new PacketEntity.HeldSeat(box, pushBox == null ? box : pushBox);
    }

    /**
     * After {@code rider} mounts a vehicle, whose next tick seats it: Entity#startRiding moves nothing. A rider of the
     * local player's own tree keeps its place for the time it leaves that tree.
     */
    public void holdWhereItStood(PacketEntity rider, PacketEntity.HeldSeat stood) {
        if (rider.heldSeat == null && rider != getSelf()) holdSeat(rider, stood);
    }

    /** After Entity#snapTo of {@code entity} to {@code box}: a rider stays there until its vehicle's next tick. */
    public void holdWhereItSnapped(PacketEntity entity, SimpleCollisionBox box) {
        if (entity.getRiding() == null || entity == getSelf()) return;
        holdSeat(entity, new PacketEntity.HeldSeat(box, box));
    }

    /** Seats the held riders of every root the client ticks. */
    public void seatHeldRiders() {
        if (activeHeldSeats == 0) {
            if (!heldRiders.isEmpty()) heldRiders.clear();
            return;
        }
        boolean frozen = areTicksFrozen();
        for (int i = heldRiders.size() - 1; i >= 0; i--) {
            PacketEntity rider = heldRiders.get(i);
            if (rider.heldSeat == null) {
                heldRiders.remove(i);
                continue;
            }
            PacketEntity root = rootOf(rider);
            if (root != null
                    && isTicking(root)
                    && !(frozen && !containsPlayer(root))
                    && isTickingAt(rider, rider.heldSeat.box())) {
                rider.heldSeat = null;
                if (activeHeldSeats > 0) activeHeldSeats--;
                heldRiders.remove(i);
            }
        }
        if (heldRiders.isEmpty()) activeHeldSeats = 0;
    }

    // Entity#rideTick seats the riders of a ticked root; ClientLevel#tickPassenger skips one that does not tick itself.
    private void seatHeldPassengers(PacketEntity vehicle, int depth) {
        if (depth > entityMap.size()) return;
        List<PacketEntity> passengers = vehicle.passengers;
        for (int i = 0, size = passengers.size(); i < size; i++) {
            PacketEntity passenger = passengers.get(i);
            if (passenger.heldSeat != null && isTickingAt(passenger, passenger.heldSeat.box())) clearHeldSeat(passenger);
            if (activeHeldSeats > 0 && !passenger.passengers.isEmpty()) {
                seatHeldPassengers(passenger, depth + 1);
            }
        }
    }

    private void clearHeldSeat(PacketEntity rider) {
        if (rider.heldSeat == null) return;
        rider.heldSeat = null;
        onHeldSeatCleared();
    }

    /**
     * Whether ClientLevel#tickPassenger, called below a ticking root, reaches untracked {@code rider} within
     * {@code box}: it skips a non-player outside the loaded chunks and everyone riding it.
     */
    public boolean ticksRider(PacketEntity rider, SimpleCollisionBox box) {
        if (!isTickingAt(rider, box)) return false;
        PacketEntity vehicle = rider.getRiding();
        for (int hops = 0; vehicle != null && vehicle.getRiding() != null && hops <= entityMap.size(); hops++) {
            if (!isTickingAt(vehicle, currentMovementBox(vehicle))) return false;
            vehicle = vehicle.getRiding();
        }
        return true;
    }

    private boolean isTickingAt(PacketEntity entity, SimpleCollisionBox box) {
        return entity.type == EntityTypeIds.PLAYER
                || player.compensatedWorld.isChunkLoaded(
                        CultMath.floor((box.minX + box.maxX) / 2.0D) >> 4,
                        CultMath.floor((box.minZ + box.maxZ) / 2.0D) >> 4);
    }

    /**
     * The movement box of {@code entity} as the client has it now; for an untracked rider, computed from its vehicle
     * chain on this call. For event-driven readers only: it allocates for every untracked rider in the chain.
     */
    public SimpleCollisionBox currentMovementBox(PacketEntity entity) {
        if (isUntrackedRider(entity)) {
            SimpleCollisionBox seat = untrackedRiderSeat(entity, 0);
            if (seat != null) return seat;
        }
        return entity.getPossibleMovementCollisionBoxes();
    }

    // AbstractBoat#canBeCollidedWith stays true while riding. Entity#positionRider uses a fixed
    // attachment on a minecart. Capture it before holdWhereItStood restores the pre-ride box.
    void recordCartBoatShape(PacketEntity boat, PacketEntity cart) {
        if (cart.getRiding() != null || !isUntrackedRider(boat)) return;
        SimpleCollisionBox root = cart.getPossibleMovementCollisionBoxes();
        boat.cartBoatShape = currentMovementBox(boat)
                .copy()
                .offset(-(root.minX + root.maxX) / 2, -root.minY, -(root.minZ + root.maxZ) / 2);
    }

    /** Only the cached attachment and the root supply collision geometry. Never use an interpolation envelope. */
    public boolean cartBoatCollision(PacketEntity boat, SimpleCollisionBox out, SimpleCollisionBox scratch) {
        if (boat.cartBoatShape == null) return false;
        PacketEntity cart = boat.getRiding();
        if (cart == null || cart.getRiding() != null) return false;
        if (boat.heldSeat != null) {
            out.set(boat.heldSeat.box());
            return holdsOnePosition(boat, out);
        }
        cart.getPossibleMovementCollisionBoxes(out, scratch);
        if (!holdsOnePosition(cart, out)) return false;
        double x = (out.minX + out.maxX) / 2;
        double y = out.minY;
        double z = (out.minZ + out.maxZ) / 2;
        out.set(boat.cartBoatShape).offset(x, y, z);
        return true;
    }

    /** Entity#position of {@code entity}; an untracked rider's own stays where it mounted, so its seat counts. */
    public Vec3 currentPosition(PacketEntity entity) {
        return isUntrackedRider(entity) ? feet(currentMovementBox(entity)) : entity.clientPhysicalPosition;
    }

    /**
     * Whether the seat of untracked {@code rider} can lie horizontally within {@code near}, without computing it.
     * Passenger and vehicle attachment points lie within their entity's width, so each hop seats a rider within its
     * vehicle's width plus its own width of the vehicle's centre, and the seat stays inside the root's box widened by
     * those widths. Allocates nothing; {@code rootBox} and {@code scratch} are working space.
     */
    public boolean untrackedRiderMayReach(
            PacketEntity rider, SimpleCollisionBox near, SimpleCollisionBox rootBox, SimpleCollisionBox scratch) {
        double margin = 0.0D;
        PacketEntity entity = rider;
        for (int hops = 0; entity.getRiding() != null && entity.heldSeat == null; hops++) {
            if (hops > entityMap.size()) return true;
            PacketEntity vehicle = entity.getRiding();
            margin += BoundingBoxSize.getWidth(player, vehicle) + BoundingBoxSize.getWidth(player, entity);
            entity = vehicle;
        }
        if (entity.heldSeat != null) rootBox.set(entity.heldSeat.pushBox());
        else entity.getPossibleMovementCollisionBoxes(rootBox, scratch);
        return rootBox.minX - margin < near.maxX
                && rootBox.maxX + margin > near.minX
                && rootBox.minZ - margin < near.maxZ
                && rootBox.maxZ + margin > near.minZ;
    }

    /**
     * The position box untracked {@code rider} may push from: its seat, widened by every position the root of its
     * vehicle chain may hold. Null inside a riding cycle. Allocates; rule far riders out with
     * {@link #untrackedRiderMayReach} first.
     */
    @Nullable
    public SimpleCollisionBox untrackedRiderPushBox(PacketEntity rider) {
        if (rider.heldSeat != null) return rider.heldSeat.pushBox().copy();
        PacketEntity root = rootOf(rider);
        SimpleCollisionBox seat = root == null ? null : untrackedRiderSeat(rider, 0);
        if (seat == null) return null;
        SimpleCollisionBox rootBox = root.getPossibleMovementCollisionBoxes();
        // The seat follows the root's centre and feet, which range over the root's box less one root size.
        double width = BoundingBoxSize.getWidth(player, root);
        double spreadX = Math.max(0.0D, (rootBox.maxX - rootBox.minX - width) / 2.0D);
        double spreadZ = Math.max(0.0D, (rootBox.maxZ - rootBox.minZ - width) / 2.0D);
        double spreadY =
                Math.max(0.0D, rootBox.maxY - rootBox.minY - Math.abs(BoundingBoxSize.getHeight(player, root)));
        seat.minX -= spreadX;
        seat.maxX += spreadX;
        seat.minZ -= spreadZ;
        seat.maxZ += spreadZ;
        seat.maxY += spreadY;
        seat.minY -= posedSeatDrop(rider);
        return seat;
    }

    // Avatar#POSES lowers a posed avatar's passenger point, which falls back to its current height.
    private double posedSeatDrop(PacketEntity rider) {
        double drop = 0.0D;
        PacketEntity entity = rider;
        for (int hops = 0; hops <= entityMap.size(); hops++) {
            PacketEntity vehicle = entity.getRiding();
            if (vehicle == null) break;
            if (vehicle.isAvatar()) {
                drop += Math.max(
                        0.0F,
                        PacketEntity.avatarHeight(EntityPose.STANDING, vehicle.dimensionScale) - vehicle.leastPoseHeight());
            }
            if (!isUntrackedRider(vehicle)) break;
            entity = vehicle;
        }
        return drop;
    }

    /**
     * Starts following the InterpolationHandler of {@code rider}, which just mounted from riding nothing, from the
     * handler it brings from where it stands. Remote players of the 1.21.11 to 26.2 clients and, from 26.3, every
     * rider that pushes and has a SteppedInterpolationHandler are modelled.
     */
    public void startUntrackedRiderInterpolation(PacketEntity rider) {
        if (player.isBedrockMovement()) return;
        SimpleCollisionBox box = rider.getPossibleMovementCollisionBoxes();
        Vec3 position = holdsOnePosition(rider, box) ? feet(box) : null;
        ReachInterpolationData handler = rider.newPacketLocation;
        RiderInterpolation interpolation = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)
                ? steppedRiderInterpolation(rider, position, handler)
                : lerpedRiderInterpolation(rider, position, handler);
        if (interpolation == null) return;
        if (rider.riderInterpolation == null) interpolatingRiders.add(rider);
        rider.riderInterpolation = interpolation;
    }

    @Nullable
    private RiderInterpolation steppedRiderInterpolation(
            PacketEntity rider, @Nullable Vec3 position, @Nullable ReachInterpolationData handler) {
        return rider.isLivingEntity()
                        && rider.mayPushOrCollide()
                        && handler != null
                        && handler.usesSteppedInterpolation()
                ? new SteppedRiderInterpolation(handler, position)
                : null;
    }

    @Nullable
    private RiderInterpolation lerpedRiderInterpolation(
            PacketEntity rider, @Nullable Vec3 position, @Nullable ReachInterpolationData handler) {
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_21_11) || !(rider instanceof PacketEntityPlayer)) {
            return null;
        }
        boolean running = handler != null
                && handler.hasActiveInterpolationTarget()
                && !rider.spawnPlacedWithoutInterpolation(player);
        boolean exactStep = running && handler.getExactInterpolationStep() >= 0;
        return new UntrackedRiderInterpolation(
                position,
                exactStep ? feet(handler.getExactMovementLocation()) : null,
                exactStep ? handler.targetPosition() : null,
                running ? handler.remainingPathTicks() : 0,
                running ? handler.getTargetYaw() : rider.clientPhysicalYaw,
                running ? handler.getTargetPitch() : rider.clientPhysicalPitch);
    }

    /**
     * Before the client tick steps any vehicle: a root that ticks seats its riders in the same tick, also when that
     * tick takes it out of the loaded chunks.
     */
    public void findRideTicks() {
        // LocalPlayer#tick sends a mounted Rot inside ClientLevel#tickPassenger. Each vehicle above the player
        // has already taken its ride tick, even when its column is missing from the compensated world.
        PacketEntity tickedVehicle =
                player.packetStateData.hasPassengerRotationThisClientTick() ? playerEntity.getRiding() : null;
        if (activeHeldSeats > 0 && tickedVehicle != null) {
            PacketEntity vehicle = tickedVehicle;
            for (int hops = 0; vehicle.getRiding() != null && hops <= entityMap.size(); hops++) {
                clearHeldSeat(vehicle);
                vehicle = vehicle.getRiding();
            }
            // tickPassenger always ticks the other players on the same vehicle.
            for (PacketEntity rider : tickedVehicle.passengers) {
                if (rider instanceof PacketEntityPlayer) clearHeldSeat(rider);
            }
        }
        for (int i = 0, size = interpolatingRiders.size(); i < size; i++) {
            PacketEntity rider = interpolatingRiders.get(i);
            RiderInterpolation interpolation = rider.riderInterpolation;
            if (interpolation == null) continue;
            if (tickedVehicle != null && rider.getRiding() == tickedVehicle && rider instanceof PacketEntityPlayer) {
                interpolation.setRideTicks(true);
            } else {
                interpolation.setRideTicks(takesRideTick(rider, interpolation));
            }
        }
    }

    private boolean takesRideTick(PacketEntity rider, RiderInterpolation interpolation) {
        if (seatsNoPassengers(rider)) return false;
        PacketEntity vehicle = rider.getRiding();
        // A player is skipped only with a vehicle that is itself a rider; an idle handler takes no step to skip.
        if (!interpolation.running()
                || rider instanceof PacketEntityPlayer && (vehicle == null || vehicle.getRiding() == null)) return true;
        return ticksRider(rider, currentMovementBox(rider));
    }

    /**
     * Takes each followed rider's ride tick, once the client tick has stepped every vehicle, those that share the local
     * player's vehicle included: they push it from the tick it leaves. Riders of the roots held after the local player
     * tick with them in {@link #tickClientEntitiesAfterSelf()}.
     */
    public void tickUntrackedRiderInterpolations() {
        tickUntrackedRiderInterpolations(false);
    }

    private void tickUntrackedRiderInterpolations(boolean heldRoots) {
        for (int i = interpolatingRiders.size() - 1; i >= 0; i--) {
            PacketEntity rider = interpolatingRiders.get(i);
            RiderInterpolation interpolation = rider.riderInterpolation;
            if (interpolation == null
                    || rider.getTracker() != this
                    || rider.getRiding() == null) {
                rider.riderInterpolation = null;
                interpolatingRiders.remove(i);
                continue;
            }
            PacketEntity root = rootOf(rider);
            // ClientLevel#tickPassenger runs no rideTick below a root that does not tick, so the handler stands still.
            if (root != null && !interpolation.rideTicks()) continue;
            if (heldRoots ? root == null || !rootsAfterSelf.contains(root) : root != null && rootsAfterSelf.contains(root)) {
                continue;
            }
            if (root == null) {
                interpolation.lose();
                continue;
            }
            interpolation.tick(player, rider, mayNeedSeat(rider, interpolation) ? oneSeat(rider, root) : null);
        }
    }

    // Whether a packet before the rider's next ride tick can bring it to the player: only then does its seat matter.
    private boolean mayNeedSeat(PacketEntity rider, RiderInterpolation interpolation) {
        if (rider instanceof PacketEntityPlayer || interpolation.running()) return true;
        SimpleCollisionBox near = nearPlayerBox.set(player.boundingBox).expand(NEAR_RIDER_DISTANCE);
        return untrackedRiderMayReach(rider, near, nearRiderBox, nearRiderScratch);
    }

    // The feet position Entity#positionRider gives rider while its root holds one position, else null. The client tick
    // has stepped the root; ClientLevel#tickPassenger seats every vehicle between it and the rider before the rider.
    @Nullable
    private Vec3 oneSeat(PacketEntity rider, PacketEntity root) {
        if (!holdsOnePosition(root, root.getPossibleMovementCollisionBoxes())) return null;
        SimpleCollisionBox seat = riderSeat(rider, true, 0);
        return seat == null ? null : feet(seat);
    }

    private static Vec3 feet(SimpleCollisionBox box) {
        return new Vec3((box.minX + box.maxX) / 2.0D, box.minY, (box.minZ + box.maxZ) / 2.0D);
    }

    // Whether box, one of entity's possible boxes, is a single box of the entity's size.
    private boolean holdsOnePosition(PacketEntity entity, SimpleCollisionBox box) {
        double width = BoundingBoxSize.getWidth(player, entity);
        double height = Math.abs(BoundingBoxSize.getHeight(player, entity));
        return Math.abs(box.maxX - box.minX - width) < ONE_POSITION_EPSILON
                && Math.abs(box.maxZ - box.minZ - width) < ONE_POSITION_EPSILON
                && Math.abs(box.maxY - box.minY - height) < ONE_POSITION_EPSILON;
    }

    // The seat box positionPassenger would give rider, with every untracked vehicle above it seated the same way.
    @Nullable
    private SimpleCollisionBox untrackedRiderSeat(PacketEntity rider, int hops) {
        return riderSeat(rider, false, hops);
    }

    // With fromRoot, the vehicles of the local player's own trees are seated like untracked ones: their own places are
    // the last tick's until updatePassengerPositions.
    @Nullable
    private SimpleCollisionBox riderSeat(PacketEntity rider, boolean fromRoot, int hops) {
        PacketEntity vehicle = rider.getRiding();
        if (vehicle == null || hops > entityMap.size()) return null;
        if (rider.heldSeat != null) return rider.heldSeat.box().copy();
        SimpleCollisionBox vehicleBox;
        if (isUntrackedRider(vehicle) || fromRoot && vehicle != playerEntity && vehicle.getRiding() != null) {
            vehicleBox = riderSeat(vehicle, fromRoot, hops + 1);
            if (vehicleBox == null) return null;
        } else {
            vehicleBox = vehicle.getPossibleMovementCollisionBoxes();
        }
        Vec3 seat = BoundingBoxSize.getRidingOffsetFromVehicle(vehicle, rider, player, vehicleBox);
        return GetBoundingBox.getPacketEntityBoundingBox(player, seat.x, seat.y, seat.z, rider);
    }

    /**
     * Whether a set_passengers or remove_entities naming {@code entityIds} may change the local player's passengers:
     * one of them rides it, or the last set_passengers for it named one.
     */
    public boolean mayChangeSelfPassengers(List<Integer> entityIds) {
        for (int id : entityIds) {
            if (sentSelfPassengers.contains(id)) return true;
            for (PacketEntity passenger : playerEntity.passengers) {
                if (passenger.getEntityId() == id) return true;
            }
        }
        return false;
    }

    /**
     * Records a set_passengers for the local player, which the client applies on answering {@code transaction}.
     * ClientPacketListener#handleSetEntityPassengersPacket ejects and re-seats the passengers within one handler, so
     * a list naming a passenger the client holds leaves the player a vehicle at every tick before and after it.
     */
    public void sentSelfPassengers(List<Integer> passengers, int transaction) {
        sentSelfPassengers = List.copyOf(passengers);
        if (passengers.isEmpty()) markSelfPassengersChange(transaction);
    }

    /**
     * Records a sent change that may leave the local player without passengers, which the client holds on answering
     * {@code transaction}.
     */
    public void markSelfPassengersChange(int transaction) {
        selfPassengersMayEmptyUntil = Math.max(selfPassengersMayEmptyUntil, transaction);
    }

    /**
     * Whether Entity#push certainly leaves the local player alone because it isVehicle: no unanswered change may have
     * left it without passengers. Text displays don't count, some clients take the push with a name tag on them.
     */
    public boolean selfCertainlyUnpushable() {
        if (player.lastTransactionReceived.get() < selfPassengersMayEmptyUntil) return false;
        for (PacketEntity passenger : playerEntity.passengers) {
            if (passenger.type != EntityTypeIds.TEXT_DISPLAY) return true;
        }
        return false;
    }

    public void removeEntity(int entityID) {
        removeEntity(entityID, vehicles.serverVehicleSends());
    }

    /** Removes the entity whose removal was sent when {@code vehicleSends} server vehicles had been. */
    public void removeEntity(int entityID, int vehicleSends) {
        PacketEntity previousRoot = playerEntity.getRiding();
        PacketEntity removing = entityMap.get(entityID);
        if (removing != null) {
            for (PacketEntity passenger : removing.passengers) settleDroppedRider(passenger);
        }
        PacketEntity entity = entityMap.remove(entityID);
        if (entity == null) return;
        untrack(entity);
        addOrder.remove(entity);
        addOrderMapped = false;

        vehicles.vehicleRemovalHandled(entityID, vehicleSends);
        Vec3 dismountSeat = dismountSeat(entity);
        for (PacketEntity passenger : new ArrayList<>(entity.passengers)) {
            passenger.eject();
        }
        if (previousRoot != null && playerEntity.getRiding() == null) localPlayerDismounted();
        if (dismountSeat != null) commitDismountSeat(dismountSeat);
        // Entity#setRemoved stops a discarded entity riding.
        entity.eject();
        if (player.isBedrockMovement()) {
            vehicles.seedStartingVelocityIfRootChanged(previousRoot);
            if (previousRoot == null)
                player.getSetbackTeleportUtil().vehicleTeleports().transferBedrockVehicleSetback(entityID);
        } else if (previousRoot != null) {
            player.getSetbackTeleportUtil().vehicleTeleports().reissueDroppedVehicleSetback();
        }
    }

    public Integer getJumpAmplifier() {
        return getPotionLevelForPlayer(MovementEffect.JUMP_BOOST);
    }

    public Integer getLevitationAmplifier() {
        return getPotionLevelForPlayer(MovementEffect.LEVITATION);
    }

    public Integer getSlowFallingAmplifier() {
        return getPotionLevelForPlayer(MovementEffect.SLOW_FALLING);
    }

    public Integer getDolphinsGraceAmplifier() {
        return getPotionLevelForPlayer(MovementEffect.DOLPHINS_GRACE);
    }

    public Integer getPotionLevelForPlayer(MovementEffect type) {
        PacketEntity desiredEntity = getEntityInControl();

        HashMap<MovementEffect, Integer> effects = desiredEntity.potionsMap;
        if (effects == null) return null;

        return effects.get(type);
    }

    public boolean hasPotionEffect(MovementEffect type) {
        HashMap<MovementEffect, Integer> effects = playerEntity.potionsMap;
        if (effects == null) return false;
        return effects.containsKey(type);
    }

    public PacketEntity getEntityInControl() {
        return playerEntity.getRiding() != null ? playerEntity.getRiding() : playerEntity;
    }

    /** The ClientLevel#tickEntities place of {@code entity}; a passenger ticks with the root of its vehicle chain. */
    public long clientTickOrder(PacketEntity entity) {
        if (entity.getRiding() == null) return entity.getClientTickOrder();
        PacketEntity root = rootOf(entity);
        return root == null ? entity.getClientTickOrder() : root.getClientTickOrder();
    }

    /** The root of the local player's riding chain, the player itself while it rides nothing; null in a cycle. */
    @Nullable
    public PacketEntity rootOfSelf() {
        return rootOf(playerEntity);
    }

    /**
     * Entity#isPassengerOfSameVehicle against the local player, which makes Entity#push skip the pair, given
     * {@link #rootOfSelf()} read since the last riding change.
     */
    public boolean sharesRootVehicleWithSelf(PacketEntity entity, @Nullable PacketEntity rootOfSelf) {
        PacketEntity root = rootOf(entity);
        return root != null && root == rootOfSelf;
    }

    // Null inside a riding cycle (a server mounting a vehicle on its own passenger), which has no root.
    @Nullable
    private PacketEntity rootOf(PacketEntity entity) {
        PacketEntity root = entity;
        for (int hops = 0; root.getRiding() != null; hops++) {
            if (hops > entityMap.size()) return null;
            root = root.getRiding();
        }
        return root;
    }

    /** Whether {@code entity} rides {@code vehicle} directly or through other vehicles; a riding cycle ends the walk. */
    public boolean ridesIndirectly(PacketEntity entity, PacketEntity vehicle) {
        PacketEntity riding = entity.getRiding();
        for (int hops = 0; riding != null && hops <= entityMap.size(); hops++, riding = riding.getRiding()) {
            if (riding == vehicle) return true;
        }
        return false;
    }

    // TODO: This doesn't belong here at all
    public double getPlayerMovementSpeed() {
        double speed = player.compensatedEntities.getSelf().playerSpeed;
        return CultMath.clampFloat((float) speed, 0.0F, 1024.0F);
    }

    /**
     * LivingEntity#getSpeed for each minecraft:sprinting modifier the client may hold in {@code outcome}: the held one
     * or none, and vanilla's after a possible attack reset or, with {@code canonical}, for a sprint the client may
     * start.
     */
    public double[] getPossiblePlayerMovementSpeeds(boolean canonical, ClientSprintState.Outcome outcome) {
        ClientSprintState state = player.sprintState;
        double canonicalSpeed = sprintingSpeed(SPRINTING_SPEED_MODIFIER);
        if (outcome == ClientSprintState.Outcome.CANONICAL) return new double[] {canonicalSpeed};
        AttributeModifier held = state.heldModifier();
        double current = held == null ? getPlayerMovementSpeed() : sprintingSpeed(held);
        boolean withCanonical = canonical
                || switch (outcome) {
                    case ANY -> state.outcomeOpen();
                    case PRIOR -> state.canonicalPossible();
                    default -> false;
                };
        if (!withCanonical || SPRINTING_SPEED_MODIFIER.equals(held)) {
            return new double[] {current};
        }
        return new double[] {current, canonicalSpeed};
    }

    /** The largest of {@link #getPossiblePlayerMovementSpeeds}. */
    public double getMaxPlayerMovementSpeed(boolean canonical, ClientSprintState.Outcome outcome) {
        double max = 0.0D;
        for (double speed : getPossiblePlayerMovementSpeeds(canonical, outcome)) max = Math.max(max, speed);
        return max;
    }

    private double sprintingSpeed(AttributeModifier sprinting) {
        double speed = player.compensatedEntities.getSelf().playerSpeedWith(sprinting);
        return CultMath.clampFloat((float) speed, 0.0F, 1024.0F);
    }

    // NetHandlerPlayClient#handleEntityProperties only updates attributes present
    // in the client's attribute map. Via drops attributes older clients lack.
    private boolean supportsAttributes(ClientVersion since) {
        return player.isBedrockMovement() || player.getClientVersion().isNewerThanOrEquals(since);
    }

    /** Applies objects, which the client has handled. */
    public void updateAttributes(int entityID, List<AttributeSnapshot> objects) {
        boolean selfScaleChanged = false;
        if (entityID == player.entityID) {
            for (AttributeSnapshot snapshot : objects) {
                if (!player.isBedrockMovement()) player.combatAttributes.onServerSnapshot(snapshot);
                if (matchesAttribute(snapshot, "movement_speed")) {

                    AttributeModifier foundSprintingModifier = null;
                    for (AttributeModifier modifier : snapshot.modifiers()) {
                        if (modifier.id().equals(SPRINTING_MODIFIER_ID)) {
                            foundSprintingModifier = modifier;
                        }
                    }

                    // The server replaces the client's sprinting modifier without touching its sprint flag
                    if (!player.isBedrockMovement()) player.sprintState.onServerModifier(foundSprintingModifier);
                }

                if (matchesAttribute(snapshot, "scale")) {
                    selfScaleChanged = true;
                }

                // 26.2 attributes (Attributes#BOUNCINESS / FRICTION_MODIFIER /
                // AIR_DRAG_MODIFIER). Matched by registry path because the static
                // constants do not exist on pre-26.2 servers.
                boolean since26_2 = matchesAttribute(snapshot, "bounciness")
                        || matchesAttribute(snapshot, "friction_modifier")
                        || matchesAttribute(snapshot, "air_drag_modifier");
                if (!since26_2 || supportsAttributes(ClientVersion.V_26_2)) {
                    player.compensatedEntities.getSelf().onAttributeSnapshot(snapshot);
                }

                if (matchesAttribute(snapshot, "block_interaction_range")) {
                    player.compensatedEntities.getSelf().blockInteractionRange.onServerSnapshot(snapshot);
                }

                if (matchesAttribute(snapshot, "entity_interaction_range")) {
                    player.compensatedEntities.getSelf().entityInteractionRange.onServerSnapshot(snapshot);
                }

                if (matchesAttribute(snapshot, "sneaking_speed")) {
                    player.compensatedEntities.getSelf().sneakingSpeed.onServerSnapshot(snapshot);
                }
            }
        }

        PacketEntity entity = player.compensatedEntities.getEntity(entityID);
        // ClientPacketListener#handleUpdateAttributes drops the update for an id the client lacks.
        if (entity == null && entityID != player.entityID) return;

        if (entity != null && entityID != player.entityID) {
            for (AttributeSnapshot snapshot : objects) {
                if (matchesAttribute(snapshot, "scale")) {
                    scaleEntity(entity, (float) calculateAttribute(snapshot, 0.0625, 16.0));
                }

                if (matchesAttribute(snapshot, "gravity")) {
                    entity.gravity = calculateAttribute(snapshot, -1.0, 1.0);
                }

                if (matchesAttribute(snapshot, "step_height")) {
                    entity.stepHeightAttribute = calculateAttribute(snapshot, 0.0, 10.0);
                }

                if (matchesAttribute(snapshot, "movement_efficiency")) {
                    entity.movementEfficiency = calculateAttribute(snapshot, 0.0, 1.0);
                }

                if (matchesAttribute(snapshot, "water_movement_efficiency")) {
                    entity.waterMovementEfficiency = calculateAttribute(snapshot, 0.0, 1.0);
                }

                if (supportsAttributes(ClientVersion.V_26_2) && matchesAttribute(snapshot, "bounciness")) {
                    entity.bounciness = calculateAttribute(snapshot, 0.0, 1.0);
                }

                if (supportsAttributes(ClientVersion.V_26_2) && matchesAttribute(snapshot, "friction_modifier")) {
                    entity.frictionModifier = calculateAttribute(snapshot, 0.0, 2048.0);
                }

                if (supportsAttributes(ClientVersion.V_26_2) && matchesAttribute(snapshot, "air_drag_modifier")) {
                    entity.airDragModifier = calculateAttribute(snapshot, 0.0, 2048.0);
                }
            }
        }

        if (entity instanceof PacketEntityHorse horse) {
            for (AttributeSnapshot snapshot : objects) {
                if (matchesAttribute(snapshot, "movement_speed")) {
                    horse.movementSpeedAttribute = (float) calculateAttribute(snapshot, 0.0, 1024.0);
                }

                if (matchesAttribute(snapshot, "jump_strength")) {
                    horse.jumpStrength = calculateAttribute(snapshot, 0.0, 32.0);
                }
            }
        }

        if (entity instanceof PacketEntityRideable) {
            for (AttributeSnapshot snapshot : objects) {
                if (matchesAttribute(snapshot, "movement_speed")) {
                    ((PacketEntityRideable) entity).movementSpeedAttribute = calculateAttribute(snapshot, 0.0, 1024.0);
                    if (entity instanceof PacketEntityStrider strider) {
                        strider.onMovementSpeed(snapshot, value -> calculateAttribute(value, 0.0, 1024.0));
                    }
                }

                if (matchesAttribute(snapshot, "flying_speed")) {
                    ((PacketEntityRideable) entity).flyingSpeedAttribute =
                            (float) calculateAttribute(snapshot, 0.0, 1024.0);
                }
            }
        }

        if (entity instanceof PacketEntityHappyGhast happyGhast) {
            for (AttributeSnapshot snapshot : objects) {
                if (matchesAttribute(snapshot, "movement_speed")) {
                    happyGhast.movementSpeedAttribute = (float) calculateAttribute(snapshot, 0.0, 1024.0);
                }

                if (matchesAttribute(snapshot, "flying_speed")) {
                    happyGhast.flyingSpeedAttribute = (float) calculateAttribute(snapshot, 0.0, 1024.0);
                }
            }
        }

        if (entity instanceof PacketEntityNautilus nautilus) {
            for (AttributeSnapshot snapshot : objects) {
                if (matchesAttribute(snapshot, "movement_speed")) {
                    nautilus.movementSpeedAttribute = calculateAttribute(snapshot, 0.0, 1024.0);
                }
            }
        }

        // A Java player's own dimensions refresh at LivingEntity#tick's end; the vehicle runner has no such refresh.
        if (selfScaleChanged
                && (player.isBedrockMovement()
                        || player.compensatedEntities.getSelf().inVehicle())) {
            float pickScale = player.pickScale;
            player.refreshPlayerPose();
            if (!player.isBedrockMovement()) player.pickScale = pickScale;
        }
    }

    /**
     * ClientPacketListener#handleUpdateAttributes only marks the scale; LivingEntity#tick ends with
     * refreshDirtyAttributes, which refreshes the dimensions. Until that tick the entity keeps its box, its riders
     * their seats and an entity riding its own.
     */
    private void scaleEntity(PacketEntity entity, float scale) {
        if (player.isBedrockMovement()) {
            entity.onScale(scale);
            entity.refreshDimensions(player);
            return;
        }
        holdSeatOf(entity);
        holdRiderSeats(entity);
        entity.onScale(scale);
        if (!player.knowsActingPose()) entity.mayHaveResized(player);
        if (entity.isResizing() && !resizing.contains(entity)) resizing.add(entity);
    }

    /** Before a client tick steps any entity: the resizing entities that tick in it. */
    public void findTickedResizing() {
        for (int i = resizing.size() - 1; i >= 0; i--) {
            PacketEntity entity = resizing.get(i);
            boolean gone = !entity.isResizing() || entityMap.get(entity.getEntityId()) != entity;
            if (!gone && !takesTick(entity)) continue;
            resizing.remove(i);
            if (!gone) tickedResizing.add(entity);
        }
    }

    /** At a client tick's end, once every push of that tick is counted: LivingEntity#refreshDirtyAttributes. */
    public void refreshTickedResizing() {
        for (int i = 0, size = tickedResizing.size(); i < size; i++) {
            PacketEntity entity = tickedResizing.get(i);
            if (entity.isResizing()) entity.refreshDimensions(player);
        }
        tickedResizing.clear();
    }

    /** Whether the client's next ClientLevel#tickEntities steps {@code entity}. */
    public boolean takesTick(PacketEntity entity) {
        PacketEntity root = entity.getRiding() == null ? entity : rootOf(entity);
        if (root == null || !isTicking(root) || areTicksFrozen() && !containsPlayer(root)) return false;
        return entity == root || ticksRider(entity, currentMovementBox(entity));
    }

    /**
     * The scale of {@code entity}'s box while the local player moves: ClientLevel#tickEntities has already run the
     * refreshDirtyAttributes of one that ticks before the player.
     */
    public float scaleInSelfTick(PacketEntity entity) {
        return entity.isResizing() && clientTickOrder(entity) < clientTickOrder(getSelf()) && takesTick(entity)
                ? entity.scale
                : entity.dimensionScale;
    }

    private boolean matchesAttribute(AttributeSnapshot snapshot, String path) {
        String attribute = snapshot.attribute();
        return attribute.length() == ATTRIBUTE_NAMESPACE.length() + path.length()
                && attribute.startsWith(ATTRIBUTE_NAMESPACE)
                && attribute.endsWith(path);
    }

    private double calculateAttribute(AttributeSnapshot snapshot, double minValue, double maxValue) {
        // LivingEntity#aiStep runs removeFrost and tryAddFrost only on the server since 1.21.5.
        Set<String> clientOwned = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5)
                ? SPRINTING_MODIFIER_IDS
                : EXCLUDED_MODIFIER_IDS;
        return calculateAttribute(snapshot, minValue, maxValue, clientOwned);
    }

    private double calculateAttribute(
            AttributeSnapshot snapshot, double minValue, double maxValue, Set<String> excludedModifierIds) {
        return CultMath.clampFloat(
                (float) calculateAttributeValue(snapshot, excludedModifierIds), (float) minValue, (float) maxValue);
    }

    public static double calculateAttributeValue(AttributeSnapshot snapshot, Set<String> excludedModifierIds) {
        double d0 = snapshot.base();

        List<AttributeModifier> modifiers = new ArrayList<>(snapshot.modifiers());
        modifiers.removeIf(modifier -> {
            for (String excludedModifierId : excludedModifierIds) {
                if (modifier.id().equals(excludedModifierId)) {
                    return true;
                }
            }
            return false;
        });

        for (AttributeModifier attributeModifier : modifiers) {
            if (attributeModifier.operation() == AttributeModifier.Operation.ADD_VALUE) {
                d0 += attributeModifier.amount();
            }
        }

        double d1 = d0;

        for (AttributeModifier attributeModifier : modifiers) {
            if (attributeModifier.operation() == AttributeModifier.Operation.ADD_MULTIPLIED_BASE) {
                d1 += d0 * attributeModifier.amount();
            }
        }

        for (AttributeModifier attributeModifier : modifiers) {
            if (attributeModifier.operation() == AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL) {
                d1 *= 1.0D + attributeModifier.amount();
            }
        }

        return d1;
    }

    private void tickPassenger(PacketEntity riding, PacketEntity passenger) {
        if (riding == null || passenger == null) {
            return;
        }

        positionPassenger(riding, passenger);
        for (PacketEntity passengerPassenger : passenger.passengers) {
            tickPassenger(passenger, passengerPassenger);
        }
    }

    /**
     * Records the seat that this client tick's Entity#rideTick ended on, after the tick-end passenger update. It is
     * computed from the compensated vehicle alone; a position packet the client sends while riding never reaches it.
     */
    public void recordRideTickSeat() {
        seatReplacedByTeleport = false;
        answeredTeleport = null;
        PacketEntity riding = playerEntity.getRiding();
        rideTickSeat = riding == null ? null : seatOn(riding);
        handlerSeat = null;
        recordPickSeats();
    }

    /** Where Entity#positionRider seats the local player on {@code riding}. */
    private Vec3 seatOn(PacketEntity riding) {
        return BoundingBoxSize.getRidingOffsetFromVehicle(
                riding,
                playerEntity,
                player,
                riding.getPossibleMovementCollisionBoxes(seatVehicleBox, seatVehicleScratch));
    }

    /**
     * The client ran the tick whose end the timer rejects: the vehicle took that tick's interpolation step and
     * Entity#positionRider seated the player on it.
     */
    public void onRejectedTickEnd() {
        if (player.isBedrockMovement() || playerEntity.getRiding() == null) return;
        SimulationProcessor simulation = player.checkManager.getSimulationProcessor();
        List<PacketEntity> riders = new ArrayList<>();
        List<SimpleCollisionBox> riderBoxes = new ArrayList<>();
        simulation.findRidersTickingAfterRide(riders, riderBoxes);
        vehicles.recordItemSteering();
        player.packetEntityReplication.tickOwnVehicle();
        vehicles.endUncontrolledRootTick(selfRidingRoot());
        updatePassengerPositions();
        simulation.recordRideTick();
        seatOwnHeldRiders();
        recordRideTickSeat();
        if (rideTickSeat != null) simulation.recordPushesAfterRide(rideTickSeat, riders, riderBoxes);
    }

    /** The ride tick that seated the local player seated the other riders of its root too. */
    private void seatOwnHeldRiders() {
        PacketEntity root = activeHeldSeats > 0 ? selfRidingRoot() : null;
        if (root != null) seatHeldPassengers(root, 0);
    }

    /** Records every seat the local player's vehicle may hold it in now as the seats its next pick starts from. */
    public void recordPickSeats() {
        awaitsFirstSeat = false;
        heldBeforeMount = null;
        pickSeatsVehicle = playerEntity.getRiding();
        pickSeats = pickSeatsVehicle == null ? List.of() : List.copyOf(seatCandidates(pickSeatsVehicle));
    }

    /**
     * The seats a Java client's GameRenderer#pick may start from while it rides: Minecraft#tick picks before
     * ClientLevel#tickEntities, so the pick sees the player where the last Entity#positionRider left it. Empty unless
     * the player still rides the vehicle they were recorded on.
     */
    public List<Vec3> pickSeats() {
        PacketEntity riding = playerEntity.getRiding();
        return riding != null && riding == pickSeatsVehicle ? pickSeats : List.of();
    }

    /**
     * The positions the client may hold the local player at, for {@link #seatChanged}. A player that rides nothing is
     * where it last reported itself: player.x/y/z already hold the new vehicle's position when the client answers a
     * ClientboundMoveVehicle ahead of the mount's pong.
     */
    List<Vec3> heldPositions() {
        if (playerEntity.getRiding() != null) return pickSeats();
        Vec3 reported = player.packetStateData.clientSidePosition;
        return List.of(player.compensatedWorld.pistons.pickPosition(reported));
    }

    /**
     * The client seated the local player on another vehicle. Entity#startRiding moves nothing, so the player's picks
     * start from {@code held} until an Entity#positionRider of the vehicle.
     */
    void seatChanged(List<Vec3> held) {
        awaitsFirstSeat = true;
        mountAnsweredAt = System.nanoTime();
        tickOwedAt = 0;
        mountTickNanos = 0;
        noteMountTickRate();
        pickSeatsVehicle = playerEntity.getRiding();
        pickSeats = held;
    }

    /**
     * A pong of a ping written at {@code sentAt} arrived at {@code now}. Minecraft#runTick handles the queued packets of
     * a frame and then runs the client ticks it counted as owed before them. A ping written over a frame and a tick after
     * the mount's pong arrived is of a later frame, which owes a tick, and one written over a frame after that ping's pong
     * is of a frame after that tick: its Entity#rideTick has seated the player.
     */
    public void pongAnswered(long sentAt, long now) {
        if (!awaitsFirstSeat()) return;
        noteMountTickRate();
        if (tickOwedAt == 0) {
            if (sentAt - mountAnsweredAt > FRAME_NANOS + mountTickNanos) tickOwedAt = now;
        } else if (sentAt - tickOwedAt > FRAME_NANOS) {
            seatOwnHeldRiders();
            recordRideTickSeat();
        }
    }

    // DeltaTracker counts a frame's ticks at the rate the client had when the frame began, and TickRateManager#tick puts a
    // freeze into force only with the next tick.
    private void noteMountTickRate() {
        mountTickNanos =
                Math.max(mountTickNanos, ItemUseBurst.periodNanos(player.packetStateData.serverTickRate, false));
    }

    /**
     * The local player mounted a vehicle, from another one if {@code fromVehicle}. Call it after {@link #seatChanged}
     * and before the vehicle seats its riders.
     */
    void localPlayerMounted(boolean fromVehicle) {
        if (!seatsRidersAtRideTick()) return;
        if (!fromVehicle) heldBeforeMount = player.packetStateData.clientSidePosition;
        else if (heldBeforeMount == null && !pickSeats.isEmpty()) heldBeforeMount = pickSeats.getFirst();
    }

    /**
     * The local player rides nothing any more. Entity#stopRiding moves nothing either: a ride that no
     * Entity#positionRider was part of leaves the player where its mount found it.
     */
    void localPlayerDismounted() {
        player.boatData.endWithheldTurn(player);
        if (heldBeforeMount != null) player.packetStateData.clientSidePosition = heldBeforeMount;
        heldBeforeMount = null;
    }

    /** Whether {@link #pickSeats} are where the local player was before it mounted the vehicle it rides. */
    public boolean awaitsFirstSeat() {
        return awaitsFirstSeat && seatsRidersAtRideTick() && !pickSeats().isEmpty();
    }

    /**
     * The client answered a teleport_entity of {@code vehicle}: ClientPacketListener#handleTeleportEntity answers after
     * its Entity#positionRider, and only a move it did not interpolate.
     */
    public void teleportAnswered(PacketEntity vehicle) {
        answeredTeleport = vehicle;
    }

    /** Whether the client answered the teleport_entity of {@code vehicle} whose proof applies now. */
    public boolean takeAnsweredTeleport(PacketEntity vehicle) {
        boolean answered = answeredTeleport == vehicle;
        answeredTeleport = null;
        return answered;
    }

    /**
     * Where Minecraft#handleKeybinds finds the riding local player when it digs or uses: the position held since before
     * the mount until the vehicle seats the player, then the seat.
     */
    public Vec3 riderActionPosition() {
        return awaitsFirstSeat()
                ? pickSeats().getFirst()
                : BoundingBoxSize.getRidingOffsetFromVehicle(playerEntity.getRiding(), player);
    }

    /** The seat the local player takes on {@code riding} for each position the vehicle may hold. */
    public List<Vec3> seatCandidates(PacketEntity riding) {
        List<Vec3> seats = new ArrayList<>();
        for (SimpleCollisionBox vehicleBox : riding.getPossibleMovementCollisionBoxCandidates()) {
            seats.add(BoundingBoxSize.getRidingOffsetFromVehicle(riding, playerEntity, player, vehicleBox));
        }
        if (seats.isEmpty()) seats.add(BoundingBoxSize.getRidingOffsetFromVehicle(riding, playerEntity, player));
        return seats;
    }

    /**
     * Whether this client seats the riders of its riding trees only at Entity#rideTick, and at a movement packet only
     * through the handler's Entity#positionRider on itself, which reaches a direct rider from 1.21.11.
     */
    public boolean seatsRidersAtRideTick() {
        return !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11);
    }

    /**
     * After the client applied a movement of {@code moved}: reseats the riding trees, except on a Java client from
     * 1.21.11 when {@code moved} does not carry the local player directly, whose handler's positionRider seats
     * nobody; every rider then keeps its seat until its Entity#rideTick. {@code seatsRiders} is whether the handler ran
     * Entity#positionRider, which ClientPacketListener#handleMoveEntity and #handleMinecartAlongTrack never do.
     */
    public void onRiderVehicleMoved(PacketEntity moved, boolean seatsRiders) {
        boolean carriesPlayer = playerEntity.getRiding() == moved;
        if (!seatsRidersAtRideTick()) {
            updatePassengerPositions();
        } else if (carriesPlayer) {
            updatePassengerPositions();
            if (seatsRiders) recordPickSeats();
        }
        if (carriesPlayer && seatsRiders) handlerSeat = seatOn(moved);
    }

    // ClientPacketListener#handleMovePlayer replaces the dismounted position before the next ride tick.
    public void onAcceptedPosition() {
        if (rideTickSeat == null) return;
        seatReplacedByTeleport = true;
        rideTickSeat = handlerSeat = null;
    }

    /**
     * The height of the local player's own feet: the engine's position is the root's while it steers one, and a boat
     * seats its rider below that.
     */
    public double feetY() {
        PacketEntity riding = playerEntity.getRiding();
        if (player.isBedrockMovement()
                || riding == null
                || riding != selfRidingRoot()
                || riding.clientPhysicalPosition == null) return player.y;
        return player.y + Math.min(0.0D, seatOn(riding).y - riding.clientPhysicalPosition.y);
    }

    /** The last ride tick's seat while it still supplies the player's position. */
    public Vec3 lastRideTickSeat() {
        return rideTickSeat;
    }

    /** {@link #lastRideTickSeat()}, or the seat a packet handler's Entity#positionRider gave the player since. */
    public Vec3 currentSeat() {
        return rideTickSeat != null && handlerSeat != null ? handlerSeat : rideTickSeat;
    }

    /**
     * Where a Java passenger's ClientPacketListener#handleMovePlayer reports it, from Cult's state alone. A passenger
     * stays where the last Entity#rideTick's Entity#positionRider seated it; before its first ride tick it stays where
     * it mounted, as Entity#startRiding moves nothing.
     */
    public Vec3 passengerReportPosition() {
        Vec3 seat = currentSeat();
        return seat != null ? seat : new Vec3(player.x, player.y, player.z);
    }

    /** Whether the local player was a passenger at the end of the last client tick. */
    public boolean rodeLastClientTick() {
        return rideTickSeat != null || seatReplacedByTeleport;
    }

    /**
     * The seat the local player stays at when it leaves {@code vehicle} now, or null when the engine position must
     * not come from the seat. Client-side Entity#stopRiding moves nothing, so the player keeps the position the last
     * Entity#rideTick, or a packet handler since, gave it through Entity#positionRider. That holds for a vehicle it
     * controls too: there the engine position its MoveVehicle packets carry is the vehicle's, not the rider's.
     */
    public Vec3 dismountSeat(PacketEntity vehicle) {
        if (player.isBedrockMovement() || rideTickSeat == null || playerEntity.getRiding() != vehicle) return null;
        return rootOf(vehicle) == null ? null : currentSeat();
    }

    /**
     * Makes the ride-tick seat the engine's player position once the player has left the vehicle. The seat comes
     * after a ride tick, whose Player#tick cleared onGround and whose travel cannot land: Entity#rideTick zeroed the
     * velocity and nothing before LivingEntity#travel's Entity#move makes it point down.
     */
    public void commitDismountSeat(Vec3 seat) {
        player.lastX = player.x;
        player.lastY = player.y;
        player.lastZ = player.z;
        player.x = seat.x;
        player.y = seat.y;
        player.z = seat.z;
        player.packetStateData.clientSidePosition = seat;
        player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, seat.x, seat.y, seat.z);
        // A tick that sends no movement keeps LocalPlayer#lastOnGround, which a ridden tick never writes.
        player.onGround = player.packetStateData.lastSendPositionOnGround;
        player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.FALSE);
    }

    public void positionPassenger(PacketEntity riding, PacketEntity passenger) {
        Vec3 passengerPosition = BoundingBoxSize.getRidingOffsetFromVehicle(
                riding, passenger, player, riding.getPossibleMovementCollisionBoxes(seatVehicleBox, seatVehicleScratch));
        passenger.inheritPositionCertainty(riding);
        passenger.setPassengerPosition(
                player,
                GetBoundingBox.getPacketEntityBoundingBox(
                        seatBox, player, passengerPosition.x, passengerPosition.y, passengerPosition.z, passenger));
        if (passenger == playerEntity) {
            player.packetStateData.clientSidePosition = passengerPosition;
        }
    }

    /** Adds the entity and replays its held attributes; returns the greatest replayed proof, or Integer.MIN_VALUE. */
    public void addEntity(int entityID, int entityType, Vec3 position, float xRot, float yRot, int data) {
        // ClientItemPositions holds dropped items: nothing collides with, pushes, picks or reaches them.
        if (entityType == EntityTypeIds.ITEM) return;
        addEntity(entityID, entityType, position, xRot, yRot, data, nextClientEntityTickOrder++);
    }

    /** The client added {@code display} to its level under {@code entityID}, replacing the entity that held it. */
    public void displayAdded(int entityID, DisplayTracker display) {
        PacketEntity replaced = entityMap.remove(entityID);
        if (replaced != null) {
            untrack(replaced);
            addOrder.remove(replaced);
            addOrderMapped = false;
        }
        display.setClientTickOrder(nextClientEntityTickOrder++);
    }

    /** Adds the entity at its place {@code tickOrder} in ClientLevel#tickEntities. */
    PacketEntity addEntity(
            int entityID, int entityType, Vec3 position, float xRot, float yRot, int data, long tickOrder) {
        PacketEntity packetEntity = createTrackedEntity(entityID, entityType, position, xRot, data);
        packetEntity.setClientPhysicalRotation(xRot, yRot);
        if (packetEntity.newPacketLocation != null) {
            packetEntity.newPacketLocation.setCurrentAndTargetRotation(xRot, yRot);
        }

        // MCP-Reborn ClientPacketListener#handleLogin adds the LocalPlayer first,
        // and later ClientboundAddEntityPacket handlers call ClientLevel#addEntity
        // in receive order. ClientLevel#tickEntities then iterates EntityTickList
        // in that insertion order, so mirror the client's add sequence instead of
        // assuming server entity IDs match tick order.
        packetEntity.setClientTickOrder(tickOrder);
        PacketEntity replaced = entityMap.put(entityID, packetEntity);
        if (replaced != null) {
            untrack(replaced);
            addOrder.remove(replaced);
        }
        int index = addOrder.size();
        while (index > 0 && addOrder.get(index - 1).getClientTickOrder() > tickOrder) index--;
        addOrder.add(index, packetEntity);
        addOrderMapped = false;
        track(packetEntity);
        return packetEntity;
    }

    private PacketEntity createTrackedEntity(int entityID, int entityType, Vec3 position, float xRot, int data) {
        String typeKey = EntityTypeUtil.modelType(entityType).key();
        if (typeKey.equals("minecraft:painting")
                || typeKey.equals("minecraft:item_frame")
                || typeKey.equals("minecraft:glow_item_frame"))
            return new PacketEntityHanging(player, entityID, entityType, position, data, typeKey);
        if ((typeKey.equals("minecraft:arrow") || typeKey.equals("minecraft:spectral_arrow"))
                && data == player.entityID && !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11))
            return new PacketEntityArrow(player, entityID, entityType, position);
        if (typeKey.equals("minecraft:cat")) return new PacketEntityCat(player, entityID, entityType, position);
        if (typeKey.equals("minecraft:player")) return new PacketEntityPlayer(player, entityID, entityType, position);
        if (typeKey.equals("minecraft:armor_stand"))
            return new PacketEntityArmorStand(player, entityID, entityType, position);
        if (typeKey.equals("minecraft:creaking"))
            return new PacketEntityCreaking(player, entityID, entityType, position);
        if (typeKey.equals("minecraft:interaction"))
            return new PacketEntityInteraction(player, entityID, entityType, position);
        if (typeKey.equals("minecraft:spider") || typeKey.equals("minecraft:cave_spider"))
            return new PacketEntitySpider(player, entityID, entityType, position);
        if (typeKey.equals("minecraft:pufferfish"))
            return new PacketEntityPufferfish(player, entityID, entityType, position);
        if (typeKey.equals("minecraft:salmon"))
            return new PacketEntitySalmon(player, entityID, entityType, position);
        if (typeKey.equals("minecraft:polar_bear"))
            return new PacketEntityPolarBear(player, entityID, entityType, position.x, position.y, position.z);
        if (EntityTypeUtil.isCamelFamily(entityType)) {
            return new PacketEntityCamel(player, entityID, entityType, position.x, position.y, position.z, xRot);
        }
        if (EntityTypeUtil.isHorseFamily(entityType)) {
            return new PacketEntityHorse(player, entityID, entityType, position.x, position.y, position.z, xRot);
        }
        if (EntityTypeUtil.isCubeMob(entityType) || entityType == EntityTypeIds.PHANTOM) {
            return new PacketEntitySizeable(player, entityID, entityType, position.x, position.y, position.z);
        }
        if ((entityType == EntityTypeIds.PIG)) {
            return new PacketEntityRideable(player, entityID, entityType, position.x, position.y, position.z);
        }
        if (EntityTypeUtil.isHappyGhast(entityType)) {
            return new PacketEntityHappyGhast(player, entityID, entityType, position.x, position.y, position.z, xRot);
        }
        if (EntityTypeUtil.isNautilusFamily(entityType)) {
            return new PacketEntityNautilus(player, entityID, entityType, position.x, position.y, position.z, xRot);
        }
        if ((entityType == EntityTypeIds.SHULKER)) {
            return new PacketEntityShulker(player, entityID, entityType, position.x, position.y, position.z);
        }
        if ((entityType == EntityTypeIds.STRIDER)) {
            return new PacketEntityStrider(player, entityID, entityType, position.x, position.y, position.z);
        }
        if (entityType == EntityTypeIds.RAVAGER) {
            return new PacketEntityRavager(player, entityID, entityType, position.x, position.y, position.z);
        }
        if (EntityTypeUtil.isBoat(entityType) || (entityType == EntityTypeIds.CHICKEN)) {
            return new PacketEntityTrackXRot(player, entityID, entityType, position.x, position.y, position.z, xRot);
        }
        if ((entityType == EntityTypeIds.FISHING_BOBBER)) {
            return new PacketEntityHook(player, entityID, entityType, position.x, position.y, position.z, data);
        }
        if (PacketEntityHurtingProjectile.isHurtingProjectile(entityType)) {
            return new PacketEntityHurtingProjectile(player, entityID, entityType, position, data);
        }
        if (entityType == EntityTypeIds.ENDER_DRAGON) return new PacketEntityEnderDragon(player, entityID, position);
        if (entityType == EntityTypeIds.SHULKER_BULLET) return new PacketEntityShulkerBullet(player, entityID, position);
        if (PacketEntityMovingBlock.isMovingBlock(player, entityType)) {
            return new PacketEntityMovingBlock(player, entityID, entityType, position);
        }
        return new PacketEntity(player, entityID, entityType, position.x, position.y, position.z);
    }

    public PacketEntity getEntity(int entityID) {
        if (entityID == player.entityID) {
            return playerEntity;
        }
        return entityMap.get(entityID);
    }

    /**
     * The ender dragon in entityMap or serverPositionsMap that {@code entityID} is one of the eight EnderDragonParts of,
     * which EnderDragon#recreateFromPacket numbers from the dragon's id plus one.
     */
    public OptionalInt enderDragonOfPart(int entityID) {
        for (int parent = entityID - PacketEntityEnderDragon.PARTS; parent < entityID; parent++) {
            PacketEntity entity = entityMap.get(parent);
            TrackerData tracked = serverPositionsMap.get(parent);
            if ((entity != null && entity.type == EntityTypeIds.ENDER_DRAGON)
                    || (tracked != null && tracked.getEntityType() == EntityTypeIds.ENDER_DRAGON))
                return OptionalInt.of(parent);
        }
        return OptionalInt.empty();
    }

    public PacketEntitySelf getSelf() {
        return playerEntity;
    }

    /** Replaces the player's own entity, as a login or respawn does. */
    public void setSelf(PacketEntitySelf self) {
        playerEntity = self;
        player.cameraEntity.selfReplaced();
    }

    public TrackerData getTrackedEntity(int id) {
        if (id == player.entityID) {
            return selfTrackedEntity;
        }
        return serverPositionsMap.get(id);
    }

    /** A removal of {@code tracked} sent to the client, which it handles before answering {@code removedAt}. */
    public void onRemovalSent(int entityID, TrackerData tracked, int removedAt) {
        if (getEntity(entityID) == null) {
            unprovenRemovals.put(entityID, new UnprovenRemoval(tracked, removedAt));
        }
    }

    public void onRemovalProven(int entityID, int removedAt) {
        UnprovenRemoval removal = unprovenRemovals.get(entityID);
        if (removal != null && removal.removedAt() == removedAt) unprovenRemovals.remove(entityID);
    }

    /**
     * The type of an entity missing from entityMap that the client may still hold: a spawn it has not proven, or one
     * removed before it proved the spawn and whose removal it has not proven either. -1 when it cannot hold one.
     */
    public int unprovenEntityType(int entityID) {
        TrackerData sent = serverPositionsMap.get(entityID);
        if (sent != null) return sent.getEntityType();
        UnprovenRemoval removal = unprovenRemovals.get(entityID);
        return removal == null ? -1 : removal.sent().getEntityType();
    }

    /** What was sent of each entity missing from entityMap whose removal the client may not have handled. */
    List<TrackerData> unprovenRemovals() {
        return unprovenRemovals.values().stream().map(UnprovenRemoval::sent).toList();
    }

    private record UnprovenRemoval(TrackerData sent, int removedAt) {}

    /** Whether {@code entityID} is an entity the server sent, not the client's own player. */
    public boolean isSentEntity(int entityID) {
        return entityID != player.entityID && serverPositionsMap.containsKey(entityID);
    }

    /** The stacks of a sent entity outside SADDLE and BODY carry their item and count, without components. */
    public void updateEntityEquipment(int entityID, List<EquipmentEntry> slots) {
        PacketEntity entity = getEntity(entityID);
        // ClientPacketListener#handleSetEquipment drops the update for an id the client lacks.
        if (entity == null) return;

        boolean controlled = vehicles.canClientAuthoritativelyMoveVisibleRoot(entity);
        for (int index = 0; index < slots.size(); index++) {
            EquipmentSlot slot = InventoryPackets.Equipment.slot(slots, index);
            if (entityID == player.entityID) updateSelfEquipment(entityID, slot, slots.get(index).item());

            if (slot == EquipmentSlot.SADDLE) {
                entity.saddleItem = slots.get(index).item();
                ClientSaddle.update(player, entity);
            } else if (slot == EquipmentSlot.BODY && entity instanceof PacketEntityHappyGhast happyGhast) {
                happyGhast.hasBodyArmor = !slots.get(index).item().isEmpty();
            } else if (slot == EquipmentSlot.FEET && entity.isLivingEntity()) {
                entity.feetItem = slots.get(index).item();
            }
        }
        vehicles.markSaddleControlSwitch(entity, controlled);
    }

    private void updateSelfEquipment(int entityID, EquipmentSlot slot, ac.cult.blocksim.engine.SimItemStack stack) {
        if (entityID != player.entityID) {
            return;
        }

        int inventorySlot;
        if (slot == EquipmentSlot.MAINHAND) {
            inventorySlot = Inventory.HOTBAR_OFFSET + player.getInventory().inventory.selected;
        } else if (slot == EquipmentSlot.OFFHAND) {
            inventorySlot = Inventory.SLOT_OFFHAND;
        } else if (slot == EquipmentSlot.HEAD) {
            inventorySlot = Inventory.SLOT_HELMET;
        } else if (slot == EquipmentSlot.CHEST) {
            inventorySlot = Inventory.SLOT_CHESTPLATE;
        } else if (slot == EquipmentSlot.LEGS) {
            inventorySlot = Inventory.SLOT_LEGGINGS;
        } else if (slot == EquipmentSlot.FEET) {
            inventorySlot = Inventory.SLOT_BOOTS;
        } else if (slot == EquipmentSlot.BODY) {
            inventorySlot = Inventory.SLOT_BODY;
        } else if (slot == EquipmentSlot.SADDLE) {
            inventorySlot = Inventory.SLOT_SADDLE;
        } else {
            inventorySlot = -1;
        }

        if (inventorySlot == -1) {
            return;
        }

        // Vanilla's regular equipment broadcast is tracking-only, but a plugin
        // can still send this packet to the player. If it arrives, MCP's client
        // handler applies LivingEntity#setItemSlot even for the local entity.
        SimItemStack converted = stack.copy();
        player.getInventory().inventory.getInventoryStorage().setItem(inventorySlot, converted);
    }

    public void updateEntityMetadata(int entityID, List<EntityMetadata.Entry> watchableObjects) {
        updateEntityMetadata(entityID, watchableObjects, player.lastTransactionSent.get() + 1);
    }

    /** Applies watchableObjects, which the client has applied once it answers provenAt. */
    public void updateEntityMetadata(int entityID, List<EntityMetadata.Entry> watchableObjects, int provenAt) {
        PacketEntity entity = player.compensatedEntities.getEntity(entityID);
        if (entity == null) return;
        entity.onData(provenAt);
        int saddleInputs = ClientSaddle.metadataInputs(entity);
        if (entity instanceof PacketEntityHanging hanging)
            hanging.updateActionMetadata(
                    watchableObjects, player.user.getCultConnection().getObservedProtocol());
        if (entity instanceof PacketEntityCat cat)
            cat.updateActionMetadata(
                    watchableObjects, player.user.getCultConnection().getObservedProtocol());
        if (entity instanceof PacketEntityArmorStand stand) {
            stand.updateActionMetadata(watchableObjects);
            // ArmorStand#onSyncedDataUpdated refreshes its dimensions on DATA_CLIENT_FLAGS.
            if (stand.isResizing() && WatchableIndexUtil.has(watchableObjects, 15)) stand.refreshDimensions(player);
        }
        if (WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.ENTITY_SHARED_FLAGS) instanceof Byte value)
            entity.actionSharedFlags = value;
        if (entity.isDisplay()) {
            if (WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.DISPLAY_POS_ROT_INTERPOLATION_DURATION)
                    instanceof Integer value) entity.onDisplayTeleportDuration(value);
        }
        if (entity.isLivingEntity()) {
            if (entity == playerEntity
                    && !player.isBedrockMovement()
                    && WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.ENTITY_TICKS_FROZEN)
                            instanceof Integer frozen) {
                player.powderSnowFrozenTicks = frozen;
            }
            if (WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.ENTITY_POSE)
                    instanceof EntityPose value) {
                entity.onPose(value, provenAt);
                // Entity#onSyncedDataUpdated refreshes the dimensions on any DATA_POSE, at the scale handled so far.
                if (entity != playerEntity && entity.isResizing()) entity.refreshDimensions(player);
            }
            if (WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.LIVING_HEALTH) instanceof Float value) {
                if (entity instanceof PacketEntitySelf self) {
                    self.setHealth(value);
                    // Gui#tick opens the death screen once DATA_HEALTH_ID makes LivingEntity#isDeadOrDying true.
                    if (value <= 0.0F && !player.isBedrockMovement()) {
                        player.checkManager.getListener(BadPacketsM.class).onDeath();
                    }
                } else entity.actionAlive = value > 0.0F;
            }
        }
        if (entity instanceof PacketEntityCreaking creaking) {
            if (WatchableIndexUtil.value(watchableObjects, 16) instanceof Boolean value) creaking.actionCanMove = value;
        }
        if (entity instanceof PacketEntityPufferfish pufferfish
                && WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.PUFFERFISH_PUFF_STATE)
                        instanceof Integer value) {
            pufferfish.puffState = value;
            // Pufferfish#onSyncedDataUpdated refreshes its dimensions on PUFF_STATE.
            pufferfish.refreshDimensions(player);
        }
        if (entity instanceof PacketEntitySalmon salmon
                && WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.SALMON_TYPE)
                        instanceof Integer value) {
            salmon.variant(value);
            // Salmon#onSyncedDataUpdated refreshes its dimensions on DATA_TYPE.
            salmon.refreshDimensions(player);
        }
        if (entity instanceof PacketEntityEnderDragon dragon) dragon.updateMetadata(watchableObjects);
        if (entity instanceof PacketEntitySpider spider) {
            if (WatchableIndexUtil.value(watchableObjects, 16) instanceof Byte value)
                spider.actionClimbing = (value & 1) != 0;
        }
        if (entity.type == EntityTypeIds.BAT && WatchableIndexUtil.value(watchableObjects, 16) instanceof Byte value) {
            entity.batResting = (value & 1) != 0;
        }
        if (entity instanceof PacketEntityInteraction interaction) {
            if (WatchableIndexUtil.value(watchableObjects, 8) instanceof Float value) interaction.actionWidth = value;
            if (WatchableIndexUtil.value(watchableObjects, 9) instanceof Float value) interaction.actionHeight = value;
            // Interaction#onSyncedDataUpdated refreshes its dimensions on either field.
            if (WatchableIndexUtil.has(watchableObjects, 8) || WatchableIndexUtil.has(watchableObjects, 9))
                interaction.refreshDimensions(player);
        }
        var modelType = EntityTypeUtil.modelType(entity.type);
        if (modelType != null && modelType.has(ac.cult.blocksim.entity.EntityTypes.ARROW)) {
            if (entity instanceof PacketEntityArrow arrow
                    && WatchableIndexUtil.value(watchableObjects, 8) instanceof Byte flags)
                arrow.noPhysics = (flags & 2) != 0;
            if (WatchableIndexUtil.value(watchableObjects, 10) instanceof Boolean value)
                entity.actionArrowInGround = value;
        }

        var version = player.user.getCultConnection().getObservedProtocol();
        WatchableIndexUtil.Layout layout = WatchableIndexUtil.forModel(version);
        applyAgeableMetadata(entity, watchableObjects);
        applySizeMetadata(entity, watchableObjects, layout);
        // Shulker#onSyncedDataUpdated remakes its box at the current scale on DATA_ATTACH_FACE_ID; Sniffer's refreshes
        // the dimensions on DATA_STATE.
        if (entity.isResizing()
                && (entity instanceof PacketEntityShulker
                                && WatchableIndexUtil.has(watchableObjects, WatchableIndexUtil.SHULKER_ATTACH_FACE)
                        || EntityTypeUtil.isType(entity.type, "sniffer")
                                && WatchableIndexUtil.has(watchableObjects, WatchableIndexUtil.snifferState(version)))) {
            entity.refreshDimensions(player);
        }
        if (entity instanceof PacketEntityShulker) {
            applyShulkerMetadata(entity, watchableObjects, provenAt);
        }
        if (entity instanceof PacketEntityPolarBear bear) {
            if (WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.polarBearStanding(version))
                    instanceof Boolean value) bear.onStanding(value, provenAt);
        }
        if (entity instanceof PacketEntityRideable) {
            applyRideableMetadata(entity, watchableObjects, layout);
        }
        if (entity instanceof PacketEntityHorse) {
            applyHorseMetadata(entity, watchableObjects, layout);
        }
        if (entity instanceof PacketEntityHappyGhast happyGhast) {
            applyHappyGhastMetadata(happyGhast, watchableObjects, layout);
        }
        if (entity instanceof PacketEntityNautilus nautilus) {
            if (WatchableIndexUtil.value(watchableObjects, layout.nautilusDash()) instanceof Boolean dashing) {
                nautilus.setDashingFromMetadata(dashing);
            }
            if (WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.tameableFlags(version))
                    instanceof Byte tameFlags) {
                nautilus.isTame = (tameFlags & 0x04) != 0;
            }
        }
        // The client applies the whole packet before its next tick reads isSaddled.
        if (ClientSaddle.metadataInputs(entity) != saddleInputs) ClientSaddle.refresh(player, entity);
        applyGravityMetadata(entity, watchableObjects);

        if (entity.type == EntityTypeIds.FIREWORK_ROCKET) {
            if (!WatchableIndexUtil.has(watchableObjects, WatchableIndexUtil.FIREWORK_ATTACHED_TO_TARGET)) return;
            trackFireworkAttachment(
                    entityID,
                    WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.FIREWORK_ATTACHED_TO_TARGET),
                    provenAt);
        }

        if (entity instanceof PacketEntityHook) {
            if (!(WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.FISHING_HOOKED_ENTITY)
                    instanceof Integer hooked)) return;
            ((PacketEntityHook) entity).attached = hooked - 1; // the server adds 1 to the ID
        }

        if (entity instanceof PacketEntityRideable) {
            applyNoAiMetadata(entity, watchableObjects);
        }
    }

    private void applyAgeableMetadata(PacketEntity entity, List<EntityMetadata.Entry> watchableObjects) {
        int index = WatchableIndexUtil.baby(entity.type);
        if (index < 0) return;

        Object value = WatchableIndexUtil.value(watchableObjects, index);
        // Required because bukkit Ageable doesn't align with minecraft's ageable
        if (value instanceof Boolean) {
            entity.isBaby = (boolean) value;
        } else if (value instanceof Byte) {
            entity.isBaby = ((Byte) value) < 0;
        } else {
            return;
        }
        // AgeableMob, Zombie, Piglin and Zoglin#onSyncedDataUpdated refresh dimensions on DATA_BABY_ID.
        if (!player.isBedrockMovement()) entity.refreshDimensions(player);
    }

    private void applySizeMetadata(
            PacketEntity entity, List<EntityMetadata.Entry> watchableObjects, WatchableIndexUtil.Layout layout) {
        if (!entity.isSize()) return;

        int sizeIndex = entity.type == EntityTypeIds.PHANTOM ? WatchableIndexUtil.PHANTOM_SIZE : layout.slimeSize();
        if (!WatchableIndexUtil.has(watchableObjects, sizeIndex)) return;

        Object value = WatchableIndexUtil.value(watchableObjects, sizeIndex);
        if (value instanceof Integer) {
            ((PacketEntitySizeable) entity).size = (int) value;
        } else if (value instanceof Byte) {
            ((PacketEntitySizeable) entity).size = (byte) value;
        }
        // AbstractCubeMob#onSyncedDataUpdated and Phantom#onSyncedDataUpdated refresh dimensions on ID_SIZE.
        entity.refreshDimensions(player);
    }

    private void applyShulkerMetadata(PacketEntity entity, List<EntityMetadata.Entry> watchableObjects, int provenAt) {
        EntityMetadata.Entry attachFaceData =
                WatchableIndexUtil.getIndex(watchableObjects, WatchableIndexUtil.SHULKER_ATTACH_FACE);
        if (attachFaceData != null) {
            // This NMS -> Bukkit conversion is great and works in all 11 versions.
            ((PacketEntityShulker) entity).facing =
                    Direction.valueOf(attachFaceData.value().toString().toUpperCase());
        }

        EntityMetadata.Entry peekData = WatchableIndexUtil.getIndex(watchableObjects, WatchableIndexUtil.SHULKER_PEEK);
        if (peekData == null) return;

        PacketEntityShulker shulker = (PacketEntityShulker) entity;
        shulker.onPeek((byte) peekData.value(), provenAt);
        if (shulker.isAnimating()) player.compensatedWorld.openShulkerBoxes.add(new ShulkerData(shulker));
    }

    private void applyRideableMetadata(
            PacketEntity entity, List<EntityMetadata.Entry> watchableObjects, WatchableIndexUtil.Layout layout) {
        int saddleIndex = entity.type == EntityTypeIds.PIG ? layout.pigSaddle() : layout.striderSaddle();
        EntityMetadata.Entry saddleData = WatchableIndexUtil.getIndex(watchableObjects, saddleIndex);
        if (saddleData != null) {
            ((PacketEntityRideable) entity).hasSaddle = (boolean) saddleData.value();
        }
        // From 26.4 ItemBasedSteering#onSynced stops the boost on a synced zero.
        boolean zeroStops =
                !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_4);
        if (entity.type == EntityTypeIds.PIG) {
            if (WatchableIndexUtil.value(watchableObjects, layout.pigBoostTime()) instanceof Integer boost) {
                ((PacketEntityRideable) entity).boost.onSynced(boost, zeroStops);
            }
            return;
        }

        if (entity instanceof PacketEntityStrider) {
            if (WatchableIndexUtil.value(watchableObjects, layout.striderBoostTime()) instanceof Integer boost) {
                ((PacketEntityRideable) entity).boost.onSynced(boost, zeroStops);
            }
        }
    }

    private void applyHorseMetadata(
            PacketEntity entity, List<EntityMetadata.Entry> watchableObjects, WatchableIndexUtil.Layout layout) {
        if (WatchableIndexUtil.value(watchableObjects, layout.horseFlags()) instanceof Byte flags) {
            PacketEntityHorse horse = (PacketEntityHorse) entity;
            horse.isTame = (flags & 0x02) != 0;
            // Through 1.21.4, AbstractHorse#isSaddled reads flag 0x04 from
            // DATA_ID_FLAGS. Newer clients read EquipmentSlot.SADDLE instead.
            if (!layout.saddleEquipment()) {
                boolean controlled = vehicles.canClientAuthoritativelyMoveVisibleRoot(horse);
                horse.hasSaddle = (flags & 0x04) != 0;
                vehicles.markSaddleControlSwitch(horse, controlled);
            }
            horse.setRearingFromMetadata((flags & 0x20) != 0);
        }

        if (entity instanceof PacketEntityCamel camel) {
            if (WatchableIndexUtil.value(watchableObjects, layout.camelDash()) instanceof Boolean dashing) {
                camel.setDashingFromMetadata(dashing);
            }
            // Camel defines LAST_POSE_CHANGE_TICK directly after DASH.
            if (WatchableIndexUtil.value(watchableObjects, layout.camelDash() + 1) instanceof Number poseTick) {
                camel.lastPoseChangeTick = poseTick.longValue();
            }
        }
    }

    private void applyHappyGhastMetadata(
            PacketEntityHappyGhast happyGhast,
            List<EntityMetadata.Entry> watchableObjects,
            WatchableIndexUtil.Layout layout) {
        if (WatchableIndexUtil.value(watchableObjects, layout.happyGhastStaysStill()) instanceof Boolean staysStill) {
            // HappyGhast#getControllingPassenger has no controller while the ghast stays still.
            boolean controlled = vehicles.canClientAuthoritativelyMoveVisibleRoot(happyGhast);
            happyGhast.staysStill = staysStill;
            vehicles.markSaddleControlSwitch(happyGhast, controlled);
        }
    }

    private void applyGravityMetadata(PacketEntity entity, List<EntityMetadata.Entry> watchableObjects) {
        if (WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.ENTITY_NO_GRAVITY)
                instanceof Boolean noGravity) {
            // Vanilla uses hasNoGravity, which is a bad name IMO
            // hasGravity > hasNoGravity
            entity.hasGravity = !noGravity;
        }
    }

    private void trackFireworkAttachment(int entityID, Object rawValue, int provenAt) {
        OptionalInt target;
        if (rawValue instanceof OptionalInt optionalInt) {
            target = optionalInt;
        } else if (rawValue instanceof Optional<?> optional && optional.isEmpty()) {
            target = OptionalInt.empty();
        } else if (rawValue instanceof Optional<?> optional && optional.get() instanceof Integer referencedEntity) {
            target = OptionalInt.of(referencedEntity);
        } else {
            return;
        }
        player.compensatedFireworks.attachmentChanged(entityID, target, provenAt);
    }

    private void applyNoAiMetadata(PacketEntity entity, List<EntityMetadata.Entry> watchableObjects) {
        EntityMetadata.Entry mobFlags = WatchableIndexUtil.getIndex(watchableObjects, WatchableIndexUtil.MOB_FLAGS);
        if (mobFlags != null) {
            entity.noAI = ((byte) mobFlags.value() & 0x01) != 0;
        }
    }

    /**
     * Whether a Bedrock actor is held where it entered a chunk the client has not loaded: it stays there through later
     * moves until the chunk loads, and a remote player placed there leaves only by a teleport.
     */
    public boolean isInBedrockLimbo(PacketEntity entity) {
        if (!entity.clientPhysicalPositionExact) return false;
        Vec3 position = entity.clientPhysicalPosition;
        return position != null && !entity.isInLoadedChunk(player.compensatedWorld, position);
    }

    /** ClientLevel root/passenger order and client ticking membership. */
    public boolean isTicking(PacketEntity entity) {
        if (entity.type == EntityTypeIds.PLAYER) return true;
        Vec3 position = currentPosition(entity);
        return position != null && entity.isInLoadedChunk(player.compensatedWorld, position);
    }

    public void tickClientEntities(Consumer<PacketEntity> tick) {
        tickClientEntities(tick, false);
    }

    /**
     * ClientLevel#tickEntities over the ticking roots in add order. With {@code holdAfterSelf}, the roots after the
     * unmounted local player wait for {@link #tickClientEntitiesAfterSelf()}: they tick after its travel. Returns
     * whether it held them.
     */
    public boolean tickClientEntities(Consumer<PacketEntity> tick, boolean holdAfterSelf) {
        rootsAfterSelf.clear();
        rootsAfterSelfTick = null;
        List<PacketEntity> roots = rootsInAddOrder();
        if (roots == null) {
            roots = new ArrayList<>(entityMap.values());
            roots.add(getSelf());
            roots.removeIf(entity -> entity.getRiding() != null || !isTicking(entity));
            roots.sort(Comparator.comparingLong(PacketEntity::getClientTickOrder));
        }
        boolean frozen = areTicksFrozen();
        PacketEntity self = getSelf();
        PacketEntity selfRoot = selfRidingRoot();
        PacketEntity serverRoot = serverVehicleRoot();
        boolean hold = holdAfterSelf && selfRoot == null && serverRoot == null;
        for (int i = 0, size = roots.size(); i < size; i++) {
            PacketEntity root = roots.get(i);
            if (hold && root == self) {
                rootsAfterSelf.addAll(roots.subList(i + 1, size));
                rootsAfterSelfTick = tick;
                rootsAfterSelfFrozen = frozen;
                return true;
            }
            tickClientRoot(root, tick, frozen, selfRoot, serverRoot);
        }
        return false;
    }

    /**
     * {@link #forEachTrackedEntity} for a client tick whose local player, which rides nothing, travels at the tick end:
     * the entities under the roots ClientLevel#tickEntities ticks after the player wait for
     * {@link #tickClientEntitiesAfterSelf()}. Returns whether it held them.
     */
    public boolean forEachTrackedEntityBeforeSelf(Consumer<PacketEntity> tick) {
        rootsAfterSelf.clear();
        rootsAfterSelfTick = null;
        if ((playerEntity.getRiding() != null || vehicles.serverPlayerVehicle != null)
                && (selfRidingRoot() != null || serverVehicleRoot() != null)) {
            forEachTrackedEntity(tick);
            return false;
        }
        if (!entityMap.isEmpty()) {
            entityMap.forEachTrackedBeforeSelf(this, getSelf().getClientTickOrder(), tick, rootsAfterSelf);
        }
        rootsAfterSelfTick = tick;
        rootsAfterSelfFrozen = areTicksFrozen();
        return true;
    }

    /** Ticks the entities held after the local player's tick-end travel; false if none were. */
    public boolean tickClientEntitiesAfterSelf() {
        Consumer<PacketEntity> tick = rootsAfterSelfTick;
        if (tick == null) return false;
        rootsAfterSelfTick = null;
        for (int i = 0, size = rootsAfterSelf.size(); i < size; i++) {
            tickClientRoot(rootsAfterSelf.get(i), tick, rootsAfterSelfFrozen, null, null);
        }
        tickUntrackedRiderInterpolations(true);
        rootsAfterSelf.clear();
        return true;
    }

    private void tickClientRoot(
            PacketEntity root,
            Consumer<PacketEntity> tick,
            boolean frozen,
            @Nullable PacketEntity selfRoot,
            @Nullable PacketEntity serverRoot) {
        if (frozen && !containsPlayer(root)) return;
        if (activeHeldSeats > 0
                && root.getRiding() == null
                && !root.passengers.isEmpty()
                && isTicking(root)) {
            seatHeldPassengers(root, 0);
        }
        if (root == selfRoot || root == serverRoot) {
            tickEntityTree(root, tick);
        } else if (root != getSelf()) {
            // Untracked riders are neither ticked nor positioned; they settle when they dismount.
            tick.accept(root);
        }
    }

    /** Gives every tracked living entity LinearInterpolationHandler. */
    public void useLinearInterpolationHandlers() {
        PacketEntity self = getSelf();
        for (PacketEntity entity : entityMap.values()) {
            if (entity != self) entity.useLinearInterpolationHandler(player);
        }
    }

    /** Runs {@code tick} for every entity this player tracks except untracked riders, in entity map order. */
    public void forEachTrackedEntity(Consumer<PacketEntity> tick) {
        if (entityMap.isEmpty()) return;
        entityMap.forEachTracked(this, tick);
    }

    /**
     * The ticking roots, self included, in the stable client tick order sort of entityMap values then self; null
     * unless the add order holds exactly the entityMap values with strictly increasing tick orders.
     */
    private List<PacketEntity> rootsInAddOrder() {
        int size = addOrder.size();
        if (size != entityMap.size()) return null;
        boolean mapped = addOrderMapped && addOrderMappedAt == entityMap.mutations;
        PacketEntity self = getSelf();
        long selfOrder = self.getClientTickOrder();
        boolean selfPending = self.getRiding() == null && isTicking(self);
        List<PacketEntity> roots = tickRoots;
        roots.clear();
        long previous = 0L;
        for (int i = 0; i < size; i++) {
            PacketEntity entity = addOrder.get(i);
            long order = entity.getClientTickOrder();
            if (i > 0 && order <= previous) return null;
            // Distinct orders make the entries distinct, so with equal sizes this proves the sets equal.
            if (!mapped && entityMap.get(entity.getEntityId()) != entity) return null;
            previous = order;
            // Self ticks after an entity sharing its order.
            if (selfPending && selfOrder < order) {
                roots.add(self);
                selfPending = false;
            }
            if (entity.getRiding() == null && isTicking(entity)) roots.add(entity);
        }
        if (selfPending) roots.add(self);
        addOrderMapped = true;
        addOrderMappedAt = entityMap.mutations;
        return roots;
    }

    private boolean areTicksFrozen() {
        return player.packetStateData.serverTicksFrozen && player.packetStateData.serverFrozenTickStepsRemaining == 0;
    }

    private static boolean containsPlayer(PacketEntity entity) {
        if (entity.type == EntityTypeIds.PLAYER) return true;
        for (PacketEntity passenger : entity.passengers) if (containsPlayer(passenger)) return true;
        return false;
    }

    /** Ticks and seats the local player's own riding tree, unless the player steers its root. */
    public void tickOwnTree(Consumer<PacketEntity> tick) {
        if (ticksOwnTree()) tickEntityTree(selfRidingRoot(), tick);
    }

    /** Whether the local player rides a ticking vehicle it does not steer. */
    public boolean ticksOwnTree() {
        PacketEntity root = selfRidingRoot();
        return root != null && isTicking(root) && !vehicles.isLocallyTickedVelocityRoot(root);
    }

    private void tickEntityTree(PacketEntity entity, Consumer<PacketEntity> tick) {
        // Player.tick reads isSpectator before its normal tick. Remote players cache PlayerInfo here.
        if (entity instanceof PacketEntityPlayer remote && remote.actionPresent) remote.cacheInfo(clientPlayerModes);
        if (entity != getSelf()) tick.accept(entity);
        if (entity.getRiding() != null) {
            positionPassenger(entity.getRiding(), entity);
        }
        for (PacketEntity passenger : entity.passengers) {
            if (passenger.getRiding() == entity && isTicking(passenger)) tickEntityTree(passenger, tick);
        }
    }

    /**
     * The tracked entities by id; {@code mutations} advances on every put and clear, and on every remove of a present
     * key: removing an absent key leaves the arrays untouched. {@code viewMutations} advances on every clear and on
     * every put or remove that changes a type view's members or the relative iteration order of any of them. Put,
     * remove and clear also keep the number of values each type view accepts; they are the supported mutators, and
     * the other map mutators throw.
     */
    public static final class EntityMap extends Int2ObjectOpenHashMap<PacketEntity> {
        static final int PUSH_OR_COLLIDE = 0;
        static final int BOATS = 1;
        static final int CAMELS = 2;
        static final int POSE_COLLISION = 3;
        static final int UNKNOWN_COLLISION = 4;
        static final int COLLISION_OR_PLAYER = 5;
        static final int ENDER_DRAGONS = 6;

        private int mutations;
        private int viewMutations;
        private final int[] viewCounts = new int[7];

        public EntityMap() {
            super(40, 0.7f);
        }

        // Every input is fixed at construction, so an entity's mask never changes while it is mapped.
        static int viewMask(PacketEntity entity) {
            int mask = entity.mayPushOrCollide() ? 1 << PUSH_OR_COLLIDE : 0;
            boolean boat = entity.isBoat();
            boolean shulker = entity.type == EntityTypeIds.SHULKER;
            if (boat) mask |= 1 << BOATS;
            if (entity instanceof PacketEntityCamel) mask |= 1 << CAMELS;
            if (entity instanceof PacketEntityEnderDragon) mask |= 1 << ENDER_DRAGONS;
            if (boat || shulker || entity.isHappyGhast()) mask |= 1 << POSE_COLLISION;
            boolean unknown = boat || shulker || entity instanceof PacketEntityHappyGhast;
            if (unknown) mask |= 1 << UNKNOWN_COLLISION;
            if (unknown || entity instanceof PacketEntityPlayer) mask |= 1 << COLLISION_OR_PLAYER;
            return mask;
        }

        int viewCount(int view) {
            return viewCounts[view];
        }

        // Walks Int2ObjectOpenHashMap's backing table in values() order without allocating an iterator.
        void forEachTracked(CompensatedEntities owner, Consumer<PacketEntity> tick) {
            final int[] keys = this.key;
            final Object[] values = this.value;
            PacketEntity selfRoot = null;
            PacketEntity serverRoot = null;
            boolean rootsResolved = false;
            boolean noOwnRoots = false;
            if (this.containsNullKey) {
                PacketEntity entity = (PacketEntity) values[this.n];
                if (entity.getRiding() != null) {
                    if (owner.playerEntity.getRiding() == null && owner.vehicles.serverPlayerVehicle == null) {
                        noOwnRoots = true;
                    } else {
                        selfRoot = owner.selfRidingRoot();
                        serverRoot = owner.serverVehicleRoot();
                        noOwnRoots = selfRoot == null && serverRoot == null;
                    }
                    rootsResolved = true;
                    if (noOwnRoots ? owner.isSeatedShulker(entity) : !owner.isUntrackedRider(entity, selfRoot, serverRoot)) {
                        tick.accept(entity);
                    }
                } else {
                    tick.accept(entity);
                }
            }
            for (int pos = this.n; pos-- != 0; ) {
                if (keys[pos] == 0) continue;
                PacketEntity entity = (PacketEntity) values[pos];
                if (entity.getRiding() != null) {
                    if (!rootsResolved) {
                        if (owner.playerEntity.getRiding() == null && owner.vehicles.serverPlayerVehicle == null) {
                            noOwnRoots = true;
                        } else {
                            selfRoot = owner.selfRidingRoot();
                            serverRoot = owner.serverVehicleRoot();
                            noOwnRoots = selfRoot == null && serverRoot == null;
                        }
                        rootsResolved = true;
                    }
                    if (noOwnRoots) {
                        if (!owner.isSeatedShulker(entity)) continue;
                    } else if (owner.isUntrackedRider(entity, selfRoot, serverRoot)) {
                        continue;
                    }
                }
                tick.accept(entity);
            }
        }

        // Walks backing table in values() order when the local player has no own riding or server vehicle root.
        void forEachTrackedBeforeSelf(
                CompensatedEntities owner,
                long selfOrder,
                Consumer<PacketEntity> tick,
                ArrayList<PacketEntity> afterSelf) {
            final int[] keys = this.key;
            final Object[] values = this.value;
            if (this.containsNullKey) {
                PacketEntity entity = (PacketEntity) values[this.n];
                if (entity.getRiding() == null) {
                    if (entity.getClientTickOrder() > selfOrder) afterSelf.add(entity);
                    else tick.accept(entity);
                } else if (owner.isSeatedShulker(entity)) {
                    if (owner.clientTickOrder(entity) > selfOrder) afterSelf.add(entity);
                    else tick.accept(entity);
                }
            }
            for (int pos = this.n; pos-- != 0; ) {
                if (keys[pos] == 0) continue;
                PacketEntity entity = (PacketEntity) values[pos];
                if (entity.getRiding() != null) {
                    if (!owner.isSeatedShulker(entity)) continue;
                    if (owner.clientTickOrder(entity) > selfOrder) afterSelf.add(entity);
                    else tick.accept(entity);
                } else {
                    if (entity.getClientTickOrder() > selfOrder) afterSelf.add(entity);
                    else tick.accept(entity);
                }
            }
        }

        /** {@code entity}'s view mask, after adding {@code delta} to the count of each view in it. */
        private int count(@Nullable PacketEntity entity, int delta) {
            if (entity == null) return 0;
            int mask = viewMask(entity);
            for (int view = 0, left = mask; left != 0; view++, left >>>= 1)
                if ((left & 1) != 0) viewCounts[view] += delta;
            return mask;
        }

        @Override
        public PacketEntity put(int key, PacketEntity value) {
            mutations++;
            int tableSize = n;
            PacketEntity replaced = super.put(key, value);
            // An insert without a rehash takes an empty slot and moves no other entry.
            if ((count(replaced, -1) | count(value, 1)) != 0 || n != tableSize) viewMutations++;
            return replaced;
        }

        @Override
        public PacketEntity remove(int key) {
            int before = size();
            int tableSize = n;
            PacketEntity removed = super.remove(key);
            if (size() != before) {
                mutations++;
                if (count(removed, -1) != 0 || n != tableSize || viewMemberMayHaveShifted(key)) viewMutations++;
            }
            return removed;
        }

        /**
         * Whether a view member sits in the run of occupied slots from {@code removedKey}'s home slot: a removal
         * without a rehash shifts back only entries of that run, so only they can change iteration order.
         */
        private boolean viewMemberMayHaveShifted(int removedKey) {
            if (removedKey == 0) return false;
            // The value array is an Object[] at run time: reading it as PacketEntity[] throws.
            Object[] values = value;
            for (int pos = HashCommon.mix(removedKey) & mask; key[pos] != 0; pos = (pos + 1) & mask)
                if (values[pos] instanceof PacketEntity entity && viewMask(entity) != 0) return true;
            return false;
        }

        @Override
        public void clear() {
            mutations++;
            viewMutations++;
            super.clear();
            Arrays.fill(viewCounts, 0);
        }

        @Override
        public PacketEntity putIfAbsent(int key, PacketEntity value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean remove(int key, Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean replace(int key, PacketEntity oldValue, PacketEntity value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PacketEntity replace(int key, PacketEntity value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PacketEntity computeIfAbsent(int key, IntFunction<? extends PacketEntity> mapping) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PacketEntity computeIfAbsent(int key, Int2ObjectFunction<? extends PacketEntity> mapping) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PacketEntity computeIfPresent(
                int key, BiFunction<? super Integer, ? super PacketEntity, ? extends PacketEntity> remapping) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PacketEntity compute(
                int key, BiFunction<? super Integer, ? super PacketEntity, ? extends PacketEntity> remapping) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PacketEntity merge(
                int key,
                PacketEntity value,
                BiFunction<? super PacketEntity, ? super PacketEntity, ? extends PacketEntity> remapping) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void replaceAll(BiFunction<? super Integer, ? super PacketEntity, ? extends PacketEntity> function) {
            throw new UnsupportedOperationException();
        }
    }

    /** The client ticks processed so far; while a tick's entities tick, that tick is counted. */
    public long clientTicks() {
        return clientTicks;
    }

    /** A client tick's end, before its entities tick. */
    public void onClientTick() {
        clientTicks++;
    }
}
