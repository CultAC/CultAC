package ac.cult.cultac.protocol.codec.connection;

import ac.cult.cultac.protocol.DroppedPacketException;
import ac.cult.cultac.protocol.MalformedPacketException;
import ac.cult.cultac.protocol.PacketCodec;
import ac.cult.cultac.protocol.ProtocolContext;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCustomPayload;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import java.util.Set;

/**
 * Paper exposes all serverbound custom payloads as raw DiscardedPayload data. From 26.4 the client also sends its
 * mods on minecraft:mod_list, a payload ServerboundCustomPayloadPacket types and frames by ModListPayload's own codec.
 */
public final class CustomPayloadCodec implements PacketCodec<ServerboundCustomPayload> {
    private static final String MOD_LIST = "minecraft:mod_list";

    private final Set<String> droppedOnFailure;

    /** A payload on one of {@code droppedOnFailure} that fails to decode is dropped, never forwarded. */
    public CustomPayloadCodec(Set<String> droppedOnFailure) {
        this.droppedOnFailure = Set.copyOf(droppedOnFailure);
    }

    @Override
    public ServerboundCustomPayload read(ByteBuf input, ProtocolContext context) {
        String channel = Wire.readIdentifier(input);
        if (channel.equals(MOD_LIST) && context.version().atLeast(ProtocolVersion.V26_4)) return modList(input);
        // Paper's ServerboundCustomPayloadPacket has an empty typed-payload list,
        // including minecraft:brand. DiscardedPayload enforces this bound in all
        // four pinned bundles; bytes after the identifier are the entire payload.
        int length = input.readableBytes();
        if (length > 32767) {
            if (droppedOnFailure.contains(channel))
                throw new DroppedPacketException("Custom payload on " + channel + " exceeds 32767 bytes");
            throw new MalformedPacketException("Custom payload exceeds 32767 bytes");
        }
        byte[] data = new byte[length];
        input.readBytes(data);
        return new ServerboundCustomPayload(channel, data);
    }

    /**
     * ModListPayload.STREAM_CODEC: up to 8192 mods, each an identifier with up to 32 properties of an identifier and
     * a string of 128 characters. DiscardedPayload's byte bound does not apply to it.
     */
    private static ServerboundCustomPayload modList(ByteBuf input) {
        int start = input.readerIndex();
        int mods = count(input, 8192);
        for (int mod = 0; mod < mods; mod++) {
            Wire.readIdentifier(input);
            int properties = count(input, 32);
            for (int property = 0; property < properties; property++) {
                Wire.readIdentifier(input);
                Wire.readString(input, 128);
            }
        }
        byte[] data = new byte[input.readerIndex() - start];
        input.getBytes(start, data);
        return new ServerboundCustomPayload(MOD_LIST, data);
    }

    /** ByteBufCodecs#readCount: a negative count passes, and its map then reads no entry. */
    private static int count(ByteBuf input, int maximum) {
        int count = Wire.readVarInt(input);
        if (count > maximum) throw new MalformedPacketException("Mod list count " + count + " exceeds " + maximum);
        return count;
    }
}
