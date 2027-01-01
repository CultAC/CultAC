package ac.cult.cultac.utils.data;

import ac.cult.blocksim.data.ItemComponents;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.value.Hand;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/**
 * LocalPlayer.startedUsingItem and the outstanding use obligation are different state.
 * LivingEntity.updatingUsingItem can silently clear the former without clearing the latter.
 * All transitions run on the ordered player packet stream, never the Bukkit tick thread.
 */
public final class ClientItemUseState {
    /**
     * One client tick's use state. {@code possiblyUsing} is whether LivingEntity#isUsingItem may hold, and
     * {@code possiblyBlocksSprint} whether a use it may hold lacks UseEffects#canSprint
     * (LocalPlayer#isSlowDueToUsingItem from 1.21.11). {@code multipliers} holds every LocalPlayer#modifyInput
     * item-use multiplier the client may travel with: 1 while it may not be using, each use it may hold, and the
     * outstanding one. The legal, required and slowest multipliers are among them.
     * {@code endedMultiplier} is that of a use that ended a few client ticks ago, 1 without one.
     */
    public record Snapshot(
            long session,
            int tick,
            int proof,
            float legalMultiplier,
            float requiredMultiplier,
            float slowestMultiplier,
            boolean canSprint,
            boolean required,
            boolean definitelyUsing,
            boolean possiblyUsing,
            boolean possiblyBlocksSprint,
            List<Float> multipliers,
            float endedMultiplier) {
        public static final Snapshot NONE = new Snapshot(0, -1, -1, 1, 1, 1, true, false, false, false, false);

        public Snapshot {
            multipliers = List.copyOf(multipliers);
        }

        /** A snapshot whose only possible multipliers are its legal, required and slowest ones. */
        public Snapshot(
                long session,
                int tick,
                int proof,
                float legalMultiplier,
                float requiredMultiplier,
                float slowestMultiplier,
                boolean canSprint,
                boolean required,
                boolean definitelyUsing,
                boolean possiblyUsing,
                boolean possiblyBlocksSprint) {
            this(
                    session,
                    tick,
                    proof,
                    legalMultiplier,
                    requiredMultiplier,
                    slowestMultiplier,
                    canSprint,
                    required,
                    definitelyUsing,
                    possiblyUsing,
                    possiblyBlocksSprint,
                    distinct(legalMultiplier, requiredMultiplier, slowestMultiplier),
                    1);
        }

        /** A snapshot whose possible uses are exactly its definite one. */
        public Snapshot(
                long session,
                int tick,
                int proof,
                float legalMultiplier,
                float requiredMultiplier,
                float slowestMultiplier,
                boolean canSprint,
                boolean required,
                boolean definitelyUsing) {
            this(
                    session,
                    tick,
                    proof,
                    legalMultiplier,
                    requiredMultiplier,
                    slowestMultiplier,
                    canSprint,
                    required,
                    definitelyUsing,
                    definitelyUsing,
                    definitelyUsing && !canSprint);
        }

        /** {@link #multipliers}, and the one of a use that just ended. */
        public List<Float> travelMultipliers() {
            if (endedMultiplier >= 1 || multipliers.contains(endedMultiplier)) return multipliers;
            var travel = new ArrayList<>(multipliers);
            travel.add(endedMultiplier);
            return travel;
        }

        private static List<Float> distinct(float... multipliers) {
            var distinct = new ArrayList<Float>(multipliers.length);
            for (float multiplier : multipliers) if (!distinct.contains(multiplier)) distinct.add(multiplier);
            return distinct;
        }
    }

    public record ActiveUse(Hand hand, String itemKey) {}

    private record Use(Hand hand, SimItemStack stack, int remaining, SimItemStack boundStack) {}

    /**
     * A use the client started on its own in client tick {@code tick} while a completion of its previous use was in
     * flight to it. {@code duration} is a consumable's use duration, which caps how long the restart may slow the
     * client, and 0 for a use it holds until a release.
     */
    private record Restart(Hand hand, SimItemStack stack, int sequence, int tick, int duration) {
        boolean cappedByItsDuration() {
            return duration > 0;
        }

