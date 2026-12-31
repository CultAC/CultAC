package ac.cult.cultac.protocol.codec.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.UnsupportedOnVersionException;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.testing.CodecFixture;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

/** ClientboundAddEntityMotionPacket: a VarInt entity ID, then Vec3.LP_STREAM_CODEC; play clientbound 2 from 26.4. */
class AddEntityMotionCodecTest {
    /** LpVec3 of (1, -1, 0), as set_entity_motion carries it. */
    private static final String IMPULSE = "f1ff7ffe0003";

    @Test
    void theImpulseRoundTripsOnThe264Wire() {
        var runtime = ProtocolRuntime.create(ProtocolData.load(ProtocolVersion.V26_4));
        var connection = new CodecFixture(runtime);
        connection.phase(ConnectionPhase.PLAY);
        int id = runtime.data()
                .packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND)
                .id("minecraft:add_entity_motion");
        assertEquals(2, id);
        ByteBuf bytes = Unpooled.buffer();
        ByteBuf written = Unpooled.buffer();
        try {
            Wire.writeVarInt(bytes, 300);
            bytes.writeBytes(ByteBufUtil.decodeHexDump(IMPULSE));
            var packet = connection.read(ClientboundPackets.ADD_ENTITY_MOTION, id, bytes);
            assertEquals(new ClientboundAddEntityMotion(300, new Vec3d(1, -1, 0)), packet);

            connection.write(ClientboundPackets.ADD_ENTITY_MOTION, packet, written);
            assertEquals(id, Wire.readVarInt(written));
            assertEquals(ByteBufUtil.hexDump(bytes), ByteBufUtil.hexDump(written));

            // The impulse shares set_entity_motion's vector encoding, whose packet stays its own family.
            bytes.readerIndex(0);
            int motion = runtime.data()
                    .packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND)
                    .id("minecraft:set_entity_motion");
            assertEquals(
                    new ClientboundEntityMotion(300, new Vec3d(1, -1, 0)),
                    connection.read(ClientboundPackets.ENTITY_MOTION, motion, bytes));
        } finally {
            bytes.release();
            written.release();
        }
    }

    @Test
    void earlierWiresHaveNoSuchPacket() {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            var runtime = ProtocolRuntime.create(ProtocolData.load(version));
            boolean present = version.atLeast(ProtocolVersion.V26_4);
            assertEquals(present, runtime.supports(ClientboundPackets.ADD_ENTITY_MOTION), version.name());
            assertTrue(runtime.contains(ClientboundPackets.ADD_ENTITY_MOTION));
            if (present) continue;
            assertFalse(runtime.data()
                            .packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND)
                            .id("minecraft:add_entity_motion")
                    >= 0);
            ByteBuf output = Unpooled.buffer();
            try {
                assertThrows(
                        UnsupportedOnVersionException.class,
                        () -> runtime.encode(
                                ConnectionPhase.PLAY,
                                ClientboundPackets.ADD_ENTITY_MOTION,
                                new ClientboundAddEntityMotion(1, Vec3d.ZERO),
                                output));
                assertEquals(0, output.writerIndex());
            } finally {
                output.release();
            }
        }
    }
}
