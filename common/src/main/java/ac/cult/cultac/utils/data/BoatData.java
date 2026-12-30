package ac.cult.cultac.utils.data;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.BoatTransform;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.ClientBlockShapes;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BlockProperties;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import org.jetbrains.annotations.Nullable;

public class BoatData {
    public record BoatStatusSample(BoatEntityStatus status, double waterLevel, float landFriction) {}

    public boolean nullifyNextY = false;
    public double lastYd = 0.0D;
    public double midTickY;
    public float landFriction;
    public BoatEntityStatus status;
    public BoatEntityStatus oldStatus;
    public double waterLevel;
    public float nextVehicleHoriz = 0f;
    public float nextVehicleForward = 0f;
    public boolean nextVehicleJump = false;
    public float vehicleHoriz = 0f;
    public float vehicleForward = 0f;
    public boolean vehicleJump = false;
    public KnownInput nextVehicleKeys = KnownInput.DEFAULT;
    public KnownInput vehicleKeys = KnownInput.DEFAULT;
    public float deltaRotation = 0f;
    // The boat's yaw on the client during the ticks a correction in flight withholds, and that boat; the boat itself
    // keeps the yaw it was corrected at.
    private float withheldYaw;
    private @Nullable PacketEntity withheldBoat;
    public SimpleCollisionBox fluidInteractionBox;
    public boolean oldStatusMayBeInAir;
    private PacketEntity controlledBoat;
    // A respawned LocalPlayer's KeyboardInput holds Input.EMPTY until its first aiStep.
    private boolean keysAwaitAiStep;
    // The first aiStep's keys reach the boat only at the rideTick after the boat's tick in progress.
    private boolean keysReadAfterTickEnd;

    /** A new LocalPlayer's keys: Input.EMPTY until its first PLAYER_INPUT. */
    public void clearInput() {
        nextVehicleHoriz = vehicleHoriz = 0f;
        nextVehicleForward = vehicleForward = 0f;
        nextVehicleJump = vehicleJump = false;
        nextVehicleKeys = vehicleKeys = KnownInput.DEFAULT;
    }

    /**
     * ClientPacketListener#handleRespawn gives the new LocalPlayer a fresh KeyboardInput, whose keyPresses stay
     * Input.EMPTY until KeyboardInput#tick in its first LocalPlayer#aiStep; until then LocalPlayer#rideTick hands
     * AbstractBoat#setInput no keys, even with a kept lastSentInput.
     */
    public void onNewKeyboardInput() {
        nextVehicleKeys = KnownInput.DEFAULT;
        keysAwaitAiStep = true;
    }

    /**
     * LocalPlayer#aiStep ran: KeyboardInput#tick read the held keys, which equal {@code lastSentInput} once
     * LocalPlayer#sendChanges sent any change.
     */
    public void onAiStep(KnownInput lastSentInput) {
        if (!keysAwaitAiStep) return;
        keysAwaitAiStep = false;
        keysReadAfterTickEnd = true;
        nextVehicleKeys = lastSentInput;
    }

    /**
     * The deltaRotation a client before 26.3 holds on {@code boat}: AbstractBoat#tick only decays and steers it on a
     * tick the client's instance controls the boat, so each boat instance keeps the one its last controlled tick left,
     * 0 from its spawn.
     */
    public float deltaRotationOf(PacketEntity boat) {
        return boat == controlledBoat ? deltaRotation : boat.boatDeltaRotation;
    }

    /** AbstractBoat#controlBoat turned {@code boat} by deltaRotation in a tick a correction in flight withholds. */
    public void turnWithheld(PacketEntity boat) {
        withheldYaw = clientYaw(boat) + deltaRotation;
        withheldBoat = boat;
    }

    /** The yaw {@code boat} has on the client. */
    public float clientYaw(PacketEntity boat) {
        return boat == withheldBoat ? withheldYaw : boat.clientPhysicalYaw;
    }

