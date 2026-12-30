package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.SimAction;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.events.packets.blockplace.PlaceHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.nmsutil.BlockBreakSpeed;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/**
 * Reject client actions without admitting their writes to the simulation world. Every use_item and use_item_on the
 * server does not receive ends here: the world keeps the server's states, the states the client wrote are held as the
 * client's alone, and the client is sent the server's states and stacks with an acknowledgement of the sequence.
 * Owner-thread only.
 */
public final class BlockActionReconciler {
    /** The sequence of a correction no client action carries, which writes no acknowledgement. */
    private static final int NO_SEQUENCE = Integer.MIN_VALUE;
    /** ServerGamePacketListenerImpl#restartClientLoadTimerAfterRespawn. */
    private static final int CLIENT_LOADED_TIMEOUT_TICKS = 60;

    private final CultPlayer player;
    private final ArrayDeque<Correction> pending = new ArrayDeque<>();
    private int lastForwarded = -1;
    private int lastServerAck = -1;
    private @Nullable BlockPos serverDestroyPos;
    private final Set<Integer> rejectedInteractionSlots = new LinkedHashSet<>();
    private int interactionCorrectionTick = -1;
    /** Player storage slots whose placeable stack a use took from the client, until the server's answer is applied. */
    private final Map<Integer, UsedStack> usedStacks = new HashMap<>();
    private int stacksUsed;
    private boolean serverWaitingForRespawn;
    private boolean serverWonGame;
    private boolean serverAwaitingLoad;
    private int loadTimerStartTick;
    private final ServerUseLimit useLimit = new ServerUseLimit();
    /** The uses Geyser wrote for a Bedrock client, counted as it writes them. */
    private final ServerUseLimit bridgeUseLimit = new ServerUseLimit();

    private boolean enforcesUseLimit;

    public BlockActionReconciler(CultPlayer player) {
        this.player = player;
    }

    /**
     * ServerGamePacketListenerImpl#hasClientLoaded is false: handleUseItemOn, handleUseItem and handlePlayerAction
     * drop the action without acknowledging its sequence. The load timer counts server ticks ended since the login or
     * respawn was sent and runs one tick past the server's, the tick the server may handle the action in.
     */
    public boolean serverDropsActions() {
        if (player.isBedrockMovement() || !player.getObservedProtocol().atLeast(ProtocolVersion.V1_21_4)) return false;
        if (serverWaitingForRespawn) return true;
        if (serverAwaitingLoad && player.getTick() - loadTimerStartTick > CLIENT_LOADED_TIMEOUT_TICKS) {
            serverAwaitingLoad = false;
        }
        return serverAwaitingLoad;
    }

    /**
     * The server's spam-limiter.incoming-packet-threshold in milliseconds, not positive when it is disabled, and
     * whether this proxy applies it in place of servers that have it disabled.
     */
    public void serverUseThreshold(int millis, boolean enforced) {
        useLimit.threshold(millis);
        useLimit.alone(enforced);
        bridgeUseLimit.threshold(millis);
        enforcesUseLimit = enforced;
    }

    /**
     * ServerGamePacketListenerImpl#checkLimit: handleUseItemOn and handleUseItem return from a use past the ninth of a
     * window without acknowledging its sequence. True when the next use_item or use_item_on forwarded would be one.
     */
    public boolean serverLimitsUse() {
        var hold = player.user.getCultConnection().forwardHold();
        return !useLimit.handles(hold.holding(ServerboundUseItem.class, ServerboundUseItemOn.class));
    }

    /**
     * {@link #serverLimitsUse} for the {@code uses} use_item_on and use_item Geyser writes for one Bedrock
     * transaction, asked before Geyser translates it: true when the server would return from one of them. Geyser
     * writes them from its session thread before any of them leaves, so they are counted there as well.
     */
    public boolean serverLimitsBridgeUses(int uses) {
        boolean limited = false;
        for (int use = 0; use < uses; use++) limited |= !useLimit.handles(use);
        return limited || !enforcesUseLimit && !bridgeUseLimit.handles(uses - 1);
    }

