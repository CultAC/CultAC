package ac.cult.cultac.checks.impl.movement.timer;

import ac.cult.blocksim.data.ItemComponents;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.RunsUnheld;
import ac.cult.cultac.checks.impl.prediction.ItemUseBurstResult;
import ac.cult.cultac.checks.impl.prediction.checks.ItemUseInput;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.data.ItemUseBurstBalance;
import ac.cult.cultac.utils.data.ItemUseInventory;
import ac.cult.cultac.utils.data.ServerItemUseView;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.grim.grimac.api.config.ConfigManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

/**
 * Balances the real time the server spent using an item against the slowed client ticks claimed
 * meanwhile. Stalling, slowing the tick rate, or desynchronizing the client's item so that the
 * server uses it while the client moves unslowed all leave the server's use unpaid.
 *
 * <p>The client's real-time span of a use contains the span observed here: it sent the use
 * before it arrived, and processes the server's stop after it was sent. Minecraft#runTick runs at
 * most 10 due ticks per frame and drops the rest.
 */
@RunsUnheld
public final class ItemUseBurst extends Check implements PostPredictionListener, ClientTickEndListener {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("ItemUseBurst")
            .stableKey("cult.movement.item_use_burst")
            .description("Claimed fewer slowed ticks than the server spent using an item")
            .setback(0)
            .build();

    private static final Hand[] HANDS = Hand.values();

    private final ItemUseBurstBalance balance = new ItemUseBurstBalance();
    private final ServerItemUseView view;
    private final LongSupplier now;
    private float sentTickRate = 20;
    private int evidenceTick = Integer.MIN_VALUE;
    private ServerItemUseView.Evidence evidence;
    // By Hand#ordinal, the stack a hand swap the server received brought into the hand, until the server sends that
    // hand's slot. A plugin can cancel the swap, and the hand then keeps its own.
    private final SimItemStack[] swappedIn = new SimItemStack[HANDS.length];

    public ItemUseBurst(CultPlayer player) {
        this(player, System::nanoTime);
    }

    ItemUseBurst(CultPlayer player, LongSupplier now) {
        super(player, INFO);
        this.now = now;
        this.view = new ServerItemUseView(
                this::resolve,
                this::onFinished,
                this::onProgress,
                message -> player.checkManager
                        .getDebugHandler()
                        .relayItemSlow(() -> Component.text("VIEW " + message.get(), NamedTextColor.GRAY)));
        // Check's constructor reloaded before the balance was initialized.
        reload();
    }

    @Override
    public void onReload(ConfigManager config) {
        if (view == null) return;
        balance.configure(
                config.getDoubleElse("cult.prediction.item-use-burst.max-credit-ticks", 2),
                config.getDoubleElse("cult.prediction.item-use-burst.max-debt-ticks", 11));
        view.charge(config.getDoubleElse("cult.prediction.item-use-burst.charge-percent", 95) / 100);
    }

    @CultPacketHandler
    public void onUseItem(PacketReceiveEvent<ServerboundUseItem> event, CultPlayer player, ServerboundUseItem packet) {
        use(packet.hand(), packet.sequence(), true);
    }

