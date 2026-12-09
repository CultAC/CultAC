package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.codec.movement.PlayerPositionCodec;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * ClientPacketListener#handleSetEntityPassengersPacket ejects and re-adds the listed passengers, so a set_passengers
 * that repeats the vehicle's current list changes nothing on the client. A 26.3 server sends the rider its own
 * mount and dismount twice: ServerPlayer#startRiding/#stopRiding's direct packet, then ServerEntity#sendChanges'.
 */
class RepeatedSetPassengersTest {
    private static final int VEHICLE = 100;
    private static final int DISMOUNT_TELEPORT = 20;
    private static final Vec3 SAFE = new Vec3(.5, FLOOR_Y, .5);
    private static final Vec3 DISMOUNT = new Vec3(2.5, FLOOR_Y, .5);
    private static final Vec3 ABOVE_BOAT = new Vec3(.5, FLOOR_Y + 1, .5);

    @Test
    void aRepeatedDismountLeavesThePlayerWhereTheServerPutIt() throws Exception {
        try (var f = mounted(new JavaTickFixture())) {
            // A capture's dismount order: set_passengers [], the server's teleport, set_passengers [] again.
            passengers(f);
            serverTeleport(f, DISMOUNT_TELEPORT, DISMOUNT);
            passengers(f);
            List<String> written = written(f);
            assertEquals(2, count(written, "minecraft:player_position"), written.toString());

            List<TeleportData> pending = List.copyOf(f.player.getSetbackTeleportUtil().pendingTeleports);
            assertEquals(2, pending.size(), pending.toString());
            TeleportData last = pending.get(pending.size() - 1);
            assertEquals(DISMOUNT_TELEPORT, last.getTeleportId());
            assertEquals(DISMOUNT, last.getLocation());

            acceptEveryTeleport(f);
            assertFalse(f.player.compensatedEntities.getSelf().inVehicle());
            assertFalse(f.player.compensatedEntities.vehicles.hasPendingServerDismount());
            // The teleport leaves no velocity, so Entity#move collides nothing below on the first tick.
            var result = f.tick(DISMOUNT, false);
            assertTrue(JavaTickFixture.exact(result), JavaTickFixture.describe(result));
        }
    }

    @Test
    void aMoveFromTheSeatAfterARepeatedDismountIsRejected() throws Exception {
        try (var f = mounted(new JavaTickFixture())) {
            passengers(f);
            serverTeleport(f, DISMOUNT_TELEPORT, DISMOUNT);
            passengers(f);
            written(f);
            Vec3 seat = f.player.getSetbackTeleportUtil().pendingTeleports.peekFirst().getLocation();
            assertTrue(seat.distanceTo(DISMOUNT) > 1, seat.toString());

            acceptEveryTeleport(f);
            JavaTickFixture.assertRejected(f.tick(seat, false), "VerticalOffset");
        }
    }

