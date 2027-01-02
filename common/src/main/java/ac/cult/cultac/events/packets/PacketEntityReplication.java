package ac.cult.cultac.events.packets;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVehicleControl;
import ac.cult.cultac.checks.CultProcessor;
import ac.cult.cultac.checks.impl.combat.FairReach;
import ac.cult.cultac.checks.impl.movement.VehiclePredictionRunner;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaFallDistance;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.runner.ExplosionHandler;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldStageBuilder;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.CultWrite;
import ac.cult.cultac.network.SunkMove;
import ac.cult.cultac.network.SunkPositionSync;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.packet.PacketCodecUtil;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.codec.entity.EntityPositionSyncCodec;
import ac.cult.cultac.protocol.codec.entity.MoveEntityCodec;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundDamageEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveMinecart;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundProjectilePower;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveEntities;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveMobEffect;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRotateHead;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetCamera;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateMobEffect;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.DisplayTracker;
import ac.cult.cultac.utils.data.FishingRodPull;
import ac.cult.cultac.utils.data.PacketStateData;
import ac.cult.cultac.utils.data.ReachInterpolationData;
import ac.cult.cultac.utils.data.TeleportAcceptData;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.data.VehicleTeleportData;
import ac.cult.cultac.utils.data.packetentity.ClientSaddle;
import ac.cult.cultac.utils.data.packetentity.ItemSteeredRootStates;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHook;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHurtingProjectile;
import ac.cult.cultac.utils.data.packetentity.PacketEntityMovingBlock;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPlayer;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
import ac.cult.cultac.utils.data.packetentity.PacketEntityStrider;
import ac.cult.cultac.utils.data.packetentity.PacketEntityTrackXRot;
import ac.cult.cultac.utils.data.packetentity.RiderInterpolation;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.latency.CompensatedVehicleState;
import ac.cult.cultac.utils.latency.UntrackedDisplays;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.jetbrains.annotations.Nullable;

public class PacketEntityReplication extends CultProcessor implements CheckListener, ClientTickEndListener {
    private static final int REJECTED_STEP_TICKS = 20;

    private static final int VIA_INTERPOLATION_STEP_TICKS = 3;
    private static final Vec3 SELF_DISMOUNT_VELOCITY = Vec3.ZERO;
    /**
     * Per-axis size of the mount resync's snap nudge. Its length, about 1.21E-5, is past the 1.0E-5F at which
     * ClientPacketListener#handleMoveVehicle snaps. Each axis stays under the 1.0E-5F by which Paper's
     * ServerGamePacketListenerImpl#isEntityCollidingWithAnythingNew shrinks the box, so the client's echo of the
     * nudge reaches no block the vehicle rests against.
     */
    private static final double VEHICLE_MOVE_RESYNC_SNAP_NUDGE = 7.0E-6D;
    /** The snap nudge's axes to turn toward the target (bit 0 x, 1 y, 2 z), fewest first. */
    private static final int[] SNAP_NUDGE_FLIPS = {0, 1, 2, 4, 3, 5, 6, 7};
    private static final int MOVEMENT_SLOTS = Long.SIZE;
    private static final int MAX_BURST_MOVEMENT_SLOTS = 7 * Long.SIZE;
    // Times in a row no slot is in flight, with no burst slot taken since the last, before the burst slots go.
    private static final int BURST_QUIET_DRAINS = 200;
    // By model entity ID: whether the type is an item frame or a glow item frame.
    private static final boolean[] ITEM_FRAME_TYPES = itemFrameTypes();
    private final PacketHandlerEntityTransform transformScratch = new PacketHandlerEntityTransform();
    // The vehicle the client answered a teleport of, and where that teleport found it, until its proof.
    private @Nullable PacketEntity answeredRoot;
    private int answeredTransaction;
    private final PacketHandlerEntityTransform answeredSource = new PacketHandlerEntityTransform();
    // Client ticks ended; a TrackerData handler transform holds only in the tick it was written in.
    private long transformTick;
    private long rejectedStepTick = -REJECTED_STEP_TICKS;
    // Whether the entities after the local player wait for the tick-end travel of this client tick.
    private boolean entitiesHeldAfterTravel;
    // Reused by tickInEntityMapOrder.
    private final List<PacketEntityHurtingProjectile> projectilesAfterDragons = new ArrayList<>();
    private int packetHandlerDeltaMovementSequence = 0;
    private int removedPlayerVehicleId = Integer.MIN_VALUE;
    // Movements reused on the packet owner; a set bit of freeMovementSlots marks a filled slot whose proof has run.
    private final EntityMovement[] movementSlots = new EntityMovement[MOVEMENT_SLOTS];
    private int filledMovementSlots;
    private long freeMovementSlots;
    // Slots beyond movementSlots, numbered from MOVEMENT_SLOTS; dropped after BURST_QUIET_DRAINS drains without one
    // taken.
    private EntityMovement @Nullable [] burstMovementSlots;
    private long @Nullable [] freeBurstMovementSlots;
    private int filledBurstMovementSlots;
    private int movementsInFlight;
    private boolean burstSlotTaken;
    private int quietDrains;

    /**
     * One clientbound entity movement. A relative move holds its delta until the packet handler decodes it against the
     * codec base; the movement is itself the task its proof runs, and is recycled once that task has run.
     */
    private final class EntityMovement implements Runnable {
        private int entityId;
        private MovementKind kind;
        private boolean relative;
        private boolean hasPosition;
        private double x;
        private double y;
        private double z;
        // A stepped client path; null for a linear one, which ends at x, y, z.
        private @Nullable EntityPositionPath path;
        private boolean hasRotation;
        private float rotationYaw;
        private float rotationPitch;
        private @Nullable Boolean onGround;
        private DeltaMovementChange deltaMovement;
        private boolean relativeToClientPosition;
        // The change and flags of a teleport with a part relative to the client's own state; null for any other.
        private @Nullable TeleportChange clientChange;
        private @Nullable RelativeFlag clientFlags;
        // The delta movements clientChange can leave the root its rider steers; null until its client handles it.
        private @Nullable List<Vec3> clientDeltas;
        private int proofTransaction;
        // A position sent for a dropped item, which ClientItemPositions holds until this proof.
        private boolean clientItem;
        // Whether the player rode this entity when the client's handler ran, in packet order.
        private boolean ridingWhenHandled;
        // What a position sync does to the head; set after set(), which clears it.
        private HeadSync headSync = HeadSync.NONE;
        private float headYaw;
        // The movement's slot: its index in movementSlots below MOVEMENT_SLOTS, in burstMovementSlots from it; -1 when it
        // is not reused.
        private final int slot;

        private EntityMovement(int slot) {
            this.slot = slot;
        }

        private EntityMovement set(
                int entityId,
                MovementKind kind,
                boolean relative,
                boolean hasPosition,
                double x,
                double y,
                double z,
                @Nullable EntityPositionPath path,
                boolean hasRotation,
                float rotationYaw,
                float rotationPitch,
                @Nullable Boolean onGround,
                DeltaMovementChange deltaMovement,
                boolean relativeToClientPosition) {
            this.entityId = entityId;
            // Shared values are stored only on change: a reused movement is old and each reference store marks a card.
            if (this.kind != kind) this.kind = kind;
            this.relative = relative;
            this.hasPosition = hasPosition;
            this.x = x;
            this.y = y;
            this.z = z;
            this.path = path;
            this.hasRotation = hasRotation;
            this.rotationYaw = rotationYaw;
            this.rotationPitch = rotationPitch;
            if (this.onGround != onGround) this.onGround = onGround;
            if (this.deltaMovement != deltaMovement) this.deltaMovement = deltaMovement;
            this.relativeToClientPosition = relativeToClientPosition;
            if (clientChange != null) {
                clientChange = null;
                clientFlags = null;
                clientDeltas = null;
            }
            this.proofTransaction = 0;
            this.clientItem = false;
            this.ridingWhenHandled = false;
            if (headSync != HeadSync.NONE) headSync = HeadSync.NONE;
            return this;
        }

        /** The head yaw ClientPacketListener#handleEntityPositionSync gives Entity#lerpHeadTo with this sync. */
        private EntityMovement headSync(HeadSync sync, float headYaw) {
            headSync = sync;
            this.headYaw = headYaw;
            return this;
        }

        /** The client path to x, y, z; call only once the position is absolute. */
        private EntityPositionPath path() {
            return path != null ? path : EntityPositionPath.linear(new Vec3(x, y, z));
        }

        /** Replaces the delta with the position it decoded to, before the movement is scheduled. */
        private void decodedTo(double x, double y, double z) {
            relative = false;
            this.x = x;
            this.y = y;
            this.z = z;
            path = null;
        }

        @Nullable
        private Float yaw() {
            return hasRotation ? rotationYaw : null;
        }

        @Nullable
        private Float pitch() {
            return hasRotation ? rotationPitch : null;
        }

        @Override
        public void run() {
            try {
                applyAtProof(this);
            } finally {
                recycle(this);
            }
        }
    }

    private boolean ownsProofTasks() {
        return player.user.getPacketExecutor().inEventLoop();
    }

    private EntityMovement movement() {
        long free = freeMovementSlots;
        if (free != 0) {
            if (ownsProofTasks()) {
                freeMovementSlots = free & (free - 1);
                movementsInFlight++;
                return movementSlots[Long.numberOfTrailingZeros(free)];
            }
        } else if (filledMovementSlots < movementSlots.length) {
            if (ownsProofTasks()) {
                EntityMovement movement = new EntityMovement(filledMovementSlots);
                movementSlots[filledMovementSlots++] = movement;
                movementsInFlight++;
                return movement;
            }
        } else if (ownsProofTasks()) {
            EntityMovement movement = burstMovement();
            if (movement != null) {
                movementsInFlight++;
                return movement;
            }
        }
        return new EntityMovement(-1);
    }

    /** A free or new burst slot, or null when all {@link #MAX_BURST_MOVEMENT_SLOTS} are in flight. */
    private @Nullable EntityMovement burstMovement() {
        burstSlotTaken = true;
        EntityMovement[] slots = burstMovementSlots;
        long[] free = freeBurstMovementSlots;
        if (slots != null && free != null) {
            for (int word = 0, words = (filledBurstMovementSlots + Long.SIZE - 1) / Long.SIZE; word < words; word++) {
                long bits = free[word];
                if (bits == 0) continue;
                free[word] = bits & (bits - 1);
                return slots[word * Long.SIZE + Long.numberOfTrailingZeros(bits)];
            }
        }
        if (slots == null || free == null || filledBurstMovementSlots == slots.length) {
            if (slots != null && slots.length == MAX_BURST_MOVEMENT_SLOTS) return null;
            int length = slots == null ? Long.SIZE : Math.min(slots.length * 2, MAX_BURST_MOVEMENT_SLOTS);
            slots = burstMovementSlots = slots == null ? new EntityMovement[length] : Arrays.copyOf(slots, length);
            freeBurstMovementSlots =
                    free == null ? new long[length / Long.SIZE] : Arrays.copyOf(free, length / Long.SIZE);
        }
        EntityMovement movement = new EntityMovement(MOVEMENT_SLOTS + filledBurstMovementSlots);
        slots[filledBurstMovementSlots++] = movement;
        return movement;
    }

    /** Frees the slot of a movement no queue, task or caller holds any more. */
    private void recycle(EntityMovement movement) {
        if (movement.slot < 0 || !ownsProofTasks()) return;
        movement.path = null;
        if (movement.deltaMovement != DeltaMovementChange.NONE) movement.deltaMovement = null;
        int slot = movement.slot;
        if (slot < MOVEMENT_SLOTS) {
            long bit = 1L << slot;
            if ((freeMovementSlots & bit) != 0) return;
            freeMovementSlots |= bit;
        } else {
            EntityMovement[] slots = burstMovementSlots;
            long[] free = freeBurstMovementSlots;
            int index = slot - MOVEMENT_SLOTS;
            // A movement from a dropped burst array owns no slot.
            if (slots == null || free == null || index >= filledBurstMovementSlots || slots[index] != movement) {
                return;
            }
            long bit = 1L << index;
            if ((free[index / Long.SIZE] & bit) != 0) return;
            free[index / Long.SIZE] |= bit;
        }
        if (--movementsInFlight == 0 && burstMovementSlots != null) {
            if (burstSlotTaken) {
                burstSlotTaken = false;
                quietDrains = 0;
            } else if (++quietDrains >= BURST_QUIET_DRAINS) {
                burstMovementSlots = null;
                freeBurstMovementSlots = null;
                filledBurstMovementSlots = 0;
                quietDrains = 0;
            }
        }
    }

    private EntityMovement relativeEntityPacket(
            int entityId,
            boolean hasPosition,
            EntityPositionPath path,
            boolean hasRotation,
            float yaw,
            float pitch,
            boolean onGround) {
        Vec3 end = path.endPosition();
        return movement()
                .set(
                        entityId,
                        MovementKind.RELATIVE_ENTITY,
                        false,
                        hasPosition,
                        end.x,
                        end.y,
                        end.z,
                        path,
                        hasRotation,
                        yaw,
                        pitch,
                        onGround,
                        DeltaMovementChange.NONE,
                        false);
    }

    private EntityMovement linearRelativeEntityPacket(
            int entityId,
            boolean hasPosition,
            double x,
            double y,
            double z,
            boolean hasRotation,
            float yaw,
            float pitch,
            boolean onGround) {
        return movement()
                .set(
                        entityId,
                        MovementKind.RELATIVE_ENTITY,
                        false,
                        hasPosition,
                        x,
                        y,
                        z,
                        null,
                        hasRotation,
                        yaw,
                        pitch,
                        onGround,
                        DeltaMovementChange.NONE,
                        false);
    }

    private EntityMovement legacyRelativeEntityPacket(
            int entityId,
            boolean hasPosition,
            int xa,
            int ya,
            int za,
            boolean hasRotation,
            float yaw,
            float pitch,
            boolean onGround) {
        return movement()
                .set(
                        entityId,
                        MovementKind.RELATIVE_ENTITY,
                        true,
                        hasPosition,
                        (short) xa / 4096.0D,
                        (short) ya / 4096.0D,
                        (short) za / 4096.0D,
                        null,
                        hasRotation,
                        yaw,
                        pitch,
                        onGround,
                        DeltaMovementChange.NONE,
                        false);
    }

    private EntityMovement teleportEntityPacket(
            int entityId,
            Vec3 position,
            float yaw,
            float pitch,
            boolean onGround,
            DeltaMovementChange deltaMovement,
            boolean relativeToClientPosition) {
        return movement()
                .set(
                        entityId,
                        MovementKind.TELEPORT_ENTITY,
                        false,
                        true,
                        position.x,
                        position.y,
                        position.z,
                        null,
                        true,
                        yaw,
                        pitch,
                        onGround,
                        deltaMovement,
                        relativeToClientPosition);
    }

    private EntityMovement positionSyncPacket(
            int entityId, EntityPositionPath path, float yaw, float pitch, boolean onGround) {
        Vec3 end = path.endPosition();
        return movement()
                .set(
                        entityId,
                        MovementKind.POSITION_SYNC,
                        false,
                        true,
                        end.x,
                        end.y,
                        end.z,
                        path,
                        true,
                        yaw,
                        pitch,
                        onGround,
                        DeltaMovementChange.NONE,
                        false);
    }

    private EntityMovement minecartPacket(int entityId, double x, double y, double z, float yaw, float pitch) {
        return movement()
                .set(
                        entityId,
                        MovementKind.MINECART,
                        false,
                        true,
                        x,
                        y,
                        z,
                        null,
                        true,
                        yaw,
                        pitch,
                        null,
                        DeltaMovementChange.NONE,
                        false);
    }

    private record DeltaMovementChange(boolean present, double x, double y, double z, int packetHandlerSequence) {
        private static final DeltaMovementChange NONE = new DeltaMovementChange(false, 0.0D, 0.0D, 0.0D, -1);

        private static DeltaMovementChange fixed(Vec3 movement, int packetHandlerSequence) {
            return new DeltaMovementChange(true, movement.x, movement.y, movement.z, packetHandlerSequence);
        }

        private Vec3 movement() {
            return new Vec3(x, y, z);
        }
    }

    /** The head yaw a position sync hands a 26.4 client's Entity#lerpHeadTo. */
    private enum HeadSync {
        /** None: the client is older, or Bedrock. */
        NONE,
        /** The 26.4 wire's yHeadRot. */
        SENT_WITH_SYNC,
        /** A wire before 26.4 carries none, and ViaVersion writes the head yaw the server last sent for the entity. */
        LAST_SENT
    }

    private enum MovementKind {
        RELATIVE_ENTITY(true),
        TELEPORT_ENTITY(false),
        POSITION_SYNC(true),
        MINECART(false);

        private final boolean skipLocalAuthoritativeRoot;

