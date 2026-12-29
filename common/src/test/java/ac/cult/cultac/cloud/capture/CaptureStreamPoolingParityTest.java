package ac.cult.cultac.cloud.capture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.intake.v3.Frame;
import ac.cult.cultac.cloud.intake.v3.Record;
import ac.cult.cultac.cloud.intake.v3.Verdict;
import ac.cult.cultac.cloud.transport.CloudConnection;
import ac.cult.cultac.cloud.wire.IntakeWire;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Verifies byte-for-byte wire parity and zero state leakage across pooled {@code Tick}, {@code TerrainList},
 * {@code CaptureRecords}, 2-slot {@code CapturePacketCopies}, and direct-buffer {@link ChunkHeaders}.
 */
class CaptureStreamPoolingParityTest {
    private static final UUID PLAYER = new UUID(0x1122334455667788L, 0x99AABBCCDDEEFF00L);
    private static final CaptureStream.Session SESSION = new CaptureStream.Session(42, 0, "minecraft:overworld", false);
    private static final int TICK_END = 1;
    private static final int MOVE = 2;
    private static final int ENTITY_MOVE = 3;
    private static final int LEVEL_CHUNK = 44;

    @Test
    void chunkHeadersDirectBufferMatchesHeapByteForByteIncludingMultiScratchSections() {
        // Build a protocol 774 chunk containing an 8-bit local section (>4096 bytes: 1 + palette + 512*8 = 4096+ bytes)
        // so ChunkHeaders.crc iterates past its 4096-byte scratch buffer on direct ByteBufs.
        ByteBuf sections = Unpooled.buffer();
        ByteBuf out = Unpooled.buffer();
        byte[] packet;
        try {
            sections.writeShort(4096);
            sections.writeByte(8);
            int paletteEntries = 200;
            Wire.writeVarInt(sections, paletteEntries);
            for (int i = 0; i < paletteEntries; i++) Wire.writeVarInt(sections, i);
            for (int i = 0; i < 512; i++) sections.writeLong(0x0102030405060708L ^ (i * 0x9E3779B97F4A7C15L));
            sections.writeByte(0);
            Wire.writeVarInt(sections, 0);
            assertTrue(sections.readableBytes() > 4096, "section must exceed 4 KiB CRC scratch");

            Wire.writeVarInt(out, LEVEL_CHUNK);
            out.writeInt(3);
            out.writeInt(-4);
            Wire.writeVarInt(out, 1);
            Wire.writeVarInt(out, 1);
            Wire.writeVarInt(out, 1);
            out.writeLong(0L);
            Wire.writeVarInt(out, sections.readableBytes());
            out.writeBytes(sections);
            Wire.writeVarInt(out, 0);
            out.writeZero(6);
            packet = ByteBufUtil.getBytes(out);
        } finally {
            sections.release();
            out.release();
        }

        ChunkHeaders heapHeaders = new ChunkHeaders(774, () -> 64);
        ChunkHeaders directHeaders = new ChunkHeaders(774, () -> 64);

        byte[] heapOut = heapHeaders.read(Unpooled.wrappedBuffer(packet), false);
        assertNotNull(heapOut);

        ByteBuf direct = PooledByteBufAllocator.DEFAULT.directBuffer(packet.length + 11);
        try {
            direct.writeZero(11).writeBytes(packet).readerIndex(11);
            byte[] directOut = directHeaders.read(direct, false);
            assertArrayEquals(heapOut, directOut, "direct ByteBuf CRC must match heap byte for byte");
            assertEquals(11, direct.readerIndex(), "readerIndex must be unchanged");
        } finally {
            direct.release();
        }
    }

