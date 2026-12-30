package ac.cult.cultac.protocol;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.codec.connection.PingCodec;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.testing.CodecFixture;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PacketCatalogTest {
    @Test
    void chunkCachePacketsDecodeSignedCenterAndRadiusOnEveryWire() {
        for (var version : ProtocolVersion.values()) {
            var data = ProtocolData.load(version);
            var connection = new CodecFixture(ProtocolRuntime.create(data));
            connection.phase(ConnectionPhase.PLAY);
            var packets = data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND);
            ByteBuf bytes = Unpooled.buffer();
            try {
                Wire.writeVarInt(bytes, -129);
                Wire.writeVarInt(bytes, 256);
                var center = connection.read(
                        ClientboundPackets.SET_CHUNK_CACHE_CENTER, packets.id("minecraft:set_chunk_cache_center"), bytes);
                assertEquals(-129, center.x());
                assertEquals(256, center.z());
                bytes.clear();
                Wire.writeVarInt(bytes, 3);
                var radius = connection.read(
                        ClientboundPackets.SET_CHUNK_CACHE_RADIUS, packets.id("minecraft:set_chunk_cache_radius"), bytes);
                assertEquals(3, radius.radius());
            } finally {
                bytes.release();
            }
        }
    }

    @Test
    void namesPresentInOnlySomeDeclaredPhasesOrRenamesCarriedTogetherFailInitialization() {
        ProtocolData data = ProtocolData.load(ProtocolVersion.V26_2);
        // set_health exists in play only, so a configuration declaration is wrong.
        var phases = new PacketType<>(
                "phases",
                ClientboundPing.class,
                PacketDirection.CLIENTBOUND,
                Set.of(ConnectionPhase.CONFIGURATION, ConnectionPhase.PLAY),
                List.of("minecraft:set_health"),
                ProtocolVersion.V1_21_3,
                new PingCodec());
        assertThrows(ProtocolResolutionException.class, () -> ProtocolRuntime.create(data, List.of(phases)));
        // A rename's names never coexist; two present names need a codec that tells them apart.
        var renamed = new PacketType<>(
                "renamed",
                ClientboundPing.class,
                PacketDirection.CLIENTBOUND,
                Set.of(ConnectionPhase.PLAY),
                List.of("minecraft:ping", "minecraft:set_health"),
                ProtocolVersion.V1_21_3,
                new PingCodec());
        assertThrows(ProtocolResolutionException.class, () -> ProtocolRuntime.create(data, List.of(renamed)));
    }

    @Test
    void emptyFamiliesRejectTrailingBytesWhileIgnoredFamiliesLeaveThemUnread() {
        ProtocolData data = ProtocolData.load(ProtocolVersion.V26_3);
        CodecFixture connection = new CodecFixture(ProtocolRuntime.create(data));
        connection.phase(ConnectionPhase.PLAY);
        int tickEnd =
                data.packets(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND).id("minecraft:client_tick_end");
        int sign =
                data.packets(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND).id("minecraft:sign_update");
        ByteBuf bytes = Unpooled.buffer();
        try {
            assertSame(
                    ServerboundPackets.CLIENT_TICK_END.opaqueValue(),
                    connection.read(ServerboundPackets.CLIENT_TICK_END, tickEnd, bytes));
            bytes.writeByte(0);
            assertThrows(
                    MalformedPacketException.class,
                    () -> connection.read(ServerboundPackets.CLIENT_TICK_END, tickEnd, bytes));
            assertSame(
                    ServerboundPackets.SIGN_UPDATE.opaqueValue(),
                    connection.read(ServerboundPackets.SIGN_UPDATE, sign, bytes));
        } finally {
            bytes.release();
        }
        assertTrue(ClientboundPackets.BUNDLE_DELIMITER.writable());
        assertFalse(ServerboundPackets.CLIENT_TICK_END.writable());
        assertFalse(ServerboundPackets.SIGN_UPDATE.writable());
    }
}
