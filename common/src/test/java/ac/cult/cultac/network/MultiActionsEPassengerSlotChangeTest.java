package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.ItemUseTestSupport.use;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsE;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A passenger's Entity#rideTick runs LivingEntity#tick before LocalPlayer sends its Rot, and
 * LivingEntity#updatingUsingItem there stops a main-hand use once the selected slot holds another item.
 */
class MultiActionsEPassengerSlotChangeTest {
    private static final int VEHICLE = 100;
    private static final int BOW_SLOT = 3;
    private static final int SWORD_SLOT = 0;
    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);

    @Test
    void anOffhandPlaceSwingAfterSwitchingFromADrawnBowWhileRidingIsNotFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            ride(f);
            hotbar(f, SWORD_SLOT, "minecraft:diamond_sword");
            hotbar(f, BOW_SLOT, "minecraft:bow");
            f.player.getInventory().inventory.getInventoryStorage()
                    .setItem(Inventory.ITEMS_START + 19, item("minecraft:arrow", 18));
            f.player.getInventory().inventory.getInventoryStorage()
                    .setItem(Inventory.SLOT_OFFHAND, item("minecraft:cobblestone", 17));
            f.player.getInventory().selectHotbarSlot(BOW_SLOT);

            use(f.player, Hand.MAIN_HAND, 83);
            assertTrue(f.player.isClientUsingItem(), "the bow use did not start");
            for (int tick = 0; tick < 60; tick++) turn(f);

            f.player.getInventory().selectHotbarSlot(SWORD_SLOT);
            use(f.player, Hand.MAIN_HAND, 85);
            var check = f.player.checkManager.getCheck(MultiActionsE.class);
            swing(f, check, Hand.OFF_HAND);
            assertEquals(0, check.violations);
        }
    }

    @Test
    void aSwingWhileDrawingABowWhileRidingIsFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            ride(f);
            for (int slot = 0; slot < 9; slot++) hotbar(f, slot, "minecraft:bow");
            f.player.getInventory().inventory.getInventoryStorage()
                    .setItem(Inventory.ITEMS_START + 19, item("minecraft:arrow", 18));
            f.player.getInventory().selectHotbarSlot(BOW_SLOT);

            use(f.player, Hand.MAIN_HAND, 83);
            for (int tick = 0; tick < 3; tick++) turn(f);

            var check = f.player.checkManager.getCheck(MultiActionsE.class);
            swing(f, check, Hand.MAIN_HAND);
            assertEquals(1, check.violations);
        }
    }

    private static void ride(JavaTickFixture f) {
        f.place(STANDING, Vec3.ZERO);
        f.player.gamemode = GameMode.SURVIVAL;
        f.player.setExperimentalChecks(true);
        f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.ARMOR_STAND, STANDING, 0, 0, 0);
        var packet = new ClientboundSetPassengers(VEHICLE, List.of(f.player.entityID));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        turn(f);
    }

    private static void hotbar(JavaTickFixture f, int slot, String item) {
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.HOTBAR_OFFSET + slot, item(item, 1));
    }

    private static SimItemStack item(String item, int count) {
        return ItemUtil.modelItems().stack(item, count);
    }

    /** A passenger tick: Rot, then the tick end. */
    private static void turn(JavaTickFixture f) {
        var packet = new ServerboundMovePlayer(0, 0, 0, 0, 0, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
    }

    private static void swing(JavaTickFixture f, MultiActionsE check, Hand hand) {
        var packet = new ServerboundSwing(hand, SwingKind.SWING);
        check.onSwing(
                new PacketReceiveEvent<>(f.player.user, ConnectionPhase.PLAY, ServerboundPackets.SWING, packet),
                f.player,
                packet);
    }
}
