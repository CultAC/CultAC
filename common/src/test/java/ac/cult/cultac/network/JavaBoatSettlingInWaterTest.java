package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.VehicleTimer;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPaddleBoat;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * AbstractBoat#floatBoat moves a boat that settles in water by less and less. Shapes#collide returns 0 for a distance
 * under 1.0E-7 once Entity#collide gathers a shape, and Entity#move leaves the position alone after a collided move of
 * at most 1.0E-7 squared that was cut, so the height shows neither.
 */
class JavaBoatSettlingInWaterTest {
    private static final int BOAT = 100;
    private static final int COW = 101;
    private static final int WATER_Y = 62;
    private static final double X = 0.5;
    /** The boat's float height for a source block's surface at y 62. */
    private static final double REST_Y = 62.523264312744146;
    private static final double HALF_WIDTH = 0.6875;
    /** The stone shore's face. */
    private static final double SHORE_Z = 3.0;

    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    /** AbstractBoat#tick and Entity#move for a boat facing +z with the shore ahead. */
    private static final class Boat {
        double y;
        double z;
        double vy;
        double vz;
        boolean ground;

        void tick(boolean forward, boolean gathers) {
            double buoyancy = (WATER_Y + 8.0F / 9.0F - y) / 0.5625F;
            vy = (vy - 0.04 + buoyancy * (0.04 / 0.65)) * 0.75;
            vz = vz * 0.9F + (forward ? (double) 0.04F : 0.0);
            double dy = gathers && Math.abs(vy) < 1.0E-7 ? 0.0 : vy;
            double dz = Math.min(vz, SHORE_Z - (z + HALF_WIDTH));
            double moved = dy * dy + dz * dz;
            if (moved > 1.0E-7 || vy * vy + vz * vz - moved < 1.0E-7) {
                y += dy;
                z += dz;
            }
            ground = vy != dy && vy < 0.0;
            if (Math.abs(vz - dz) >= 1.0E-5F) vz = 0.0;
            if (vy != dy) vy = 0.0;
        }

        Vec3 at() {
            return new Vec3(X, y, z);
        }
    }

    /** A boat that bobs down to its float height beside the shore, then is rowed into it. */
    @ParameterizedTest(name = "{0} drop {2}")
    @MethodSource("drops")
    void aSettlingBoatRowedIntoTheShoreSendsItsGround(String release, ClientVersion version, double drop)
            throws Exception {
        for (int press = 60; press <= 130; press += 2) {
            Boat boat = new Boat();
            boat.y = REST_Y + drop;
            boat.z = SHORE_Z - HALF_WIDTH - 0.4;
            try (var f = mount(version, boat.at(), true)) {
                for (int tick = 0; tick < press + 60; tick++) {
                    boolean forward = tick > press;
                    if (tick == press) f.input(FORWARD);
                    double vz = boat.vz * 0.9F + (forward ? (double) 0.04F : 0.0);
                    boat.tick(forward, SHORE_Z - (boat.z + HALF_WIDTH) < vz);
                    paddle(f, forward);
                    f.rideTick(boat.at(), boat.ground);
                    assertEquals(0.0, violations(f), release + " press " + press + " tick " + (tick - press));
                }
            }
        }
    }

