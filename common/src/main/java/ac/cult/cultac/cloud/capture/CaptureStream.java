package ac.cult.cultac.cloud.capture;

import ac.cult.cultac.cloud.intake.v3.Outcome;
import ac.cult.cultac.cloud.transport.CloudConnection;
import ac.cult.cultac.cloud.wire.IntakeWire;
import ac.cult.cultac.network.FrameCopies;
import com.google.protobuf.CodedOutputStream;
import io.netty.buffer.ByteBuf;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * One player's capture as it goes to the service: packets gathered into frames, a frame cut at each of the client's
 * tick ends, each frame paired with CultAC's verdict on that tick, then filtered and written out. Only touched on the
 * player's event loop.
 *
 * <p>Frames and tick ends are paired by number, never by position: both count the same {@code client_tick_end}s from
 * the same start, the tap as it cuts and CultAC as it handles them. A frame whose tick end never brings a verdict goes
 * out marked missing; whole frames that are dropped are counted, and the next frame out says how many with a GAP.
 *
 * <p>On intake protocol 5 record clocks go out in microseconds, each the difference of two clocks rounded to the
 * microsecond, so rounding never drifts. A ping whose body is its id alone goes out as a ping marker, and a pong as a
 * pong marker when it answers the oldest pending ping: the pings sent as markers in frames the socket took and not yet
 * answered, by intake.proto's rules, which the service keeps the same way. Which marker a probe becomes is decided as
 * its frame is written, and the pending pings change only once the socket takes the frame.
 *
 * <p>On intake protocol 5 chunk and block-change packets never go out: the terrain is the player's simulation world,
 * its sections in range sent as {@link Sections} decides, into the open frame. Before JOIN they are not kept either.
 * On a socket that took capture extension 1, while the player is watched, the block updates and forgets the policy asks
 * for go out as clientbound records, and each chunk or forget packet as a {@code chunk_header} record.
 */
public final class CaptureStream {
    /** Where records go, and the server's shared budget for every frame retained until it is sent or dropped. */
    public interface Sink {
        /** Queues a record; false when it was dropped. */
        boolean send(byte[] record);

        /** Takes {@code bytes} from the shared budget for retained frames. */
        boolean hold(long bytes);

        void release(long bytes);

        /** Bytes the shared budget for retained frames has left. */
        default long holdRoom() {
            return Long.MAX_VALUE;
        }

        /** The largest frame record the socket takes. */
        int maxFrameBytes();

        /** The terms the socket was opened on. */
        default CloudConnection.Terms terms() {
            return CloudConnection.Terms.NONE;
        }

        /** Whether the socket's connect said {@code textStripped}: false lets packets out unstripped without a codec. */
        default boolean textStripped() {
            return true;
        }

        /** As {@link #send(byte[])}, for a frame its probe markers grow by {@code resolvedExtra} once resolved. */
        default boolean send(byte[] record, long resolvedExtra) {
            return send(record);
        }

        /** An array of at least {@code length} bytes for a frame record, which {@link #send(byte[], int, long)} takes. */
        default byte[] frame(int length) {
            return new byte[length];
        }

        /**
         * As {@link #send(byte[], long)}, for the record in the first {@code length} bytes of {@code record}, an array
         * from {@link #frame} the caller no longer touches.
         */
        default boolean send(byte[] record, int length, long resolvedExtra) {
            return send(record.length == length ? record : Arrays.copyOf(record, length), resolvedExtra);
        }

        /** The socket's queue is backed up: sections wait until it drains. */
        default boolean backlogged() {
            return false;
        }
    }

    /** The session facts CultAC last sent the client; {@code world} when a login or respawn set them. */
    public record Session(Integer entityId, Integer gameMode, String dimension, boolean world) {}

    /** Bytes one open frame may gather; past it the frame is dropped whole. */
    static final long MAX_OPEN_FRAME_BYTES = 8L * 1024 * 1024;
    /** What each held record costs the open-frame cap beyond its bytes, so many tiny packets cannot slip past it. */
    static final int RECORD_OVERHEAD_BYTES = 64;
    /** Frames waiting for CultAC's verdict; past it the oldest is dropped. */
    static final int MAX_AWAITING = 40;
    /** Bytes retained per player, including packet overhead and verdict headroom. */
    static final long MAX_PRE_JOIN_BYTES = 16L * 1024 * 1024;
    /** Tick ends retained before the first JOIN; at 20 ticks/s this covers ten seconds. */
    static final int MAX_PRE_JOIN_FRAMES = 200;
    /** Actions the open frame names; past it they are all lost and the count starts over. */
    static final int MAX_OPEN_ACTIONS = 256;

    /** Play packet ids are below 256; a CAPTURE id past this names no packet. */
    static final int MAX_PACKET_ID = 1023;
    /** Ids a CAPTURE list is read for; the rest are ignored. */
    static final int MAX_POLICY_IDS = 1024;

    /** Outcomes one VERDICT carries at most, and their bytes with each one's envelope. */
    static final int MAX_OUTCOMES = 32;

    static final int MAX_OUTCOME_BYTES = 1024;
    /** Outcomes waiting to go out; past it new ones are dropped. */
    static final int MAX_QUEUED_OUTCOMES = 256;
    /** Frames an outcome waits for its action's frame to go out before it goes without the action's index. */
    static final int MAX_OUTCOME_WAIT = 100;
    /** Room each cut frame keeps for its VERDICT: the largest one {@link IntakeWire.VerdictWriter} writes. */
    static final int VERDICT_BYTES = maxVerdictBytes();
    /** Outcomes sent and dropped, across every player. */
    public static final AtomicLong outcomesSent = new AtomicLong();

    public static final AtomicLong outcomesDropped = new AtomicLong();
    // The intake's per-record limits.
    public static final int MAX_SERVERBOUND_BYTES = 64 * 1024;
    private static final int MAX_CLIENTBOUND_BYTES = 2 * 1024 * 1024;
    private static final int MAX_META_BYTES = 4096;
    /** Room kept in a frame for its header and two records' envelopes; a VERDICT's own bytes add to it. */
    private static final int FRAME_HEADROOM = 128;
    /** Pings whose ordinal a VELOCITY can still name. */
    private static final int PING_HISTORY = 256;
    /** A new frame's record list is sized for the last frame's records, within these bounds. */
    private static final int MIN_FRAME_RECORDS = 16;

    private static final int MAX_PRESIZED_RECORDS = 4096;
    /** The record capacity released frames leave, in all, for the next frames to reuse. */
    private static final int MAX_SPARE_RECORDS = 2048;
    /** Released frames' record columns kept at most, for ticks cut before the last one's verdict. */
    private static final int MAX_SPARES = 4;
    /** Released frames' copy pools kept at most, covering back-to-back overlapping ticks. */
    private static final int MAX_SPARE_COPIES = 2;
    /** Room a section record leaves in a frame for its header, verdict and envelopes. */
    static final int RELEASE_HEADROOM = FRAME_HEADROOM + 1024;

    private static final List<ActionRef> NO_ACTIONS = List.of();
    private static final byte[] NO_BODY = new byte[0];
    /** A ping too short to carry a wire id: it takes an ordinal, and no VELOCITY can name it. */
    private static final long NO_WIRE_ID = Long.MIN_VALUE;

    /** Primitive reusable list of protocol 5 terrain records in one frame: kind and section per entry. */
    private static final class TerrainList {
        private static final int MAX_KEPT_CAPACITY = 512;

        private int[] kinds = new int[8];
        private long[] sections = new long[8];
        private int size;

        void add(int kind, long section) {
            if (size == kinds.length) {
                int next = kinds.length * 2;
                kinds = Arrays.copyOf(kinds, next);
                sections = Arrays.copyOf(sections, next);
            }
            kinds[size] = kind;
            sections[size] = section;
            size++;
        }

        int size() {
            return size;
        }

        int kind(int index) {
            return kinds[index];
        }

        long section(int index) {
            return sections[index];
        }

        boolean keepable() {
            return kinds.length <= MAX_KEPT_CAPACITY;
        }

        void clear() {
            size = 0;
        }
    }

    /** An outcome waiting to go out: the action it names (null for none) and the clock when it was seen. */
    private static final class Queued {
        final Outcome outcome;
        final ActionRef action;
        final long nanos;
        /** Frames sent while it waited for its action's frame. */
        int waited;

        Queued(Outcome outcome, ActionRef action, long nanos) {
            this.outcome = outcome;
            this.action = action;
            this.nanos = nanos;
        }
    }

    /**
     * A cut frame. {@code index} counts cuts from the tap's start, as CultAC counts tick ends; a {@code dropped} frame
     * holds nothing and only counts as lost. {@code lostBefore} is set once it leaves the awaiting queue.
     */
    private static final class Tick {
        /** Empty once it is released. */
        CaptureRecords records;

