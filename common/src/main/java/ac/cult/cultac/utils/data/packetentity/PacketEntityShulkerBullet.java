package ac.cult.cultac.utils.data.packetentity;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.Vec3;

/** A {@code ShulkerBullet}, which the client moves by its delta movement every tick between server positions. */
public final class PacketEntityShulkerBullet extends PacketEntity {
    public PacketEntityShulkerBullet(CultPlayer player, int id, Vec3 position) {
        super(player, id, EntityTypeIds.SHULKER_BULLET, position.x, position.y, position.z);
    }

    @Override
    public boolean movesItself() {
        return true;
    }

    /**
     * {@code ShulkerBullet#tick} on the client: {@code setPos} one delta movement on. Homing, gravity and the hit test
     * run only on the server, and {@code setPos} neither collides nor changes the delta movement. Inside-block effects
     * are not modelled.
     */
    @Override
    public void onMovement(CultPlayer player, boolean tickingReliably) {
        super.onMovement(player, tickingReliably);
        // Bedrock clients see Geyser's per-tick absolute moves, which the Geyser bridge already applies.
        if (getRiding() != null || player.isBedrockMovement()) return;
        ClientVersion version = player.getClientVersion();
        if (version != ClientVersion.V_1_21_11 && version.isOlderThan(ClientVersion.V_26_2)) return;
        Vec3 delta = deltaMovement;
        if (delta.lengthSqr() == 0.0D) return;
        newPacketLocation.offset(from -> delta);
        if (oldPacketLocation != null) oldPacketLocation.offset(from -> delta);
        if (clientPhysicalPosition != null) clientPhysicalPosition = clientPhysicalPosition.add(delta);
    }
}
