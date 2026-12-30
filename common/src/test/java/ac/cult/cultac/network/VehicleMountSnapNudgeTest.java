package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.checks.impl.movement.timer.TickTimer;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * ClientPacketListener#handleMoveVehicle snaps only for a packet more than 1.0E-5F from the vehicle. A mount resync at
 * the vehicle's own position is preceded by a nudge in the same bundle, so the client snaps twice and ends exactly on
 * the tracked position, never ticking at the nudge (issue #193: a boat flush against a wall drove through it).
 */
class VehicleMountSnapNudgeTest {
    private static final int VEHICLE = 100;
    private static final int SECOND_PASSENGER = 101;
    private static final double SNAP_DISTANCE = 1.0E-5F;

    @Test
    void aResyncAtTheVehiclesPositionNudgesThenSnapsBackToIt() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 tracked = new Vec3(0.6875, FLOOR_Y, 0.6875);
            addVehicle(f, EntityTypeIds.OAK_BOAT, tracked, tracked);

            List<ClientboundMoveVehicle> moves = mountMoves(f);

            assertEquals(2, moves.size());
            Vec3 nudge = position(moves.get(0));
            assertEquals(tracked, position(moves.get(1)));
            assertTrue(nudge.distanceTo(tracked) > SNAP_DISTANCE, "the nudge must snap");
            assertTrue(Math.abs(nudge.x - tracked.x) < SNAP_DISTANCE);
            assertTrue(Math.abs(nudge.y - tracked.y) < SNAP_DISTANCE);
            assertTrue(Math.abs(nudge.z - tracked.z) < SNAP_DISTANCE);

            // Each packet is answered from the packet handler, the nudge first.
            var setbacks = f.player.getSetbackTeleportUtil();
            assertEquals(2, setbacks.vehicleTeleports().queuedVehicleTeleportCount());
            assertTrue(setbacks.vehicleTeleports().checkVehicleTeleportQueue(VEHICLE, nudge.x, nudge.y, nudge.z)
                    .isTeleport());
            assertTrue(setbacks.vehicleTeleports().checkVehicleTeleportQueue(VEHICLE, tracked.x, tracked.y, tracked.z)
                    .isTeleport());
            assertEquals(0, setbacks.vehicleTeleports().queuedVehicleTeleportCount());
        }
    }

    @Test
    void theNudgePointsAwayFromAClientPositionJustOffTheTrackedOne() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 tracked = new Vec3(0.5, FLOOR_Y, 0.5);
            Vec3 client = new Vec3(0.5 + 4.0E-6, FLOOR_Y, 0.5 - 4.0E-6);
            addVehicle(f, EntityTypeIds.OAK_BOAT, client, tracked);

            List<ClientboundMoveVehicle> moves = mountMoves(f);

            assertEquals(2, moves.size());
            assertTrue(position(moves.get(0)).distanceTo(client) > SNAP_DISTANCE, "the nudge must snap");
            assertEquals(tracked, position(moves.get(1)));
        }
    }

    @Test
    void aResyncThatAlreadySnapsIsSentAlone() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 tracked = new Vec3(0.75, FLOOR_Y, 0.5);
            addVehicle(f, EntityTypeIds.OAK_BOAT, new Vec3(0.5, FLOOR_Y, 0.5), tracked);

            List<ClientboundMoveVehicle> moves = mountMoves(f);

            assertEquals(1, moves.size());
            assertEquals(tracked, position(moves.get(0)));
            assertEquals(1, f.player.getSetbackTeleportUtil().vehicleTeleports().queuedVehicleTeleportCount());
        }
    }

    /**
     * A boat the client already drives as sent stays where the client moved it, which the resync alone snaps: here a
     * second passenger boards behind the player.
     */
    @Test
    void aResyncThatAlreadySnapsADrivenVehicleIsSentAlone() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 tracked = new Vec3(0.75, FLOOR_Y, 0.5);
            addVehicle(f, EntityTypeIds.OAK_BOAT, new Vec3(0.5, FLOOR_Y, 0.5), tracked);
            f.addEntity(SECOND_PASSENGER, "minecraft:pig", new Vec3(1.5, FLOOR_Y, 0.5));
            f.pongThrough(f.player.lastTransactionSent.get());
            mountMoves(f);
            int queued = f.player.getSetbackTeleportUtil().vehicleTeleports().queuedVehicleTeleportCount();

            List<ClientboundMoveVehicle> moves = mountMoves(f, List.of(f.player.entityID, SECOND_PASSENGER));

            assertEquals(1, moves.size());
            assertEquals(tracked, position(moves.get(0)));
            assertEquals(
                    queued + 1, f.player.getSetbackTeleportUtil().vehicleTeleports().queuedVehicleTeleportCount());
        }
    }

    /**
     * A second passenger boards a boat that bobs at rest. The resync goes to where the server has the boat; when the
     * client handles it, the boat has bobbed to within 1.0E-5F of that, so ClientPacketListener#handleMoveVehicle leaves
     * it there and answers with the boat's own position, ahead of the tick's Rot and move.
     */
    @Test
    void anAnswerFromABoatTooCloseToSnapIsNotTheTicksMove() throws Exception {
        try (var f = secondPassengerBoards()) {
            f.pongThrough(f.player.lastTransactionSent.get() - 1);
            Vec3 bobbed = new Vec3(0.5, BOBBED_Y, 0.5);
            var answer = f.moveVehicle(bobbed, 0, 0, false);
            assertFalse(answer.isCancelled());
            assertEquals(
                    BOARDED_AT,
                    new Vec3(
                            answer.getPacket().position().x(),
                            answer.getPacket().position().y(),
                            answer.getPacket().position().z()),
                    "the server gets the position it sent");
            assertEquals(
                    bobbed, f.player.compensatedEntities.getEntity(VEHICLE).clientPhysicalPosition, "no snap");
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(0, tickMoves(f, new Vec3(0.5, NEXT_Y, 0.5)));
        }
    }

    @Test
    void anAnswerFartherThanTheClientLeavesTheBoatIsATickMove() throws Exception {
        try (var f = secondPassengerBoards()) {
            f.pongThrough(f.player.lastTransactionSent.get() - 1);
            assertFalse(answers(f, BOARDED_AT.add(0, 1.1E-5, 0), false));
            assertFalse(answers(f, BOARDED_AT.add(8.0E-6, 0, 8.0E-6), false));
        }
    }

    /** LocalPlayer#tick sends its move behind the Rot; the handler answers no packet before its flush's first ping. */
    @Test
    void aTickMoveOrAnEarlierOneNearTheResyncDoesNotAnswerIt() throws Exception {
        try (var f = secondPassengerBoards()) {
            Vec3 bobbed = new Vec3(0.5, BOBBED_Y, 0.5);
            assertFalse(answers(f, bobbed, false), "the ping before the resync is not answered yet");
            f.pongThrough(f.player.lastTransactionSent.get() - 1);
            assertFalse(answers(f, bobbed, true), "a tick move");
            assertTrue(answers(f, bobbed, false));
            assertFalse(answers(f, bobbed, false), "one answer for one resync");
        }
    }

    /** The nudge can end within 1.0E-5F of where a bobbing boat has moved since; neither packet then snaps it. */
    @Test
    void aBoatTooCloseToTheNudgeAndTheResyncAnswersBothFromItsPosition() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 tracked = new Vec3(0.6875, FLOOR_Y, 0.6875);
            addVehicle(f, EntityTypeIds.OAK_BOAT, tracked, tracked);
            Vec3 nudge = position(mountMoves(f).getFirst());
            Vec3 bobbed = new Vec3(tracked.x, nudge.y, tracked.z);
            assertTrue(nudge.distanceTo(bobbed) <= SNAP_DISTANCE);

            f.pongThrough(f.player.lastTransactionSent.get() - 1);
            assertTrue(answers(f, bobbed, false));
            assertTrue(answers(f, bobbed, false));
            assertFalse(answers(f, bobbed, false));
        }
    }

    /** ClientPacketListener#handleMoveVehicle compares positions from 1.21.2 on; an older client snaps every time. */
    @Test
    void aClientThatAlwaysSnapsAnswersOnlyFromThePacketsPosition() throws Exception {
        for (ClientVersion version : new ClientVersion[] {ClientVersion.V_1_21, ClientVersion.V_26_3}) {
            try (var f = new JavaTickFixture()) {
                JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
                Vec3 tracked = new Vec3(0.6875, FLOOR_Y, 0.6875);
                addVehicle(f, EntityTypeIds.OAK_BOAT, tracked, tracked);
                Vec3 first = position(mountMoves(f).getFirst());

                f.pongThrough(f.player.lastTransactionSent.get() - 1);
                boolean compares = version != ClientVersion.V_1_21;
                assertEquals(compares, answers(f, first.add(0, 4.0E-6, 0), false), version.toString());
                if (!compares) assertTrue(answers(f, first, false), "the packet's position");
            }
        }
    }

    private static final double BOARDED_Y = FLOOR_Y - 0.477;
    private static final double BOBBED_Y = BOARDED_Y + 4.0E-6;
    private static final double NEXT_Y = BOARDED_Y + 2.4E-5;
    private static final Vec3 BOARDED_AT = new Vec3(0.5, BOARDED_Y, 0.5);

    /** The client drives the boat, a tick's bob away from the server's position, when the second set_passengers goes. */
    private static JavaTickFixture secondPassengerBoards() throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        addVehicle(f, EntityTypeIds.OAK_BOAT, new Vec3(0.75, FLOOR_Y, 0.5), BOARDED_AT);
        f.addEntity(SECOND_PASSENGER, "minecraft:pig", new Vec3(1.5, FLOOR_Y, 0.5));
        f.setPassengers(VEHICLE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get() - 1);
        assertTrue(answers(f, BOARDED_AT, false));
        f.pongThrough(f.player.lastTransactionSent.get());
        place(f, BOARDED_Y + 1.1E-4);

        f.player.sendTransaction();
        assertEquals(1, mountMoves(f, List.of(f.player.entityID, SECOND_PASSENGER)).size());
        place(f, BOBBED_Y);
        return f;
    }

    /** The boat at {@code y}, as the client's last tick move left it. */
    private static void place(JavaTickFixture f, double y) {
        f.player.compensatedEntities.vehicles.applyControlledVehicleMove(
                f.player.compensatedEntities.getEntity(VEHICLE), new Vec3(0.5, y, 0.5), false, 0, 0);
    }

    private static boolean answers(JavaTickFixture f, Vec3 at, boolean tickMove) {
        return f.player.getSetbackTeleportUtil()
                .vehicleTeleports()
                .checkVehicleTeleportQueue(VEHICLE, at.x, at.y, at.z, tickMove)
                .isTeleport();
    }

    /** LocalPlayer#tick's Rot and move of the boat to {@code to}; TickTimer's violations. */
    private static double tickMoves(JavaTickFixture f, Vec3 to) {
        var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.moveVehicle(to, 0, 0, false);
        return f.player.checkManager.getCheck(TickTimer.class).violations;
    }

    /** Geyser's JavaMoveVehicleTranslator applies every MoveVehicle, so a Bedrock rider never gets the nudge. */
    @Test
    void aBedrockRiderGetsOnlyTheResyncPosition() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.movementPlatform = MovementPlatform.BEDROCK;
            Vec3 tracked = new Vec3(0.5, FLOOR_Y, 0.5);
            // Camels are not BedrockVehicleControl vehicles, so they keep the Java MoveVehicle resync.
            addVehicle(f, EntityTypeIds.CAMEL, tracked, tracked);
            ((PacketEntityHorse) f.player.compensatedEntities.getEntity(VEHICLE)).hasSaddle = true;

            List<ClientboundMoveVehicle> moves = mountMoves(f);

            assertEquals(1, moves.size());
            assertEquals(tracked, position(moves.get(0)));
            assertEquals(1, f.player.getSetbackTeleportUtil().vehicleTeleports().queuedVehicleTeleportCount());
        }
    }

    private static void addVehicle(JavaTickFixture f, int type, Vec3 client, Vec3 tracked) {
        f.player.compensatedEntities.addEntity(VEHICLE, type, client, 0, 0, 0);
        f.player.compensatedEntities.serverPositionsMap.put(
                VEHICLE, new TrackerData(tracked.x, tracked.y, tracked.z, 0, 0, type, 0));
    }

    /** The MoveVehicle packets a set_passengers mounting the local player writes after itself, in order. */
    private static List<ClientboundMoveVehicle> mountMoves(JavaTickFixture f) {
        return mountMoves(f, List.of(f.player.entityID));
    }

    private static List<ClientboundMoveVehicle> mountMoves(JavaTickFixture f, List<Integer> passengers) {
        var packet = new ClientboundSetPassengers(VEHICLE, passengers);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
        return event.writesAfter().stream()
                .map(CultWrite::packet)
                .filter(ClientboundMoveVehicle.class::isInstance)
                .map(ClientboundMoveVehicle.class::cast)
                .toList();
    }

    private static Vec3 position(ClientboundMoveVehicle move) {
        return new Vec3(
                move.position().x(), move.position().y(), move.position().z());
    }
}
