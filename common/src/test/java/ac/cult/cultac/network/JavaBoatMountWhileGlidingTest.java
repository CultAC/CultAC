package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPacket;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * A rider gets into a boat put on water that still glides to the server's last position, at the heights a server puts it
 * down. ServerboundMoveVehiclePacket#fromEntity reports the glide's target while steps remain, and the next interpolate
 * carries the boat's own travel into it; from 26.3 only a travel whose squared length is past 1.0E-5F.
 */
class JavaBoatMountWhileGlidingTest {
    private static final int BOAT = 100;
    private static final int MINECART = 101;
    private static final double SPAWN = 0.88888889551163;
    private static final double SEAT = -0.4125;

    @ParameterizedTest(name = "{0} water {1} glide {2} observe {3}")
    @CsvSource({
        "V_1_21_11, 62, 0, true", "V_1_21_11, 62, 0, false", "V_1_21_11, 62, 1, true", "V_1_21_11, 62, 1, false",
        "V_1_21_11, 62, 2, true", "V_1_21_11, 62, 2, false", "V_1_21_11, 72, 0, true", "V_1_21_11, 72, 0, false",
        "V_1_21_11, 72, 1, true", "V_1_21_11, 72, 1, false", "V_1_21_11, 72, 2, true", "V_1_21_11, 72, 2, false",
        "V_26_2, 62, 0, true", "V_26_2, 62, 0, false", "V_26_2, 62, 1, true", "V_26_2, 62, 1, false",
        "V_26_2, 62, 2, true", "V_26_2, 62, 2, false", "V_26_2, 72, 0, true", "V_26_2, 72, 0, false",
        "V_26_2, 72, 1, true", "V_26_2, 72, 1, false", "V_26_2, 72, 2, true", "V_26_2, 72, 2, false",
        "V_26_3, 62, 0, true", "V_26_3, 62, 0, false", "V_26_3, 62, 1, true", "V_26_3, 62, 1, false",
        "V_26_3, 62, 2, true", "V_26_3, 62, 2, false", "V_26_3, 72, 0, true", "V_26_3, 72, 0, false",
        "V_26_3, 72, 1, true", "V_26_3, 72, 1, false", "V_26_3, 72, 2, true", "V_26_3, 72, 2, false"
    })
    void theRideFollowsTheVanillaBoat(ClientVersion version, int waterY, int glided, boolean observe) throws Exception {
        try (var f = overWater(version, waterY, observe)) {
            // The server's boat floats on its first tick where the float surface is above it, and falls where it is not.
            double server = waterY == 62 ? 0.85888892974609 : SPAWN - 0.04;
            boolean later = waterY == 62 && glided > 0;
            double start = waterY + (later ? server : SPAWN);
            double target = waterY + (later ? 0.683737124297664 : server);
            f.addEntity(BOAT, "minecraft:oak_boat", new Vec3(0.5, start, 0.5));
            sync(f, 0.5, target);
            f.pongThrough(f.player.lastTransactionSent.get());
            Boat boat = new Boat(version, waterY, start, target);
            waitBeside(f, boat, glided);

            mount(f, boat, new Vec3(0.5, target + SEAT, 0.5), 7, observe);
            assertRidesAsVanilla(f, boat, 12);
        }
    }