    /**
     * The client answered the correction, a tick of the boat it drives is withheld no more, or it left the driver's
     * seat.
     */
    public void endWithheldTurn(CultPlayer player) {
        if (withheldBoat == null) return;
        if (withheldBoat == player.compensatedEntities.getSelf().getRiding()) {
            player.boatYawBeforeTurn = withheldBoat.clientPhysicalYaw;
        }
        withheldBoat = null;
    }

    /**
     * Runs at the end of each client tick. From 26.3 AbstractBoat#tick zeroes deltaRotation on every tick the client's
     * instance does not control the boat.
     */
    public void onClientTickEnd(CultPlayer player) {
        keysReadAfterTickEnd = false;
        if (controlledBoat == null || player.getClientVersion().isOlderThan(ClientVersion.V_26_3)) return;
        if (!controlledBoat.passengers.isEmpty()
                && controlledBoat.passengers.get(0) == player.compensatedEntities.getSelf()) {
            return;
        }
        deltaRotation = 0f;
    }

    public void useNextInputForBoatTick() {
        vehicleHoriz = nextVehicleHoriz;
        vehicleForward = nextVehicleForward;
        vehicleJump = nextVehicleJump;
        vehicleKeys = nextVehicleKeys;
    }

    /** The keys AbstractBoat#controlBoat reads on {@code boat} before LocalPlayer#rideTick gives it new ones. */
    public void useInputOf(PacketEntity boat) {
        vehicleKeys = boat.boatInput;
        vehicleHoriz = vehicleKeys.strafeImpulse();
        vehicleForward = vehicleKeys.forwardImpulse();
        vehicleJump = vehicleKeys.jump();
    }

    public boolean usesWaterEntryPositionSnap() {
        return usesWaterEntryPositionSnap(oldStatus, status);
    }

    public boolean mayUseWaterEntryPositionSnap() {
        return usesWaterEntryPositionSnap()
                || (oldStatusMayBeInAir && status != BoatEntityStatus.IN_AIR && status != BoatEntityStatus.ON_LAND);
    }

    public Vec3 adjustStuckSpeedMultiplierForCurrentTick(
            CultPlayer player, SimulationContext context, Vec3 multiplier) {
        if (multiplier == null || !BoatTransform.usesProvenWaterEntryPositionSnap(player, context)) {
            return multiplier;
        }

        // MCP-Reborn AbstractBoat#floatBoat only nulls deltaMovement.y in the
        // exact water-entry snap branch after Level#noCollision accepts the
        // vertical snap. Only that proven branch removes carried stuck-speed
        // influence from the tick's Y movement; a blocked snap keeps the full
        // multiplier for the later Entity#move call.
        return new Vec3(multiplier.x, 1.0D, multiplier.z);
    }

    private static boolean usesWaterEntryPositionSnap(BoatEntityStatus oldStatus, BoatEntityStatus status) {
        return oldStatus == BoatEntityStatus.IN_AIR
                && status != BoatEntityStatus.IN_AIR
                && status != BoatEntityStatus.ON_LAND;
    }