    /** Geyser wrote {@code uses} use_item_on and use_item for a Bedrock transaction. */
    public void bridgeUsesWritten(int uses) {
        for (int use = 0; use < uses; use++) bridgeUseLimit.left();
    }

    /** Called as each use_item and use_item_on is passed on to the server. */
    public void useReachedServer() {
        useLimit.left();
    }

    /** The ServerGamePacketListenerImpl constructor starts the load timer. */
    public void loginSent() {
        serverWaitingForRespawn = false;
        serverWonGame = false;
        startLoadTimer();
    }

    /** ServerPlayer#die sends the combat kill, then ServerGamePacketListenerImpl#markClientUnloadedAfterDeath. */
    public void deathSent() {
        serverWaitingForRespawn = true;
    }

    /** ServerPlayer#showEndCredits: the next PERFORM_RESPAWN respawns the player. */
    public void wonGameSent() {
        serverWonGame = true;
    }

    /** ServerGamePacketListenerImpl#markClientLoaded. */
    public void loadReachedServer() {
        serverAwaitingLoad = false;
    }

    /** True when this respawn is PlayerList#respawn after a death or the end credits, not a dimension change. */
    public boolean isServerRespawn() {
        return serverWaitingForRespawn || serverWonGame;
    }

    /**
     * PlayerList#respawn, sent after the respawn packet. The server has handled every action forwarded before it, so a
     * prediction no acknowledgement has ended was dropped while the player was dead; its sequence will not be
     * acknowledged. Pending corrections no longer wait for it, and in the same level the dropped predictions get the
     * server states and an acknowledgement of their sequence.
     */
    public void serverRespawned(boolean sameLevel) {
        boolean died = serverWaitingForRespawn;
        serverWaitingForRespawn = false;
        serverWonGame = false;
        serverDestroyPos = null;
        startLoadTimer();
        if (!died || player.isBedrockMovement() || player.isObserveOnly()) return;
        lastForwarded = Math.min(lastForwarded, lastServerAck);
        for (Correction correction : pending) correction.barrier = Math.min(correction.barrier, lastForwarded);
        int dropped = player.compensatedWorld.highestUnacknowledgedPredictionSequence();
        if (sameLevel && dropped >= 0) {
            Correction correction = correction(dropped);
            correction.positions.addAll(player.compensatedWorld.unacknowledgedPredictionPositions());
            enqueue(correction);
        } else drain();
    }

    private void startLoadTimer() {
        serverAwaitingLoad = true;
        loadTimerStartTick = player.getTick();
    }

    public void forwarded(int sequence) {
        if (!player.isBedrockMovement()) lastForwarded = Math.max(lastForwarded, sequence);
    }

    /** Called once the backend acknowledgement and the updates before it are written to the client. */
    public void serverAckSent(int sequence) {
        lastServerAck = Math.max(lastServerAck, sequence);
        drain();
    }

    public void rejectEarly(Object packet) {
        if (player.isBedrockMovement()) return;
        if (packet instanceof ServerboundUseItemOn place) {
            player.compensatedWorld.advanceClientPredictionSequence(place.sequence());
            rejectPlace(place);
        } else if (packet instanceof ServerboundUseItem use) {
            player.compensatedWorld.advanceClientPredictionSequence(use.sequence());
            ClientBlockActions.Prediction prediction = PlaceHandler.handleWithheldUseItem(player, use);
            if (prediction != null) rejectUse(use, prediction);
        } else if (packet instanceof ServerboundPlayerAction dig && isPredictedDig(dig.action())) {
            player.compensatedWorld.advanceClientPredictionSequence(dig.sequence());
            rejectDig(dig);
        }
    }

