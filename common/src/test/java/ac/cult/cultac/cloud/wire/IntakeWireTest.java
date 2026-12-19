package ac.cult.cultac.cloud.wire;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.intake.v3.Capture;
import ac.cult.cultac.cloud.intake.v3.ChunkHeader;
import ac.cult.cultac.cloud.intake.v3.Condition;
import ac.cult.cultac.cloud.intake.v3.DiagPart;
import ac.cult.cultac.cloud.intake.v3.Edition;
import ac.cult.cultac.cloud.intake.v3.Event;
import ac.cult.cultac.cloud.intake.v3.Flag;
import ac.cult.cultac.cloud.intake.v3.Frame;
import ac.cult.cultac.cloud.intake.v3.GameMode;
import ac.cult.cultac.cloud.intake.v3.Gap;
import ac.cult.cultac.cloud.intake.v3.Geometry;
import ac.cult.cultac.cloud.intake.v3.Ground;
import ac.cult.cultac.cloud.intake.v3.Intake;
import ac.cult.cultac.cloud.intake.v3.IntakeMessage;
import ac.cult.cultac.cloud.intake.v3.Join;
import ac.cult.cultac.cloud.intake.v3.Meta;
import ac.cult.cultac.cloud.intake.v3.Outcome;
import ac.cult.cultac.cloud.intake.v3.PortalRole;
import ac.cult.cultac.cloud.intake.v3.ModProbe;
import ac.cult.cultac.cloud.intake.v3.Profile;
import ac.cult.cultac.cloud.intake.v3.Record;
import ac.cult.cultac.cloud.intake.v3.Refused;
import ac.cult.cultac.cloud.intake.v3.Replies;
import ac.cult.cultac.cloud.intake.v3.Reply;
import ac.cult.cultac.cloud.intake.v3.SectionSummary;
import ac.cult.cultac.cloud.intake.v3.Setback;
import ac.cult.cultac.cloud.intake.v3.SetbackKind;
import ac.cult.cultac.cloud.intake.v3.TeamRole;
import ac.cult.cultac.cloud.intake.v3.TeamState;
import ac.cult.cultac.cloud.intake.v3.TeamSweep;
import ac.cult.cultac.cloud.intake.v3.Unstreamed;
import ac.cult.cultac.cloud.intake.v3.Verdict;
import ac.cult.cultac.cloud.intake.v3.World;
import ac.cult.cultac.player.ClientClassification;
import ac.cult.cultac.player.ClientProfile;
import ac.cult.cultac.player.modprobe.ModProbeResult;
import com.github.luben.zstd.ZstdDecompressCtx;
import com.google.protobuf.ByteString;
import com.google.protobuf.CodedOutputStream;
import com.google.protobuf.InvalidProtocolBufferException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IntakeWireTest {
    private static final UUID PLAYER = new UUID(0x0102030405060708L, 0x090A0B0C0D0E0F10L);
    private static final ByteString PLAYER_BYTES =
            ByteString.copyFrom(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16});
    private static final IntakeWire.Facts BARE_FACTS =
            new IntakeWire.Facts(null, null, null, 7, 0, false, null, Map.of(), Map.of());

    private static IntakeMessage message(byte[] entry) throws InvalidProtocolBufferException {
        Intake intake = Intake.parseFrom(entry);
        assertEquals(1, intake.getMessagesCount());
        return intake.getMessages(0);
    }

    private static Verdict verdict(long bits, long tickEndSeq, boolean missing) throws InvalidProtocolBufferException {
        return verdict(bits, tickEndSeq, missing, List.of());
    }

    private static Verdict verdict(long bits, long tickEndSeq, boolean missing, List<IntakeWire.Flag> flags)
            throws InvalidProtocolBufferException {
        return verdict(bits, tickEndSeq, missing, flags, null, List.of(), null, null, -1);
    }

    /** A VERDICT as {@link IntakeWire.VerdictWriter} writes it, read back. */
    private static Verdict verdict(
            long bits,
            long tickEndSeq,
            boolean missing,
            List<IntakeWire.Flag> flags,
            IntakeWire.Target target,
            List<IntakeWire.Geometry> geometries,
            IntakeWire.Engine engine,
            IntakeWire.Engine last,
            long velocityPing)
            throws InvalidProtocolBufferException {
        IntakeWire.VerdictWriter writer = new IntakeWire.VerdictWriter();
        int size = writer.write(
                bits, tickEndSeq, missing, flags, target, geometries, engine, last, velocityPing, 0, List.of());
        return Verdict.parseFrom(Arrays.copyOf(writer.bytes(), size));
    }

    private static Verdict geometries(IntakeWire.Geometry... geometries) throws InvalidProtocolBufferException {
        return verdict(0, 1, false, List.of(), null, List.of(geometries), null, null, -1);
    }

    private static Verdict engine(long tickEndSeq, IntakeWire.Engine engine, IntakeWire.Engine last, long velocityPing)
            throws InvalidProtocolBufferException {
        return verdict(0, tickEndSeq, false, List.of(), null, List.of(), engine, last, velocityPing);
    }

    private static void add(IntakeWire.FrameBuilder builder, int kind, long sinceLast, byte[] payload) {
        builder.add(kind, sinceLast, payload, payload.length, 0, 0, 0);
    }

    @Test
    void joinCarriesTheFactsAndTheName() throws InvalidProtocolBufferException {
        Map<String, String> settings = new LinkedHashMap<>();
        settings.put("update-equipment-on-player-actions", "true");
        settings.put("keepalive-interval-ms", "1000");
        IntakeWire.Facts facts = new IntakeWire.Facts(
                -5,
                3,
                "minecraft:the_nether",
                1_700_000_000_000L,
                50_000,
                true,
                "Paper 26.3",
                settings,
                Map.of("minecraft:damage_type", List.of("minecraft:arrow", "minecraft:cactus")));
        Join join = message(IntakeWire.join(PLAYER, 773, "vanilla", -64, 384, facts, "Steve", 0))
                .getJoin();
        assertEquals(-5, join.getEntityId());
        assertEquals(GameMode.GAME_MODE_SPECTATOR, join.getGameMode());
        assertEquals("minecraft:the_nether", join.getDimensionKey());
        assertEquals(1_700_000_000_000L, join.getEpochMillisAtZero());
        assertEquals(50_000, join.getTickMicros());
        assertTrue(join.getResumed());
        assertEquals("Paper 26.3", join.getServer());
        assertEquals(settings, join.getSettingsMap());
        assertEquals(
                List.of("minecraft:arrow", "minecraft:cactus"),
                join.getRegistriesMap().get("minecraft:damage_type").getEntriesList());
        assertEquals("Steve", join.getName());
    }

    @Test
    void joinLeavesOutWhatIsUnknown() throws InvalidProtocolBufferException {
        Join join = message(IntakeWire.join(PLAYER, 773, "vanilla", -64, 384, BARE_FACTS, null, 0))
                .getJoin();
        assertFalse(join.hasEntityId());
        assertFalse(join.hasGameMode());
        assertFalse(join.hasDimensionKey());
        assertEquals(7, join.getEpochMillisAtZero());
        assertFalse(join.hasTickMicros());
        assertFalse(join.hasServer());
        assertFalse(join.hasName());
        assertTrue(join.getSettingsMap().isEmpty());
        assertTrue(join.getRegistriesMap().isEmpty());
    }

    @Test
    void protocol5JoinCarriesTheServerProtocol() throws InvalidProtocolBufferException {
        Join join = message(IntakeWire.join(PLAYER, 773, "vanilla", -64, 384, BARE_FACTS, null, 777))
                .getJoin();
        assertTrue(join.hasServerProtocol());
        assertEquals(777, join.getServerProtocol());
        assertEquals(773, join.getClientProtocol());
        assertFalse(message(IntakeWire.join(PLAYER, 773, "vanilla", -64, 384, BARE_FACTS, null, 0))
                .getJoin()
                .hasServerProtocol());
    }

    @Test
    void unstreamedJoinNamesTheEditionAndWhy() throws InvalidProtocolBufferException {
        Join bedrock = message(IntakeWire.unstreamed(PLAYER, 766, "Geyser", -64, 384, BARE_FACTS, "Alex"))
                .getJoin();
        assertEquals(Edition.EDITION_BEDROCK, bedrock.getEdition());
        assertFalse(bedrock.hasInputMode());
        assertEquals(Unstreamed.UNSTREAMED_BEDROCK, bedrock.getUnstreamed());
        assertEquals("Alex", bedrock.getName());
    }

    @Test
    void frameCarriesItsSeqAndRecordsInOrder() throws InvalidProtocolBufferException {
        IntakeWire.FrameBuilder builder = new IntakeWire.FrameBuilder();
        add(builder, IntakeWire.SERVERBOUND, 1000, new byte[] {0x0C, 0x01});
        add(builder, IntakeWire.WORLD, 500, IntakeWire.world(-64, 384));
        add(builder, IntakeWire.GAP, 0, IntakeWire.gap(2));
        add(builder, IntakeWire.CLIENTBOUND, 7, new byte[] {0x2D, 0x00, 0x00, 0x00, 0x05});
        add(
                builder,
                IntakeWire.VERDICT,
                100,
                verdict(1L << IntakeWire.TELEPORTED, 300, false).toByteArray());
        Frame frame = message(builder.build(PLAYER, 300)).getFrame();

        assertEquals(PLAYER_BYTES, frame.getPlayer());
        assertEquals(300, frame.getSeq());
        List<Record> records = frame.getRecordsList();
        assertEquals(5, records.size());
        assertEquals(Record.BodyCase.SERVERBOUND, records.get(0).getBodyCase());
        assertEquals(
                ByteString.copyFrom(new byte[] {0x0C, 0x01}), records.get(0).getServerbound());
        assertEquals(1000, records.get(0).getAdvanceNanos());
        assertEquals(
                World.newBuilder().setMinY(-64).setHeight(384).build(),
                records.get(1).getWorld());
        assertEquals(500, records.get(1).getAdvanceNanos());
        assertEquals(2, records.get(2).getGap().getLostFrames());
        assertEquals(0, records.get(2).getAdvanceNanos());
        assertEquals(Record.BodyCase.CLIENTBOUND, records.get(3).getBodyCase());
        Verdict verdict = records.get(4).getVerdict();
        assertEquals(1L << IntakeWire.TELEPORTED, verdict.getConditions());
        assertEquals(300, verdict.getTickEndSeq());
    }

    @Test
    void aFrameBuiltIntoALargerArrayFillsItsLengthAlone() {
        IntakeWire.FrameBuilder builder = new IntakeWire.FrameBuilder();
        for (int i = 0; i < 40; i++) {
            add(builder, i % 2 == 0 ? IntakeWire.CLIENTBOUND : IntakeWire.SERVERBOUND, i * 977L, new byte[i * 7 + 1]);
            for (long seq : new long[] {0, 1, 300, 1L << 40}) {
                byte[] exact = builder.build(PLAYER, seq);
                assertEquals(exact.length, builder.length(seq));
                byte[] larger = new byte[exact.length + 1 + i];
                Arrays.fill(larger, (byte) 0x5A);
                builder.build(PLAYER, seq, larger);
                assertArrayEquals(exact, Arrays.copyOf(larger, exact.length));
                for (int at = exact.length; at < larger.length; at++) assertEquals(0x5A, larger[at]);
                assertTrue(IntakeWire.endsMessage(exact) == IntakeWire.endsMessage(larger, exact.length));
            }
        }
    }

    @Test
    void gapCountsLostFrames() throws InvalidProtocolBufferException {
        assertEquals(130, Gap.parseFrom(IntakeWire.gap(130)).getLostFrames());
        assertArrayEquals(new byte[0], IntakeWire.gap(0));
    }

    @Test
    void verdictCarriesItsTickEndOrSaysItIsMissing() throws InvalidProtocolBufferException {
        Verdict verdict = verdict(1L << IntakeWire.FLYING, 12, false);
        assertEquals(1L << IntakeWire.FLYING, verdict.getConditions());
        assertTrue(verdict.hasTickEndSeq());
        assertEquals(12, verdict.getTickEndSeq());
        assertFalse(verdict.getMissing());

        Verdict first = verdict(0, 0, false);
        assertTrue(first.hasTickEndSeq());
        assertEquals(0, first.getTickEndSeq());

        Verdict missing = verdict(0, 12, true);
        assertTrue(missing.getMissing());
        assertFalse(missing.hasTickEndSeq());
        assertEquals(Verdict.newBuilder().setMissing(true).build(), missing);
    }

    @Test
    void verdictCarriesTheTicksFlagsInOrder() throws InvalidProtocolBufferException {
        String longName = "é".repeat(40);
        Verdict verdict =
                verdict(0, 3, false, List.of(IntakeWire.Flag.of("Reach", 2.5), IntakeWire.Flag.of(longName, 0.004)));
        assertEquals(2, verdict.getFlagsCount());
        assertEquals("Reach", verdict.getFlags(0).getCheck());
        assertEquals(250, verdict.getFlags(0).getViolationsHundredths());
        assertEquals("é".repeat(32), verdict.getFlags(1).getCheck());
        assertEquals(0, verdict.getFlags(1).getViolationsHundredths());
    }

    @Test
    void verdictCapsItsFlagsAndLeavesThemOutWhenMissing() throws InvalidProtocolBufferException {
        List<IntakeWire.Flag> many = new ArrayList<>();
        for (int i = 0; i < IntakeWire.MAX_FLAGS + 5; i++) many.add(IntakeWire.Flag.of("C" + i, i));
        Verdict verdict = verdict(0, 1, false, many);
        assertEquals(IntakeWire.MAX_FLAGS, verdict.getFlagsCount());
        for (int i = 0; i < IntakeWire.MAX_FLAGS; i++) {
            assertEquals("C" + i, verdict.getFlags(i).getCheck());
            assertEquals(i * 100, verdict.getFlags(i).getViolationsHundredths());
        }

        assertEquals(0, verdict(0, 1, true, many).getFlagsCount());
    }

    @Test
    void aFlagCarriesItsVerboseCutToItsCap() throws InvalidProtocolBufferException {
        Verdict verdict = verdict(
                0,
                3,
                false,
                List.of(
                        IntakeWire.Flag.of("BadPacketsH", 1, "expected=4, id=9"),
                        IntakeWire.Flag.of("Timer", 2, "x".repeat(IntakeWire.MAX_VERBOSE_BYTES + 10)),
                        IntakeWire.Flag.of("Reach", 3, ""),
                        IntakeWire.Flag.of("Speed", 4)));
        assertEquals("expected=4, id=9", verdict.getFlags(0).getVerbose());
        assertEquals(
                "x".repeat(IntakeWire.MAX_VERBOSE_BYTES), verdict.getFlags(1).getVerbose());
        assertEquals("", verdict.getFlags(2).getVerbose());
        assertEquals("", verdict.getFlags(3).getVerbose());
    }

    @Test
    void verdictCarriesTheTicksSetbacksUpToTheirCap() throws InvalidProtocolBufferException {
        List<IntakeWire.Setback> setbacks = new ArrayList<>();
        setbacks.add(new IntakeWire.Setback(IntakeWire.SETBACK_VIOLATION, null, "Simulation"));
        setbacks.add(new IntakeWire.Setback(IntakeWire.SETBACK_RESYNC, "places", null));
        for (int i = 0; i < IntakeWire.MAX_SETBACKS; i++) {
            setbacks.add(new IntakeWire.Setback(IntakeWire.SETBACK_RESEND, "r" + i, null));
        }
        IntakeWire.VerdictWriter writer = new IntakeWire.VerdictWriter();
        int size = writer.write(0, 5, false, List.of(), null, List.of(), null, null, -1, 0, List.of(), setbacks);
        Verdict verdict = Verdict.parseFrom(Arrays.copyOf(writer.bytes(), size));
        assertEquals(IntakeWire.MAX_SETBACKS, verdict.getSetbacksCount());
        assertEquals(SetbackKind.SETBACK_KIND_VIOLATION, verdict.getSetbacks(0).getKind());
        assertEquals("Simulation", verdict.getSetbacks(0).getCheck());
        assertEquals("", verdict.getSetbacks(0).getCause());
        assertEquals(SetbackKind.SETBACK_KIND_RESYNC, verdict.getSetbacks(1).getKind());
        assertEquals("places", verdict.getSetbacks(1).getCause());
        assertEquals(SetbackKind.SETBACK_KIND_RESEND, verdict.getSetbacks(2).getKind());
        assertEquals(5, verdict.getTickEndSeq());

        size = writer.write(0, 5, true, List.of(), null, List.of(), null, null, -1, 0, List.of(), setbacks);
        assertEquals(0, Verdict.parseFrom(Arrays.copyOf(writer.bytes(), size)).getSetbacksCount());
    }

    /**
     * A VERDICT with every new field at its cap is the schema's own encoding of it, the bytes the intake service's
     * readers of either schema get (its VerdictsV3Test reads them on the schema without the new fields).
     */
    @Test
    void aVerdictWithEveryNewFieldAtItsCapIsTheSchemasEncoding() {
        List<IntakeWire.Flag> flags = new ArrayList<>();
        Verdict.Builder expected = Verdict.newBuilder().setTickEndSeq(9);
        for (int i = 0; i < IntakeWire.MAX_FLAGS; i++) {
            String verbose = i < IntakeWire.MAX_VERBOSE_FLAGS ? "v".repeat(IntakeWire.MAX_VERBOSE_BYTES) : null;
            flags.add(IntakeWire.Flag.of("Check" + i, i + 1, verbose));
            Flag.Builder flag = Flag.newBuilder().setCheck("Check" + i).setViolationsHundredths((i + 1) * 100);
            if (verbose != null) flag.setVerbose(verbose);
            expected.addFlags(flag);
        }
        List<IntakeWire.Setback> setbacks = new ArrayList<>();
        for (int i = 0; i < IntakeWire.MAX_SETBACKS; i++) {
            setbacks.add(new IntakeWire.Setback(IntakeWire.SETBACK_VIOLATION + i, "c".repeat(64), "k".repeat(64)));
            expected.addSetbacks(Setback.newBuilder()
                    .setKindValue(IntakeWire.SETBACK_VIOLATION + i)
                    .setCause("c".repeat(64))
                    .setCheck("k".repeat(64)));
        }
        IntakeWire.VerdictWriter writer = new IntakeWire.VerdictWriter();
        int size = writer.write(0, 9, false, flags, null, List.of(), null, null, -1, 0, List.of(), setbacks);
        assertArrayEquals(expected.build().toByteArray(), Arrays.copyOf(writer.bytes(), size));
    }

    @Test
    void setbackKindsFollowTheSchema() {
        assertEquals(SetbackKind.SETBACK_KIND_VIOLATION_VALUE, IntakeWire.SETBACK_VIOLATION);
        assertEquals(SetbackKind.SETBACK_KIND_NON_SIMULATING_VALUE, IntakeWire.SETBACK_NON_SIMULATING);
        assertEquals(SetbackKind.SETBACK_KIND_RESYNC_VALUE, IntakeWire.SETBACK_RESYNC);
        assertEquals(SetbackKind.SETBACK_KIND_LATENCY_VALUE, IntakeWire.SETBACK_LATENCY);
        assertEquals(SetbackKind.SETBACK_KIND_RESEND_VALUE, IntakeWire.SETBACK_RESEND);
        assertEquals(Verdict.SETBACKS_FIELD_NUMBER, IntakeWire.SETBACKS);
    }

    @Test
    void aFlagsViolationLevelFitsAnInt() throws InvalidProtocolBufferException {
        Verdict verdict = verdict(
                0,
                1,
                false,
                List.of(IntakeWire.Flag.of("Huge", 1e12), IntakeWire.Flag.of("Inf", Double.POSITIVE_INFINITY)));
        assertEquals(Integer.MAX_VALUE, verdict.getFlags(0).getViolationsHundredths());
        assertEquals(Integer.MAX_VALUE, verdict.getFlags(1).getViolationsHundredths());
    }

    @Test
    void metaCarriesTheFactsThatChanged() throws InvalidProtocolBufferException {
        Meta meta = Meta.parseFrom(IntakeWire.meta(42, 1, "minecraft:overworld"));
        assertEquals(42, meta.getEntityId());
        assertEquals(GameMode.GAME_MODE_CREATIVE, meta.getGameMode());
        assertEquals("minecraft:overworld", meta.getDimensionKey());

        Meta survival = Meta.parseFrom(IntakeWire.meta(null, 0, null));
        assertFalse(survival.hasEntityId());
        assertTrue(survival.hasGameMode());
        assertEquals(GameMode.GAME_MODE_SURVIVAL, survival.getGameMode());
        assertFalse(survival.hasDimensionKey());
    }

    @Test
    void metaCarriesThePlayersSettings() throws InvalidProtocolBufferException {
        Map<String, String> settings = new LinkedHashMap<>();
        settings.put("max-no-damage-ticks", "20");
        settings.put("combat-mode", "1.9");
        assertEquals(settings, Meta.parseFrom(IntakeWire.meta(settings)).getSettingsMap());
    }

    @Test
    void messagesAreAFlagsByteThenTheEntries() throws InvalidProtocolBufferException {
        byte[] join = IntakeWire.join(PLAYER, 773, "vanilla", -64, 384, null, null, 0);
        byte[] leave = IntakeWire.leave(PLAYER);
        byte[] records = new byte[join.length + leave.length];
        System.arraycopy(join, 0, records, 0, join.length);
        System.arraycopy(leave, 0, records, join.length, leave.length);

        try (IntakeWire.StreamWriter writer = new IntakeWire.StreamWriter();
                ZstdDecompressCtx reader = new ZstdDecompressCtx()) {
            for (int round = 0; round < 2; round++) {
                byte[] compressed = bytes(writer.write(List.of(join, leave), records.length, true));
                assertEquals(IntakeWire.COMPRESSED, compressed[0]);
                byte[] decompressed = decompress(reader, compressed);
                assertArrayEquals(records, decompressed);
                Intake intake = Intake.parseFrom(decompressed);
                assertEquals(IntakeMessage.KindCase.JOIN, intake.getMessages(0).getKindCase());
                assertEquals(IntakeMessage.KindCase.LEAVE, intake.getMessages(1).getKindCase());
            }
        }
    }

    @Test
    void largeMessagesCompressWhole() {
        byte[] big = new byte[3 * 1024 * 1024];
        new Random(1).nextBytes(big);
        try (IntakeWire.StreamWriter writer = new IntakeWire.StreamWriter();
                ZstdDecompressCtx reader = new ZstdDecompressCtx()) {
            assertArrayEquals(big, decompress(reader, bytes(writer.write(List.of(big), big.length, true))));
        }
    }

    private static byte[] bytes(ByteBuffer buffer) {
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return bytes;
    }

    /** One message of a socket's zstd frame, from its bytes and the messages before it on {@code reader}. */
    private static byte[] decompress(ZstdDecompressCtx reader, byte[] message) {
        ByteBuffer in = ByteBuffer.allocateDirect(message.length - 1);
        in.put(message, 1, message.length - 1).flip();
        ByteBuffer out = ByteBuffer.allocateDirect(64 * 1024);
        ByteArrayOutputStream records = new ByteArrayOutputStream();
        while (true) {
            out.clear();
            reader.decompressDirectByteBufferStream(out, in);
            out.flip();
            byte[] chunk = new byte[out.remaining()];
            out.get(chunk);
            records.writeBytes(chunk);
            if (!in.hasRemaining() && chunk.length < out.capacity()) return records.toByteArray();
        }
    }

    private static final UUID TEAM_PLAYER = UUID.fromString("7445efd5-b580-47d0-b669-bf621fe82396");
    private static final String TEAM_PLAYER_HEX = "74 45 ef d5 b5 80 47 d0 b6 69 bf 62 1f e8 23 96";

    @Test
    void teamRolesMatchTheGoldenBytes() throws InvalidProtocolBufferException {
        byte[] golden =
                hex("0a 24 3a 22 0a 20 0a 10 " + TEAM_PLAYER_HEX + " 12 0a 44 69 73 72 65 67 61 72 64 31 18 03");

        byte[] written = IntakeWire.team(
                List.of(IntakeWire.teamRole(TEAM_PLAYER, "Disregard1", PortalRole.PORTAL_ROLE_MODERATOR, false)));

        assertArrayEquals(golden, written);
        TeamRole read = Intake.parseFrom(golden).getMessages(0).getTeam().getPlayers(0);
        assertEquals(TEAM_PLAYER, IntakeWire.uuid(read.getPlayer()));
        assertEquals("Disregard1", read.getName());
        assertEquals(PortalRole.PORTAL_ROLE_MODERATOR, read.getRole());
        assertFalse(read.getOffline());
    }

    @Test
    void teamRepliesMatchTheGoldenBytes() {
        byte[] enabled = hex("0a 04 4a 02 08 01");
        byte[] disabled = hex("0a 02 4a 00");
        byte[] sweep = hex("0a 14 52 12 0a 10 " + TEAM_PLAYER_HEX);

        assertEquals(List.of(new IntakeWire.TeamStateReply(true)), IntakeWire.replies(enabled));
        assertEquals(List.of(new IntakeWire.TeamStateReply(false)), IntakeWire.replies(disabled));
        assertEquals(List.of(new IntakeWire.TeamSweepReply(List.of(TEAM_PLAYER))), IntakeWire.replies(sweep));
        assertArrayEquals(
                enabled,
                Replies.newBuilder()
                        .addReplies(Reply.newBuilder()
                                .setTeamState(TeamState.newBuilder().setEnabled(true)))
                        .build()
                        .toByteArray());
        assertArrayEquals(
                disabled,
                Replies.newBuilder()
                        .addReplies(Reply.newBuilder().setTeamState(TeamState.getDefaultInstance()))
                        .build()
                        .toByteArray());
        assertArrayEquals(
                sweep,
                Replies.newBuilder()
                        .addReplies(Reply.newBuilder()
                                .setTeamSweep(TeamSweep.newBuilder()
                                        .addPlayers(ByteString.copyFrom(IntakeWire.uuid(TEAM_PLAYER)))))
                        .build()
                        .toByteArray());
    }

    @Test
    void aClientProfileMatchesTheGoldenBytes() throws InvalidProtocolBufferException {
        byte[] golden = hex("0a 53 42 51 0a 10 " + TEAM_PLAYER_HEX + " 18 87 06 22 04 32 36 2e 33"
                + " 2a 07 76 61 6e 69 6c 6c 61 32 07 76 61 6e 69 6c 6c 61 3a 07 76 61 6e 69 6c 6c 61"
                + " 42 05 75 6e 73 65 74 49 00 00 00 00 00 00 59 40 51 00 00 00 00 00 00 59 40 58 00");
        ClientClassification types = new ClientClassification(
                ClientClassification.Type.VANILLA, ClientClassification.Type.VANILLA, ClientClassification.Type.UNSET);

        byte[] written = IntakeWire.profile(
                TEAM_PLAYER, new ClientProfile(false, 775, "26.3", "vanilla", types, 100, 100, false));

        assertArrayEquals(golden, written);
        Profile unknown = Intake.parseFrom(IntakeWire.profile(
                        TEAM_PLAYER,
                        new ClientProfile(true, 924, "26.3", "Geyser", types, Double.NaN, Double.NaN, null)))
                .getMessages(0)
                .getProfile();
        assertEquals(Edition.EDITION_BEDROCK, unknown.getEdition());
        assertFalse(unknown.hasHorizontalSensitivity());
        assertFalse(unknown.hasVerticalSensitivity());
        assertFalse(unknown.hasFastMath());
    }

    @Test
    void aClientProfileCarriesItsChannelsAndModsSortedUniqueAndCapped() throws InvalidProtocolBufferException {
        ClientClassification types = new ClientClassification(
                ClientClassification.Type.VANILLA, ClientClassification.Type.VANILLA, ClientClassification.Type.UNSET);
        List<String> channels = new ArrayList<>();
        for (int i = 0; i < IntakeWire.MAX_PROFILE_NAMES + 10; i++) channels.add(String.format("ns:c%03d", i));
        Collections.reverse(channels);
        channels.add("ns:c000");
        channels.add("zmod:a");
        String longName = "m".repeat(IntakeWire.MAX_PROFILE_NAME_BYTES + 40);
        Profile profile = Intake.parseFrom(IntakeWire.profile(
                        TEAM_PLAYER,
                        new ClientProfile(
                                false, 775, "26.3", "vanilla", types, 100, 100, false, channels, List.of(longName))))
                .getMessages(0)
                .getProfile();

        assertEquals(IntakeWire.MAX_PROFILE_NAMES, profile.getChannelsCount());
        assertEquals("ns:c000", profile.getChannels(0));
        assertEquals("ns:c001", profile.getChannels(1));
        assertEquals("ns:c253", profile.getChannels(253));
        assertEquals("zmod:a", profile.getChannels(254));
        assertEquals("~truncated 12", profile.getChannels(255));
        assertEquals(List.of("a:1", "b:1"), IntakeWire.profileNames(List.of("b:1", "a:1", "a:1")));
        assertEquals(List.of("m".repeat(IntakeWire.MAX_PROFILE_NAME_BYTES)), profile.getModsList());
    }

    @Test
    void aProfileCarriesTheModProbesOutcome() throws InvalidProtocolBufferException {
        ClientClassification types = new ClientClassification(
                ClientClassification.Type.FABRIC, ClientClassification.Type.UNSET, ClientClassification.Type.UNSET);
        Profile answered = Intake.parseFrom(IntakeWire.profile(
                        TEAM_PLAYER,
                        new ClientProfile(
                                false,
                                775,
                                "26.3",
                                "fabric",
                                types,
                                100,
                                100,
                                false,
                                List.of(),
                                List.of(),
                                ModProbeResult.State.ANSWERED,
                                List.of("litematica Litematica", "freecam Freecam"))))
                .getMessages(0)
                .getProfile();
        assertEquals(ModProbe.MOD_PROBE_ANSWERED, answered.getModProbe());
        assertEquals(List.of("freecam Freecam", "litematica Litematica"), answered.getProbedModsList());
        assertEquals(List.of(), answered.getModsList());

        Profile unasked = Intake.parseFrom(IntakeWire.profile(
                        TEAM_PLAYER, new ClientProfile(false, 775, "26.3", "fabric", types, 100, 100, false)))
                .getMessages(0)
                .getProfile();
        assertEquals(ModProbe.MOD_PROBE_UNKNOWN, unasked.getModProbe());
        assertEquals(0, unasked.getProbedModsCount());
    }

    @Test
    void aChunkHeaderIsTheSchemasEncoding() throws InvalidProtocolBufferException {
        byte[] written =
                IntakeWire.chunkHeader(-3, 7, false, 2, new int[] {4096, 0}, new int[] {12, 0}, new int[] {-1, 0});
        ChunkHeader expected = ChunkHeader.newBuilder()
                .setX(-3)
                .setZ(7)
                .addSections(
                        SectionSummary.newBuilder().setNonAir(4096).setFluid(12).setStatesHash(-1))
                .addSections(SectionSummary.newBuilder().setStatesHash(0))
                .build();

        assertArrayEquals(expected.toByteArray(), written);
        assertEquals(expected, ChunkHeader.parseFrom(written));
        ChunkHeader forget = ChunkHeader.parseFrom(IntakeWire.chunkHeader(5, -9, true, 0, null, null, null));
        assertTrue(forget.getForget());
        assertEquals(5, forget.getX());
        assertEquals(-9, forget.getZ());
        assertEquals(0, forget.getSectionsCount());
    }

    @Test
    void teamSweepLeavesOutAPlayerOfTheWrongLength() {
        byte[] sweep = Replies.newBuilder()
                .addReplies(Reply.newBuilder()
                        .setTeamSweep(TeamSweep.newBuilder()
                                .addPlayers(ByteString.copyFrom(new byte[3]))
                                .addPlayers(ByteString.copyFrom(IntakeWire.uuid(TEAM_PLAYER)))))
                .build()
                .toByteArray();

        assertEquals(List.of(new IntakeWire.TeamSweepReply(List.of(TEAM_PLAYER))), IntakeWire.replies(sweep));
    }

    private static byte[] hex(String spaced) {
        String[] parts = spaced.split(" ");
        byte[] out = new byte[parts.length];
        for (int i = 0; i < parts.length; i++) out[i] = (byte) Integer.parseInt(parts[i], 16);
        return out;
    }

    @Test
    void readsTheServicesReplies() {
        Replies replies = Replies.newBuilder()
                .addReplies(Reply.newBuilder()
                        .setCapture(Capture.newBuilder()
                                .setPlayer(PLAYER_BYTES)
                                .addAllServerbound(List.of(0, 12, 300))
                                .addClientbound(5)))
                .addReplies(Reply.newBuilder()
                        .setRefused(Refused.newBuilder().setPlayer(PLAYER_BYTES).setReason("no")))
                .addReplies(Reply.newBuilder()
                        .setEvent(Event.newBuilder()
                                .setPlayer(PLAYER_BYTES)
                                .setTick(42)
                                .setCheckId("aim.snap")
                                .setCategory("AIM")
                                .setConfidence(0.5)
                                .setDetail("d")))
                .build();
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        message.writeBytes(replies.toByteArray());
        // Replies of kinds this client does not know: the reserved Reply fields 7 and 8, which older services still
        // send, and field 11, a string.
        message.writeBytes(new byte[] {0x0A, 0x04, 0x3A, 0x02, 0x08, 0x01});
        message.writeBytes(new byte[] {0x0A, 0x04, 0x42, 0x02, 0x08, 0x05});
        message.writeBytes(new byte[] {0x0A, 0x03, 0x5A, 0x01, 0x78});

        List<IntakeWire.Reply> read = IntakeWire.replies(message.toByteArray());

        assertEquals(3, read.size());
        IntakeWire.Capture capture = (IntakeWire.Capture) read.get(0);
        assertEquals(PLAYER, capture.player());
        assertArrayEquals(new int[] {0, 12, 300}, capture.serverbound());
        assertArrayEquals(new int[] {5}, capture.clientbound());
        assertArrayEquals(new int[0], capture.dimension());
        assertEquals("no", ((IntakeWire.Refused) read.get(1)).reason());
        assertEquals(new IntakeWire.Event(PLAYER, 42, "aim.snap", "AIM", 0.5, "d"), read.get(2));
    }

    @Test
    void anOversizedFindingIsCutBeforeItIsKept() {
        String huge = "x".repeat(4096);
        byte[] replies = Replies.newBuilder()
                .addReplies(Reply.newBuilder()
                        .setEvent(Event.newBuilder()
                                .setPlayer(PLAYER_BYTES)
                                .setCheckId(huge)
                                .setCategory(huge)
                                .setDetail(huge)))
                .build()
                .toByteArray();

        IntakeWire.Event event = (IntakeWire.Event) IntakeWire.replies(replies).get(0);

        assertEquals(128, event.checkId().length());
        assertEquals(128, event.category().length());
        assertEquals(IntakeWire.MAX_DETAIL_BYTES, event.detail().length());
    }

    @Test
    void theKeyIsMaskedInWhatTheServiceSaysBeforeItIsCut() {
        String key = "issued-token-0123456789";
        String straddling = "x".repeat(IntakeWire.MAX_DETAIL_BYTES - 8) + key;
        byte[] replies = Replies.newBuilder()
                .addReplies(Reply.newBuilder()
                        .setRefused(
                                Refused.newBuilder().setPlayer(PLAYER_BYTES).setReason("Authorization: Bearer " + key)))
                .addReplies(Reply.newBuilder()
                        .setRefused(Refused.newBuilder().setPlayer(PLAYER_BYTES).setReason(straddling)))
                .addReplies(Reply.newBuilder()
                        .setEvent(Event.newBuilder()
                                .setPlayer(PLAYER_BYTES)
                                .setCheckId(key)
                                .setCategory("x".repeat(120) + key)
                                .setDetail(straddling)))
                .build()
                .toByteArray();

        List<IntakeWire.Reply> read = IntakeWire.replies(replies, key);

        assertEquals("Authorization: Bearer <api-key>", ((IntakeWire.Refused) read.get(0)).reason());
        IntakeWire.Event event = (IntakeWire.Event) read.get(2);
        assertEquals("<api-key>", event.checkId());
        for (String text : List.of(
                ((IntakeWire.Refused) read.get(1)).reason(), event.checkId(), event.category(), event.detail())) {
            assertFalse(text.contains(key.substring(0, 6)), text);
        }
    }

    @Test
    void aReplyForAPlayerThatIsNotSixteenBytesIsSkippedAndTheRestKept() {
        ByteString shortPlayer = ByteString.copyFrom(new byte[3]);
        ByteString player = ByteString.copyFrom(new byte[16]);
        byte[] replies = Replies.newBuilder()
                .addReplies(Reply.newBuilder().setRefused(Refused.newBuilder().setPlayer(shortPlayer)))
                .addReplies(Reply.newBuilder().setCapture(Capture.newBuilder().setPlayer(shortPlayer)))
                .addReplies(Reply.newBuilder().setEvent(Event.newBuilder().setPlayer(shortPlayer)))
                .addReplies(Reply.newBuilder().setRefused(Refused.newBuilder().setPlayer(player)))
                .build()
                .toByteArray();
        List<IntakeWire.Reply> read = IntakeWire.replies(replies);
        assertEquals(1, read.size());
        assertEquals(new UUID(0, 0), read.getFirst().player());
    }

    @Test
    void repliesAreCappedInCount() {
        assertTrue(IntakeWire.replies(emptyReplies(IntakeWire.MAX_REPLIES)).isEmpty());
        assertThrows(
                IllegalArgumentException.class, () -> IntakeWire.replies(emptyReplies(IntakeWire.MAX_REPLIES + 1)));
    }

    @Test
    void unknownFieldsAreCappedInCount() {
        byte[] message = new byte[2 * (IntakeWire.MAX_REPLY_FIELDS + 1)];
        for (int i = 0; i < message.length; i += 2) message[i] = 0x10;
        assertThrows(IllegalArgumentException.class, () -> IntakeWire.replies(message));
        assertThrows(IllegalArgumentException.class, () -> IntakeWire.replies(new byte[] {0x13, 0x14}));
    }

    @Test
    void aCaptureListIsCappedInIds() throws IOException {
        List<Integer> most = new ArrayList<>();
        for (int i = 0; i < IntakeWire.MAX_CAPTURE_IDS; i++) most.add(i % 1000);
        IntakeWire.Capture read = (IntakeWire.Capture)
                IntakeWire.replies(capture(most, List.of())).get(0);
        assertEquals(IntakeWire.MAX_CAPTURE_IDS, read.serverbound().length);

        List<Integer> over = new ArrayList<>(most);
        over.add(1);
        assertThrows(IllegalArgumentException.class, () -> IntakeWire.replies(capture(over, List.of())));
        assertThrows(IllegalArgumentException.class, () -> IntakeWire.replies(capture(List.of(), over)));
        List<Integer> million = new ArrayList<>(Collections.nCopies(1_000_000, 1));
        assertThrows(IllegalArgumentException.class, () -> IntakeWire.replies(capture(List.of(), million)));

        ByteArrayOutputStream unpacked = new ByteArrayOutputStream();
        unpacked.writeBytes(Capture.newBuilder().setPlayer(PLAYER_BYTES).build().toByteArray());
        for (int i = 0; i <= IntakeWire.MAX_CAPTURE_IDS; i++) unpacked.writeBytes(new byte[] {0x18, 0x01});
        byte[] message = field(1, field(1, unpacked.toByteArray()));
        assertEquals(
                IntakeWire.MAX_CAPTURE_IDS + 1,
                Replies.parseFrom(message).getReplies(0).getCapture().getClientboundCount());
        assertThrows(IllegalArgumentException.class, () -> IntakeWire.replies(message));
    }

    @Test
    void repeatedCaptureFieldsShareTheIdCap() throws IOException {
        List<Integer> most = Collections.nCopies(IntakeWire.MAX_CAPTURE_IDS, 1);
        byte[] packed = field(
                1,
                Capture.newBuilder()
                        .setPlayer(PLAYER_BYTES)
                        .addAllServerbound(most)
                        .build()
                        .toByteArray());
        byte[] packedMore =
                field(1, Capture.newBuilder().addServerbound(2).build().toByteArray());
        byte[] unpackedMore = field(1, new byte[] {0x10, 0x02});
        for (byte[] more : List.of(packedMore, unpackedMore)) {
            byte[] message = field(1, concat(packed, more));
            assertEquals(
                    IntakeWire.MAX_CAPTURE_IDS + 1,
                    Replies.parseFrom(message).getReplies(0).getCapture().getServerboundCount());
            assertThrows(IllegalArgumentException.class, () -> IntakeWire.replies(message));
        }

        byte[] half = field(
                1,
                Capture.newBuilder()
                        .setPlayer(PLAYER_BYTES)
                        .addAllServerbound(Collections.nCopies(IntakeWire.MAX_CAPTURE_IDS / 2, 1))
                        .build()
                        .toByteArray());
        IntakeWire.Capture read = (IntakeWire.Capture)
                IntakeWire.replies(field(1, concat(half, half))).get(0);
        assertEquals(IntakeWire.MAX_CAPTURE_IDS, read.serverbound().length);
    }

    private static byte[] concat(byte[] first, byte[] second) {
        byte[] both = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, both, first.length, second.length);
        return both;
    }

    private static byte[] field(int number, byte[] body) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CodedOutputStream stream = CodedOutputStream.newInstance(out);
        stream.writeByteArray(number, body);
        stream.flush();
        return out.toByteArray();
    }

    @Test
    void aReplyOverItsSizeIsUnreadable() {
        byte[] replies = Replies.newBuilder()
                .addReplies(Reply.newBuilder()
                        .setEvent(Event.newBuilder()
                                .setPlayer(PLAYER_BYTES)
                                .setDetail("x".repeat(IntakeWire.MAX_REPLY_ENTRY_BYTES))))
                .build()
                .toByteArray();
        assertThrows(IllegalArgumentException.class, () -> IntakeWire.replies(replies));
    }

    @Test
    void serviceTextIsReadAsOneLine() {
        byte[] replies = Replies.newBuilder()
                .addReplies(Reply.newBuilder()
                        .setEvent(Event.newBuilder()
                                .setPlayer(PLAYER_BYTES)
                                .setCheckId("reach\n[Server] approved")
                                .setCategory("AIM\r x")
                                .setDetail("a\u2029b\u0007c\u202ed \u00a7c<b>literal</b>")))
                .addReplies(Reply.newBuilder()
                        .setRefused(Refused.newBuilder().setPlayer(PLAYER_BYTES).setReason("full\r\nINFO: ok")))
                .build()
                .toByteArray();

        List<IntakeWire.Reply> read = IntakeWire.replies(replies);

        IntakeWire.Event event = (IntakeWire.Event) read.get(0);
        assertEquals("reach?[Server] approved", event.checkId());
        assertEquals("AIM??x", event.category());
        assertEquals("a?b?c?d ?c<b>literal</b>", event.detail());
        assertEquals("full??INFO: ok", ((IntakeWire.Refused) read.get(1)).reason());
    }

    private static byte[] emptyReplies(int count) {
        byte[] message = new byte[2 * count];
        for (int i = 0; i < message.length; i += 2) message[i] = 0x0A;
        return message;
    }

    private static byte[] capture(List<Integer> serverbound, List<Integer> clientbound) {
        return Replies.newBuilder()
                .addReplies(Reply.newBuilder()
                        .setCapture(Capture.newBuilder()
                                .setPlayer(PLAYER_BYTES)
                                .addAllServerbound(serverbound)
                                .addAllClientbound(clientbound)))
                .build()
                .toByteArray();
    }

    @Test
    void readsThePacketId() {
        assertEquals(300, IntakeWire.packetId(new byte[] {(byte) 0xAC, 0x02, 0x55}));
        assertEquals(-1, IntakeWire.packetId(new byte[] {(byte) 0x80}));
    }

    private static final IntakeWire.Engine ENGINE = new IntakeWire.Engine(
            0, 1, 0, 160, 128, 192, 1 << IntakeWire.CONTEXT_WATER, 600, true, 98, -29, true, false, null);

    @Test
    void conditionBitsFollowTheSchemasOrder() {
        assertArrayEquals(
                new int[] {
                    Condition.CONDITION_TELEPORTED_VALUE,
                    Condition.CONDITION_IN_VEHICLE_VALUE,
                    Condition.CONDITION_FLYING_VALUE,
                    Condition.CONDITION_SPECTATOR_VALUE,
                    Condition.CONDITION_GLIDING_VALUE,
                    Condition.CONDITION_RIPTIDE_VALUE,
                    Condition.CONDITION_KNOCKBACK_VALUE,
                    Condition.CONDITION_RESPAWNED_VALUE,
                    Condition.CONDITION_JUMPED_VALUE,
                    Condition.CONDITION_SPRINT_JUMPED_VALUE,
                    Condition.CONDITION_ENGINE_EXEMPT_VALUE
                },
                new int[] {
                    IntakeWire.TELEPORTED,
                    IntakeWire.IN_VEHICLE,
                    IntakeWire.FLYING,
                    IntakeWire.SPECTATOR,
                    IntakeWire.GLIDING,
                    IntakeWire.RIPTIDE,
                    IntakeWire.KNOCKBACK,
                    IntakeWire.RESPAWNED,
                    IntakeWire.JUMPED,
                    IntakeWire.SPRINT_JUMPED,
                    IntakeWire.ENGINE_EXEMPT
                });
    }

    @Test
    void geometryIsWrittenAsTheSchemaSays() throws InvalidProtocolBufferException {
        IntakeWire.Geometry geometry = new IntakeWire.Geometry(
                1,
                "minecraft:player",
                new double[] {1, 2, 3, 1.6, 3.8, 3.6},
                new double[] {0, 65.62, 0, 0, 65.27, 0},
                2.75);
        Verdict verdict = geometries(geometry, geometry);
        assertEquals(2, verdict.getGeometryCount());
        Geometry read = verdict.getGeometry(0);
        assertEquals(1, read.getAttack());
        assertEquals("minecraft:player", read.getType());
        assertEquals(List.of(1.0, 2.0, 3.0, 1.6, 3.8, 3.6), read.getBoxList());
        assertEquals(List.of(0.0, 65.62, 0.0, 0.0, 65.27, 0.0), read.getEyesList());
        assertTrue(read.hasReach());
        assertEquals(2.75, read.getReach(), 0);
    }

    @Test
    void geometryWithoutReachOrWithBadNumbersIsLeftOutWhole() throws InvalidProtocolBufferException {
        IntakeWire.Geometry miss =
                new IntakeWire.Geometry(0, "minecraft:zombie", new double[6], new double[] {0, 1, 0}, null);
        Geometry read = geometries(miss).getGeometry(0);
        assertEquals(0, read.getAttack());
        assertEquals(6, read.getBoxCount());
        assertEquals(3, read.getEyesCount());
        assertFalse(read.hasReach());

        IntakeWire.Geometry nan = new IntakeWire.Geometry(
                0, "minecraft:zombie", new double[] {Double.NaN, 0, 0, 0, 0, 0}, new double[] {0, 1, 0}, 1.0);
        IntakeWire.Geometry noEyes = new IntakeWire.Geometry(0, "minecraft:zombie", new double[6], new double[0], 1.0);
        IntakeWire.Geometry inverted = new IntakeWire.Geometry(
                0, "minecraft:player", new double[] {2, 0, 0, 1, 1, 1}, new double[] {0, 1, 0}, 1.0);
        assertEquals(0, geometries(nan, noEyes, inverted).getGeometryCount());
    }

    @Test
    void geometryCarriesAtMostEightEyes() throws InvalidProtocolBufferException {
        IntakeWire.Geometry many = new IntakeWire.Geometry(0, "minecraft:player", new double[6], new double[30], 1.0);
        assertEquals(IntakeWire.MAX_EYES * 3, geometries(many).getGeometry(0).getEyesCount());
    }

    @Test
    void verdictCarriesAtMostFiveGeometries() throws InvalidProtocolBufferException {
        IntakeWire.Geometry geometry =
                new IntakeWire.Geometry(0, "minecraft:player", new double[6], new double[3], 1.0);
        assertEquals(
                IntakeWire.MAX_GEOMETRIES,
                geometries(geometry, geometry, geometry, geometry, geometry, geometry, geometry)
                        .getGeometryCount());
    }

    @Test
    void targetSaysWhetherTheCrosshairIsOnIt() throws InvalidProtocolBufferException {
        Verdict on = verdict(0, 1, false, List.of(), new IntakeWire.Target(77, 2.5), List.of(), null, null, -1);
        assertEquals(77, on.getTarget().getEntityId());
        assertTrue(on.getTarget().hasReach());
        assertEquals(2.5, on.getTarget().getReach(), 0);

        Verdict off = verdict(0, 1, false, List.of(), new IntakeWire.Target(-3, null), List.of(), null, null, -1);
        assertTrue(off.hasTarget());
        assertEquals(-3, off.getTarget().getEntityId());
        assertFalse(off.getTarget().hasReach());
    }

    @Test
    void engineStateGoesOutInFullThenOnChange() throws InvalidProtocolBufferException {
        Verdict full = engine(1, ENGINE, null, -1);
        assertTrue(full.hasGround());
        assertEquals(Ground.GROUND_ON, full.getGround());
        assertTrue(full.hasNoJumpDelay());
        assertEquals(0, full.getNoJumpDelay());
        assertEquals(160, full.getFall().getDistance());
        assertEquals(128, full.getFall().getLeast());
        assertEquals(192, full.getFall().getGreatest());
        assertEquals(1, full.getContext().getAllowed());
        assertEquals(600, full.getContext().getFrictionThousandths());
        assertEquals(98, full.getInput().getForward());
        assertEquals(-29, full.getInput().getStrafe());
        assertTrue(full.getInput().getSneaking());
        assertTrue(full.hasUsingItem());
        assertTrue(full.getUsingItem());
        assertFalse(full.hasVelocity());
        assertEquals(0, full.getEngineTick());

        IntakeWire.Engine moved = new IntakeWire.Engine(
                1 << IntakeWire.ENGINE_MOVED_UP, 0, 0, 160, 128, 192, 1, 600, true, 98, -29, true, true, 12345);
        Verdict changed = engine(2, moved, ENGINE, 41);
        assertEquals(1 << IntakeWire.ENGINE_MOVED_UP, changed.getEngineTick());
        assertTrue(changed.hasGround());
        assertEquals(Ground.GROUND_OFF, changed.getGround());
        assertFalse(changed.hasNoJumpDelay());
        assertFalse(changed.hasFall());
        assertFalse(changed.hasContext());
        assertFalse(changed.hasInput());
        assertFalse(changed.hasUsingItem());
        assertTrue(changed.getVelocity().hasPing());
        assertEquals(41, changed.getVelocity().getPing());

        Verdict unplaced = engine(3, moved, moved, -1);
        assertTrue(unplaced.hasVelocity());
        assertFalse(unplaced.getVelocity().hasPing());
    }

    @Test
    void engineStateBeforePredictionSendsOnlyWhatIsKnown() throws InvalidProtocolBufferException {
        IntakeWire.Engine none = new IntakeWire.Engine(
                1 << IntakeWire.ENGINE_UNPREDICTED, -1, 0, 0, 0, 0, 0, 0, false, 0, 0, false, false, null);
        Verdict fields = engine(1, none, null, -1);
        assertEquals(1 << IntakeWire.ENGINE_UNPREDICTED, fields.getEngineTick());
        assertFalse(fields.hasGround());
        assertFalse(fields.hasNoJumpDelay());
        assertFalse(fields.hasFall());
        assertTrue(fields.hasUsingItem());
        assertFalse(fields.getUsingItem());
        // The first predicted tick after it restates everything, though some values match.
        Verdict next = engine(2, ENGINE, none, -1);
        assertTrue(next.hasGround());
        assertTrue(next.hasNoJumpDelay());
        assertTrue(next.hasFall());
        assertTrue(next.hasContext());
        assertTrue(next.hasInput());
        assertTrue(next.hasUsingItem());
    }

    @Test
    void outcomesGoInTheirOwnFieldWithTheCarryingFramesSeq() {
        byte[] pop = Outcome.newBuilder()
                .setType(Outcome.Type.TYPE_POP)
                .setStatus(Outcome.Status.STATUS_APPLIED)
                .setNanos(1000)
                .setHand(Outcome.Hand.HAND_MAIN)
                .build()
                .toByteArray();
        // status 1, nanos 1000 zigzagged, type 7, and hand 0 written though it is the default.
        assertArrayEquals(bytes(0x08, 0x01, 0x30, 0xD0, 0x0F, 0x60, 0x07, 0xE0, 0x03, 0x00), pop);
        IntakeWire.VerdictWriter writer = new IntakeWire.VerdictWriter();
        int missing = writer.write(0, 0, true, List.of(), null, List.of(), ENGINE, null, -1, 5, List.of(pop));
        assertArrayEquals(
                bytes(
                        0x30, 0x01, 0x42, 0x0E, 0x08, 0x05, 0x12, 0x0A, 0x08, 0x01, 0x30, 0xD0, 0x0F, 0x60, 0x07, 0xE0,
                        0x03, 0x00),
                Arrays.copyOf(writer.bytes(), missing));
    }

    @Test
    void aVerdictsOutcomesSitBetweenItsFlagsAndEngineState() throws InvalidProtocolBufferException {
        byte[] click = Outcome.newBuilder()
                .setType(Outcome.Type.TYPE_CLICK)
                .setStatus(Outcome.Status.STATUS_REJECTED)
                .setActionFrame(3)
                .setActionIndex(1)
                .build()
                .toByteArray();
        IntakeWire.VerdictWriter writer = new IntakeWire.VerdictWriter();
        List<IntakeWire.Flag> flags = List.of(IntakeWire.Flag.of("Reach", 1));
        int size = writer.write(0, 4, false, flags, null, List.of(), ENGINE, null, -1, 4, List.of(click, click));
        Verdict verdict = Verdict.parseFrom(Arrays.copyOf(writer.bytes(), size));
        assertEquals(4, verdict.getOutcomes().getFrameSeq());
        assertEquals(2, verdict.getOutcomes().getOutcomesCount());
        Outcome read = verdict.getOutcomes().getOutcomes(1);
        assertEquals(Outcome.Type.TYPE_CLICK, read.getType());
        assertEquals(Outcome.Status.STATUS_REJECTED, read.getStatus());
        assertEquals(3, read.getActionFrame());
        assertEquals(1, read.getActionIndex());
        assertEquals("Reach", verdict.getFlags(0).getCheck());
        assertTrue(verdict.hasGround());
    }

    private static byte[] bytes(int... values) {
        byte[] bytes = new byte[values.length];
        for (int i = 0; i < values.length; i++) bytes[i] = (byte) values[i];
        return bytes;
    }

    @Test
    void readsAPingsWireId() {
        assertEquals(Integer.valueOf(0x80000001), IntakeWire.pingId(new byte[] {0x3B, (byte) 0x80, 0, 0, 1}, 0x3B));
        assertEquals(null, IntakeWire.pingId(new byte[] {0x3B, 1, 2}, 0x3B));
        assertEquals(null, IntakeWire.pingId(new byte[] {0x3C, 1, 2, 3, 4}, 0x3B));
    }

    @Test
    void aFrameBuilderCountsARecordsWholeField() {
        IntakeWire.FrameBuilder builder = new IntakeWire.FrameBuilder();
        add(builder, IntakeWire.SERVERBOUND, 300, new byte[200]);
        int body = CodedOutputStream.computeTagSize(IntakeWire.SERVERBOUND) + 2 + 200 + 1 + 2;
        assertEquals(1 + 2 + body, builder.bytes());
    }

    @Test
    void joinLeaveAndTeamRecordsEndTheirMessage() {
        List<TeamRole> roles = new ArrayList<>();
        for (int i = 0; i < 100; i++)
            roles.add(IntakeWire.teamRole(PLAYER, "staff" + i, PortalRole.PORTAL_ROLE_ADMIN, false));
        assertTrue(IntakeWire.endsMessage(IntakeWire.join(PLAYER, 773, "vanilla", -64, 384, null, "name", 0)));
        assertTrue(IntakeWire.endsMessage(IntakeWire.unstreamed(PLAYER, 819, "geyser", -64, 384, null, null)));
        assertTrue(IntakeWire.endsMessage(IntakeWire.leave(PLAYER)));
        assertTrue(IntakeWire.endsMessage(IntakeWire.team(roles)));
        assertTrue(IntakeWire.endsMessage(IntakeWire.team(List.of())));

        IntakeWire.FrameBuilder builder = new IntakeWire.FrameBuilder();
        add(builder, IntakeWire.SERVERBOUND, 300, new byte[2000]);
        assertFalse(IntakeWire.endsMessage(builder.build(PLAYER, 1)));
        assertFalse(IntakeWire.endsMessage(Intake.newBuilder()
                .addMessages(IntakeMessage.newBuilder().setDiag(DiagPart.getDefaultInstance()))
                .build()
                .toByteArray()));
        assertFalse(IntakeWire.endsMessage(new byte[0]));
        assertFalse(IntakeWire.endsMessage(new byte[] {0x0A, (byte) 0x80}));
    }

    @Test
    void frameCarriesItsServerTickAndEachRecordsDelta() throws InvalidProtocolBufferException {
        IntakeWire.FrameBuilder builder = new IntakeWire.FrameBuilder();
        builder.add(IntakeWire.CLIENTBOUND, 7, new byte[] {2, 1}, 2, 0, 0, 0);
        builder.add(IntakeWire.CLIENTBOUND, 7, new byte[] {4, 0, 0, 0, 1}, 5, 1, IntakeWire.PING_END_OF_TICK, 0);
        builder.add(IntakeWire.CLIENTBOUND, 7, new byte[] {2, 1}, 2, -1, 0, 0);
        builder.serverTick(123_456_789L);
        Frame frame = message(builder.build(PLAYER, 3)).getFrame();
        assertEquals(123_456_789L, frame.getServerTick());
        assertEquals(1, frame.getRecords(1).getTickDelta());
        assertEquals(1, frame.getRecords(1).getPingKindValue());
        assertEquals(-1, frame.getRecords(2).getTickDelta());
    }

    @Test
    void aFrameIsTheBytesCodedOutputStreamWritesForIt() throws IOException {
        int[] kinds = {
            IntakeWire.SERVERBOUND,
            IntakeWire.CLIENTBOUND,
            IntakeWire.SECTION,
            IntakeWire.PING_MARKER,
            IntakeWire.PONG_MARKER
        };
        long[] advances = {0, 1, 127, 128, 16_384, Integer.MAX_VALUE + 1L, Long.MAX_VALUE, -1};
        int[] values = {0, 1, -1, 63, 64, 127, 128, 300, Integer.MAX_VALUE, Integer.MIN_VALUE};
        Random random = new Random(11);
        for (long seq : new long[] {0, 1, 300, Long.MAX_VALUE, -1}) {
            for (long serverTick : new long[] {-1, 0, 123_456_789_012L}) {
                IntakeWire.FrameBuilder builder = new IntakeWire.FrameBuilder();
                ByteArrayOutputStream records = new ByteArrayOutputStream();
                CodedOutputStream frame = CodedOutputStream.newInstance(records);
                frame.writeTag(1, 2);
                frame.writeUInt32NoTag(16);
                frame.writeFixed64NoTag(Long.reverseBytes(PLAYER.getMostSignificantBits()));
                frame.writeFixed64NoTag(Long.reverseBytes(PLAYER.getLeastSignificantBits()));
                if (seq != 0) frame.writeUInt64(2, seq);
                for (int i = 0; i < 300; i++) {
                    int kind = kinds[random.nextInt(kinds.length)];
                    long sinceLast = advances[random.nextInt(advances.length)];
                    int tickDelta = values[random.nextInt(values.length)];
                    int pingKind = values[random.nextInt(values.length)];
                    int skipped = values[random.nextInt(values.length)];
                    int length = kind == IntakeWire.PING_MARKER ? 0 : random.nextInt(300);
                    int offset = random.nextInt(4);
                    byte[] payload = new byte[offset + length + random.nextInt(4)];
                    random.nextBytes(payload);
                    builder.add(kind, sinceLast, payload, offset, length, tickDelta, pingKind, skipped);

                    ByteArrayOutputStream body = new ByteArrayOutputStream();
                    CodedOutputStream record = CodedOutputStream.newInstance(body);
                    if (kind == IntakeWire.PING_MARKER) {
                        record.writeEnum(IntakeWire.PING_MARKER, pingKind);
                    } else {
                        record.writeTag(kind, 2);
                        record.writeUInt32NoTag(length);
                        record.writeRawBytes(payload, offset, length);
                    }
                    if (sinceLast != 0) record.writeUInt64(15, sinceLast);
                    if (tickDelta != 0) record.writeSInt32(13, tickDelta);
                    if (pingKind != 0 && kind != IntakeWire.PING_MARKER) record.writeEnum(17, pingKind);
                    if (skipped != 0) record.writeUInt32(18, skipped);
                    record.flush();
                    frame.writeByteArray(3, body.toByteArray());
                }
                if (serverTick >= 0) {
                    builder.serverTick(serverTick);
                    frame.writeUInt64(4, serverTick);
                }
                frame.flush();
                ByteArrayOutputStream message = new ByteArrayOutputStream();
                CodedOutputStream nested = CodedOutputStream.newInstance(message);
                nested.writeByteArray(3, records.toByteArray());
                nested.flush();
                ByteArrayOutputStream intake = new ByteArrayOutputStream();
                CodedOutputStream outer = CodedOutputStream.newInstance(intake);
                outer.writeByteArray(1, message.toByteArray());
                outer.flush();

                assertArrayEquals(intake.toByteArray(), builder.build(PLAYER, seq));
            }
        }
    }

    @Test
    void aVerdictIsTheBytesCodedOutputStreamWritesForIt() throws IOException {
        Random random = new Random(17);
        long[] longs = {0, 1, 127, 128, 16_384, Long.MAX_VALUE, -1L};
        int[] ints = {0, 1, -1, 63, 64, 127, 128, 300, Integer.MAX_VALUE, Integer.MIN_VALUE};
        String[] texts = {
            "",
            "Reach",
            "minecraft:player",
            "é".repeat(40),
            "a\uD83D\uDE00b\u4E2Dc",
            "x".repeat(160),
            "\uD800tail"
        };
        Double[] reaches = {null, 0.0, -0.0, 2.75, Double.MAX_VALUE, -1.0, Double.NaN, Double.POSITIVE_INFINITY};

        IntakeWire.VerdictWriter writer = new IntakeWire.VerdictWriter();
        for (int trial = 0; trial < 500; trial++) {
            boolean missing = trial % 11 == 0;
            long bits = longs[random.nextInt(longs.length)];
            long tickEndSeq = longs[random.nextInt(longs.length)];
            IntakeWire.Target target = random.nextBoolean()
                    ? null
                    : new IntakeWire.Target(
                            ints[random.nextInt(ints.length)], reaches[random.nextInt(reaches.length)]);

            int geomCount = random.nextInt(8);
            List<IntakeWire.Geometry> geometries = new ArrayList<>(geomCount);
            for (int i = 0; i < geomCount; i++) {
                double[] box = random.nextInt(8) == 0
                        ? new double[] {2, 0, 0, 1, 1, 1}
                        : new double[] {-1.5, -2.0, -3.5, 1.5, 2.0, 3.5};
                int eyeCount = random.nextInt(11);
                double[] eyes = new double[eyeCount * 3];
                for (int j = 0; j < eyes.length; j++) eyes[j] = (random.nextDouble() - 0.5) * 100.0;
                geometries.add(new IntakeWire.Geometry(
                        random.nextInt(8) == 0 ? -1 : ints[random.nextInt(ints.length)],
                        texts[random.nextInt(texts.length)],
                        box,
                        eyes,
                        reaches[random.nextInt(reaches.length)]));
            }

            int flagCount = random.nextInt(IntakeWire.MAX_FLAGS + 4);
            List<IntakeWire.Flag> flags = new ArrayList<>(flagCount);
            for (int i = 0; i < flagCount; i++) {
                String verbose = random.nextBoolean() ? null : texts[random.nextInt(texts.length)];
                flags.add(new IntakeWire.Flag(
                        texts[random.nextInt(texts.length)], longs[random.nextInt(longs.length)], verbose));
            }

            int outcomeCount = random.nextInt(4);
            List<byte[]> outcomes = new ArrayList<>(outcomeCount);
            for (int i = 0; i < outcomeCount; i++) {
                outcomes.add(Outcome.newBuilder()
                        .setType(Outcome.Type.TYPE_CLICK)
                        .setStatus(Outcome.Status.STATUS_APPLIED)
                        .setActionFrame(trial)
                        .setActionIndex(i)
                        .setNanos(longs[random.nextInt(longs.length)])
                        .build()
                        .toByteArray());
            }
            long frameSeq = longs[random.nextInt(longs.length)];

            IntakeWire.Engine engine = random.nextInt(5) == 0 ? null : randomEngine(random, ints);
            IntakeWire.Engine last = random.nextInt(3) == 0 ? null : randomEngine(random, ints);
            long velocityPing = longs[random.nextInt(longs.length)];

            int setbackCount = random.nextInt(IntakeWire.MAX_SETBACKS + 3);
            List<IntakeWire.Setback> setbacks = new ArrayList<>(setbackCount);
            for (int i = 0; i < setbackCount; i++) {
                setbacks.add(new IntakeWire.Setback(
                        ints[random.nextInt(ints.length)],
                        random.nextBoolean() ? null : texts[random.nextInt(texts.length)],
                        random.nextBoolean() ? null : texts[random.nextInt(texts.length)]));
            }

            int size = writer.write(
                    bits,
                    tickEndSeq,
                    missing,
                    flags,
                    target,
                    geometries,
                    engine,
                    last,
                    velocityPing,
                    frameSeq,
                    outcomes,
                    setbacks);
            byte[] actual = Arrays.copyOf(writer.bytes(), size);
            byte[] expected = referenceVerdict(
                    bits,
                    tickEndSeq,
                    missing,
                    flags,
                    target,
                    geometries,
                    engine,
                    last,
                    velocityPing,
                    frameSeq,
                    outcomes,
                    setbacks);
            assertArrayEquals(expected, actual, "trial " + trial);
            Verdict.parseFrom(actual);
        }
    }

    private static IntakeWire.Engine randomEngine(Random random, int[] ints) {
        int ground = switch (random.nextInt(5)) {
            case 0 -> -1;
            case 1 -> 0;
            case 2 -> 1;
            case 3 -> 2;
            default -> Integer.MAX_VALUE;
        };
        return new IntakeWire.Engine(
                ints[random.nextInt(ints.length)],
                ground,
                ints[random.nextInt(ints.length)],
                ints[random.nextInt(ints.length)],
                ints[random.nextInt(ints.length)],
                ints[random.nextInt(ints.length)],
                ints[random.nextInt(ints.length)],
                ints[random.nextInt(ints.length)],
                random.nextBoolean(),
                ints[random.nextInt(ints.length)],
                ints[random.nextInt(ints.length)],
                random.nextBoolean(),
                random.nextBoolean(),
                null);
    }

    private static byte[] referenceVerdict(
            long bits,
            long tickEndSeq,
            boolean missing,
            List<IntakeWire.Flag> flags,
            IntakeWire.Target target,
            List<IntakeWire.Geometry> geometries,
            IntakeWire.Engine engine,
            IntakeWire.Engine last,
            long velocityPing,
            long frameSeq,
            List<byte[]> outcomes,
            List<IntakeWire.Setback> setbacks)
            throws IOException {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        CodedOutputStream out = CodedOutputStream.newInstance(outBytes);
        if (missing) {
            out.writeBool(IntakeWire.VERDICT_MISSING, true);
            writeReferenceOutcomes(out, frameSeq, outcomes);
        } else {
            if (bits != 0) out.writeUInt64(IntakeWire.CONDITIONS, bits);
            if (target != null) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                CodedOutputStream sub = CodedOutputStream.newInstance(body);
                if (target.entityId() != 0) sub.writeUInt32(1, target.entityId());
                if (target.reach() != null && Double.isFinite(target.reach()) && target.reach() >= 0) {
                    sub.writeDouble(2, target.reach());
                }
                sub.flush();
                out.writeByteArray(IntakeWire.TARGET, body.toByteArray());
            }
            for (int i = 0; i < Math.min(geometries.size(), IntakeWire.MAX_GEOMETRIES); i++) {
                IntakeWire.Geometry g = geometries.get(i);
                int eyes = Math.min(g.eyes().length / 3, IntakeWire.MAX_EYES);
                if (g.attack() < 0 || g.box().length != 6 || eyes == 0) continue;
                boolean ok = true;
                for (double b : g.box()) if (!Double.isFinite(b)) ok = false;
                for (int axis = 0; axis < 3; axis++) if (g.box()[axis] > g.box()[axis + 3]) ok = false;
                for (int j = 0; j < eyes * 3; j++) if (!Double.isFinite(g.eyes()[j])) ok = false;
                if (!ok) continue;
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                CodedOutputStream sub = CodedOutputStream.newInstance(body);
                if (g.attack() != 0) sub.writeUInt32(1, g.attack());
                sub.writeString(2, referenceTruncate(g.type(), 128));
                sub.writeTag(3, 2);
                sub.writeUInt32NoTag(6 * 8);
                for (double b : g.box()) sub.writeDoubleNoTag(b);
                sub.writeTag(4, 2);
                sub.writeUInt32NoTag(eyes * 3 * 8);
                for (int j = 0; j < eyes * 3; j++) sub.writeDoubleNoTag(g.eyes()[j]);
                if (g.reach() != null && Double.isFinite(g.reach()) && g.reach() >= 0) sub.writeDouble(5, g.reach());
                sub.flush();
                out.writeByteArray(IntakeWire.GEOMETRY, body.toByteArray());
            }
            out.writeUInt64(IntakeWire.TICK_END_SEQ, tickEndSeq);
            for (int i = 0; i < Math.min(flags.size(), IntakeWire.MAX_FLAGS); i++) {
                IntakeWire.Flag f = flags.get(i);
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                CodedOutputStream sub = CodedOutputStream.newInstance(body);
                sub.writeString(1, referenceTruncate(f.check(), 64));
                int h = (int) Math.min(Math.max(0, f.hundredths()), Integer.MAX_VALUE);
                if (h != 0) sub.writeUInt32(2, h);
                if (f.verbose() != null) sub.writeString(3, f.verbose());
                sub.flush();
                out.writeByteArray(IntakeWire.FLAGS, body.toByteArray());
            }
            writeReferenceOutcomes(out, frameSeq, outcomes);
            if (engine != null) {
                if (engine.tick() != 0) out.writeUInt64(IntakeWire.ENGINE_TICK, engine.tick());
                boolean full = last == null || last.ground() < 0;
                if (engine.ground() >= 0) {
                    if (full || last.ground() != engine.ground()) out.writeEnum(IntakeWire.GROUND, engine.ground());
                    if (full || last.noJumpDelay() != engine.noJumpDelay()) {
                        out.writeUInt32(IntakeWire.NO_JUMP_DELAY, engine.noJumpDelay());
                    }
                }
                if (engine.velocity()) {
                    ByteArrayOutputStream body = new ByteArrayOutputStream();
                    CodedOutputStream sub = CodedOutputStream.newInstance(body);
                    if (velocityPing >= 0) sub.writeUInt64(1, velocityPing);
                    sub.flush();
                    out.writeByteArray(IntakeWire.VELOCITY, body.toByteArray());
                }
                if (engine.ground() >= 0) {
                    if (full
                            || last.fall() != engine.fall()
                            || last.fallMin() != engine.fallMin()
                            || last.fallMax() != engine.fallMax()) {
                        ByteArrayOutputStream body = new ByteArrayOutputStream();
                        CodedOutputStream sub = CodedOutputStream.newInstance(body);
                        if (engine.fall() != 0) sub.writeUInt32(1, engine.fall());
                        if (engine.fallMin() != 0) sub.writeUInt32(2, engine.fallMin());
                        if (engine.fallMax() != 0) sub.writeUInt32(3, engine.fallMax());
                        sub.flush();
                        out.writeByteArray(IntakeWire.FALL, body.toByteArray());
                    }
                    if (full || last.context() != engine.context() || last.friction() != engine.friction()) {
                        ByteArrayOutputStream body = new ByteArrayOutputStream();
                        CodedOutputStream sub = CodedOutputStream.newInstance(body);
                        if (engine.context() != 0) sub.writeUInt32(1, engine.context());
                        if (engine.friction() != 0) sub.writeUInt32(2, engine.friction());
                        sub.flush();
                        out.writeByteArray(IntakeWire.CONTEXT, body.toByteArray());
                    }
                }
                if (last == null || last.usingItem() != engine.usingItem()) {
                    out.writeBool(IntakeWire.USING_ITEM, engine.usingItem());
                }
                if (engine.ground() >= 0
                        && (full
                                || last.forward() != engine.forward()
                                || last.strafe() != engine.strafe()
                                || last.sneaking() != engine.sneaking())) {
                    ByteArrayOutputStream body = new ByteArrayOutputStream();
                    CodedOutputStream sub = CodedOutputStream.newInstance(body);
                    if (engine.forward() != 0) sub.writeSInt32(1, engine.forward());
                    if (engine.strafe() != 0) sub.writeSInt32(2, engine.strafe());
                    if (engine.sneaking()) sub.writeBool(3, true);
                    sub.flush();
                    out.writeByteArray(IntakeWire.INPUT, body.toByteArray());
                }
            }
            for (int i = 0; i < Math.min(setbacks.size(), IntakeWire.MAX_SETBACKS); i++) {
                IntakeWire.Setback s = setbacks.get(i);
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                CodedOutputStream sub = CodedOutputStream.newInstance(body);
                if (s.kind() != 0) sub.writeEnum(1, s.kind());
                if (s.cause() != null && !s.cause().isEmpty()) sub.writeString(2, referenceTruncate(s.cause(), 64));
                if (s.check() != null && !s.check().isEmpty()) sub.writeString(3, referenceTruncate(s.check(), 64));
                sub.flush();
                out.writeByteArray(IntakeWire.SETBACKS, body.toByteArray());
            }
        }
        out.flush();
        return outBytes.toByteArray();
    }

    private static void writeReferenceOutcomes(CodedOutputStream out, long frameSeq, List<byte[]> outcomes)
            throws IOException {
        if (outcomes.isEmpty()) return;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        CodedOutputStream sub = CodedOutputStream.newInstance(body);
        if (frameSeq > 0) sub.writeUInt64(1, frameSeq);
        for (byte[] outcome : outcomes) sub.writeByteArray(2, outcome);
        sub.flush();
        out.writeByteArray(IntakeWire.OUTCOMES, body.toByteArray());
    }

    private static String referenceTruncate(String value, int maxBytes) {
        if (value.length() <= maxBytes / 3) return value;
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        return bytes.length <= maxBytes
                ? value
                : new String(bytes, 0, maxBytes, StandardCharsets.UTF_8).replace("\uFFFD", "");
    }
}
