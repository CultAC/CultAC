package ac.cult.cultac.events.packets.listeners;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.nmsutil.RiptideUtil;
import java.util.ArrayList;
import java.util.List;

public class PacketPlayerDigging {
    // LOW
    @CultPacketHandler
    public void onUseItem(PacketReceiveEvent<ServerboundUseItem> event, CultPlayer player, ServerboundUseItem packet) {
        Hand hand = packet.hand();
        SimItemStack item = player.getInventory().getHandItem(hand);
        if (chargesRiptide(player, item)) {
            RiptideUtil.startTrackedUse(player, hand);
        } else if (player.usesModernJavaItemUse() || hand == player.packetStateData.riptideUseHand) {
            // Minecraft#handleKeybinds runs Minecraft#startUseItem only while LocalPlayer#isUsingItem is false, so a
            // Java UseItem of either hand that starts no trident use proves the client runs no use.
            RiptideUtil.clearTrackedUse(player);
        }
    }

    /**
     * Whether a use of {@code item} may end in a riptide release. LivingEntity#updatingUsingItem keeps a Java use and
     * its timer across a switch to another stack of the same item, so any trident use can release a riptide one.
     */
    private static boolean chargesRiptide(CultPlayer player, SimItemStack item) {
        return player.usesModernJavaItemUse()
                ? item != null && item.getItem() == ItemTypes.TRIDENT
                : RiptideUtil.getRiptideLevel(item) > 0;
    }

    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        if (packet.action() == PlayerAction.RELEASE_USE_ITEM) {
            // Runs before ActionManager ends the use, so ClientItemUseState still holds the stacks it bound.
            if (player.usesModernJavaItemUse()) releaseJavaUse(player, releaseMayBeCancel(player));
            else releaseTrackedHand(player);
            RiptideUtil.clearTrackedUse(player);
        } else if (packet.action() == PlayerAction.CANCEL_USE_ITEM) {
            // Player#cancelUsingItem stops the use without ItemStack#releaseUsing, so a charged trident does not spin.
            RiptideUtil.clearTrackedUse(player);
        }

