package ac.cult.cultac.utils.blockplace;

import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.nmsutil.BlockBreakSpeed;
import org.jetbrains.annotations.Nullable;

/**
 * Whether a swing right after a use is the one Minecraft#startUseItem makes for a use that succeeds. With the attack key
 * held, Minecraft#continueAttack ends the tick with a main-hand swing of its own. It sends no dig ahead of it while
 * MultiPlayerGameMode#destroyDelay runs, or on destroyBlockPos, where a dig goes on without a START. That takes a block
 * under the crosshair, which the use names with a use_item_on first. Owner-thread only.
 */
public final class UseSwing {
    private static final int DESTROY_DELAY = 5;

    private final CultPlayer player;
    // The most MultiPlayerGameMode#destroyDelay can be: only continueDestroyBlock counts it down, never the clock.
    private int delay;
    // Whether every client tick since the last dig ended with the attack key held.
    private boolean held;
    private @Nullable BlockPos digTarget;
    private @Nullable BlockPos clicked;
    private boolean unexplained;
    private boolean tickUsed;
    private boolean tickDug;
    private boolean tickSwung;
    private boolean tickClicked;
    /** The cell the last use filled here and the sequence it carried, until the client shows whether it filled it. */
    private @Nullable BlockPos placed;

    private int placedSequence;
    private int swungSequence = -1;

    public UseSwing(CultPlayer player) {
        this.player = player;
    }

    /** ClientPacketListener#handleLogin makes a new MultiPlayerGameMode, which has dug nothing. */
    public void onNewGameMode() {
        placed = null;
        swungSequence = -1;
        delay = 0;
        held = false;
        digTarget = null;
    }

    /** The client sends a use_item_on on {@code block}, or a use_item where that is null. */
    public void using(@Nullable BlockPos block) {
        endWait();
        if (block != null) clicked = block;
        unexplained = false;
        tickUsed = true;
    }

    /** The client attacks or interacts with an entity, so its crosshair is on no block. */
    public void clickedEntity() {
        endWait();
        clicked = null;
        unexplained = false;
        tickClicked = true;
    }

    /** The client sends {@code dig}, ahead of its prediction. */
    public void dug(ServerboundPlayerAction dig) {
        endWait();
        unexplained = false;
        switch (dig.action()) {
            case START_DESTROY_BLOCK -> {
                if (player.canInstabuild) {
                    delay = DESTROY_DELAY;
                } else if (BlockBreakSpeed.getBlockDamage(
                                player, player.compensatedWorld.clientLevelStateAt(dig.position()))
                        < 1) {
                    // A block that breaks at once leaves destroyBlockPos as it was.
                    digTarget = dig.position();
                }
                tickDug = true;
            }
            case STOP_DESTROY_BLOCK -> {
                delay = DESTROY_DELAY;
                digTarget = dig.position();
                tickDug = true;
            }
            case ABORT_DESTROY_BLOCK -> digTarget = dig.position();
            default -> tickClicked = true;
        }
    }

    /**
     * The client swung {@code hand}; whether that shows its last use succeeded. A second swing always does, since
     * continueAttack makes one a tick, after every use.
     */
    public boolean swung(Hand hand) {
        placed = null;
        swungSequence = player.compensatedWorld.clientWireSequence();
        tickSwung |= hand == Hand.MAIN_HAND;
        if (hand == Hand.OFF_HAND || unexplained || !mayDigOn()) return true;
        unexplained = true;
        return false;
    }

    /**
     * The use of {@code sequence} filled {@code cell} here. BlockItem#place succeeds only with the block in the level,
     * and until 26.2 Minecraft#startUseItem sends a swing right after every such use. A use without one placed nothing:
     * the client saw an entity or a level this world does not. That swing answers for every later
     * prediction of the same use.
     */
    public void placed(BlockPos cell, int sequence) {
        if (player.isBedrockMovement() || player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)) return;
        if (sequence == swungSequence) return;
        placed = cell;
        placedSequence = sequence;
    }

    private void endWait() {
        if (placed != null) player.compensatedWorld.refusedPlacement(placed, placedSequence);
        placed = null;
    }

    private boolean mayDigOn() {
        return clicked != null && (delay > 0 || clicked.equals(digTarget));
    }

    /** The client ended a tick. Its one swing without a click or a dig, a tick after the last held one, is a held dig's. */
    public void tickEnded() {
        endWait();
        if (tickDug) held = true;
        else if (tickClicked || !tickSwung) held = false;
        else if (held && !tickUsed && delay > 0) delay--;
        clicked = null;
        unexplained = tickUsed = tickDug = tickSwung = tickClicked = false;
    }
}