        long bytes;
        long nanos;
        long index;
        boolean dropped;
        /** On protocol 5: its terrain records, by the index their record's id holds; null when none. */
        TerrainList terrain;
        /** The terrain records it left out, by index; null while none. */
        BitSet omittedTerrain;
        /** The client was sent a world while it was open. */
        boolean world;
        /** The actions tapped into it, kept or not. */
        List<ActionRef> actions = NO_ACTIONS;

        boolean missing = true;
        long conditions;
        long handled;
        List<IntakeWire.Flag> flags = List.of();
        List<IntakeWire.Setback> setbacks = List.of();
        IntakeWire.Target target;
        List<IntakeWire.Geometry> geometries = List.of();
        IntakeWire.Engine engine;
        int lostBefore;
        long reserved;
        /** The arrays its records hold, until it is released. */
        CapturePacketCopies copies;

        void init(CaptureRecords records, long bytes, long nanos, long index, boolean dropped) {
            this.records = records;
            this.bytes = bytes;
            this.nanos = nanos;
            this.index = index;
            this.dropped = dropped;
        }

        void resetForPool() {
            records = CaptureRecords.EMPTY;
            bytes = 0;
            nanos = 0;
            index = 0;
            dropped = false;
            terrain = null;
            omittedTerrain = null;
            world = false;
            actions = NO_ACTIONS;
            missing = true;
            conditions = 0;
            handled = 0;
            flags = List.of();
            setbacks = List.of();
            target = null;
            geometries = List.of();
            engine = null;
            lostBefore = 0;
            reserved = 0;
            copies = null;
        }
    }

    /**
     * Which ids to keep, by packet id; the service decides, per the client's protocol. Ids past {@link #MAX_PACKET_ID}
     * name no play packet and are ignored, as is every id past the first {@link #MAX_POLICY_IDS} of a list.
     */
    private record Policy(boolean[] serverbound, boolean[] clientbound, boolean[] dimension) {
        static boolean[] of(int[] ids) {
            int count = Math.min(ids.length, MAX_POLICY_IDS);
            int max = -1;
            for (int i = 0; i < count; i++) if (ids[i] <= MAX_PACKET_ID) max = Math.max(max, ids[i]);
            boolean[] allowed = new boolean[max + 1];
            for (int i = 0; i < count; i++) if (ids[i] >= 0 && ids[i] <= MAX_PACKET_ID) allowed[ids[i]] = true;
            return allowed;
        }

        static boolean has(boolean[] allowed, int id) {
            return id >= 0 && id < allowed.length && allowed[id];
        }
    }

    private final UUID player;
    private final IntakeWire.FrameBuilder builder = new IntakeWire.FrameBuilder();
    private final IntakeWire.VerdictWriter verdicts = new IntakeWire.VerdictWriter();

    private Sink sink;
    private boolean joined;
    private boolean preparing;
    private long firstNanos = Long.MIN_VALUE;
    private int preJoinFrames;
    private long frameReserved;
    /** The client was sent a world while the open frame was open. */
    private boolean frameWorld;
    /** A world the service never got: the next frame it takes starts with WORLD and META. */
    private boolean owedWorld;
    /** The client's dimension as the last clientbound packet tapped found it. */
    private int worldMinY;

    private int worldHeight;
    /** The open frame ran out of room for sections: they are not checked again until the next cut. */
    private boolean terrainFull;

    private Policy policy;
    private byte[] pendingJoin;
    private long base;
    private long lastNanos;
    /** {@code micros(lastNanos)}, from which the wire carries each record's advance. */
    private long lastMicros;
    /** The server tick of the last end-of-tick ping tapped; -1 before the first. */
    private long lastEndOfTick = -1;
    /** Tick ends the tap has cut since it started, joined or not. */
    private long cuts;
    /** {@link #cuts} at this capture's start; frame {@code seq}s count from here. */
    private long origin;

    private Session tapped;
    /** The clientbound ping's packet id, -1 while unknown. */
    private int pingPacket = -1;
    /** The serverbound pong's packet id, -1 while unknown. */
    private int pongPacket = -1;
    private static final int PENDING_MASK = IntakeWire.MAX_PENDING_PINGS - 1;
    /** On protocol 5: the wire ids of the pings sent as markers and not yet answered, oldest first. */
    private final int[] pendingRing = new int[IntakeWire.MAX_PENDING_PINGS];

    private int pendingHead;
    private int pendingSize;
    /** Overwritten ring entries during one send, packed as {@code (slot << 32) | (oldVal & 0xFFFFFFFFL)}. */
    private long[] pendingUndo = new long[8];

    private int undoCount;
    /** Pings the service has been sent since the JOIN; the last {@link #PING_HISTORY} wire ids, by ordinal. */
    private long pings;

    private final long[] pingIds = new long[PING_HISTORY];
    /** The engine state the service last got; null when it must be restated in full. */
    private IntakeWire.Engine lastEngine;
    /** Frames sent since the engine state was last restated in full. */
    private int sinceKeyframe;
    /** Whole frames dropped since the last one that left the awaiting queue. */
    private int lostFrames;
    /** Whole frames, sent ones included, the socket refused since the last one it took. */
    private int lostSending;

    private CaptureRecords frame = new CaptureRecords(MIN_FRAME_RECORDS);
    /** Record columns released frames left, for the next frames to reuse; their capacities sum to the spare bound. */
    private final CaptureRecords[] spareRecords = new CaptureRecords[MAX_SPARES];

    private int spares;
    private int spareCapacity;
    /** Released Tick holders kept for reuse across frames. */
    private final Tick[] spareTicks = new Tick[MAX_SPARES];

    private int spareTickCount;
    /** Released TerrainList holders kept for reuse across frames. */
    private final TerrainList[] spareTerrains = new TerrainList[MAX_SPARES];

    private int spareTerrainCount;
    /** The open frame's packet copies; null until it copies one. */
    private CapturePacketCopies copies;
    /** Packet copies released frames left, LIFO so quiet periods age out extra slots cleanly. */
    private final CapturePacketCopies[] spareCopies = new CapturePacketCopies[MAX_SPARE_COPIES];

    private int spareCopyCount;
    /** Where the last copy's bytes start in its array. */
    private int copiedAt;

    private final CapturePacketCopies.Budget copyBudget = new CapturePacketCopies.Budget();
    /** The latest clock a copy or cut has seen, against which idle copy capacity is trimmed. */
    private long copyClock = Long.MIN_VALUE;
    /** Counts captures; an action belongs to the one it was tapped under. */
    private long generation;
    /** The open frame's position of the last serverbound packet the tap saw; -1 when the frame does not hold it. */
    private int lastServerbound = -1;
    /** The actions tapped into the open frame, kept or not. */
    private List<ActionRef> actions = NO_ACTIONS;

    private final ArrayDeque<Queued> outcomes = new ArrayDeque<>();
    /** The outcomes in the frame being sent; back to the queue if the socket refuses it. */
    private List<Queued> sending = List.of();
    /** {@link #pings}'s result, reused across sends; only as many ids as it counted are read. */
    private long[] framePings = new long[4];

    private long frameBytes;
    private boolean overflow;
    private final ArrayDeque<Tick> awaiting = new ArrayDeque<>();
    private final ArrayDeque<Tick> held = new ArrayDeque<>();
    /** What this frame's probe markers add once resolved; only touched while sending. */
    private long resolvedExtra;

    private long heldBytes;

    /** The client protocol's chunk packets; null until set. */
    private ChunkIds chunkIds;
    /** Reads chunk packets into capture extension 1's headers; null until set. */
    private ChunkHeaders headers;
    /** Whether the player is watched now; read only for chunk and block-change packets. */
    private BooleanSupplier watched = () -> false;

    /** The player's simulation world, which protocol 5 sends its terrain from; null until set. */
    private Sections.Terrain terrain;
    /** What takes player-written text out of packets before they are kept; null until set. */
    private PlayerText text;

    private final PlayerText.TeamNames teams = new PlayerText.TeamNames();
    private final PlayerText.Reader reader = new PlayerText.Reader();

    private final Sections sections = new Sections();
    /** The open frame's terrain records, in the order put; each record's id is its index here; null while empty. */
    private TerrainList framedTerrain;
    /** Bytes of the open frame's section records. */
    private long framedTerrainBytes;