    @CultPacketHandler
    public void onUseItemOn(
            PacketReceiveEvent<ServerboundUseItemOn> event, CultPlayer player, ServerboundUseItemOn packet) {
        // BrushItem#useOn starts using from a block interaction.
        use(packet.hand(), packet.sequence(), false);
    }

    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        if (!player.usesModernJavaItemUse()) return;
        PlayerAction action = packet.action();
        // Player#cancelUsingItem stops the server's use as LivingEntity#releaseUsingItem does.
        if (action.endsItemUse()) {
            view.release(now.getAsLong());
        } else if (action == PlayerAction.SWAP_ITEM_WITH_OFFHAND && player.gamemode != GameMode.SPECTATOR) {
            // ServerGamePacketListenerImpl#handlePlayerAction ignores spectator swaps.
            view.swapHands(now.getAsLong());
            SimItemStack main = expectedHandStack(Hand.MAIN_HAND);
            swappedIn[Hand.MAIN_HAND.ordinal()] = expectedHandStack(Hand.OFF_HAND);
            swappedIn[Hand.OFF_HAND.ordinal()] = main;
        }
    }

    /** A set_carried_item that reaches the server, before {@code serverSelectedSlot} takes it. */
    public void onSetCarriedItem(
            PacketReceiveEvent<ServerboundSetCarriedItem> event, CultPlayer player, ServerboundSetCarriedItem packet) {
        if (!player.usesModernJavaItemUse()) return;
        view.selectSlot(packet.slot(), player.packetStateData.serverSelectedSlot, now.getAsLong());
        swappedIn[Hand.MAIN_HAND.ordinal()] = null;
    }

    /** ClientboundSetHeldSlot, at send: the server's own selected slot changed. */
    public void serverHeldSlot(int slot) {
        if (!player.usesModernJavaItemUse()) return;
        view.serverSelectSlot(slot, now.getAsLong());
        swappedIn[Hand.MAIN_HAND.ordinal()] = null;
    }

    /** Self DATA_LIVING_ENTITY_FLAGS, at send, with the proof the client processes it at. */
    public void serverFlags(byte flags, CultPlayer.TrackedTransaction proof) {
        if (!player.usesModernJavaItemUse()) return;
        view.period(period());
        view.serverFlags((flags & 1) != 0, (flags & 2) != 0, transaction(proof), now.getAsLong());
    }

    /** Entity event 9 (Player#handleEntityEvent completes the use), at send, with its proof. */
    public void serverComplete(CultPlayer.TrackedTransaction proof) {
        if (!player.usesModernJavaItemUse()) return;
        view.serverComplete(transaction(proof), now.getAsLong());
    }

    /**
     * The client handled entity event 9. {@code main} and {@code off} are the client-view hand stacks before it.
     * Player#handleEntityEvent finishes the client's current use, so a use pressed before the event arrived loses a
     * single item the server still uses.
     */
    public void clientCompleted(SimItemStack main, SimItemStack off) {
        if (!player.usesModernJavaItemUse() || player.isObserveOnly()) return;
        for (Hand hand : HANDS) {
            int slot = storageSlot(hand);
            SimItemStack server = player.getInventory().serverViewSlot(slot);
            SimItemStack before = hand == Hand.OFF_HAND ? off : main;
            if (server == null || server.isEmpty() || !server.itemKey().equals(before.itemKey())) continue;
            SimItemStack held = player.getInventory().getHandItem(hand);
            if (server.itemKey().equals(held.itemKey()) && !player.clientItemUse.possiblyEmpty(held)) continue;
            if (!view.clientCompletedNext(hand == Hand.OFF_HAND, now.getAsLong())) continue;
            player.getInventory().correctPlayerSlot(slot);
            player.resyncItemUse();
        }
    }

    /** {@link CultPlayer#resyncItemUse}'s flags, at send, with the proof the client processes them at. */
    public void flagsResent(CultPlayer.TrackedTransaction proof) {
        if (player.usesModernJavaItemUse()) view.flagsResent(transaction(proof), now.getAsLong());
    }

    /**
     * A player slot the server sent (never a click claim it accepted). The server still holding
     * the used item in the used hand refutes a tentative local stop.
     *
     * <p>When that hand held another item meanwhile, the client stopped using it if it ticked, and only the
     * server's use flags restart it (LocalPlayer#onSyncedDataUpdated). They need the item in the hand, so they
     * follow {@code event}'s packet; a write from its handler would precede it. The use is charged throughout.
     */
    public void serverSlotSent(int storageSlot, SimItemStack item, PacketSendEvent<?> event) {
        if (!player.usesModernJavaItemUse() || item == null) return;
        boolean resync = false;
        boolean restart = false;
        for (Hand hand : HANDS) {
            if (storageSlot != storageSlot(hand)) continue;
            SimItemStack swapped = swappedIn[hand.ordinal()];
            swappedIn[hand.ordinal()] = null;
            if (item.isEmpty())
                // The client handles the slot before it answers the next ping.
                view.serverEmptiedHand(hand == Hand.OFF_HAND, player.lastTransactionSent.get() + 1);
            else view.serverFilledHand(hand == Hand.OFF_HAND);
            view.serverSentHand(hand == Hand.OFF_HAND, item.itemKey());
            if (swapped != null
                    && !item.isEmpty()
                    && swapped.itemKey().equals(item.itemKey())
                    && view.serverSentSwappedItem(
                            hand == Hand.OFF_HAND,
                            ServerItemUseView.profile(List.of(item), player.getClientVersion()),
                            item.itemKey())) {
                restart = true;
                continue;
            }
            String used = view.activeItem(hand == Hand.OFF_HAND);
            if (used == null) continue;
            if (!used.equals(item.itemKey())) {
                view.serverTookItem("server sent slot " + storageSlot);
                continue;
            }
            // A click the client applied and the server refused empties the client's hand before any tick end.
            boolean clientLost = !used.equals(player.getInventory().getHandItem(hand).itemKey());
            resync |= view.serverReturnedItem("server sent slot " + storageSlot) | clientLost;
        }
        if (restart) event.getTasksAfterSend().add(player::restartItemUse);
        else if (resync) event.getTasksAfterSend().add(player::resyncItemUse);
    }

    /** Entity event 47 or 48, at send: the item in {@code hand} broke. */
    public void serverBroke(Hand hand) {
        if (!player.usesModernJavaItemUse()) return;
        SimItemStack held = player.getInventory().serverViewSlot(storageSlot(hand));
        if (held == null
                || ItemUtil.getMaxDamage(held) == 0
                || !held.itemKey().equals(view.activeItem(hand == Hand.OFF_HAND))) return;
        view.serverBroke(hand == Hand.OFF_HAND, now.getAsLong());
    }

    /** A container click the server receives. */
    public void clickForwarded() {
        if (!player.usesModernJavaItemUse()) return;
        view.itemsMoved(now.getAsLong());
        Arrays.fill(swappedIn, null);
    }

    /** A click Cult cancelled: the server never saw it, so it cannot have stopped the use. */
    public void clickCancelled() {
        if (player.usesModernJavaItemUse()) view.serverKeepsItem("click cancelled");
    }

    /** ClientboundBlockChangedAck, at send. */
    public void serverAck(int sequence) {
        // From 1.21.11 on, LocalPlayer#onSyncedDataUpdated keeps a running use through a same-hand flag.
        if (player.usesModernJavaItemUse())
            view.serverAck(sequence, player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11));
    }

    /** ClientboundTickingState, at send. Until acknowledged, the slower of both rates bounds the client. */
    public void tickRateSent(float rate) {
        sentTickRate = Math.max(rate, 1F);
        if (player.usesModernJavaItemUse()) view.period(period());
    }

    public void acknowledge(int transaction) {
        view.acknowledge(transaction, now.getAsLong());
    }

    public boolean tracking() {
        return player.usesModernJavaItemUse() && view.tracking();
    }

    @Override
    public void onPredictionComplete(PredictionComplete complete) {
        if (!tracking()) return;
        evidenceTick = player.packetStateData.acceptedClientTick;
        evidence = null;
        // Exempt, teleport, vehicle and fall-flying movement prove nothing about the slowdown.
        if (complete.isTeleport()
                || complete.isExempt()
                || player.gamemode == GameMode.SPECTATOR
                || player.compensatedEntities.getSelf().isDead) return;
        var realities = complete.getPredictionResult().getRealities();
        var inputs = new ArrayList<ItemUseBurstResult>(realities.size());
        for (var reality : realities) {
            var input = reality.getItemUseBurstResult();
            if (input == null) return;
            inputs.add(input);
        }
        if (inputs.isEmpty()) return;
        evidence = multiplier -> {
            double best = Double.POSITIVE_INFINITY;
            for (var input : inputs) best = Math.min(best, ItemUseInput.offset(input, multiplier));
            return best;
        };
    }

    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        if (!player.usesModernJavaItemUse()) return;
        long time = now.getAsLong();
        view.threshold(player.checkManager.getNoSlow().threshold());
        view.period(period());
        // LivingEntity#updatingUsingItem stops the client once its hand holds another item. The
        // client-view inventory mirrors its own clicks and drops, and server slots at their proofs.
        for (Hand hand : HANDS) {
            String used = view.activeItem(hand == Hand.OFF_HAND);
            if (used == null) continue;
            SimItemStack held = player.getInventory().getHandItem(hand);
            boolean holds = used.equals(held.itemKey());
            view.clientHolds(holds);
            SimItemStack server = player.getInventory().serverViewSlot(storageSlot(hand));
            view.heldEffects(
                    holds && server != null && used.equals(server.itemKey())
                            ? Math.min(heldMultiplier(held), heldMultiplier(server))
                            : Float.NaN);
        }
        var tickEvidence = evidenceTick == player.packetStateData.acceptedClientTick ? evidence : null;
        evidence = null;
        evidenceTick = Integer.MIN_VALUE;
        view.tickEnd(tickEvidence, player.playerClockAtLeast(), time);
    }

    public void reset() {
        view.reset();
        Arrays.fill(swappedIn, null);
        evidence = null;
        evidenceTick = Integer.MIN_VALUE;
    }

    public String describe() {
        return String.format(Locale.ROOT, "balance=%.3f flagAbove=%.3f", balance.balance(), balance.maxDebt());
    }

    private void use(Hand hand, int sequence, boolean useItem) {
        if (!player.usesModernJavaItemUse()) return;
        view.period(period());
        SimItemStack held = player.getInventory().getHandItem(hand);
        // MultiPlayerGameMode sends the press of a stack still on the client's cooldown, or of a meal the client is too
        // full for (Consumable#canConsume), and starts no use.
        boolean clientCanStart = ServerItemUseView.clientCanStart(held, useItem)
                && !player.checkManager.getCompensatedCooldown().hasItem(held)
                && !refusesMeal(held);
        boolean mayRefuse =
                !player.actionManager.canStartUsingItem(held) || ItemUseInventory.possiblyRefused(player, hand);
        view.use(
                hand == Hand.OFF_HAND,
                sequence,
                now.getAsLong(),
                List.of(serverHandStack(hand)),
                clientCanStart,
                mayRefuse);
    }

    private boolean refusesMeal(SimItemStack held) {
        if (held == null || held.isEmpty() || player.food < 20 || player.isInvulnerable) return false;
        var food = ItemComponents.food(held.components());
        return food != null && !food.canAlwaysEat();
    }

    private ServerItemUseView.Profile resolve(boolean offhand, List<SimItemStack> captured) {
        var stacks = new ArrayList<SimItemStack>(captured);
        stacks.add(serverHandStack(offhand ? Hand.OFF_HAND : Hand.MAIN_HAND));
        return ServerItemUseView.profile(stacks, player.getClientVersion());
    }

    private SimItemStack expectedHandStack(Hand hand) {
        SimItemStack swapped = swappedIn[hand.ordinal()];
        return swapped == null ? serverHandStack(hand) : swapped;
    }

    /** The stack the server most likely holds in a hand; it only chooses the use's effects. */
    private SimItemStack serverHandStack(Hand hand) {
        int slot = storageSlot(hand);
        SimItemStack server = player.getInventory().serverViewSlot(slot);
        if (server != null) return server;
        SimItemStack local =
                player.getInventory().inventory.getInventoryStorage().getItem(slot);
        return local == null ? SimItemStack.EMPTY : local;
    }

    private float heldMultiplier(SimItemStack stack) {
        return ServerItemUseView.profile(List.of(stack), player.getClientVersion()).multiplier();
    }

    private int storageSlot(Hand hand) {
        return hand == Hand.OFF_HAND
                ? Inventory.SLOT_OFFHAND
                : Inventory.HOTBAR_OFFSET + view.serverSlot(player.packetStateData.lastSlotSelected);
    }

    private void onFinished(ServerItemUseView.Outcome outcome) {
        double before = balance.balance();
        boolean exceeded = balance.add(outcome.debt());
        relay(outcome, before, exceeded);
        if (exceeded) punish(outcome);
    }

    private boolean onProgress(ServerItemUseView.Outcome outcome) {
        double before = balance.balance();
        if (!balance.settleIfExceeded(outcome.debt())) return false;
        relay(outcome, before, true);
        punish(outcome);
        return true;
    }

    private void punish(ServerItemUseView.Outcome outcome) {
        if (flag(String.format(
                Locale.ROOT,
                "expected=%.2f,ticks=%d,unslowed=%d,debt=%.2f%s",
                outcome.expected(),
                outcome.ticks(),
                outcome.unslowed(),
                outcome.debt(),
                outcome.inProgress() ? ",using" : ""))) setbackIfAboveSetbackVLNonSimulating();
    }

    private void relay(ServerItemUseView.Outcome outcome, double before, boolean exceeded) {
        var debug = player.checkManager.getDebugHandler();
        if (!debug.hasItemSlowListeners()) return;
        double after = balance.balance();
        debug.relayItemSlow(() -> Component.text(
                String.format(
                        Locale.ROOT,
                        "%s expected=%.2f ticks=%d unslowed=%d debt=%+.2f balance=%.2f -> %.2f flagAbove=%.2f%s",
                        outcome.inProgress() ? "USING" : "USE",
                        outcome.expected(),
                        outcome.ticks(),
                        outcome.unslowed(),
                        outcome.debt(),
                        before,
                        after,
                        balance.maxDebt(),
                        exceeded ? " flagged" : ""),
                exceeded || outcome.debt() > 0 ? NamedTextColor.RED : NamedTextColor.GREEN));
    }

    private static int transaction(CultPlayer.TrackedTransaction proof) {
        return proof == null ? ServerItemUseView.NO_PROOF : proof.transaction();
    }

    private long period() {
        boolean frozen =
                player.packetStateData.serverTicksFrozen && player.packetStateData.serverFrozenTickStepsRemaining == 0;
        return Math.max(periodNanos(player.packetStateData.serverTickRate, frozen), periodNanos(sentTickRate, false));
    }

    public static long periodNanos(float rate, boolean frozen) {
        // TickRateManager#setTickRate -> millisecondsPerTick -> Minecraft#getTickTargetMillis.
        // Preserve the client's long-to-float rounding and minimum rate, rather than 1000/rate.
        long nanos = (long) (1_000_000_000D / Math.max(rate, 1F));
        float millis = frozen ? 50F : Math.max(50F, (float) nanos / 1_000_000F);
        return (long) (millis * 1_000_000D);
    }
}
