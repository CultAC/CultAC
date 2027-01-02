package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.interaction.MiningSpeed;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BlockBreakSpeed;
import ac.cult.cultac.utils.nmsutil.ClientMiningState;
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * Minecraft#handleKeybinds selects a hotbar key's slot before Minecraft#startAttack, and
 * MultiPlayerGameMode#startDestroyBlock sends START without ensureHasSentCarriedItem: the slot follows the START, later
 * in its tick or first in the next one from MultiPlayerGameMode#tick. The client breaks the block at once when that item
 * does with the mining attributes it held at the START, which the server, judging the START with the slot sent before
 * it, need not. MouseHandler#onScroll selects between ticks and sends its slot the same way after a START dug with the
 * old one, so the slot does not say which item dug. The next dig does: MultiPlayerGameMode#startDestroyBlock and
 * #stopDestroyBlock send ABORT while a block is being destroyed, so a START on another block with no ABORT or STOP
 * since proves the START broke its block.
 *
 * <p>A slot sent in the START's own tick, after it, is the hotbar key's: MultiPlayerGameMode#tick sends an earlier
 * scroll's ahead of Minecraft#handleKeybinds, and the next scroll waits for the next tick. So that slot's item dug the
 * START, and where it leaves the block standing the client's level keeps a block the server breaks at once with the
 * slot it holds. Minecraft#continueAttack then digs on with MultiPlayerGameMode#continueDestroyBlock, which sends it.
 *
 * <p>Until the next dig the client's own movement shows the break: Entity#move collides with a ClientLevel that lacks
 * the block. {@link #holdBroken} keeps that level while the slot the START was dug with can still be the client's.
 *
 * <p>Owner thread only.
 */
public final class UnsentSlotStart {
    public static final int NOT_ANSWERED = Integer.MIN_VALUE;

    private final CultPlayer player;
    private @Nullable Pending pending;
    private @Nullable ServerboundPlayerAction replacing;
    /** The item the last START was sent with. */
    private @Nullable SimItemStack lastItem;

    private static final class Pending {
        final BlockPos position;
        final int state;
        final MiningSpeed.State mining;
        final int localSequence;
        final int wireSequence;
        /** The blocks the START's break replaced, or null when the slot the server holds breaks nothing. */
        final @Nullable List<CompensatedWorld.ReplacedBlock> broke;

        final int transaction;
        final SimItemStack heldItem;
        boolean swung;
        boolean stoppedOldDig;
        int tickEnds;
        @Nullable SimItemStack carried;
        int answeredBy = NOT_ANSWERED;
        /** The blocks {@link #holdBroken} holds, or null. */
        @Nullable List<BlockPos> held;

        Pending(
                BlockPos position,
                int state,
                MiningSpeed.State mining,
                int localSequence,
                int wireSequence,
                @Nullable List<CompensatedWorld.ReplacedBlock> broke,
                int transaction,
                SimItemStack heldItem) {
            this.position = position;
            this.state = state;
            this.mining = mining;
            this.localSequence = localSequence;
            this.wireSequence = wireSequence;
            this.broke = broke;
            this.transaction = transaction;
            this.heldItem = heldItem;
        }
    }

    public UnsentSlotStart(CultPlayer player) {
        this.player = player;
    }

    /** A START whose block the slot the server holds leaves standing; after its prediction counter advanced. */
    public void started(ServerboundPlayerAction start, int localSequence) {
        open(start, localSequence, false);
    }

    /** A START whose block the slot the server holds breaks at once; inside its prediction, ahead of its writes. */
    public void breaking(ServerboundPlayerAction start, int localSequence) {
        open(start, localSequence, true);
    }

    private void open(ServerboundPlayerAction start, int localSequence, boolean breaks) {
        pending = null;
        if (player.isBedrockMovement() || !sendsSlotAfterStart(player.getClientVersion())) return;
        BlockPos position = start.position();
        lastItem = player.getInventory().getHeldItem();
        pending = new Pending(
                position,
                player.compensatedWorld.clientLevelStateAt(position),
                ClientMiningState.of(player),
                localSequence,
                start.sequence(),
                breaks ? player.compensatedWorld.trackReplacedBlocks() : null,
                player.lastTransactionReceived.get(),
                player.getInventory().getHeldItem());
    }

    /** The client versions whose MultiPlayerGameMode and Minecraft#tick this models: 1.21.11 to 26.4.1, and any newer. */
    static boolean sendsSlotAfterStart(ClientVersion version) {
        return version.isNewerThanOrEquals(ClientVersion.V_1_21_11);
    }

    /** The client's first slot after the START, sent in its tick or the next one's MultiPlayerGameMode#tick. */
    public void carried(int slot) {
        if (slot < 0 || slot > 8) return;
        SimItemStack item =
                player.getInventory().inventory.getInventoryStorage().getItem(Inventory.HOTBAR_OFFSET + slot);
        player.compensatedWorld.declaredPlacements().carried(item);
        Pending start = pending;
        if (start == null || start.carried != null) return;
        start.carried = item;
        // sameDestroyTarget compares the stack, not its slot. continueDestroyBlock would flush a slot
        // before digging again. Only the next tick can send it after stopDestroyBlock.
        if (start.stoppedOldDig && (start.tickEnds != 1 || ItemUtil.isSameItemSameTags(start.heldItem, start.carried))) {
            pending = null;
            return;
        }
        if (start.broke == null) {
            if (!breaks(start, start.carried)) release(start);
            return;
        }
        pending = null;
        // The client answers pings between its ticks, so a pong since the START puts the slot in another tick.
        if (start.tickEnds > 0 || player.lastTransactionReceived.get() != start.transaction) return;
        if (BlockBreakSpeed.getBlockDamage(player, start.carried, start.state, start.mining) >= 1) return;
        player.compensatedWorld.withdrawPrediction(start.localSequence, start.broke);
    }

    /**
     * The START's tick and the next one send its slot. The next dig after it may come ticks later:
     * MultiPlayerGameMode#continueDestroyBlock starts none while destroyDelay runs.
     */
    public void tickEnded() {
        Pending start = pending;
        if (start == null || ++start.tickEnds < 2 || start.carried != null) return;
        release(start);
        pending = null;
    }

    /** An acknowledgement of {@code sequence} written ahead of the ping {@code transaction}. */
    public void answered(int sequence, int transaction) {
        Pending start = pending;
        if (start != null && start.answeredBy == NOT_ANSWERED && start.wireSequence <= sequence)
            start.answeredBy = transaction;
    }

    /**
     * MultiPlayerGameMode#startDestroyBlock aborts the old target with the new face before sending START. An
     * instant break does not overwrite isDestroying or destroyBlockPos. Minecraft#startAttack swings, then
     * continueAttack(false) stops the old dig with a DOWN abort. Keep this START for the next slot and the
     * next use or dig of another block. A plain START, swing and release followed by a scroll cannot show such a break.
     */
    private boolean continuesReplacement(ServerboundPlayerAction old, Object packet) {
        if (pending == null
                && packet instanceof ServerboundPlayerAction dig
                && dig.action() == PlayerAction.START_DESTROY_BLOCK
                && dig.direction() == old.direction()) {
            return true;
        }
        if (pending != null
                && !pending.swung
                && packet instanceof ServerboundSwing swing
                && swing.hand() == Hand.MAIN_HAND) {
            pending.swung = true;
            return true;
        }
        replacing = null;
        if (pending != null
                && pending.swung
                && pending.broke == null
                && packet instanceof ServerboundPlayerAction dig
                && dig.action() == PlayerAction.ABORT_DESTROY_BLOCK
                && dig.direction() == Direction.DOWN
                && dig.position().equals(old.position())) {
            pending.stoppedOldDig = true;
            return true;
        }
        return false;
    }

    /** Settle a dig before its own prediction, checking the consecutive packets of a replacement. */
    public void received(Object packet) {
        if (replacing != null && continuesReplacement(replacing, packet)) return;
        if (!(packet instanceof ServerboundPlayerAction dig)) return;
        PlayerAction action = dig.action();
        if (action != PlayerAction.START_DESTROY_BLOCK
                && action != PlayerAction.STOP_DESTROY_BLOCK
                && action != PlayerAction.ABORT_DESTROY_BLOCK) return;
        Pending start = pending;
        if (start == null) {
            if (action == PlayerAction.ABORT_DESTROY_BLOCK
                    && lastItem != null
                    && ItemUtil.isSameItemSameTags(lastItem, player.getInventory().getHeldItem())) replacing = dig;
            return;
        }
        pending = null;
        release(start);
        if (start.stoppedOldDig && action != PlayerAction.START_DESTROY_BLOCK) return;
        if (action == PlayerAction.ABORT_DESTROY_BLOCK
                && start.tickEnds > 0
                && start.carried == null
                && start.broke == null
                && dig.position().equals(start.position)
                && ItemUtil.isSameItemSameTags(start.heldItem, player.getInventory().getHeldItem())) {
            replacing = dig;
        }
        if (action != PlayerAction.START_DESTROY_BLOCK || dig.position().equals(start.position)) return;
        predictBreak(start);
    }

    /**
     * Minecraft#startUseItem cannot use a block while MultiPlayerGameMode is still destroying one. With no
     * intervening ABORT or STOP of that START, the earlier START broke its block. A use in its own tick picks
     * from the level before the break.
     */
    public void usedOnBlock(BlockPos target) {
        Pending start = pending;
        if (start == null || start.tickEnds == 0 || start.carried == null) return;
        pending = null;
        release(start);
        // Picking the very block again rules out an instant break followed by a stop of the old dig.
        if (start.stoppedOldDig && target.equals(start.position)) return;
        if (start.answeredBy != NOT_ANSWERED && player.lastTransactionReceived.get() >= start.answeredBy) return;
        predictBreak(start);
    }

    private void predictBreak(Pending start) {
        if (start.broke != null || start.carried == null) return;
        if (player.compensatedWorld.clientLevelStateAt(start.position) != start.state) return;
        if (!breaks(start, start.carried)) return;
        player.compensatedWorld.predictEarlierAction(
                start.localSequence,
                start.wireSequence,
                start.answeredBy,
                () -> breakInClientLevel(start.position));
    }

    /**
     * Holds the START's break as states only the client has, where the movement from {@code from} to {@code to} meets
     * the block and the item the START was dug with may break it at once: that of the slot sent after it, or, in the
     * START's tick, of any hotbar slot. False when it holds nothing new. {@link #releaseBroken} takes it back.
     */
    public boolean holdBroken(Vec3 from, Vec3 to) {
        Pending start = pending;
        CompensatedWorld world = player.compensatedWorld;
        if (start == null || start.stoppedOldDig || start.broke != null || start.held != null || !mayBreak(start))
            return false;
        if (start.answeredBy != NOT_ANSWERED && player.lastTransactionReceived.get() >= start.answeredBy) return false;
        if (!world.movementMeets(start.position, from, to)
                || world.clientLevelStateAt(start.position) != start.state) return false;
        List<BlockPos> held = new ArrayList<>();
        for (var write : ClientBlockActions.breakWrites(player, start.position)) {
            world.holdClientOnly(write.getKey(), write.getValue(), start.wireSequence);
            held.add(write.getKey());
        }
        if (held.isEmpty()) return false;
        start.held = held;
        return true;
    }

    /** The movement does not show the break {@link #holdBroken} holds. */
    public void releaseBroken() {
        if (pending != null) release(pending);
    }

    private void release(Pending start) {
        if (start.held == null) return;
        for (BlockPos position : start.held) player.compensatedWorld.forgetClientOnly(position, start.wireSequence);
        start.held = null;
    }

    private boolean mayBreak(Pending start) {
        if (start.carried != null) return breaks(start, start.carried);
        // MultiPlayerGameMode#tick sends the slot ahead of the next tick's movement.
        if (start.tickEnds > 0) return false;
        var storage = player.getInventory().inventory.getInventoryStorage();
        for (int slot = 0; slot < 9; slot++) {
            if (breaks(start, storage.getItem(Inventory.HOTBAR_OFFSET + slot))) return true;
        }
        return false;
    }

    private boolean breaks(Pending start, SimItemStack item) {
        return BlockBreakSpeed.getBlockDamage(player, item, start.state, start.mining) >= 1;
    }

    /** MultiPlayerGameMode#destroyBlock breaks the block the ClientLevel holds. */
    private void breakInClientLevel(BlockPos position) {
        player.compensatedWorld.setClientOnlyView(true);
        try {
            ClientBlockActions.breakBlock(player, position);
        } finally {
            player.compensatedWorld.setClientOnlyView(false);
        }
    }

    public void clear() {
        replacing = null;
        pending = null;
        lastItem = null;
    }
}
