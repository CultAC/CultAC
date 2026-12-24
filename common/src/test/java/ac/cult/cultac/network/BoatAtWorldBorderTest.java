package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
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
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPaddleBoat;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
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
            f.rideTick(seat, true);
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
            f.rideTick(seat, false);
            assertTrue(groundViolations(f) > 0);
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
     * A boat at rest against the border from 1.21.11, whose move does not leave the border's rounded box.
     */
    @Test
    void aBoatAtRestAgainstTheBorderFrom1_21_11() throws Exception {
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
     * the boat first gathers it on the tick after the 12th.
     */
    @Test
    void aBoatByAShrinkingBorderMayClaimGroundFromTheTickItComesWithinReach() throws Exception {
        shrinkingBorder(ProtocolVersion.MODEL, ClientVersion.V_26_3);
        shrinkingBorder(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        try (var f = new JavaTickFixture()) {
            Vec3 seat = shrinkTowards(f, true);
            for (int tick = 0; tick < 3; tick++) f.rideTick(seat, false);
            assertEquals(0.0, groundViolations(f));
            f.rideTick(seat, true);
            assertTrue(groundViolations(f) > 0);
        }
    }

    private static void shrinkingBorder(ProtocolVersion protocol, ClientVersion client) throws Exception {
        try (var f = new JavaTickFixture(protocol, client)) {
            Vec3 seat = shrinkTowards(f, true);
            for (int tick = 0; tick < 20; tick++) {
                assertVehicleExact(f.rideTick(seat, tick >= 12), tick);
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
                Vec3 seat = shrinkTowards(f, true);
                for (int tick = 0; tick < 10; tick++) f.rideTick(seat, false);
                assertEquals(0.0, groundViolations(f), client.toString());
                f.rideTick(seat, true);
                assertTrue(groundViolations(f) > 0, client.toString());
            }
        }
    }

    /** A boat at rest within reach of the shrinking border from 1.21.11. */
    @Test
    void aBoatAtRestByAShrinkingBorderFrom1_21_11() throws Exception {
        for (ClientVersion client : new ClientVersion[] {ClientVersion.V_26_3, ClientVersion.V_1_21_11}) {
            ProtocolVersion protocol =
                    client == ClientVersion.V_26_3 ? ProtocolVersion.MODEL : ProtocolVersion.V1_21_11;
            try (var f = new JavaTickFixture(protocol, client)) {
                Vec3 seat = shrinkTowards(f, true);
                for (int tick = 0; tick < 20; tick++) f.rideTick(seat, tick >= 12);
                f.rideTick(seat, false);
                assertEquals(0.0, groundViolations(f), client.toString());
            }
        }
    }

    /**
     * The client starts a lerp on the tick it handles the packet, which can follow the tick the ping settles on. With
     * the packet handled a tick after the engine's start, the boat reads the size after one update fewer or as many as
     * the engine's lerp: it gathers the border from the 11th update, either on the tick it does for a lerp started with
     * the engine's or on the tick after.
     */
    @Test
    void aShrinkingBorderStartedOnALaterClientTick() throws Exception {
        for (int parity = 0; parity < 2; parity++) {
            try (var f = new JavaTickFixture()) {
                Vec3 seat = shrinkTowards(f, false);
                for (int tick = 0; tick < 20; tick++) {
                    boolean ground = tick >= 12 || tick >= 10 && tick % 2 == parity;
                    assertVehicleExact(f.rideTick(seat, ground), tick);
                    assertEquals(0.0, groundViolations(f), "tick " + tick);
                }
            }
        }
        try (var f = new JavaTickFixture()) {
            Vec3 seat = shrinkTowards(f, false);
            for (int tick = 0; tick < 9; tick++) f.rideTick(seat, false);
            assertEquals(0.0, groundViolations(f));
            f.rideTick(seat, true);
            assertTrue(groundViolations(f) > 0);
        }
    }

    /**
     * Until the client handles a size packet it keeps updating the lerp it runs. Growing by 0.04 a tick from 1600, a
     * boat 2.72 from the edge reads distances 2.72, 2.74 and 2.76 on the three ticks before it handles the packet, and
     * gathers nothing on the third.
     */
    @Test
    void aSizePacketHandledLaterLeavesTheRunningLerpMoving() throws Exception {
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
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick(seat, true);
            f.rideTick(seat, true);
            f.rideTick(seat, false);
            assertEquals(0.0, groundViolations(f));
        }
    }

    /** A boat 3.25 from the south edge of a border that starts shrinking by 0.1 a tick, settled in the same tick. */
    private static Vec3 shrinkTowards(JavaTickFixture f, boolean sameTick) {
        initializeBorder(f, SIZE);
        Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, 800.0 - 3.25));
        for (int tick = 0; tick < 2; tick++) assertVehicleExact(f.rideTick(seat, false), tick);
        var packet = new ClientboundSetBorderLerpSize(SIZE, SIZE - 10.0, 100L);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_BORDER_LERP_SIZE, packet, false);
        f.player.checkManager.getWorldBorder().onSetBorderLerpSize(event, f.player, packet);
        f.pongThrough(f.player.lastTransactionSent.get());
        if (!sameTick) f.rideTick(seat, false);
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
        return seat;
    }

    private static void initializeBorder(JavaTickFixture f, double size) {
        initializeBorder(f, size, size, 0L);
    }

    private static void initializeBorder(JavaTickFixture f, double from, double to, long length) {
        var packet = new ClientboundInitializeBorder(0.0, 0.0, from, to, length, 29_999_984);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.INITIALIZE_BORDER, packet, false);
        f.player.checkManager.getWorldBorder().onInitializeBorder(event, f.player, packet);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static double groundViolations(JavaTickFixture f) {
        return f.player.checkManager.getCheck(VehicleGround.class).violations;
    }

    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    /** At rest here floatBoat moves by -4.5E-8, under half the collision epsilon. */
    private static final double SINKING_Y = heightFloatingBy(-4.5E-8);
    /** floatBoat makes a fall of 7.9E-8 of this one at {@link #SINKING_Y}, and of that one a fall of 1.04E-7. */
    private static final double SINKING_SPEED = floatFrom(SINKING_Y, 0.0);

    /**
     * A boat driven into the border while it sinks by 7.9E-8 a tick, a distance Shapes#collide returns 0 for: the hit
     * zeroes the vertical deltaMovement, so floatBoat's next distance is -4.5E-8 and the boat reports ground again. The
     * same fall kept past the hit would be past the collision epsilon.
     */
    @Test
    void aBoatSinkingIntoTheBorderReportsGroundOnTheTicksAfterTheHit() throws Exception {
        for (int denied = -1; denied < 3; denied++) {
            try (var f = new JavaTickFixture(ProtocolVersion.V26_2, ClientVersion.V_26_2)) {
                initializeBorder(f, SIZE - 1.5);
                Vec3 seat = mount(f, 62, new Vec3(X, SINKING_Y, Z - 0.05));
                f.player
                        .checkManager
                        .getSimulationProcessor()
                        .seedStartingVelocity(new Vec3(0.0, SINKING_SPEED, 0.13));
                f.input(FORWARD);
                Vec3 against = new Vec3(seat.x, seat.y, Z);
                paddle(f, true);
                assertVehicleExact(f.rideTick(against, true), -1);
                for (int tick = 0; tick < 3 && tick != denied; tick++) {
                    paddle(f, true);
                    assertVehicleExact(f.rideTick(against, true), tick);
                }
                assertEquals(0.0, groundViolations(f), "denied " + denied);
                if (denied < 0) continue;
                paddle(f, true);
                f.rideTick(against, false);
                assertTrue(groundViolations(f) > 0, "denied " + denied);
            }
        }
    }

    /**
     * The same fall at rest within the border's reach, which the boat never touches: Entity#collide gathers the border
     * from twice bbMax, so the first tick clips and zeroes the fall and every tick reports ground.
     */
    @Test
    void aBoatSinkingWithinTheBordersReachReportsGroundOnEveryTick() throws Exception {
        for (ClientVersion client :
                new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3}) {
            ProtocolVersion protocol = client == ClientVersion.V_1_21_11
                    ? ProtocolVersion.V1_21_11
                    : client == ClientVersion.V_26_2 ? ProtocolVersion.V26_2 : ProtocolVersion.MODEL;
            try (var f = new JavaTickFixture(protocol, client)) {
                initializeBorder(f, SIZE - 1.5);
                Vec3 seat = mount(f, 62, new Vec3(X, SINKING_Y, 798.0));
                f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, SINKING_SPEED, 0.0));
                for (int tick = 0; tick < 4; tick++) {
                    assertVehicleExact(f.rideTick(seat, true), tick);
                    assertEquals(0.0, groundViolations(f), client + " tick " + tick);
                }
                f.rideTick(seat, false);
                assertTrue(groundViolations(f) > 0, client.toString());
            }
        }
    }

    /**
     * Off its prediction a boat has one candidate on every second tick, which starts from a fall below 0 by less than
     * the boat's height can hold. Beside the border each tick still takes a true ground claim and flags a false one.
     */
    @Test
    void aBoatOffItsPredictionIsJudgedOnEveryTickWithinTheBordersReach() throws Exception {
        for (boolean claim : new boolean[] {false, true}) {
            // Outside observe-only the first such move sets the boat back.
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_9, ClientVersion.V_1_21_9);
                    var ignored = JavaTickFixture.observeOnly()) {
                initializeBorder(f, SIZE - 1.5);
                Vec3 at = mount(f, 62, new Vec3(X, FALLING_Y, 797.5));
                f.rideTick(at, claim);
                for (int tick = 0; tick < 5; tick++) {
                    at = at.add(tick % 2 == 0 ? 0.16 : 0.08, 0.0, 0.0);
                    double before = groundViolations(f);
                    f.rideTick(at, claim);
                    assertEquals(!claim, groundViolations(f) > before, claim + " tick " + tick);
                }
            }
        }
    }

    /** An oak boat in water at {@code waterY} around {@code seat}, ridden by the player and at rest. */
    private static Vec3 mount(JavaTickFixture f, int waterY, Vec3 seat) {
        f.player.checkManager.getCheck(VehicleGround.class).setEnabled(true);
        pool(f, waterY, seat);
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

    /** A border around 0, 0 whose edge at z 799.25 is 0.0625 short of a boat at rest against its ceiling, z 800. */
    private static final double NEAR_SIZE = SIZE - 1.5;
    /** AbstractBoat#floatBoat's horizontal friction in water. */
    private static final double WATER_FRICTION = 0.9F;

    private static final double HALF_WIDTH = 0.6875;
    /** Where a boat stops paddling, 1.5625 from the border's ceiling, and the speed it drifts on at. */
    private static final double DRIFT_Z = 797.75;

    private static final double DRIFT_SPEED = 0.4;

    /**
     * The boat stops paddling, drifts into the border, is clipped at z 799.3125 and rests there. Vanilla gathers the border from twice bbMax and sends onGround true. The movement space
     * crosses the ceiling on one tick alone. The boat's moves are exact.
     */
    @Test
    void aBoatDriftingIntoTheBorderIsClippedAndRests() throws Exception {
        for (boolean leavesOut : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
                initializeBorder(f, NEAR_SIZE);
                List<Drift> drift = drift(DRIFT_Z, DRIFT_SPEED, 25);
                Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, drift.get(0).from()));
                f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, 0.0, DRIFT_SPEED));
                for (int tick = 0; tick < drift.size(); tick++) {
                    Drift move = drift.get(tick);
                    boolean claim = leavesOut ? move.crosses() : move.vanillaGathers();
                    assertVehicleExact(f.rideTick(new Vec3(seat.x, seat.y, move.to()), claim), tick);
                    assertEquals(0.0, groundViolations(f), (leavesOut ? "leaves out" : "vanilla") + " tick " + tick);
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
        List<Drift> drift = drift(DRIFT_Z, DRIFT_SPEED, 8);
        int impact = 0;
        while (!drift.get(impact).crosses()) impact++;
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            initializeBorder(f, NEAR_SIZE);
            Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, drift.get(0).from()));
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, 0.0, DRIFT_SPEED));
            for (int tick = 0; tick < impact; tick++) {
                f.rideTick(new Vec3(seat.x, seat.y, drift.get(tick).to()), false);
            }
            assertEquals(0.0, groundViolations(f));
            f.rideTick(new Vec3(seat.x, seat.y, drift.get(impact).to()), false);
            assertTrue(groundViolations(f) > 0);
        }
        for (int denied : new int[] {0, 2}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
                initializeBorder(f, NEAR_SIZE);
                Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, 800.0 - HALF_WIDTH));
                for (int tick = 0; tick < 3; tick++) f.rideTick(seat, false);
                // AbstractBoat#setInput runs after the boat's tick, which the next tick paddles by.
                f.input(FORWARD);
                paddle(f, false);
                f.rideTick(seat, false);
                for (int tick = 0; tick < denied; tick++) {
                    paddle(f, true);
                    assertVehicleExact(f.rideTick(seat, true), tick);
                }
                assertEquals(0.0, groundViolations(f), "pushing tick " + denied);
                paddle(f, true);
                f.rideTick(seat, false);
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
                initializeBorder(f, 1598.25, 600.0, 25_000L);
                Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, 800.0 - HALF_WIDTH));
                f.input(FORWARD);
                paddle(f, false);
                f.rideTick(seat, false);
                for (int tick = 0; tick < denied; tick++) {
                    paddle(f, true);
                    assertVehicleExact(f.rideTick(seat, true), tick);
                }
                assertEquals(0.0, groundViolations(f), "push " + denied);
                var border = f.player.checkManager.getWorldBorder();
                assertTrue(border.getCurrentDiameter() > 1598.0);
                paddle(f, true);
                f.rideTick(seat, false);
                assertTrue(groundViolations(f) > 0, "push " + denied);
                // The next tick's size before its last update is this tick's updated one.
                stepped = border.getCurrentDiameter() <= 1598.0;
            }
        }
    }

    /**
     * 1.3 from the border's edge with a fall of 4.5E-8 from rest. The unchanged height shows the border was collected, so
     * the fall starts from 0 again and the boat keeps reporting ground.
     */
    @Test
    void aBoatByTheBorderThatDoesNotFallCannotDenyGround() throws Exception {
        for (boolean falls : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture()) {
                initializeBorder(f, NEAR_SIZE);
                Vec3 seat = mount(f, 62, new Vec3(X, SINKING_Y, 798.0));
                double velocity = 0.0;
                double y = seat.y;
                for (int tick = 0; tick < 3; tick++) {
                    if (falls) {
                        velocity = floatFrom(y, velocity);
                        y += velocity;
                    }
                    assertVehicleExact(f.rideTick(new Vec3(seat.x, y, seat.z), !falls), tick);
                    assertEquals(0.0, groundViolations(f), falls + " tick " + tick);
                }
                if (falls) continue;
                f.rideTick(seat, false);
                assertTrue(groundViolations(f) > 0);
            }
        }
    }

    /**
     * A boat that rises beside the border by less than its height can hold. A server velocity or teleport replaces the
     * rise before the hit.
     */
    @Test
    void aReplacedVelocityEndsTheRiseABoatMayKeepAtTheBorder() throws Exception {
        for (Replacement replacement : Replacement.values()) {
            try (var f = new JavaTickFixture()) {
                initializeBorder(f, NEAR_SIZE);
                List<Drift> drift = drift(DRIFT_Z, DRIFT_SPEED, 8);
                Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y, drift.get(0).from()));
                f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, 2.0E-15, 0.0));
                f.rideTick(seat, false);
                Vec3 velocity = new Vec3(0.0, 0.0, DRIFT_SPEED);
                switch (replacement) {
                    case NONE -> f.player.checkManager.getSimulationProcessor().seedStartingVelocity(velocity);
                    case MOTION -> f.entityMotion(BOAT, velocity);
                    case TELEPORT -> teleport(f, seat, velocity);
                }
                f.pongThrough(f.player.lastTransactionSent.get());
                f.player.sendTransaction();
                f.pongThrough(f.player.lastTransactionSent.get());
                f.player.checkManager.getSimulationProcessor().seedStartingVelocity(velocity);
                for (Drift move : drift) {
                    f.rideTick(new Vec3(seat.x, seat.y, move.to()), false);
                    if (move.crosses()) break;
                    assertEquals(0.0, groundViolations(f), replacement.toString());
                }
                assertEquals(replacement != Replacement.NONE, groundViolations(f) > 0, replacement.toString());
            }
        }
    }

    /** A boat that stood on stone, is snapped onto water and drifts into the border cannot deny ground on the hit. */
    @Test
    void aBoatThatStoodOnStoneCannotDenyGroundWhenItHitsTheBorder() throws Exception {
        try (var f = new JavaTickFixture()) {
            List<Drift> drift = drift(DRIFT_Z, DRIFT_SPEED, 8);
            Vec3 water = new Vec3(X, FALLING_Y, drift.get(0).from());
            Vec3 stone = mount(f, 61, new Vec3(X, 62.0, 760.0));
            for (int x = (int) Math.floor(X) - 4; x <= (int) Math.floor(X) + 4; x++) {
                for (int z = 756; z <= 764; z++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, 61, z), BlockIds.STONE.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            initializeBorder(f, NEAR_SIZE);
            f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.ON_LAND;
            for (int tick = 0; tick < 3; tick++) f.rideTick(stone, true);
            assertEquals(0.0, groundViolations(f));
            pool(f, 62, water);
            f.serverMoveVehicle(water, f.player.xRot, f.player.yRot);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.moveVehicle(water, f.player.xRot, f.player.yRot, true);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.IN_WATER;
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, 0.0, DRIFT_SPEED));
            for (Drift move : drift) {
                f.rideTick(new Vec3(water.x, water.y, move.to()), false);
                if (move.crosses()) break;
                assertEquals(0.0, groundViolations(f));
            }
            assertTrue(groundViolations(f) > 0);
        }
    }

    /**
     * The same rise, after which the boat is snapped to a place where its vertical speed is known again, and back: onto
     * stone, which stops its fall, and 0.1 under its rest height, where it moves up.
     */
    @Test
    void aStopOrAVerticalMoveReplacesABoatsRiseByTheBorder() throws Exception {
        for (boolean stone : new boolean[] {true, false}) {
            try (var f = new JavaTickFixture()) {
                initializeBorder(f, NEAR_SIZE);
                List<Drift> drift = drift(DRIFT_Z, DRIFT_SPEED, 8);
                Vec3 water = mount(f, 62, new Vec3(X, FALLING_Y, drift.get(0).from()));
                Vec3 away = new Vec3(X, stone ? 62.0 : FALLING_Y - 0.1, 760.0);
                pool(f, stone ? 61 : 62, away);
                for (int x = (int) Math.floor(X) - 4; stone && x <= (int) Math.floor(X) + 4; x++) {
                    for (int z = 756; z <= 764; z++) {
                        f.player.compensatedWorld.updateBlock(new BlockPos(x, 61, z), BlockIds.STONE.defaultState());
                    }
                }
                for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
                f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, 2.0E-15, 0.0));
                f.rideTick(water, false);
                correct(f, away);
                f.player.checkManager.getSimulationProcessor().seedStartingVelocity(Vec3.ZERO);
                if (stone) {
                    f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.ON_LAND;
                    for (int tick = 0; tick < 3; tick++) f.rideTick(away, true);
                } else {
                    double velocity = 0.0;
                    for (int tick = 0; tick < 3; tick++) {
                        velocity = floatFrom(away.y, velocity);
                        away = away.add(0.0, velocity, 0.0);
                        assertVehicleExact(f.rideTick(away, false), tick);
                    }
                }
                correct(f, water);
                f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.IN_WATER;
                f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, 0.0, DRIFT_SPEED));
                assertEquals(0.0, groundViolations(f), "stone " + stone);
                for (Drift move : drift) {
                    f.rideTick(new Vec3(water.x, water.y, move.to()), false);
                    if (move.crosses()) break;
                    assertEquals(0.0, groundViolations(f), "stone " + stone);
                }
                assertTrue(groundViolations(f) > 0, "stone " + stone);
            }
        }
    }

    /** A boat that keeps its height against a fall holds no rise, so the tick that crosses the border has to ground it. */
    @Test
    void aFallABoatDidNotMakeIsNoRiseByTheBorder() throws Exception {
        try (var f = new JavaTickFixture()) {
            initializeBorder(f, NEAR_SIZE);
            List<Drift> drift = drift(DRIFT_Z, DRIFT_SPEED, 8);
            Vec3 water = mount(f, 62, new Vec3(X, FALLING_Y, drift.get(0).from()));
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, -1.0E-6, 0.0));
            f.rideTick(water, false);
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, 0.0, DRIFT_SPEED));
            assertEquals(0.0, groundViolations(f));
            for (Drift move : drift) {
                f.rideTick(new Vec3(water.x, water.y, move.to()), false);
                if (move.crosses()) break;
                assertEquals(0.0, groundViolations(f));
            }
            assertTrue(groundViolations(f) > 0);
        }
    }

    private enum Replacement {
        NONE,
        MOTION,
        TELEPORT
    }

    /** A teleport_entity that sets the boat's position and deltaMovement. */
    private static void teleport(JavaTickFixture f, Vec3 at, Vec3 velocity) {
        var packet = new ClientboundTeleportEntity(
                BOAT, JavaTickFixture.vec3d(at), JavaTickFixture.vec3d(velocity), 0, 0, Set.of(), false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.TELEPORT_ENTITY, packet, false);
        f.player.packetEntityReplication.onTeleportEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    /** The height at which {@link #floatFrom} moves a boat at rest by {@code velocity}. */
    private static double heightFloatingBy(double velocity) {
        double waterLevel = 62 + 8.0F / 9.0F;
        return waterLevel - (velocity / 0.75 + 0.04) / (0.04 / 0.65) * 0.5625F;
    }

    /** AbstractBoat#floatBoat's vertical deltaMovement IN_WATER at height {@code y}, with water at y 62. */
    private static double floatFrom(double y, double velocity) {
        double waterLevel = 62 + 8.0F / 9.0F;
        double buoyancy = (waterLevel - y) / 0.5625F;
        return (velocity - 0.04 + buoyancy * (0.04 / 0.65)) * 0.75;
    }

    /** Rests here with a fall of 7.2E-8 a tick from 0; floatBoat makes 1.27E-7 of that one. */
    private static final double RESTING_Y = 62.5232652;

    private static final ClientVersion[] CORRECTED = {ClientVersion.V_1_21_11, ClientVersion.V_26_3};

    private static JavaTickFixture resting(ClientVersion client) throws Exception {
        return new JavaTickFixture(
                client == ClientVersion.V_26_3 ? ProtocolVersion.MODEL : ProtocolVersion.V1_21_11, client);
    }

    /**
     * 2.0 from the border's edge every tick clips and zeroes the fall. ClientPacketListener#handleMoveVehicle snaps
     * position and rotation alone, so after a correction the fall still starts from 0 and the boat reports ground.
     */
    @Test
    void aRestingBoatKeepsItsZeroFallAcrossACorrection() throws Exception {
        for (ClientVersion client : CORRECTED) {
            for (double shift : new double[] {0.0, 0.25}) {
                for (boolean denies : new boolean[] {false, true}) {
                    try (var f = resting(client)) {
                        String name = client + " shift " + shift + " denies " + denies;
                        initializeBorder(f, SIZE);
                        Vec3 at = mount(f, 62, new Vec3(X, RESTING_Y, 798.0));
                        for (int tick = 0; tick < 3; tick++) assertVehicleExact(f.rideTick(at, true), tick);
                        assertEquals(0.0, groundViolations(f), name);
                        at = at.add(shift, 0.0, 0.0);
                        correct(f, at);
                        if (denies) {
                            f.rideTick(at, false);
                            assertTrue(groundViolations(f) > 0, name);
                            continue;
                        }
                        for (int tick = 0; tick < 5; tick++) {
                            assertVehicleExact(f.rideTick(at, true), tick);
                            assertEquals(0.0, groundViolations(f), name + " tick " + tick);
                        }
                    }
                }
            }
        }
    }

    /** A set_entity_motion the client handles after its next tick. */
    @Test
    void aRestingBoatReportsGroundAfterAMotionPacketItHandlesATickLater() throws Exception {
        for (ClientVersion client : CORRECTED) {
            for (boolean deniesAtOnce : new boolean[] {true, false}) {
                try (var f = resting(client)) {
                    initializeBorder(f, SIZE);
                    Vec3 at = mount(f, 62, new Vec3(X, RESTING_Y, 798.0));
                    for (int tick = 0; tick < 3; tick++) assertVehicleExact(f.rideTick(at, true), tick);
                    f.entityMotion(BOAT, Vec3.ZERO);
                    f.rideTick(at, !deniesAtOnce);
                    if (deniesAtOnce) {
                        assertTrue(groundViolations(f) > 0, client.toString());
                        continue;
                    }
                    f.player.sendTransaction();
                    f.pongThrough(f.player.lastTransactionSent.get());
                    for (int tick = 0; tick < 5; tick++) {
                        assertVehicleExact(f.rideTick(at, true), tick);
                        assertEquals(0.0, groundViolations(f), client + " tick " + tick);
                    }
                    f.rideTick(at, false);
                    assertTrue(groundViolations(f) > 0, client.toString());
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
                        if (!motion) assertVehicleExact(moved, 3);
                        assertEquals(claim, groundViolations(f) > 0, name);
                    }
                }
            }
        }
    }

    /**
     * A motion packet along x that the client handles, with the ping behind it, before or after its next tick. The fall
     * starts from 0 in both, so every tick reports ground.
     */
    @Test
    void aBoatPushedAlongTheBorderReportsGroundWheneverItAppliesTheMotion() throws Exception {
        for (ClientVersion client : CORRECTED) {
            for (boolean appliedBefore : new boolean[] {false, true}) {
                try (var f = resting(client)) {
                    String name = client + " applied before " + appliedBefore;
                    initializeBorder(f, SIZE);
                    Vec3 at = mount(f, 62, new Vec3(X, RESTING_Y, 798.0));
                    for (int tick = 0; tick < 3; tick++) assertVehicleExact(f.rideTick(at, true), tick);
                    double velocity = 0.125;
                    f.entityMotion(BOAT, new Vec3(velocity, 0.0, 0.0));
                    if (appliedBefore) f.pongThrough(f.player.lastTransactionSent.get());
                    for (int tick = 0; tick < 6; tick++) {
                        if (tick > 0 || appliedBefore) {
                            velocity *= 0.9F;
                            at = at.add(velocity, 0.0, 0.0);
                        }
                        PredictionResult moved = f.rideTick(at, true);
                        assertTrue(moved.getOffset() < 1.0E-5, name + " tick " + tick + " " + moved.getOffset());
                        assertEquals(0.0, groundViolations(f), name + " tick " + tick);
                        if (tick == 0) {
                            f.pongThrough(f.player.lastTransactionSent.get());
                            f.player.sendTransaction();
                            f.pongThrough(f.player.lastTransactionSent.get());
                        }
                    }
                }
            }
        }
    }

    /**
     * A boat that holds its height on ground claims flags: with the one start a motion packet left, a fall of 0.125, and
     * out of the border's reach, where nothing clips its fall of 7.2E-8 or the 1.27E-7 kept from it.
     */
    @Test
    void aBoatThatHoldsItsHeightAgainstARealFallCannotClaimGround() throws Exception {
        for (ClientVersion client : CORRECTED) {
            for (boolean motion : new boolean[] {false, true}) {
                try (var f = resting(client);
                        var ignored = JavaTickFixture.observeOnly()) {
                    String name = client + " motion " + motion;
                    initializeBorder(f, SIZE);
                    Vec3 at = mount(f, 62, new Vec3(X, RESTING_Y, motion ? 798.0 : 700.0));
                    if (motion) {
                        for (int tick = 0; tick < 3; tick++) f.rideTick(at, true);
                        assertEquals(0.0, groundViolations(f), name);
                        f.entityMotion(BOAT, new Vec3(0.0, -0.125, 0.0));
                        f.pongThrough(f.player.lastTransactionSent.get());
                        f.player.sendTransaction();
                        f.pongThrough(f.player.lastTransactionSent.get());
                    }
                    for (int tick = 0; tick < (motion ? 1 : 4); tick++) {
                        double before = groundViolations(f);
                        f.rideTick(at, true);
                        assertTrue(groundViolations(f) > before, name + " tick " + tick);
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

    /**
     * Placed against the border while it bobs, a boat whose last upward move vanilla clips stays 6.8E-7 below its rest
     * height: floatBoat lifts it by under 1.0E-7, which the gathered border clips to 0, so vanilla sends onGround false
     * from there and true is flagged.
     */
    @Test
    void aBoatClippedBelowItsRestHeightByTheBorderReportsNoGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            initializeBorder(f, SIZE);
            Vec3 seat = mount(f, 62, new Vec3(X, FALLING_Y - 6.8E-7, Z));
            for (int tick = 0; tick < 5; tick++) assertVehicleExact(f.rideTick(seat, false), tick);
            assertEquals(0.0, groundViolations(f));
            f.rideTick(seat, true);
            assertTrue(groundViolations(f) > 0);
        }
    }

    /** Near the border a 1.21.11 boat falling through the air still cannot claim ground. */
    @Test
    void aBoatInTheAirByTheBorderCannotClaimGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            initializeBorder(f, SIZE);
            Vec3 seat = mount(f, 40, new Vec3(X, 70.0, Z));
            f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.IN_AIR;
            f.rideTick(new Vec3(seat.x, seat.y - 0.04, seat.z), true);
            assertTrue(groundViolations(f) > 0);
        }
    }

    /** Near the border a 1.21.11 boat resting on stone still cannot deny ground: Entity#move lands it on the block. */
    @Test
    void aBoatOnStoneByTheBorderCannotDenyGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            initializeBorder(f, SIZE);
            Vec3 seat = mount(f, 61, new Vec3(X, 62.0, Z));
            for (int x = (int) Math.floor(X) - 4; x <= (int) Math.floor(X) + 4; x++) {
                for (int z = (int) Math.floor(Z) - 4; z <= (int) Math.floor(Z) + 4; z++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, 61, z), BlockIds.STONE.defaultState());
                }
            }
            f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.ON_LAND;
            for (int tick = 0; tick < 3; tick++) f.rideTick(seat, true);
            assertEquals(0.0, groundViolations(f));
            f.rideTick(seat, false);
            assertTrue(groundViolations(f) > 0);
        }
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

    /**
     * One tick of a boat drifting along z with no keys from {@code from} to {@code to}: whether vanilla's
     * WorldBorder#isInsideCloseToBorder gathers the border of {@link #NEAR_SIZE} for its movement, and whether that
     * movement crosses the border's ceiling.
     */
    private record Drift(double from, double to, boolean vanillaGathers, boolean crosses) {}

    /**
     * AbstractBoat#tick from {@code z} at {@code velocity} with no keys: floatBoat's friction, then Entity#move, which
     * the border's shape clips at z 800 and which then zeroes the velocity.
     */
    private static List<Drift> drift(double z, double velocity, int ticks) {
        double edge = NEAR_SIZE / 2.0;
        List<Drift> drift = new ArrayList<>();
        for (int tick = 0; tick < ticks; tick++) {
            velocity *= WATER_FRICTION;
            double maxZ = z + HALF_WIDTH;
            double bbMax = Math.max(2.0 * HALF_WIDTH + velocity, 1.0);
            boolean vanilla = edge - z < bbMax * 2.0;
            boolean crosses = maxZ + velocity > Math.ceil(edge);
            double move = crosses ? Math.ceil(edge) - maxZ : velocity;
            if (crosses) velocity = 0.0;
            drift.add(new Drift(z, z + move, vanilla, crosses));
            z += move;
        }
        return drift;
    }

    private static void paddle(JavaTickFixture f, boolean paddling) {
        var paddle = new ServerboundPaddleBoat(paddling, paddling);
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.PADDLE_BOAT, paddle), f.player);
    }
}
