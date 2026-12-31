package ac.cult.cultac.network.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.FrameLease;
import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Entries decoded from a lent frame borrow its bytes until the lease ends, and copy them only when detached. */
class BorrowedEntityMetadataTest {

    private final ModelEntityMetadataValues values = new ModelEntityMetadataValues(
            ProtocolCodecs.decoder(),
            ProtocolVersion.V26_3,
            new WireRegistryState(ProtocolVersion.V26_3, () -> null),
            name -> null);

    @Test
    void anEndedBorrowNeverReadsTheFrameItsLeaseLendsNext() {
        var lender = new FrameLease.Lender();
        var stale = new ArrayList<EntityMetadata>();
        for (int round = 0; round < 64; round++) {
            int entries = round % 2 == 0 ? 2 : 16;
            byte[] original = packet(entries);
            ByteBuf frame = direct(original);
            ByteBuf nested = direct(packet(2));
            try {
                FrameLease lease = lender.open(frame);
                EntityMetadata metadata = values.read(frame.readerIndex(0), lender.lease(frame));
                FrameLease inner = lender.open(nested);
                EntityMetadata innerMetadata = values.read(nested.readerIndex(0), lender.lease(nested));
                lender.close(inner);
                lender.close(lease);
                for (EntityMetadata old : stale) assertEnded(old);
                ByteBuf output = Unpooled.buffer();
                try {
                    encodeBorrowed(output, metadata);
                    assertArrayEquals(original, ByteBufUtil.getBytes(output));
                    output.clear();
                    encodeBorrowed(output, innerMetadata);
                    assertArrayEquals(packet(2), ByteBufUtil.getBytes(output));
                } finally {
                    output.release();
                }
                lender.end(inner);
                lender.end(lease);
                assertEnded(metadata);
                assertEnded(innerMetadata);
                stale.add(metadata);
                stale.add(innerMetadata);
            } finally {
                frame.release();
                nested.release();
            }
        }
    }

    private static void assertEnded(EntityMetadata metadata) {
        String message = "Borrowed frame bytes read after their frame was released";
        for (var entry : metadata.packedItems()) {
            assertEquals(
                    message,
                    assertThrows(IllegalStateException.class, entry::bytes).getMessage());
            assertEquals(
                    message,
                    assertThrows(IllegalStateException.class, entry::detach).getMessage());
            assertEquals(
                    message,
                    assertThrows(IllegalStateException.class, entry::hashCode).getMessage());
            assertTrue(entry.toString().endsWith("bytes=<released frame>]"), entry.toString());
            ByteBuf output = Unpooled.buffer();
            try {
                assertThrows(IllegalStateException.class, () -> entry.writeTo(output));
                assertEquals(0, output.writerIndex());
            } finally {
                output.release();
            }
        }
    }

    @Test
    void detachedEntriesReEncodeIdenticallyAfterTheFrameIsReleased() {
        byte[] original = packet(16);
        ByteBuf frame = direct(original);
        var lender = new FrameLease.Lender();
        FrameLease lease = lender.open(frame);
        EntityMetadata metadata = values.read(frame, lender.lease(frame));
        lender.close(lease);
        var detached = new ArrayList<EntityMetadata.Entry>();
        for (var entry : metadata.packedItems()) detached.add(entry.detach());
        var kept = new EntityMetadata(metadata.id(), detached);
        assertEquals(metadata.packedItems(), detached);
        lender.end(lease);
        frame.setBytes(0, new byte[frame.capacity()]);
        frame.release();

        assertSame(detached.get(0), detached.get(0).detach());
        ByteBuf output = Unpooled.buffer();
        try {
            encodeBorrowed(output, kept);
            assertArrayEquals(original, ByteBufUtil.getBytes(output));
            output.clear();
            Wire.writeVarInt(output, kept.id());
            for (var entry : kept.packedItems()) output.writeBytes(entry.bytes());
            output.writeByte(255);
            assertArrayEquals(original, ByteBufUtil.getBytes(output));
        } finally {
            output.release();
        }
    }

    private static void encodeBorrowed(ByteBuf output, EntityMetadata metadata) {
        Wire.writeVarInt(output, metadata.id());
        for (var entry : metadata.packedItems()) entry.writeTo(output);
        output.writeByte(255);
    }

    private static ByteBuf direct(byte[] bytes) {
        return PooledByteBufAllocator.DEFAULT.directBuffer(bytes.length).writeBytes(bytes);
    }

    /** Flags and health, then pose and integers up to {@code entries}: serializers 0, 3, 20 and 1 on 26.3. */
    private static byte[] packet(int entries) {
        ByteBuf input = Unpooled.buffer();
        Wire.writeVarInt(input, 42);
        input.writeByte(0);
        Wire.writeVarInt(input, 0);
        input.writeByte(2);
        input.writeByte(9);
        Wire.writeVarInt(input, 3);
        input.writeFloat(1.5F);
        if (entries > 2) {
            input.writeByte(6);
            Wire.writeVarInt(input, 20);
            Wire.writeVarInt(input, EntityPose.CROUCHING.ordinal());
        }
        for (int index = 10; index < 10 + entries - 3; index++) {
            input.writeByte(index);
            Wire.writeVarInt(input, 1);
            Wire.writeVarInt(input, 300 + index);
        }
        input.writeByte(255);
        byte[] bytes = ByteBufUtil.getBytes(input);
        input.release();
        return bytes;
    }

    /** EntityDataSerializers#OPTIONAL_LIVING_ENTITY_REFERENCE, the owner of a tamed animal, has serializer ID 13. */
    @Test
    void theOwnerOfATamedAnimalIsRead() {
        var owner = new UUID(5L, 7L);
        ByteBuf frame = Unpooled.buffer();
        try {
            Wire.writeVarInt(frame, 42);
            frame.writeByte(18).writeByte(13).writeBoolean(true).writeLong(5L).writeLong(7L);
            frame.writeByte(19).writeByte(13).writeBoolean(false);
            frame.writeByte(255);
            var lender = new FrameLease.Lender();
            FrameLease lease = lender.open(frame);
            var entries = values.read(frame, lender.lease(frame)).packedItems();
            assertEquals(Optional.of(owner), entries.get(0).value());
            assertEquals(Optional.empty(), entries.get(1).value());
            lender.close(lease);
            lender.end(lease);
        } finally {
            frame.release();
        }
    }
}
