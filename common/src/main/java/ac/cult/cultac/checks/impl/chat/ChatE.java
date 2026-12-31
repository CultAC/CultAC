package ac.cult.cultac.checks.impl.chat;

import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.*;
import ac.grim.grimac.api.storage.verbose.Verbose;

@CheckData(name = "ChatE", stableKey = "cult.chat.inventory", description = "Chatting while inventory is open")
public class ChatE extends ChatMessageCheck {
    private static final Verbose V = Verbose.of("[message|command]={str}");

    public ChatE(CultPlayer player) {
        super(player);
    }

    @CultPacketHandler
    public void onChat(PacketReceiveEvent<ServerboundChat> event, CultPlayer player, ServerboundChat packet) {
        if (player.openWindow.mustBeOpen()
                && !matchesExemptMessage(packet.message())
                && flagRecording(
                        V.write(verbose()).bool(true).str(ChatText.message(packet.message())),
                        () -> ChatText.uploaded(packet.message(), false))
                && shouldModifyPackets()) {
            event.setCancelled(true);
            player.onPacketCancel();
        }
    }

    @CultPacketHandler
    public void onCommand(
            PacketReceiveEvent<ServerboundChatCommand> event, CultPlayer player, ServerboundChatCommand packet) {
        if (player.openWindow.mustBeOpen()
                && !player.openWindow.mayShowBookDialog()
                && !player.openWindow.mayShowServerDialog()
                && !matchesExemptCommand(packet.command())
                && flagRecording(
                        V.write(verbose()).bool(false).str(ChatText.command(packet.command())),
                        () -> ChatText.uploaded(packet.command(), true))
                && shouldModifyPackets()) {
            event.setCancelled(true);
            player.onPacketCancel();
        }
    }

    @CultPacketHandler
    public void onSignedCommand(
            PacketReceiveEvent<ServerboundChatCommandSigned> event,
            CultPlayer player,
            ServerboundChatCommandSigned packet) {
        if (player.openWindow.mustBeOpen()
                && !matchesExemptCommand(packet.command())
                && flagRecording(
                        V.write(verbose()).bool(false).str(ChatText.command(packet.command())),
                        () -> ChatText.uploaded(packet.command(), true))
                && shouldModifyPackets()) {
            event.setCancelled(true);
            player.onPacketCancel();
        }
    }
}
