package ac.cult.cultac.checks.impl.multiactions;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.FormerName;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import org.jetbrains.annotations.Nullable;

@CheckData(
        name = "MultiActionsC",
        formerNames = @FormerName(name = "MultiActionsE", until = 2),
        stableKey = "cult.multiactions.swing_while_using",
        description = "Swinging while using an item",
        experimental = true)
public class MultiActionsE extends Check implements CheckListener {
    private boolean dropping;
    private @Nullable Hand useSwingHand;

    public MultiActionsE(CultPlayer player) {
        super(player);
    }

    // A drop may have gone by unseen in this client tick.
    @Override
    protected void onResume() {
        dropping = true;
        useSwingHand = null;
    }

    @CultPacketHandler
    public void onSwing(PacketReceiveEvent<ServerboundSwing> event, CultPlayer player, ServerboundSwing packet) {
        // A swing sent while handling a self animate leaves the drop's and use's own swings pending.
        if (player.serverSwingEcho.isEcho()) return;
        // A drop exempts only the one swing that follows it.
        boolean droppedBeforeSwing = dropping;
        dropping = false;
        boolean usedBeforeSwing = packet.hand() == useSwingHand;
        useSwingHand = null;
        boolean bundleDropSwing = !droppedBeforeSwing
                && !usedBeforeSwing
                && packet.hand() == Hand.MAIN_HAND
                && player.bundleDrops.takeDropSwing(player);

        if (!droppedBeforeSwing && !usedBeforeSwing && !bundleDropSwing && isActivelyUsingItem()) {
            if (flag() && shouldModifyPackets()) {
                event.setCancelled(true);
                player.onPacketCancel();
            }
        }
    }

    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        // 1.15+ Minecraft#handleKeybinds swings right after a successful drop,
        // which is the only way to swing while using an item.
        PlayerAction action = packet.action();
        dropping = action == PlayerAction.DROP_ITEM || action == PlayerAction.DROP_ALL_ITEMS;
    }

    /**
     * Minecraft#startUseItem swings the used hand when MultiPlayerGameMode#useItem succeeds with a client-side swing,
     * as BundleItem#use does after Player#startUsingItem.
     */
    public void onPredictedUseSwing(Hand hand) {
        useSwingHand = hand;
    }

    // The drop or use and its swing are sent before the tick's movement packet and tick end.
    @CultPacketHandler
    public void onMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        dropping = false;
        useSwingHand = null;
    }

    @CultPacketHandler("serverbound.client_tick_end")
    public void onClientTickEnd(PacketReceiveEvent<Opaque> event, CultPlayer player, Opaque packet) {
        dropping = false;
        useSwingHand = null;
    }

    private boolean isActivelyUsingItem() {
        return MultiActionsA.isActivelyUsingItem(player);
    }
}
