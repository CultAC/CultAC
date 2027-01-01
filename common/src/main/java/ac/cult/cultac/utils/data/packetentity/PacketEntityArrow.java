package ac.cult.cultac.utils.data.packetentity;

import ac.cult.blocksim.data.BlockProps;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.blockplace.BlockSimulatorWorldView;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import ac.cult.cultac.utils.math.Vec3;

/** AbstractArrow#tick for the local player's shot. Only the first flight segment starts at a known packet position. */
public final class PacketEntityArrow extends PacketEntity {
    private boolean firstTick = true;
    public boolean noPhysics;

    public PacketEntityArrow(CultPlayer player, int id, int type, Vec3 position) {
        super(player, id, type, position.x, position.y, position.z);
    }

    @Override
    public void onMovement(CultPlayer player, boolean tickingReliably) {
        super.onMovement(player, tickingReliably);
        if (!firstTick) return;
        firstTick = false;
        if (!tickingReliably || !clientPhysicalPositionExact || noPhysics || actionArrowInGround || getRiding() != null
                || !player.compensatedEntities.ticksInClientTick(this)) return;

        var world = player.compensatedWorld;
        Vec3 from = clientPhysicalPosition;
        Vec3 to = from.add(deltaMovement);
        // Keep the clip within known terrain, even for a large LpVec3.
        if (from.y < world.getMinHeight() || from.y >= world.getMaxHeight()
                || to.y < world.getMinHeight() || to.y >= world.getMaxHeight()
                || !world.isChunkLoaded((int) Math.floor(to.x) >> 4, (int) Math.floor(to.z) >> 4)) return;
        boolean show = !world.showsClientOnly() && world.holdsClientOnlyMeeting(from, to);
        if (show) world.setClientOnlyView(true);
        try {
            var hit = ProjectileCollision.clipBlock(player, from, deltaMovement);
            if (hit == null || hit.inside()) return;
            var pos = hit.pos();
            int state = world.getBlockStateIdAt(pos.x(), pos.y(), pos.z());
            if (!BlockProps.TILT.has(state)) return;

            var level = new BlockSimulatorWorldView(
                    world, player.checkManager.getWorldBorder(), ClientBlockActions.binding(player).states());
            if (level.borderHit(new ac.cult.blocksim.engine.Vec3(from.x, from.y, from.z), hit.location()) != null) return;
            Vec3 end = new Vec3(hit.location().x(), hit.location().y(), hit.location().z());
            if (hitsEntity(player, from, end)) return;
            var entities = player.compensatedEntities;
            if (entities.clientTickOrder(this) < entities.clientTickOrder(entities.getSelf()))
                world.tiltDripleaf(pos.x(), pos.y(), pos.z());
            else world.tiltDripleafAfterPlayer(pos.x(), pos.y(), pos.z());
        } finally {
            if (show) world.setClientOnlyView(false);
        }
    }

    /**
     * AbstractArrow#stepMoveAndHit resolves entities before the block. ProjectileUtil#computeMargin is zero on the
     * first tick. The shooter's riding tree cannot be hit until the swept box has left it.
     */
    private boolean hitsEntity(CultPlayer player, Vec3 from, Vec3 to) {
        var entities = player.compensatedEntities;
        var root = entities.rootOfSelf();
        for (var entity : entities.entityMap.values()) {
            if (!ProjectileCollision.canHit(player, entity) || entities.sharesRootVehicleWithSelf(entity, root)) continue;
            if (entities.currentMovementBox(entity).clip(from, to).isPresent()) return true;
        }
        return false;
    }
}
