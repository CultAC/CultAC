package ac.cult.cultac.checks.impl.packetorder;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.RejectedTickListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundContainerClose;
import ac.cult.cultac.utils.inventory.InventoryClick;

// LocalPlayer#closeContainer sends the close and clears the screen. Minecraft#handleKeybinds is the only place that
// constructs the player's InventoryScreen (CreativeModeInventoryScreen only swaps with an open one), and it runs in
// Minecraft#tick, which ends with ServerboundClientTickEndPacket from 1.21.2. Window clicks come only from an open
// AbstractContainerScreen's input handlers. So after its own close, a vanilla client sends no click in its inventory
// (window 0) before the next tick end, unless the server opened a screen in between. Idea credited to TotemGuard
// (Bram1903/TotemGuard, GPL-3.0-or-later) InventoryC, which flags a window 0 click after a close in the same tick.
@CheckData(
        name = "PacketOrderO",
        stableKey = "cult.packetorder.click_after_close",
        description = "Clicked in their inventory after closing it in the same tick",
        experimental = true)
public class PacketOrderO extends Check implements RejectedTickListener {
    private boolean closed;

    public PacketOrderO(final CultPlayer player) {
        super(player);
    }

    @CultPacketHandler
    public void onContainerClose(
            PacketReceiveEvent<ServerboundContainerClose> event, CultPlayer player, ServerboundContainerClose packet) {
        closed = true;
    }

    @CultPacketHandler
    public void onContainerClick(PacketReceiveEvent<InventoryClick> event, CultPlayer player, InventoryClick packet) {
        if (!closed
                || packet.windowId() != 0
                || player.serverOpenedInventoryThisTick
                || player.isBedrockMovement()
                || player.getClientVersion().isOlderThan(ClientVersion.V_1_21_2)) return;

        if (flag() && shouldModifyPackets()) {
            event.setCancelled(true);
            player.onPacketCancel();
        }
    }

    @CultPacketHandler("serverbound.client_tick_end")
    public void onClientTickEnd(PacketReceiveEvent<Opaque> event, CultPlayer player, Opaque packet) {
        closed = false;
    }

    /** Minecraft#handleKeybinds opens the inventory ahead of the movement and the tick end, whatever became of them. */
    @Override
    public void onRejectedTickMovement() {}

    @Override
    public void onRejectedTickEnd(boolean movementArrived) {
        closed = false;
    }
}