    public void tick(CultPlayer player) {
        PacketEntity vehicle = player.compensatedEntities.getSelf().getRiding();
        if (vehicle != null && EntityTypeUtil.isBoat(vehicle.type)) {
            SimpleCollisionBox boatBox = getControlledBoatCurrentBox(player, vehicle);
            fluidInteractionBox = boatBox.copy();
            int boatEntityId = vehicle.getEntityId();
            if (controlledBoat != vehicle) {
                // MCP-Reborn AbstractBoat stores deltaRotation, status, oldStatus,
                // waterLevel, landFriction, and lastYd on the boat entity. When
                // local control switches to a different boat, none of those fields
                // can leak from the old controlled boat. Before 26.3 a boat keeps
                // its deltaRotation on the ticks the client's instance does not
                // control it; from 26.3 AbstractBoat#tick zeroes it on those ticks.
                //
                // MCP-Reborn LocalPlayer#tick sends ServerboundMoveVehiclePacket
                // from the controlled root before ClientLevel#tickPassenger runs
                // LocalPlayer#rideTick to copy the latest key state into
                // AbstractBoat#setInput. The first controlled packet for a newly
                // mounted/switched boat therefore still uses that boat's exact
                // pre-switch current input state, not the latest staged raw
                // key bitset.
                if (controlledBoat != null) controlledBoat.boatDeltaRotation = deltaRotation;
                controlledBoat = vehicle;
                deltaRotation =
                        player.getClientVersion().isOlderThan(ClientVersion.V_26_3) ? vehicle.boatDeltaRotation : 0f;
                status = vehicle.boatStatus;
                oldStatus = null;
                waterLevel = 0.0D;
                landFriction = 0.0F;
                lastYd = 0.0D;
                if (!keysReadAfterTickEnd && hasCompletedPassengerTickAfterObservedMount(player, boatEntityId)) {
                    // MCP-Reborn ClientLevel ticks the root boat before passenger
                    // rideTick, and LocalPlayer#rideTick copies the latest keys
                    // into AbstractBoat#setInput after LocalPlayer#tick sends the
                    // vehicle packet. If a tick-end packet after the mount
                    // transaction has already arrived, that passenger copy has
                    // completed and the next root boat tick starts from the staged
                    // input, not the keys the boat kept from before the mount.
                    vehicleHoriz = nextVehicleHoriz;
                    vehicleForward = nextVehicleForward;
                    vehicleJump = nextVehicleJump;
                    vehicleKeys = nextVehicleKeys;
                } else {
                    useInputOf(vehicle);
                }
            }

            midTickY = 0;
            nullifyNextY = false;
            oldStatusMayBeInAir = false;

            // MCP-Reborn AbstractBoat#tick copies status to oldStatus, then
            // samples getStatus() from the current pre-move bounding box.
            oldStatus = status;
            BoatStatusSample sample = sampleStatus(player, boatBox);
            status = sample.status();
            waterLevel = sample.waterLevel();
            if (sample.landFriction() > 0.0F) {
                landFriction = sample.landFriction();
            }
        } else {
            fluidInteractionBox = null;
            oldStatusMayBeInAir = false;
        }
    }

    private static boolean hasCompletedPassengerTickAfterObservedMount(CultPlayer player, int boatEntityId) {
        Integer serverVehicle = player.compensatedEntities.vehicles.serverPlayerVehicle;
        Integer serverVehicleTransaction = player.compensatedEntities.vehicles.serverPlayerVehicleTransaction;
        return serverVehicle != null
                && serverVehicle == boatEntityId
                && serverVehicleTransaction != null
                && player.packetStateData.lastClientTickEndTransaction >= serverVehicleTransaction;
    }

    private static SimpleCollisionBox getControlledBoatCurrentBox(CultPlayer player, PacketEntity vehicle) {
        if (vehicle.clientPhysicalPosition != null && vehicle.clientPhysicalPositionExact) {
            Vec3 position = vehicle.clientPhysicalPosition;
            return GetBoundingBox.getPacketEntityBoundingBox(player, position.x, position.y, position.z, vehicle);
        }

        return vehicle.getPossibleCollisionBoxes().copy();
    }

    public static BoatStatusSample sampleStatus(CultPlayer player, SimpleCollisionBox box) {
        BoatEntityStatus underwaterStatus = isUnderwater(player, box);
        if (underwaterStatus != null) {
            return new BoatStatusSample(underwaterStatus, box.maxY, 0.0F);
        }

        double waterLevel = getInWaterLevel(player, box);
        if (waterLevel > -Double.MAX_VALUE) {
            return new BoatStatusSample(BoatEntityStatus.IN_WATER, waterLevel, 0.0F);
        }

        float groundFriction = getGroundFriction(player, box);
        if (groundFriction > 0.0F) {
            return new BoatStatusSample(BoatEntityStatus.ON_LAND, -Double.MAX_VALUE, groundFriction);
        }

        return new BoatStatusSample(BoatEntityStatus.IN_AIR, -Double.MAX_VALUE, 0.0F);
    }

