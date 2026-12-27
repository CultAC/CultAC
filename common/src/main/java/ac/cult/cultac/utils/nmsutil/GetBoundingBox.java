package ac.cult.cultac.utils.nmsutil;

import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.enums.Pose;

public class GetBoundingBox {
    public static SimpleCollisionBox getCollisionBoxForPlayer(
            CultPlayer player, double centerX, double centerY, double centerZ) {
        if (player.compensatedEntities != null
                && player.compensatedEntities.getSelf().getRiding() != null) {
            return getPacketEntityBoundingBox(
                    player,
                    centerX,
                    centerY,
                    centerZ,
                    player.compensatedEntities.getSelf().getRiding());
        }

        return getPlayerBoundingBox(player, centerX, centerY, centerZ);
    }

    /** {@link #getCollisionBoxForPlayer(CultPlayer, double, double, double)} written into {@code out}. */
    public static SimpleCollisionBox getCollisionBoxForPlayer(
            SimpleCollisionBox out, CultPlayer player, double centerX, double centerY, double centerZ) {
        if (player.compensatedEntities != null
                && player.compensatedEntities.getSelf().getRiding() != null) {
            return getPacketEntityBoundingBox(
                    out,
                    player,
                    centerX,
                    centerY,
                    centerZ,
                    player.compensatedEntities.getSelf().getRiding());
        }

        return getPlayerBoundingBox(out, player, centerX, centerY, centerZ);
    }

    public static SimpleCollisionBox getPacketEntityBoundingBox(
            CultPlayer player, double centerX, double minY, double centerZ, PacketEntity entity) {
        float width = BoundingBoxSize.getWidth(player, entity);
        float height = BoundingBoxSize.getHeight(player, entity);

        return getBoundingBoxFromPosAndSize(centerX, minY, centerZ, width, height);
    }

    /** {@link #getPacketEntityBoundingBox(CultPlayer, double, double, double, PacketEntity)} written into {@code out}. */
    public static SimpleCollisionBox getPacketEntityBoundingBox(
            SimpleCollisionBox out, CultPlayer player, double centerX, double minY, double centerZ, PacketEntity entity) {
        float width = BoundingBoxSize.getWidth(player, entity);
        float height = BoundingBoxSize.getHeight(player, entity);

        return getBoundingBoxFromPosAndSize(out, centerX, minY, centerZ, width, height);
    }

    // Size regular: 0.6 width 1.8 height
    // Size shifting: 0.6 width 1.5 height
    // Size while gliding/swimming: 0.6 width 0.6 height
    // Size while sleeping: 0.2 width 0.2 height
    public static SimpleCollisionBox getPlayerBoundingBox(
            CultPlayer player, double centerX, double minY, double centerZ) {
        return getPlayerBoundingBox(player, player.pose, centerX, minY, centerZ);
    }

    public static SimpleCollisionBox getPlayerBoundingBox(
            CultPlayer player, Pose pose, double centerX, double minY, double centerZ) {
        float width = pose.width * player.dimensionScale;
        float height = pose.height * player.dimensionScale;

        return getBoundingBoxFromPosAndSize(centerX, minY, centerZ, width, height);
    }

    /** {@link #getPlayerBoundingBox(CultPlayer, double, double, double)} written into {@code out}. */
    public static SimpleCollisionBox getPlayerBoundingBox(
            SimpleCollisionBox out, CultPlayer player, double centerX, double minY, double centerZ) {
        float width = player.pose.width * player.dimensionScale;
        float height = player.getBukkitHeight();

        return getBoundingBoxFromPosAndSize(out, centerX, minY, centerZ, width, height);
    }

    public static SimpleCollisionBox getBoundingBoxFromPosAndSize(
            double centerX, double minY, double centerZ, float width, float height) {
        return getBoundingBoxFromPosAndSize(new SimpleCollisionBox(), centerX, minY, centerZ, width, height);
    }

    public static SimpleCollisionBox getBoundingBoxFromPosAndSize(
            SimpleCollisionBox out, double centerX, double minY, double centerZ, float width, float height) {
        final float halfWidth = width / 2.0F;
        return out.set(
                        centerX - halfWidth,
                        minY,
                        centerZ - halfWidth,
                        centerX + halfWidth,
                        minY + height,
                        centerZ + halfWidth,
                        false)
                .sort();
    }
}