        MovementKind(boolean skipLocalAuthoritativeRoot) {
            this.skipLocalAuthoritativeRoot = skipLocalAuthoritativeRoot;
        }

        private boolean shouldSkip(PacketEntityReplication replication, int entityId) {
            return skipLocalAuthoritativeRoot && replication.isLocalAuthoritativeRootVehicle(entityId);
        }

        private boolean shouldSkip(PacketEntityReplication replication, EntityMovement movement) {
            return skipLocalAuthoritativeRoot && replication.isLocalAuthoritativeRootVehicle(movement);
        }
    }

    /** A packet-handler transform read from TrackerData or the client's current state. */
    private static final class PacketHandlerEntityTransform {
        private double x;
        private double y;
        private double z;
        private float yRot;
        private float xRot;

        private PacketHandlerEntityTransform set(double x, double y, double z, float yRot, float xRot) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yRot = yRot;
            this.xRot = xRot;
            return this;
        }

        private Vec3 position() {
            return new Vec3(x, y, z);
        }
    }

    public PacketEntityReplication(CultPlayer player) {
        super(player);
    }

    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        player.compensatedEntities.vehicles.recordItemSteering();
        if (player.checkManager.isDispatchingTickEnd()) player.compensatedEntities.findTickedResizing();
        var simulation = player.checkManager.getSimulationProcessor();
        boolean loading = simulation.beginLoadingLevelTick();
        boolean rides = !player.isBedrockMovement() && player.compensatedEntities.playerEntity.getRiding() != null;
        List<PacketEntity> riders = rides ? new ArrayList<>() : List.of();
        List<SimpleCollisionBox> riderBoxes = rides ? new ArrayList<>() : List.of();
        if (rides) simulation.findRidersTickingAfterRide(riders, riderBoxes);
        tickEntityInterpolationAtClientTickEnd(
                holdsEntitiesAfterUnsentTravel(), receivedClientTickEnd(), entity -> true);
        player.compensatedEntities.tickUntrackedRiderInterpolations();
        if (!entitiesHeldAfterTravel) recountPushersAfterPlayer(false);
        player.compensatedEntities.vehicles.onClientTickEnd();
        simulation.recordRideTick();
        player.compensatedEntities.recordRideTickSeat();
        Vec3 seat = player.compensatedEntities.lastRideTickSeat();
        if (rides && seat != null) simulation.recordPushesAfterRide(seat, riders, riderBoxes);
        player.compensatedEntities.vehicles.updateServerControlledSafeSetbackPositionOnTickEnd();
        if (loading) simulation.finishLoadingLevelTick();
        transformTick++;
    }

    /**
     * The client ran the tick whose end the timer rejected, and its ClientLevel#tickEntities stepped every entity. The
     * tick's attacks were picked before that step. A vehicle the player steers steps with its own travel.
     */
    public void onRejectedTickEnd() {
        if (player.isBedrockMovement()) return;
        boolean stepsAll = transformTick - rejectedStepTick >= REJECTED_STEP_TICKS;
        // The rider's own vehicle steps at every rejected end up to the server's last position, and so does what the
        // server moves beside it. An entity that moves itself has no such end.
        boolean stepsWithVehicle = player.compensatedEntities.ticksOwnTree();
        if (!stepsAll && !stepsWithVehicle) return;
        // CompensatedEntities#onRejectedTickEnd ticks the tree the player rides in, its travel the root it steers.
        PacketEntity ownRoot = player.compensatedEntities.selfRidingRoot();
        // A rejected movement's correction replaces the velocity the pushes of its tick went to.
        boolean pushes = !player.inVehicle() && !player.packetStateData.receivedMovementThisClientTick;
        if (pushes) recountPushersAfterPlayer(true);
        tickEntityInterpolationAtClientTickEnd(
                false,
                true,
                entity -> (ownRoot == null
                                || !player.compensatedEntities.sharesRootVehicleWithSelf(entity, ownRoot))
                        && (stepsAll || !entity.movesItself()));
        player.compensatedEntities.tickUntrackedRiderInterpolations();
        if (pushes) recountPushersAfterPlayer(false);
        if (!player.inVehicle()) player.compensatedEntities.vehicles.onClientTickEnd();
        transformTick++;
        rejectedStepTick = stepsAll ? transformTick : rejectedStepTick + 1;
    }

    /**
     * ClientLevel#tickEntities ticks the entities added after the local player once its travel is done. The tick-end
     * travel of a tick that sent no movement runs between the two halves.
     */
    public void tickEntitiesAfterTravel() {
        if (!entitiesHeldAfterTravel) return;
        entitiesHeldAfterTravel = false;
        player.compensatedEntities.tickClientEntitiesAfterSelf();
        recountPushersAfterPlayer(false);
    }

    /** Whether the tick-end travel of this client tick, which sent no movement, precedes the entities after the player. */
    private boolean holdsEntitiesAfterUnsentTravel() {
        PacketStateData state = player.packetStateData;
        return player.localPlayerTicks()
                && player.checkManager.isDispatchingTickEnd()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && !state.receivedMovementThisClientTick
                && !state.hasPassengerRotationThisClientTick()
                && !player.compensatedEntities.vehicles.hasClientPlayerPassengerState();
    }

    /** A Bedrock client tick's lerp step for every remote actor, taken when its PlayerAuthInput is handled. */
    public void tickBedrockClient() {
        tickEntityInterpolationAtClientTickEnd(false, false, entity -> true);
        transformTick++;
    }

    /**
     * The pushers of the last travel's client tick. While LocalPlayer#tick waits for the level to load, the pushes of the
     * ticks without a travel are the loading-level pushes, and the last travel's carried pushers stay in its velocity.
     */
    private void recountPushersAfterPlayer(boolean riders) {
        if (player.isBedrockMovement()) return;
        if (!player.packetStateData.playerLoadedIntoLevel
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_4)) return;
        PredictionResult lastPrediction =
                player.checkManager.getSimulationProcessor().getLastPrediction();
        if (lastPrediction == null) return;
        if (riders) WorldStageBuilder.recountRidersTickingAfterPlayer(player, lastPrediction);
        else WorldStageBuilder.recountCollidingTickingAfterPlayer(player, lastPrediction);
    }

    private void tickEntityInterpolationAtClientTickEnd(
            boolean holdAfterSelf, boolean receivedClientTickEnd, Predicate<PacketEntity> steps) {
        tickEntitiesAfterTravel();
        player.compensatedEntities.onClientTick();
        boolean tickingReliably = receivedClientTickEnd || player.isTickingReliablyFor(3);
        if (player.isBedrockMovement()) {
            PacketEntity controlledVehicle = BedrockVehicleControl.controlledVehicle(player);
            player.compensatedEntities.forEachTrackedEntity(
                    entity -> tickBedrockEntityAtClientTickEnd(entity, controlledVehicle, tickingReliably));
            return;
        }
        CompensatedVehicleState vehicles = player.compensatedEntities.vehicles;
        PacketEntity velocityVehicle = vehicles.getVelocityMovementVehicle();
        PacketEntity locallyTickedRoot = velocityVehicle != null
                        && velocityVehicle == player.compensatedEntities.selfRidingRoot()
                        && vehicles.isLocallyTickedVelocityRoot(velocityVehicle)
                ? velocityVehicle
                : null;
        Consumer<PacketEntity> tick = entity -> {
            if (steps.test(entity)) tickJavaEntity(entity, vehicles, locallyTickedRoot, tickingReliably);
        };
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)) {
            player.compensatedEntities.findRideTicks();
            entitiesHeldAfterTravel = player.compensatedEntities.tickClientEntities(tick, holdAfterSelf);
        } else {
            player.compensatedEntities.seatHeldRiders();
            player.compensatedEntities.findRideTicks();
            entitiesHeldAfterTravel = tickInEntityMapOrder(tick, holdAfterSelf);
        }
    }

    private void tickJavaEntity(
            PacketEntity entity,
            CompensatedVehicleState vehicles,
            @Nullable PacketEntity locallyTickedRoot,
            boolean highBound) {
        if (entity.keptFallDistance != 0.0) JavaFallDistance.tickKept(player, entity);
        if (entity instanceof PacketEntityHorse horse) {
            tickHorseAtClientTickEnd(horse, vehicles, locallyTickedRoot, highBound);
        } else {
            tickJavaEntityAtClientTickEnd(entity, vehicles, locallyTickedRoot, highBound);
        }
    }

    /** One client tick of the vehicle that carries the local player as a passenger, and of all it carries. */
    public void tickOwnVehicle() {
        CompensatedVehicleState vehicles = player.compensatedEntities.vehicles;
        player.compensatedEntities.tickOwnTree(entity -> tickJavaEntity(entity, vehicles, null, true));
    }

    /**
     * Entity map order is not the client's: a projectile stops at the dragon parts its own place in the client's order
     * gives it, which it reads once every dragon has ticked. Returns whether the entities after the local player wait for
     * its tick-end travel, which they do only with no dragon to read.
     */
    private boolean tickInEntityMapOrder(Consumer<PacketEntity> tick, boolean holdAfterSelf) {
        CompensatedEntities entities = player.compensatedEntities;
        if (entities.enderDragons().isEmpty()) {
            if (holdAfterSelf) return entities.forEachTrackedEntityBeforeSelf(tick);
            entities.forEachTrackedEntity(tick);
            return false;
        }
        // CheckManager goes on after an exception in a tick, which leaves that tick's projectiles here.
        projectilesAfterDragons.clear();
        entities.forEachTrackedEntity(entity -> {
            if (entity instanceof PacketEntityHurtingProjectile projectile) projectilesAfterDragons.add(projectile);
            else tick.accept(entity);
        });
        projectilesAfterDragons.forEach(tick);
        projectilesAfterDragons.clear();
        return false;
    }

    /** Minecraft#tick sends ServerboundClientTickEndPacket after every ClientLevel#tickEntities. */
    private boolean receivedClientTickEnd() {
        return !player.isBedrockMovement()
                && player.checkManager.isDispatchingTickEnd()
                && player.user.getCultConnection().runtime().supports(ServerboundPackets.CLIENT_TICK_END);
    }

    private void tickBedrockEntityAtClientTickEnd(
            PacketEntity entity, @Nullable PacketEntity controlledVehicle, boolean highBound) {
        if (entity == controlledVehicle) return;
        entity.recordAiStepInterpolation();
        if (player.compensatedEntities.isInBedrockLimbo(entity)) return;
        entity.onMovement(player, highBound);
    }

    /** Whether the entity took its interpolation step here. */
    private boolean tickJavaEntityAtClientTickEnd(
            PacketEntity entity,
            CompensatedVehicleState vehicles,
            @Nullable PacketEntity locallyTickedRoot,
            boolean highBound) {
        entity.recordAiStepInterpolation();
        // Entity#commonTick steps a root the player rides only from LocalPlayer's travel, once the client seats it.
        if (entity == locallyTickedRoot) {
            return false;
        }
        Vec3 beforeStep = entity.clientPhysicalPositionExact ? entity.clientPhysicalPosition : null;
        entity.onMovement(player, highBound);
        vehicles.pushUnsteeredMountByCurrents(entity, beforeStep);
        if (entity == player.compensatedEntities.selfRidingRoot()) entity.hangRestingBat(player);
        Vec3 unpushed = entity.unpushedDeltaMovement() == entity.deltaMovement ? null : entity.unpushedDeltaMovement();
        if (entity.deltaMovement != Vec3.ZERO) {
            vehicles.tickRemoteLivingVelocity(entity);
        }
        vehicles.tickLeftRootStates(entity);
        if (entity.isBoat()) {
            vehicles.tickUncontrolledBoat(entity);
        } else {
            vehicles.pushRiderlessHorseByLocalPlayer(entity, unpushed);
        }
        return true;
    }

    /**
     * A horse's client tick with its head. AbstractHorse#getControllingPassenger is a saddled horse's first passenger
     * when that is a player, and LivingEntity#aiStep runs travelRidden for it while the horse is alive. The local
     * player's yaw at that tick is the one its Rot reports in the same tick. Entity#setOldPosAndRot takes xo and zo
     * before the tick, and Mob#tickHeadTurn reads them after the interpolation step.
     */
    private void tickHorseAtClientTickEnd(
            PacketEntityHorse horse,
            CompensatedVehicleState vehicles,
            @Nullable PacketEntity locallyTickedRoot,
            boolean highBound) {
        PacketEntity first = horse.passengers.isEmpty() ? null : horse.passengers.get(0);
        boolean local = first == player.compensatedEntities.playerEntity;
        boolean controlled = horse.hasSaddle && (local || first instanceof PacketEntityPlayer);
        boolean controlledByLocal = controlled && local && !horse.isDead;
        // Camel#getRiddenRotation keeps the camel's own rotation while it refuses to move.
        boolean controllerYawKnown = controlledByLocal && !(horse instanceof PacketEntityCamel);
        horse.head.tick(
                horse.clientPhysicalPitch,
                horse.clientPhysicalYawCurrent,
                controllerYawKnown ? player.xRot : Float.NaN,
                controlled && !controllerYawKnown,
                controlled && !local);
        Vec3 old = horse.clientPhysicalPositionExact ? horse.clientPhysicalPosition : null;
        boolean stepped =
                tickJavaEntityAtClientTickEnd(horse, vehicles, locallyTickedRoot, highBound);
        boolean refuses = horse instanceof PacketEntityCamel camel
                && camel.refuseToMove(player.compensatedWorld.endedTickGameTime());
        float maxHeadYRot = horse instanceof PacketEntityCamel ? 30.0F : 75.0F;
        boolean turnedAfter = refuses || horse.riding != null;
        Vec3 now = horse.clientPhysicalPosition;
        if (controlledByLocal || refuses) {
            // AbstractHorse#tickRidden leaves the head at the yaw, which BodyRotationControl#clientTick keeps;
            // CamelBodyRotationControl skips clientTick while Camel#refuseToMove.
            horse.head.turnWithBody(false, Float.NaN, maxHeadYRot, turnedAfter);
        } else if (!stepped || old == null || now == null || !horse.clientPhysicalPositionExact) {
            horse.head.turnWithBody(true, Float.NaN, maxHeadYRot, turnedAfter);
        } else {
            double xd = now.x - old.x;
            double zd = now.z - old.z;
            horse.head.turnWithBody(
                    xd * xd + zd * zd > 2.5000003E-7F,
                    horse.clientPhysicalYawCurrent ? horse.clientPhysicalYaw : Float.NaN,
                    maxHeadYRot,
                    turnedAfter);
        }
    }

    /**
     * ClientPacketListener#handleRotateMob: LivingEntity#lerpHeadTo lerps the head to the sent yaw over three of the
     * entity's ticks. AbstractHorse#addPassenger reads that head yaw back.
     */
    @CultPacketHandler
    public void onRotateHead(
            PacketSendEvent<ClientboundRotateHead> event, CultPlayer player, ClientboundRotateHead packet) {
        if (player.isBedrockMovement()) return;
        TrackerData tracked = player.compensatedEntities.getTrackedEntity(packet.entityId());
        if (tracked == null
                || !EntityTypeUtil.isHorseFamily(tracked.getEntityType())
                        && !EntityTypeUtil.isCamelFamily(tracked.getEntityType())) return;
        int entityId = packet.entityId();
        float headYaw = packet.headYaw();
        whenHandled(event, entityProof(), () -> {
            if (player.compensatedEntities.getEntity(entityId) instanceof PacketEntityHorse horse) {
                horse.head.lerpTo(headYaw);
            }
        });
    }

    /**
     * AbstractHorse#addPassenger turns a rider it gains with Entity#absSnapRotationTo to LivingEntity#getViewYRot(0)
     * and Entity#getViewXRot(0); ClientPacketListener#handleSetEntityPassengersPacket gives it the local player again on
     * every set_passengers that lists it.
     */
    private void turnToHorseLook(PacketEntityHorse horse) {
        player.serverTurns++;
        if (!horse.head.knowsRiderLook(horse.clientPhysicalYawCurrent)) {
            horse.head.riderLooks(player.horseMountLook, horse.clientPhysicalPitch);
            return;
        }
        player.horseMountLook.clear();
        player.snapLook(horse.head.riderYaw(), horse.head.riderPitch(horse.clientPhysicalPitch));
    }

    // Keep the compensated camera entity synchronized.
    @CultPacketHandler
    public void onSetCamera(
            PacketSendEvent<ClientboundSetCamera> event, CultPlayer player, ClientboundSetCamera packet) {
        player.cameraEntity.onSetCamera(packet.entityId());
    }

    @CultPacketHandler
    public void onAddEntity(
            PacketSendEvent<ClientboundAddEntity> event, CultPlayer player, ClientboundAddEntity packet) {
        if (removedPlayerVehicleId == packet.entityId()) {
            removedPlayerVehicleId = Integer.MIN_VALUE;
        }
        // ClientLevel#addEntity first discards the entity holding this ID, which leaves the player without it as a
        // passenger.
        boolean changesSelfPassengers = !player.isBedrockMovement()
                && packet.entityId() != player.entityID
                && player.compensatedEntities.mayChangeSelfPassengers(List.of(packet.entityId()));
        // A removal and a respawn of one id in the same flush share its ping and apply in packet order.
        int transaction = proveHandled(event, Proof.SAME_TASK);
        if (changesSelfPassengers) player.compensatedEntities.markSelfPassengersChange(transaction);
        if (packet.data() == player.entityID
                && (packet.entityType().equals("minecraft:wind_charge")
                        || packet.entityType().equals("minecraft:ender_pearl"))) {
            player.clientSideProjectiles.projectileSent(packet.entityId());
        }
        var model =
                player.user.getCultConnection().dispatcher().runtime().data().version();
        var client = player.getClientProtocol();
        // Older clients simulate Via's fallback type, e.g. a non-solid ghast for a happy ghast.
        String type = client == null
                ? packet.entityType()
                : ac.cult.cultac.protocol.data.ModelIdMappings.clientVisibleEntity(packet.entityType(), model, client);
        addEntity(
                packet.entityId(),
                java.util.Objects.requireNonNull(
                                ac.cult.blocksim.entity.EntityTypes.defaults().byKey(type),
                                "Unknown model entity " + type)
                        .id(),
                new Vec3(
                        packet.position().x(),
                        packet.position().y(),
                        packet.position().z()),
                packet.yaw(),
                packet.pitch(),
                packet.headYaw(),
                packet.data(),
                transaction,
                packet.uuid(),
                PacketCodecUtil.clientVelocityFromObserved(
                        event.getDecodedProtocol(),
                        player.getClientVersion(),
                        Vec3.of(
                                packet.velocity().x(),
                                packet.velocity().y(),
                                packet.velocity().z())));
    }

    @CultPacketHandler
    public void onSetEntityMotion(
            PacketSendEvent<ClientboundEntityMotion> event, CultPlayer player, ClientboundEntityMotion packet) {
        ClientboundEntityMotion motion = packet;
        player.compensatedEntities.clientItems.motionSent(
                motion.entityId(), motion.velocity().x(), motion.velocity().y(), motion.velocity().z());
        if (player.isBedrockMovement() && motion.entityId() != player.entityID) return;
        DisplayTracker untracked = player.compensatedEntities.displays.untracked(motion.entityId());
        if (untracked != null) {
            untracked.setDeltaMovement(PacketCodecUtil.clientVelocityFromObserved(
                    event.getDecodedProtocol(),
                    player.getClientVersion(),
                    Vec3.of(
                            motion.velocity().x(),
                            motion.velocity().y(),
                            motion.velocity().z())));
            return;
        }
        int velocityTransaction = player.checkManager.getKnockbackHandler().handleEntityVelocity(event, packet);
        if (velocityTransaction <= 0 && readsVelocityOnReceipt(motion.entityId())) {
            velocityTransaction = proveHandled(event, entityProof());
        }
        if (velocityTransaction <= 0) {
            velocityTransaction = player.lastTransactionSent.get();
        }
        Vec3 movement = PacketCodecUtil.clientVelocityFromObserved(
                event.getDecodedProtocol(),
                player.getClientVersion(),
                Vec3.of(
                        motion.velocity().x(),
                        motion.velocity().y(),
                        motion.velocity().z()));
        int packetHandlerDeltaSequence = recordPacketHandlerDeltaMovement(motion.entityId(), movement);
        player.latencyUtils.addRealTimeTask(velocityTransaction, () -> {
            PacketEntity entity = player.compensatedEntities.getEntity(motion.entityId());
            if (entity != null) {
                if (!player.compensatedEntities.vehicles.applyClientboundVehicleVelocity(entity, movement)) {
                    entity.deltaMovement = movement;
                }
                if (entity == player.compensatedEntities.playerEntity) {
                    player.checkManager.getSimulationProcessor().replaceRideTickVelocity(movement);
                }
                player.compensatedEntities.vehicles.itemSteeredStates().always(entity, () -> {
                    if (!player.compensatedEntities.vehicles.applyClientboundVehicleVelocity(entity, movement)) {
                        entity.deltaMovement = movement;
                    }
                });
            }
            clearPacketHandlerDeltaMovement(motion.entityId(), packetHandlerDeltaSequence);
        });
    }

    /**
     * ClientPacketListener#handleAddEntityMotion: Entity#lerpMotion of the entity's delta movement plus the impulse,
     * which ServerExplosion#hurtEntities sends for the entity its receiver moves. ExplosionHandler owns the local
     * player's.
     */
    @CultPacketHandler
    public void onAddEntityMotion(
            PacketSendEvent<ClientboundAddEntityMotion> event, CultPlayer player, ClientboundAddEntityMotion packet) {
        int entityId = packet.entityId();
        if (entityId == player.entityID) return;
        player.compensatedEntities.clientItems.motionSent(
                entityId, packet.impulse().x(), packet.impulse().y(), packet.impulse().z());
        if (player.isBedrockMovement()) return;
        Vec3 impulse = new Vec3(
                packet.impulse().x(), packet.impulse().y(), packet.impulse().z());
        PacketEntity controlled = player.compensatedEntities.vehicles.getVelocityMovementVehicle();
        if (controlled != null && controlled.getEntityId() == entityId) {
            player.checkManager.getListener(VehiclePredictionRunner.class).onVehicleVelocity();
        }
        int transaction = readsVelocityOnReceipt(entityId)
                ? proveHandled(event, entityProof())
                : player.lastTransactionSent.get();
        Vec3 sent = packetHandlerDeltaMovementSource(player.compensatedEntities.getEntity(entityId));
        int packetHandlerDeltaSequence = recordPacketHandlerDeltaMovement(entityId, sent.add(impulse));
        player.latencyUtils.addRealTimeTask(transaction, () -> {
            PacketEntity entity = player.compensatedEntities.getEntity(entityId);
            if (entity != null && !player.compensatedEntities.vehicles.addClientboundVehicleVelocity(entity, impulse)) {
                entity.deltaMovement = entity.deltaMovement.add(impulse);
            }
            if (entity != null) {
                player.compensatedEntities.vehicles.itemSteeredStates().always(entity, () -> {
                    if (!player.compensatedEntities.vehicles.addClientboundVehicleVelocity(entity, impulse)) {
                        entity.deltaMovement = entity.deltaMovement.add(impulse);
                    }
                });
            }
            clearPacketHandlerDeltaMovement(entityId, packetHandlerDeltaSequence);
        });
    }

    /**
     * ClientPacketListener#handleProjectilePowerPacket: an AbstractHurtingProjectile takes the sent acceleration power,
     * which applyInertia adds along its delta movement each tick. ServerEntity#sendChanges bundles it after the
     * projectile's set_entity_motion.
     */
    @CultPacketHandler
    public void onProjectilePower(
            PacketSendEvent<ClientboundProjectilePower> event, CultPlayer player, ClientboundProjectilePower packet) {
        if (player.isBedrockMovement()) return;
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_21_11)) return;
        int entityId = packet.entityId();
        double accelerationPower = packet.accelerationPower();
        whenHandled(event, entityProof(), () -> {
            if (player.compensatedEntities.getEntity(entityId) instanceof PacketEntityHurtingProjectile projectile) {
                projectile.setAccelerationPower(accelerationPower);
            }
        });
    }

    // Movement, projectile, falling block and primed TNT ticks, a mount's aiStep and pushes, and the camera's
    // Entity#getKnownMovement consume receipt-time velocity.
    // Other entities retain it until a later proven packet makes them the vehicle.
    private boolean readsVelocityOnReceipt(int entityId) {
        Integer serverVehicle = player.compensatedEntities.vehicles.serverPlayerVehicle;
        TrackerData tracked = player.compensatedEntities.getTrackedEntity(entityId);
        PacketEntity entity = player.compensatedEntities.getEntity(entityId);
        return entityId == player.entityID
                || serverVehicle != null && serverVehicle == entityId
                || player.cameraEntity.isServerCamera(entityId)
                || entity instanceof PacketEntityHurtingProjectile
                || entity instanceof PacketEntityMovingBlock
                || entity instanceof PacketEntityHook
                || tracked != null
                        && (PacketEntityHurtingProjectile.isHurtingProjectile(tracked.getEntityType())
                                || PacketEntityMovingBlock.isMovingBlock(player, tracked.getEntityType())
                                || tracked.getEntityType() == EntityTypeIds.FISHING_BOBBER
                                || isSteerableMob(tracked.getEntityType()));
    }

    /** Whether a mob of {@code type} can travel on its rider's input, from the delta movement its own ticks left. */
    private static boolean isSteerableMob(int type) {
        return EntityTypeUtil.isHorseFamily(type)
                || EntityTypeUtil.isCamelFamily(type)
                || EntityTypeUtil.isHappyGhast(type)
                || EntityTypeUtil.isNautilusFamily(type)
                || type == EntityTypeIds.PIG
                || type == EntityTypeIds.STRIDER;
    }

    @CultPacketHandler
    public void onMoveEntity(
            PacketSendEvent<ClientboundMoveEntity> event, CultPlayer player, ClientboundMoveEntity packet) {
        if (packet == MoveEntityCodec.SUNK) {
            SunkMove move = event.getUser().getCultConnection().sunkMove();
            onMoveEntity(
                    event,
                    player,
                    move.entityId(),
                    null,
                    move.steps() == 0 ? null : move,
                    move.x(),
                    move.y(),
                    move.z(),
                    move.yaw(),
                    move.pitch(),
                    move.onGround(),
                    move.hasPosition(),
                    move.hasRotation());
            return;
        }
        EntityDelta.Stepped stepped = packet.delta() instanceof EntityDelta.Stepped steps ? steps : null;
        EntityDelta.Linear linear = stepped == null ? (EntityDelta.Linear) packet.delta() : EntityDelta.ZERO;
        onMoveEntity(
                event,
                player,
                packet.entityId(),
                stepped,
                null,
                linear.x(),
                linear.y(),
                linear.z(),
                packet.yaw(),
                packet.pitch(),
                packet.onGround(),
                packet.hasPosition(),
                packet.hasRotation());
    }

    /**
     * A move whose delta is {@code stepped}, or the steps of {@code sunkSteps}, or the linear {@code dx}, {@code dy},
     * {@code dz} when both are null.
     */
    private void onMoveEntity(
            PacketSendEvent<?> event,
            CultPlayer player,
            int entityId,
            EntityDelta.Stepped stepped,
            SunkMove sunkSteps,
            short dx,
            short dy,
            short dz,
            float yaw,
            float pitch,
            boolean onGround,
            boolean hasPosition,
            boolean hasRotation) {
        if (player.getClientVersion().isOlderThan(ClientVersion.V_26_3)) {
            // Pre-26.3 clients receive three shorts. ViaBackwards 26.3->26.2
            // (EntityPacketRewriter26_3#handleMovePos) sums a stepped delta into one.
            var delta = stepped != null ? linearDelta(stepped) : sunkSteps != null ? linearDelta(sunkSteps) : null;
            handleMoveEntity(
                    event,
                    legacyRelativeEntityPacket(
                            entityId,
                            hasPosition,
                            delta == null ? dx : delta.x(),
                            delta == null ? dy : delta.y(),
                            delta == null ? dz : delta.z(),
                            hasRotation,
                            yaw,
                            pitch,
                            onGround));
            return;
        }
        TrackerData tracked = player.compensatedEntities.getTrackedEntity(entityId);
        if (tracked == null) return; // The client also discards movement for an unknown entity.
        // ClientPacketListener#handleMoveEntity only updates the position codec
        // for local-authoritative roots. Applying interpolation waits for the
        // mounted tick's Rot+MoveVehicle or Rot+TickEnd proof.
        handleMoveEntity(
                event,
                decodedRelativeEntityPacket(
                        entityId,
                        stepped,
                        sunkSteps,
                        dx,
                        dy,
                        dz,
                        yaw,
                        pitch,
                        onGround,
                        hasPosition,
                        hasRotation,
                        tracked),
                tracked);
    }

    /** The move decoded against a copy of the codec base; only the packet handler commits the endpoint. */
    private EntityMovement decodedRelativeEntityPacket(
            int entityId,
            EntityDelta.Stepped stepped,
            SunkMove sunkSteps,
            short dx,
            short dy,
            short dz,
            float yaw,
            float pitch,
            boolean onGround,
            boolean hasPosition,
            boolean hasRotation,
            TrackerData tracked) {
        double x = tracked.getCodecBaseX();
        double y = tracked.getCodecBaseY();
        double z = tracked.getCodecBaseZ();
        if (hasPosition) {
            EntityPositionPath path;
            if (sunkSteps != null) {
                path = decodeRelative(sunkSteps, new Vec3(x, y, z));
                if (receivesViaSteppedPaths()) path = viaSteppedPath(path.endPosition());
            } else if (stepped == null) {
                x = PacketCodecUtil.decodeRelativeEntityCoordinate(x, (long) dx);
                y = PacketCodecUtil.decodeRelativeEntityCoordinate(y, (long) dy);
                z = PacketCodecUtil.decodeRelativeEntityCoordinate(z, (long) dz);
                path = receivesViaSteppedPaths() ? viaSteppedPath(new Vec3(x, y, z)) : null;
            } else {
                path = EntityPositionPath.decodeRelative(stepped, new Vec3(x, y, z));
                if (receivesViaSteppedPaths()) path = viaSteppedPath(path.endPosition());
            }
            if (path != null) {
                return relativeEntityPacket(entityId, true, path, hasRotation, yaw, pitch, onGround);
            }
        }
        return linearRelativeEntityPacket(entityId, hasPosition, x, y, z, hasRotation, yaw, pitch, onGround);
    }

    @CultPacketHandler
    public void onTeleportEntity(
            PacketSendEvent<ClientboundTeleportEntity> event, CultPlayer player, ClientboundTeleportEntity teleport) {
        if (teleport.entityId() == player.entityID) return;
        TeleportChange change = new TeleportChange(
                new Vec3(
                        teleport.position().x(),
                        teleport.position().y(),
                        teleport.position().z()),
                new Vec3(
                        teleport.delta().x(),
                        teleport.delta().y(),
                        teleport.delta().z()),
                teleport.yaw(),
                teleport.pitch());
        RelativeFlag packetFlags = new RelativeFlag(Relative.pack(teleport.relatives()));
        if (teleport.entityId() == removedPlayerVehicleId) {
            handleRemovedPlayerVehicleTeleport(event, change, packetFlags);
            return;
        }
        PacketEntity entity = player.compensatedEntities.getEntity(teleport.entityId());
        // ClientPacketListener#handleTeleportEntity sets the deltaMovement of the vehicle the player steers, too.
        if (entity != null && entity == player.compensatedEntities.vehicles.getVelocityMovementVehicle()) {
            player.checkManager.getListener(VehiclePredictionRunner.class).onVehicleVelocity();
        }
        TrackerData data = player.compensatedEntities.getTrackedEntity(teleport.entityId());
        PacketHandlerEntityTransform source = packetHandlerTransformSource(entity, data, transformScratch);
        Vec3 sourcePosition = source.position();
        float sourceYaw = source.yRot;
        float sourcePitch = source.xRot;
        Vec3 pos = calculateAbsolutePosition(sourcePosition, change.position(), packetFlags);
        float finalYaw = calculateAbsoluteYaw(sourceYaw, change.yRot(), packetFlags);
        float finalPitch = calculateAbsolutePitch(sourcePitch, change.xRot(), packetFlags);
        Vec3 sourceDelta = teleportSourceDeltaMovement(entity);
        Vec3 finalDelta = calculateAbsoluteDelta(
                sourceDelta, change.deltaMovement(), sourceYaw, sourcePitch, finalYaw, finalPitch, packetFlags);
        int packetHandlerDeltaSequence = recordPacketHandlerDeltaMovement(teleport.entityId(), finalDelta);
        DeltaMovementChange deltaMovementChange = DeltaMovementChange.fixed(finalDelta, packetHandlerDeltaSequence);
        // ClientPacketListener#handleTeleportEntity adds a relative X/Y/Z to the client's own position.
        int relativePosition = RelativeFlag.X.getMask() | RelativeFlag.Y.getMask() | RelativeFlag.Z.getMask();
        boolean relativeToClientPosition = (packetFlags.getMask() & relativePosition) != 0;
        EntityMovement movement = teleportEntityPacket(
                teleport.entityId(),
                pos,
                finalYaw,
                finalPitch,
                teleport.onGround(),
                deltaMovementChange,
                relativeToClientPosition);
        // PositionMoveRotation#calculateAbsolute adds a relative rotation or delta to the client's own, too.
        if (packetFlags.getMask() != 0) {
            movement.clientChange = change;
            movement.clientFlags = packetFlags;
        }
        handleMoveEntity(event, movement, data);
        // After the teleport's own position, which alone would show a held item at rest.
        if (packetFlags.getMask() != 0) {
            player.compensatedEntities.clientItems.movingSent(teleport.entityId());
        } else {
            player.compensatedEntities.clientItems.motionSent(
                    teleport.entityId(), teleport.delta().x(), teleport.delta().y(), teleport.delta().z());
        }
    }

    private void handleRemovedPlayerVehicleTeleport(
            PacketSendEvent<?> event, TeleportChange change, RelativeFlag packetFlags) {
        if (player.isBedrockMovement()) return;
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)) {
            // 26.3 ClientPacketListener#handleTeleportEntity still remaps a removed
            // vehicle's teleport onto the player, but no longer sends a PosRot echo.
            // The trailing proof places this rebase before the next actual travel.
            // Are you drunk Mojang??? I certainly am after reading your fucking code.
            int proofTransaction = proveHandled(event, Proof.BEFORE_NEXT_TICK);
            Runnable apply = () -> {
                Vec3 previous = new Vec3(player.x, player.y, player.z);
                Vec3 position = calculateAbsolutePosition(previous, change.position(), packetFlags);
                float sourceYaw = player.xRot, sourcePitch = player.yRot;
                float yaw = calculateAbsoluteYaw(sourceYaw, change.yRot(), packetFlags);
                float pitch = calculateAbsolutePitch(sourcePitch, change.xRot(), packetFlags);
                TeleportAcceptData accepted = new TeleportAcceptData();
                accepted.setTeleport(true);
                // Before 26.3 the PosRot echo of this exact position is the matched response.
                accepted.setMatchedTeleportPosition(true);
                TeleportData data = new TeleportData(
                        position,
                        packetFlags,
                        change.deltaMovement(),
                        proofTransaction,
                        0,
                        sourceYaw,
                        sourcePitch,
                        yaw,
                        pitch);
                data.setRoundedMth(player.trigHandler.roundsMth());
                accepted.setTeleportData(data);
                CheckManagerListener.applyTeleportResponse(player, accepted, yaw, pitch);
            };
            player.latencyUtils.addRealTimeTask(proofTransaction, apply);
            return;
        }
        Vec3 position =
                calculateAbsolutePosition(new Vec3(player.x, player.y, player.z), change.position(), packetFlags);
        float finalYaw = calculateAbsoluteYaw(player.xRot, change.yRot(), packetFlags);
        float finalPitch = calculateAbsolutePitch(player.yRot, change.xRot(), packetFlags);
        Vec3 deltaMovement = calculateAbsoluteDelta(
                Vec3.ZERO, change.deltaMovement(), player.xRot, player.yRot, finalYaw, finalPitch, packetFlags);
        int proofTransaction = proof(event, Proof.AFTER_RESPONSE);

        player.getSetbackTeleportUtil()
                .javaTeleports()
                .addImmediatePlayerTeleport(
                        position,
                        deltaMovement,
                        new RelativeFlag(0),
                        proofTransaction,
                        player.xRot,
                        player.yRot,
                        finalYaw,
                        finalPitch);
    }

    /**
     * The transform the packet handler starts from, written into {@code out}: the one a packet handled in this client
     * tick wrote, else the client's current transform.
     */
    private PacketHandlerEntityTransform packetHandlerTransformSource(
            PacketEntity entity, TrackerData data, PacketHandlerEntityTransform out) {
        if (entity != null && data != null && data.hasHandlerTransformIn(transformTick)) {
            return out.set(
                    data.getHandlerX(),
                    data.getHandlerY(),
                    data.getHandlerZ(),
                    data.getHandlerYRot(),
                    data.getHandlerXRot());
        }
        ReachInterpolationData interpolationTarget = teleportSourceInterpolationTarget(entity);
        if (interpolationTarget != null) {
            // MCP-Reborn PositionMoveRotation#of(entity) reads the current
            // InterpolationHandler target in the packet handler. The next
            // InterpolationHandler#interpolate carry happens later, during the
            // entity tick, so do not pre-carry the target here.
            return out.set(
                    interpolationTarget.targetCenterX(),
                    interpolationTarget.targetMinY(),
                    interpolationTarget.targetCenterZ(),
                    interpolationTarget.getTargetYaw(),
                    interpolationTarget.getTargetPitch());
        }

        if (entity != null && entity.clientPhysicalPosition != null) {
            // MCP-Reborn PositionMoveRotation#of(entity) reads the client entity's
            // current position/yaw/pitch when no interpolation target is active.
            // TrackerData is the latest server-authored position Cult sent to the
            // client; it can be ahead of the transaction-proven client shadow.
            return out.set(
                    entity.clientPhysicalPosition.x,
                    entity.clientPhysicalPosition.y,
                    entity.clientPhysicalPosition.z,
                    entity.clientPhysicalYaw,
                    entity.clientPhysicalPitch);
        }

        if (data != null) {
            return out.set(data.getX(), data.getY(), data.getZ(), data.getXRot(), data.getYRot());
        }

        return out.set(0.0D, 0.0D, 0.0D, 0.0F, 0.0F);
    }

    private Vec3 teleportSourceDeltaMovement(PacketEntity entity) {
        // MCP-Reborn PositionMoveRotation#of(entity) reads Entity#getKnownMovement.
        // Player-controlled ridden entities use the controlling player's known
        // movement there; non-controlled entities use their own packet-handler delta.
        if (entity != null && entity == player.compensatedEntities.vehicles.getVelocityMovementVehicle()) {
            return player.compensatedEntities.getSelf().deltaMovement;
        }

        return packetHandlerDeltaMovementSource(entity);
    }

    private ReachInterpolationData teleportSourceInterpolationTarget(PacketEntity entity) {
        if (entity == null
                || entity.newPacketLocation == null
                || !entity.newPacketLocation.hasActiveInterpolationTarget()) {
            return null;
        }

        return entity.newPacketLocation;
    }

    private Vec3 positionFromPacketEntityBox(SimpleCollisionBox box) {
        return new Vec3((box.maxX - box.minX) / 2.0D + box.minX, box.minY, (box.maxZ - box.minZ) / 2.0D + box.minZ);
    }

    private static EntityDelta.Linear linearDelta(EntityDelta.Stepped delta) {
        int x = 0, y = 0, z = 0;
        for (var step : delta.steps()) {
            x += step.x();
            y += step.y();
            z += step.z();
        }
        return new EntityDelta.Linear((short) x, (short) y, (short) z);
    }

    private static EntityDelta.Linear linearDelta(SunkMove move) {
        int x = 0, y = 0, z = 0;
        for (int i = 0; i < move.steps(); i++) {
            x += move.stepX(i);
            y += move.stepY(i);
            z += move.stepZ(i);
        }
        return new EntityDelta.Linear((short) x, (short) y, (short) z);
    }

    /** {@link EntityPositionPath#decodeRelative} of the held move's steps. */
    private static EntityPositionPath decodeRelative(SunkMove move, Vec3 base) {
        int count = move.steps();
        List<EntityPositionPath.Step> steps = new ArrayList<>(count);
        Vec3 position = base;
        for (int i = 0; i < count; i++) {
            position =
                    PacketCodecUtil.decodeRelativeEntityPosition(position, move.stepX(i), move.stepY(i), move.stepZ(i));
            steps.add(new EntityPositionPath.Step(position, move.stepTicks(i)));
        }
        return new EntityPositionPath(position, steps, move.startImmediately());
    }

    @CultPacketHandler
    public void onEntityPositionSync(
            PacketSendEvent<ClientboundEntityPositionSync> event,
            CultPlayer player,
            ClientboundEntityPositionSync packet) {
        if (packet == EntityPositionSyncCodec.SUNK) {
            SunkPositionSync sync = event.getUser().getCultConnection().sunkPositionSync();
            EntityPositionPath path = EntityPositionPath.linear(new Vec3(sync.x(), sync.y(), sync.z()));
            handleMoveEntity(
                    event,
                    positionSyncPacket(
                                    sync.entityId(),
                                    receivesViaSteppedPaths() ? viaSteppedPath(path.endPosition()) : path,
                                    sync.yaw(),
                                    sync.pitch(),
                                    sync.onGround())
                            .headSync(headSync(sync.hasHeadYaw()), sync.headYaw()));
            return;
        }
        PositionPath position = packet.position();
        // ViaBackwards 26.3->26.2 keeps only a stepped path's final position.
        if (player.getClientVersion().isOlderThan(ClientVersion.V_26_3))
            position = new PositionPath.Linear(position.endPosition());
        handleMoveEntity(
                event,
                positionSyncPacket(
                                packet.entityId(),
                                receivesViaSteppedPaths()
                                        ? viaSteppedPath(EntityPositionPath.fromProtocol(position)
                                                .endPosition())
                                        : EntityPositionPath.fromProtocol(position),
                                packet.yaw(),
                                packet.pitch(),
                                packet.onGround())
                        .headSync(headSync(packet.hasHeadYaw()), packet.headYaw()));
    }

    /**
     * From 26.4 ClientPacketListener#handleEntityPositionSync gives the sync's yHeadRot to Entity#lerpHeadTo, and
     * ServerEntity then sends no rotate_head for it.
     */
    private HeadSync headSync(boolean hasHeadYaw) {
        if (player.isBedrockMovement() || player.getClientVersion().isOlderThan(ClientVersion.V_26_4))
            return HeadSync.NONE;
        return hasHeadYaw ? HeadSync.SENT_WITH_SYNC : HeadSync.LAST_SENT;
    }

    /** A 26.3 Java client behind ViaVersion on a pre-26.3 host. */
    private boolean receivesViaSteppedPaths() {
        return !player.isBedrockMovement()
                && !player.getObservedProtocol().atLeast(ProtocolVersion.V26_3)
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3);
    }

    /**
     * The path a 26.3 client receives for a pre-26.3 host's positioned move or position sync: ViaVersion's
     * {@code EntityPacketRewriter26_3} sends it as one step of {@code INTERPOLATION_STEP_TICKS}.
     */
    private static EntityPositionPath viaSteppedPath(Vec3 position) {
        return new EntityPositionPath(
                position, List.of(new EntityPositionPath.Step(position, VIA_INTERPOLATION_STEP_TICKS)));
    }

    @CultPacketHandler
    public void onMoveMinecart(
            PacketSendEvent<ClientboundMoveMinecart> event, CultPlayer player, ClientboundMoveMinecart packet) {
        if (packet.steps().isEmpty()) return;
        var step = packet.steps().getLast();
        var position = step.position();
        // Wire decoding has already applied the native rotation-byte quantization.
        handleMoveEntity(
                event,
                minecartPacket(packet.entityId(), position.x(), position.y(), position.z(), step.yaw(), step.pitch()));
    }

    @CultPacketHandler
    public void onSetEntityData(PacketSendEvent<EntityMetadata> event, CultPlayer player, EntityMetadata packet) {
        List<EntityMetadata.Entry> metadata = packet.packedItems();
        DisplayTracker untracked = player.compensatedEntities.displays.untracked(packet.id());
        if (untracked != null) {
            untracked.onData(metadata);
            return;
        }
        // DATA_HEALTH_ID controls LivingEntity#isImmobile, independently of SET_HEALTH: the local player's next
        // aiStep reads it.
        boolean selfHealth = !player.isBedrockMovement()
                && packet.id() == player.entityID
                && WatchableIndexUtil.has(metadata, WatchableIndexUtil.LIVING_HEALTH);
        int proven = proveHandled(event, selfHealth ? Proof.BEFORE_NEXT_TICK : entityProof());
        player.latencyUtils.addEntityDataTask(proven, packet);
        retirePoseAt(packet.id(), metadata, proven);
    }

    /** Retires the entity's size replacements at {@code proven} when the metadata replaces its pose. */
    private void retirePoseAt(int entityId, List<EntityMetadata.Entry> metadata, int proven) {
        if (WatchableIndexUtil.has(metadata, WatchableIndexUtil.ENTITY_POSE)) {
            retireSizeAt(entityId, proven);
        }
    }

    @CultPacketHandler
    public void onSetEquipment(
            PacketSendEvent<InventoryPackets.Equipment> event, CultPlayer player, InventoryPackets.Equipment packet) {
        Integer serverVehicle = player.compensatedEntities.vehicles.serverPlayerVehicle;
        // A saddle or harness hands the rider control of the root at the client tick after
        // ClientPacketListener#handleSetEquipment.
        boolean vehicle = serverVehicle != null && serverVehicle == packet.entityId();
        whenHandled(
                event,
                vehicle ? Proof.BEFORE_NEXT_TICK : entityProof(),
                () -> player.compensatedEntities.updateEntityEquipment(packet.entityId(), packet.slots()));
    }

    @CultPacketHandler
    public void onUpdateMobEffect(
            PacketSendEvent<ClientboundUpdateMobEffect> event, CultPlayer player, ClientboundUpdateMobEffect packet) {
        MovementEffect type = toMovementEffect(packet.effect());
        if (type == null) {
            return;
        }

        // MobEffectInstance clamps a received VarInt amplifier to 0..255.
        int amplifier =
                !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_20_5)
                        ? Math.clamp(packet.amplifier(), 0, 255)
                        : packet.amplifier();
        final Runnable applyMobEffect = () -> {
            PacketEntity entity = player.compensatedEntities.getEntity(packet.entityId());
            if (entity == null) return;

            entity.addPotionEffect(type, amplifier);
        };
        applyMobEffectChange(event, packet.entityId(), applyMobEffect);
    }

    @CultPacketHandler
    public void onRemoveMobEffect(
            PacketSendEvent<ClientboundRemoveMobEffect> event, CultPlayer player, ClientboundRemoveMobEffect packet) {
        MovementEffect type = toMovementEffect(packet.effect());
        if (type == null) {
            return;
        }

        final Runnable removeMobEffect = () -> {
            PacketEntity entity = player.compensatedEntities.getEntity(packet.entityId());
            if (entity == null) return;

            entity.removePotionEffect(type);
        };
        applyMobEffectChange(event, packet.entityId(), removeMobEffect);
    }

    // ClientPacketListener#handleUpdateMobEffect and #handleRemoveMobEffect change the effect when the client handles
    // the packet; the local player's next tick reads its own and its vehicle's.
    private void applyMobEffectChange(PacketSendEvent<?> event, int entityId, Runnable change) {
        whenHandled(
                event,
                isDirectlyAffectingPlayer(player, entityId) ? Proof.BEFORE_NEXT_TICK : entityProof(),
                sinceLastLogin(change));
    }

    /** {@code change}, dropped when it runs after a later login replaced the entities it was sent for. */
    private Runnable sinceLastLogin(Runnable change) {
        if (player.isBedrockMovement()) return change;
        int logins = player.compensatedEntities.loginsSent;
        return () -> {
            if (player.compensatedEntities.loginsSent == logins) change.run();
        };
    }

    @CultPacketHandler
    public void onUpdateAttributes(
            PacketSendEvent<ClientboundUpdateAttributes> event, CultPlayer player, ClientboundUpdateAttributes packet) {
        int entityID = packet.entityId();
        List<AttributeSnapshot> values = packet.attributes();

        // The local player's next tick reads its own and its vehicle's attributes.
        boolean affectsPlayer = entityID == player.entityID || isDirectlyAffectingPlayer(player, entityID);
        int proven = proveHandled(event, affectsPlayer ? Proof.BEFORE_NEXT_TICK : entityProof());
        player.latencyUtils.addRealTimeTask(
                proven, sinceLastLogin(() -> player.compensatedEntities.updateAttributes(entityID, values)));
    }

    // Once the client answers provenAt, entityID's pose replacements proven by it are retired.
    private void retireSizeAt(int entityID, int provenAt) {
        player.latencyUtils.addRealTimeTask(provenAt, () -> {
            PacketEntity entity = player.compensatedEntities.getEntity(entityID);
            if (entity != null) entity.onSizeHandled(provenAt);
        });
    }

    @CultPacketHandler
    public void onEntityEvent(
            PacketSendEvent<ClientboundEntityEvent> event, CultPlayer player, ClientboundEntityEvent packet) {
        int entityId = packet.entityId();
        byte status = packet.status();
        if (status == 9 && entityId == player.entityID && !player.isBedrockMovement()) {
            // Player#handleEntityEvent(9) calls completeUsingItem. The client never completes timed
            // consumption autonomously. Group the event and proof so its replacement is before one
            // precise client tick, retaining only the unreported selected-slot/active-use ambiguity.
            if (player.usesModernJavaItemUse())
                player.latencyUtils.addRealTimeTaskNow(player.clientItemUse::stopReachable);
            var proof = trailingProof(event, List.of());
            player.itemUseBurst.serverComplete(proof);
            if (player.usesModernJavaItemUse()) player.clientItemUse.completionSent();
            Runnable apply = () -> {
                if (player.usesModernJavaItemUse()) {
                    player.clientItemUse.stopHandled();
                    player.clientItemUse.completionHandled();
                    var main = player.getInventory().getHandItem(Hand.MAIN_HAND);
                    var off = player.getInventory().getHandItem(Hand.OFF_HAND);
                    ac.cult.cultac.utils.blockplace.ClientBlockActions.completeUse(player);
                    player.itemUseBurst.clientCompleted(main, off);
                    player.clientItemUse.completed();
                }
                var storage = player.getInventory().inventory.getInventoryStorage();
                player.attackStrength.onServerUseCompletion(
                        slot -> storage.getItem(Inventory.HOTBAR_OFFSET + slot), player.canInstabuild);
            };
            player.latencyUtils.addRealTimeTask(
                    proof != null ? proof.transaction() : player.lastTransactionSent.get() + 1, apply);
        }
        if ((status == 47 || status == 48) && entityId == player.entityID)
            player.itemUseBurst.serverBroke(status == 47 ? Hand.MAIN_HAND : Hand.OFF_HAND);
        if (status == 3) {
            // LivingEntity.handleEntityEvent sets non-player health to zero. Keep the action
            // predicate on the client-confirmed boundary; existing movement death handling stays below.
            whenHandled(event, Proof.BEFORE_NEXT_TICK, () -> {
                // A Bedrock client dies on its own death event; a player who respawns at once is sent no health
                // of zero.
                if (entityId == player.entityID && player.isBedrockMovement()) {
                    player.checkManager.getSimulationProcessor().markBedrockDeath();
                }
                var received = player.compensatedEntities.getEntity(entityId);
                // LivingEntity#handleEntityEvent(3) only plays a Player's death sound; other living entities die.
                if (received != null && received.isLivingEntity() && received.type != EntityTypeIds.PLAYER) {
                    received.actionAlive = false;
                    received.isDead = true;
                    ClientSaddle.refresh(player, received);
                }
            });
        }

        // These are native server status codes, before ViaVersion rewrites the packet. AbstractBoat#handleEntityEvent
        // reads them from 26.3; earlier clients have no handler and keep their boat's velocity.
        if (!player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)
                && (status == 71 || status == 72)) {
            whenHandled(
                    event,
                    Proof.BEFORE_NEXT_TICK,
                    () -> player.compensatedEntities.vehicles.applyBoatBubbleColumnEvent(entityId, status));
            return;
        }

        // From 1.21.6 Ravager#handleEntityEvent(69) pushes the local player, and from 1.21.2 to 1.21.5 the client's own
        // Ravager#aiStep roars once the stun of event 39 runs out; no packet in that tick carries the push.
        boolean roarEvent = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_6);
        if (!player.isBedrockMovement() && status == (roarEvent ? 69 : 39)) {
            PacketEntity entity = player.compensatedEntities.getEntity(entityId);
            if (entity != null && entity.type == EntityTypeIds.RAVAGER) {
                int transaction = proveHandled(event, Proof.BEFORE_NEXT_TICK);
                ExplosionHandler explosions = player.checkManager.getExplosionHandler();
                if (roarEvent) explosions.onRavagerRoar(entityId, transaction);
                else explosions.onRavagerStun(entityId, transaction);
            }
            return;
        }

        if (status == 31) {
            final Runnable applyHookPull = () -> {
                PacketEntity hook = player.compensatedEntities.getEntity(entityId);
                if (!(hook instanceof PacketEntityHook)) return;

                PacketEntityHook hookEntity = (PacketEntityHook) hook;
                PacketEntity vehicle = pulledVehicle(hookEntity.attached);
                if (hookEntity.attached == player.entityID || vehicle != null) {
                    PacketEntity owner = player.compensatedEntities.getEntity(hookEntity.owner);
                    if (owner == null) return;

                    player.compensatedEntities.fishingRodPulls.add(FishingRodPull.of(
                            ownerBox(owner),
                            hookEntity.pullPositions(player),
                            hookEntity.attachedFeet(),
                            BoundingBoxSize.getWidth(player, owner),
                            BoundingBoxSize.getHeight(player, owner),
                            hookEntity.pullHeightReach(),
                            vehicle));
                }
            };
            whenHandled(event, Proof.BEFORE_NEXT_TICK, applyHookPull);
        }

        if (status >= 24 && status <= 28 && entityId == player.entityID) {
            whenHandled(
                    event,
                    Proof.BEFORE_NEXT_TICK,
                    () -> player.compensatedEntities.getSelf().setOpLevel(status - 24));
        }

        if (status == 35 && entityId == player.entityID) {
            PlayerObserver observer = player.observer;
            if (observer != null) observer.totemPopped();
        }
    }

    private SimpleCollisionBox ownerBox(PacketEntity owner) {
        Vec3 seat = owner == player.compensatedEntities.playerEntity ? player.compensatedEntities.currentSeat() : null;
        return seat == null
                ? player.compensatedEntities.currentMovementBox(owner)
                : GetBoundingBox.getPacketEntityBoundingBox(player, seat.x, seat.y, seat.z, owner);
    }

    /** From 26.3 FishingHook#pullEntity pulls every entity that canSimulateMovement: also a vehicle the player steers. */
    private @Nullable PacketEntity pulledVehicle(int entityId) {
        PacketEntity riding = player.compensatedEntities.playerEntity.getRiding();
        return riding != null
                        && riding.getEntityId() == entityId
                        && !player.isBedrockMovement()
                        && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)
                        && player.compensatedEntities.vehicles.canClientAuthoritativelyMoveVisibleRoot(riding)
                ? riding
                : null;
    }

    @CultPacketHandler
    public void onDamageEvent(
            PacketSendEvent<ClientboundDamageEvent> event, CultPlayer player, ClientboundDamageEvent packet) {
        int entityId = packet.entityId();
        if (!(player.compensatedEntities.getEntity(entityId) instanceof PacketEntityStrider)) {
            return;
        }

        whenHandled(event, Proof.BEFORE_NEXT_TICK, () -> applyStriderDamageEvent(entityId));
    }

    private void applyStriderDamageEvent(int entityId) {
        PacketEntity entity = player.compensatedEntities.getEntity(entityId);
        if (entity instanceof PacketEntityStrider strider) {
            strider.handleDamageEvent();
        }
    }

    @CultPacketHandler
    public void onSetPassengers(
            PacketSendEvent<ClientboundSetPassengers> event, CultPlayer player, ClientboundSetPassengers packet) {
        PacketEntity vehicle = player.compensatedEntities.getEntity(packet.vehicleId());
        // ClientPacketListener#handleSetEntityPassengersPacket ignores a vehicle the client does not hold.
        boolean mountsLocalPlayer = packet.passengers().contains(player.entityID)
                && (player.isBedrockMovement()
                        || vehicle != null && !player.compensatedEntities.vehicles.removalSentOf(vehicle)
                        || player.compensatedEntities.getTrackedEntity(packet.vehicleId()) != null);
        int[] passengers =
                packet.passengers().stream().mapToInt(Integer::intValue).toArray();
        for (int passenger : passengers) player.compensatedEntities.clientItems.movingSent(passenger);
        Runnable followDisplays = player.compensatedEntities.displays.passengersSent(packet.vehicleId(), passengers);
        if (followDisplays == null) return;
        Integer immediateVehicle = player.compensatedEntities.vehicles.serverPlayerVehicle;
        boolean delayedVehicleCanStillBeCurrent = immediateVehicle == null
                ? removedPlayerVehicleId != packet.vehicleId()
                : immediateVehicle == packet.vehicleId();
        // ClientPacketListener#handleSetEntityPassengersPacket changes nothing for a list it already applied.
        boolean removesLocalPlayer = !mountsLocalPlayer
                && !player.compensatedEntities.vehicles.hasPendingServerDismountOf(packet.vehicleId())
                && (player.compensatedEntities.vehicles.isServerPlayerPassengerOf(packet.vehicleId())
                        || delayedVehicleCanStillBeCurrent
                                && vehicle != null
                                && vehicle.passengers.contains(player.compensatedEntities.playerEntity));
        boolean setsSelfPassengers = packet.vehicleId() == player.entityID;
        boolean changesSelfPassengers =
                setsSelfPassengers || player.compensatedEntities.mayChangeSelfPassengers(packet.passengers());

        if (removesLocalPlayer) {
            // Entity#stopRiding moves nothing on the client, so the resync keeps the player at its last ride-tick
            // seat, whether or not it controlled the vehicle.
            Vec3 seat = vehicle == null ? null : player.compensatedEntities.dismountSeat(vehicle);
            SelfDismountResyncState dismountResyncState = player.isObserveOnly()
                    ? null
                    : new SelfDismountResyncState(
                            seat != null ? seat : new Vec3(player.x, player.y, player.z),
                            Vec3.ZERO,
                            player.getSetbackTeleportUtil().sender().nextTeleportId());
            CultPlayer.TrackedTransaction proof = proofForSetPassengers(event, null, dismountResyncState);
            int transaction = proof == null ? player.lastTransactionSent.get() + 1 : proof.transaction();
            if (changesSelfPassengers) player.compensatedEntities.markSelfPassengersChange(transaction);
            int vehicleId = packet.vehicleId();
            DismountResync resync =
                    dismountResyncState != null && proof != null ? DismountResync.TELEPORT : DismountResync.NONE;
            player.compensatedEntities.vehicles.setServerVehicleDismount(vehicleId, transaction);
            player.latencyUtils.addRealTimeTask(transaction, () -> {
                followDisplays.run();
                PacketEntity riding = player.compensatedEntities.playerEntity.getRiding();
                Vec3 dismountSeat = riding == null || riding.getEntityId() != vehicleId
                        ? null
                        : player.compensatedEntities.dismountSeat(riding);
                boolean hadRideTick =
                        player.checkManager.getSimulationProcessor().hasRideTick();
                player.compensatedEntities.vehicles.applyVehiclePassengers(vehicleId, passengers);
                if (riding != null && !player.compensatedEntities.getSelf().inVehicle()) {
                    leftVehicle(dismountSeat, hadRideTick, resync);
                }
                player.compensatedEntities.vehicles.clearServerVehicle(vehicleId, transaction);
                // A mount on another vehicle sent since then keeps the answers queued.
                Integer serverVehicle = player.compensatedEntities.vehicles.serverPlayerVehicle;
                if (!player.isBedrockMovement() && serverVehicle != null && serverVehicle != vehicleId) {
                    player.getSetbackTeleportUtil()
                            .vehicleTeleports()
                            .dropAnswersOf(left -> left == vehicleId, transaction);
                }
                // Vehicle-switch state changes at the passenger transaction boundary.
                player.vehicleData.wasVehicleSwitch = true;
            });
            return;
        }

        VehicleMountResyncState mountResyncState = null;
        if (mountsLocalPlayer
                && !player.compensatedEntities.vehicles.isServerPassengerListOf(packet.vehicleId(), passengers)) {
            if (!player.isObserveOnly()
                    && player.compensatedEntities.vehicles.shouldProtocolResyncOnMount(vehicle, passengers)) {
                mountResyncState = vehicleMountResyncState(packet.vehicleId());
            }
        }

        CultPlayer.TrackedTransaction proof = proofForSetPassengers(event, mountResyncState, null);
        int transaction = proof == null ? player.lastTransactionSent.get() + 1 : proof.transaction();
        if (setsSelfPassengers) {
            player.compensatedEntities.sentSelfPassengers(packet.passengers(), transaction);
        } else if (changesSelfPassengers) {
            player.compensatedEntities.markSelfPassengersChange(transaction);
        }
        int vehicleId = packet.vehicleId();
        boolean seatsLocalPlayer =
                mountsLocalPlayer && !player.compensatedEntities.vehicles.isServerPlayerPassengerOf(vehicleId);
        if (mountsLocalPlayer) {
            player.compensatedEntities.vehicles.setServerVehicle(vehicleId, passengers, transaction);
        }
        VehicleMountResyncState resyncState = mountResyncState;
        if (resyncState != null) {
            queueVehicleProtocolResync(transaction, resyncState);
        } else if (seatsLocalPlayer) {
            placeSeatedVehicle(vehicleId, transaction);
        }
        player.latencyUtils.addRealTimeTask(transaction, () -> {
            followDisplays.run();
            PacketEntity mounted = player.compensatedEntities.getEntity(vehicleId);
            boolean firstMount = mountsLocalPlayer && mounted != null && !ridesIndirectly(mounted);
            // Entity#startRiding refuses a vehicle that rides the player, before AbstractHorse#addPassenger.
            if (mountsLocalPlayer
                    && mounted instanceof PacketEntityHorse horse
                    && !player.isBedrockMovement()
                    && !player.compensatedEntities.ridesIndirectly(horse, player.compensatedEntities.getSelf())) {
                turnToHorseLook(horse);
            } else if (mountsLocalPlayer) {
                player.horseMountLook.clear();
            }
            if (mountsLocalPlayer && mounted != null && !player.isBedrockMovement()) {
                var simulation = player.checkManager.getSimulationProcessor();
                if (!player.compensatedEntities.getSelf().inVehicle()) simulation.beginRide();
                else if (!player.compensatedEntities.ridesIndirectly(mounted, player.compensatedEntities.getSelf()))
                    simulation.standForRide();
            }
            player.compensatedEntities.vehicles.applyVehiclePassengers(vehicleId, passengers);
            if (mountsLocalPlayer) {
                player.vehicleData.wasVehicleSwitch = true;
                // A velocity the client handled before this mount was for the player; Entity#rideTick zeroes it.
                if (!player.isBedrockMovement()) {
                    player.checkManager.getKnockbackHandler().clearVelocitiesFromSourceEntity(player.entityID);
                }
            }
            // ClientPacketListener#handleSetEntityPassengersPacket turns a player newly aboard a boat to its yaw.
            if (firstMount && mounted.isBoat()) {
                player.headYaw = mounted.clientPhysicalYaw;
                player.unclampedHeadYaw = Float.NaN;
                player.headArcFrom = Float.NaN;
                player.boatYawBeforeTurn = mounted.clientPhysicalYaw;
                player.mountYaw = mounted.clientPhysicalYaw;
                player.serverTurns++;
                if (!player.isBedrockMovement()) player.boatData.useInputOf(mounted);
            }
            if (resyncState != null) {
                applyVehicleProtocolResync(transaction, resyncState);
            }
        });
    }

    // Entity#hasIndirectPassenger for the local player.
    private boolean ridesIndirectly(PacketEntity vehicle) {
        return player.compensatedEntities.ridesIndirectly(player.compensatedEntities.getSelf(), vehicle);
    }

    /** The trailing proof of a set_passengers and its resync packets, or null when none was written. */
    @Nullable
    private CultPlayer.TrackedTransaction proofForSetPassengers(
            PacketSendEvent<?> event,
            @Nullable VehicleMountResyncState mountResyncState,
            @Nullable SelfDismountResyncState dismountResyncState) {
        List<CultWrite> resyncPackets = player.isObserveOnly()
                ? List.of()
                : resyncPackets(mountResyncState, dismountResyncState);
        if (mountResyncState != null && !resyncPackets.isEmpty()) {
            // ClientPacketListener#handleMoveVehicle answers each resync MoveVehicle. A ping earlier in the flush
            // bundle is answered before those answers, so only a ping of its own after them proves them.
            CultPlayer.TrackedTransaction proof = player.appendResponseProofTransaction(event, resyncPackets);
            if (proof != null && !event.isInsideBundle()) event.bundle();
            return proof;
        }
        return trailingProof(event, resyncPackets);
    }

    private List<CultWrite> resyncPackets(
            @Nullable VehicleMountResyncState mountResyncState, @Nullable SelfDismountResyncState dismountResyncState) {
        var packets = new ArrayList<CultWrite>();
        if (mountResyncState != null && !isBedrockVehicleResync(mountResyncState.vehicleId())) {
            Vec3 snapNudge = mountResyncState.snapNudge();
            if (snapNudge != null) packets.add(vehicleMovePacket(mountResyncState, snapNudge));
            packets.add(vehicleMovePacket(mountResyncState, mountResyncState.position()));
            packets.add(entityMotion(mountResyncState.vehicleId(), mountResyncState.velocity()));
        }
        if (dismountResyncState != null) {
            packets.add(entityMotion(player.entityID, dismountResyncState.velocity()));
            packets.add(selfDismountTeleportPacket(
                    dismountResyncState.teleportId(), dismountResyncState.position(), dismountResyncState.velocity()));
        }
        return packets;
    }

    private static CultWrite entityMotion(int entityId, Vec3 velocity) {
        return new CultWrite(
                new ClientboundEntityMotion(entityId, new Vec3d(velocity.x, velocity.y, velocity.z)), false);
    }

    // queueVehicleProtocolResync records this packet's answer, so PacketServerTeleport must not record it again.
    private CultWrite vehicleMovePacket(VehicleMountResyncState resyncState, Vec3 position) {
        return new CultWrite(
                new ClientboundMoveVehicle(
                        new Vec3d(position.x, position.y, position.z), resyncState.yaw(), resyncState.pitch()),
                true);
    }

    private CultWrite selfDismountTeleportPacket(int teleportId, Vec3 position, Vec3 velocity) {
        return new CultWrite(
                new ClientboundPlayerPosition(
                        teleportId,
                        new Vec3d(position.x, position.y, position.z),
                        new Vec3d(velocity.x, velocity.y, velocity.z),
                        player.xRot,
                        player.yRot,
                        Set.of()),
                false);
    }

    private void queueVehicleProtocolResync(int transaction, VehicleMountResyncState resyncState) {
        if (isBedrockVehicleResync(resyncState.vehicleId())) {
            player.getSetbackTeleportUtil()
                    .vehicleTeleports()
                    .addBedrockVehicleTeleport(resyncState.vehicleId(), transaction, resyncState.position());
        } else {
            // ClientPacketListener#handleMoveVehicle answers each packet, the snap nudge first.
            if (resyncState.snapNudge() != null) {
                player.getSetbackTeleportUtil()
                        .vehicleTeleports()
                        .addSnapNudge(
                                resyncState.vehicleId(), transaction, resyncState.snapNudge(), resyncState.yaw());
            }
            player.getSetbackTeleportUtil()
                    .vehicleTeleports()
                    .addMountResync(
                            resyncState.vehicleId(), transaction, resyncState.position(), resyncState.yaw());
        }
        player.getSetbackTeleportUtil()
                .updateSafeVehiclePosition(resyncState.vehicleId(), transaction, resyncState.position());
    }

    /** The vehicle's position as the server last placed it, for setbacks from this set_passengers on. */
    private void placeSeatedVehicle(int vehicleId, int transaction) {
        if (player.isBedrockMovement()) return;
        TrackerData tracked = player.compensatedEntities.getTrackedEntity(vehicleId);
        if (tracked == null) return;
        player.getSetbackTeleportUtil()
                .updateSafeVehiclePosition(
                        vehicleId, transaction, new Vec3(tracked.getX(), tracked.getY(), tracked.getZ()));
    }

    private void applyVehicleProtocolResync(int transaction, VehicleMountResyncState resyncState) {
        if (isBedrockVehicleResync(resyncState.vehicleId())) {
            player.getSetbackTeleportUtil()
                    .sender()
                    .sendBedrockMovementCorrection(
                            resyncState.vehicleId(),
                            resyncState.position(),
                            resyncState.velocity(),
                            resyncState.yaw(),
                            resyncState.pitch(),
                            Boolean.TRUE.equals(resyncState.onGround()),
                            transaction);
            return;
        }
        PacketEntity mount = player.compensatedEntities.getEntity(resyncState.vehicleId());
        // ClientPacketListener#handleMoveVehicle does nothing for a pig or strider whose rider holds no item, and an
        // answer comes before this proof: without one the mount stays where the client has it.
        if (mount != null
                && player.compensatedEntities.vehicles.isSteeredWithItem(mount)
                && player.getSetbackTeleportUtil()
                        .vehicleTeleports()
                        .dropMountResync(resyncState.vehicleId(), transaction)) {
            CompensatedVehicleState vehicles = player.compensatedEntities.vehicles;
            vehicles.applyClientboundVehicleVelocity(mount, resyncState.velocity());
            vehicles.itemSteeredStates()
                    .always(mount, () -> vehicles.applyClientboundVehicleVelocity(mount, resyncState.velocity()));
            return;
        }
        if (mount != null) player.compensatedEntities.vehicles.itemSteeredStates().clear(mount);
        if (!resyncState.interpolates()) {
            player.compensatedEntities.vehicles.applyAcceptedMoveVehicleEntityState(
                    resyncState.vehicleId(),
                    resyncState.position(),
                    resyncState.yaw(),
                    resyncState.pitch(),
                    resyncState.onGround(),
                    resyncState.velocity());
            return;
        }
        player.compensatedEntities.vehicles.applyAcceptedVehicleTeleportEntityState(
                resyncState.vehicleId(),
                resyncState.position(),
                resyncState.yaw(),
                resyncState.pitch(),
                resyncState.onGround(),
                resyncState.velocity(),
                resyncState.interpolates());
    }

    private boolean isBedrockVehicleResync(int vehicleId) {
        return player.isBedrockMovement()
                && BedrockVehicleControl.isSupported(player.compensatedEntities.getEntity(vehicleId));
    }

    @Nullable
    private VehicleMountResyncState vehicleMountResyncState(int vehicleId) {
        TrackerData trackedPosition = player.compensatedEntities.getTrackedEntity(vehicleId);
        if (trackedPosition == null) {
            return null;
        }

        Vec3 position = new Vec3(trackedPosition.getX(), trackedPosition.getY(), trackedPosition.getZ());
        return new VehicleMountResyncState(
                position,
                snapNudge(player.compensatedEntities.getEntity(vehicleId), position),
                trackedPosition.getXRot(),
                trackedPosition.getYRot(),
                null,
                PacketCodecUtil.quantizeLpVec3(Vec3.ZERO),
                vehicleId,
                false);
    }

    /**
     * ClientPacketListener#handleMoveVehicle snaps, cancelling the vehicle's interpolation, only for a packet more
     * than 1.0E-5F from the vehicle's interpolation target or position. When the resync position is closer, a first
     * packet at the returned nudge forces that snap, and the resync packet behind it in the same bundle snaps the
     * vehicle back before its next tick, so no tick runs at the nudge. The nudged box is clear of every block, so a
     * client that applies the nudge and not the resync is not inside one; with no clear nudge the resync goes alone.
     * Geyser's JavaMoveVehicleTranslator applies every MoveVehicle, so a Bedrock client never needs one.
     */
    @Nullable
    private Vec3 snapNudge(@Nullable PacketEntity vehicle, Vec3 position) {
        if (player.isBedrockMovement()) return null;
        Vec3 target = currentSerializedVehiclePosition(vehicle);
        if (target == null || position.distanceTo(target) > 1.0E-5F) return null;
        // With every axis pointing away from the target, the nudge is at least its own length from it.
        double x = snapNudgeAwayFrom(position.x, target.x);
        double y = snapNudgeAwayFrom(position.y, target.y);
        double z = snapNudgeAwayFrom(position.z, target.z);
        for (int flipped : SNAP_NUDGE_FLIPS) {
            Vec3 nudge = new Vec3(
                    position.x + ((flipped & 1) == 0 ? x : -x),
                    position.y + ((flipped & 2) == 0 ? y : -y),
                    position.z + ((flipped & 4) == 0 ? z : -z));
            if (nudge.distanceTo(target) > 1.0E-5F && snapNudgeIsClear(vehicle, nudge)) return nudge;
        }
        return null;
    }

    private boolean snapNudgeIsClear(PacketEntity vehicle, Vec3 nudge) {
        SimpleCollisionBox box = GetBoundingBox.getPacketEntityBoundingBox(player, nudge.x, nudge.y, nudge.z, vehicle);
        return Collisions.isEmpty(player, box, nudge.y);
    }

    private static double snapNudgeAwayFrom(double coordinate, double target) {
        return coordinate < target ? -VEHICLE_MOVE_RESYNC_SNAP_NUDGE : VEHICLE_MOVE_RESYNC_SNAP_NUDGE;
    }

    @Nullable
    private Vec3 currentSerializedVehiclePosition(@Nullable PacketEntity vehicle) {
        if (vehicle == null) {
            return null;
        }

        if (vehicle.newPacketLocation != null && vehicle.newPacketLocation.hasActiveInterpolationTarget()) {
            return positionFromPacketEntityBox(vehicle.newPacketLocation.getTargetLocation());
        }
        return vehicle.clientPhysicalPosition != null ? vehicle.clientPhysicalPosition : vehicle.desyncClientPos;
    }

    private record VehicleMountResyncState(
            Vec3 position,
            @Nullable Vec3 snapNudge,
            float yaw,
            float pitch,
            @Nullable Boolean onGround,
            Vec3 velocity,
            int vehicleId,
            boolean interpolates) {}

    private record SelfDismountResyncState(Vec3 position, Vec3 velocity, int teleportId) {}

    @CultPacketHandler
    public void onRemoveEntities(
            PacketSendEvent<ClientboundRemoveEntities> event, CultPlayer player, ClientboundRemoveEntities packet) {
        List<Integer> destroyEntityIds = packet.entityIds();
        // Removing the player's vehicle ejects it client-side with the velocity its last Entity#rideTick left.
        // A zero motion before the proof replaces that velocity, as the set_passengers dismount resync does.
        boolean resetsVelocity = !player.isObserveOnly()
                && !player.isBedrockMovement()
                && destroyEntityIds.stream().anyMatch(player.compensatedEntities.vehicles::isServerPlayerPassengerOf);
        int transaction = resetsVelocity
                ? transactionOf(trailingProof(event, List.of(entityMotion(player.entityID, SELF_DISMOUNT_VELOCITY))))
                : proof(event, Proof.SAME_TASK);
        DismountResync resync = resetsVelocity && transaction >= 0 ? DismountResync.VELOCITY : DismountResync.NONE;
        // With no ping to send, the client handles the removal before it answers the next ping.
        int removedAt = transaction >= 0 ? transaction : player.lastTransactionSent.get() + 1;
        if (player.compensatedEntities.mayChangeSelfPassengers(destroyEntityIds))
            player.compensatedEntities.markSelfPassengersChange(removedAt);

        for (int entityID : destroyEntityIds) {
            if (player.compensatedEntities.vehicles.serverPlayerVehicle != null
                    && player.compensatedEntities.vehicles.serverPlayerVehicle == entityID) {
                PacketEntity vehicle = player.compensatedEntities.getEntity(entityID);
                if (vehicle != null && vehicle.passengers.contains(player.compensatedEntities.playerEntity)) {
                    removedPlayerVehicleId = entityID;
                }
                player.compensatedEntities.vehicles.serverVehicleRemovalSent(entityID, removedAt);
            }
            TrackerData tracked = player.compensatedEntities.serverPositionsMap.remove(entityID);
            if (tracked != null) player.compensatedEntities.onRemovalSent(entityID, tracked, removedAt);
            player.compensatedEntities.clientItems.removeSent(entityID);
        }
        player.compensatedEntities.displays.removalSent();

        // A Java login clears entities; an older level's removal must not remove a reused ID in the new one.
        int level = player.compensatedWorld.level();
        int vehicleSends = player.compensatedEntities.vehicles.serverVehicleSends();
        Runnable removeTask = () -> {
            player.compensatedFireworks.removalHandled(destroyEntityIds, removedAt);
            player.clientSideProjectiles.removalHandled(destroyEntityIds);
            PacketEntity riding = player.compensatedEntities.playerEntity.getRiding();
            Vec3 dismountSeat = riding == null || !destroyEntityIds.contains(riding.getEntityId())
                    ? null
                    : player.compensatedEntities.dismountSeat(riding);
            boolean hadRideTick = player.checkManager.getSimulationProcessor().hasRideTick();
            if (!player.isBedrockMovement()) {
                player.getSetbackTeleportUtil()
                        .vehicleTeleports()
                        .dropAnswersOf(destroyEntityIds::contains, removedAt);
            }
            for (int integer : destroyEntityIds) {
                player.compensatedEntities.onRemovalProven(integer, removedAt);
                player.compensatedEntities.clientItems.handled(integer);
                if (!player.isBedrockMovement() && level == player.compensatedWorld.level())
                    player.compensatedEntities.removeEntity(integer, vehicleSends);
            }
            if (riding == null && !player.isBedrockMovement()) {
                player.getSetbackTeleportUtil().vehicleTeleports().reissueDroppedVehicleSetback();
            }
            if (riding != null && !player.compensatedEntities.getSelf().inVehicle()) {
                leftVehicle(dismountSeat, hadRideTick, resync);
            }
        };
        player.latencyUtils.addRealTimeTask(removedAt, removeTask);
    }

    /** CultAC's own writes before a dismount's proof, which replace what the client keeps from its ride. */
    private enum DismountResync {
        /** None: the client keeps the velocity its last ride tick left. */
        NONE,
        /** A zero set_entity_motion of the player. */
        VELOCITY,
        /** A zero set_entity_motion and a teleport to the seat, which the client accepts before the proof. */
        TELEPORT
    }

    /**
     * The local player has left its vehicle on the client. ClientPacketListener#handleSetEntityPassengersPacket, through
     * Entity#ejectPassengers, and #handleRemoveEntities, through Entity#setRemoved, both only call Entity#stopRiding,
     * which moves nothing on the client: the player keeps the seat its last Entity#rideTick put it on, the velocity that
     * tick left and the onGround that tick's Player#tick cleared.
     *
     * @param seat the seat the player keeps, read while it still rode; null when the engine position does not come
     *     from it
     */
    private void leftVehicle(@Nullable Vec3 seat, boolean hadRideTick, DismountResync resync) {
        if (resync != DismountResync.NONE || player.isBedrockMovement()) {
            player.compensatedEntities.playerEntity.deltaMovement =
                    PacketCodecUtil.quantizeLpVec3(SELF_DISMOUNT_VELOCITY);
        }
        if (player.isBedrockMovement()) return;
        var simulation = player.checkManager.getSimulationProcessor();
        // A resync teleport, accepted before the proof, already set the position.
        if (resync != DismountResync.TELEPORT && seat != null) player.compensatedEntities.commitDismountSeat(seat);
        if (hadRideTick) {
            // A tick that sends no movement keeps LocalPlayer#lastOnGround, which a ridden tick never writes.
            player.onGround = player.packetStateData.lastSendPositionOnGround;
            simulation.setLastOnGround(DesyncStatus.FALSE);
        }
        // Leaving the vehicle reseeds from the velocity the player held; the resync's zero motion follows it.
        if (resync == DismountResync.NONE) simulation.seedRideTickVelocity();
        else simulation.resyncRideTickVelocity(player.compensatedEntities.playerEntity.deltaMovement);
        simulation.endRide();
    }

    private Vec3 calculateAbsolutePosition(Vec3 current, Vec3 change, RelativeFlag flags) {
        double x = flags.isSet(RelativeFlag.X.getMask()) ? current.x + change.x : change.x;
        double y = flags.isSet(RelativeFlag.Y.getMask()) ? current.y + change.y : change.y;
        double z = flags.isSet(RelativeFlag.Z.getMask()) ? current.z + change.z : change.z;
        return new Vec3(x, y, z);
    }

    private float calculateAbsoluteYaw(float current, float change, RelativeFlag flags) {
        return flags.isSet(RelativeFlag.Y_ROT.getMask()) ? current + change : change;
    }

    private float calculateAbsolutePitch(float current, float change, RelativeFlag flags) {
        float pitch = flags.isSet(RelativeFlag.X_ROT.getMask()) ? current + change : change;
        return Math.max(-90.0F, Math.min(90.0F, pitch));
    }

    private Vec3 calculateAbsoluteDelta(
            Vec3 currentDelta,
            Vec3 changeDelta,
            float sourceYaw,
            float sourcePitch,
            float finalYaw,
            float finalPitch,
            RelativeFlag flags) {
        Vec3 transformed = currentDelta;
        if (flags.isSet(RelativeFlag.ROTATE_DELTA.getMask())) {
            // Vec3#xRot and #yRot read Mth, whose table rounds its index for a Java client from 26.4.
            boolean roundedMth = player.trigHandler.roundsMth();
            transformed = transformed.xRot((float) Math.toRadians(sourcePitch - finalPitch), roundedMth);
            transformed = transformed.yRot((float) Math.toRadians(sourceYaw - finalYaw), roundedMth);
        }

        return new Vec3(
                flags.isSet(RelativeFlag.DELTA_X.getMask()) ? transformed.x + changeDelta.x : changeDelta.x,
                flags.isSet(RelativeFlag.DELTA_Y.getMask()) ? transformed.y + changeDelta.y : changeDelta.y,
                flags.isSet(RelativeFlag.DELTA_Z.getMask()) ? transformed.z + changeDelta.z : changeDelta.z);
    }

    /** When the client handles a packet relative to the ping that proves it. */
    private enum Proof {
        /** A flush ping, answered in the bundle task that handles the packet, before the next client tick. */
        SAME_TASK,
        /** A ping right after the packet, bundled with it: answered once the packet is handled, before the next tick. */
        BEFORE_NEXT_TICK,
        /** A ping of its own after the packet, answered after any reply the packet's handler sends. */
        AFTER_RESPONSE
    }

    /** The transaction of {@code kind} that proves the client handled the event's packet; -1 when none can be sent. */
    private int proof(PacketSendEvent<?> event, Proof kind) {
        return switch (kind) {
            case SAME_TASK -> player.appendFlushProofTransaction(event);
            case BEFORE_NEXT_TICK -> transactionOf(trailingProof(event, List.of()));
            case AFTER_RESPONSE -> transactionOf(player.appendResponseProofTransaction(event));
        };
    }

    /**
     * As {@link #proof}, and with no ping to send, the next ping CultAC sends: the client handles the packet before it
     * answers that one.
     */
    private int proveHandled(PacketSendEvent<?> event, Proof kind) {
        int transaction = proof(event, kind);
        return transaction >= 0 ? transaction : player.lastTransactionSent.get() + 1;
    }

    /** The proof of an ordinary entity update: a Bedrock flush group is not handled in one task, so it pings after. */
    private Proof entityProof() {
        return player.isBedrockMovement() ? Proof.BEFORE_NEXT_TICK : Proof.SAME_TASK;
    }

    /** Applies {@code change} once the client has handled the event's packet. */
    private void whenHandled(PacketSendEvent<?> event, Proof kind, Runnable change) {
        player.latencyUtils.addRealTimeTask(proveHandled(event, kind), change);
    }

    /**
     * Writes {@code packetsBeforeProof} and a {@link Proof#BEFORE_NEXT_TICK} ping after the event's packet; null when
     * no ping can be sent. The encoder owns delimiters and reuses an existing host bundle.
     */
    @Nullable
    private CultPlayer.TrackedTransaction trailingProof(PacketSendEvent<?> event, List<CultWrite> packetsBeforeProof) {
        CultPlayer.TrackedTransaction proof = player.appendTrailingProofTransaction(event, packetsBeforeProof);
        if (proof != null && !event.isInsideBundle()) event.bundle();
        return proof;
    }

    private static int transactionOf(@Nullable CultPlayer.TrackedTransaction proof) {
        return proof == null ? -1 : proof.transaction();
    }

    private void handleMoveEntity(PacketSendEvent<?> event, EntityMovement movement) {
        handleMoveEntity(event, movement, player.compensatedEntities.getTrackedEntity(movement.entityId));
    }

    private void handleMoveEntity(PacketSendEvent<?> event, EntityMovement movement, @Nullable TrackerData data) {
        // ServerEntity#sendChanges sends one tracked movement per entity per tick; explicit
        // teleports may share a tick with it.
        var backendTicks = player.backendTicks();
        if (backendTicks != null && movement.kind != MovementKind.TELEPORT_ENTITY)
            backendTicks.onEntityTracked(movement.entityId, System.nanoTime());
        boolean bedrock = player.isBedrockMovement();
        UntrackedDisplays displays = player.compensatedEntities.displays;
        if (movement.hasPosition
                && data instanceof DisplayTracker display
                && player.compensatedEntities.getEntity(movement.entityId) == null) {
            display.beforeMove(player.lastTransactionReceived.get(), player.lastTransactionSent.get() + 1);
        }
        DisplayTracker untracked = data instanceof DisplayTracker display && !display.isFollowed() ? display : null;
        Runnable followDisplay = null;
        if (untracked != null && movement.hasPosition) {
            if (untracked.getTeleportDuration() > 0) {
                followDisplay = displays.follow(movement.entityId);
                untracked = null;
            } else {
                if (!movement.relative) untracked.setPlaceKnown(true);
                if (marksPositionInexact(movement)) untracked.setInexact(true);
            }
        }

        boolean relative = movement.relative;
        boolean absolutePositionKnown = !relative;
        double absoluteX = movement.x;
        double absoluteY = movement.y;
        double absoluteZ = movement.z;
        boolean rotationChanged = false;
        if (data != null) {
            if (relative) {
                double decodedX = PacketCodecUtil.decodeRelativeEntityCoordinate(data.getCodecBaseX(), movement.x);
                double decodedY = PacketCodecUtil.decodeRelativeEntityCoordinate(data.getCodecBaseY(), movement.y);
                double decodedZ = PacketCodecUtil.decodeRelativeEntityCoordinate(data.getCodecBaseZ(), movement.z);
                if (movement.hasPosition) {
                    data.setX(decodedX);
                    data.setY(decodedY);
                    data.setZ(decodedZ);
                    data.setCodecBaseX(decodedX);
                    data.setCodecBaseY(decodedY);
                    data.setCodecBaseZ(decodedZ);
                }
                absolutePositionKnown = true;
                absoluteX = decodedX;
                absoluteY = decodedY;
                absoluteZ = decodedZ;
            } else if (movement.hasPosition) {
                data.setX(movement.x);
                data.setY(movement.y);
                data.setZ(movement.z);
                if (setsCodecBase(movement.kind, data.getEntityType())) {
                    data.setCodecBaseX(movement.x);
                    data.setCodecBaseY(movement.y);
                    data.setCodecBaseZ(movement.z);
                }
            }
            if (movement.hasRotation) {
                rotationChanged = Float.compare(data.getXRot(), movement.rotationYaw) != 0
                        || Float.compare(data.getYRot(), movement.rotationPitch) != 0;
                data.setXRot(movement.rotationYaw);
                data.setYRot(movement.rotationPitch);
            }
            if (movement.onGround != null) {
                data.setOnGround(movement.onGround);
            }
        }

        if (untracked != null) {
            untracked.setHandlerTransform(
                    untracked.getX(),
                    untracked.getY(),
                    untracked.getZ(),
                    untracked.getXRot(),
                    untracked.getYRot(),
                    transformTick);
            clearPacketHandlerDeltaMovement(movement);
            recycle(movement);
            return;
        }

        // Geyser may emit several client positions over later ticks. Java packets update server authority here; the
        // outgoing Bedrock stream owns visible transforms, proven by the latency markers the Geyser bridge writes.
        if (bedrock) {
            PacketEntity controlledVehicle = BedrockVehicleControl.controlledVehicle(player);
            if (movement.kind == MovementKind.TELEPORT_ENTITY
                    && movement.hasPosition
                    && absolutePositionKnown
                    && player.compensatedEntities.vehicles.serverPlayerVehicle != null
                    && player.compensatedEntities.vehicles.serverPlayerVehicle == movement.entityId
                    && controlledVehicle != null
                    && controlledVehicle.getEntityId() == movement.entityId) {
                Vec3 target = new Vec3(absoluteX, absoluteY, absoluteZ);
                int transaction = proveHandled(event, Proof.BEFORE_NEXT_TICK);
                player.getSetbackTeleportUtil()
                        .vehicleTeleports()
                        .addBedrockVehicleTeleport(movement.entityId, transaction, target);
                player.getSetbackTeleportUtil().updateSafeVehiclePosition(movement.entityId, transaction, target);
                player.getSetbackTeleportUtil()
                        .sender()
                        .sendBedrockMovementCorrection(
                                movement.entityId,
                                target,
                                movement.deltaMovement.movement(),
                                movement.yaw(),
                                movement.pitch(),
                                Boolean.TRUE.equals(movement.onGround),
                                transaction);
            }
            clearPacketHandlerDeltaMovement(movement);
            recycle(movement);
            return;
        }

        // Only ordinary tracker movement shares the flush bundle's ping. Explicit teleports retain
        // their own proof because a controlled vehicle can reply inside the handler.
        int proof = proveHandled(
                event, movement.kind == MovementKind.TELEPORT_ENTITY ? Proof.AFTER_RESPONSE : Proof.SAME_TASK);
        if (data != null) {
            data.setLastTransactionHung(proof);
            if (data.getEntityType() == EntityTypeIds.PLAYER) {
                FairReach fairReach = player.checkManager.getFairReach();
                if (movement.hasPosition) {
                    FairReach.PositionUpdate update = switch (movement.kind) {
                        case TELEPORT_ENTITY -> FairReach.PositionUpdate.TELEPORT;
                        case POSITION_SYNC -> FairReach.PositionUpdate.POSITION_SYNC;
                        case RELATIVE_ENTITY, MINECART -> FairReach.PositionUpdate.RELATIVE;
                    };
                    fairReach.handleEntityMove(movement.entityId, data.getX(), data.getY(), data.getZ(), update);
                } else if (movement.hasRotation) {
                    fairReach.handleEntityRotation(
                            movement.entityId, data.getX(), data.getY(), data.getZ(), rotationChanged);
                }
            }
        }

        movement.ridingWhenHandled = player.compensatedEntities.vehicles.serverPlayerVehicle != null
                && player.compensatedEntities.vehicles.serverPlayerVehicle == movement.entityId
                && !player.compensatedEntities.vehicles.hasPendingServerDismountOf(movement.entityId);
        boolean ignoredMovement = movement.kind.shouldSkip(this, movement.entityId);
        // ClientPacketListener#handleTeleportEntity can echo a MoveVehicle packet for local-authoritative ridden
        // roots. EntityPositionSync only updates the position codec for those roots and sends no response.
        if (movement.kind == MovementKind.TELEPORT_ENTITY
                && !ignoredMovement
                && movement.hasPosition
                && absolutePositionKnown
                && player.compensatedEntities.vehicles.serverPlayerVehicle != null
                && player.compensatedEntities.vehicles.serverPlayerVehicle == movement.entityId
                && !player.compensatedEntities.vehicles.hasPendingServerDismountOf(movement.entityId)) {
            Vec3 vehicleTarget = new Vec3(absoluteX, absoluteY, absoluteZ);
            VehicleTeleportData vehicleTeleportData = new VehicleTeleportData(
                    movement.entityId,
                    vehicleTarget,
                    movement.yaw(),
                    movement.pitch(),
                    movement.onGround,
                    movement.deltaMovement.movement(),
                    proof);
            player.getSetbackTeleportUtil()
                    .vehicleTeleports()
                    .addVehicleTeleport(movement.entityId, proof, vehicleTarget, vehicleTeleportData);
            player.getSetbackTeleportUtil().updateSafeVehiclePosition(movement.entityId, proof, vehicleTarget);
        }
        if (!ignoredMovement) {
            recordPacketHandlerTransform(
                    movement.entityId,
                    data,
                    movement.hasPosition,
                    absoluteX,
                    absoluteY,
                    absoluteZ,
                    movement.hasRotation,
                    movement.rotationYaw,
                    movement.rotationPitch);
        }

        if (relative) {
            if (!absolutePositionKnown) {
                recycle(movement);
                return; // Unknown entities are discarded by the client.
            }
            // Decode against the packet-order codec base before queuing the proof.
            // Later relative packets may advance that base before this task runs.
            movement.decodedTo(absoluteX, absoluteY, absoluteZ);
        }
        if (movement.hasPosition && isItem(data)) {
            player.compensatedEntities.clientItems.moveSent(
                    movement.entityId, absoluteX, absoluteY, absoluteZ, Boolean.TRUE.equals(movement.onGround));
            movement.clientItem = true;
        }
        movement.proofTransaction = proof;
        if (followDisplay != null) player.latencyUtils.addRealTimeTask(proof, followDisplay);
        player.latencyUtils.addRealTimeTask(proof, movement);
    }

    /**
     * Whether the client's handler moves the relative-move codec base to this absolute position. 26.3
     * ClientPacketListener#handleTeleportEntity and #handleMinecartAlongTrack place the entity and keep the base, which
     * only #handleEntityPositionSync, #handleMoveEntity and Entity#recreateFromPacket set; ItemFrame#recalculateBoundingBox
     * syncs it on every Entity#setPos. Geyser applies relative moves to its last position.
     */
    private boolean setsCodecBase(MovementKind kind, int entityType) {
        return switch (kind) {
            case RELATIVE_ENTITY, POSITION_SYNC -> true;
            case TELEPORT_ENTITY -> teleportsSetCodecBase() || isItemFrame(entityType);
            case MINECART -> teleportsSetCodecBase();
        };
    }

    private static boolean isItem(@Nullable TrackerData data) {
        return data != null && data.getEntityType() == EntityTypeIds.ITEM;
    }

    private static boolean isItemFrame(int entityType) {
        if (entityType < 0) return false;
        if (entityType >= ITEM_FRAME_TYPES.length)
            return EntityTypeUtil.isType(entityType, "item_frame")
                    || EntityTypeUtil.isType(entityType, "glow_item_frame");
        return ITEM_FRAME_TYPES[entityType];
    }

    private static boolean[] itemFrameTypes() {
        boolean[] types = new boolean[EntityTypes.defaults().types().size()];
        for (int type = 0; type < types.length; type++) {
            types[type] = EntityTypeUtil.isType(type, "item_frame") || EntityTypeUtil.isType(type, "glow_item_frame");
        }
        return types;
    }

    private boolean teleportsSetCodecBase() {
        return player.isBedrockMovement();
    }

    /**
     * Applies a movement once its proof's pong shows the client handled it, in the bundle task that holds it or before
     * its next tick.
     */
    private void applyAtProof(EntityMovement movement) {
        if (movement.clientItem) player.compensatedEntities.clientItems.handled(movement.entityId);
        keepItemSteeredStates(movement);
        PacketEntity entity = applicableMovementEntity(movement);
        if (entity == null) {
            return;
        }
        if (movement.hasPosition) entity.leftWhereSteered = false;
        // ClientPacketListener#handleEntityPositionSync: lerpHeadTo, then the move, for an entity the client does not
        // move itself.
        if (movement.headSync != HeadSync.NONE && entity instanceof PacketEntityHorse horse) {
            if (movement.headSync == HeadSync.SENT_WITH_SYNC) horse.head.syncTo(movement.headYaw);
            else horse.head.syncToSent();
        }
        if (movement.clientChange != null && player.compensatedEntities.vehicles.steersRoot(entity)) {
            resolveAtClient(entity, movement);
        }
        applyEntityRotationAndGround(entity, movement);
        RiderInterpolation riderInterpolation = entity.riderInterpolation;
        if (riderInterpolation != null) applyRiderMovement(riderInterpolation, movement);
        boolean teleport = movement.kind == MovementKind.TELEPORT_ENTITY;
        boolean teleportAnswered = teleport && player.compensatedEntities.takeAnsweredTeleport(entity);
        if (teleport && entity == answeredRoot) answeredRoot = null;
        boolean vehicleSnaps = teleport
                && player.compensatedEntities.seatsRidersAtRideTick()
                && entity == player.compensatedEntities.getSelf().getRiding()
                && movesTooFar(entity, movement);
        boolean startsPath = teleport && !movesTooFar(entity, movement);
        if (!applyClientPath(entity, movement, vehicleSnaps)) {
            if (movement.kind == MovementKind.POSITION_SYNC) {
                // ClientPacketListener#handleEntityPositionSync calls moveOrInterpolateTo: an entity placed at its
                // packet position moves with it, any other interpolates from where it is.
                entity.onBundleTransaction(
                        false,
                        true,
                        movement.x,
                        movement.y,
                        movement.z,
                        movement.hasRotation,
                        movement.rotationYaw,
                        movement.rotationPitch,
                        player);
            } else {
                entity.onBundleFirstTransaction(
                        movement.relative,
                        movement.hasPosition,
                        movement.x,
                        movement.y,
                        movement.z,
                        movement.hasRotation,
                        movement.rotationYaw,
                        movement.rotationPitch,
                        player);
            }
        }
        // A shulker has no interpolation: Entity#setPos remakes its box, which Shulker#makeBoundingBox sizes at the
        // current scale.
        if (movement.hasPosition && entity instanceof PacketEntityShulker && entity.isResizing()) {
            entity.refreshDimensions(player);
        }
        markUncertainPosition(entity, movement);
        applyDeltaMovement(entity, movement);
        clearPacketHandlerDeltaMovement(movement);
        entity.onSecondTransaction();
        if (startsPath) player.compensatedEntities.vehicles.onTeleportPathStarted(entity);
        // ClientPacketListener#handleEntityPositionSync runs Entity#positionRider unless the entity interpolates, and
        // #handleTeleportEntity only when the move was too far to interpolate.
        boolean seatsRiders = teleportAnswered
                || vehicleSnaps
                || movement.kind == MovementKind.POSITION_SYNC
                        && (entity.newPacketLocation == null
                                || !entity.newPacketLocation.hasActiveInterpolationTarget());
        player.compensatedEntities.onRiderVehicleMoved(entity, seatsRiders);
        positionApplied(movement, movement.proofTransaction);
    }

    /** Whichever hand the client held when it handled {@code movement} of a root it steers with an item. */
    private void keepItemSteeredStates(EntityMovement movement) {
        PacketEntity root = player.compensatedEntities.getEntity(movement.entityId);
        if (root == null) return;
        ItemSteeredRootStates states = player.compensatedEntities.vehicles.itemSteeredStates();
        boolean left = states.leftBy(root);
        if (!left && !player.compensatedEntities.vehicles.isSteeredWithItem(root)) {
            states.clear(root);
            return;
        }
        if (left && movement.kind.skipLocalAuthoritativeRoot) {
            states.always(root, () -> applyRootMovement(root, movement));
            return;
        }
        if (!movement.kind.skipLocalAuthoritativeRoot) {
            // ClientPacketListener#handleTeleportEntity moves the root whoever steers it.
            states.always(root, () -> applyRootTeleport(root, movement));
            return;
        }
        states.handled(root, !shouldIgnoreEntityMovement(movement), () -> applyRootMovement(root, movement));
    }

    private void applyRootTeleport(PacketEntity root, EntityMovement movement) {
        if (movement.clientChange != null && player.compensatedEntities.vehicles.steersRoot(root)) {
            resolveAtClient(root, movement);
        }
        applyRootMovement(root, movement);
        applyDeltaMovement(root, movement);
    }

    /** The part of {@link #applyAtProof} that moves the root itself. */
    private void applyRootMovement(PacketEntity root, EntityMovement movement) {
        applyEntityRotationAndGround(root, movement);
        boolean snaps = movement.kind == MovementKind.TELEPORT_ENTITY
                && player.compensatedEntities.seatsRidersAtRideTick()
                && movesTooFar(root, movement);
        if (!applyClientPath(root, movement, snaps)) {
            if (movement.kind == MovementKind.POSITION_SYNC) {
                root.onBundleTransaction(
                        false,
                        true,
                        movement.x,
                        movement.y,
                        movement.z,
                        movement.hasRotation,
                        movement.rotationYaw,
                        movement.rotationPitch,
                        player);
            } else {
                root.onBundleFirstTransaction(
                        movement.relative,
                        movement.hasPosition,
                        movement.x,
                        movement.y,
                        movement.z,
                        movement.hasRotation,
                        movement.rotationYaw,
                        movement.rotationPitch,
                        player);
            }
        }
        root.onSecondTransaction();
    }

    /**
     * PositionMoveRotation#calculateAbsolute from where {@code root} is when the client handles the teleport: its rider
     * has steered it on since the packet was sent. PositionMoveRotation#of reads the target of a running path.
     */
    private void resolveAtClient(PacketEntity root, EntityMovement movement) {
        boolean answered = root == answeredRoot && movement.proofTransaction == answeredTransaction;
        PacketHandlerEntityTransform source = answered
                ? answeredSource
                : packetHandlerTransformSource(root, null, transformScratch);
        float sourceYaw = source.yRot;
        float sourcePitch = source.xRot;
        Vec3 target =
                calculateAbsolutePosition(source.position(), movement.clientChange.position(), movement.clientFlags);
        movement.x = target.x;
        movement.y = target.y;
        movement.z = target.z;
        movement.rotationYaw =
                calculateAbsoluteYaw(sourceYaw, movement.clientChange.yRot(), movement.clientFlags);
        movement.rotationPitch =
                calculateAbsolutePitch(sourcePitch, movement.clientChange.xRot(), movement.clientFlags);
        // PositionMoveRotation#of reads Entity#getKnownMovement, which is the steering player's own deltaMovement.
        List<Vec3> deltas = new ArrayList<>();
        for (Vec3 rider : player.checkManager.getSimulationProcessor().riderVelocities()) {
            Vec3 delta = calculateAbsoluteDelta(
                    rider,
                    movement.clientChange.deltaMovement(),
                    sourceYaw,
                    sourcePitch,
                    movement.rotationYaw,
                    movement.rotationPitch,
                    movement.clientFlags);
            if (!deltas.contains(delta)) deltas.add(delta);
        }
        movement.clientDeltas = deltas;
    }

    /**
     * The client answers the teleport of {@code root} that {@code transaction} proves, which places the root at its
     * target before the proof does.
     */
    public void teleportAnswered(PacketEntity root, int transaction) {
        packetHandlerTransformSource(root, null, answeredSource);
        answeredRoot = root;
        answeredTransaction = transaction;
    }

    /** ClientPacketListener places an entity directly at a position more than 64 blocks from its own. */
    private boolean movesTooFar(PacketEntity entity, EntityMovement movement) {
        return player.compensatedEntities
                        .currentPosition(entity)
                        .distanceToSqr(movement.path().endPosition())
                > 4096.0D;
    }

    private static void applyRiderMovement(RiderInterpolation rider, EntityMovement movement) {
        if (!movement.hasPosition) {
            if (movement.hasRotation) rider.onMove(null, true, movement.rotationYaw, movement.rotationPitch);
            return;
        }
        switch (movement.kind) {
            case RELATIVE_ENTITY -> rider.onMove(
                    movement.path(), movement.hasRotation, movement.rotationYaw, movement.rotationPitch);
            case POSITION_SYNC -> rider.onPositionSync(
                    movement.path(), movement.rotationYaw, movement.rotationPitch);
            default -> rider.lose();
        }
    }

    /** {@code snaps}: the client places the entity at the position, whatever the kind of the movement. */
    private boolean applyClientPath(PacketEntity entity, EntityMovement movement, boolean snaps) {
        if (player.isBedrockMovement()) return false;
        if (!entity.passengers.isEmpty() && player.compensatedEntities.seatsNoPassengers(entity)) {
            player.compensatedEntities.holdRiderSeats(entity);
        }
        if (snaps
                || movement.kind == MovementKind.POSITION_SYNC
                        && (!player.compensatedEntities.isTicking(entity) || movesTooFar(entity, movement))) {
            Vec3 target = movement.path().endPosition();
            player.compensatedEntities.holdRiderSeats(entity);
            SimpleCollisionBox box = ac.cult.cultac.utils.nmsutil.GetBoundingBox.getPacketEntityBoundingBox(
                    player, target.x, target.y, target.z, entity);
            entity.snapTo(player, box, movement.yaw(), movement.pitch());
            entity.onSecondTransaction();
            player.compensatedEntities.holdWhereItSnapped(entity, box.copy());
            // A sync can be near in another feasible client position.
            entity.markPositionInexact();
            return true;
        }
        if (player.getClientVersion().isOlderThan(ClientVersion.V_26_3)) return false;
        entity.onPositionPath(
                movement.path(),
                movement.hasPosition,
                movement.hasRotation,
                movement.rotationYaw,
                movement.rotationPitch,
                player);
        return true;
    }

    /** Runs once the client has certainly applied {@code movement}, which it applies after answering appliedAfter. */
    private void positionApplied(EntityMovement movement, int appliedAfter) {
        if (movement.hasPosition && !movement.relativeToClientPosition)
            player.compensatedFireworks.positionApplied(movement.entityId, appliedAfter);
    }

    // The model interpolates every teleport and legacy position sync, which a client may snap to instead.
    private void markUncertainPosition(PacketEntity entity, EntityMovement movement) {
        if (marksPositionInexact(movement)) entity.markPositionInexact();
    }

    private boolean marksPositionInexact(EntityMovement movement) {
        return movement.kind == MovementKind.TELEPORT_ENTITY
                || (movement.kind == MovementKind.POSITION_SYNC
                        && player.getClientVersion().isOlderThan(ClientVersion.V_26_3));
    }

    private void applyEntityRotationAndGround(PacketEntity entity, EntityMovement movement) {
        if (entity instanceof PacketEntityTrackXRot && movement.hasRotation) {
            PacketEntityTrackXRot xRotEntity = (PacketEntityTrackXRot) entity;
            xRotEntity.packetYaw = movement.rotationYaw;
            xRotEntity.steps = 3;
        }
        Boolean onGround = movement.onGround;
        if (onGround != null) {
            player.compensatedEntities.vehicles.setServerGround(entity, onGround);
            if (player.compensatedEntities.vehicles.isSteeredWithItem(entity)) {
                player.checkManager.getSimulationProcessor().applyPacketGround(entity, onGround);
            }
        }
    }

    @Nullable
    private PacketEntity applicableMovementEntity(EntityMovement movement) {
        PacketEntity entity = player.compensatedEntities.getEntity(movement.entityId);
        if (entity == null || shouldIgnoreEntityMovement(movement)) {
            clearPacketHandlerDeltaMovement(movement);
            return null;
        }
        return entity;
    }

    private boolean shouldIgnoreEntityMovement(EntityMovement movement) {
        return movement.entityId == player.entityID || movement.kind.shouldSkip(this, movement);
    }

    private void recordPacketHandlerTransform(
            int entityId,
            @Nullable TrackerData data,
            boolean hasPos,
            double x,
            double y,
            double z,
            boolean hasRotation,
            float yaw,
            float pitch) {
        if (data == null) return; // The client discards movement for an entity it does not know.
        // A full transform replaces every component; only partial updates need the old client transform.
        if (!hasPos || !hasRotation) {
            PacketHandlerEntityTransform source = packetHandlerTransformSource(
                    player.compensatedEntities.getEntity(entityId), data, transformScratch);
            if (!hasPos) {
                x = source.x;
                y = source.y;
                z = source.z;
            }
            if (!hasRotation) {
                yaw = source.yRot;
                pitch = source.xRot;
            }
        }
        data.setHandlerTransform(x, y, z, yaw, pitch, transformTick);
    }

    private boolean isLocalAuthoritativeRootVehicle(int entityId) {
        return player.compensatedEntities.vehicles.serverPlayerVehicle != null
                && player.compensatedEntities.vehicles.serverPlayerVehicle == entityId
                && !player.compensatedEntities.vehicles.hasPendingServerDismountOf(entityId)
                && player.compensatedEntities.vehicles.canClientAuthoritativelyMoveVisibleRoot(
                        player.compensatedEntities.getEntity(entityId));
    }

    /** ClientPacketListener#handleMoveEntity ignores the position of a root the player rode when it handled it. */
    private boolean isLocalAuthoritativeRootVehicle(EntityMovement movement) {
        return movement.ridingWhenHandled
                && player.compensatedEntities.vehicles.clientTicksOwnRoot(
                        player.compensatedEntities.getEntity(movement.entityId));
    }

    private void applyDeltaMovement(PacketEntity entity, EntityMovement source) {
        if (source.clientDeltas != null
                && player.compensatedEntities.vehicles.applyClientboundVehicleVelocities(entity, source.clientDeltas)) {
            return;
        }
        DeltaMovementChange update = source.deltaMovement;
        if (!update.present()) {
            return;
        }

        Vec3 movement = update.movement();
        if (!player.compensatedEntities.vehicles.applyClientboundVehicleVelocity(entity, movement)) {
            entity.deltaMovement = movement;
        }
    }

    private int recordPacketHandlerDeltaMovement(int entityId, Vec3 movement) {
        int sequence = ++packetHandlerDeltaMovementSequence;
        TrackerData data = player.compensatedEntities.getTrackedEntity(entityId);
        if (data instanceof DisplayTracker display) display.setDeltaMovement(movement);
        if (data != null) data.setHandlerDeltaMovement(movement, sequence);
        return sequence;
    }

    private void clearPacketHandlerDeltaMovement(int entityId, int sequence) {
        if (sequence < 0) {
            return;
        }

        TrackerData data = player.compensatedEntities.getTrackedEntity(entityId);
        if (data != null) data.handlerDeltaMovementApplied(sequence);
    }

    private void clearPacketHandlerDeltaMovement(EntityMovement movement) {
        clearPacketHandlerDeltaMovement(movement.entityId, movement.deltaMovement.packetHandlerSequence());
    }

    private Vec3 packetHandlerDeltaMovementSource(PacketEntity entity) {
        if (entity == null) {
            return Vec3.ZERO;
        }

        TrackerData data = player.compensatedEntities.getTrackedEntity(entity.getEntityId());
        Vec3 movement = data == null ? null : data.getHandlerDeltaMovement();
        return movement == null ? entity.deltaMovement : movement;
    }

    public void addEntity(
            int entityID, int type, Vec3 position, float xRot, float yRot, int extraData, int transaction) {
        addEntity(entityID, type, position, xRot, yRot, xRot, extraData, transaction, null, Vec3.ZERO);
    }

    private void addEntity(
            int entityID,
            int type,
            Vec3 position,
            float xRot,
            float yRot,
            float headYaw,
            int extraData,
            int transaction,
            java.util.UUID uuid,
            Vec3 packetVelocity) {
        int spawnTransaction = transaction >= 0 ? transaction : player.lastTransactionSent.get();
        TrackerData tracked =
                player.compensatedEntities.displays.spawnSent(position, xRot, yRot, type, spawnTransaction);
        player.compensatedEntities.serverPositionsMap.put(entityID, tracked);
        boolean item = type == EntityTypeIds.ITEM;
        if (item) player.compensatedEntities.clientItems.addSent(entityID, position.x, position.y, position.z);
        // On protocols 768 and 769 PrimedTnt inherits Entity#recreateFromPacket, which leaves the
        // constructor's zero velocity until a separate set_entity_motion, even within the same bundle.
        boolean ignoresVelocity = type == EntityTypeIds.TNT
                && !player.isBedrockMovement()
                && (player.getClientVersion() == ClientVersion.V_1_21_2
                        || player.getClientVersion() == ClientVersion.V_1_21_4);
        Vec3 velocity = ignoresVelocity ? Vec3.ZERO : packetVelocity;
        tracked.setHandlerTransform(position.x, position.y, position.z, xRot, yRot, transformTick);
        int spawnDeltaSequence = recordPacketHandlerDeltaMovement(entityID, velocity);
        // A Java login clears entities; Bedrock actors leave at Geyser's own removals.
        int level = player.compensatedWorld.level();
        Runnable addTask = () -> {
            if (item) player.compensatedEntities.clientItems.handled(entityID);
            if (!player.isBedrockMovement() && level != player.compensatedWorld.level()) return;
            if (tracked instanceof DisplayTracker display) {
                player.compensatedEntities.displayAdded(entityID, display);
                clearPacketHandlerDeltaMovement(entityID, spawnDeltaSequence);
                player.clientSideCrystals.entityConstructed();
                return;
            }
            player.compensatedEntities.addEntity(entityID, type, position, xRot, yRot, extraData);
            PacketEntity spawned = player.compensatedEntities.getEntity(entityID);
            if (spawned != null) {
                spawned.deltaMovement = velocity;
                if (spawned instanceof PacketEntityHurtingProjectile projectile) projectile.recreatedFromPacket();
                if (spawned instanceof PacketEntityHorse horse && !player.isBedrockMovement())
                    horse.head.spawn(headYaw, yRot);
            }
            clearPacketHandlerDeltaMovement(entityID, spawnDeltaSequence);
            if (uuid != null
                    && player.compensatedEntities.getEntity(entityID)
                            instanceof ac.cult.cultac.utils.data.packetentity.PacketEntityPlayer remote) {
                remote.profile = uuid;
                // ClientPacketListener skips player spawns without a preceding PlayerInfo entry.
                remote.actionPresent = player.compensatedEntities.clientPlayerModes.get(uuid) != null;
            }
            if (item
                    || spawned != null
                            && !(spawned instanceof PacketEntityPlayer spawnedPlayer
                                    && !spawnedPlayer.actionPresent)) {
                player.clientSideCrystals.entityConstructed();
            }
        };
        if (transaction >= 0) {
            player.latencyUtils.addRealTimeTask(transaction, addTask);
            return;
        }
        player.latencyUtils.addRealTimeTaskNow(addTask);
    }

    private boolean isDirectlyAffectingPlayer(CultPlayer player, int entityID) {
        // The attributes for this entity is active, currently
        return (player.compensatedEntities.vehicles.serverPlayerVehicle == null && entityID == player.entityID)
                || (player.compensatedEntities.vehicles.serverPlayerVehicle != null
                        && entityID == player.compensatedEntities.vehicles.serverPlayerVehicle);
    }

    public void onEndOfTickEvent() {
        player.sendEndOfTickTransaction();
    }

    public void onEndOfTickEvent(int serverTick) {
        player.sendEndOfTickTransaction(serverTick);
    }

    private static MovementEffect toMovementEffect(String effect) {
        if (effect == null) return null;
        return switch (effect) {
            case "minecraft:blindness" -> MovementEffect.BLINDNESS;
            case "minecraft:conduit_power" -> MovementEffect.CONDUIT_POWER;
            case "minecraft:dolphins_grace" -> MovementEffect.DOLPHINS_GRACE;
            case "minecraft:haste" -> MovementEffect.HASTE;
            case "minecraft:jump_boost" -> MovementEffect.JUMP_BOOST;
            case "minecraft:levitation" -> MovementEffect.LEVITATION;
            case "minecraft:mining_fatigue" -> MovementEffect.MINING_FATIGUE;
            case "minecraft:speed" -> MovementEffect.SPEED;
            case "minecraft:slowness" -> MovementEffect.SLOWNESS;
            case "minecraft:slow_falling" -> MovementEffect.SLOW_FALLING;
            case "minecraft:weaving" -> MovementEffect.WEAVING;
            default -> null;
        };
    }

    private record TeleportChange(Vec3 position, Vec3 deltaMovement, float yRot, float xRot) {}
}