        /**
         * The use duration has passed on the client ticks counted from the use_item, counted as the server's
         * LivingEntity#updateUsingItem counts it: vanilla completes a use only on the server.
         */
        boolean ranItsDuration(int at) {
            return cappedByItsDuration() && at - tick >= duration - 1;
        }
    }

    /** Client ticks, from the first one after the end, that an ended use's multiplier stays possible. */
    private static final int ENDED_USE_TICKS = 11;

    /** Client ticks a use stopped at a slot change waits for the server's clear. */
    private static final int STOPPED_USE_TICKS = 100;

    /** One LivingEntity.completeUsingItem outcome: the used hand and its native inventory slot. */
    public record Completion(Hand hand, int slot) {}

    /** Client outcomes of a completion event; {@code skipped} is a client that completes nothing. */
    public record Completions(List<Completion> completions, boolean skipped) {}

    /** A stack LivingEntity#releaseUsingItem may release, from the hand the use holds. */
    public record Release(Hand hand, SimItemStack stack) {}

    /** The {@code before} and {@code after} of a player storage slot whose block a click placed. */
    public record Shrunk(int storageSlot, SimItemStack before, SimItemStack after) {}

    private List<Use> candidates = List.of();
    private boolean inactive = true;
    private Use obligation;
    private boolean serverReplacedMain;
    private boolean serverReplacedOff;
    // The main-hand use the server stopped at a slot change. The client may slow by it until it has handled the
    // server's clear. A use the server never started has none.
    private Use stopped;
    private int stoppedFrom;
    private boolean emptiedByDrop;
    private long session;
    private int lastPreparedTick = Integer.MIN_VALUE;
    private Snapshot prepared = Snapshot.NONE;
    private final Map<SimItemStack, Integer> possiblyChanged = new IdentityHashMap<>();
    private boolean possiblyFull;
    // One per hand and item: the latest use_item of each, since acknowledgements are cumulative.
    private final List<Restart> restarts = new ArrayList<>(2);
    private int completionsInFlight;
    // The stacks of the use held before its last end.
    private List<SimItemStack> ended = List.of();
    private int endedFrom;
    private boolean endedPending;
    private boolean openUntilSwing;
    private @Nullable Shrunk shrunk;

    /**
     * An uncertain start keeps the candidate while the client may equally not be using; the
     * server may equally have refused it, so it opens no use obligation.
     */
    public void start(Hand hand, SimItemStack stack, int remainingTicks, boolean certain) {
        if (stack.isEmpty()) return;
        // A predicted successful use is LocalPlayer.startUsingItem, not a server flag assignment.
        // After a slot change the server uses nothing, so it starts a use the client sends then.
        if (!inactive && obligation != null) return;
        Use use = new Use(hand, stack.copy(), remainingTicks, stack);
        candidates = List.of(use);
        inactive = !certain;
        openUntilSwing = false;
        if (!certain) return;
        obligation = use;
        stopped = null;
        session++;
    }

    /**
     * An uncertain start by a click that otherwise placed a block: Minecraft#startUseItem swings for the placement
     * alone, and while the client uses an item its attack key swings for nothing. {@code shrunk} is what the placement
     * took from {@code stack}, or null.
     */
    public void startUnlessSwung(Hand hand, SimItemStack stack, int remainingTicks, @Nullable Shrunk shrunk) {
        if (stack.isEmpty() || !inactive) return;
        start(hand, stack, remainingTicks, false);
        openUntilSwing = true;
        this.shrunk = shrunk;
    }

    /**
     * The stack a click without a swing left whole, asked once after the client's actions of a tick: BlockItem#place
     * shrinks it only when it places, and Minecraft#startUseItem swings for that right after the click.
     */
    @Nullable
    Shrunk takeUnplaced() {
        Shrunk unplaced = openUntilSwing ? shrunk : null;
        shrunk = null;
        return unplaced;
    }

    /** The client swung a hand on its own. */
    public void swung() {
        if (!openUntilSwing) return;
        openUntilSwing = false;
        candidates = List.of();
    }

