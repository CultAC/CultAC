package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsVehicle;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.WorldPackets.TimeUpdate;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The server takes the rider of a running mount off and seats it again in one tick. Until the client handles
 * these packets it goes on riding: LocalPlayer#sendChanges sends the moves of the ride before them, with the rider's input.
 */
class ReseatWhileRidingTest {
    private static final int MOUNT = 100;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 BESIDE = new Vec3(2.5, FLOOR_Y, 0.5);
    private static final double GROUNDED_Y = -0.0784000015258789;
    private static final float SPEED = 0.225F;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    @ParameterizedTest
    @MethodSource("rides")
    void theMovesBeforeTheReseatCarryTheRidersInput(
            ProtocolVersion protocol, ClientVersion version, String type, int late) throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            var c = ride(f, type);
            c.seat(List.of());
            c.seat(List.of(f.player.entityID));
            for (int i = 0; i < late; i++) c.tick("late " + i);
        }
    }

    /** A move beyond the ride's own speed flags before the reseat's answer as in any ride. */
    @ParameterizedTest
    @MethodSource("rides")
    void aFasterMoveBeforeTheReseatFlags(ProtocolVersion protocol, ClientVersion version, String type, int late)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            var c = ride(f, type);
            c.seat(List.of());
            c.seat(List.of(f.player.entityID));
            for (int i = 0; i < late; i++) c.tick("late " + i);
            c.vx += 0.1;
            c.travel();
            f.rideTick(c.mount, true);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** The rider holds W on a mount that has run for 12 exact ticks. */
    private static Client ride(JavaTickFixture f, String type) throws Exception {
        f.player.platformPlayer = MountDuringLinearInterpolationTest.inWorld();
        f.player.setExperimentalChecks(true);
        f.playerPosition(BESIDE, Vec3.ZERO, Set.of());
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.addEntity(MOUNT, "minecraft:" + type, START);
        f.pongThrough(f.player.lastTransactionSent.get());
        // A camel whose last pose change is recent does not walk.
        f.player.compensatedWorld.applyClientTime(new TimeUpdate(10_000L, Map.of()));
        var horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(MOUNT);
        horse.onGround = true;
        horse.hasSaddle = true;
        horse.isTame = true;
        horse.movementSpeedAttribute = SPEED;
        for (int i = 0; i < 3; i++) f.statusTick(true, false);
        var c = new Client(f);
        c.seat(List.of(f.player.entityID));
        c.handleAll();
        f.pongThrough(f.player.sendTrailingTransaction());
        f.input(FORWARD);
        f.tickEnd();
        c.vx = 0;
        c.fall = GROUNDED_Y;
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, GROUNDED_Y, 0));
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        for (int i = 0; i < 12; i++) assertVehicleExact(c.tick("ride " + i), i);
        return c;
    }

    /** The client's side of the ride along +z. */
    private static final class Client {
        final JavaTickFixture f;
        final Queue<Runnable> sent = new ArrayDeque<>();
        Vec3 mount = START;
        double vx;
        double fall;
        boolean seated;

        Client(JavaTickFixture f) {
            this.f = f;
        }

        void seat(List<Integer> passengers) {
            boolean seats = passengers.contains(f.player.entityID);
            int before = f.player.lastTransactionSent.get();
            var packet = new ClientboundSetPassengers(MOUNT, passengers);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
            f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
            var writes = List.copyOf(event.getWritesAfterSend());
            event.tasksAfter().forEach(Runnable::run);
            int after = f.player.lastTransactionSent.get();
            sent.add(() -> {
                f.pongThrough(before);
                if (seated && !seats) f.place(BESIDE, Vec3.ZERO);
                seated = seats;
                for (var write : writes) {
                    if (write.packet() instanceof ClientboundEntityMotion motion && motion.entityId() == MOUNT) {
                        vx = motion.velocity().z();
                        fall = motion.velocity().y();
                    } else if (write.packet() instanceof ClientboundMoveVehicle move && seated) {
                        Vec3 to = new Vec3(
                                move.position().x(),
                                move.position().y(),
                                move.position().z());
                        if (to.distanceTo(mount) > 1.0E-5F) mount = to;
                        f.moveVehicle(mount, 0, 0, true);
                    }
                }
                f.pongThrough(after);
            });
        }

        void handleAll() {
            while (!sent.isEmpty()) sent.poll().run();
        }

        void travel() {
            vx += SPEED * 0.98F;
            mount = mount.add(0, 0, vx);
            vx *= 0.6F * 0.91F;
        }

        PredictionResult tick(String when) {
            boolean ground = fall < 0;
            travel();
            fall = GROUNDED_Y;
            PredictionResult result = f.rideTick(mount, ground);
            for (Class<? extends Check> check :
                    List.of(VehicleOffset.class, VehicleGround.class, OffsetHandler.class, BadPacketsVehicle.class)) {
                assertEquals(
                        0,
                        f.player.checkManager.getCheck(check).violations,
                        when + " " + check.getSimpleName() + " " + JavaTickFixture.describe(result));
            }
            return result;
        }
    }

    private static Stream<Arguments> rides() {
        return Stream.of("horse", "donkey", "camel")
                .flatMap(type -> Stream.of(1, 2, 4)
                        .flatMap(late -> Stream.of(
                                Arguments.of(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11, type, late),
                                Arguments.of(ProtocolVersion.V26_2, ClientVersion.V_26_2, type, late))));
    }
}