    /** A use-on the server does not receive. */
    public void rejectPlace(ServerboundUseItemOn packet) {
        // Observe-only forwards a rejected action, so the server acknowledges it.
        if (player.isObserveOnly()) {
            forwarded(packet.sequence());
            return;
        }
        ClientBlockActions.Prediction prediction = PlaceHandler.predictRejectedUseItemOn(player, packet);
        holdClientOnly(prediction, packet.sequence());
        // ItemStack#useOn shrinks the client's stack until the correction restores it.
        ClientBlockActions.applyInventory(player, prediction);
        enqueuePlace(packet, prediction);
    }

    /**
     * A use-on the server does not receive, whose prediction entered the simulation world as the batch
     * {@code batch} of {@link CompensatedWorld#withholdPrediction}.
     */
    public void rejectPlace(ServerboundUseItemOn packet, ClientBlockActions.Prediction prediction, int batch) {
        if (player.isBedrockMovement()) return;
        if (player.isObserveOnly()) {
            forwarded(packet.sequence());
            return;
        }
        player.compensatedWorld.withholdPrediction(batch);
        enqueuePlace(packet, prediction);
    }

    private void enqueuePlace(ServerboundUseItemOn packet, ClientBlockActions.Prediction prediction) {
        Correction correction = correction(packet.sequence());
        correction.positions.add(packet.blockPosition());
        correction.positions.add(packet.blockPosition().relative(packet.blockFace()));
        enqueue(correction, packet.hand(), prediction);
    }

    /** A use the server does not receive, with the prediction of {@link PlaceHandler#handleWithheldUseItem}. */
    public void rejectUse(ServerboundUseItem packet, ClientBlockActions.Prediction prediction) {
        if (player.isBedrockMovement()) return;
        if (prediction.writes().isEmpty() && prediction.inventory().isEmpty()) return;
        if (player.isObserveOnly()) {
            forwarded(packet.sequence());
            return;
        }
        holdClientOnly(prediction, packet.sequence());
        enqueue(correction(packet.sequence()), packet.hand(), prediction);
    }

    /**
     * A use the server does not receive, whose prediction entered the simulation world as the batch {@code batch} of
     * {@link CompensatedWorld#withholdPrediction}.
     */
    public void rejectUse(ServerboundUseItem packet, ClientBlockActions.Prediction prediction, int batch) {
        if (player.isBedrockMovement()) return;
        if (prediction.writes().isEmpty() && prediction.inventory().isEmpty()) return;
        if (player.isObserveOnly()) {
            forwarded(packet.sequence());
            return;
        }
        player.compensatedWorld.withholdPrediction(batch);
        enqueue(correction(packet.sequence()), packet.hand(), prediction);
    }

    private void holdClientOnly(ClientBlockActions.Prediction prediction, int sequence) {
        if (prediction.result().decline() != null) return;
        for (var write : prediction.writes()) {
            player.compensatedWorld.holdClientOnly(write.getKey(), write.getValue(), sequence);
        }
    }

    /**
     * The stack a use-on of {@code hand} is judged with: the client's if it places something, else the one its uses
     * took that the server may still place with, because it never received such a use or refused it.
     */
    public SimItemStack judgedHandItem(Hand hand) {
        SimItemStack held = player.getInventory().getHandItem(hand);
        if (BlockPlace.places(held)) return held;
        UsedStack used = usedStacks.get(handSlot(hand));
        return used == null ? held : used.stack();
    }

    /** A use of the client's changes {@code stack} in the player storage slot {@code storageSlot}. */
    public void stackUsed(int storageSlot, SimItemStack stack) {
        UsedStack earlier = usedStacks.get(storageSlot);
        boolean places = BlockPlace.places(stack);
        if (earlier == null && !places) return;
        usedStacks.put(storageSlot, new UsedStack(places ? stack : earlier.stack(), ++stacksUsed));
    }

    /** The changes {@link #stackUsed} has seen; a slot value the server sends answers those before it. */
    public int stacksUsed() {
        return stacksUsed;
    }

