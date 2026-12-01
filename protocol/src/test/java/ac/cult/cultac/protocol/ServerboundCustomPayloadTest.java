package ac.cult.cultac.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCustomPayload;
import ac.cult.cultac.protocol.testing.CodecFixture;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * Serverbound custom payloads on every supported wire. DiscardedPayload bounds a payload at 32767 bytes; from 26.4
 * minecraft:mod_list is ModListPayload, which its own codec frames: a map of up to 8192 mods, each an identifier and
 * a map of up to 32 properties of an identifier and a string of 128 characters.
 */
class ServerboundCustomPayloadTest {
    private static final ConnectionPhase[] PHASES = {ConnectionPhase.CONFIGURATION, ConnectionPhase.PLAY};

    private static ServerboundCustomPayload read(
            ProtocolVersion version, ConnectionPhase phase, String channel, Consumer<ByteBuf> payload) {
        var data = ProtocolData.load(version);
        var connection = new CodecFixture(ProtocolRuntime.create(data));
        connection.phase(phase);
        int id = data.packets(phase, PacketDirection.SERVERBOUND).id("minecraft:custom_payload");
        ByteBuf bytes = Unpooled.buffer();
        try {
            Wire.writeString(bytes, channel, 32767);
            payload.accept(bytes);
            return connection.read(ServerboundPackets.CUSTOM_PAYLOAD, id, bytes);
        } finally {
            bytes.release();
        }
    }

    private static byte[] bytes(Consumer<ByteBuf> payload) {
        ByteBuf bytes = Unpooled.buffer();
        try {
            payload.accept(bytes);
            return ByteBufUtil.getBytes(bytes);
        } finally {
            bytes.release();
        }
    }

    /** {@code mods} mods, each with the two properties a mod loader would name it by. */
    private static Consumer<ByteBuf> modList(int mods) {
        return bytes -> {
            Wire.writeVarInt(bytes, mods);
            for (int mod = 0; mod < mods; mod++) {
                Wire.writeString(bytes, "loader:some_mod_number_" + mod, 32767);
                Wire.writeVarInt(bytes, 2);
                Wire.writeString(bytes, "loader:version", 32767);
                Wire.writeString(bytes, "1.2.3+build." + mod, 128);
                Wire.writeString(bytes, "loader:name", 32767);
                Wire.writeString(bytes, "Some Mod Number " + mod, 128);
            }
        };
    }

    @Test
    void theVanillaClientsEmptyModListReadsOnEveryWire() {
        for (var version : ProtocolVersion.values())
            for (var phase : PHASES) {
                var packet = read(version, phase, "minecraft:mod_list", modList(0));
                assertEquals("minecraft:mod_list", packet.channel());
                assertArrayEquals(new byte[] {0}, packet.data(), version.name());
            }
    }

    @Test
    void aModListPastTheDiscardedPayloadBoundReadsFrom264Alone() {
        byte[] list = bytes(modList(600));
        assertTrue(list.length > 32767);
        for (var version : ProtocolVersion.values())
            for (var phase : PHASES) {
                if (version.atLeast(ProtocolVersion.V26_4)) {
                    var packet = read(version, phase, "minecraft:mod_list", modList(600));
                    assertArrayEquals(list, packet.data(), version.name());
                } else {
                    assertThrows(
                            MalformedPacketException.class,
                            () -> read(version, phase, "minecraft:mod_list", modList(600)),
                            version.name());
                }
            }
    }

    @Test
    void aModListKeepsItsCodecsLimits() {
        var version = ProtocolVersion.V26_4;
        for (var phase : PHASES) {
            // The mods, the properties of a mod and a property's value each have their own limit.
            assertThrows(
                    MalformedPacketException.class,
                    () -> read(version, phase, "minecraft:mod_list", bytes -> Wire.writeVarInt(bytes, 8193)));
            assertThrows(
                    MalformedPacketException.class,
                    () -> read(version, phase, "minecraft:mod_list", bytes -> {
                        Wire.writeVarInt(bytes, 1);
                        Wire.writeString(bytes, "loader:mod", 32767);
                        Wire.writeVarInt(bytes, 33);
                    }));
            assertThrows(
                    MalformedPacketException.class,
                    () -> read(version, phase, "minecraft:mod_list", bytes -> {
                        Wire.writeVarInt(bytes, 1);
                        Wire.writeString(bytes, "loader:mod", 32767);
                        Wire.writeVarInt(bytes, 1);
                        Wire.writeString(bytes, "loader:version", 32767);
                        Wire.writeString(bytes, "v".repeat(129), 32767);
                    }));
            assertThrows(
                    MalformedPacketException.class,
                    () -> read(version, phase, "minecraft:mod_list", bytes -> {
                        Wire.writeVarInt(bytes, 1);
                        Wire.writeString(bytes, "Not An Identifier", 32767);
                        Wire.writeVarInt(bytes, 0);
                    }));
            // A list that ends early, and bytes after one that ended.
            assertThrows(
                    MalformedPacketException.class,
                    () -> read(version, phase, "minecraft:mod_list", bytes -> Wire.writeVarInt(bytes, 2)));
            assertThrows(
                    MalformedPacketException.class,
                    () -> read(version, phase, "minecraft:mod_list", modList(3).andThen(bytes -> bytes.writeByte(0))));
            // ByteBufCodecs#map reads no entry for a negative count.
            byte[] negative = bytes(bytes -> Wire.writeVarInt(bytes, -1));
            assertArrayEquals(
                    negative,
                    read(version, phase, "minecraft:mod_list", bytes -> Wire.writeVarInt(bytes, -1))
                            .data());
        }
    }

    @Test
    void everyOtherChannelKeepsTheDiscardedPayloadBoundOnEveryWire() {
        for (var version : ProtocolVersion.values())
            for (var phase : PHASES)
                for (String channel : new String[] {"minecraft:brand", "some:channel"}) {
                    var packet = read(version, phase, channel, bytes -> bytes.writeZero(32767));
                    assertEquals(channel, packet.channel());
                    assertEquals(32767, packet.data().length);
                    assertThrows(
                            MalformedPacketException.class,
                            () -> read(version, phase, channel, bytes -> bytes.writeZero(32768)),
                            version.name());
                }
    }
}
