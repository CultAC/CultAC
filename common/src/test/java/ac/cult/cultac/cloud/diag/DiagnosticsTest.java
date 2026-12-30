package ac.cult.cultac.cloud.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.SuperDebug;
import ac.cult.cultac.cloud.intake.v3.DiagCoverage;
import ac.cult.cultac.cloud.intake.v3.DiagPart;
import ac.cult.cultac.cloud.intake.v3.DiagTick;
import ac.cult.cultac.cloud.intake.v3.Intake;
import ac.cult.cultac.utils.debug.DebugText;
import com.github.luben.zstd.ZstdInputStream;
import com.google.protobuf.ByteString;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class DiagnosticsTest {
    private static final UUID PLAYER = new UUID(1, 2);
    private static final UUID OTHER = new UUID(3, 4);
    private static final byte[] BUNDLE = new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
    private static final Limits ON = Limits.of(true, 400, 0, 0, 0, 0, Limits.MAX_UPLOAD_BYTES_PER_SECOND, 0, 0);

    private final AtomicLong clock = new AtomicLong(1_000_000_000L);
    private final AtomicInteger diagReads = new AtomicInteger();
    private final DiagUpload upload = new DiagUpload();
    private final List<Diagnostics> opened = new ArrayList<>();

    @AfterEach
    void close() {
        for (Diagnostics diagnostics : opened) diagnostics.close();
        Diagnostics.resetTrip();
    }

    private Diagnostics diagnostics(Limits limits) {
        Diagnostics diagnostics = new Diagnostics(upload, "test", this::now);
        opened.add(diagnostics);
        diagnostics.connected(1, limits);
        return diagnostics;
    }

    private long now() {
        if (Thread.currentThread().getName().startsWith("cult-cloud-diag-")) diagReads.incrementAndGet();
        return clock.get();
    }

    /**
     * Waits until the diag thread has finished the pass it was in and the next whole one: a pass reads the clock at most
     * three times (twice while a cut arrives, once to sweep), so the seventh read starts a later pass.
     */
    private void awaitPasses() {
        int target = diagReads.get() + 7;
        await(() -> diagReads.get() >= target);
    }

    private static DiagWatch watch(Diagnostics diagnostics, UUID player, int lease, AtomicInteger detached) {
        return diagnostics.watch(player, 1, lease, () -> 0, () -> "history", ended -> detached.incrementAndGet());
    }

    @Test
    void aWatchTheDiagThreadCannotTakeIsRefused() throws Exception {
        AtomicInteger detached = new AtomicInteger();
        Diagnostics diagnostics = diagnostics(Limits.of(true, 0, 0, Limits.MAX_SERVER_RING_BYTES, 1, 0, 0, 0, 0));
        Field field = Diagnostics.class.getDeclaredField("commandCount");
        field.setAccessible(true);
        AtomicInteger commands = (AtomicInteger) field.get(diagnostics);
        commands.set(Diagnostics.MAX_COMMANDS);

        assertNull(watch(diagnostics, PLAYER, 60, detached));
        diagnostics.cut(PLAYER, cut(0, 1, 0, 1), "header");
        assertEquals("busy", parts().get(0).getReason());

        commands.set(0);
        assertNotNull(watch(diagnostics, OTHER, 60, detached), "the refused watch holds no room");
    }

    @Test
    void aWatchOnAWatchedPlayerRenewsItsLease() {
        AtomicInteger detached = new AtomicInteger();
        Diagnostics diagnostics = diagnostics(ON);
        DiagWatch first = watch(diagnostics, PLAYER, 1, detached);
        assertSame(first, watch(diagnostics, PLAYER, 120, detached));
        clock.addAndGet(TimeUnit.SECONDS.toNanos(5));
        awaitPasses();
        assertFalse(first.ended());
        assertNull(watch(diagnostics, PLAYER, 0, detached));
        assertTrue(first.ended());
        assertEquals(1, detached.get());
    }

    @Test
    void disablingEndsEveryWatch() {
        AtomicInteger detached = new AtomicInteger();
        Diagnostics diagnostics = diagnostics(ON);
        DiagWatch watch = watch(diagnostics, PLAYER, 60, detached);
        diagnostics.limits(1, Limits.OFF);
        assertTrue(watch.ended());
        assertNull(watch(diagnostics, PLAYER, 60, detached));
        await(() -> !diagnostics.threadRunning());
    }

    @Test
    void aCutFromBeforeTheWatchIsPartialLateStartWithTheHistory() {
        AtomicInteger detached = new AtomicInteger();
        Diagnostics diagnostics = diagnostics(ON);
        DiagWatch watch = watch(diagnostics, PLAYER, 60, detached);
        for (int seq = 100; seq <= 110; seq++) watch.capture(seq, 0, "t", "s", null, System.nanoTime());
        diagnostics.cut(PLAYER, cut(90, 105, 95, 100), "header");
        List<DiagPart> parts = awaitParts();
        DiagPart last = parts.get(parts.size() - 1);
        assertEquals(DiagCoverage.DIAG_COVERAGE_PARTIAL, last.getCoverage());
        assertEquals("late-start", last.getReason());
        assertEquals("history", parts.get(0).getHistory());
    }

    @Test
    void aWatchStartsWithTheTracesOfTheTicksBeforeIt() {
        AtomicInteger detached = new AtomicInteger();
        Diagnostics diagnostics = diagnostics(ON);
        List<SuperDebug.HistoryTick> before = new ArrayList<>();
        for (int seq = 80; seq < 100; seq++) before.add(new SuperDebug.HistoryTick(seq, "h" + seq));
        DiagWatch watch = diagnostics.watch(
                PLAYER, 1, 60, () -> 0, () -> "history", () -> before, ended -> detached.incrementAndGet());
        for (int seq = 100; seq <= 110; seq++) watch.capture(seq, 0, "t" + seq, "s", null, System.nanoTime());
        diagnostics.cut(PLAYER, cut(90, 105, 95, 100), "header");
        List<DiagPart> parts = awaitParts();
        DiagPart last = parts.get(parts.size() - 1);
        assertEquals(DiagCoverage.DIAG_COVERAGE_PARTIAL, last.getCoverage());
        assertEquals("late-start", last.getReason());
        assertEquals("history", parts.get(0).getHistory());
        List<DiagTick> ticks = new ArrayList<>();
        for (DiagPart part : parts) ticks.addAll(part.getTicksList());
        assertEquals(16, ticks.size());
        for (DiagTick tick : ticks) {
            long seq = tick.getSeq();
            assertEquals(seq < 100 ? "h" + seq : "t" + seq, tick.getTrace());
            assertEquals(seq >= 100, tick.hasOffset(), "offset at " + seq);
            assertEquals(seq == 100, !tick.getFull().isEmpty(), "full at " + seq);
        }
    }

    @Test
    void bundlesPerHourBlocksAtExactlyItsValue() {
        AtomicInteger detached = new AtomicInteger();
        Diagnostics diagnostics = diagnostics(Limits.of(true, 0, 0, 0, 0, 0, Limits.MAX_UPLOAD_BYTES_PER_SECOND, 0, 2));
        DiagWatch watch = watch(diagnostics, PLAYER, 600, detached);
        watch.capture(0, 0, "t", "s", null, System.nanoTime());
        for (int i = 0; i < 2; i++) {
            diagnostics.cut(PLAYER, cut(0, 0, 0, 0), "header");
            assertEquals(DiagCoverage.DIAG_COVERAGE_FULL, awaitParts().get(0).getCoverage());
        }
        diagnostics.cut(PLAYER, cut(0, 0, 0, 0), "header");
        DiagPart refused = awaitParts().get(0);
        assertEquals(DiagCoverage.DIAG_COVERAGE_NONE, refused.getCoverage());
        assertEquals("rate", refused.getReason());
        clock.addAndGet(TimeUnit.MINUTES.toNanos(30));
        diagnostics.cut(PLAYER, cut(0, 0, 0, 0), "header");
        assertEquals(DiagCoverage.DIAG_COVERAGE_FULL, awaitParts().get(0).getCoverage());
    }

    @Test
    void aBundleThatNoLongerFitsTheUploadEndsWithADroppedPart() {
        AtomicInteger detached = new AtomicInteger();
        Diagnostics diagnostics = diagnostics(ON);
        DiagWatch watch = watch(diagnostics, PLAYER, 600, detached);
        watch.capture(0, 0, "t", "s", null, System.nanoTime());
        await(() -> watch.ring != null);
        byte[] filler = DiagWire.record(DiagPart.newBuilder()
                .setBundle(ByteString.copyFrom(new byte[16]))
                .setHeader("x".repeat(210_000))
                .build());
        for (int i = 0; i < 5; i++) assertTrue(upload.force(1, filler));
        diagnostics.cut(PLAYER, cut(0, 0, 0, 0), "header");
        await(() -> upload.bytes() > 5L * filler.length);
        List<DiagPart> parts = awaitParts();
        assertEquals(1, parts.size());
        assertTrue(parts.get(0).getLast());
        assertEquals("dropped", parts.get(0).getReason());
        assertEquals(DiagCoverage.DIAG_COVERAGE_NONE, parts.get(0).getCoverage());
    }

    @Test
    void threeFailuresTripDiagnosticsForTheProcess() {
        AtomicInteger detached = new AtomicInteger();
        Diagnostics diagnostics = diagnostics(ON);
        DiagWatch watch = watch(diagnostics, PLAYER, 600, detached);
        for (int i = 0; i < Diagnostics.TRIP_FAILURES; i++) watch.failed(new IllegalStateException("injected " + i));
        assertTrue(Diagnostics.tripped());
        assertTrue(watch.ended());
        assertEquals("failed", watch.endReason);
        assertNull(watch(diagnostics, PLAYER, 60, detached));
        assertTrue(diagnostics.status().contains("tripped"));
    }

    @Test
    void aWatchWhoseCaptureP99PassesAMillisecondEnds() {
        AtomicInteger detached = new AtomicInteger();
        Diagnostics diagnostics = diagnostics(ON);
        DiagWatch watch = watch(diagnostics, PLAYER, 600, detached);
        for (int seq = 0; seq < Diagnostics.CAPTURE_WINDOW; seq++) {
            long slow = TimeUnit.MILLISECONDS.toNanos(2);
            watch.capture(seq, 0, "t", null, null, System.nanoTime() - slow);
        }
        await(() -> watch.ring != null && watch.ring.size() == Diagnostics.CAPTURE_WINDOW);
        assertFalse(watch.ended());
        for (int seq = 100; seq < 100 + Diagnostics.CAPTURE_WINDOW; seq++) {
            long slow = seq % 25 == 0 ? TimeUnit.MILLISECONDS.toNanos(2) : 0;
            watch.capture(seq, 0, "t", null, null, System.nanoTime() - slow);
        }
        await(watch::ended);
        assertEquals("failed", watch.endReason);
    }

    @Test
    void aBundleDroppingTicksIsPartialAndBounded() {
        DiagRing ring = new DiagRing(100, 1 << 30);
        for (int seq = 0; seq <= 20; seq++) ring.add(seq, 0, "t".repeat(1000), null);
        String header = "é".repeat(1000);
        List<byte[]> records = DiagCuts.parts(
                PLAYER,
                cut(0, 20, 10, 10),
                header,
                "h".repeat(100_000),
                ring.range(0, 20),
                DiagCuts.Coverage.FULL,
                Limits.MIN_PART_BYTES,
                8 * 1024);
        DiagPart first = part(records.get(0));
        assertTrue(first.getHeader().getBytes(StandardCharsets.UTF_8).length <= DiagCuts.MAX_HEADER_BYTES);
        assertTrue(first.getHeader().chars().allMatch(c -> c == 0xe9));
        assertTrue(first.getHistory().length() <= Limits.MIN_PART_BYTES / 2);
        for (byte[] record : records) assertTrue(part(record).getSerializedSize() <= Limits.MIN_PART_BYTES);
        DiagPart last = part(records.get(records.size() - 1));
        assertEquals(DiagCoverage.DIAG_COVERAGE_PARTIAL, last.getCoverage());
        assertEquals("dropped", last.getReason());
        int ticks = records.stream()
                .mapToInt(record -> part(record).getTicksCount())
                .sum();
        assertTrue(ticks > 0 && ticks < 21, "ticks " + ticks);
    }

    @Test
    void dropsAreRememberedByRange() {
        AtomicInteger detached = new AtomicInteger();
        Diagnostics diagnostics = diagnostics(ON);
        DiagWatch watch = watch(diagnostics, PLAYER, 600, detached);
        assertFalse(watch.droppedWithin(0, 1000));
        Diagnostics other = new Diagnostics(new DiagUpload(), "unstarted", clock::get);
        opened.add(other);
        other.connected(1, ON);
        DiagWatch starved = new DiagWatch(other, OTHER, 1, Long.MAX_VALUE, () -> 0, "", ON, ended -> {});
        starved.capture(100, 0, "t", null, null, System.nanoTime());
        starved.capture(300, 0, "t", null, null, System.nanoTime());
        assertTrue(starved.droppedWithin(90, 110));
        assertTrue(starved.droppedWithin(250, 350));
        assertFalse(starved.droppedWithin(120, 290));
        for (int seq = 1000; seq < 1000 + DiagWatch.DROPS; seq++) starved.capture(seq, 0, "t", null, null, 0);
        assertTrue(starved.droppedWithin(90, 110), "older than the drops remembered");
        assertFalse(starved.droppedWithin(2000, 2100));
    }

    @Test
    void aTickJoinsItsTracesUpToItsCap() {
        DiagRing ring = new DiagRing(100, 1 << 30);
        String trace = "t".repeat(200);
        for (int i = 0; i < 2000; i++) ring.add(1, i, trace, null);
        String joined = ring.range(1, 1).get(0).trace;
        assertTrue(joined.length() <= DiagRing.MAX_TRACE_CHARS, joined.length() + " chars");
        assertTrue(joined.startsWith(trace + " | " + trace + " | "));
        assertEquals(DiagRing.TICK_OVERHEAD + joined.length(), ring.bytes());
        assertEquals(1999, ring.range(1, 1).get(0).offset);
    }

    @Test
    void aRecordedStateIsPrintedOnceAFlagOrACutAsksForItsTick() throws IOException {
        AtomicInteger detached = new AtomicInteger();
        Diagnostics diagnostics = diagnostics(ON);
        DiagWatch watch = watch(diagnostics, PLAYER, 60, detached);
        for (int seq = 10; seq <= 30; seq++) {
            watch.captureText(seq, 0, "trace " + seq, text("state " + seq), null, System.nanoTime());
            if (seq == 12) {
                watch.tickEnd(seq, List.of("Simulation"));
                watch.captureText(seq, 0, "again", text("state 12 again"), null, System.nanoTime());
            }
            if (seq == 15) watch.tickEnd(seq, List.of("Timer"));
        }
        watch.tickEnd(40, List.of("Timer"));
        watch.captureText(40, 0, "trace 40", text("state 40"), null, System.nanoTime());
        await(() -> watch.ring != null && watch.ring.newest() == 40);
        awaitPasses();
        for (DiagRing.Tick tick : watch.ring.range(10, 40)) {
            boolean flagged = tick.seq == 12 || tick.seq == 15 || tick.seq == 40;
            assertEquals(flagged, tick.full != null, "full at " + tick.seq);
            assertEquals(!flagged, tick.state != null, "held at " + tick.seq);
        }
        assertEquals("state 12 again", unzstd(watch.ring.find(12).full));
        assertEquals("state 40", unzstd(watch.ring.find(40).full));

        diagnostics.cut(PLAYER, cut(11, 44, 20, 42), "header");
        awaitPasses();
        for (DiagRing.Tick tick : watch.ring.range(13, 30)) {
            boolean asked = tick.seq >= 20 || tick.seq == 15;
            assertEquals(asked, tick.full != null, "full at " + tick.seq);
            assertEquals(!asked, tick.state != null, "held at " + tick.seq);
        }
        for (int seq = 41; seq <= 44; seq++) {
            watch.captureText(seq, 0, "trace " + seq, text("state " + seq), null, System.nanoTime());
        }
        List<DiagPart> parts = awaitParts();
        assertEquals(
                DiagCoverage.DIAG_COVERAGE_FULL, parts.get(parts.size() - 1).getCoverage());
        List<Long> fulls = new ArrayList<>();
        for (DiagPart part : parts) {
            for (DiagTick tick : part.getTicksList()) {
                if (tick.getFull().isEmpty()) continue;
                fulls.add(tick.getSeq());
                String state = tick.getSeq() == 12 ? "state 12 again" : "state " + tick.getSeq();
                assertEquals(state, unzstd(tick.getFull().toByteArray()));
            }
        }
        List<Long> expected = new ArrayList<>(List.of(12L, 15L));
        for (long seq = 20; seq <= 30; seq++) expected.add(seq);
        expected.addAll(List.of(40L, 41L, 42L));
        assertEquals(expected, fulls);
        assertNotNull(watch.ring.find(43).state, "past the full range a state waits");
    }

    @Test
    void aTickThatFlagsInARingFullOfFullTextsKeepsItsFullText() throws IOException {
        Diagnostics diagnostics =
                diagnostics(Limits.of(true, 400, 64 * 1024, 0, 0, 0, Limits.MAX_UPLOAD_BYTES_PER_SECOND, 0, 0));
        DiagWatch watch = watch(diagnostics, PLAYER, 60, new AtomicInteger());
        Random random = new Random(11);
        for (int seq = 0; seq < 60; seq++) {
            watch.tickEnd(seq, List.of("Simulation"));
            watch.captureText(seq, 0, "trace " + seq, text(noise(random, 4000)), null, System.nanoTime());
        }
        String flagged = noise(random, 4000);
        watch.captureText(100, 0, "trace 100", text(flagged), null, System.nanoTime());
        watch.tickEnd(100, List.of("Timer"));
        await(() -> watch.ring != null && watch.ring.newest() == 100);
        awaitPasses();
        assertNull(watch.ring.find(0).full, "the ring is full of full texts");
        assertNotNull(watch.ring.find(100).full, "full at 100");
        assertEquals(text(flagged).toString(), unzstd(watch.ring.find(100).full));
        assertTrue(watch.ring.bytes() <= 64 * 1024, watch.ring.bytes() + " bytes");
    }

    private static String noise(Random random, int length) {
        char[] chars = new char[length];
        for (int i = 0; i < length; i++) chars[i] = (char) ('0' + random.nextInt(64));
        return new String(chars);
    }

    private static DebugText text(String state) {
        return new DebugText.Builder().append(state).toText();
    }

    @Test
    void theUploadPacesPartsAtItsRate() {
        DiagUpload paced = new DiagUpload();
        paced.rate(32 * 1024);
        for (int i = 0; i < 6; i++) assertTrue(paced.offer(1, new byte[16 * 1024]));
        long now = 0;
        int taken = 0;
        while (paced.poll(1, now) != null) taken++;
        assertEquals(2, taken, "a full bucket holds one second and a part");
        now += TimeUnit.MILLISECONDS.toNanos(400);
        assertNull(paced.poll(1, now));
        now += TimeUnit.MILLISECONDS.toNanos(150);
        assertNotNull(paced.poll(1, now));
        assertTrue(paced.offer(2, new byte[10]));
        now += TimeUnit.SECONDS.toNanos(10);
        assertEquals(10, paced.poll(2, now).length, "parts of another socket are dropped");
        assertFalse(paced.pending());
        assertFalse(paced.offer(2, new byte[(int) DiagUpload.MAX_BYTES + 1]));
    }

    private static Cut cut(long from, long to, long fullFrom, long fullTo) {
        return new Cut(BUNDLE, from, to, fullFrom, fullTo);
    }

    private static DiagPart part(byte[] record) {
        try {
            return Intake.parseFrom(record).getMessages(0).getDiag();
        } catch (IOException malformed) {
            throw new AssertionError(malformed);
        }
    }

    /** Every part queued now. */
    private List<DiagPart> parts() {
        List<DiagPart> parts = new ArrayList<>();
        byte[] record;
        long nanos = clock.get();
        while ((record = upload.poll(1, nanos += TimeUnit.HOURS.toNanos(1))) != null) {
            DiagPart part = part(record);
            if (Arrays.equals(BUNDLE, part.getBundle().toByteArray())) parts.add(part);
        }
        return parts;
    }

    /** The parts of the next bundle, through its last. */
    private List<DiagPart> awaitParts() {
        List<DiagPart> parts = new ArrayList<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        long nanos = clock.get();
        while (System.nanoTime() < deadline) {
            nanos += TimeUnit.SECONDS.toNanos(10);
            byte[] record = upload.poll(1, nanos);
            if (record == null) {
                sleep(5);
                continue;
            }
            DiagPart part = part(record);
            if (!Arrays.equals(BUNDLE, part.getBundle().toByteArray())) continue;
            parts.add(part);
            if (part.getLast()) return parts;
        }
        throw new AssertionError("no last part; got " + parts.size());
    }

    private static String unzstd(byte[] frame) throws IOException {
        try (ZstdInputStream in = new ZstdInputStream(new ByteArrayInputStream(frame))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("timed out");
            sleep(5);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
