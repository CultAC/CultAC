package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The local player rides a marker armor stand carried by an item display, the way a server flies players on display
 * entities, and attacks a player that has just been added. ArmorStand#getDefaultDimensions gives a marker the fixed
 * 0 x 0 MARKER_DIMENSIONS, so LivingEntity#getPassengerRidingPosition seats the rider at the stand's own position less
 * Player's 0.6 VEHICLE attachment, and the attack's pick starts from the eye 1.62 above that seat.
 */
class MarkerStandRiderHitTest {
    private static final int DISPLAY = 100;
    private static final int STAND = 101;
    private static final int TARGET = 102;
    private static final byte MARKER = 16;
    private static final Vec3 DISPLAY_AT = new Vec3(0.5, FLOOR_Y + 3.0, 0.5);
    /** The marker's own position less Player's 0.6 VEHICLE attachment. */
    private static final Vec3 SEAT = DISPLAY_AT.add(0, -0.6, 0);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @Test
    void theRiderSitsAtTheMarkersPosition() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 seat = seatOnMarker(f, DISPLAY_AT, 0.0F, 0.0F);
            assertEquals(SEAT.x, seat.x, 1.0E-9);
            assertEquals(SEAT.y, seat.y, 1.0E-6, "a marker's passenger attachment is its own position");
            assertEquals(SEAT.z, seat.z, 1.0E-9);
        }
    }

    /** A level look at a player standing two blocks ahead of the seat, as tall as the rider: the pick hits it. */
    @Test
    void aRiderHitsAPlayerAheadOfItsMarkerSeat() throws Exception {
        try (var f = new JavaTickFixture()) {
            seatOnMarker(f, DISPLAY_AT, 0.0F, 0.0F);
            PlayerHitboxes hitboxes = attackAt(f, SEAT.add(0, 0, 2.0));
            assertEquals(0.0, hitboxes.violations, "the eye 1.62 above the seat looks into the target");
        }
    }

    /**
     * Bundle 01a22968-c766, moved onto the fixture by whole blocks: every player of the game rides marker stand 204 on
     * item display 203 (seq 6042 set_entity_data: 204 DATA_CLIENT_FLAGS 16, 203 teleport duration 1). Seq 6192
     * entity_position_sync puts 203 at (865.7452392578125, 199.7225341796875, 213.4379119873047), and seq 6193
     * add_entity adds player 11734, just off the stand, 0.6 below it at the same x and z. The local rider attacks
     * 11734 at seq 6194 with the look of seq 6193 move_player_rot, yaw 103.65235900878906 and pitch
     * 14.824641227722168. Its eye lies inside 11734's box, which ProjectileUtil#getEntityHitResult picks at once.
     */
    @Test
    void aRiderHitsAPlayerAddedAtItsSeat() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 offset = new Vec3(-865, FLOOR_Y + 3 - 199, -213);
            Vec3 display = new Vec3(865.7452392578125, 199.7225341796875, 213.4379119873047).add(offset);
            seatOnMarker(f, display, 103.65235900878906F, 14.824641227722168F);
            Vec3 target = new Vec3(865.7452392578125, 199.1225341796875, 213.4379119873047).add(offset);
            PlayerHitboxes hitboxes = attackAt(f, target);
            assertEquals(0.0, hitboxes.violations, "the eye starts inside the added player's box");
        }
    }

    /**
     * The same look at a player whose feet are 2.2 above the seat: the eye at 1.62 passes under its box, while an eye
     * a full stand's attachment higher would look through it. The pick misses.
     */
    @Test
    void aRiderMissesAPlayerAboveItsEyeLine() throws Exception {
        try (var f = new JavaTickFixture()) {
            seatOnMarker(f, DISPLAY_AT, 0.0F, 0.0F);
            PlayerHitboxes hitboxes = attackAt(f, SEAT.add(0, 2.2, 2.0));
            assertTrue(hitboxes.violations > 0, "no box lies on the look from the marker seat");
        }
    }

    /** A player two blocks behind the seat: a look ahead never reaches it. */
    @Test
    void aRiderMissesAPlayerBehindIt() throws Exception {
        try (var f = new JavaTickFixture()) {
            seatOnMarker(f, DISPLAY_AT, 0.0F, 0.0F);
            PlayerHitboxes hitboxes = attackAt(f, SEAT.add(0, 0, -2.0));
            assertTrue(hitboxes.violations > 0, "the target lies behind the look");
        }
    }

    /** Seats the local player on a marker stand on a display at {@code display}; the seat its ride tick left. */
    private static Vec3 seatOnMarker(JavaTickFixture f, Vec3 display, float yaw, float pitch) {
        f.player.observer = new PlayerObserver() {};
        f.input(NONE);
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, -0.08 * 0.98F, 0));
        f.player.compensatedEntities.addEntity(DISPLAY, EntityTypeIds.ITEM_DISPLAY, display, 0, 0, 0);
        f.player.compensatedEntities.addEntity(STAND, EntityTypeIds.ARMOR_STAND, display, 0, 0, 0);
        clientFlags(f, MARKER);
        f.setPassengers(DISPLAY, List.of(STAND));
        f.setPassengers(STAND, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        f.player.xRot = yaw;
        f.player.yRot = pitch;
        f.rideTick();
        return f.player.compensatedEntities.lastRideTickSeat();
    }

    /** Adds a player at {@code at}, then attacks it in the next ridden tick; the PlayerHitboxes check. */
    private static PlayerHitboxes attackAt(JavaTickFixture f, Vec3 at) {
        f.addRemotePlayer(TARGET, at, GameMode.SURVIVAL);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.checkManager.getCheck(PlayerReach.class).setEnabled(true);
        PlayerHitboxes hitboxes = f.player.checkManager.getCheck(PlayerHitboxes.class);
        hitboxes.setEnabled(true);
        f.rideTick();
        var attack = new ServerboundInteract(TARGET, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        f.player.checkManager.dispatchReceiveHandlers(f.event(ServerboundPackets.INTERACT, attack));
        f.rideTick();
        f.rideTick();
        return hitboxes;
    }

    /** ArmorStand's DATA_CLIENT_FLAGS; its proof transaction. */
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
}