    public void serverFlags(boolean active, Hand hand, SimItemStack main, SimItemStack off, List<SimItemStack> hotbar) {
        if (!active) {
            release();
            return;
        }
        var next = new ArrayList<>(candidates);
        boolean couldNotStart = false;
        if (inactive) {
            for (SimItemStack stack : hand == Hand.MAIN_HAND ? hotbar : List.of(off)) {
                // LivingEntity.startUsingItem cannot start an empty hand, and an
                // unproven local completion may have emptied or replaced this stack.
                if (stack.isEmpty() || possiblyEmpty(stack)) couldNotStart = true;
                if (!stack.isEmpty()) merge(next, new Use(hand, stack.copy(), duration(stack), stack));
            }
        }
        candidates = List.copyOf(next);
        inactive = couldNotStart || candidates.isEmpty();
        openUntilSwing = false;
        // Repeated metadata calls LocalPlayer's callback even when the byte is unchanged,
        // but does not restart an already active local hand or reset its timer.
        SimItemStack held = hand == Hand.MAIN_HAND ? main : off;
        if (obligation == null && !held.isEmpty()) {
            obligation = new Use(hand, held.copy(), duration(held), held);
            stopped = null;
            session++;
        }
    }

    public void release() {
        if (holdsUse() || stopped != null) {
            var held = new ArrayList<SimItemStack>(candidates.size() + 1);
            if (!inactive) for (Use use : candidates) held.add(use.stack());
            if (obligation != null) held.add(obligation.stack());
            if (stopped != null) held.add(stopped.stack());
            ended = List.copyOf(held);
            endedPending = true;
        }
        candidates = List.of();
        inactive = true;
        openUntilSwing = false;
        obligation = null;
        stopped = null;
        emptiedByDrop = false;
        // Do not rewrite prepared: a later release cannot excuse this tick's earlier movement.
    }

    /**
     * ServerboundPlayerAction RELEASE_USE_ITEM: LocalPlayer#releaseUsingItem ends every local use; the engine keeps a
     * restarted consumable open until its use duration caps it.
     */
    public void clientReleased() {
        release();
        if (!restarts.isEmpty()) restarts.removeIf(restart -> !restart.cappedByItsDuration());
    }

    /**
     * The client dropped the last of {@code stack} from its main hand. LivingEntity#updatingUsingItem matches a use
     * stack the drop emptied with the empty hand and keeps that use, and LocalPlayer#modifyInput reads the default
     * {@code UseEffects} from an empty stack.
     */
    public void droppedLast(SimItemStack stack) {
        for (Use use : candidates) emptiedByDrop |= use.hand() == Hand.MAIN_HAND && sameItem(use.stack(), stack);
    }

    /** A set_carried_item with another slot reached the server in client tick {@code tick}. */
    public void claimedSlotChanged(int tick) {
        // ServerGamePacketListenerImpl.handleSetCarriedItem stops MAIN_HAND use only.
        // The local client compares item types at its entity tick, not slot numbers.
        if (obligation == null || obligation.hand() != Hand.MAIN_HAND) return;
        stopped = obligation;
        stoppedFrom = tick;
        obligation = null;
    }

    /**
     * The server's inventory contents changed the item in {@code hand}. If the hand holds another item at the next
     * LivingEntity#updatingUsingItem, the server's use has ended there, with no living flags if it had not set them.
     */
    public void serverReplacedHand(Hand hand) {
        if (hand == Hand.MAIN_HAND) serverReplacedMain = true;
        else serverReplacedOff = true;
    }

    /**
     * ServerboundPlayerCommand START_SPRINTING: LocalPlayer#canStartSprinting requires !isSlowDueToUsingItem, so the
     * client holds no restarted use whose item blocks sprinting.
     */
    public void startedSprinting(ClientVersion version) {
        if (!restarts.isEmpty())
            restarts.removeIf(restart -> !effects(restart.stack(), version).canSprint());
    }

    /** A ClientboundEntityEvent(9) for the local player is sent; Player#handleEntityEvent completes the use on it. */
    public void completionSent() {
        completionsInFlight++;
    }

    public void completionHandled() {
        completionsInFlight = Math.max(0, completionsInFlight - 1);
    }

