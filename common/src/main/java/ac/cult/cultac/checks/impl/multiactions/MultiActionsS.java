package ac.cult.cultac.checks.impl.multiactions;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.FormerName;
import ac.cult.cultac.checks.type.DecodedPacketReceiveListener;
import ac.cult.cultac.checks.type.LegacyPacketEventSemantics;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.*;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.inventory.InventoryClick;

@CheckData(
        name = "InventoryL",
        formerNames = {@FormerName(name = "MultiActionsS", until = 2), @FormerName(name = "InventoryD", until = 4)},
        stableKey = "cult.multiactions.inventory_swing",
        description = "Swinging in an inventory",
        experimental = true)
public class MultiActionsS extends Check implements DecodedPacketReceiveListener {
    public MultiActionsS(CultPlayer player) {
        super(player);
    }

    @Override
    protected void onResume() {
        swing = null;
    }

    private boolean flagAction() {
        return InventoryActions.reportedTogether(this)
                ? flag(InventoryActions.V.write(verbose(), InventoryActions.ACTION_SWING))
                : flag();
    }

    private Hand swing;

    @Override
    public void onDecodedPacketReceive(PacketReceiveEvent event) {
        if (event.getPacket() instanceof ServerboundSwing packet) {
            // ClientPacketListener#handleAnimate swings whatever screen is open.
            if (player.serverSwingEcho.isEcho()) return;
            if (swing != null) flagAction();
            if (player.openWindow.mustBeOpen()) {
                swing = packet.hand();
                return;
            }
            if (player.openWindow.mustBeOpen() && flagAction() && shouldModifyPackets()) {
                event.setCancelled(true);
                player.onPacketCancel();
                player.closeInventorySafely();
            }
        } else if (swing != null && !LegacyPacketEventSemantics.isAsync(event)) {
            Hand hand = swing;
            swing = null;
            if (!(event.getPacket() instanceof InventoryClick click) || !isDropClick(click, hand)) flagAction();
        }
    }

    private boolean isDropClick(InventoryClick click, Hand hand) {
        return switch (click.clickType()) {
            case PICKUP -> click.slot() == -999;
            case QUICK_MOVE -> click.slot() == -999 || player.getInventory().clickMayDropFromResultSlot(click);
            case SWAP -> hand == Hand.MAIN_HAND && player.getInventory().clickDropsDisplacedStack(click);
            case THROW -> true;
            default -> false;
        };
    }
}
