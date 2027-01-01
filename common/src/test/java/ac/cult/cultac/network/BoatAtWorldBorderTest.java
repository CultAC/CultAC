package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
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

    private static final double X = -82.5;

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
        PredictionResult last = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        return f.player.checkManager.getCheck(VehicleGround.class).violations
                + (last.hasFlag(NoFallPseudo.class) || last.hasFlag(VehicleOffset.class) ? 1 : 0);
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

    /** A border around 0, 0 whose edge is 0.0625 short of a boat at rest against it and whose ceiling is z 600. */
    private static final double LITHIUM_SIZE = 1198.5;

    /** AbstractBoat#floatBoat's horizontal friction in water. */
    private static final double WATER_FRICTION = 0.9F;

    private static final double HALF_WIDTH = 0.6875;

    /**
     * The boat stops paddling 2.06 from the border's ceiling at
     * 0.398 a tick, drifts into the border, is clipped at z 799.3125 and rests there. Vanilla gathers the border from
     * twice bbMax and sends onGround true; Lithium gathers it only on the tick the movement space crosses the ceiling,
     * and sends true there and false before and after. Both pass, with the boat's moves exact.
     */
    @Test
    void aBoatDriftingIntoTheBorderMaySendVanillaOrLithiumGround() throws Exception {
        for (boolean lithium : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
                initializeBorder(f, LITHIUM_SIZE);
                List<Drift> drift = drift(597.75, 0.4, 25);
                Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, drift.get(0).from()));
                f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, 0.0, 0.4));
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
        List<Drift> drift = drift(597.75, 0.4, 8);
        int impact = 0;
        while (!drift.get(impact).lithiumGathers()) impact++;
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            initializeBorder(f, LITHIUM_SIZE);
            Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, drift.get(0).from()));
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, 0.0, 0.4));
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
                Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, 600.0 - HALF_WIDTH));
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
     * The boat pushes against the ceiling of a shrinking border until
     * the ceiling steps a block inwards. On the tick of that step the client may hold either size, but only the wider
     * one stops the boat where it is, so onGround false is flagged there as on every push before it.
     */
    @Test
    void aBoatPushingIntoAShrinkingBorderCannotDenyGroundOnTheTickItsCeilingSteps() throws Exception {
        boolean stepped = false;
        for (int denied = 0; !stepped; denied++) {
            assertTrue(denied < 10, "the ceiling never stepped");
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
                initializeBorder(f, 1198.25, 600.0, 25_000L);
                Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, 600.0 - HALF_WIDTH));
                f.input(FORWARD);
                paddle(f, false);
                f.rideTick(seat, false);
                for (int tick = 0; tick < denied; tick++) {
                    paddle(f, true);
                    assertVehicleMove(f.rideTick(seat, true), tick);
                }
                assertEquals(0.0, groundViolations(f), "push " + denied);
                var border = f.player.checkManager.getWorldBorder();
                assertTrue(border.getCurrentDiameter() > 1198.0);
                paddle(f, true);
                assertGroundSpoof(f.rideTick(seat, false));
                assertTrue(groundViolations(f) > 0, "push " + denied);
                // The next tick's size before its last update is this tick's updated one.
                stepped = border.getCurrentDiameter() <= 1198.0;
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

    /** A border around 0, 0 shrinking from 1399.5 to 600 over 30000 ticks: its ceiling stays at x 700. */
    private static final double MOVING_SIZE = 1399.5;

    private static final double MOVING_TARGET = 600.0;

    private static final long MOVING_TICKS = 30_000L;

    private static final double CEILING = 700.0;

    /** Facing east. */
    private static final float EAST_YAW = -90.0F;

    /** AbstractBoat#controlBoat's forward thrust, and the speed it settles at against floatBoat's water friction. */
    private static final float THRUST = 0.04F;

    private static final double CRUISE = 0.4;

    private static final Vec3 EAST_START = new Vec3(696.5, FALLING_Y, 30.5);

    private static final Vec3 EAST_VELOCITY = new Vec3(CRUISE, 0.0, 0.0);

    /** The ticks the boat paddles before the keys go up, and the ticks of the whole run. */
    private static final int PADDLED = 3;

    private static final int RUN = 14;

    private static final Vec3 REST = new Vec3(CEILING - HALF_WIDTH, FALLING_Y, 30.5);

    private static final int REST_TICK = 26;

    private static final int REST_TICKS = 15;

    /** One move_vehicle of the eastward run: the boat's x and Lithium's ground claim, true where the ceiling clips. */
    private record Eastward(double x, boolean clipped) {}

    /**
     * AbstractBoat#tick from {@link #EAST_START} at cruising speed: floatBoat's friction, controlBoat's thrust while the
     * forward key is down, then Entity#move, which the ceiling clips and which then zeroes the velocity.
     */
    private static List<Eastward> eastward() {
        double x = EAST_START.x;
        double velocity = CRUISE;
        List<Eastward> run = new ArrayList<>();
        for (int tick = 0; tick < RUN; tick++) {
            velocity *= WATER_FRICTION;
            if (tick < PADDLED) velocity += THRUST;
            boolean clipped = x + HALF_WIDTH + velocity > CEILING;
            x = clipped ? CEILING - HALF_WIDTH : x + velocity;
            if (clipped) velocity = 0.0;
            run.add(new Eastward(x, clipped));
        }
        return run;
    }

    /**
     * On its moving border a client with Lithium's rule paddles and drifts into the border with onGround false while
     * vanilla gathers it, claims true on the tick the border's ceiling clips it and false at rest against it. Every
     * move is the simulated one, and neither VehicleGround nor GroundSpoof flags a claim.
     */
    @Test
    void aBoatDriftsIntoItsMovingBorderWithLithiumGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            movingBorder(f, 0);
            mount(f, 62, EAST_START, EAST_YAW, FORWARD);
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(EAST_VELOCITY);
            assertFalse(f.player.checkManager.getWorldBorder().holdsClockLerp());
            List<Eastward> run = eastward();
            assertTrue(run.stream().anyMatch(Eastward::clipped), "the ceiling never clipped the boat");
            for (int tick = 0; tick < run.size(); tick++) {
                Eastward move = run.get(tick);
                PredictionResult result = eastwardTick(f, tick, move.x(), move.clipped());
                assertVehicleMove(result, tick);
                assertEquals(0.0, groundViolations(f), "tick " + tick);
                assertNoGroundSpoof(result, "tick " + tick);
            }
        }
    }

    /** The same run with false on the tick the border's ceiling clips the boat: Lithium's rule gathers it there too. */
    @Test
    void aBoatCannotDenyGroundOnTheTickItsMovingBorderClipsIt() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            movingBorder(f, 0);
            mount(f, 62, EAST_START, EAST_YAW, FORWARD);
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(EAST_VELOCITY);
            List<Eastward> run = eastward();
            for (int tick = 0; tick < run.size(); tick++) {
                PredictionResult result = eastwardTick(f, tick, run.get(tick).x(), false);
                assertVehicleMove(result, tick);
                if (!run.get(tick).clipped()) {
                    assertEquals(0.0, groundViolations(f), "tick " + tick);
                    continue;
                }
                assertTrue(groundViolations(f) > 0, "tick " + tick);
                return;
            }
            throw new AssertionError("the ceiling never clipped the boat");
        }
    }

    private static PredictionResult eastwardTick(JavaTickFixture f, int tick, double x, boolean claim) {
        paddle(f, tick < PADDLED);
        // LocalPlayer#rideTick sends the released keys; the boat takes them after its tick.
        if (tick == PADDLED - 1) f.input(NONE);
        f.player.xRot = EAST_YAW;
        return f.rideTick(new Vec3(x, FALLING_Y, EAST_START.z), claim);
    }

    /**
     * At rest past the edge of its moving border and against its ceiling, the false of a client with Lithium's rule is
     * accepted.
     */
    @Test
    void aBoatAtRestPastItsMovingBorderMaySendLithiumGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            movingBorder(f, REST_TICK);
            Vec3 seat = mount(f, 62, REST);
            for (int tick = 0; tick < REST_TICKS; tick++) {
                PredictionResult result = f.rideTick(seat, false);
                assertVehicleMove(result, tick);
                assertEquals(0.0, groundViolations(f), "tick " + tick);
                assertNoGroundSpoof(result, "tick " + tick);
            }
        }
    }

    /**
     * A boat settling on the water near the border moves less than the collision epsilon each tick, which a client that
     * gathers the border cannot send. Its false is accepted.
     */
    @Test
    void aBoatSettlingByTheBorderMaySendLithiumGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            movingBorder(f, REST_TICK);
            double[] heights = settling(FALLING_Y + 5.0E-13, 9);
            mount(f, 62, new Vec3(REST.x, heights[0], REST.z));
            for (int tick = 1; tick < heights.length; tick++) {
                assertTrue(Math.abs(heights[tick] - heights[tick - 1]) < 1.0E-7);
                Vec3 to = new Vec3(REST.x, heights[tick], REST.z);
                PredictionResult result = f.rideTick(to, false);
                assertVehicleMove(result, tick);
                assertEquals(0.0, groundViolations(f), "tick " + tick);
                assertNoGroundSpoof(result, "tick " + tick);
            }
        }
    }

    /** AbstractBoat#floatBoat's gravity and buoyancy from rest at {@code y}, in water at y 62. */
    private static double[] settling(double y, int ticks) {
        double[] heights = new double[ticks];
        double velocity = 0.0;
        double surface = 62 + 8.0F / 9.0F;
        for (int tick = 0; tick < ticks; tick++) {
            heights[tick] = y;
            velocity += -0.04F;
            double buoyancy = (surface - y) / 0.5625F;
            velocity = (velocity + buoyancy * (0.04 / 0.65)) * 0.75;
            y += velocity;
        }
        return heights;
    }

    private static void assertNoGroundSpoof(PredictionResult result, String tick) {
        assertFalse(result.hasFlag(NoFallPseudo.class), tick + " " + JavaTickFixture.describe(result));
    }

    /** The static border's east edge. */
    private static final double DRIVE_EDGE = 4000.0;

    private static final double DRIVE_Z = 500.5;

    /**
     * Under Lithium's rule, from rest the boat paddles east into a static border, is clipped at x 3999.3125, pushes for
     * 13 ticks and rests there. It claims ground on the tick the border stops it and while it pushes, and no ground on
     * every other tick. Every move is the simulated one and neither VehicleGround nor GroundSpoof flags.
     */
    @Test
    void aLithiumBoatDrivenIntoTheBorderIsNotFlagged() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            initializeBorder(f, 3900.0, 500.5, 200.0, 200.0, 0L);
            Vec3 seat = mount(f, 62, new Vec3(3992.0, FALLING_Y, DRIVE_Z), EAST_YAW, NONE);
            for (int x = 3988; x <= 4006; x++) {
                for (int z = 496; z <= 504; z++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, 61, z), BlockIds.STONE.defaultState());
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, 62, z), BlockIds.WATER.defaultState());
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, 63, z), BlockIds.AIR.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.player.xRot = EAST_YAW;
            for (int tick = 0; tick < 3; tick++) driveTick(f, seat.x, false, false, "at rest " + tick);
            f.input(FORWARD);
            driveTick(f, seat.x, false, false, "forward pressed");
            double stop = DRIVE_EDGE - HALF_WIDTH;
            double x = seat.x;
            double velocity = 0.0;
            while (true) {
                velocity = velocity * WATER_FRICTION + THRUST;
                if (x + velocity >= stop) break;
                x += velocity;
                driveTick(f, x, true, false, "x " + x);
            }
            for (int tick = 0; tick < 13; tick++) {
                if (tick == 12) f.input(NONE);
                driveTick(f, stop, true, true, "push " + tick);
            }
            for (int tick = 0; tick < 26; tick++) driveTick(f, stop, false, false, "touching " + tick);
        }
    }

    private static void driveTick(JavaTickFixture f, double x, boolean paddling, boolean claim, String tick) {
        paddle(f, paddling);
        PredictionResult result = f.rideTick(new Vec3(x, FALLING_Y, DRIVE_Z), claim);
        double offset =
                result.getTarget().subtract(result.getAcceptedClosestToTarget()).length();
        assertTrue(offset < 1.0E-5 && !result.isExempt(), tick + " vehicle offset " + offset);
        assertEquals(0.0, groundViolations(f), tick);
        assertNoGroundSpoof(result, tick);
    }

    private static final Vec3 ALONG_START = new Vec3(60.0, FALLING_Y, 797.5);

    private static final float ALONG_YAW = 95.0F;

    private static final float ALONG_TURN = 0.25F;

    /**
     * Paddling west along a static border 2.6 from its south edge, still turning by the deltaRotation it carries, where
     * vanilla gathers the border and Lithium does not, the client claims onGround false. Every move is the simulated one
     * and every claim passes.
     */
    @Test
    void aBoatPaddlingAlongAStaticBorderMaySendLithiumGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            initializeBorder(f, SIZE);
            Vec3 seat = mount(f, 62, ALONG_START, ALONG_YAW, FORWARD);
            f.player.compensatedEntities.getEntity(BOAT).boatDeltaRotation = ALONG_TURN;
            Vec3 velocity = thrust(f, ALONG_YAW).scale(CRUISE / THRUST);
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(velocity);
            float yaw = ALONG_YAW;
            float turn = ALONG_TURN;
            Vec3 at = seat;
            for (int tick = 0; tick < 10; tick++) {
                // AbstractBoat#floatBoat's friction, then controlBoat turns the boat and thrusts along its yaw.
                velocity = velocity.scale(WATER_FRICTION);
                turn *= 0.9F;
                yaw += turn;
                velocity = velocity.add(thrust(f, yaw));
                at = at.add(velocity.x, 0.0, velocity.z);
                f.player.xRot = yaw;
                paddle(f, true);
                PredictionResult result = f.rideTick(at, false);
                assertVehicleMove(result, tick);
                assertEquals(0.0, groundViolations(f), "tick " + tick);
                assertNoGroundSpoof(result, "tick " + tick);
            }
        }
    }

    private static Vec3 thrust(JavaTickFixture f, float yaw) {
        float radians = yaw * ((float) Math.PI / 180F);
        return new Vec3(
                f.player.trigHandler.sin(-radians) * THRUST, 0.0, f.player.trigHandler.cos(radians) * THRUST);
    }

    /** Near the border a 1.21.11 boat falling through the air still cannot claim ground. */
    @Test
    void aBoatInTheAirByTheBorderCannotClaimGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            initializeBorder(f, SIZE);
            Vec3 seat = mount(f, 40, new Vec3(X, 70.0, Z));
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

    /** The moving border as the client holds it {@code tick} ticks into its lerp. */
    private static void movingBorder(JavaTickFixture f, int tick) {
        long remaining = MOVING_TICKS - tick;
        double size = MOVING_TARGET + (MOVING_SIZE - MOVING_TARGET) * remaining / MOVING_TICKS;
        initializeBorder(f, size, MOVING_TARGET, remaining);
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

    /** The same with the end of the second tick rejected by the timer. */
    @Test
    void aBoatAtRestAgainstTheBorderCannotDenyGroundAfterARejectedTick() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_9, ClientVersion.V_1_21_9)) {
            initializeBorder(f, SIZE);
            Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, Z));
            f.rideTick(seat, true);
            f.rejectedTickEnd(() -> f.rideTick(seat, true));
            assertEquals(0.0, groundViolations(f));
            f.rideTick(seat, false);
            assertTrue(groundViolations(f) > 0);
        }
    }

    /**
     * 2.0 from the border's edge every tick clips and zeroes the fall. ClientPacketListener#handleMoveVehicle snaps
     * position and rotation alone, so after a correction the fall still starts from 0 and the boat reports ground.
     */
    @Test
    void aRestingBoatKeepsItsZeroFallAcrossACorrection() throws Exception {
        for (ClientVersion client : CORRECTED) {
            for (double shift : new double[] {0.0, 0.25}) {
                try (var f = resting(client)) {
                    String name = client + " shift " + shift;
                    initializeBorder(f, SIZE);
                    Vec3 at = mount(f, 62, new Vec3(X, RESTING_Y, 798.0));
                    for (int tick = 0; tick < 3; tick++) assertVehicleExact(f.rideTick(at, true), tick);
                    assertEquals(0.0, groundViolations(f), name);
                    at = at.add(shift, 0.0, 0.0);
                    correct(f, at);
                    for (int tick = 0; tick < 5; tick++) {
                        assertVehicleExact(f.rideTick(at, true), tick);
                        assertEquals(0.0, groundViolations(f), name + " tick " + tick);
                    }
                }
            }
        }
    }

    /**
     * Below its rest height a boat rises. A correction leaves it that speed, and a motion packet gives it one: it moves
     * by it, exactly, and cannot report ground.
     */
    @Test
    void aBoatWithAVerticalSpeedIsJudgedByItAfterACorrection() throws Exception {
        for (ClientVersion client : CORRECTED) {
            for (boolean motion : new boolean[] {false, true}) {
                for (boolean claim : new boolean[] {false, true}) {
                    try (var f = resting(client)) {
                        String name = client + " motion " + motion + " claim " + claim;
                        initializeBorder(f, SIZE);
                        double y = motion ? RESTING_Y : RESTING_Y - 0.1;
                        Vec3 at = mount(f, 62, new Vec3(X, y, 798.0));
                        double velocity = 0.0;
                        for (int tick = 0; tick < 3; tick++) {
                            if (!motion) {
                                velocity = floatFrom(at.y, velocity);
                                at = at.add(0.0, velocity, 0.0);
                            }
                            assertVehicleExact(f.rideTick(at, motion), tick);
                        }
                        if (motion) {
                            velocity = 0.125;
                            f.entityMotion(BOAT, new Vec3(0.0, velocity, 0.0));
                            f.pongThrough(f.player.lastTransactionSent.get());
                            f.player.sendTransaction();
                            f.pongThrough(f.player.lastTransactionSent.get());
                        } else {
                            correct(f, at);
                        }
                        assertEquals(0.0, groundViolations(f), name);
                        velocity = floatFrom(at.y, velocity);
                        at = at.add(0.0, velocity, 0.0);
                        PredictionResult moved = f.rideTick(at, claim);
                        if (!motion && !claim) assertVehicleExact(moved, 3);
                        assertEquals(claim, groundViolations(f) > 0, name);
                    }
                }
            }
        }
    }

    /** A move_vehicle to {@code at} and the client's answer to it. */
    private static void correct(JavaTickFixture f, Vec3 at) {
        f.serverMoveVehicle(at, f.player.xRot, f.player.yRot);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.moveVehicle(at, f.player.xRot, f.player.yRot, true);
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** Water on stone at {@code waterY} around {@code seat}, settled past the block-change timing. */
    private static void pool(JavaTickFixture f, int waterY, Vec3 seat) {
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
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /** Rests here with a fall of 7.2E-8 a tick from 0; floatBoat makes 1.27E-7 of that one. */
    private static final double RESTING_Y = 62.5232652;

    private static final ClientVersion[] CORRECTED = {ClientVersion.V_1_21_11, ClientVersion.V_26_3};

    private static JavaTickFixture resting(ClientVersion client) throws Exception {
        return new JavaTickFixture(
                client == ClientVersion.V_26_3 ? ProtocolVersion.MODEL : ProtocolVersion.V1_21_11, client);
    }

    /** AbstractBoat#floatBoat's vertical deltaMovement IN_WATER at height {@code y}, with water at y 62. */
    private static double floatFrom(double y, double velocity) {
        double waterLevel = 62 + 8.0F / 9.0F;
        double buoyancy = (waterLevel - y) / 0.5625F;
        return (velocity - 0.04 + buoyancy * (0.04 / 0.65)) * 0.75;
    }
}
