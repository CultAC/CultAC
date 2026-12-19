package ac.cult.cultac.protocol.wire;

import ac.cult.cultac.protocol.MalformedPacketException;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Wire primitives. Helpers consume bytes; packet decoding uses a duplicate buffer. */
public final class Wire {
    public static final int MAX_STRING_LENGTH = 32767;
    private static final double LP_MIN = 3.051944088384301E-5;
    private static final double LP_MAX = 1.7179869183E10;
    private static final String DEFAULT_NAMESPACE_PREFIX = "minecraft:";

    private Wire() {}

    /** Length-prefixed IDs, following PacketEvents' readVarIntArray loop. */
    public static List<Integer> readVarIntList(ByteBuf buffer) {
        return readVarIntList(buffer, readVarInt(buffer));
    }

    public static List<Integer> readVarIntList(ByteBuf buffer, int count) {
        // Every VarInt needs at least one byte; reject impossible counts before allocation.
        if (count < 0 || count > buffer.readableBytes())
            throw new MalformedPacketException("Invalid VarInt list size " + count);
        var values = new ArrayList<Integer>(count);
        for (int i = 0; i < count; i++) values.add(readVarInt(buffer));
        return values;
    }

    public static void requireBytes(ByteBuf buffer, int length) {
        if (length < 0 || length > buffer.readableBytes()) {
            throw new MalformedPacketException("Expected " + length + " bytes, available " + buffer.readableBytes());
        }
    }

    /** A vanilla length prefix with an explicit allocation/collection limit. */
    public static int readLength(ByteBuf buffer, int maximum) {
        int length = readVarInt(buffer);
        if (length < 0 || length > maximum) throw new MalformedPacketException("Invalid length " + length);
        return length;
    }

    /** FriendlyByteBuf.readEnum is strict; ID mappers with defaults must not use this helper. */
    public static int readEnumOrdinal(ByteBuf buffer, int count) {
        int ordinal = readVarInt(buffer);
        if (ordinal < 0 || ordinal >= count) throw new MalformedPacketException("Invalid enum ordinal " + ordinal);
        return ordinal;
    }

    public static int readVarInt(ByteBuf buffer) {
        int readable = buffer.readableBytes();
        if (readable > 0) {
            byte b0 = buffer.readByte();
            if (b0 >= 0) {
                return b0;
            }
            int value = b0 & 0x7f;
            if (readable > 1) {
                byte b1 = buffer.readByte();
                if (b1 >= 0) {
                    return value | (b1 << 7);
                }
                return readVarIntSlow(buffer, value | ((b1 & 0x7f) << 7));
            }
        }
        throw new MalformedPacketException("Expected 1 bytes, available 0");
    }

    private static int readVarIntSlow(ByteBuf buffer, int value) {
        // Vanilla accepts non-minimal encodings and unused high bits in byte five.
        for (int index = 2; index < 5; index++) {
            requireBytes(buffer, 1);
            int next = buffer.readUnsignedByte();
            value |= (next & 0x7f) << (index * 7);
            if ((next & 0x80) == 0) {
                return value;
            }
        }
        throw new MalformedPacketException("VarInt exceeds five bytes");
    }

    /** Inspect a packet ID without changing indices or creating a buffer view. */
    public static int peekVarInt(ByteBuf buffer) {
        return (int) peekVarIntWithEnd(buffer);
    }

    /**
     * Inspect a VarInt without changing indices. The low 32 bits carry the decoded value and the high 32 bits carry
     * the buffer index immediately following the VarInt.
     */
    public static long peekVarIntWithEnd(ByteBuf buffer) {
        int start = buffer.readerIndex();
        int end = buffer.writerIndex();
        if (start < end) {
            byte b0 = buffer.getByte(start);
            if (b0 >= 0) return (((long) (start + 1)) << 32) | b0;
            int value = b0 & 0x7f;
            if (start + 1 < end) {
                byte b1 = buffer.getByte(start + 1);
                if (b1 >= 0) return (((long) (start + 2)) << 32) | (value | (b1 << 7));
                return peekVarIntWithEndSlow(buffer, start, end, value | ((b1 & 0x7f) << 7));
            }
        }
        throw new MalformedPacketException("Truncated VarInt");
    }