    private final Sections.Out terrainOut = new Sections.Out() {
        @Override
        public boolean put(int kind, byte[] body, long section, long nanos) {
            return putTerrain(kind, body, section, nanos);
        }

        @Override
        public boolean put(int kind, Sections.Body body, long section, long nanos) {
            return putTerrain(kind, body, section, nanos);
        }

        @Override
        public long room() {
            long room = CaptureStream.this.room();
            return framedTerrainBytes == 0
                    ? room
                    : Math.min((long) sink.maxFrameBytes() / 2 - framedTerrainBytes, room);
        }

        @Override
        public long maxRoom() {
            return Math.min(MAX_CLIENTBOUND_BYTES, (long) sink.maxFrameBytes() - RELEASE_HEADROOM);
        }

        @Override
        public boolean backlogged() {
            return sink.backlogged();
        }

        @Override
        public boolean startOver(long nanos) {
            int minY = terrain.minSection() * 16;
            int height = (terrain.maxSection() - terrain.minSection() + 1) * 16;
            return putTerrain(IntakeWire.WORLD, IntakeWire.world(minY, height), Sections.NONE, nanos);
        }
    };

    /** The joined socket's terms; {@link CloudConnection.Terms#NONE} while not joined. */
    private CloudConnection.Terms terms = CloudConnection.Terms.NONE;
    /** The joined socket's {@code textStripped}; true while not joined. */
    private boolean textStripped = true;

    public CaptureStream(UUID player) {
        this.player = player;
    }

    /** The tap starts after CultAC has handled {@code tickEnds} tick ends, so its cuts count on from there. */
    public void start(long tickEnds) {
        cuts = tickEnds;
    }

    /** The client protocol's clientbound ping id, so VELOCITY can name the ping that proves a velocity. */
    public void pingPacket(int id) {
        if (pingPacket == id) return;
        pingPacket = id;
        frame.recountPings(id);
        for (Tick tick : awaiting) tick.records.recountPings(id);
        for (Tick tick : held) tick.records.recountPings(id);
    }

    /** The client protocol's serverbound pong id, so protocol 5 can send pongs as markers. */
    public void pongPacket(int id) {
        pongPacket = id;
    }

    /** The client protocol's chunk packets, which protocol 5 leaves out as its terrain goes as sections. */
    public void chunks(ChunkIds ids) {
        chunkIds = ids;
    }

    /** What reads the client protocol's chunk packets into headers. */
    public void headers(ChunkHeaders headers) {
        this.headers = headers;
    }

    /** Whether the player is watched, read on the event loop for chunk and block-change packets only. */
    public void watched(BooleanSupplier watched) {
        this.watched = watched;
    }

    /** The player's simulation world, read on the event loop: protocol 5's terrain. */
    public void terrain(Sections.Terrain terrain) {
        this.terrain = terrain;
    }

    /** The client protocol's {@link PlayerText}, applied to each packet before it is kept. */
    public void text(PlayerText text) {
        this.text = text;
    }

    public boolean joined() {
        return joined;
    }

    /** The tick-end count this capture's frames count from: tick end {@code n} cuts frame {@code n - origin - 1}. */
    public long origin() {
        return origin;
    }

    public boolean capturing() {
        return joined || preparing;
    }

    public boolean preparing() {
        return preparing;
    }

    /**
     * Retains only the initial capture; {@code sink}'s budget also belongs to its first JOIN's sink. Its chunk and block
     * packets are dropped: the terrain goes out as sections once joined.
     */
    public void prepare(Sink sink) {
        this.sink = sink;
        preparing = true;
        origin = cuts;
    }

    /** The first retained record's clock zero, or the JOIN's when there is no initial capture. */
    public long baseNanos(long joinNanos) {
        return preparing && firstNanos != Long.MIN_VALUE ? firstNanos : joinNanos;
    }

    /**
     * Starts a capture on {@code sink}, keeping the initial capture when present. Every later JOIN starts a new
     * clock and frame count. A JOIN the socket would not take is tried again at each tick end until it does.
     */
    public void join(Sink sink, byte[] join, long baseNanos, Session session) {
        baseNanos = baseNanos(baseNanos);
        if (preparing) {
            preparing = false;
            if (tapped == null) tapped = session;
        } else {
            reset();
            origin = cuts;
            tapped = session;
        }
        this.sink = sink;
        joined = true;
        base = baseNanos;
        terms = sink.terms();
        textStripped = sink.textStripped();
        if (!sink.send(join)) pendingJoin = join;
        if (terms.sections() && terrain != null) {
            sections.open(terrain, terms.chunkRadius(), terms.sectionRadius());
            terrainFull = !sections.restart(terrainOut, baseNanos);
        }
    }

    /** The service answered the JOIN: frames held for it go out, filtered as it asks. */
    public void capture(int[] serverbound, int[] clientbound, int[] dimension) {
        if (!joined) return;
        policy = new Policy(Policy.of(serverbound), Policy.of(withoutTerrain(clientbound)), Policy.of(dimension));
        teams.scoreboard.clear();
        Tick tick;
        while ((tick = held.poll()) != null) {
            try {
                send(tick);
            } finally {
                release(tick);
                recycle(tick);
            }
        }
    }

    /**
     * On protocol 5, the ids asked for less the chunk and block packets, whose terrain goes out as sections; capture
     * extension 1 keeps the block updates and forgets, which go out only while the player is watched.
     */
    private int[] withoutTerrain(int[] clientbound) {
        ChunkIds ids = chunkIds;
        if (ids == null) return clientbound;
        boolean extended = terms.extended();
        return Arrays.stream(clientbound)
                .filter(id -> id != ids.levelChunk()
                        && (extended || id != ids.forget() && id != ids.blockUpdate() && id != ids.sectionUpdate()))
                .toArray();
    }

    /**
     * A clientbound packet crossed with CultAC's session facts and the client's world bounds ({@code minY},
     * {@code height}) as they were when it was sent, whether the packet is kept or not. A game mode change outside a
     * login or respawn becomes a META record of its own; a login's or respawn's facts go out with its WORLD record. A login
     * or respawn while the open frame is dropped is owed as WORLD and META, with the facts as they are when a frame next
     * goes.
     */
    public void observe(Session session, int minY, int height, long nanos) {
        if (!capturing()) return;
        worldMinY = minY;
        worldHeight = height;
        // A login or respawn: the sections of the world the client leaves will never be shown.
        if (session != tapped && session.world()) {
            sections.forget();
            if (!overflow) frameWorld = true;
        }
        if (session == tapped) return;
        if (overflow) {
            if (session.world()) {
                tapped = session;
                owedWorld = true;
            }
            return;
        }
        Session previous = tapped;
        tapped = session;
        if (session.world()) return;
        if (session.gameMode() == null || session.gameMode().equals(previous == null ? null : previous.gameMode())) {
            return;
        }
        byte[] meta = IntakeWire.meta(null, session.gameMode(), null);
        put(IntakeWire.META, -1, meta, 0, meta.length, nanos, 0, 0, session, 0, false);
    }

    /** The player's own combat settings, read once they are in the world, as a META record in the open frame. */
    public void settings(Map<String, String> settings, long nanos) {
        if (!capturing() || overflow || settings.isEmpty()) return;
        byte[] meta = IntakeWire.meta(settings);
        put(IntakeWire.META, -1, meta, 0, meta.length, nanos, 0, 0, tapped, 0, false);
    }

    /**
     * Clientbound packet {@code id} is written to the client, tapped or not; -1 for one written outside play, which
     * leaves what each display slot shows unknown.
     */
    public void written(int id) {
        if (id < 0) teams.scoreboard.unshown();
        else if (text != null && text.showsObjectives(id)) teams.scoreboard.expect();
    }

    /** Whether a packet would be kept, so its bytes are copied only then. */
    public boolean wants(int kind, int id) {
        if (!capturing() || overflow || id < 0) return false;
        if (kind == IntakeWire.CLIENTBOUND && terrainPacket(id)) return watchedTerrain(id);
        Policy known = policy;
        // Once the service has answered, what it does not want is not even held.
        if (known == null) return true;
        if (kind == IntakeWire.SERVERBOUND) return Policy.has(known.serverbound(), id);
        return Policy.has(known.clientbound(), id) || Policy.has(known.dimension(), id);
    }

    public void tap(int kind, int id, byte[] bytes, long nanos, int minY, int height, Session session) {
        tap(kind, id, bytes, nanos, minY, height, session, 0);
    }

    /**
     * As {@link #tap(int, int, byte[], long, int, int, Session, int)}, for a packet {@link #wants} keeps: a copy of
     * {@code source}'s readable bytes, which stay the caller's, lives until the open frame is sent, dropped or reset.
     */
    public void tap(int kind, int id, ByteBuf source, long nanos, int minY, int height, Session session, int pingKind) {
        int length = source.readableBytes();
        byte[] bytes = copy(source, nanos);
        tap(kind, id, bytes, copiedAt, length, nanos, minY, height, session, pingKind);
    }

