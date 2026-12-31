package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.PacketCodecUtil;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A correction names the place one simulated tick past the engine's. ClientPacketListener#handleMoveVehicle leaves a
 * vehicle within 1.0E-5 of it where the client's last tick put it and answers with that place.
 */
class VehicleCorrectionAnswerMovingTest {
    private static final int ROOT = 100;
    private static final Vec3 HIGH = new Vec3(0.5, FLOOR_Y + 40, 0.5);
    private static final int FALL_TICKS = 8;
    // Pig#getRiddenSpeed through LivingEntity#getFrictionInfluencedSpeed in the air.
    private static final float PIG_AIR_MOVE = (float) (0.25D * 0.225D) * 0.1F;

    private enum Mount {
        BOAT("minecraft:oak_boat"),
        HORSE("minecraft:horse"),
        PIG("minecraft:pig");

        final String type;

        Mount(String type) {
            this.type = type;
        }

        /**
         * The move of a tick in the air that starts with {@code velocity}: AbstractBoat#floatBoat, or
         * LivingEntity#travelInAir with the forward input Pig#getRiddenInput always gives.
         */
        Vec3 move(Vec3 velocity) {
            return switch (this) {
                case BOAT -> new Vec3(velocity.x * 0.9F, velocity.y - 0.04, velocity.z * 0.9F);
                case HORSE -> velocity;
                case PIG -> velocity.add(0, 0, PIG_AIR_MOVE);
            };
        }

        /** The velocity {@code move} leaves for the next tick. */
        Vec3 carried(Vec3 move) {
            return this == BOAT ? move : new Vec3(move.x * 0.91F, (move.y - 0.08) * 0.98F, move.z * 0.91F);
        }
    }