    /**
     * Whether a ServerboundUseItem received at this point starts a use the client holds before it has handled the completion of
     * the use the model still holds: Minecraft#handleKeybinds starts a use only while the client is not using one.
     */
    public boolean restartsBeforeCompletion() {
        return completionsInFlight > 0 && (!candidates.isEmpty() || obligation != null || stopped != null);
    }

    /**
     * A consumable restarted in client tick {@code tick} may slow the client's travel, whatever the server answers,
     * until its use duration has passed. Any other use may slow it until the client has handled the server's answer to
     * {@code sequence}: the ClientboundBlockChangedAck of that sequence, which shares one client task with any start
     * metadata of its flush bundle (CultPlayer#appendTrailingProofTransaction), so its proof is no earlier than theirs.
     */
    public void restarted(Hand hand, SimItemStack stack, int sequence, int tick) {
        int duration = duration(stack);
        if (stack.isEmpty() || duration == 0) return;
        var consumable = ItemComponents.consumable(stack.components());
        int timer = consumable != null && consumable.ticks() == duration ? duration : 0;
        for (int i = 0; i < restarts.size(); i++) {
            Restart open = restarts.get(i);
            if (open.hand() != hand || !sameItem(open.stack(), stack)) continue;
            if (sequence > open.sequence()) restarts.set(i, new Restart(hand, stack.copy(), sequence, tick, timer));
            return;
        }
        restarts.add(new Restart(hand, stack.copy(), sequence, tick, timer));
    }

    /** The client handled ClientboundBlockChangedAck up to {@code sequence}. */
    public void serverAnswered(int sequence) {
        if (!restarts.isEmpty())
            restarts.removeIf(restart -> !restart.cappedByItsDuration() && restart.sequence() <= sequence);
    }

    int openRestarts() {
        return restarts.size();
    }