    /** A copy of {@code source}'s readable bytes, from {@link #copiedAt} in the array returned. */
    private byte[] copy(ByteBuf source, long nanos) {
        copyClock = Math.max(copyClock, nanos);
        copiedAt = 0;
        if (source.readableBytes() > CapturePacketCopies.MAX_PACKET_BYTES) return FrameCopies.bytes(source);
        if (copies == null) {
            copies = takeSpareCopies(false, nanos);
            if (copies == null) return FrameCopies.bytes(source);
        }
        byte[] bytes = copies.copy(source, nanos);
        copiedAt = copies.offset();
        return bytes;
    }

    /** Reusable packet-copy capacity this stream's pools hold, bookkeeping included. */
    long pooledBytes() {
        return copyBudget.bytes();
    }

    private CapturePacketCopies takeSpareCopies(boolean forTerrain, long nanos) {
        if (spareCopyCount > 0) {
            if (forTerrain
                    && spareCopyCount > 1
                    && !spareCopies[spareCopyCount - 1].hasTerrainChunks()
                    && spareCopies[0].hasTerrainChunks()) {
                CapturePacketCopies tmp = spareCopies[0];
                spareCopies[0] = spareCopies[spareCopyCount - 1];
                spareCopies[spareCopyCount - 1] = tmp;
            }
            CapturePacketCopies reused = spareCopies[--spareCopyCount];
            spareCopies[spareCopyCount] = null;
            return reused;
        }
        return CapturePacketCopies.of(copyBudget, nanos);
    }

    private void releaseCopies(CapturePacketCopies released) {
        if (released == null) return;
        released.clear(copyClock);
        if (spareCopyCount < MAX_SPARE_COPIES) spareCopies[spareCopyCount++] = released;
        else released.release();
    }

    /** As {@link #tap(int, int, byte[], long, int, int, Session)}, for a ping of {@code PingKind} {@code pingKind}. */
    public void tap(int kind, int id, byte[] bytes, long nanos, int minY, int height, Session session, int pingKind) {
        tap(kind, id, bytes, 0, bytes.length, nanos, minY, height, session, pingKind);
    }

    private void tap(
            int kind,
            int id,
            byte[] bytes,
            int offset,
            int length,
            long nanos,
            int minY,
            int height,
            Session session,
            int pingKind) {
        if (kind == IntakeWire.CLIENTBOUND) {
            worldMinY = minY;
            worldHeight = height;
        } else if (kind == IntakeWire.SERVERBOUND) {
            lastServerbound = -1;
        }
        if (!capturing() || overflow) return;
        if (kind == IntakeWire.CLIENTBOUND && terrainPacket(id) && !watchedTerrain(id)) return;
        boolean unstripped = false;
        if (text != null) {
            boolean serverbound = kind == IntakeWire.SERVERBOUND;
            // Before JOIN the socket's textStripped is unknown: such a packet waits for it in the held frames.
            unstripped = preparing && text.unstripped(!serverbound, id);
            boolean stripped = textStripped && !unstripped;
            if (!serverbound) teams.scoreboard.tapping(cuts + 1);
            byte[] kept = serverbound
                    ? text.serverbound(id, bytes, offset, length, stripped, reader)
                    : text.clientbound(id, bytes, offset, length, stripped, teams, reader);
            if (kept == null) return;
            if (kept != bytes) {
                bytes = kept;
                offset = 0;
                length = kept.length;
            }
        }
        if (kind == IntakeWire.SERVERBOUND && !terrainFull) terrainFull = !sections.check(terrainOut, nanos);
        if (put(kind, id, bytes, offset, length, nanos, minY, height, session, pingKind, unstripped)
                && kind == IntakeWire.SERVERBOUND) lastServerbound = frame.size() - 1;
    }

    /** A serverbound packet crossed the tap without being kept. */
    public void skipped() {
        lastServerbound = -1;
    }

    /** The serverbound packet the tap saw last, as an outcome names it; null while nothing is captured. */
    public ActionRef action() {
        if (!capturing()) return null;
        ActionRef action = new ActionRef(generation, lastServerbound);
        if (actions.size() == MAX_OPEN_ACTIONS) {
            lose(actions);
            actions = NO_ACTIONS;
        }
        if (actions == NO_ACTIONS) actions = new ArrayList<>();
        actions.add(action);
        return action;
    }

    /**
     * Queues an outcome for the VERDICT of a frame sent after the one holding its {@code action} (null when it names
     * none); {@code nanos} is when it was seen. Dropped and counted while nothing is captured, when its action belongs
     * to an earlier capture, or when the queue is full.
     */
    public void outcome(Outcome outcome, ActionRef action, long nanos) {
        if (!capturing()
                || action != null && action.generation != generation
                || outcomes.size() >= MAX_QUEUED_OUTCOMES) {
            outcomesDropped.incrementAndGet();
            return;
        }
        outcomes.add(new Queued(outcome, action, nanos));
    }

    private static void lose(List<ActionRef> lost) {
        for (int i = 0; i < lost.size(); i++) lost.get(i).state = ActionRef.LOST;
    }

    /** On protocol 5, whether a clientbound packet loads, forgets or changes terrain, which never goes out as one. */
    private boolean terrainPacket(int id) {
        ChunkIds ids = chunkIds;
        return ids != null
                && (id == ids.levelChunk()
                        || id == ids.forget()
                        || id == ids.blockUpdate()
                        || id == ids.sectionUpdate());
    }

    /**
     * Whether a block update, section update or forget goes out as it was sent: the policy kept it under capture
     * extension 1 and the player is watched. A chunk packet never does.
     */
    private boolean watchedTerrain(int id) {
        Policy known = policy;
        return known != null
                && id != chunkIds.levelChunk()
                && Policy.has(known.clientbound(), id)
                && watched.getAsBoolean();
    }

    /**
     * A clientbound packet passed: when it loads or forgets a chunk, the socket took capture extension 1 and the player
     * is watched, its {@code chunk_header} record goes into the open frame. {@code packet} is read in place and left as
     * it is.
     */
    public void header(int id, ByteBuf packet, long nanos) {
        ChunkIds ids = chunkIds;
        if (ids == null || id < 0 || id != ids.levelChunk() && id != ids.forget()) return;
        if (!joined || overflow || policy == null || headers == null || !terms.extended() || !watched.getAsBoolean())
            return;
        byte[] body = headers.read(packet, id == ids.forget());
        if (body != null) put(IntakeWire.CHUNK_HEADER, -1, body, 0, body.length, nanos, 0, 0, tapped, 0, false);
    }

    /** A record of protocol 5's terrain into the open frame; false when the frame dropped it. */
    private boolean putTerrain(int kind, byte[] body, long section, long nanos) {
        int id = framedTerrain == null ? 0 : framedTerrain.size();
        if (!put(kind, id, body, 0, body.length, nanos, 0, 0, tapped, 0, false)) return false;
        if (framedTerrain == null) framedTerrain = takeTerrainList();
        framedTerrain.add(kind, section);
        if (kind == IntakeWire.SECTION) framedTerrainBytes += body.length;
        return true;
    }

    /** As {@link #putTerrain(int, byte[], long, long)}, the body written into the open frame's copies. */
    private boolean putTerrain(int kind, Sections.Body body, long section, long nanos) {
        if (overflow) return false;
        int length = body.length();
        byte[] bytes = terrainCopy(length, nanos);
        int offset = copiedAt;
        body.write(bytes, offset);
        int id = framedTerrain == null ? 0 : framedTerrain.size();
        if (!put(kind, id, bytes, offset, length, nanos, 0, 0, tapped, 0, false)) {
            if (copies != null) copies.abandon(bytes, offset, length);
            return false;
        }
        if (framedTerrain == null) framedTerrain = takeTerrainList();
        framedTerrain.add(kind, section);
        if (kind == IntakeWire.SECTION) framedTerrainBytes += length;
        return true;
    }

    /** Room for a terrain record of {@code length} bytes, from {@link #copiedAt} in the array returned. */
    private byte[] terrainCopy(int length, long nanos) {
        copyClock = Math.max(copyClock, nanos);
        copiedAt = 0;
        if (copies == null) {
            copies = takeSpareCopies(true, nanos);
            if (copies == null) return new byte[length];
        }
        if (spareCopyCount > 0
                && copies.needsTerrainBudget(length)
                && !copyBudget.fits(
                        CapturePacketCopies.TERRAIN_CHUNK_BYTES
                                + CapturePacketCopies.TERRAIN_BOOK_BYTES
                                + CapturePacketCopies.PACKET_RESERVE_BYTES)) {
            spareCopies[0].release();
            int last = --spareCopyCount;
            for (int i = 0; i < last; i++) spareCopies[i] = spareCopies[i + 1];
            spareCopies[last] = null;
        }
        byte[] bytes = copies.reserve(length, nanos);
        copiedAt = copies.offset();
        return bytes;
    }

    private TerrainList takeTerrainList() {
        if (spareTerrainCount > 0) {
            TerrainList reused = spareTerrains[--spareTerrainCount];
            spareTerrains[spareTerrainCount] = null;
            return reused;
        }
        return new TerrainList();
    }

