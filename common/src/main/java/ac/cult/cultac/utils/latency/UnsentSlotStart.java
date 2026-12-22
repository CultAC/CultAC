package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.interaction.MiningSpeed;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.nmsutil.BlockBreakSpeed;
import ac.cult.cultac.utils.nmsutil.ClientMiningState;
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
 * <p>Owner thread only.
 */
public final class UnsentSlotStart {
    public static final int NOT_ANSWERED = Integer.MIN_VALUE;

    private final CultPlayer player;
    private @Nullable Pending pending;

    private static final class Pending {
        final BlockPos position;
        final int state;
        final MiningSpeed.State mining;
        final int localSequence;
        final int wireSequence;
        int tickEnds;
        @Nullable SimItemStack carried;
        int answeredBy = NOT_ANSWERED;

        Pending(BlockPos position, int state, MiningSpeed.State mining, int localSequence, int wireSequence) {
            this.position = position;
            this.state = state;
            this.mining = mining;
            this.localSequence = localSequence;
            this.wireSequence = wireSequence;
        }
    }

    public UnsentSlotStart(CultPlayer player) {
        this.player = player;
    }

    /** A START whose block the slot the server holds leaves standing; after its prediction counter advanced. */
    public void started(ServerboundPlayerAction start, int localSequence) {
        pending = null;
        if (player.isBedrockMovement() || player.gamemode == GameMode.CREATIVE
                || !sendsSlotAfterStart(player.getClientVersion())) return;
        BlockPos position = start.position();
        pending = new Pending(
                position,
                player.compensatedWorld.clientLevelStateAt(position),
                ClientMiningState.of(player),
                localSequence,
                start.sequence());
    }

    /** The client versions whose MultiPlayerGameMode and Minecraft#tick this models: 1.21.11, 26.3 and 26.4. */
    static boolean sendsSlotAfterStart(ClientVersion version) {
        return version == ClientVersion.V_1_21_11
                || (version.isNewerThanOrEquals(ClientVersion.V_26_3)
                        && version.isOlderThanOrEquals(ClientVersion.V_26_4));
    }

    /** The client's first slot after the START, sent in its tick or the next one's MultiPlayerGameMode#tick. */
    public void carried(int slot) {
        Pending start = pending;
        if (start == null || start.carried != null || slot < 0 || slot > 8) return;
        start.carried =
                player.getInventory().inventory.getInventoryStorage().getItem(Inventory.HOTBAR_OFFSET + slot);
    }

    /** The START's tick and the next one decide it. */
    public void tickEnded() {
        Pending start = pending;
        if (start != null && ++start.tickEnds >= 2) pending = null;
    }

    /** An acknowledgement of {@code sequence} written ahead of the ping {@code transaction}. */
    public void answered(int sequence, int transaction) {
        Pending start = pending;
        if (start != null && start.answeredBy == NOT_ANSWERED && start.wireSequence <= sequence)
            start.answeredBy = transaction;
    }

    /** Any dig action; the client's next START, STOP or ABORT settles the START, ahead of every check of it. */
    public void dug(ServerboundPlayerAction dig) {
        PlayerAction action = dig.action();
        if (action != PlayerAction.START_DESTROY_BLOCK
                && action != PlayerAction.STOP_DESTROY_BLOCK
                && action != PlayerAction.ABORT_DESTROY_BLOCK) return;
        Pending start = pending;
        if (start == null) return;
        pending = null;
        if (action != PlayerAction.START_DESTROY_BLOCK || dig.position().equals(start.position)) return;
        if (start.carried == null) return;
        if (player.compensatedWorld.clientLevelStateAt(start.position) != start.state) return;
        if (BlockBreakSpeed.getBlockDamage(player, start.carried, start.state, start.mining) < 1) return;
        player.compensatedWorld.predictEarlierAction(
                start.localSequence,
                start.wireSequence,
                start.answeredBy,
                () -> breakInClientLevel(start.position));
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
        pending = null;
    }
}
