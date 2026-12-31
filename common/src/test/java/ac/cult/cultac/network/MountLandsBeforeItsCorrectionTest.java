package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.packetentity.PacketEntityRideable;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import io.netty.util.ReferenceCountUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;

/** A ridden pig or strider that falls while a correction is on its way to its client. */
class MountLandsBeforeItsCorrectionTest {
    private static final int MOUNT = 100;
    private static final double GROUNDED_Y = -0.0784000015258789;

    /** Pig and Strider#getRiddenSpeed; a strider out of lava is cold: 0.175 less 0.34F of it, times 0.35F. */
    private static float speed(boolean pigs) {
        return (float) (pigs ? 0.25D * 0.225D : (0.175D + 0.175D * -0.34F) * 0.35F);
    }

    /**
     * The mount lands while the client has not handled the correction. ClientPacketListener#handleMoveVehicle leaves
     * its onGround, so its first tick back above the floor travels as on the ground.
     */
    @ParameterizedTest
    @MethodSource("mounts")
    void aMountPutBackAboveWhereItLandedRidesOn(ClientVersion client, boolean pigs) throws Exception {
        Vec3 start = new Vec3(0.5, FLOOR_Y + 6.0, 0.5);
        int landing = 0;
        for (double y = start.y, fall = GROUNDED_Y; y > FLOOR_Y; fall = (fall - 0.08) * 0.98F, landing++) y += fall;
        for (int before = 1; before <= 3; before++) {
            for (int after = 0; after <= 2; after++) {
                try (Ride ride = new Ride(falling(client, pigs, start))) {
                    String at = before + " before the landing, " + after + " after, tick ";
                    for (int i = 0; i < landing - before; i++) assertExact(ride.tick(speed(pigs)), at + "falling " + i);
                    ride.f.resetTimerBalances();
                    ride.correct();
                    for (int i = 0; i < before + after; i++) {
                        assertTrue(ride.tick(speed(pigs)).event().isCancelled());
                    }
                    assertTrue(ride.onGround, "it did not land");
                    ride.read();
                    assertTrue(ride.at.y > FLOOR_Y + 0.3, "it was not put back above the floor");
                    ride.f.resetTimerBalances();
                    for (int i = 0; i < 15; i++) assertExact(ride.tick(speed(pigs)), at + i);
                }
            }
        }
    }

    /** The mount falls on after the correction, however many ticks it fell before its client handled it. */
    @ParameterizedTest
    @MethodSource("mounts")
    void aMountPutBackInTheAirTravelsInTheAir(ClientVersion client, boolean pigs) throws Exception {
        Vec3 start = new Vec3(0.5, FLOOR_Y + 60.0, 0.5);
        for (int withheld = 0; withheld <= 5; withheld++) {
            try (Ride ride = new Ride(falling(client, pigs, start))) {
                for (int i = 0; i < 7; i++) assertExact(ride.tick(speed(pigs)), "falling " + i);
                ride.f.resetTimerBalances();
                ride.correct();
                for (int i = 0; i < withheld; i++) ride.tick(speed(pigs));
                ride.read();
                ride.f.resetTimerBalances();
                for (int i = 0; i < 12; i++) assertExact(ride.tick(speed(pigs)), withheld + " withheld, " + i);
            }
        }
    }

    private static void assertExact(Move move, String at) {
        PredictionResult result = move.result();
        double missed = result.getTarget().distanceTo(result.getAcceptedClosestToTarget());
        assertFalse(move.event().isCancelled(), at + " refused");
        assertTrue(
                result.getFlags().isEmpty() && !result.isExempt() && missed < 1.0E-5,
                at + " " + JavaTickFixture.describe(result) + " missed by " + missed);
    }

