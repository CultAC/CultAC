package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveEntities;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A remote player rides a boat out of the chunks the client has loaded. ClientLevel#tickEntities ticks no entity there,
 * so ClientPacketListener#handleEntityPositionSync snaps the boat to every sync while no Entity#rideTick moves its
 * rider: the rider stays on the seat of the boat's last ticked tick, also once the boat is removed.
 */
class UntickedVehicleRiderTest {
    private static final int RIDER = 102;
    private static final int BOAT = 103;
    // The fixture loads the chunks up to x = 32.
    private static final double LOADED_END = 32.0;
    private static final Vec3 ATTACKER = new Vec3(31.0, FLOOR_Y, 2.4);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aRiderStaysWhereItsBoatStoppedTicking(ClientVersion version) throws Exception {
        try (var f = start(version)) {
            mount(f);
            SimpleCollisionBox seat = leaveLoadedChunks(f);
            assertSeat(seat, box(f), "no ride tick moves the rider after the boat");

            remove(f, BOAT);
            f.pongThrough(f.player.sendTrailingTransaction());
            assertSeat(seat, box(f), "Entity#stopRiding moves nothing");
            for (int i = 0; i < 6; i++) {
                f.pongThrough(turn(f, 15.0F * i));
                tick(f);
            }
            assertSeat(seat, box(f), "a rotation keeps the position");

            PlayerHitboxes hitboxes = f.player.checkManager.getCheck(PlayerHitboxes.class);
            lookAt(f, seat);
            attack(f);
            tick(f);
            assertEquals(0, hitboxes.violations, "a hit on the rider where the client shows it");
            f.player.xRot += 180.0F;
            tick(f);
            attack(f);
            tick(f);
            assertTrue(hitboxes.violations > 0, "a look away from the rider misses it");
        }
    }

    /** Back in a loaded chunk the boat ticks, and its Entity#rideTick seats the rider again. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aBoatBackInALoadedChunkSeatsItsRiderAgain(ClientVersion version) throws Exception {
        try (var f = start(version)) {
            mount(f);
            SimpleCollisionBox left = leaveLoadedChunks(f);
            f.pongThrough(sync(f, BOAT, new Vec3(20.5, FLOOR_Y, 0.5)));
            assertSeat(left, box(f), "the snap back moves the boat alone");
            tick(f);
            assertEquals(
                    boat(f).clientPhysicalPosition.x,
                    centerX(box(f)),
                    1.0E-6,
                    "the ride tick seats the rider on the boat");
            assertTrue(centerX(box(f)) < centerX(left) - 5, "the boat is back at the player");
        }
    }

    /** Entity#startRiding moves nothing: a rider mounting a boat that does not tick stays where it stood. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aRiderMountingAnUntickedBoatStaysWhereItStood(ClientVersion version) throws Exception {
        try (var f = start(version)) {
            f.pongThrough(sync(f, BOAT, new Vec3(40.5, FLOOR_Y, 0.5)));
            for (int i = 0; i < 4; i++) tick(f);
            while (boat(f).clientPhysicalPosition.x < LOADED_END) {
                f.pongThrough(sync(f, BOAT, new Vec3(40.5, FLOOR_Y, 0.5)));
                tick(f);
            }
            SimpleCollisionBox stood = box(f);
            mount(f);
            tick(f);
            assertSeat(stood, box(f), "no ride tick seats the rider");
        }
    }

    /** ClientPacketListener#handleSetEntityPassengersPacket mounts every listed rider again and moves none. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aNewPassengerListLeavesTheRiderOnItsSeat(ClientVersion version) throws Exception {
        try (var f = start(version)) {
            mount(f);
            SimpleCollisionBox seat = leaveLoadedChunks(f);
            PacketEntity rider = f.player.compensatedEntities.getEntity(RIDER);
            SimpleCollisionBox pushBox = f.player.compensatedEntities.untrackedRiderPushBox(rider);

            mount(f);
            assertSeat(seat, box(f), "the same list again");
            assertEquals(
                    pushBox.toString(),
                    f.player.compensatedEntities.untrackedRiderPushBox(rider).toString(),
                    "the same list again");

            f.setPassengers(BOAT, List.of(RIDER, f.player.entityID));
            f.pongThrough(f.player.sendTrailingTransaction());
            mount(f);
            assertFalse(f.player.compensatedEntities.getSelf().inVehicle(), "the local player left the boat");
            assertSeat(seat, box(f), "the local player boards and leaves the boat");
        }
    }

    private static JavaTickFixture start(ClientVersion version) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        for (int bx = 30; bx <= 31; bx++) {
            for (int bz = 1; bz <= 3; bz++) {
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(bx, FLOOR_Y - 1, bz), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(ATTACKER, new Vec3(0, -0.08 * 0.98F, 0));
        f.addRemotePlayer(RIDER, new Vec3(26.5, FLOOR_Y, 0.5), GameMode.SURVIVAL);
        f.player.packetEntityReplication.addEntity(
                BOAT, EntityTypeIds.OAK_BOAT, new Vec3(27.5, FLOOR_Y, 0.5), 0, 0, 0, -1);
        f.pongThrough(f.player.sendTrailingTransaction());
        tick(f);
        return f;
    }

    private static void mount(JavaTickFixture f) {
        f.setPassengers(BOAT, List.of(RIDER));
        f.pongThrough(f.player.sendTrailingTransaction());
    }

    /** Moves the boat out of the loaded chunks and ten blocks on; the rider's box when the boat last ticked. */
    private static SimpleCollisionBox leaveLoadedChunks(JavaTickFixture f) {
        double x = 28.0;
        while (f.player.compensatedEntities.isTicking(boat(f))) {
            f.pongThrough(sync(f, BOAT, new Vec3(x += 0.75, FLOOR_Y, 0.5)));
            tick(f);
            tick(f);
            assertTrue(x < 45, "the boat never left the loaded chunks");
        }
        SimpleCollisionBox seat = box(f).copy();
        assertEquals(boat(f).clientPhysicalPosition.x, centerX(seat), 1.0E-6, "the rider sits on the boat");
        for (int i = 0; i < 10; i++) {
            x += 1.0;
            f.pongThrough(i < 4 ? move(f, BOAT) : sync(f, BOAT, new Vec3(x, FLOOR_Y, 0.5)));
            f.pongThrough(turn(f, 10.0F * i));
            tick(f);
            assertSeat(seat, box(f), "move " + i + " outside the loaded chunks");
        }
        assertFalse(f.player.compensatedEntities.isTicking(boat(f)));
        assertEquals(x, boat(f).clientPhysicalPosition.x, 1.0E-6, "the boat snaps to its syncs");
        return seat;
    }