    @Test
    void recycledTicksAndTerrainListsLeakNoStateAcrossOverlappingAndDroppedFrames() throws Exception {
        SyntheticTerrain terrain = new SyntheticTerrain();
        terrain.at(0, 64, 0);
        terrain.load(0, 0);
        terrain.load(1, 0);
        terrain.load(0, 1);
        TestSink sink = new TestSink(CloudConnection.Terms.sections(4, 4));
        CaptureStream stream = new CaptureStream(PLAYER);
        stream.start(0);
        stream.terrain(terrain);
        stream.join(sink, IntakeWire.join(PLAYER, 777, "vanilla", -64, 384, null, null, 777), 0, SESSION);
        stream.capture(new int[] {TICK_END, MOVE}, new int[] {ENTITY_MOVE}, new int[0]);

        ByteBuf wire = PooledByteBufAllocator.DEFAULT.directBuffer(256);
        try {
            long nanos = 1_000_000L;
            // Tick 1: carries flags, setbacks, target, geometry, terrain, and direct-buffer copies.
            for (int i = 0; i < 40; i++) {
                tapDirect(stream, wire, IntakeWire.SERVERBOUND, MOVE, 32 + (i % 64), nanos += 10_000L);
            }
            stream.columnLoaded(0, 0, nanos += 10_000L);
            stream.columnLoaded(1, 0, nanos += 10_000L);
            stream.blockChanged(4, 64, 4, 1, nanos += 10_000L);
            stream.tap(IntakeWire.SERVERBOUND, TICK_END, new byte[] {TICK_END}, nanos += 10_000L, 0, 0, null);
            stream.cut(nanos);

            // Tick 2 overlaps tick 1 before tick 1's verdict arrives (uses 2nd copy pool slot).
            for (int i = 0; i < 20; i++) {
                tapDirect(stream, wire, IntakeWire.CLIENTBOUND, ENTITY_MOVE, 24 + i, nanos += 10_000L);
            }
            stream.columnLoaded(0, 1, nanos += 10_000L);
            stream.tap(IntakeWire.SERVERBOUND, TICK_END, new byte[] {TICK_END}, nanos += 10_000L, 0, 0, null);
            stream.cut(nanos);

            // Deliver verdict 1 with rich fields, then verdict 2 with empty fields.
            stream.verdict(
                    1,
                    1,
                    1L << IntakeWire.TELEPORTED,
                    List.of(new IntakeWire.Flag("Simulation", 100, "verbose-1")),
                    List.of(new IntakeWire.Setback(IntakeWire.SETBACK_RESEND, "Simulation", "sb-1")),
                    new IntakeWire.Target(99, 2.75),
                    List.of(new IntakeWire.Geometry(99, "Reach", new double[] {0, 0, 0, 1, 2, 1}, new double[] {
                        0, 1.62, 0
                    }, 2.5)),
                    null);
            stream.verdict(2, 2, 0, List.of(), List.of(), null, List.of(), null);

            // Tick 3 overflows (dropped frame), then tick 4 reuses recycled Tick/TerrainList/CaptureRecords/Copies.
            stream.tap(
                    IntakeWire.CLIENTBOUND,
                    ENTITY_MOVE,
                    new byte[(int) CaptureStream.MAX_OPEN_FRAME_BYTES],
                    nanos += 10_000L,
                    -64,
                    384,
                    SESSION);
            stream.cut(nanos += 10_000L);
            stream.verdict(3, 3, 0, List.of(), List.of(), null, List.of(), null);

            // Tick 4..10 reuse pooled ticks/copies/records repeatedly with clean verdicts.
            for (int t = 4; t <= 10; t++) {
                tapDirect(stream, wire, IntakeWire.SERVERBOUND, MOVE, 40, nanos += 50_000_000L);
                stream.blockChanged(t, 64, 0, 1, nanos += 10_000L);
                stream.tap(IntakeWire.SERVERBOUND, TICK_END, new byte[] {TICK_END}, nanos += 10_000L, 0, 0, null);
                stream.cut(nanos);
                stream.verdict(t, t, 0, List.of(), List.of(), null, List.of(), null);
            }

            List<Frame> frames = sink.frames();
            // 9 sent frames: ticks 1, 2, 4..10 (tick 3 was dropped and shows up as a GAP in tick 4).
            assertEquals(9, frames.size());
            int sectionRecords = 0;
            int blockRecords = 0;
            for (Frame frame : frames) {
                for (Record record : frame.getRecordsList()) {
                    if (record.getBodyCase() == Record.BodyCase.SECTION) sectionRecords++;
                    else if (record.getBodyCase() == Record.BodyCase.BLOCK) blockRecords++;
                }
            }
            assertTrue(sectionRecords > 0, "expected SECTION records to exercise TerrainList pooling");
            assertTrue(blockRecords > 0, "expected BLOCK records to exercise TerrainList pooling");
            Verdict v1 = verdictOf(frames.get(0));
            assertEquals(1, v1.getFlagsCount());
            assertEquals(1, v1.getSetbacksCount());
            assertTrue(v1.hasTarget());
            assertEquals(1, v1.getGeometryCount());
            assertEquals(1L << IntakeWire.TELEPORTED, v1.getConditions());

            // Frame 4 (index 2, after dropped tick 3) must carry a GAP for lost tick 3 and ZERO leaked verdict fields.
            Frame frame4 = frames.get(2);
            assertEquals(Record.BodyCase.GAP, frame4.getRecords(0).getBodyCase());
            assertEquals(1, frame4.getRecords(0).getGap().getLostFrames());

            for (int i = 1; i < frames.size(); i++) {
                Verdict v = verdictOf(frames.get(i));
                assertEquals(0, v.getFlagsCount(), "frame " + i + " leaked flags");
                assertEquals(0, v.getSetbacksCount(), "frame " + i + " leaked setbacks");
                assertFalse(v.hasTarget(), "frame " + i + " leaked target");
                assertEquals(0, v.getGeometryCount(), "frame " + i + " leaked geometries");
                assertEquals(0, v.getConditions(), "frame " + i + " leaked conditions");
                assertFalse(v.getMissing(), "frame " + i + " leaked missing");
            }
            stream.reset();
            assertEquals(0, stream.pooledBytes());
        } finally {
            wire.release();
        }
    }

    private static void tapDirect(CaptureStream stream, ByteBuf wire, int kind, int id, int len, long nanos) {
        wire.clear().writeByte(id);
        for (int i = 1; i < len; i++) wire.writeByte((i * 31 + id) & 0xFF);
        stream.tap(kind, id, wire, nanos, -64, 384, SESSION, 0);
    }

    private static Verdict verdictOf(Frame frame) {
        Record last = frame.getRecords(frame.getRecordsCount() - 1);
        assertEquals(Record.BodyCase.VERDICT, last.getBodyCase());
        return last.getVerdict();
    }
}
