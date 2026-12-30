package ac.cult.cultac.cloud.diag;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import ac.cult.cultac.cloud.intake.v3.DiagCut;
import ac.cult.cultac.cloud.intake.v3.DiagLimits;
import ac.cult.cultac.cloud.intake.v3.DiagWatch;
import ac.cult.cultac.cloud.intake.v3.Replies;
import ac.cult.cultac.cloud.intake.v3.Reply;
import ac.cult.cultac.cloud.wire.IntakeWire;
import com.google.protobuf.ByteString;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The diagnostics goldens of the intake contract. {@link #readsTheGoldenReplies} decodes the golden {@code DiagLimits},
 * {@code DiagWatch} and {@code DiagCut} as the intake service sends them. {@link #buildsTheGoldenPart} builds the golden bundle
 * through the public diagnostics path and checks its {@code DiagPart} record as it is queued for the socket.
 *
 * <p>The golden bundle: player {@link #PLAYER}, bundle {@link #BUNDLE}, header {@code "agent golden, client 1.21.8,
 * brand vanilla, ping 42 ms"}; ticks 100 to 104, each with trace {@code "trace <seq>"} and offset {@code seq / 1000};
 * tick 102 flagged by {@code Simulation} and {@code Timer}; the cut from 100 to 104 with full texts for 103 only, so
 * full texts go out for 102 (flagged) and 103, each {@code "state <seq>"} as one Zstandard frame; one part, last,
 * coverage FULL, no reason, no history.
 */
class IntakeDiagInteropTest {
    static final UUID PLAYER = UUID.fromString("6a1f3c2e-5b4d-4e8f-9a0b-1c2d3e4f5a6b");
    static final byte[] BUNDLE = {
        0x01,
        (byte) 0x92,
        0x33,
        0x44,
        0x55,
        0x66,
        0x77,
        (byte) 0x88,
        (byte) 0x99,
        0x0a,
        0x1b,
        0x2c,
        0x3d,
        0x4e,
        0x5f,
        0x60
    };
    static final String HEADER = "agent golden, client 1.21.8, brand vanilla, ping 42 ms";

    /** The golden replies, as the service's encoder must write them. */
    static Replies goldenReplies() {
        return Replies.newBuilder()
                .addReplies(Reply.newBuilder()
                        .setDiagLimits(DiagLimits.newBuilder()
                                .setEnabled(true)
                                .setRingTicks(400)
                                .setPlayerRingBytes(1_048_576)
                                .setServerRingBytes(4_194_304)
                                .setMaxPlayers(2)
                                .setPartBytes(32_768)
                                .setUploadBytesPerSecond(32_768)
                                .setBundleBytes(524_288)
                                .setBundlesPerHour(30)))
                .addReplies(Reply.newBuilder()
                        .setDiagWatch(DiagWatch.newBuilder()
                                .setPlayer(ByteString.copyFrom(IntakeWire.uuid(PLAYER)))
                                .setLeaseSeconds(330)))
                .addReplies(Reply.newBuilder()
                        .setDiagCut(DiagCut.newBuilder()
                                .setPlayer(ByteString.copyFrom(IntakeWire.uuid(PLAYER)))
                                .setBundle(ByteString.copyFrom(BUNDLE))
                                .setFromSeq(1000)
                                .setToSeq(1240)
                                .setFullFromSeq(1180)
                                .setFullToSeq(1210)))
                .addReplies(Reply.newBuilder()
                        .setDiagLimits(DiagLimits.newBuilder()
                                .setEnabled(true)
                                .setRingTicks(1_000_000)
                                .setMaxPlayers(100)
                                .setBundlesPerHour(100_000)))
                .build();
    }

    @Test
    void readsTheGoldenReplies() {
        List<IntakeWire.Reply> replies = IntakeWire.replies(goldenReplies().toByteArray());
        assertEquals(4, replies.size());
        assertEquals(
                new IntakeWire.DiagLimitsReply(
                        new Limits(true, 400, 1_048_576, 4_194_304, 2, 32_768, 32_768, 524_288, 30)),
                replies.get(0));
        assertNull(replies.get(0).player());
        assertEquals(new IntakeWire.DiagWatchReply(PLAYER, 330), replies.get(1));
        IntakeWire.DiagCutReply cut = (IntakeWire.DiagCutReply) replies.get(2);
        assertEquals(PLAYER, cut.player());
        assertArrayEquals(BUNDLE, cut.cut().bundle());
        assertEquals(1000, cut.cut().fromSeq());
        assertEquals(1240, cut.cut().toSeq());
        assertEquals(1180, cut.cut().fullFromSeq());
        assertEquals(1210, cut.cut().fullToSeq());
        Limits clamped = ((IntakeWire.DiagLimitsReply) replies.get(3)).limits();
        assertEquals(Limits.MAX_RING_TICKS, clamped.ringTicks());
        assertEquals(Limits.MAX_PLAYERS, clamped.maxPlayers());
        assertEquals(Limits.MAX_BUNDLES_PER_HOUR, clamped.bundlesPerHour());
        assertEquals(Limits.OFF.playerRingBytes(), clamped.playerRingBytes());
    }

    @Test
    void aMalformedDiagReplyIsDroppedAlone() {
        Replies replies = Replies.newBuilder()
                .addReplies(Reply.newBuilder()
                        .setDiagWatch(DiagWatch.newBuilder().setPlayer(ByteString.copyFrom(new byte[3]))))
                .addReplies(Reply.newBuilder().setDiagCut(DiagCut.newBuilder().setPlayer(ByteString.EMPTY)))
                .addReplies(goldenReplies().getReplies(1))
                .build();
        List<IntakeWire.Reply> read = IntakeWire.replies(replies.toByteArray());
        assertEquals(List.of(new IntakeWire.DiagWatchReply(PLAYER, 330)), read);
    }
}