    private static long peekVarIntWithEndSlow(ByteBuf buffer, int start, int end, int value) {
        for (int index = 2; index < 5; index++) {
            if (start + index >= end) throw new MalformedPacketException("Truncated VarInt");
            int next = buffer.getUnsignedByte(start + index);
            value |= (next & 0x7f) << (index * 7);
            if ((next & 0x80) == 0) return (((long) (start + index + 1)) << 32) | (value & 0xffffffffL);
        }
        throw new MalformedPacketException("VarInt exceeds five bytes");
    }

    public static void writeVarInt(ByteBuf buffer, int value) {
        while ((value & ~0x7f) != 0) {
            buffer.writeByte((value & 0x7f) | 0x80);
            value >>>= 7;
        }
        buffer.writeByte(value);
    }

    public static long readVarLong(ByteBuf buffer) {
        long value = 0;
        for (int index = 0; index < 10; index++) {
            requireBytes(buffer, 1);
            int next = buffer.readUnsignedByte();
            value |= (long) (next & 0x7f) << (index * 7);
            if ((next & 0x80) == 0) {
                return value;
            }
        }
        throw new MalformedPacketException("VarLong exceeds ten bytes");
    }

    public static void writeVarLong(ByteBuf buffer, long value) {
        while ((value & ~0x7fL) != 0) {
            buffer.writeByte((int) (value & 0x7f) | 0x80);
            value >>>= 7;
        }
        buffer.writeByte((int) value);
    }

    public static String readString(ByteBuf buffer, int maxLength) {
        if (maxLength < 0) {
            throw new IllegalArgumentException("Negative string limit");
        }
        int bytes = readVarInt(buffer);
        if (bytes < 0 || bytes > ByteBufUtil.utf8MaxBytes(maxLength)) {
            throw new MalformedPacketException("String byte length exceeds " + maxLength + " UTF-16 code units");
        }
        requireBytes(buffer, bytes);
        // Utf8String.read uses replacement decoding for malformed UTF-8 too.
        String value = buffer.toString(buffer.readerIndex(), bytes, StandardCharsets.UTF_8);
        buffer.skipBytes(bytes);
        if (value.length() > maxLength) {
            throw new MalformedPacketException("String exceeds " + maxLength + " UTF-16 code units");
        }
        return value;
    }

    public static void writeString(ByteBuf buffer, CharSequence value, int maxLength) {
        if (maxLength < 0 || value.length() > maxLength) {
            throw new IllegalArgumentException("String exceeds " + maxLength + " UTF-16 code units");
        }
        // Netty's handling of unpaired surrogates is part of vanilla's encoding.
        ByteBuf encoded = buffer.alloc().buffer(ByteBufUtil.utf8MaxBytes(value));
        try {
            int length = ByteBufUtil.writeUtf8(encoded, value);
            if (length > 3L * maxLength) {
                throw new IllegalArgumentException("Encoded string exceeds limit");
            }
            writeVarInt(buffer, length);
            buffer.writeBytes(encoded);
        } finally {
            encoded.release();
        }
    }

