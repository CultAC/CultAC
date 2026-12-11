package ac.cult.cultac.checks.impl.crystal;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;

/** The end crystal attacks PacketOrderI leaves out: a place or use while digging after attacking an end crystal. */
@CheckData(
        name = "CrystalD",
        stableKey = "cult.crystal.attack_dig_and_use",
        description = "Placed or used an item while digging after attacking an end crystal in the same tick",
        experimental = true)
public class CrystalD extends Check implements CheckListener {
    public CrystalD(CultPlayer player) {
        super(player);
    }

    public void onUseWhileDigging(PacketReceiveEvent event) {
        if (flag() && shouldModifyPackets()) {
            event.setCancelled(true);
            player.onPacketCancel();
        }
    }
}
