package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * AbstractBoat#canBeCollidedWith is true, so a ridden boat that AbstractBoat#floatBoat pulls down comes to rest on
 * another boat, and Entity#move sets its ground from that collision.
 */
class BoatRestingOnBoatTest {
    private static final int BOAT = 100;
    private static final int LOWER = 101;
    private static final double HEIGHT = 0.5625F;
    private static final double GRAVITY = -0.04;
    private static final Vec3 LOWER_AT = new Vec3(0.5, FLOOR_Y + 2, 0.5);
    /** The boxes of two 1.375-wide boats share 0.125 on z here. */
    private static final Vec3 ON_TOP = LOWER_AT.add(-0.15, HEIGHT, 1.25);

    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    /** A boat at rest reports the ground on every tick, and the server gets that claim. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aBoatAtRestOnABoatIsOnTheGround(String release, ClientVersion version) throws Exception {
        try (var f = mount(version, ON_TOP)) {
            for (int tick = 0; tick < 21; tick++) {
                var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, true, false, false, true);
                f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
                var move = f.moveVehicle(ON_TOP, 0, 0, true);
                f.tickEnd();
                assertTrue(move.getPacket().onGround(), release + " tick " + tick);
                assertFalse(move.isCancelled(), release + " tick " + tick);
                var result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
                assertTrue(result.getFlags().isEmpty(), release + " tick " + tick + ": " + describe(result));
                assertEquals(0.0, violations(f), release + " tick " + tick);
            }
        }
    }

    /** The landing itself cuts the descent at the lower boat's top. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aBoatLandingOnABoatIsOnTheGround(String release, ClientVersion version) throws Exception {
        try (var f = mount(version, ON_TOP.add(0, 0.01, 0))) {
            f.rideTick(ON_TOP, true);
            assertEquals(0.0, violations(f), release);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aFallingBoatOffTheLowerBoatCannotClaimGround(String release, ClientVersion version) throws Exception {
        for (Vec3 start : List.of(
                ON_TOP.add(0, 0.3, 0),
                ON_TOP.add(0, 0, 0.2),
                ON_TOP.add(0, 0.04, 0.2),
                LOWER_AT.add(0, -HEIGHT - 0.2, 0))) {
            assertClaimFlags(release + " " + start, version, start, false);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aBoatCannotClaimGroundOnceTheLowerBoatIsGone(String release, ClientVersion version) throws Exception {
        assertClaimFlags(release, version, ON_TOP, true);
        assertClaimFlags(release, version, ON_TOP.add(0, 0.04, 0), true);
    }

    /** AbstractBoat#canVehicleCollide admits these besides boats. */
    @ParameterizedTest(name = "{0} {2}")
    @MethodSource("floors")
    void aBoatAtRestOnACollidingEntityMayClaimGround(
            String release, ClientVersion version, String name, int type, double height, boolean collides)
            throws Exception {
        Vec3 at = LOWER_AT.add(0, height, 0);
        try (var f = mount(version, at, type)) {
            f.rideTick(at, true);
            assertEquals(collides ? 0.0 : 1.0, violations(f), release + " " + name);
        }
    }

    static Stream<Arguments> floors() {
        return releases().flatMap(release -> Stream.of(
                        Arguments.of("cow", EntityTypeIds.COW, (double) 1.4F, true),
                        Arguments.of("minecart", EntityTypeIds.MINECART, (double) 0.7F, true),
                        Arguments.of("shulker", EntityTypeIds.SHULKER, 1.0, true),
                        Arguments.of("armor stand", EntityTypeIds.ARMOR_STAND, (double) 1.975F, false),
                        Arguments.of("bat", EntityTypeIds.BAT, (double) 0.9F, false))
                .map(floor -> Arguments.of(Stream.concat(Stream.of(release.get()), Stream.of(floor.get()))
                        .toArray())));
    }

    /**
     * ClientLevel#tickEntities steps the entities in the order the level added them: a ridden boat meets one added
     * before it where this tick's interpolation leaves it, and one added after it where the last tick did.
     */
    @Test
    void aBoatLandsOnASinkingBoatWhereTheTickOrderPutsIt() throws Exception {
        for (boolean lowerFirst : new boolean[] {true, false}) {
            assertLanding(lowerFirst, false, true, true);
            assertLanding(lowerFirst, false, false, false);
        }
    }

    /** ClientLevel#tickEntities skips a frozen entity, so the lower boat stays where its last tick left it. */
    @Test
    void aBoatRestsOnABoatWhosePathATickFreezeHolds() throws Exception {
        assertLanding(true, true, true, true);
        assertLanding(true, true, false, false);
    }

