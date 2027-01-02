package ac.cult.cultac.checks.impl.multiactions;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.packet.DecodedPacketReliability;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSpectatorAction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;

@CheckData(
        name = "MultiActionsA",
        stableKey = "cult.multiactions.attack_while_using",
        description = "Attacked while using an item",
        experimental = true)
public class MultiActionsA extends Check implements CheckListener {
    public MultiActionsA(CultPlayer player) {
        super(player);
    }

    @CultPacketHandler
    public void onInteractEntity(
            PacketReceiveEvent<ServerboundInteract> event, CultPlayer player, ServerboundInteract packet) {
        if (!DecodedPacketReliability.interactionFamilyReliable(
                player.getClientVersion(), player.getObservedProtocol())) return;
        if (packet.action() == InteractAction.ATTACK) {
            check(event);
        }
    }

    @CultPacketHandler
    public void onSpectatorAction(
            PacketReceiveEvent<ServerboundSpectatorAction> event,
            CultPlayer player,
            ServerboundSpectatorAction packet) {
        if (!DecodedPacketReliability.interactionFamilyReliable(
                player.getClientVersion(), player.getObservedProtocol())) return;
        check(event);
    }

    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        if (packet.action() == PlayerAction.STAB) {
            check(event);
        }
    }

    // Minecraft#handleKeybinds attacks before it uses an item, and a packet is handled between two ticks, so none ended
    // a use the client started in this one.
    private void check(PacketReceiveEvent event) {
        if (holdsUse(player)
                && (!player.clientItemUse.mayHaveStopped() || player.packetStateData.useItemsThisClientTick > 0)) {
            if (flag() && shouldModifyPackets()) {
                event.setCancelled(true);
                player.onPacketCancel();
            }
        }
    }

    static boolean isActivelyUsingItem(CultPlayer player) {
        return holdsUse(player) && !player.clientItemUse.mayHaveStopped();
    }

    // Limit the active item to the in-use hand's current slot.
    private static boolean holdsUse(CultPlayer player) {
        return player.isClientUsingItem()
                && (player.usesModernJavaItemUse()
                        || player.packetStateData.lastSlotSelected == player.packetStateData.getSlowedByUsingItemSlot()
                        || player.getClientItemUseHand() == Hand.OFF_HAND);
    }
}
