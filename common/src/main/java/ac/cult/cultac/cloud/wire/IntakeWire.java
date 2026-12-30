package ac.cult.cultac.cloud.wire;

import ac.cult.cultac.cloud.diag.Cut;
import ac.cult.cultac.cloud.diag.Diagnostics;
import ac.cult.cultac.cloud.diag.Limits;
import ac.cult.cultac.cloud.intake.v3.DiagLimits;
import ac.cult.cultac.cloud.intake.v3.Edition;
import ac.cult.cultac.cloud.intake.v3.Intake;
import ac.cult.cultac.cloud.intake.v3.IntakeMessage;
import ac.cult.cultac.cloud.intake.v3.Join;
import ac.cult.cultac.cloud.intake.v3.Leave;
import ac.cult.cultac.cloud.intake.v3.Meta;
import ac.cult.cultac.cloud.intake.v3.PortalRole;
import ac.cult.cultac.cloud.intake.v3.Profile;
import ac.cult.cultac.cloud.intake.v3.Registry;
import ac.cult.cultac.cloud.intake.v3.Replies;
import ac.cult.cultac.cloud.intake.v3.TeamRole;
import ac.cult.cultac.cloud.intake.v3.TeamRoles;
import ac.cult.cultac.cloud.intake.v3.Unstreamed;
import ac.cult.cultac.player.ClientClassification;
import ac.cult.cultac.player.ClientProfile;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import com.github.luben.zstd.EndDirective;
import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdCompressCtx;
import com.github.luben.zstd.util.Native;
import com.google.protobuf.ByteString;
import com.google.protobuf.CodedInputStream;
import com.google.protobuf.CodedOutputStream;
import com.google.protobuf.WireFormat;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The intake service's protocol 5, whose contract is {@code common/src/main/proto/intake/v3/intake.proto}
 * (the service's schema under this project's package). A socket message is a flags byte, then an {@code Intake}: its
 * {@code IntakeMessage} entries back to back, each written on its own as a queued record. FRAME, its records and
 * VERDICT are written directly into arrays here; JOIN, LEAVE, META and replies use the generated classes.
 */
public final class IntakeWire {
    /**
     * The one protocol CultAC speaks: probe markers, record clocks in microseconds, and a socket's compressed messages as
     * one zstd frame. Terrain goes as section, block and section_gone records read from CultAC's simulation world, never
     * as chunk packets.
     */
    public static final int PROTOCOL_5 = 5;
    /** The client profile version connect offers. */
    public static final int PROFILE_VERSION = 1;
    /** The capture extension connect offers: chunk headers and block updates while watched, channels and mods. */
    public static final int CAPTURE_VERSION = 1;

    /** The message flag: what follows the flags byte is compressed, as the socket's zstd frame. */
    public static final int COMPRESSED = 0x01;

    // Intake.messages, and IntakeMessage's FRAME.
    private static final int MESSAGES = 1;
    private static final int FRAME = 3;
    // Frame's fields.
    private static final int FRAME_PLAYER = 1;
    private static final int FRAME_SEQ = 2;
    private static final int FRAME_RECORDS = 3;
    private static final int FRAME_SERVER_TICK = 4;

    // Record bodies, by field number; each is length-delimited.
    public static final int SERVERBOUND = 1;
    public static final int CLIENTBOUND = 2;
    public static final int WORLD = 3;
    public static final int GAP = 4;
    public static final int VERDICT = 5;
    public static final int META = 6;
    /** Protocol 5: a ping without its id, its body field a varint of its kind, the one body not length-delimited. */
    public static final int PING_MARKER = 8;
    /** Protocol 5: a pong answering the oldest pending ping, without its id: an empty message. */
    public static final int PONG_MARKER = 9;
    /** Protocol 5's server_tick_delta, and a whole pong's pending pings before its own. */
    private static final int TICK_DELTA = 13;

    private static final int SKIPPED_PINGS = 18;
    /** Pings a stream keeps pending at most on protocol 5, past which the oldest is dropped; a wire contract. */
    public static final int MAX_PENDING_PINGS = 256;
    /** Protocol 5: a section of the player's simulation world, one block of a held section, and a section let go. */
    public static final int SECTION = 11;

    public static final int BLOCK = 12;
    public static final int SECTION_GONE = 14;
    /** Capture extension 1: a chunk packet's summary while the player is watched. */
    public static final int CHUNK_HEADER = 20;
    /** Profile names one list carries at most, and the most UTF-8 bytes each keeps. */
    public static final int MAX_PROFILE_NAMES = 256;

    public static final int MAX_PROFILE_NAME_BYTES = 128;
    /** Record's advance_nanos, in microseconds. */
    private static final int ADVANCE_NANOS = 15;

    private static final int PING_KIND = 17;
    /**
     * {@code PingKind}s: CultAC's ping at the end of a server tick, its ping after and before a packet it proves, and
     * one CultAC did not write.
     */
    public static final int PING_END_OF_TICK = CultPlayer.PING_END_OF_TICK;

    public static final int PING_TRAILING = CultPlayer.PING_TRAILING;
    public static final int PING_LEADING = CultPlayer.PING_LEADING;
    public static final int PING_FOREIGN = 4;

    // Verdict's fields.
    public static final int CONDITIONS = 1;
    public static final int TARGET = 2;
    public static final int GEOMETRY = 4;
    public static final int TICK_END_SEQ = 5;
    public static final int VERDICT_MISSING = 6;
    public static final int FLAGS = 7;
    public static final int OUTCOMES = 8;
    public static final int ENGINE_TICK = 9;
    public static final int GROUND = 10;
    public static final int NO_JUMP_DELAY = 11;
    public static final int VELOCITY = 12;
    public static final int FALL = 13;
    public static final int CONTEXT = 14;
    public static final int USING_ITEM = 15;
    public static final int INPUT = 16;
    public static final int SETBACKS = 17;
    // CONDITIONS bits, Condition's order in the schema.
    public static final int TELEPORTED = 0;
    public static final int IN_VEHICLE = 1;
    public static final int FLYING = 2;
    public static final int SPECTATOR = 3;
    public static final int GLIDING = 4;
    public static final int RIPTIDE = 5;
    /** The chosen prediction applied a server velocity (not an explosion). */
    public static final int KNOCKBACK = 6;
    /** CultAC's model of the client replaced its player since the last tick end: a respawn or login. */
    public static final int RESPAWNED = 7;
    /** The chosen prediction jumped. */
    public static final int JUMPED = 8;
    /** The chosen prediction jumped while sprinting. */
    public static final int SPRINT_JUMPED = 9;
    /** Prediction exempted the tick. */
    public static final int ENGINE_EXEMPT = 10;
    // ENGINE_TICK bits, EngineTick's order in the schema.
    /** No prediction was committed this tick; the other engine fields keep their last values. */
    public static final int ENGINE_UNPREDICTED = 0;
    /** Prediction accepted both a jump and a no-jump candidate this tick. */
    public static final int ENGINE_JUMP_AMBIGUOUS = 1;
    /** The accepted movement rose. */
    public static final int ENGINE_MOVED_UP = 2;
    /** The sneak state or pose changed, so the eye height the client picked with is one of two. */
    public static final int ENGINE_EYE_UNCERTAIN = 3;
    // CONTEXT bits, Surrounding's order in the schema, each set when prediction allowed it at the tick's start.
    public static final int CONTEXT_WATER = 0;
    public static final int CONTEXT_LAVA = 1;
    public static final int CONTEXT_CLIMBING = 2;
    public static final int CONTEXT_STUCK = 3;
    public static final int CONTEXT_HONEY_SLIDE = 4;
    public static final int CONTEXT_BUBBLE_COLUMN = 5;
    /** Frames between full restatements of the engine fields sent on change. */
    public static final int KEYFRAME_FRAMES = 600;
    /** GEOMETRY fields one VERDICT carries at most, so it stays within the service's 8 KiB beside flags and outcomes. */
    public static final int MAX_GEOMETRIES = 5;
    /** Most eye positions one GEOMETRY carries. */
    public static final int MAX_EYES = 8;

    private static final int MAX_STRING_BYTES = 128;
    private static final int MAX_KEY_BYTES = 64;
    /** A finding's detail as kept; its check and category keep {@link #MAX_STRING_BYTES}. */
    public static final int MAX_DETAIL_BYTES = 512;
    /** Flags one VERDICT carries at most; later ones in the tick are left out. */
    public static final int MAX_FLAGS = 32;
    /** Flags of one VERDICT that carry their verbose at most, and the most UTF-8 bytes each keeps. */
    public static final int MAX_VERBOSE_FLAGS = 4;

    public static final int MAX_VERBOSE_BYTES = 256;
    /** Setbacks one VERDICT carries at most; later ones in the tick are left out. */
    public static final int MAX_SETBACKS = 4;
    // SetbackKind's values.
    public static final int SETBACK_VIOLATION = 1;
    public static final int SETBACK_NON_SIMULATING = 2;
    public static final int SETBACK_RESYNC = 3;
    public static final int SETBACK_LATENCY = 4;
    public static final int SETBACK_RESEND = 5;
    /** Replies one service message carries at most; past it the message is unreadable. */
    static final int MAX_REPLIES = 4096;
    /** The largest encoded reply: a capture of three full id lists, five bytes an id, with room to spare. */
    static final int MAX_REPLY_ENTRY_BYTES = 32 * 1024;
    /** Fields one service message carries at most, packed and repeated packet ids aside. */
    static final int MAX_REPLY_FIELDS = 16 * MAX_REPLIES;
    /** Packet ids one capture list carries at most, the most a capture policy reads. */
    static final int MAX_CAPTURE_IDS = 1024;
    // Field numbers of intake.proto: Replies.replies; Reply's kinds, capture first; Capture's three id lists.
    private static final int REPLIES_REPLY = 1;
    private static final int REPLY_CAPTURE = 1;
    private static final int REPLY_LAST_KIND = 10;
    private static final int CAPTURE_FIRST_IDS = 2;