    /** A client tick of the standing attacker; the hits after it are judged only while no correction is in flight. */
    private static void tick(JavaTickFixture f) {
        f.tick(ATTACKER, true);
        assertFalse(f.player.getSetbackTeleportUtil().shouldBlockMovement(), "the attacker stands still");
    }

    private static PacketEntity boat(JavaTickFixture f) {
        return f.player.compensatedEntities.getEntity(BOAT);
    }

    private static SimpleCollisionBox box(JavaTickFixture f) {
        return f.player.compensatedEntities.currentMovementBox(f.player.compensatedEntities.getEntity(RIDER));
    }

    private static double centerX(SimpleCollisionBox box) {
        return (box.minX + box.maxX) / 2.0;
    }

    private static void assertSeat(SimpleCollisionBox expected, SimpleCollisionBox actual, String message) {
        assertEquals(centerX(expected), centerX(actual), 1.0E-6, message + ": " + actual);
        assertEquals(expected.minY, actual.minY, 1.0E-6, message + ": " + actual);
        assertEquals(expected.minZ, actual.minZ, 1.0E-6, message + ": " + actual);
    }

    private static void lookAt(JavaTickFixture f, SimpleCollisionBox box) {
        double dx = centerX(box) - f.player.x;
        double dy = (box.minY + box.maxY) / 2.0 - (f.player.y + 1.62);
        double dz = (box.minZ + box.maxZ) / 2.0 - f.player.z;
        f.player.xRot = (float) Math.toDegrees(Math.atan2(-dx, dz));
        f.player.yRot = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
    }

    private static void attack(JavaTickFixture f) {
        var packet = new ServerboundInteract(RIDER, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        var event = new PacketReceiveEvent<>(f.player.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
        f.player.checkManager.getCheck(PlayerReach.class).onInteract(event, f.player, packet);
    }

    private static void remove(JavaTickFixture f, int id) {
        var packet = new ClientboundRemoveEntities(List.of(id));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.REMOVE_ENTITIES, packet, false);
        f.player.packetEntityReplication.onRemoveEntities(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static int sync(JavaTickFixture f, int id, Vec3 at) {
        var packet = new ClientboundEntityPositionSync(
                id, new PositionPath.Linear(new Vec3d(at.x, at.y, at.z)), 0.0F, 0.0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.sendTrailingTransaction();
    }

    /** A relative move of one block along +X. */
    private static int move(JavaTickFixture f, int id) {
        return moveEntity(f, new ClientboundMoveEntity(
                id, new EntityDelta.Linear((short) 4096, (short) 0, (short) 0), 0.0F, 0.0F, false, true, false));
    }

    /** ServerEntity#sendChanges sends a passenger's rotation alone. */
    private static int turn(JavaTickFixture f, float yaw) {
        return moveEntity(f, new ClientboundMoveEntity(
                RIDER, new EntityDelta.Linear((short) 0, (short) 0, (short) 0), yaw, 0.0F, true, false, true));
    }

    private static int moveEntity(JavaTickFixture f, ClientboundMoveEntity packet) {
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.sendTrailingTransaction();
    }
}
