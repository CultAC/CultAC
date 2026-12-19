package ac.cult.cultac.events.packets.listeners;

import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.modprobe.ModProbe;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundRenameItem;

/** Keeps a client's answers to {@link ModProbe} from the server and from the checks. */
public final class ModProbeListener {
    @CultPacketHandler
    public void onRenameItem(
            PacketReceiveEvent<ServerboundRenameItem> event, CultPlayer player, ServerboundRenameItem packet) {
        if (!player.isObserveOnly() && player.modProbe.onRename(packet.name())) event.setCancelled(true);
    }
}
