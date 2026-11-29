package ac.cult.cultac.protocol.packet.clientbound;

/** {@code effect} is null for an ID past the vanilla registry, as in {@link ClientboundUpdateMobEffect}. */
public record ClientboundRemoveMobEffect(int entityId, String effect) implements ClientboundPacket {}
