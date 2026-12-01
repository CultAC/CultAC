package ac.cult.cultac.protocol.codec.entity;

import ac.cult.cultac.protocol.ProtocolContext;
import ac.cult.cultac.protocol.WritablePacketCodec;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntityMotion;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;

/** ClientboundAddEntityMotionPacket: the entity ID, then the impulse as Vec3.LP_STREAM_CODEC. */
public final class AddEntityMotionCodec implements WritablePacketCodec<ClientboundAddEntityMotion> {
    @Override
    public ClientboundAddEntityMotion read(ByteBuf input, ProtocolContext context) {
        return new ClientboundAddEntityMotion(Wire.readVarInt(input), Wire.readLpVec3(input));
    }

    @Override
    public void write(ByteBuf output, ProtocolContext context, ClientboundAddEntityMotion packet) {
        Wire.writeVarInt(output, packet.entityId());
        Wire.writeLpVec3(output, packet.impulse());
    }
}