    private IntakeWire() {}

    /** What a JOIN tells the service about the session. A null field, a {@code tickMicros} of 0 or an empty map is left out. */
    public record Facts(
            Integer entityId,
            Integer gameMode,
            String dimension,
            long epochMillisAtZero,
            int tickMicros,
            boolean resumed,
            String server,
            Map<String, String> settings,
            Map<String, List<String>> registries) {}

    /**
     * A JOIN with the session's {@code facts} and the player's {@code name}, each when given; {@code serverProtocol} is
     * protocol 5's server protocol, 0 to leave it out.
     */
    public static byte[] join(
            UUID player,
            int protocol,
            String brand,
            int minY,
            int height,
            Facts facts,
            String name,
            int serverProtocol) {
        return join(player, false, protocol, brand, minY, height, facts, 0, name, serverProtocol);
    }

    /** A JOIN for a Bedrock player, whom CultAC does not stream: no FRAME follows, only its LEAVE. */
    public static byte[] unstreamed(
            UUID player, int protocol, String brand, int minY, int height, Facts facts, String name) {
        return join(player, true, protocol, brand, minY, height, facts, Unstreamed.UNSTREAMED_BEDROCK_VALUE, name, 0);
    }

    /** A JOIN; {@code serverProtocol} 0 leaves {@code server_protocol} out. */
    private static byte[] join(
            UUID player,
            boolean bedrock,
            int protocol,
            String brand,
            int minY,
            int height,
            Facts facts,
            int unstreamed,
            String name,
            int serverProtocol) {
        Join.Builder join = Join.newBuilder()
                .setPlayer(ByteString.copyFrom(uuid(player)))
                .setEdition(bedrock ? Edition.EDITION_BEDROCK : Edition.EDITION_JAVA)
                .setClientProtocol(protocol)
                .setBrand(truncate(brand == null ? "" : brand, MAX_STRING_BYTES))
                .setMinY(minY)
                .setHeight(height);
        if (facts != null) {
            if (facts.entityId() != null) join.setEntityId(facts.entityId());
            if (facts.gameMode() != null) join.setGameModeValue(facts.gameMode());
            if (facts.dimension() != null) join.setDimensionKey(truncate(facts.dimension(), MAX_STRING_BYTES));
            join.setEpochMillisAtZero(facts.epochMillisAtZero());
            if (facts.tickMicros() > 0) join.setTickMicros(facts.tickMicros());
            join.setResumed(facts.resumed());
            if (facts.server() != null) join.setServer(truncate(facts.server(), MAX_STRING_BYTES));
            facts.settings()
                    .forEach((key, value) ->
                            join.putSettings(truncate(key, MAX_KEY_BYTES), truncate(value, MAX_STRING_BYTES)));
            facts.registries().forEach((key, entries) -> {
                Registry.Builder registry = Registry.newBuilder();
                for (String entry : entries) registry.addEntries(truncate(entry, MAX_STRING_BYTES));
                join.putRegistries(truncate(key, MAX_STRING_BYTES), registry.build());
            });
        }
        if (unstreamed > 0) join.setUnstreamedValue(unstreamed);
        if (name != null && !name.isEmpty()) join.setName(truncate(name, MAX_KEY_BYTES));
        if (serverProtocol > 0) join.setServerProtocol(serverProtocol);
        return entry(IntakeMessage.newBuilder().setJoin(join).build());
    }

    public static byte[] leave(UUID player) {
        return entry(IntakeMessage.newBuilder()
                .setLeave(Leave.newBuilder().setPlayer(ByteString.copyFrom(uuid(player))))
                .build());
    }

    /** Team sync: one {@code TeamRoles} message of {@code roles}, at most 100. */
    public static byte[] team(List<TeamRole> roles) {
        return team(roles, 0);
    }

    /** As {@link #team(List)}, checked against the {@code TeamState} of {@code revision}. */
    public static byte[] team(List<TeamRole> roles, int revision) {
        return entry(IntakeMessage.newBuilder()
                .setTeam(TeamRoles.newBuilder().addAllPlayers(roles).setRevision(revision))
                .build());
    }

    /** Team sync: one player's entry; {@code name} null leaves it out. */
    public static TeamRole teamRole(UUID player, String name, PortalRole role, boolean offline) {
        return teamRole(player, name, role, offline, List.of());
    }

    /** As the other, with every portal node the player holds. */
    public static TeamRole teamRole(
            UUID player, String name, PortalRole role, boolean offline, Collection<String> held) {
        TeamRole.Builder entry = TeamRole.newBuilder()
                .setPlayer(ByteString.copyFrom(uuid(player)))
                .setRole(role)
                .setOffline(offline)
                .addAllHeld(held);
        if (name != null) entry.setName(name);
        return entry.build();
    }

    /** {@code player}'s client profile; what is not known is left out. */
    public static byte[] profile(UUID player, ClientProfile profile) {
        ClientClassification types = profile.classification();
        Profile.Builder built = Profile.newBuilder()
                .setPlayer(ByteString.copyFrom(uuid(player)))
                .setEdition(profile.bedrock() ? Edition.EDITION_BEDROCK : Edition.EDITION_JAVA)
                .setClientProtocol(profile.protocol())
                .setBrandType(clientType(types.brandType()))
                .setChannelType(clientType(types.channelType()))
                .setModType(clientType(types.modType()));
        if (profile.version() != null) built.setVersion(truncate(profile.version(), MAX_KEY_BYTES));
        if (profile.brand() != null) built.setBrand(truncate(profile.brand(), MAX_STRING_BYTES));
        if (Double.isFinite(profile.horizontalSensitivity()))
            built.setHorizontalSensitivity(profile.horizontalSensitivity());
        if (Double.isFinite(profile.verticalSensitivity())) built.setVerticalSensitivity(profile.verticalSensitivity());
        if (profile.fastMath() != null) built.setFastMath(profile.fastMath());
        built.addAllChannels(profileNames(profile.channels()));
        built.addAllMods(profileNames(profile.mods()));
        return entry(IntakeMessage.newBuilder().setProfile(built).build());
    }

    /**
     * {@code names} cut to {@link #MAX_PROFILE_NAME_BYTES} each, sorted and unique. Past {@link #MAX_PROFILE_NAMES}, one
     * name per namespace in turn fills all but the last place, which says how many were left out as
     * {@code ~truncated <n>}, so names of one namespace cannot crowd out the rest.
     */
    static List<String> profileNames(List<String> names) {
        if (names.isEmpty()) return List.of();
        TreeSet<String> kept = new TreeSet<>();
        for (String name : names) {
            if (name != null && !name.isEmpty()) kept.add(truncate(name, MAX_PROFILE_NAME_BYTES));
        }
        if (kept.size() <= MAX_PROFILE_NAMES) return List.copyOf(kept);
        Map<String, ArrayDeque<String>> byNamespace = new LinkedHashMap<>();
        for (String name : kept)
            byNamespace
                    .computeIfAbsent(namespace(name), ignored -> new ArrayDeque<>())
                    .add(name);
        TreeSet<String> chosen = new TreeSet<>();
        while (chosen.size() < MAX_PROFILE_NAMES - 1) {
            for (ArrayDeque<String> namespace : byNamespace.values()) {
                String next = namespace.poll();
                if (next != null) chosen.add(next);
                if (chosen.size() == MAX_PROFILE_NAMES - 1) break;
            }
        }
        List<String> listed = new ArrayList<>(chosen);
        listed.add("~truncated " + (kept.size() - chosen.size()));
        return listed;
    }

