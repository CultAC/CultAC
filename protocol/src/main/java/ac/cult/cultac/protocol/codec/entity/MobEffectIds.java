package ac.cult.cultac.protocol.codec.entity;

import ac.cult.cultac.protocol.ProtocolContext;

/** MobEffect.STREAM_CODEC: a VarInt ID in the client's mob effect registry. */
final class MobEffectIds {
    private MobEffectIds() {}

    /**
     * The vanilla name of effect {@code id}, or null past the vanilla registry: a client that accepts such an ID holds
     * an entry the server registered, which has no vanilla behaviour. A negative ID is in no registry.
     */
    static String name(int id, ProtocolContext context) {
        var effects = context.data().registry("minecraft:mob_effect");
        return id >= effects.size() ? null : effects.name(id);
    }
}
