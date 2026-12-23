package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.BoatTransform;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundInitializeBorder;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetBorderLerpSize;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetBorderSize;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPaddleBoat;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Entity#collide gathers the world border's shape whenever WorldBorder#isInsideCloseToBorder holds: the boat is
 * closer to the border than twice the larger horizontal size of its box expanded towards its movement. Shapes#collide
 * then returns 0 for a vertical distance under 1.0E-7, so Entity#move records a vertical collision, zeroes the vertical
 * deltaMovement and sends onGround true exactly when AbstractBoat#floatBoat's distance was negative.
 */
class BoatAtWorldBorderTest {
    private static final int BOAT = 100;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    /** A border of 1600 around 0, 0: its south edge is at z 800. */
    private static final double SIZE = 1600.0;

    private static final double X = -82.58901773473536;
    /** The boat's south face touches the border. */
    private static final double Z = 799.3125;
    /** Water at y 62: floatBoat from rest moves by -4.683753385137379E-16. */
    private static final double FALLING_Y = 62.523264312744146;
    /** 2.75 from the south edge of a border of 1598 + 2 / 600. */
    private static final double CLOCK_Z = 799.0 + 1.0 / 600.0 - 2.75;

    /**
     * Just outside twice the boat's width Entity#collide gathers nothing, so a boat at rest sends onGround false
     * whichever way AbstractBoat#floatBoat moves it, at every water level and on 1.21.11 as on 26.3.
     */
    @Test
    void aBoatAtRestJustOutsideTheBorderReachReportsNoGround() throws Exception {
        for (int water : new int[] {0, 15, 62, 63, 127, 255}) {
            atRestJustOutsideTheReach(ProtocolVersion.MODEL, ClientVersion.V_26_3, water);
            atRestJustOutsideTheReach(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11, water);
        }
    }

