package ac.cult.cultac.protocol;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.testing.CodecFixture;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProtocolRuntimeTest {
    @Test
    void readPreservesIndexOwnershipAndRejectsTruncationAndTrailingData() {
        ProtocolData data = ProtocolData.load(ProtocolVersion.V26_2);
        CodecFixture connection = new CodecFixture(ProtocolRuntime.create(data));
        connection.phase(ConnectionPhase.PLAY);
        ServerboundMovePlayer source = new ServerboundMovePlayer(-0.0, 12, -3, 90, -20, true, true, true, true);
        ByteBuf bytes = Unpooled.buffer();
        try {
            bytes.writeInt(12345);
            connection.write(ServerboundPackets.MOVE_PLAYER, source, bytes);
            bytes.skipBytes(4);
            int id = Wire.readVarInt(bytes);
            int index = bytes.readerIndex();
            ServerboundMovePlayer decoded = connection.read(ServerboundPackets.MOVE_PLAYER, id, bytes);
            assertEquals(source, decoded);
            assertEquals(index, bytes.readerIndex());
            assertEquals(1, bytes.refCnt());
            int end = bytes.writerIndex();
            for (int size = 0; size < end - index; size++) {
                bytes.writerIndex(index + size);
                assertThrows(
                        MalformedPacketException.class,
                        () -> connection.read(ServerboundPackets.MOVE_PLAYER, id, bytes));
                assertEquals(index, bytes.readerIndex());
            }
            bytes.writerIndex(end).writeByte(0);
            assertThrows(
                    MalformedPacketException.class, () -> connection.read(ServerboundPackets.MOVE_PLAYER, id, bytes));
            assertEquals(index, bytes.readerIndex());
        } finally {
            bytes.release();
        }
    }

    /** A rewritten acceptance keeps the wire format: the ID alone before 26.3, the position and rotation from 26.3. */
    @Test
    void acceptTeleportationWritesTheFormatItReads() {
        var position = new Vec3d(-0.0, 63.5875, 0.6286785847839);
        for (ProtocolVersion version :
                List.of(ProtocolVersion.V1_21_3, ProtocolVersion.V26_2, ProtocolVersion.V26_3, ProtocolVersion.V26_4)) {
            CodecFixture connection = new CodecFixture(ProtocolRuntime.create(ProtocolData.load(version)));
            connection.phase(ConnectionPhase.PLAY);
            boolean carriesPosition = version.atLeast(ProtocolVersion.V26_3);
            var source = new ServerboundAcceptTeleportation(
                    61, carriesPosition ? position : null, carriesPosition ? -171.08188F : 0, carriesPosition ? 4 : 0);
            ByteBuf bytes = Unpooled.buffer();
            try {
                connection.write(ServerboundPackets.ACCEPT_TELEPORTATION, source, bytes);
                int id = Wire.readVarInt(bytes);
                // The read rejects a payload it does not consume entirely.
                assertEquals(
                        source, connection.read(ServerboundPackets.ACCEPT_TELEPORTATION, id, bytes), version.name());
            } finally {
                bytes.release();
            }
        }
    }

    @Test
    void commandLimitsBelongToTheirRuntimeAcrossMultipleConnections() {
        var data = ProtocolData.load(ProtocolVersion.V26_3);
        var shorter = ProtocolRuntime.create(data, 7);
        var longer = ProtocolRuntime.create(data, 8);
        int id = data.packets(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND).id("minecraft:chat_command");
        var bytes = Unpooled.buffer();
        try {
            Wire.writeString(bytes, "12345678", 8);
            for (int i = 0; i < 3; i++) {
                var first = new CodecFixture(shorter);
                var second = new CodecFixture(longer);
                first.phase(ConnectionPhase.PLAY);
                second.phase(ConnectionPhase.PLAY);
                assertThrows(
                        MalformedPacketException.class, () -> first.read(ServerboundPackets.CHAT_COMMAND, id, bytes));
                assertEquals(
                        "12345678",
                        second.read(ServerboundPackets.CHAT_COMMAND, id, bytes).command());
                assertEquals(0, bytes.readerIndex());
                assertEquals(1, bytes.refCnt());
            }
        } finally {
            bytes.release();
        }
    }
}
