package ac.cult.cultac.checks.impl.crash;

import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.RunsInLobby;
import ac.cult.cultac.checks.RunsUnheld;
import ac.cult.cultac.checks.type.BlockBreakListener;
import ac.cult.cultac.checks.type.BlockPlaceCheck;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;

@CheckData(name = "CrashG", stableKey = "cult.crash.negative_sequence", description = "Sent negative sequence id")
@RunsUnheld
@RunsInLobby
public class CrashG extends BlockPlaceCheck implements BlockBreakListener {
    public CrashG(CultPlayer player) {
        super(player);
    }

    @CultPacketHandler
    public void onUseItem(
            final PacketReceiveEvent<ServerboundUseItem> event, CultPlayer player, ServerboundUseItem packet) {
        rejectNegative(event, packet.sequence());
    }

    /** Drops a use or dig whose sequence the server's own handler throws on. */
    public void rejectNegative(PacketReceiveEvent<?> event, int sequence) {
        if (sequence >= 0) return;
        flag();
        player.withholdHarmful(event);
    }

    /** {@link #onBlockPlace} judges a use-on; its correction withholds nothing where the server's checks are off. */
    @CultPacketHandler
    public void onUseItemOn(
            PacketReceiveEvent<ServerboundUseItemOn> event, CultPlayer player, ServerboundUseItemOn packet) {
        if (packet.sequence() < 0 && player.serverChecksOff()) player.withholdHarmful(event);
    }

    /** As {@link #onUseItemOn}, for a dig {@link #onBlockBreak} judges. */
    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        if (packet.sequence() < 0 && player.serverChecksOff()) player.withholdHarmful(event);
    }

    @Override
    public void onBlockBreak(BlockBreak blockBreak) {
        if (blockBreak.sequence < 0) {
            flag();
            blockBreak.cancel();
        }
    }

    @Override
    public void onBlockPlace(BlockPlace place) {
        if (place.sequence < 0) {
            flag();
            place.resync();
        }
    }
}
