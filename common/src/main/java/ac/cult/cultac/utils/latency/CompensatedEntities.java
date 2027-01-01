package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.bedrock.prediction.integration.BedrockPassengerPosition;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsM;
import ac.cult.cultac.checks.impl.movement.timer.ItemUseBurst;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaBlockEntityPath;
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
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectFunction;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import org.jetbrains.annotations.Nullable;

public class CompensatedEntities {
    public final ClientRavagerRoars ravagerRoars = new ClientRavagerRoars();
    public final ClientFishingPulls fishingPulls = new ClientFishingPulls();
    public final ClientPlayerModes clientPlayerModes = new ClientPlayerModes();
    public final ClientTeamCollision teamCollision = new ClientTeamCollision();
    private static final String SPRINTING_MODIFIER_ID = "minecraft:sprinting";
    /** LivingEntity#SPEED_MODIFIER_SPRINTING, which LivingEntity#setSprinting adds to movement_speed. */
    public static final AttributeModifier SPRINTING_SPEED_MODIFIER =
            new AttributeModifier(SPRINTING_MODIFIER_ID, 0.3F, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);

    public static final String SNOW_MODIFIER_ID = "minecraft:powder_snow";
    public static final Set<String> EXCLUDED_MODIFIER_IDS = Set.of(SPRINTING_MODIFIER_ID, SNOW_MODIFIER_ID);
    private static final String ATTRIBUTE_NAMESPACE = "minecraft:";
    private static final long LOCAL_PLAYER_CLIENT_TICK_ORDER = 0L;
    // Client ticks whose end has been processed, counting the one whose entities are ticking.
    private long clientTicks;
    public final EntityMap entityMap = new EntityMap();
    public final Int2ObjectOpenHashMap<TrackerData> serverPositionsMap = new Int2ObjectOpenHashMap<>(40, 0.7f);
    // Dropped items stay out of entityMap: action queries read only where the client may hold them.
    public final ClientItemPositions clientItems = new ClientItemPositions();
    // Java: for each held entity ID, the sent drops (remove_entities, a login or a level change) the client has not
    // handled yet. A held entity with one pending is gone once the client handles the packets sent so far.
    private final Int2IntOpenHashMap sentDrops = new Int2IntOpenHashMap();
    // Removed spawns the client had not proven: it may hold them from its spawn until it proves the removal.
    private final Int2ObjectOpenHashMap<UnprovenRemoval> unprovenRemovals = new Int2ObjectOpenHashMap<>();
    public final CompensatedVehicleState vehicles;
    public final UntrackedDisplays displays;
    public List<SimpleCollisionBox> fishingRodPulls = new EvictingQueue<>(100); // sanity limit to prevent leaks.
    private long nextClientEntityTickOrder = 1L;
    private final ClientEntityTickOrder clientTickMembership;
    // The entityMap values in the order addEntity put them.
    private final ArrayList<PacketEntity> addOrder = new ArrayList<>();
    // While removeEntities runs, the entities it discarded, which leave addOrder together once it ends.
    private Set<PacketEntity> discardedInBatch;
    // While addOrderMapped is set and entityMap.mutations equals addOrderMappedAt, every addOrder entry is the
    // entityMap value at its id; every addOrder write unsets addOrderMapped.
    private boolean addOrderMapped;
    private int addOrderMappedAt;
    // The sum of passengers.size() over entityMap values.
    private int trackedPassengers;
    // Working space for committed passenger seat updates.
    private final SimpleCollisionBox seatVehicleBox = new SimpleCollisionBox();
    private final SimpleCollisionBox seatVehicleScratch = new SimpleCollisionBox();
    private final SimpleCollisionBox seatBox = new SimpleCollisionBox();
    // Reused only by the sequential client entity traversal, never exposed to readers.
    private final SimpleCollisionBox riderTickBox = new SimpleCollisionBox();
    private final SimpleCollisionBox riderTickPoint = new SimpleCollisionBox();
    // The roots of the tickClientEntities call in progress, empty between calls; a nested call takes its own list.
    private final ArrayList<PacketEntity> tickRoots = new ArrayList<>();
    private boolean tickRootsInUse;
    // Type-filtered entityMap values in entityMap iteration order, current while typeViewsAt matches the map.
    private int typeViewsAt = -1;
    private List<PacketEntity> pushOrCollideCandidates = List.of();
    private List<PacketEntity> boats = List.of();
    private List<PacketEntityCamel> camels = List.of();
    private List<PacketEntityEnderDragon> enderDragons = List.of();
    private List<PacketEntity> poseCollisionCandidates = List.of();
    private List<PacketEntity> unknownCollisionCandidates = List.of();
    private List<PacketEntityHook> fishingHooks = List.of();
    private List<PacketEntityRavager> ravagers = List.of();
    // Refilled in place by refreshTypeViews.
    private final ArrayList<PacketEntity> collisionOrPlayerCandidates = new ArrayList<>();

    CultPlayer player;

    public TrackerData selfTrackedEntity;
    public PacketEntitySelf playerEntity;
    // ClientboundLogin packets sent; ClientPacketListener#handleLogin discards every entity the earlier ones made.
    public int loginsSent;
    private Vec3 rideTickSeat;
    private List<Vec3> rideTickSeats = List.of();
    // Where the client holds the local player on a vehicle it mounted since its last tick, else null.
    private @Nullable Vec3 mountPosition;
    // Two pings written this far apart are taken to be answered in two frames; PacketProcessor#processQueuedPackets
    // drains its queue until it is empty, which has no upper bound of its own.
    private static final long FRAME_NANOS = 1_000_000_000L;
    // System#nanoTime at the mount's pong, and at the first later pong of a frame that owed a client tick; 0 for none.
    private long mountAnsweredAt;
    private long tickOwedAt;
    // The longest client tick since the mount.
    private long mountTickNanos;
    // The vehicle whose far teleport the client answered since its last tick, and the seat that gave the player.
    private @Nullable PacketEntity answeredVehicle;
    private @Nullable Vec3 answeredSeat;
    private boolean seatReplacedByTeleport;
    // Until the client answers this transaction, it may hold no passenger on the local player.
    private int selfPassengersMayEmptyUntil = Integer.MIN_VALUE;
    // Until the client answers this transaction, it may hold a passenger on the local player.
    private int selfPassengersMayFillUntil = Integer.MIN_VALUE;
    // The passengers the last set_passengers for the local player named.
    private List<Integer> sentSelfPassengers = List.of();
    // While a pass replays, the last ClientLevel#tickEntities place whose tick has run; Long.MIN_VALUE otherwise.
    private long passTickedThroughOrder = Long.MIN_VALUE;
    // Numbers each client tick's block-entity pass; a rider's recorded push boxes hold until the next one starts.
    private int riderPushPass;
    private final Set<PacketEntity> riderInterpolations = new HashSet<>();
    private int movementPositionReads;
    private long movementPositionEpoch;

    /** Movement reads run at the player's place in EntityTickList, without advancing packet/interaction state. */
    public void beginMovementPositionReads() {
        if (movementPositionReads++ == 0) movementPositionEpoch++;
    }

    public void endMovementPositionReads() {
        movementPositionReads--;
    }

    public long movementPositionEpoch() {
        return movementPositionEpoch;
    }

    public boolean readingMovementPositions() {
        return movementPositionReads != 0 || passTickedThroughOrder != Long.MIN_VALUE;
    }

    /** Null outside a movement/pass read, otherwise whether this entity has interpolated at that read's place. */
    public Boolean movementReadsAfterTick(PacketEntity entity) {
        if (player.isBedrockMovement() || !readingMovementPositions() || !ticksInClientTick(entity)) return null;
        return clientTickOrder(entity) <= tickedThroughOrder();
    }

    public CompensatedEntities(CultPlayer player) {
        this.player = player;
        this.clientTickMembership = new ClientEntityTickOrder(this, player.compensatedWorld);
        this.playerEntity = new PacketEntitySelf(player);
        this.vehicles = new CompensatedVehicleState(player, this);
        this.displays = new UntrackedDisplays(player, this);
        resetClientTickOrder();
        this.selfTrackedEntity = new TrackerData(0, 0, 0, 0, 0, EntityTypeIds.PLAYER, player.lastTransactionSent.get());
    }

    public void resetClientTickOrder() {
        nextClientEntityTickOrder = 1L;
        playerEntity.setClientTickOrder(LOCAL_PLAYER_CLIENT_TICK_ORDER);
        observeLocalPlayerPosition(new Vec3(player.x, player.y, player.z));
    }

    /** ClientLevel#addEntity appends a LocalPlayer replacing one in a retained level after every entity there. */
    public void appendSelfToClientTickOrder() {
        playerEntity.setClientTickOrder(nextClientEntityTickOrder++);
        observeLocalPlayerPosition(new Vec3(player.x, player.y, player.z));
    }

    void appendEntityToClientTickOrder(PacketEntity entity) {
        entity.setClientTickOrder(nextClientEntityTickOrder++);
        // Keep the traversal cache in EntityTickList's insertion order after a section/chunk re-entry too. addEntity
        // has just appended a fresh spawn, which holds its one entry already.
        if (addOrder.isEmpty() || addOrder.getLast() != entity) {
            addOrder.remove(entity);
            addOrder.add(entity);
        }
        addOrderMapped = false;
    }

    /** Successive appendEntityToClientTickOrder calls for {@code entities}, in order, in one add-order pass. */
    void appendEntitiesToClientTickOrder(List<PacketEntity> entities) {
        if (entities.size() == 1) {
            appendEntityToClientTickOrder(entities.getFirst());
            return;
        }
        Set<PacketEntity> appended = Collections.newSetFromMap(new IdentityHashMap<>(entities.size()));
        for (PacketEntity entity : entities) {
            entity.setClientTickOrder(nextClientEntityTickOrder++);
            appended.add(entity);
        }
        addOrder.removeIf(appended::contains);
        addOrder.addAll(entities);
        addOrderMapped = false;
    }

    public void onClientEntityPositionChanged(PacketEntity entity) {
        if (!player.isBedrockMovement()) clientTickMembership.moved(entity);
    }

    public void onClientChunkTicking(int x, int z, boolean ticking) {
        if (!player.isBedrockMovement()) clientTickMembership.chunk(x, z, ticking);
    }

    /**
     * Whether the client holds {@code entityId} once it handles every packet sent so far: a sent spawn not yet
     * removed, or an entity it holds that no sent removal or level change drops.
     */
    public boolean existsAsSent(int entityId) {
        if (entityId == player.entityID || serverPositionsMap.containsKey(entityId)) return true;
        return entityMap.containsKey(entityId) && (player.isBedrockMovement() || !sentDrops.containsKey(entityId));
    }

