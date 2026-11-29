package ac.cult.cultac.protocol;

import static ac.cult.cultac.protocol.ConnectionPhase.PLAY;
import static ac.cult.cultac.protocol.PacketDirection.CLIENTBOUND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.Packets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveMobEffect;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateMobEffect;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

/**
 * ClientboundUpdateMobEffectPacket and ClientboundRemoveMobEffectPacket read the effect with MobEffect.STREAM_CODEC, a
 * VarInt ID in the client's mob effect registry.
 */
class MobEffectRegistryIdTest {
    private static final int ENTITY = 627_403;

    @Test
    void anIdPastTheVanillaRegistryDecodesWithoutAVanillaEffect() {
        for (var version : ProtocolVersion.values()) {
            var runtime = runtime(version);
            int size = runtime.data().registry("minecraft:mob_effect").size();
            for (int id : new int[] {size, size + 8}) {
                assertEquals(
                        new ClientboundUpdateMobEffect(ENTITY, null, 0),
                        update(runtime, id),
                        version + " update " + id);
                assertEquals(
                        new ClientboundRemoveMobEffect(ENTITY, null), remove(runtime, id), version + " remove " + id);
            }
        }
    }

    @Test
    void vanillaIdsStillDecodeByName() {
        for (var version : ProtocolVersion.values()) {
            var runtime = runtime(version);
            var effects = runtime.data().registry("minecraft:mob_effect");
            int last = effects.size() - 1;
            assertEquals(
                    new ClientboundUpdateMobEffect(ENTITY, "minecraft:speed", 0), update(runtime, 0), version + " 0");
            assertEquals(
                    new ClientboundUpdateMobEffect(ENTITY, effects.name(last), 0),
                    update(runtime, last),
                    version + " " + last);
            assertEquals(new ClientboundRemoveMobEffect(ENTITY, "minecraft:speed"), remove(runtime, 0), version + " 0");
        }
    }

    @Test
    void aNegativeIdIsInNoRegistry() {
        var runtime = runtime(ProtocolVersion.V26_3);
        assertThrows(MalformedPacketException.class, () -> update(runtime, -1));
        assertThrows(MalformedPacketException.class, () -> remove(runtime, -1));
    }

    private static ProtocolRuntime runtime(ProtocolVersion version) {
        return ProtocolRuntime.create(ProtocolData.load(version), Packets.all());
    }

    /** An infinite effect of amplifier 0 without particles or icon. */
    private static Object update(ProtocolRuntime runtime, int effect) {
        ByteBuf input = Unpooled.buffer();
        try {
            Wire.writeVarInt(input, ENTITY);
            Wire.writeVarInt(input, effect);
            Wire.writeVarInt(input, 0);
            Wire.writeVarInt(input, -1);
            input.writeByte(0);
            return runtime.decode(PLAY, CLIENTBOUND, id(runtime, "update_mob_effect"), input);
        } finally {
            input.release();
        }
    }

    private static Object remove(ProtocolRuntime runtime, int effect) {
        ByteBuf input = Unpooled.buffer();
        try {
            Wire.writeVarInt(input, ENTITY);
            Wire.writeVarInt(input, effect);
            return runtime.decode(PLAY, CLIENTBOUND, id(runtime, "remove_mob_effect"), input);
        } finally {
            input.release();
        }
    }

    private static int id(ProtocolRuntime runtime, String name) {
        return runtime.data().packets(PLAY, CLIENTBOUND).id("minecraft:" + name);
    }
}
