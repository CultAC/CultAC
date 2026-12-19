package ac.cult.cultac.protocol.packet.clientbound;

/** ClientPacketListener#handleProjectilePowerPacket sets an AbstractHurtingProjectile's acceleration power. */
public record ClientboundProjectilePower(int entityId, double accelerationPower) implements ClientboundPacket {}
