package ac.cult.cultac.utils.data;

import ac.cult.blocksim.data.ItemComponents;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.network.protocol.ClientVersion;
import java.util.ArrayDeque;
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
 * <p>A use is charged for all the time the server spent in it, however the client's ticks arrive. A client that
 * holds its ticks back while the server uses the item and sends them unslowed afterwards looks exactly like one
 * that stalled, so neither a gap in the tick ends nor the order in which the client answers the server's packets
 * takes time out of a use.
 *
 * <p>A use the server starts without a use packet (a plugin), or whose use packet it acknowledged before its flag,
 * is charged from the flag's send. A client's own use starts in Minecraft#handleKeybinds, where a release also
 * ends it, so it spans whole client ticks; a flag lands wherever between two ticks, so up to one period of such a
 * use's unpaid time is not charged. That only lowers a debt; it never becomes credit.
 *
 * <p>LivingEntity#updatingUsingItem continues a use with the hand's current stack while it is the same item, and
 * LocalPlayer#modifyInput scales the input by that stack's UseEffects, so a tick is judged at the weaker slowdown
 * of the use's own stack and the same-item stack both views hold ({@link #heldEffects}).
 *
 * <p>An item that breaks or is taken in use can leave the server's use flag set for an empty stack, which the client
 * does not use. A use ends when the server sends an empty stack into its hand ({@link #serverEmptiedHand}), one
 * no press began without a charge, and a flag the server sends for a hand it holds nothing in starts no charged use.
 *
 * <p>The flag clear of one use can reach the client after its press of the next and stops that use too
 * (LocalPlayer#onSyncedDataUpdated), while the server uses on. Minecraft#startUseItem sets rightClickDelay to 4,
 * and Minecraft#handleKeybinds presses again once it runs out while the key is held and the client uses nothing,
 * so such a client is unslowed in at most the three ticks after its press tick. When a use was pressed within
 * {@link #STALE_CLEAR_TICKS} periods of the server sending a clear, unslowed ticks among those three are not
 * charged. That rests on when the server sent its own packets and received the press, never on the client's
 * answers, and a client has to end a use and press again to get it.
 *
 * <p>Owner-thread only. Times are local nanoseconds at this connection, never client claims.
 */
public final class ServerItemUseView {
    public static final int NO_PROOF = Integer.MIN_VALUE;
    private static final int HISTORY = 64;
    private static final int MAX_CANDIDATES = 8;
    /** Client tick periods after a flag clear's send in which a press may have been made before the clear came. */
    public static final int STALE_CLEAR_TICKS = 10;
    /** Minecraft#startUseItem's rightClickDelay: a held key presses again this many ticks after a press. */
    private static final int RIGHT_CLICK_DELAY = 4;

    /** A finished movement tick's residual input, evaluated at a use slowdown. */
    @FunctionalInterface
    public interface Evidence {
        double offset(float multiplier);
    }

    /** Server-view use effects. {@code itemKey} is null when the held item is not uniquely known. */
    public record Profile(float multiplier, int duration, String itemKey) {}

    /** The use of an empty hand: it slows nothing and is never charged. */
    public static final Profile NOTHING = new Profile(1F, 0, null);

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
        long maxPeriod;
        long endedAt = Long.MIN_VALUE;
        int endTick;
        boolean lastTickMayBeLocal;

        Candidate(boolean offhand, int sequence, long start, int firstTick, List<SimItemStack> captured, long period) {
            this.offhand = offhand;
            this.sequence = sequence;
            this.start = start;
            this.firstTick = firstTick;
            this.captured = captured;
            this.maxPeriod = period;
        }
    }

    private static final class Session {
        final boolean offhand;
        final Profile profile;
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
        // A use packet started this use; a flag alone starts one between two client ticks.
        boolean pressed;
        // The used hand's same-item stack this tick, NaN when unknown (LivingEntity#updatingUsingItem uses it).
        float heldMultiplier = Float.NaN;
        // The press came so soon after a flag clear's send that the clear may have stopped this use on the client.
        boolean afterClear;
        // Ticks since the press, the press tick the first; never rebased.
        int seen;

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

        void endAtLocalStop() {
            serverEnd = stopTime;
            ticks = stopTicks;
            unslowed = stopUnslowed;
            lastUnslowed = false;
        }
    }

    private final Evidence[] history = new Evidence[HISTORY];
    private final ArrayDeque<Candidate> candidates = new ArrayDeque<>();
    private final Resolver resolver;
    private final Consumer<Outcome> onFinished;
    // Returns true when the provisional debt was settled, rebasing the use at the proven clock.
    private final Predicate<Outcome> onProgress;
    // Lazily formatted model decisions for item-use debugging.
    private final Consumer<Supplier<String>> trace;
    private Session session;
    private int tick;
    private long lastTickEnd = Long.MIN_VALUE;
    private boolean pendingClear;
    // When the server last sent a flag clear.
    private long lastClear = Long.MIN_VALUE;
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
        for (Candidate candidate : candidates) candidate.maxPeriod = Math.max(candidate.maxPeriod, period);
    }

    /** The server's selected hotbar slot, or {@code fallback} before the first observation. */
    public int serverSlot(int fallback) {
        return serverSlot < 0 ? fallback : serverSlot;
    }

    /** Whether movement evidence is needed for the next tick. */
    public boolean tracking() {
        return session != null || !candidates.isEmpty();
    }

    /** The hand and item a server-view use is bound to, or null when no use is active server-side. */
    public String activeItem(boolean offhand) {
        return session != null && session.serverActive() && session.offhand == offhand
                ? session.profile.itemKey()
                : null;
    }

    /** ServerboundUseItem/ServerboundUseItemOn, at arrival. */
    public void use(boolean offhand, int sequence, long now, List<SimItemStack> captured) {
        // LivingEntity#startUsingItem is a no-op while the server is already using an item.
        if (session != null && session.serverActive()) {
            trace(() -> "use seq=" + sequence + " " + hand(offhand) + " ignored: server already using "
                    + item(session.profile));
            return;
        }
        // A vanilla client cannot send a use before processing the previous stop, so the
        // previous use's client window cannot extend past this packet.
        if (session != null) finish(session, false);
        if (candidates.size() == MAX_CANDIDATES) candidates.removeFirst();
        candidates.addLast(new Candidate(offhand, sequence, now, tick, List.copyOf(captured), period));
        trace(() -> "use seq=" + sequence + " " + hand(offhand) + " candidate, holding "
                + captured.stream().map(SimItemStack::itemKey).toList());
    }

    /** ClientboundBlockChangedAck: the server has processed every use up to {@code sequence}. */
    public void serverAck(int sequence) {
        // The level tick's self flags precede this connection-tick acknowledgement.
        int before = candidates.size();
        candidates.removeIf(candidate -> candidate.sequence <= sequence);
        int rejected = before - candidates.size();
        if (rejected > 0)
            trace(() -> "ack seq=" + sequence + " without a use flag: server rejected " + rejected + " candidate(s)");
    }

    /** Self DATA_LIVING_ENTITY_FLAGS, at send. */
    public void serverFlags(boolean active, boolean offhand, int proof, long now) {
        if (!active) {
            lastClear = now;
            // The flag clear that follows a stop already accounted for at its cause.
            if (pendingClear) {
                pendingClear = false;
                trace(() -> "flags clear: follows a stop already accounted");
                return;
            }
            if (session == null || !session.serverActive()) return;
            if (session.stoppedLocally()) {
                // The server confirms the client's local stop: neither side used the item after it.
                trace(() -> "flags clear: server confirms the local stop at " + at(session.stopTime));
                session.endAtLocalStop();
                finish(session, false);
            } else {
                trace(() -> "flags clear at " + at(now) + ", " + proof(proof));
                serverEnd(now, proof);
            }
            return;
        }
        if (session != null && session.serverActive()) return;
        // Any clear owed by an earlier use was sent before this flag; it can no longer arrive.
        pendingClear = false;
        Candidate candidate = null;
        for (var it = candidates.descendingIterator(); it.hasNext(); ) {
            Candidate next = it.next();
            if (next.offhand == offhand) {
                candidate = next;
                break;
            }
        }
        candidates.clear();
        if (session != null) finish(session, false);
        var profile = resolver.resolve(offhand, candidate == null ? List.of() : candidate.captured);
        // Without a matching use packet (a plugin start), the observation itself bounds the start.
        session = new Session(
                offhand,
                profile,
                candidate == null ? now : candidate.start,
                candidate == null ? period : Math.max(period, candidate.maxPeriod));
        session.pressed = candidate != null;
        session.afterClear = candidate != null
                && lastClear != Long.MIN_VALUE
                && candidate.start - lastClear <= STALE_CLEAR_TICKS * session.maxPeriod;
        var started = session;
        if (candidate == null) {
            trace(() -> "flags use " + hand(offhand) + " without a use packet: " + describe(started.profile));
            return;
        }
        int end = candidate.endedAt == Long.MIN_VALUE ? tick : candidate.endTick;
        for (int i = candidate.firstTick + 1; i <= end; i++)
            count(session, i > tick - HISTORY ? history[Math.floorMod(i, HISTORY)] : null);
        var confirmed = candidate;
        trace(() -> "flags use " + hand(offhand) + " confirms seq=" + confirmed.sequence + " at " + at(now) + ": "
                + describe(started.profile) + ", replayed ticks=" + started.ticks + " unslowed=" + started.unslowed
                + (started.afterClear ? ", pressed within reach of a flag clear" : ""));
        if (candidate.endedAt != Long.MIN_VALUE) {
            // The use was already stopped by a later packet the server processes in order.
            trace(() -> "use already stopped at " + at(confirmed.endedAt) + " by a later packet");
            session.serverEnd = candidate.endedAt;
            pendingClear = true;
            finish(session, candidate.lastTickMayBeLocal);
        }
    }

    /**
     * Entity event 9, at send. ServerPlayer#completeUsingItem sends it only for the use it completes, and a server
     * behind on its ticks runs them back to back, so it can come sooner than the item's use duration.
     */
    public void serverComplete(int proof, long now) {
        if (session == null || !session.serverActive()) return;
        trace(() -> "event 9 at " + at(now) + ", " + proof(proof)
                + (session.stoppedLocally() ? ", refutes the local stop" : ""));
        // updatingUsingItem stops a changed item before it can complete, so a local stop was refuted.
        session.stopTime = Long.MIN_VALUE;
        serverEnd(now, proof);
        pendingClear = true;
    }

    /** RELEASE_USE_ITEM: LivingEntity#releaseUsingItem always stops use. */
    public void release(long now) {
        // Minecraft#handleKeybinds only releases while the client is still using.
        if (session != null) session.stopTime = Long.MIN_VALUE;
        stopAtArrival("release", false, now, false);
    }

    /** SWAP_ITEM_WITH_OFFHAND: the server swaps hands and stops use. */
    public void swapHands(long now) {
        stopAtArrival("swap hands", false, now, false);
    }

    /** ServerboundSetCarriedItem. handleSetCarriedItem stops MAIN_HAND use on a different slot. */
    public void selectSlot(int slot, int fallback, long now) {
        if (slot < 0 || slot > 8) return;
        // Minecraft#tick sends the selected slot before handleKeybinds, after a scroll or key
        // selected it locally, so the client's last claimed use tick may already be unslowed.
        if (serverSlot(fallback) != slot) stopAtArrival("select slot " + slot, true, now, true);
        serverSlot = slot;
    }

    /** ClientboundSetHeldSlot, at send. The server's next entity tick stops a changed item. */
    public void serverSelectSlot(int slot) {
        if (slot >= 0 && slot <= 8) serverSlot = slot;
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
     * The slowdown of the stack the used hand holds in both the client view and the server's view before this tick,
     * or NaN when they hold no same-item stack.
     */
    public void heldEffects(float multiplier) {
        if (session != null && session.serverActive()) session.heldMultiplier = multiplier;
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
     * The server sent an empty stack into {@code offhand}'s hand. An item that breaks or is taken in use can leave the
     * server's use flag set for an empty stack (LivingEntity#updatingUsingItem finds the stack it shrank to the same
     * item as the empty hand), where neither side uses anything, so a use of that hand ends here. Only the server
     * sends this slot, so a client cannot end a use with it. A use no press began owes nothing: its flag may have
     * stood long after the client stopped.
     */
    public void serverEmptiedHand(boolean offhand, long now) {
        if (session == null || !session.serverActive() || session.offhand != offhand) return;
        trace(() -> "server emptied the used hand at " + at(now) + ": the use ends");
        if (!session.pressed) {
            session = null;
            return;
        }
        if (session.stoppedLocally()) session.endAtLocalStop();
        else session.serverEnd = now;
        finish(session, false);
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
     * The client processed an entity event 9 and lost the item in {@code offhand}'s hand to it.
     * LivingEntity#completeUsingItem finishes whatever the client uses then: a use pressed while the event was under
     * way ends on the client although the server only starts it. Returns whether such a use is open: the event ended
     * the server's use it was sent for, so any use open now was pressed after it. The caller then returns the item
     * and resends the server's use flags behind it, which restart the client's use. The use is charged throughout.
     */
    public boolean clientCompletedNext(boolean offhand) {
        if (session != null && session.serverActive()) return session.offhand == offhand && session.pressed;
        for (Candidate candidate : candidates)
            if (candidate.offhand == offhand && candidate.endedAt == Long.MIN_VALUE) return true;
        return false;
    }

    /** A transaction the client acknowledged, in client order. */
    public void acknowledge(int transaction) {
        if (session == null || session.serverActive() || session.proof != transaction) return;
        trace(() -> "proof " + transaction + " acknowledged: client processed the stop");
        finish(session, false);
    }

    /** ServerboundClientTickEnd. {@code clockAtLeast} is a proven lower bound on the client's time. */
    public void tickEnd(Evidence evidence, long clockAtLeast, long now) {
        tick++;
        lastTickEnd = now;
        history[Math.floorMod(tick, HISTORY)] = evidence;
        if (session == null) return;
        count(session, evidence);
        // The client uses the item until it processes the server's end, and answers that end before its next tick.
        // An unslowed tick ahead of that answer is one of a client that had already stopped, so nothing it still
        // sends pays for the use: waiting for an answer it holds back would only put the debt off.
        if (!session.serverActive() && session.pressed && session.lastUnslowed) {
            session.ticks--;
            session.unslowed--;
            trace(() -> "unslowed tick before the stop's proof: the client had stopped");
            finish(session, false);
            return;
        }
        // An unresolved local stop is settled by the server's next packets, not provisionally.
        if (!session.serverActive() || !session.tracked() || session.stoppedLocally() || clockAtLeast <= session.start)
            return;
        var outcome = new Outcome(
                (clockAtLeast - session.start) * charge / session.maxPeriod, session.ticks, session.unslowed, true);
        if (onProgress.test(outcome)) {
            session.start = clockAtLeast;
            session.ticks = 0;
            session.unslowed = 0;
        }
    }

    public void reset() {
        if (tracking()) trace(() -> "reset");
        candidates.clear();
        session = null;
        pendingClear = false;
        lastClear = Long.MIN_VALUE;
        serverSlot = -1;
        Arrays.fill(history, null);
        lastTickEnd = Long.MIN_VALUE;
    }

    private void stopAtArrival(String cause, boolean mainHandOnly, long now, boolean lastTickMayBeLocal) {
        int ended = 0;
        for (Candidate candidate : candidates) {
            if (!(mainHandOnly && candidate.offhand) && candidate.endedAt == Long.MIN_VALUE) {
                candidate.endedAt = now;
                candidate.endTick = tick;
                candidate.lastTickMayBeLocal = lastTickMayBeLocal;
                ended++;
            }
        }
        int endedCandidates = ended;
        if (ended > 0) trace(() -> cause + " ends " + endedCandidates + " unconfirmed candidate(s)");
        if (session == null || !session.serverActive() || (mainHandOnly && session.offhand)) return;
        pendingClear = true;
        if (session.stoppedLocally()) {
            trace(() -> cause + " ends the use at its local stop " + at(session.stopTime));
            session.endAtLocalStop();
            finish(session, false);
            return;
        }
        trace(() -> cause + " ends the use at " + at(now));
        session.serverEnd = now;
        finish(session, lastTickMayBeLocal);
    }

    private void serverEnd(long now, int proof) {
        session.serverEnd = now;
        session.proof = proof;
        if (proof == NO_PROOF) finish(session, false);
    }

    private void count(Session session, Evidence evidence) {
        session.ticks++;
        session.seen++;
        float multiplier = session.multiplier();
        double offset = session.tracked() && evidence != null ? evidence.offset(multiplier) : 0;
        session.lastUnslowed = offset > threshold;
        if (!session.lastUnslowed) return;
        // A stale flag clear stopped the client after its press tick, and its held key presses again at the fifth.
        if (session.afterClear && session.seen > 1 && session.seen <= RIGHT_CLICK_DELAY) {
            session.lastUnslowed = false;
            trace(() -> String.format(
                    Locale.ROOT,
                    "tick unslowed: offset=%.5f at x%.2f, not charged: a flag clear may have stopped the use",
                    offset,
                    multiplier));
            return;
        }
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
        if (session == finished) session = null;
        if (!finished.tracked()) {
            trace(() -> "use of " + item(finished.profile) + " ended; it has no slowdown");
            return;
        }
        int unslowed = finished.unslowed - (lastTickMayBeLocal && finished.lastUnslowed ? 1 : 0);
        double charged = Math.max(0, finished.serverEnd - finished.start) * charge / finished.maxPeriod;
        // The part of a flag-started use that falls between two client ticks, at most one period.
        double unaligned =
                finished.pressed ? 0 : Math.min(Math.max(0, charged - (finished.ticks - unslowed)), charge);
        if (unaligned > 0)
            trace(() -> String.format(Locale.ROOT, "%.3f of the use's unpaid time is not tick aligned", unaligned));
        onFinished.accept(new Outcome(charged - unaligned, finished.ticks, unslowed, false));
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