    /** A remove_entities of {@code entityId} was sent; ClientLevel#removeEntity runs when the client handles it. */
    public void onSentRemoval(int entityId) {
        if (!player.isBedrockMovement()) sentDrops.addTo(entityId, 1);
    }

    /** A login or level change was sent: the client drops every entity it holds when it handles it. */
    public void onSentLevelDrop() {
        clientItems.levelDropSent();
        if (player.isBedrockMovement()) return;
        for (int entityId : entityMap.keySet()) sentDrops.addTo(entityId, 1);
    }

    /** A replacement ClientLevel cannot retain remote entities or their queued values. */
    public void clearClientLevel() {
        clearEntityMap();
        fishingRodPulls.clear();
        ravagerRoars.clear();
        fishingPulls.reset();
        localMoverPath = null;
        localMoverPass = null;
        localMoverIndexes = null;
        resetClientTickOrder();
    }

    public void tick() {
        this.playerEntity.setPositionRaw(player.boundingBox);
        updatePassengerPositions();
    }

    /** Drops every tracked entity, keeping their riding links. */
    public void clearEntityMap() {
        sentDrops.clear();
        for (PacketEntity entity : entityMap.values()) untrack(entity);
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

    /** The boats, minecarts, shulkers and happy ghasts, in entityMap iteration order. Read only. */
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

    /** The fishing hooks, in entityMap iteration order. Read only. */
    public List<PacketEntityHook> fishingHooks() {
        if (entityMap.viewCount(EntityMap.FISHING_HOOKS) <= 0) return fishingHooks = List.of();
        refreshTypeViews();
        return fishingHooks;
    }

    /** The ravagers, in entityMap iteration order. Read only. */
    public List<PacketEntityRavager> ravagers() {
        if (entityMap.viewCount(EntityMap.RAVAGERS) <= 0) return ravagers = List.of();
        refreshTypeViews();
        return ravagers;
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
        int hookCount = entityMap.viewCount(EntityMap.FISHING_HOOKS);
        ArrayList<PacketEntityHook> hooks = hookCount <= 0 ? null : new ArrayList<>(hookCount);
        int ravagerCount = entityMap.viewCount(EntityMap.RAVAGERS);
        ArrayList<PacketEntityRavager> ravagerList = ravagerCount <= 0 ? null : new ArrayList<>(ravagerCount);
        ArrayList<PacketEntity> collisionOrPlayer = collisionOrPlayerCandidates;
        collisionOrPlayer.clear();
        boolean anyCollisionOrPlayer = entityMap.viewCount(EntityMap.COLLISION_OR_PLAYER) > 0;
        for (PacketEntity entity : entityMap.values()) {
            if (hooks != null && entity instanceof PacketEntityHook hook) hooks.add(hook);
            if (ravagerList != null && entity instanceof PacketEntityRavager ravager) ravagerList.add(ravager);
            if (pushOrCollide != null && entity.mayPushOrCollide()) pushOrCollide.add(entity);
            boolean boat = entity.isBoat();
            boolean shulker = entity.type == EntityTypeIds.SHULKER;
            if (boatList != null && boat) boatList.add(entity);
            if (camelList != null && entity instanceof PacketEntityCamel camel) camelList.add(camel);
            if (dragonList != null && entity instanceof PacketEntityEnderDragon dragon) dragonList.add(dragon);
            if (pose != null && (boat || entity.isMinecart() || shulker || entity.isHappyGhast())) pose.add(entity);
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
        fishingHooks = hooks == null ? List.of() : hooks;
        ravagers = ravagerList == null ? List.of() : ravagerList;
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
        if (!player.isBedrockMovement()) clientTickMembership.add(entity);
    }

    private void untrack(PacketEntity entity) {
        if (entity.getTracker() != this) return;
        entity.setTracker(null);
        clientTickMembership.remove(entity);
        trackedPassengers -= entity.passengers.size();
    }

    /** Whether any entity in entityMap carries a passenger. */
    public boolean hasTrackedPassengers() {
        return trackedPassengers != 0;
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
     * Updates the committed local riding trees. Remote Java riders are seated once by their normal recursive
     * client-tick traversal, never by a sweep after an unrelated entity packet.
     */
    public void updatePassengerPositions() {
        updatePassengerPositions(List.of());
    }

    /** A passenger relink keeps established seats until rideTick, including a co-rider's pre-reseat push. */
    public void updatePassengerPositions(List<PacketEntity> keptSeats) {
        if (trackedPassengers == 0) return;
        PacketEntity selfRoot = selfRidingRoot();
        PacketEntity serverRoot = serverVehicleRoot();
        if (selfRoot != null) positionTree(selfRoot, keptSeats);
        if (serverRoot != null && serverRoot != selfRoot) positionTree(serverRoot, keptSeats);
    }

    /** Updates the riders below {@code vehicle} only; {@code vehicle} and every rider outside it keep their seats. */
    public void updatePassengerPositionsBelow(PacketEntity vehicle, List<PacketEntity> keptSeats) {
        positionTree(vehicle, keptSeats);
    }

    private void positionTree(PacketEntity root, List<PacketEntity> keptSeats) {
        for (PacketEntity passenger : root.passengers) {
            tickPassenger(root, passenger, keptSeats);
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
     * Whether {@code entity} rides outside the local player's own riding trees. Java position readers derive its
     * boxes lazily; the retained name describes storage, not a check or ticking exemption.
     */
    public boolean isUntrackedRider(PacketEntity entity) {
        if (entity.getRiding() == null) return false;
        return isUntrackedRider(entity, selfRidingRoot(), serverVehicleRoot());
    }

    /**
     * {@link #isUntrackedRider(PacketEntity)} given {@link #selfRidingRoot()} and {@link #serverVehicleRoot()} read
     * since the last riding, server vehicle or entityMap change.
     */
    public boolean isUntrackedRider(
            PacketEntity entity, @Nullable PacketEntity selfRidingRoot, @Nullable PacketEntity serverVehicleRoot) {
        if (entity.getRiding() == null) return false;
        // Every root, and a cycle's null, differs from two null roots.
        if (selfRidingRoot == null && serverVehicleRoot == null) return true;
        PacketEntity root = rootOf(entity);
        return root == null || root != selfRidingRoot && root != serverVehicleRoot;
    }

    /**
     * Before an untracked rider leaves its vehicle: anchors it at the seat its vehicle chain gives it now, the
     * position the client leaves the vehicle from, so its normal tracking resumes from there and not from wherever
     * it was when it stopped being simulated. Call it before any rider of the same change leaves: the seat depends
     * on the vehicle's passenger list.
     */
    public void settleIfUntrackedRider(PacketEntity rider) {
        if (!isUntrackedRider(rider)) return;
        rider.keepPathOfLocalRidingTree(player);
        SimpleCollisionBox seat;
        if (player.isBedrockMovement())
            seat = BedrockPassengerPosition.box(
                    player, rider, new SimpleCollisionBox());
        else if (rider == playerEntity) seat = untrackedRiderSeat(rider, 0);
        else {
            seat = new SimpleCollisionBox();
            SimpleCollisionBox candidate = new SimpleCollisionBox(), point = new SimpleCollisionBox();
            for (int i = 0, count = riderPositionCount(rider); i < count; i++) {
                riderPositionCandidate(rider, i, candidate, point);
                if (i == 0) seat.set(candidate);
                else seat.union(candidate);
            }
        }
        if (seat != null) rider.settleAtSeat(player, seat);
        else rider.markPositionInexact();
    }

    /**
     * Before a rider leaves its vehicle by a passenger list that omits it or by the vehicle's removal: anchors it where
     * Entity#stopRiding leaves it on the client, the seat it holds now. Call it before any rider of the same change
     * leaves.
     */
    public void settleDroppedRider(PacketEntity rider) {
        if (isUntrackedRider(rider)) settleIfUntrackedRider(rider);
        else if (!player.isBedrockMovement() && rider != playerEntity) rider.settleAtCommittedSeat(player);
    }

    /**
     * The movement box of {@code entity} as the client has it now; for an untracked rider, computed from its vehicle
     * chain on this call. For event-driven readers only: it allocates for every untracked rider in the chain.
     */
    public SimpleCollisionBox currentMovementBox(PacketEntity entity) {
        if (player.isBedrockMovement() && isUntrackedRider(entity)) {
            return entity.bedrockShownBox(player, new SimpleCollisionBox());
        }
        return entity.getPossibleMovementCollisionBoxes();
    }

    /**
     * Whether the seat of untracked {@code rider} can lie horizontally within {@code near}, without computing it.
     * Passenger and vehicle attachment points lie within their entity's width, so each hop seats a rider within its
     * vehicle's width plus its own width of the vehicle's centre, and the seat stays inside the root's box widened by
     * those widths. Allocates nothing; {@code rootBox} and {@code scratch} are working space.
     */
    public boolean untrackedRiderMayReach(
            PacketEntity rider, SimpleCollisionBox near, SimpleCollisionBox rootBox, SimpleCollisionBox scratch) {
        return seatMayReach(rider, near, rootBox, scratch, false);
    }

    /** {@link #untrackedRiderMayReach}, with the root where it was before the client tick in progress stepped it. */
    private boolean seatMayReach(
            PacketEntity rider,
            SimpleCollisionBox near,
            SimpleCollisionBox rootBox,
            SimpleCollisionBox scratch,
            boolean rootBeforeTick) {
        // A stopped rider or a rider shoved independently of its root can still hold its previous seat.
        if (!player.isBedrockMovement()) {
            for (int i = 0, count = rider.lazyRiderCommittedCount(rootBeforeTick); i < count; i++) {
                rider.lazyRiderCommittedBox(i, rootBox, rootBeforeTick);
                if (horizontalOverlap(rootBox, near)) return true;
            }
            List<SimpleCollisionBox> moved = rider.currentRiderPushBoxes();
            if (moved != null)
                for (int i = 0; i < moved.size(); i++) {
                    if (horizontalOverlap(moved.get(i), near)) return true;
                }
        }
        double margin = 0.0D;
        PacketEntity entity = rider;
        for (int hops = 0; entity.getRiding() != null; hops++) {
            if (hops > entityMap.size()) return true;
            PacketEntity vehicle = entity.getRiding();
            margin += BoundingBoxSize.getWidth(player, vehicle) + BoundingBoxSize.getWidth(player, entity);
            entity = vehicle;
        }
        if (rootBeforeTick) entity.getMovementCollisionBoxesBeforeTick(rootBox, scratch);
        else entity.getPossibleMovementCollisionBoxes(rootBox, scratch);
        return rootBox.minX - margin < near.maxX
                && rootBox.maxX + margin > near.minX
                && rootBox.minZ - margin < near.maxZ
                && rootBox.maxZ + margin > near.minZ;
    }

    private static boolean horizontalOverlap(SimpleCollisionBox box, SimpleCollisionBox near) {
        return box.minX < near.maxX && box.maxX > near.minX && box.minZ < near.maxZ && box.maxZ > near.minZ;
    }

    /** Numbers the next block-entity pass. A non-ticking rider keeps its previous shove until it is reseated. */
    public int beginRiderPushPass() {
        return ++riderPushPass;
    }

    /**
     * The position boxes untracked {@code rider} may push the player from in the client tick in progress. Entity#rideTick
     * runs LivingEntity#tick, whose aiStep pushes, before Entity#positionRider reseats the rider, so it pushes from the
     * seat its root gave it before the root's own tick. When the last block-entity pass moved the rider or its root, it
     * pushes from wherever that pass left it instead: every entity in a piston's area moves on its own, riders
     * included. Empty when no seat can reach {@code near}, which allocates nothing. Read only.
     */
    public List<SimpleCollisionBox> untrackedRiderPushBoxes(
            PacketEntity rider, SimpleCollisionBox near, SimpleCollisionBox rootBox, SimpleCollisionBox scratch) {
        List<SimpleCollisionBox> interpolated = rider.interpolatedRiderPushBoxes(player);
        if (interpolated != null) return interpolated;
        List<SimpleCollisionBox> moved = rider.currentRiderPushBoxes();
        if (moved != null && !rider.lazyRiderTickedThisTick()) return moved;
        if (rootOf(rider) == null || !seatMayReach(rider, near, rootBox, scratch, true)) return List.of();
        return untrackedRiderSeatsBeforeTick(rider);
    }

    /** Packet-time position: a previous block-entity shove still holds until the rider's next commonTick. */
    public SimpleCollisionBox untrackedRiderPacketBox(PacketEntity rider) {
        List<SimpleCollisionBox> moved = rider.currentRiderPushBoxes();
        if (moved != null) return moved.getFirst();
        return currentMovementBox(rider);
    }

    public void replayRiderInterpolation(PacketEntity rider) {
        riderInterpolations.add(rider);
    }

    public void stopRiderInterpolation(PacketEntity rider) {
        riderInterpolations.remove(rider);
    }

    private void finishRiderInterpolations() {
        if (riderInterpolations.isEmpty()) return;
        var iterator = riderInterpolations.iterator();
        while (iterator.hasNext()) {
            PacketEntity rider = iterator.next();
            PacketEntity root = rootOf(rider);
            if (rider.getTracker() != this || !isUntrackedRider(rider) || root == null) {
                iterator.remove();
                continue;
            }
            // Its interpolation steps in its own commonTick/aiStep, which needs it in tickingEntities as well.
            if (!ticksInClientTick(rider)) continue;
            SimpleCollisionBox seat = untrackedRiderSeat(rider, 0, root.getClientPositionBox());
            if (seat != null) rider.finishRiderInterpolation(player, seat);
            if (!rider.hasRiderInterpolation()) iterator.remove();
        }
    }

    /**
     * The seats untracked {@code rider} may hold when its own Entity#rideTick begins in the client tick in progress:
     * where the last tick's Entity#positionRider left it, on each place its root held before this tick stepped it.
     * Empty inside a riding cycle. Allocates.
     */
    public List<SimpleCollisionBox> untrackedRiderSeatsBeforeTick(PacketEntity rider) {
        if (rootOf(rider) == null) return List.of();
        if (!rider.lazyRiderTickedThisTick()) {
            List<SimpleCollisionBox> moved = rider.currentRiderPushBoxes();
            if (moved != null) return moved;
        }
        int count = rider.lazyRiderCommittedCount(true);
        if (count == 1) return List.of(rider.lazyRiderCommittedBox(new SimpleCollisionBox(), true));
        List<SimpleCollisionBox> boxes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) boxes.add(rider.lazyRiderCommittedBox(i, new SimpleCollisionBox(), true));
        return boxes;
    }

    /**
     * The movement box untracked {@code rider} holds where the client tick in progress reads entity boxes, for
     * EntityGetter#getEntityCollisions: Entity#canCollideWith admits a rider like any other entity.
     * ClientLevel#tickPassenger reseats it on its root right after the root's tick. Until then it holds where the last
     * block-entity pass left it, else where the last tick seated it, which is the seat on the place its root holds
     * now. Null inside a riding cycle. Allocates; rule far riders out with {@link #untrackedRiderMayReach} first.
     */
    @Nullable
    public SimpleCollisionBox untrackedRiderCollisionBox(PacketEntity rider) {
        return rootOf(rider) == null ? null : rider.getClientMovementCollisionBox();
    }

    /**
     * The position box untracked {@code rider} may push from: its seat, widened by every position the root of its
     * vehicle chain may hold. Null inside a riding cycle. Allocates; rule far riders out with
     * {@link #untrackedRiderMayReach} first.
     */
    @Nullable
    public SimpleCollisionBox untrackedRiderPushBox(PacketEntity rider) {
        if (!player.isBedrockMovement()) {
            List<SimpleCollisionBox> positions = rider.interpolatedRiderPushBoxes(player);
            if (positions == null) positions = untrackedRiderSeatsBeforeTick(rider);
            if (positions.isEmpty()) return null;
            SimpleCollisionBox bounds = positions.getFirst().copy();
            for (int i = 1; i < positions.size(); i++) bounds.union(positions.get(i));
            return bounds;
        }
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
        List<SimpleCollisionBox> moved = rider.currentRiderPushBoxes();
        if (moved != null) for (SimpleCollisionBox box : moved) seat.union(box);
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
                        PacketEntity.avatarHeight(EntityPose.STANDING, vehicle.scale) - vehicle.leastPoseHeight());
            }
            if (!isUntrackedRider(vehicle)) break;
            entity = vehicle;
        }
        return drop;
    }

    @Nullable
    private SimpleCollisionBox untrackedRiderSeat(PacketEntity rider, int hops) {
        return untrackedRiderSeat(rider, hops, null);
    }

    // The seat box positionPassenger would give rider, with every untracked vehicle above it seated the same way, from
    // rootBox, a box the root may hold, or from the root's possible boxes when null.
    @Nullable
    private SimpleCollisionBox untrackedRiderSeat(PacketEntity rider, int hops, @Nullable SimpleCollisionBox rootBox) {
        SimpleCollisionBox result = new SimpleCollisionBox();
        return riderSeat(rider, hops, rootBox, result, new SimpleCollisionBox());
    }

    /** The same seat transform as positionPassenger, writing the entire chain into reusable working space. */
    private SimpleCollisionBox riderSeat(
            PacketEntity rider,
            int hops,
            @Nullable SimpleCollisionBox rootBox,
            SimpleCollisionBox out,
            SimpleCollisionBox point) {
        PacketEntity vehicle = rider.getRiding();
        if (vehicle == null || hops > entityMap.size()) return null;
        if (isUntrackedRider(vehicle)) {
            if (riderSeat(vehicle, hops + 1, rootBox, out, point) == null) return null;
        } else if (rootBox != null) {
            out.set(rootBox);
        } else {
            vehicle.getPossiblePositionBoxes(out, point);
        }
        BoundingBoxSize.ridingPosition(
                vehicle, rider, player, out, vehicle.passengers.indexOf(rider), vehicle.passengers.size(), point);
        return GetBoundingBox.getBoundingBoxFromPosAndSize(
                out,
                point.minX,
                point.minY,
                point.minZ,
                BoundingBoxSize.getWidth(player, rider),
                BoundingBoxSize.getHeight(player, rider));
    }

    /**
     * Position candidates for a lazily positioned rider. Packet readers use the committed root; movement readers
     * use its ClientLevel#tickEntities position. Before rideTick, a previous block-entity shove still holds.
     */
    public int riderPositionCount(PacketEntity rider) {
        List<SimpleCollisionBox> moved = riderPositionMoves(rider);
        if (moved != null) return moved.size();
        return previewRiderSeat(rider)
                ? rider.getRiding().possibleMovementCollisionBoxCandidateCount()
                : rider.lazyRiderCommittedCount(readingMovementPositions() && !riderReadAfterTick(rider));
    }

    public SimpleCollisionBox riderPositionCandidate(
            PacketEntity rider, int index, SimpleCollisionBox out, SimpleCollisionBox point) {
        List<SimpleCollisionBox> moved = riderPositionMoves(rider);
        if (moved != null) return out.set(moved.get(index));
        if (!previewRiderSeat(rider)) {
            return rider.lazyRiderCommittedBox(index, out, readingMovementPositions() && !riderReadAfterTick(rider));
        }
        PacketEntity vehicle = rider.getRiding();
        vehicle.positionCollisionBoxCandidate(index, out);
        BoundingBoxSize.ridingPosition(
                vehicle, rider, player, out, vehicle.passengers.indexOf(rider), vehicle.passengers.size(), point);
        return GetBoundingBox.getBoundingBoxFromPosAndSize(
                out,
                point.minX,
                point.minY,
                point.minZ,
                BoundingBoxSize.getWidth(player, rider),
                BoundingBoxSize.getHeight(player, rider));
    }

    private boolean riderReadAfterTick(PacketEntity rider) {
        return clientTickOrder(rider) <= tickedThroughOrder();
    }

    private boolean previewRiderSeat(PacketEntity rider) {
        return readingMovementPositions()
                && riderReadAfterTick(rider)
                && !rider.lazyRiderTickedThisTick()
                && ticksInClientTick(rider);
    }

    private List<SimpleCollisionBox> riderPositionMoves(PacketEntity rider) {
        List<SimpleCollisionBox> moved = rider.currentRiderPushBoxes();
        if (moved == null) return null;
        return readingMovementPositions()
                        && (rider.lazyRiderTickedThisTick() || riderReadAfterTick(rider) && ticksInClientTick(rider))
                ? null
                : moved;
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
        else selfPassengersMayFillUntil = Math.max(selfPassengersMayFillUntil, transaction);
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

    /** Whether Entity#isVehicle may hold for the local player: it carries one, or an unanswered change may seat one. */
    public boolean selfPossiblyCarriesPassenger() {
        return !playerEntity.passengers.isEmpty()
                || player.lastTransactionReceived.get() < selfPassengersMayFillUntil;
    }

    /**
     * ClientPacketListener#handleRemoveEntities: {@link #removeEntity} for each id in packet order. The discarded
     * entities leave addOrder in one pass at the end, which leaves every other entity in the order one removal at a
     * time would; meanwhile addOrder only lists extra entries, which rootsInAddOrder refuses.
     */
    public void removeEntities(List<Integer> entityIds) {
        removeEntities(entityIds, vehicles.serverVehicleSends());
    }

    /** Removes the entities whose removal was sent when {@code vehicleSends} server vehicles had been. */
    public void removeEntities(List<Integer> entityIds, int vehicleSends) {
        if (entityIds.size() < 2 || discardedInBatch != null) {
            for (int entityID : entityIds) removeEntity(entityID, vehicleSends);
            return;
        }
        Set<PacketEntity> discarded = Collections.newSetFromMap(new IdentityHashMap<>());
        discardedInBatch = discarded;
        try {
            for (int entityID : entityIds) removeEntity(entityID, vehicleSends);
        } finally {
            discardedInBatch = null;
            if (!discarded.isEmpty()) {
                addOrder.removeIf(discarded::contains);
                addOrderMapped = false;
            }
        }
    }

    public void removeEntity(int entityID) {
        removeEntity(entityID, vehicles.serverVehicleSends());
    }

    private void removeEntity(int entityID, int vehicleSends) {
        int drops = sentDrops.get(entityID);
        if (drops > 1) sentDrops.put(entityID, drops - 1);
        else sentDrops.remove(entityID);
        PacketEntity previousRoot = playerEntity.getRiding();
        PacketEntity removing = entityMap.get(entityID);
        if (removing != null) {
            for (PacketEntity passenger : removing.passengers) settleDroppedRider(passenger);
        }
        PacketEntity entity = entityMap.remove(entityID);
        if (entity == null) return;
        boolean removedSelfVehicle = vehicles.serverPlayerVehicle != null && vehicles.serverPlayerVehicle == entityID;
        // A seat sent since is on the entity the client adds after this removal.
        if (removedSelfVehicle && vehicles.serverVehicleSends() == vehicleSends) {
            vehicles.clearServerVehicle();
        }
        discard(entity, previousRoot);
    }

    /**
     * Entity#setRemoved for an entity already taken out of entityMap: its passengers are ejected and it stops riding.
     * The sent vehicle state is the caller's, as it follows the packets as sent rather than as handled.
     */
    private void discard(PacketEntity entity, PacketEntity previousRoot) {
        int entityID = entity.getEntityId();
        untrack(entity);
        if (discardedInBatch != null) discardedInBatch.add(entity);
        else addOrder.remove(entity);
        addOrderMapped = false;

        Vec3 dismountSeat = dismountSeat(entity);
        for (PacketEntity passenger : new ArrayList<>(entity.passengers)) {
            passenger.eject();
        }
        if (dismountSeat != null) commitDismountSeat(dismountSeat);
        if (previousRoot != null && playerEntity.getRiding() == null) localPlayerDismounted();
        // Entity#setRemoved stops a discarded entity riding.
        entity.eject();
        if (player.isBedrockMovement()) {
            vehicles.seedStartingVelocityIfRootChanged(previousRoot);
            if (previousRoot == null)
                player.getSetbackTeleportUtil().vehicleTeleports().transferBedrockVehicleSetback(entityID);
        } else if (previousRoot != null) {
            player.getSetbackTeleportUtil().vehicleTeleports().vehicleRemoved(entityID);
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
        return root == null ? entity.getClientTickOrder() : root.tickingOrder(player);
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

    /** Entity#getRootVehicle; null inside a riding cycle (a server mounting a vehicle on its own passenger). */
    @Nullable
    public PacketEntity rootOf(PacketEntity entity) {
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
        // An earlier aiStep's setSprinting(false) may have removed whichever modifier the client held.
        boolean withNone = (state.clearedPossible() || state.mayStartLate()) && held != null;
        if (!withCanonical || SPRINTING_SPEED_MODIFIER.equals(held)) {
            return withNone ? new double[] {current, getPlayerMovementSpeed()} : new double[] {current};
        }
        return withNone
                ? new double[] {current, canonicalSpeed, getPlayerMovementSpeed()}
                : new double[] {current, canonicalSpeed};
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

    public void updateAttributes(int entityID, List<AttributeSnapshot> objects) {
        updateAttributes(entityID, objects, player.lastTransactionSent.get() + 1);
    }

    /** Applies objects, which the client has applied once it answers provenAt. */
    public void updateAttributes(int entityID, List<AttributeSnapshot> objects, int provenAt) {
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
                    // A Bedrock client never receives this attribute: Geyser sends its scale as entity data, which
                    // PacketEntitySelf#onBedrockScale takes when the client acknowledges it.
                    if (player.isBedrockMovement()) continue;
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
        boolean entityScaleChanged = false;
        // ClientPacketListener#handleUpdateAttributes drops the update for an id the client lacks.
        if (entity == null && entityID != player.entityID) return;

        if (entity != null && entityID != player.entityID) {
            for (AttributeSnapshot snapshot : objects) {
                if (matchesAttribute(snapshot, "movement_speed")) {
                    // Every modifier, the server's powder snow frost included: see ClientMovementSpeed.
                    ClientMovementSpeed ridden = entity.riddenMovementSpeed();
                    if (ridden != null) {
                        ridden.onServerSnapshot(snapshot);
                        entity.refreshRiddenMovementSpeed();
                    }
                }

                if (matchesAttribute(snapshot, "scale")) {
                    float scale = (float) calculateAttribute(snapshot, 0.0625, 16.0);
                    if (player.isBedrockMovement()) {
                        entity.onScale(scale, provenAt);
                        entityScaleChanged = true;
                    } else {
                        entity.onScaleAttribute(scale, provenAt);
                    }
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
                if (matchesAttribute(snapshot, "jump_strength")) {
                    horse.jumpStrength = calculateAttribute(snapshot, 0.0, 32.0);
                }
            }
        }

        if (entity instanceof PacketEntityRideable) {
            for (AttributeSnapshot snapshot : objects) {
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

        // A Java player's own dimensions refresh at LivingEntity#tick's end; the vehicle runner has no such refresh.
        if (selfScaleChanged && player.compensatedEntities.getSelf().inVehicle()) {
            player.refreshPlayerPose();
        }
        if (entityScaleChanged && entityID != player.entityID) {
            entity.refreshDimensions(player);
        }
    }

    private boolean matchesAttribute(AttributeSnapshot snapshot, String path) {
        String attribute = snapshot.attribute();
        return attribute.length() == ATTRIBUTE_NAMESPACE.length() + path.length()
                && attribute.startsWith(ATTRIBUTE_NAMESPACE)
                && attribute.endsWith(path);
    }

    private double calculateAttribute(AttributeSnapshot snapshot, double minValue, double maxValue) {
        return calculateAttribute(snapshot, minValue, maxValue, EXCLUDED_MODIFIER_IDS);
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

    private void tickPassenger(PacketEntity riding, PacketEntity passenger, List<PacketEntity> keptSeats) {
        if (riding == null || passenger == null) {
            return;
        }

        if (!keptSeats.contains(passenger)) positionPassenger(riding, passenger);
        for (PacketEntity passengerPassenger : passenger.passengers) {
            tickPassenger(passenger, passengerPassenger, keptSeats);
        }
    }

    /**
     * Records the seat that this client tick's Entity#rideTick ended on, after the tick-end passenger update. It is
     * computed from the compensated vehicle alone; a position packet the client sends while riding never reaches it.
     */
    public void recordRideTickSeat() {
        clearMount();
        seatReplacedByTeleport = false;
        PacketEntity riding = playerEntity.getRiding();
        if (riding == null) {
            rideTickSeat = null;
            rideTickSeats = List.of();
        } else if (player.isBedrockMovement()) {
            rideTickSeat = BoundingBoxSize.getRidingOffsetFromVehicle(riding, playerEntity, player);
        } else {
            List<Vec3> seats = new ArrayList<>();
            for (SimpleCollisionBox box : ridingPositionCandidates(riding)) {
                Vec3 seat = BoundingBoxSize.getRidingOffsetFromVehicle(riding, playerEntity, player, box);
                if (!seats.contains(seat)) seats.add(seat);
            }
            rideTickSeats = List.copyOf(seats);
            rideTickSeat = seats.getFirst();
        }
    }

    /** Discrete compensated positions, including the local player's intermediate vehicles; never a union-box center. */
    public List<SimpleCollisionBox> ridingPositionCandidates(PacketEntity entity) {
        if (entity.getRiding() == null || entity.isBoat()) return entity.getPositionCollisionBoxCandidates();
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        PacketEntity vehicle = entity.getRiding();
        for (SimpleCollisionBox parent : ridingPositionCandidates(vehicle)) {
            Vec3 seat = BoundingBoxSize.getRidingOffsetFromVehicle(vehicle, entity, player, parent);
            boxes.add(GetBoundingBox.getPacketEntityBoundingBox(
                    player, seat.x, seat.y, seat.z, entity));
        }
        return boxes;
    }

    /** The exact passenger travel and later block-entity pass may move it away from positionRider's seat. */
    public void recordRideTickSeats(List<Vec3> positions) {
        clearMount();
        rideTickSeats = List.copyOf(positions);
        rideTickSeat = rideTickSeats.isEmpty() ? null : rideTickSeats.getFirst();
    }

    private void clearMount() {
        mountPosition = null;
        answeredVehicle = null;
        answeredSeat = null;
    }

    /** Entity#setPos moved the passenger off where the client held it: its last ride tick's seat, or its mount's. */
    public void moveRideTickSeat(Vec3 position) {
        boolean mounted = mountPosition != null;
        if (rideTickSeat != null) recordRideTickSeats(List.of(position));
        if (mounted) mountPosition = position;
    }

    /**
     * The local player, which rode nothing, mounted a vehicle: Entity#startRiding moves nothing, so the client holds it
     * where it was until an Entity#positionRider. Call it before the vehicle seats its riders.
     */
    void localPlayerMounted() {
        if (player.isBedrockMovement()) return;
        mountAnsweredAt = System.nanoTime();
        tickOwedAt = 0;
        mountTickNanos = 0;
        noteMountTickRate();
        mountPosition = answeredVehicle != null && answeredVehicle == playerEntity.getRiding()
                ? answeredSeat
                : player.packetStateData.clientSidePosition;
    }

    /**
     * The client ran the tick whose end the timer rejects: Entity#positionRider seated the player on the vehicle, and
     * Level#tickBlockEntities may have shoved the player off the seat. That pass reads the entities as the tick left them.
     */
    public void onRejectedTickEnd(ClientBlockEntityPass pass) {
        if (player.isBedrockMovement()) return;
        if (playerEntity.getRiding() != null) {
            recordRideTickSeat();
            player.checkManager.getSimulationProcessor().recordRejectedRideTick(pass);
        }
        for (PacketEntity entity : entityMap.values()) entity.onTickAfterRejected(player);
    }

    /**
     * A pong of a ping written at {@code sentAt} arrived at {@code now}. Minecraft#runTick handles the queued packets of
     * a frame and then runs the client ticks it counted as owed before them. A ping written over a frame and a tick after
     * the mount's pong arrived is of a later frame, which owes a tick, and one written over a frame after that ping's pong
     * is of a frame after that tick: its Entity#rideTick has seated the player.
     */
    public void pongAnswered(long sentAt, long now) {
        if (mountPosition == null || playerEntity.getRiding() == null || !picksFromHeldSeat()) return;
        noteMountTickRate();
        if (tickOwedAt == 0) {
            if (sentAt - mountAnsweredAt > FRAME_NANOS + mountTickNanos) tickOwedAt = now;
        } else if (sentAt - tickOwedAt > FRAME_NANOS) {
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
     * The local player rides nothing any more. Entity#stopRiding moves nothing either: a ride no Entity#rideTick was
     * part of leaves the player where its mount found it.
     */
    void localPlayerDismounted() {
        if (mountPosition != null && picksFromHeldSeat()) player.packetStateData.clientSidePosition = mountPosition;
        clearMount();
    }

    /**
     * The client answered the teleport_entity that set {@code vehicle} at {@code position}:
     * ClientPacketListener#handleTeleportEntity answers after its Entity#positionRider of the local player, which may
     * arrive ahead of the mount's pong.
     */
    public void vehicleTeleportAnswered(PacketEntity vehicle, Vec3 position) {
        if (player.isBedrockMovement() || player.getClientVersion().isOlderThan(ClientVersion.V_1_21_2)) return;
        Vec3 seat = BoundingBoxSize.getRidingOffsetFromVehicle(
                vehicle,
                playerEntity,
                player,
                GetBoundingBox.getPacketEntityBoundingBox(player, position.x, position.y, position.z, vehicle));
        if (playerEntity.getRiding() == vehicle) {
            player.checkManager.getSimulationProcessor().moveRider(seat);
        } else if (playerEntity.getRiding() == null && picksFromHeldSeat()) {
            answeredVehicle = vehicle;
            answeredSeat = seat;
        }
    }

    /** ClientPacketListener#handleMovePlayer moved a player that is no passenger off the seat its last ride tick gave. */
    public void onAcceptedPosition() {
        if (rideTickSeat == null) return;
        seatReplacedByTeleport = true;
        rideTickSeat = null;
        rideTickSeats = List.of();
    }

    public List<Vec3> lastRideTickSeats() {
        return rideTickSeats;
    }

    /** The seat the last client tick's Entity#rideTick ended on while the player is there, or null. */
    public Vec3 lastRideTickSeat() {
        return rideTickSeat;
    }

    /**
     * Where a Java passenger's ClientPacketListener#handleMovePlayer reports it, from Cult's state alone. A passenger
     * stays where the last Entity#rideTick's Entity#positionRider seated it; before its first ride tick it stays where
     * it mounted, as Entity#startRiding moves nothing.
     */
    public Vec3 passengerReportPosition() {
        return rideTickSeat != null ? rideTickSeat : new Vec3(player.x, player.y, player.z);
    }

    /**
     * Where Minecraft#pick sees the local player at the start of a client tick, before ClientLevel#tickEntities: on
     * the seats the last Entity#rideTick ended on, or, when the last client tick ended off a vehicle, at its position,
     * which a mount since leaves as it is.
     */
    public List<Vec3> pickPositions() {
        if (mountPosition != null && playerEntity.getRiding() != null) return List.of(mountPosition);
        if (rideTickSeat == null) return List.of(new Vec3(player.x, player.y, player.z));
        return player.isBedrockMovement() ? List.of(rideTickSeat) : rideTickSeats;
    }

    /**
     * Whether a mounted player's attacks, uses and sight start from {@link #pickPositions}: the clients whose
     * Entity#startRiding, handlers and Minecraft#tick order were read, from 1.21.11.
     */
    public boolean picksFromHeldSeat() {
        return !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11);
    }

    /** Where Minecraft#handleKeybinds finds the riding local player when it uses an item or a block. */
    public Vec3 riderActionPosition() {
        return picksFromHeldSeat()
                ? pickPositions().getFirst()
                : BoundingBoxSize.getRidingOffsetFromVehicle(playerEntity.getRiding(), player);
    }

    /** Whether the local player was a passenger at the end of the last client tick. */
    public boolean rodeLastClientTick() {
        return rideTickSeat != null || seatReplacedByTeleport;
    }

    /**
     * The seat the local player stays at when it leaves {@code vehicle} now, or null when the engine position must
     * not come from the seat. Client-side Entity#stopRiding moves nothing, so the player keeps the position the last
     * Entity#rideTick gave it through Entity#positionRider. That holds for a vehicle it controls too: there the
     * engine position its MoveVehicle packets carry is the vehicle's, not the rider's.
     */
    public Vec3 dismountSeat(PacketEntity vehicle) {
        if (player.isBedrockMovement() || rideTickSeat == null || playerEntity.getRiding() != vehicle) return null;
        if (rootOf(vehicle) == null) return null;
        return mountPosition != null && picksFromHeldSeat() ? mountPosition : rideTickSeat;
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
        // startRiding only links a boat. Its first tick samples this position before positionRider seats it;
        // packet updates must also preserve a later piston/shulker displacement until its next rideTick.
        if (!player.isBedrockMovement() && passenger.isBoat()) return;
        seatPassenger(riding, passenger);
    }

    private void seatPassenger(PacketEntity riding, PacketEntity passenger) {
        Vec3 passengerPosition = BoundingBoxSize.getRidingOffsetFromVehicle(
                riding, passenger, player, riding.getPossiblePositionBoxes(seatVehicleBox, seatVehicleScratch));
        passenger.inheritPositionCertainty(riding);
        passenger.setPassengerPosition(
                player,
                GetBoundingBox.getPacketEntityBoundingBox(
                        seatBox, player, passengerPosition.x, passengerPosition.y, passengerPosition.z, passenger));
        if (passenger == playerEntity) {
            player.packetStateData.clientSidePosition = passengerPosition;
        }
    }

    /** Adds the entity the client's ClientPacketListener#handleAddEntity adds. */
    public void addEntity(int entityID, int entityType, Vec3 position, float xRot, float yRot, int data) {
        discardReplaced(entityID);
        // ClientItemPositions holds dropped items: nothing collides with, pushes, picks or reaches them.
        if (entityType == EntityTypeIds.ITEM) return;
        addEntity(entityID, entityType, position, xRot, yRot, data, 0L);
    }

    /** The client added {@code display} to its level under {@code entityID}, replacing the entity that held it. */
    public void displayAdded(int entityID, DisplayTracker display) {
        discardReplaced(entityID);
        display.setClientTickOrder(nextClientEntityTickOrder++);
    }

    private void discardReplaced(int entityID) {
        // ClientLevel#addEntity first discards the entity holding this ID: it stops riding and ejects its riders.
        PacketEntity previous = player.isBedrockMovement() ? null : entityMap.get(entityID);
        if (previous != null) {
            PacketEntity previousRoot = playerEntity.getRiding();
            for (PacketEntity passenger : previous.passengers) settleDroppedRider(passenger);
            entityMap.remove(entityID);
            discard(previous, previousRoot);
        }
    }

    /**
     * Adds the entity after every other one, or at the place {@code tickOrder} it already has in
     * ClientLevel#tickEntities unless that is 0.
     */
    PacketEntity addEntity(
            int entityID, int entityType, Vec3 position, float xRot, float yRot, int data, long tickOrder) {
        PacketEntity packetEntity = createTrackedEntity(entityID, entityType, position, xRot, data);
        if (!player.isBedrockMovement() && EntityTypeUtil.isTamableAnimal(entityType))
            packetEntity.tamable = new ClientTamableOwner();
        packetEntity.setClientPhysicalRotation(xRot, yRot);
        if (packetEntity.newPacketLocation != null) {
            packetEntity.newPacketLocation.setCurrentAndTargetRotation(xRot, yRot);
        }

        // MCP-Reborn ClientPacketListener#handleLogin adds the LocalPlayer first,
        // and later ClientboundAddEntityPacket handlers call ClientLevel#addEntity
        // in receive order. ClientLevel#tickEntities then iterates EntityTickList
        // in that insertion order, so mirror the client's add sequence instead of
        // assuming server entity IDs match tick order.
        if (player.isBedrockMovement()) packetEntity.setClientTickOrder(nextClientEntityTickOrder++);
        PacketEntity replaced = entityMap.put(entityID, packetEntity);
        if (replaced != null) {
            // Bedrock keeps its own actor replacement.
            untrack(replaced);
            addOrder.remove(replaced);
        }
        addOrder.add(packetEntity);
        addOrderMapped = false;
        track(packetEntity);
        if (tickOrder != 0L && clientTickMembership.isTicking(packetEntity)) {
            packetEntity.setClientTickOrder(tickOrder);
            addOrder.removeLast();
            int index = addOrder.size();
            while (index > 0 && addOrder.get(index - 1).getClientTickOrder() > tickOrder) index--;
            addOrder.add(index, packetEntity);
        }
        return packetEntity;
    }

    private PacketEntity createTrackedEntity(int entityID, int entityType, Vec3 position, float xRot, int data) {
        if (!player.isBedrockMovement() && entityType == EntityTypeIds.FIREWORK_ROCKET)
            return new PacketEntityFirework(player, entityID, entityType, position);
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
        if (!player.isBedrockMovement() && entityType == EntityTypeIds.PUFFERFISH)
            return new PacketEntityPufferfish(player, entityID, entityType, position);
        if (typeKey.equals("minecraft:armor_stand"))
            return new PacketEntityArmorStand(player, entityID, entityType, position);
        if (typeKey.equals("minecraft:creaking"))
            return new PacketEntityCreaking(player, entityID, entityType, position);
        if (typeKey.equals("minecraft:interaction"))
            return new PacketEntityInteraction(player, entityID, entityType, position);
        if (typeKey.equals("minecraft:spider") || typeKey.equals("minecraft:cave_spider"))
            return new PacketEntitySpider(player, entityID, entityType, position);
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
        if (entityType == EntityTypeIds.RAVAGER) return new PacketEntityRavager(player, entityID, entityType, position);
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
        clientPlayerModes.localPlayerReplaced();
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
            if (entity instanceof PacketEntityPlayer remote) remote.onEquipment(slot, slots.get(index).item());

            if (slot == EquipmentSlot.SADDLE) {
                entity.saddleItem = slots.get(index).item();
                ClientSaddle.update(player, entity);
            } else if (slot == EquipmentSlot.BODY && entity instanceof PacketEntityHappyGhast happyGhast) {
                happyGhast.bodyItem = slots.get(index).item();
            } else if (slot == EquipmentSlot.FEET && entity.isLivingEntity()) {
                entity.feetItem = slots.get(index).item();
            }
        }
        vehicles.markSaddleControlSwitch(entity, controlled);
    }

    private void updateSelfEquipment(int entityID, EquipmentSlot slot, SimItemStack stack) {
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
        CompensatedInventory inventory = player.getInventory();
        inventory.applyServerUpdate(() -> inventory.inventory.getInventoryStorage().setItem(inventorySlot, converted));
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
        if (entity instanceof PacketEntityArmorStand stand) stand.updateActionMetadata(watchableObjects);
        if (entity.tamable != null)
            entity.tamable.update(
                    watchableObjects, player.user.getCultConnection().getObservedProtocol());
        if (entity instanceof PacketEntityPufferfish fish) fish.updateMetadata(player, watchableObjects);
        if (WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.ENTITY_SHARED_FLAGS) instanceof Byte value)
            entity.actionSharedFlags = value;
        if (entity.isDisplay()) {
            if (WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.DISPLAY_POS_ROT_INTERPOLATION_DURATION)
                    instanceof Integer value) entity.onDisplayTeleportDuration(value);
        }
        if (entity.isLivingEntity()) {
            if (WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.ENTITY_POSE)
                    instanceof EntityPose value) {
                EntityPose previous = entity.actionPose;
                entity.onPose(value, provenAt);
                // Entity#onSyncedDataUpdated refreshes the dimensions on DATA_POSE; avatar boxes are sized by pose.
                if (value != previous && !entity.isAvatar() && !player.isBedrockMovement())
                    entity.refreshDimensions(player);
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
            ClientMovementSpeed ridden = entity.riddenMovementSpeed();
            var frozen = WatchableIndexUtil.getIndex(watchableObjects, WatchableIndexUtil.ENTITY_TICKS_FROZEN);
            if (ridden != null && frozen != null && frozen.value() instanceof Integer value) {
                ridden.onTicksFrozen(value);
            }
        }
        if (entity instanceof PacketEntityCreaking creaking) {
            if (WatchableIndexUtil.value(watchableObjects, 16) instanceof Boolean value) creaking.actionCanMove = value;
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
        if (modelType != null && modelType.has(EntityTypes.ARROW)) {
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
        if (entity instanceof PacketEntityShulker) {
            applyShulkerMetadata(entity, watchableObjects);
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
            Object attached =
                    WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.FIREWORK_ATTACHED_TO_TARGET);
            if (entity instanceof PacketEntityFirework rocket) {
                rocket.attachment = attached instanceof OptionalInt optional
                        ? optional.orElse(-1)
                        : attached instanceof Optional<?> optional && optional.orElse(null) instanceof Integer id
                                ? id
                                : -1;
            }
            trackFireworkIfAttachedToPlayer(entityID, attached);
        }

        if (entity instanceof PacketEntityHook hook) {
            if (WatchableIndexUtil.value(watchableObjects, WatchableIndexUtil.FISHING_HOOKED_ENTITY)
                    instanceof Integer hooked) hook.setAttached(player, hooked - 1); // the server adds 1 to the ID
            if (!player.isBedrockMovement()) {
                if (WatchableIndexUtil.value(watchableObjects, 9) instanceof Boolean biting) hook.setBiting(biting);
            }
        }

        if (entity instanceof PacketEntityRideable) {
            applyNoAiMetadata(entity, watchableObjects);
        }
    }

    private void applyAgeableMetadata(PacketEntity entity, List<EntityMetadata.Entry> watchableObjects) {
        int babyIndex = WatchableIndexUtil.babyIndex(entity.type);
        if (babyIndex < 0) return;

        if (!WatchableIndexUtil.has(watchableObjects, babyIndex)) return;

        Object value = WatchableIndexUtil.value(watchableObjects, babyIndex);
        // Required because bukkit Ageable doesn't align with minecraft's ageable
        if (value instanceof Boolean) {
            entity.isBaby = (boolean) value;
        } else if (value instanceof Byte) {
            entity.isBaby = ((Byte) value) < 0;
        }
        // AgeableMob, Zombie, Zoglin and Piglin#onSyncedDataUpdated refresh the actual box immediately on DATA_BABY_ID.
        // Position interpolation keeps its feet; it must not keep the previous age's dimensions.
        if (!player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2))
            entity.refreshDimensions(player);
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

    private void applyShulkerMetadata(PacketEntity entity, List<EntityMetadata.Entry> watchableObjects) {
        EntityMetadata.Entry attachFaceData =
                WatchableIndexUtil.getIndex(watchableObjects, WatchableIndexUtil.SHULKER_ATTACH_FACE);
        Direction attachFace = null;
        if (attachFaceData != null && attachFaceData.value() != null) {
            attachFace = attachFaceData.value() instanceof Direction direction
                    ? direction
                    : Direction.valueOf(attachFaceData.value().toString().toUpperCase());
        }
        EntityMetadata.Entry peekData = WatchableIndexUtil.getIndex(watchableObjects, WatchableIndexUtil.SHULKER_PEEK);
        Byte peekValue = peekData != null && peekData.value() instanceof Byte value ? value : null;
        ((PacketEntityShulker) entity).onShapeData(attachFace, peekValue);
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

        if (entity instanceof PacketEntityStrider strider) {
            if (WatchableIndexUtil.value(watchableObjects, layout.striderBoostTime()) instanceof Integer boost) {
                ((PacketEntityRideable) entity).boost.onSynced(boost, zeroStops);
            }
            // Strider defines DATA_SUFFOCATING immediately after DATA_BOOST_TIME in every supported layout.
            EntityMetadata.Entry coldData =
                    WatchableIndexUtil.getIndex(watchableObjects, layout.striderBoostTime() + 1);
            if (!player.isBedrockMovement() && coldData != null && coldData.value() instanceof Boolean cold) {
                strider.onSuffocatingMetadata(cold);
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
            happyGhast.staysStill = staysStill;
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

    private void trackFireworkIfAttachedToPlayer(int entityID, Object rawValue) {
        boolean attachedToPlayer = rawValue instanceof OptionalInt optionalInt
                && optionalInt.isPresent()
                && optionalInt.getAsInt() == player.entityID;
        if (!attachedToPlayer && rawValue instanceof Optional<?> optional) {
            attachedToPlayer = optional.isPresent()
                    && optional.get() instanceof Integer referencedEntity
                    && referencedEntity == player.entityID;
        }
        if (attachedToPlayer) {
            player.compensatedFireworks.addNewFirework(entityID);
        }
    }

    private void applyNoAiMetadata(PacketEntity entity, List<EntityMetadata.Entry> watchableObjects) {
        EntityMetadata.Entry mobFlags = WatchableIndexUtil.getIndex(watchableObjects, WatchableIndexUtil.MOB_FLAGS);
        if (mobFlags != null) {
            entity.noAI = ((byte) mobFlags.value() & 0x01) != 0;
        }
    }

    /** Entity#setPos updates ticking-section membership even when a block entity moved a lazy rider. */
    public void onLazyRiderMoved(PacketEntity rider, SimpleCollisionBox box) {
        if (player.isBedrockMovement()) return;
        clientTickMembership.moved(rider, (box.minX + box.maxX) / 2, box.minY, (box.minZ + box.maxZ) / 2);
    }

    /**
     * Whether a Bedrock actor is held where it entered a chunk the client has not loaded: it stays there through later
     * moves until the chunk loads, and a remote player placed there leaves only by a teleport.
     */
    public boolean isInBedrockLimbo(PacketEntity entity) {
        Vec3 position = entity.clientPhysicalPosition;
        return position != null && !entity.isInLoadedChunk(player.compensatedWorld, position);
    }

    /** ClientLevel root/passenger order and client ticking membership. */
    public boolean isTicking(PacketEntity entity) {
        if (entity.type == EntityTypeIds.PLAYER) return true;
        if (!player.isBedrockMovement() && isUntrackedRider(entity)) return clientTickMembership.isTicking(entity);
        return isInTickingChunk(entity);
    }

    private boolean isInTickingChunk(PacketEntity entity) {
        Vec3 position = entity.clientPhysicalPosition;
        return position != null
                && entity.isInClientTickingChunk(
                        player.compensatedWorld, CultMath.floor(position.x) >> 4, CultMath.floor(position.z) >> 4);
    }

    // Whether the vehicle the local player rides began the client tick in progress in a chunk known to tick.
    private boolean selfVehicleInTickingChunk;
    // The columns of the vehicles below the local player at the start of tickClientEntities; null outside it.
    private @Nullable LongOpenHashSet selfVehicleColumns;

    public boolean selfVehicleInTickingChunk() {
        return selfVehicleInTickingChunk;
    }

    public void tickClientEntities(Consumer<PacketEntity> tick) {
        tickClientEntities(tick, null);
    }

    /** As {@link #tickClientEntities(Consumer)}, without the tree of {@code left}. */
    public void tickClientEntities(Consumer<PacketEntity> tick, @Nullable PacketEntity left) {
        boolean owned = !tickRootsInUse;
        PacketEntity selfRoot = selfRidingRoot();
        boolean outerInTickingChunk = selfVehicleInTickingChunk;
        LongOpenHashSet outerColumns = selfVehicleColumns;
        selfVehicleInTickingChunk = selfRoot != null && isInTickingChunk(getSelf().getRiding());
        selfVehicleColumns = selfRoot != null && rotShowsTick(selfRoot) ? vehicleColumns() : null;
        List<PacketEntity> roots = rootsInAddOrder();
        if (roots == null) {
            roots = rootsList(entityMap.size() + 1);
            roots.addAll(entityMap.values());
            roots.add(getSelf());
            roots.removeIf(entity -> entity.getRiding() != null || !rootTicks(entity));
            roots.sort(Comparator.comparingLong(PacketEntity::getClientTickOrder));
        }
        boolean frozen =
                player.packetStateData.serverTicksFrozen && player.packetStateData.serverFrozenTickStepsRemaining == 0;
        tickRootsInUse = true;
        try {
            for (PacketEntity root : roots) {
                if (root == left || frozen && !containsPlayer(root)) continue;
                tickEntityTree(root, tick);
            }
        } finally {
            selfVehicleInTickingChunk = outerInTickingChunk;
            selfVehicleColumns = outerColumns;
            if (owned) {
                // Retain no entity between ticks.
                tickRoots.clear();
                tickRootsInUse = false;
            }
        }
        finishRiderInterpolations();
    }

    /** The empty owned roots list, or a new one while a tickClientEntities call is iterating it. */
    private List<PacketEntity> rootsList(int capacity) {
        if (tickRootsInUse) return new ArrayList<>(capacity);
        tickRoots.clear();
        tickRoots.ensureCapacity(capacity);
        return tickRoots;
    }

    /**
     * Whether the client tick in progress ticks {@code entity}: {@link #tickClientEntities} from 1.17, and
     * {@link #forEachTrackedEntity} before it.
     */
    public boolean ticksInClientTick(PacketEntity entity) {
        if (entity == playerEntity) return false;
        if (player.isBedrockMovement() || player.getClientVersion().isOlderThan(ClientVersion.V_1_17)) return true;
        // An entity that ticked keeps that tick: a move during it into a chunk that stopped ticking, such as a rider's
        // positionRider, removes it from tickingEntities for the next traversal only.
        if (entity.tickedThisTick(player) || entity.lazyRiderTickedThisTick()) return true;
        PacketEntity root = rootOf(entity);
        if (root == null) return false;
        boolean frozen =
                player.packetStateData.serverTicksFrozen && player.packetStateData.serverFrozenTickStepsRemaining == 0;
        if (frozen && !containsPlayer(root)) return false;
        for (PacketEntity ticking = entity; ticking != null; ticking = ticking.getRiding()) {
            if (!(ticking.getRiding() == null ? rootTicks(ticking) : passengerTicks(ticking, root))) return false;
        }
        return true;
    }

    /**
     * Whether the client tick in progress ticks {@code root}. Before 26.3 LocalPlayer#tick sends a passenger's Rot from
     * Entity#rideTick, which ClientLevel#tickPassenger runs only under the root's own tick: the Rot shows that tick
     * where the chunk under the root is not known to tick.
     */
    private boolean rootTicks(PacketEntity root) {
        return isTicking(root) || rotShowsTick(root);
    }

    private boolean rotShowsTick(PacketEntity root) {
        return root == selfRidingRoot()
                && !player.isBedrockMovement()
                && player.getClientVersion().isOlderThan(ClientVersion.V_26_3)
                && player.packetStateData.hasPassengerRotationThisClientTick();
    }

    /**
     * Whether ClientLevel#tickPassenger ticks {@code passenger} under {@code root}. It ticks a rider that is no player
     * only while tickingEntities holds it, by the section the rider is in. A Rot that shows the root's tick shows that
     * of every vehicle below the local player, and so that the columns those vehicles are in tick.
     */
    private boolean passengerTicks(PacketEntity passenger, PacketEntity root) {
        if (isTicking(passenger)) return true;
        if (!rotShowsTick(root)) return false;
        for (PacketEntity below = getSelf().getRiding(); below != null; below = below.getRiding()) {
            if (below == passenger) return true;
        }
        Vec3 at = passenger.clientPhysicalPosition;
        return at != null && (selfVehicleColumns != null ? selfVehicleColumns : vehicleColumns()).contains(column(at));
    }

    /** The columns of the vehicles below the local player; a player among them ticks in any column. */
    private LongOpenHashSet vehicleColumns() {
        var columns = new LongOpenHashSet();
        for (PacketEntity below = getSelf().getRiding(); below != null; below = below.getRiding()) {
            if (below.type != EntityTypeIds.PLAYER && below.clientPhysicalPosition != null)
                columns.add(column(below.clientPhysicalPosition));
        }
        return columns;
    }

    private static long column(Vec3 at) {
        return (long) (CultMath.floor(at.x) >> 4) << 32 | (CultMath.floor(at.z) >> 4) & 0xFFFFFFFFL;
    }

    /**
     * The last ClientLevel#tickEntities place whose entity has ticked where the client tick in progress reads entity
     * boxes: the place before the local player's for its own tick, or the one a replayed pass sets.
     */
    public long tickedThroughOrder() {
        return passTickedThroughOrder != Long.MIN_VALUE ? passTickedThroughOrder : clientTickOrder(playerEntity) - 1;
    }

    public long passTickedThroughOrder() {
        return passTickedThroughOrder;
    }

    private Vec3 passLocalPlayerPosition;
    // The position boxes a replayed block-entity pass has moved remote roots to so far, or null outside one.
    private Map<PacketEntity, SimpleCollisionBox> passCollisionBoxes;
    private JavaBlockEntityPath localBlockEntityPath;
    private long[] localBlockEntitySectionEntries;
    // localPathMoverIndexes for the last local path and replayed pass.
    private JavaBlockEntityPath localMoverPath;
    private ClientBlockEntityPass localMoverPass;
    private int[] localMoverIndexes;

    public Vec3 passLocalPlayerPosition() {
        return passLocalPlayerPosition;
    }

    public void setPassLocalPlayerPosition(Vec3 position) {
        passLocalPlayerPosition = position;
    }

    /**
     * Where the block-entity pass being replayed has moved {@code entity} by now, as its movement box, or null when the
     * replay does not move it: Level#tickBlockEntities moves each entity in turn, and a later move collides with the
     * entities where the earlier ones left them.
     */
    public SimpleCollisionBox passCollisionBox(PacketEntity entity) {
        return passCollisionBoxes == null ? null : passCollisionBoxes.get(entity);
    }

    public Map<PacketEntity, SimpleCollisionBox> passCollisionBoxes() {
        return passCollisionBoxes;
    }

    public void setPassCollisionBoxes(Map<PacketEntity, SimpleCollisionBox> boxes) {
        passCollisionBoxes = boxes;
    }

    public void observeLocalPlayerPosition(Vec3 position) {
        if (!player.isBedrockMovement()) clientTickMembership.localPlayer(getSelf(), position);
    }

    /** Commit only the selected local path's section changes, once, before replaying the foreign entities. */
    public void prepareLocalBlockEntityPath(
            JavaBlockEntityPath path) {
        localBlockEntityPath = path;
        if (path == null) {
            localBlockEntitySectionEntries = null;
            observeLocalPlayerPosition(new Vec3(player.x, player.y, player.z));
            return;
        }
        observeLocalPlayerPosition(path.start());
        localBlockEntitySectionEntries = new long[path.pass().movers().size()];
        for (int i = 0; i < localBlockEntitySectionEntries.length; i++) {
            localBlockEntitySectionEntries[i] = clientTickMembership.localSectionEntry();
            observeLocalPlayerPosition(path.position(i, true));
        }
    }

    /**
     * For each of {@code pass}'s movers, List#indexOf of it in the movers of {@code path}'s own pass, which can be a
     * different pass object: computed once for all the actors that replay the same pass beside the same local path.
     * Read only.
     */
    public int[] localPathMoverIndexes(JavaBlockEntityPath path, ClientBlockEntityPass pass) {
        if (path != localMoverPath || pass != localMoverPass) {
            List<ClientBlockEntityPass.Mover> local = path.pass().movers();
            Map<ClientBlockEntityPass.Mover, Integer> first = new HashMap<>(local.size() * 2);
            for (int i = 0; i < local.size(); i++) first.putIfAbsent(local.get(i), i);
            List<ClientBlockEntityPass.Mover> movers = pass.movers();
            int[] indexes = new int[movers.size()];
            for (int i = 0; i < indexes.length; i++) indexes[i] = first.getOrDefault(movers.get(i), -1);
            localMoverPath = path;
            localMoverPass = pass;
            localMoverIndexes = indexes;
        }
        return localMoverIndexes;
    }

    public boolean localPlayerPrecedesInEntityQuery(
            PacketEntity actor,
            Vec3 localPosition,
            Vec3 actorPosition,
            JavaBlockEntityPath path,
            int mover) {
        long order = path != null && path == localBlockEntityPath
                ? localBlockEntitySectionEntries[mover]
                : clientTickMembership.localSectionEntry();
        return clientTickMembership.precedesInQuery(getSelf(), localPosition, order, actor, actorPosition);
    }

    /** Whether Level#getEntities lists {@code first} at {@code a} before {@code second} at {@code b}. */
    public boolean precedesInEntityQuery(PacketEntity first, Vec3 a, PacketEntity second, Vec3 b) {
        return clientTickMembership.precedesInQuery(first, a, clientTickMembership.sectionEntry(first), second, b);
    }

    /** Sets {@link #tickedThroughOrder()} for a replayed pass; Long.MIN_VALUE ends it. */
    public void setPassTickedThroughOrder(long order) {
        passTickedThroughOrder = order;
        movementPositionEpoch++;
    }

    /**
     * The Shulker#onPeekAmountChange moves of the client tick in progress whose shulkers tick before, or after, the
     * local player in ClientLevel#tickEntities, in that order. Each moves no passenger of its own root vehicle; a
     * shulker riding outside the player's riding trees opens from the seat its rideTick begins on.
     */
    public List<ClientBlockEntityPass.ShulkerPeek> shulkerPeekMoves(boolean beforePlayer) {
        if (player.isBedrockMovement()) return List.of();
        long playerOrder = clientTickOrder(playerEntity);
        PacketEntity rootOfSelf = rootOfSelf();
        List<ClientBlockEntityPass.ShulkerPeek> moves = null;
        for (PacketEntity entity : unknownCollisionCandidates()) {
            if (!(entity instanceof PacketEntityShulker shulker)) continue;
            if (clientTickOrder(shulker) < playerOrder != beforePlayer) continue;
            if (sharesRootVehicleWithSelf(shulker, rootOfSelf)) continue;
            ClientBlockEntityPass.ShulkerPeek move = shulker.peekMove();
            if (move == null) continue;
            if (moves == null) moves = new ArrayList<>(2);
            moves.add(move);
        }
        if (moves == null) return List.of();
        moves.sort(Comparator.comparingLong(ClientBlockEntityPass.ShulkerPeek::tickOrder));
        return moves;
    }

    /** Whether {@code travel} comes near a shulker lid whose box depends on the client's trig table. */
    public boolean lidReadsTable(SimpleCollisionBox travel) {
        for (PacketEntity entity : unknownCollisionCandidates())
            if (entity instanceof PacketEntityShulker shulker && shulker.lidReadsTable(travel)) return true;
        return false;
    }

    /** Gives every tracked living entity LinearInterpolationHandler. */
    public void useLinearInterpolationHandlers() {
        PacketEntity self = getSelf();
        for (PacketEntity entity : entityMap.values()) {
            if (entity != self) entity.useLinearInterpolationHandler(player);
        }
    }

    /** Runs legacy client entity state ticks in entity-map order; Java remote riders retain lazy position storage. */
    public void forEachTrackedEntity(Consumer<PacketEntity> tick) {
        if (entityMap.isEmpty()) return;
        entityMap.forEachTracked(this, tick, player.isBedrockMovement());
    }

    private void tickUntrackedRider(PacketEntity entity, Consumer<PacketEntity> tick, boolean bedrock) {
        if (bedrock) {
            // Remote passengers keep lazy seats, but their shell still advances each client tick.
            if (entity instanceof PacketEntityShulker shulker) shulker.onMovement(player);
        } else {
            tickLazyRider(entity, tick);
        }
    }

    /**
     * The ticking roots, self included, in the stable client tick order sort of entityMap values then self; null
     * unless the add order holds exactly the entityMap values with strictly increasing tick orders. The list is
     * {@link #rootsList}'s.
     */
    private List<PacketEntity> rootsInAddOrder() {
        int size = addOrder.size();
        if (size != entityMap.size()) return null;
        boolean mapped = addOrderMapped && addOrderMappedAt == entityMap.mutations;
        PacketEntity self = getSelf();
        long selfOrder = self.getClientTickOrder();
        boolean selfPending = self.getRiding() == null && isTicking(self);
        // Tracked passengers ride, so they are never roots.
        List<PacketEntity> roots = rootsList(Math.max(1, size + 1 - trackedPassengers));
        long previous = Long.MIN_VALUE;
        for (int i = 0; i < size; i++) {
            PacketEntity entity = addOrder.get(i);
            if (!mapped && entityMap.get(entity.getEntityId()) != entity) return null;
            if (entity.getRiding() != null || !rootTicks(entity)) continue;
            long order = entity.getClientTickOrder();
            if (order <= previous) return null;
            previous = order;
            // Self ticks after an entity sharing its order.
            if (selfPending && selfOrder < order) {
                roots.add(self);
                selfPending = false;
            }
            roots.add(entity);
        }
        if (selfPending) roots.add(self);
        addOrderMapped = true;
        addOrderMappedAt = entityMap.mutations;
        return roots;
    }

    private static boolean containsPlayer(PacketEntity entity) {
        if (entity.type == EntityTypeIds.PLAYER) return true;
        for (PacketEntity passenger : entity.passengers) if (containsPlayer(passenger)) return true;
        return false;
    }

    private void tickEntityTree(PacketEntity entity, Consumer<PacketEntity> tick) {
        // Player.tick reads isSpectator before its normal tick. Players cache PlayerInfo here.
        if (entity == getSelf()) clientPlayerModes.cacheLocalPlayer(player.playerUUID);
        if (entity instanceof PacketEntityPlayer remote && remote.actionPresent) remote.cacheInfo(clientPlayerModes);
        boolean lazy = isUntrackedRider(entity);
        if (entity != getSelf()) {
            if (lazy) tickLazyRider(entity, tick);
            else tick.accept(entity);
            // LivingEntity#tick ends with refreshDirtyAttributes, after aiStep and before its riders tick.
            if (entity.hasDirtyScale()) entity.refreshDimensions(player);
        }
        if (!lazy && entity.getRiding() != null) {
            if (!vehicles.isRiddenDrivenBoat(entity)) {
                seatPassenger(entity.getRiding(), entity);
            } else if (!selfVehicleInTickingChunk) {
                // JavaRiddenBoatTick seats the boat where it ticks it. Elsewhere the seat takes nothing else from it.
                var state = entity.blockEntityState;
                seatPassenger(entity.getRiding(), entity);
                entity.blockEntityState = state == null ? null : state.withPosition(entity.clientPhysicalPosition);
            }
        }
        for (int i = 0; i < entity.passengers.size(); i++) {
            PacketEntity passenger = entity.passengers.get(i);
            if (passenger.getRiding() == entity && (isTicking(passenger) || passengerTicks(passenger, rootOf(entity))))
                tickEntityTree(passenger, tick);
        }
    }

    private void tickLazyRider(PacketEntity rider, Consumer<PacketEntity> tick) {
        if (rootOf(rider) == null) return;
        // Entity#rideTick ticks at the previous seat (or shove), then positionRider gives it the new seat.
        int beforeCount = riderPositionCount(rider);
        for (int i = 0; i < beforeCount; i++) {
            riderPositionCandidate(rider, i, riderTickBox, riderTickPoint);
            rider.putLazyRiderTickPosition(true, i, riderTickBox);
        }
        rider.beginLazyRiderTick(beforeCount);
        boolean needsPhysical = lazyRiderNeedsPhysical(rider);
        if (needsPhysical) {
            rider.setLazyRiderPhysicalPosition(rider.lazyRiderCommittedBox(riderTickBox, true));
            rider.clientPhysicalPositionExact = beforeCount == 1;
        }
        rider.deltaMovement = Vec3.ZERO;
        tick.accept(rider);
        seatLazyRider(rider, needsPhysical);
    }

    private boolean lazyRiderNeedsPhysical(PacketEntity rider) {
        return rider instanceof PacketEntityStrider
                || rider instanceof PacketEntityHook
                || rider instanceof PacketEntityFirework
                || rider instanceof PacketEntityHurtingProjectile
                || rider.clientFrostReadsPosition(player);
    }

    /** Entity#positionRider at the end of {@code rider}'s Entity#rideTick; leaves its first seat in riderTickBox. */
    private boolean seatLazyRider(PacketEntity rider, boolean needsPhysical) {
        PacketEntity vehicle = rider.getRiding();
        if (vehicle == null) return false;
        // Every parent has already been seated. Preserve its existing candidates without multiplying paths.
        int count = vehicle.possibleMovementCollisionBoxCandidateCount();
        for (int i = 0; i < count; i++) {
            vehicle.positionCollisionBoxCandidate(i, riderTickBox);
            BoundingBoxSize.ridingPosition(
                    vehicle,
                    rider,
                    player,
                    riderTickBox,
                    vehicle.passengers.indexOf(rider),
                    vehicle.passengers.size(),
                    riderTickPoint);
            GetBoundingBox.getBoundingBoxFromPosAndSize(
                    riderTickBox,
                    riderTickPoint.minX,
                    riderTickPoint.minY,
                    riderTickPoint.minZ,
                    BoundingBoxSize.getWidth(player, rider),
                    BoundingBoxSize.getHeight(player, rider));
            rider.putLazyRiderTickPosition(false, i, riderTickBox);
        }
        rider.finishLazyRiderTick(riderPushPass, count);
        rider.lazyRiderCommittedBox(riderTickBox, false);
        if (needsPhysical) {
            rider.setLazyRiderPhysicalPosition(riderTickBox);
            rider.clientPhysicalPositionExact = count == 1;
        }
        onLazyRiderMoved(rider, riderTickBox);
        return true;
    }

    /**
     * Entity#positionRider for the riders of the on-foot local player after a client tick that sent no movement.
     * ClientLevel#tickPassenger seats them once Player#tick has ended with Player#updatePlayerPose, and that tick's
     * pose is known only when its prediction commits, after their own ticks ran here.
     */
    public void reseatRidersOfSelf() {
        if (player.isBedrockMovement() || playerEntity.getRiding() != null) return;
        for (int i = 0; i < playerEntity.passengers.size(); i++) reseatLazyTree(playerEntity.passengers.get(i));
    }

    private void reseatLazyTree(PacketEntity rider) {
        // A rider outside the ticking entities ran no rideTick and keeps its place, and so does all it carries.
        if (!rider.lazyRiderTickedThisTick() || !isUntrackedRider(rider)) return;
        if (seatLazyRider(rider, lazyRiderNeedsPhysical(rider))) {
            rider.recordRiderInterpolationPass(riderTickBox, null, null);
        }
        for (int i = 0; i < rider.passengers.size(); i++) {
            PacketEntity passenger = rider.passengers.get(i);
            if (passenger.getRiding() == rider) reseatLazyTree(passenger);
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
        static final int FISHING_HOOKS = 6;
        static final int RAVAGERS = 7;
        static final int ENDER_DRAGONS = 8;

        private int mutations;
        private int viewMutations;
        private final int[] viewCounts = new int[9];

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
            if (boat || entity.isMinecart() || shulker || entity.isHappyGhast()) mask |= 1 << POSE_COLLISION;
            if (entity instanceof PacketEntityEnderDragon) mask |= 1 << ENDER_DRAGONS;
            boolean unknown = boat || shulker || entity instanceof PacketEntityHappyGhast;
            if (unknown) mask |= 1 << UNKNOWN_COLLISION;
            if (unknown || entity instanceof PacketEntityPlayer) mask |= 1 << COLLISION_OR_PLAYER;
            if (entity instanceof PacketEntityHook) mask |= 1 << FISHING_HOOKS;
            if (entity instanceof PacketEntityRavager) mask |= 1 << RAVAGERS;
            return mask;
        }

        int viewCount(int view) {
            return viewCounts[view];
        }

        // Walks Int2ObjectOpenHashMap's backing table in values() order without allocating an iterator.
        void forEachTracked(CompensatedEntities owner, Consumer<PacketEntity> tick, boolean bedrock) {
            final int[] keys = this.key;
            final Object[] values = this.value;
            PacketEntity selfRoot = null;
            PacketEntity serverRoot = null;
            boolean rootsResolved = false;
            if (this.containsNullKey) {
                PacketEntity entity = (PacketEntity) values[this.n];
                if (entity.getRiding() != null) {
                    selfRoot = owner.selfRidingRoot();
                    serverRoot = owner.serverVehicleRoot();
                    rootsResolved = true;
                    if (owner.isUntrackedRider(entity, selfRoot, serverRoot)) {
                        owner.tickUntrackedRider(entity, tick, bedrock);
                    } else {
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
                        selfRoot = owner.selfRidingRoot();
                        serverRoot = owner.serverVehicleRoot();
                        rootsResolved = true;
                    }
                    if (owner.isUntrackedRider(entity, selfRoot, serverRoot)) {
                        owner.tickUntrackedRider(entity, tick, bedrock);
                        continue;
                    }
                }
                tick.accept(entity);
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
