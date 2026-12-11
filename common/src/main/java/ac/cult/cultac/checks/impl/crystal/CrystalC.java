package ac.cult.cultac.checks.impl.crystal;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.storage.verbose.Verbose;

/** The end crystal attacks MultiInteractA leaves out: a use on another end crystal after attacking one in a tick. */
@CheckData(
        name = "CrystalC",
        stableKey = "cult.crystal.attack_and_interact_other",
        description = "Attacked an end crystal and interacted with another end crystal in the same tick",
        experimental = true)
public class CrystalC extends Check implements CheckListener {
    private static final Verbose V = Verbose.of("attacked={sint}, entity={sint}");

    public CrystalC(CultPlayer player) {
        super(player);
    }

    public void onInteractAfterAttack(PacketReceiveEvent event, int attacked, int entity) {
        if (flag(V.write(verbose()).sint(attacked).sint(entity)) && shouldModifyPackets()) {
            event.setCancelled(true);
            player.onPacketCancel();
        }
    }
}
