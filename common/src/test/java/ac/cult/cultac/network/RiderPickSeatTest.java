package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The local player rides a marker armor stand carried by an item display. ClientPacketListener#handleMoveEntity moves
 * the display, and nothing moves the stand or its riders until ClientLevel#tickPassenger runs their Entity#rideTick,
 * whose Entity#positionRider seats them. Minecraft#tick runs GameRenderer#pick and handleKeybinds before
 * ClientLevel#tickEntities, so an attack in the tick that handles the display's move starts from the seat the last
 * ride tick left, and every other rider of the stand is still where that tick left it.
 */
class RiderPickSeatTest {
    private static final int DISPLAY = 100;
    private static final int STAND = 101;
    private static final int TARGET = 102;
    private static final int UPPER_STAND = 103;
    private static final byte MARKER = 16;
    private static final Vec3 DISPLAY_AT = new Vec3(0.5, FLOOR_Y + 3.0, 0.5);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aVehicleMoveLeavesEveryRiderOnItsSeatUntilTheRideTick(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            Vec3 seat = seatOnMarker(f, List.of(TARGET));
            var target = f.player.compensatedEntities.getEntity(TARGET);
            double targetX = target.getPossibleMovementCollisionBoxes().minX;
            PlayerReach reach = f.player.checkManager.getCheck(PlayerReach.class);
            assertEquals(List.of(seat), reach.getAttackOrigins());

            f.pongThrough(moveDisplay(f, 1.0));
            assertEquals(List.of(seat), reach.getAttackOrigins(), "the pick precedes the ride tick");
            assertEquals(targetX, target.getPossibleMovementCollisionBoxes().minX, 1.0E-9, "the other rider waits");

            f.rideTick();
            List<Vec3> origins = reach.getAttackOrigins();
            assertEquals(1, origins.size(), "one seat: " + origins);
            assertEquals(seat.x + 1.0, origins.get(0).x, 1.0E-9, "the ride tick carries the attacker");
            assertEquals(seat.y, origins.get(0).y, 1.0E-9);
            assertEquals(seat.z, origins.get(0).z, 1.0E-9);
            assertEquals(targetX + 1.0, target.getPossibleMovementCollisionBoxes().minX, 1.0E-9);
        }
    }

    /**
     * A player added at the rider's seat, then a display move handled in the tick of the attack: the eye on the last
     * seat lies inside the player's box, so the pick hits it whatever the look.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiderHitsAPlayerAddedAtItsSeatAfterAVehicleMove(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            Vec3 seat = seatOnMarker(f, List.of());
            f.addRemotePlayer(TARGET, seat, GameMode.SURVIVAL);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();

            f.pongThrough(moveDisplay(f, 1.0));
            PlayerHitboxes hitboxes = attack(f, -90.0F, 0.0F);
            assertEquals(0, hitboxes.violations, "the eye on the last seat is inside the player's box");
        }
    }

    /**
     * ClientPacketListener#handleSetEntityPassengersPacket ejects and remounts the stand's riders without moving any
     * entity: a rider list change after the display's move leaves the attacker's pick on the last seat, inside a player
     * who left the stand and was added there, until the ride tick carries the attacker on.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiderListChangeLeavesThePickOnTheLastSeat(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            Vec3 seat = seatOnMarker(f, List.of(TARGET));
            f.setPassengers(STAND, List.of(f.player.entityID));
            f.addRemotePlayer(TARGET, seat, GameMode.SURVIVAL);
            f.pongThrough(moveDisplay(f, 1.0));
            f.setPassengers(STAND, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(List.of(seat), f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());

            PlayerHitboxes hitboxes = attack(f, -90.0F, 0.0F);
            assertEquals(0, hitboxes.violations, "the eye on the last seat is inside the player's box");
            attack(f, -90.0F, 0.0F);
            assertTrue(hitboxes.violations > 0, "the ride tick carried the attacker past the player");
        }
    }

    /** A look that reaches a player only from the seat the display's move gives, before the ride tick seats it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aLookThatHitsOnlyFromTheNextSeatMisses(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            Vec3 seat = seatOnMarker(f, List.of());
            f.addRemotePlayer(TARGET, seat.add(1.0, 0, 2.0), GameMode.SURVIVAL);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();

            f.pongThrough(moveDisplay(f, 1.0));
            PlayerHitboxes hitboxes = attack(f, 0.0F, 0.0F);
            assertTrue(hitboxes.violations > 0, "the look along +Z passes a block beside the player");
        }
    }

    /**
     * Another rider of the stand, attacked after a display move in the tick of the attack: the attacker's eye and the
     * other rider stay on the same last seat, so the pick starts inside its box.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiderHitsAnotherRiderOnTheSameSeatAfterAVehicleMove(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            seatOnMarker(f, List.of(TARGET));

            f.pongThrough(moveDisplay(f, 1.0));
            PlayerHitboxes hitboxes = attack(f, 90.0F, 0.0F);
            assertEquals(0, hitboxes.violations, "both riders wait on the last seat");
        }
    }

    /**
     * A rider of an armor stand standing on the attacker's marker stand, its box above the attacker's eye. After a
     * three block display move, a look aimed at that rider's box from the seat the move gives passes beside its box
     * on the last seat, where the pick finds it.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aLookAtAnotherRiderFromTheNextSeatMisses(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.player.packetEntityReplication.addEntity(UPPER_STAND, EntityTypeIds.ARMOR_STAND, DISPLAY_AT, 0, 0, 0, -1);
            Vec3 seat = seatOnMarker(f, List.of(UPPER_STAND));
            f.addRemotePlayer(TARGET, DISPLAY_AT, GameMode.SURVIVAL);
            f.setPassengers(UPPER_STAND, List.of(TARGET));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();
            SimpleCollisionBox box = f.player.compensatedEntities.getEntity(TARGET).getPossibleMovementCollisionBoxes();
            double eyeY = seat.y + 1.62;
            assertTrue(box.minY > eyeY, "the other rider sits above the eye");

            Vec3 eye = new Vec3(seat.x + 3.0, eyeY, seat.z);
            double dx = (box.minX + box.maxX) / 2.0 - eye.x;
            double dy = (box.minY + box.maxY) / 2.0 - eye.y;
            double dz = (box.minZ + box.maxZ) / 2.0 - eye.z;
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            float pitch = (float) Math.toDegrees(Math.atan2(-dy, Math.sqrt(dx * dx + dz * dz)));
            f.pongThrough(moveDisplay(f, 3.0));
            PlayerHitboxes hitboxes = attack(f, yaw, pitch);
            assertTrue(hitboxes.violations > 0, "the look from the next seat misses the rider on its last seat");
        }
    }

    /**
     * Seats the local player and {@code others} on a marker stand on a display at {@link #DISPLAY_AT}, adding each
     * other as a player unless it is already tracked; the seat the first ride tick left.
     */
    private static Vec3 seatOnMarker(JavaTickFixture f, List<Integer> others) {
        f.player.observer = new PlayerObserver() {};
        f.input(NONE);
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, -0.08 * 0.98F, 0));
        f.player.packetEntityReplication.addEntity(DISPLAY, EntityTypeIds.ITEM_DISPLAY, DISPLAY_AT, 0, 0, 0, -1);
        f.player.packetEntityReplication.addEntity(STAND, EntityTypeIds.ARMOR_STAND, DISPLAY_AT, 0, 0, 0, -1);
        for (int other : others) {
            if (f.player.compensatedEntities.getEntity(other) == null) {
                f.addRemotePlayer(other, DISPLAY_AT, GameMode.SURVIVAL);
            }
        }
        clientFlags(f, MARKER);
        f.setPassengers(DISPLAY, List.of(STAND));
        List<Integer> riders = new ArrayList<>();
        riders.add(f.player.entityID);
        riders.addAll(others);
        f.setPassengers(STAND, riders);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        f.player.checkManager.getCheck(PlayerReach.class).setEnabled(true);
        f.player.checkManager.getCheck(PlayerHitboxes.class).setEnabled(true);
        f.rideTick();
        return f.player.compensatedEntities.lastRideTickSeat();
    }

    /** Attacks {@link #TARGET} with the look {@code yaw}, {@code pitch} and ends the tick; the PlayerHitboxes check. */
    private static PlayerHitboxes attack(JavaTickFixture f, float yaw, float pitch) {
        f.player.xRot = yaw;
        f.player.yRot = pitch;
        var packet = new ServerboundInteract(TARGET, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        var event = new PacketReceiveEvent<>(f.player.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
        f.player.checkManager.getCheck(PlayerReach.class).onInteract(event, f.player, packet);
        f.rideTick();
        return f.player.checkManager.getCheck(PlayerHitboxes.class);
    }

    /** ArmorStand's DATA_CLIENT_FLAGS for {@link #STAND}; its proof transaction. */
    private static int clientFlags(JavaTickFixture f, byte flags) {
        var packet = new EntityMetadata(STAND, List.of(EntityMetadata.Entry.byteValue(15, flags)));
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

    /** A move_entity of the display by {@code dx} blocks along X; its proof transaction. */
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