    /** The boat a rider left in the air has been in the water for ticks when it is mounted again. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aBoatLeftInTheAirIsMountedAgainInTheWater(ClientVersion version) throws Exception {
        try (var f = overWater(version, 62, true)) {
            double inAir = 62 + 4.0, afloat = 62 + 0.683737124297664;
            f.addEntity(BOAT, "minecraft:oak_boat", new Vec3(0.5, inAir, 0.5));
            f.pongThrough(f.player.lastTransactionSent.get());
            Boat boat = new Boat(version, 62, inAir, inAir);
            waitBeside(f, boat, 4);
            mount(f, boat, new Vec3(0.5, inAir + SEAT, 0.5), 7, true);
            assertRidesAsVanilla(f, boat, 3);

            f.setPassengers(BOAT, List.of());
            sync(f, 0.5, afloat);
            f.pongThrough(f.player.lastTransactionSent.get());
            boat.sync(afloat);
            waitBeside(f, boat, 5);

            mount(f, boat, new Vec3(0.5, afloat + SEAT, 0.5), 8, true);
            assertRidesAsVanilla(f, boat, 12);
        }
    }

    /** A minecart took the boat from the air into the water; its ticks there leave it the status of the water. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aBoatAMinecartBroughtIntoTheWaterFloats(ClientVersion version) throws Exception {
        try (var f = overWater(version, 62, true)) {
            double inAir = 62 + 4.0, afloat = 62 + 0.683737124297664;
            f.addEntity(BOAT, "minecraft:oak_boat", new Vec3(0.5, inAir, 0.5));
            // AbstractMinecart seats a boat 0.1875 over its feet.
            f.addEntity(MINECART, "minecraft:minecart", new Vec3(0.5, afloat - 0.1875F, 0.5));
            f.pongThrough(f.player.lastTransactionSent.get());
            waitBeside(f, new Boat(version, 62, inAir, inAir), 2);
            f.setPassengers(MINECART, List.of(BOAT));
            f.pongThrough(f.player.lastTransactionSent.get());
            Boat boat = new Boat(version, 62, afloat, afloat);
            waitBeside(f, boat, 5);

            f.setPassengers(MINECART, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            mount(f, boat, new Vec3(0.5, afloat + SEAT, 0.5), 7, true);
            assertRidesAsVanilla(f, boat, 12);
        }
    }

    /** Water reaches a boat in the air before the client's next tick, or a tick before the boat is mounted. */
    @ParameterizedTest(name = "{0} ticks between {1}")
    @CsvSource({"V_1_21_11, 0", "V_1_21_11, 1", "V_26_2, 0", "V_26_2, 1", "V_26_3, 0", "V_26_3, 1"})
    void aBoatThatWaterReachesIsPutOnItOnlyFromTheAir(ClientVersion version, int between) throws Exception {
        try (var f = overWater(version, 60, true)) {
            double at = 62 + 0.683737124297664;
            f.addEntity(BOAT, "minecraft:oak_boat", new Vec3(0.5, at, 0.5));
            f.pongThrough(f.player.lastTransactionSent.get());
            Boat boat = new Boat(version, 62, at, at);
            waitBeside(f, boat, 4);
            f.water(new BlockPos(-4, 61, -4), new BlockPos(4, 62, 4));
            boat.floats = false;
            waitBeside(f, boat, between);
            mount(f, boat, new Vec3(0.5, at + SEAT, 0.5), 7, true);
            assertRidesAsVanilla(f, boat, 12);
        }
    }

    /** A block set back without an update from the server, as GhostBlockMitigator does, reaches a still boat's status. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void waterSetBackAroundAStillBoatIsInItsStatus(ClientVersion version) throws Exception {
        try (var f = overWater(version, 60, true)) {
            double at = 62 + 0.683737124297664;
            f.addEntity(BOAT, "minecraft:oak_boat", new Vec3(0.5, at, 0.5));
            f.pongThrough(f.player.lastTransactionSent.get());
            Boat boat = new Boat(version, 62, at, at);
            boat.steps = 0;
            waitBeside(f, boat, 4);
            for (int x = -4; x <= 4; x++) {
                for (int z = -4; z <= 4; z++) {
                    for (int y = 61; y <= 62; y++) {
                        f.player.compensatedWorld.applyBlockChangeRawDANGER(
                                x, y, z, BlockIds.WATER.defaultState());
                    }
                }
            }
            waitBeside(f, boat, 2);
            mount(f, boat, new Vec3(0.5, at + SEAT, 0.5), 7, true);
            assertRidesAsVanilla(f, boat, 12);
        }
    }

    /** A minecart takes a boat the player drove before to other surroundings: the drive's last status is gone. */
    @ParameterizedTest(name = "{0} into water {1}")
    @CsvSource({
        "V_1_21_11, true",
        "V_1_21_11, false",
        "V_26_2, true",
        "V_26_2, false",
        "V_26_3, true",
        "V_26_3, false"
    })
    void aDrivenBoatAMinecartTookForgetsItsLastStatus(ClientVersion version, boolean intoWater) throws Exception {
        try (var f = overWater(version, 62, true)) {
            double air = 62 + 4.0;
            double afloat = 62 + 0.683737124297664;
            double first = intoWater ? air : afloat;
            double second = intoWater ? afloat : air;
            f.addEntity(BOAT, "minecraft:oak_boat", new Vec3(0.5, first, 0.5));
            f.addEntity(MINECART, "minecraft:minecart", new Vec3(0.5, second - 0.1875F, 0.5));
            f.pongThrough(f.player.lastTransactionSent.get());
            Boat boat = new Boat(version, 62, first, first);
            waitBeside(f, boat, 4);
            mount(f, boat, new Vec3(0.5, first + SEAT, 0.5), 7, true);
            assertRidesAsVanilla(f, boat, 3);
            f.setPassengers(BOAT, List.of());
            f.setPassengers(MINECART, List.of(BOAT));
            f.pongThrough(f.player.lastTransactionSent.get());
            boat = new Boat(version, 62, second, second);
            waitBeside(f, boat, 5);
            f.setPassengers(MINECART, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            mount(f, boat, new Vec3(0.5, second + SEAT, 0.5), 8, true);
            assertRidesAsVanilla(f, boat, 14);
        }
    }

    /** A boat sent far away as its old place unloads keeps the status it took there. */
    @ParameterizedTest(name = "{0} unloaded {1}")
    @CsvSource({
        "V_1_21_11, false",
        "V_1_21_11, true",
        "V_26_2, false",
        "V_26_2, true",
        "V_26_3, false",
        "V_26_3, true"
    })
    void aBoatSentFarAwayKeepsItsOldStatus(ClientVersion version, boolean unloaded) throws Exception {
        try (var f = overWater(version, 62, true)) {
            for (int x = 4; x <= 6; x++) {
                for (int z = -1; z <= 1; z++) f.player.compensatedWorld.ensureValidationChunkLoaded(x, z);
            }
            f.water(new BlockPos(76, 56, -4), new BlockPos(84, 62, 4));
            double afloat = 62 + 0.683737124297664;
            f.addEntity(BOAT, "minecraft:oak_boat", new Vec3(0.5, afloat, 0.5));
            f.pongThrough(f.player.lastTransactionSent.get());
            Boat boat = new Boat(version, 62, afloat, afloat);
            waitBeside(f, boat, 5);
            if (unloaded) {
                for (int x = -1; x <= 0; x++) {
                    for (int z = -1; z <= 0; z++) f.player.compensatedWorld.removeChunkLater(x, z, 0);
                }
            }
            sync(f, 80.5, afloat);
            f.pongThrough(f.player.lastTransactionSent.get());
            boat.x = 80.5;
            boat.last = afloat;
            mount(f, boat, new Vec3(80.5, afloat + SEAT, 0.5), 7, true);
            assertRidesAsVanilla(f, boat, 6);
        }
    }

    private static JavaTickFixture overWater(ClientVersion version, int waterY, boolean observe) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", observe);
        f.player.platformPlayer = inWorld();
        f.player.recordProvenance(true);
        openFloor(f);
        f.water(new BlockPos(-4, waterY - 6, -4), new BlockPos(4, waterY, 4));
        f.player.xRot = 0;
        f.place(new Vec3(3.5, waterY + 3, 0.5), Vec3.ZERO);
        return f;
    }

