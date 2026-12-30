package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundInitializeBorder;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetBorderLerpSize;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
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

    /** Rests here with a fall of 7.2E-8 a tick from 0; floatBoat makes 1.27E-7 of that one. */
    private static final double RESTING_Y = 62.5232652;

    private static final ClientVersion[] CORRECTED = {ClientVersion.V_1_21_11, ClientVersion.V_26_3};

    private static JavaTickFixture resting(ClientVersion client) throws Exception {
        return new JavaTickFixture(
                client == ClientVersion.V_26_3 ? ProtocolVersion.MODEL : ProtocolVersion.V1_21_11, client);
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
}
