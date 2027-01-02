package ac.cult.cultac.checks.impl.crash;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.RunsInLobby;
import ac.cult.cultac.checks.RunsUnheld;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.packet.InventoryPackets.CreativeSlot;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;

@CheckData(
        name = "CrashB",
        stableKey = "cult.crash.creative_while_not_creative",
        description = "Sent creative mode inventory click packets while not in creative mode")
@RunsUnheld
@RunsInLobby(readsModel = true)
public class CrashB extends Check implements CheckListener {
    public CrashB(CultPlayer player) {
        super(player);
    }

    @CultPacketHandler
    public void onSetCreativeModeSlot(PacketReceiveEvent<CreativeSlot> event, CultPlayer player, CreativeSlot packet) {
        if (player.gamemode != GameMode.CREATIVE) {
            player.withholdHarmful(event);
            flag(); // Could be transaction split, no need to setback though
        }
    }
}