    /** Client ticks of a player falling beside the boat no one rides. */
    private static void waitBeside(JavaTickFixture f, Boat boat, int ticks) {
        Vec3 at = new Vec3(f.player.x, f.player.y, f.player.z);
        double fall = 0;
        for (int tick = 0; tick < ticks; tick++) {
            at = at.add(0, fall, 0);
            fall = (fall - 0.08) * (double) 0.98F;
            f.tick(at, false);
            boat.glide();
        }
    }

    /** ServerPlayer#startRiding, handled by the client packet by packet within one tick. */
    private static void mount(JavaTickFixture f, Boat boat, Vec3 seat, int teleport, boolean observe) {
        var wire = new ArrayList<Object>();
        var position = new ClientboundPlayerPosition(
                teleport, vec3d(seat), new Vec3d(0, 0, 0), 0, 0, Set.of(Relative.Y_ROT, Relative.X_ROT));
        write(f, wire, List.of(new CultWrite(position, false)));
        var passengers = new ClientboundSetPassengers(BOAT, List.of(f.player.entityID));
        var event = send(f, ClientboundPackets.SET_PASSENGERS, passengers);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, passengers);
        write(f, wire, event.writesAfter());
        event.tasksAfter().forEach(Runnable::run);
        assertEquals(
                observe,
                wire.stream().noneMatch(ClientboundMoveVehicle.class::isInstance),
                "observe-only sends the client no vehicle move");

        for (Object packet : wire) {
            if (packet instanceof Integer transaction) {
                f.pongThrough(transaction);
            } else if (packet instanceof ClientboundPing ping) {
                f.pongThrough(transactionOf(f, ping.id()));
            } else if (packet instanceof ClientboundPlayerPosition) {
                var accept = new ServerboundAcceptTeleportation(teleport, vec3d(seat), 0F, 0F);
                var accepted = f.event(ServerboundPackets.ACCEPT_TELEPORTATION, accept);
                new PacketServerTeleport().onAcceptTeleportation(accepted, f.player, accept);
                assertFalse(accepted.isCancelled(), "the seat was not accepted");
            } else if (packet instanceof ClientboundMoveVehicle move) {
                boat.snap(move.position());
                f.moveVehicle(boat.reported(), 0F, 0F, false);
            }
        }
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void assertRidesAsVanilla(JavaTickFixture f, Boat boat, int ticks) {
        StringBuilder wrong = new StringBuilder();
        for (int tick = 0; tick < ticks; tick++) {
            boat.ride();
            PredictionResult result = f.rideTick(boat.reported(), false);
            if (!JavaTickFixture.exact(result))
                wrong.append(" tick ").append(tick).append(' ').append(describe(result));
        }
        assertTrue(wrong.isEmpty(), wrong.toString());
    }

