package ac.cult.cultac.utils.data;

import ac.cult.blocksim.data.ItemComponents;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.network.protocol.ClientVersion;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The likely server view of item use, paired with the client ticks claimed during it.
 *
 * <p>{@code ServerPlayer#doTick} decrements {@code useItemRemaining} once per server tick,
 * consumption completes only server-side (entity event 9), and crossbow/bow/trident charge from
 * that counter at {@code RELEASE_USE_ITEM}. A use therefore buys real time, which the client must
 * pay for with slowed ticks.
 *
 * <p>A use starts from the inbound use packet (the client sent it earlier) and is confirmed only
 * by the server's own self flags: {@code MinecraftServer#tickChildren} runs the level tick (self
 * {@code DATA_LIVING_ENTITY_FLAGS}) before the connection tick ({@code BlockChangedAck} of that
 * use's sequence), so an acknowledgement without the flag proves the server rejected the use.
 * Outbound end packets of one use always precede the next use's confirming flag, so end packets
 * observed before that confirmation can never end the next use.
 *
 * <p>The client stops locally once its hand holds another item (LivingEntity#updatingUsingItem),
 * which can precede the server's stop. That local stop is only tentative: the server confirms it
 * with its flag clear, or refutes it by sending the used item back into that hand.
 * ServerGamePacketListenerImpl#handleContainerClick corrects a rejected click claim before its
 * next tick, and the client does not resume using a returned item, so a refuted stop leaves the
 * server using an item the client is not slowed by: those ticks are charged. The caller resends the
 * server's use flag behind the returned item ({@link #serverReturnedItem}), which restarts the client's
 * use (LocalPlayer#onSyncedDataUpdated), so that state lasts only until the client handles the flag.
 *
 * <p>LocalPlayer#onSyncedDataUpdated stops a started use when it processes a flag clear, so a clear
 * acknowledged after the next use packet arrived stops the client's new use while the server, already
 * past that clear, keeps using. Minecraft#handleKeybinds restarts it with another use packet once
 * rightClickDelay expires, or the confirming flag restarts it (LocalPlayer#onSyncedDataUpdated) at its
 * proof. Packets reach the client in send order. A release during the pause, which a vanilla client that is
 * not using never sends, refutes it. Each earlier use's flags still under way at the press do the same: every
 * clear stops the client's use and every start of that hand restarts it. An entity event 9 processed after the
 * next press likewise finishes the client's new use (LivingEntity#completeUsingItem), and a single item is then
 * gone from the client's hand: {@link #clientCompletedNext}.
 *
 * <p>A use the client's own stack cannot start at its press (Item#use without a use component, a crossbow the
 * client still sees charged, or a cooldown the client still has), and a use the server starts without a use
 * packet (a plugin), start on the client only when LocalPlayer#onSyncedDataUpdated processes the confirming
 * flag, or at the client's next press of a stack that starts one, and the client moves unslowed until then.
 * Their ticks count from the earlier of the two, the flag's proof acknowledged or that press arriving; a hand
 * change before then stops nothing the client started. The client stops a use the server ends when it
 * processes that end, so an end the server sends is charged from the flag's send, against the ticks up to the
 * acknowledgement of the end's proof, whether it is sent before or after the start's proof is acknowledged.
 * Without a proof the flag's send (or the press) bounds the start.
 * A client's own use starts in Minecraft#handleKeybinds, where a release also ends it,
 * so it spans whole client ticks; a flag-started one starts wherever the flag lands between two ticks
 * (LocalPlayer#onSyncedDataUpdated, while the client handles packets), and an unheld one is released by the
 * next handleKeybinds before that tick travels. Its span is therefore whole ticks plus less than one period.
 *
 * <p>Minecraft#runTick runs at most 10 due client ticks per frame and drops the rest, so tick ends arriving more than
 * 10 periods apart are a stall in which the client's use advanced only by the ticks it sends. Ticks withheld and sent
 * later pay for the time they cover however they are spaced. The client can process the server's end, or press again,
 * ahead of the late tick end, since the frame handles the queued packets first. A use the server confirms after some of
 * its ticks arrived replays them at their arrival times. A release, swap or slot change sent before the late tick end opens that tick's stall itself. A client
 * sends a release only while it still uses (Minecraft#handleKeybinds), and LivingEntity#completeUsingItem changes
 * nothing on a client that stopped, so a release that arrives after an end the server sent inside the stall, before the
 * client acknowledged that end, ends the client's use at the release. A swap or slot change is sent whether or not the
 * client uses, and the client keeps using after a swap (only the server swaps) or a change to a same-item stack
 * (LivingEntity#updatingUsingItem), so after the server's end it leaves the use open until the end's proof.
 *
 * <p>Ticks that are slow themselves spread one frame over more than 10 periods without such a gap. Minecraft#runTick
 * handles the queued packets and then runs the frame's ticks, so a frame starts at an answered ping: one of 10 ticks
 * dropped what the time since the frame before it holds beyond 10 periods.
 *
 * <p>Within 10 periods Minecraft#runTick runs every due tick of a late frame. One of them can end the use, and the
 * frame runs the others right behind it. The client answers a ping on the thread that runs its ticks
 * (ClientCommonPacketListenerImpl#handlePing).
 *
 * <p>An item that breaks in use leaves the server using the stack it shrank to empty. LivingEntity#updatingUsingItem
 * finds that stack the same item as the empty hand, so the server's use flag stays set for a use without an item, until
 * a release, another item in that hand or any other stop. The client loses its item with the hand's empty stack and
 * stops. The use ends at the break ({@link #serverBroke}, {@link #serverEmptiedHand}).
 *
 * <p>Owner-thread only. Times are local nanoseconds at this connection, never client claims.
 */
public final class ServerItemUseView {
    public static final int NO_PROOF = Integer.MIN_VALUE;
    // The end's proof is the flag clear the server sends after it.
    private static final int AWAITING_CLEAR = Integer.MIN_VALUE + 1;
    private static final int HISTORY = 64;
    // Tick ends kept for replaying a late-confirmed use; older ones replay without their arrival times.
    private static final int ARRIVALS = 256;
    private static final int MAX_CANDIDATES = 8;
    private static final int MAX_SENT_FLAGS = 32;
    private static final int STALL_PERIODS = 10;
    /** A server sends the slots a swap changed within its next ticks: a later use is not the swap's. */
    private static final int SWAP_PERIODS = 10;

    /** A finished movement tick's residual input, evaluated at a use slowdown. */
    @FunctionalInterface
    public interface Evidence {
        double offset(float multiplier);
    }

    /** Server-view use effects. {@code itemKey} is null when the held item is not uniquely known. */
    public record Profile(float multiplier, int duration, String itemKey) {}

    @FunctionalInterface
    public interface Resolver {
        Profile resolve(boolean offhand, List<SimItemStack> captured);
    }

    /** Real time the server spent using, in client ticks, against the client ticks claimed meanwhile. */
    public record Outcome(double expected, int ticks, int unslowed, boolean inProgress) {
        public int paid() {
            return ticks - unslowed;
        }

        public double debt() {
            return expected - paid();
        }
    }

    private static final class Candidate {
        final boolean offhand;
        final int sequence;
        final long start;
        final int firstTick;
        final List<SimItemStack> captured;
        boolean clientCanStart;
        // The client may refuse the use even so: a bow or crossbow without an arrow it knows of.
        boolean mayRefuse;
        long maxPeriod;
        long endedAt = Long.MIN_VALUE;
        int endTick;
        long endWait;
        boolean lastTickMayBeLocal;
        // A stale flag clear stopped the client after this tick; the server keeps the use.
        long pausedAt = Long.MIN_VALUE;
        int pausedTick;
        long pauseClearSentAt;
        // The client processes a flag clear after this press, which stops the use it started there.
        boolean clearAfterPress;

        Candidate(
                boolean offhand,
                int sequence,
                long start,
                int firstTick,
                List<SimItemStack> captured,
                boolean clientCanStart,
                boolean mayRefuse,
                long period) {
            this.offhand = offhand;
            this.sequence = sequence;
            this.start = start;
            this.firstTick = firstTick;
            this.captured = captured;
            this.clientCanStart = clientCanStart;
            this.mayRefuse = mayRefuse;
            this.maxPeriod = period;
        }
    }

    private static final class Session {
        final boolean offhand;
        Profile profile;
        // When the server could first have started; start is rebased once a debt is settled.
        final long begun;
        long start;
        long maxPeriod;
        int ticks;
        int unslowed;
        boolean lastUnslowed;
        long serverEnd = Long.MIN_VALUE;
        int proof = NO_PROOF;
        // The client-view hand held the used item; only then can it stop by losing it.
        boolean clientHeld;
        // The used hand held or was sent another item, so the client may have stopped while the server uses on.
        boolean handDisturbed;
        // Tentative local stop, after the client's last tick that could still be using.
        long stopTime = Long.MIN_VALUE;
        int stopTicks;
        int stopUnslowed;
        // The proof of the confirming flag; the client restarts a paused use when it processes it.
        int startProof = NO_PROOF;
        long flagSentAt;
        // A use packet bounds the start; only a client that sent one can have started at a press.
        boolean pressed;
        // The client starts this use at the confirming flag or at a later press of a stack that starts one.
        boolean unstarted;
        // An end the server sends charges a flag-started use from here, the confirming flag's send.
        long flagStart = Long.MIN_VALUE;
        boolean clientStarted;
        // The client uses the stack of its acknowledged press until it processes an earlier clear, ahead of the
        // confirming flag: its slowed ticks before that flag's proof, counted from the flag's send, pay for a use
        // charged from there.
        boolean usingAhead;
        int paidAhead;
        // The client was slowed in the tick before the flag, in a use the server acknowledged ahead of that flag.
        boolean slowedAheadOfFlag;
        // The first tick end after that flag. The tick before the flag pays for the time between the two.
        long firstTickEnd = Long.MIN_VALUE;
        // A stale flag clear paused the client's use after this time; ticks since then are not counted.
        long pausedAt = Long.MIN_VALUE;
        // The send gap from that clear to the confirming flag: the most server time the pause excludes.
        long pauseCap;
        // When the clear that paused the client was sent.
        long pauseClearSentAt;
        int pausedTicks;
        int pausedUnslowed;
        // The due ticks the client had not sent when the pause began.
        double pausedDue;
        // The end of the latest pause.
        long excludedUntil = Long.MIN_VALUE;
        // When the used hand's item broke; its empty stack then ends the use.
        long brokeAt = Long.MIN_VALUE;
        // The client's hand is empty until it processes the returned item and the flag resent behind it.
        boolean awaitsResentFlag;
        // Uncharged stall time: the stalls before the latest, then the latest stall's span less the periods its
        // tick ends charged back.
        long stalledEarlier;
        long stallFrom = Long.MIN_VALUE;
        long stallTo;
        long stallCharged;
        // The time Minecraft#runTick dropped between two frames of the use.
        long droppedInFrames;
        // Whether the latest stall opened in the open pause, and the pause's time its own ticks have not covered.
        boolean stalledInPause;
        long pauseTicksFree;
        // Client ticks due within the use that have not arrived, at most the rest of one frame's.
        double due;
        // The used hand's same-item stack this tick, NaN when unknown (LivingEntity#updatingUsingItem uses it).
        float heldMultiplier = Float.NaN;

        Session(boolean offhand, Profile profile, long start, long period) {
            this.offhand = offhand;
            this.profile = profile;
            this.begun = start;
            this.start = start;
            this.maxPeriod = period;
        }

        boolean serverActive() {
            return serverEnd == Long.MIN_VALUE;
        }

        boolean tracked() {
            return profile.multiplier() < 1;
        }

        float multiplier() {
            return Float.isNaN(heldMultiplier) ? profile.multiplier() : Math.max(profile.multiplier(), heldMultiplier);
        }

        boolean stoppedLocally() {
            return stopTime != Long.MIN_VALUE;
        }

        boolean paused() {
            return pausedAt != Long.MIN_VALUE;
        }

        void pause(long at, long clearSentAt) {
            pausedAt = at;
            pauseClearSentAt = clearSentAt;
            pauseCap = Math.max(0, flagSentAt - clearSentAt);
            stalledInPause = false;
            pausedTicks = ticks;
            pausedUnslowed = unslowed;
            pausedDue = due;
        }

        /** The client has not started: it starts when it processes the confirming flag at its proof. */
        void pauseUntilStarted() {
            pausedAt = start;
            pauseCap = Long.MAX_VALUE;
            pausedTicks = 0;
            pausedUnslowed = 0;
            pausedDue = 0;
            unstarted = true;
            flagStart = flagSentAt;
        }

        boolean awaitingStart() {
            return unstarted && paused();
        }

        /** The server ends the use: a flag-started use is charged from the flag's send. */
        void serverEnds(long at) {
            if (flagStart != Long.MIN_VALUE && flagStart < start) {
                start = flagStart;
                ticks += paidAhead;
            }
            serverEnd = at;
        }

        void resume(long at) {
            long excluded = Math.min(Math.max(0, at - pausedAt), pauseCap);
            start += excluded;
            excludedUntil = pausedAt + excluded;
            due = Math.min(due, pausedDue);
            ticks = pausedTicks;
            unslowed = pausedUnslowed;
            lastUnslowed = false;
            pausedAt = Long.MIN_VALUE;
        }

        /**
         * The client starts the use at {@code at}. A hand change before then stopped nothing the client had
         * started; the hand it starts with no longer holds the used item.
         */
        void clientStarts(long at) {
            if (unstarted && usingAhead) paidAhead = ticks - unslowed;
            resume(at);
            if (unstarted && stoppedLocally()) {
                stopTime = Long.MIN_VALUE;
                clientHeld = false;
            }
            unstarted = false;
        }

        /**
         * An earlier use's end finished this one on the client and took its item. The confirming flag starts nothing
         * from an empty hand, so the use restarts at the flag resent behind the returned item.
         */
        void pauseUntilResent(long at, long endSentAt, long now) {
            pause(at, endSentAt);
            pauseCap = Math.max(0, now - endSentAt);
            startProof = NO_PROOF;
            awaitsResentFlag = true;
        }

        void endAtPause(long at) {
            resume(at);
            serverEnd = at;
            lastUnslowed = false;
        }

        /** The start of the use's time in the gap since {@code previous}, past any pause. */
        long usingFrom(long previous) {
            return Math.max(Math.max(previous, start), excludedUntil);
        }

        /** The end of the time an open pause takes out of the use when it lasts until {@code now} or longer. */
        long pauseExcludes(long now) {
            return paused() ? pausedAt + Math.min(Math.max(0, now - pausedAt), pauseCap) : Long.MIN_VALUE;
        }

        /** A client tick end arriving {@code gap} after the previous one, at {@code previous}. */
        void arrival(long previous, long gap, long now) {
            if (previous == Long.MIN_VALUE) return;
            if (gap > STALL_PERIODS * maxPeriod) {
                stalledEarlier = stalled(Long.MAX_VALUE);
                stallFrom = Math.max(usingFrom(previous), pauseExcludes(now));
                stallTo = serverActive() ? now : Math.min(now, serverEnd);
                stallCharged = 0;
                stalledInPause = paused();
                pauseTicksFree = pauseCap;
                chargeStall(maxPeriod);
            } else if (stallFrom != Long.MIN_VALUE && (!paused() || stalledInPause)) {
                long end = serverActive() ? now : Math.min(now, serverEnd);
                // The due ticks of a later late frame are not the stall's.
                double passed = (double) Math.max(0, end - usingFrom(previous)) / maxPeriod + due;
                chargeStall((long) (maxPeriod * Math.max(0, 1 - passed)));
            }
        }

        /** The ticks of a pause cover the time it takes out of the use before they charge its stall back. */
        private void chargeStall(long time) {
            if (paused()) {
                long free = Math.min(time, pauseTicksFree);
                pauseTicksFree -= free;
                time -= free;
            }
            stallCharged += time;
        }

        /** The due ticks left unsent once a tick end or stop arrives {@code now}, {@code waited} after the last. */
        double dueAfter(long waited, long now) {
            if (waited > STALL_PERIODS * maxPeriod) return 0;
            long end = serverActive() ? now : Math.min(now, serverEnd);
            double passed = (double) Math.max(0, end - usingFrom(now - waited)) / maxPeriod;
            return Math.clamp(due + passed - 1, 0, STALL_PERIODS - 1);
        }

        /** The time from the flag to the next tick end or the server's end that the tick before the flag paid for. */
        long paidAheadOfFlag() {
            if (!slowedAheadOfFlag) return 0;
            long until = firstTickEnd == Long.MIN_VALUE ? serverEnd : Math.min(firstTickEnd, serverEnd);
            long time = Math.max(0, until - flagSentAt);
            return time > STALL_PERIODS * maxPeriod ? 0 : Math.min(time, maxPeriod);
        }

        /** Uncharged time before {@code at}: of the stalls, or of the full frames where that is more. */
        long stalled(long at) {
            if (stallFrom == Long.MIN_VALUE) return Math.max(stalledEarlier, droppedInFrames);
            return Math.max(
                    droppedInFrames,
                    stalledEarlier + Math.max(0, Math.min(at, stallTo) - stallFrom - stallCharged));
        }

        /** The client's frame at {@code to} ran all the ticks it may of the time since its last, at {@code from}. */
        void fullFrame(long from, long to) {
            if (paused() || !serverActive() && serverEnd < to) return;
            droppedInFrames += dropped(from, to);
        }

        /** The time the use holds between two frames' starts beyond the ticks one frame runs. */
        long dropped(long from, long to) {
            long end = serverActive() ? to : Math.min(to, serverEnd);
            return Math.max(0, end - usingFrom(from) - STALL_PERIODS * maxPeriod);
        }

        /** What a full frame from {@code from} to {@code to}, not booked yet, leaves out beyond {@link #stalled}. */
        long droppedBeyondStalls(long from, long to) {
            return Math.max(0, droppedInFrames + dropped(from, to) - stalled(serverEnd));
        }

        /** Whether the server ended the use inside the latest stall. */
        boolean endedInStall() {
            return stallFrom != Long.MIN_VALUE && stallFrom < serverEnd && serverEnd <= stallTo;
        }

        void rebase(long at) {
            start = at;
            slowedAheadOfFlag = false;
            stalledEarlier = 0;
            stallFrom = Long.MIN_VALUE;
            droppedInFrames = 0;
        }

        void endAtLocalStop() {
            serverEnd = stopTime;
            ticks = stopTicks;
            unslowed = stopUnslowed;
            lastUnslowed = false;
        }
    }

    /**
     * A stall the client ended its use behind. Minecraft#runTick runs at most 10 due ticks in the frame after it, so
     * further tick ends ahead of the clock were withheld.
     */
    private static final class DroppedTicks {
        final long from;
        final long period;
        final long until;
        final double uncharged;
        double charged;
        int ticks;

        DroppedTicks(long from, long period, long span, DroppedTicks earlier) {
            boolean open = earlier != null && from <= earlier.until;
            this.from = from;
            this.period = period;
            this.uncharged = (double) span / period + (open ? earlier.uncharged - earlier.charged : 0);
            this.until = from + (long) (uncharged * period);
        }

        /** A tick end arriving {@code now}. Returns the periods it newly charges back. */
        double arrival(long now) {
            ticks++;
            double ahead = ticks - (double) (now - from) / period - STALL_PERIODS;
            double owed = Math.min(ahead, uncharged) - charged;
            if (owed <= 0) return 0;
            charged += owed;
            return owed;
        }
    }

    /** A finished use that ended with due ticks unsent, until the ticks of that late frame have arrived. */
    private static final class LateEnd {
        final Outcome outcome;
        final long at;
        final long period;
        final double due;
        long lastTickEnd;
        int ticks;
        double caughtUp;
        final long frame;
        final double frameDropped;

        LateEnd(Outcome outcome, long at, long period, double due, long frame, double frameDropped) {
            this.frame = frame;
            this.frameDropped = frameDropped;
            this.outcome = outcome;
            this.at = at;
            this.period = period;
            this.due = due;
            lastTickEnd = at;
        }

        /** Whether a tick end arriving {@code now} is not one of the late frame's. */
        boolean over(long now) {
            return caughtUp >= due || now - lastTickEnd >= period;
        }

        /** A tick end of the late frame; the first is the one the use ended in. */
        void arrival(long now) {
            lastTickEnd = now;
            ticks++;
            caughtUp = Math.max(caughtUp, ticks - 1 - (double) (now - at) / period);
        }

        Outcome settled(double charge) {
            double excluded = Math.min(Math.min(caughtUp, due) * charge, outcome.debt());
            return new Outcome(outcome.expected() - excluded, outcome.ticks(), outcome.unslowed(), false);
        }
    }

    /** A use that ended in a frame, and the charge that frame dropped if it runs all the ticks it may. */
    private record FrameEnd(Outcome outcome, double dropped) {}

    /** Use flags the server sent and the client has not processed yet. */
    private record SentFlags(int proof, boolean active, boolean offhand, long sentAt) {}

    private final Evidence[] history = new Evidence[HISTORY];
    // The client time each kept tick end took.
    private final long[] waits = new long[ARRIVALS];
    private final long[] arrivals = new long[ARRIVALS];
    private final ArrayDeque<Candidate> candidates = new ArrayDeque<>();
    private final Resolver resolver;
    private final Consumer<Outcome> onFinished;
    // Returns true when the provisional debt was settled, rebasing the use at the proven clock.
    private final Predicate<Outcome> onProgress;
    // Lazily formatted model decisions for item-use debugging.
    private final Consumer<Supplier<String>> trace;
    private Session session;
    // A press the server acknowledged without its flag that the client started and has not ended since.
    private Candidate localUse;
    // Flag-started uses the server ended before the client acknowledged their start, in proof order.
    private final ArrayDeque<Session> ended = new ArrayDeque<>();
    private int tick;
    private long lastTickEnd = Long.MIN_VALUE;
    // The server's use flag stands for an empty stack in the hand of emptyOffhand.
    private boolean usesNothing;
    private boolean emptyOffhand;
    // The hands the server emptied, by offhand, until an item can be in them again.
    private final boolean[] emptied = new boolean[2];
    // The last container click or server slot packet. A break after one may be another item's.
    private long itemsMovedAt = Long.MIN_VALUE;
    private DroppedTicks droppedTicks;
    private LateEnd lateEnd;
    private final List<FrameEnd> frameEnds = new ArrayList<>();
    // A main hand press of this client tick that may have started the paused use.
    private int mainPress;
    private long mainPressAt = Long.MIN_VALUE;
    // The client's latest answer, the first of those less than one period apart, and the last before that one.
    private long answeredAt = Long.MIN_VALUE;
    private long answersFrom = Long.MIN_VALUE;
    private long answeredBefore = Long.MIN_VALUE;
    // When the client's current frame and the one before it began, and the tick ends of each.
    private long frameAt = Long.MIN_VALUE;
    private long frameBefore = Long.MIN_VALUE;
    private int frameTicks;
    private int frameBeforeTicks;
    private boolean pendingClear;
    // When the server received the newest hand swap.
    private long swappedAt = Long.MIN_VALUE;
    // When the newest entity event 9 was sent.
    private long completionSentAt = Long.MIN_VALUE;
    // The newest flag clear the client has not acknowledged yet.
    private int clearProof = NO_PROOF;
    private final ArrayDeque<SentFlags> sentFlags = new ArrayDeque<>();
    private int serverSlot = -1;
    private long period = 50_000_000L;
    private double threshold = 1.0E-5;
    private double charge = 1;

    public ServerItemUseView(
            Resolver resolver,
            Consumer<Outcome> onFinished,
            Predicate<Outcome> onProgress,
            Consumer<Supplier<String>> trace) {
        this.resolver = resolver;
        this.onFinished = onFinished;
        this.onProgress = onProgress;
        this.trace = trace;
        Arrays.fill(arrivals, Long.MIN_VALUE);
    }

    public void threshold(double threshold) {
        this.threshold = threshold;
    }

    /** The fraction of each expected use tick that must be paid with a slowed tick. */
    public void charge(double charge) {
        if (!Double.isFinite(charge) || charge < 0) throw new IllegalArgumentException("Invalid item-use charge");
        this.charge = charge;
    }

    /** The client tick period that currently bounds the client's tick rate. Raises open uses' periods. */
    public void period(long period) {
        this.period = period;
        if (session != null) session.maxPeriod = Math.max(session.maxPeriod, period);
        for (Session open : ended) open.maxPeriod = Math.max(open.maxPeriod, period);
        if (!candidates.isEmpty())
            for (Candidate candidate : candidates) candidate.maxPeriod = Math.max(candidate.maxPeriod, period);
    }

    /** The server's selected hotbar slot, or {@code fallback} before the first observation. */
    public int serverSlot(int fallback) {
        return serverSlot < 0 ? fallback : serverSlot;
    }

    /** Whether movement evidence is needed for the next tick. */
    public boolean tracking() {
        return session != null || !candidates.isEmpty() || !ended.isEmpty();
    }

    /** The hand and item a server-view use is bound to, or null when no use is active server-side. */
    public String activeItem(boolean offhand) {
        return session != null && session.serverActive() && session.offhand == offhand
                ? session.profile.itemKey()
                : null;
    }

    /** ServerboundUseItem/ServerboundUseItemOn, at arrival, from a client whose stack starts a use. */
    public void use(boolean offhand, int sequence, long now, List<SimItemStack> captured) {
        use(offhand, sequence, now, captured, true);
    }

    /**
     * ServerboundUseItem/ServerboundUseItemOn, at arrival. {@code clientCanStart} is whether the client-view hand
     * stack starts a use at this press ({@link #clientCanStart(SimItemStack, boolean)}) and is on no cooldown there.
     */
    public void use(boolean offhand, int sequence, long now, List<SimItemStack> captured, boolean clientCanStart) {
        use(offhand, sequence, now, captured, clientCanStart, true);
    }

    /** {@code mayRefuse} is false for a stack the client certainly starts to use if {@code clientCanStart}. */
    public void use(
            boolean offhand,
            int sequence,
            long now,
            List<SimItemStack> captured,
            boolean clientCanStart,
            boolean mayRefuse) {
        // Minecraft#handleKeybinds sends no press while the client is using.
        localUse = null;
        if (offhand) mainPressAt = Long.MIN_VALUE;
        else restartAtMainPress();
        // LivingEntity#startUsingItem is a no-op while the server is already using an item.
        if (session != null && session.serverActive()) {
            if (session.paused() && session.offhand == offhand && clientCanStart) {
                if (offhand || !mayRefuse) {
                    restartAtPress(sequence, now);
                } else {
                    mainPress = sequence;
                    mainPressAt = now;
                }
                return;
            }
            trace(() -> "use seq=" + sequence + " " + hand(offhand) + " ignored: server already using "
                    + item(session.profile));
            // Unless the server stopped that use meanwhile, which the flags of this hand show.
            if (session.offhand != offhand) press(offhand, sequence, now, captured, clientCanStart, mayRefuse);
            return;
        }
        // A vanilla client cannot send a use before processing the previous stop, so the
        // previous use's client window cannot extend past this packet.
        finishEnded(now);
        if (session != null) finishAtArrival(session, now);
        if (offhand) mainHandPassed();
        // The late frame's remaining ticks belong to this use.
        if (clientCanStart || captured.stream().anyMatch(ServerItemUseView::clientCanStart)) settleLateEnd();
        press(offhand, sequence, now, captured, clientCanStart, mayRefuse);
    }

    /** The main hand press of this client tick started a paused use, as no off hand press followed it. */
    private void restartAtMainPress() {
        if (mainPressAt == Long.MIN_VALUE) return;
        long at = mainPressAt;
        mainPressAt = Long.MIN_VALUE;
        if (session != null && session.serverActive() && session.paused() && !session.offhand)
            restartAtPress(mainPress, at);
    }

    private void restartAtPress(int sequence, long at) {
        trace(() -> "use seq=" + sequence + " restarts the paused client use");
        finishEnded(at);
        session.clientStarts(at);
        session.clientStarted = true;
    }

    private void press(
            boolean offhand,
            int sequence,
            long now,
            List<SimItemStack> captured,
            boolean clientCanStart,
            boolean mayRefuse) {
        if (candidates.size() == MAX_CANDIDATES) candidates.removeFirst();
        var candidate = new Candidate(offhand, sequence, now, tick, List.copyOf(captured), clientCanStart, mayRefuse, period);
        // A clear whose proof is still unanswered reaches the client after this press.
        candidate.clearAfterPress = clearProof != NO_PROOF;
        candidates.addLast(candidate);
        trace(() -> "use seq=" + sequence + " " + hand(offhand) + " candidate, holding "
                + captured.stream().map(SimItemStack::itemKey).toList()
                + (clientCanStart ? "" : ", the client's stack starts no use"));
    }

    /**
     * Minecraft#startUseItem returns once a hand's use succeeds, so an off hand press in the main hand press's client
     * tick shows that the client's own use of the main hand failed (a bow without an arrow, food while full).
     */
    private void mainHandPassed() {
        for (var it = candidates.descendingIterator(); it.hasNext(); ) {
            Candidate main = it.next();
            if (main.offhand) continue;
            if (main.mayRefuse && main.firstTick == tick && main.endedAt == Long.MIN_VALUE) main.clientCanStart = false;
            return;
        }
    }

    /**
     * ClientboundBlockChangedAck: the server has processed every use up to {@code sequence}.
     *
     * <p>The client keeps using a stack it started at its press until it releases, changes the item or processes
     * a flag clear (Minecraft#handleKeybinds, LivingEntity#updatingUsingItem, LocalPlayer#onSyncedDataUpdated):
     * the client never completes a use itself, and an acknowledgement changes no client use state.
     */
    public void serverAck(int sequence) {
        serverAck(sequence, true);
    }

    /**
     * {@link #serverAck(int)}; {@code clientKeepsUse} is whether the client's version keeps a use it started at its
     * press through an acknowledgement and a later same-hand flag.
     */
    public void serverAck(int sequence, boolean clientKeepsUse) {
        // The level tick's self flags precede this connection-tick acknowledgement.
        if (clientKeepsUse)
            for (Candidate candidate : candidates)
                if (candidate.sequence <= sequence
                        && candidate.clientCanStart
                        && candidate.endedAt == Long.MIN_VALUE
                        && candidate.pausedAt == Long.MIN_VALUE) localUse = candidate;
        int before = candidates.size();
        candidates.removeIf(candidate -> candidate.sequence <= sequence);
        int rejected = before - candidates.size();
        if (rejected > 0)
            trace(() -> "ack seq=" + sequence + " without a use flag: server rejected " + rejected + " candidate(s)");
    }

    /** Self DATA_LIVING_ENTITY_FLAGS, at send. */
    public void serverFlags(boolean active, boolean offhand, int proof, long now) {
        if (proof != NO_PROOF) {
            if (sentFlags.size() == MAX_SENT_FLAGS) sentFlags.removeFirst();
            sentFlags.addLast(new SentFlags(proof, active, offhand, now));
        }
        if (!active) {
            // LocalPlayer#onSyncedDataUpdated stops the use of every press sent before the client processes this.
            localUse = null;
            usesNothing = false;
            for (Candidate candidate : candidates) candidate.clearAfterPress = true;
            if (proof != NO_PROOF) clearProof = proof;
            // The flag clear that follows a stop already accounted for at its cause.
            if (pendingClear) {
                pendingClear = false;
                trace(() -> "flags clear: follows a stop already accounted");
                endProof(proof);
                return;
            }
            endAtFlags(proof, now);
            return;
        }
        if (session != null && session.serverActive()) {
            if (session.offhand == offhand) return;
            // LivingEntity#startUsingItem is a no-op while using: the server stopped the other hand's use and started
            // this one between two sends of the flags.
            trace(() -> "flags use " + hand(offhand) + ": the other hand's use is over");
            endAtFlags(proof, now);
        }
        if (usesNothing && emptyOffhand == offhand) return;
        usesNothing = false;
        // Any clear owed by an earlier use was sent before this flag; it can no longer arrive.
        if (pendingClear) endProof(proof);
        pendingClear = false;
        Candidate candidate = null;
        boolean clientStarted = false;
        for (var it = candidates.descendingIterator(); it.hasNext(); ) {
            Candidate next = it.next();
            if (next.offhand != offhand) continue;
            if (candidate == null) candidate = next;
            clientStarted |= next.clientCanStart;
        }
        if (candidate == null && localUse == null && emptied[offhand ? 1 : 0]) {
            // LivingEntity#startUsingItem starts no use from an empty hand.
            trace(() -> "flags use " + hand(offhand) + " with nothing in it");
            usesNothing = true;
            emptyOffhand = offhand;
            return;
        }
        // LocalPlayer#onSyncedDataUpdated does not restart a use the client is still running.
        boolean usingPress = candidate == null && localUse != null && localUse.offhand == offhand;
        boolean behindClear = usingPress && localUse.clearAfterPress;
        boolean clientUsing = usingPress && !behindClear;
        clientStarted |= clientUsing;
        boolean tickedAhead = clientUsing && localUse.firstTick < tick;
        localUse = null;
        candidates.clear();
        if (session != null) {
            // The client goes on with the ended use until it processes that end, ahead of this flag.
            boolean awaited = session.proof != NO_PROOF && !session.paused();
            if (awaited && !clientStarted && proof != NO_PROOF) awaitEnd(session);
            else finish(session, false);
        }
        settleLateEnd();
        var profile = resolver.resolve(offhand, candidate == null ? List.of() : candidate.captured);
        // Without a matching use packet (a plugin start), the observation itself bounds the start.
        session = new Session(
                offhand,
                profile,
                candidate == null ? now : candidate.start,
                candidate == null ? period : Math.max(period, candidate.maxPeriod));
        session.startProof = proof;
        session.flagSentAt = now;
        session.pressed = candidate != null;
        session.clientStarted = clientStarted;
        Evidence ahead = tickedAhead ? history[Math.floorMod(tick, HISTORY)] : null;
        session.slowedAheadOfFlag = ahead != null && ahead.offset(session.multiplier()) <= threshold;
        // LocalPlayer#onSyncedDataUpdated starts the client's use when it processes this flag.
        if (!clientStarted && proof != NO_PROOF) session.pauseUntilStarted();
        session.usingAhead = behindClear;
        var started = session;
        if (candidate == null) {
            trace(() -> "flags use " + hand(offhand) + " without a use packet (plugin start): "
                    + describe(started.profile) + (started.paused() ? ", the client starts at " + proof(proof) : "")
                    + (clientUsing ? ", the client is still using its acknowledged press" : ""));
            return;
        }
        if (started.paused())
            trace(() -> "the client's stack started no use at its press: the client starts at " + proof(proof));
        boolean stalePause = candidate.pausedAt != Long.MIN_VALUE && !session.paused();
        int end = candidate.endedAt == Long.MIN_VALUE ? tick : candidate.endTick;
        for (int i = candidate.firstTick + 1; i <= end; i++) {
            if (stalePause && i == candidate.pausedTick + 1)
                session.pause(candidate.pausedAt, candidate.pauseClearSentAt);
            if (i - 1 > tick - ARRIVALS) {
                long previous = arrivals[Math.floorMod(i - 1, ARRIVALS)];
                long arrived = arrivals[Math.floorMod(i, ARRIVALS)];
                if (!session.paused()) session.arrival(previous, arrived - previous, arrived);
                session.due = session.dueAfter(waits[Math.floorMod(i, ARRIVALS)], arrived);
            }
            count(session, i > tick - HISTORY ? history[Math.floorMod(i, HISTORY)] : null);
        }
        if (stalePause && !session.paused()) session.pause(candidate.pausedAt, candidate.pauseClearSentAt);
        var confirmed = candidate;
        trace(() -> "flags use " + hand(offhand) + " confirms seq=" + confirmed.sequence + " at " + at(now) + ": "
                + describe(started.profile) + ", replayed ticks=" + started.ticks + " unslowed=" + started.unslowed);
        if (candidate.endedAt != Long.MIN_VALUE) {
            // The use was already stopped by a later packet the server processes in order.
            trace(() -> "use already stopped at " + at(confirmed.endedAt) + " by a later packet");
            pendingClear = true;
            if (session.awaitingStart()) {
                endUnstarted(candidate.endedAt, AWAITING_CLEAR);
                return;
            }
            if (session.paused()) session.endAtPause(candidate.endedAt);
            long ended = candidate.endedAt;
            double due = end > tick - ARRIVALS ? session.dueAfter(candidate.endWait, ended) : 0;
            session.serverEnd = ended;
            finish(session, candidate.lastTickMayBeLocal, ended, due);
            for (int i = end + 1; i <= tick && lateEnd != null; i++)
                lateFrameTick(arrivals[Math.floorMod(i, ARRIVALS)]);
            if (lateEnd != null && lateEnd.over(now)) settleLateEnd();
        }
    }

    /** The server's use is over at the flags it sends {@code now}. */
    private void endAtFlags(int proof, long now) {
        if (session == null || !session.serverActive()) return;
        if (session.awaitingStart()) {
            trace(() -> "flags clear before the client started: charged at its start");
            endUnstarted(now, proof);
        } else if (session.paused()) {
            trace(() -> "flags clear: the server stops the paused use");
            session.endAtPause(now);
            finish(session, false);
        } else if (session.stoppedLocally()) {
            // The server confirms the client's local stop: neither side used the item after it.
            trace(() -> "flags clear: server confirms the local stop at " + at(session.stopTime));
            session.endAtLocalStop();
            finish(session, false);
        } else {
            trace(() -> "flags clear at " + at(now) + ", " + proof(proof));
            session.serverEnds(now);
            serverEnd(proof);
        }
    }

    /** Entity event 9, at send. ServerPlayer#completeUsingItem sends it only for the use it completes. */
    public void serverComplete(int proof, long now) {
        completionSentAt = now;
        if (session == null || !session.serverActive()) return;
        trace(() -> "event 9 at " + at(now) + ", " + proof(proof)
                + (session.stoppedLocally() ? ", refutes the local stop" : ""));
        // updatingUsingItem stops a changed item before it can complete, so a local stop was refuted.
        session.stopTime = Long.MIN_VALUE;
        pendingClear = true;
        if (session.awaitingStart()) {
            endUnstarted(now, proof);
            return;
        }
        if (session.paused()) session.resume(now);
        session.serverEnds(now);
        serverEnd(proof);
    }

    /** RELEASE_USE_ITEM: LivingEntity#releaseUsingItem always stops use. */
    public void release(long now) {
        // Minecraft#handleKeybinds only releases while the client is still using.
        if (session != null) {
            session.stopTime = Long.MIN_VALUE;
            if (session.paused()) {
                trace(() -> "release refutes the pause");
                session.clientStarted |= session.pressed;
            }
            session.pausedAt = Long.MIN_VALUE;
        }
        for (Candidate candidate : candidates) {
            candidate.pausedAt = Long.MIN_VALUE;
            candidate.clientCanStart = true;
        }
        stopAtArrival("release", false, now, false, true);
    }

    /** SWAP_ITEM_WITH_OFFHAND: the server swaps hands and stops use. */
    public void swapHands(long now) {
        stopAtArrival("swap hands", false, now, false, false);
        swappedAt = now;
        Arrays.fill(emptied, false);
    }

    /** ServerboundSetCarriedItem. handleSetCarriedItem stops MAIN_HAND use on a different slot. */
    public void selectSlot(int slot, int fallback, long now) {
        if (slot < 0 || slot > 8) return;
        // Minecraft#tick sends the selected slot before handleKeybinds, after a scroll or key
        // selected it locally, so the client's last claimed use tick may already be unslowed.
        if (serverSlot(fallback) != slot) {
            stopAtArrival("select slot " + slot, true, now, true, false);
            emptied[0] = false;
        }
        serverSlot = slot;
    }

    /** ClientboundSetHeldSlot, at send. The server's next entity tick stops a changed item. */
    public void serverSelectSlot(int slot, long now) {
        if (slot < 0 || slot > 8) return;
        // ServerGamePacketListenerImpl#tryPickItem can put another item into the slot that stays selected.
        itemsMoved(now);
        serverSlot = slot;
    }

    /** A container click reached the server, or it sent its selected slot. */
    public void itemsMoved(long now) {
        usesNothing = false;
        Arrays.fill(emptied, false);
        itemsMovedAt = now;
    }

    /** Entity event 47 or 48 (LivingEntity#onEquippedItemBroken), at send, for a hand that held a damageable item. */
    public void serverBroke(boolean offhand, long now) {
        if (session != null && session.serverActive() && session.offhand == offhand) session.brokeAt = now;
    }

    /**
     * An empty stack the server sent into a hand, with the proof the client processes it at. It ends the use of an item
     * that broke, and a use no press began: a plugin that takes its item leaves the use flag set. The latter owes
     * nothing, as the client may have stopped it long before.
     */
    public void serverEmptiedHand(boolean offhand, int proof) {
        emptied[offhand ? 1 : 0] = true;
        if (session == null
                || !session.serverActive()
                || session.offhand != offhand
                || session.pressed && session.brokeAt == Long.MIN_VALUE
                || itemsMovedAt >= session.begun) return;
        long broke = session.brokeAt;
        trace(() -> "the used item was gone, " + proof(proof));
        usesNothing = true;
        emptyOffhand = offhand;
        if (broke == Long.MIN_VALUE) {
            session = null;
            return;
        }
        if (session.awaitingStart()) {
            endUnstarted(broke, proof);
        } else if (session.paused()) {
            session.endAtPause(broke);
            finish(session, false);
        } else {
            session.stopTime = Long.MIN_VALUE;
            session.serverEnds(broke);
            serverEnd(proof);
        }
    }

    /** An item in an emptied hand: LivingEntity#updatingUsingItem stops the use of nothing. */
    public void serverFilledHand(boolean offhand) {
        emptied[offhand ? 1 : 0] = false;
        if (emptyOffhand == offhand) usesNothing = false;
    }

    /**
     * Whether the client-view hand holds the used item before this tick. Losing it stops the
     * client at this tick's entity tick, so the use tentatively ends after the previous tick;
     * regaining it means the server never took it.
     */
    public void clientHolds(boolean holds) {
        if (session == null || !session.serverActive()) return;
        if (holds) {
            if (session.stoppedLocally()) trace(() -> "client view holds the item again: local stop refuted");
            else if (!session.clientHeld) trace(() -> "client view holds " + item(session.profile));
            session.clientHeld = true;
            session.stopTime = Long.MIN_VALUE;
        } else if (session.clientHeld && !session.stoppedLocally()) {
            session.stopTime = Math.max(session.start, lastTickEnd);
            session.stopTicks = session.ticks;
            session.stopUnslowed = session.unslowed;
            session.handDisturbed = true;
            trace(() -> "client view lost " + item(session.profile) + ": tentative local stop at "
                    + at(session.stopTime) + " after ticks=" + session.stopTicks);
        }
    }

    /**
     * The slowdown of the stack the used hand holds in both the client view and the server's view before this tick,
     * or NaN when they hold no same-item stack. LivingEntity#updatingUsingItem continues the use with the hand's
     * same-item stack, and LocalPlayer#modifyInput scales by its {@code UseEffects}.
     */
    public void heldEffects(float multiplier) {
        if (session != null && session.serverActive()) session.heldMultiplier = multiplier;
    }

    /**
     * The server sent the used item into the used hand, or never received the click that
     * removed it: it is still using the item, so the client's local stop is refuted.
     */
    public void serverKeepsItem(String cause) {
        if (session == null || !session.serverActive()) return;
        trace(() -> cause + ": server keeps " + item(session.profile)
                + (session.stoppedLocally() ? ", local stop refuted" : ""));
        session.stopTime = Long.MIN_VALUE;
        // Until the client view holds the item again (the correction at its proof), it cannot
        // claim another local stop; withholding that proof keeps every tick charged.
        session.clientHeld = false;
    }

    /**
     * The server sent another item into the used hand. The client stops at its next entity tick that still
     * sees it there (LivingEntity#updatingUsingItem); the server stops only if its own tick does.
     */
    public void serverTookItem(String cause) {
        if (session == null || !session.serverActive() || session.handDisturbed) return;
        trace(() -> cause + ": the used hand no longer holds " + item(session.profile));
        session.handDisturbed = true;
    }

    /**
     * The server sent {@code itemKey} into a hand. A client use of another item in that hand stops at its next
     * entity tick (LivingEntity#updatingUsingItem), so a later flag starts it again.
     */
    public void serverSentHand(boolean offhand, String itemKey) {
        if (localUse == null || localUse.offhand != offhand) return;
        for (SimItemStack stack : localUse.captured) if (stack != null && itemKey.equals(stack.itemKey())) return;
        localUse = null;
    }

    /**
     * {@link #serverKeepsItem} for a slot the server sent. Returns whether the used hand was disturbed since
     * the use began or the item was last returned: the client may have stopped, and does not resume by itself.
     */
    public boolean serverReturnedItem(String cause) {
        if (session == null || !session.serverActive()) return false;
        serverKeepsItem(cause);
        boolean disturbed = session.handDisturbed;
        session.handDisturbed = false;
        return disturbed;
    }

    /**
     * The server sent the stack a hand swap brought into {@code offhand}'s hand, behind the flag of a use that began
     * after the swap. That flag found the stack the hand held before on the client, whose use
     * LivingEntity#updatingUsingItem stops at the next tick, so the client starts this one at the flags resent behind
     * the slot. Returns whether the server uses that hand.
     */
    public boolean serverSentSwappedItem(boolean offhand, Profile profile, String itemKey) {
        if (session == null
                || !session.serverActive()
                || session.offhand != offhand
                || swappedAt == Long.MIN_VALUE
                || session.flagSentAt < swappedAt
                || session.flagSentAt - swappedAt > SWAP_PERIODS * session.maxPeriod) return false;
        trace(() -> "the server sent the swapped " + itemKey + " it uses: the client starts at the resent flag");
        session.profile = profile;
        serverKeepsItem("swapped item sent");
        session.handDisturbed = false;
        if (session.awaitingStart()) {
            session.startProof = NO_PROOF;
            session.awaitsResentFlag = true;
        }
        return true;
    }

    /**
     * The client processed the newest entity event 9 and lost the item in {@code offhand}'s hand to it.
     * LivingEntity#completeUsingItem finishes whatever the client uses then: a use pressed while the event was under
     * way ends on the client although the server only starts it. Returns whether such a use is open. The caller then
     * returns the item and resends the server's use flags behind it, which restart the client's use.
     */
    public boolean clientCompletedNext(boolean offhand, long now) {
        if (completionSentAt == Long.MIN_VALUE) return false;
        localUse = null;
        Candidate pressed = null;
        for (Candidate candidate : candidates)
            if (candidate.offhand == offhand
                    && candidate.clientCanStart
                    && candidate.endedAt == Long.MIN_VALUE
                    && candidate.start >= completionSentAt) pressed = candidate;
        if (pressed != null) {
            pressed.pausedAt = Math.max(pressed.start, lastTickEnd);
            pressed.pausedTick = Math.max(pressed.firstTick, tick);
            pressed.pauseClearSentAt = completionSentAt;
        } else if (session != null
                && session.serverActive()
                && session.offhand == offhand
                && session.pressed
                && session.clientStarted
                && session.begun >= completionSentAt) {
            if (session.paused()) session.resume(session.pausedAt);
            session.pauseUntilResent(Math.max(session.start, lastTickEnd), completionSentAt, now);
        } else return false;
        trace(() -> "event 9 finished the client's next use: client pauses until its item and flag return");
        return true;
    }

    /** The server's use flags are resent, at send, with the proof the client processes them at. */
    public void flagsResent(int proof, long now) {
        if (session == null || !session.awaitsResentFlag || !session.paused()) return;
        session.awaitsResentFlag = false;
        session.startProof = proof;
        session.pauseCap = Math.max(session.pauseCap, now - completionSentAt);
        if (proof == NO_PROOF) session.clientStarts(now);
    }

    /** A transaction the client acknowledged, in client order, at its arrival. */
    public void acknowledge(int transaction, long now) {
        if (answeredAt == Long.MIN_VALUE || now - answeredAt >= period) {
            answeredBefore = answeredAt;
            answersFrom = now;
        }
        answeredAt = now;
        if (frameAt == Long.MIN_VALUE || frameTicks > 0) {
            settleFrameEnds(false);
            frameBefore = frameAt;
            frameBeforeTicks = frameTicks;
            frameAt = now;
            frameTicks = 0;
        }
        if (transaction == clearProof) clearProof = NO_PROOF;
        if (!sentFlags.isEmpty()) processSentFlags(transaction, now);
        if (!ended.isEmpty()) acknowledgeEnded(transaction);
        if (session == null) return;
        if (session.serverActive()) {
            if (session.paused() && session.startProof == transaction) {
                trace(() -> "proof " + transaction + " acknowledged: the confirming flag restarts the paused use");
                session.clientStarts(now);
            }
            return;
        }
        if (session.proof != transaction) return;
        trace(() -> "proof " + transaction + " acknowledged: client processed the stop");
        finishAtArrival(session, now);
    }

    private void acknowledgeEnded(int transaction) {
        for (var it = ended.iterator(); it.hasNext(); ) {
            Session open = it.next();
            if (open.paused()) {
                if (open.startProof != transaction) continue;
                trace(() -> "proof " + transaction + " acknowledged: the client starts a use the server already ended");
                open.pausedAt = Long.MIN_VALUE;
                open.rebase(open.flagStart);
                open.ticks = open.usingAhead ? open.ticks - open.unslowed : 0;
                open.unslowed = 0;
            }
            if (open.proof == transaction || open.proof == NO_PROOF) {
                it.remove();
                finish(open, false);
            }
        }
    }

    private void processSentFlags(int transaction, long now) {
        for (var it = sentFlags.iterator(); it.hasNext(); ) {
            SentFlags flags = it.next();
            if (flags.proof != transaction) continue;
            it.remove();
            if (flags.active) restartPausedUse(flags, now);
            else pauseStartedUses(flags.sentAt);
        }
    }

    /** The client processed an earlier use's start flag, which restarts the use a stale clear stopped. */
    private void restartPausedUse(SentFlags flags, long now) {
        if (session == null
                || !session.serverActive()
                || !session.paused()
                || session.unstarted
                || session.awaitsResentFlag
                || session.offhand != flags.offhand
                || flags.sentAt >= session.flagSentAt) return;
        trace(() -> "stale use flags acknowledged during the use: the client restarts");
        session.pauseCap = Math.min(session.pauseCap, Math.max(0, flags.sentAt - session.pauseClearSentAt));
        session.clientStarts(now);
    }

    /** The client processed a flag clear after sending every pending use: each started use stops. */
    private void pauseStartedUses(long clearSentAt) {
        localUse = null;
        for (Candidate candidate : candidates) {
            if (candidate.endedAt != Long.MIN_VALUE || candidate.pausedAt != Long.MIN_VALUE) continue;
            candidate.pausedAt = Math.max(candidate.start, lastTickEnd);
            candidate.pausedTick = Math.max(candidate.firstTick, tick);
            candidate.pauseClearSentAt = clearSentAt;
            trace(() -> "stale flags clear acknowledged after use seq=" + candidate.sequence + ": client pauses");
        }
        if (session == null || !session.serverActive() || !session.clientStarted || session.paused()) return;
        session.pause(Math.max(session.start, lastTickEnd), clearSentAt);
        trace(() -> "stale flags clear acknowledged during the use: client pauses after ticks=" + session.ticks);
    }

    /** ServerboundClientTickEnd. {@code clockAtLeast} is a proven lower bound on the client's time. */
    public void tickEnd(Evidence evidence, long clockAtLeast, long now) {
        restartAtMainPress();
        long previous = lastTickEnd;
        long gap = now - previous;
        tick++;
        lastTickEnd = now;
        history[Math.floorMod(tick, HISTORY)] = evidence;
        arrivals[Math.floorMod(tick, ARRIVALS)] = now;
        if (++frameTicks == STALL_PERIODS
                && frameBefore != Long.MIN_VALUE
                && frameBeforeTicks <= STALL_PERIODS) {
            if (session != null) session.fullFrame(frameBefore, frameAt);
            for (Session open : ended) open.fullFrame(frameBefore, frameAt);
            settleFrameEnds(true);
        }
        chargeWithheldTick(now);
        lateFrameTick(now);
        long waited = waited(previous, now);
        waits[Math.floorMod(tick, ARRIVALS)] = waited;
        for (Session open : ended) {
            if (open.paused() && !open.usingAhead) continue;
            if (!open.paused()) {
                open.arrival(previous, gap, now);
                open.due = open.dueAfter(waited, now);
            }
            count(open, evidence);
        }
        if (session == null) return;
        // The flag resent behind a returned item sets how much time its pause takes out of the use.
        if (!session.paused() || !session.awaitsResentFlag) session.arrival(previous, gap, now);
        session.due = session.dueAfter(waited, now);
        count(session, evidence);
        if (session.firstTickEnd == Long.MIN_VALUE) session.firstTickEnd = now;
        // An unresolved local stop is settled by the server's next packets, not provisionally.
        if (!session.serverActive()
                || !session.tracked()
                || session.stoppedLocally()
                || session.paused()
                || clockAtLeast <= session.start) return;
        var outcome = new Outcome(
                Math.max(0, clockAtLeast - session.start - session.stalled(clockAtLeast)) * charge / session.maxPeriod,
                session.ticks,
                session.unslowed,
                true);
        if (onProgress.test(outcome)) {
            session.flagStart = Long.MIN_VALUE;
            session.rebase(clockAtLeast);
            session.ticks = 0;
            session.unslowed = 0;
        }
    }

    private long waited(long now) {
        return waited(lastTickEnd, now);
    }

    /**
     * The client time a tick end or stop arriving {@code now} took since {@code previous}. An answer proves a frame
     * that ran the ticks due by then.
     */
    private long waited(long previous, long now) {
        if (previous == Long.MIN_VALUE) return 0;
        long gap = now - previous;
        if (gap <= period || gap > STALL_PERIODS * period || answeredAt == Long.MIN_VALUE) return gap;
        long answered = now - answersFrom < period ? answeredBefore : answeredAt;
        return Math.max(period, now - Math.max(previous, answered));
    }

    private void lateFrameTick(long now) {
        if (lateEnd == null) return;
        if (!lateEnd.over(now)) lateEnd.arrival(now);
        if (lateEnd.over(now)) settleLateEnd();
    }

    private void settleLateEnd() {
        if (lateEnd == null) return;
        var settled = lateEnd.settled(charge);
        double excluded = lateEnd.outcome.expected() - settled.expected();
        long frame = lateEnd.frame;
        double dropped = lateEnd.frameDropped;
        lateEnd = null;
        trace(() -> String.format(Locale.ROOT, "late frame: %.2f caught up behind the use's end", excluded));
        settle(settled, frame, dropped);
    }

    private void chargeWithheldTick(long now) {
        if (droppedTicks == null) return;
        if (now > droppedTicks.until) {
            droppedTicks = null;
            return;
        }
        double owed = droppedTicks.arrival(now);
        if (owed <= 0) return;
        trace(() -> String.format(Locale.ROOT, "tick withheld through a finished use's stall: %.2f charged", owed));
        onFinished.accept(new Outcome(owed * charge, 0, 0, false));
    }

    public void reset() {
        if (tracking()) trace(() -> "reset");
        droppedTicks = null;
        lateEnd = null;
        usesNothing = false;
        Arrays.fill(emptied, false);
        itemsMovedAt = Long.MIN_VALUE;
        answeredAt = answersFrom = answeredBefore = Long.MIN_VALUE;
        frameAt = frameBefore = Long.MIN_VALUE;
        frameTicks = frameBeforeTicks = 0;
        frameEnds.clear();
        mainPressAt = Long.MIN_VALUE;
        completionSentAt = Long.MIN_VALUE;
        swappedAt = Long.MIN_VALUE;
        candidates.clear();
        localUse = null;
        session = null;
        ended.clear();
        pendingClear = false;
        clearProof = NO_PROOF;
        sentFlags.clear();
        serverSlot = -1;
        Arrays.fill(history, null);
        Arrays.fill(arrivals, Long.MIN_VALUE);
        lastTickEnd = Long.MIN_VALUE;
    }

    private void stopAtArrival(
            String cause, boolean mainHandOnly, long now, boolean lastTickMayBeLocal, boolean sentWhileUsing) {
        restartAtMainPress();
        if (localUse != null && !(mainHandOnly && localUse.offhand)) localUse = null;
        if (!(mainHandOnly && emptyOffhand)) usesNothing = false;
        int ended = 0;
        for (Candidate candidate : candidates) {
            if (!(mainHandOnly && candidate.offhand) && candidate.endedAt == Long.MIN_VALUE) {
                candidate.endedAt = now;
                candidate.endTick = tick;
                candidate.endWait = waited(now);
                candidate.pausedAt = Long.MIN_VALUE;
                candidate.lastTickMayBeLocal = lastTickMayBeLocal;
                ended++;
            }
        }
        int endedCandidates = ended;
        if (ended > 0) trace(() -> cause + " ends " + endedCandidates + " unconfirmed candidate(s)");
        if (session == null || (mainHandOnly && session.offhand)) return;
        if (!session.serverActive()) {
            if (sentWhileUsing) stopAfterServerEnd(cause, now, lastTickMayBeLocal);
            return;
        }
        pendingClear = true;
        if (session.awaitingStart()) {
            trace(() -> cause + " ends the use before the client started: charged at its start");
            endUnstarted(now, AWAITING_CLEAR);
            return;
        }
        // Minecraft#tick sends a stop before its ServerboundClientTickEnd: a late stop carries its tick's stall.
        if (late(session, now) && (!session.paused() || !session.awaitsResentFlag))
            session.arrival(lastTickEnd, now - lastTickEnd, now);
        if (session.paused()) {
            trace(() -> cause + " ends the paused use at " + at(now));
            session.endAtPause(now);
            finish(session, false);
            return;
        }
        if (session.stoppedLocally()) {
            trace(() -> cause + " ends the use at its local stop " + at(session.stopTime));
            session.endAtLocalStop();
            finish(session, false);
            return;
        }
        trace(() -> cause + " ends the use at " + at(now));
        double due = session.dueAfter(waited(now), now);
        session.serverEnd = now;
        finish(session, lastTickMayBeLocal, now, due);
    }

    /** Whether a packet arriving {@code now} belongs to a client tick more than one frame's ticks after the last. */
    private boolean late(Session session, long now) {
        return lastTickEnd != Long.MIN_VALUE && now - lastTickEnd > STALL_PERIODS * session.maxPeriod;
    }

    /**
     * The client processed the server's end, or pressed again, before its first tick end behind a stall.
     */
    private void finishAtArrival(Session finished, long now) {
        double due = finished.paused() ? 0 : finished.dueAfter(waited(now), now);
        if (!finished.paused() && late(finished, now)) {
            long before = finished.stalled(finished.serverEnd);
            finished.arrival(lastTickEnd, now - lastTickEnd, now);
            long excluded = finished.stalled(finished.serverEnd) - before;
            if (finished.tracked() && excluded > 0)
                droppedTicks = new DroppedTicks(now, finished.maxPeriod, excluded, droppedTicks);
        }
        finish(finished, false, now, due);
    }

    /** A release of a use the server ended and the client has not acknowledged ending. */
    private void stopAfterServerEnd(String cause, long now, boolean lastTickMayBeLocal) {
        if (session.paused()) return;
        boolean late = late(session, now);
        if (late ? session.serverEnd <= Math.max(lastTickEnd, session.start) : !session.endedInStall()) return;
        double due = session.dueAfter(waited(now), now);
        if (late) session.arrival(lastTickEnd, now - lastTickEnd, now);
        trace(() -> cause + " ends the client's use before it processed the server's end in a stall, after ticks="
                + session.ticks);
        finish(session, lastTickMayBeLocal, now, due);
    }

    private void serverEnd(int proof) {
        session.proof = proof;
        if (proof == NO_PROOF) finish(session, false);
    }

    /**
     * The server ended a use the client has not started. The client still starts it at the confirming flag and
     * stops at this end, so the ticks between the acknowledgements of the two proofs pay for the server's time
     * from that flag's send to this end.
     */
    private void endUnstarted(long end, int endProof) {
        var unstarted = session;
        unstarted.serverEnd = end;
        unstarted.proof = endProof;
        unstarted.lastUnslowed = false;
        awaitEnd(unstarted);
    }

    /** Keeps the open use, which the server ended, until the client processes that end. */
    private void awaitEnd(Session finished) {
        session = null;
        if (ended.size() == MAX_CANDIDATES) finish(ended.peekFirst(), false);
        ended.addLast(finished);
    }

    /** A press that starts a use proves the client stopped each use it started before (Minecraft#handleKeybinds). */
    private void finishEnded(long now) {
        if (ended.isEmpty()) return;
        for (Session open : List.copyOf(ended)) if (!open.paused()) finishAtArrival(open, now);
    }

    /** The proof of the flag clear that follows an end already observed. */
    private void endProof(int proof) {
        for (var it = ended.iterator(); it.hasNext(); ) {
            Session open = it.next();
            if (open.proof != AWAITING_CLEAR) continue;
            open.proof = proof;
            if (proof == NO_PROOF && !open.paused()) {
                it.remove();
                finish(open, false);
            }
        }
    }

    private void count(Session session, Evidence evidence) {
        session.ticks++;
        float multiplier = session.multiplier();
        double offset = session.tracked() && evidence != null ? evidence.offset(multiplier) : 0;
        session.lastUnslowed = offset > threshold;
        if (!session.lastUnslowed) return;
        session.unslowed++;
        trace(() -> String.format(
                Locale.ROOT,
                "tick unslowed: offset=%.5f above %.5f at x%.2f (ticks=%d unslowed=%d)",
                offset,
                threshold,
                multiplier,
                session.ticks,
                session.unslowed));
    }

    private void finish(Session finished, boolean lastTickMayBeLocal) {
        finish(finished, lastTickMayBeLocal, Long.MIN_VALUE, 0);
    }

    /** {@code due} is how many client ticks due before the use ended at {@code at} have not arrived. */
    private void finish(Session finished, boolean lastTickMayBeLocal, long at, double due) {
        if (session == finished) session = null;
        ended.remove(finished);
        if (!finished.tracked()) {
            trace(() -> "use of " + item(finished.profile) + " ended; it has no slowdown");
            return;
        }
        int unslowed = finished.unslowed - (lastTickMayBeLocal && finished.lastUnslowed ? 1 : 0);
        double charged = Math.max(0, finished.serverEnd - finished.start - finished.stalled(finished.serverEnd))
                * charge
                / finished.maxPeriod;
        // The part of a server-started use that falls between two client ticks, at most one period.
        double allowed = finished.clientStarted ? finished.paidAheadOfFlag() * charge / finished.maxPeriod : charge;
        double unaligned = Math.min(Math.max(0, charged - (finished.ticks - unslowed)), allowed);
        if (unaligned > 0)
            trace(() -> String.format(Locale.ROOT, "%.3f of the use's unpaid time is not tick aligned", unaligned));
        settleLateEnd();
        var outcome = new Outcome(charged - unaligned, finished.ticks, unslowed, false);
        double dropped = frameTicks < STALL_PERIODS
                        && frameBefore != Long.MIN_VALUE
                        && frameBeforeTicks <= STALL_PERIODS
                ? finished.droppedBeyondStalls(frameBefore, frameAt) * charge / finished.maxPeriod
                : 0;
        if (due > 0 && outcome.debt() > 0) lateEnd = new LateEnd(outcome, at, finished.maxPeriod, due, frameAt, dropped);
        else settle(outcome, frameAt, dropped);
    }

    /** {@code dropped} is the charge the frame that began at {@code frame} drops if it runs all the ticks it may. */
    private void settle(Outcome outcome, long frame, double dropped) {
        if (dropped <= 0 || outcome.debt() <= 0 || frame != frameAt) {
            onFinished.accept(outcome);
            return;
        }
        frameEnds.add(new FrameEnd(outcome, dropped));
        if (frameTicks >= STALL_PERIODS) settleFrameEnds(true);
    }

    /** The frame of these ends is over, or ran all the ticks it may. */
    private void settleFrameEnds(boolean full) {
        if (frameEnds.isEmpty()) return;
        for (FrameEnd end : frameEnds) {
            Outcome outcome = end.outcome();
            double dropped = full ? Math.min(end.dropped(), outcome.debt()) : 0;
            onFinished.accept(new Outcome(outcome.expected() - dropped, outcome.ticks(), outcome.unslowed(), false));
        }
        frameEnds.clear();
    }

    private void trace(Supplier<String> message) {
        int at = tick;
        trace.accept(() -> "t=" + at + " " + message.get());
    }

    /** Time since the current use's packet arrived. */
    private String at(long time) {
        return session == null ? "?" : String.format(Locale.ROOT, "+%.1fms", (time - session.begun) / 1.0E6);
    }

    private static String hand(boolean offhand) {
        return offhand ? "offhand" : "main hand";
    }

    private static String item(Profile profile) {
        return profile.itemKey() == null ? "an ambiguous item" : profile.itemKey();
    }

    private static String proof(int proof) {
        return proof == NO_PROOF ? "no proof" : "proof " + proof;
    }

    private static String describe(Profile profile) {
        return String.format(
                Locale.ROOT, "%s x%.2f duration=%d", item(profile), profile.multiplier(), profile.duration());
    }

    /**
     * Whether the client's press starts a use, from the client-view hand stack at a ServerboundUseItem
     * ({@code useItem}) or a ServerboundUseItemOn. Minecraft#startUseItem sends ServerboundUseItem only for a
     * non-empty hand, so an empty client-view hand at one is not the stack the client pressed.
     */
    public static boolean clientCanStart(SimItemStack stack, boolean useItem) {
        return useItem && (stack == null || stack.isEmpty()) || clientCanStart(stack);
    }

    /**
     * Whether the client's own ItemStack#use of this stack starts a use. Item#use starts one only from a
     * consumable, blocks-attacks or kinetic-weapon component, the use items (the eye of ender too, with no
     * duration) start one from their own Item#use,
     * and CrossbowItem#use shoots a charged crossbow instead (its projectiles are cleared only server-side).
     */
    public static boolean clientCanStart(SimItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (stack.is("minecraft:ender_eye")) return true;
        if (ClientItemUseState.duration(stack) == 0) return false;
        if (!stack.is("minecraft:crossbow")) return true;
        var charged = stack.components().get("minecraft:charged_projectiles");
        return charged == null
                || !charged.isJsonArray()
                || charged.getAsJsonArray().isEmpty();
    }

    /**
     * Use effects of the item the server is most likely using. Only stacks with a use are
     * candidates; when none is known the server still proved a use, so vanilla's default
     * {@code UseEffects} applies. Multiple candidates take the weakest slowdown.
     */
    public static Profile profile(List<SimItemStack> stacks, ClientVersion version) {
        float multiplier = -1;
        int duration = 0;
        String key = null;
        boolean uniqueKey = true;
        boolean uniqueDuration = true;
        for (SimItemStack stack : stacks) {
            if (stack == null || stack.isEmpty()) continue;
            int ticks = ClientItemUseState.duration(stack);
            if (ticks == 0) continue;
            multiplier = Math.max(
                    multiplier, ClientItemUseState.effects(stack, version).speedMultiplier());
            if (key == null) {
                key = stack.itemKey();
                duration = ticks;
            } else {
                uniqueKey &= key.equals(stack.itemKey());
                uniqueDuration &= duration == ticks;
            }
        }
        if (multiplier < 0) return new Profile(ItemComponents.UseEffects.DEFAULT.speedMultiplier(), 0, null);
        return new Profile(multiplier, uniqueDuration ? duration : 0, uniqueKey ? key : null);
    }
}
