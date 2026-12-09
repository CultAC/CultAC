package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.combat.ReachCheck;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The local player rides an armor stand that rides an item display, beside another player on the same stand: a bus
 * built from display entities. ClientPacketListener#handleMoveEntity moves the display, and its Entity#positionRider
 * seats only a direct passenger, so the stand and both its riders keep their seats until ClientLevel#tickPassenger
 * runs their Entity#rideTick. Minecraft#tick picks before ClientLevel#tickEntities, so an attack in the tick that
 * handles the display's move starts from the seat the last ride tick left.
 */
class NestedPassengerPickTest {
    private static final int DISPLAY = 100;
    private static final int STAND = 101;
    private static final int OTHER = 102;
    private static final Vec3 DISPLAY_AT = new Vec3(0.5, FLOOR_Y + 1.0, 0.5);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @Test
    void anAttackBeforeTheRideTickStartsFromTheLastSeat() throws Exception {
        try (var f = new JavaTickFixture()) {
            var entities = f.player.compensatedEntities;
            f.input(NONE);
            f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, -0.08 * 0.98F, 0));
            f.player.packetEntityReplication.addEntity(DISPLAY, EntityTypeIds.ITEM_DISPLAY, DISPLAY_AT, 0, 0, 0, -1);
            f.player.packetEntityReplication.addEntity(STAND, EntityTypeIds.ARMOR_STAND, DISPLAY_AT, 0, 0, 0, -1);
            f.addRemotePlayer(OTHER, DISPLAY_AT, GameMode.SURVIVAL);
            f.setPassengers(DISPLAY, List.of(STAND));
            f.setPassengers(STAND, List.of(f.player.entityID, OTHER));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(entities.getSelf().inVehicle());
            f.rideTick();
            Vec3 seat = entities.lastRideTickSeat();
            PacketEntity other = entities.getEntity(OTHER);
            double otherX = other.getPossibleMovementCollisionBoxes().minX;
            assertEquals(List.of(seat), ReachCheck.attackOrigins(f.player));

            f.pongThrough(moveDisplay(f, 1.0));
            assertEquals(List.of(seat), ReachCheck.attackOrigins(f.player), "the pick precedes the ride tick");
            assertEquals(otherX, other.getPossibleMovementCollisionBoxes().minX, 1.0E-9, "the other rider waits too");

            f.rideTick();
            Vec3 carried = new Vec3(seat.x + 1.0, seat.y, seat.z);
            List<Vec3> origins = ReachCheck.attackOrigins(f.player);
            assertEquals(1, origins.size(), "the ride tick leaves one seat: " + origins);
            assertEquals(carried.x, origins.get(0).x, 1.0E-9, "the ride tick carried the attacker");
            assertEquals(carried.y, origins.get(0).y, 1.0E-9);
            assertEquals(carried.z, origins.get(0).z, 1.0E-9);
            assertEquals(otherX + 1.0, other.getPossibleMovementCollisionBoxes().minX, 1.0E-9);
        }
    }

    /**
     * A target two blocks ahead of the seat: the look along +Z hits it until the ride tick carries the attacker three
     * blocks aside, and from then on the same look misses.
     */
    @Test
    void theLastSeatCountsOnlyUntilTheRideTick() throws Exception {
        try (var f = new JavaTickFixture()) {
            var entities = f.player.compensatedEntities;
            f.input(NONE);
            f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, -0.08 * 0.98F, 0));
            f.player.packetEntityReplication.addEntity(DISPLAY, EntityTypeIds.ITEM_DISPLAY, DISPLAY_AT, 0, 0, 0, -1);
            f.player.packetEntityReplication.addEntity(STAND, EntityTypeIds.ARMOR_STAND, DISPLAY_AT, 0, 0, 0, -1);
            f.setPassengers(DISPLAY, List.of(STAND));
            f.setPassengers(STAND, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;
            f.rideTick();
            Vec3 seat = entities.lastRideTickSeat();
            f.addRemotePlayer(OTHER, new Vec3(seat.x, seat.y, seat.z + 2.0), GameMode.SURVIVAL);
            f.pongThrough(f.player.lastTransactionSent.get());
            PlayerHitboxes hitboxes = f.player.checkManager.getCheck(PlayerHitboxes.class);

            attack(f);
            f.rideTick();
            assertEquals(0, hitboxes.violations, "the look hits the target ahead of the seat");

            f.pongThrough(moveDisplay(f, 3.0));
            attack(f);
            f.rideTick();
            assertEquals(0, hitboxes.violations, "the pick precedes the ride tick that carries the attacker");

            attack(f);
            f.rideTick();
            assertTrue(hitboxes.violations > 0, "after the ride tick the attacker no longer looks from the last seat");
        }
    }

    private static void attack(JavaTickFixture f) {
        var packet = new ServerboundInteract(OTHER, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        var event = new PacketReceiveEvent<>(f.player.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
        f.player.checkManager.getCheck(PlayerReach.class).onInteract(event, f.player, packet);
    }

    /** A move_entity of the display by {@code dx} blocks; its proof transaction. */
    private static int moveDisplay(JavaTickFixture f, double dx) {
        var packet = new ClientboundMoveEntity(
                DISPLAY,
                new EntityDelta.Linear((short) Math.round(dx * 4096), (short) 0, (short) 0),
                0.0F,
                0.0F,
                true,
                true,
                false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }
}