    static List<Arguments> mounts() {
        List<Arguments> rows = new ArrayList<>();
        for (Mount mount : Mount.values()) {
            for (var version : List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3)) {
                for (double beside : new double[] {0, 5.0E-6, 1.2E-5}) rows.add(Arguments.of(mount, version, beside));
            }
        }
        return rows;
    }

    /** The client's last tick before the answer left the falling vehicle {@code beside} the correction's target. */
    @ParameterizedTest
    @MethodSource("mounts")
    void aFallingVehicleGoesOnFromTheCorrection(Mount mount, ClientVersion version, double beside) throws Exception {
        try (Ride ride = Ride.fall(mount, version)) {
            JavaTickFixture f = ride.f;
            ride.rejectedTick();
            SetBackData setback = f.player.getSetbackTeleportUtil().getRequiredSetBack();
            Vec3 target = setback.getTeleportData().getLocation();
            assertTrue(target.distanceTo(ride.at) > 0.1, "the correction does not move the vehicle");
            ride.withheldTick(target.add(0, -beside, 0));

            int sent = ride.moves.size();
            Vec3 client = beside > 1.0E-5F ? target : target.add(0, -beside, 0);
            var answer = ride.answer(client);
            assertTrue(setback.isComplete(), "the answer was not accepted");
            assertFalse(answer.isCancelled());
            assertEquals(JavaTickFixture.vec3d(target), answer.getPacket().position());
            assertEquals(target, ride.root());
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(sent, ride.moves.size(), "the correction was sent again");

            Vec3 velocity = ride.motion();
            for (int tick = 0; tick < 3; tick++) {
                Vec3 move = mount.move(velocity);
                client = client.add(move);
                velocity = mount.carried(move);
                assertVehicleExact(f.rideTick(client, false), tick);
            }
        }
    }

    /** Each correction moves the vehicle on by its simulated tick. */
    @ParameterizedTest
    @MethodSource("mounts")
    void aVehicleCorrectedInARowKeepsFalling(Mount mount, ClientVersion version, double beside) throws Exception {
        try (Ride ride = Ride.fall(mount, version)) {
            double before = ride.at.y;
            for (int round = 0; round < 5; round++) {
                ride.rejectedTick();
                Vec3 target = ride.f
                        .player
                        .getSetbackTeleportUtil()
                        .getRequiredSetBack()
                        .getTeleportData()
                        .getLocation();
                ride.withheldTick(target.add(0, -beside, 0));
                var answer = ride.answer(beside > 1.0E-5F ? target : target.add(0, -beside, 0));
                ride.f.pongThrough(ride.f.player.lastTransactionSent.get());
                ride.at = ride.root();
                assertEquals(ride.at.y, answer.getPacket().position().y(), "the server has the vehicle elsewhere");
                assertTrue(ride.at.y < before - 0.1, "correction " + round + " left the vehicle at " + ride.at.y);
                before = ride.at.y;
            }
        }
    }

    /**
     * A place reported on one ride is not the vehicle's on the next: the server put the empty boat back where the
     * engine held it, so the next correction snaps it.
     */
    @Test
    void aPlaceReportedBeforeADismountAnswersNoLaterCorrection() throws Exception {
        try (Ride ride = Ride.fall(Mount.BOAT, ClientVersion.V_26_3)) {
            JavaTickFixture f = ride.f;
            ride.rejectedTick();
            SetBackData setback = f.player.getSetbackTeleportUtil().getRequiredSetBack();
            Vec3 target = setback.getTeleportData().getLocation();
            ride.withheldTick(target.add(0, -5.0E-6, 0));
            Vec3 held = ride.root();

            f.setPassengers(ROOT, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(f.player.inVehicle());
            var sync = new ClientboundEntityPositionSync(
                    ROOT, new PositionPath.Linear(JavaTickFixture.vec3d(held)), 0, 0, false);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, sync, false);
            f.player.packetEntityReplication.onEntityPositionSync(event, f.player, sync);
            event.tasksAfter().forEach(Runnable::run);
            f.setPassengers(ROOT, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());

            f.serverMoveVehicle(target, 0, 0);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.moveVehicle(target, 0, 0, false).answersTeleport(), "the snapped answer was refused");
            assertEquals(target, ride.root());
        }
    }

    private static final class Ride implements AutoCloseable {
        final JavaTickFixture f;
        final List<ClientboundMoveVehicle> moves = new ArrayList<>();
        final List<Vec3> motions = new ArrayList<>();
        Vec3 at = HIGH;

        private Ride(ClientVersion version) throws Exception {
            f = new JavaTickFixture(ProtocolVersion.MODEL, version);
            f.fixture.registrar.register(routes -> {
                routes.send(ClientboundPackets.MOVE_VEHICLE, PacketListenerPriority.LOW, (event, player, packet) -> {
                    moves.add(packet);
                    new PacketServerTeleport().onMoveVehicle(event, player, packet);
                });
                routes.send(ClientboundPackets.ENTITY_MOTION, PacketListenerPriority.LOW, (event, player, packet) -> {
                    if (packet.entityId() == ROOT) {
                        motions.add(new Vec3(
                                packet.velocity().x(),
                                packet.velocity().y(),
                                packet.velocity().z()));
                    }
                    player.packetEntityReplication.onSetEntityMotion(event, player, packet);
                });
            });
        }

        static Ride fall(Mount mount, ClientVersion version) throws Exception {
            Ride ride = new Ride(version);
            JavaTickFixture f = ride.f;
            f.place(HIGH, Vec3.ZERO);
            f.player.xRot = 0;
            f.player.yRot = 0;
            f.addEntity(ROOT, mount.type, HIGH);
            f.pongThrough(f.player.lastTransactionSent.get());
            if (mount == Mount.HORSE) {
                // AbstractHorse's DATA_ID_FLAGS with FLAG_TAME.
                f.player.compensatedEntities.updateEntityMetadata(
                        ROOT, List.of(new EntityMetadata.Entry(18, (byte) 0x02, ByteBuffer.allocate(0))));
            }
            if (mount != Mount.BOAT) {
                f.equip(ROOT, EquipmentSlot.SADDLE, ItemUtil.modelItems().stack("minecraft:saddle", 1));
                f.player.getInventory().inventory.setHeldItem(
                        ItemUtil.modelItems().stack("minecraft:carrot_on_a_stick", 1));
            }
            f.setPassengers(ROOT, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (ClientboundMoveVehicle move : List.copyOf(ride.moves)) {
                f.moveVehicle(HIGH, move.yaw(), move.pitch(), false);
            }
            Vec3 velocity = Vec3.ZERO;
            for (int tick = 0; tick < FALL_TICKS; tick++) {
                Vec3 move = mount.move(velocity);
                ride.at = ride.at.add(move);
                velocity = mount.carried(move);
                assertVehicleExact(f.rideTick(ride.at, false), tick);
            }
            return ride;
        }

        Vec3 root() {
            return f.player.compensatedEntities.getEntity(ROOT).clientPhysicalPosition;
        }

        /** The vehicle hangs in the air for a tick, which the engine corrects. */
        void rejectedTick() {
            PredictionResult result = f.rideTick(at, false);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), JavaTickFixture.describe(result));
        }

        void withheldTick(Vec3 to) {
            var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, false, false, false, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
            assertTrue(f.moveVehicle(to, 0, 0, false).isCancelled(), "the server got the withheld tick");
            f.tickEnd();
        }

        PacketReceiveEvent<ServerboundMoveVehicle> answer(Vec3 from) {
            f.pongThrough(f.player.lastTransactionSent.get());
            return f.moveVehicle(from, moves.getLast().yaw(), moves.getLast().pitch(), false);
        }

        Vec3 motion() {
            return PacketCodecUtil.clientVelocityFromObserved(
                    ProtocolVersion.MODEL, f.player.getClientVersion(), motions.getLast());
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
