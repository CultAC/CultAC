package ac.cult.cultac.utils.data;

import ac.cult.blocksim.data.ItemComponents;
import ac.cult.blocksim.engine.SimItemStack;
import java.util.function.IntFunction;

/**
 * Bounds on the Java client's Player#attackStrengthTicker. Player#tick increments it once per client tick and resets
 * it when the main-hand item changes to a different item; MultiPlayerGameMode#attack and Player#onAttack reset it.
 * A main-hand swing may be a Minecraft#startAttack miss, which resets it, and the claimed held item can trail the
 * client's selected slot by a tick, so those only lower the minimum. Ticks are counted at ServerboundClientTickEnd.
 */
public final class ClientAttackStrength {
    private static final int SATURATED = 1 << 20;
    private static final int NONE = -1;

    private int minTicker;
    private int maxTicker;
    // Minecraft#pick sets one hit result per tick, so a tick that attacks an entity has no startAttack miss.
    private boolean possibleMiss;
    private boolean possibleMainHandChange;
    private int unconfirmedHotbarSlots;
    // A possible LivingEntity#checkAutoSpinAttack touch the next committed movement settles, and the client ticks
    // counted since it.
    private boolean touchUnsettled;
    private int ticksSinceTouch;
    // Player#lastItemInMainHand
    private SimItemStack lastMainHand = SimItemStack.EMPTY;
    // Player#lastItemInMainHand before the previous tick's Player#tick
    private SimItemStack previousLastMainHand = SimItemStack.EMPTY;
    // This tick held an action that sends the selected slot first, or that resets the ticker.
    private boolean selectedSlotSent;
    private boolean dropped;
    // The maximum without the reset of the slot claimed in the previous tick, or NONE.
    private int maxTickerWithoutSwap = NONE;

    /**
     * Player#tick: the ticker increments, then a different main-hand item resets it. A slot the client claimed this
     * tick may have been selected by a hotbar key in the previous tick, so the maximum is bounded only when the claimed
     * item differs from the item both before this tick and before the previous tick. Any other change may be the
     * server confirming a client-side change from an earlier tick, so it only lowers the minimum.
     */
    public void onClientTick(SimItemStack mainHand, boolean claimedSlotChanged) {
        SimItemStack beforePreviousTick = previousLastMainHand;
        previousLastMainHand = lastMainHand;
        maxTickerWithoutSwap = NONE;
        onClientTickEnd();
        boolean swapSeen = selectedSlotSent;
        selectedSlotSent = false;
        minTicker = Math.min(minTicker + 1, SATURATED);
        maxTicker = Math.min(maxTicker + 1, SATURATED);
        ticksSinceTouch = Math.min(ticksSinceTouch + 1, SATURATED);
        // A proven use-completion packet can replace the last item. Player#tick, not the packet handler,
        // resets the counter. An attack before that tick still samples the previous counter.
        if (possibleMainHandChange) minTicker = 0;
        possibleMainHandChange = false;
        if (!lastMainHand.matches(mainHand)) {
            if (!isSameItem(lastMainHand, mainHand)) {
                minTicker = 0;
                if (claimedSlotChanged && !isSameItem(beforePreviousTick, mainHand)) {
                    if (!swapSeen) maxTickerWithoutSwap = maxTicker;
                    maxTicker = Math.min(maxTicker, 1);
                }
            }
            lastMainHand = mainHand.copy();
        } else if (lastMainHand.patch() != mainHand.patch()
                || lastMainHand.capturedPrototype() != mainHand.capturedPrototype()) {
            // An equal stack: its copy shares the held stack's components, so later ticks compare them by reference.
            lastMainHand = mainHand.copy();
        }
    }

    /**
     * MultiPlayerGameMode#tick sends a slot the wheel selected between two ticks. A hotbar key of that tick's
     * Minecraft#handleKeybinds can select the earlier item again before Player#tick, which then sees no change, and
     * that slot opens the next tick. An action of the same handleKeybinds would have sent it at once
     * (MultiPlayerGameMode#ensureHasSentCarriedItem).
     */
    public void onOpeningSlot(SimItemStack mainHand) {
        if (maxTickerWithoutSwap != NONE && !selectedSlotSent && isSameItem(previousLastMainHand, mainHand)) {
            maxTicker = maxTickerWithoutSwap;
        }
        onClaimedMainHand(mainHand);
    }

    /**
     * An action that calls MultiPlayerGameMode#ensureHasSentCarriedItem first, or that resets the ticker: the slot last
     * claimed is the one this tick's Player#tick sees, or the ticker restarts here.
     */
    public void onSelectedSlotSent() {
        selectedSlotSent = true;
    }

    /** Minecraft#handleKeybinds drops and swings with the slot of a hotbar key still unsent. */
    public void onDrop() {
        dropped = true;
    }

    /** A different claimed main-hand item before this tick's Player#tick may have reset in the previous tick. */
    public void onClaimedMainHand(SimItemStack mainHand) {
        if (!isSameItem(lastMainHand, mainHand)) {
            minTicker = 0;
            possibleMainHandChange = true;
        }
    }

    /** MultiPlayerGameMode#attack after Player#attack, or Player#onAttack for a STAB. */
    public void onReset() {
        minTicker = 0;
        maxTicker = 0;
    }

    /**
     * A reset this model cannot prove: a main-hand swing (Minecraft#startAttack miss), ABORT_DESTROY_BLOCK (only
     * MultiPlayerGameMode#stopDestroyBlock resets), or a main-hand change the client makes before the server confirms
     * it (instant item use or inventory clicks).
     */
    public void onPossibleReset() {
        minTicker = 0;
    }

