package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * ClientPacketListener#handleMoveVehicle snaps the controlled root to a move_vehicle more than 1.0E-5 away and answers
 * with ServerboundMoveVehiclePacket#fromEntity, so the answer is the packet's exact position. The engine and the server
 * take the queued target for an accepted answer, never the client's coordinates beside it.
 */
class VehicleCorrectionAnswerTest {
    private static final int BOAT = 100;
    private static final double HALF = 0.6875;
    // Wall blocks at z = 2, boat flush against its face at z = 2 - HALF.
    private static final Vec3 FLUSH = new Vec3(0.5, FLOOR_Y, 2 - HALF);
    private static final Vec3 OPEN = new Vec3(0.5, FLOOR_Y, -2.5);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput BACKWARD =
            new ServerboundPlayerInput(false, true, false, false, false, false, false);
    private static final ServerboundPlayerInput RELEASED =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    private record Rig(JavaTickFixture f, List<ClientboundMoveVehicle> moves) {
        Vec3 root() {
            return f.player.compensatedEntities.getEntity(BOAT).clientPhysicalPosition;
        }
    }

    private static Rig rig(ServerboundPlayerInput input) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        List<ClientboundMoveVehicle> moves = new ArrayList<>();
        f.fixture.registrar.register(routes -> routes.send(
                ClientboundPackets.MOVE_VEHICLE, PacketListenerPriority.LOW, (event, player, packet) -> {
                    moves.add(packet);
                    new PacketServerTeleport().onMoveVehicle(event, player, packet);
                }));
        for (int x = -3; x <= 3; x++) {
            for (int y = FLOOR_Y; y <= FLOOR_Y + 2; y++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, y, 2), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        f.place(FLUSH, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, FLUSH, 0, 0, 0);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.input(input);
        for (int i = 0; i < 4; i++) JavaTickFixture.assertVehicleExact(f.rideTick(FLUSH, true), i);
        return new Rig(f, moves);
    }