    private void recycleTerrainList(TerrainList list) {
        if (list == null) return;
        list.clear();
        if (spareTerrainCount < MAX_SPARES && list.keepable()) spareTerrains[spareTerrainCount++] = list;
    }

    /** Terrain records that never reached the service are owed again. */
    private void lostTerrain(TerrainList records, BitSet only) {
        if (records == null) return;
        for (int i = 0; i < records.size(); i++) {
            if (only == null || only.get(i)) sections.lost(records.kind(i), records.section(i));
        }
    }

    /** Protocol 5: the simulation world loaded, or loaded again, the column at chunk {@code x}, {@code z}. */
    public void columnLoaded(int x, int z, long nanos) {
        if (joined && !sections.columnLoaded(x, z, terrainOut, nanos, terrainFull || overflow)) terrainFull = true;
    }

    /** Protocol 5: the simulation world unloaded the column at chunk {@code x}, {@code z}. */
    public void columnUnloaded(int x, int z, long nanos) {
        if (joined && !sections.columnUnloaded(x, z, terrainOut, nanos, terrainFull || overflow)) terrainFull = true;
    }

    /** Protocol 5: the simulation world set a block to the server's block state {@code state}. */
    public void blockChanged(int x, int y, int z, int state, long nanos) {
        if (joined) sections.block(x, y, z, state, terrainOut, nanos);
    }

    Sections sections() {
        return sections;
    }

    /** Adds a record to the open frame; false when it passed a cap, and the frame was dropped unless terrain waits. */
    private boolean put(
            int kind,
            int id,
            byte[] bytes,
            int offset,
            int length,
            long nanos,
            int minY,
            int height,
            Session session,
            int pingKind,
            boolean unstripped) {
        if (overflow) return false;
        if (frameBytes + length + (long) (frame.size() + 1) * RECORD_OVERHEAD_BYTES > MAX_OPEN_FRAME_BYTES) {
            dropOpen();
            return false;
        }
        if (!reserve(length + (long) RECORD_OVERHEAD_BYTES, terrainRecord(kind))) return false;
        if (preparing && firstNanos == Long.MIN_VALUE) firstNanos = nanos;
        long serverTick = kind != IntakeWire.CLIENTBOUND
                ? -1
                : pingKind == IntakeWire.PING_END_OF_TICK || lastEndOfTick < 0 ? lastEndOfTick : lastEndOfTick + 1;
        boolean ping = kind == IntakeWire.CLIENTBOUND && pingPacket >= 0 && id == pingPacket;
        frame.add(
                kind, nanos, id, bytes, offset, length, minY, height, session, serverTick, pingKind, unstripped, ping);
        frameBytes += length;
        return true;
    }

    /** Protocol 5's section, block and section_gone records, which stay outside the frame's server-tick chain. */
    private static boolean terrainRecord(int kind) {
        return kind == IntakeWire.SECTION || kind == IntakeWire.BLOCK || kind == IntakeWire.SECTION_GONE;
    }

    /**
     * Room the open frame has left for terrain, within the player's budget and the server's once the frame's verdict
     * is reserved.
     */
    private long room() {
        return Math.min(
                Math.min(
                        MAX_OPEN_FRAME_BYTES - frameBytes - (long) frame.size() * RECORD_OVERHEAD_BYTES,
                        (long) sink.maxFrameBytes() - RELEASE_HEADROOM - frameBytes),
                Math.min(MAX_PRE_JOIN_BYTES - heldBytes, sink.holdRoom()) - VERDICT_BYTES);
    }

    /**
     * Takes {@code bytes} for the open frame from the player's budget and the server's shared one; false when either
     * is spent, and the open frame is dropped, unless only the shared one is spent and {@code waits}.
     */
    private boolean reserve(long bytes, boolean waits) {
        if (heldBytes + bytes > MAX_PRE_JOIN_BYTES) {
            dropOpen();
            return false;
        }
        if (!sink.hold(bytes)) {
            if (!waits) dropOpen();
            return false;
        }
        heldBytes += bytes;
        frameReserved += bytes;
        return true;
    }

    /**
     * The open frame passed a cap: it is dropped and its reservation goes back; before the first JOIN the initial
     * capture ends instead.
     */
    private void dropOpen() {
        if (preparing) {
            reset();
            return;
        }
        overflow = true;
        teams.scoreboard.lost(cuts + 1);
        lastServerbound = -1;
        for (int i = 0; i < actions.size(); i++) actions.get(i).position = -1;
        if (frameWorld) owedWorld = true;
        frameWorld = false;
        if (frame.capacity() <= MAX_SPARE_RECORDS) frame.clear();
        else frame = new CaptureRecords(MIN_FRAME_RECORDS);
        frameBytes = 0;
        if (copies != null) copies.clear(copyClock);
        releaseOpen();
        TerrainList terrain = framedTerrain;
        framedTerrain = null;
        framedTerrainBytes = 0;
        lostTerrain(terrain, null);
        recycleTerrainList(terrain);
    }

    private void releaseOpen() {
        if (frameReserved != 0) sink.release(frameReserved);
        heldBytes -= frameReserved;
        frameReserved = 0;
    }

    /**
     * Server tick {@code serverTick} has ended on the wire, at its place among the tapped records and before an
     * end-of-tick ping CultAC writes for it. The open frame's clientbound records tapped since the last tick end went
     * out in this tick, whichever tick they were tapped with.
     */
    public void endOfTick(long serverTick) {
        for (int i = frame.size() - 1; i >= 0; i--) {
            if (frame.kind(i) != IntakeWire.CLIENTBOUND) continue;
            long tapped = frame.serverTick(i);
            if (tapped >= 0 && tapped <= lastEndOfTick) break;
            if (tapped != serverTick) frame.serverTick(i, serverTick);
        }
        lastEndOfTick = serverTick;
    }

    /** The client ended a tick: its frame is complete, and waits for CultAC's verdict on it. */
    public void cut(long nanos) {
        List<ActionRef> cutActions = complete(nanos);
        cuts++;
        if (cutActions == null) return;
        awaiting.add(takeOpen(nanos, cuts, cutActions));
        if (awaiting.size() > MAX_AWAITING) leaveQueue(awaiting.poll());
    }

    /**
     * Completes the open frame, still tick end {@code cuts + 1}, with its terrain and its verdict's reservation; its
     * actions, or null when the frame is not kept and they are lost.
     */
    private List<ActionRef> complete(long nanos) {
        copyClock = Math.max(copyClock, nanos);
        for (int i = spareCopyCount - 1; i >= 0; i--) {
            CapturePacketCopies candidate = spareCopies[i];
            if (copyClock - candidate.lastUse() > CapturePacketCopies.IDLE_NANOS) {
                candidate.release();
                int last = --spareCopyCount;
                for (int j = i; j < last; j++) spareCopies[j] = spareCopies[j + 1];
                spareCopies[last] = null;
            }
        }
        if (pendingJoin != null && sink.send(pendingJoin)) pendingJoin = null;
        List<ActionRef> cutActions = actions;
        actions = NO_ACTIONS;
        lastServerbound = -1;
        if (!capturing()) {
            lose(cutActions);
            return null;
        }
        if (preparing) {
            if (++preJoinFrames > MAX_PRE_JOIN_FRAMES) {
                lose(cutActions);
                reset();
                return null;
            }
            if (firstNanos == Long.MIN_VALUE) firstNanos = nanos;
        }
        if (!overflow && !terrainFull) sections.check(terrainOut, nanos);
        terrainFull = false;
        if (capturing() && !overflow) reserve(VERDICT_BYTES, false);
        if (!capturing()) {
            lose(cutActions);
            return null;
        }
        return cutActions;
    }

    /** The open frame as the frame of tick end {@code index}, holding {@code cutActions}; a new frame opens. */
    private Tick takeOpen(long nanos, long index, List<ActionRef> cutActions) {
        CaptureRecords records = frame;
        if (records.isEmpty()) records = CaptureRecords.EMPTY;
        else {
            int presize = CaptureRecords.roundedCapacity(
                    Math.clamp(records.size(), MIN_FRAME_RECORDS, MAX_PRESIZED_RECORDS));
            if (spares > 0) {
                frame = spareRecords[--spares];
                spareRecords[spares] = null;
                spareCapacity -= frame.capacity();
                frame.reserve(presize);
            } else frame = new CaptureRecords(presize);
        }
        Tick tick;
        if (spareTickCount > 0) {
            tick = spareTicks[--spareTickCount];
            spareTicks[spareTickCount] = null;
        } else {
            tick = new Tick();
        }
        tick.init(records, frameBytes, nanos, index, overflow);
        tick.reserved = frameReserved;
        tick.copies = copies;
        copies = null;
        tick.terrain = framedTerrain;
        tick.world = frameWorld;
        tick.actions = cutActions;
        for (int i = 0; i < cutActions.size(); i++) {
            ActionRef action = cutActions.get(i);
            action.frameSeq = index - origin - 1;
            action.state = ActionRef.CUT;
        }
        frameBytes = 0;
        frameReserved = 0;
        overflow = false;
        frameWorld = false;
        framedTerrain = null;
        framedTerrainBytes = 0;
        return tick;
    }