    /**
     * LivingEntity#checkAutoSpinAttack may have touched a LivingEntity in this tick's aiStep, where Player#attack's
     * onAttack resets the ticker before Player#tick increments it.
     */
    public void onPossibleTouchAttack() {
        touchUnsettled = true;
        ticksSinceTouch = 0;
    }

    /** The next movement after {@link #onPossibleTouchAttack}: only a touch it proves resets the ticker. */
    public void settleTouchAttack(boolean touched) {
        if (!touchUnsettled) return;
        touchUnsettled = false;
        if (!touched) return;
        minTicker = Math.min(minTicker, ticksSinceTouch);
        maxTicker = Math.min(maxTicker, ticksSinceTouch);
    }

    /** A main-hand swing: Minecraft#startAttack's miss resets before it, unless this tick attacks an entity. */
    public void onPossibleMiss() {
        possibleMiss = true;
    }

    /** MultiPlayerGameMode#attack: this tick's hit result is an entity, so none of its swings was a miss. */
    public void onEntityAttack() {
        possibleMiss = false;
    }

    /** ServerboundClientTickEnd: a swing of the ended tick that no attack ruled out may have been a miss. */
    public void onClientTickEnd() {
        if (possibleMiss) {
            minTicker = 0;
            // With neither an action nor a drop it is a miss, which resets, or a held dig, which sends the slot.
            if (!dropped) selectedSlotSent = true;
        }
        possibleMiss = false;
        dropped = false;
    }

    /** A client-visible item replacement whose effect on the selected hand is not yet provable. */
    public void onPossibleMainHandChange() {
        possibleMainHandChange = true;
    }

    /** A local replacement not yet reconstructed by compensated inventory. */
    public void onUnconfirmedMainHandChange(int slot) {
        onPossibleReset();
        onPossibleMainHandChange();
        markUnconfirmedHotbarSlot(slot);
    }

    public void markUnconfirmedHotbarSlot(int slot) {
        if (slot >= 0 && slot < 9) unconfirmedHotbarSlots |= 1 << slot;
    }

    public void confirmHotbarSlot(int slot) {
        if (slot >= 0 && slot < 9) unconfirmedHotbarSlots &= ~(1 << slot);
    }

    public boolean hasUnconfirmedHotbarChange() {
        return unconfirmedHotbarSlots != 0;
    }

    /**
     * Player#handleEntityEvent(9): the server completed the local player's item use. A hotbar selection can precede its
     * claim by one tick, so neither the server's selected slot nor its item-use state identifies the client's hand:
     * every hotbar stack the completion changes may have been the main hand. A failed inventory prediction or an
     * unconfirmed instant use leaves the actual stack unknown, so an earlier unconfirmed slot may have changed too.
     */
    public void onServerUseCompletion(IntFunction<SimItemStack> hotbarSlot, boolean infiniteMaterials) {
        if (infiniteMaterials) return;
        if (hasUnconfirmedHotbarChange()) onPossibleMainHandChange();
        for (int slot = 0; slot < 9; slot++) {
            if (changesItemOnUseCompletion(hotbarSlot.apply(slot), false)) {
                onPossibleMainHandChange();
                markUnconfirmedHotbarSlot(slot);
            }
        }
    }

    /** Item#finishUsingItem -> Consumable#onConsume -> ItemStack's UseRemainder, on modern Java clients. */
    public static boolean changesItemOnUseCompletion(SimItemStack stack, boolean infiniteMaterials) {
        if (infiniteMaterials
                || stack.isEmpty()
                || stack.getCount() != 1
                || !stack.components().has("minecraft:consumable")) return false;
        var remainder = ItemComponents.useRemainder(stack.components());
        return remainder == null || !remainder.itemKey().equals(stack.itemKey());
    }

    /** A new LocalPlayer starts with a zero ticker and an empty lastItemInMainHand. */
    public void reset() {
        onReset();
        touchUnsettled = false;
        possibleMiss = false;
        possibleMainHandChange = false;
        selectedSlotSent = false;
        dropped = false;
        maxTickerWithoutSwap = NONE;
        unconfirmedHotbarSlots = 0;
        lastMainHand = SimItemStack.EMPTY;
        previousLastMainHand = SimItemStack.EMPTY;
    }

    /**
     * Whether Player#getAttackStrengthScale(0.5F) > 0.9F is possible with the shortest delay. The maximum only holds
     * when every client tick is counted, which requires ServerboundClientTickEnd.
     */
    public boolean canBeFullStrength(float minDelay) {
        return scale(maxTicker, minDelay) > 0.9F;
    }

    /** Whether Player#getAttackStrengthScale(0.5F) > 0.9F holds even with the longest delay. */
    public boolean isFullStrength(float maxDelay) {
        return scale(minTicker, maxDelay) > 0.9F;
    }

    // Player#getCurrentItemAttackStrengthDelay
    public static float delay(double attackSpeed) {
        return (float) (1.0 / attackSpeed * 20.0);
    }

    // Player#getAttackStrengthScale
    private static float scale(int ticker, float delay) {
        return Math.min(Math.max((ticker + 0.5F) / delay, 0.0F), 1.0F);
    }

    // ItemStack#isSameItem
    private static boolean isSameItem(SimItemStack first, SimItemStack second) {
        return first.itemKey().equals(second.itemKey());
    }
}