    private static void openFloor(JavaTickFixture f) {
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
            }
        }
    }

    /** AbstractBoat#tick over still water and its interpolation handler, vertically. */
    private static final class Boat {
        private final boolean glidesFirst;
        private final int waterY;
        private final double surface;
        private double x = 0.5, z = 0.5, y, target, last, speed;
        private int steps = 3;
        private Boolean floats, floated;

        private Boat(ClientVersion version, int waterY, double y, double target) {
            glidesFirst = version.isNewerThanOrEquals(ClientVersion.V_26_3);
            this.waterY = waterY;
            surface = (float) waterY + 0.8888889F;
            this.y = last = y;
            this.target = target;
        }

        private void glide() {
            floated = floats;
            if (glidesFirst) interpolate();
            floats = y < surface;
            if (!glidesFirst) interpolate();
        }

        private void interpolate() {
            if (steps == 0) return;
            double moved = y - last;
            if (!glidesFirst || moved * moved > 1.0E-5F) target += moved;
            y = y + (target - y) / steps;
            steps--;
            last = y;
        }

        private void sync(double to) {
            target = to;
            steps = 3;
            last = y;
            speed = 0;
        }

        private void ride() {
            glide();
            if (floated == Boolean.FALSE && floats) {
                y = (float) (waterY + 1) - 0.5625F + 0.101;
                speed = 0;
                return;
            }
            speed -= 0.04;
            if (floats) speed = (speed + (surface - y) / 0.5625F * (0.04 / 0.65)) * 0.75;
            y += speed;
        }

        private void snap(Vec3d to) {
            if (new Vec3(to.x(), to.y(), to.z()).distanceTo(reported()) <= 1.0E-5F) return;
            steps = 0;
            x = to.x();
            y = to.y();
            z = to.z();
        }

        private Vec3 reported() {
            return new Vec3(x, steps > 0 ? target : y, z);
        }
    }

    static int transactionOf(JavaTickFixture f, int wireId) {
        for (int transaction = f.player.lastTransactionSent.get(); transaction > 0; transaction--) {
            Integer id = f.player.wireIdOf(transaction);
            if (id != null && id == wireId) return transaction;
        }
        throw new IllegalStateException("no ping " + wireId);
    }

    /** CultEncoder: each write CultAC appends goes through CultAC's send handlers unless it is silent. */
    static void write(JavaTickFixture f, List<Object> wire, List<CultWrite> writes) {
        for (CultWrite write : List.copyOf(writes)) {
            Object packet = write.packet();
            if (!write.silent() && packet instanceof ClientboundMoveVehicle move) {
                var event = send(f, ClientboundPackets.MOVE_VEHICLE, move);
                event.authored();
                new PacketServerTeleport().onMoveVehicle(event, f.player, move);
                written(f, wire, event, packet);
            } else if (!write.silent() && packet instanceof ClientboundPlayerPosition position) {
                var event = send(f, ClientboundPackets.PLAYER_POSITION, position);
                new PacketServerTeleport().onPlayerPosition(event, f.player, position);
                wire.add(f.player.lastTransactionSent.get());
                wire.add(packet);
                event.getTasksAfterSend().forEach(Runnable::run);
                wire.add(f.player.lastTransactionSent.get());
            } else if (!write.silent() && packet instanceof ClientboundEntityMotion motion) {
                var event = send(f, ClientboundPackets.ENTITY_MOTION, motion);
                event.authored();
                f.player.packetEntityReplication.onSetEntityMotion(event, f.player, motion);
                written(f, wire, event, packet);
            } else {
                wire.add(packet);
            }
        }
    }

    private static void written(JavaTickFixture f, List<Object> wire, PacketSendEvent<?> event, Object packet) {
        write(f, wire, event.getWritesBeforeSend());
        wire.add(packet);
        write(f, wire, event.getWritesAfterSend());
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    private static <T extends ClientboundPacket> PacketSendEvent<T> send(
            JavaTickFixture f, PacketType<T> type, T packet) {
        return new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
    }

    private static void sync(JavaTickFixture f, double x, double y) {
        var packet = new ClientboundEntityPositionSync(BOAT, new PositionPath.Linear(new Vec3d(x, y, 0.5)), 0F, 0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    static PlatformPlayer inWorld() {
        PlatformWorld world = Mockito.mock(PlatformWorld.class);
        Mockito.when(world.getName()).thenReturn("world");
        PlatformPlayer player = Mockito.mock(PlatformPlayer.class);
        Mockito.when(player.getWorld()).thenReturn(world);
        return player;
    }
}
