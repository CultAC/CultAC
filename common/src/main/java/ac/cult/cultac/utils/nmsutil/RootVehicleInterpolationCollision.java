package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;

public final class RootVehicleInterpolationCollision {
    // The squared length AbstractInterpolationHandler#adjustInterpolationTargetFromDeltas needs a travel to exceed.
    private static final double MIN_CARRIED_SQR_26_3 = 1.0E-5F;
    // The engine's own rounding: the centre of an entity's box differs from the position the box was built from, most
    // beside a power of two, by up to about 2.0E-9 blocks at 16,777,216.
    private static final double BOX_ROUNDING_SQR = 1.0E-16D;

    private RootVehicleInterpolationCollision() {}

    /**
     * Whether a step of an entity's path carries what the entity moved since the last step, a move of squared length
     * {@code lengthSqr}, into the target. Through 26.2 InterpolationHandler#interpolate carries any move. A move its
     * tick hands to AbstractInterpolationHandler#applyPredictedMovement, as a projectile's does, needs no length.
     */
    public static boolean carriesSinceLastStep(CultPlayer player, double lengthSqr) {
        return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)
                ? lengthSqr > MIN_CARRIED_SQR_26_3
                : lengthSqr > BOX_ROUNDING_SQR;
    }

    /** Whether {@code vehicle} has room at {@code target} moved by {@code delta}, which the client then moves it by. */
    public static boolean shouldShiftRootInterpolationTarget(
            CultPlayer player, PacketEntity vehicle, Vec3 target, Vec3 delta) {
        Vec3 shiftedTarget = target.add(delta);
        SimpleCollisionBox shiftedBox = GetBoundingBox.getPacketEntityBoundingBox(
                player, shiftedTarget.x, shiftedTarget.y, shiftedTarget.z, vehicle);
        return Collisions.isEmpty(player, shiftedBox, shiftedTarget.y)
                && hasNoRootVehicleEntityCollision(player, vehicle, shiftedBox);
    }

    private static boolean hasNoRootVehicleEntityCollision(
            CultPlayer player, PacketEntity vehicle, SimpleCollisionBox box) {
        SimpleCollisionBox inflatedBox = box.copy().expand(SimpleCollisionBox.COLLISION_EPSILON);
        if (!hasNoLocalPlayerCollision(player, vehicle, inflatedBox)) {
            return false;
        }

        for (PacketEntity entity : player.compensatedEntities.entityMap.values()) {
            if (entity.getEntityId() == player.entityID
                    || !canCollideWithRootVehicle(vehicle, entity)
                    || player.compensatedEntities.isUntrackedRider(entity)) {
                continue;
            }

            if (entity.newPacketLocation != null && inflatedBox.isIntersected(entity.getPossibleCollisionBoxes())) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasNoLocalPlayerCollision(
            CultPlayer player, PacketEntity vehicle, SimpleCollisionBox inflatedBox) {
        PacketEntity self = player.compensatedEntities.getSelf();
        if (!canCollideWithRootVehicle(vehicle, self)) {
            return true;
        }

        Vec3 localPlayerPosition = localPlayerPositionAtRootEntityTick(player);
        if (!localPlayerIsPushable(player, localPlayerPosition)) {
            return true;
        }

        SimpleCollisionBox playerBox = GetBoundingBox.getPlayerBoundingBox(
                player, localPlayerPosition.x, localPlayerPosition.y, localPlayerPosition.z);
        return !inflatedBox.isIntersected(playerBox);
    }

    private static Vec3 localPlayerPositionAtRootEntityTick(CultPlayer player) {
        if (player.packetStateData.receivedMovementThisClientTick
                && !player.compensatedEntities.getSelf().inVehicle()) {
            return new Vec3(player.lastX, player.lastY, player.lastZ);
        }
        return new Vec3(player.x, player.y, player.z);
    }

    private static boolean localPlayerIsPushable(CultPlayer player, Vec3 position) {
        return !player.compensatedEntities.getSelf().isDead
                && player.gamemode != GameMode.SPECTATOR
                && !Collisions.onClimbable(player, position.x, position.y, position.z);
    }

    private static boolean canCollideWithRootVehicle(PacketEntity vehicle, PacketEntity entity) {
        if (vehicle == null || entity == null || entity == vehicle || entity.isDead) {
            return false;
        }

        if (vehicle.hasPassenger(entity) || entity.hasPassenger(vehicle)) {
            return false;
        }

        if (packetEntityCanBeCollidedWith(entity)) {
            return true;
        }

        return vehicleUsesPushableEntityCollision(vehicle) && packetEntityIsPushable(entity);
    }

    private static boolean packetEntityCanBeCollidedWith(PacketEntity entity) {
        return EntityTypeUtil.isBoat(entity.type)
                || entity.type == EntityTypeIds.SHULKER
                || EntityTypeUtil.isHappyGhast(entity.type);
    }

    private static boolean vehicleUsesPushableEntityCollision(PacketEntity vehicle) {
        return EntityTypeUtil.isBoat(vehicle.type) || vehicle.isMinecart();
    }

    private static boolean packetEntityIsPushable(PacketEntity entity) {
        return entity.isMinecart() || entity.isLivingEntity();
    }
}