    public Snapshot prepare(
            int tick,
            int proof,
            ClientVersion version,
            SimItemStack main,
            SimItemStack off,
            List<SimItemStack> hotbar) {
        if (lastPreparedTick == tick) return prepared;
        lastPreparedTick = tick;
        if (stopped != null && tick - stoppedFrom >= STOPPED_USE_TICKS) {
            ended = List.of(stopped.stack());
            endedPending = true;
            stopped = null;
        }
        if (candidates.isEmpty()) {
            candidates = List.of();
        } else {
            var next = new ArrayList<Use>();
            for (Use use : candidates) {
                // Minecraft.tick syncs the selected slot BEFORE handleKeybinds. Selection
                // during keybinds can therefore be unreported for this tick (and scroll
                // can restore it before the next sync). Only inventory-proven stacks apply.
                for (SimItemStack held : use.hand() == Hand.MAIN_HAND ? hotbar : List.of(off)) {
                    if (!sameItem(use.stack(), held)) {
                        inactive = true;
                        continue;
                    }
                    merge(next, new Use(use.hand(), held.copy(), nextRemaining(use.remaining()), held));
                    // BrushItem.onUseTick directly releases when its pre-travel ray misses.
                    // The movement packet's look is sent AFTER that callback, so it cannot
                    // prove the callback's earlier ray hit a block.
                    if (held.is("minecraft:brush")) inactive = true;
                }
            }
            candidates = List.copyOf(next);
        }
        if (candidates.isEmpty()) inactive = true;
        if (obligation != null) {
            SimItemStack held = obligation.hand() == Hand.MAIN_HAND ? main : off;
            boolean serverReplaced = obligation.hand() == Hand.MAIN_HAND ? serverReplacedMain : serverReplacedOff;
            if (sameItem(obligation.stack(), held))
                obligation = new Use(obligation.hand(), held.copy(), nextRemaining(obligation.remaining()), held);
            else if (serverReplaced) obligation = null;
        }
        serverReplacedMain = false;
        serverReplacedOff = false;
        float legal = inactive ? 1 : 0;
        // LocalPlayer#modifyInput slows by any use the client may hold, including one it may have refused.
        float slowest = 1;
        boolean canSprint = inactive;
        boolean blocksSprint = false;
        var multipliers = new ArrayList<Float>(candidates.size() + 2);
        if (inactive) multipliers.add(1.0F);
        for (int i = 0; i < candidates.size(); i++) {
            var effects = effects(candidates.get(i).stack(), version);
            legal = Math.max(legal, effects.speedMultiplier());
            slowest = Math.min(slowest, effects.speedMultiplier());
            canSprint |= effects.canSprint();
            blocksSprint |= !effects.canSprint();
            if (!multipliers.contains(effects.speedMultiplier())) multipliers.add(effects.speedMultiplier());
        }
        float required =
                obligation == null ? 1 : effects(obligation.stack(), version).speedMultiplier();
        if (!multipliers.contains(required)) multipliers.add(required);
        if (stopped != null) {
            var effects = effects(stopped.stack(), version);
            slowest = Math.min(slowest, effects.speedMultiplier());
            blocksSprint |= !effects.canSprint();
            if (!multipliers.contains(effects.speedMultiplier())) multipliers.add(effects.speedMultiplier());
        }
        float fastest = Collections.max(multipliers);
        if (!restarts.isEmpty()) restarts.removeIf(restart -> restart.ranItsDuration(tick));
        for (Restart restart : restarts) {
            SimItemStack held = restart.hand() == Hand.MAIN_HAND ? main : off;
            // LivingEntity#updatingUsingItem stops a use whose hand holds another item; ItemStack#isSameItem
            // matches a use stack consumed to empty with the empty hand and keeps that use. A restarted
            // consumable stays open to its use duration whatever the hand holds.
            if (!restart.cappedByItsDuration() && !held.isEmpty() && !sameItem(restart.stack(), held)) continue;
            float multiplier = effects(restart.stack(), version).speedMultiplier();
            if (multiplier < fastest && !multipliers.contains(multiplier)) multipliers.add(multiplier);
        }
        emptiedByDrop &= main.isEmpty();
        if (emptiedByDrop) {
            // ItemStack#isSameItem matches a use stack dropped to empty with the empty hand, whose UseEffects are
            // the default ones.
            float multiplier = ItemComponents.UseEffects.DEFAULT.speedMultiplier();
            slowest = Math.min(slowest, multiplier);
            if (!multipliers.contains(multiplier)) multipliers.add(multiplier);
        }
        prepared = new Snapshot(
                session,
                tick,
                proof,
                legal,
                required,
                Math.min(slowest, required),
                canSprint,
                obligation != null && required < 1,
                !inactive && !candidates.isEmpty(),
                !candidates.isEmpty() || stopped != null,
                blocksSprint,
                multipliers,
                endedMultiplier(tick, version));
        return prepared;
    }

    /**
     * The slowest LocalPlayer#modifyInput multiplier of the use this state held before its last end, while the client
     * ticks after that end still number fewer than {@link #ENDED_USE_TICKS}; 1 otherwise. Some 1.21.11 and later
     * clients keep applying it after LocalPlayer#stopUsingItem. A use held again replaces it.
     */
    private float endedMultiplier(int tick, ClientVersion version) {
        if (ended.isEmpty()) return 1;
        if (holdsUse() || stopped != null) {
            ended = List.of();
            return 1;
        }
        if (endedPending) {
            endedFrom = tick;
            endedPending = false;
        }
        if (tick - endedFrom >= ENDED_USE_TICKS) {
            ended = List.of();
            return 1;
        }
        if (version.isOlderThan(ClientVersion.V_1_21_11)) return 1;
        float slowest = 1;
        for (SimItemStack stack : ended) slowest = Math.min(slowest, effects(stack, version).speedMultiplier());
        return slowest;
    }

    private boolean holdsUse() {
        return definitelyUsing() || obligation != null;
    }

    /** Whether {@link #prepare} reads its {@code hotbar} for the next tick: only a use candidate's hand reads it. */
    public boolean preparesFromHotbar() {
        for (int i = 0; i < candidates.size(); i++) if (candidates.get(i).hand() == Hand.MAIN_HAND) return true;
        return false;
    }

    /** Whether the client may hold a local use: LocalPlayer#startedUsingItem may be set. */
    public boolean holdsCandidate() {
        return !candidates.isEmpty();
    }

