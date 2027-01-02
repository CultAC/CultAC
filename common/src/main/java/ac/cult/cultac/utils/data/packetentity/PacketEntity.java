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
import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.network.packet.PacketCodecUtil;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.BoatData;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.data.ReachInterpolationData;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.RootVehicleInterpolationCollision;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.DoubleUnaryOperator;
import lombok.Getter;
import org.jetbrains.annotations.Nullable;

// You may not copy this check unless your anticheat is licensed under GPL
public class PacketEntity {
    private static final EntityPose[] POSES = EntityPose.values();
    // Teleport distance at which a Bedrock client places a remote player instead of lerping it.
    private static final double BEDROCK_SNAP_DISTANCE_SQUARED = 0.25D;

    public long bedrockRuntimeId = -1;
    // Final Bedrock wire attributes, retained even before this actor is locally controlled.
    public ac.cult.cultac.bedrock.prediction.state.BedrockActorAttributes bedrockAttributes =
            ac.cult.cultac.bedrock.prediction.state.BedrockActorAttributes.EMPTY;
    // How far above the feet the actor's Bedrock packet position is: the eye height for a player.
    public float bedrockPositionOffset;
    // Whether the last move a Bedrock client handled for this actor set onGround.
    private boolean bedrockMoveOnGround;
    // Whether the Bedrock client has the RESTING flag for this actor.
    private boolean bedrockResting;
    // After a Bedrock lerp step the y the next step starts from may differ from the shown box's (see
    // bedrockStoredFeet). That y, in the client's frame on the packet position, while the actor is still shown at
    // bedrockBaseFrom.
    private Vec3 bedrockBaseFrom;
    private float bedrockBaseY;
    // The box size and scale Geyser last sent this actor (WIDTH, HEIGHT, SCALE) that the client has applied: a Bedrock
    // client's actor box is width and height times scale, a player's following its pose. NaN until known.
    public float bedrockWidth = Float.NaN;
    public float bedrockHeight = Float.NaN;
    public float bedrockScale = 1.0F;
    public ac.cult.cultac.bedrock.prediction.integration.BedrockVehiclePredictionState bedrockPrediction;
    public ac.cult.cultac.bedrock.prediction.state.BedrockBoatProperties bedrockBoat;
    public Vec3 desyncClientPos;

    public final int type;
    private final boolean living;
    // AntiStutter and Interpolation Fix give a living entity LinearInterpolationHandler when it is created.
    private boolean linearInterpolationHandler;
    // 1.21.11 to 26.2 run a living entity's InterpolationHandler from LivingEntity#aiStep, before its travel, and a
    // boat's from AbstractBoat#tick, before floatBoat, also while its rider controls it.
    private boolean aiStepInterpolationHandler;
    private final boolean boat;
    private final boolean minecart;
    private final boolean happyGhast;

    public PacketEntity riding;
    // The counted client tick whose Entity#rideTick is this rider's first since it mounted from riding nothing.
    private int firstRideTick = Integer.MIN_VALUE;
    // The InterpolationHandler of this rider; null when unmodelled.
    public @Nullable RiderInterpolation riderInterpolation;
    /** Where this rider stays until the next Entity#rideTick below its vehicle; null while its vehicle seats it. */
    public @Nullable HeldSeat heldSeat;
    // A minecart-relative shape from set_passengers, never a simulated rider position.
    public @Nullable SimpleCollisionBox cartBoatShape;
    // Mutated only through mount and eject, which keep the tracker's passenger count.
    public final List<PacketEntity> passengers = new ArrayList<>(0);
    // The tracker whose entityMap holds this entity; null while untracked.
    private @Nullable CompensatedEntities tracker;
    public boolean isDead = false;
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
    /** LivingEntity#getScale: the scale attribute's value. */
    public float scale = 1.0f;
    /** The largest scale Entity#refreshDimensions may have last sized the client's entity at. */
    public float dimensionScale = 1.0f;
    // The least such scale, below dimensionScale only while the client's ticks are unknown.
    private float leastDimensionScale = 1.0f;
    // A display's teleport_duration, which Display#onSyncedDataUpdated makes its handler's step count.
    private int displayTeleportDuration;
    // The poses actionPose replaced, as bits by ordinal, while the client may not have handled the replacements.
    private int replacedPoses;
    // The transaction whose answer proves the client applied every replacement.
    private int sizeProvenAt = Integer.MIN_VALUE;
    // The transaction whose answer proves the client applied the last entity data.
    private int dataProvenAt = Integer.MIN_VALUE;
    public boolean onGround = false;
    public Vec3 deltaMovement = Vec3.ZERO;
    // Delta movement as it would be were the local player's pushes refused by EntitySelector#pushableBy's team rules;
    // valid while deltaMovement is still pushedDeltaMovement.
    private @Nullable Vec3 unpushedDeltaMovement;
    private @Nullable Vec3 pushedDeltaMovement;
    public Vec3 clientPhysicalPosition;
    public boolean clientPhysicalPositionExact = true;
    /**
     * Whether the client has handled no server move of this root since the last client tick that steered it.
     * ClientPacketListener#handleMoveEntity moves no root the client steers, it only takes the codec base along.
     */
    public boolean leftWhereSteered;
    public float clientPhysicalYaw = 0.0F;
    // Whether clientPhysicalYaw is the yaw LinearInterpolationHandler#interpolate gave the client's entity.
    public boolean clientPhysicalYawCurrent = true;
    public float clientPhysicalPitch = 0.0F;

