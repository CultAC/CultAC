package ac.cult.cultac.utils.data.packetentity;

import ac.cult.blocksim.engine.EntityCollisionContext;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.interaction.BlockHit;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import org.jetbrains.annotations.Nullable;

final class ProjectileCollision {
    private ProjectileCollision() {}

    /** {@code ProjectileUtil#getHitResultOnMoveVector}'s block clip: ClipContext.Block.COLLIDER along the delta. */
    static @Nullable BlockHit clipBlock(CultPlayer player, Vec3 from, Vec3 delta) {
        if (delta.lengthSqr() == 0.0D) return null;
        EntityCollisionContext context = EntityCollisionContext.position(from.y);
        return player.compensatedWorld
                .geometry()
                .clipBlocks(
                        from,
                        from.add(delta),
                        (state, pos) -> NativeBlockCollisionHelper.getCollisionShape(
                                player, state, pos, from.y, null, context));
    }

    /** {@code Entity#canBeHitByProjectile}. */
    static boolean canHit(CultPlayer player, PacketEntity entity) {
        if (!entity.actionAlive) return false;
        if (entity == player.compensatedEntities.playerEntity) return player.gamemode != GameMode.SPECTATOR;
        if (entity instanceof PacketEntityArmorStand stand) return !stand.actionMarker();
        if (entity instanceof PacketEntityPlayer remote) {
            return remote.profile == null || !remote.actionSpectator(player.compensatedEntities.clientPlayerModes);
        }
        return entity.type != EntityTypeIds.INTERACTION && EntityTypeUtil.isPickable(entity.type);
    }
}