    /** The client applied the server's value for {@code storageSlot}, sent after {@code through} changes. */
    public void stackAnswered(int storageSlot, int through) {
        usedStacks.computeIfPresent(storageSlot, (slot, used) -> used.change() <= through ? null : used);
    }

    /** The last placeable stack an unanswered use took from a slot, and the last use that changed the slot. */
    private record UsedStack(SimItemStack stack, int change) {}

    private int handSlot(Hand hand) {
        return hand == Hand.MAIN_HAND
                ? Inventory.HOTBAR_OFFSET + player.packetStateData.lastSlotSelected
                : Inventory.SLOT_OFFHAND;
    }

    private void enqueue(Correction correction, Hand hand, ClientBlockActions.Prediction prediction) {
        correction.slots.add(handSlot(hand));
        trackWrites(correction, prediction);
        prediction
                .inventory()
                .keySet()
                .forEach(slot -> correction.slots.add(BlockSimulatorInventory.storageSlot(slot)));
        enqueue(correction);
    }

    /**
     * An entity interaction withheld from the server: the player storage slots the client can have changed get the
     * server's values once the server has handled every action forwarded before it. ServerPlayer#tick broadcasts menu
     * changes once a tick, and these corrections are written at most once a tick; later ones wait for the end of the
     * server tick or of the client's, whichever comes first.
     */
    public void rejectInteract(Collection<Integer> storageSlots) {
        if (player.isBedrockMovement() || player.isObserveOnly() || storageSlots.isEmpty()) return;
        rejectedInteractionSlots.addAll(storageSlots);
        if (interactionCorrectionTick != player.getTick()) correctRejectedInteractions();
    }

    /** The server tick ended. */
    public void tickEnded() {
        if (!rejectedInteractionSlots.isEmpty()) correctRejectedInteractions();
    }

    /** The client tick ended, which it also does while no server tick end reaches this player. */
    public void clientTickEnded() {
        if (!rejectedInteractionSlots.isEmpty()) correctRejectedInteractions();
    }

    private void correctRejectedInteractions() {
        interactionCorrectionTick = player.getTick();
        Correction correction = correction(NO_SEQUENCE);
        correction.slots.addAll(rejectedInteractionSlots);
        rejectedInteractionSlots.clear();
        enqueue(correction);
    }

    /**
     * Tracks ServerPlayerGameMode#destroyPos: a START_DESTROY_BLOCK sets it, a STOP_DESTROY_BLOCK at that position or
     * any ABORT_DESTROY_BLOCK ends the session. Called as each dig is passed on to the server, in that order.
     */
    public void digReachedServer(ServerboundPlayerAction packet) {
        switch (packet.action()) {
            case START_DESTROY_BLOCK -> serverDestroyPos = packet.position();
            case STOP_DESTROY_BLOCK -> {
                if (packet.position().equals(serverDestroyPos)) serverDestroyPos = null;
            }
            case ABORT_DESTROY_BLOCK -> serverDestroyPos = null;
            default -> {}
        }
    }

    /**
     * ServerPlayerGameMode#tick sends level events 2019 and 2020 for the destroy session each tick, and only a STOP at
     * ServerPlayerGameMode#destroyPos or an ABORT ends it. A STOP the server must not receive at that position is sent
     * as an ABORT with its sequence, which ends the session without destroying the block and acknowledges the sequence.
     */
    public void abortServerDestroy(PacketReceiveEvent<ServerboundPlayerAction> event, ServerboundPlayerAction packet) {
        if (player.isObserveOnly()) return;
        ServerboundPlayerAction abort = abortInPlaceOf(packet);
        if (abort == null) return;
        event.setCancelled(false);
        event.replace(abort);
    }

    /** The ABORT that goes to the server in place of {@code packet} when the server must not receive it, or null. */
    public @Nullable ServerboundPlayerAction abortInPlaceOf(ServerboundPlayerAction packet) {
        if (player.isBedrockMovement() || player.isObserveOnly()) return null;
        if (serverDropsActions()) return null;
        if (packet.action() != PlayerAction.STOP_DESTROY_BLOCK
                || !packet.position().equals(serverDestroyPos)) return null;
        return new ServerboundPlayerAction(
                PlayerAction.ABORT_DESTROY_BLOCK, packet.position(), packet.direction(), packet.sequence());
    }

