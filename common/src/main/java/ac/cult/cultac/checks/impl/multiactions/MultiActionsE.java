package ac.cult.cultac.checks.impl.multiactions;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.FormerName;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.inventory.InventoryClick;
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
    // An attack, stab, dig start or use on a block swings right after its packet, never for a dropped stack.
    private boolean actionSwing;
    // Main-hand swings during a use whose container click has not arrived.
    private int unclaimedSwings;

    public MultiActionsE(CultPlayer player) {
        super(player);
    }

    // A drop may have gone by unseen in this client tick.
    @Override
    protected void onResume() {
        dropping = true;
        useSwingHand = null;
        actionSwing = false;
        unclaimedSwings = 0;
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
        boolean actedBeforeSwing = actionSwing;
        actionSwing = false;
        boolean bundleDropSwing = !droppedBeforeSwing
                && !usedBeforeSwing
                && packet.hand() == Hand.MAIN_HAND
                && player.bundleDrops.takeDropSwing(player);

        if (!droppedBeforeSwing && !usedBeforeSwing && !bundleDropSwing && isActivelyUsingItem()) {
            // Before 26.3 LivingEntity#drop swings the main hand for each stack AbstractContainerMenu#doClick drops,
            // and the click is sent after it.
            if (packet.hand() == Hand.MAIN_HAND
                    && !actedBeforeSwing
                    && player.getClientVersion().isOlderThan(ClientVersion.V_26_3)) {
                unclaimedSwings++;
                return;
            }
            if (flag() && shouldModifyPackets()) {
                event.setCancelled(true);
                player.onPacketCancel();
            }
        }
    }

    /** MultiPlayerGameMode#handleContainerInput sends the click right after the swings of the stacks it drops. */
    @CultPacketHandler
    public void onContainerClick(PacketReceiveEvent<InventoryClick> event, CultPlayer player, InventoryClick packet) {
        if (unclaimedSwings > 0 && player.getInventory().dropsStack(packet)) unclaimedSwings--;
        flagUnclaimedSwings();
    }

    @CultPacketHandler
    public void onInteractEntity(
            PacketReceiveEvent<ServerboundInteract> event, CultPlayer player, ServerboundInteract packet) {
        flagUnclaimedSwings();
        actionSwing = packet.action() == InteractAction.ATTACK;
    }

    @CultPacketHandler
    public void onUseItemOn(
            PacketReceiveEvent<ServerboundUseItemOn> event, CultPlayer player, ServerboundUseItemOn packet) {
        flagUnclaimedSwings();
        actionSwing = true;
    }

    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        flagUnclaimedSwings();
        // 1.15+ Minecraft#handleKeybinds swings right after a successful drop.
        PlayerAction action = packet.action();
        actionSwing = action == PlayerAction.STAB || action == PlayerAction.START_DESTROY_BLOCK;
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
        endActions();
    }

    @CultPacketHandler("serverbound.client_tick_end")
    public void onClientTickEnd(PacketReceiveEvent<Opaque> event, CultPlayer player, Opaque packet) {
        endActions();
    }

    private void endActions() {
        flagUnclaimedSwings();
        dropping = false;
        useSwingHand = null;
        actionSwing = false;
    }

    private void flagUnclaimedSwings() {
        for (; unclaimedSwings > 0; unclaimedSwings--) flag();
    }

    private boolean isActivelyUsingItem() {
        return MultiActionsA.isActivelyUsingItem(player);
    }
}
