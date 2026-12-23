package ac.cult.cultac.checks.impl.breaking;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.impl.verbose.VerboseCodecs;
import ac.cult.cultac.checks.type.BlockBreakListener;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseTags;

@CheckData(
        name = "PositionBreakB",
        stableKey = "cult.breaking.position_break_b",
        description = "Cancelled block breaking with an invalid block face")
public class PositionBreakB extends Check implements BlockBreakListener {
    private static final Verbose V = Verbose.of("lastFace={face}, action={digging}");

    private Direction lastFace;

    public PositionBreakB(CultPlayer player) {
        super(player);
    }

    @Override
    protected void onResume() {
        lastFace = null;
    }

    public void onBlockBreak(BlockBreak blockBreak) {
        onDig(blockBreak.action, blockBreak.face);
    }

    /** A dig another check cancelled ahead of {@link #onBlockBreak}: the client sent it all the same. */
    public void onEarlyCancel(Object packet) {
        if (!(packet instanceof ServerboundPlayerAction dig)) return;
        PlayerAction action = dig.action();
        if (action == PlayerAction.START_DESTROY_BLOCK
                || action == PlayerAction.STOP_DESTROY_BLOCK
                || action == PlayerAction.ABORT_DESTROY_BLOCK) onDig(action, dig.direction());
    }

    private void onDig(PlayerAction action, Direction face) {
        if (action == PlayerAction.START_DESTROY_BLOCK) {
            if (face == lastFace) {
                lastFace = null;
            }
        }

        if (lastFace != null) {
            flag(V.write(verbose()).uint(VerboseTags.enumId(lastFace)).uint(VerboseCodecs.digging(action)));
        }

        if (action == PlayerAction.ABORT_DESTROY_BLOCK) {
            lastFace = face == Direction.DOWN ? null : face;
        }
    }
}
