package ac.cult.cultac.checks.impl.crash;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.RunsInLobby;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCommandSuggestion;
import ac.grim.grimac.api.storage.verbose.Verbose;

@CheckData(
        name = "CrashH",
        stableKey = "cult.crash.invalid_tab_complete",
        description = "Sent a tab complete request with invalid or excessive length")
@RunsInLobby
public class CrashH extends Check implements CheckListener {
    private static final Verbose V = Verbose.of("[(length)|(invalid)] length={sint}");

    public CrashH(CultPlayer player) {
        super(player);
    }

    @CultPacketHandler
    public void onCommandSuggestion(
            PacketReceiveEvent<ServerboundCommandSuggestion> event,
            CultPlayer player,
            ServerboundCommandSuggestion packet) {
        String text = packet.command();
        final int length = text.length();
        // general length limit; a lobby server's game mode and operator level are not tracked
        if (length > (player.inLobby() || player.canUseGameMasterBlocks() ? 32500 : 256)) {
            if (shouldModifyPackets()) {
                event.setCancelled(true);
                player.onPacketCancel();
            }
            flag(V.write(verbose()).bool(true).sint(length));
            return;
        }
        // paper's patch
        final int index;
        if (length > 64 && ((index = text.indexOf(' ')) == -1 || index >= 64)) {
            if (shouldModifyPackets()) {
                event.setCancelled(true);
                player.onPacketCancel();
            }
            flag(V.write(verbose()).bool(false).sint(length));
        }
    }
}
