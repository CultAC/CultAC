package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsVehicle;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * ClientPacketListener#handleEntityPositionSync and #handleTeleportEntity move a mount without the player on it like any
 * other entity. The server's packets reach the client in their order, so a move behind the dismount does, also when the
 * server seats the player or somebody else again before the client handles any of them.
 */
class MoveAfterDismountTest {
    private static final int MOUNT = 100;
    private static final int OTHER = 102;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 MOVED = new Vec3(1.0, FLOOR_Y, 1.25);
    private static final Vec3 BESIDE = new Vec3(-2.5, FLOOR_Y, 0.5);

    /** A client whose rider holds no key, so its mount stays where the server's moves leave it. */
    private static final class Client implements AutoCloseable {
        final JavaTickFixture f;
        final boolean boat;
        final Queue<Runnable> sent = new ArrayDeque<>();
        Vec3 mount = START;
        Vec3 target;
        int steps;
        double fallSpeed;
        boolean seated;

        Client(ProtocolVersion protocol, ClientVersion version, String type) throws Exception {
            f = new JavaTickFixture(protocol, version);
            boat = type.endsWith("boat");
            f.player.platformPlayer = MountDuringLinearInterpolationTest.inWorld();
            f.player.setExperimentalChecks(true);
            f.playerPosition(BESIDE, Vec3.ZERO, Set.of());
            f.player.xRot = 0;
            f.player.yRot = 0;
            f.addRemotePlayer(OTHER, BESIDE.add(-2, 0, 0), GameMode.SURVIVAL);
            f.addEntity(MOUNT, "minecraft:" + type, START);
            f.pongThrough(f.player.lastTransactionSent.get());
            var entity = f.player.compensatedEntities.getEntity(MOUNT);
            entity.onGround = true;
            if (entity instanceof PacketEntityHorse horse) {
                horse.hasSaddle = true;
                horse.isTame = true;
            }
            for (int i = 0; i < 3; i++) tick();
            for (Class<? extends Check> check : List.of(
                    VehicleOffset.class, VehicleGround.class, OffsetHandler.class, BadPacketsVehicle.class)) {
                f.player.checkManager.getCheck(check).violations = 0;
            }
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
                    if (write.packet() instanceof ClientboundEntityMotion motion) {
                        fallSpeed = motion.velocity().y();
                    } else if (write.packet() instanceof ClientboundMoveVehicle move && seated) {
                        // ClientPacketListener#handleMoveVehicle leaves the path unless it ends there, and answers.
                        Vec3 to = new Vec3(
                                move.position().x(), move.position().y(), move.position().z());
                        if (to.distanceTo(report()) > 1.0E-5F) {
                            steps = 0;
                            mount = to;
                        }
                        f.moveVehicle(report(), 0, 0, true);
                    }
                }
                f.pongThrough(after);
            });
        }

        void sync(Vec3 to) {
            var packet = new ClientboundEntityPositionSync(MOUNT, new PositionPath.Linear(vec3d(to)), 0F, 0F, true);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
            f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            moved(to);
        }

        void teleport(Vec3 to) {
            var packet = new ClientboundTeleportEntity(MOUNT, vec3d(to), Vec3d.ZERO, 0, 0, Set.of(), true);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.TELEPORT_ENTITY, packet, false);
            f.player.packetEntityReplication.onTeleportEntity(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            moved(to);
        }

        private void moved(Vec3 to) {
            f.player.sendTransaction();
            int proof = f.player.lastTransactionSent.get();
            sent.add(() -> {
                assertFalse(seated, "the client leaves such a move out");
                target = to;
                steps = 3;
                f.pongThrough(proof);
            });
        }

        void handleAll() {
            while (!sent.isEmpty()) sent.poll().run();
        }

        Vec3 report() {
            return steps > 0 ? target : mount;
        }

        void tick() {
            if (steps > 0) mount = mount.lerp(target, 1.0 / steps--);
            if (!seated) {
                f.statusTick(true, false);
                return;
            }
            // A mount at rest that doesn't fall finds no floor in Entity#move. AbstractBoat#floatBoat pulls it down first.
            boolean onGround = boat || fallSpeed < 0;
            fallSpeed = -0.0784000015258789;
            var result = f.rideTick(report(), onGround);
            assertFalse(result.hasFlag(VehicleOffset.class), describe(result));
        }

        void assertClean() {
            var entity = f.player.compensatedEntities.getEntity(MOUNT);
            assertTrue(
                    entity.clientPhysicalPosition.distanceTo(mount) < 1.0E-6,
                    "engine " + entity.clientPhysicalPosition + ", client " + mount);
            for (Class<? extends Check> check : List.of(
                    VehicleOffset.class, VehicleGround.class, OffsetHandler.class, BadPacketsVehicle.class)) {
                assertEquals(0, f.player.checkManager.getCheck(check).violations, check.getSimpleName());
            }
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "corrected");
        }

        void ticks(int count) {
            for (int i = 0; i < count; i++) {
                tick();
                assertClean();
            }
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }

    @ParameterizedTest
    @MethodSource("mounts")
    void aMoveBetweenTwoRidesInOneTickReachesTheMount(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (boolean teleports : new boolean[] {false, true}) {
            try (var c = riding(protocol, version, type)) {
                c.seat(List.of());
                if (teleports) c.teleport(MOVED);
                else c.sync(MOVED);
                c.seat(List.of(c.f.player.entityID));
                c.handleAll();
                c.ticks(6);
                assertEquals(0, c.mount.distanceTo(MOVED), 1.0E-9);
            } catch (AssertionError e) {
                throw new AssertionError("teleports " + teleports, e);
            }
        }
    }

    @ParameterizedTest
    @MethodSource("mounts")
    void aMoveRightAfterTheDismountReachesTheMount(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (boolean teleports : new boolean[] {false, true}) {
            for (int off = 1; off <= 4; off++) {
                try (var c = riding(protocol, version, type)) {
                    c.seat(List.of());
                    if (teleports) c.teleport(MOVED);
                    else c.sync(MOVED);
                    c.handleAll();
                    c.ticks(off);
                    c.seat(List.of(c.f.player.entityID));
                    c.handleAll();
                    c.ticks(6);
                } catch (AssertionError e) {
                    throw new AssertionError("teleports " + teleports + ", off " + off, e);
                }
            }
        }
    }

    @ParameterizedTest
    @MethodSource("mounts")
    void aMoveUnderSomebodyElseReachesTheMount(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        try (var c = riding(protocol, version, type)) {
            c.seat(List.of(OTHER));
            c.sync(MOVED);
            c.handleAll();
            c.ticks(4);
            c.seat(List.of());
            c.seat(List.of(c.f.player.entityID));
            c.handleAll();
            c.ticks(4);
        }
    }

    private static Client riding(ProtocolVersion protocol, ClientVersion version, String type) throws Exception {
        var c = new Client(protocol, version, type);
        c.seat(List.of(c.f.player.entityID));
        c.handleAll();
        c.ticks(5);
        return c;
    }

    private static Stream<Arguments> mounts() {
        return Stream.of("horse", "donkey", "camel", "oak_boat")
                .flatMap(type -> Stream.of(
                        Arguments.of(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11, type),
                        Arguments.of(ProtocolVersion.V26_2, ClientVersion.V_26_2, type)));
    }
}