    public boolean definitelyUsing() {
        return !inactive && !candidates.isEmpty();
    }

    /**
     * LivingEntity.completeUsingItem runs only while the client is locally using, and only
     * for the same stack object bound at its last entity tick; otherwise it releases. Every bound
     * hotbar slot is a reality: a number key can rebind the use without a carried-item packet before it.
     */
    public Completions completions(List<SimItemStack> hotbar, SimItemStack off) {
        var completions = new LinkedHashSet<Completion>();
        boolean skipped = inactive || candidates.isEmpty();
        for (Use use : candidates) {
            if (use.hand() == Hand.OFF_HAND) {
                if (use.boundStack() == off) completions.add(new Completion(Hand.OFF_HAND, 40));
                else skipped = true;
            }
        }
        if (candidates.stream().anyMatch(use -> use.hand() == Hand.MAIN_HAND)) {
            for (int slot = 0; slot < hotbar.size(); slot++) {
                SimItemStack held = hotbar.get(slot);
                if (candidates.stream().anyMatch(use -> use.hand() == Hand.MAIN_HAND && use.boundStack() == held))
                    completions.add(new Completion(Hand.MAIN_HAND, slot));
                else skipped = true;
            }
        }
        return new Completions(List.copyOf(completions), skipped);
    }

    /**
     * The stacks LivingEntity#releaseUsingItem may hand to Item#releaseUsing. Through 1.21.4 it releases useItem, the
     * stack the last LivingEntity#updatingUsingItem bound, even when the hand holds another item since. From 1.21.5 it
     * reads the used hand again and releases that stack only while ItemStack#isSameItem holds. Neither resets
     * useItemRemaining, so a switch to another stack of the same item keeps the charge.
     */
    public List<Release> releases(ClientVersion version, SimItemStack main, SimItemStack off) {
        boolean rereadsHand = version.isNewerThanOrEquals(ClientVersion.V_1_21_5);
        var releases = new ArrayList<Release>(candidates.size());
        for (Use use : candidates) {
            SimItemStack held = use.hand() == Hand.MAIN_HAND ? main : off;
            if (rereadsHand && !sameItem(use.stack(), held)) continue;
            var release = new Release(use.hand(), rereadsHand ? held : use.stack());
            if (releases.stream()
                    .noneMatch(other -> other.hand() == release.hand() && other.stack() == release.stack()))
                releases.add(release);
        }
        return List.copyOf(releases);
    }

    /**
     * After an unproven completion the client may hold as few as {@code lowest} of this stack in
     * its slot; 0 also covers a converted or replaced stack.
     */
    public void markPossiblyChanged(SimItemStack stack, int lowest) {
        possiblyChanged.merge(stack, Math.max(0, lowest), Math::min);
    }

    /** The fewest of this stack the client may hold in its slot. */
    public int lowestCount(SimItemStack stack) {
        return possiblyChanged.getOrDefault(stack, stack.count());
    }

    /** The fewest the client may hold in place of {@code result}, which the model derived from {@code from}. */
    public int lowestCountAfter(SimItemStack from, SimItemStack result) {
        if (!result.sameItemSameComponents(from)) return 0;
        return Math.max(0, result.count() - from.count() + lowestCount(from));
    }

    /** A modelled copy of a possibly changed stack is still unproven against the client's contents. */
    public void carryPossibleChange(SimItemStack from, SimItemStack result) {
        if (!result.isEmpty() && possiblyChanged.containsKey(from))
            markPossiblyChanged(result, lowestCountAfter(from, result));
    }

    /** Only an empty slot refuses LivingEntity.startUsingItem or Player.getProjectile; count otherwise does not. */
    public boolean possiblyEmpty(SimItemStack stack) {
        return lowestCount(stack) == 0;
    }

    /** Received slot contents replace the stack object, which ends its stamp. */
    public void retainPossiblyChanged(List<SimItemStack> hotbar, SimItemStack off) {
        if (possiblyChanged.isEmpty()) return;
        Set<SimItemStack> held = Collections.newSetFromMap(new IdentityHashMap<>());
        held.addAll(hotbar);
        held.add(off);
        possiblyChanged.keySet().retainAll(held);
    }