    public void rejectDig(ServerboundPlayerAction packet) {
        if (player.isBedrockMovement()) return;
        if (player.isObserveOnly()) {
            forwarded(packet.sequence());
            return;
        }
        Correction correction = correction(packet.sequence());
        correction.positions.add(packet.position());
        if (packet.action() == PlayerAction.STOP_DESTROY_BLOCK
                || BlockBreakSpeed.getBlockDamage(player, packet.position()) >= 1) {
            var pos = packet.position();
            trackWrites(
                    correction,
                    ClientBlockActions.predict(
                            player,
                            new SimAction.DestroyBlock(new ac.cult.blocksim.engine.BlockPos(pos.x(), pos.y(), pos.z())),
                            player.xRot,
                            player.yRot));
        }
        enqueue(correction);
    }

    private void trackWrites(Correction correction, ClientBlockActions.Prediction prediction) {
        for (var write : prediction.writes()) {
            correction.positions.add(write.getKey());
        }
    }

    private Correction correction(int sequence) {
        return new Correction(sequence, lastForwarded);
    }

    private void enqueue(Correction correction) {
        // Consecutive rejected actions share one backend barrier and one cumulative acknowledgement.
        Correction previous = pending.peekLast();
        if (previous != null && previous.barrier == correction.barrier) {
            previous.sequence = Math.max(previous.sequence, correction.sequence);
            previous.positions.addAll(correction.positions);
            previous.slots.addAll(correction.slots);
        } else pending.addLast(correction);
        drain();
    }

    private void drain() {
        while (!pending.isEmpty() && pending.getFirst().barrier <= lastServerAck) {
            send(pending.removeFirst());
        }
    }

    private void send(Correction correction) {
        var world = player.compensatedWorld;
        var inventory = player.getInventory();
        var updates = new ArrayList<BlockPredictionAckSender.TrackedBlockUpdate>();
        for (BlockPos pos : correction.positions) {
            // Later server updates may still be in flight; this correction is written after them.
            int state = world.getServerSentBlockStateIdAt(pos);
            if (state == CompensatedWorld.UNKNOWN_SERVER_STATE) continue;
            updates.add(new BlockPredictionAckSender.TrackedBlockUpdate(pos, state));
        }
        var slots = new ArrayList<InventoryPackets.Slot>();
        for (int slot : correction.slots) {
            int menuSlot = inventory.inventory.menuSlotForStorage(slot);
            SimItemStack item = inventory.serverViewSlot(slot);
            if (menuSlot < 0 || item == null) continue;
            slots.add(new InventoryPackets.Slot(0, inventory.serverStateId(), menuSlot, item));
        }
        BlockPredictionAckSender.sendCorrections(
                player, correction.sequence, correction.sequence != NO_SEQUENCE, updates, slots);
    }

    /** Whether the client is owed no correction of an action the server did not receive. */
    public boolean idle() {
        return pending.isEmpty() && rejectedInteractionSlots.isEmpty();
    }

    public void reset() {
        pending.clear();
        usedStacks.clear();
        rejectedInteractionSlots.clear();
        lastForwarded = -1;
        lastServerAck = -1;
        serverDestroyPos = null;
    }

    private static boolean isPredictedDig(PlayerAction action) {
        return action == PlayerAction.START_DESTROY_BLOCK || action == PlayerAction.STOP_DESTROY_BLOCK;
    }

    private static final class Correction {
        int sequence;
        int barrier;
        final Set<BlockPos> positions = new LinkedHashSet<>();
        final Set<Integer> slots = new LinkedHashSet<>();

        Correction(int sequence, int barrier) {
            this.sequence = sequence;
            this.barrier = barrier;
        }
    }
}
