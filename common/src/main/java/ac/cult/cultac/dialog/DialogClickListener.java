package ac.cult.cultac.dialog;

import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCustomClickAction;

/**
 * Hands clicks on CultAC's dialogs to {@link Dialogs} and keeps them from the server: a checked player's in their
 * listener order, and through {@link #onUncheckedClick} those of a connection CultAC keeps open without a player.
 */
public final class DialogClickListener {
    @CultPacketHandler
    public void onClick(
            PacketReceiveEvent<ServerboundCustomClickAction> event,
            CultPlayer player,
            ServerboundCustomClickAction click) {
        if (Dialogs.clicked(player.user, click)) event.setCancelled(true);
    }

    /** A connection-stage handler: runs for every connection, so it acts only where no player took the click. */
    public static void onUncheckedClick(
            PacketReceiveEvent<ServerboundCustomClickAction> event, ServerboundCustomClickAction click) {
        User user = event.getUser();
        if (event.isCancelled() || user == null || user.getCultPlayer() != null) return;
        if (Dialogs.clicked(user, click)) event.setCancelled(true);
    }
}
