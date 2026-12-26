package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * AbstractBoat#controlBoat turns a boat only for the player who drives it. The yaw a driver's boat reached in ticks a
 * correction withholds is no longer that boat's once the player leaves the driver's seat.
 */
class WithheldBoatTurnSeatTest {
    private static final int BOAT = 100;
    private static final int OTHER = 101;
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.5);

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aDriverThatMovesToTheBackSeatRidesTheServersYaw(ClientVersion version) throws Exception {
        try (var f = turnedInAWithheldTick(version)) {
            seat(f, List.of(OTHER, f.player.entityID));
            assertServersYaw(f);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aDriverThatComesBackAsAPassengerRidesTheServersYaw(ClientVersion version) throws Exception {
        try (var f = turnedInAWithheldTick(version)) {
            seat(f, List.of());
            seat(f, List.of(OTHER, f.player.entityID));
            assertServersYaw(f);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aDriverThatBoardsAgainDrivesFromTheServersYaw(ClientVersion version) throws Exception {
        try (var f = turnedInAWithheldTick(version)) {
            seat(f, List.of());
            seat(f, List.of(f.player.entityID));
            assertServersYaw(f);
        }
    }

    /** A passenger behind the driver changes nothing for the driver. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aDriverKeepsItsTurnWhenAPassengerBoards(ClientVersion version) throws Exception {
        try (var f = turnedInAWithheldTick(version)) {
            float yaw = f.player.boatData.clientYaw(boat(f));
            seat(f, List.of(f.player.entityID, OTHER));
            assertEquals(yaw, f.player.boatData.clientYaw(boat(f)));
        }
    }

    /** ClientPacketListener#handleMoveVehicle answers between two ticks: the answer is not the next tick's move. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_4", "V_1_21_11", "V_26_2", "V_26_3"})
    void aBoatTurnsInAWithheldTickAfterAnAnsweredVehicleMove(ClientVersion version) throws Exception {
        try (var answered = driven(version);
                var twin = driven(version)) {
            answered.serverMoveVehicle(AT, 0, 0);
            var answer = answered.moveVehicle(AT, 0, 0, true);
            assertTrue(answer.answersTeleport());
            answered.pongThrough(answered.player.lastTransactionSent.get());
            for (int tick = 0; tick < 3; tick++) {
                withholdTick(answered);
                withholdTick(twin);
                assertEquals(
                        twin.player.boatData.clientYaw(boat(twin)),
                        answered.player.boatData.clientYaw(boat(answered)),
                        "tick " + tick);
                assertNotEquals(0, twin.player.boatData.clientYaw(boat(twin)));
            }
        }
    }

    private static void assertServersYaw(JavaTickFixture f) {
        assertEquals(boat(f).clientPhysicalYaw, f.player.boatData.clientYaw(boat(f)));
    }

    private static void seat(JavaTickFixture f, List<Integer> passengers) {
        f.setPassengers(BOAT, passengers);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static PacketEntity boat(JavaTickFixture f) {
        return f.player.compensatedEntities.getEntity(BOAT);
    }

    /** A driven boat that turned in a tick before the client read a correction. */
    private static JavaTickFixture turnedInAWithheldTick(ClientVersion version) throws Exception {
        var f = driven(version);
        withholdTick(f);
        assertNotEquals(boat(f).clientPhysicalYaw, f.player.boatData.clientYaw(boat(f)), "the boat did not turn");
        return f;
    }

    /** A boat just mounted, with the left key held. */
    private static JavaTickFixture driven(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.addRemotePlayer(OTHER, AT.add(3, 0, 0), GameMode.SURVIVAL);
        f.place(AT, Vec3.ZERO);
        f.addEntity(BOAT, "minecraft:oak_boat", AT);
        f.pongThrough(f.player.lastTransactionSent.get());
        boat(f).boatStatus = BoatEntityStatus.ON_LAND;
        seat(f, List.of(f.player.entityID));
        f.player.getSetbackTeleportUtil().vehicleTeleports().clearVehicleTeleports();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(Vec3.ZERO);
        f.input(new ServerboundPlayerInput(false, false, true, false, false, false, false));
        f.tickEnd();
        return f;
    }

    private static void withholdTick(JavaTickFixture f) {
        f.player.getSetbackTeleportUtil().executeNonSimulatingSetback();
        assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), "no correction is pending");
        var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        assertTrue(f.moveVehicle(AT, -1, 0, true).isCancelled());
        f.tickEnd();
    }
}