    public ReachInterpolationData oldPacketLocation;
    public ReachInterpolationData newPacketLocation;
    // Set by an unproven receipt, fold, teleport, far sync, seat placement or uncertain vehicle; holds for life.
    private boolean trackedPositionInexact;
    private long clientTickOrder = Long.MAX_VALUE;
    // Reused: valid only until the client tick that computed it applies it.
    private SimpleCollisionBox exactAfterClientTickBox;
    // The lerped position exactAfterClientTickBox is built from, when the interpolation steps from the physical one.
    private boolean hasExactAfterClientTickPosition;
    private double exactAfterClientTickX, exactAfterClientTickY, exactAfterClientTickZ;
    private Vec3 exactAfterClientTickPosition;
    // Holds the current interpolation location only while carrying the target reads its position.
    private SimpleCollisionBox carryLocationBox;
    private SimpleCollisionBox oldLocationBox;
    private @Nullable ReachInterpolationData settledInterpolation;
    // True only while settledInterpolation is settled; that state names this entity its settled owner.
    private boolean settledFlag;
    private boolean aiStepInterpolating;
    // The constructor's zero-distance path: Entity#recreateFromPacket snaps the entity, so no handler steps it.
    private @Nullable ReachInterpolationData spawnInterpolation;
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
    public BoatEntityStatus boatStatus = null;
    // AbstractBoat#deltaRotation of this boat as the player's control moved to another boat.
    public float boatDeltaRotation;
    // AbstractBoat#setInput's keys, written only by the local player's LocalPlayer#rideTick.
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
        Vec3 spawnPosition = new Vec3(x, y, z);
        this.desyncClientPos = spawnPosition;
        this.clientPhysicalPosition = spawnPosition;
        this.linearInterpolationHandler = living
                && type != EntityTypeIds.SHULKER
                && !cultPlayer.isBedrockMovement()
                && cultPlayer.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)
                && cultPlayer.interpolationOptIn.linearForNewEntities();
        this.aiStepInterpolationHandler = (living && type != EntityTypeIds.SHULKER || boat)
                && !cultPlayer.isBedrockMovement()
                && cultPlayer.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && cultPlayer.getClientVersion().isOlderThan(ClientVersion.V_26_3);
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
                        this)
                .atRest();
        this.spawnInterpolation = this.newPacketLocation;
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

    /** Whether this entity's 1.21.11 to 26.2 InterpolationHandler steps it before its own travel. */
    public boolean usesAiStepInterpolationHandler() {
        return aiStepInterpolationHandler;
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
        twin.dimensionScale = dimensionScale;
        twin.leastDimensionScale = leastDimensionScale;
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
                        this)
                .atRest();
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

    /** The delta movement the entity holds had the local player's pushes on it been refused by team rules. */
    public Vec3 unpushedDeltaMovement() {
        return unpushedDeltaMovement != null && deltaMovement == pushedDeltaMovement
                ? unpushedDeltaMovement
                : deltaMovement;
    }

    /** Sets the delta movement to {@code pushed}, and to {@code unpushed} where team rules refuse the pushes. */
    public void setPushedDeltaMovement(Vec3 pushed, Vec3 unpushed) {
        deltaMovement = pushed;
        boolean differs = !pushed.equals(unpushed);
        pushedDeltaMovement = differs ? pushed : null;
        unpushedDeltaMovement = differs ? unpushed : null;
    }

    /** The type test a push or collision with the player applies before any position or riding test. */
    public boolean mayPushOrCollide() {
        boolean hardCollidingEntity = boat || minecart || type == EntityTypeIds.STRIDER || happyGhast;
        // Players can push living entities. Some entities also provide
        // hard movement collision boxes that Bedrock consumes as geometry.
        // The one exemption to a living entity is an armor stand (matters due to plugins sending them)
        return !(!living && !hardCollidingEntity || type == EntityTypeIds.ARMOR_STAND);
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
        applyEntityPositionUpdate(relative, hasPos, relX, relY, relZ);
        if (desyncClientPos == null) {
            return;
        }

        float targetYaw = interpolationTargetYaw(hasYaw, yaw);
        float targetPitch = interpolationTargetPitch(hasPitch, pitch);
        Vec3 target = hasPos ? desyncClientPos : rotationOnlyTarget(player);
        if (matchesActiveInterpolationTarget(target.x, target.y, target.z, targetYaw, targetPitch)) {
            return;
        }

        boolean placed = placedAtPacketPosition(player);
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
                        targetPitch),
                false);
    }

    /**
     * Cult takes a Bedrock move to {@code feet} as handled from now on, and certainly once {@link #onSecondTransaction}
     * runs: a lerp over three ticks from where the actor is shown, restarting the count even toward the same target. A
     * forced local move places the actor, and so does a remote player's teleport at least half a block from where it is
     * shown, or a move into a chunk the client has not loaded. The bridge writes a marker between two moves of one
     * actor, so the earlier is settled before the later begins; should two still begin together, the position before
     * the first stays possible until they are settled.
     */
    public void beginBedrockMove(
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
        if (clientPhysicalPositionExact && bedrockBaseFrom != null && clientPhysicalPosition == bedrockBaseFrom) {
            // The lerp starts from its start position, which a raised step left above the box still shown.
            double rise = (bedrockBaseY - bedrockPositionOffset) - clientPhysicalPosition.y;
            start = start.copy();
            start.minY += rise;
            start.maxY += rise;
        }
        // A remote player moved into a chunk the client has not loaded is placed there, whatever the move's mode.
        boolean unloadedTarget = isAvatar()
                && !player.compensatedWorld.isChunkLoaded(CultMath.floor(feet.x) >> 4, CultMath.floor(feet.z) >> 4);
        SimpleCollisionBox target =
                forcedLocal || unloadedTarget || teleport && isAvatar() ? packetPositionBox(player) : null;
        boolean placed = forcedLocal || unloadedTarget;
        if (!placed && teleport && isAvatar()) {
            if (nearestFeetDistanceSqr(start, target) >= BEDROCK_SNAP_DISTANCE_SQUARED) {
                placed = true;
            } else if (farthestFeetDistanceSqr(start, target) >= BEDROCK_SNAP_DISTANCE_SQUARED) {
                // Snapped or lerping: a lerp from the union passes through both.
                ReachInterpolationData.combineCollisionBox(start, target, start);
            }
        }
        if (placed) {
            // The move places the actor: it is at the target from the tick the client handles the move, and a later
            // move lerps from there. Geyser follows a remote player's teleport with the same position as a normal move.
            ReachInterpolationData snapped = new ReachInterpolationData(target);
            snapped.setCurrentAndTargetRotation(yaw, pitch);
            replaceInterpolation(snapped, true);
            clientPhysicalPosition = feet;
            clientPhysicalPositionExact = true;
            setClientPhysicalRotation(yaw, pitch);
            return;
        }
        DoubleUnaryOperator storedFeet = newPacketLocation == null ? null : newPacketLocation.bedrockStoredFeet();
        replaceInterpolation(
                nextInterpolation(
                        player, start, feet.x, feet.y, feet.z, clientPhysicalYaw, clientPhysicalPitch, yaw, pitch),
                true);
        // The new lerp starts from the position the last step left for it.
        newPacketLocation.dueBedrockStoredFeet(storedFeet);
    }

    // Per axis, the feet of a box from shown, the same size as target, lie between these offsets from target's feet.
    private static double nearestFeetDistanceSqr(SimpleCollisionBox shown, SimpleCollisionBox target) {
        return square(nearest(shown.minX - target.minX, shown.maxX - target.maxX))
                + square(nearest(shown.minY - target.minY, shown.maxY - target.maxY))
                + square(nearest(shown.minZ - target.minZ, shown.maxZ - target.maxZ));
    }

    private static double farthestFeetDistanceSqr(SimpleCollisionBox shown, SimpleCollisionBox target) {
        return square(Math.max(Math.abs(shown.minX - target.minX), Math.abs(shown.maxX - target.maxX)))
                + square(Math.max(Math.abs(shown.minY - target.minY), Math.abs(shown.maxY - target.maxY)))
                + square(Math.max(Math.abs(shown.minZ - target.minZ), Math.abs(shown.maxZ - target.maxZ)));
    }

    private static double nearest(double low, double high) {
        if (low <= 0.0D && high >= 0.0D) return 0.0D;
        return Math.min(Math.abs(low), Math.abs(high));
    }

    private static double square(double value) {
        return value * value;
    }

    /**
     * Makes {@code next} the interpolation toward the packet position. The one it replaces stays possible until
     * {@link #onSecondTransaction}; with {@code keepUnsettled}, so does an older one not settled yet.
     */
    private void replaceInterpolation(ReachInterpolationData next, boolean keepUnsettled) {
        ReachInterpolationData dropped;
        if (keepUnsettled && oldPacketLocation != null) {
            dropped = newPacketLocation;
        } else {
            dropped = oldPacketLocation;
            this.oldPacketLocation = newPacketLocation;
        }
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
        if (hasPosition) desyncClientPos = path.endPosition();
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
                            this)
                    .atRest();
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
     * Where a packet without a position interpolates this entity. On 1.21.11, 26.1 and 26.2,
     * ClientPacketListener#handleMoveEntity takes InterpolationHandler#position: the running target, else the entity's
     * position. A far sync's Entity#snapTo moves the codec base without ending that interpolation, so the two differ
     * until it ends. 26.3 takes the running target too, through AbstractInterpolationHandler#interpolateTo, which
     * onPositionPath models for stepped paths without this method. Only these three are modelled here: they are the
     * InterpolationHandler clients whose ClientPacketListener this rule is verified on. Every other client takes the
     * codec base, which equals the running target or a finished interpolation's end unless a snap moved it.
     */
    private Vec3 rotationOnlyTarget(CultPlayer player) {
        ClientVersion version = player.getClientVersion();
        if (player.isBedrockMovement()
                || version.isOlderThan(ClientVersion.V_1_21_11)
                || version.isNewerThanOrEquals(ClientVersion.V_26_3)) {
            return desyncClientPos;
        }
        ReachInterpolationData target = newPacketLocation;
        if (target == null || !target.hasActiveInterpolationTarget()) return clientPhysicalPosition;
        return target.targetCenterX() == desyncClientPos.x
                        && target.targetMinY() == desyncClientPos.y
                        && target.targetCenterZ() == desyncClientPos.z
                ? desyncClientPos
                : target.targetPosition();
    }

    private void applyEntityPositionUpdate(boolean relative, boolean hasPos, double relX, double relY, double relZ) {
        if (!hasPos) {
            return;
        }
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
        if (hasPos) {
            if (relative) {
                desyncClientPos = PacketCodecUtil.decodeRelativeEntityPosition(desyncClientPos, relX, relY, relZ);
            } else {
                desyncClientPos = new Vec3(relX, relY, relZ);
            }
        }

        if (desyncClientPos == null) {
            return;
        }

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
        if (matchesActiveInterpolationTarget(target.x, target.y, target.z, targetYaw, targetPitch)) {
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
                && Float.compare(newPacketLocation.getTargetYaw(), yaw) == 0
                && Float.compare(newPacketLocation.getTargetPitch(), pitch) == 0;
    }

    private boolean matchesPosition(Vec3 position, double x, double y, double z) {
        return matchesCoordinate(position.x, x) && matchesCoordinate(position.y, y) && matchesCoordinate(position.z, z);
    }

    private boolean matchesCoordinate(double expected, double actual) {
        double tolerance = Math.max(Math.ulp(expected), Math.ulp(actual)) * 8.0D;
        return Math.abs(expected - actual) <= tolerance;
    }

    private boolean hasExactActiveInterpolationTarget() {
        return newPacketLocation != null
                && !holdsSpawnLocation()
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
    private boolean skipsInterpolation(CultPlayer player) {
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

    // Remove the possibility of the old packet location
    public void onSecondTransaction() {
        ReachInterpolationData dropped = oldPacketLocation;
        this.oldPacketLocation = null;
        recycleInterpolation(dropped);
    }

    /**
     * Keeps a snapshot that no field references any more for {@link #nextInterpolation} or, when finished,
     * {@link #nextFinishedInterpolation} to restart.
     */
    private void recycleInterpolation(@Nullable ReachInterpolationData dropped) {
        if (dropped == null || dropped.usesSteppedInterpolation()) return;
        if (dropped == newPacketLocation || dropped == oldPacketLocation) return;
        if (dropped == settledInterpolation) {
            settledInterpolation = null;
            settledFlag = false;
        }
        if (dropped == spawnInterpolation) spawnInterpolation = null;
        if (this instanceof PacketEntityPlayer remote && dropped == remote.pistonPath) remote.pistonPath = null;
        if (dropped.isFinished()) spareFinishedInterpolation = dropped;
        else spareInterpolation = dropped;
    }

    /** {@code new ReachInterpolationData(box)}, resetting the spare finished snapshot when there is one. */
    private ReachInterpolationData nextFinishedInterpolation(SimpleCollisionBox box) {
        ReachInterpolationData spare = spareFinishedInterpolation;
        spareFinishedInterpolation = null;
        // The constructor stores no Bedrock feet, and resetFinished keeps them.
        if (spare != null && spare.bedrockStoredFeet() == null && spare.resetFinished(box)) {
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
                && spare.restart(
                        player, startingLocation, x, y, z, currentYaw, currentPitch, targetYaw, targetPitch, this)) {
            return spare;
        }
        return ReachInterpolationData.takingStart(
                player, startingLocation.copy(), x, y, z, currentYaw, currentPitch, targetYaw, targetPitch, this);
    }

    /** Entity data replacing the pose, which the client has applied once it answers provenAt. */
    public void onPose(EntityPose pose, int provenAt) {
        if (pose == actionPose) return;
        replacedPoses |= 1 << actionPose.ordinal();
        actionPose = pose;
        sizeProvenAt = Math.max(sizeProvenAt, provenAt);
    }

    /** A handled attribute update of the scale, which sizes the entity at its next {@link #refreshDimensions}. */
    public void onScale(float scale) {
        this.scale = sanitizeScale(scale);
    }

    /** Whether the entity's next client tick refreshes its dimensions for a changed scale. */
    public boolean isResizing() {
        return scale != dimensionScale || leastDimensionScale != dimensionScale;
    }

    /** Sizes the entity for a client that may or may not have ticked since it handled the scale. */
    public void mayHaveResized(CultPlayer player) {
        leastDimensionScale = Math.min(leastDimensionScale, scale);
        if (scale <= dimensionScale) return;
        dimensionScale = scale;
        resizeBoxes(player);
    }

    /** {@code box}, one of this entity's boxes, with the size it has at {@code scale}. */
    public SimpleCollisionBox atScale(CultPlayer player, SimpleCollisionBox box, float scale) {
        if (scale == dimensionScale) return box;
        double growth = (double) scale / dimensionScale - 1.0D;
        double side = BoundingBoxSize.getWidth(player, this) * growth / 2.0D;
        box.minX -= side;
        box.minZ -= side;
        box.maxX += side;
        box.maxZ += side;
        box.maxY += BoundingBoxSize.getHeight(player, this) * growth;
        return box;
    }

    /** LivingEntity#sanitizeScale of the scale attribute, which LivingEntity#getScale returns. */
    protected float sanitizeScale(float scale) {
        return scale;
    }

    /** The client answered this transaction: once it proves every replacement, it shows only the current size. */
    public void onSizeHandled(int transaction) {
        if (transaction < sizeProvenAt) return;
        replacedPoses = 0;
    }

    /** The least scale the client may show. */
    public float leastScale() {
        return leastDimensionScale;
    }

    /** Whether Avatar#POSES sizes the entity by its pose. */
    public boolean isAvatar() {
        return type == EntityTypeIds.PLAYER || EntityTypeUtil.isType(type, "mannequin");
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
    public void onMovement(CultPlayer player, boolean tickingReliably) {
        ReachInterpolationData interpolation = newPacketLocation;
        Vec3 physicalBefore = clientPhysicalPosition;
        boolean idleProbe = false;
        if (oldPacketLocation == null
                && interpolation != null
                && clientPhysicalPositionExact
                && !player.isBedrockMovement()) {
            // A settled state with the inputs it settled on makes this tick a no-op.
            if (interpolation == settledInterpolation
                    && physicalBefore == settledPhysicalPosition
                    && settledFlag) return;
            idleProbe = interpolation.beginIdleProbe();
        }
        stepInterpolation(player, tickingReliably);

        if (player.isBedrockMovement() && isBoat() && bedrockPrediction != null) {
            ac.cult.cultac.bedrock.prediction.integration.BedrockVehiclePredictionState.rebase(
                    this, player.getSetbackTeleportUtil().bedrockTeleports().getActiveBedrockCoordinateFrame());
        }

        // Handle uncertainty of second transaction spanning over multiple ticks
        if (oldPacketLocation != null) {
            if (player.isBedrockMovement()) oldPacketLocation.rebaseBedrock(BoundingBoxSize.getHeight(player, this));
            oldPacketLocation.tickMovement(true, tickingReliably);
            if (player.isBedrockMovement()) {
                oldPacketLocation.dueBedrockStoredFeet(
                        bedrockStoredFeet(player, oldPacketLocation.bedrockStepsLeft() > 0));
            }
            widenStartingLocationByOldLocation();
        }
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

    /** Bat#isResting: the resting flag of the metadata the client has applied for a bat. */
    public boolean batResting;

    /**
     * Bat#tick's end for a resting bat, which hangs it from the block above its feet's cell whatever its interpolation
     * step left. The next InterpolationHandler#interpolate carries that move into its target.
     */
    public void hangRestingBat(CultPlayer player) {
        if (!batResting || !clientPhysicalPositionExact) return;
        double y = Math.floor(clientPhysicalPosition.y) + 1.0D - (double) BoundingBoxSize.getHeight(player, this);
        if (y != clientPhysicalPosition.y) {
            clientPhysicalPosition = new Vec3(clientPhysicalPosition.x, y, clientPhysicalPosition.z);
        }
    }

    /** What {@link ItemSteeredRootStates} keeps of a root: where it is, its path and what its own tick starts from. */
    record RootState(
            Vec3 position,
            boolean exact,
            float yaw,
            boolean yawCurrent,
            float pitch,
            Vec3 packetPosition,
            boolean onGround,
            Vec3 deltaMovement,
            ReachInterpolationData path,
            @Nullable ReachInterpolationData oldPath,
            boolean spawnPath,
            boolean aiStepInterpolating) {
        boolean sameAs(RootState other) {
            return position.equals(other.position)
                    && onGround == other.onGround
                    && deltaMovement.equals(other.deltaMovement)
                    && path.leadsAs(other.path);
        }
    }

    RootState captureRootState() {
        return new RootState(
                clientPhysicalPosition,
                clientPhysicalPositionExact,
                clientPhysicalYaw,
                clientPhysicalYawCurrent,
                clientPhysicalPitch,
                desyncClientPos,
                onGround,
                deltaMovement,
                newPacketLocation.copy(),
                oldPacketLocation == null ? null : oldPacketLocation.copy(),
                holdsSpawnLocation(),
                aiStepInterpolating);
    }

    /** All of {@code state} but the ground, which CompensatedVehicleState#setServerGround sets. */
    void restoreRootState(RootState state) {
        clientPhysicalPosition = state.position();
        clientPhysicalPositionExact = state.exact();
        clientPhysicalYaw = state.yaw();
        clientPhysicalYawCurrent = state.yawCurrent();
        clientPhysicalPitch = state.pitch();
        desyncClientPos = state.packetPosition();
        deltaMovement = state.deltaMovement();
        newPacketLocation = state.path().copy();
        oldPacketLocation = state.oldPath() == null ? null : state.oldPath().copy();
        if (state.spawnPath()) spawnInterpolation = newPacketLocation;
        aiStepInterpolating = state.aiStepInterpolating();
        settledFlag = false;
        settledInterpolation = null;
        snappedPhysicalBox = null;
        movementBoundsValid = false;
    }

    /** {@code data} stopped being settled. */
    public void settledCleared(ReachInterpolationData data) {
        if (data == settledInterpolation) settledFlag = false;
    }

    private void stepInterpolation(CultPlayer player, boolean tickingReliably) {
        snappedPhysicalBox = null;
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
            hasExactAfterClientTickPosition = true;
            exactAfterClientTickX = clientPhysicalPosition.x;
            exactAfterClientTickY = clientPhysicalPosition.y;
            exactAfterClientTickZ = clientPhysicalPosition.z;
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
        newPacketLocation.tickMovement(oldPacketLocation == null, tickingReliably);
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
        } else if (hasExactAfterClientTickPosition) {
            clientPhysicalPosition = exactAfterClientTickPosition != null
                    ? exactAfterClientTickPosition
                    : position(
                            exactAfterClientTickX,
                            exactAfterClientTickY,
                            exactAfterClientTickZ,
                            clientPhysicalPosition);
            clientPhysicalPositionExact = true;
            // With no position change the start position, and the base held for it, stay as they were.
            if (player.isBedrockMovement() && !keptShown) storeBedrockBase(player, bedrockStepsBefore > 1);
        } else if (exactAfterClientTick != null) {
            clientPhysicalPosition = positionFromCollisionBox(exactAfterClientTick, clientPhysicalPosition);
            clientPhysicalPositionExact = true;
            if (player.isBedrockMovement()) storeBedrockBase(player, bedrockStepsBefore > 1);
        } else {
            clientPhysicalPositionExact = false;
            // Which start position the next lerp has is no longer known.
            bedrockBaseFrom = null;
        }
    }

    /**
     * Entity#commonTick for the root of a client tick's ServerboundMoveVehiclePacket, whether or not the server accepts
     * that packet: InterpolationHandler#interpolate advances the server path the root still follows before
     * LivingEntity#aiStep reaches travelRidden. Covers 26.3's stepped interpolation and LinearInterpolationHandler.
     */
    public void interpolateBeforeLocalTravel(CultPlayer player) {
        if (!hasActiveLocalRootInterpolation()) {
            return;
        }
        stepInterpolation(player, true);
        if (oldPacketLocation != null) {
            oldPacketLocation.tickMovement(true, true);
            widenStartingLocationByOldLocation();
        }
        // AbstractBoat#controlBoat turns the yaw this step leaves.
        if (boat && this == player.compensatedEntities.getSelf().getRiding()) {
            player.boatYawBeforeTurn = clientPhysicalYawCurrent ? clientPhysicalYaw : Float.NaN;
        }
    }

    /** Whether the packet location is the one the spawn set: Entity#recreateFromPacket snaps there, with no path. */
    public boolean holdsSpawnLocation() {
        return newPacketLocation != null && newPacketLocation == spawnInterpolation;
    }

    protected boolean hasActiveLocalRootInterpolation() {
        return hasActiveSteppedInterpolation()
                || ((boat || linearInterpolationHandler)
                        && newPacketLocation != null
                        && newPacketLocation.followsInterpolationHandler()
                        && !holdsSpawnLocation()
                        && newPacketLocation.hasActiveInterpolationTarget())
                || hasActiveAiStepInterpolation();
    }

    /** Takes, before this client tick's interpolation step, whether that step is still ahead. */
    public void recordAiStepInterpolation() {
        // A settled interpolation has no active target, so this would write the values the fields hold.
        if (settledFlag
                && newPacketLocation == settledInterpolation
                && !aiStepInterpolating
                && (spawnInterpolation == null || spawnInterpolation == newPacketLocation)) return;
        if (newPacketLocation != spawnInterpolation && oldPacketLocation != spawnInterpolation) {
            spawnInterpolation = null;
        }
        aiStepInterpolating = newPacketLocation != null
                && newPacketLocation != spawnInterpolation
                && newPacketLocation.hasActiveInterpolationTarget();
    }

    /**
     * Whether LivingEntity#aiStep through 26.2 entered its interpolation branch in the last recorded client tick: it
     * tests InterpolationHandler#hasActiveInterpolation before the step, so the tick of the last step counts.
     */
    public boolean aiStepInterpolatedBeforeStep() {
        return aiStepInterpolating;
    }

    /**
     * Whether a 1.21.11 to 26.2 living entity or boat still lerps to its target from a known step:
     * InterpolationHandler#interpolate moves it one step from its position before LivingEntity#travel, or before
     * AbstractBoat#tick floats and moves it.
     */
    public boolean hasActiveAiStepInterpolation() {
        return aiStepInterpolationHandler
                && oldPacketLocation == null
                && newPacketLocation != null
                && !holdsSpawnLocation()
                && !newPacketLocation.usesSteppedInterpolation()
                && newPacketLocation.interpolatesFromPhysicalAfterClientTick();
    }

    private boolean hasActiveSteppedInterpolation() {
        return newPacketLocation != null
                && newPacketLocation.usesSteppedInterpolation()
                && newPacketLocation.hasActiveInterpolationTarget();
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
        snappedPhysicalBox = null;
        if (carryTarget) {
            carryInterpolationTargetByLocalPhysics(player);
        }
        SimpleCollisionBox exactAfterInterpolation = exactInterpolatedLocationAfterClientTick(player);
        float exactYawAfterInterpolation = exactYawAfterClientTick();
        float exactPitchAfterInterpolation = exactPitchAfterClientTick();
        boolean exactRotationAfterInterpolation = exactRotationAfterClientTick();
        if (newPacketLocation != null) {
            newPacketLocation.tickMovement(oldPacketLocation == null, true);
        }
        alignExactInterpolatedLocation(exactAfterInterpolation);
        if (newPacketLocation != null && exactRotationAfterInterpolation) {
            newPacketLocation.setExactRotation(exactYawAfterInterpolation, exactPitchAfterInterpolation);
        }

        if (oldPacketLocation != null) {
            oldPacketLocation.tickMovement(true, true);
            widenStartingLocationByOldLocation();
        }

        this.clientPhysicalPosition = physicalPosition;
        this.clientPhysicalPositionExact = true;
        this.clientPhysicalYaw = physicalYaw;
        this.clientPhysicalPitch = physicalPitch;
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
        // Only an interpolating entity carries local movement into its target; a Bedrock client only lerps it.
        if (player.isBedrockMovement()
                || interpolationData == null
                || !interpolationData.hasActiveInterpolationTarget()
                || !hasUsableMountedPhysicalPosition(player)
                || placedAtPacketPosition(player)) {
            return;
        }

        if (carryLocationBox == null) carryLocationBox = new SimpleCollisionBox();
        SimpleCollisionBox current = interpolationData.getExactMovementLocation(carryLocationBox);
        if (current == null) {
            return;
        }
        double deltaX = clientPhysicalPosition.x - ((current.maxX - current.minX) / 2 + current.minX);
        double deltaY = clientPhysicalPosition.y - current.minY;
        double deltaZ = clientPhysicalPosition.z - ((current.maxZ - current.minZ) / 2 + current.minZ);
        double deltaLengthSqr = deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ;
        if (RootVehicleInterpolationCollision.carriesSinceLastStep(player, deltaLengthSqr)) {
            interpolationData.shiftRootVehicleTargetIfCollisionFree(player, this, new Vec3(deltaX, deltaY, deltaZ));
        }
        interpolationData.shiftTargetRotationByPhysical(clientPhysicalYaw, clientPhysicalPitch);
        syncDesyncClientPosToInterpolationTarget(interpolationData);
    }

    private void widenStartingLocationByOldLocation() {
        if (oldLocationBox == null) oldLocationBox = new SimpleCollisionBox();
        newPacketLocation.updatePossibleStartingLocation(
                oldPacketLocation.getPossibleMovementLocationCombined(oldLocationBox));
    }

    private void syncDesyncClientPosToInterpolationTarget(ReachInterpolationData interpolationData) {
        // RemotePlayer's InterpolationHandler can carry a piston move into its target. Only the packet
        // handler updates the VecDeltaCodec base used by the next relative move.
        if (this instanceof PacketEntityPlayer remote && interpolationData == remote.pistonPath) return;
        if (!interpolationData.usesSteppedInterpolation()
                && interpolationData == newPacketLocation
                && interpolationData.hasActiveInterpolationTarget()) {
            this.desyncClientPos = position(
                    interpolationData.targetCenterX(),
                    interpolationData.targetMinY(),
                    interpolationData.targetCenterZ(),
                    desyncClientPos);
        }
    }

    /** Where this client tick's interpolation step leaves the entity, read before the tick runs it; null if inexact. */
    public @Nullable Vec3 exactPositionAfterClientTick(CultPlayer player) {
        if (newPacketLocation == null) return clientPhysicalPositionExact ? clientPhysicalPosition : null;
        SimpleCollisionBox box = exactInterpolatedLocationAfterClientTick(player);
        if (hasExactAfterClientTickPosition) {
            return exactAfterClientTickPosition != null
                    ? exactAfterClientTickPosition
                    : position(
                            exactAfterClientTickX,
                            exactAfterClientTickY,
                            exactAfterClientTickZ,
                            clientPhysicalPosition);
        }
        return box == null ? null : positionFromCollisionBox(box, clientPhysicalPosition);
    }

    /**
     * Moves {@code box}, the bounds of {@link #getPossibleMovementCollisionBoxes()}, to where this client tick's
     * interpolation step leaves the entity, read before the tick runs it. A packet the client may not have handled keeps
     * the bounds it leaves open, and an inexact step leaves {@code box} alone.
     */
    public SimpleCollisionBox stepForClientTick(CultPlayer player, SimpleCollisionBox box) {
        SimpleCollisionBox stepped = exactInterpolatedLocationAfterClientTick(player);
        if (stepped == null) return box;
        return oldPacketLocation == null ? box.set(stepped) : box.union(stepped);
    }

    private SimpleCollisionBox exactInterpolatedLocationAfterClientTick(CultPlayer player) {
        hasExactAfterClientTickPosition = false;
        exactAfterClientTickPosition = null;
        if (newPacketLocation == null) return null;
        if (oldPacketLocation == null
                && newPacketLocation.interpolatesFromPhysicalAfterClientTick()
                && hasUsableMountedPhysicalPosition(player)) {
            if (exactAfterClientTickBox == null) exactAfterClientTickBox = new SimpleCollisionBox();
            double x, y, z;
            if (player.isBedrockMovement()) {
                Vec3 position = bedrockLerpStep(player);
                exactAfterClientTickPosition = position;
                x = position.x;
                y = position.y;
                z = position.z;
            } else {
                double lerpAmount = newPacketLocation.exactLerpAmountAfterClientTick();
                x = newPacketLocation.exactXAfterClientTickFromPhysical(clientPhysicalPosition.x, lerpAmount);
                y = newPacketLocation.exactYAfterClientTickFromPhysical(clientPhysicalPosition.y, lerpAmount);
                z = newPacketLocation.exactZAfterClientTickFromPhysical(clientPhysicalPosition.z, lerpAmount);
            }
            exactAfterClientTickX = x;
            exactAfterClientTickY = y;
            exactAfterClientTickZ = z;
            hasExactAfterClientTickPosition = true;
            return GetBoundingBox.getBoundingBoxFromPosAndSize(
                    exactAfterClientTickBox,
                    x,
                    y,
                    z,
                    BoundingBoxSize.getWidth(player, this),
                    BoundingBoxSize.getHeight(player, this));
        }
        if (!newPacketLocation.hasExactMovementLocationAfterClientTick()) return null;
        // A Bedrock move may not be handled yet, or start from several possible positions, whose union is not one the
        // client is at.
        if (player.isBedrockMovement()
                && (oldPacketLocation != null || !newPacketLocation.hasOnePositionAfterClientTick())) {
            return null;
        }
        if (exactAfterClientTickBox == null) exactAfterClientTickBox = new SimpleCollisionBox();
        return newPacketLocation.exactMovementLocationAfterClientTick(exactAfterClientTickBox);
    }

    /**
     * The Bedrock client's lerp step, pos += (target - pos) * (1 / n) in floats, in its coordinate frame and on the
     * packet position {@link #bedrockPositionOffset} above the feet.
     */
    private Vec3 bedrockLerpStep(CultPlayer player) {
        BedrockCoordinateFrame frame =
                player.getSetbackTeleportUtil().bedrockTeleports().getActiveBedrockCoordinateFrame();
        Vec3 from = frame.toLocal(clientPhysicalPosition);
        Vec3 to = frame.toLocal(newPacketLocation.targetFeet());
        int steps = newPacketLocation.remainingLerpSteps();
        float offset = bedrockPositionOffset;
        float fromY = clientPhysicalPosition == bedrockBaseFrom ? bedrockBaseY : (float) (from.y + offset);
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

    private static float bedrockLerp(int steps, float from, float to) {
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
                ? newPacketLocation.getExactYawAfterClientTickFromPhysical(
                        clientPhysicalYaw, aiStepInterpolationHandler)
                : clientPhysicalYaw;
    }

    private float exactPitchAfterClientTick() {
        return exactRotationAfterClientTick()
                ? newPacketLocation.getExactPitchAfterClientTickFromPhysical(
                        clientPhysicalPitch, aiStepInterpolationHandler)
                : clientPhysicalPitch;
    }

    private void alignExactInterpolatedLocation(SimpleCollisionBox exactLocation) {
        if (newPacketLocation != null && exactLocation != null) {
            newPacketLocation.setExactMovementLocation(exactLocation);
        }
    }

    public void updateBoatStatus(CultPlayer player) {
        if (isBoat() && newPacketLocation != null) {
            // MCP-Reborn AbstractBoat#tick updates status even for client-side
            // non-controlled boats before deciding whether local physics runs.
            boatStatus = BoatData.sampleStatus(player, getPossibleMovementCollisionBoxes())
                    .status();
        }
    }

    public boolean hasPassenger(PacketEntity entity) {
        return passengers.contains(entity);
    }

    /**
     * Whether ClientLevel#tickEntities ticks the entity in the client tick in progress: TickRateManager#isEntityFrozen
     * spares a player and a vehicle that carries one, and a passenger ticks with its root vehicle.
     */
    public boolean ticksOnClient(CultPlayer player) {
        if (player.compensatedWorld.clientRunsNormally()) return true;
        PacketEntity root = this;
        while (root.riding != null) root = root.riding;
        return isPlayer(root) || carriesPlayer(root);
    }

    private static boolean isPlayer(PacketEntity entity) {
        return entity instanceof PacketEntityPlayer || entity instanceof PacketEntitySelf;
    }

    private static boolean carriesPlayer(PacketEntity entity) {
        for (PacketEntity passenger : entity.passengers) {
            if (isPlayer(passenger) || carriesPlayer(passenger)) return true;
        }
        return false;
    }

    /** The box of a rider's seat and that box widened by every position its vehicle may have held. */
    public record HeldSeat(SimpleCollisionBox box, SimpleCollisionBox pushBox) {}

    public void mount(PacketEntity vehicle) {
        if (riding != null) eject();
        vehicle.passengers.add(this);
        if (vehicle.tracker != null) vehicle.tracker.onPassengerAdded();
        riding = vehicle;
    }

    public void eject() {
        CompensatedEntities owner = this.tracker;
        if (riding != null && riding.passengers.remove(this) && riding.tracker != null) {
            riding.tracker.onPassengerRemoved();
        }
        this.riding = null;
        cartBoatShape = null;
        if (this.heldSeat != null) {
            this.heldSeat = null;
            if (owner != null) owner.onHeldSeatCleared();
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
        // The client snaps ridden/attached entities straight onto the packet
        // position, desync be damned — mirror that flawed client-sided logic.
        Vec3 snappedPosition = positionFromCollisionBox(box, clientPhysicalPosition);
        snappedPhysicalBox = null;
        this.desyncClientPos = snappedPosition;
        this.clientPhysicalPosition = snappedPosition;
        this.clientPhysicalPositionExact = true;
        // Snapping to an exact position means interpolation is disabled
        if (newPacketLocation == null
                || newPacketLocation == oldPacketLocation
                || !newPacketLocation.resetFinished(box)) {
            ReachInterpolationData replaced = newPacketLocation;
            this.newPacketLocation = nextFinishedInterpolation(box);
            recycleInterpolation(replaced);
        }
        keepPositionCertainty();
    }

    private SimpleCollisionBox passengerPhysicalBox;
    // Where Entity#snapTo put the entity until its next tick; its interpolation path keeps the transform it left.
    private SimpleCollisionBox snappedPhysicalBox;

    public void setPassengerPosition(CultPlayer player, SimpleCollisionBox box) {
        if (player.isBedrockMovement() || player.getClientVersion().isOlderThan(ClientVersion.V_26_3)) {
            setPositionRaw(box);
            return;
        }
        // Entity#positionRider uses setPos, not snapTo: neither the codec nor
        // the pending interpolation path is replaced by the attachment position.
        if (passengerPhysicalBox == null) passengerPhysicalBox = box.copy();
        else passengerPhysicalBox.set(box);
        snappedPhysicalBox = null;
        clientPhysicalPosition = positionFromCollisionBox(box);
        clientPhysicalPositionExact = true;
    }

    /**
     * Snaps a rider whose seat was not simulated onto {@code seat}, its seat right now, dropping every location its
     * frozen interpolation still holds; the next server position interpolates from there. Keeps the 26.3 codec base,
     * which riding does not move.
     */
    public void settleAtSeat(CultPlayer player, SimpleCollisionBox seat) {
        Vec3 codecBase = desyncClientPos;
        passengerPhysicalBox = null;
        oldPacketLocation = null;
        setPositionRaw(seat, clientPhysicalYaw, clientPhysicalPitch);
        markPositionInexact();
        if (!player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)) {
            desyncClientPos = codecBase;
        }
    }

    /** The box at Level#tickBlockEntities, after RemotePlayer#aiStep but before the first piston moves. */
    public @Nullable SimpleCollisionBox pistonBox(CultPlayer player) {
        if (riding != null || oldPacketLocation != null || newPacketLocation == null) return null;
        if (this instanceof PacketEntityPlayer remote && hasActiveAiStepInterpolation()) {
            if (!clientPhysicalPositionExact
                    || !newPacketLocation.hasOnePositionAfterClientTick()
                    || remote.profile != null && remote.actionSpectator(player.compensatedEntities.clientPlayerModes)) {
                return null;
            }
            if (snappedPhysicalBox != null && newPacketLocation == remote.pistonPath) {
                // Test the previous shove's carry against the world before the pistons advance. Rebase the
                // current step so the normal entity tick starts here without carrying the same move twice.
                carryInterpolationTargetByLocalPhysics(player);
                newPacketLocation.setExactMovementLocation(snappedPhysicalBox);
            }
            // Avatar's pose and the scale refreshed in LivingEntity#tick size the box the sweep meets.
            Vec3 feet = newPacketLocation.exactPositionAfterClientTickFromPhysical(clientPhysicalPosition);
            return GetBoundingBox.getBoundingBoxFromPosAndSize(
                    feet.x, feet.y, feet.z, avatarWidth(actionPose, scale), avatarHeight(actionPose, scale));
        }
        List<SimpleCollisionBox> boxes = getPossibleMovementCollisionBoxCandidates();
        SimpleCollisionBox resting = boxes.getFirst();
        for (int i = 1; i < boxes.size(); i++) {
            if (!samePlace(resting, boxes.get(i))) return null;
        }
        return newPacketLocation.hasActiveInterpolationTarget()
                        && !samePlace(resting, newPacketLocation.getTargetLocation())
                ? null
                : resting;
    }

    private static boolean samePlace(SimpleCollisionBox a, SimpleCollisionBox b) {
        return Math.abs(a.minX - b.minX) < SimpleCollisionBox.COLLISION_EPSILON
                && Math.abs(a.minY - b.minY) < SimpleCollisionBox.COLLISION_EPSILON
                && Math.abs(a.minZ - b.minZ) < SimpleCollisionBox.COLLISION_EPSILON
                && Math.abs(a.maxX - b.maxX) < SimpleCollisionBox.COLLISION_EPSILON
                && Math.abs(a.maxZ - b.maxZ) < SimpleCollisionBox.COLLISION_EPSILON;
    }

    /**
     * Entity#move leaves a player's running InterpolationHandler at its last step. The next step sees
     * the displacement unless a new packet starts another path from the shoved position.
     */
    public void moveByPiston(SimpleCollisionBox box) {
        if (this instanceof PacketEntityPlayer remote && hasActiveAiStepInterpolation()) {
            remote.pistonPath = newPacketLocation;
            clientPhysicalPosition = positionFromCollisionBox(box);
            snappedPhysicalBox = box;
            return;
        }
        Vec3 codecBase = desyncClientPos;
        setPositionRaw(box, clientPhysicalYaw, clientPhysicalPitch);
        markPositionInexact();
        desyncClientPos = codecBase;
    }

    /**
     * Gives a rider just settled at {@code seat} the running path of {@code handler}. The next tick shifts the target by
     * the rider's move since the handler's last step where its box fits there, and steps on from the seat.
     */
    public void keepInterpolating(CultPlayer player, SimpleCollisionBox seat, UntrackedRiderInterpolation handler) {
        Vec3 moved = handler.movedSinceLastStep();
        Vec3 target = handler.targetPosition();
        SimpleCollisionBox stepped = seat.copy().offset(-moved.x, -moved.y, -moved.z);
        ReachInterpolationData replaced = newPacketLocation;
        ReachInterpolationData path = nextInterpolation(
                player,
                stepped,
                target.x,
                target.y,
                target.z,
                clientPhysicalYaw,
                clientPhysicalPitch,
                handler.yRot(),
                handler.xRot());
        while (path.remainingLerpSteps() > handler.steps()) path.tickMovement(true, true);
        path.setExactMovementLocation(stepped);
        newPacketLocation = path;
        recycleInterpolation(replaced);
        snappedPhysicalBox = seat.copy();
        keepPositionCertainty();
    }

    /**
     * {@link #keepInterpolating(CultPlayer, SimpleCollisionBox, UntrackedRiderInterpolation)} for the running
     * {@code path} of a SteppedInterpolationHandler, whose current transform is the one its last step left.
     */
    public void keepInterpolating(SimpleCollisionBox seat, ReachInterpolationData path) {
        ReachInterpolationData replaced = newPacketLocation;
        newPacketLocation = path;
        recycleInterpolation(replaced);
        snappedPhysicalBox = seat.copy();
        keepPositionCertainty();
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
        if (type != EntityTypeIds.SHULKER
                && newPacketLocation != null
                && newPacketLocation.hasActiveInterpolationTarget()
                && newPacketLocation.getExactMovementLocation() != null) {
            snappedPhysicalBox = passengerPhysicalBox;
            passengerPhysicalBox = null;
            clientPhysicalPosition = positionFromCollisionBox(snappedPhysicalBox, clientPhysicalPosition);
            clientPhysicalPositionExact = true;
            return;
        }
        settleAtSeat(player, passengerPhysicalBox.copy());
    }

    public void setPositionRaw(SimpleCollisionBox box, float yaw, float pitch) {
        setPositionRaw(box);
        setClientPhysicalRotation(yaw, pitch);
        this.newPacketLocation.setCurrentAndTargetRotation(yaw, pitch);
    }

    /**
     * Entity#snapTo (Entity#moveTo before 1.21.5), which leaves the running interpolation in place: the entity sits at
     * {@code box} and its next step lerps on from there. From 1.21.5, InterpolationHandler#interpolate first shifts the
     * path it still follows by the jump from where its last step left the entity, where the shifted target is collision
     * free; a changed target arriving before that tick takes the snapped position as that reference, so nothing
     * shifts. Before 1.21.5, LivingEntity#aiStep lerps toward the unshifted lerp target. A path whose current location
     * is not exact, or the placement a spawn left, is replaced by {@code box}.
     */
    public void snapTo(CultPlayer player, SimpleCollisionBox box, float yaw, float pitch) {
        if (newPacketLocation == null
                || !newPacketLocation.hasActiveInterpolationTarget()
                || newPacketLocation.getExactMovementLocation() == null
                || spawnPlacedWithoutInterpolation(player)) {
            setPositionRaw(box, yaw, pitch);
            return;
        }
        Vec3 snappedPosition = positionFromCollisionBox(box);
        clientPhysicalPosition = snappedPosition;
        clientPhysicalPositionExact = true;
        setClientPhysicalRotation(yaw, pitch);
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5)) {
            // The path keeps the transform its last step left; the entity shows the snapped box until it next ticks.
            snappedPhysicalBox = box.copy();
        } else {
            newPacketLocation.setExactMovementLocation(box);
            newPacketLocation.setExactRotation(yaw, pitch);
        }
        desyncClientPos = snappedPosition;
    }

    // Entity#recreateFromPacket places a spawned entity with snapTo and starts no InterpolationHandler path.
    public boolean spawnPlacedWithoutInterpolation(CultPlayer player) {
        return newPacketLocation == spawnInterpolation
                && !newPacketLocation.usesSteppedInterpolation()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11);
    }

    /**
     * Moves a root the client moves itself to {@code box}. A 26.3 path it still follows keeps its steps and
     * codec base, since ClientPacketListener#handleMoveVehicle alone cancels it; without one this is
     * {@link #setPositionRaw(SimpleCollisionBox, float, float)}.
     */
    public void moveLocallyControlledRoot(SimpleCollisionBox box, float yaw, float pitch) {
        if (!hasActiveLocalRootInterpolation()) {
            setPositionRaw(box, yaw, pitch);
            return;
        }
        snappedPhysicalBox = null;
        clientPhysicalPosition = positionFromCollisionBox(box);
        clientPhysicalPositionExact = true;
        setClientPhysicalRotation(yaw, pitch);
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
        dimensionScale = scale;
        leastDimensionScale = scale;
        resizeBoxes(player);
    }

    private void resizeBoxes(CultPlayer player) {
        float width = BoundingBoxSize.getWidth(player, this);
        float height = BoundingBoxSize.getHeight(player, this);
        newPacketLocation.resize(width, height);
        if (oldPacketLocation != null) oldPacketLocation.resize(width, height);
        if (passengerPhysicalBox != null) {
            Vec3 feet = positionFromCollisionBox(passengerPhysicalBox);
            passengerPhysicalBox = GetBoundingBox.getBoundingBoxFromPosAndSize(feet.x, feet.y, feet.z, width, height);
        }
        if (snappedPhysicalBox != null) {
            Vec3 feet = positionFromCollisionBox(snappedPhysicalBox);
            snappedPhysicalBox = GetBoundingBox.getBoundingBoxFromPosAndSize(feet.x, feet.y, feet.z, width, height);
        }
    }

    public SimpleCollisionBox getPossibleCollisionBoxes() {
        return getPossibleCollisionBoxes(
                new SimpleCollisionBox(), oldPacketLocation == null ? null : new SimpleCollisionBox());
    }

    /**
     * The bounds of {@link #getPossibleCollisionBoxes()} in {@code out}. {@code scratch} must be distinct; it is read only
     * when an old location exists and may otherwise be null.
     */
    public SimpleCollisionBox getPossibleCollisionBoxes(SimpleCollisionBox out, SimpleCollisionBox scratch) {
        if (passengerPhysicalBox != null && riding != null) return out.set(passengerPhysicalBox);
        if (snappedPhysicalBox != null) return out.set(snappedPhysicalBox);
        newPacketLocation.getPossibleLocationCombined(out);
        if (oldPacketLocation != null) {
            ReachInterpolationData.combineCollisionBox(
                    oldPacketLocation.getPossibleLocationCombined(scratch), out, out);
        }
        return out;
    }

    public SimpleCollisionBox getPossibleMovementCollisionBoxes() {
        return getPossibleMovementCollisionBoxes(
                new SimpleCollisionBox(), oldPacketLocation == null ? null : new SimpleCollisionBox());
    }

    /**
     * The bounds of {@link #getPossibleMovementCollisionBoxes()} in {@code out}. {@code scratch} must be distinct; it is read only
     * when an old location exists and may otherwise be null.
     */
    public SimpleCollisionBox getPossibleMovementCollisionBoxes(SimpleCollisionBox out, SimpleCollisionBox scratch) {
        if (passengerPhysicalBox != null && riding != null) return out.set(passengerPhysicalBox);
        if (snappedPhysicalBox != null) return out.set(snappedPhysicalBox);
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

    /** Drops the memo {@link #getPossibleMovementCollisionBoxes(SimpleCollisionBox, SimpleCollisionBox)} keeps. */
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

    public List<SimpleCollisionBox> getPossibleMovementCollisionBoxCandidates() {
        if (passengerPhysicalBox != null && riding != null) return List.of(passengerPhysicalBox.copy());
        if (snappedPhysicalBox != null) return List.of(snappedPhysicalBox.copy());
        List<SimpleCollisionBox> candidates = new ArrayList<>();
        if (oldPacketLocation != null) {
            candidates.addAll(oldPacketLocation.getPossibleMovementLocations());
        }
        candidates.addAll(newPacketLocation.getPossibleMovementLocations());
        return candidates;
    }

    /** The number of {@link #getPossibleMovementCollisionBoxCandidates()}. */
    public int possibleMovementCollisionBoxCandidateCount() {
        if (passengerPhysicalBox != null && riding != null) return 1;
        if (snappedPhysicalBox != null) return 1;
        int count = newPacketLocation.possibleMovementLocationCount();
        if (oldPacketLocation != null) count += oldPacketLocation.possibleMovementLocationCount();
        return count;
    }

    /** Writes the {@code index}th of {@link #getPossibleMovementCollisionBoxCandidates()} into {@code out}. */
    public SimpleCollisionBox possibleMovementCollisionBoxCandidate(int index, SimpleCollisionBox out) {
        if (passengerPhysicalBox != null && riding != null) return out.set(passengerPhysicalBox);
        if (snappedPhysicalBox != null) return out.set(snappedPhysicalBox);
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

    /**
     * Whether a client that answered {@code received} shows this entity at rest in the one box
     * getExactMovementCollisionBox holds, with every entity data the server sent applied.
     */
    public boolean hasCertainBox(int received) {
        return riding == null
                && received >= dataProvenAt
                && !hasInexactPosition()
                && replacedPoses == 0
                && leastDimensionScale == dimensionScale
                && getExactMovementCollisionBox() != null;
    }

    public SimpleCollisionBox getExactMovementCollisionBox() {
        if (passengerPhysicalBox != null && riding != null) return passengerPhysicalBox.copy();
        if (snappedPhysicalBox != null) return snappedPhysicalBox.copy();
        if (newPacketLocation == null || oldPacketLocation != null) {
            return null;
        }

        List<SimpleCollisionBox> locations = newPacketLocation.getPossibleMovementLocations();
        return locations.size() == 1 ? locations.getFirst() : null;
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

    public List<SimpleCollisionBox> getPossibleMovementCollisionBoxCandidatesAfterClientTick(boolean tickingReliably) {
        return getPossibleMovementCollisionBoxCandidates();
    }

    public List<SimpleCollisionBox> getProcessedMovementCollisionBoxCandidatesAfterClientTick(boolean tickingReliably) {
        return getPossibleMovementCollisionBoxCandidates();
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

    /** Whether the client moves this entity on by its own delta movement between two server positions. */
    public boolean movesItself() {
        return false;
    }

    /** The client ran the tick whose end the timer rejects, which acceptedClientTick does not count. */
    public void onRejectedTickEnd(int clientTick) {
        if (firstRideTick == clientTick) firstRideTick = Integer.MIN_VALUE;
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
