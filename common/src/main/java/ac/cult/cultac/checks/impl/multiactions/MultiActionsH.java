package ac.cult.cultac.checks.impl.multiactions;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.FormerName;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaAutoJump;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;

@CheckData(
        name = "InventoryC",
        formerNames = @FormerName(name = "MultiActionsH", until = 2),
        stableKey = "cult.multiactions.inventory_move",
        description = "Moving while in an inventory")
public class MultiActionsH extends Check implements CheckListener, ClientTickEndListener {
    public MultiActionsH(CultPlayer player) {
        super(player);
    }

    private JavaAutoJump autoJump() {
        return player.checkManager.getListener(JavaAutoJump.class);
    }

    // The known input is what LocalPlayer#tick last sent, and it moves the player only in a tick that runs.
    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        if (player.localPlayerTicks()
                && player.openWindow.mustBeOpen()
                && autoJump().hasManualMovementInput()
                && flag()
                && shouldModifyPackets()) {
            player.closeInventorySafely();
        }
    }
}
