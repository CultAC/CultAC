package ac.cult.cultac.cloud.capture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.cloud.intake.v3.Frame;
import ac.cult.cultac.cloud.intake.v3.PingKind;
import ac.cult.cultac.cloud.intake.v3.Record;
import ac.cult.cultac.cloud.transport.CloudConnection;
import ac.cult.cultac.cloud.wire.IntakeWire;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Intake protocol 5's compact records, as cultac writes them. */
class CaptureStreamCompactTest {
    private static final UUID PLAYER = new UUID(0x0102030405060708L, 0x090A0B0C0D0E0F10L);
    private static final CaptureStream.Session SESSION = new CaptureStream.Session(7, 0, "minecraft:overworld", false);
    private static final int TICK_END = 1;
    private static final int PONG = 2;
    private static final int PING = 3;
    private static final CloudConnection.Terms PROTOCOL_5 = CloudConnection.Terms.sections(0, 0);

    /** Each frame's records, in the order sent. */
    private static List<List<Record>> frames(TestSink sink) {
        return sink.frames().stream().map(Frame::getRecordsList).toList();
    }

    private static CaptureStream joined(TestSink sink) {
        CaptureStream stream = new CaptureStream(PLAYER);
        stream.start(0);
        stream.pingPacket(PING);
        stream.pongPacket(PONG);
        stream.join(sink, IntakeWire.join(PLAYER, 773, "vanilla", -64, 384, null, null, 0), 0, SESSION);
        stream.capture(new int[] {TICK_END, PONG}, new int[] {PING}, new int[0]);
        return stream;
    }

    private static byte[] probe(int packet, int id) {
        return ByteBuffer.allocate(5).put((byte) packet).putInt(id).array();
    }

    private static void ping(CaptureStream stream, int id, long nanos) {
        stream.tap(IntakeWire.CLIENTBOUND, PING, probe(PING, id), nanos, -64, 384, SESSION, IntakeWire.PING_FOREIGN);
    }

    private static void pong(CaptureStream stream, int id, long nanos) {
        stream.tap(IntakeWire.SERVERBOUND, PONG, probe(PONG, id), nanos, 0, 0, null);
    }

    /** Ends the open frame at {@code nanos} and hands cultac's verdict on it over, so it goes out. */
    private static void tick(CaptureStream stream, long index, long nanos) {
        stream.tap(IntakeWire.SERVERBOUND, TICK_END, new byte[] {TICK_END}, nanos, 0, 0, null);
        stream.cut(nanos);
        stream.verdict(index, index, 0, List.of(), null, List.of(), null);
    }

    @Test
    void pongsBecomeMarkersOnlyForTheOldestPendingPing() {
        TestSink sink = new TestSink(PROTOCOL_5);
        CaptureStream stream = joined(sink);
        byte[] longPing =
                ByteBuffer.allocate(6).put((byte) PING).putInt(9).put((byte) 0).array();

        ping(stream, 11, 1_000_000);
        ping(stream, 12, 1_100_000);
        ping(stream, 13, 1_200_000);
        stream.tap(IntakeWire.CLIENTBOUND, PING, longPing, 1_300_000, -64, 384, SESSION, IntakeWire.PING_FOREIGN);
        tick(stream, 1, 2_000_000);
        pong(stream, 11, 3_000_000);
        pong(stream, 13, 3_100_000);
        pong(stream, 0x777, 3_200_000);
        pong(stream, 12, 3_300_000);
        tick(stream, 2, 4_000_000);

        List<Record> first = frames(sink).get(0);
        assertEquals(Record.BodyCase.PING, first.get(0).getBodyCase());
        assertEquals(PingKind.PING_KIND_FOREIGN, first.get(0).getPing());
        assertEquals(Record.BodyCase.PING, first.get(2).getBodyCase());
        assertEquals(
                Record.BodyCase.CLIENTBOUND, first.get(3).getBodyCase(), "a ping with more than its id goes whole");
        assertArrayEquals(longPing, first.get(3).getClientbound().toByteArray());
        assertEquals(PingKind.PING_KIND_FOREIGN, first.get(3).getPingKind());
        List<Record> second = frames(sink).get(1);
        assertEquals(Record.BodyCase.PONG, second.get(0).getBodyCase());
        assertEquals(Record.BodyCase.SERVERBOUND, second.get(1).getBodyCase(), "an out-of-order pong goes whole");
        assertEquals(1, second.get(1).getSkippedPings());
        assertArrayEquals(probe(PONG, 13), second.get(1).getServerbound().toByteArray());
        assertEquals(Record.BodyCase.SERVERBOUND, second.get(2).getBodyCase(), "an unsolicited pong goes whole");
        assertEquals(0, second.get(2).getSkippedPings());
        assertEquals(Record.BodyCase.SERVERBOUND, second.get(3).getBodyCase(), "a pong to a skipped ping goes whole");
        assertEquals(0, second.get(3).getSkippedPings());
    }

    @Test
    void anUnknownPongGoesWhole() {
        TestSink sink = new TestSink(PROTOCOL_5);
        CaptureStream stream = joined(sink);
        pong(stream, -5, 500_000);
        for (int i = 1; i <= IntakeWire.MAX_PENDING_PINGS + 1; i++) ping(stream, -i, 1_000_000 + i);
        tick(stream, 1, 2_000_000);
        pong(stream, -1, 3_000_000);
        pong(stream, -2, 3_100_000);
        tick(stream, 2, 4_000_000);

        Record beforeCapture = frames(sink).get(0).get(0);
        assertEquals(Record.BodyCase.SERVERBOUND, beforeCapture.getBodyCase());
        assertEquals(0, beforeCapture.getSkippedPings());
        List<Record> pongs = frames(sink).get(1);
        assertEquals(Record.BodyCase.SERVERBOUND, pongs.get(0).getBodyCase(), "the evicted ping's pong goes whole");
        assertEquals(0, pongs.get(0).getSkippedPings());
        assertEquals(Record.BodyCase.PONG, pongs.get(1).getBodyCase());
    }
}
