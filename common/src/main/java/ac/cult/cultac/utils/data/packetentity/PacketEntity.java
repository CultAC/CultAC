// This file was designed and is an original check for GrimAC
// Copyright (C) 2021 DefineOutside
//
// This program is free software: you can redistribute it and/or modify
// it under the terms of the GNU General Public License as published by
// the Free Software Foundation, either version 3 of the License, or
// (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU General Public License for more details.
//
// You should have received a copy of the GNU General Public License
// along with this program.  If not, see <http://www.gnu.org/licenses/>.
package ac.cult.cultac.utils.data.packetentity;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.prediction.integration.BedrockPassengerPosition;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVehiclePredictionState;
import ac.cult.cultac.bedrock.prediction.state.BedrockActorAttributes;
import ac.cult.cultac.bedrock.prediction.state.BedrockBoatProperties;
import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPassState;
import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.network.packet.PacketCodecUtil;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.BoatData;
import ac.cult.cultac.utils.data.ClientFrost;
import ac.cult.cultac.utils.data.ClientPistonDeltas;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.data.ReachInterpolationData;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.DoubleUnaryOperator;
import lombok.Getter;
import org.jetbrains.annotations.Nullable;

// You may not copy this check unless your anticheat is licensed under GPL
public class PacketEntity {
    private static final EntityPose[] POSES = EntityPose.values();
    private CultPlayer positionPlayer;
    private ClientTickPositions tickPositions;
    private boolean readingTickPositions;
    // Teleport distance at which a Bedrock client places a remote player instead of lerping it.
    private static final double BEDROCK_SNAP_DISTANCE_SQUARED = 0.25D;

    public long bedrockRuntimeId = -1;
    // Final Bedrock wire attributes, retained even before this actor is locally controlled.
    public BedrockActorAttributes bedrockAttributes =
            BedrockActorAttributes.EMPTY;
    // How far above the feet the actor's Bedrock packet position is: the eye height for a player.
    public float bedrockPositionOffset;
    // The acknowledged SEAT_OFFSET, in the vehicle's packet-position frame. Unsent data keeps the protocol's zero.
    public Vec3 bedrockSeatOffset = Vec3.ZERO;
    // Whether the last move a Bedrock client handled for this actor set onGround.
    private boolean bedrockMoveOnGround;
    // Whether the Bedrock client has the RESTING flag for this actor.
    private boolean bedrockResting;
    // After a Bedrock lerp step the y the next step starts from may differ from the shown box's (see
    // bedrockStoredFeet). That y, in the client's frame on the packet position, while the actor is still shown at
    // bedrockBaseFrom.
    private Vec3 bedrockBaseFrom;
    private float bedrockBaseY;
    // Where the last two Bedrock client ticks found this actor before their lerp steps, the later one first.
    private Vec3 bedrockTickStart;
    private Vec3 bedrockEarlierTickStart;
    // Whether a Bedrock client tick has run for this actor since it spawned, remote or as the predicted vehicle.
    private boolean bedrockClientTicked;
    // The box size and scale Geyser last sent this actor (WIDTH, HEIGHT, SCALE) that the client has applied: a Bedrock
    // client's actor box is width and height times scale, a player's following its pose. NaN until known.
    public float bedrockWidth = Float.NaN;
    public float bedrockHeight = Float.NaN;
    public float bedrockScale = 1.0F;
    // Whether the Bedrock client has the COLLIDABLE flag for this actor: its box is then a shape the moves of the
    // player, and of a mob it rides, collide with.
    public boolean bedrockCollidable;
    public BedrockVehiclePredictionState bedrockPrediction;
    public BedrockBoatProperties bedrockBoat;
    public Vec3 desyncClientPos;

    public final int type;
    private final boolean living;
    // AntiStutter and Interpolation Fix give a living entity LinearInterpolationHandler when it is created.
    private boolean linearInterpolationHandler;
    private final boolean boat;
    private final boolean minecart;
    private final boolean happyGhast;
    private int localInterpolationClientTick = Integer.MIN_VALUE;
    /** Where the root stood when {@link #interpolateBeforeLocalTravel} last stepped it. */
    private @Nullable Vec3 positionBeforeLocalInterpolation;
    private int activeInterpolationClientTick = Integer.MIN_VALUE;
    private int tickedAtClientTick = Integer.MIN_VALUE;
    private long orderAtClientTickStart;

    public PacketEntity riding;
    // The counted client tick whose Entity#rideTick is this rider's first since it mounted from riding nothing.
    private int firstRideTick = Integer.MIN_VALUE;
    // Mutated only through mount and eject, which keep the tracker's passenger count.
    public final List<PacketEntity> passengers = new ArrayList<>(0);
    // The tracker whose entityMap holds this entity; null while untracked.
    private @Nullable CompensatedEntities tracker;
    public boolean isDead = false;
    public String scoreboardName;
    // A TamableAnimal's tame flag and owner; null for every other entity.
    public @Nullable ClientTamableOwner tamable;
    public boolean isBaby = false;
    public boolean hasGravity = true;
    // Entity#fallDistance as the last tick the local player controlled this living entity left it. Unridden, the
    // client runs neither its travel nor its Entity#applyEffectsFromBlocks, so it is still there on the next ride.
    public double keptFallDistance;
    public double gravity = 0.08D;
    public double bounciness = 0.0D;
    public double frictionModifier = 1.0D;
    public double airDragModifier = 1.0D;
    public double movementEfficiency = 0.0D;
    public double waterMovementEfficiency = 0.0D;
    // Null means no client-visible update has overridden the entity type's
    // vanilla step height. CultPlayer#getMaxUpStep retains those type defaults.
    public Double stepHeightAttribute;
    public boolean noAI = false;
    public EntityPose actionPose = EntityPose.STANDING;
    public boolean actionAlive = true;
    // The EquipmentSlot.SADDLE item, which a mount's inventory menu shows in its saddle slot.
    public SimItemStack saddleItem = SimItemStack.EMPTY;
    // A living entity's EquipmentSlot.FEET item, which PowderSnowBlock#canEntityWalkOnPowderSnow reads.
    public SimItemStack feetItem = SimItemStack.EMPTY;
    public byte actionSharedFlags;
    public boolean actionArrowInGround;
    public float scale = 1.0f;
    // A display's teleport_duration, which Display#onSyncedDataUpdated makes its handler's step count.
    private int displayTeleportDuration;
    // The poses actionPose replaced, as bits by ordinal, and the least scale scale replaced, while the client may not
    // have handled the replacements.
    private int replacedPoses;
    private float replacedScale = Float.NaN;
    // The scale attribute a Java client holds dirty, and the transaction whose answer proves it received it.
    private float dirtyScale = Float.NaN;
    private float dirtyLeastScale = Float.NaN;
    private int dirtyScaleProvenAt = Integer.MIN_VALUE;
    // The scale and dimensions the dirty scale last replaced, and the client tick it did.
    private float scaleBeforeRefresh;
    private float widthBeforeRefresh;
    private float heightBeforeRefresh;
    private int scaleRefreshedAt = Integer.MIN_VALUE;
    // The transaction whose answer proves the client applied every replacement.
    private int sizeProvenAt = Integer.MIN_VALUE;
    // The transaction whose answer proves the client applied the last entity data.
    private int dataProvenAt = Integer.MIN_VALUE;
    public boolean onGround = false;
    public Vec3 deltaMovement = Vec3.ZERO;
    // The part of the deltaMovement of a root the player left that only its flagged reports explain.
    public Vec3 reportedDeltaMovement = Vec3.ZERO;
    public Vec3 clientPhysicalPosition;
    public boolean clientPhysicalPositionExact = true;
    public float clientPhysicalYaw = 0.0F;
    // Whether clientPhysicalYaw is the yaw LinearInterpolationHandler#interpolate gave the client's entity.
    public boolean clientPhysicalYawCurrent = true;
    public float clientPhysicalPitch = 0.0F;

    // Entity fields retained between the block-entity moves of a remote root.
    public JavaPassState blockEntityState;
    private SimpleCollisionBox blockEntityPhysicalBox;
    // Where the last block-entity pass left this untracked rider; allocated only once a pass reaches its vehicle.
    private List<SimpleCollisionBox> riderPushBoxes;
    private int riderPushPass;
    // Entity#pistonDeltas of an untracked rider after the last block-entity pass that reached it, one per push box.
    public List<ClientPistonDeltas> riderPistonDeltas;
    private ClientRiderInterpolation riderInterpolation;

    /** A root's state between two client ticks; see {@link ClientRootPaths}. */
    record RootState(
            ClientPhysicsSnapshot physics,
            int interpolatedTick,
            int localInterpolationTick,
            @Nullable Vec3 beforeLocalInterpolation,
            boolean positionInexact,
            double fallDistance,
            boolean seatedOffCodecBase,
            @Nullable PacketEntityRideable.BaseTick baseTick) {}

    @Nullable
    PacketEntityRideable.BaseTick captureBaseTick() {
        return null;
    }

    void restoreBaseTick(PacketEntityRideable.BaseTick state) {}

    RootState captureRootState() {
        return new RootState(
                capturePhysics(true),
                activeInterpolationClientTick,
                localInterpolationClientTick,
                positionBeforeLocalInterpolation,
                trackedPositionInexact,
                keptFallDistance,
                seatedOffCodecBase,
                captureBaseTick());
    }

    void restoreRootState(RootState state) {
        restorePhysics(state.physics());
        activeInterpolationClientTick = state.interpolatedTick();
        localInterpolationClientTick = state.localInterpolationTick();
        positionBeforeLocalInterpolation = state.beforeLocalInterpolation();
        trackedPositionInexact = state.positionInexact();
        keptFallDistance = state.fallDistance();
        seatedOffCodecBase = state.seatedOffCodecBase();
        if (state.baseTick() != null) restoreBaseTick(state.baseTick());
    }

    /** While set, a replayed position is not the entity's; clearing it announces the position it is left at. */
    void replayRootState(boolean replaying) {
        replayingRootState = replaying;
        if (!replaying) clientPositionChanged();
    }

    private void clientPositionChanged() {
        if (replayingRootState) return;
        if (riderPosition != null && riding != null && (riderInterpolation == null || !riderInterpolation.running())) {
            riderPosition.positioned = false;
            if (riderPushBoxes != null) riderPushBoxes.clear();
        }
        if (tracker != null
                && !readingTickPositions
                && (riderInterpolation == null || !riderInterpolation.running()))
            tracker.onClientEntityPositionChanged(this);
    }

    ClientPhysicsSnapshot capturePhysics(boolean copy) {
        return new ClientPhysicsSnapshot(
                oldPacketLocation == null ? null : copy ? oldPacketLocation.copy() : oldPacketLocation,
                copy ? newPacketLocation.copy() : newPacketLocation,
                blockEntityState,
                blockEntityPhysicalBox == null ? null : copy ? blockEntityPhysicalBox.copy() : blockEntityPhysicalBox,
                passengerPhysicalBox == null ? null : copy ? passengerPhysicalBox.copy() : passengerPhysicalBox,
                clientPhysicalPosition,
                desyncClientPos,
                deltaMovement,
                clientPhysicalPositionExact,
                onGround,
                clientPhysicalYaw,
                clientPhysicalPitch,
                clientPhysicalYawCurrent);
    }

    void restorePhysics(ClientPhysicsSnapshot state) {
        oldPacketLocation = state.oldLocation();
        newPacketLocation = state.location();
        blockEntityState = state.pass();
        blockEntityPhysicalBox = state.physicalBox();
        passengerPhysicalBox = state.seatBox();
        clientPhysicalPosition = state.physicalPosition();
        desyncClientPos = state.codecPosition();
        deltaMovement = state.velocity();
        clientPhysicalPositionExact = state.exact();
        onGround = state.ground();
        clientPhysicalYaw = state.yaw();
        clientPhysicalPitch = state.pitch();
        clientPhysicalYawCurrent = state.yawCurrent();
    }

    /** Adopts a detached replay as tracked state, keeping the tracked seat ordinary position readers inherit. */
    void resumeTrackedPhysics(ClientPhysicsSnapshot state) {
        SimpleCollisionBox seat = passengerPhysicalBox;
        restorePhysics(state);
        passengerPhysicalBox = seat;
    }

    public void setPacketDeltaMovement(Vec3 movement) {
        if (runPhysicsPaths(() -> setPacketDeltaMovement(movement))) return;
        deltaMovement = movement;
        reportedDeltaMovement = Vec3.ZERO;
    }

    /** ClientPacketListener#handleAddEntityMotion: the delta movement gains the impulse. */
    public void addPacketDeltaMovement(Vec3 impulse) {
        if (runPhysicsPaths(() -> addPacketDeltaMovement(impulse))) return;
        deltaMovement = deltaMovement.add(impulse);
    }

    public void setPacketOnGround(boolean ground) {
        if (runPhysicsPaths(() -> setPacketOnGround(ground))) return;
        onGround = ground;
    }

    public ReachInterpolationData oldPacketLocation;
    // Reach bounds only: where the entity is without an unbundled move its next ping has not proven handled yet.
    private @Nullable ReachInterpolationData unbundledReachLocation;
    public ReachInterpolationData newPacketLocation;
    // Set by an unproven receipt, fold, teleport, far sync, seat placement or uncertain vehicle; holds for life.
    private boolean trackedPositionInexact;
    private boolean replayingRootState;
    private long clientTickOrder = Long.MAX_VALUE;
    // ClientEntityTickOrder's record of this entity while it holds one.
    public @Nullable Object clientTickMember;
    // The last isInClientTickingChunk answer, with the chunk, world and world version it holds for.
    private int tickingChunkX, tickingChunkZ;
    private @Nullable CompensatedWorld tickingChunkWorld;
    private long tickingChunkVersion = -1;
    private boolean inTickingChunk;
    // Reused: valid only until the client tick that computed it applies it.
    private SimpleCollisionBox exactAfterClientTickBox;
    // The lerped position exactAfterClientTickBox is built from, when the interpolation steps from the physical one.
    private Vec3 exactAfterClientTickPosition;
    // Holds the current interpolation location only while carrying the target reads its position.
    private SimpleCollisionBox carryLocationBox;
    private SimpleCollisionBox oldLocationBox;
    private @Nullable ReachInterpolationData settledInterpolation;
    // True only while settledInterpolation is settled; that state names this entity its settled owner.
    private boolean settledFlag;
    private @Nullable Vec3 settledPhysicalPosition;
    private @Nullable ReachInterpolationData spareInterpolation;
    private @Nullable ReachInterpolationData spareFinishedInterpolation;
    private @Nullable SimpleCollisionBox interpolationStart;
    // Interpolation bounds of the snapshots holding the New/Old stamps (0 for none); either snapshot invalidates
    // them on change or owner change.
    private boolean movementBoundsValid;
    private long movementBoundsNewStamp;
    private long movementBoundsOldStamp;
    private long movementBoundsStamps;
    private double movementBoundsMinX, movementBoundsMinY, movementBoundsMinZ;
    private double movementBoundsMaxX, movementBoundsMaxY, movementBoundsMaxZ;
    private boolean movementBoundsFullBlock;
    // Valid while the position, the world and its chunk epoch are the ones it was computed for.
    private @Nullable Vec3 loadedChunkPosition;
    private @Nullable CompensatedWorld loadedChunkWorld;
    private long loadedChunkEpoch;
    private boolean loadedChunk;

    public HashMap<MovementEffect, Integer> potionsMap = null;
    /** Whether this boat ticked without the player's control since it was last driven. */
    private boolean boatTickedUndriven;
    /** Where the last such tick took the boat's status, or null where that is not known. */
    private @Nullable Vec3 boatStatusPosition;
    /** The status of that tick; null for a boat too far for the player to reach. */
    private @Nullable BoatEntityStatus undrivenBoatStatus;
    /** CompensatedWorld#changes in that tick. */
    private long boatStatusWorldChanges;
    private static final double BOAT_REACH = 16.0;
    private BoatEntityStatus boatTickStatus;
    private int boatTickStatusAt = Integer.MIN_VALUE;
    // AbstractBoat#deltaRotation of this boat as the player's control moved to another boat.
    public float boatDeltaRotation;
    // AbstractBoat's inputLeft/Right/Up/Down: only LocalPlayer#rideTick writes them, and nothing clears them on a
    // dismount, so a boat keeps the keys of the last tick the client steered it, or none from its spawn.
    public KnownInput boatInput = KnownInput.DEFAULT;

