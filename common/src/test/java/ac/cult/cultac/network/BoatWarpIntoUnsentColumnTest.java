package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * ServerPlayer#teleport with its vehicle sends a player_position to the rider's seat and a teleport_entity for the boat.
 * A boat seats its rider below itself, and the client ticks it before the destination's column arrives.
 */
class BoatWarpIntoUnsentColumnTest {
    private static final int BOAT = 100;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 AIR = START.add(0, 80, 100);

    @ParameterizedTest
    @CsvSource({"V26_2, V_26_2", "V1_21_11, V_1_21_11"})
    void aWarpedBoatFallsFromWhereItIs(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Check offset = warped(f);
            double y = AIR.y;
            for (int tick = 1; tick <= 6; tick++) {
                y -= 0.04 * tick;
                var result = f.rideTick(new Vec3(AIR.x, y, AIR.z), false);
                assertEquals(0, offset.violations, tick + " " + describe(result));
                assertEquals(y, f.player.y, 1.0E-9);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"V26_2, V_26_2", "V1_21_11, V_1_21_11"})
    void aWarpedBoatMayNotRise(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            warped(f);
            f.moveVehicle(AIR.add(0, 0.05, 0), 0, 0, false);
            f.tickEnd();
            assertEquals(AIR.y, f.player.y, 1.0E-9);
        }
    }

    /** The player in a boat the server warped to {@link #AIR}, with the boat, where no column is sent yet. */
    private static Check warped(JavaTickFixture f) {
        f.player.platformPlayer = MountDuringLinearInterpolationTest.inWorld();
        f.player.setExperimentalChecks(true);
        Check offset = f.player.checkManager.getCheck(VehicleOffset.class);
        offset.setEnabled(true);
        offset.reload();
        f.place(START, Vec3.ZERO);
        f.addEntity(BOAT, "minecraft:oak_boat", START);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int tick = 0; tick < 12; tick++) f.rideTick(START, true);
        offset.violations = 0;
        Vec3 seat = f.player.compensatedEntities.currentSeat();
        warpPlayer(f, seat, seat.add(AIR.subtract(START)));
        int before = f.player.lastTransactionSent.get();
        teleport(f, AIR);
        f.pongThrough(before);
        f.moveVehicle(AIR, 0, 0, true);
        f.pongThrough(f.player.lastTransactionSent.get());
        return offset;
    }

    private static void warpPlayer(JavaTickFixture f, Vec3 seat, Vec3 to) {
        var packet = new ClientboundPlayerPosition(
                7,
                vec3d(to),
                new Vec3d(0, 0, 0),
                0,
                0,
                Set.of(Relative.Y_ROT, Relative.X_ROT, Relative.DELTA_X, Relative.DELTA_Y, Relative.DELTA_Z));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_POSITION, packet, false);
        new PacketServerTeleport().onPlayerPosition(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.acceptTeleport(7);
        var answer = new ServerboundMovePlayer(
                seat.x, seat.y, seat.z, f.player.xRot, f.player.yRot, false, false, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, answer), f.player, answer);
    }

    private static void teleport(JavaTickFixture f, Vec3 to) {
        var packet = new ClientboundTeleportEntity(
                BOAT,
                vec3d(to),
                new Vec3d(0, 0, 0),
                0,
                0F,
                Set.of(Relative.Y_ROT, Relative.X_ROT),
                true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.TELEPORT_ENTITY, packet, false);
        f.player.packetEntityReplication.onTeleportEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }
}