    public void markPossiblyFull() {
        possiblyFull = true;
    }

    public boolean possiblyFull() {
        return possiblyFull;
    }

    /** ClientboundSetHealth sets FoodData's level, ending every local completion alternative. */
    public void foodReceived() {
        possiblyFull = false;
    }

    public Snapshot preparedAt(int tick) {
        return lastPreparedTick == tick ? prepared : null;
    }

    public boolean handKnown() {
        if (candidates.isEmpty()) return false;
        Hand hand = candidates.getFirst().hand();
        return candidates.stream().allMatch(use -> use.hand() == hand);
    }

    public Hand hand() {
        return candidates.isEmpty() ? Hand.MAIN_HAND : candidates.getFirst().hand();
    }

    /** The hand and item type every use candidate agrees on; null when there is no candidate or they differ. */
    public @Nullable ActiveUse activeUse() {
        if (candidates.isEmpty()) return null;
        Use first = candidates.getFirst();
        String itemKey = first.stack().itemKey();
        for (Use use : candidates) {
            if (use.hand() != first.hand() || !use.stack().itemKey().equals(itemKey)) return null;
        }
        return new ActiveUse(first.hand(), itemKey);
    }

    /** Whether every use candidate is a use of {@code itemKey} in {@code hand}; false without a candidate. */
    public boolean everyCandidateUses(Hand hand, String itemKey) {
        if (candidates.isEmpty()) return false;
        for (int i = 0; i < candidates.size(); i++) {
            Use use = candidates.get(i);
            if (use.hand() != hand || !use.stack().itemKey().equals(itemKey)) return false;
        }
        return true;
    }

    public boolean hasObligation() {
        return obligation != null;
    }

    public void reset() {
        release();
        restarts.clear();
        ended = List.of();
        endedPending = false;
        serverReplacedMain = false;
        serverReplacedOff = false;
        lastPreparedTick = Integer.MIN_VALUE;
        prepared = Snapshot.NONE;
    }

    /** A LocalPlayer starts with fresh FoodData; no completion alternative carries over. */
    public void onNewLocalPlayer() {
        possiblyFull = false;
    }

    private static boolean sameItem(SimItemStack first, SimItemStack second) {
        return first.itemKey().equals(second.itemKey());
    }

    private static int nextRemaining(int remaining) {
        return remaining == Integer.MIN_VALUE ? remaining : remaining - 1;
    }

    public static int duration(SimItemStack stack) {
        // Item overrides precede generic components, including a consumable
        // component attached to a trident. Unknown instrument holders are not
        // assigned a guessed duration; action prediction supplies their timer.
        if (stack.is("minecraft:trident")
                || stack.is("minecraft:bow")
                || stack.is("minecraft:crossbow")
                || stack.is("minecraft:shield")) return 72000;
        if (stack.is("minecraft:spyglass")) return 1200;
        if (stack.is("minecraft:brush") || stack.is("minecraft:bundle")) return 200;
        if (stack.is("minecraft:goat_horn")) return Integer.MIN_VALUE;
        var consumable = ItemComponents.consumable(stack.components());
        if (consumable != null) return consumable.ticks();
        return stack.components().has("minecraft:blocks_attacks")
                        || stack.components().has("minecraft:kinetic_weapon")
                ? 72000
                : 0;
    }

    static ItemComponents.UseEffects effects(SimItemStack stack, ClientVersion version) {
        return version.isNewerThanOrEquals(ClientVersion.V_1_21_11)
                ? ItemComponents.useEffects(stack.components())
                : ItemComponents.UseEffects.DEFAULT;
    }

    private static void merge(List<Use> into, Use candidate) {
        // Remaining ticks never complete consumption client-side. Each hand and bound stack
        // object holds one Use with the longest timer; completion compares that object,
        // which keeps equal stacks in two slots separate.
        for (int i = 0; i < into.size(); i++) {
            Use old = into.get(i);
            if (old.hand() == candidate.hand() && old.boundStack() == candidate.boundStack()) {
                if (candidate.remaining() > old.remaining()) into.set(i, candidate);
                return;
            }
        }
        into.add(candidate);
    }
}