    /** Pushes 0.3 into the wall and answers the setback at its target plus {@code offset} along z; the target. */
    private static Vec3 setbackAndAnswer(Rig r, double offset) {
        JavaTickFixture f = r.f();
        PredictionResult push = f.rideTick(FLUSH.add(0, 0, 0.3), true);
        assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), JavaTickFixture.describe(push));
        SetBackData setback = f.player.getSetbackTeleportUtil().getRequiredSetBack();
        Vec3 target = setback.getTeleportData().getLocation();
        f.pongThrough(f.player.lastTransactionSent.get());
        ClientboundMoveVehicle snap = r.moves().getLast();
        PacketReceiveEvent<ServerboundMoveVehicle> answer =
                f.moveVehicle(target.add(0, 0, offset), snap.yaw(), snap.pitch(), true);
        assertTrue(setback.isComplete(), "the answer was not accepted");
        assertFalse(answer.isCancelled());
        assertPosition(target, answer.getPacket().position());
        f.tickEnd();
        return target;
    }

    private static void assertPosition(Vec3 expected, Vec3d actual) {
        assertEquals(expected.x, actual.x());
        assertEquals(expected.y, actual.y());
        assertEquals(expected.z, actual.z());
    }

    @Test
    void anExactSetbackAnswerKeepsTheWallSolid() throws Exception {
        Rig r = rig(FORWARD);
        try (JavaTickFixture f = r.f()) {
            Vec3 target = setbackAndAnswer(r, 0);
            assertEquals(FLUSH.z, target.z, 1.0E-6);
            assertEquals(target, r.root());
            JavaTickFixture.assertVehicleExact(f.rideTick(target, true), 0);
            JavaTickFixture.assertRejected(f.rideTick(target.add(0, 0, 0.04), true), "VehicleOffset");
        }
    }

    /**
     * Whether the client snapped onto the correction or already stood at its target, ServerboundMoveVehiclePacket
     * #fromEntity answers with the target itself. An answer beside it is dropped and the correction sent again; the
     * boat stays at the target, and the exact answer completes the setback.
     */
    @Test
    void aSetbackAnswerBesideItsTargetLeavesTheBoatAtTheTarget() throws Exception {
        Rig r = rig(FORWARD);
        try (JavaTickFixture f = r.f()) {
            PredictionResult push = f.rideTick(FLUSH.add(0, 0, 0.3), true);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), JavaTickFixture.describe(push));
            SetBackData setback = f.player.getSetbackTeleportUtil().getRequiredSetBack();
            Vec3 target = setback.getTeleportData().getLocation();
            f.pongThrough(f.player.lastTransactionSent.get());
            ClientboundMoveVehicle snap = r.moves().getLast();
            int sent = r.moves().size();
            PacketReceiveEvent<ServerboundMoveVehicle> beside =
                    f.moveVehicle(target.add(0, 0, 9.9E-6), snap.yaw(), snap.pitch(), true);
            assertFalse(setback.isComplete(), "an answer beside the target completed the setback");
            assertTrue(beside.isCancelled());
            assertEquals(sent + 1, r.moves().size(), "the correction was not sent again");
            assertPosition(target, r.moves().getLast().position());
            assertEquals(target, r.root());
            f.tickEnd();

            f.pongThrough(f.player.lastTransactionSent.get());
            ClientboundMoveVehicle again = r.moves().getLast();
            PacketReceiveEvent<ServerboundMoveVehicle> answer = f.moveVehicle(target, again.yaw(), again.pitch(), true);
            assertFalse(answer.isCancelled());
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "the exact answer was not accepted");
            f.tickEnd();
            assertEquals(target, r.root());
            JavaTickFixture.assertRejected(f.rideTick(target.add(0, 0, 9.9E-6 + 0.04), true), "VehicleOffset");
        }
    }

    @Test
    void aSnappedServerVehicleMoveAnsweredBesideItsTargetIsNotAccepted() throws Exception {
        Rig r = rig(RELEASED);
        try (JavaTickFixture f = r.f()) {
            f.serverMoveVehicle(OPEN, 0, 0);
            f.pongThrough(f.player.lastTransactionSent.get());
            PacketReceiveEvent<ServerboundMoveVehicle> answer = f.moveVehicle(OPEN.add(0, 0, 5.0E-6), 0, 0, true);
            assertFalse(answer.answersTeleport());
            assertEquals(1, f.player.getSetbackTeleportUtil().vehicleTeleports().queuedVehicleTeleportCount());
        }
    }

    /** The rider's client ticks once more before the correction reaches it, too short a move to be snapped back from. */
    @ParameterizedTest
    @ValueSource(doubles = {0, 2.0E-7, 8.0E-6, 1.2E-5})
    void aCorrectionIsAnsweredFromTheClientsLastPlaceUnlessItSnaps(double moved) throws Exception {
        Rig r = rig(RELEASED);
        try (JavaTickFixture f = r.f()) {
            f.player.getSetbackTeleportUtil().executeForceResync("test");
            SetBackData setback = f.player.getSetbackTeleportUtil().getRequiredSetBack();
            Vec3 target = setback.getTeleportData().getLocation();
            Vec3 client = target.add(0, 0, -moved);
            var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, true, false, false, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
            assertTrue(f.moveVehicle(client, 0, 0, true).isCancelled());
            f.tickEnd();

            f.pongThrough(f.player.lastTransactionSent.get());
            ClientboundMoveVehicle snap = r.moves().getLast();
            int sent = r.moves().size();
            if (target.distanceTo(client) > 1.0E-5F) client = target;
            var answer = f.moveVehicle(client, snap.yaw(), snap.pitch(), true);
            assertTrue(setback.isComplete(), "the answer was not accepted");
            assertFalse(answer.isCancelled());
            assertPosition(target, answer.getPacket().position());
            assertEquals(target, r.root());
            f.tickEnd();
            assertEquals(sent, r.moves().size(), "the correction was sent again");
        }
    }

    /**
     * A boat that turns where it stands is already at its correction's target, so handleMoveVehicle leaves it the yaw
     * its own ticks turned it to, and it drives off along that. {@code corrected}: the correction follows a tick of it.
     */
    @ParameterizedTest
    @CsvSource({"0, false", "1, false", "3, false", "1, true", "3, true"})
    void aBoatTurningInPlaceDrivesOffAlongItsOwnYaw(int withheld, boolean corrected) throws Exception {
        Rig r = rig(RELEASED);
        try (JavaTickFixture f = r.f()) {
            float yaw = 0;
            float turn = 20;
            f.player.boatData.deltaRotation = turn;
            if (corrected) {
                turn *= 0.6F;
                yaw += turn;
                f.player.xRot = yaw;
                f.rideTick(FLUSH.add(0, 0, 0.3), true);
                assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
            } else {
                f.player.getSetbackTeleportUtil().executeForceResync("test");
            }
            SetBackData setback = f.player.getSetbackTeleportUtil().getRequiredSetBack();
            Vec3 target = setback.getTeleportData().getLocation();
            for (int tick = 0; tick < withheld; tick++) {
                turn *= 0.6F;
                yaw += turn;
                var rot = new ServerboundMovePlayer(0, 0, 0, yaw, 0, true, false, false, true);
                f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
                assertTrue(f.moveVehicle(target, yaw, 0, true).isCancelled());
                f.tickEnd();
            }
            f.pongThrough(f.player.lastTransactionSent.get());
            var answer = f.moveVehicle(target, yaw, 0, true);
            assertTrue(setback.isComplete(), "the answer was not accepted");
            assertEquals(yaw, answer.getPacket().yaw(), 1.0E-4F);
            assertEquals(yaw, f.player.compensatedEntities.getEntity(BOAT).clientPhysicalYaw, 1.0E-4F);
            f.tickEnd();

            f.input(BACKWARD);
            Vec3 at = target;
            Vec3 velocity = Vec3.ZERO;
            for (int tick = 0; tick < 6; tick++) {
                turn *= 0.6F;
                yaw += turn;
                float thrust = tick == 0 ? 0 : -0.005F;
                velocity = new Vec3(
                        velocity.x * 0.6F + f.player.trigHandler.sin(-yaw * ((float) Math.PI / 180F)) * thrust,
                        0,
                        velocity.z * 0.6F + f.player.trigHandler.cos(yaw * ((float) Math.PI / 180F)) * thrust);
                at = at.add(velocity);
                f.player.xRot = yaw;
                JavaTickFixture.assertVehicleExact(f.rideTick(at, true), tick);
            }
        }
    }
}
