package ac.cult.cultac.checks.impl.multiactions;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.FormerName;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.inventory.InventoryClick;

@CheckData(
        name = "InventoryJ",
        formerNames = @FormerName(name = "MultiActionsR", until = 2),
        stableKey = "cult.multiactions.inventory_portal",
        description = "Clicking in inventory while in a nether portal",
        experimental = true)
public class MultiActionsR extends Check implements CheckListener {
    public MultiActionsR(CultPlayer player) {
        super(player);
    }

    @CultPacketHandler
    public void onAction(PacketReceiveEvent<InventoryClick> event, CultPlayer player, InventoryClick packet) {
        boolean portalClosedScreen = player.isBedrockMovement()
                ? player.intersectedWithNetherPortal
                : player.localPortalProcess.closedScreen() && !openedSinceLastTick(packet);
        if (portalClosedScreen && player.openWindow.mustBeOpen() && flag() && shouldModifyPackets()) {
            event.setCancelled(true);
            player.onPacketCancel();
            player.closeInventorySafely();
        }
    }

    /**
     * LocalPlayer#aiStep closes only a screen that is open as it runs. ClientPacketListener#handleOpenScreen sets one
     * between two ticks, where a click reaches it first; the player's own inventory opens inside a tick, ahead of aiStep.
     */
    private boolean openedSinceLastTick(InventoryClick packet) {
        return packet.windowId() != 0 && player.openWindow.getLocalPlayerTicksOpen() == 0;
    }
}