    /** ResourceLocation/Identifier parsing: an omitted namespace defaults to minecraft. */
    public static String readIdentifier(ByteBuf buffer) {
        String value = readString(buffer, 32767);
        int separator = value.indexOf(':');
        int pathStart = separator + 1;
        // Paper's identifier constructor checks the normalized spelling, including
        // the default namespace, against both UTF-16 and utf8MaxBytes bounds.
        int length = separator > 0 ? value.length() : DEFAULT_NAMESPACE_PREFIX.length() + value.length() - pathStart;
        if (length > 32767 || ByteBufUtil.utf8MaxBytes(length) > 65535) {
            throw new MalformedPacketException("Identifier exceeds Paper's length bound");
        }
        for (int i = 0; i < separator; i++) {
            if (!identifierCharacter(value.charAt(i))) {
                throw new MalformedPacketException("Invalid identifier namespace");
            }
        }
        for (int i = pathStart; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '/' && !identifierCharacter(c)) {
                throw new MalformedPacketException("Invalid identifier path");
            }
        }
        return separator > 0 ? value : DEFAULT_NAMESPACE_PREFIX + value.substring(pathStart);
    }

    private static boolean identifierCharacter(char c) {
        return c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_' || c == '-' || c == '.';
    }

    public static UUID readUuid(ByteBuf buffer) {
        requireBytes(buffer, 16);
        return new UUID(buffer.readLong(), buffer.readLong());
    }

    public static void writeUuid(ByteBuf buffer, UUID value) {
        buffer.writeLong(value.getMostSignificantBits());
        buffer.writeLong(value.getLeastSignificantBits());
    }

    public static BlockPos readBlockPos(ByteBuf buffer) {
        requireBytes(buffer, 8);
        return BlockPos.of(buffer.readLong());
    }

    public static void writeBlockPos(ByteBuf buffer, BlockPos value) {
        buffer.writeLong(value.asLong());
    }

    public static float readAngle(ByteBuf buffer) {
        requireBytes(buffer, 1);
        return buffer.readByte() * (360.0f / 256.0f);
    }

    public static void writeAngle(ByteBuf buffer, ProtocolVersion version, float angle) {
        float scaled = angle * 256.0f / 360.0f;
        // From V26_1 vanilla Mth.floor delegates to Math.floor. Earlier supported
        // versions have observable integer overflow for extreme negative floats.
        if (version.atLeast(ProtocolVersion.V26_1)) {
            buffer.writeByte((int) Math.floor(scaled));
            return;
        }
        int truncated = (int) scaled;
        buffer.writeByte(scaled < truncated ? truncated - 1 : truncated);
    }

    public static Vec3d readShortVelocity(ByteBuf buffer) {
        requireBytes(buffer, 6);
        return new Vec3d(buffer.readShort() / 8000.0, buffer.readShort() / 8000.0, buffer.readShort() / 8000.0);
    }

    public static void writeShortVelocity(ByteBuf buffer, Vec3d velocity) {
        buffer.writeShort(quantizeShortVelocity(velocity.x()));
        buffer.writeShort(quantizeShortVelocity(velocity.y()));
        buffer.writeShort(quantizeShortVelocity(velocity.z()));
    }

    private static int quantizeShortVelocity(double value) {
        return (int) (Math.max(-3.9, Math.min(3.9, value)) * 8000.0);
    }

    /** Matches vanilla LpVec3, including its mixed byte order and unsigned scale. */
    public static Vec3d readLpVec3(ByteBuf buffer) {
        requireBytes(buffer, 1);
        int low = buffer.readUnsignedByte();
        if (low == 0) {
            return Vec3d.ZERO;
        }
        requireBytes(buffer, 5);
        int middle = buffer.readUnsignedByte();
        long packed = (buffer.readUnsignedInt() << 16) | (middle << 8) | low;
        long scale = low & 3;
        if ((low & 4) != 0) {
            scale |= (readVarInt(buffer) & 0xffffffffL) << 2;
        }
        return new Vec3d(unpackLp(packed >> 3) * scale, unpackLp(packed >> 18) * scale, unpackLp(packed >> 33) * scale);
    }

    public static void writeLpVec3(ByteBuf buffer, Vec3d value) {
        double x = sanitizeLp(value.x());
        double y = sanitizeLp(value.y());
        double z = sanitizeLp(value.z());
        double maximum = Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
        if (maximum < LP_MIN) {
            buffer.writeByte(0);
            return;
        }
        long scale = (long) Math.ceil(maximum);
        boolean continued = scale > 3;
        long packed = (scale & 3)
                | (continued ? 4 : 0)
                | packLp(x / scale) << 3
                | packLp(y / scale) << 18
                | packLp(z / scale) << 33;
        buffer.writeByte((int) packed);
        buffer.writeByte((int) (packed >> 8));
        buffer.writeInt((int) (packed >> 16));
        if (continued) {
            writeVarInt(buffer, (int) (scale >> 2));
        }
    }

    private static double sanitizeLp(double value) {
        return Double.isNaN(value) ? 0 : Math.max(-LP_MAX, Math.min(LP_MAX, value));
    }

    private static long packLp(double value) {
        return Math.round((value * 0.5 + 0.5) * 32766.0);
    }

    private static double unpackLp(long value) {
        return Math.min(value & 0x7fff, 32766) * 2.0 / 32766.0 - 1;
    }

    public static Vec3d readVec3(ByteBuf buffer) {
        requireBytes(buffer, 24);
        return new Vec3d(buffer.readDouble(), buffer.readDouble(), buffer.readDouble());
    }

    public static void writeVec3(ByteBuf buffer, Vec3d value) {
        buffer.writeDouble(value.x()).writeDouble(value.y()).writeDouble(value.z());
    }

    public static Set<Relative> readRelatives(ByteBuf buffer) {
        requireBytes(buffer, 4);
        return Relative.unpack(buffer.readInt());
    }

    public static void writeRelatives(ByteBuf buffer, Set<Relative> relatives) {
        buffer.writeInt(Relative.pack(relatives));
    }
}