    /**
     * Pressed into the shore just above its float height, a boat that falls by more than 1.0E-7 a tick stays where it
     * is and keeps that speed, with no ground on any tick.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aBoatPressedIntoTheShoreKeepsAFallItsHeightHides(String release, ClientVersion version) throws Exception {
        double[][] cases = {{5.0E-7, -2.0E-7}, {9.4E-7, -4.0E-7}, {1.0E-6, -1.5E-7}, {1.5E-6, -1.0E-6}};
        for (double[] start : cases) {
            for (int claims : new int[] {-1, 6, 25}) {
                String name = release + " above " + start[0] + " claims " + claims;
                Boat boat = new Boat();
                boat.y = REST_Y + start[0];
                boat.z = SHORE_Z - HALF_WIDTH - 0.1;
                boat.vy = start[1];
                boat.vz = 0.1;
                try (var f = mount(version, boat.at(), true)) {
                    f.player.checkManager
                            .getSimulationProcessor()
                            .seedStartingVelocity(new Vec3(0.0, boat.vy, boat.vz));
                    f.input(FORWARD);
                    int denied = 0;
                    for (int tick = 0; tick < 30; tick++) {
                        boat.tick(true, true);
                        if (!boat.ground) denied++;
                        paddle(f, true);
                        f.rideTick(boat.at(), tick == claims || boat.ground);
                        if (tick == claims && !boat.ground) {
                            assertTrue(violations(f) > 0, name);
                            break;
                        }
                        assertEquals(0.0, violations(f), name + " tick " + tick);
                    }
                    if (claims < 0 && start[0] > 5.0E-7) assertEquals(30, denied, name);
                }
            }
        }
    }

    /**
     * The client ran the tick whose move, end or both the timer rejects. The boat pressed into the shore stays where it
     * is and keeps its fall through it, and a claim of ground it does not have still flags.
     */
    @ParameterizedTest(name = "{0} {2}")
    @MethodSource("rejections")
    void aBoatPressedIntoTheShoreKeepsItsFallThroughARejectedTick(
            String release, ClientVersion version, String rejected, boolean move, boolean end) throws Exception {
        double[][] cases = {{5.0E-7, -2.0E-7}, {9.4E-7, -4.0E-7}, {1.0E-6, -1.5E-7}, {1.5E-6, -1.0E-6}, {0.0, 0.0}};
        List<String> wrong = new ArrayList<>();
        for (double[] start : cases) {
            for (int lost = 3; lost < 14; lost++) {
                for (int claim : new int[] {-1, lost + 6}) {
                    Boat boat = new Boat();
                    boat.y = REST_Y + start[0];
                    boat.z = SHORE_Z - HALF_WIDTH - 0.1;
                    boat.vy = start[1];
                    boat.vz = 0.1;
                    try (var f = mount(version, boat.at(), true)) {
                        f.player.checkManager
                                .getSimulationProcessor()
                                .seedStartingVelocity(new Vec3(0.0, boat.vy, boat.vz));
                        f.input(FORWARD);
                        String at = "above " + start[0] + " lost " + lost;
                        for (int tick = 0; tick < 30; tick++) {
                            boat.tick(true, true);
                            if (tick == claim && boat.ground) break;
                            boolean ground = boat.ground || tick == claim;
                            paddle(f, true);
                            if (tick == lost) rejectedTick(f, boat.at(), ground, move, end);
                            else f.rideTick(boat.at(), ground);
                            if (tick == claim) {
                                if (violations(f) == 0) wrong.add(at + " claims ground at " + tick + " unseen");
                                break;
                            }
                            if (violations(f) > 0) {
                                wrong.add(at + " flags at " + tick);
                                break;
                            }
                        }
                    }
                }
            }
        }
        assertEquals(List.of(), wrong, release);
    }

    /** A boat that settles, is rowed into the shore, and has one tick there rejected. */
    @ParameterizedTest(name = "{0} {2}")
    @MethodSource("rejections")
    void aSettlingBoatRowedIntoTheShoreSendsItsGroundPastARejectedTick(
            String release, ClientVersion version, String rejected, boolean move, boolean end) throws Exception {
        List<String> wrong = new ArrayList<>();
        for (int press = 60; press <= 130; press += 5) {
            for (int lost : new int[] {press - 20, press + 15, press + 30}) {
                Boat boat = new Boat();
                boat.y = REST_Y + 0.1;
                boat.z = SHORE_Z - HALF_WIDTH - 0.4;
                try (var f = mount(version, boat.at(), true)) {
                    for (int tick = 0; tick < press + 60; tick++) {
                        boolean forward = tick > press;
                        if (tick == press) f.input(FORWARD);
                        double vz = boat.vz * 0.9F + (forward ? (double) 0.04F : 0.0);
                        boat.tick(forward, SHORE_Z - (boat.z + HALF_WIDTH) < vz);
                        paddle(f, forward);
                        if (tick == lost) rejectedTick(f, boat.at(), boat.ground, move, end);
                        else f.rideTick(boat.at(), boat.ground);
                        if (violations(f) > 0) {
                            wrong.add("press " + press + " lost " + lost + " flags at " + tick);
                            break;
                        }
                    }
                }
            }
        }
        assertEquals(List.of(), wrong, release);
    }

