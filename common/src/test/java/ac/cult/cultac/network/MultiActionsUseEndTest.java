package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.multiactions.MultiActionsA;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsB;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Player#handleEntityEvent(9) ends the client's item use. The client may tick between the ping written ahead of it and
 * the one behind it, and attacks again in that tick.
 */
class MultiActionsUseEndTest {
    private static final Vec3 STANDING = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);

    @Test
    void anAttackOnceTheCompletionMayBeHandledIsNotFlagged() throws Exception {
        try (var f = eating()) {
            var check = f.player.checkManager.getCheck(MultiActionsA.class);
            f.player.sendTransaction();
            int ahead = f.player.lastTransactionSent.get();
            complete(f);
            attack(f, check);
            assertEquals(1, check.violations, "the completion can't have arrived");

            f.pongThrough(ahead);
            assertTrue(f.player.isClientUsingItem());
            attack(f, check);
            assertEquals(1, check.violations);

            f.pongThrough(f.player.lastTransactionSent.get());
            attack(f, check);
            assertEquals(1, check.violations);
        }
    }

    @Test
    void anAttackDuringTheNextUseIsFlagged() throws Exception {
        try (var f = eating()) {
            var check = f.player.checkManager.getCheck(MultiActionsA.class);
            complete(f);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND,
                    ItemUtil.modelItems().stack("minecraft:golden_apple", 1));
            f.useItem(Hand.OFF_HAND, f.player.xRot, f.player.yRot);
            f.tick(STANDING, true);
            assertTrue(f.player.isClientUsingItem());
            attack(f, check);
            assertEquals(1, check.violations);
        }
    }

    /** Minecraft#handleKeybinds attacks before it uses an item, and no packet is handled between the two. */
    @Test
    void anAttackInTheTickOfTheNextUseIsFlagged() throws Exception {
        try (var f = eating()) {
            var check = f.player.checkManager.getCheck(MultiActionsA.class);
            f.player.sendTransaction();
            int ahead = f.player.lastTransactionSent.get();
            complete(f);
            f.pongThrough(ahead);
            f.useItem(Hand.OFF_HAND, f.player.xRot, f.player.yRot);
            assertTrue(f.player.isClientUsingItem());
            attack(f, check);
            assertEquals(1, check.violations);
        }
    }

    /** Minecraft#continueAttack starts a dig after the tick's use_item, which may have started no use. */
    @Test
    void aDigAfterAUseItemOnceTheCompletionMayBeHandledIsNotFlagged() throws Exception {
        try (var f = eating()) {
            var check = f.player.checkManager.getCheck(MultiActionsB.class);
            f.player.sendTransaction();
            int ahead = f.player.lastTransactionSent.get();
            complete(f);
            dig(f, check);
            assertEquals(1, check.violations, "the completion can't have arrived");

            f.pongThrough(ahead);
            f.useItem(Hand.OFF_HAND, f.player.xRot, f.player.yRot);
            dig(f, check);
            assertEquals(1, check.violations);
        }
    }

    private static JavaTickFixture eating() throws Exception {
        var f = JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        f.player.setExperimentalChecks(true);
        f.place(STANDING, Vec3.ZERO);
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND,
                ItemUtil.modelItems().stack("minecraft:golden_apple", 2));
        f.useItem(Hand.OFF_HAND, f.player.xRot, f.player.yRot);
        f.tick(STANDING, true);
        assertTrue(f.player.isClientUsingItem());
        return f;
    }

    private static void complete(JavaTickFixture f) {
        var packet = new ClientboundEntityEvent(f.player.entityID, (byte) 9);
        var event = new PacketSendEvent<>(
                f.player.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_EVENT, packet, false);
        f.player.packetEntityReplication.onEntityEvent(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static void dig(JavaTickFixture f, MultiActionsB check) {
        check.onBlockBreak(new BlockBreak(
                f.player, BlockPos.ZERO, Direction.UP, 1, PlayerAction.START_DESTROY_BLOCK, 1, 0));
    }

    private static void attack(JavaTickFixture f, MultiActionsA check) {
        var packet = new ServerboundInteract(100, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        check.onInteractEntity(f.event(ServerboundPackets.INTERACT, packet), f.player, packet);
    }
}
