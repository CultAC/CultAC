package ac.cult.cultac.checks.impl.visibility;

import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.checks.type.PostFlyingBlockBreakListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import it.unimi.dsi.fastutil.ints.IntArrayList;

@CheckData(
        name = "BreakVisibility",
        stableKey = "cult.break.visibility",
        description = "Broke a block through blocks or on an inaccessible face")
public final class BreakVisibility extends VisibilityCheck
        implements PostFlyingBlockBreakListener, ClientTickEndListener {
    private static final int MAX_EDGE_DIGS = 16;

    /** The sequences of digs only a look at an edge of the face explains, which the tick's movement reports. */
    private final IntArrayList edgeDigs = new IntArrayList();

    public BreakVisibility(CultPlayer player, ClientVisibilityProcessor visibility) {
        super(player, visibility);
    }

    @CultPacketHandler
    public void onDig(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        // ABORT releases attack or switches targets without a fresh hit on the old block.
        if (packet.action() != PlayerAction.START_DESTROY_BLOCK && packet.action() != PlayerAction.STOP_DESTROY_BLOCK)
            return;
        if (!visibility.blockFaceHidden(packet.position(), packet.direction())) return;
        if (!visibility.edgeVisible(packet.position(), packet.direction())) {
            reject(event, detail(packet.action(), packet.position(), packet.direction()));
            return;
        }
        if (edgeDigs.size() == MAX_EDGE_DIGS) edgeDigs.removeInt(0);
        edgeDigs.add(packet.sequence());
    }

    @Override
    public void onPostFlyingBlockBreak(BlockBreak blockBreak) {
        if (blockBreak.action == PlayerAction.ABORT_DESTROY_BLOCK || !edgeDigs.rem(blockBreak.sequence)) return;
        if (!visibility.looksAtEdge(blockBreak.position, blockBreak.face))
            flag(detail(blockBreak.action, blockBreak.position, blockBreak.face));
    }

    /** A dig another check cancels never comes to the look of its tick. */
    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        edgeDigs.clear();
    }

    @Override
    protected void onResume() {
        edgeDigs.clear();
    }

    private String detail(PlayerAction action, BlockPos position, Direction face) {
        return "action=" + action + ", " + block(position, face);
    }
}
