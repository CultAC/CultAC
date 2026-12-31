package ac.cult.cultac.protocol.wire;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.MalformedPacketException;
import ac.cult.cultac.protocol.value.Vec3d;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class WireTest {
    @Test
    void packetIdPeekPreservesIndicesAndMatchesVanillasNonMinimalEncodings() {
        ByteBuf buffer = Unpooled.buffer();
        try {
            for (String hex :
                    new String[] {"00", "7f", "8001", "ffffffff07", "8080808008", "ffffffff0f", "8000", "ffffffff7f"}) {
                buffer.clear()
                        .writeInt(123)
                        .writeBytes(ByteBufUtil.decodeHexDump(hex))
                        .writeInt(456);
                buffer.readerIndex(4);
                int end = buffer.writerIndex();
                int id = Wire.peekVarInt(buffer);
                assertEquals(4, buffer.readerIndex());
                assertEquals(end, buffer.writerIndex());
                assertEquals(1, buffer.refCnt());
                assertEquals(Wire.readVarInt(buffer), id);
                assertEquals(456, buffer.readInt());
            }
            for (String malformed : new String[] {"", "80", "808080808000"}) {
                buffer.clear().writeInt(123).writeBytes(ByteBufUtil.decodeHexDump(malformed));
                buffer.readerIndex(4);
                int end = buffer.writerIndex();
                assertThrows(MalformedPacketException.class, () -> Wire.peekVarInt(buffer));
                assertEquals(4, buffer.readerIndex());
                assertEquals(end, buffer.writerIndex());
            }
        } finally {
            buffer.release();
        }
    }

    @Test
    void stringsUseUtf16LimitsAndRejectTruncationAndOversizedLengths() {
        ByteBuf buffer = Unpooled.buffer();
        try {
            for (String value : new String[] {"", "a", "\u0000", "\u20ac", "\ud83d\ude80"}) {
                Wire.writeString(buffer.clear(), value, value.length());
                assertEquals(value, Wire.readString(buffer, value.length()));
            }
            assertThrows(IllegalArgumentException.class, () -> Wire.writeString(buffer.clear(), "\ud83d\ude80", 1));
            assertThrows(
                    MalformedPacketException.class,
                    () -> Wire.readString(buffer.clear().writeByte(1), 1));
            assertThrows(
                    MalformedPacketException.class,
                    () -> Wire.readString(buffer.clear().writeByte(4), 1));
            Wire.writeVarInt(buffer.clear(), -1);
            assertThrows(MalformedPacketException.class, () -> Wire.readString(buffer, 3));
            Wire.writeString(buffer.clear(), "abc", 3);
            assertThrows(MalformedPacketException.class, () -> Wire.readString(buffer, 2));
            buffer.clear().writeByte(1).writeByte(0x80);
            assertEquals("\ufffd", Wire.readString(buffer, 1));
        } finally {
            buffer.release();
        }
    }

    @Test
    void lowPrecisionZeroAndTruncation() {
        ByteBuf buffer = Unpooled.buffer();
        try {
            Wire.writeLpVec3(buffer, new Vec3d(-0.0, Double.NaN, Double.MIN_VALUE));
            assertEquals("00", ByteBufUtil.hexDump(buffer));
            assertEquals(Vec3d.ZERO, Wire.readLpVec3(buffer));
            Wire.writeLpVec3(buffer.clear(), new Vec3d(1234.5, -8, 2));
            byte[] bytes = ByteBufUtil.getBytes(buffer);
            for (int length = 0; length < bytes.length; length++) {
                buffer.clear().writeBytes(bytes, 0, length);
                assertThrows(MalformedPacketException.class, () -> Wire.readLpVec3(buffer));
            }
        } finally {
            buffer.release();
        }
    }

    @Test
    void identifiersMatchTheNormalizingParser() {
        List<String> values = new ArrayList<>(List.of(
                "minecraft:stone",
                "stone",
                "",
                ":",
                ":stone",
                "minecraft:",
                "a:b/c.d-e_f",
                "realms:block/chest/0",
                "a::b",
                "a:b:c",
                "Minecraft:stone",
                "minecraft:Stone",
                "a/b:c",
                "path/only",
                "with space",
                "minecraft:\u00e9",
                "\u00e9:stone",
                "\u00e9",
                "minecraft:\ud83d\ude00",
                "minecraft:\ud800",
                "\u0000:a",
                "a:\u0000"));
        for (int length : new int[] {21835, 21836, 21837, 21845, 21846, 32767}) {
            values.add("a".repeat(length));
            values.add(":" + "a".repeat(length - 1));
            values.add("a:" + "a".repeat(length - 2));
            values.add("a".repeat(length - 2) + ":a");
        }
        ByteBuf buffer = Unpooled.buffer();
        try {
            for (String value : values) {
                Wire.writeString(buffer.clear(), value, Wire.MAX_STRING_LENGTH);
                assertSameIdentifier(buffer, value);
            }
            byte[][] raw = {{(byte) 0xc3, 0x28}, {'a', ':', (byte) 0xff}, {(byte) 0xe2, (byte) 0x82}, {'a', 'b'}};
            for (byte[] bytes : raw) {
                buffer.clear();
                Wire.writeVarInt(buffer, bytes.length);
                buffer.writeBytes(bytes);
                assertSameIdentifier(buffer, ByteBufUtil.hexDump(bytes));
            }
            buffer.clear();
            Wire.writeVarInt(buffer, 65535 * 3);
            assertSameIdentifier(buffer, "oversized length prefix");
        } finally {
            buffer.release();
        }
    }

    private static void assertSameIdentifier(ByteBuf buffer, String label) {
        int start = buffer.readerIndex();
        Object expected = identifierOutcome(() -> normalizingReadIdentifier(buffer));
        int expectedEnd = buffer.readerIndex();
        buffer.readerIndex(start);
        Object actual = identifierOutcome(() -> Wire.readIdentifier(buffer));
        assertEquals(expected, actual, label);
        assertEquals(expectedEnd, buffer.readerIndex(), label);
    }

    private static Object identifierOutcome(Supplier<String> read) {
        try {
            return read.get();
        } catch (RuntimeException e) {
            return List.of(e.getClass(), String.valueOf(e.getMessage()));
        }
    }

    private static String normalizingReadIdentifier(ByteBuf buffer) {
        String value = Wire.readString(buffer, 32767);
        int separator = value.indexOf(':');
        String namespace = separator > 0 ? value.substring(0, separator) : "minecraft";
        String path = separator >= 0 ? value.substring(separator + 1) : value;
        int length = namespace.length() + 1 + path.length();
        if (length > 32767 || ByteBufUtil.utf8MaxBytes(length) > 65535) {
            throw new MalformedPacketException("Identifier exceeds Paper's length bound");
        }
        for (int i = 0; i < namespace.length(); i++) {
            if (!normalizingIdentifierCharacter(namespace.charAt(i))) {
                throw new MalformedPacketException("Invalid identifier namespace");
            }
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c != '/' && !normalizingIdentifierCharacter(c)) {
                throw new MalformedPacketException("Invalid identifier path");
            }
        }
        return namespace + ':' + path;
    }

    private static boolean normalizingIdentifierCharacter(char c) {
        return c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_' || c == '-' || c == '.';
    }
}