    @Getter
    private final int entityId;

    public PacketEntity(int type, int entityId) {
        this.entityId = entityId;
        this.type = type;
        this.living = EntityTypeUtil.isLiving(type);
        this.boat = EntityTypeUtil.isBoat(type);
        this.minecart = EntityTypeUtil.isMinecart(type);
        this.happyGhast = EntityTypeUtil.isHappyGhast(type);
    }

    public PacketEntity(CultPlayer cultPlayer, int entityId, int type, double x, double y, double z) {
        this(type, entityId);
        this.positionPlayer = cultPlayer;
        Vec3 spawnPosition = new Vec3(x, y, z);
        this.desyncClientPos = spawnPosition;
        this.clientPhysicalPosition = spawnPosition;
        this.linearInterpolationHandler = living
                && type != EntityTypeIds.SHULKER
                && !cultPlayer.isBedrockMovement()
                && cultPlayer.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)
                && cultPlayer.interpolationOptIn.linearForNewEntities();
        SimpleCollisionBox spawnBox = GetBoundingBox.getPacketEntityBoundingBox(cultPlayer, x, y, z, this);
        this.newPacketLocation = ReachInterpolationData.takingStart(
                cultPlayer,
                spawnBox,
                x,
                y,
                z,
                clientPhysicalYaw,
                clientPhysicalPitch,
                clientPhysicalYaw,
                clientPhysicalPitch,
                this);
        if (!cultPlayer.isBedrockMovement()
                && cultPlayer.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2))
            this.newPacketLocation.finishInitialPlacement();
    }

    public int getType() {
        return type;
    }

    public boolean isLivingEntity() {
        return living;
    }

    /** Whether this living entity interpolates with LinearInterpolationHandler instead of the stepped handler. */
    public boolean usesLinearInterpolationHandler() {
        return linearInterpolationHandler;
    }

    /**
     * Gives this living entity LinearInterpolationHandler: its physical transform is kept, and the end of its queued
     * stepped path, if any, becomes a fresh linear target.
     */
    public void useLinearInterpolationHandler(CultPlayer player) {
        if (linearInterpolationHandler
                || !living
                || type == EntityTypeIds.SHULKER
                || player.isBedrockMovement()
                || player.getClientVersion().isOlderThan(ClientVersion.V_26_3)) return;
        linearInterpolationHandler = true;
        if (runPhysicsPaths(() -> restartLinearInterpolation(player))) return;
        restartLinearInterpolation(player);
    }

    /**
     * This living entity as LinearInterpolationHandler would move it from now on: at its physical transform, with the
     * end of its queued stepped path, if any, as a fresh linear target.
     */
    PacketEntity startLinearTwin(CultPlayer player) {
        Vec3 at = clientPhysicalPosition;
        PacketEntity twin = new PacketEntity(player, entityId, type, at.x, at.y, at.z);
        twin.desyncClientPos = desyncClientPos;
        twin.actionPose = actionPose;
        twin.replacedPoses = replacedPoses;
        twin.sizeProvenAt = sizeProvenAt;
        twin.scale = scale;
        twin.replacedScale = replacedScale;
        twin.dirtyScale = dirtyScale;
        twin.dirtyLeastScale = dirtyLeastScale;
        twin.dirtyScaleProvenAt = dirtyScaleProvenAt;
        twin.clientPhysicalPositionExact = clientPhysicalPositionExact;
        twin.clientPhysicalYaw = clientPhysicalYaw;
        twin.clientPhysicalPitch = clientPhysicalPitch;
        twin.trackedPositionInexact = hasInexactPosition();
        twin.newPacketLocation = newPacketLocation;
        twin.linearInterpolationHandler = true;
        twin.restartLinearInterpolation(player);
        return twin;
    }

    private void restartLinearInterpolation(CultPlayer player) {
        ReachInterpolationData stepped = newPacketLocation;
        ReachInterpolationData.Transform target = stepped != null
                        && stepped.usesSteppedInterpolation()
                        && stepped.hasActiveInterpolationTarget()
                ? stepped.steppedTarget()
                : null;
        Vec3 at = clientPhysicalPosition;
        oldPacketLocation = null;
        newPacketLocation = ReachInterpolationData.takingStart(
                player,
                GetBoundingBox.getPacketEntityBoundingBox(player, at.x, at.y, at.z, this),
                at.x,
                at.y,
                at.z,
                clientPhysicalYaw,
                clientPhysicalPitch,
                clientPhysicalYaw,
                clientPhysicalPitch,
                this);
        newPacketLocation.finishInitialPlacement();
        if (target != null) {
            newPacketLocation = nextInterpolation(
                    player,
                    interpolationStartingLocation(player, interpolationStart()),
                    target.position().x,
                    target.position().y,
                    target.position().z,
                    clientPhysicalYaw,
                    clientPhysicalPitch,
                    target.yaw(),
                    target.pitch());
        }
        keepPositionCertainty();
    }

    /** The movement_speed this vehicle's LivingEntity#getRiddenSpeed reads; null if its ridden travel reads none. */
    @Nullable
    public ClientMovementSpeed riddenMovementSpeed() {
        return null;
    }

    /** Copies {@link #riddenMovementSpeed()}'s value into the field this vehicle's ridden travel reads. */
    public void refreshRiddenMovementSpeed() {}

    /**
     * LivingEntity#aiStep's removeFrost and tryAddFrost after this entity's client tick interpolated it, on the
     * clients that run them ({@link ClientFrost}). A vehicle the local player drives replaces its frost after its
     * ridden travel instead.
     */
    public void tickClientFrost(CultPlayer player) {
        ClientMovementSpeed speed = riddenMovementSpeed();
        if (speed == null || !ClientFrost.replacedAfterTravel(player)) return;
        // tryAddFrost reads the block below only for a frozen entity.
        MainSupportingBlockData support = speed.frozen() ? clientSupport(player) : null;
        if (speed.replaceClientFrost(player, clientPhysicalPosition, support)) refreshRiddenMovementSpeed();
    }

    /** Whether {@link #tickClientFrost} reads this entity's position. */
    public boolean clientFrostReadsPosition(CultPlayer player) {
        ClientMovementSpeed speed = riddenMovementSpeed();
        return speed != null && speed.frozen() && ClientFrost.replacedAfterTravel(player);
    }

    /**
     * Entity#mainSupportingBlockPos as this remote entity's client holds it: the last block-entity pass's, else the
     * last ridden travel's while the local player drove it, else none.
     */
    public MainSupportingBlockData clientSupport(CultPlayer player) {
        if (blockEntityState != null) return blockEntityState.support();
        var last = player.checkManager.getSimulationProcessor().getLastPrediction();
        if (last != null && last.getSimulationContext().getVehicle() == this)
            return last.getSimulationContext().getWorldData().getMainSupportingBlockPos();
        return new MainSupportingBlockData(null, false);
    }

    public boolean isMinecart() {
        return minecart;
    }

    public boolean isHorse() {
        return EntityTypeUtil.isHorseFamily(type);
    }

    public boolean isAgeable() {
        return EntityTypeUtil.isAgeable(type);
    }

    public boolean isBoat() {
        return boat;
    }

    public boolean isHappyGhast() {
        return happyGhast;
    }

    /** Whether the client's box for this actor is sized by the data Geyser sent it. */
    public boolean hasBedrockSize() {
        return !Float.isNaN(bedrockWidth) && !Float.isNaN(bedrockHeight);
    }

    /** Size data a Bedrock client has applied; each null keeps the value before it. */
    public void setBedrockSize(@Nullable Float width, @Nullable Float height, @Nullable Float scale) {
        if (width != null) bedrockWidth = width;
        if (height != null) bedrockHeight = height;
        if (scale != null) bedrockScale = scale;
    }

    /**
     * The one box a Bedrock client holds for this actor until its next lerp step, written into {@code out}: at the
     * position its last step, or the move that placed it, left it. A remote passenger takes its compensated seat.
     */
    public SimpleCollisionBox bedrockShownBox(CultPlayer player, SimpleCollisionBox out) {
        if (player.compensatedEntities.isUntrackedRider(this))
            return BedrockPassengerPosition.box(player, this, out);
        return GetBoundingBox.getPacketEntityBoundingBox(
                out, player, clientPhysicalPosition.x, clientPhysicalPosition.y, clientPhysicalPosition.z, this);
    }

    /** A Bedrock client tick begins for this actor, before its lerp step. */
    public void beginBedrockClientTick() {
        bedrockEarlierTickStart = bedrockTickStart;
        bedrockTickStart = clientPhysicalPosition;
        bedrockClientTicked = true;
    }

    /** Whether a Bedrock client tick has run for this actor since it spawned. */
    public boolean hasBedrockClientTick() {
        return bedrockClientTicked;
    }

    /** A Bedrock client tick runs for this actor as the vehicle the client predicts. */
    public void beginBedrockPredictedTick() {
        bedrockClientTicked = true;
    }

    /**
     * Where this actor stood when the Bedrock client tick {@code ticks} back began: 1 is the last tick it took, 0
     * where it stands now. Two ticks are kept; an older tick, or one before its first, reads the oldest kept.
     */
    public Vec3 bedrockTickStart(int ticks) {
        Vec3 start = ticks <= 0
                ? clientPhysicalPosition
                : ticks == 1 || bedrockEarlierTickStart == null ? bedrockTickStart : bedrockEarlierTickStart;
        return start == null ? clientPhysicalPosition : start;
    }

    /** The type test a push or collision with the player applies before any position or riding test. */
    public boolean mayPushOrCollide() {
        // Living entities push the player and boats and minecarts collide with it. The one exemption to a living
        // entity is an armor stand (matters due to plugins sending them).
        return (living || boat || minecart) && type != EntityTypeIds.ARMOR_STAND;
    }

    public boolean isAnimal() {
        return EntityTypeUtil.isAnimal(type);
    }

    public boolean isSize() {
        return type == EntityTypeIds.PHANTOM || EntityTypeUtil.isCubeMob(type);
    }

    public boolean isStrider() {
        return type == EntityTypeIds.STRIDER;
    }

    public void onBundleFirstTransaction(
            boolean relative, boolean hasPos, double relX, double relY, double relZ, CultPlayer player) {
        onBundleFirstTransaction(relative, hasPos, relX, relY, relZ, null, null, player);
    }

    public void onBundleFirstTransaction(
            boolean relative,
            boolean hasPos,
            double relX,
            double relY,
            double relZ,
            @Nullable Float yaw,
            @Nullable Float pitch,
            CultPlayer player) {
        // MCP-Reborn ClientPacketListener#handleBundlePacket handles bundled
        // sub-packets in order, so the trailing ping's pong proves the handler
        // applied this movement before the client's next tick; the caller drops
        // the old packet box with onSecondTransaction at that same pong.
        startInterpolation(
                relative,
                hasPos,
                relX,
                relY,
                relZ,
                yaw != null,
                yaw != null ? yaw : 0.0F,
                pitch != null,
                pitch != null ? pitch : 0.0F,
                player);
    }

    /** The yaw and pitch apply only when {@code hasRotation}. */
    public void onBundleFirstTransaction(
            boolean relative,
            boolean hasPos,
            double relX,
            double relY,
            double relZ,
            boolean hasRotation,
            float yaw,
            float pitch,
            CultPlayer player) {
        startInterpolation(relative, hasPos, relX, relY, relZ, hasRotation, yaw, hasRotation, pitch, player);
    }

    /** The interpolation toward a handled move; the caller drops the old one once the move is certain. */
    private void startInterpolation(
            boolean relative,
            boolean hasPos,
            double relX,
            double relY,
            double relZ,
            boolean hasYaw,
            float yaw,
            boolean hasPitch,
            float pitch,
            CultPlayer player) {
        prepareRiderInterpolation(player);
        if (runPhysicsPaths(
                () -> startInterpolation(relative, hasPos, relX, relY, relZ, hasYaw, yaw, hasPitch, pitch, player)))
            return;
        applyEntityPositionUpdate(relative, hasPos, relX, relY, relZ);
        if (desyncClientPos == null) {
            return;
        }

        if (ignoresLerp(player)) return;
        float targetYaw = interpolationTargetYaw(hasYaw, yaw);
        float targetPitch = interpolationTargetPitch(hasPitch, pitch);
        Vec3 target = hasPos ? desyncClientPos : rotationOnlyTarget(player);
        // LivingEntity#lerpTo through 1.21.4 restarts its steps even for an identical target. The handler
        // introduced in 1.21.5 skips an identical active target (AbstractInterpolationHandler#interpolateTo).
        if ((player.isBedrockMovement() || player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5))
                && matchesActiveInterpolationTarget(target.x, target.y, target.z, targetYaw, targetPitch)) {
            return;
        }

        boolean placed = placedAtPacketPosition(player);
        if (placed && this instanceof PacketEntityHook) {
            oldPacketLocation = null;
            setPositionRaw(packetPositionBox(player), targetYaw, targetPitch);
            return;
        }
        SimpleCollisionBox startingLocation = placed
                ? GetBoundingBox.getPacketEntityBoundingBox(
                        interpolationStart(), player, desyncClientPos.x, desyncClientPos.y, desyncClientPos.z, this)
                : interpolationStartingLocation(player, interpolationStart());
        replaceInterpolation(
                nextInterpolation(
                        player,
                        startingLocation,
                        target.x,
                        target.y,
                        target.z,
                        placed ? targetYaw : clientPhysicalYaw,
                        placed ? targetPitch : clientPhysicalPitch,
                        targetYaw,
                        targetPitch));
    }

    /**
     * The client handled a Bedrock move to {@code feet}: a lerp over three ticks from where the actor is shown,
     * restarting the count even toward the same target. A forced local move places the actor, and so does a remote
     * player's teleport at least half a block from where it is shown, or a move into a chunk the client has not
     * loaded. A move is handled whole at the one acknowledgement that proves it, so the actor holds a single position
     * before and after it.
     */
    public void handleBedrockMove(
            CultPlayer player,
            Vec3 feet,
            float yaw,
            float pitch,
            boolean forcedLocal,
            boolean teleport,
            boolean onGround) {
        desyncClientPos = feet;
        bedrockMoveOnGround = onGround;
        SimpleCollisionBox start = interpolationStartingLocation(player, interpolationStart());
        Vec3 from = clientPhysicalPosition;
        if (bedrockBaseFrom != null && clientPhysicalPosition == bedrockBaseFrom) {
            // The lerp starts from its start position, which a raised step left above the box still shown.
            double rise = (bedrockBaseY - bedrockPositionOffset) - clientPhysicalPosition.y;
            start = start.copy();
            start.minY += rise;
            start.maxY += rise;
            from = from.add(0.0D, rise, 0.0D);
        }
        // A remote player moved into a chunk the client has not loaded is placed there, whatever the move's mode.
        boolean unloadedTarget = isAvatar()
                && !player.compensatedWorld.isChunkLoaded(CultMath.floor(feet.x) >> 4, CultMath.floor(feet.z) >> 4);
        boolean placed = forcedLocal
                || unloadedTarget
                || teleport && isAvatar() && from.distanceToSqr(feet) >= BEDROCK_SNAP_DISTANCE_SQUARED;
        if (placed) {
            // The move places the actor: it is at the target from the tick the client handles the move, and a later
            // move lerps from there. Geyser follows a remote player's teleport with the same position as a normal move.
            ReachInterpolationData snapped = new ReachInterpolationData(packetPositionBox(player));
            snapped.setCurrentAndTargetRotation(yaw, pitch);
            replaceInterpolation(snapped);
            onSecondTransaction();
            clientPhysicalPosition = feet;
            clientPhysicalPositionExact = true;
            setClientPhysicalRotation(yaw, pitch);
            return;
        }
        DoubleUnaryOperator storedFeet = newPacketLocation == null ? null : newPacketLocation.bedrockStoredFeet();
        replaceInterpolation(nextInterpolation(
                player, start, feet.x, feet.y, feet.z, clientPhysicalYaw, clientPhysicalPitch, yaw, pitch));
        onSecondTransaction();
        // The new lerp starts from the position the last step left for it.
        newPacketLocation.dueBedrockStoredFeet(storedFeet);
    }

    /**
     * Makes {@code next} the interpolation toward the packet position. The one it replaces stays possible until
     * {@link #onSecondTransaction}.
     */
    private void replaceInterpolation(ReachInterpolationData next) {
        ReachInterpolationData dropped = oldPacketLocation;
        this.oldPacketLocation = newPacketLocation;
        this.newPacketLocation = next;
        recycleInterpolation(dropped);
        trackedPositionInexact = true;
        keepPositionCertainty();
    }

    /** Carries an inexact tracked position into the current snapshots, and a fold out of them. */
    private void keepPositionCertainty() {
        if (newPacketLocation == null) return;
        if (!newPacketLocation.hasExactPosition()) trackedPositionInexact = true;
        if (!trackedPositionInexact) return;
        newPacketLocation.markPositionInexact();
        if (oldPacketLocation != null) oldPacketLocation.markPositionInexact();
    }

    /** Keeps the packet-position margin for the rest of this entity's lifetime. */
    public void markPositionInexact() {
        trackedPositionInexact = true;
        keepPositionCertainty();
    }

    /** Takes on the uncertainty of a position derived from {@code vehicle}, whose flag covers its own ancestry. */
    public void inheritPositionCertainty(@Nullable PacketEntity vehicle) {
        if (vehicle != null && vehicle.hasInexactPosition()) markPositionInexact();
    }

    private boolean hasInexactPosition() {
        return trackedPositionInexact || (newPacketLocation != null && !newPacketLocation.hasExactPosition());
    }

    /** Packet processing appends to the client's queue; its codec base remains separate. */
    public void onPositionPath(
            EntityPositionPath path,
            boolean hasPosition,
            @Nullable Float yaw,
            @Nullable Float pitch,
            CultPlayer player) {
        onPositionPath(
                path,
                hasPosition,
                yaw != null,
                yaw != null ? yaw : 0.0F,
                pitch != null,
                pitch != null ? pitch : 0.0F,
                player);
    }

    /** The yaw and pitch apply only when {@code hasRotation}. */
    public void onPositionPath(
            EntityPositionPath path,
            boolean hasPosition,
            boolean hasRotation,
            float yaw,
            float pitch,
            CultPlayer player) {
        onPositionPath(path, hasPosition, hasRotation, yaw, hasRotation, pitch, player);
    }

    private void onPositionPath(
            EntityPositionPath path,
            boolean hasPosition,
            boolean hasYaw,
            float yaw,
            boolean hasPitch,
            float pitch,
            CultPlayer player) {
        prepareRiderInterpolation(player);
        if (runPhysicsPaths(() -> onPositionPath(path, hasPosition, hasYaw, yaw, hasPitch, pitch, player))) return;
        if (hasPosition) {
            desyncClientPos = path.endPosition();
            seatedOffCodecBase = false;
        }
        if (ignoresLerp(player)) return;
        if (skipsInterpolation(player)) {
            setPositionRaw(
                    GetBoundingBox.getPacketEntityBoundingBox(
                            player, desyncClientPos.x, desyncClientPos.y, desyncClientPos.z, this),
                    interpolationTargetYaw(hasYaw, yaw),
                    interpolationTargetPitch(hasPitch, pitch));
            return;
        }
        if (living
                && !linearInterpolationHandler
                && (newPacketLocation == null || !newPacketLocation.usesSteppedInterpolation())) {
            SimpleCollisionBox start = interpolationStartingLocation(player);
            Vec3 current = positionFromCollisionBox(start);
            newPacketLocation = ReachInterpolationData.takingStart(
                    player,
                    start,
                    current.x,
                    current.y,
                    current.z,
                    clientPhysicalYaw,
                    clientPhysicalPitch,
                    clientPhysicalYaw,
                    clientPhysicalPitch,
                    this);
            // The middle of the start's box can round to a place beside it, which is no step the client queues.
            newPacketLocation.finishInitialPlacement();
        }
        if (newPacketLocation != null && newPacketLocation.usesSteppedInterpolation()) {
            float targetYaw = interpolationTargetYaw(hasYaw, yaw);
            float targetPitch = interpolationTargetPitch(hasPitch, pitch);
            EntityPositionPath actualPath = hasPosition
                    ? path
                    : EntityPositionPath.linear(
                            newPacketLocation.hasActiveInterpolationTarget()
                                    ? newPacketLocation.targetPosition()
                                    : clientPhysicalPosition);
            oldPacketLocation = null;
            // Starting/appending an interpolation records the entity's physical transform,
            // including its current passenger attachment, as the next delta reference.
            newPacketLocation.setPhysicalBeforePathAppend(
                    actualPath, targetYaw, targetPitch, clientPhysicalPosition, clientPhysicalYaw, clientPhysicalPitch);
            newPacketLocation.appendPath(actualPath, targetYaw, targetPitch);
            keepPositionCertainty();
            return;
        }
        onBundleTransaction(
                false,
                hasPosition,
                path.endPosition().x,
                path.endPosition().y,
                path.endPosition().z,
                hasYaw,
                yaw,
                hasPitch,
                pitch,
                player);
    }

    /**
     * Where a packet without a position interpolates this entity: ClientPacketListener#handleMoveEntity's own target,
     * LivingEntity#lerpTargetX through 1.21.4 and InterpolationHandler#position from 1.21.9 (the running target, else
     * the entity's position), and Entity#position from 1.21.5 through 1.21.8. From 1.21.9 through 26.2 every entity
     * takes it: a far sync's Entity#snapTo moves the codec base without ending the interpolation, which can then
     * finish elsewhere. Other clients take it for a rider, whose codec base never follows the seat
     * Entity#positionRider gives it, until a packet moves it off its vehicle, and the codec base for an ordinary
     * entity, which the running target or a completed interpolation leaves on it.
     */
    private Vec3 rotationOnlyTarget(CultPlayer player) {
        if (player.isBedrockMovement()) return desyncClientPos;
        ClientVersion version = player.getClientVersion();
        boolean everyEntity = version.isNewerThanOrEquals(ClientVersion.V_1_21_9)
                && version.isOlderThan(ClientVersion.V_26_3);
        if (!everyEntity && !seatedOffCodecBase && (riderInterpolation == null || !riderInterpolation.running()))
            return desyncClientPos;
        boolean keepsRunningTarget =
                version.isOlderThan(ClientVersion.V_1_21_5) || version.isNewerThanOrEquals(ClientVersion.V_1_21_9);
        if (!keepsRunningTarget || newPacketLocation == null || !newPacketLocation.hasActiveInterpolationTarget()) {
            return clientPhysicalPosition;
        }
        ReachInterpolationData target = newPacketLocation;
        return target.targetCenterX() == desyncClientPos.x && target.targetMinY() == desyncClientPos.y
                        && target.targetCenterZ() == desyncClientPos.z
                ? desyncClientPos
                : target.targetPosition();
    }

    // Entity#positionRider or the local player's travel moved this entity since the last packet position, which holds the
    // codec base.
    private boolean seatedOffCodecBase;

    private void applyEntityPositionUpdate(boolean relative, boolean hasPos, double relX, double relY, double relZ) {
        if (!hasPos) {
            return;
        }
        seatedOffCodecBase = false;
        desyncClientPos = relative
                ? PacketCodecUtil.decodeRelativeEntityPosition(desyncClientPos, relX, relY, relZ)
                : new Vec3(relX, relY, relZ);
    }

    public void onBundleTransaction(
            boolean relative, boolean hasPos, double relX, double relY, double relZ, CultPlayer player) {
        onBundleTransaction(relative, hasPos, relX, relY, relZ, null, null, player);
    }

    public void onBundleTransaction(
            boolean relative,
            boolean hasPos,
            double relX,
            double relY,
            double relZ,
            @Nullable Float yaw,
            @Nullable Float pitch,
            CultPlayer player) {
        onBundleTransaction(
                relative,
                hasPos,
                relX,
                relY,
                relZ,
                yaw != null,
                yaw != null ? yaw : 0.0F,
                pitch != null,
                pitch != null ? pitch : 0.0F,
                player);
    }

    /** The yaw and pitch apply only when {@code hasRotation}. */
    public void onBundleTransaction(
            boolean relative,
            boolean hasPos,
            double relX,
            double relY,
            double relZ,
            boolean hasRotation,
            float yaw,
            float pitch,
            CultPlayer player) {
        onBundleTransaction(relative, hasPos, relX, relY, relZ, hasRotation, yaw, hasRotation, pitch, player);
    }

    private void onBundleTransaction(
            boolean relative,
            boolean hasPos,
            double relX,
            double relY,
            double relZ,
            boolean hasYaw,
            float yaw,
            boolean hasPitch,
            float pitch,
            CultPlayer player) {
        prepareRiderInterpolation(player);
        if (runPhysicsPaths(
                () -> onBundleTransaction(relative, hasPos, relX, relY, relZ, hasYaw, yaw, hasPitch, pitch, player)))
            return;
        if (hasPos) {
            seatedOffCodecBase = false;
            if (relative) {
                desyncClientPos = PacketCodecUtil.decodeRelativeEntityPosition(desyncClientPos, relX, relY, relZ);
            } else {
                desyncClientPos = new Vec3(relX, relY, relZ);
            }
        }

        if (desyncClientPos == null) {
            return;
        }

        if (ignoresLerp(player)) return;
        float targetYaw = interpolationTargetYaw(hasYaw, yaw);
        float targetPitch = interpolationTargetPitch(hasPitch, pitch);
        if (placedAtPacketPosition(player)) {
            // The client has handled the packet: setPos moves the physical position with the packet position, even
            // where local physics has carried it off an unchanged target. Delta movement is kept.
            this.oldPacketLocation = null;
            setPositionRaw(packetPositionBox(player), targetYaw, targetPitch);
            return;
        }
        Vec3 target = hasPos ? desyncClientPos : rotationOnlyTarget(player);
        // LivingEntity#lerpTo through 1.21.4 restarts its steps even for an identical target. The handler
        // introduced in 1.21.5 skips an identical active target (AbstractInterpolationHandler#interpolateTo).
        if ((player.isBedrockMovement() || player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5))
                && matchesActiveInterpolationTarget(target.x, target.y, target.z, targetYaw, targetPitch)) {
            return;
        }
        ReachInterpolationData replaced = newPacketLocation;
        this.oldPacketLocation = null;
        this.newPacketLocation = nextInterpolation(
                player,
                interpolationStartingLocation(player, interpolationStart()),
                target.x,
                target.y,
                target.z,
                clientPhysicalYaw,
                clientPhysicalPitch,
                targetYaw,
                targetPitch);
        recycleInterpolation(replaced);
        keepPositionCertainty();
    }

    private float interpolationTargetYaw(@Nullable Float yaw) {
        return interpolationTargetYaw(yaw != null, yaw != null ? yaw : 0.0F);
    }

    private float interpolationTargetYaw(boolean hasYaw, float yaw) {
        if (hasYaw) {
            return yaw;
        }
        return newPacketLocation != null && newPacketLocation.hasActiveInterpolationTarget()
                ? newPacketLocation.getTargetYaw()
                : clientPhysicalYaw;
    }

    private float interpolationTargetPitch(@Nullable Float pitch) {
        return interpolationTargetPitch(pitch != null, pitch != null ? pitch : 0.0F);
    }

    private float interpolationTargetPitch(boolean hasPitch, float pitch) {
        if (hasPitch) {
            return pitch;
        }
        return newPacketLocation != null && newPacketLocation.hasActiveInterpolationTarget()
                ? newPacketLocation.getTargetPitch()
                : clientPhysicalPitch;
    }

    public boolean matchesActiveInterpolationTarget(
            double x, double y, double z, @Nullable Float yaw, @Nullable Float pitch) {
        return matchesActiveInterpolationTarget(x, y, z, interpolationTargetYaw(yaw), interpolationTargetPitch(pitch));
    }

    private boolean matchesActiveInterpolationTarget(double x, double y, double z, float yaw, float pitch) {
        if (!hasExactActiveInterpolationTarget()) {
            return false;
        }

        Vec3 target = newPacketLocation.targetPosition();
        return matchesPosition(target, x, y, z)
                && newPacketLocation.getTargetYaw() == yaw
                && newPacketLocation.getTargetPitch() == pitch;
    }

    private boolean matchesPosition(Vec3 position, double x, double y, double z) {
        return matchesCoordinate(position.x, x) && matchesCoordinate(position.y, y) && matchesCoordinate(position.z, z);
    }

    private boolean matchesCoordinate(double expected, double actual) {
        return Double.compare(expected, actual) == 0;
    }

    private boolean hasExactActiveInterpolationTarget() {
        return newPacketLocation != null
                && newPacketLocation.hasActiveInterpolationTarget()
                && newPacketLocation.getExactInterpolationStep() >= 0;
    }

    /**
     * Whether a pre-26.3 Java client sets this entity straight onto a packet position: {@code Entity#lerpTo} (1.20.2,
     * 1.21.1) and {@code Entity#moveOrInterpolateTo} without an {@code InterpolationHandler} (1.21.11) call
     * {@code setPos}.
     */
    private boolean placedAtPacketPosition(CultPlayer player) {
        if (player.isBedrockMovement() || player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)) {
            return false;
        }
        return skipsInterpolation(player);
    }

    /**
     * Whether a Java client puts this entity straight onto a packet position. Living entities other than shulkers,
     * boats, minecarts, fishing hooks and experience orbs interpolate. From 1.21.11 a display's handler takes its steps
     * from teleport_duration, and with 0 steps {@code interpolateTo} calls {@code snapTo}.
     */
    /** Detached client physics paths, allocated only when a replay needs them. */
    public boolean runPhysicsPaths(Runnable operation) {
        resumeTrackedRiderInterpolation();
        if (riderInterpolation != null && !riderInterpolation.running()) {
            riderInterpolation.run(this, operation);
            if (riderInterpolation.active() && tracker != null) tracker.replayRiderInterpolation(this);
            return true;
        }
        return false;
    }

    private void resumeTrackedRiderInterpolation() {
        if (riderInterpolation == null
                || riderInterpolation.running()
                || tracker == null
                || tracker.isUntrackedRider(this)) return;
        // The local player joined this riding tree. It now owns ordinary tracked passenger interpolation.
        riderInterpolation.resumeTracked(this);
        tracker.stopRiderInterpolation(this);
        riderInterpolation = null;
        clientPositionChanged();
    }

    private void prepareRiderInterpolation(CultPlayer player) {
        if (riderInterpolation != null && !riderInterpolation.running() && !riderInterpolation.active()) {
            // Read the committed seat or shove before replay switches position readers to the expired path.
            SimpleCollisionBox physical = player.compensatedEntities.untrackedRiderPacketBox(this);
            riderInterpolation.run(this, () -> startRiderReplayAt(physical));
        }
        if (riderInterpolation != null
                || player.isBedrockMovement()
                || !living
                || type == EntityTypeIds.SHULKER
                || player.getClientVersion().isOlderThan(ClientVersion.V_1_21_2)
                || !player.compensatedEntities.isUntrackedRider(this)) return;
        riderInterpolation =
                new ClientRiderInterpolation(this, player.compensatedEntities.untrackedRiderPacketBox(this));
    }

    /** Active packet interpolation only; this never runs the rider's entity tick or commits its position. */
    public boolean hasRiderInterpolation() {
        return riderInterpolation != null && riderInterpolation.active();
    }

    public List<SimpleCollisionBox> interpolatedRiderPushBoxes(CultPlayer player) {
        return riderInterpolation == null || !riderInterpolation.applies(player)
                ? null
                : riderInterpolation.pushBoxes(player, this);
    }

    public void finishRiderInterpolation(CultPlayer player, SimpleCollisionBox seat) {
        riderInterpolation.finishTick(player, this, seat);
    }

    public ReachInterpolationData riderInterpolationPath(boolean old) {
        return riderInterpolation == null ? null : riderInterpolation.path(old);
    }

    public void recordRiderInterpolationPass(
            SimpleCollisionBox box, ReachInterpolationData path, ReachInterpolationData oldPath) {
        if (riderInterpolation != null) riderInterpolation.afterPass(this, box, path, oldPath);
    }

    /** A rider without a running path starts its next one at {@code box}, wherever a packet last placed it. */
    void startRiderReplayAt(SimpleCollisionBox box) {
        setRiderReplayPosition(box);
        if (newPacketLocation.hasActiveInterpolationTarget()) return;
        oldPacketLocation = null;
        newPacketLocation = new ReachInterpolationData(box.copy());
    }

    void setRiderReplayPosition(SimpleCollisionBox box) {
        blockEntityPhysicalBox = null;
        // The tracked seat stays with the tracked state: the replay's own seat is this position.
        passengerPhysicalBox = null;
        clientPhysicalPosition = positionFromCollisionBox(box);
        clientPhysicalPositionExact = true;
    }

    /** ClientLevel#tickPassenger calls commonTick before rideTick's push and subsequent positionRider. */
    void replayRiderCommonTick(CultPlayer player) {
        blockEntityPhysicalBox = null;
        passengerPhysicalBox = null;
        if (!hasActiveLocalRootInterpolation()) return;
        stepInterpolation(player);
        if (oldPacketLocation != null) {
            oldPacketLocation.tickMovement(true);
            widenStartingLocationByOldLocation();
        }
    }

    protected boolean ignoresLerp(CultPlayer player) {
        return false;
    }

    /** Entity#isInterpolating stays false after Entity#moveOrInterpolateTo: no InterpolationHandler, or one of 0 steps. */
    public boolean placedWithoutInterpolation(CultPlayer player) {
        return skipsInterpolation(player);
    }

    private boolean skipsInterpolation(CultPlayer player) {
        // FishingHook lost its no-op lerpTo in 1.21.5, before gaining a handler in 1.21.6.
        if (!player.isBedrockMovement()
                && this instanceof PacketEntityHook
                && player.getClientVersion() == ClientVersion.V_1_21_5) return true;
        if (type == EntityTypeIds.SHULKER) return true;
        if (living
                || boat
                || minecart
                || type == EntityTypeIds.FISHING_BOBBER
                || type == EntityTypeIds.EXPERIENCE_ORB) {
            return false;
        }
        if (!isDisplay()) return true;
        return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11) && displayTeleportDuration == 0;
    }

    public boolean isDisplay() {
        return type == EntityTypeIds.BLOCK_DISPLAY
                || type == EntityTypeIds.ITEM_DISPLAY
                || type == EntityTypeIds.TEXT_DISPLAY;
    }

    public int displayTeleportDuration() {
        return displayTeleportDuration;
    }

    /** Entity data the client has applied: later position packets interpolate over this many steps. */
    public void onDisplayTeleportDuration(int duration) {
        displayTeleportDuration = duration;
    }

    private SimpleCollisionBox packetPositionBox(CultPlayer player) {
        return GetBoundingBox.getPacketEntityBoundingBox(
                player, desyncClientPos.x, desyncClientPos.y, desyncClientPos.z, this);
    }

    private SimpleCollisionBox interpolationStartingLocation(CultPlayer player) {
        return interpolationStartingLocation(player, new SimpleCollisionBox());
    }

    private SimpleCollisionBox interpolationStartingLocation(CultPlayer player, SimpleCollisionBox out) {
        if (hasUsableMountedPhysicalPosition(player)) {
            return GetBoundingBox.getPacketEntityBoundingBox(
                    out, player, clientPhysicalPosition.x, clientPhysicalPosition.y, clientPhysicalPosition.z, this);
        }

        return newPacketLocation == null
                ? GetBoundingBox.getPacketEntityBoundingBox(
                        out, player, desyncClientPos.x, desyncClientPos.y, desyncClientPos.z, this)
                : newPacketLocation.getPossibleMovementLocationCombined(out);
    }

    /** Scratch for the starting location {@link #nextInterpolation} copies; nothing else holds it. */
    private SimpleCollisionBox interpolationStart() {
        if (interpolationStart == null) interpolationStart = new SimpleCollisionBox();
        return interpolationStart;
    }

    public void onBundledPositionSyncTransaction(double x, double y, double z, CultPlayer player) {
        onBundledPositionSyncTransaction(x, y, z, null, null, player);
    }

    public void onBundledPositionSyncTransaction(
            double x, double y, double z, @Nullable Float yaw, @Nullable Float pitch, CultPlayer player) {
        // MCP-Reborn ClientPacketListener#handleEntityPositionSync calls
        // moveOrInterpolateTo for normal active entities. ClientLevel#isTickingEntity
        // is membership in EntityTickList, not "currently inside this entity's
        // tick", so nearby tracked entities keep their current box until their
        // interpolation tick runs. The post-packet bundle ping proves the handler
        // ran, not that interpolation has advanced.
        onBundleTransaction(false, true, x, y, z, yaw, pitch, player);
    }

    /** The yaw and pitch apply only when {@code hasRotation}. */
    public void onBundledPositionSyncTransaction(
            double x, double y, double z, boolean hasRotation, float yaw, float pitch, CultPlayer player) {
        onBundleTransaction(false, true, x, y, z, hasRotation, yaw, hasRotation, pitch, player);
    }

    // Remove the possibility of the old packet location
    public void onSecondTransaction() {
        if (runPhysicsPaths(this::onSecondTransaction)) return;
        ReachInterpolationData dropped = oldPacketLocation;
        this.oldPacketLocation = null;
        recycleInterpolation(dropped);
    }

    /**
     * Keeps a snapshot that no field references any more for {@link #nextInterpolation} or, when finished,
     * {@link #nextFinishedInterpolation} to restart.
     */
    private void recycleInterpolation(@Nullable ReachInterpolationData dropped) {
        // A rider's detached interpolation retains snapshots outside the ordinary interpolation fields.
        if (riderInterpolation != null) return;
        if (dropped == null || dropped.usesSteppedInterpolation()) return;
        if (dropped == newPacketLocation || dropped == oldPacketLocation) return;
        if (dropped == settledInterpolation) {
            settledInterpolation = null;
            settledFlag = false;
        }
        if (dropped.isFinished()) spareFinishedInterpolation = dropped;
        else spareInterpolation = dropped;
    }

    /** {@code new ReachInterpolationData(box)}, resetting the spare finished snapshot when there is one. */
    private ReachInterpolationData nextFinishedInterpolation(SimpleCollisionBox box) {
        ReachInterpolationData spare = spareFinishedInterpolation;
        spareFinishedInterpolation = null;
        // The constructor stores no Bedrock feet, and resetFinished keeps them.
        if (spare != null
                && riderInterpolation == null
                && spare.bedrockStoredFeet() == null
                && spare.resetFinished(box)) {
            return spare;
        }
        return new ReachInterpolationData(box);
    }

    /**
     * {@link ReachInterpolationData#takingStart} on a copy of {@code startingLocation}, restarting the spare snapshot
     * when there is one.
     */
    private ReachInterpolationData nextInterpolation(
            CultPlayer player,
            SimpleCollisionBox startingLocation,
            double x,
            double y,
            double z,
            float currentYaw,
            float currentPitch,
            float targetYaw,
            float targetPitch) {
        ReachInterpolationData spare = spareInterpolation;
        spareInterpolation = null;
        spareFinishedInterpolation = null;
        if (spare != null
                && riderInterpolation == null
                && spare.restart(
                        player,
                        startingLocation,
                        x,
                        y,
                        z,
                        currentYaw,
                        currentPitch,
                        targetYaw,
                        targetPitch,
                        this)) {
            return spare;
        }
        return ReachInterpolationData.takingStart(
                player,
                startingLocation.copy(),
                x,
                y,
                z,
                currentYaw,
                currentPitch,
                targetYaw,
                targetPitch,
                this);
    }

    /**
     * Keeps, for the reach bounds alone, the location this entity holds before an unbundled move is applied, until
     * {@link #releaseUnbundledReachLocation} with the returned token. Collision and prediction never read it.
     */
    public Object holdUnbundledReachLocation() {
        unbundledReachLocation = newPacketLocation == null ? null : newPacketLocation.copy();
        return unbundledReachLocation;
    }

    /** The next ping proves the unbundled move of {@code token} handled. */
    public void releaseUnbundledReachLocation(@Nullable Object token) {
        if (token != null && token == unbundledReachLocation) unbundledReachLocation = null;
    }

    /** Entity data replacing the pose, which the client has applied once it answers provenAt. */
    public void onPose(EntityPose pose, int provenAt) {
        if (pose == actionPose) return;
        replacedPoses |= 1 << actionPose.ordinal();
        actionPose = pose;
        sizeProvenAt = Math.max(sizeProvenAt, provenAt);
    }

    /** An attribute update replacing the scale, which the client has applied once it answers provenAt. */
    public void onScale(float scale, int provenAt) {
        scale = sanitizeScale(scale);
        if (scale == this.scale) return;
        if (!(replacedScale <= this.scale)) replacedScale = this.scale;
        this.scale = scale;
        sizeProvenAt = Math.max(sizeProvenAt, provenAt);
    }

    /**
     * An attribute update replacing the scale on a Java client, which has it once it answers provenAt.
     * ClientPacketListener#handleUpdateAttributes only marks the attribute dirty: the box keeps the previous scale
     * until LivingEntity#tick ends with refreshDirtyAttributes, or an earlier Entity#refreshDimensions reads it.
     */
    public void onScaleAttribute(float scale, int provenAt) {
        scale = sanitizeScale(scale);
        // A tick between two unproven updates would have refreshed the box with the earlier one.
        if (dirtyScale == dirtyScale && !(dirtyLeastScale <= dirtyScale)) dirtyLeastScale = dirtyScale;
        dirtyScale = scale;
        dirtyScaleProvenAt = Math.max(dirtyScaleProvenAt, provenAt);
    }

    /** Whether a scale attribute waits for this entity's box to be refreshed. */
    public boolean hasDirtyScale() {
        return dirtyScale == dirtyScale;
    }

    /**
     * The scale this entity's box had through LivingEntity#aiStep in the client tick whose refreshDirtyAttributes has
     * since resized it, or NaN when no scale attribute resized it this client tick.
     */
    public float scaleBeforeTickRefresh(CultPlayer player) {
        return scaleRefreshedAt == player.packetStateData.acceptedClientTick ? scaleBeforeRefresh : Float.NaN;
    }

    /** {@code positionBox}, one of this entity's position boxes, at its size before this tick's refresh. */
    public SimpleCollisionBox positionBoxBeforeTickRefresh(CultPlayer player, SimpleCollisionBox positionBox) {
        boolean refreshed = !hasDirtyScale();
        return GetBoundingBox.getBoundingBoxFromPosAndSize(
                positionBox,
                (positionBox.minX + positionBox.maxX) * 0.5D,
                positionBox.minY,
                (positionBox.minZ + positionBox.maxZ) * 0.5D,
                refreshed ? widthBeforeRefresh : BoundingBoxSize.getWidth(player, this),
                refreshed ? heightBeforeRefresh : BoundingBoxSize.getHeight(player, this));
    }

    /** The scale once this client tick's refreshDirtyAttributes has run. */
    float scaleAfterTickRefresh() {
        return hasDirtyScale() ? dirtyScale : scale;
    }

    /** The box's width once this client tick's refreshDirtyAttributes has run. */
    float widthAfterTickRefresh(CultPlayer player) {
        float held = scale;
        scale = scaleAfterTickRefresh();
        try {
            return BoundingBoxSize.getWidth(player, this);
        } finally {
            scale = held;
        }
    }

    /** The box's height once this client tick's refreshDirtyAttributes has run. */
    float heightAfterTickRefresh(CultPlayer player) {
        float held = scale;
        scale = scaleAfterTickRefresh();
        try {
            return BoundingBoxSize.getHeight(player, this);
        } finally {
            scale = held;
        }
    }

    /** Entity#refreshDimensions sizes the box by LivingEntity#getScale, the attribute's value by then. */
    private void takeDirtyScale(CultPlayer player) {
        if (dirtyScale != dirtyScale) return;
        scaleBeforeRefresh = this.scale;
        widthBeforeRefresh = BoundingBoxSize.getWidth(player, this);
        heightBeforeRefresh = BoundingBoxSize.getHeight(player, this);
        scaleRefreshedAt = player.packetStateData.acceptedClientTick;
        float scale = dirtyScale;
        float least = dirtyLeastScale;
        int provenAt = dirtyScaleProvenAt;
        dirtyScale = Float.NaN;
        dirtyLeastScale = Float.NaN;
        dirtyScaleProvenAt = Integer.MIN_VALUE;
        // A client that has not answered the updates' proof may still hold a scale the last one replaces.
        if (player.lastTransactionReceived.get() < provenAt) {
            if (least < scale) onScale(least, provenAt);
            onScale(scale, provenAt);
        } else {
            this.scale = scale;
        }
    }

    /** LivingEntity#sanitizeScale of the scale attribute, which LivingEntity#getScale returns. */
    protected float sanitizeScale(float scale) {
        return scale;
    }

    /** The client answered this transaction: once it proves every replacement, it shows only the current size. */
    public void onSizeHandled(int transaction) {
        if (transaction < sizeProvenAt) return;
        replacedPoses = 0;
        replacedScale = Float.NaN;
    }

    /** The least scale the client may show. */
    public float leastScale() {
        return replacedScale < scale ? replacedScale : scale;
    }

    /** Whether Avatar#POSES sizes the entity by its pose. */
    public boolean isAvatar() {
        return type == EntityTypeIds.PLAYER || EntityTypeUtil.isType(type, "mannequin");
    }

    /** Avatar#POSES at one discrete position, retaining only the pose/scale replacements not yet proven. */
    public List<SimpleCollisionBox> avatarBoxCandidates(SimpleCollisionBox position) {
        int poses = replacedPoses | 1 << actionPose.ordinal();
        double x = (position.minX + position.maxX) * 0.5, z = (position.minZ + position.maxZ) * 0.5;
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        for (; poses != 0; poses &= poses - 1) {
            EntityPose pose = POSES[Integer.numberOfTrailingZeros(poses)];
            boxes.add(GetBoundingBox.getBoundingBoxFromPosAndSize(
                    x, position.minY, z, avatarWidth(pose, scale), avatarHeight(pose, scale)));
            if (!Float.isNaN(replacedScale) && replacedScale != scale)
                boxes.add(GetBoundingBox.getBoundingBoxFromPosAndSize(
                        x, position.minY, z, avatarWidth(pose, replacedScale), avatarHeight(pose, replacedScale)));
        }
        return boxes;
    }

    /** The least width an avatar's box can have among the poses and scales the client may show. */
    public float leastPoseWidth() {
        float scale = leastScale();
        float width = avatarWidth(actionPose, scale);
        for (int poses = replacedPoses; poses != 0; poses &= poses - 1) {
            width = Math.min(width, avatarWidth(POSES[Integer.numberOfTrailingZeros(poses)], scale));
        }
        return width;
    }

    /** The least height an avatar's box can have among the poses and scales the client may show. */
    public float leastPoseHeight() {
        float scale = leastScale();
        float height = avatarHeight(actionPose, scale);
        for (int poses = replacedPoses; poses != 0; poses &= poses - 1) {
            height = Math.min(height, avatarHeight(POSES[Integer.numberOfTrailingZeros(poses)], scale));
        }
        return height;
    }

    // LivingEntity#getDimensions with Avatar#POSES: sleeping and dying are fixed, the others scale.
    public static float avatarWidth(EntityPose pose, float scale) {
        return pose == EntityPose.SLEEPING || pose == EntityPose.DYING ? .2F : .6F * scale;
    }

    public static float avatarHeight(EntityPose pose, float scale) {
        return switch (pose) {
            case SLEEPING, DYING -> .2F;
            case FALL_FLYING, SWIMMING, SPIN_ATTACK -> .6F * scale;
            case CROUCHING -> 1.5F * scale;
            default -> 1.8F * scale;
        };
    }

    // If the old and new packet location are split, we need to combine bounding boxes
    public boolean tickedThisTick(CultPlayer player) {
        return tickedAtClientTick == player.packetStateData.acceptedClientTick;
    }

    public long tickingOrder(CultPlayer player) {
        return tickedThisTick(player) ? orderAtClientTickStart : player.compensatedEntities.clientTickOrder(this);
    }

    /**
     * The client tick of this entity as ClientLevel#tickEntities runs it. CLIENT_TICK_END proves every tick, so
     * {@code tickingReliably} decides nothing; subclasses ticking through this signature still reach
     * {@link #onMovement(CultPlayer)}.
     */
    public void onMovement(CultPlayer player, boolean tickingReliably) {
        onMovement(player);
    }

    public void onMovement(CultPlayer player) {
        resumeTrackedRiderInterpolation();
        keepPathOfLocalRidingTree(player);
        // Remote riders keep their packet interpolation in ClientRiderInterpolation. Their ordinary state tick
        // still runs, at the seat they held before their root's tick; no interpolation snapshot is rebuilt here.
        if (lazyRiderPosition()) {
            boatTickedUndriven = boat;
            boatStatusPosition = null;
            undrivenBoatStatus = null;
            return;
        }
        if (!player.isBedrockMovement()) {
            orderAtClientTickStart = player.compensatedEntities.clientTickOrder(this);
            tickedAtClientTick = player.packetStateData.acceptedClientTick;
        }
        if (!player.isBedrockMovement() && (tickPositions != null || hasChangingTickPosition())) {
            if (tickPositions == null) tickPositions = new ClientTickPositions();
            readingTickPositions = true;
            try {
                tickPositions.beforeTick(this, player, hasChangingTickPosition());
            } finally {
                readingTickPositions = false;
            }
        }
        tickPhysicalInterpolation(player);
    }

    /** A path the rider followed in the local player's riding tree goes on once that player rides elsewhere. */
    public void keepPathOfLocalRidingTree(CultPlayer player) {
        if (riderInterpolation != null
                || newPacketLocation == null
                || !newPacketLocation.hasActiveInterpolationTarget()
                || !lazyRiderPosition()) return;
        prepareRiderInterpolation(player);
        if (hasRiderInterpolation()) tracker.replayRiderInterpolation(this);
    }

    /**
     * Entity#baseTick's fluid currents on a tick the client does not move this root: updateFluidInteraction pushes
     * every entity, controlled or not.
     */
    public Vec3 withBaseTickCurrents(CultPlayer player, Vec3 velocity) {
        return velocity;
    }

    private boolean hasChangingTickPosition() {
        // A dirty scale resizes the boxes at the end of the tick, as a step moves them.
        return oldPacketLocation != null
                || blockEntityPhysicalBox != null
                || dirtyScale == dirtyScale
                || newPacketLocation.hasActiveInterpolationTarget();
    }

    private List<SimpleCollisionBox> tickPositionView() {
        if (readingTickPositions || tracker == null || positionPlayer == null || riding != null) return null;
        boolean tickedThisTick = tickPositions != null && tickPositions.tickedThisTick(positionPlayer);
        // A still entity that has not ticked yet holds its boxes on both sides of its place, so skip the order walk.
        if (!tickedThisTick && !hasChangingTickPosition()) return null;
        Boolean after = tracker.movementReadsAfterTick(this);
        // Leaving a ticking chunk during commonTick removes this entity for the NEXT traversal. A deferred replay
        // of the current tick still reads it on the correct side of the place it held when that tick began.
        if (tickedThisTick && tracker.readingMovementPositions())
            after = tickPositions.tickedBefore(tracker.tickedThroughOrder());
        if (after == null) return null;
        if (tickPositions == null) tickPositions = new ClientTickPositions();
        readingTickPositions = true;
        try {
            return tickPositions.read(this, positionPlayer, after, tracker.movementPositionEpoch());
        } finally {
            readingTickPositions = false;
        }
    }

    /** The same target carry as stepInterpolation, on a copy of the entity's physics state. */
    void carryInterpolationTargetForPreview(
            CultPlayer player, ReachInterpolationData interpolation, ClientPhysicsSnapshot state) {
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_21_5)
                || !state.exact()
                || placedAtPacketPosition(player)
                || !interpolation.hasActiveInterpolationTarget()) return;
        carryInterpolationTarget(player, interpolation, state.physicalPosition(), state.yaw(), state.pitch());
    }

    protected boolean ticksInterpolation(CultPlayer player) {
        return true;
    }

    private void tickPhysicalInterpolation(CultPlayer player) {
        if (!ticksInterpolation(player)) return;
        blockEntityPhysicalBox = null;
        ReachInterpolationData interpolation = newPacketLocation;
        Vec3 physicalBefore = clientPhysicalPosition;
        boolean idleProbe = false;
        boolean takesStatus = boat && !player.isBedrockMovement();
        boolean undriven = takesStatus && player.boatData.statusThisTick(player, this) == null;
        if (oldPacketLocation == null
                && interpolation != null
                && clientPhysicalPositionExact
                && !player.isBedrockMovement()) {
            // A settled state with the inputs it settled on makes this tick a no-op.
            if (interpolation == settledInterpolation
                    && physicalBefore == settledPhysicalPosition
                    && settledFlag) {
                if (takesStatus) recordBoatStatus(player, undriven);
                return;
            }
            idleProbe = interpolation.beginIdleProbe();
        }
        // The local passenger's Entity#baseTick reads its boat's status after the boat's tick. Through 26.2
        // AbstractBoat#tick takes it before its own interpolation step; from 26.3 Entity#commonTick steps first.
        boolean ridden = takesStatus && this == player.compensatedEntities.getSelf().getRiding();
        boolean stepsBeforeStatus = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3);
        if (takesStatus && !stepsBeforeStatus) recordBoatStatus(player, undriven);
        if (ridden && !stepsBeforeStatus) updateBoatStatus(player);
        stepInterpolation(player);
        if (takesStatus && stepsBeforeStatus) {
            recordBoatStatus(player, undriven);
            if (ridden) updateBoatStatus(player);
        }

        if (player.isBedrockMovement() && isBoat() && bedrockPrediction != null) {
            BedrockVehiclePredictionState.rebase(
                    this, player.getSetbackTeleportUtil().bedrockTeleports().getActiveBedrockCoordinateFrame());
        }

        // Handle uncertainty of second transaction spanning over multiple ticks
        if (oldPacketLocation != null) {
            oldPacketLocation.tickMovement(true);
            widenStartingLocationByOldLocation();
        }
        if (unbundledReachLocation != null) unbundledReachLocation.tickMovement(true);
        if (idleProbe
                && newPacketLocation == interpolation
                && oldPacketLocation == null
                && clientPhysicalPosition == physicalBefore
                && clientPhysicalPositionExact
                && interpolation.settleIfIdleTickUnchanged()) {
            interpolation.claimSettledOwner(this);
            settledInterpolation = interpolation;
            settledFlag = true;
            settledPhysicalPosition = physicalBefore;
        }
    }

    /** {@code data} stopped being settled. */
    public void settledCleared(ReachInterpolationData data) {
        if (data == settledInterpolation) settledFlag = false;
    }

    private void stepInterpolation(CultPlayer player) {
        if (hasActiveLocalRootInterpolation()) {
            activeInterpolationClientTick = player.packetStateData.acceptedClientTick;
        }
        carryInterpolationTargetByLocalPhysics(player);
        if (player.isBedrockMovement()) newPacketLocation.rebaseBedrock(BoundingBoxSize.getHeight(player, this));
        SimpleCollisionBox exactAfterClientTick = exactInterpolatedLocationAfterClientTick(player);
        boolean keptShown =
                player.isBedrockMovement() && exactAfterClientTick != null && landsOnStoredBase(exactAfterClientTick);
        if (keptShown) {
            // The step left the start position where it was, so the actor keeps showing the box it showed.
            exactAfterClientTick = GetBoundingBox.getBoundingBoxFromPosAndSize(
                    exactAfterClientTickBox,
                    clientPhysicalPosition.x,
                    clientPhysicalPosition.y,
                    clientPhysicalPosition.z,
                    BoundingBoxSize.getWidth(player, this),
                    BoundingBoxSize.getHeight(player, this));
            exactAfterClientTickPosition = clientPhysicalPosition;
        }
        int bedrockStepsBefore = player.isBedrockMovement()
                        && exactAfterClientTick != null
                        && newPacketLocation.hasExactMovementLocationAfterClientTick()
                ? newPacketLocation.remainingLerpSteps()
                : 0;
        // A Bedrock lerp that already ended takes no step: the actor keeps the box, and the start position, the last
        // step left it, until the next move.
        boolean bedrockFinished =
                player.isBedrockMovement() && oldPacketLocation == null && newPacketLocation.bedrockStepsLeft() == 0;
        float exactYawAfterClientTick = exactYawAfterClientTick();
        float exactPitchAfterClientTick = exactPitchAfterClientTick();
        boolean exactRotationAfterClientTick = exactRotationAfterClientTick();
        boolean rotationMayStep = oldPacketLocation != null || newPacketLocation.hasActiveInterpolationTarget();
        newPacketLocation.tickMovement(oldPacketLocation == null);
        if (player.isBedrockMovement()) {
            newPacketLocation.dueBedrockStoredFeet(bedrockStoredFeet(player, newPacketLocation.bedrockStepsLeft() > 0));
        }
        if (!bedrockFinished) alignExactInterpolatedLocation(exactAfterClientTick);
        if (keptShown) newPacketLocation.holdBedrockShownLocation(exactAfterClientTick);
        if (exactRotationAfterClientTick) {
            newPacketLocation.setExactRotation(exactYawAfterClientTick, exactPitchAfterClientTick);
            clientPhysicalYaw = exactYawAfterClientTick;
            clientPhysicalPitch = exactPitchAfterClientTick;
            clientPhysicalYawCurrent = true;
        } else if (rotationMayStep) {
            clientPhysicalYawCurrent = false;
        }
        if (bedrockFinished) {
            return;
        } else if (exactAfterClientTickPosition != null) {
            clientPhysicalPosition = exactAfterClientTickPosition;
            clientPhysicalPositionExact = true;
            clientPositionChanged();
            // With no position change the start position, and the base held for it, stay as they were.
            if (player.isBedrockMovement() && !keptShown) storeBedrockBase(player, bedrockStepsBefore > 1);
        } else if (exactAfterClientTick != null) {
            clientPhysicalPosition = positionFromCollisionBox(exactAfterClientTick, clientPhysicalPosition);
            clientPhysicalPositionExact = true;
            clientPositionChanged();
            if (player.isBedrockMovement()) storeBedrockBase(player, bedrockStepsBefore > 1);
        } else {
            clientPhysicalPositionExact = false;
        }
    }

    /**
     * Entity#commonTick for the root of a client tick's ServerboundMoveVehiclePacket, whether or not the server accepts
     * that packet: InterpolationHandler#interpolate advances the server path the root still follows before
     * LivingEntity#aiStep reaches travelRidden, including the fixed legacy lerp and the newer handlers.
     */
    public void interpolateBeforeLocalTravel(CultPlayer player) {
        stepRootInterpolation(player);
    }

    /** InterpolationHandler#interpolate of a root's client tick alone. */
    public final void stepRootInterpolation(CultPlayer player) {
        if (!hasActiveLocalRootInterpolation()) {
            return;
        }
        localInterpolationClientTick = player.packetStateData.acceptedClientTick;
        positionBeforeLocalInterpolation = clientPhysicalPosition == null ? desyncClientPos : clientPhysicalPosition;
        stepInterpolation(player);
        if (oldPacketLocation != null) {
            oldPacketLocation.tickMovement(true);
            widenStartingLocationByOldLocation();
        }
        // AbstractBoat#controlBoat turns the yaw this step leaves.
        if (boat && this == player.compensatedEntities.getSelf().getRiding()) {
            player.boatYawBeforeTurn = clientPhysicalYawCurrent ? clientPhysicalYaw : Float.NaN;
        }
    }

    /** Whether LivingEntity#aiStep entered its interpolation branch, including its final step. */
    public boolean interpolatedThisClientTick(CultPlayer player) {
        return activeInterpolationClientTick == player.packetStateData.acceptedClientTick;
    }

    public boolean interpolatedBeforeLocalTravel(CultPlayer player) {
        return localInterpolationClientTick == player.packetStateData.acceptedClientTick;
    }

    /**
     * Ends the tick this root ran for the local player when the timer rejects its end. acceptedClientTick stays, and
     * the root's next tick runs all of its own steps.
     */
    public void onRejectedTickEnd(CultPlayer player) {
        localInterpolationClientTick = Integer.MIN_VALUE;
        activeInterpolationClientTick = Integer.MIN_VALUE;
        tickedAtClientTick = Integer.MIN_VALUE;
    }

    /**
     * The client has started the tick after one whose end the timer rejected. acceptedClientTick stays, and what the
     * rejected tick stepped is no longer of the tick in progress.
     */
    public void onTickAfterRejected(CultPlayer player) {
        scaleRefreshedAt = Integer.MIN_VALUE;
        boatTickStatusAt = Integer.MIN_VALUE;
        firstRideTick = Integer.MIN_VALUE;
        if (tickPositions != null) tickPositions.onTickAfterRejected();
        if (riderPosition != null) riderPosition.tickedAt = Integer.MIN_VALUE;
        if (riderInterpolation != null) riderInterpolation.onTickAfterRejected();
    }

    /** Whether the client moves this entity on by its own delta movement between two server positions. */
    public boolean movesItself() {
        return false;
    }

    /** Where the root stood before {@link #interpolateBeforeLocalTravel} stepped it this client tick, if it did. */
    public @Nullable Vec3 positionBeforeLocalInterpolation(CultPlayer player) {
        return interpolatedBeforeLocalTravel(player) ? positionBeforeLocalInterpolation : null;
    }

    public boolean hasActiveLocalRootInterpolation() {
        return newPacketLocation != null && newPacketLocation.hasActiveInterpolationTarget();
    }

    public void tickPacketInterpolationPreservingPhysical(CultPlayer player, Vec3 physicalPosition) {
        tickPacketInterpolationPreservingPhysical(player, physicalPosition, clientPhysicalYaw, clientPhysicalPitch);
    }

    public void tickPacketInterpolationPreservingPhysical(
            CultPlayer player, Vec3 physicalPosition, float physicalYaw, float physicalPitch) {
        tickPacketInterpolationPreservingPhysical(player, physicalPosition, physicalYaw, physicalPitch, true);
    }

    private void tickPacketInterpolationPreservingPhysical(
            CultPlayer player, Vec3 physicalPosition, float physicalYaw, float physicalPitch, boolean carryTarget) {
        if (carryTarget) {
            carryInterpolationTargetByLocalPhysics(player);
        }
        SimpleCollisionBox exactAfterInterpolation = exactInterpolatedLocationAfterClientTick(player);
        float exactYawAfterInterpolation = exactYawAfterClientTick();
        float exactPitchAfterInterpolation = exactPitchAfterClientTick();
        boolean exactRotationAfterInterpolation = exactRotationAfterClientTick();
        if (newPacketLocation != null) {
            newPacketLocation.tickMovement(oldPacketLocation == null);
        }
        alignExactInterpolatedLocation(exactAfterInterpolation);
        if (newPacketLocation != null && exactRotationAfterInterpolation) {
            newPacketLocation.setExactRotation(exactYawAfterInterpolation, exactPitchAfterInterpolation);
        }

        if (oldPacketLocation != null) {
            oldPacketLocation.tickMovement(true);
            widenStartingLocationByOldLocation();
        }

        this.clientPhysicalPosition = physicalPosition;
        this.clientPhysicalPositionExact = true;
        this.clientPhysicalYaw = physicalYaw;
        this.clientPhysicalPitch = physicalPitch;
        clientPositionChanged();
    }

    public void tickPacketInterpolationPreservingPhysical(
            CultPlayer player, Vec3 physicalPosition, ReachInterpolationData interpolationData) {
        tickPacketInterpolationPreservingPhysical(
                player, physicalPosition, interpolationData, clientPhysicalYaw, clientPhysicalPitch);
    }

    public void tickPacketInterpolationPreservingPhysical(
            CultPlayer player,
            Vec3 physicalPosition,
            ReachInterpolationData interpolationData,
            float physicalYaw,
            float physicalPitch) {
        this.oldPacketLocation = null;
        this.newPacketLocation = interpolationData.copy();
        keepPositionCertainty();
        tickPacketInterpolationPreservingPhysical(player, physicalPosition, physicalYaw, physicalPitch);
    }

    private void carryInterpolationTargetByLocalPhysics(CultPlayer player) {
        carryInterpolationTargetByLocalPhysics(player, newPacketLocation);
    }

    protected void carryInterpolationTargetByLocalPhysics(CultPlayer player, ReachInterpolationData interpolationData) {
        // Before 1.21.5 LivingEntity#aiStep lerps toward a fixed target, with no handler to carry local moves.
        if (!player.isBedrockMovement() && player.getClientVersion().isOlderThan(ClientVersion.V_1_21_5)) return;
        // Only an interpolating entity carries local movement into its target; a Bedrock client only lerps it.
        if (player.isBedrockMovement()
                || interpolationData == null
                || !interpolationData.hasActiveInterpolationTarget()
                || !hasUsableMountedPhysicalPosition(player)
                || placedAtPacketPosition(player)) {
            return;
        }

        carryInterpolationTarget(
                player, interpolationData, clientPhysicalPosition, clientPhysicalYaw, clientPhysicalPitch);
    }

    private void carryInterpolationTarget(
            CultPlayer player,
            ReachInterpolationData interpolationData,
            Vec3 physicalPosition,
            float yaw,
            float pitch) {
        if (carryLocationBox == null) carryLocationBox = new SimpleCollisionBox();
        SimpleCollisionBox current = interpolationData.getExactMovementLocation(carryLocationBox);
        if (current == null) return;
        double deltaX = physicalPosition.x - ((current.maxX - current.minX) / 2 + current.minX);
        double deltaY = physicalPosition.y - current.minY;
        double deltaZ = physicalPosition.z - ((current.maxZ - current.minZ) / 2 + current.minZ);
        double length = deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ;
        if (length != 0.0D && (!interpolationData.usesSteppedInterpolation() || length > 1.0E-5F))
            interpolationData.shiftRootVehicleTargetIfCollisionFree(player, this, new Vec3(deltaX, deltaY, deltaZ));
        interpolationData.shiftTargetRotationByPhysical(yaw, pitch);
    }

    private void widenStartingLocationByOldLocation() {
        if (oldLocationBox == null) oldLocationBox = new SimpleCollisionBox();
        newPacketLocation.updatePossibleStartingLocation(
                oldPacketLocation.getPossibleMovementLocationCombined(oldLocationBox));
    }

    private SimpleCollisionBox exactInterpolatedLocationAfterClientTick(CultPlayer player) {
        exactAfterClientTickPosition = null;
        if (newPacketLocation == null) return null;
        if (oldPacketLocation == null
                && newPacketLocation.interpolatesFromPhysicalAfterClientTick()
                && hasUsableMountedPhysicalPosition(player)) {
            if (exactAfterClientTickBox == null) exactAfterClientTickBox = new SimpleCollisionBox();
            Vec3 position = player.isBedrockMovement()
                    ? bedrockLerpStep(player)
                    : newPacketLocation.exactPositionAfterClientTickFromPhysical(clientPhysicalPosition);
            exactAfterClientTickPosition = position;
            return GetBoundingBox.getBoundingBoxFromPosAndSize(
                    exactAfterClientTickBox,
                    position.x,
                    position.y,
                    position.z,
                    BoundingBoxSize.getWidth(player, this),
                    BoundingBoxSize.getHeight(player, this));
        }
        if (!newPacketLocation.hasExactMovementLocationAfterClientTick()) return null;
        if (exactAfterClientTickBox == null) exactAfterClientTickBox = new SimpleCollisionBox();
        return newPacketLocation.exactMovementLocationAfterClientTick(exactAfterClientTickBox);
    }

    /**
     * The Bedrock client's lerp step, pos += (target - pos) * (1 / n) in floats, in its coordinate frame and on the
     * packet position {@link #bedrockPositionOffset} above the feet.
     */
    private Vec3 bedrockLerpStep(CultPlayer player) {
        float fromY = clientPhysicalPosition == bedrockBaseFrom
                ? bedrockBaseY
                : (float) (clientPhysicalPosition.y + bedrockPositionOffset);
        return bedrockLerp(
                player,
                clientPhysicalPosition,
                fromY,
                newPacketLocation.targetFeet(),
                newPacketLocation.remainingLerpSteps());
    }

    /** A lerp step from {@code from}, whose packet y is {@code fromY}, to {@code to} with {@code steps} left. */
    private Vec3 bedrockLerp(CultPlayer player, Vec3 from, float fromY, Vec3 to, int steps) {
        BedrockCoordinateFrame frame =
                player.getSetbackTeleportUtil().bedrockTeleports().getActiveBedrockCoordinateFrame();
        from = frame.toLocal(from);
        to = frame.toLocal(to);
        float offset = bedrockPositionOffset;
        float x = bedrockLerp(steps, (float) from.x, (float) to.x);
        float y = bedrockLerp(steps, fromY, (float) (to.y + offset));
        float z = bedrockLerp(steps, (float) from.z, (float) to.z);
        return frame.toWorld(new Vec3(x, (double) y - offset, z));
    }

    // Whether a step from a changed start position landed on it: the shown actor has not moved across, and the step's
    // packet y is the start one.
    private boolean landsOnStoredBase(SimpleCollisionBox step) {
        if (clientPhysicalPosition == null || clientPhysicalPosition != bedrockBaseFrom) return false;
        Vec3 feet = positionFromCollisionBox(step, clientPhysicalPosition);
        return (float) feet.x == (float) clientPhysicalPosition.x
                && (float) feet.z == (float) clientPhysicalPosition.z
                && (float) (feet.y + bedrockPositionOffset) == bedrockBaseY;
    }

    // The start y after a step that leaves steps when stepsLeft, applied to where the step left the actor.
    private void storeBedrockBase(CultPlayer player, boolean stepsLeft) {
        bedrockBaseFrom = null;
        DoubleUnaryOperator storedFeet = bedrockStoredFeet(player, stepsLeft);
        if (storedFeet == null) return;
        double feet = clientPhysicalPosition.y;
        double stored = storedFeet.applyAsDouble(feet);
        if (stored == feet) return;
        bedrockBaseFrom = clientPhysicalPosition;
        bedrockBaseY = (float) (stored + bedrockPositionOffset);
    }

    /**
     * Where a Bedrock actor's next lerp step starts from in y, after a step that leaves steps when stepsLeft; null when
     * it starts from the step's. Each change is monotone.
     * <ul>
     *   <li>For an actor whose last move set onGround, minecarts aside, while steps are left: y rises to the next whole
     *       number when floor(y + 0.01f) passes it.
     *   <li>A resting bat hangs from the block above each tick: floor(y) + 1 - its height.
     * </ul>
     */
    private @Nullable DoubleUnaryOperator bedrockStoredFeet(CultPlayer player, boolean stepsLeft) {
        boolean lift = stepsLeft && bedrockMoveOnGround && !isMinecart();
        boolean hang = bedrockResting && type == EntityTypeIds.BAT;
        if (!lift && !hang) return null;
        float offset = bedrockPositionOffset;
        float height = BoundingBoxSize.getHeight(player, this);
        return feet -> {
            float y = (float) (feet + offset);
            if (lift) {
                int raised = (int) Math.floor(y + 0.01F);
                if (raised != (int) Math.floor(y)) y = raised;
            }
            if (hang) y = (float) Math.floor(y) + 1.0F - height;
            float stored = y;
            return stored == (float) (feet + offset) ? feet : stored - (double) offset;
        };
    }

    /** The RESTING flag a Bedrock client applied for this actor. */
    public void setBedrockResting(boolean resting) {
        bedrockResting = resting;
    }

    /** One step of a Bedrock actor's lerp with {@code steps} left, the last of which lands on the target. */
    public static float bedrockLerp(int steps, float from, float to) {
        return steps <= 1 ? to : from + (to - from) * (1.0F / steps);
    }

    private boolean exactRotationAfterClientTick() {
        return newPacketLocation != null
                && oldPacketLocation == null
                && newPacketLocation.hasActiveInterpolationTarget()
                && newPacketLocation.getExactInterpolationStep() >= 0;
    }

    private boolean hasUsableMountedPhysicalPosition(CultPlayer player) {
        return clientPhysicalPosition != null
                && (clientPhysicalPositionExact
                        || this == player.compensatedEntities.vehicles.getVelocityMovementVehicle());
    }

    private float exactYawAfterClientTick() {
        return exactRotationAfterClientTick()
                ? newPacketLocation.getExactYawAfterClientTickFromPhysical(clientPhysicalYaw)
                : clientPhysicalYaw;
    }

    private float exactPitchAfterClientTick() {
        return exactRotationAfterClientTick()
                ? newPacketLocation.getExactPitchAfterClientTickFromPhysical(clientPhysicalPitch)
                : clientPhysicalPitch;
    }

    private void alignExactInterpolatedLocation(SimpleCollisionBox exactLocation) {
        if (newPacketLocation != null && exactLocation != null) {
            newPacketLocation.setExactMovementLocation(exactLocation);
        }
    }

    /**
     * AbstractBoat#tick updates status even for a boat the client does not control: a status every position
     * candidate agrees on, else null.
     */
    private void updateBoatStatus(CultPlayer player) {
        boatTickStatusAt = player.packetStateData.acceptedClientTick;
        boatTickStatus = null;
        for (SimpleCollisionBox box : getPossibleMovementCollisionBoxCandidates()) {
            BoatEntityStatus status = BoatData.sampleStatus(player, box).status();
            if (boatTickStatus != null && status != boatTickStatus) {
                boatTickStatus = null;
                return;
            }
            boatTickStatus = status;
        }
    }

    /**
     * AbstractBoat#status as this boat's last undriven tick left it, once, for the tick that drives it; null when it
     * did not tick since it was added or driven. One sampled only now is certain only while the world stayed the same.
     */
    public @Nullable UndrivenBoatStatus takeUndrivenBoatStatus(CultPlayer player) {
        if (!boatTickedUndriven) return null;
        boatTickedUndriven = false;
        Vec3 at = boatStatusPosition;
        boatStatusPosition = null;
        if (at == null) return new UndrivenBoatStatus(null, false);
        if (undrivenBoatStatus != null) return new UndrivenBoatStatus(undrivenBoatStatus, true);
        return new UndrivenBoatStatus(
                sampleBoatStatus(player, at), boatStatusWorldChanges == player.compensatedWorld.changes());
    }

    /** AbstractBoat#tick takes the status of every boat; only one the player can reach is sampled at once. */
    private void recordBoatStatus(CultPlayer player, boolean undriven) {
        boatTickedUndriven = undriven;
        Vec3 at = undriven && clientPhysicalPositionExact ? clientPhysicalPosition : null;
        long worldChanges = player.compensatedWorld.changes();
        if (at == null || at.distanceToSqr(player.x, player.y, player.z) > BOAT_REACH * BOAT_REACH) {
            undrivenBoatStatus = null;
        } else if (undrivenBoatStatus == null
                || worldChanges != boatStatusWorldChanges
                || !at.equals(boatStatusPosition)) {
            undrivenBoatStatus = sampleBoatStatus(player, at);
        }
        boatStatusPosition = at;
        boatStatusWorldChanges = worldChanges;
    }

    private BoatEntityStatus sampleBoatStatus(CultPlayer player, Vec3 at) {
        var box = GetBoundingBox.getPacketEntityBoundingBox(player, at.x, at.y, at.z, this);
        return BoatData.sampleStatus(player, box).status();
    }

    public record UndrivenBoatStatus(@Nullable BoatEntityStatus status, boolean certain) {}

    /** The status this client tick's AbstractBoat#tick took, else null. */
    public @Nullable BoatEntityStatus boatStatusThisTick(CultPlayer player) {
        return boatTickStatusAt == player.packetStateData.acceptedClientTick ? boatTickStatus : null;
    }

    public void mount(PacketEntity vehicle) {
        if (riding != null) eject();
        vehicle.passengers.add(this);
        if (vehicle.tracker != null) vehicle.tracker.onPassengerAdded();
        riding = vehicle;
        if (riderPosition != null) {
            riderPosition.positioned = false;
            riderPosition.tickedAt = Integer.MIN_VALUE;
            riderPosition.seatedAtPass = Integer.MIN_VALUE;
        }
        if (newPacketLocation != null && newPacketLocation.hasActiveInterpolationTarget()) {
            prepareRiderInterpolation(positionPlayer);
            if (hasRiderInterpolation()) tracker.replayRiderInterpolation(this);
        }
    }

    public void eject() {
        if (riding != null && riding.passengers.remove(this) && riding.tracker != null) {
            riding.tracker.onPassengerRemoved();
        }
        this.riding = null;
        if (riderInterpolation != null) {
            if (tracker != null) tracker.stopRiderInterpolation(this);
            riderInterpolation = null;
        }
    }

    public @Nullable CompensatedEntities getTracker() {
        return tracker;
    }

    /** Called by the tracker when it adds this entity to its entityMap (non-null) or drops it (null). */
    public void setTracker(@Nullable CompensatedEntities tracker) {
        this.tracker = tracker;
    }

    // This is for handling riding and entities attached to one another.
    public void setPositionRaw(SimpleCollisionBox box) {
        setPositionRaw(box, null);
    }

    /**
     * {@link #setPositionRaw(SimpleCollisionBox)} at {@code position}, whose box is {@code box}. Entity#setPos stores
     * the position itself; near the origin a box cannot rebuild its bits, and a vehicle answers with them.
     */
    private void setPositionRaw(SimpleCollisionBox box, @Nullable Vec3 position) {
        if (runPhysicsPaths(() -> setPositionRaw(box, position))) return;
        blockEntityPhysicalBox = null;
        blockEntityState = null;
        // The client snaps ridden/attached entities straight onto the packet
        // position regardless of desync — mirror that client-sided logic.
        Vec3 snappedPosition = position == null
                ? positionFromCollisionBox(box, clientPhysicalPosition)
                : position(position.x, position.y, position.z, clientPhysicalPosition);
        this.desyncClientPos = snappedPosition;
        this.seatedOffCodecBase = false;
        this.clientPhysicalPosition = snappedPosition;
        this.clientPhysicalPositionExact = true;
        // Snapping to an exact position means interpolation is disabled
        if (newPacketLocation == null
                || riderInterpolation != null
                || newPacketLocation == oldPacketLocation
                || !newPacketLocation.resetFinished(box)) {
            ReachInterpolationData replaced = newPacketLocation;
            this.newPacketLocation = nextFinishedInterpolation(box);
            recycleInterpolation(replaced);
        }
        keepPositionCertainty();
        clientPositionChanged();
    }

    // Only readers of a remote rider allocate its working boxes, once for the lifetime of that entity.
    private ClientRiderPosition riderPosition;

    private ClientRiderPosition riderPosition() {
        if (riderPosition == null) riderPosition = new ClientRiderPosition();
        return riderPosition;
    }

    public boolean lazyRiderTickedThisTick() {
        return riderPosition != null && riderPosition.tickedAt == positionPlayer.packetStateData.acceptedClientTick;
    }

    public boolean lazyRiderSeatedAfterPass(int pass) {
        return riderPosition != null && riderPosition.seatedAtPass >= pass;
    }

    /** A shove persists while a non-ticking rider has not been reseated, even across an empty block-entity pass. */
    public @Nullable List<SimpleCollisionBox> currentRiderPushBoxes() {
        return lazyRiderSeatedAfterPass(riderPushPass) || riderPushBoxes == null || riderPushBoxes.isEmpty()
                ? null
                : riderPushBoxes;
    }

    public int lazyRiderCommittedCount(boolean beforeTick) {
        if (beforeTick && lazyRiderTickedThisTick()) return riderPosition.beforeCount;
        return riderPosition != null && riderPosition.positioned ? riderPosition.currentCount : 1;
    }

    public SimpleCollisionBox lazyRiderCommittedBox(SimpleCollisionBox out, boolean beforeTick) {
        return lazyRiderCommittedBox(0, out, beforeTick);
    }

    public SimpleCollisionBox lazyRiderCommittedBox(int index, SimpleCollisionBox out, boolean beforeTick) {
        if (beforeTick && lazyRiderTickedThisTick()) out.set(riderPosition.box(true, index));
        else if (riderPosition != null && riderPosition.positioned) out.set(riderPosition.box(false, index));
        else {
            Vec3 at = clientPhysicalPosition;
            return GetBoundingBox.getBoundingBoxFromPosAndSize(
                    out,
                    at.x,
                    at.y,
                    at.z,
                    BoundingBoxSize.getWidth(positionPlayer, this),
                    BoundingBoxSize.getHeight(positionPlayer, this));
        }
        // Synced pose/scale changes rebuild an entity's dimensions without reseating it.
        return GetBoundingBox.getBoundingBoxFromPosAndSize(
                out,
                (out.minX + out.maxX) / 2,
                out.minY,
                (out.minZ + out.maxZ) / 2,
                BoundingBoxSize.getWidth(positionPlayer, this),
                BoundingBoxSize.getHeight(positionPlayer, this));
    }

    public void putLazyRiderTickPosition(boolean before, int index, SimpleCollisionBox box) {
        riderPosition().put(before, index, box);
    }

    public void beginLazyRiderTick(int count) {
        ClientRiderPosition state = riderPosition();
        state.beforeCount = count;
        state.tickedAt = positionPlayer.packetStateData.acceptedClientTick;
    }

    public void finishLazyRiderTick(int pass, int count) {
        ClientRiderPosition state = riderPosition();
        state.currentCount = count;
        state.positioned = true;
        state.seatedAtPass = pass;
    }

    private boolean lazyRiderPosition() {
        return tracker != null
                && positionPlayer != null
                && !positionPlayer.isBedrockMovement()
                && (riderInterpolation == null || !riderInterpolation.running())
                && tracker.isUntrackedRider(this)
                && tracker.rootOf(this) != null;
    }

    private SimpleCollisionBox riderCandidate(int index, SimpleCollisionBox out) {
        return tracker.riderPositionCandidate(this, index, out, riderPosition().point);
    }

    private SimpleCollisionBox riderBounds(SimpleCollisionBox out, SimpleCollisionBox scratch) {
        int count = tracker.riderPositionCount(this);
        riderCandidate(0, out);
        for (int i = 1; i < count; i++) out.union(riderCandidate(i, scratch));
        return out;
    }

    /** Materializes only the physical position required by a rider's state tick and ticking-chunk callbacks. */
    public void setLazyRiderPhysicalPosition(SimpleCollisionBox box) {
        Vec3 previous = clientPhysicalPosition;
        clientPhysicalPosition = positionFromCollisionBox(box, previous);
        clientPhysicalPositionExact = true;
        if (previous != clientPhysicalPosition && tracker != null) tracker.onClientEntityPositionChanged(this);
    }

    private SimpleCollisionBox passengerPhysicalBox;

    /**
     * Entity#move(PISTON/SHULKER_BOX) uses setPos and recordMovement, preserving the packet codec. From 26.3
     * recordMovement adjusts the interpolation path immediately; older handlers observe the physical delta on
     * their next interpolate call instead.
     */
    public void applyBlockEntityMovement(CultPlayer player, SimpleCollisionBox box, Vec3 movement) {
        applyClientPosition(player, box, movement);
    }

    /** Entity#setPos, with the block-entity move's recordMovement when there is one. */
    private void applyClientPosition(CultPlayer player, SimpleCollisionBox box, Vec3 recordedMovement) {
        if (runPhysicsPaths(() -> applyClientPosition(player, box, recordedMovement))) return;
        if (!newPacketLocation.hasActiveInterpolationTarget()) {
            // An idle handler's interpolate cancels without setting the entity's position.
            newPacketLocation = new ReachInterpolationData(box);
        } else if (recordedMovement != null && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)) {
            newPacketLocation.applyPredictedMovement(player, this, recordedMovement);
        }
        blockEntityPhysicalBox = box.copy();
        if (riding != null) passengerPhysicalBox = box.copy();
        clientPhysicalPosition = positionFromCollisionBox(box);
        clientPhysicalPositionExact = true;
        clientPositionChanged();
    }

    /** Bat#isResting: the resting flag of the metadata the client has applied for a bat. */
    public boolean batResting;

    /**
     * Bat#tick's end for a resting bat, which hangs it from the block above its feet's cell whatever its interpolation
     * step left. The next InterpolationHandler#interpolate carries that move into its target.
     */
    public void hangRestingBat(CultPlayer player) {
        if (!batResting || !clientPhysicalPositionExact) return;
        Vec3 at = clientPhysicalPosition;
        double y = CultMath.floor(at.y) + 1.0D - (double) BoundingBoxSize.getHeight(player, this);
        if (y == at.y) return;
        applyClientPosition(player, GetBoundingBox.getPacketEntityBoundingBox(player, at.x, y, at.z, this), null);
    }

    public void setPassengerPosition(CultPlayer player, SimpleCollisionBox box) {
        if (player.isBedrockMovement() || player.getClientVersion().isOlderThan(ClientVersion.V_1_21_2)) {
            setPositionRaw(box);
            return;
        }
        // Before 26.3 a rider without a running path holds its seat as its packet location, where its next path starts.
        if (player.getClientVersion().isOlderThan(ClientVersion.V_26_3)
                && (newPacketLocation == null || !newPacketLocation.hasActiveInterpolationTarget())) {
            oldPacketLocation = null;
            passengerPhysicalBox = null;
            setPositionRaw(box);
            return;
        }
        // Entity#positionRider uses setPos, not snapTo: neither the codec nor
        // the pending interpolation path is replaced by the attachment position.
        seatedOffCodecBase = true;
        if (passengerPhysicalBox == null) passengerPhysicalBox = box.copy();
        else passengerPhysicalBox.set(box);
        blockEntityPhysicalBox = null;
        clientPhysicalPosition = positionFromCollisionBox(box);
        clientPhysicalPositionExact = true;
        clientPositionChanged();
    }

    /**
     * Leaves a rider whose seat was not simulated where Entity#stopRiding leaves it: on {@code seat}, its seat right
     * now. A finished interpolation drops every location it still holds, and the next server position interpolates
     * from the seat. Keeps the codec base, which riding does not move.
     */
    public void settleAtSeat(CultPlayer player, SimpleCollisionBox seat) {
        // Entity#stopRiding does not touch a running InterpolationHandler: the rider's own ticks take its remaining
        // steps from this seat, as they took the earlier ones before each Entity#positionRider.
        if (riderInterpolation != null && !riderInterpolation.running() && riderInterpolation.active()) {
            passengerPhysicalBox = null;
            riderPushBoxes = null;
            riderInterpolation.resumeTracked(this);
            if (tracker != null) tracker.stopRiderInterpolation(this);
            riderInterpolation = null;
            seatedOffCodecBase = true;
            // Until its next tick the rider stands where the last Entity#positionRider or shove left it.
            Vec3 at = clientPhysicalPosition;
            blockEntityPhysicalBox = GetBoundingBox.getPacketEntityBoundingBox(player, at.x, at.y, at.z, this);
            markPositionInexact();
            clientPositionChanged();
            return;
        }
        Vec3 codecBase = desyncClientPos;
        passengerPhysicalBox = null;
        riderPushBoxes = null;
        if (riderInterpolation != null) {
            if (tracker != null) tracker.stopRiderInterpolation(this);
            riderInterpolation = null;
        }
        oldPacketLocation = null;
        setPositionRaw(seat, clientPhysicalYaw, clientPhysicalPitch);
        markPositionInexact();
        if (!player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2)) {
            desyncClientPos = codecBase;
            seatedOffCodecBase = true;
        }
    }

    /**
     * Leaves a rider of the local player's riding trees on the seat it holds now, the one its last Entity#rideTick or
     * the handler's Entity#positionRider gave it. Entity#stopRiding keeps its InterpolationHandler: a path it still
     * follows stays, and its next tick shifts that path by the seat minus where its last step left it before stepping
     * (AbstractInterpolationHandler#adjustInterpolationTargetFromDeltas); an idle rider settles on the seat through
     * {@link #settleAtSeat}, and so does a shulker, whose handler is InterpolationHandler#NO_OP. A rider without that
     * seat keeps its position.
     */
    public void settleAtCommittedSeat(CultPlayer player) {
        if (riding == null || passengerPhysicalBox == null) return;
        if (riderInterpolation == null
                && type != EntityTypeIds.SHULKER
                && newPacketLocation != null
                && newPacketLocation.hasActiveInterpolationTarget()
                && newPacketLocation.getExactMovementLocation() != null) {
            blockEntityPhysicalBox = passengerPhysicalBox;
            passengerPhysicalBox = null;
            riderPushBoxes = null;
            clientPhysicalPosition = positionFromCollisionBox(blockEntityPhysicalBox, clientPhysicalPosition);
            clientPhysicalPositionExact = true;
            clientPositionChanged();
            return;
        }
        settleAtSeat(player, passengerPhysicalBox.copy());
    }

    public void setPositionRaw(SimpleCollisionBox box, float yaw, float pitch) {
        setPositionRaw(box, null, yaw, pitch);
    }

    /** {@link #setPositionRaw(SimpleCollisionBox, float, float)} at exactly {@code position}, the feet of {@code box}. */
    public void setPositionRaw(Vec3 position, SimpleCollisionBox box, float yaw, float pitch) {
        setPositionRaw(box, position, yaw, pitch);
    }

    private void setPositionRaw(SimpleCollisionBox box, @Nullable Vec3 position, float yaw, float pitch) {
        setPositionRaw(box, position);
        setClientPhysicalRotation(yaw, pitch);
        this.newPacketLocation.setCurrentAndTargetRotation(yaw, pitch);
    }

    /**
     * Entity#snapTo (Entity#moveTo before 1.21.5), which leaves the running interpolation in place: the entity sits at
     * {@code box} and its next step lerps on from there. From 1.21.5, InterpolationHandler#interpolate first shifts the
     * path it still follows by the jump from where its last step left the entity, where the shifted target is collision
     * free; a changed target arriving before that tick takes the snapped position as that reference, so nothing
     * shifts. Before 1.21.5, LivingEntity#aiStep lerps toward the unshifted lerp target. A path whose current location
     * is not exact is replaced by {@code box}.
     */
    public void snapTo(CultPlayer player, SimpleCollisionBox box, float yaw, float pitch) {
        if (runPhysicsPaths(() -> snapTo(player, box, yaw, pitch))) return;
        if (newPacketLocation == null
                || !newPacketLocation.hasActiveInterpolationTarget()
                || newPacketLocation.getExactMovementLocation() == null) {
            setPositionRaw(box, yaw, pitch);
            return;
        }
        Vec3 snappedPosition = positionFromCollisionBox(box);
        clientPhysicalPosition = snappedPosition;
        clientPhysicalPositionExact = true;
        setClientPhysicalRotation(yaw, pitch);
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5)) {
            // The path keeps the transform its last step left; the entity shows the snapped box until it next ticks.
            blockEntityPhysicalBox = box.copy();
        } else {
            newPacketLocation.setExactMovementLocation(box);
            newPacketLocation.setExactRotation(yaw, pitch);
        }
        desyncClientPos = snappedPosition;
        clientPositionChanged();
    }

    /**
     * Moves a root the client moves itself to {@code position}, whose box is {@code box}. A 26.3 path it still follows
     * keeps its steps and codec base, since ClientPacketListener#handleMoveVehicle alone cancels it; without one this
     * is {@link #setPositionRaw(Vec3, SimpleCollisionBox, float, float)}.
     */
    public void moveLocallyControlledRoot(Vec3 position, SimpleCollisionBox box, float yaw, float pitch) {
        if (!hasActiveLocalRootInterpolation()) {
            // Local travel's setPos preserves the Entity fields the following block-entity phase reads.
            var previousPass = blockEntityState;
            Vec3 codecBase = desyncClientPos;
            setPositionRaw(position, box, yaw, pitch);
            // Entity#move(SELF) never writes ClientPacketListener's relative-position codec.
            if (positionPlayer != null && !positionPlayer.isBedrockMovement()) {
                desyncClientPos = codecBase;
                seatedOffCodecBase = true;
            }
            blockEntityState = previousPass;
            return;
        }
        clientPhysicalPosition = position;
        clientPhysicalPositionExact = true;
        blockEntityPhysicalBox = box.copy();
        setClientPhysicalRotation(yaw, pitch);
        seatedOffCodecBase = positionPlayer != null && !positionPlayer.isBedrockMovement();
        clientPositionChanged();
    }

    public void setClientPhysicalRotation(float yaw, float pitch) {
        this.clientPhysicalYaw = yaw;
        this.clientPhysicalPitch = pitch;
        this.clientPhysicalYawCurrent = true;
        onClientRotationPlaced();
    }

    /** The yaw and pitch were set apart from an interpolation step. */
    protected void onClientRotationPlaced() {}

    private Vec3 positionFromCollisionBox(SimpleCollisionBox box) {
        return new Vec3((box.maxX - box.minX) / 2 + box.minX, box.minY, (box.maxZ - box.minZ) / 2 + box.minZ);
    }

    /** {@link #positionFromCollisionBox(SimpleCollisionBox)}, returning {@code previous} when it holds those bits. */
    private static Vec3 positionFromCollisionBox(SimpleCollisionBox box, @Nullable Vec3 previous) {
        return position((box.maxX - box.minX) / 2 + box.minX, box.minY, (box.maxZ - box.minZ) / 2 + box.minZ, previous);
    }

    /** A position with these coordinates: {@code previous} when it holds their bits. */
    private static Vec3 position(double x, double y, double z, @Nullable Vec3 previous) {
        if (previous != null
                && Double.doubleToRawLongBits(previous.x) == Double.doubleToRawLongBits(x)
                && Double.doubleToRawLongBits(previous.y) == Double.doubleToRawLongBits(y)
                && Double.doubleToRawLongBits(previous.z) == Double.doubleToRawLongBits(z)) {
            return previous;
        }
        return new Vec3(x, y, z);
    }

    /** {@code Entity#refreshDimensions}: the current, pending and seated positions take the entity's new dimensions. */
    public void refreshDimensions(CultPlayer player) {
        takeDirtyScale(player);
        if (runPhysicsPaths(() -> refreshDimensions(player))) return;
        float width = BoundingBoxSize.getWidth(player, this);
        float height = BoundingBoxSize.getHeight(player, this);
        newPacketLocation.resize(width, height);
        if (oldPacketLocation != null) oldPacketLocation.resize(width, height);
        if (passengerPhysicalBox != null) {
            Vec3 feet = positionFromCollisionBox(passengerPhysicalBox);
            passengerPhysicalBox = GetBoundingBox.getBoundingBoxFromPosAndSize(feet.x, feet.y, feet.z, width, height);
        }
        if (blockEntityPhysicalBox != null) {
            Vec3 feet = positionFromCollisionBox(blockEntityPhysicalBox);
            blockEntityPhysicalBox = GetBoundingBox.getBoundingBoxFromPosAndSize(feet.x, feet.y, feet.z, width, height);
        }
    }

    public SimpleCollisionBox getPossibleCollisionBoxes() {
        return getPossibleCollisionBoxes(new SimpleCollisionBox(), new SimpleCollisionBox());
    }

    /** The bounds of {@link #getPossibleCollisionBoxes()} in {@code out}; {@code scratch} must be distinct. */
    public SimpleCollisionBox getPossibleCollisionBoxes(SimpleCollisionBox out, SimpleCollisionBox scratch) {
        if (lazyRiderPosition()) return riderBounds(out, scratch);
        primaryCollisionBoxes(false, out, scratch);
        if (unbundledReachLocation != null)
            ReachInterpolationData.combineCollisionBox(
                    out, unbundledReachLocation.getPossibleLocationCombined(scratch), out);
        return out;
    }

    private SimpleCollisionBox primaryCollisionBoxes(
            boolean movement, SimpleCollisionBox out, SimpleCollisionBox scratch) {
        if (passengerPhysicalBox != null && riding != null) return out.set(passengerPhysicalBox);
        if (blockEntityPhysicalBox != null) return out.set(blockEntityPhysicalBox);
        if (movement) return interpolationMovementBounds(out, scratch);
        newPacketLocation.getPossibleLocationCombined(out);
        if (oldPacketLocation == null) return out;
        oldPacketLocation.getPossibleLocationCombined(scratch);
        return ReachInterpolationData.combineCollisionBox(scratch, out, out);
    }

    public SimpleCollisionBox getPossibleMovementCollisionBoxes() {
        return getPossibleMovementCollisionBoxes(new SimpleCollisionBox(), new SimpleCollisionBox());
    }

    /** The bounds of {@link #getPossibleMovementCollisionBoxes()} in {@code out}; {@code scratch} must be distinct. */
    public SimpleCollisionBox getPossibleMovementCollisionBoxes(SimpleCollisionBox out, SimpleCollisionBox scratch) {
        if (lazyRiderPosition()) return riderBounds(out, scratch);
        List<SimpleCollisionBox> view = tickPositionView();
        if (view != null) {
            out.set(view.getFirst());
            for (int i = 1; i < view.size(); i++) out.union(view.get(i));
            return out;
        }
        return primaryCollisionBoxes(true, out, scratch);
    }

    /**
     * The bounds of the movement boxes this entity held before the client tick in progress stepped it, whatever place
     * a pass reads from. {@code scratch} must be distinct from {@code out}. Allocates nothing.
     */
    public SimpleCollisionBox getMovementCollisionBoxesBeforeTick(SimpleCollisionBox out, SimpleCollisionBox scratch) {
        List<SimpleCollisionBox> before = beforeTickPositions();
        if (before != null) {
            out.set(movementBoxAt(scratch.set(before.getFirst())));
            for (int i = 1; i < before.size(); i++) out.union(movementBoxAt(scratch.set(before.get(i))));
            return out;
        }
        boolean reading = readingTickPositions;
        readingTickPositions = true;
        try {
            return getPossibleMovementCollisionBoxes(out, scratch);
        } finally {
            readingTickPositions = reading;
        }
    }

    private List<SimpleCollisionBox> beforeTickPositions() {
        return tickPositions == null || positionPlayer == null ? null : tickPositions.beforeThisTick(positionPlayer);
    }

    /**
     * Records {@code box} as a place the block-entity pass numbered {@code pass} left this untracked rider: off the seat
     * its vehicle gave it before that pass, until its next Entity#rideTick pushes and reseats it.
     */
    public void recordRiderPushBox(int pass, SimpleCollisionBox box) {
        if (riderPushBoxes == null) riderPushBoxes = new ArrayList<>(1);
        if (riderPushPass != pass) {
            riderPushBoxes.clear();
            riderPushPass = pass;
        }
        riderPushBoxes.add(box);
        if (tracker != null && riding != null && riderPushBoxes.size() == 1) tracker.onLazyRiderMoved(this, box);
    }

    /** The boxes {@link #recordRiderPushBox} recorded for block-entity pass {@code pass}, else null. Read only. */
    public @Nullable List<SimpleCollisionBox> riderPushBoxes(int pass) {
        return riderPushPass == pass && riderPushBoxes != null && !riderPushBoxes.isEmpty() ? riderPushBoxes : null;
    }

    /** {@code getPossibleMovementLocationCombined} of the new location, joined with the old one's when present. */
    private SimpleCollisionBox interpolationMovementBounds(SimpleCollisionBox out, SimpleCollisionBox scratch) {
        ReachInterpolationData current = newPacketLocation;
        ReachInterpolationData old = oldPacketLocation;
        if (movementBoundsValid
                && current.boundsStamp(this) == movementBoundsNewStamp
                && (old == null ? 0L : old.boundsStamp(this)) == movementBoundsOldStamp) {
            return out.set(
                    movementBoundsMinX,
                    movementBoundsMinY,
                    movementBoundsMinZ,
                    movementBoundsMaxX,
                    movementBoundsMaxY,
                    movementBoundsMaxZ,
                    movementBoundsFullBlock);
        }
        current.claimBoundsOwner(this);
        if (old != null) old.claimBoundsOwner(this);
        current.getPossibleMovementLocationCombined(out);
        if (old != null) {
            ReachInterpolationData.combineCollisionBox(old.getPossibleMovementLocationCombined(scratch), out, out);
        }
        movementBoundsMinX = out.minX;
        movementBoundsMinY = out.minY;
        movementBoundsMinZ = out.minZ;
        movementBoundsMaxX = out.maxX;
        movementBoundsMaxY = out.maxY;
        movementBoundsMaxZ = out.maxZ;
        movementBoundsFullBlock = out.isFullBlock();
        movementBoundsNewStamp = current.boundsStamp(this);
        movementBoundsOldStamp = old == null ? 0L : old.boundsStamp(this);
        movementBoundsValid = true;
        return out;
    }

    /** Drops the memo {@link #interpolationMovementBounds} keeps. */
    public void invalidateMovementBounds() {
        movementBoundsValid = false;
    }

    /** A stamp no snapshot this entity claimed before holds; never 0. */
    public long nextMovementBoundsStamp() {
        return ++movementBoundsStamps;
    }

    /**
     * Moves {@code box}, one of this entity's position boxes (minY at its position), onto its Java bounding box:
     * {@code AbstractWindCharge#makeBoundingBox} starts the box 0.15F below the position, and {@code AABB} orders the
     * corners, so a negative height spans below the position. Bedrock clients keep the position box. Readers of the
     * position itself (riding offsets, eye positions) use the position box.
     */
    public SimpleCollisionBox toBoundingBox(CultPlayer player, SimpleCollisionBox box) {
        if (player.isBedrockMovement()) return box;
        if (type == EntityTypeIds.WIND_CHARGE || type == EntityTypeIds.BREEZE_WIND_CHARGE) {
            box.offset(0, -0.15F, 0);
        }
        if (BoundingBoxSize.spansBelowPosition(player, this))
            box.offset(0, -BoundingBoxSize.getHeight(player, this), 0);
        return box;
    }

    /**
     * The movement box this entity has while it holds {@code positionBox}, one of its position boxes, written into it:
     * the box a position this entity's own candidates do not hold, such as a rider's seat, gives a reader.
     */
    public SimpleCollisionBox movementBoxAt(SimpleCollisionBox positionBox) {
        return positionBox;
    }

    public List<SimpleCollisionBox> getPossibleMovementCollisionBoxCandidates() {
        if (lazyRiderPosition()) {
            int count = tracker.riderPositionCount(this);
            List<SimpleCollisionBox> boxes = new ArrayList<>(count);
            for (int i = 0; i < count; i++) boxes.add(riderCandidate(i, new SimpleCollisionBox()));
            return boxes;
        }
        List<SimpleCollisionBox> view = tickPositionView();
        if (view != null) return tickPositions.shareable(view);
        if (passengerPhysicalBox != null && riding != null) return List.of(passengerPhysicalBox.copy());
        if (blockEntityPhysicalBox != null) return List.of(blockEntityPhysicalBox.copy());
        List<SimpleCollisionBox> candidates = new ArrayList<>();
        if (oldPacketLocation != null) {
            candidates.addAll(oldPacketLocation.getPossibleMovementLocations());
        }
        candidates.addAll(newPacketLocation.getPossibleMovementLocations());
        return candidates;
    }

    /**
     * The position boxes {@link #getPossibleMovementCollisionBoxCandidates()} build on, before entity-specific geometry
     * (a shulker's peek) moves their centre or feet. Readers of the position itself use these.
     */
    public List<SimpleCollisionBox> getPositionCollisionBoxCandidates() {
        return getPossibleMovementCollisionBoxCandidates();
    }

    /** The number of {@link #getPossibleMovementCollisionBoxCandidates()}. */
    public int possibleMovementCollisionBoxCandidateCount() {
        if (lazyRiderPosition()) return tracker.riderPositionCount(this);
        List<SimpleCollisionBox> view = tickPositionView();
        if (view != null) return view.size();
        if (passengerPhysicalBox != null && riding != null) return 1;
        if (blockEntityPhysicalBox != null) return 1;
        int count = newPacketLocation.possibleMovementLocationCount();
        if (oldPacketLocation != null) count += oldPacketLocation.possibleMovementLocationCount();
        return count;
    }

    /** Writes the {@code index}th of {@link #getPossibleMovementCollisionBoxCandidates()} into {@code out}. */
    public SimpleCollisionBox possibleMovementCollisionBoxCandidate(int index, SimpleCollisionBox out) {
        return positionCollisionBoxCandidate(index, out);
    }

    /** A position box before entity-specific geometry (for example a shulker's peek) moves its centre or feet. */
    public SimpleCollisionBox positionCollisionBoxCandidate(int index, SimpleCollisionBox out) {
        if (lazyRiderPosition()) return riderCandidate(index, out);
        List<SimpleCollisionBox> view = tickPositionView();
        if (view != null) return out.set(view.get(index));
        if (passengerPhysicalBox != null && riding != null) return out.set(passengerPhysicalBox);
        if (blockEntityPhysicalBox != null) return out.set(blockEntityPhysicalBox);
        if (oldPacketLocation != null) {
            int old = oldPacketLocation.possibleMovementLocationCount();
            if (index < old) return oldPacketLocation.possibleMovementLocation(index, out);
            index -= old;
        }
        return newPacketLocation.possibleMovementLocation(index, out);
    }

    /** Entity data, which the client has applied once it answers provenAt. */
    public void onData(int provenAt) {
        dataProvenAt = Math.max(dataProvenAt, provenAt);
    }

    /** The discrete client positions have proven paths; readers enumerate pending avatar dimensions separately. */
    public boolean hasProvenMovementCandidates(int received) {
        return received >= dataProvenAt && !hasInexactPosition();
    }

    public SimpleCollisionBox getExactMovementCollisionBox() {
        if (lazyRiderPosition()) {
            return tracker.riderPositionCount(this) == 1 ? riderCandidate(0, new SimpleCollisionBox()) : null;
        }
        List<SimpleCollisionBox> view = tickPositionView();
        if (view != null) return view.size() == 1 ? view.getFirst().copy() : null;
        if (passengerPhysicalBox != null && riding != null) return passengerPhysicalBox.copy();
        if (blockEntityPhysicalBox != null) return blockEntityPhysicalBox.copy();
        if (newPacketLocation == null || oldPacketLocation != null) {
            return null;
        }

        List<SimpleCollisionBox> locations = newPacketLocation.getPossibleMovementLocations();
        return locations.size() == 1 ? locations.getFirst() : null;
    }

    /**
     * The one compensated box collision readers meet at their client-tick position. A bundled update's proof fixes its
     * interpolation state, and ClientTickPositions supplies the side of its tick being read. While the position is not
     * proven exact, they meet the newest candidate; reach bounds and stale physical positions never substitute for it.
     */
    public SimpleCollisionBox getClientMovementCollisionBox() {
        SimpleCollisionBox exact = getExactMovementCollisionBox();
        if (exact != null) return exact;
        return possibleMovementCollisionBoxCandidate(
                possibleMovementCollisionBoxCandidateCount() - 1, new SimpleCollisionBox());
    }

    /**
     * {@link #getClientMovementCollisionBox()} before entity-specific geometry, such as a shulker's peek, moves its
     * centre or feet: where Entity#position() is.
     */
    public SimpleCollisionBox getClientPositionBox() {
        return getClientMovementCollisionBox();
    }

    /**
     * The bounds of {@link #getPositionCollisionBoxCandidates()}, the places Entity#position() may hold, which
     * Entity#positionRider seats this entity's passengers from. {@code scratch} must be distinct from {@code out}.
     */
    public SimpleCollisionBox getPossiblePositionBoxes(SimpleCollisionBox out, SimpleCollisionBox scratch) {
        return getPossibleMovementCollisionBoxes(out, scratch);
    }

    public SimpleCollisionBox getPossiblePositionBoxes() {
        return getPossiblePositionBoxes(new SimpleCollisionBox(), new SimpleCollisionBox());
    }

    /** {@link CompensatedWorld#isClientEntityTickingChunk} of chunk {@code x}, {@code z}. */
    public boolean isInClientTickingChunk(CompensatedWorld world, int x, int z) {
        long version = world.clientEntityTickingVersion();
        if (version < 0) return world.isClientEntityTickingChunk(x, z);
        if (version != tickingChunkVersion || x != tickingChunkX || z != tickingChunkZ || world != tickingChunkWorld) {
            inTickingChunk = world.isClientEntityTickingChunk(x, z);
            tickingChunkWorld = world;
            tickingChunkX = x;
            tickingChunkZ = z;
            tickingChunkVersion = version;
        }
        return inTickingChunk;
    }

    public long getClientTickOrder() {
        return clientTickOrder;
    }

    /** Whether {@code world} holds the chunk column containing {@code position}. */
    public boolean isInLoadedChunk(CompensatedWorld world, Vec3 position) {
        long epoch = world.chunkEpoch();
        if (position != loadedChunkPosition || world != loadedChunkWorld || epoch != loadedChunkEpoch) {
            loadedChunk = world.isChunkLoaded(CultMath.floor(position.x) >> 4, CultMath.floor(position.z) >> 4);
            loadedChunkPosition = position;
            loadedChunkWorld = world;
            loadedChunkEpoch = epoch;
        }
        return loadedChunk;
    }

    public void setClientTickOrder(long clientTickOrder) {
        this.clientTickOrder = clientTickOrder;
    }

    public PacketEntity getRiding() {
        return riding;
    }

    /**
     * Records the mount that just put this entity on {@link #riding}: one from riding nothing makes {@code clientTick}
     * its first ride tick, in which it is still where Entity#startRiding found it; any other keeps its last seat.
     */
    public void onMounted(boolean fromRidingNothing, int clientTick) {
        firstRideTick = fromRidingNothing ? clientTick : Integer.MIN_VALUE;
    }

    /**
     * Whether {@code clientTick} is this rider's first Entity#rideTick since it mounted from riding nothing: that tick's
     * LivingEntity#tick runs before Entity#positionRider seats it, from where it stood when it mounted.
     */
    public boolean ridesFirstTickFromItsMount(int clientTick) {
        return riding != null && firstRideTick == clientTick;
    }

    public void addPotionEffect(MovementEffect effect, int amplifier) {
        if (potionsMap == null) {
            potionsMap = new HashMap<>();
        }
        potionsMap.put(effect, amplifier);
    }

    public void removePotionEffect(MovementEffect effect) {
        if (potionsMap == null) return;
        potionsMap.remove(effect);
    }
}
