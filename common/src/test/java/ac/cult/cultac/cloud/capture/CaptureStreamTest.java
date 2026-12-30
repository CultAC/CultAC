package ac.cult.cultac.cloud.capture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.intake.v3.Flag;
import ac.cult.cultac.cloud.intake.v3.GameMode;
import ac.cult.cultac.cloud.intake.v3.Ground;
import ac.cult.cultac.cloud.intake.v3.IntakeMessage;
import ac.cult.cultac.cloud.intake.v3.Meta;
import ac.cult.cultac.cloud.intake.v3.Record;
import ac.cult.cultac.cloud.intake.v3.Verdict;
import ac.cult.cultac.cloud.wire.IntakeWire;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.buffer.Unpooled;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CaptureStreamTest {
    private static final UUID PLAYER = new UUID(0x0102030405060708L, 0x090A0B0C0D0E0F10L);
    private static final CaptureStream.Session SESSION = new CaptureStream.Session(7, 0, "minecraft:overworld", false);
    private static final int SERVERBOUND_ID = 1;
    private static final int CLIENTBOUND_ID = 2;
    private static final int DIMENSION_ID = 3;

    @Test
    void reusableCopyCapacityStaysBoundedAndIsGivenBackWhenTrafficQuietsStallsOrResets() {
        long process = CapturePacketCopies.processBytes();
        CaptureStream stream = answered(new TestSink());
        ByteBuf wire = PooledByteBufAllocator.DEFAULT.directBuffer(300);
        long second = 1_000_000_000L;
        try {
            long nanos = 0;
            long peak = 0;
            for (int tick = 1; tick <= 40; tick++) {
                nanos = tick * 50_000_000L;
                for (int packet = 0; packet < 160; packet++)
                    serverbound(stream, wire, 1 + (tick * 7 + packet * 13) % 256, nanos);
                stream.cut(nanos);
                if (tick > 3) verdict(stream, tick - 3, tick - 3, 0);
                peak = Math.max(peak, stream.pooledBytes());
                assertTrue(stream.pooledBytes() <= CapturePacketCopies.PLAYER_BYTES, stream.pooledBytes() + "");
            }
            for (int tick = 38; tick <= 40; tick++) verdict(stream, tick, tick, 0);
            assertTrue(peak > CapturePacketCopies.MAX_RETAINED_BYTES, peak + "");

            for (int tick = 41; tick <= 100; tick++) {
                nanos += second;
                serverbound(stream, wire, 1, nanos);
                stream.cut(nanos);
                verdict(stream, tick, tick, 0);
                assertTrue(stream.pooledBytes() <= CapturePacketCopies.PLAYER_BYTES, stream.pooledBytes() + "");
            }
            long quiet = stream.pooledBytes();
            long chunk = CapturePacketCopies.MAX_RETAINED_BYTES / CapturePacketCopies.MAX_CHUNKS;
            assertTrue(quiet <= 2 * (CapturePacketCopies.POOL_BYTES + chunk), quiet + " after a peak of " + peak);

            for (int tick = 101; tick <= 200; tick++) {
                nanos += 50_000_000L;
                for (int packet = 0; packet < 160; packet++)
                    serverbound(stream, wire, 1 + (tick * 11 + packet * 17) % 256, nanos);
                stream.cut(nanos);
                assertTrue(stream.pooledBytes() <= CapturePacketCopies.PLAYER_BYTES, stream.pooledBytes() + "");
                assertTrue(
                        CapturePacketCopies.processBytes() - process <= CapturePacketCopies.PLAYER_BYTES,
                        CapturePacketCopies.processBytes() - process + "");
            }

            stream.reset();

            assertEquals(0, stream.pooledBytes());
            assertEquals(process, CapturePacketCopies.processBytes());
        } finally {
            wire.release();
        }
    }

    private static void serverbound(CaptureStream stream, ByteBuf wire, int length, long nanos) {
        wire.clear()
                .writeByte(77)
                .writeByte(SERVERBOUND_ID)
                .writeZero(length - 1)
                .readerIndex(1);
        stream.tap(IntakeWire.SERVERBOUND, SERVERBOUND_ID, wire, nanos, 0, 0, null, 0);
    }

    @Test
    void firstJoinKeepsLoginChunksAndSpawnsInOrderWithTheirVerdicts() {
        TestSink sink = new TestSink();
        CaptureStream stream = new CaptureStream(PLAYER);
        stream.start(5);
        stream.prepare(sink);
        CaptureStream.Session login = new CaptureStream.Session(42, 1, "minecraft:overworld", true);
        stream.observe(login, -64, 384, 100_000);
        stream.tap(IntakeWire.CLIENTBOUND, DIMENSION_ID, new byte[] {DIMENSION_ID}, 100_000, -64, 384, login);
        stream.tap(IntakeWire.CLIENTBOUND, CLIENTBOUND_ID, new byte[] {CLIENTBOUND_ID, 10}, 110_000, -64, 384, login);
        stream.tap(IntakeWire.CLIENTBOUND, CLIENTBOUND_ID, new byte[] {CLIENTBOUND_ID, 20}, 120_000, -64, 384, login);
        stream.cut(150_000);
        verdict(stream, 6, 6, 1L << IntakeWire.FLYING);
        tick(stream, 200_000);
        assertEquals(100_000, stream.baseNanos(300_000));
        assertEquals(0, sink.sent.size());

        stream.join(sink, join(), 300_000, login);
        answer(stream);
        verdict(stream, 7, 7, 1L << IntakeWire.GLIDING);

        List<Frame> frames = frames(sink);
        assertEquals(2, frames.size());
        assertVerdict(frames.get(0), 0, 1L << IntakeWire.FLYING);
        assertVerdict(frames.get(1), 1, 1L << IntakeWire.GLIDING);
        List<Capture> records = frames.get(0).records();
        assertEquals(
                List.of(
                        IntakeWire.WORLD,
                        IntakeWire.META,
                        IntakeWire.CLIENTBOUND,
                        IntakeWire.CLIENTBOUND,
                        IntakeWire.VERDICT),
                records.stream().map(Capture::kind).toList());
        assertEquals(42, records.get(1).record().getMeta().getEntityId());
        assertArrayEquals(
                new byte[] {CLIENTBOUND_ID, 10},
                records.get(2).record().getClientbound().toByteArray());
        assertArrayEquals(
                new byte[] {CLIENTBOUND_ID, 20},
                records.get(3).record().getClientbound().toByteArray());
        assertEquals(
                List.of(0L, 0L, 10L, 10L, 30L),
                records.stream()
                        .map(record -> record.record().getAdvanceNanos())
                        .toList());
        assertTrue(sink.budget.take(TestBudget.MAX_HELD_BYTES));
    }

    @Test
    void preJoinFrameLimitFallsBackToJoinAndReleasesEverything() {
        TestSink sink = new TestSink();
        CaptureStream stream = preparing(sink);
        for (int i = 1; i <= CaptureStream.MAX_PRE_JOIN_FRAMES + 1; i++) {
            tick(stream, i * 100L);
            verdict(stream, i, i, 0);
        }
        assertFalse(stream.capturing());
        assertEquals(30_000, stream.baseNanos(30_000));
        assertTrue(sink.budget.take(TestBudget.MAX_HELD_BYTES));
        sink.budget.give(TestBudget.MAX_HELD_BYTES);
        stream.join(sink, join(), 30_000, SESSION);
        answer(stream);
        tick(stream, 31_000);
        verdict(stream, CaptureStream.MAX_PRE_JOIN_FRAMES + 2, CaptureStream.MAX_PRE_JOIN_FRAMES + 2, 0);
        assertEquals(1, frames(sink).size());
        assertVerdict(frames(sink).get(0), 0, 0);
    }

    @Test
    void bufferedVelocityNamesAPingInAnEarlierBufferedFrame() {
        TestSink sink = new TestSink();
        CaptureStream stream = preparing(sink);
        stream.pingPacket(PING_ID);
        endOfTick(stream, 900, 100, 70);
        tick(stream, 150);
        engineVerdict(stream, 1, engine(1, false, null));
        tick(stream, 200);
        engineVerdict(stream, 2, engine(1, true, 900));
        stream.join(sink, join(), 300, SESSION);
        stream.capture(new int[] {SERVERBOUND_ID}, new int[] {PING_ID}, new int[] {DIMENSION_ID});
        assertTrue(frames(sink).get(1).verdict().getVelocity().hasPing());
        assertEquals(0, frames(sink).get(1).verdict().getVelocity().getPing());
        assertEquals(70L, frames(sink).get(0).serverTick());
    }

    private static CaptureStream preparing(TestSink sink) {
        CaptureStream stream = new CaptureStream(PLAYER);
        stream.start(0);
        stream.prepare(sink);
        return stream;
    }

    @Test
    void metaFollowsEachWorldRecordAndEachGameModeChange() {
        TestSink sink = new TestSink();
        CaptureStream stream = answered(sink);
        CaptureStream.Session respawned = new CaptureStream.Session(9, 1, "minecraft:the_end", true);
        stream.observe(respawned, 0, 256, 10);
        stream.tap(IntakeWire.CLIENTBOUND, DIMENSION_ID, new byte[] {DIMENSION_ID}, 10, -64, 384, respawned);
        CaptureStream.Session spectating = new CaptureStream.Session(9, 3, "minecraft:the_end", false);
        stream.observe(spectating, 0, 256, 20);
        stream.tap(IntakeWire.CLIENTBOUND, CLIENTBOUND_ID, new byte[] {CLIENTBOUND_ID}, 20, 0, 0, spectating);
        stream.cut(30);
        verdict(stream, 1, 1, 0);

        List<Capture> records = frames(sink).get(0).records();
        assertEquals(
                List.of(IntakeWire.WORLD, IntakeWire.META, IntakeWire.META, IntakeWire.CLIENTBOUND, IntakeWire.VERDICT),
                records.stream().map(Capture::kind).toList());
        Meta world = records.get(1).record().getMeta();
        assertEquals(9, world.getEntityId());
        assertEquals(GameMode.GAME_MODE_CREATIVE, world.getGameMode());
        assertEquals("minecraft:the_end", world.getDimensionKey());
        assertEquals(
                Meta.newBuilder().setGameMode(GameMode.GAME_MODE_SPECTATOR).build(),
                records.get(2).record().getMeta());
    }

    @Test
    void tappedPacketsLosePlayerTextOrAreNotKept() {
        int writing = 4;
        PlayerText text = new PlayerText(
                777,
                ProtocolCodecs.decoder().playerText(ProtocolVersion.V26_3),
                name -> name.equals("open_screen") ? CLIENTBOUND_ID : -1,
                name -> name.equals("edit_book") ? writing : name.equals("client_tick_end") ? SERVERBOUND_ID : -1);
        TestSink sink = new TestSink();
        CaptureStream stream = joined(sink);
        stream.text(text);
        stream.capture(new int[] {SERVERBOUND_ID, writing}, new int[] {CLIENTBOUND_ID}, new int[] {DIMENSION_ID});
        byte[] titled = {CLIENTBOUND_ID, 3, 2, 8, 0, 3, 'B', 'o', 'b'};
        stream.tap(IntakeWire.CLIENTBOUND, CLIENTBOUND_ID, titled, 10, -64, 384, SESSION);
        stream.tap(IntakeWire.CLIENTBOUND, CLIENTBOUND_ID, Arrays.copyOf(titled, 8), 11, -64, 384, SESSION);
        stream.tap(IntakeWire.SERVERBOUND, writing, new byte[] {(byte) writing, 0, 1, 0}, 12, 0, 0, null);
        byte[] untouched = {SERVERBOUND_ID, 7, 7};
        stream.tap(IntakeWire.SERVERBOUND, SERVERBOUND_ID, untouched, 13, 0, 0, null);
        tick(stream, 20);
        verdict(stream, 1, 1, 0);

        List<Capture> records = frames(sink).getFirst().records();
        assertEquals(
                List.of(IntakeWire.CLIENTBOUND, IntakeWire.SERVERBOUND, IntakeWire.SERVERBOUND, IntakeWire.VERDICT),
                records.stream().map(Capture::kind).toList());
        assertArrayEquals(
                new byte[] {CLIENTBOUND_ID, 3, 2, 8, 0, 0},
                records.get(0).record().getClientbound().toByteArray());
        assertArrayEquals(untouched, records.get(1).record().getServerbound().toByteArray());
    }

    @Test
    void chatAndCommandsAreNeverKeptWhateverTheServiceAsksFor() {
        ProtocolData data = ProtocolData.load(ProtocolVersion.of(777));
        int command =
                data.packets(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND).id("minecraft:chat_command");
        int chat =
                data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND).id("minecraft:player_chat");
        TestSink sink = new TestSink();
        CaptureStream stream = joined(sink);
        stream.text(PlayerText.of(777));
        byte[] typed = {(byte) command, 5, 'l', 'o', 'g', 'i', 'n'};
        byte[] said = {(byte) chat, 2, 'h', 'i'};
        assertTrue(stream.wants(IntakeWire.SERVERBOUND, command));
        stream.tap(IntakeWire.SERVERBOUND, command, typed, 5, 0, 0, null);
        stream.tap(IntakeWire.CLIENTBOUND, chat, said, 6, -64, 384, SESSION);
        tick(stream, 10);
        stream.capture(new int[] {SERVERBOUND_ID, command}, new int[] {chat}, new int[0]);
        stream.tap(IntakeWire.SERVERBOUND, command, typed, 15, 0, 0, null);
        stream.tap(IntakeWire.CLIENTBOUND, chat, said, 16, -64, 384, SESSION);
        tick(stream, 20);
        verdict(stream, 1, 1, 0);
        verdict(stream, 2, 2, 0);

        List<Frame> frames = frames(sink);
        assertEquals(2, frames.size());
        for (Frame frame : frames) {
            assertEquals(
                    List.of(IntakeWire.SERVERBOUND, IntakeWire.VERDICT),
                    frame.records().stream().map(Capture::kind).toList());
        }
    }

    @Test
    void hugeIdsAllocateNothingLarge() {
        for (int huge : new int[] {2_000_000_000, Integer.MAX_VALUE, 1024}) {
            TestSink sink = new TestSink();
            CaptureStream stream = joined(sink);
            int[] ids = new int[CaptureStream.MAX_POLICY_IDS + 1];
            Arrays.fill(ids, huge);
            ids[0] = SERVERBOUND_ID;
            ids[ids.length - 1] = CLIENTBOUND_ID;
            stream.capture(ids, new int[] {huge, CLIENTBOUND_ID, -5}, new int[] {huge});
            assertTrue(stream.wants(IntakeWire.SERVERBOUND, SERVERBOUND_ID));
            assertFalse(stream.wants(IntakeWire.SERVERBOUND, CLIENTBOUND_ID));
            assertFalse(stream.wants(IntakeWire.SERVERBOUND, huge));
            assertTrue(stream.wants(IntakeWire.CLIENTBOUND, CLIENTBOUND_ID));
            assertFalse(stream.wants(IntakeWire.CLIENTBOUND, huge));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void actionsWithoutATickEndStayBounded(boolean overflowed) {
        CaptureStream stream = answered(new TestSink());
        if (overflowed) overfill(stream, 1);
        List<ActionRef> actions = new ArrayList<>();
        for (int i = 0; i < 10 * CaptureStream.MAX_OPEN_ACTIONS; i++) {
            stream.skipped();
            actions.add(stream.action());
        }
        long open = actions.stream()
                .filter(action -> action.state == ActionRef.OPEN)
                .count();
        assertEquals(CaptureStream.MAX_OPEN_ACTIONS, open);
        assertEquals(ActionRef.OPEN, actions.get(actions.size() - 1).state);
    }

    /**
     * A score the service already holds is not sent again, and one tapped while the frame carrying it waits goes out
     * too; once that frame is refused, the next goes out again.
     */
    @Test
    void aScoreInAFrameTheServiceNeverGotIsSentAgain() {
        TestSink sink = new TestSink();
        CaptureStream stream = scoring(sink);
        byte[] line = score("Steve", 3);
        scored(stream, line, 10);
        scored(stream, line, 20);
        sink.refuse = 1;
        verdict(stream, 1, 1, 0);
        verdict(stream, 2, 2, 0);
        scored(stream, line, 30);
        verdict(stream, 3, 3, 0);
        scored(stream, line, 40);
        verdict(stream, 4, 4, 0);

        assertEquals(List.of(1, 1, 0), scores(sink));
    }

    /** A score in a frame dropped as it is cut goes out again, though a later frame went out. */
    @Test
    void aScoreInAFrameDroppedAsItIsCutIsSentAgain() {
        TestSink sink = new TestSink();
        CaptureStream stream = scoring(sink);
        byte[] line = score("Steve", 3);
        sink.refusedHold = CaptureStream.VERDICT_BYTES;
        scored(stream, line, 10);
        sink.refusedHold = -1;
        tick(stream, 20);
        verdict(stream, 1, 1, 0);
        verdict(stream, 2, 2, 0);
        scored(stream, line, 30);
        verdict(stream, 3, 3, 0);
        scored(stream, line, 40);
        verdict(stream, 4, 4, 0);

        assertEquals(List.of(0, 1, 0), scores(sink));
    }

    /**
     * A team update tapped again while the frame carrying it waits goes out too; once that frame is refused, the next
     * goes out again.
     */
    @Test
    void aTeamUpdateInAFrameTheServiceNeverGotIsSentAgain() {
        TestSink sink = new TestSink();
        CaptureStream stream = texted(sink, "set_player_team");
        answer(stream);
        byte[] update = teamUpdate("red", "Red Team");
        scored(stream, update, 10);
        scored(stream, update, 20);
        sink.refuse = 1;
        verdict(stream, 1, 1, 0);
        verdict(stream, 2, 2, 0);
        scored(stream, update, 30);
        verdict(stream, 3, 3, 0);
        scored(stream, update, 40);
        verdict(stream, 4, 4, 0);

        assertEquals(List.of(1, 1, 0), scores(sink));
    }

    private static final int SCORE_ID = CLIENTBOUND_ID;

    /** Joined and answered, its {@link PlayerText} knowing {@code set_score} as {@link #SCORE_ID}. */
    private static CaptureStream scoring(TestSink sink) {
        CaptureStream stream = texted(sink, "set_score");
        answer(stream);
        return stream;
    }

    /** Joined, its {@link PlayerText} knowing {@code packet} as {@link #SCORE_ID}. */
    private static CaptureStream texted(TestSink sink, String packet) {
        CaptureStream stream = joined(sink);
        stream.text(new PlayerText(
                777,
                ProtocolCodecs.decoder().playerText(ProtocolVersion.V26_3),
                name -> name.equals(packet) ? SCORE_ID : -1,
                name -> name.equals("client_tick_end") ? SERVERBOUND_ID : -1));
        return stream;
    }

    /** A mode 2 {@code set_player_team} giving {@code team} the display name {@code display}, as {@link #SCORE_ID}. */
    private static byte[] teamUpdate(String team, String display) {
        ByteBuf out = Unpooled.buffer();
        Wire.writeVarInt(out, SCORE_ID);
        Wire.writeString(out, team, Wire.MAX_STRING_LENGTH);
        out.writeByte(2);
        nbtString(out, display);
        nbtString(out, "[R] ");
        nbtString(out, "");
        Wire.writeVarInt(out, 0);
        Wire.writeVarInt(out, 1);
        out.writeByte(1);
        Wire.writeVarInt(out, 12);
        out.writeByte(3);
        return ByteBufUtil.getBytes(out);
    }

    /** A text component as a network NBT string. */
    private static void nbtString(ByteBuf out, String text) {
        byte[] utf = text.getBytes(StandardCharsets.UTF_8);
        out.writeByte(8);
        out.writeShort(utf.length);
        out.writeBytes(utf);
    }

    /** A {@code set_score} of {@code value} for {@code holder} in objective {@code sidebar}. */
    private static byte[] score(String holder, int value) {
        ByteBuf out = Unpooled.buffer();
        Wire.writeVarInt(out, SCORE_ID);
        Wire.writeString(out, holder, Wire.MAX_STRING_LENGTH);
        Wire.writeString(out, "sidebar", Wire.MAX_STRING_LENGTH);
        Wire.writeVarInt(out, value);
        out.writeBoolean(false);
        out.writeBoolean(false);
        return ByteBufUtil.getBytes(out);
    }

    /** {@code line} tapped into the open frame, which is cut at {@code nanos}. */
    private static void scored(CaptureStream stream, byte[] line, long nanos) {
        stream.tap(IntakeWire.CLIENTBOUND, SCORE_ID, line, nanos, -64, 384, SESSION);
        tick(stream, nanos);
    }

    /** By frame the service got, the scores it carries. */
    private static List<Integer> scores(TestSink sink) {
        return frames(sink).stream()
                .map(frame -> frame.records(IntakeWire.CLIENTBOUND).size())
                .toList();
    }

    private static CaptureStream joined(TestSink sink) {
        CaptureStream stream = new CaptureStream(PLAYER);
        stream.start(0);
        stream.join(sink, join(), 0, SESSION);
        return stream;
    }

    private static CaptureStream answered(TestSink sink) {
        CaptureStream stream = joined(sink);
        answer(stream);
        return stream;
    }

    /** Joined, the service asking for pings too. */
    private static CaptureStream pinging(TestSink sink) {
        CaptureStream stream = joined(sink);
        stream.pingPacket(PING_ID);
        stream.capture(new int[] {SERVERBOUND_ID}, new int[] {CLIENTBOUND_ID, PING_ID}, new int[] {DIMENSION_ID});
        return stream;
    }

    private static byte[] join() {
        return IntakeWire.join(PLAYER, 773, "vanilla", -64, 384, null, null, 0);
    }

    private static void answer(CaptureStream stream) {
        stream.capture(new int[] {SERVERBOUND_ID}, new int[] {CLIENTBOUND_ID}, new int[] {DIMENSION_ID});
    }

    /** A clientbound packet that fills the open frame past its cap. */
    private static void overfill(CaptureStream stream, long nanos) {
        stream.tap(
                IntakeWire.CLIENTBOUND,
                CLIENTBOUND_ID,
                new byte[(int) CaptureStream.MAX_OPEN_FRAME_BYTES],
                nanos,
                -64,
                384,
                SESSION);
    }

    private static void tick(CaptureStream stream, long nanos) {
        stream.tap(IntakeWire.SERVERBOUND, SERVERBOUND_ID, new byte[] {SERVERBOUND_ID}, nanos, 0, 0, null);
        stream.cut(nanos);
    }

    private static void verdict(CaptureStream stream, long tickEnd, long handled, long conditions) {
        verdict(stream, tickEnd, handled, conditions, List.of());
    }

    private static void verdict(
            CaptureStream stream, long tickEnd, long handled, long conditions, List<IntakeWire.Flag> flags) {
        stream.verdict(tickEnd, handled, conditions, flags, null, List.of(), null);
    }

    private static void assertVerdict(Frame frame, long seq, long conditions) {
        assertEquals(seq, frame.seq());
        assertEquals(
                Verdict.newBuilder()
                        .setConditions(conditions)
                        .setTickEndSeq(seq)
                        .build(),
                frame.verdict());
    }

    private static void assertMissing(Frame frame) {
        assertEquals(Verdict.newBuilder().setMissing(true).build(), frame.verdict());
    }

    /** A record and its body's field number, which is its kind. */
    record Capture(int kind, Record record) {}

    record Frame(long seq, List<Capture> records, Long serverTick) {
        List<Capture> records(int kind) {
            return records.stream().filter(record -> record.kind() == kind).toList();
        }

        /** The whole frames a leading GAP says were lost; 0 without one. */
        long gap() {
            if (records.isEmpty() || records.get(0).kind() != IntakeWire.GAP) return 0;
            return records.get(0).record().getGap().getLostFrames();
        }

        Verdict verdict() {
            Capture last = records.get(records.size() - 1);
            assertEquals(IntakeWire.VERDICT, last.kind());
            return last.record().getVerdict();
        }
    }

    static Frame parse(byte[] entry) {
        IntakeMessage message = TestSink.message(entry);
        List<Capture> records = new ArrayList<>();
        for (Record record : message.getFrame().getRecordsList()) {
            records.add(new Capture(record.getBodyCase().getNumber(), record));
        }
        boolean ticked = message.getFrame().hasServerTick();
        return new Frame(
                message.getFrame().getSeq(),
                records,
                ticked ? message.getFrame().getServerTick() : null);
    }

    private static List<Frame> frames(TestSink sink) {
        List<Frame> frames = new ArrayList<>();
        for (byte[] entry : sink.entries(IntakeMessage.KindCase.FRAME)) {
            assertEquals(
                    PLAYER, IntakeWire.uuid(TestSink.message(entry).getFrame().getPlayer()));
            frames.add(parse(entry));
        }
        return frames;
    }

    private static final int PING_ID = 4;

    private static IntakeWire.Engine engine(int ground, boolean velocity, Integer ping) {
        return new IntakeWire.Engine(0, ground, 0, 64, 64, 64, 0, 600, false, 0, 0, false, velocity, ping);
    }

    private static void engineVerdict(CaptureStream stream, long tickEnd, IntakeWire.Engine engine) {
        stream.verdict(tickEnd, tickEnd, 0, List.of(), null, List.of(), engine);
    }

    private static boolean restated(Frame frame) {
        return frame.verdict().hasFall();
    }

    private static void ping(CaptureStream stream, int wireId, long nanos) {
        ping(stream, wireId, nanos, 0);
    }

    @Test
    void engineStateIsRestatedOnlyWhenTheServiceMayNotHaveIt() {
        TestSink sink = new TestSink();
        CaptureStream stream = answered(sink);
        for (int i = 1; i <= 6; i++) tick(stream, i * 10L);

        engineVerdict(stream, 1, engine(1, false, null));
        engineVerdict(stream, 2, engine(1, false, null));
        engineVerdict(stream, 3, engine(0, false, null));
        // The fourth tick end's verdict never comes.
        engineVerdict(stream, 5, engine(0, false, null));
        sink.refuse = 1;
        engineVerdict(stream, 6, engine(0, false, null));
        tick(stream, 70);
        engineVerdict(stream, 7, engine(0, false, null));

        List<Frame> frames = frames(sink);
        assertEquals(6, frames.size());
        assertTrue(restated(frames.get(0)));
        assertEquals(
                Verdict.newBuilder().setTickEndSeq(1).build(), frames.get(1).verdict());
        assertEquals(
                Verdict.newBuilder()
                        .setTickEndSeq(2)
                        .setGround(Ground.GROUND_OFF)
                        .build(),
                frames.get(2).verdict());
        assertMissing(frames.get(3));
        assertTrue(restated(frames.get(4)));
        assertEquals(1, frames.get(5).gap());
        assertTrue(restated(frames.get(5)));
    }

    @Test
    void aPingLeftOutOfAnAcceptedFrameTakesNoOrdinal() {
        List<Frame> frames = null;
        // The largest packet before the ping that leaves no room for the ping in its frame.
        for (int size = 3000; size > 2000 && frames == null; size--) {
            List<Frame> sent = pingAfter(size);
            Frame first = sent.get(0);
            boolean large = first.records(IntakeWire.CLIENTBOUND).stream()
                    .anyMatch(capture -> capture.record().getClientbound().byteAt(0) == CLIENTBOUND_ID);
            boolean ping = first.records(IntakeWire.CLIENTBOUND).stream()
                    .anyMatch(capture -> capture.record().getClientbound().byteAt(0) == PING_ID);
            if (large && !ping) frames = sent;
        }
        assertTrue(frames != null);
        assertEquals(2, frames.size());
        assertTrue(frames.get(0).verdict().hasVelocity());
        assertFalse(frames.get(0).verdict().getVelocity().hasPing());
        assertTrue(frames.get(1).verdict().getVelocity().hasPing());
        assertEquals(0, frames.get(1).verdict().getVelocity().getPing());
    }

    /** Two frames: a packet of {@code size} then ping 900 in the first, ping 901 in the second; each names its ping. */
    private static List<Frame> pingAfter(int size) {
        TestSink sink = new TestSink();
        sink.maxFrameBytes = 3000;
        CaptureStream stream = pinging(sink);
        byte[] large = new byte[size];
        large[0] = CLIENTBOUND_ID;
        stream.tap(IntakeWire.CLIENTBOUND, CLIENTBOUND_ID, large, 1, -64, 384, SESSION);
        ping(stream, 900, 2);
        tick(stream, 10);
        ping(stream, 901, 11);
        tick(stream, 20);
        engineVerdict(stream, 1, engine(1, true, 900));
        engineVerdict(stream, 2, engine(1, true, 901));
        return frames(sink);
    }

    @Test
    void aRespawnInAnOverfullFrameIsRepairedWithTheNewWorldsFacts() {
        TestSink sink = new TestSink();
        CaptureStream stream = answered(sink);
        overfill(stream, 5);
        CaptureStream.Session respawned = new CaptureStream.Session(9, 1, "minecraft:the_nether", true);
        stream.observe(respawned, 0, 256, 10);
        tick(stream, 20);
        verdict(stream, 1, 1, 0);
        stream.tap(IntakeWire.SERVERBOUND, SERVERBOUND_ID, new byte[] {SERVERBOUND_ID}, 25, 0, 0, null);
        tick(stream, 30);
        verdict(stream, 2, 2, 0);

        List<Frame> frames = frames(sink);
        assertEquals(1, frames.size());
        List<Capture> records = frames.get(0).records();
        assertEquals(
                List.of(IntakeWire.GAP, IntakeWire.WORLD, IntakeWire.META),
                records.subList(0, 3).stream().map(Capture::kind).toList());
        assertEquals(0, records.get(1).record().getWorld().getMinY());
        assertEquals(256, records.get(1).record().getWorld().getHeight());
        assertEquals("minecraft:the_nether", records.get(2).record().getMeta().getDimensionKey());
    }

    private static void ping(CaptureStream stream, int wireId, long nanos, int kind) {
        byte[] packet = {PING_ID, (byte) (wireId >>> 24), (byte) (wireId >>> 16), (byte) (wireId >>> 8), (byte) wireId};
        stream.tap(IntakeWire.CLIENTBOUND, PING_ID, packet, nanos, -64, 384, SESSION, kind);
    }

    private static void endOfTick(CaptureStream stream, int wireId, long nanos, long serverTick) {
        stream.endOfTick(serverTick);
        ping(stream, wireId, nanos, IntakeWire.PING_END_OF_TICK);
    }

    private static void clientbound(CaptureStream stream, long nanos) {
        stream.tap(IntakeWire.CLIENTBOUND, CLIENTBOUND_ID, new byte[] {CLIENTBOUND_ID, 1}, nanos, -64, 384, SESSION);
    }

    /**
     * Each clientbound record's and ping marker's server tick, from the frame's and the deltas; its ping kinds alongside.
     */
    private static List<long[]> serverTicks(Frame frame) {
        List<long[]> ticks = new ArrayList<>();
        long tick = frame.serverTick() == null ? -1 : frame.serverTick();
        for (Capture capture : frame.records()) {
            boolean marker = capture.kind() == IntakeWire.PING_MARKER;
            if (!marker && capture.kind() != IntakeWire.CLIENTBOUND) continue;
            tick += capture.record().getTickDelta();
            ticks.add(new long[] {
                frame.serverTick() == null ? -1 : tick,
                marker ? capture.record().getPingValue() : capture.record().getPingKindValue()
            });
        }
        return ticks;
    }

    @Test
    void firstFrameTakesItsTickWithoutEndPings() {
        TestSink sink = new TestSink();
        CaptureStream stream = pinging(sink);
        // The tick end is marked by an end-of-tick ping the stream never taps.
        clientbound(stream, 11);
        ping(stream, 7, 12, IntakeWire.PING_FOREIGN);
        stream.endOfTick(100);
        clientbound(stream, 14);
        ping(stream, 9, 15, IntakeWire.PING_FOREIGN);
        tick(stream, 20);
        clientbound(stream, 21);
        stream.endOfTick(101);
        tick(stream, 30);
        for (int seq = 1; seq <= 2; seq++) verdict(stream, seq, seq, 0);

        List<Frame> frames = frames(sink);
        assertEquals(2, frames.size());
        assertArrayEquals(
                new long[][] {{100, 0}, {100, IntakeWire.PING_FOREIGN}, {101, 0}, {101, IntakeWire.PING_FOREIGN}},
                serverTicks(frames.get(0)).toArray(long[][]::new));
        assertArrayEquals(new long[][] {{101, 0}}, serverTicks(frames.get(1)).toArray(long[][]::new));
    }
}