    public static float getGroundFriction(CultPlayer player, SimpleCollisionBox axisalignedbb) {
        SimpleCollisionBox axisalignedbb1 = new SimpleCollisionBox(
                axisalignedbb.minX,
                axisalignedbb.minY - 0.001D,
                axisalignedbb.minZ,
                axisalignedbb.maxX,
                axisalignedbb.minY,
                axisalignedbb.maxZ,
                false);
        int i = (int) (Math.floor(axisalignedbb1.minX) - 1);
        int j = (int) (Math.ceil(axisalignedbb1.maxX) + 1);
        int k = (int) (Math.floor(axisalignedbb1.minY) - 1);
        int l = (int) (Math.ceil(axisalignedbb1.maxY) + 1);
        int i1 = (int) (Math.floor(axisalignedbb1.minZ) - 1);
        int j1 = (int) (Math.ceil(axisalignedbb1.maxZ) + 1);

        float f = 0.0F;
        int k1 = 0;

        for (int l1 = i; l1 < j; ++l1) {
            for (int i2 = i1; i2 < j1; ++i2) {
                int j2 = (l1 != i && l1 != j - 1 ? 0 : 1) + (i2 != i1 && i2 != j1 - 1 ? 0 : 1);
                if (j2 != 2) {
                    for (int k2 = k; k2 < l; ++k2) {
                        if (j2 <= 0 || k2 != k && k2 != l - 1) {
                            int blockData = player.compensatedWorld.getBlockStateIdAt(l1, k2, i2);

                            if (!BlockIds.is(blockData, BlockIds.LILY_PAD)
                                    && ClientBlockShapes.movementWithoutEntity(player, blockData, l1, k2, i2)
                                            .isIntersected(axisalignedbb1)) {
                                f += BlockProperties.getMaterialFriction(blockData);
                                ++k1;
                            }
                        }
                    }
                }
            }
        }

        return k1 == 0 ? 0.0F : f / (float) k1;
    }

    private static BoatEntityStatus isUnderwater(CultPlayer player, SimpleCollisionBox axisalignedbb) {
        double d0 = axisalignedbb.maxY + 0.001D;
        int i = CultMath.floor(axisalignedbb.minX);
        int j = CultMath.ceil(axisalignedbb.maxX);
        int k = CultMath.floor(axisalignedbb.maxY);
        int l = CultMath.ceil(d0);
        int i1 = CultMath.floor(axisalignedbb.minZ);
        int j1 = CultMath.ceil(axisalignedbb.maxZ);
        boolean flag = false;

        for (int k1 = i; k1 < j; ++k1) {
            for (int l1 = k; l1 < l; ++l1) {
                for (int i2 = i1; i2 < j1; ++i2) {
                    double level = player.compensatedWorld.getWaterFluidLevelAt(k1, l1, i2);
                    if (d0 < l1 + level) {
                        if (!player.compensatedWorld.isWaterSourceBlock(k1, l1, i2)) {
                            return BoatEntityStatus.UNDER_FLOWING_WATER;
                        }

                        flag = true;
                    }
                }
            }
        }

        return flag ? BoatEntityStatus.UNDER_WATER : null;
    }

    private static double getInWaterLevel(CultPlayer cultPlayer, SimpleCollisionBox axisalignedbb) {
        int i = CultMath.floor(axisalignedbb.minX);
        int j = CultMath.ceil(axisalignedbb.maxX);
        int k = CultMath.floor(axisalignedbb.minY);
        int l = CultMath.ceil(axisalignedbb.minY + 0.001D);
        int i1 = CultMath.floor(axisalignedbb.minZ);
        int j1 = CultMath.ceil(axisalignedbb.maxZ);
        boolean flag = false;
        double waterLevel = -Double.MAX_VALUE;

        for (int k1 = i; k1 < j; ++k1) {
            for (int l1 = k; l1 < l; ++l1) {
                for (int i2 = i1; i2 < j1; ++i2) {
                    double level = cultPlayer.compensatedWorld.getWaterFluidLevelAt(k1, l1, i2);
                    if (level > 0) {
                        float f = (float) ((float) l1 + level);
                        waterLevel = Math.max(f, waterLevel);
                        flag |= axisalignedbb.minY < (double) f;
                    }
                }
            }
        }

        return flag ? waterLevel : -Double.MAX_VALUE;
    }
}