    @Test
    void aSingleDismountResyncsOnceBeforeTheServerTeleport() throws Exception {
        try (var f = mounted(new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11))) {
            passengers(f);
            serverTeleport(f, DISMOUNT_TELEPORT, DISMOUNT);
            List<String> written = written(f);
            assertEquals(2, count(written, "minecraft:player_position"), written.toString());
            List<TeleportData> pending = List.copyOf(f.player.getSetbackTeleportUtil().pendingTeleports);
            assertEquals(2, pending.size(), pending.toString());
            assertEquals(DISMOUNT_TELEPORT, pending.get(1).getTeleportId());

            acceptEveryTeleport(f);
            assertFalse(f.player.compensatedEntities.getSelf().inVehicle());
            // The teleport leaves no velocity, so Entity#move collides nothing below on the first tick.
            var result = f.tick(DISMOUNT, false);
            assertTrue(JavaTickFixture.exact(result), JavaTickFixture.describe(result));
        }
    }

    @Test
    void aDismountAfterARemountBetweenTheCopiesStillResyncs() throws Exception {
        try (var f = mounted(new JavaTickFixture())) {
            passengers(f);
            serverTeleport(f, DISMOUNT_TELEPORT, DISMOUNT);
            passengers(f, f.player.entityID);
            assertTrue(f.player.compensatedEntities.vehicles.isServerPlayerPassengerOf(VEHICLE));
            passengers(f);
            List<String> written = written(f);
            assertEquals(3, count(written, "minecraft:player_position"), written.toString());

            List<TeleportData> pending = List.copyOf(f.player.getSetbackTeleportUtil().pendingTeleports);
            assertEquals(3, pending.size(), pending.toString());
            assertEquals(DISMOUNT_TELEPORT, pending.get(1).getTeleportId());
            acceptEveryTeleport(f);
            assertFalse(f.player.compensatedEntities.getSelf().inVehicle());
            assertFalse(f.player.compensatedEntities.vehicles.hasPendingServerDismount());
        }
    }

    @Test
    void aRepeatedMountResyncsTheVehicleOnce() throws Exception {
        try (var f = unmounted(new JavaTickFixture())) {
            passengers(f, f.player.entityID);
            assertTrue(count(written(f), "minecraft:move_vehicle") > 0);
            var vehicleTeleports = f.player.getSetbackTeleportUtil().vehicleTeleports();
            int queued = vehicleTeleports.queuedVehicleTeleportCount();
            passengers(f, f.player.entityID);
            assertEquals(0, count(written(f), "minecraft:move_vehicle"));
            assertEquals(queued, vehicleTeleports.queuedVehicleTeleportCount());

            acceptEveryTeleport(f);
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
            assertTrue(f.player.compensatedEntities.vehicles.isServerPlayerPassengerOf(VEHICLE));
        }
    }

    /** A client above a boat it does not ride, with the send listeners a proxy runs. */
    private static JavaTickFixture unmounted(JavaTickFixture f) {
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.player.nettyScheduler.removeScheduler();
        f.fixture.channel.runPendingTasks();
        f.fixture.registrar.register(routes -> {
            routes.send(
                    ClientboundPackets.PING,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> new PacketPingListener().onPing(event, player, packet));
            routes.send(
                    ClientboundPackets.MOVE_VEHICLE,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> new PacketServerTeleport().onMoveVehicle(event, player, packet));
            routes.send(
                    ClientboundPackets.PLAYER_POSITION,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> new PacketServerTeleport().onPlayerPosition(event, player, packet));
            routes.send(
                    ClientboundPackets.SET_PASSENGERS,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> player.packetEntityReplication.onSetPassengers(event, player, packet));
        });
        f.place(ABOVE_BOAT, Vec3.ZERO);
        f.addEntity(VEHICLE, "minecraft:oak_boat", SAFE);
        f.pongThrough(f.player.lastTransactionSent.get());
        written(f);
        return f;
    }

    /** {@link #unmounted} riding the boat at its last accepted position. */
    private static JavaTickFixture mounted(JavaTickFixture f) {
        unmounted(f);
        passengers(f, f.player.entityID);
        acceptEveryTeleport(f);
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        f.player.getSetbackTeleportUtil().updateSafeVehiclePosition(VEHICLE, f.player.lastTransactionSent.get(), SAFE);
        f.pongThrough(f.player.sendTrailingTransaction());
        written(f);
        return f;
    }

    /** The backend's set_passengers, as the proxy relays it. */
    private static void passengers(JavaTickFixture f, int... passengers) {
        ByteBuf frame = f.fixture.id(ClientboundPackets.SET_PASSENGERS, "set_passengers");
        Wire.writeVarInt(frame, VEHICLE);
        Wire.writeVarInt(frame, passengers.length);
        for (int passenger : passengers) Wire.writeVarInt(frame, passenger);
        f.fixture.channel.writeOutbound(frame);
    }

    /** The backend's absolute player_position, as ServerPlayer#dismountTo sends it. */
    private static void serverTeleport(JavaTickFixture f, int id, Vec3 to) {
        ByteBuf frame = f.fixture.id(ClientboundPackets.PLAYER_POSITION, "player_position");
        new PlayerPositionCodec()
                .write(
                        frame,
                        null,
                        new ClientboundPlayerPosition(
                                id,
                                JavaTickFixture.vec3d(to),
                                new Vec3d(0, 0, 0),
                                0,
                                0,
                                Set.of(Relative.Y_ROT, Relative.X_ROT)));
        f.fixture.channel.writeOutbound(frame);
    }

    /** The client reads every packet in order: each teleport is accepted once the ping before it is answered. */
    private static void acceptEveryTeleport(JavaTickFixture f) {
        for (TeleportData teleport : List.copyOf(f.player.getSetbackTeleportUtil().pendingTeleports)) {
            f.pongThrough(teleport.getTransaction());
            Vec3 at = teleport.getLocation();
            var packet = new ServerboundAcceptTeleportation(teleport.getTeleportId(), new Vec3d(at.x, at.y, at.z), 0, 0);
            var event = f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet);
            new PacketServerTeleport().onAcceptTeleportation(event, f.player, packet);
            assertFalse(event.isCancelled());
        }
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static int count(List<String> written, String name) {
        return (int) written.stream().filter(name::equals).count();
    }

    private static List<String> written(JavaTickFixture f) {
        f.fixture.channel.flush();
        f.fixture.channel.runPendingTasks();
        var packets = f.fixture.data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND);
        var names = new ArrayList<String>();
        ByteBuf frame;
        while ((frame = f.fixture.channel.readOutbound()) != null) {
            try {
                names.add(packets.name(Wire.readVarInt(frame)));
            } finally {
                frame.release();
            }
        }
        return names;
    }
}
