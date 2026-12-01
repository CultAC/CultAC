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
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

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

    /**
     * An entity_position_sync farther than 64 blocks snaps the display, and ClientPacketListener#handleEntityPositionSync
     * runs positionRider on the player only when the display carries it directly: a rider of the stand keeps its seat.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSnappedDisplayLeavesItsNestedRiderOnTheLastSeat(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            var entities = f.player.compensatedEntities;
            f.input(NONE);
            f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, -0.08 * 0.98F, 0));
            f.player.packetEntityReplication.addEntity(DISPLAY, EntityTypeIds.ITEM_DISPLAY, DISPLAY_AT, 0, 0, 0, -1);
            f.player.packetEntityReplication.addEntity(STAND, EntityTypeIds.ARMOR_STAND, DISPLAY_AT, 0, 0, 0, -1);
            f.setPassengers(DISPLAY, List.of(STAND));
            f.setPassengers(STAND, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();
            Vec3 seat = entities.lastRideTickSeat();

            f.pongThrough(syncDisplay(f, DISPLAY_AT.add(70.0, 0, 0)));
            assertEquals(seat, entities.lastRideTickSeat(), "the snap seats no nested rider");
            assertEquals(List.of(seat), ReachCheck.attackOrigins(f.player), "the pick precedes the ride tick");
        }
    }

    /**
     * ClientPacketListener#handleSetEntityPassengersPacket ejects and remounts the stand's riders without moving the
     * stand or them, so a rider list change on the stand after the display moved leaves the attacker on the last seat,
     * where a player who left the stand was spawned and stands inside the attacker's eye.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiderListChangeOnTheStandLeavesTheAttackerOnTheLastSeat(ClientVersion version) throws Exception {
        Vec3 displayAt = new Vec3(783.1590576171875, 199.70729064941406, -99.63275146484375);
        Vec3 displayNext = new Vec3(782.2425537109375, 199.73191833496094, -99.41500854492188);
        Vec3 leaverAt = new Vec3(783.1590576171875, 199.10729064941407, -99.63275146484375);
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            var entities = f.player.compensatedEntities;
            f.input(NONE);
            f.place(leaverAt, new Vec3(0, -0.08 * 0.98F, 0));
            f.player.packetEntityReplication.addEntity(DISPLAY, EntityTypeIds.ITEM_DISPLAY, displayAt, 0, 0, 0, -1);
            f.player.packetEntityReplication.addEntity(STAND, EntityTypeIds.ARMOR_STAND, displayAt, 0, 0, 0, -1);
            f.addRemotePlayer(OTHER, displayAt, GameMode.SURVIVAL);
            f.setPassengers(DISPLAY, List.of(STAND));
            f.setPassengers(STAND, List.of(f.player.entityID, OTHER));
            f.pongThrough(markerFlags(f));
            f.player.xRot = 56.634735F;
            f.player.yRot = 39.92078F;
            f.rideTick();
            Vec3 seat = entities.lastRideTickSeat();
            assertEquals(leaverAt.x, seat.x, 1.0E-9);
            assertEquals(leaverAt.y, seat.y, 1.0E-6);
            assertEquals(leaverAt.z, seat.z, 1.0E-9);

            f.setPassengers(STAND, List.of(f.player.entityID));
            f.addRemotePlayer(OTHER, leaverAt, GameMode.SURVIVAL);
            f.pongThrough(syncDisplay(f, displayNext));
            f.setPassengers(STAND, List.of(f.player.entityID));
            f.pongThrough(f.player.sendTrailingTransaction());
            assertEquals(List.of(seat), ReachCheck.attackOrigins(f.player), "the rider list change moves no rider");

            PlayerHitboxes hitboxes = f.player.checkManager.getCheck(PlayerHitboxes.class);
            f.player.xRot = 62.177998F;
            f.player.yRot = 35.44838F;
            attack(f);
            f.rideTick();
            assertEquals(0, hitboxes.violations, "the eye on the last seat is inside the leaver's box");

            attack(f);
            f.rideTick();
            assertTrue(hitboxes.violations > 0, "the ride tick carries the attacker off the last seat");
        }
    }

    private static void attack(JavaTickFixture f) {
        var packet = new ServerboundInteract(OTHER, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        var event = new PacketReceiveEvent<>(f.player.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
        f.player.checkManager.getCheck(PlayerReach.class).onInteract(event, f.player, packet);
    }

    /** ArmorStand's DATA_CLIENT_FLAGS marking the stand a marker, which seats its rider at its own position; the proof. */
    private static int markerFlags(JavaTickFixture f) {
        var packet = new EntityMetadata(STAND, List.of(EntityMetadata.Entry.byteValue(15, (byte) 0x10)));
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        f.player.packetEntityReplication.onSetEntityData(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    @SuppressWarnings("unchecked")
    private static PacketType<EntityMetadata> metadataType() {
        return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
    }

    /** An entity_position_sync placing the display at {@code at}; its proof transaction. */
    private static int syncDisplay(JavaTickFixture f, Vec3 at) {
        var packet = new ClientboundEntityPositionSync(
                DISPLAY, new PositionPath.Linear(new Vec3d(at.x, at.y, at.z)), 0.0F, 0.0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.sendTrailingTransaction();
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
