package ac.cult.cultac.protocol.codec.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundProjectilePower;
import ac.cult.cultac.protocol.testing.CodecFixture;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

/** ClientboundProjectilePowerPacket: a VarInt entity ID, then the acceleration power as a double. */
class ProjectilePowerCodecTest {
    /** Entity 35362, acceleration power 0.1. */
    private static final String BODY = "a294023fb999999999999a";

    @Test
    void theAccelerationPowerRoundTripsOnThe12111Wire() {
        var runtime = ProtocolRuntime.create(ProtocolData.load(ProtocolVersion.V1_21_11));
        var connection = new CodecFixture(runtime);
        connection.phase(ConnectionPhase.PLAY);
        int id = runtime.data()
                .packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND)
                .id("minecraft:projectile_power");
        assertEquals(133, id);
        ByteBuf bytes = Unpooled.wrappedBuffer(ByteBufUtil.decodeHexDump(BODY));
        ByteBuf written = Unpooled.buffer();
        try {
            var packet = connection.read(ClientboundPackets.PROJECTILE_POWER, id, bytes);
            assertEquals(new ClientboundProjectilePower(35362, .1), packet);

            connection.write(ClientboundPackets.PROJECTILE_POWER, packet, written);
            assertEquals(id, Wire.readVarInt(written));
            assertEquals(BODY, ByteBufUtil.hexDump(written));
        } finally {
            bytes.release();
            written.release();
        }
    }
}
