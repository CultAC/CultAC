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
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;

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
        swings = 0;
    }

    private boolean flagAction() {
        return InventoryActions.reportedTogether(this)
                ? flag(InventoryActions.V.write(verbose(), InventoryActions.ACTION_SWING))
                : flag();
    }

    private int swings;
    private boolean mainHand;

    @Override
    public void onDecodedPacketReceive(PacketReceiveEvent event) {
        if (event.getPacket() instanceof ServerboundSwing swing) {
            // ClientPacketListener#handleAnimate swings whatever screen is open.
            if (player.serverSwingEcho.isEcho()) return;
            boolean main = swing.hand() == Hand.MAIN_HAND;
            if (swings > 0) {
                // ResultSlot#onTake can drop one glass bottle per input before the single click arrives.
                if (main && mainHand && swings < 4 && player.getInventory().hasHoneyResult()) {
                    swings++;
                    return;
                }
                while (swings > 0) {
                    swings--;
                    flagAction();
                }
            }
            if (player.openWindow.mustBeOpen()) {
                swings = 1;
                mainHand = main;
            }
        } else if (swings > 0 && !LegacyPacketEventSemantics.isAsync(event)) {
            int count = swings;
            swings = 0;
            if (event.getPacket() instanceof InventoryClick click && isDropClick(click, count)) return;
            for (int i = 0; i < count; i++) flagAction();
        }
    }

    private boolean isDropClick(InventoryClick click, int count) {
        if (click.slot() == 0 && (click.clickType() == WindowClickType.PICKUP
                || click.clickType() == WindowClickType.QUICK_MOVE
                || click.clickType() == WindowClickType.SWAP) && player.getInventory().hasHoneyResult()) {
            int drops = player.getInventory().honeyResultDrops(click);
            if (drops > 0) return mainHand && count == drops;
        }
        if (count != 1) return false;
        return switch (click.clickType()) {
            case PICKUP -> click.slot() == -999;
            case QUICK_MOVE -> click.slot() == -999 || player.getInventory().clickMayDropFromResultSlot(click);
            case SWAP -> mainHand && player.getInventory().clickDropsDisplacedStack(click);
            case THROW -> true;
            default -> false;
        };
    }
}
