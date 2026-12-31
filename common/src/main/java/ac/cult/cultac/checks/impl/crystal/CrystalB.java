package ac.cult.cultac.checks.impl.crystal;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;

/** The end crystal attacks PacketOrderJ leaves out: a use after attacking an end crystal without interacting. */
@CheckData(
        name = "CrystalB",
        stableKey = "cult.crystal.attack_use_without_interaction",
        description = "Sent use item after attacking an end crystal without the expected interaction packet",
        experimental = true)
public class CrystalB extends Check implements CheckListener {
    public CrystalB(CultPlayer player) {
        super(player);
    }

    public void onUseAfterAttack(PacketReceiveEvent event) {
        if (flag() && shouldModifyPackets()) {
            event.setCancelled(true);
            player.onPacketCancel();
        }
    }
}