    private static void rejectedTick(JavaTickFixture f, Vec3 at, boolean ground, boolean move, boolean end)
            throws Exception {
        Runnable tick = () -> f.rideTick(at, ground);
        if (!move) {
            f.rejectedTickEnd(tick);
            return;
        }
        VehicleTimer timer = f.player.checkManager.getCheck(VehicleTimer.class);
        timer.onRejectedTickEnd();
        timer.setEnabled(true);
        JavaTickFixture.setField(
                AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
        var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, ground, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        assertTrue(f.moveVehicle(at, 0, 0, ground).isCancelled(), "the move was accepted");
        timer.setEnabled(false);
        JavaTickFixture.setField(
                AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() - 10_000_000_000L);
        if (end) f.rejectedTickEnd(f::tickEnd);
        else f.tickEnd();
    }

    /** At its float height a boat keeps a speed its height is too large to show, until it meets the shore. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aBoatAtItsFloatHeightRowedIntoTheShoreSendsItsGround(String release, ClientVersion version) throws Exception {
        for (double vy : new double[] {-3.0E-15, -2.0E-15, 2.0E-15}) {
            for (double gap = 0.2; gap < 1.0; gap += 0.1) {
                Boat boat = new Boat();
                boat.y = 62.52326431274414;
                boat.z = SHORE_Z - HALF_WIDTH - gap;
                boat.vy = vy;
                boat.vz = 0.05;
                try (var f = mount(version, boat.at(), true)) {
                    f.player.checkManager
                            .getSimulationProcessor()
                            .seedStartingVelocity(new Vec3(0.0, boat.vy, boat.vz));
                    f.input(FORWARD);
                    for (int tick = 0; tick < 20; tick++) {
                        boat.tick(true, SHORE_Z - (boat.z + HALF_WIDTH) < boat.vz * 0.9F + (double) 0.04F);
                        paddle(f, true);
                        f.rideTick(boat.at(), boat.ground);
                        assertEquals(0.0, violations(f), release + " vy " + vy + " gap " + gap + " tick " + tick);
                    }
                }
            }
        }
    }

    /** An entity inside the boat's box is gathered on every tick: AbstractBoat#canVehicleCollide admits it. */
    @ParameterizedTest(name = "{0} drop {2}")
    @MethodSource("drops")
    void aSettlingBoatBesideAnEntitySendsItsGround(String release, ClientVersion version, double drop)
            throws Exception {
        Boat boat = new Boat();
        boat.y = REST_Y + drop;
        boat.z = 0.5;
        try (var f = mount(version, boat.at(), false)) {
            for (int tick = 0; tick < 200; tick++) {
                // From 26.3 a mounted boat follows the path its spawn left for three more ticks.
                if (tick == 5) {
                    Vec3 beside = new Vec3(X + 0.6, REST_Y + 0.4, 0.5);
                    f.player.compensatedEntities.addEntity(COW, EntityTypeIds.COW, beside, 0, 0, 0);
                }
                boat.tick(false, tick >= 5);
                f.rideTick(boat.at(), boat.ground);
                assertEquals(0.0, violations(f), release + " tick " + tick + " vy " + boat.vy);
            }
        }
    }

    /**
     * A boat that rises to the feet of a player who stands on it stops there with no vertical deltaMovement left, so its
     * next falls start from 0.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aBoatThatRisesToTheFeetOfAPlayerSendsItsGround(String release, ClientVersion version) throws Exception {
        for (double gap : new double[] {3.7E-8, 1.0E-7, 1.4E-7}) {
            Boat boat = new Boat();
            boat.y = REST_Y + 2.1E-7;
            boat.z = 0.5;
            try (var f = mount(version, boat.at(), false)) {
                // From 26.3 a mounted boat follows the path its spawn left for three more ticks.
                for (int tick = 0; tick < 5; tick++) {
                    boat.tick(false, false);
                    f.rideTick(boat.at(), false);
                }
                f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, 2.331E-7, 0.0));
                boat.y += gap;
                boat.vy = 0.0;
                Vec3 on = new Vec3(X, boat.y + 0.5625F, boat.z);
                f.player.compensatedEntities.addEntity(COW, EntityTypeIds.PLAYER, on, 0, 0, 0);
                f.rideTick(boat.at(), false);
                assertEquals(0.0, violations(f), release + " gap " + gap + " rose");
                for (int tick = 0; tick < 5; tick++) {
                    boat.tick(false, true);
                    f.rideTick(boat.at(), boat.ground);
                    assertEquals(0.0, violations(f), release + " gap " + gap + " tick " + tick);
                }
            }
        }
    }

    /** With nothing to gather a settling boat reports no ground. */
    @ParameterizedTest(name = "{0} drop {2}")
    @MethodSource("drops")
    void aSettlingBoatInOpenWaterCannotClaimGround(String release, ClientVersion version, double drop)
            throws Exception {
        for (int claim : new int[] {40, 80, 120, 199}) {
            Boat boat = new Boat();
            boat.y = REST_Y + drop;
            boat.z = 0.5;
            try (var f = mount(version, boat.at(), false)) {
                for (int tick = 0; tick < claim; tick++) {
                    boat.tick(false, false);
                    f.rideTick(boat.at(), false);
                }
                assertEquals(0.0, violations(f), release);
                boat.tick(false, false);
                f.rideTick(boat.at(), true);
                assertTrue(violations(f) > 0, release + " claim at " + claim);
            }
        }
    }

    /** A boat that settled against the shore starts each fall from 0, so its ground is known again. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aBoatAtRestAgainstTheShoreCannotDenyGround(String release, ClientVersion version) throws Exception {
        try (var f = mount(version, new Vec3(X, REST_Y, SHORE_Z - HALF_WIDTH), true)) {
            Vec3 at = new Vec3(X, REST_Y, SHORE_Z - HALF_WIDTH);
            for (int tick = 0; tick < 3; tick++) {
                f.input(FORWARD);
                f.rideTick(at, true);
            }
            assertEquals(0.0, violations(f), release);
            f.input(FORWARD);
            f.rideTick(at, false);
            assertTrue(violations(f) > 0, release);
        }
    }

    static Stream<Arguments> releases() {
        return Stream.of(
                Arguments.of("1.21.11", ClientVersion.V_1_21_11), Arguments.of("26.3", ClientVersion.V_26_3));
    }

    static Stream<Arguments> rejections() {
        return releases()
                .flatMap(release -> Stream.of(
                                Arguments.of("end", false, true),
                                Arguments.of("move", true, false),
                                Arguments.of("move and end", true, true))
                        .map(kind -> Arguments.of(
                                release.get()[0], release.get()[1], kind.get()[0], kind.get()[1], kind.get()[2])));
    }

    static Stream<Arguments> drops() {
        return releases()
                .flatMap(release -> Stream.of(0.05, 0.1, 0.17, 0.25)
                        .map(drop -> Arguments.of(release.get()[0], release.get()[1], drop)));
    }

    private static double violations(JavaTickFixture f) {
        return f.player.checkManager.getCheck(VehicleGround.class).violations;
    }

    private static void paddle(JavaTickFixture f, boolean paddling) {
        var paddle = new ServerboundPaddleBoat(paddling, paddling);
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.PADDLE_BOAT, paddle), f.player);
    }

    private static JavaTickFixture mount(ClientVersion version, Vec3 at, boolean shore) throws Exception {
        var f = new JavaTickFixture(
                version == ClientVersion.V_26_3 ? ProtocolVersion.MODEL : ProtocolVersion.V1_21_11, version);
        f.player.checkManager.getCheck(VehicleGround.class).setEnabled(true);
        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 6; z++) {
                boolean wall = shore && z >= SHORE_Z;
                for (int y = WATER_Y - 2; y <= WATER_Y + 3; y++) {
                    int block = wall || y == WATER_Y - 2
                            ? BlockIds.STONE.defaultState()
                            : y <= WATER_Y ? BlockIds.WATER.defaultState() : BlockIds.AIR.defaultState();
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), block);
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(at, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, at, 0, 0, 0);
        f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.IN_WATER;
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.input(NONE);
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(Vec3.ZERO);
        return f;
    }
}