    /**
     * CultAC received its {@code tickEnd}th tick end, counted as the tap counts cuts, and this is its tick-end handler's
     * {@code handled}th run on the same count, with the checks that flagged during that tick in flag order, the
     * crosshair's sight of the last attacked target, the tick's attack geometries and prediction engine state. Frames
     * before that one go out marked missing; a verdict whose frame is gone is dropped.
     */
    public void verdict(
            long tickEnd,
            long handled,
            long conditions,
            List<IntakeWire.Flag> flags,
            IntakeWire.Target target,
            List<IntakeWire.Geometry> geometries,
            IntakeWire.Engine engine) {
        verdict(tickEnd, handled, conditions, flags, List.of(), target, geometries, engine);
    }

    /** As the other {@code verdict}, with the setbacks sent during the tick. */
    public void verdict(
            long tickEnd,
            long handled,
            long conditions,
            List<IntakeWire.Flag> flags,
            List<IntakeWire.Setback> setbacks,
            IntakeWire.Target target,
            List<IntakeWire.Geometry> geometries,
            IntakeWire.Engine engine) {
        Tick tick;
        while ((tick = awaiting.peek()) != null && tick.index < tickEnd) leaveQueue(awaiting.poll());
        if (tick == null || tick.index != tickEnd) return;
        awaiting.poll();
        tick.missing = false;
        tick.conditions = conditions;
        tick.handled = handled;
        tick.flags = flags;
        tick.setbacks = setbacks;
        tick.target = target;
        tick.geometries = geometries;
        tick.engine = engine;
        leaveQueue(tick);
    }

    /** A frame is done waiting for its verdict: it goes out, or is held for the service's answer. */
    private void leaveQueue(Tick tick) {
        if (tick.dropped) {
            try {
                release(tick);
                teams.scoreboard.lost(tick.index);
                lostFrames++;
                lose(tick.actions);
                settle(tick, false);
            } finally {
                recycle(tick);
            }
            return;
        }
        tick.lostBefore = lostFrames;
        lostFrames = 0;
        if (policy != null) {
            try {
                send(tick);
            } finally {
                release(tick);
                recycle(tick);
            }
        } else {
            held.add(tick);
        }
    }

    private void release(Tick tick) {
        if (tick.reserved != 0) sink.release(tick.reserved);
        heldBytes -= tick.reserved;
        tick.reserved = 0;
        releaseCopies(tick.copies);
        tick.copies = null;
        CaptureRecords records = tick.records;
        if (records == CaptureRecords.EMPTY) return;
        tick.records = CaptureRecords.EMPTY;
        records.clear();
        if (spares < MAX_SPARES && spareCapacity + records.capacity() <= MAX_SPARE_RECORDS) {
            spareRecords[spares++] = records;
            spareCapacity += records.capacity();
        }
    }

    private void recycle(Tick tick) {
        recycleTerrainList(tick.terrain);
        tick.resetForPool();
        if (spareTickCount < MAX_SPARES) spareTicks[spareTickCount++] = tick;
    }

    /** A frame's terrain records are done with: those it did not carry to the service are owed again. */
    private void settle(Tick tick, boolean sent) {
        if (!sent) lostTerrain(tick.terrain, null);
        else if (tick.omittedTerrain != null) lostTerrain(tick.terrain, tick.omittedTerrain);
    }

    /**
     * Writes a tick as a FRAME, keeping what the policy asks for; a login or respawn becomes a WORLD record. A world the
     * service never got starts the next frame it takes, as WORLD and META.
     */
    private void send(Tick tick) {
        int maxFrameBytes = sink.maxFrameBytes();
        long before = lastNanos;
        long beforeMicros = lastMicros;
        int lost = tick.lostBefore + lostSending;
        builder.clear();
        int savedPendingHead = pendingHead;
        int savedPendingSize = pendingSize;
        undoCount = 0;
        long seq = tick.index - origin - 1;
        List<byte[]> carried = outcomes();
        int framePingCount = pings(tick);
        IntakeWire.Engine engine = tick.missing ? null : tick.engine;
        IntakeWire.Engine last = lost > 0 || sinceKeyframe >= IntakeWire.KEYFRAME_FRAMES ? null : lastEngine;
        int verdict = writeVerdict(tick, engine, last, pingOrdinal(velocityPing(engine), framePingCount), seq, carried);
        int headroom = FRAME_HEADROOM + verdict;
        boolean gap = lost > 0;
        boolean scoresLost = false;
        CaptureRecords records = tick.records;
        if (gap) {
            long at = records.isEmpty() ? tick.nanos : records.nanos(0);
            record(IntakeWire.GAP, at, IntakeWire.gap(lost));
        }
        Policy activePolicy = policy;
        boolean[] sbPolicy = activePolicy.serverbound();
        boolean[] cbPolicy = activePolicy.clientbound();
        boolean[] dimPolicy = activePolicy.dimension();
        boolean owed = owedWorld && dimPolicy.length > 0;
        if (owed) {
            long at = records.isEmpty() ? tick.nanos : records.nanos(0);
            if (IntakeWire.validDimension(worldMinY, worldHeight)) {
                record(IntakeWire.WORLD, at, IntakeWire.world(worldMinY, worldHeight));
            }
            byte[] meta =
                    tapped == null ? null : IntakeWire.meta(tapped.entityId(), tapped.gameMode(), tapped.dimension());
            if (meta != null) record(IntakeWire.META, at, meta);
        }
        boolean lostWorld = false;
        boolean hasServerTicks = lastEndOfTick >= 0 && records.unstampedClientbound() == 0;
        int serverbound = 0;
        int nextAction = 0;
        List<ActionRef> tickActions = tick.actions;
        int actionCount = tickActions.size();
        long previousTick = -1;
        resolvedExtra = 0;
        long[] emitted = framePings;
        int pingAt = -1;
        int emittedPings = 0;
        boolean stripText = textStripped;
        int recordCount = records.size();
        for (int index = 0; index < recordCount; index++) {
            if (stripText && records.unstripped(index)) continue;
            int rawKind = records.kind(index);
            int kind = rawKind;
            int id = records.id(index);
            byte[] payload = records.bytes(index);
            int offset = records.offset(index);
            int length = records.length(index);
            int tappedLength = length;
            byte[] meta = null;
            int limit;
            long probe = NO_WIRE_ID;
            boolean ping = false;
            switch (rawKind) {
                case IntakeWire.SERVERBOUND -> {
                    if (!Policy.has(sbPolicy, id)) continue;
                    limit = MAX_SERVERBOUND_BYTES;
                    if (id == pongPacket)
                        probe = IntakeWire.bareId(payload, offset, length, pongPacket, NO_WIRE_ID);
                }
                case IntakeWire.META -> limit = MAX_META_BYTES;
                case IntakeWire.SECTION, IntakeWire.BLOCK, IntakeWire.SECTION_GONE, IntakeWire.CHUNK_HEADER ->
                    limit = MAX_CLIENTBOUND_BYTES;
                case IntakeWire.WORLD -> limit = 16;
                default -> {
                    if (framePingCount > 0 && rawKind == IntakeWire.CLIENTBOUND && id == pingPacket) {
                        ping = true;
                        pingAt++;
                    }
                    if (Policy.has(dimPolicy, id)) {
                        Session session = records.session(index);
                        meta = IntakeWire.meta(session.entityId(), session.gameMode(), session.dimension());
                        if (!IntakeWire.validDimension(records.minY(index), records.height(index))) {
                            if (meta != null && fits(meta.length, maxFrameBytes, headroom))
                                record(IntakeWire.META, records.nanos(index), meta);
                            continue;
                        }
                        kind = IntakeWire.WORLD;
                        payload = IntakeWire.world(records.minY(index), records.height(index));
                        offset = 0;
                        length = payload.length;
                        limit = 16;
                    } else if (Policy.has(cbPolicy, id)) {
                        limit = MAX_CLIENTBOUND_BYTES;
                        if (ping) {
                            probe = IntakeWire.bare(length, pingPacket) ? framePings[pingAt] : NO_WIRE_ID;
                            if (probe != NO_WIRE_ID) {
                                kind = IntakeWire.PING_MARKER;
                                payload = NO_BODY;
                                offset = 0;
                                length = 0;
                            }
                        }
                    } else {
                        continue;
                    }
                }
            }
            int resolved = kind == IntakeWire.PING_MARKER ? tappedLength : length;
            if (length > limit || !fits(resolved + (meta == null ? 0 : meta.length), maxFrameBytes, headroom)) {
                // What the service would refuse becomes a gap; one per run of them.
                if (!gap) record(IntakeWire.GAP, records.nanos(index), IntakeWire.gap(0));
                gap = true;
                if (kind == IntakeWire.CLIENTBOUND && !scoresLost) {
                    teams.scoreboard.lost(tick.index);
                    scoresLost = true;
                }
                if (terrainRecord(rawKind) || rawKind == IntakeWire.WORLD) {
                    omitted(tick).set(id);
                } else if (kind == IntakeWire.WORLD) {
                    lostWorld = true;
                    sections.lost(IntakeWire.WORLD, Sections.NONE);
                }
                continue;
            }
            gap = false;
            if (ping) {
                if (pingAt != emittedPings && emitted == framePings) emitted = framePings.clone();
                emitted[emittedPings++] = framePings[pingAt];
            }
            int skipped = 0;
            if (probe != NO_WIRE_ID) {
                if (kind == IntakeWire.PING_MARKER) {
                    pushPending((int) probe);
                    resolvedExtra += growth(0, tappedLength);
                } else {
                    int answered = answerPending((int) probe);
                    if (answered == 0) {
                        kind = IntakeWire.PONG_MARKER;
                        payload = NO_BODY;
                        offset = 0;
                        length = 0;
                        resolvedExtra += growth(0, tappedLength);
                    } else if (answered > 0) {
                        skipped = answered;
                    }
                }
            }
            if (kind == IntakeWire.CLIENTBOUND || kind == IntakeWire.PING_MARKER) {
                int tickDelta = 0;
                if (hasServerTicks) {
                    long serverTick = records.serverTick(index);
                    if (serverTick != previousTick) {
                        if (previousTick < 0) builder.serverTick(serverTick);
                        else tickDelta = Math.toIntExact(serverTick - previousTick);
                        previousTick = serverTick;
                    }
                }
                record(kind, records.nanos(index), payload, offset, length, tickDelta, records.pingKind(index), 0);
            } else {
                record(kind, records.nanos(index), payload, offset, length, 0, 0, skipped);
            }
            if (rawKind == IntakeWire.SERVERBOUND) {
                // Actions are in tap order, so a position past -1 never goes back.
                while (nextAction < actionCount && tickActions.get(nextAction).position <= index) {
                    ActionRef action = tickActions.get(nextAction++);
                    if (action.position == index) action.index = serverbound;
                }
                serverbound++;
            }
            if (meta != null) record(IntakeWire.META, records.nanos(index), meta);
        }
        if (emittedPings != framePingCount && velocityPing(engine) != null) {
            // The verdict names its velocity's ping among the pings the service gets, which only shrinks the ordinal.
            verdict = writeVerdict(
                    tick,
                    engine,
                    last,
                    emittedOrdinal(velocityPing(engine), emitted, emittedPings, framePingCount),
                    seq,
                    carried);
        }
        record(IntakeWire.VERDICT, tick.nanos, verdicts.bytes(), 0, verdict, 0, 0, 0);
        int length = builder.length(seq);
        byte[] record = sink.frame(length);
        builder.build(player, seq, record);
        builder.clear();
        boolean sent = sink.send(record, length, resolvedExtra);
        for (int i = 0; i < actionCount; i++) tickActions.get(i).state = sent ? ActionRef.SENT : ActionRef.LOST;
        if (sent) {
            teams.scoreboard.sent(tick.index);
            outcomesSent.addAndGet(sending.size());
            lostSending = 0;
            owedWorld = lostWorld;
            for (int i = 0; i < emittedPings; i++) pingIds[(int) (pings++ % PING_HISTORY)] = emitted[i];
            if (tick.missing) {
                lastEngine = null;
            } else if (engine != null) {
                sinceKeyframe = last == null ? 1 : sinceKeyframe + 1;
                lastEngine = engine;
            }
        } else {
            for (int i = undoCount - 1; i >= 0; i--) {
                long entry = pendingUndo[i];
                pendingRing[(int) (entry >>> 32)] = (int) entry;
            }
            pendingHead = savedPendingHead;
            pendingSize = savedPendingSize;
            lastEngine = null;
            teams.scoreboard.lost(tick.index);
            for (int i = sending.size() - 1; i >= 0; i--) outcomes.addFirst(sending.get(i));
            // The service never sees this frame, so the next one is timed from where this one began.
            lastNanos = before;
            lastMicros = beforeMicros;
            lostSending = lost + 1;
            owedWorld |= owed || tick.world || lostWorld;
        }
        undoCount = 0;
        if (pendingUndo.length > IntakeWire.MAX_PENDING_PINGS) pendingUndo = new long[8];
        settle(tick, sent);
    }