        // Cancellation prevents post-flying checks but not movement prediction or resync.
        PlayerAction action = packet.action();
        if (action == PlayerAction.START_DESTROY_BLOCK
                || action == PlayerAction.STOP_DESTROY_BLOCK
                || action == PlayerAction.ABORT_DESTROY_BLOCK) {
            BlockPos blockPosition = packet.position();
            // Minecraft#startAttack and continueAttack dig the block the ClientLevel holds.
            BlockBreak blockBreak = new BlockBreak(
                    player,
                    blockPosition,
                    packet.direction(),
                    packet.direction().ordinal(),
                    action,
                    packet.sequence(),
                    player.compensatedWorld.clientLevelStateAt(blockPosition));

            player.checkManager.onBlockBreak(blockBreak);

            if (blockBreak.isCancelled()) {
                event.setCancelled(true);
                player.onPacketCancel();
                return;
            }

            player.checkManager.queuePostFlyingBlockBreak(blockBreak);
        }
    }

    @CultPacketHandler
    public void onSetCarriedItem(
            PacketReceiveEvent<ServerboundSetCarriedItem> event, CultPlayer player, ServerboundSetCarriedItem packet) {
        selectHotbarSlot(player, packet.slot());
    }

    public static void selectHotbarSlot(CultPlayer player, int slotId) {
        // Stop people from spamming the server with out of bounds exceptions
        if (slotId > 8 || slotId < 0) return;

        player.packetStateData.lastSlotSelected = slotId;
        // ServerGamePacketListenerImpl#handleSetCarriedItem stops only the server's use. A Java client keeps its use
        // and charge until that stop reaches it, and ClientItemUseState decides what a release in between releases.
        if (!player.usesModernJavaItemUse() && player.packetStateData.riptideUseHand != Hand.OFF_HAND) {
            RiptideUtil.clearTrackedUse(player);
        }
    }

    /**
     * TridentItem#releaseUsing on each stack LivingEntity#releaseUsingItem may release. It spins only after ten ticks
     * of use, in water or rain, with a riptide trident whose next damage leaves it intact. The release is invalid only
     * when every stack it may release is a riptide trident that cannot spin for its charge or surroundings. A release
     * that {@code mayBeCancel} may also have run no ItemStack#releaseUsing at all, which spins nothing and is never
     * invalid.
     */
    private static void releaseJavaUse(CultPlayer player, boolean mayBeCancel) {
        var inventory = player.getInventory();
        List<ClientItemUseState.Release> releases = player.clientItemUse.releases(
                player.getClientVersion(),
                orEmpty(inventory.getHandItem(Hand.MAIN_HAND)),
                orEmpty(inventory.getHandItem(Hand.OFF_HAND)));
        List<Integer> levels = new ArrayList<>(1);
        boolean mayNotSpin = mayBeCancel;
        boolean certainlyInvalid = !releases.isEmpty() && !mayBeCancel;
        for (var release : releases) {
            int level = RiptideUtil.getRiptideLevel(release.stack());
            boolean valid = RiptideUtil.isValidRiptideRelease(player, release.hand());
            if (level > 0 && valid && !release.stack().nextDamageWillBreak()) {
                if (!levels.contains(level)) levels.add(level);
                continue;
            }
            mayNotSpin = true;
            if (level <= 0 || valid) certainlyInvalid = false;
        }
        if (!levels.isEmpty()) spin(player, levels, mayNotSpin);
        else if (certainlyInvalid) rejectRelease(player);
    }

    /**
     * From 26.4 Minecraft#pauseGame ends a use with LocalPlayer#cancelUsingItem, which sends CANCEL_USE_ITEM and runs
     * no ItemStack#releaseUsing. A wire before 26.4 has no such action and carries it as RELEASE_USE_ITEM, so there a
     * 26.4 client's release is either one.
     */
    private static boolean releaseMayBeCancel(CultPlayer player) {
        ProtocolVersion wire = player.user.getCultConnection().getObservedProtocol();
        return wire != null
                && !wire.atLeast(ProtocolVersion.V26_4)
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_4);
    }

    /** The release the Bedrock bridge models: the riptide trident the tracked hand holds now. */
    private static void releaseTrackedHand(CultPlayer player) {
        Hand hand = player.packetStateData.riptideUseHand;
        SimItemStack item = hand == null ? null : player.getInventory().getHandItem(hand);
        int level = RiptideUtil.getRiptideLevel(item);
        if (level > 0 && RiptideUtil.isValidRiptideRelease(player, hand)) spin(player, List.of(level), false);
        else if (level > 0) rejectRelease(player);
    }

    /** A release that spins at one of {@code levels}, or may also not spin. */
    private static void spin(CultPlayer player, List<Integer> levels, boolean mayNotSpin) {
        // TridentItem#releaseUsing -> Player#startAutoSpinAttack(20, 8.0F, stack).
        player.riptideSpinDamage = true;
        if (player.compensatedEntities.getSelf().inVehicle()) {
            // Entity#rideTick zeroes a passenger's delta before its tick and Entity#positionRider replaces the lift,
            // so a passenger's release only starts the spin.
            player.riptideSpinAttackTicks = 20;
            player.riptideSpinCertain = false;
            return;
        }
        player.packetStateData.riptideLevel = levels.getFirst();
        player.packetStateData.riptideAlternativeLevels = List.copyOf(levels.subList(1, levels.size()));
        player.packetStateData.riptideReleaseCertain = !mayNotSpin && RiptideUtil.isCertainRiptideRelease(player);
        player.riptideSpinAttackTicks = 20;
        player.riptideSpinCertain = player.packetStateData.riptideReleaseCertain;
    }

    private static void rejectRelease(CultPlayer player) {
        player.packetStateData.invalidRiptideRelease = true;
    }

    private static SimItemStack orEmpty(SimItemStack stack) {
        return stack == null ? SimItemStack.EMPTY : stack;
    }
}