    private static Stream<Arguments> mounts() {
        return Stream.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3, ClientVersion.V_26_4)
                .flatMap(client -> Stream.of(Arguments.of(client, true), Arguments.of(client, false)));
    }

    private static JavaTickFixture falling(ClientVersion client, boolean pigs, Vec3 start) throws Exception {
        var f = new JavaTickFixture(
                switch (client) {
                    case V_26_2 -> ProtocolVersion.V26_2;
                    case V_26_3 -> ProtocolVersion.MODEL;
                    case V_26_4 -> ProtocolVersion.V26_4;
                    default -> ProtocolVersion.V1_21_11;
                },
                client);
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.fixture.registrar.register(routes -> {
            routes.send(
                    ClientboundPackets.MOVE_VEHICLE,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> new PacketServerTeleport().onMoveVehicle(event, player, packet));
            routes.send(
                    ClientboundPackets.ENTITY_MOTION,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> player.packetEntityReplication.onSetEntityMotion(event, player, packet));
        });
        f.place(start, Vec3.ZERO);
        int type = pigs ? EntityTypeIds.PIG : EntityTypeIds.STRIDER;
        f.player.compensatedEntities.addEntity(MOUNT, type, start, 0, 0, 0);
        var mount = (PacketEntityRideable) f.player.compensatedEntities.getEntity(MOUNT);
        mount.hasSaddle = true;
        String item = pigs ? "minecraft:carrot_on_a_stick" : "minecraft:warped_fungus_on_a_stick";
        f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack(item, 1));
        f.setPassengers(MOUNT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.pongThrough(f.player.sendTrailingTransaction());
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, GROUNDED_Y, 0));
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.FALSE);
        return f;
    }

    private record Move(PredictionResult result, PacketReceiveEvent<ServerboundMoveVehicle> event) {}

    /** The ridden mount as the client holds it, facing along z. */
    private static final class Ride implements AutoCloseable {
        final JavaTickFixture f;
        Vec3 at;
        Vec3 motion = new Vec3(0, GROUNDED_Y, 0);
        boolean onGround;

        Ride(JavaTickFixture f) {
            this.f = f;
            this.at = f.player.compensatedEntities.getEntity(MOUNT).clientPhysicalPosition;
        }

        Move tick(float speed) {
            travel(speed);
            return send();
        }

        /** LocalPlayer#tick's rider Rot and vehicle move, and the tick end. */
        Move send() {
            var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, false, false, false, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
            var event = f.moveVehicle(at, 0, 0, onGround);
            f.tickEnd();
            return new Move(f.player.checkManager.getSimulationProcessor().getLastPrediction(), event);
        }

        /** LivingEntity#aiStep and #travelInAir; Entity#collide takes the fall before the horizontal move. */
        void travel(float speed) {
            double z = Math.abs(motion.z) < 0.003 ? 0 : motion.z;
            double y = Math.abs(motion.y) < 0.003 ? 0 : motion.y;
            z += onGround ? speed * (0.21600002F / (0.6F * 0.6F * 0.6F)) : speed * 0.1F;
            boolean lands = y < 0 && at.y + y <= FLOOR_Y;
            double move = lands ? FLOOR_Y - at.y : y;
            at = at.add(0, move, z);
            motion = new Vec3(0, ((lands ? 0 : move) - 0.08) * 0.98F, z * (onGround ? 0.6F * 0.91F : 0.91F));
            onGround = lands;
        }

        /** A correction to where the mount is, as a timer check sends it. */
        void correct() {
            f.pongThrough(f.player.lastTransactionSent.get());
            written();
            f.player.getSetbackTeleportUtil().executeNonSimulatingSetback();
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), "no correction is pending");
            assertEquals(
                    at,
                    f.player
                            .getSetbackTeleportUtil()
                            .getRequiredSetBack()
                            .getTeleportData()
                            .getLocation());
        }

        /** ClientPacketListener's handlers for all that was written, in packet order. */
        void read() {
            SetBackData correction = f.player.getSetbackTeleportUtil().getRequiredSetBack();
            for (Object packet : written()) {
                switch (packet) {
                    case ClientboundPing ping -> f.pongThrough(f.player.lastTransactionReceived.get() + 1);
                    case ClientboundMoveVehicle snap -> {
                        Vec3 to = vec3(snap.position());
                        if (to.distanceTo(at) > 1.0E-5F) at = to;
                        f.moveVehicle(at, 0, 0, onGround);
                    }
                    case ClientboundEntityMotion moved
                    when moved.entityId() == MOUNT -> motion = vec3(moved.velocity());
                    default -> {}
                }
            }
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(correction.isComplete(), "the answer was not accepted");
        }

        private List<Object> written() {
            f.fixture.channel.runPendingTasks();
            f.fixture.channel.flushOutbound();
            List<Object> written = new ArrayList<>();
            Object message;
            while ((message = f.fixture.channel.readOutbound()) != null) {
                if (!(message instanceof ByteBuf frame)) {
                    ReferenceCountUtil.release(message);
                    continue;
                }
                try {
                    int id = Wire.readVarInt(frame);
                    if (f.fixture.codec.typeOf(PacketDirection.CLIENTBOUND, id)
                            != ClientboundPackets.BUNDLE_DELIMITER) {
                        written.add(f.fixture.codec.read(PacketDirection.CLIENTBOUND, id, frame));
                    }
                } finally {
                    frame.release();
                }
            }
            return written;
        }

        private static Vec3 vec3(Vec3d value) {
            return new Vec3(value.x(), value.y(), value.z());
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
