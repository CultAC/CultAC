package ac.cult.cultac.protocol.packet.clientbound;

/**
 * Effect identity and strength consumed by entity compensation. {@code effect} is null for an ID past the vanilla
 * registry, an entry the server registered that has no vanilla behaviour.
 */
public record ClientboundUpdateMobEffect(int entityId, String effect, int amplifier) implements ClientboundPacket {}
