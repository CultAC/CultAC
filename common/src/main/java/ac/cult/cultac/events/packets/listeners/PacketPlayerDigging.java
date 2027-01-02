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
import ac.cult.cultac.utils.data.PacketStateData;
import ac.cult.cultac.utils.nmsutil.RiptideUtil;

public class PacketPlayerDigging {
    // LOW
    @CultPacketHandler
    public void onUseItem(PacketReceiveEvent<ServerboundUseItem> event, CultPlayer player, ServerboundUseItem packet) {
        player.getInventory().settleHeldSlotEcho();
        Hand hand = packet.hand();
        SimItemStack item = player.getInventory().getHandItem(hand);
        if (RiptideUtil.isTrident(item)
                && !item.nextDamageWillBreak()
                && (RiptideUtil.getRiptideLevel(item) <= 0
                        || RiptideUtil.inWaterOrRain(player).determineOptimistically())) {
            RiptideUtil.useTrident(player, hand, item);
        } else {
            RiptideUtil.clearTrackedUse(player);
        }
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

    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        // A screen or a teleport ends a dig and a use outside the tick, before the client sends its slot.
        // MultiPlayerGameMode#releaseUsingItem sends the slot first.
        boolean mayPrecedeSlot = packet.action() == PlayerAction.ABORT_DESTROY_BLOCK
                || packet.action() == PlayerAction.CANCEL_USE_ITEM
                || packet.action() == PlayerAction.RELEASE_USE_ITEM && releaseMayBeCancel(player);
        if (!mayPrecedeSlot) player.getInventory().settleHeldSlotEcho();
        if (packet.action() == PlayerAction.RELEASE_USE_ITEM) {
            PacketStateData state = player.packetStateData;
            Hand hand = state.riptideUseHand;
            SimItemStack item = hand == null ? null : player.getInventory().getHandItem(hand);
            int held = RiptideUtil.releaseLevel(item);
            int used = held;
            if (hand == Hand.MAIN_HAND
                    && state.riptideSelectClientTick == state.acceptedClientTick
                    && player.getClientVersion().isOlderThan(ClientVersion.V_1_21_5)) {
                SimItemStack before = RiptideUtil.hotbarItem(player, state.riptideSlotBeforeSelect);
                SimItemStack first = RiptideUtil.hotbarItem(player, state.riptideFirstSelectSlot);
                held = RiptideUtil.releaseLevel(RiptideUtil.isTrident(first) ? first : before);
                used = RiptideUtil.releaseLevel(RiptideUtil.isTrident(before) ? before : first);
            }
            int j = Math.max(held, used);
            int other = Math.min(held, used);

            if (j > 0 && RiptideUtil.isValidRiptideRelease(player, hand)) {
                // TridentItem#releaseUsing -> Player#startAutoSpinAttack(20, 8.0F, stack).
                player.riptideSpinDamage = true;
                // Entity#rideTick zeroes a passenger's delta before its tick, so its release pushes nothing.
                if (!player.compensatedEntities.getSelf().inVehicle()) {
                    state.riptideLevel = j;
                    state.riptideAlternativeLevel = other != j ? other : 0;
                    state.riptideReleaseCertain =
                            other > 0
                                    && !releaseMayBeCancel(player)
                                    && RiptideUtil.isCertainlyCharged(player)
                                    && RiptideUtil.isCertainRiptideRelease(player);
                }
                player.riptideSpinAttackTicks = 20;
                player.riptideSpinCertain = state.riptideReleaseCertain;
            }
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

        PacketStateData state = player.packetStateData;
        state.lastSlotSelected = slotId;
        if (state.riptideUseHand != Hand.MAIN_HAND) return;
        if (player.isBedrockMovement()) {
            RiptideUtil.clearTrackedUse(player);
            return;
        }
        int tick = state.acceptedClientTick;
        if (state.riptideSelectClientTick != tick) {
            if (!RiptideUtil.isTrident(RiptideUtil.hotbarItem(player, state.riptideUseSlot))
                    && (tick > state.riptideSelectClientTick + 1
                            || !RiptideUtil.isTrident(RiptideUtil.hotbarItem(player, slotId)))) {
                RiptideUtil.clearTrackedUse(player);
                return;
            }
            state.riptideSlotBeforeSelect = state.riptideUseSlot;
            state.riptideFirstSelectSlot = slotId;
            state.riptideSelectClientTick = tick;
        }
        state.riptideUseSlot = slotId;
    }
}