    private int writeVerdict(
            Tick tick,
            IntakeWire.Engine engine,
            IntakeWire.Engine last,
            long velocityOrdinal,
            long seq,
            List<byte[]> carried) {
        return verdicts.write(
                tick.conditions,
                tick.handled - origin - 1,
                tick.missing,
                tick.flags,
                tick.target,
                tick.geometries,
                engine,
                last,
                engine == null || !engine.velocity() ? -1 : velocityOrdinal,
                seq,
                carried,
                tick.setbacks);
    }

    /**
     * The outcomes that go out with the frame being sent, encoded: those whose actions' frames have gone out or never
     * will, up to {@link #MAX_OUTCOMES} and {@link #MAX_OUTCOME_BYTES}. One whose action's frame has not gone out yet
     * waits, up to {@link #MAX_OUTCOME_WAIT} frames.
     */
    private List<byte[]> outcomes() {
        sending = List.of();
        if (outcomes.isEmpty()) return List.of();
        List<byte[]> written = new ArrayList<>();
        List<Queued> carried = new ArrayList<>();
        List<Queued> waiting = new ArrayList<>();
        int bytes = 0;
        for (int i = Math.min(outcomes.size(), MAX_OUTCOMES); i > 0; i--) {
            Queued queued = outcomes.poll();
            if (queued.action != null && !queued.action.settled() && queued.waited++ < MAX_OUTCOME_WAIT) {
                waiting.add(queued);
                continue;
            }
            byte[] encoded = encode(queued);
            if (encoded.length + 5 > MAX_OUTCOME_BYTES) {
                outcomesDropped.incrementAndGet();
            } else if (bytes + encoded.length + 5 > MAX_OUTCOME_BYTES) {
                waiting.add(queued);
            } else {
                bytes += encoded.length + 5;
                written.add(encoded);
                carried.add(queued);
            }
        }
        for (int i = waiting.size() - 1; i >= 0; i--) outcomes.addFirst(waiting.get(i));
        sending = carried;
        return written;
    }

    /** An outcome's bytes: its action named by frame seq, and by index once that frame went out holding it. */
    private byte[] encode(Queued queued) {
        Outcome.Builder outcome = queued.outcome.toBuilder().setNanos(queued.nanos - base);
        ActionRef action = queued.action;
        if (action != null && action.frameSeq >= 0) {
            outcome.setActionFrame(action.frameSeq);
            if (action.state == ActionRef.SENT && action.index >= 0) outcome.setActionIndex(action.index);
        }
        return outcome.build().toByteArray();
    }

    /** The wire id of the ping that proves the tick's velocity; null when there is none. */
    private static Integer velocityPing(IntakeWire.Engine engine) {
        return engine == null || !engine.velocity() ? null : engine.velocityPing();
    }

    /**
     * {@link #pingOrdinal} once some of the frame's pings were left out: the first {@code count} of {@code emitted} are
     * those it carries, and one it left out has none.
     */
    private long emittedOrdinal(Integer id, long[] emitted, int count, int framePingCount) {
        if (id == null) return -1;
        for (int i = count - 1; i >= 0; i--) if (emitted[i] == id) return pings + i;
        for (int i = 0; i < framePingCount; i++) if (framePings[i] == id) return -1;
        return pingOrdinal(id, 0);
    }

    private static BitSet omitted(Tick tick) {
        if (tick.omittedTerrain == null) tick.omittedTerrain = new BitSet();
        return tick.omittedTerrain;
    }

    /** Appends a ping marker's wire id to the pending ring, evicting the oldest when full, recording undo state. */
    private void pushPending(int probe) {
        int slot;
        if (pendingSize == IntakeWire.MAX_PENDING_PINGS) {
            slot = pendingHead;
            pendingHead = (slot + 1) & PENDING_MASK;
        } else {
            slot = (pendingHead + pendingSize) & PENDING_MASK;
            pendingSize++;
        }
        if (undoCount == pendingUndo.length) pendingUndo = Arrays.copyOf(pendingUndo, pendingUndo.length * 2);
        pendingUndo[undoCount++] = ((long) slot << 32) | (pendingRing[slot] & 0xFFFFFFFFL);
        pendingRing[slot] = probe;
    }

