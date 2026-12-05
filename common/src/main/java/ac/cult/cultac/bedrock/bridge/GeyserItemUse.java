package ac.cult.cultac.bedrock.bridge;

import ac.cult.cultac.checks.impl.visibility.BedrockPlaceVisibility;
import ac.cult.cultac.events.packets.blockplace.PlaceHandler;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.ItemUseTransaction;
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket;
import org.geysermc.geyser.session.GeyserSession;
import org.geysermc.geyser.session.cache.WorldCache;
import org.geysermc.geyser.util.BlockUtils;

final class GeyserItemUse {
    private GeyserItemUse() {}

    static int sequence(GeyserSession session) {
        try {
            var field = WorldCache.class.getDeclaredField("currentSequence");
            field.setAccessible(true);
            return field.getInt(session.getWorldCache());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Unsupported Geyser prediction sequence", failure);
        }
    }

    private static final Direction[] FACES = Direction.values();

    static boolean allow(GeyserSession session, CultPlayer player, InventoryTransactionPacket packet) {
        if (packet.getTransactionType() != InventoryTransactionType.ITEM_USE) return true;
        boolean onBlock = packet.getActionType() == 0;
        if (!onBlock && packet.getActionType() != 1) return true;
        boolean withheld =
                onBlock && !player.isObserveOnly() && player.getSetbackTeleportUtil().withholdsClientActions();
        // ServerGamePacketListenerImpl#checkLimit returns from a use past the ninth of its window without an
        // acknowledgement; a use on a block with a bucket or a water plant is followed by a use_item.
        if (!withheld
                && !(onBlock && dropsHiddenUse(session, player, packet))
                && (player.isObserveOnly()
                        || !player.blockActionReconciler.serverLimitsBridgeUses(
                                onBlock && usesOnWater(player) ? 2 : 1))) return true;
        if (!onBlock) return false;
        var position = packet.getBlockPosition();
        BlockUtils.restoreCorrectBlock(session, position, packet.getHotbarSlot());
        if (packet.getBlockFace() >= 0 && packet.getBlockFace() < FACES.length) {
            var face = FACES[packet.getBlockFace()];
            BlockUtils.restoreCorrectBlock(
                    session, position.add(face.getModX(), face.getModY(), face.getModZ()), packet.getHotbarSlot());
        }
        return false;
    }

    // Hands a use on a block to BedrockPlaceVisibility before Geyser translates it; true when it must be dropped.
    private static boolean dropsHiddenUse(GeyserSession session, CultPlayer player, InventoryTransactionPacket packet) {
        var position = packet.getBlockPosition();
        if (position == null) return false;
        var click = packet.getClickPosition();
        Vec3 point = click != null
                        && Float.isFinite(click.getX())
                        && Float.isFinite(click.getY())
                        && Float.isFinite(click.getZ())
                ? new Vec3(click.getX(), click.getY(), click.getZ())
                : null;
        boolean playerInput = packet.getTriggerType() == ItemUseTransaction.TriggerType.PLAYER_INPUT;
        return player.checkManager
                .getCheck(BedrockPlaceVisibility.class)
                .dropsUse(
                        GeyserBedrockBridgeRuntime.worldBlock(session, position),
                        packet.getBlockFace(),
                        point,
                        playerInput);
    }

    static void observe(
            GeyserSession session, CultPlayer player, InventoryTransactionPacket packet, int previousSequence) {
        switch (packet.getTransactionType()) {
            case ITEM_RELEASE -> {
                if (packet.getActionType() == 0) player.actionManager.releaseItem();
            }
            case ITEM_USE_ON_ENTITY -> GeyserEntityInteractions.observe(session, player, packet);
            case ITEM_USE -> {
                int sequence = sequence(session);
                player.blockActionReconciler.bridgeUsesWritten(sequence - previousSequence);
                if (sequence == previousSequence && packet.getActionType() != 0) return;
                player.lastBlockPlaceUseItem = System.currentTimeMillis();
                // A use on a block that the client reports as failed changed nothing on the client. What the server
                // makes of it reaches the client with the server's update.
                boolean failedUseOn = packet.getActionType() == 0
                        && packet.getClientInteractPrediction() != ItemUseTransaction.PredictedResult.SUCCESS;
                if (!failedUseOn
                        && packet.getActionType() == 0
                        && packet.getBlockFace() >= 0
                        && packet.getBlockFace() < FACES.length) {
                    var pos = packet.getBlockPosition();
                    var cursor = packet.getClickPosition();
                    player.compensatedWorld.advanceClientPredictionSequence(sequence);
                    var worldPos = GeyserBedrockBridgeRuntime.worldBlock(session, pos);
                    PlaceHandler.handleQueuedUseItemOn(
                            player,
                            new ServerboundUseItemOn(
                                    Hand.MAIN_HAND,
                                    new BlockPos(worldPos.getX(), worldPos.getY(), worldPos.getZ()),
                                    FACES[packet.getBlockFace()],
                                    new Vec3d(cursor.getX(), cursor.getY(), cursor.getZ()),
                                    false,
                                    false,
                                    sequence));
                }
                if (packet.getActionType() == 1 || sequence - previousSequence > 1) {
                    float yaw = session.getPlayerEntity().getJavaYaw();
                    float pitch = session.getPlayerEntity().getPitch();
                    // Native equipment and active item use have their own observers below.
                    // Only the raycast block actions formerly handled by UseItemHandler
                    // belong in the host block-action runtime (buckets and water plants).
                    if (!failedUseOn && usesOnWater(player)) {
                        player.compensatedWorld.advanceClientPredictionSequence(sequence);
                        PlaceHandler.handleQueuedUseItem(
                                player, new ServerboundUseItem(Hand.MAIN_HAND, sequence, yaw, pitch));
                    }
                    player.actionManager.useItem(Hand.MAIN_HAND);
                    player.getInventory().useItem(Hand.MAIN_HAND, yaw, pitch);
                }
            }
            default -> {}
        }
    }

    // Whether the held item's use_item writes blocks: BucketItem and PlaceOnWaterBlockItem ray-trace their own target.
    private static boolean usesOnWater(CultPlayer player) {
        var held = player.getInventory().getHandItem(Hand.MAIN_HAND);
        if (held.isEmpty()) return false;
        var hierarchy = List.of(held.definition().bindings().get("classHierarchy").split(","));
        return hierarchy.contains("net.minecraft.world.item.BucketItem")
                || hierarchy.contains("net.minecraft.world.item.PlaceOnWaterBlockItem");
    }
}
