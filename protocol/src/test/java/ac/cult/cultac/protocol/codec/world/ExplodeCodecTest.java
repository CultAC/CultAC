package ac.cult.cultac.protocol.codec.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.UnsupportedOnVersionException;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundExplode;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

/**
 * ClientboundExplodePacket from 26.4: center, radius, block count, an optional particle, an optional sound and the
 * block particles; the player knockback and playSound of 26.3 are gone.
 */
class ExplodeCodecTest {
    private static final Vec3d CENTER = new Vec3d(1, 2, 3);
    private static final Vec3d KNOCKBACK = new Vec3d(0.25, -0.5, 1);

    @Test
    void the264WireHasNoKnockbackAndOptionalEffects() {
        ByteBuf bytes = Unpooled.buffer();
        try {
            // Neither effect present, no block particles.
            bytes.writeDouble(1).writeDouble(2).writeDouble(3).writeFloat(4).writeInt(5);
            int prefix = bytes.writerIndex();
            bytes.writeBoolean(false).writeBoolean(false);
            Wire.writeVarInt(bytes, 0);
            assertEquals(new ClientboundExplode(CENTER, Vec3d.ZERO), read(ProtocolVersion.V26_4, bytes));
            assertEquals(prefix, consumed(ProtocolVersion.V26_4, bytes));

            // The explosion Cult authors: both effects present.
            bytes.clear()
                    .writeDouble(1)
                    .writeDouble(2)
                    .writeDouble(3)
                    .writeFloat(4)
                    .writeInt(0);
            bytes.writeBoolean(true);
            Wire.writeVarInt(bytes, explosionParticle(ProtocolVersion.V26_4));
            bytes.writeBoolean(true);
            Wire.writeVarInt(bytes, 0);
            Wire.writeString(bytes, "minecraft:entity.generic.explode", 32767);
            bytes.writeBoolean(false);
            Wire.writeVarInt(bytes, 0);
            assertEquals(new ClientboundExplode(CENTER, Vec3d.ZERO), read(ProtocolVersion.V26_4, bytes));
            assertEquals(ByteBufUtil.hexDump(bytes), written(ProtocolVersion.V26_4, CENTER, Vec3d.ZERO));
        } finally {
            bytes.release();
        }
    }

    @Test
    void anAuthoredKnockbackIsRefusedWhereTheWireCannotCarryIt() {
        assertThrows(UnsupportedOnVersionException.class, () -> written(ProtocolVersion.V26_4, CENTER, KNOCKBACK));
    }

    @Test
    void the263WireKeepsItsKnockbackAndPlaySound() {
        ByteBuf bytes = Unpooled.buffer();
        try {
            bytes.writeDouble(1).writeDouble(2).writeDouble(3).writeFloat(4).writeInt(0);
            bytes.writeBoolean(true).writeDouble(0.25).writeDouble(-0.5).writeDouble(1);
            int prefix = bytes.writerIndex();
            Wire.writeVarInt(bytes, explosionParticle(ProtocolVersion.V26_3));
            Wire.writeVarInt(bytes, 0);
            Wire.writeString(bytes, "minecraft:entity.generic.explode", 32767);
            bytes.writeBoolean(false);
            Wire.writeVarInt(bytes, 0);
            bytes.writeBoolean(true);
            assertEquals(new ClientboundExplode(CENTER, KNOCKBACK), read(ProtocolVersion.V26_3, bytes));
            assertEquals(prefix, consumed(ProtocolVersion.V26_3, bytes));
            assertEquals(ByteBufUtil.hexDump(bytes), written(ProtocolVersion.V26_3, CENTER, KNOCKBACK));

            // An absent knockback is one false byte there.
            bytes.clear()
                    .writeDouble(1)
                    .writeDouble(2)
                    .writeDouble(3)
                    .writeFloat(4)
                    .writeInt(0);
            bytes.writeBoolean(false);
            assertEquals(new ClientboundExplode(CENTER, Vec3d.ZERO), read(ProtocolVersion.V26_3, bytes));
        } finally {
            bytes.release();
        }
    }

    private static int explosionParticle(ProtocolVersion version) {
        return ModelRegistryData.load(version)
                .registry("minecraft:particle_type")
                .id("minecraft:explosion");
    }

    private static ClientboundExplode read(ProtocolVersion version, ByteBuf bytes) {
        var runtime = ProtocolRuntime.create(ProtocolData.load(version));
        return (ClientboundExplode)
                runtime.decode(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND, id(runtime), bytes.duplicate());
    }

    /** The bytes the codec reads; the effects after them stay in the forwarded packet. */
    private static int consumed(ProtocolVersion version, ByteBuf bytes) {
        var runtime = ProtocolRuntime.create(ProtocolData.load(version));
        ByteBuf input = bytes.duplicate();
        runtime.decode(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND, id(runtime), input);
        return input.readerIndex();
    }

    private static String written(ProtocolVersion version, Vec3d center, Vec3d knockback) {
        var runtime = ProtocolRuntime.create(ProtocolData.load(version));
        ByteBuf output = Unpooled.buffer();
        try {
            runtime.encode(
                    ConnectionPhase.PLAY,
                    ClientboundPackets.EXPLODE,
                    new ClientboundExplode(center, knockback),
                    output);
            assertEquals(id(runtime), Wire.readVarInt(output));
            return ByteBufUtil.hexDump(output);
        } finally {
            output.release();
        }
    }

    private static int id(ProtocolRuntime runtime) {
        return runtime.data()
                .packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND)
                .id("minecraft:explode");
    }
}
