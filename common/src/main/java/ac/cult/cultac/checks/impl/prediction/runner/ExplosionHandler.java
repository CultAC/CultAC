package ac.cult.cultac.checks.impl.prediction.runner;

import ac.cult.cultac.checks.BedrockSupported;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.PacketCodecUtil;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundExplode;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPacket;
import ac.cult.cultac.utils.data.TransactionVel;
import ac.cult.cultac.utils.math.Vec3;

@BedrockSupported
public class ExplosionHandler extends PacketModHandler {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("AntiExplosion")
            .stableKey("cult.velocity.anti_explosion")
            .configName("Explosion")
            .description("Did not take the expected explosion knockback")
            .setback(0)
            .build();

    public ExplosionHandler(CultPlayer cultPlayer) {
        super(cultPlayer, INFO);
    }

    @Override
    protected String getAdvantageConfigPath() {
        return "cult.checks.explosion";
    }

    @CultPacketHandler
    public void onExplode(PacketSendEvent<ClientboundExplode> event, CultPlayer player, ClientboundExplode packet) {
        Vec3 knockback = new Vec3(
                packet.knockback().x(),
                packet.knockback().y(),
                packet.knockback().z());
        // Only a host older than 26.4 sends a knockback here. A 26.4 client's explode packet has none: ViaVersion
        // sends it as an add_entity_motion, whose LpVec3 rounds it.
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_4))
            knockback = PacketCodecUtil.quantizeLpVec3(knockback);
        push(event, packet, knockback);
    }

    /**
     * ServerExplosion#hurtEntities sends its knockback as an impulse from 26.4, and
     * ClientPacketListener#handleAddEntityMotion adds the local player's to its delta movement. PacketEntityReplication
     * owns every other entity's.
     */
    @CultPacketHandler
    public void onAddEntityMotion(
            PacketSendEvent<ClientboundAddEntityMotion> event, CultPlayer player, ClientboundAddEntityMotion packet) {
        if (packet.entityId() != player.entityID) return;
        push(
                event,
                packet,
                new Vec3(
                        packet.impulse().x(),
                        packet.impulse().y(),
                        packet.impulse().z()));
    }

    private <R extends ClientboundPacket> void push(PacketSendEvent<R> event, R packet, Vec3 velocity) {
        // The client handles a sent dismount before this packet, so the knockback pushes the player.
        if (player.compensatedEntities.vehicles.serverPlayerVehicle != null
                && !player.compensatedEntities.vehicles.hasPendingServerDismount()) return;

        if (velocity.x != 0 || velocity.y != 0 || velocity.z != 0) {
            if (shouldUseBundledProof()) {
                CultPlayer.TrackedTransaction transaction = bundlePacketWithTrailingTransaction(event, packet);
                if (transaction != null) {
                    handleEventAfterTransaction(
                            velocity, false, transaction.transaction(), TransactionVel.UNKNOWN_SOURCE_ENTITY_ID);
                    return;
                }
            }

            player.sendTransaction();
            handleEvent(velocity, false, event, TransactionVel.UNKNOWN_SOURCE_ENTITY_ID);
        }
    }
}