    private static void atRestJustOutsideTheReach(ProtocolVersion protocol, ClientVersion client, int water)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, client)) {
            initializeBorder(f, SIZE);
            // AbstractBoat#getWaterLevelAbove's surface for a source block, less the boat's float height.
            double y = (double) (water + 8.0F / 9.0F) - 0.365625;
            Vec3 seat = mount(f, water, new Vec3(X, y, 800.0 - 2.75 - 1.0E-6));
            for (int tick = 0; tick < 5; tick++) {
                PredictionResult result = f.rideTick(seat, false);
                assertTrue(result.getFlags().isEmpty(), client + " water " + water + " tick " + tick);
            }
            assertEquals(0.0, groundViolations(f), client + " water " + water);
            assertGroundSpoof(f.rideTick(seat, true));
            assertTrue(groundViolations(f) > 0, client + " water " + water);
        }
    }

    /**
     * Before 1.21.11 MovingBorderExtent#getSize follows the client's clock from when ClientPacketListener handled the
     * border packet. Growing from 1598 to 1600 over ten minutes, the border passes twice the boat's width from a boat
     * 2.75 from its edge 1 s after the client handled it: a move the client produced before then sends onGround true,
     * one it produced after sends false, and neither is flagged. A boat 100 blocks inside the size the client holds
     * gathers nothing, so it sends false and onGround true is flagged, by that lerp and by one shrinking the border to
     * 400 over the same ten minutes.
     */
    @Test
    void aBoatAtRestByAClockLerpedBorderFollowsTheClientsClock() throws Exception {
        for (boolean claim : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_9, ClientVersion.V_1_21_9)) {
                initializeBorder(f, SIZE - 2.0, SIZE, 600_000L);
                Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, CLOCK_Z));
                Thread.sleep(1_100L);
                for (int tick = 0; tick < 4; tick++) {
                    PredictionResult result = f.rideTick(seat, claim);
                    assertTrue(result.getFlags().isEmpty(), claim + " tick " + tick);
                }
                assertEquals(0.0, groundViolations(f), String.valueOf(claim));
            }
        }
        for (double[] lerp : new double[][] {{SIZE - 2.0, SIZE}, {SIZE, 400.0}}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_9, ClientVersion.V_1_21_9)) {
                initializeBorder(f, lerp[0], lerp[1], 600_000L);
                Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, 800.0 - 100.0));
                f.rideTick(seat, true);
                assertTrue(groundViolations(f) > 0, lerp[0] + " to " + lerp[1]);
            }
        }
    }

    /** Before 1.21.11 only vanilla's gather counts: a boat at rest against the border must claim ground. */
    @Test
    void aBoatAtRestAgainstTheBorderCannotDenyGroundBefore1_21_11() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_9, ClientVersion.V_1_21_9)) {
            initializeBorder(f, SIZE);
            Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, Z));
            f.rideTick(seat, true);
            f.rideTick(seat, true);
            assertEquals(0.0, groundViolations(f));
            assertGroundSpoof(f.rideTick(seat, false));
            assertTrue(groundViolations(f) > 0);
        }
    }

    /**
     * From 1.21.11 Lithium's LithiumEntityCollisions#appendWorldBorderCollision leaves the border out for a boat at
     * rest, whose movement space stays inside the border's floored and ceiled box, so either claim passes.
     */
    @Test
    void aBoatAtRestAgainstTheBorderMayClaimEitherGroundFrom1_21_11() throws Exception {
        for (boolean claim : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture()) {
                initializeBorder(f, SIZE);
                Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, Z));
                for (int tick = 0; tick < 4; tick++) f.rideTick(seat, tick % 2 == 0 ? claim : !claim);
                assertEquals(0.0, groundViolations(f), String.valueOf(claim));
            }
        }
    }

    /** A boat at rest expands towards no horizontal movement, so bbMax is its 1.375 width. */
    @Test
    void theBorderIsGatheredWithinTwiceTheBoatsWidth() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_9, ClientVersion.V_1_21_9)) {
            initializeBorder(f, SIZE);
            Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, 800.0 - 2.75 + 1.0E-6));
            f.rideTick(seat, true);
            f.rideTick(seat, true);
            assertEquals(0.0, groundViolations(f));
            f.rideTick(seat, false);
            assertTrue(groundViolations(f) > 0);
        }
        try (var f = new JavaTickFixture()) {
            initializeBorder(f, SIZE);
            Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, 800.0 - 2.75));
            for (int tick = 0; tick < 3; tick++) f.rideTick(seat, false);
            assertEquals(0.0, groundViolations(f));
            f.rideTick(seat, true);
            assertTrue(groundViolations(f) > 0);
        }
    }

    /**
     * WorldBorder#tick runs after ClientLevel#tickEntities, and MovingBorderExtent#getMinX(0.0F) reads the size before
     * the last update: shrinking by 0.1 a tick from 1600, the border reaches 2.75 from the boat after 10 updates and
     * the boat first gathers it on ride tick 12.
     */
    @Test
    void aBoatByAShrinkingBorderMayClaimGroundFromTheTickItComesWithinReach() throws Exception {
        shrinkingBorder(ProtocolVersion.MODEL, ClientVersion.V_26_3);
        shrinkingBorder(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
    }

    private static void shrinkingBorder(ProtocolVersion protocol, ClientVersion client) throws Exception {
        try (var f = new JavaTickFixture(protocol, client)) {
            Vec3 seat = shrinkTowards(f);
            for (int tick = 0; tick < 20; tick++) {
                assertVehicleMove(f.rideTick(seat, tick >= 12), tick);
                assertEquals(0.0, groundViolations(f), client + " tick " + tick);
            }
        }
    }

    /**
     * On ride tick 10 the shrinking border is 2.75 or more from the boat at both sizes the client may hold, 10 and 9
     * updates in: neither model gathers it, so a ground claim is flagged.
     */
    @Test
    void aBoatByAShrinkingBorderCannotClaimGroundBeforeItCanComeWithinReach() throws Exception {
        for (ClientVersion client : new ClientVersion[] {ClientVersion.V_26_3, ClientVersion.V_1_21_11}) {
            ProtocolVersion protocol =
                    client == ClientVersion.V_26_3 ? ProtocolVersion.MODEL : ProtocolVersion.V1_21_11;
            try (var f = new JavaTickFixture(protocol, client)) {
                Vec3 seat = shrinkTowards(f);
                for (int tick = 0; tick < 10; tick++) f.rideTick(seat, false);
                assertEquals(0.0, groundViolations(f), client.toString());
                f.rideTick(seat, true);
                assertTrue(groundViolations(f) > 0, client.toString());
            }
        }
    }

    /** Within reach of the shrinking border a boat at rest may deny ground from 1.21.11: Lithium leaves it out. */
    @Test
    void aBoatAtRestByAShrinkingBorderMayDenyGroundFrom1_21_11() throws Exception {
        for (ClientVersion client : new ClientVersion[] {ClientVersion.V_26_3, ClientVersion.V_1_21_11}) {
            ProtocolVersion protocol =
                    client == ClientVersion.V_26_3 ? ProtocolVersion.MODEL : ProtocolVersion.V1_21_11;
            try (var f = new JavaTickFixture(protocol, client)) {
                Vec3 seat = shrinkTowards(f);
                for (int tick = 0; tick < 20; tick++) f.rideTick(seat, tick >= 12);
                f.rideTick(seat, false);
                assertEquals(0.0, groundViolations(f), client.toString());
            }
        }
    }

    /** A boat 3.25 from the south edge of a border that starts shrinking by 0.1 a tick. */
    private static Vec3 shrinkTowards(JavaTickFixture f) {
        initializeBorder(f, SIZE);
        Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, 800.0 - 3.25));
        for (int tick = 0; tick < 2; tick++) assertVehicleMove(f.rideTick(seat, false), tick);
        var packet = new ClientboundSetBorderLerpSize(SIZE, SIZE - 10.0, 100L);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_BORDER_LERP_SIZE, packet, false);
        f.player.checkManager.getWorldBorder().onSetBorderLerpSize(event, f.player, packet);
        f.pongThrough(f.player.lastTransactionSent.get());
        return seat;
    }

    /** The reported move is the simulated one. */
    private static void assertVehicleMove(PredictionResult result, int tick) {
        double offset =
                result.getTarget().subtract(result.getAcceptedClosestToTarget()).length();
        assertTrue(offset < 1.0E-5 && !result.isExempt(), "tick " + tick + " vehicle offset " + offset);
    }

    private static void initializeBorder(JavaTickFixture f, double size) {
        initializeBorder(f, size, size, 0L);
    }

    private static void initializeBorder(JavaTickFixture f, double from, double to, long length) {
        initializeBorder(f, 0.0, 0.0, from, to, length);
    }

    private static void initializeBorder(
            JavaTickFixture f, double centerX, double centerZ, double from, double to, long length) {
        var packet = new ClientboundInitializeBorder(centerX, centerZ, from, to, length, 29_999_984);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.INITIALIZE_BORDER, packet, false);
        f.player.checkManager.getWorldBorder().onInitializeBorder(event, f.player, packet);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static double groundViolations(JavaTickFixture f) {
        return f.player.checkManager.getCheck(VehicleGround.class).violations;
    }

    /** An oak boat in water at {@code waterY} around {@code seat}, ridden by the player and at rest. */
    private static Vec3 mount(JavaTickFixture f, int waterY, Vec3 seat) {
        f.player.checkManager.getCheck(VehicleGround.class).setEnabled(true);
        int blockX = (int) Math.floor(seat.x);
        int blockZ = (int) Math.floor(seat.z);
        for (int chunkX = (blockX >> 4) - 1; chunkX <= (blockX >> 4) + 1; chunkX++) {
            for (int chunkZ = (blockZ >> 4) - 1; chunkZ <= (blockZ >> 4) + 1; chunkZ++) {
                f.player.compensatedWorld.ensureValidationChunkLoaded(chunkX, chunkZ);
            }
        }
        for (int x = blockX - 4; x <= blockX + 4; x++) {
            for (int z = blockZ - 4; z <= blockZ + 4; z++) {
                for (int above = waterY + 1; above <= waterY + 3; above++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, above, z), BlockIds.AIR.defaultState());
                }
                f.player.compensatedWorld.updateBlock(new BlockPos(x, waterY, z), BlockIds.WATER.defaultState());
                f.player.compensatedWorld.updateBlock(new BlockPos(x, waterY - 1, z), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        f.place(seat, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, seat, 0, 0, 0);
        f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.IN_WATER;
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.input(NONE);
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(Vec3.ZERO);
        return seat;
    }

    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    /** A border around 0, 0 whose edge is 0.0775 short of a boat at rest against it and whose ceiling is z 800. */
    private static final double LITHIUM_SIZE = 1598.47;
    /** AbstractBoat#floatBoat's horizontal friction in water. */
    private static final double WATER_FRICTION = 0.9F;

    private static final double HALF_WIDTH = 0.6875;

    /**
     * 01a29612 seq 21391-21429, turned to drift along z: the boat stops paddling 2.06 from the border's ceiling at
     * 0.398 a tick, drifts into the border, is clipped at z 799.3125 and rests there. Vanilla gathers the border from
     * twice bbMax and sends onGround true; Lithium gathers it only on the tick the movement space crosses the ceiling,
     * and sends true there and false before and after. Both pass, with the boat's moves exact.
     */
    @Test
    void aBoatDriftingIntoTheBorderMaySendVanillaOrLithiumGround() throws Exception {
        for (boolean lithium : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
                initializeBorder(f, LITHIUM_SIZE);
                List<Drift> drift = drift(797.7555938685936, 0.39848, 25);
                Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, drift.get(0).from()));
                f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, 0.0, 0.39848));
                for (int tick = 0; tick < drift.size(); tick++) {
                    Drift move = drift.get(tick);
                    boolean claim = lithium ? move.lithiumGathers() : move.vanillaGathers();
                    String name = (lithium ? "lithium" : "vanilla") + " tick " + tick;
                    PredictionResult result = f.rideTick(new Vec3(seat.x, seat.y, move.to()), claim);
                    assertVehicleMove(result, tick);
                    assertEquals(0.0, groundViolations(f), name);
                    assertNoGroundSpoof(result, name);
                }
            }
        }
    }

    /**
     * On the tick the boat hits the border both gather it, so onGround false is flagged there; so it is on every tick
     * the boat is driven against it, the first one after resting as well as the later ones.
     */
    @Test
    void aBoatHittingOrPushingIntoTheBorderCannotDenyGround() throws Exception {
        List<Drift> drift = drift(797.7555938685936, 0.39848, 8);
        int impact = 0;
        while (!drift.get(impact).lithiumGathers()) impact++;
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            initializeBorder(f, LITHIUM_SIZE);
            Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, drift.get(0).from()));
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, 0.0, 0.39848));
            for (int tick = 0; tick < impact; tick++) {
                f.rideTick(new Vec3(seat.x, seat.y, drift.get(tick).to()), false);
            }
            assertEquals(0.0, groundViolations(f));
            assertGroundSpoof(f.rideTick(new Vec3(seat.x, seat.y, drift.get(impact).to()), false));
            assertTrue(groundViolations(f) > 0);
        }
        for (int denied : new int[] {0, 2}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
                initializeBorder(f, LITHIUM_SIZE);
                Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, 800.0 - HALF_WIDTH));
                for (int tick = 0; tick < 3; tick++) f.rideTick(seat, false);
                // AbstractBoat#setInput runs after the boat's tick, which the next tick paddles by.
                f.input(FORWARD);
                paddle(f, false);
                f.rideTick(seat, false);
                for (int tick = 0; tick < denied; tick++) {
                    paddle(f, true);
                    assertVehicleMove(f.rideTick(seat, true), tick);
                }
                assertEquals(0.0, groundViolations(f), "pushing tick " + denied);
                paddle(f, true);
                assertGroundSpoof(f.rideTick(seat, false));
                assertTrue(groundViolations(f) > 0, "pushing tick " + denied);
            }
        }
    }

    /**
     * 01a281f6 seq 20701-20720, turned to push along z: the boat pushes against the ceiling of a shrinking border until
     * the ceiling steps a block inwards. On the tick of that step the client may hold either size, but only the wider
     * one stops the boat where it is, so onGround false is flagged there as on every push before it.
     */
    @Test
    void aBoatPushingIntoAShrinkingBorderCannotDenyGroundOnTheTickItsCeilingSteps() throws Exception {
        boolean stepped = false;
        for (int denied = 0; !stepped; denied++) {
            assertTrue(denied < 10, "the ceiling never stepped");
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
                initializeBorder(f, 1598.26, 600.0, 24_989L);
                Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, 800.0 - HALF_WIDTH));
                f.input(FORWARD);
                paddle(f, false);
                f.rideTick(seat, false);
                for (int tick = 0; tick < denied; tick++) {
                    paddle(f, true);
                    assertVehicleMove(f.rideTick(seat, true), tick);
                }
                assertEquals(0.0, groundViolations(f), "push " + denied);
                var border = f.player.checkManager.getWorldBorder();
                assertTrue(border.getCurrentDiameter() > 1598.0);
                paddle(f, true);
                assertGroundSpoof(f.rideTick(seat, false));
                assertTrue(groundViolations(f) > 0, "push " + denied);
                // The next tick's size before its last update is this tick's updated one.
                stepped = border.getCurrentDiameter() <= 1598.0;
            }
        }
    }

    /**
     * Placed against the border while it bobs, a boat whose last upward move vanilla clips stays 6.8E-7 below its rest
     * height: floatBoat lifts it by under 1.0E-7, which the gathered border clips to 0, so vanilla sends onGround false
     * from there and true is flagged.
     */
    @Test
    void aBoatClippedBelowItsRestHeightByTheBorderReportsNoGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            initializeBorder(f, SIZE);
            Vec3 seat = mount(f, 62, new Vec3(X, 62.52326363421957, Z));
            for (int tick = 0; tick < 5; tick++) assertVehicleMove(f.rideTick(seat, false), tick);
            assertEquals(0.0, groundViolations(f));
            f.rideTick(seat, true);
            assertTrue(groundViolations(f) > 0);
        }
    }

    /** 01a29612's border around 0, 0 at seq 21389: 1972.47 shrinking to 600 in 29409 ticks. */
    private static final int BUNDLE_SEQ = 21389;

    private static final double BUNDLE_SIZE = 1972.47;
    private static final double BUNDLE_TARGET = 600.0;
    private static final long BUNDLE_TICKS = 29_409L;
    /** 01a29612's boat after seq 21387: its position, the deltaMovement of that move, its yaw and its deltaRotation. */
    private static final Vec3 BUNDLE_START = new Vec3(983.560181692443, FALLING_Y, 50.9276771683466);

    private static final Vec3 BUNDLE_START_VELOCITY =
            new Vec3(983.560181692443 - 983.1617285517053, 0.0, 50.9276771683466 - 50.897480325169234);
    private static final float BUNDLE_START_YAW = -85.13290405273438F;
    private static final float BUNDLE_START_TURN = 0.010476055F;
    /**
     * 01a29612 seq 21388-21401: seq, x, z, onGround and yaw of each move_vehicle. The boat paddles until 21390, drifts
     * east with no keys, is clipped by the border's ceiling at x 987 on 21396 and rests against it. From 21402 the
     * client answers vehicle setbacks the bundle does not hold.
     */
    private static final double[][] BUNDLE_MOVES = {
        {21388, 983.9586446321734, 50.95825183012119, 0, -85.12347412109375, 0},
        {21389, 984.3571157390711, 50.9891741708245, 0, -85.114990234375, 0},
        {21390, 984.7555938685936, 51.02041324353905, 0, -85.10735321044922, 0},
        {21391, 985.1142241756634, 51.04852840823735, 0, -85.10047912597656, 0},
        {21392, 985.4369914434758, 51.073832055795506, 0, -85.09429168701172, 0},
        {21393, 985.7274819768115, 51.09660533799456, 0, -85.0887222290039, 0},
        {21394, 985.9889234498879, 51.11710129143075, 0, -85.08370971679688, 0},
        {21395, 986.2242207694234, 51.135547649034656, 0, -85.0792007446289, 0},
        {21396, 986.3125, 51.15214937043838, 1, -85.07514190673828, 0},
        {21397, 986.3125, 51.16709091930591, 0, -85.07148742675781, 0},
        {21398, 986.3125, 51.18053831293046, 0, -85.06819915771484, 0},
        {21399, 986.3125, 51.19264096687194, 0, -85.06523895263672, 0},
        {21400, 986.3125, 51.20353335513072, 0, -85.06257629394531, 0},
        {21401, 986.3125, 51.21333650430393, 0, -85.0601806640625, 0},
    };
    /** 01a29612 seq 21414-21429: at rest past the border's edge and its ceiling, every claim false. */
    private static final Vec3 BUNDLE_REST = new Vec3(986.3125, FALLING_Y, 51.21538405361609);

    private static final int BUNDLE_REST_SEQ = 21414;

    /**
     * 01a29612 seq 21388-21401 on its own moving border: a client with Lithium's rule paddles and drifts into the
     * border with onGround false while vanilla gathers it, claims true on the tick the border's ceiling clips it and
     * false at rest against it. Every move is the simulated one, and neither
     * VehicleGround nor GroundSpoof flags a claim.
     */
    @Test
    void aBoatOf01a29612DriftsIntoItsMovingBorderWithLithiumGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            bundleBorder(f, 21388);
            mount(f, 62, BUNDLE_START, BUNDLE_START_YAW, FORWARD);
            f.player.compensatedEntities.getEntity(BOAT).boatDeltaRotation = BUNDLE_START_TURN;
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(BUNDLE_START_VELOCITY);
            assertFalse(f.player.checkManager.getWorldBorder().holdsClockLerp());
            for (double[] move : BUNDLE_MOVES) {
                int seq = (int) move[0];
                Vec3 to = new Vec3(move[1], FALLING_Y, move[2]);
                boolean claim = move[3] != 0.0;
                float yaw = (float) move[4];
                paddle(f, seq <= 21390);
                // LocalPlayer#rideTick sends the released keys on 21390; the boat takes them after its tick.
                if (seq == 21390) f.input(NONE);
                f.player.xRot = yaw;
                PredictionResult result = f.rideTick(to, claim);
                assertVehicleMove(result, seq);
                assertEquals(0.0, groundViolations(f), "seq " + seq);
                assertNoGroundSpoof(result, "seq " + seq);
            }
        }
    }

    /**
     * 01a29612 seq 21388-21396 with false on 21396, where the border's ceiling clips the boat: Lithium's rule gathers
     * the border there too.
     */
    @Test
    void aBoatOf01a29612CannotDenyGroundOnTheTickItsBorderClipsIt() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            bundleBorder(f, 21388);
            mount(f, 62, BUNDLE_START, BUNDLE_START_YAW, FORWARD);
            f.player.compensatedEntities.getEntity(BOAT).boatDeltaRotation = BUNDLE_START_TURN;
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(BUNDLE_START_VELOCITY);
            for (double[] move : BUNDLE_MOVES) {
                int seq = (int) move[0];
                paddle(f, seq <= 21390);
                if (seq == 21390) f.input(NONE);
                f.player.xRot = (float) move[4];
                PredictionResult result = f.rideTick(new Vec3(move[1], FALLING_Y, move[2]), false);
                assertVehicleMove(result, seq);
                if (seq < 21396) {
                    assertEquals(0.0, groundViolations(f), "seq " + seq);
                    continue;
                }
                assertTrue(groundViolations(f) > 0, "seq " + seq);
                return;
            }
        }
    }

    /**
     * 01a29612 seq 21415-21429: at rest past the edge of its moving border, the false of a client with Lithium's rule
     * is accepted.
     */
    @Test
    void aBoatOf01a29612AtRestPastItsMovingBorderMaySendLithiumGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            bundleBorder(f, BUNDLE_REST_SEQ);
            Vec3 seat = mount(f, 62, BUNDLE_REST);
            for (int seq = BUNDLE_REST_SEQ + 1; seq <= 21429; seq++) {
                PredictionResult result = f.rideTick(seat, false);
                assertVehicleMove(result, seq);
                assertEquals(0.0, groundViolations(f), "seq " + seq);
                assertNoGroundSpoof(result, "seq " + seq);
            }
        }
    }

    /**
     * 01a287dc seq 28297-28305: a boat settling on the water near the border moves less than the collision epsilon each
     * tick, which a client that gathers the border cannot send. Its false is accepted.
     */
    @Test
    void aBoatSettlingByTheBorderMaySendLithiumGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            bundleBorder(f, BUNDLE_REST_SEQ);
            mount(f, 62, new Vec3(BUNDLE_REST.x, RECORDED_SETTLING[0], BUNDLE_REST.z));
            for (int tick = 1; tick < RECORDED_SETTLING.length; tick++) {
                Vec3 to = new Vec3(BUNDLE_REST.x, RECORDED_SETTLING[tick], BUNDLE_REST.z);
                PredictionResult result = f.rideTick(to, false);
                assertVehicleMove(result, tick);
                assertEquals(0.0, groundViolations(f), "tick " + tick);
                assertNoGroundSpoof(result, "tick " + tick);
            }
        }
    }

    private static final double[] RECORDED_SETTLING = {
        62.523264312744644, 62.52326431274461, 62.523264312744544, 62.523264312744466, 62.52326431274438,
        62.523264312744296, 62.52326431274422, 62.52326431274415, 62.523264312744104,
    };

    private static void assertNoGroundSpoof(PredictionResult result, String tick) {
        assertFalse(result.hasFlag(NoFallPseudo.class), tick + " " + JavaTickFixture.describe(result));
    }

    /**
     * A 1.21.11 client with Lithium 0.21.3, recorded: from rest the boat paddles east into a static border whose edge is
     * at x 6014, is clipped at x 6013.3125, pushes for 13 ticks and rests there. It claims ground on the tick the border
     * stops it and while it pushes, and no ground on every other tick. Every move is the simulated one and neither
     * VehicleGround nor GroundSpoof flags.
     */
    @Test
    void aRecordedLithiumBoatDrivenIntoTheBorderIsNotFlagged() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            initializeBorder(f, 5914.0, 2404.5, 200.0, 200.0, 0L);
            Vec3 seat = mount(f, 62, new Vec3(6006.0, FALLING_Y, 2408.5), RECORDED_YAW, NONE);
            for (int x = 6002; x <= 6020; x++) {
                for (int z = 2404; z <= 2412; z++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, 61, z), BlockIds.STONE.defaultState());
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, 62, z), BlockIds.WATER.defaultState());
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, 63, z), BlockIds.AIR.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.player.xRot = RECORDED_YAW;
            for (int tick = 0; tick < 3; tick++) recordedTick(f, seat.x, false, false, "at rest " + tick);
            f.input(FORWARD);
            recordedTick(f, seat.x, false, false, "forward pressed");
            for (double x : RECORDED_DRIVE) recordedTick(f, x, true, false, "x " + x);
            for (int tick = 0; tick < 13; tick++) {
                if (tick == 12) f.input(NONE);
                recordedTick(f, RECORDED_STOP, true, true, "push " + tick);
            }
            for (int tick = 0; tick < 26; tick++) recordedTick(f, RECORDED_STOP, false, false, "touching " + tick);
        }
    }

    private static void recordedTick(JavaTickFixture f, double x, boolean paddling, boolean claim, String tick) {
        paddle(f, paddling);
        PredictionResult result = f.rideTick(new Vec3(x, FALLING_Y, 2408.5), claim);
        double offset =
                result.getTarget().subtract(result.getAcceptedClosestToTarget()).length();
        assertTrue(offset < 1.0E-5 && !result.isExempt(), tick + " vehicle offset " + offset);
        assertEquals(0.0, groundViolations(f), tick);
        assertNoGroundSpoof(result, tick);
    }

    private static final float RECORDED_YAW = -90.0F;
    private static final double RECORDED_STOP = 6013.3125;
    /** The recorded boat's x on each tick from the first paddled one to the last before the border stops it. */
    private static final double[] RECORDED_DRIVE = {
        6006.039999999106, 6006.115999996454, 6006.224399991361, 6006.361959983298,
        6006.525763971868, 6006.713187556782, 6006.921868777842, 6007.1496818709265,
        6007.394713648377, 6007.655242241346, 6007.929717967912, 6008.2167461143845,
        6008.515071438472, 6008.823564222143, 6009.141207719199, 6009.4670868580815,
        6009.800378074412, 6010.140340160269, 6010.486306028542, 6010.837675300844,
        6011.193907636645, 6011.554516729479, 6011.919064903537, 6012.287158250604,
        6012.658442253294, 6013.03259784597,
    };

    /**
     * 01a281ef seq 19950-19959: paddling along a static border 2.6 from its edge, where vanilla gathers it and
     * Lithium does not, the client claims onGround false. Every move is the simulated one and every claim passes.
     */
    @Test
    void aBoatOf01a281efPaddlingAlongItsStaticBorderMaySendLithiumGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            initializeBorder(f, SIZE);
            double[] first = STATIC_PADDLE[0];
            Vec3 seat = mount(f, 62, new Vec3(first[0], FALLING_Y, first[1]), STATIC_PADDLE_YAW, FORWARD);
            f.player.compensatedEntities.getEntity(BOAT).boatDeltaRotation = STATIC_PADDLE_TURN;
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(STATIC_PADDLE_VELOCITY);
            float yaw = STATIC_PADDLE_YAW;
            float turn = STATIC_PADDLE_TURN;
            for (int tick = 1; tick < STATIC_PADDLE.length; tick++) {
                double[] move = STATIC_PADDLE[tick];
                turn *= 0.9F;
                yaw += turn;
                f.player.xRot = yaw;
                paddle(f, true);
                PredictionResult result = f.rideTick(new Vec3(move[0], seat.y, move[1]), move[2] != 0.0);
                String seq = "seq " + (19949 + tick);
                assertVehicleMove(result, 19949 + tick);
                assertEquals(0.0, groundViolations(f), seq);
                assertNoGroundSpoof(result, seq);
            }
        }
    }

    /** Near the border a 1.21.11 boat falling through the air still cannot claim ground. */
    @Test
    void aBoatInTheAirByTheBorderCannotClaimGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            initializeBorder(f, SIZE);
            Vec3 seat = mount(f, 40, new Vec3(X, 70.0, Z));
            f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.IN_AIR;
            assertGroundSpoof(f.rideTick(new Vec3(seat.x, seat.y - 0.04, seat.z), true));
            assertTrue(groundViolations(f) > 0);
        }
    }

    /** A 1.21.11 boat resting on stone cannot deny ground, by the border or away from it: Entity#move lands it. */
    @Test
    void aBoatOnStoneCannotDenyGround() throws Exception {
        for (double size : new double[] {SIZE, 4000.0}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
                initializeBorder(f, size);
                Vec3 seat = mount(f, 61, new Vec3(X, 62.0, Z));
                for (int x = (int) Math.floor(X) - 4; x <= (int) Math.floor(X) + 4; x++) {
                    for (int z = (int) Math.floor(Z) - 4; z <= (int) Math.floor(Z) + 4; z++) {
                        f.player.compensatedWorld.updateBlock(new BlockPos(x, 61, z), BlockIds.STONE.defaultState());
                    }
                }
                f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.ON_LAND;
                for (int tick = 0; tick < 3; tick++) assertNoGroundSpoof(f.rideTick(seat, true), "size " + size);
                assertEquals(0.0, groundViolations(f), "size " + size);
                assertGroundSpoof(f.rideTick(seat, false));
                assertTrue(groundViolations(f) > 0, "size " + size);
                assertEquals(0.0, f.player.checkManager.getNoFallPseudo().violations, "one claim flagged twice");
            }
        }
    }

    private static void assertGroundSpoof(PredictionResult result) {
        assertTrue(result.hasFlag(NoFallPseudo.class), JavaTickFixture.describe(result));
    }

    /**
     * 01a281ef seq 19949-19959, x, z and onGround of each move_vehicle, all at y 62.523264312744146 by the static border
     * of 1600 around 0, 0: the boat paddles west with forward held, 2.6 from the south edge, still turning by the
     * deltaRotation it carries.
     */
    private static final double[][] STATIC_PADDLE = {
        {148.27145830257592, 797.3965953080354, 0},
        {147.87300386254464, 797.402482488718, 0},
        {147.47448492462755, 797.4050984995674, 0},
        {147.0759187903854, 797.4046135998733, 0},
        {146.67732050223125, 797.4011963635048, 0},
        {146.27870290543248, 797.3950138379066, 0},
        {145.8800770317382, 797.3862278641163, 0},
        {145.48145218014832, 797.3749955904204, 0},
        {145.08283600450676, 797.3614699355757, 0},
        {144.6842349350622, 797.3457961847251, 0},
        {144.28565424494818, 797.3281127492672, 0},
    };
    /** 01a281ef's boat yaw at seq 19949, and the deltaRotation that turns it to each later recorded yaw. */
    private static final float STATIC_PADDLE_YAW = 93.31503295898438F;

    private static final float STATIC_PADDLE_TURN = 0.3102602F;
    /** AbstractBoat's deltaMovement after 01a281ef seq 19949. */
    private static final Vec3 STATIC_PADDLE_VELOCITY = new Vec3(-0.39837006005393505, 0.0, 0.009326218330443226);

    /**
     * AbstractBoat#floatBoat never gives a higher vertical deltaMovement for a lower one it starts from, in every
     * status and on the IN_AIR water-entry branch: what the at-most-zero vertical carry of a boat by the border rests
     * on.
     */
    @Test
    void floatBoatIsMonotoneInTheVerticalSpeedItStartsFrom() throws Exception {
        double[] speeds = {-1.0, -0.04, -1.0E-7, -4.683753385137379E-16, 0.0, 1.0E-9, 0.04, 1.0};
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, 0.5));
            var context = f.rideTick(seat, false).getSimulationContext();
            f.player.packetStateData.markVehicleMove(true);
            double waterLevel = f.player.boatData.waterLevel;
            assertEquals(
                    -4.683753385137379E-16,
                    floated(f, context, BoatEntityStatus.IN_WATER, BoatEntityStatus.IN_WATER, waterLevel, 0.0));
            for (BoatEntityStatus old : BoatEntityStatus.values()) {
                for (BoatEntityStatus status : BoatEntityStatus.values()) {
                    double last = Double.NEGATIVE_INFINITY;
                    for (double speed : speeds) {
                        double y = floated(f, context, old, status, waterLevel, speed);
                        assertTrue(y >= last, old + " -> " + status + " from " + speed + ": " + y + " < " + last);
                        last = y;
                    }
                }
            }
        }
    }

    /** The vertical deltaMovement BoatTransform gives a boat of these statuses from the vertical speed {@code vy}. */
    private static double floated(
            JavaTickFixture f,
            SimulationContext context,
            BoatEntityStatus old,
            BoatEntityStatus status,
            double waterLevel,
            double vy) {
        f.player.boatData.oldStatus = old;
        f.player.boatData.status = status;
        f.player.boatData.waterLevel = waterLevel;
        f.player.boatData.oldStatusMayBeInAir = false;
        PredVector start = new PredVector(new Vec3(0.1, vy, 0.1));
        return new BoatTransform().handleUncertainty(f.player, null, null, context, null, start, start).y;
    }

    /** 01a29612's border as the client holds it at {@code seq}. */
    private static void bundleBorder(JavaTickFixture f, int seq) {
        long remaining = BUNDLE_TICKS - (seq - BUNDLE_SEQ);
        double size = BUNDLE_TARGET + (BUNDLE_SIZE - BUNDLE_TARGET) * remaining / BUNDLE_TICKS;
        initializeBorder(f, size, BUNDLE_TARGET, remaining);
    }

    /**
     * One tick of a boat drifting along z with no keys from {@code from} to {@code to}: whether vanilla's
     * WorldBorder#isInsideCloseToBorder and Lithium's appendWorldBorderCollision gather the border of
     * {@link #LITHIUM_SIZE} for its movement.
     */
    private record Drift(double from, double to, boolean vanillaGathers, boolean lithiumGathers) {}

    /**
     * AbstractBoat#tick from {@code z} at {@code velocity} with no keys: floatBoat's friction, then Entity#move, which
     * the border's shape clips at z 800 and which then zeroes the velocity.
     */
    private static List<Drift> drift(double z, double velocity, int ticks) {
        double edge = LITHIUM_SIZE / 2.0;
        List<Drift> drift = new ArrayList<>();
        for (int tick = 0; tick < ticks; tick++) {
            velocity *= WATER_FRICTION;
            double maxZ = z + HALF_WIDTH;
            double bbMax = Math.max(2.0 * HALF_WIDTH + velocity, 1.0);
            boolean vanilla = edge - z < bbMax * 2.0;
            boolean lithium = maxZ + velocity > Math.ceil(edge);
            double move = lithium ? Math.ceil(edge) - maxZ : velocity;
            if (lithium) velocity = 0.0;
            drift.add(new Drift(z, z + move, vanilla, lithium));
            z += move;
        }
        return drift;
    }

    private static void paddle(JavaTickFixture f, boolean paddling) {
        var paddle = new ServerboundPaddleBoat(paddling, paddling);
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.PADDLE_BOAT, paddle), f.player);
    }

    /** {@link #mount} with the boat at {@code yaw} and the rider holding {@code keys}. */
    private static Vec3 mount(JavaTickFixture f, int waterY, Vec3 seat, float yaw, ServerboundPlayerInput keys) {
        f.player.checkManager.getCheck(VehicleGround.class).setEnabled(true);
        int blockX = (int) Math.floor(seat.x);
        int blockZ = (int) Math.floor(seat.z);
        for (int chunkX = (blockX >> 4) - 1; chunkX <= (blockX >> 4) + 1; chunkX++) {
            for (int chunkZ = (blockZ >> 4) - 1; chunkZ <= (blockZ >> 4) + 1; chunkZ++) {
                f.player.compensatedWorld.ensureValidationChunkLoaded(chunkX, chunkZ);
            }
        }
        for (int x = blockX - 4; x <= blockX + 4; x++) {
            for (int z = blockZ - 4; z <= blockZ + 4; z++) {
                for (int above = waterY + 1; above <= waterY + 3; above++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, above, z), BlockIds.AIR.defaultState());
                }
                f.player.compensatedWorld.updateBlock(new BlockPos(x, waterY, z), BlockIds.WATER.defaultState());
                f.player.compensatedWorld.updateBlock(new BlockPos(x, waterY - 1, z), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        f.place(seat, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, seat, yaw, 0, 0);
        f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.IN_WATER;
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = yaw;
        f.player.yRot = 0;
        f.input(keys);
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(Vec3.ZERO);
        return seat;
    }

    @Test
    void aSizePacketNotYetHandledLeavesTheRunningLerpMoving() throws Exception {
        try (var f = new JavaTickFixture()) {
            initializeBorder(f, SIZE);
            Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, 800.0 - 2.72));
            f.rideTick(seat, true);
            f.rideTick(seat, true);
            var lerp = new ClientboundSetBorderLerpSize(SIZE, SIZE + 4.0, 100L);
            f.player
                    .checkManager
                    .getWorldBorder()
                    .onSetBorderLerpSize(
                            new PacketSendEvent<>(
                                    f.fixture.user,
                                    ConnectionPhase.PLAY,
                                    ClientboundPackets.SET_BORDER_LERP_SIZE,
                                    lerp,
                                    false),
                            f.player,
                            lerp);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.sendTransaction();
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick(seat, true);
            var size = new ClientboundSetBorderSize(SIZE);
            f.player
                    .checkManager
                    .getWorldBorder()
                    .onSetBorderSize(
                            new PacketSendEvent<>(
                                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_BORDER_SIZE, size, false),
                            f.player,
                            size);
            f.rideTick(seat, true);
            f.rideTick(seat, true);
            f.rideTick(seat, false);
            assertEquals(0.0, groundViolations(f));
        }
    }
}