    /**
     * Answers pending ping {@code probe} in the ring: returns 0 if it is the oldest pending ping, {@code k > 0} if
     * {@code k} older pings were skipped (removing them and {@code probe}), or -1 if {@code probe} is not pending.
     */
    private int answerPending(int probe) {
        int size = pendingSize;
        if (size == 0) return -1;
        int head = pendingHead;
        int[] ring = pendingRing;
        if (ring[head] == probe) {
            pendingHead = (head + 1) & PENDING_MASK;
            pendingSize = size - 1;
            return 0;
        }
        for (int i = 1; i < size; i++) {
            if (ring[(head + i) & PENDING_MASK] == probe) {
                pendingHead = (head + i + 1) & PENDING_MASK;
                pendingSize = size - (i + 1);
                return i;
            }
        }
        return -1;
    }

    /**
     * Fills {@link #framePings} with the wire ids of the pings this tick will carry, in order, {@link #NO_WIRE_ID} for
     * one without, and returns how many: every ping counts, as the service counts them, whatever its body.
     */
    private int pings(Tick tick) {
        CaptureRecords records = tick.records;
        if (pingPacket < 0 || !records.hasPings() || !Policy.has(policy.clientbound(), pingPacket)) return 0;
        int expected = records.pingCount();
        if (framePings.length < expected) framePings = new long[Math.max(expected, framePings.length * 2)];
        int count = 0;
        for (int index = 0; index < records.size(); index++) {
            if (records.kind(index) != IntakeWire.CLIENTBOUND || records.id(index) != pingPacket) continue;
            framePings[count++] = IntakeWire.pingId(
                    records.bytes(index), records.offset(index), records.length(index), pingPacket, NO_WIRE_ID);
            if (count == expected) break;
        }
        return count;
    }

    /** The ordinal the service gives the ping {@code id}; -1 when it has not been, or will not be, sent. */
    private long pingOrdinal(Integer id, int framePingCount) {
        if (id == null) return -1;
        for (int i = framePingCount - 1; i >= 0; i--) if (framePings[i] == id) return pings + i;
        for (long ordinal = pings - 1; ordinal >= Math.max(0, pings - PING_HISTORY); ordinal--) {
            if (pingIds[(int) (ordinal % PING_HISTORY)] == id) return ordinal;
        }
        return -1;
    }

    /** What a record grows by once its payload of {@code payload} bytes resolves to {@code resolved}, length included. */
    private static int growth(int payload, int resolved) {
        return resolved
                - payload
                + CodedOutputStream.computeUInt32SizeNoTag(resolved)
                - CodedOutputStream.computeUInt32SizeNoTag(payload);
    }

    /** Sized as the service reads the frame: probe markers at their resolved length. */
    private boolean fits(int payloadBytes, int maxFrameBytes, int headroom) {
        return builder.bytes() + resolvedExtra + payloadBytes + headroom <= maxFrameBytes;
    }

    /** Times run on from the player's previous record, from the JOIN; never backwards. */
    private void record(int kind, long nanos, byte[] payload) {
        record(kind, nanos, payload, 0, payload.length, 0, 0, 0);
    }

    private void record(
            int kind, long nanos, byte[] payload, int offset, int length, int tickDelta, int pingKind, int skipped) {
        long at = Math.max(lastNanos, nanos - base);
        long atMicros = micros(at);
        builder.add(kind, atMicros - lastMicros, payload, offset, length, tickDelta, pingKind, skipped);
        lastNanos = at;
        lastMicros = atMicros;
    }

    /**
     * Writes the widest VERDICT there is: every flag, geometry, setback and engine field present and at its longest, as
     * many flags with a verbose as one carries.
     */
    private static int maxVerdictBytes() {
        String wide = "x".repeat(256);
        String verbose = "x".repeat(Math.max(256, IntakeWire.MAX_VERBOSE_BYTES));
        List<IntakeWire.Flag> flags = new ArrayList<>(IntakeWire.MAX_FLAGS);
        for (int i = 0; i < IntakeWire.MAX_FLAGS; i++) {
            flags.add(new IntakeWire.Flag(wide, Long.MAX_VALUE, i < IntakeWire.MAX_VERBOSE_FLAGS ? verbose : null));
        }
        List<IntakeWire.Setback> setbacks = Collections.nCopies(
                IntakeWire.MAX_SETBACKS, new IntakeWire.Setback(IntakeWire.SETBACK_RESEND, wide, wide));
        double[] box = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE, 0, 0, 0};
        double[] eyes = new double[IntakeWire.MAX_EYES * 3];
        List<IntakeWire.Geometry> geometries = Collections.nCopies(
                IntakeWire.MAX_GEOMETRIES,
                new IntakeWire.Geometry(Integer.MAX_VALUE, wide, box, eyes, Double.MAX_VALUE));
        IntakeWire.Engine engine = new IntakeWire.Engine(
                -1,
                Integer.MAX_VALUE,
                -1,
                -1,
                -1,
                -1,
                -1,
                -1,
                true,
                Integer.MIN_VALUE,
                Integer.MIN_VALUE,
                true,
                true,
                0);
        return new IntakeWire.VerdictWriter()
                .write(
                        -1L,
                        -1L,
                        false,
                        flags,
                        new IntakeWire.Target(-1, Double.MAX_VALUE),
                        geometries,
                        engine,
                        null,
                        Long.MAX_VALUE,
                        Long.MAX_VALUE,
                        List.of(new byte[MAX_OUTCOME_BYTES]),
                        setbacks);
    }

    /** Nanoseconds rounded to the nearest microsecond. */
    static long micros(long nanos) {
        return nanos >= 0 ? (nanos + 500L) / 1000L : Math.floorDiv(nanos + 500L, 1000L);
    }

    /**
     * The player left: the frames CultAC has not ended go out marked missing, then the unfinished frame, then
     * LEAVE, so the service checks what is pending. Frames still held for the service's answer are dropped.
     */
    public void leave(long nanos) {
        if (joined && pendingJoin == null) {
            if (policy != null) {
                Tick tick;
                while ((tick = awaiting.poll()) != null) leaveQueue(tick);
                if (!frame.isEmpty() && !overflow) {
                    Tick last = takeOpen(nanos, cuts + 1, actions);
                    actions = NO_ACTIONS;
                    leaveQueue(last);
                }
            }
            sink.send(IntakeWire.leave(player));
        }
        reset();
    }

    /** Ends the capture: nothing cut or held so far goes out. */
    public void reset() {
        generation++;
        teams.scoreboard.clear();
        builder.clear();
        lose(actions);
        actions = NO_ACTIONS;
        lastServerbound = -1;
        for (Tick tick : awaiting) {
            lose(tick.actions);
            if (tick.copies != null) tick.copies.release();
            tick.copies = null;
        }
        for (Tick tick : held) {
            lose(tick.actions);
            if (tick.copies != null) tick.copies.release();
            tick.copies = null;
        }
        outcomesDropped.addAndGet(outcomes.size());
        outcomes.clear();
        sending = List.of();
        framedTerrain = null;
        framedTerrainBytes = 0;
        sections.close();
        joined = false;
        preparing = false;
        firstNanos = Long.MIN_VALUE;
        preJoinFrames = 0;
        frameReserved = 0;
        frameWorld = false;
        owedWorld = false;
        terrainFull = false;
        policy = null;
        pendingJoin = null;
        lostFrames = 0;
        lostSending = 0;
        lastNanos = 0;
        lastMicros = 0;
        tapped = null;
        pings = 0;
        pendingHead = 0;
        pendingSize = 0;
        undoCount = 0;
        if (pendingUndo.length > 64) pendingUndo = new long[8];
        lastEndOfTick = -1;
        lastEngine = null;
        sinceKeyframe = 0;
        frame = new CaptureRecords(MIN_FRAME_RECORDS);
        Arrays.fill(spareRecords, null);
        spares = 0;
        spareCapacity = 0;
        Arrays.fill(spareTicks, null);
        spareTickCount = 0;
        Arrays.fill(spareTerrains, null);
        spareTerrainCount = 0;
        frameBytes = 0;
        if (copies != null) copies.release();
        for (int i = 0; i < spareCopyCount; i++) {
            spareCopies[i].release();
            spareCopies[i] = null;
        }
        spareCopyCount = 0;
        copies = null;
        overflow = false;
        awaiting.clear();
        if (sink != null && heldBytes != 0) sink.release(heldBytes);
        held.clear();
        heldBytes = 0;
        terms = CloudConnection.Terms.NONE;
        textStripped = true;
        sink = null;
    }
}