    /** A name's namespace: what precedes its first {@code :}, or its first space, whichever comes first. */
    private static String namespace(String name) {
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == ':' || c == ' ') return name.substring(0, i);
        }
        return name;
    }

    /**
     * A {@code chunk_header} record's body: chunk {@code x}, {@code z}, whether it is a forget, and each section's
     * non-air count, fluid count and block-state hash, bottom to top, {@code count} of them.
     */
    public static byte[] chunkHeader(int x, int z, boolean forget, int count, int[] nonAir, int[] fluid, int[] hash) {
        int size = (x == 0 ? 0 : CodedOutputStream.computeSInt32Size(1, x))
                + (z == 0 ? 0 : CodedOutputStream.computeSInt32Size(2, z));
        if (forget) size += CodedOutputStream.computeBoolSize(3, true);
        for (int i = 0; i < count; i++) {
            int section = sectionSummarySize(nonAir[i], fluid[i], hash[i]);
            size += CodedOutputStream.computeTagSize(4) + CodedOutputStream.computeUInt32SizeNoTag(section) + section;
        }
        byte[] body = new byte[size];
        CodedOutputStream out = CodedOutputStream.newInstance(body);
        try {
            if (x != 0) out.writeSInt32(1, x);
            if (z != 0) out.writeSInt32(2, z);
            if (forget) out.writeBool(3, true);
            for (int i = 0; i < count; i++) {
                out.writeTag(4, WireFormat.WIRETYPE_LENGTH_DELIMITED);
                out.writeUInt32NoTag(sectionSummarySize(nonAir[i], fluid[i], hash[i]));
                if (nonAir[i] != 0) out.writeUInt32(1, nonAir[i]);
                if (fluid[i] != 0) out.writeUInt32(2, fluid[i]);
                if (hash[i] != 0) out.writeFixed32(3, hash[i]);
            }
            out.checkNoSpaceLeft();
        } catch (IOException impossible) {
            throw new UncheckedIOException(impossible);
        }
        return body;
    }

    private static int sectionSummarySize(int nonAir, int fluid, int hash) {
        return (nonAir == 0 ? 0 : CodedOutputStream.computeUInt32Size(1, nonAir))
                + (fluid == 0 ? 0 : CodedOutputStream.computeUInt32Size(2, fluid))
                + (hash == 0 ? 0 : CodedOutputStream.computeFixed32Size(3, hash));
    }

    private static String clientType(ClientClassification.Type type) {
        return type.name().toLowerCase(Locale.ROOT);
    }

    /** An {@code Intake} holding one message: a queued record, which concatenates with others into one. */
    private static byte[] entry(IntakeMessage message) {
        return Intake.newBuilder().addMessages(message).build().toByteArray();
    }

    /**
     * Whether a queued record is a JOIN, a LEAVE or team sync: the service answers a JOIN with the capture policy the
     * stream waits on, orders a player's sessions across sockets by JOIN and LEAVE, and shows portal roles to staff, so
     * none of them may wait for a message to fill.
     */
    public static boolean endsMessage(byte[] record) {
        return endsMessage(record, record.length);
    }

    /** As {@link #endsMessage(byte[])}, for the record in the first {@code length} bytes of {@code record}. */
    public static boolean endsMessage(byte[] record, int length) {
        if (length < 3 || record[0] != (MESSAGES << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED)) return false;
        int at = 1;
        while (at < length && record[at] < 0) at++;
        if (++at >= length) return false;
        int kind = WireFormat.getTagFieldNumber(record[at] & 0xFF);
        return kind == IntakeMessage.JOIN_FIELD_NUMBER
                || kind == IntakeMessage.LEAVE_FIELD_NUMBER
                || kind == IntakeMessage.TEAM_FIELD_NUMBER;
    }

    /** A {@code META} record's body: the player's own combat settings. */
    public static byte[] meta(Map<String, String> settings) {
        Meta.Builder meta = Meta.newBuilder();
        settings.forEach(
                (key, value) -> meta.putSettings(truncate(key, MAX_KEY_BYTES), truncate(value, MAX_STRING_BYTES)));
        return meta.build().toByteArray();
    }

    /** A {@code META} record's body: the session facts that changed, null ones left out. */
    public static byte[] meta(Integer entityId, Integer gameMode, String dimension) {
        Meta.Builder meta = Meta.newBuilder();
        if (entityId != null) meta.setEntityId(entityId);
        if (gameMode != null) meta.setGameModeValue(gameMode);
        if (dimension != null) meta.setDimensionKey(truncate(dimension, MAX_STRING_BYTES));
        return meta.build().toByteArray();
    }

    /** A {@code GAP} record's body: the whole frames lost right before this one. */
    public static byte[] gap(int lostFrames) {
        if (lostFrames == 0) return new byte[0];
        byte[] out = new byte[1 + CodedOutputStream.computeUInt64SizeNoTag(lostFrames)];
        write(out, stream -> stream.writeUInt64(1, lostFrames));
        return out;
    }

    /** A {@code WORLD} record's body: min y, then height. */
    public static byte[] world(int minY, int height) {
        int size = CodedOutputStream.computeSInt32Size(1, minY) + CodedOutputStream.computeUInt32Size(2, height);
        byte[] out = new byte[size];
        write(out, stream -> {
            stream.writeSInt32(1, minY);
            stream.writeUInt32(2, height);
        });
        return out;
    }

    /** A {@code SECTION} record's body: the column's x, the section's index, the column's z, then its block states. */
    public static byte[] section(int x, int y, int z, byte[] blocks) {
        byte[] out = new byte[positionSize(x, y, z) + CodedOutputStream.computeByteArraySize(4, blocks)];
        write(out, stream -> {
            writePosition(stream, x, y, z);
            stream.writeByteArray(4, blocks);
        });
        return out;
    }

    /** As {@link #section(int, int, int, byte[])}, its block states the {@code length} bytes at {@code offset}. */
    public static byte[] section(int x, int y, int z, byte[] blocks, int offset, int length) {
        int field = CodedOutputStream.computeTagSize(4) + CodedOutputStream.computeUInt32SizeNoTag(length) + length;
        byte[] out = new byte[positionSize(x, y, z) + field];
        write(out, stream -> {
            writePosition(stream, x, y, z);
            stream.writeByteArray(4, blocks, offset, length);
        });
        return out;
    }

    /** The length of {@link #section(int, int, int, byte[])}'s body for block states of {@code blocks} bytes. */
    public static int sectionLength(int x, int y, int z, int blocks) {
        return positionSize(x, y, z)
                + CodedOutputStream.computeTagSize(4)
                + CodedOutputStream.computeUInt32SizeNoTag(blocks)
                + blocks;
    }

    /**
     * Writes the start of {@link #section(int, int, int, byte[])}'s body for block states of {@code blocks} bytes into
     * {@code out} from {@code offset}: every field up to the block states. Returns the index the block states go at.
     */
    public static int sectionHead(int x, int y, int z, int blocks, byte[] out, int offset) {
        int at = putPosition(out, offset, x, y, z);
        out[at++] = (byte) (4 << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
        return putUInt32(out, at, blocks);
    }

    /** As {@link #block}, the {@link #blockLength} bytes into {@code out} from {@code offset}. */
    public static void block(int x, int y, int z, int state, byte[] out, int offset) {
        int at = putPosition(out, offset, x, y, z);
        out[at++] = (byte) (4 << 3 | WireFormat.WIRETYPE_VARINT);
        putUInt32(out, at, state);
    }

    /** The length of {@link #block}'s body. */
    public static int blockLength(int x, int y, int z, int state) {
        return positionSize(x, y, z) + CodedOutputStream.computeUInt32Size(4, state);
    }

    /** As {@link #sectionGone}, the {@link #sectionGoneLength} bytes into {@code out} from {@code offset}. */
    public static void sectionGone(int x, int y, int z, byte[] out, int offset) {
        putPosition(out, offset, x, y, z);
    }

    /** The length of {@link #sectionGone}'s body. */
    public static int sectionGoneLength(int x, int y, int z) {
        return positionSize(x, y, z);
    }

    /** {@link #writePosition} into {@code out} from {@code at}; returns the index past it. */
    private static int putPosition(byte[] out, int at, int x, int y, int z) {
        out[at++] = (byte) (1 << 3 | WireFormat.WIRETYPE_VARINT);
        at = putUInt32(out, at, CodedOutputStream.encodeZigZag32(x));
        out[at++] = (byte) (2 << 3 | WireFormat.WIRETYPE_VARINT);
        at = putUInt32(out, at, CodedOutputStream.encodeZigZag32(y));
        out[at++] = (byte) (3 << 3 | WireFormat.WIRETYPE_VARINT);
        return putUInt32(out, at, CodedOutputStream.encodeZigZag32(z));
    }

    /** A field's tag, as {@link CodedOutputStream#writeTag} writes it. */
    private static int putTag(byte[] out, int at, int field, int wireType) {
        return putUInt32(out, at, field << 3 | wireType);
    }

    /** {@code value} as {@link CodedOutputStream#writeInt32NoTag} writes it: a negative one sign-extended. */
    private static int putInt32(byte[] out, int at, int value) {
        return value >= 0 ? putUInt32(out, at, value) : putUInt64(out, at, value);
    }

    /** {@code value} as an unsigned varint, as {@link CodedOutputStream#writeUInt64NoTag} writes it. */
    private static int putUInt64(byte[] out, int at, long value) {
        while ((value & ~0x7FL) != 0) {
            out[at++] = (byte) (value & 0x7F | 0x80);
            value >>>= 7;
        }
        out[at++] = (byte) value;
        return at;
    }

    /** {@code value}'s bytes most significant first, as {@code writeFixed64NoTag(Long.reverseBytes(value))}. */
    private static int putBigEndian(byte[] out, int at, long value) {
        for (int shift = 56; shift >= 0; shift -= 8) out[at++] = (byte) (value >>> shift);
        return at;
    }

    /** {@code value}'s bytes least significant first, as {@link CodedOutputStream#writeFixed64NoTag} writes it. */
    private static int putLittleEndian64(byte[] out, int at, long value) {
        out[at] = (byte) value;
        out[at + 1] = (byte) (value >>> 8);
        out[at + 2] = (byte) (value >>> 16);
        out[at + 3] = (byte) (value >>> 24);
        out[at + 4] = (byte) (value >>> 32);
        out[at + 5] = (byte) (value >>> 40);
        out[at + 6] = (byte) (value >>> 48);
        out[at + 7] = (byte) (value >>> 56);
        return at + 8;
    }

    /** UTF-8 byte length of {@code value}, matching {@link CodedOutputStream#computeStringSizeNoTag}. */
    private static int utf8Length(String value) {
        int length = value.length();
        int i = 0;
        while (i < length && value.charAt(i) < 0x80) i++;
        if (i == length) return length;
        int bytes = length;
        for (; i < length; i++) {
            char c = value.charAt(i);
            if (c < 0x80) continue;
            if (c < 0x800) {
                bytes++;
            } else if (Character.isSurrogate(c)) {
                if (Character.isHighSurrogate(c) && i + 1 < length && Character.isLowSurrogate(value.charAt(i + 1))) {
                    bytes += 2;
                    i++;
                } else {
                    return value.getBytes(StandardCharsets.UTF_8).length;
                }
            } else {
                bytes += 2;
            }
        }
        return bytes;
    }

    /** Writes {@code value} as UTF-8 into {@code out} from {@code at}; returns the index past it. */
    private static int putUtf8(byte[] out, int at, String value) {
        int length = value.length();
        int start = at;
        int i = 0;
        while (i < length) {
            char c = value.charAt(i);
            if (c >= 0x80) break;
            out[at++] = (byte) c;
            i++;
        }
        if (i == length) return at;
        for (; i < length; i++) {
            char c = value.charAt(i);
            if (c < 0x80) {
                out[at++] = (byte) c;
            } else if (c < 0x800) {
                out[at++] = (byte) (0xC0 | c >>> 6);
                out[at++] = (byte) (0x80 | c & 0x3F);
            } else if (Character.isSurrogate(c)) {
                if (Character.isHighSurrogate(c) && i + 1 < length && Character.isLowSurrogate(value.charAt(i + 1))) {
                    int cp = Character.toCodePoint(c, value.charAt(++i));
                    out[at++] = (byte) (0xF0 | cp >>> 18);
                    out[at++] = (byte) (0x80 | cp >>> 12 & 0x3F);
                    out[at++] = (byte) (0x80 | cp >>> 6 & 0x3F);
                    out[at++] = (byte) (0x80 | cp & 0x3F);
                } else {
                    byte[] fallback = value.getBytes(StandardCharsets.UTF_8);
                    System.arraycopy(fallback, 0, out, start, fallback.length);
                    return start + fallback.length;
                }
            } else {
                out[at++] = (byte) (0xE0 | c >>> 12);
                out[at++] = (byte) (0x80 | c >>> 6 & 0x3F);
                out[at++] = (byte) (0x80 | c & 0x3F);
            }
        }
        return at;
    }

    /** {@code value} as an unsigned varint, as {@link CodedOutputStream#writeUInt32NoTag} writes it. */
    private static int putUInt32(byte[] out, int at, int value) {
        while ((value & ~0x7F) != 0) {
            out[at++] = (byte) (value & 0x7F | 0x80);
            value >>>= 7;
        }
        out[at++] = (byte) value;
        return at;
    }

    /** A {@code BLOCK} record's body: the block's x, y and z, then its block-state id in the server's registry. */
    public static byte[] block(int x, int y, int z, int state) {
        byte[] out = new byte[positionSize(x, y, z) + CodedOutputStream.computeUInt32Size(4, state)];
        write(out, stream -> {
            writePosition(stream, x, y, z);
            stream.writeUInt32(4, state);
        });
        return out;
    }

    /** A {@code SECTION_GONE} record's body: the column's x, the section's index, the column's z. */
    public static byte[] sectionGone(int x, int y, int z) {
        byte[] out = new byte[positionSize(x, y, z)];
        write(out, stream -> writePosition(stream, x, y, z));
        return out;
    }

    /** Fields 1 to 3 of a terrain record: x, y and z, zigzag-encoded. */
    private static int positionSize(int x, int y, int z) {
        return CodedOutputStream.computeSInt32Size(1, x)
                + CodedOutputStream.computeSInt32Size(2, y)
                + CodedOutputStream.computeSInt32Size(3, z);
    }

    private static void writePosition(CodedOutputStream stream, int x, int y, int z) throws IOException {
        stream.writeSInt32(1, x);
        stream.writeSInt32(2, y);
        stream.writeSInt32(3, z);
    }

    /**
     * A check that flagged, its violation level after the flag in hundredths (the wire caps it at an int), and its
     * verbose cut to {@link #MAX_VERBOSE_BYTES}, null when the flag carries none.
     */
    public record Flag(String check, long hundredths, String verbose) {
        public Flag {
            verbose = verbose == null || verbose.isEmpty() ? null : truncate(verbose, MAX_VERBOSE_BYTES);
        }

        public Flag(String check, long hundredths) {
            this(check, hundredths, null);
        }

        public static Flag of(String check, double violations) {
            return new Flag(check, Math.round(violations * 100), null);
        }

        public static Flag of(String check, double violations, String verbose) {
            return new Flag(check, Math.round(violations * 100), verbose);
        }
    }

    /**
     * A setback sent during the tick: its {@code kind} ({@link #SETBACK_VIOLATION} and on), the reason a resync, latency
     * or resend setback gives, and for a violation the check its caller named. Either string may be null.
     */
    public record Setback(int kind, String cause, String check) {}

    /** The crosshair on the last attacked target: {@code reach} to it, null when the crosshair is off it. */
    public record Target(int entityId, Double reach) {}

    /** One attack's lag-compensated geometry; {@code box} is min then max, {@code eyes} x, y, z per eye. */
    public record Geometry(int attack, String type, double[] box, double[] eyes, Double reach) {}

    /**
     * The prediction engine's state after one tick. {@code ground} is -1 until prediction has run; fall distances are
     * in 1/64 block; {@code velocity} says prediction applied a server velocity this tick, proven by the ping
     * {@code velocityPing} (a wire id; null when CultAC has no id for it).
     */
    public record Engine(
            int tick,
            int ground,
            int noJumpDelay,
            int fall,
            int fallMin,
            int fallMax,
            int context,
            int friction,
            boolean usingItem,
            int forward,
            int strafe,
            boolean sneaking,
            boolean velocity,
            Integer velocityPing) {}

    /**
     * Writes VERDICT bodies into one array it keeps and grows, valid until the next write: fields in number order, with
     * nested message lengths sized up front or backpatched into a 1-byte length slot for fixed-bound sub-messages.
     * Engine fields sent on change go out when they differ from {@code last}, all of them when {@code last} is null.
     * One per stream; only touched on its event loop.
     */
    public static final class VerdictWriter {
        private byte[] buffer = new byte[256];

        public byte[] bytes() {
            return buffer;
        }

        /**
         * Writes a VERDICT and returns its length. With {@code missing}, only that it went out without CultAC's verdict,
         * and the outcomes. {@code velocityPing} is the VELOCITY ordinal, negative when the ping is not in the capture;
         * {@code outcomes} are encoded {@code Outcome} messages, carried by the frame of seq {@code frameSeq}.
         */
        public int write(
                long bits,
                long tickEndSeq,
                boolean missing,
                List<Flag> flags,
                Target target,
                List<Geometry> geometries,
                Engine engine,
                Engine last,
                long velocityPing,
                long frameSeq,
                List<byte[]> outcomes) {
            return write(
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
                    List.of());
        }

        /** As the other {@code write}, with the tick's {@code setbacks}, at most {@link #MAX_SETBACKS} of them. */
        public int write(
                long bits,
                long tickEndSeq,
                boolean missing,
                List<Flag> flags,
                Target target,
                List<Geometry> geometries,
                Engine engine,
                Engine last,
                long velocityPing,
                long frameSeq,
                List<byte[]> outcomes,
                List<Setback> setbacks) {
            if (missing) {
                byte[] out = buffer;
                out[0] = (byte) (VERDICT_MISSING << 3 | WireFormat.WIRETYPE_VARINT);
                out[1] = 1;
                return writeOutcomes(2, frameSeq, outcomes);
            }
            int at = 0;
            byte[] out = buffer;
            if (bits != 0) {
                out[at++] = (byte) (CONDITIONS << 3 | WireFormat.WIRETYPE_VARINT);
                at = putUInt64(out, at, bits);
            }
            if (target != null) {
                out[at++] = (byte) (TARGET << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                int lenPos = at++;
                if (target.entityId() != 0) {
                    out[at++] = (byte) (1 << 3 | WireFormat.WIRETYPE_VARINT);
                    at = putUInt32(out, at, target.entityId());
                }
                if (onTarget(target)) {
                    out[at++] = (byte) (2 << 3 | WireFormat.WIRETYPE_FIXED64);
                    at = putLittleEndian64(out, at, Double.doubleToRawLongBits(target.reach()));
                }
                out[lenPos] = (byte) (at - lenPos - 1);
            }
            int geometryCount = Math.min(geometries.size(), MAX_GEOMETRIES);
            if (geometryCount > 0) {
                at = writeGeometries(at, geometries, geometryCount);
            }
            out = ensure(at, 11);
            out[at++] = (byte) (TICK_END_SEQ << 3 | WireFormat.WIRETYPE_VARINT);
            at = putUInt64(out, at, tickEndSeq);
            int flagCount = Math.min(flags.size(), MAX_FLAGS);
            if (flagCount > 0) {
                at = writeFlags(at, flags, flagCount);
            }
            if (!outcomes.isEmpty()) {
                at = writeOutcomes(at, frameSeq, outcomes);
            }
            if (engine != null) {
                at = writeEngine(at, engine, last, velocityPing);
            }
            int setbackCount = Math.min(setbacks.size(), MAX_SETBACKS);
            if (setbackCount > 0) {
                at = writeSetbacks(at, setbacks, setbackCount);
            }
            return at;
        }

        private byte[] ensure(int at, int extra) {
            int needed = at + extra;
            if (needed > buffer.length) {
                buffer = Arrays.copyOf(buffer, Math.max(needed, buffer.length * 2));
            }
            return buffer;
        }

        private int writeGeometries(int at, List<Geometry> geometries, int geometryCount) {
            for (int i = 0; i < geometryCount; i++) {
                Geometry geometry = geometries.get(i);
                if (!valid(geometry)) continue;
                int eyes = Math.min(geometry.eyes().length / 3, MAX_EYES);
                int attack = geometry.attack();
                String type = truncate(geometry.type(), MAX_STRING_BYTES);
                int typeBytes = utf8Length(type);
                int eyesBytes = eyes * 3 * 8;
                boolean reach = hasReach(geometry);
                int bodySize = (attack != 0 ? 1 + CodedOutputStream.computeUInt32SizeNoTag(attack) : 0)
                        + 1
                        + CodedOutputStream.computeUInt32SizeNoTag(typeBytes)
                        + typeBytes
                        + (1 + 1 + 6 * 8)
                        + 1
                        + CodedOutputStream.computeUInt32SizeNoTag(eyesBytes)
                        + eyesBytes
                        + (reach ? 9 : 0);
                byte[] out = ensure(at, 1 + 5 + bodySize);
                out[at++] = (byte) (GEOMETRY << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                at = putUInt32(out, at, bodySize);
                if (attack != 0) {
                    out[at++] = (byte) (1 << 3 | WireFormat.WIRETYPE_VARINT);
                    at = putUInt32(out, at, attack);
                }
                out[at++] = (byte) (2 << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                at = putUInt32(out, at, typeBytes);
                at = putUtf8(out, at, type);
                out[at++] = (byte) (3 << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                out[at++] = 6 * 8;
                double[] box = geometry.box();
                for (int j = 0; j < 6; j++) at = putLittleEndian64(out, at, Double.doubleToRawLongBits(box[j]));
                out[at++] = (byte) (4 << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                at = putUInt32(out, at, eyesBytes);
                double[] eyesArr = geometry.eyes();
                for (int j = 0, n = eyes * 3; j < n; j++) {
                    at = putLittleEndian64(out, at, Double.doubleToRawLongBits(eyesArr[j]));
                }
                if (reach) {
                    out[at++] = (byte) (5 << 3 | WireFormat.WIRETYPE_FIXED64);
                    at = putLittleEndian64(out, at, Double.doubleToRawLongBits(geometry.reach()));
                }
            }
            return at;
        }

        private int writeFlags(int at, List<Flag> flags, int flagCount) {
            for (int i = 0; i < flagCount; i++) {
                Flag flag = flags.get(i);
                String check = truncate(flag.check(), MAX_KEY_BYTES);
                int checkBytes = utf8Length(check);
                int hundredths = hundredths(flag);
                String verbose = flag.verbose();
                int verboseBytes = verbose != null ? utf8Length(verbose) : 0;
                int bodySize = 1
                        + CodedOutputStream.computeUInt32SizeNoTag(checkBytes)
                        + checkBytes
                        + (hundredths != 0 ? 1 + CodedOutputStream.computeUInt32SizeNoTag(hundredths) : 0)
                        + (verbose != null
                                ? 1 + CodedOutputStream.computeUInt32SizeNoTag(verboseBytes) + verboseBytes
                                : 0);
                byte[] out = ensure(at, 1 + 5 + bodySize);
                out[at++] = (byte) (FLAGS << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                at = putUInt32(out, at, bodySize);
                out[at++] = (byte) (1 << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                at = putUInt32(out, at, checkBytes);
                at = putUtf8(out, at, check);
                if (hundredths != 0) {
                    out[at++] = (byte) (2 << 3 | WireFormat.WIRETYPE_VARINT);
                    at = putUInt32(out, at, hundredths);
                }
                if (verbose != null) {
                    out[at++] = (byte) (3 << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                    at = putUInt32(out, at, verboseBytes);
                    at = putUtf8(out, at, verbose);
                }
            }
            return at;
        }

        private int writeOutcomes(int at, long frameSeq, List<byte[]> outcomes) {
            if (outcomes.isEmpty()) return at;
            int bodySize = outcomesBodySize(frameSeq, outcomes);
            byte[] out = ensure(at, 1 + 5 + bodySize);
            out[at++] = (byte) (OUTCOMES << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
            at = putUInt32(out, at, bodySize);
            if (frameSeq > 0) {
                out[at++] = (byte) (1 << 3 | WireFormat.WIRETYPE_VARINT);
                at = putUInt64(out, at, frameSeq);
            }
            for (int i = 0, n = outcomes.size(); i < n; i++) {
                byte[] outcome = outcomes.get(i);
                out[at++] = (byte) (2 << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                at = putUInt32(out, at, outcome.length);
                System.arraycopy(outcome, 0, out, at, outcome.length);
                at += outcome.length;
            }
            return at;
        }

        private int writeEngine(int at, Engine now, Engine last, long velocityPing) {
            byte[] out = ensure(at, 89);
            if (now.tick() != 0) {
                out[at++] = (byte) (ENGINE_TICK << 3 | WireFormat.WIRETYPE_VARINT);
                at = putUInt64(out, at, now.tick());
            }
            boolean hasGround = now.ground() >= 0;
            boolean full = full(last);
            if (hasGround) {
                if (full || last.ground() != now.ground()) {
                    out[at++] = (byte) (GROUND << 3 | WireFormat.WIRETYPE_VARINT);
                    at = putInt32(out, at, now.ground());
                }
                if (full || last.noJumpDelay() != now.noJumpDelay()) {
                    out[at++] = (byte) (NO_JUMP_DELAY << 3 | WireFormat.WIRETYPE_VARINT);
                    at = putUInt32(out, at, now.noJumpDelay());
                }
            }
            if (now.velocity()) {
                out[at++] = (byte) (VELOCITY << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                int lenPos = at++;
                if (velocityPing >= 0) {
                    out[at++] = (byte) (1 << 3 | WireFormat.WIRETYPE_VARINT);
                    at = putUInt64(out, at, velocityPing);
                }
                out[lenPos] = (byte) (at - lenPos - 1);
            }
            if (hasGround) {
                if (full
                        || last.fall() != now.fall()
                        || last.fallMin() != now.fallMin()
                        || last.fallMax() != now.fallMax()) {
                    out[at++] = (byte) (FALL << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                    int lenPos = at++;
                    if (now.fall() != 0) {
                        out[at++] = (byte) (1 << 3 | WireFormat.WIRETYPE_VARINT);
                        at = putUInt32(out, at, now.fall());
                    }
                    if (now.fallMin() != 0) {
                        out[at++] = (byte) (2 << 3 | WireFormat.WIRETYPE_VARINT);
                        at = putUInt32(out, at, now.fallMin());
                    }
                    if (now.fallMax() != 0) {
                        out[at++] = (byte) (3 << 3 | WireFormat.WIRETYPE_VARINT);
                        at = putUInt32(out, at, now.fallMax());
                    }
                    out[lenPos] = (byte) (at - lenPos - 1);
                }
                if (full || last.context() != now.context() || last.friction() != now.friction()) {
                    out[at++] = (byte) (CONTEXT << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                    int lenPos = at++;
                    if (now.context() != 0) {
                        out[at++] = (byte) (1 << 3 | WireFormat.WIRETYPE_VARINT);
                        at = putUInt32(out, at, now.context());
                    }
                    if (now.friction() != 0) {
                        out[at++] = (byte) (2 << 3 | WireFormat.WIRETYPE_VARINT);
                        at = putUInt32(out, at, now.friction());
                    }
                    out[lenPos] = (byte) (at - lenPos - 1);
                }
            }
            if (last == null || last.usingItem() != now.usingItem()) {
                out[at++] = (byte) (USING_ITEM << 3 | WireFormat.WIRETYPE_VARINT);
                out[at++] = (byte) (now.usingItem() ? 1 : 0);
            }
            if (hasGround
                    && (full
                            || last.forward() != now.forward()
                            || last.strafe() != now.strafe()
                            || last.sneaking() != now.sneaking())) {
                at = putTag(out, at, INPUT, WireFormat.WIRETYPE_LENGTH_DELIMITED);
                int lenPos = at++;
                if (now.forward() != 0) {
                    out[at++] = (byte) (1 << 3 | WireFormat.WIRETYPE_VARINT);
                    at = putUInt32(out, at, CodedOutputStream.encodeZigZag32(now.forward()));
                }
                if (now.strafe() != 0) {
                    out[at++] = (byte) (2 << 3 | WireFormat.WIRETYPE_VARINT);
                    at = putUInt32(out, at, CodedOutputStream.encodeZigZag32(now.strafe()));
                }
                if (now.sneaking()) {
                    out[at++] = (byte) (3 << 3 | WireFormat.WIRETYPE_VARINT);
                    out[at++] = 1;
                }
                out[lenPos] = (byte) (at - lenPos - 1);
            }
            return at;
        }

        private int writeSetbacks(int at, List<Setback> setbacks, int setbackCount) {
            for (int i = 0; i < setbackCount; i++) {
                Setback setback = setbacks.get(i);
                int kind = setback.kind();
                String cause = present(setback.cause()) ? truncate(setback.cause(), MAX_KEY_BYTES) : null;
                String check = present(setback.check()) ? truncate(setback.check(), MAX_KEY_BYTES) : null;
                int causeBytes = cause != null ? utf8Length(cause) : 0;
                int checkBytes = check != null ? utf8Length(check) : 0;
                int bodySize = (kind != 0 ? 1 + CodedOutputStream.computeEnumSizeNoTag(kind) : 0)
                        + (cause != null ? 1 + CodedOutputStream.computeUInt32SizeNoTag(causeBytes) + causeBytes : 0)
                        + (check != null ? 1 + CodedOutputStream.computeUInt32SizeNoTag(checkBytes) + checkBytes : 0);
                byte[] out = ensure(at, 2 + 5 + bodySize);
                at = putTag(out, at, SETBACKS, WireFormat.WIRETYPE_LENGTH_DELIMITED);
                at = putUInt32(out, at, bodySize);
                if (kind != 0) {
                    out[at++] = (byte) (1 << 3 | WireFormat.WIRETYPE_VARINT);
                    at = putInt32(out, at, kind);
                }
                if (cause != null) {
                    out[at++] = (byte) (2 << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                    at = putUInt32(out, at, causeBytes);
                    at = putUtf8(out, at, cause);
                }
                if (check != null) {
                    out[at++] = (byte) (3 << 3 | WireFormat.WIRETYPE_LENGTH_DELIMITED);
                    at = putUInt32(out, at, checkBytes);
                    at = putUtf8(out, at, check);
                }
            }
            return at;
        }
    }

    private static int nested(int field, int size) {
        return CodedOutputStream.computeTagSize(field) + CodedOutputStream.computeUInt32SizeNoTag(size) + size;
    }

    private static boolean onTarget(Target target) {
        return target.reach() != null && Double.isFinite(target.reach()) && target.reach() >= 0;
    }

    private static boolean valid(Geometry geometry) {
        int eyes = Math.min(geometry.eyes().length / 3, MAX_EYES);
        if (geometry.attack() < 0 || geometry.box().length != 6 || eyes == 0) return false;
        for (double bound : geometry.box()) if (!Double.isFinite(bound)) return false;
        for (int axis = 0; axis < 3; axis++) if (geometry.box()[axis] > geometry.box()[axis + 3]) return false;
        for (int i = 0; i < eyes * 3; i++) if (!Double.isFinite(geometry.eyes()[i])) return false;
        return true;
    }

    private static boolean hasReach(Geometry geometry) {
        return geometry.reach() != null && Double.isFinite(geometry.reach()) && geometry.reach() >= 0;
    }

    private static int hundredths(Flag flag) {
        return (int) Math.min(Math.max(0, flag.hundredths()), Integer.MAX_VALUE);
    }

    private static boolean present(String text) {
        return text != null && !text.isEmpty();
    }

    private static int outcomesBodySize(long frameSeq, List<byte[]> outcomes) {
        int size = frameSeq > 0 ? CodedOutputStream.computeUInt64Size(1, frameSeq) : 0;
        for (int i = 0, n = outcomes.size(); i < n; i++) size += nested(2, outcomes.get(i).length);
        return size;
    }

    private static boolean full(Engine last) {
        return last == null || last.ground() < 0;
    }

    /**
     * The id of a probe whose body is a 4-byte id alone, {@code id} being its packet id; {@code absent} for any other
     * packet. Only such a probe goes out as a marker.
     */
    public static long bareId(byte[] packet, int id, long absent) {
        return bareId(packet, 0, packet.length, id, absent);
    }

    /** As {@link #bareId(byte[], int, long)}, for the packet the {@code length} bytes from {@code offset}. */
    public static long bareId(byte[] packet, int offset, int length, int id, long absent) {
        if (!bare(length, id)) return absent;
        return pingId(packet, offset, length, id, absent);
    }

    /** Whether a probe's packet is as long as its id and a 4-byte body, {@code id} being its packet id. */
    public static boolean bare(byte[] packet, int id) {
        return bare(packet.length, id);
    }

    /** As {@link #bare(byte[], int)}, for a packet of {@code length} bytes. */
    public static boolean bare(int length, int id) {
        return id >= 0 && length == varLongBytes(id) + 4;
    }

    /** A clientbound ping's wire id from its packet bytes, {@code id} being the ping's packet id; null if not one. */
    public static Integer pingId(byte[] packet, int id) {
        long wireId = pingId(packet, id, Long.MIN_VALUE);
        return wireId == Long.MIN_VALUE ? null : (int) wireId;
    }

    /** As {@link #pingId(byte[], int)}, {@code absent} where that is null. */
    public static long pingId(byte[] packet, int id, long absent) {
        return pingId(packet, 0, packet.length, id, absent);
    }

    /** As {@link #pingId(byte[], int, long)}, for the packet the {@code length} bytes from {@code offset}. */
    public static long pingId(byte[] packet, int offset, int length, int id, long absent) {
        if (packetId(packet, offset, length) != id || id < 0) return absent;
        int start = varLongBytes(id);
        if (length < start + 4) return absent;
        start += offset;
        return (packet[start] & 0xFF) << 24
                | (packet[start + 1] & 0xFF) << 16
                | (packet[start + 2] & 0xFF) << 8
                | packet[start + 3] & 0xFF;
    }

    /** A dimension the service takes: sections whole, within the build limits it knows. */
    public static boolean validDimension(int minY, int height) {
        return minY % 16 == 0 && height > 0 && height % 16 == 0 && minY >= -2032 && minY + height <= 2032;
    }

    /**
     * The bytes a record of {@code length} body bytes takes in a frame, short of its own field's tag and length: a
     * clientbound one with its server tick delta and ping kind, a whole pong with its {@code skipped} pings.
     */
    private static int recordSize(int kind, long sinceLast, int length, int tickDelta, int pingKind, int skipped) {
        int size = kind == PING_MARKER
                ? CodedOutputStream.computeEnumSize(PING_MARKER, pingKind)
                : CodedOutputStream.computeTagSize(kind) + CodedOutputStream.computeUInt32SizeNoTag(length) + length;
        if (sinceLast != 0) size += CodedOutputStream.computeUInt64Size(ADVANCE_NANOS, sinceLast);
        if (tickDelta != 0) size += CodedOutputStream.computeSInt32Size(TICK_DELTA, tickDelta);
        if (pingKind != 0 && kind != PING_MARKER) size += CodedOutputStream.computeEnumSize(PING_KIND, pingKind);
        if (skipped != 0) size += CodedOutputStream.computeUInt32Size(SKIPPED_PINGS, skipped);
        return size;
    }

    /**
     * Gathers one frame's records, then writes the FRAME into one array of its exact size; the bodies are copied once,
     * there. Reusable after {@link #clear()}.
     */
    public static final class FrameBuilder {
        /** Record slots a builder starts again with once a frame past {@link #MAX_KEPT_RECORDS} is cleared. */
        static final int RESTING_RECORDS = 256;
        /** The most record slots kept between frames, about 160 KiB of arrays. */
        static final int MAX_KEPT_RECORDS = 4096;

        private static final int INITIAL_RECORDS = 64;

        private int count;
        private int[] kinds = new int[INITIAL_RECORDS];
        private long[] sinceLast = new long[INITIAL_RECORDS];
        private byte[][] payloads = new byte[INITIAL_RECORDS][];
        private int[] offsets = new int[INITIAL_RECORDS];
        private int[] lengths = new int[INITIAL_RECORDS];
        private int[] tickDeltas = new int[INITIAL_RECORDS];
        private int[] pingKinds = new int[INITIAL_RECORDS];
        private int[] skips = new int[INITIAL_RECORDS];
        private int[] sizes = new int[INITIAL_RECORDS];
        private long serverTick = -1;
        private long bytes;

        /**
         * Appends a record: its body field, the clock's advance since the previous record as the wire carries it
         * (microseconds), and the body, the first {@code length} bytes of {@code payload}. A clientbound record has its
         * server tick minus the previous clientbound record's ({@link #serverTick(long)} for the first) and a ping's
         * {@code PingKind}, 0 for none. A {@link #PING_MARKER}'s value is its {@code pingKind}, and a pong sent whole
         * carries the {@code skipped} pending pings before the one it answers.
         */
        public void add(
                int kind, long sinceLast, byte[] payload, int length, int tickDelta, int pingKind, int skipped) {
            add(kind, sinceLast, payload, 0, length, tickDelta, pingKind, skipped);
        }

        /** As {@link #add(int, long, byte[], int, int, int, int)}, the body the {@code length} bytes from {@code offset}. */
        public void add(
                int kind,
                long sinceLast,
                byte[] payload,
                int offset,
                int length,
                int tickDelta,
                int pingKind,
                int skipped) {
            if (count == kinds.length) {
                kinds = Arrays.copyOf(kinds, count * 2);
                this.sinceLast = Arrays.copyOf(this.sinceLast, count * 2);
                payloads = Arrays.copyOf(payloads, count * 2);
                offsets = Arrays.copyOf(offsets, count * 2);
                lengths = Arrays.copyOf(lengths, count * 2);
                tickDeltas = Arrays.copyOf(tickDeltas, count * 2);
                pingKinds = Arrays.copyOf(pingKinds, count * 2);
                skips = Arrays.copyOf(skips, count * 2);
                sizes = Arrays.copyOf(sizes, count * 2);
            }
            kinds[count] = kind;
            this.sinceLast[count] = sinceLast;
            payloads[count] = payload;
            offsets[count] = offset;
            lengths[count] = length;
            tickDeltas[count] = tickDelta;
            pingKinds[count] = pingKind;
            skips[count] = skipped;
            int size = recordSize(kind, sinceLast, length, tickDelta, pingKind, skipped);
            sizes[count] = size;
            count++;
            bytes += 1 + CodedOutputStream.computeUInt32SizeNoTag(size) + size;
        }

        /** The server tick of the frame's first clientbound record. */
        public void serverTick(long tick) {
            bytes -= serverTickBytes();
            serverTick = tick;
            bytes += serverTickBytes();
        }

        private int serverTickBytes() {
            return serverTick < 0 ? 0 : CodedOutputStream.computeUInt64Size(FRAME_SERVER_TICK, serverTick);
        }

        /** The records' bytes so far. */
        public long bytes() {
            return bytes;
        }

        /** The FRAME, as one {@code Intake} entry. */
        public byte[] build(UUID player, long seq) {
            byte[] out = new byte[length(seq)];
            build(player, seq, out);
            return out;
        }

        /** The length of the FRAME {@link #build(UUID, long)} writes for {@code seq}. */
        public int length(long seq) {
            return nested(MESSAGES, nested(FRAME, frameBytes(seq)));
        }

        /** As {@link #build(UUID, long)}, into the first {@link #length} bytes of {@code out}. */
        public void build(UUID player, long seq, byte[] out) {
            int frame = frameBytes(seq);
            int message = nested(FRAME, frame);
            int end = nested(MESSAGES, message);
            Objects.checkFromIndexSize(0, end, out.length);
            int at = putTag(out, 0, MESSAGES, WireFormat.WIRETYPE_LENGTH_DELIMITED);
            at = putUInt32(out, at, message);
            at = putTag(out, at, FRAME, WireFormat.WIRETYPE_LENGTH_DELIMITED);
            at = putUInt32(out, at, frame);
            at = putTag(out, at, FRAME_PLAYER, WireFormat.WIRETYPE_LENGTH_DELIMITED);
            at = putUInt32(out, at, 16);
            at = putBigEndian(out, at, player.getMostSignificantBits());
            at = putBigEndian(out, at, player.getLeastSignificantBits());
            if (seq != 0) at = putUInt64(out, putTag(out, at, FRAME_SEQ, WireFormat.WIRETYPE_VARINT), seq);
            for (int i = 0; i < count; i++) {
                at = putTag(out, at, FRAME_RECORDS, WireFormat.WIRETYPE_LENGTH_DELIMITED);
                at = putUInt32(out, at, sizes[i]);
                if (kinds[i] == PING_MARKER) {
                    at = putInt32(out, putTag(out, at, PING_MARKER, WireFormat.WIRETYPE_VARINT), pingKinds[i]);
                } else {
                    at = putTag(out, at, kinds[i], WireFormat.WIRETYPE_LENGTH_DELIMITED);
                    at = putUInt32(out, at, lengths[i]);
                    System.arraycopy(payloads[i], offsets[i], out, at, lengths[i]);
                    at += lengths[i];
                }
                if (sinceLast[i] != 0)
                    at = putUInt64(out, putTag(out, at, ADVANCE_NANOS, WireFormat.WIRETYPE_VARINT), sinceLast[i]);
                if (tickDeltas[i] != 0) {
                    at = putTag(out, at, TICK_DELTA, WireFormat.WIRETYPE_VARINT);
                    at = putUInt32(out, at, CodedOutputStream.encodeZigZag32(tickDeltas[i]));
                }
                if (pingKinds[i] != 0 && kinds[i] != PING_MARKER)
                    at = putInt32(out, putTag(out, at, PING_KIND, WireFormat.WIRETYPE_VARINT), pingKinds[i]);
                if (skips[i] != 0)
                    at = putUInt32(out, putTag(out, at, SKIPPED_PINGS, WireFormat.WIRETYPE_VARINT), skips[i]);
            }
            if (serverTick >= 0)
                at = putUInt64(out, putTag(out, at, FRAME_SERVER_TICK, WireFormat.WIRETYPE_VARINT), serverTick);
            if (at != end) throw new IllegalStateException("Did not write as much data as expected.");
        }

        private int frameBytes(long seq) {
            return Math.toIntExact(18 + (seq != 0 ? CodedOutputStream.computeUInt64Size(FRAME_SEQ, seq) : 0) + bytes);
        }

        public void clear() {
            if (kinds.length > MAX_KEPT_RECORDS) {
                kinds = new int[RESTING_RECORDS];
                sinceLast = new long[RESTING_RECORDS];
                payloads = new byte[RESTING_RECORDS][];
                offsets = new int[RESTING_RECORDS];
                lengths = new int[RESTING_RECORDS];
                tickDeltas = new int[RESTING_RECORDS];
                pingKinds = new int[RESTING_RECORDS];
                skips = new int[RESTING_RECORDS];
                sizes = new int[RESTING_RECORDS];
            } else {
                Arrays.fill(payloads, 0, count, null);
            }
            count = 0;
            bytes = 0;
            serverTick = -1;
        }

        int capacity() {
            return kinds.length;
        }
    }

    /**
     * Writes protocol 5 messages as one socket's zstd frame: one compression context at {@link #LEVEL}, window log
     * {@link #WINDOW_LOG} and hash log {@link #HASH_LOG} kept across messages, each message ending at a flush so it
     * decompresses on arrival. The frame is never ended. The receiver decompresses the messages in the order written, so
     * each must be sent, in that order, or the socket closed. One per socket, used by one thread at a time; a message
     * stays valid until the next. Needs {@link #zstdUnavailable} to be null.
     */
    public static final class StreamWriter implements AutoCloseable {
        public static final int LEVEL = 1;
        /** 128 KiB, within the receiver's window limit (2 MiB); the frame header declares it. */
        public static final int WINDOW_LOG = 17;
        /** The match finder's table, 8192 entries; decoders never see it. */
        public static final int HASH_LOG = 13;

        private final ZstdCompressCtx stream = new ZstdCompressCtx()
                .setLevel(LEVEL)
                .setWindowLog(WINDOW_LOG)
                .setHashLog(HASH_LOG)
                .setChecksum(false)
                .setContentSize(false);
        /**
         * The buffers' resting size, the size past which they drop back to what recent messages needed, and how many
         * messages that need is taken over.
         */
        private static final int RESTING_BYTES = 64 * 1024;

        private static final int SHRINK_PAST_BYTES = 256 * 1024;
        private static final int SHRINK_AFTER_MESSAGES = 64;
        /** The context reads and writes direct buffers: a heap array would be copied whole across JNI on each call. */
        private ByteBuffer input = ByteBuffer.allocateDirect(RESTING_BYTES);

        private ByteBuffer output = ByteBuffer.allocateDirect(RESTING_BYTES);
        private byte[] buffer = new byte[RESTING_BYTES];
        /** Messages ended since the buffers were last fitted to need, and the largest part and message among them. */
        private int messages;

        private int largestPart;
        private int largestMessage;
        /** Record bytes written since the last message ended. */
        private long open;

        /**
         * Writes {@code records}, {@code bytes} long in all, into the open message. With {@code end} the message ends
         * at a flush and is returned; without, it stays open, its output held off-heap, and null is returned.
         */
        public ByteBuffer write(List<byte[]> records, int bytes, boolean end) {
            input(bytes);
            for (byte[] record : records) input.put(record);
            return compress(bytes, end);
        }

        /** As {@link #write(List, int, boolean)}, for the first {@code lengths[i]} bytes of each {@code records[i]}. */
        public ByteBuffer write(byte[][] records, int[] lengths, int bytes, boolean end) {
            input(bytes);
            for (int i = 0; i < records.length; i++) input.put(records[i], 0, lengths[i]);
            return compress(bytes, end);
        }

        private void input(int bytes) {
            if (open == 0) shrink();
            open += bytes;
            largestPart = Math.max(largestPart, bytes);
            if (input.capacity() < bytes) input = ByteBuffer.allocateDirect(bytes);
            input.clear();
        }

        private ByteBuffer compress(int bytes, boolean end) {
            input.flip();
            int bound = (int) Zstd.compressBound(bytes);
            if (output.remaining() < bound) {
                int held = output.position();
                output = ByteBuffer.allocateDirect(held == 0 ? bound : Math.max(held + bound, output.capacity() * 2))
                        .put(output.flip());
            }
            EndDirective directive = end ? EndDirective.FLUSH : EndDirective.CONTINUE;
            while (!stream.compressDirectByteBufferStream(output, input, directive)) {
                if (!output.hasRemaining())
                    output = ByteBuffer.allocateDirect(output.capacity() * 2).put(output.flip());
            }
            if (!end) return null;
            open = 0;
            output.flip();
            int length = 1 + output.remaining();
            messages++;
            largestMessage = Math.max(largestMessage, length);
            if (buffer.length < length) buffer = new byte[Math.max(length, buffer.length * 2)];
            buffer[0] = COMPRESSED;
            output.get(buffer, 1, length - 1);
            output.clear();
            return ByteBuffer.wrap(buffer, 0, length);
        }

        /** The compressed bytes the open message holds so far, short of what zstd buffers until a block fills. */
        public int held() {
            return output.position();
        }

        /**
         * Before a message, once every {@link #SHRINK_AFTER_MESSAGES}: a buffer past {@link #SHRINK_PAST_BYTES} and
         * past what those messages needed drops to that need.
         */
        private void shrink() {
            if (messages < SHRINK_AFTER_MESSAGES) return;
            int part = Math.max(RESTING_BYTES, largestPart);
            int message = Math.max(RESTING_BYTES, largestMessage);
            int written = (int) Math.min(Integer.MAX_VALUE - 8, message + Zstd.compressBound(part));
            if (input.capacity() > Math.max(SHRINK_PAST_BYTES, part)) input = ByteBuffer.allocateDirect(part);
            if (output.capacity() > Math.max(SHRINK_PAST_BYTES, written)) output = ByteBuffer.allocateDirect(written);
            if (buffer.length > Math.max(SHRINK_PAST_BYTES, message)) buffer = new byte[message];
            messages = 0;
            largestPart = 0;
            largestMessage = 0;
        }

        /** Frees the native context; the frame is left unended. */
        @Override
        public void close() {
            stream.close();
        }
    }

    /** Why protocol 5's compression cannot run here, or null when it can; loads zstd's native library on first call. */
    public static String zstdUnavailable() {
        return ZstdLibrary.UNAVAILABLE;
    }

    private static final class ZstdLibrary {
        public static final String UNAVAILABLE = load();

        private static String load() {
            try {
                Native.load();
                return null;
            } catch (Throwable failed) {
                return String.valueOf(failed);
            }
        }
    }

    public sealed interface Reply
            permits Capture,
                    Refused,
                    Event,
                    DiagLimitsReply,
                    DiagWatchReply,
                    DiagCutReply,
                    TeamStateReply,
                    TeamSweepReply {
        /** The player it is for; null for a reply to the whole socket. */
        UUID player();
    }

    public record Capture(UUID player, int[] serverbound, int[] clientbound, int[] dimension) implements Reply {}

    public record Refused(UUID player, String reason) implements Reply {}

    public record Event(UUID player, long tick, String checkId, String category, double confidence, String detail)
            implements Reply {}

    /** Diagnostics: the socket's new limits. */
    public record DiagLimitsReply(Limits limits) implements Reply {
        @Override
        public UUID player() {
            return null;
        }
    }

    /** Diagnostics: watch the player for {@code leaseSeconds} from the call; 0 stops. */
    public record DiagWatchReply(UUID player, int leaseSeconds) implements Reply {}

    /** Diagnostics: send the player's SuperDebug of a range. */
    public record DiagCutReply(UUID player, Cut cut) implements Reply {}

    /** Team sync: whether the organization takes portal roles now; replaces the last state. */
    public record TeamStateReply(boolean enabled, List<String> nodes, int revision) implements Reply {
        @Override
        public UUID player() {
            return null;
        }
    }

    /** Team sync: the accounts to look up while they are offline; a player not 16 bytes long is left out. */
    public record TeamSweepReply(List<UUID> players) implements Reply {
        @Override
        public UUID player() {
            return null;
        }
    }

    /**
     * A whole message from the service. Kinds this client does not know, and replies whose player is not 16 bytes long,
     * are skipped.
     */
    public static List<Reply> replies(byte[] message) {
        return replies(message, "");
    }

    /** As {@link #replies(byte[])}, with {@code apiKey} masked in the service's text before it is cut. */
    public static List<Reply> replies(byte[] message, String apiKey) {
        Replies parsed;
        try {
            checkShape(message);
            parsed = Replies.parseFrom(message);
        } catch (IOException malformed) {
            throw new IllegalArgumentException("malformed replies: " + malformed.getMessage());
        }
        List<Reply> replies = new ArrayList<>(parsed.getRepliesCount());
        for (var reply : parsed.getRepliesList()) {
            switch (reply.getKindCase()) {
                case CAPTURE -> {
                    var capture = reply.getCapture();
                    if (capture.getPlayer().size() != 16) continue;
                    replies.add(new Capture(
                            uuid(capture.getPlayer()),
                            ids(capture.getServerboundList()),
                            ids(capture.getClientboundList()),
                            ids(capture.getDimensionList())));
                }
                case REFUSED -> {
                    if (reply.getRefused().getPlayer().size() != 16) continue;
                    replies.add(new Refused(
                            uuid(reply.getRefused().getPlayer()),
                            text(reply.getRefused().getReason(), apiKey, MAX_DETAIL_BYTES)));
                }
                case EVENT -> {
                    var event = reply.getEvent();
                    if (event.getPlayer().size() != 16) continue;
                    replies.add(new Event(
                            uuid(event.getPlayer()),
                            event.getTick(),
                            text(event.getCheckId(), apiKey, MAX_STRING_BYTES),
                            text(event.getCategory(), apiKey, MAX_STRING_BYTES),
                            event.getConfidence(),
                            text(event.getDetail(), apiKey, MAX_DETAIL_BYTES)));
                }
                case DIAG_LIMITS -> replies.add(new DiagLimitsReply(limits(reply.getDiagLimits())));
                case DIAG_WATCH -> {
                    var watch = reply.getDiagWatch();
                    UUID player = diagPlayer(watch.getPlayer());
                    if (player != null) {
                        replies.add(new DiagWatchReply(player, (int)
                                Math.min(Integer.MAX_VALUE, Integer.toUnsignedLong(watch.getLeaseSeconds()))));
                    }
                }
                case DIAG_CUT -> {
                    var cut = reply.getDiagCut();
                    UUID player = diagPlayer(cut.getPlayer());
                    if (player != null) {
                        replies.add(new DiagCutReply(
                                player,
                                new Cut(
                                        cut.getBundle().toByteArray(),
                                        cut.getFromSeq(),
                                        cut.getToSeq(),
                                        cut.getFullFromSeq(),
                                        cut.getFullToSeq())));
                    }
                }
                case TEAM_STATE ->
                    replies.add(new TeamStateReply(
                            reply.getTeamState().getEnabled(),
                            List.copyOf(reply.getTeamState().getNodesList()),
                            reply.getTeamState().getRevision()));
                case TEAM_SWEEP -> {
                    List<UUID> players = new ArrayList<>(reply.getTeamSweep().getPlayersCount());
                    for (ByteString player : reply.getTeamSweep().getPlayersList()) {
                        if (player.size() == 16) players.add(uuid(player));
                    }
                    replies.add(new TeamSweepReply(List.copyOf(players)));
                }
                default -> {}
            }
        }
        return replies;
    }

    /**
     * Refuses a message past {@link #MAX_REPLIES}, {@link #MAX_REPLY_ENTRY_BYTES}, {@link #MAX_REPLY_FIELDS} or
     * {@link #MAX_CAPTURE_IDS} from its wire bytes, before any of it is built. Groups, which no reply has, are refused.
     */
    private static void checkShape(byte[] message) throws IOException {
        CodedInputStream in = CodedInputStream.newInstance(message);
        int replies = 0;
        int fields = 0;
        while (!in.isAtEnd()) {
            int tag = in.readTag();
            if (++fields > MAX_REPLY_FIELDS) throw new IllegalArgumentException("over " + MAX_REPLY_FIELDS + " fields");
            if (!message(tag) || WireFormat.getTagFieldNumber(tag) != REPLIES_REPLY) {
                skip(in, tag);
                continue;
            }
            if (++replies > MAX_REPLIES) throw new IllegalArgumentException("over " + MAX_REPLIES + " replies");
            int reply = enter(in, MAX_REPLY_ENTRY_BYTES);
            // Repeated capture fields merge into one capture, so their ids count together.
            int[] ids = new int[3];
            while (!in.isAtEnd()) {
                int kindTag = in.readTag();
                if (++fields > MAX_REPLY_FIELDS) {
                    throw new IllegalArgumentException("over " + MAX_REPLY_FIELDS + " fields");
                }
                if (!message(kindTag) || WireFormat.getTagFieldNumber(kindTag) > REPLY_LAST_KIND) {
                    skip(in, kindTag);
                    continue;
                }
                boolean capture = WireFormat.getTagFieldNumber(kindTag) == REPLY_CAPTURE;
                int kind = enter(in, MAX_REPLY_ENTRY_BYTES);
                while (!in.isAtEnd()) {
                    int fieldTag = in.readTag();
                    int list = WireFormat.getTagFieldNumber(fieldTag) - CAPTURE_FIRST_IDS;
                    if (capture && list >= 0 && list < ids.length) {
                        ids[list] += packetIds(in, fieldTag);
                        if (ids[list] > MAX_CAPTURE_IDS) {
                            throw new IllegalArgumentException("capture of over " + MAX_CAPTURE_IDS + " ids");
                        }
                        continue;
                    }
                    if (++fields > MAX_REPLY_FIELDS) {
                        throw new IllegalArgumentException("over " + MAX_REPLY_FIELDS + " fields");
                    }
                    skip(in, fieldTag);
                }
                in.popLimit(kind);
            }
            in.popLimit(reply);
        }
    }

    private static boolean message(int tag) {
        return WireFormat.getTagWireType(tag) == WireFormat.WIRETYPE_LENGTH_DELIMITED;
    }

    /** Reads a length and limits {@code in} to it; the limit to restore after. */
    private static int enter(CodedInputStream in, int maxBytes) throws IOException {
        int length = in.readRawVarint32();
        if (length < 0 || length > maxBytes) throw new IllegalArgumentException("reply over " + maxBytes + " bytes");
        return in.pushLimit(length);
    }

    /** The packet ids of one capture list field, packed or not, read past. */
    private static int packetIds(CodedInputStream in, int tag) throws IOException {
        if (WireFormat.getTagWireType(tag) == WireFormat.WIRETYPE_VARINT) {
            in.readRawVarint64();
            return 1;
        }
        if (WireFormat.getTagWireType(tag) != WireFormat.WIRETYPE_LENGTH_DELIMITED) {
            throw new IllegalArgumentException("capture ids of wire type " + WireFormat.getTagWireType(tag));
        }
        int limit = enter(in, MAX_REPLY_ENTRY_BYTES);
        int count = 0;
        while (!in.isAtEnd()) {
            in.readRawVarint64();
            count++;
        }
        in.popLimit(limit);
        return count;
    }

    private static void skip(CodedInputStream in, int tag) throws IOException {
        int type = WireFormat.getTagWireType(tag);
        if (type == WireFormat.WIRETYPE_START_GROUP || type == WireFormat.WIRETYPE_END_GROUP) {
            throw new IllegalArgumentException("a group in a reply");
        }
        in.skipField(tag);
    }

    /** {@code DiagLimits} as this build takes it: every value clamped to its compiled maximum. */
    public static Limits limits(DiagLimits limits) {
        return Limits.of(
                limits.getEnabled(),
                Integer.toUnsignedLong(limits.getRingTicks()),
                Integer.toUnsignedLong(limits.getPlayerRingBytes()),
                Integer.toUnsignedLong(limits.getServerRingBytes()),
                Integer.toUnsignedLong(limits.getMaxPlayers()),
                Integer.toUnsignedLong(limits.getPartBytes()),
                Integer.toUnsignedLong(limits.getUploadBytesPerSecond()),
                Integer.toUnsignedLong(limits.getBundleBytes()),
                Integer.toUnsignedLong(limits.getBundlesPerHour()));
    }

    /** A diagnostics reply's player; null, and counted, when malformed: it is dropped, never the whole message. */
    private static UUID diagPlayer(ByteString bytes) {
        if (bytes.size() == 16) return uuid(bytes);
        Diagnostics.malformed();
        return null;
    }

    private static int[] ids(List<Integer> ids) {
        int[] out = new int[ids.size()];
        for (int i = 0; i < out.length; i++) out[i] = ids.get(i);
        return out;
    }

    public static byte[] uuid(UUID player) {
        return ByteBuffer.allocate(16)
                .putLong(player.getMostSignificantBits())
                .putLong(player.getLeastSignificantBits())
                .array();
    }

    public static UUID uuid(ByteString bytes) {
        if (bytes.size() != 16) throw new IllegalArgumentException("player of " + bytes.size() + " bytes");
        ByteBuffer buffer = bytes.asReadOnlyByteBuffer();
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    private interface Body {
        void write(CodedOutputStream stream) throws IOException;
    }

    private static void write(byte[] out, Body body) {
        CodedOutputStream stream = CodedOutputStream.newInstance(out);
        try {
            body.write(stream);
            stream.checkNoSpaceLeft();
        } catch (IOException impossible) {
            throw new UncheckedIOException(impossible);
        }
    }

    /** The service's {@code text} on one line within {@code maxBytes}, {@code apiKey} masked first. */
    private static String text(String text, String apiKey, int maxBytes) {
        String masked = apiKey.isEmpty() ? text : text.replace(apiKey, "<api-key>");
        return LogThrottle.oneLine(truncate(masked, maxBytes), maxBytes);
    }

    private static String truncate(String value, int maxBytes) {
        if (value.length() <= maxBytes / 3) return value;
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        return bytes.length <= maxBytes
                ? value
                : new String(bytes, 0, maxBytes, StandardCharsets.UTF_8).replace("\uFFFD", "");
    }

    private static int varLongBytes(long value) {
        int bytes = 1;
        while ((value & ~0x7FL) != 0) {
            value >>>= 7;
            bytes++;
        }
        return bytes;
    }

    /** The packet id leading a packet's bytes; -1 when they do not start with a whole varint. */
    public static int packetId(byte[] packet) {
        return packetId(packet, 0, packet.length);
    }

    private static int packetId(byte[] packet, int offset, int length) {
        int value = 0;
        for (int i = 0; i < 5 && i < length; i++) {
            int b = packet[offset + i] & 0xFF;
            value |= (b & 0x7F) << 7 * i;
            if ((b & 0x80) == 0) return value;
        }
        return -1;
    }
}
