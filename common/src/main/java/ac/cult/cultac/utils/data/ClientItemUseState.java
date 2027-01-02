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
import java.util.function.BooleanSupplier;
import org.jetbrains.annotations.Nullable;

/**
 * LocalPlayer.startedUsingItem and the outstanding use obligation are different state.
 * LivingEntity.updatingUsingItem can silently clear the former without clearing the latter.
 * All transitions run on the ordered player packet stream, never the Bukkit tick thread.
 */
public final class ClientItemUseState {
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
            float endedMultiplier) {
        public static final Snapshot NONE = new Snapshot(0, -1, -1, 1, 1, 1, true, false, false);

        /** A snapshot with no ended use. */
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
                    1);
        }
    }

    public record ActiveUse(Hand hand, String itemKey) {}

    /** Whether LocalPlayer#isUsingItem may be set: a use the client may hold, or one the server still requires. */
    public boolean possiblyUsing() {
        return !candidates.isEmpty() || obligation != null || stopped != null;
    }

    private record Use(Hand hand, SimItemStack stack, int remaining, SimItemStack boundStack) {}

    private record LastCrop(Hand hand, SimItemStack stack, int tick, BooleanSupplier stillHeld) {
        boolean matches(Use use) {
            return hand == use.hand() && sameItem(stack, use.stack());
        }
    }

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

    /** Least client ticks, from the first one after the end, that an ended use's multiplier stays a reality. */
    private static final int ENDED_USE_TICKS = 11;

    /** Client ticks a use stopped at a slot change waits for the server's clear. */
    private static final int STOPPED_USE_TICKS = 100;

    /** One LivingEntity.completeUsingItem outcome: the used hand and its native inventory slot. */
    public record Completion(Hand hand, int slot) {}

    /** Client outcomes of a completion event; {@code skipped} is a client that completes nothing. */
    public record Completions(List<Completion> completions, boolean skipped) {}

    private List<Use> candidates = List.of();
    private boolean inactive = true;
    private Use obligation;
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
    private int stopsReachable;
    private List<SimItemStack> ended = List.of();
    private int endedFrom;
    private int endedTicks;
    // The tick the uses ended before the pending ones stay a reality until.
    private int earlierEndedUntil = Integer.MIN_VALUE;
    private boolean endedPending;
    private boolean openUntilSwing;
    private @Nullable LastCrop lastCrop;
    private boolean mealFromUncertainFood;
    // The crossbow the client shot since its last proven use, as the inventory held it.
    private @Nullable SimItemStack shotCrossbow;

    /**
     * An uncertain start keeps the candidate while the client may equally not be using; the
     * server may equally have refused it, so it opens no use obligation.
     */
    public void start(Hand hand, SimItemStack stack, int remainingTicks, boolean certain) {
        start(hand, stack, remainingTicks, certain, false);
    }

    public void startPossibleMeal(Hand hand, SimItemStack stack, int remainingTicks) {
        start(hand, stack, remainingTicks, false, true);
    }

    private void start(Hand hand, SimItemStack stack, int remainingTicks, boolean certain, boolean possibleMeal) {
        if (stack.isEmpty()) return;
        // A predicted successful use is LocalPlayer.startUsingItem, not a server flag assignment.
        // After a slot change the server uses nothing, so it starts a use the client sends then.
        if (!inactive && obligation != null) return;
        Use use = new Use(hand, stack.copy(), remainingTicks, stack);
        candidates = List.of(use);
        inactive = !certain;
        openUntilSwing = false;
        lastCrop = null;
        mealFromUncertainFood = possibleMeal;
        if (!certain) return;
        obligation = use;
        stopped = null;
        shotCrossbow = null;
        session++;
    }

    /**
     * A click that shoots a charged crossbow. The server may load it again with no charge of the client's, and some
     * clients keep the crossbow they shot empty and charge it at the next click. That moves slower than vanilla.
     */
    public void shotCrossbow(Hand hand, SimItemStack crossbow) {
        // Clicks before the server answers the shot hold the same stack.
        if (shotCrossbow != null && shotCrossbow != crossbow) startUnlessSwung(hand, crossbow, duration(crossbow));
        shotCrossbow = crossbow;
    }

    /**
     * An uncertain start by a click that may have done something else: Minecraft#startUseItem swings for a placement
     * alone, and while the client uses an item its attack key swings for nothing.
     */
    public void startUnlessSwung(Hand hand, SimItemStack stack, int remainingTicks) {
        if (stack.isEmpty() || !inactive) return;
        start(hand, stack, remainingTicks, false);
        openUntilSwing = true;
    }

    /** Only the planting prediction consumed this stack. The meal can still bind to it in the same slot. */
    public void startLastCrop(Hand hand, SimItemStack crop, int remainingTicks, int tick, BooleanSupplier stillHeld) {
        if (crop.isEmpty() || !inactive) return;
        startUnlessSwung(hand, crop, remainingTicks);
        lastCrop = new LastCrop(hand, crop, tick, stillHeld);
    }

    /** A later handleKeybinds pass can send another use only after the earlier meal ended. */
    public void endLastCropBeforeUse(int tick) {
        if (lastCrop == null || tick == lastCrop.tick()) return;
        lastCrop = null;
        discardUnconfirmedCrop();
    }

    /** The client swung a hand on its own. */
    public void swung() {
        discardUnconfirmedCrop();
    }

    private void discardUnconfirmedCrop() {
        if (!openUntilSwing) return;
        openUntilSwing = false;
        lastCrop = null;
        candidates = List.of();
    }

    /**
     * SetHealth changes FoodData without stopping an existing meal. A use_item after its proof is a new
     * Minecraft#handleKeybinds pass, which can call startUseItem only if the earlier meal is no longer held.
     * Without that boundary several queued clicks can belong to the same pass.
     */
    public void beforeUseItem() {
        if (!mealFromUncertainFood || possiblyFull) return;
        mealFromUncertainFood = false;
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
        mealFromUncertainFood = false;
        // Repeated metadata calls LocalPlayer's callback even when the byte is unchanged,
        // but does not restart an already active local hand or reset its timer.
        SimItemStack held = hand == Hand.MAIN_HAND ? main : off;
        if (obligation == null && !held.isEmpty()) {
            obligation = new Use(hand, held.copy(), duration(held), held);
            stopped = null;
            session++;
        }
    }

    /** The client handled a completion: the use's own timer has run out. */
    public void completed() {
        this.end(true);
    }

    public void release() {
        this.end(false);
    }

    private void end(boolean timerRan) {
        if (!candidates.isEmpty() || obligation != null || stopped != null) {
            var held = new ArrayList<>(candidates);
            if (obligation != null) held.add(obligation);
            if (stopped != null) held.add(stopped);
            var stacks = new ArrayList<SimItemStack>(held.size() + ended.size());
            int ticks = ENDED_USE_TICKS;
            // A client that never held these uses still applies the one that ended before them.
            if (!ended.isEmpty() && !holdsUse() && stopped == null) {
                stacks.addAll(ended);
                if (endedPending) ticks = Math.max(ticks, endedTicks);
                else earlierEndedUntil = endedFrom + endedTicks;
            } else {
                earlierEndedUntil = Integer.MIN_VALUE;
            }
            for (Use use : held) {
                addEnded(stacks, use.stack());
                if (!timerRan) ticks = Math.max(ticks, mealTicksLeft(use));
            }
            endedTicks = ticks;
            ended = List.copyOf(stacks);
            endedPending = true;
        } else if (timerRan) {
            endedTicks = ENDED_USE_TICKS;
        }
        candidates = List.of();
        inactive = true;
        openUntilSwing = false;
        lastCrop = null;
        mealFromUncertainFood = false;
        obligation = null;
        stopped = null;
        emptiedByDrop = false;
        // Do not rewrite prepared: a later release cannot excuse this tick's earlier movement.
    }

    /** Adds {@code stack} unless one with its multiplier is in: only {@link #endedMultiplier} reads the ended stacks. */
    private static void addEnded(List<SimItemStack> stacks, SimItemStack stack) {
        float multiplier = ItemComponents.useEffects(stack.components()).speedMultiplier();
        for (SimItemStack other : stacks) {
            if (ItemComponents.useEffects(other.components()).speedMultiplier() == multiplier) return;
        }
        stacks.add(stack);
    }

    /**
     * ServerboundPlayerAction RELEASE_USE_ITEM: LocalPlayer#releaseUsingItem ends every local use; the model keeps a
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
     * ServerboundPlayerCommand START_SPRINTING: LocalPlayer#canStartSprinting requires !isSlowDueToUsingItem, so the
     * client holds no restarted use whose item blocks sprinting.
     */
    public void startedSprinting(ClientVersion version) {
        if (!restarts.isEmpty())
            restarts.removeIf(restart -> !effects(restart.stack(), version).canSprint());
        if (openUntilSwing && candidates.stream().allMatch(use ->
                use.stack().is("minecraft:crossbow") && !effects(use.stack(), version).canSprint()))
            discardUnconfirmedCrop();
    }

    /** A ClientboundEntityEvent(9) for the local player is sent; Player#handleEntityEvent completes the use on it. */
    public void completionSent() {
        completionsInFlight++;
    }

    /**
     * The client has answered the ping ahead of a packet that ends its use, so it may have handled that packet too;
     * {@link #stopHandled} follows once the ping behind it proves so.
     */
    public void stopReachable() {
        stopsReachable++;
    }

    public void stopHandled() {
        stopsReachable = Math.max(0, stopsReachable - 1);
    }

    /** Whether a packet that ends the client's use may be handled while the model still holds the use. */
    public boolean mayHaveStopped() {
        return stopsReachable > 0;
    }

    public void completionHandled() {
        completionsInFlight = Math.max(0, completionsInFlight - 1);
    }

    /**
     * Whether a ServerboundUseItem received at this point starts a use the client holds before it has handled the
     * completion of the use the model still holds: Minecraft#handleKeybinds starts a use only while the client is not
     * using one.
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
            endedTicks = ENDED_USE_TICKS;
            earlierEndedUntil = Integer.MIN_VALUE;
            stopped = null;
        }
        if (candidates.isEmpty()) {
            candidates = List.of();
        } else {
            var next = new ArrayList<Use>();
            for (Use use : candidates) {
                // LivingEntity.updatingUsingItem can rebind from another stack of this type back to
                // the unanswered crop. Only completion requires the previous stack object's identity.
                if (lastCrop != null && lastCrop.matches(use) && lastCrop.stillHeld().getAsBoolean()) {
                    SimItemStack held = lastCrop.stack();
                    merge(next, new Use(use.hand(), held.copy(), nextRemaining(use.remaining()), held));
                }
                // BrushItem#onUseTick releases once no ticks remain, so a possible brush use ends without a packet.
                if (openUntilSwing && use.remaining() < 0 && use.stack().is("minecraft:brush")) continue;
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
        // An unrelated use from metadata cannot keep the refused meal alive for a later start.
        if (lastCrop != null && candidates.stream().noneMatch(lastCrop::matches)) lastCrop = null;
        if (obligation != null) {
            SimItemStack held = obligation.hand() == Hand.MAIN_HAND ? main : off;
            if (sameItem(obligation.stack(), held))
                obligation = new Use(obligation.hand(), held.copy(), nextRemaining(obligation.remaining()), held);
        }
        float legal = inactive ? 1 : 0;
        // LocalPlayer#modifyInput slows by any use the client may hold, including one it may have refused.
        float slowest = 1;
        boolean canSprint = inactive;
        for (int i = 0; i < candidates.size(); i++) {
            var effects = effects(candidates.get(i).stack(), version);
            legal = Math.max(legal, effects.speedMultiplier());
            slowest = Math.min(slowest, effects.speedMultiplier());
            canSprint |= effects.canSprint();
        }
        float required =
                obligation == null ? 1 : effects(obligation.stack(), version).speedMultiplier();
        slowest = Math.min(slowest, required);
        if (stopped != null) slowest = Math.min(slowest, effects(stopped.stack(), version).speedMultiplier());
        if (!restarts.isEmpty()) restarts.removeIf(restart -> restart.ranItsDuration(tick));
        for (Restart restart : restarts) {
            SimItemStack held = restart.hand() == Hand.MAIN_HAND ? main : off;
            // LivingEntity#updatingUsingItem stops a use whose hand holds another item; ItemStack#isSameItem
            // matches a use stack consumed to empty with the empty hand and keeps that use. A restarted
            // consumable stays open to its use duration whatever the hand holds.
            if (!restart.cappedByItsDuration() && !held.isEmpty() && !sameItem(restart.stack(), held)) continue;
            slowest = Math.min(slowest, effects(restart.stack(), version).speedMultiplier());
        }
        emptiedByDrop &= main.isEmpty();
        if (emptiedByDrop) slowest = Math.min(slowest, ItemComponents.UseEffects.DEFAULT.speedMultiplier());
        float endedMultiplier = endedMultiplier(tick, version);
        prepared = new Snapshot(
                session,
                tick,
                proof,
                legal,
                required,
                slowest,
                canSprint,
                obligation != null && required < 1,
                !inactive && !candidates.isEmpty(),
                endedMultiplier);
        return prepared;
    }

    /** Whether {@link #prepare} reads its {@code hotbar} for the next tick: only a use candidate's hand reads it. */
    public boolean preparesFromHotbar() {
        for (int i = 0; i < candidates.size(); i++) if (candidates.get(i).hand() == Hand.MAIN_HAND) return true;
        return false;
    }

    /** The client ticks a consumable's own timer still runs, 0 for a use held until its release. */
    private static int mealTicksLeft(Use use) {
        var consumable = ItemComponents.consumable(use.stack().components());
        return consumable != null && consumable.ticks() == duration(use.stack())
                ? Math.min(Math.max(use.remaining(), 0), consumable.ticks()) + 1
                : 0;
    }

    /**
     * The slowest LocalPlayer#modifyInput multiplier of the uses this state may have held before its last end, while the client
     * ticks after that end still number fewer than {@link #ENDED_USE_TICKS}, or than a consumable's own timer still
     * had to run; 1 otherwise. Some 1.21.11 and later clients keep applying it after LocalPlayer#stopUsingItem. A
     * use held again replaces it.
     */
    private float endedMultiplier(int tick, ClientVersion version) {
        if (ended.isEmpty()) return 1;
        if (holdsUse() || stopped != null) {
            ended = List.of();
            return 1;
        }
        if (endedPending) {
            endedFrom = tick;
            endedTicks = Math.max(tick + endedTicks, earlierEndedUntil) - tick;
            endedPending = false;
        }
        if (tick - endedFrom >= endedTicks) {
            ended = List.of();
            return 1;
        }
        if (!version.isNewerThanOrEquals(ClientVersion.V_1_21_11)) return 1;
        float slowest = 1;
        for (SimItemStack stack : ended) slowest = Math.min(slowest, effects(stack, version).speedMultiplier());
        return slowest;
    }

    private boolean holdsUse() {
        return !inactive && !candidates.isEmpty() || obligation != null;
    }

    /** Whether the client may hold a local use: LocalPlayer.startedUsingItem may be set. */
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
        shotCrossbow = null;
        ended = List.of();
        endedPending = false;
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