    /** The ridden boat rests, then the lower one takes the first of the three steps of a path 0.03 down. */
    private static void assertLanding(boolean lowerFirst, boolean frozen, boolean onItsTop, boolean clean)
            throws Exception {
        double sunk = -0.01;
        String name = "lower first " + lowerFirst + ", frozen " + frozen + ", on its top " + onItsTop;
        try (var f = mount(ClientVersion.V_26_3, ON_TOP)) {
            f.player.compensatedEntities.removeEntity(LOWER);
            f.player.packetEntityReplication.addEntity(LOWER, EntityTypeIds.OAK_BOAT, LOWER_AT, 0, 0, 0, -1);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.compensatedEntities.getEntity(LOWER).setClientTickOrder(lowerFirst ? -1L : 1_000_000L);
            for (int tick = 0; tick < 5; tick++) f.rideTick(ON_TOP, true);
            assertEquals(0.0, violations(f), name + " at rest");
            f.player.packetStateData.serverTicksFrozen = frozen;
            stepTo(f, LOWER, LOWER_AT.add(0, 3 * sunk, 0));
            boolean sinks = lowerFirst && !frozen;
            f.rideTick(ON_TOP.add(0, sinks == onItsTop ? sunk : 0.0, 0), true);
            assertEquals(clean ? 0.0 : 1.0, violations(f), name);
        }
    }

    /**
     * Entity#move leaves the position alone when a cut move is at most 1.0E-7 long squared, and still sets the ground:
     * a boat stays above a lower one that sinks by less than that in a tick, and follows it once the gap is longer.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aBoatStaysAShortDropAboveASinkingBoat(String release, ClientVersion version) throws Exception {
        try (var f = restOnSteppingBoat(version)) {
            stepTo(f, LOWER, LOWER_AT.add(0, -0.0006, 0));
            f.rideTick(ON_TOP, true);
            assertEquals(0.0, violations(f), release + " first step");
            f.rideTick(ON_TOP.add(0, -0.0004, 0), true);
            assertEquals(0.0, violations(f), release + " second step");
            f.rideTick(ON_TOP.add(0, -0.0004, 0), true);
            assertEquals(0.0, violations(f), release + " third step");
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aBoatCannotStayALongerDropAboveASinkingBoat(String release, ClientVersion version) throws Exception {
        try (var f = restOnSteppingBoat(version)) {
            stepTo(f, LOWER, LOWER_AT.add(0, -0.0012, 0));
            f.rideTick(ON_TOP, true);
            assertEquals(1.0, violations(f), release);
        }
    }

    /** A move beside the lower boat is no rest on it, however short its drop. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aBoatThatMovesEndsOnTheTop(String release, ClientVersion version) throws Exception {
        try (var f = restOnSteppingBoat(version)) {
            stepTo(f, LOWER, LOWER_AT.add(0, -0.0006, 0));
            f.rideTick(ON_TOP.add(0, -0.0001, 0), true);
            assertEquals(1.0, violations(f), release);
        }
    }

    /** The ridden boat rests on a boat that ticks before it. */
    private static JavaTickFixture restOnSteppingBoat(ClientVersion version) throws Exception {
        var f = mount(version, ON_TOP);
        f.player.compensatedEntities.removeEntity(LOWER);
        f.player.packetEntityReplication.addEntity(LOWER, EntityTypeIds.OAK_BOAT, LOWER_AT, 0, 0, 0, -1);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.compensatedEntities.getEntity(LOWER).setClientTickOrder(-1L);
        for (int tick = 0; tick < 5; tick++) f.rideTick(ON_TOP, true);
        assertEquals(0.0, violations(f), "at rest");
        return f;
    }

    /** An entity_position_sync, which a boat follows in three steps. */
    private static void stepTo(JavaTickFixture f, int entity, Vec3 to) {
        var path = new PositionPath.Stepped(List.of(new PositionPath.Step(new Vec3d(to.x, to.y, to.z), 1)));
        var packet = new ClientboundEntityPositionSync(entity, path, 0.0F, 0.0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void assertClaimFlags(String name, ClientVersion version, Vec3 start, boolean gone)
            throws Exception {
        for (boolean claim : new boolean[] {false, true}) {
            try (var f = mount(version, start)) {
                if (gone) {
                    f.player.compensatedEntities.removeEntity(LOWER);
                    assertFalse(f.player.compensatedEntities.entityMap.containsKey(LOWER));
                }
                f.rideTick(start.add(0, GRAVITY, 0), claim);
                assertEquals(claim ? 1.0 : 0.0, violations(f), name + " claim " + claim);
            }
        }
    }

    private static double violations(JavaTickFixture f) {
        return f.player.checkManager.getCheck(VehicleGround.class).violations;
    }

    private static JavaTickFixture mount(ClientVersion version, Vec3 at) throws Exception {
        return mount(version, at, EntityTypeIds.OAK_BOAT);
    }

    private static JavaTickFixture mount(ClientVersion version, Vec3 at, int lower) throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.checkManager.getCheck(VehicleGround.class).setEnabled(true);
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++)
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(at, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(LOWER, lower, LOWER_AT, 0, 0, 0);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, at, 0, 0, 0);
        f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.IN_AIR;
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.input(NONE);
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(Vec3.ZERO);
        return f;
    }

    static Stream<Arguments> releases() {
        return Stream.of(
                Arguments.of("1.21.11", ClientVersion.V_1_21_11),
                Arguments.of("26.2", ClientVersion.V_26_2),
                Arguments.of("26.3", ClientVersion.V_26_3));
    }
}
