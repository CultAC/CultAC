package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Entity#move zeroes the horizontal delta movement on an axis its collision stopped, so a boat stopped by another
 * boat starts the next tick from rest there, and AbstractBoat#controlBoat's thrust away from that boat is its whole
 * move on the axis. The other boat has a move the client may not have handled yet.
 */
class BoatThrustAfterEntityHitTest {
    private static final int BOAT = 100;
    private static final int OTHER = 101;
    private static final double GAP = 0.1;
    private static final double WIDTH = 1.375F;
    private static final double HEIGHT = 0.5625F;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 8.4, 0.5);
    private static final Vec3 OTHER_AT = new Vec3(0.5, FLOOR_Y + 8, 0.5 - WIDTH - GAP);

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_4, V_26_4"})
    void theThrustAwayFromTheHitIsTheWholeMove(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Vec3 hit = hitTheOtherBoat(f);
            double vy = -0.12;
            double vz = 0.04F;
            Vec3 at = hit;
            for (int tick = 0; tick < 3; tick++) {
                at = at.add(0, vy, vz);
                PredictionResult result = f.rideTick(at, false);
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
                vy -= 0.04;
                vz = vz * 0.9F + 0.04F;
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_4, V_26_4"})
    void aMoveAwayBeyondTheThrustFlags(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Vec3 hit = hitTheOtherBoat(f);
            PredictionResult result = f.rideTick(hit.add(0, -0.12, 0.08), false);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /**
     * A move 0.004 short of the requested one is no stop where no entity is in reach: the boat keeps its speed, and a
     * thrust from rest is no move of it.
     */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_4, V_26_4"})
    void aShortMoveWithoutAnEntityInReachIsNoStop(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            f.player.setExperimentalChecks(true);
            Check offset = f.player.checkManager.getCheck(VehicleOffset.class);
            offset.setEnabled(true);
            offset.reload();
            f.addEntity(BOAT, "minecraft:oak_boat", START);
            f.place(START, Vec3.ZERO);
            f.player.xRot = 0;
            f.player.yRot = 0;
            f.setPassengers(BOAT, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            Vec3 at = START.add(0, -0.04, 0);
            assertTrue(exact(f.rideTick(at, false)));
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, -0.04, -0.4));
            at = at.add(0, -0.08, -0.4 * 0.9F + 0.04F + 0.004);
            PredictionResult shorter = f.rideTick(at, false);
            assertFalse(shorter.hasFlag(VehicleOffset.class), describe(shorter));
            PredictionResult fromRest = f.rideTick(at.add(0, -0.12, 0.04F), false);
            assertTrue(fromRest.hasFlag(VehicleOffset.class), describe(fromRest));
        }
    }

    /**
     * A 26.3 client's boat on top of another boat with a pending move. Its first paddled move holds none of the thrust
     * and the next one holds both travels, as a recording's do, so the first is no proof that the other boat stopped it.
     */
    @Test
    void aMoveWithoutTheThrustDoesNotProveAStop() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_3);
                var ignored = observeOnly()) {
            f.player.setExperimentalChecks(true);
            Check offset = f.player.checkManager.getCheck(VehicleOffset.class);
            offset.setEnabled(true);
            offset.reload();
            Vec3 at = new Vec3(0.5, FLOOR_Y + 8, 0.5);
            f.addEntity(BOAT, "minecraft:oak_boat", at);
            f.addEntity(OTHER, "minecraft:oak_boat", at.add(0, -HEIGHT, 0));
            f.place(at.add(0, 0, 2), Vec3.ZERO);
            f.player.xRot = 0;
            f.player.yRot = 0;
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.tick(at.add(0, -0.0784000015258789, 2), false);
            sync(f, BOAT, at.add(0, 0, 0.0001));
            f.setPassengers(BOAT, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());

            f.rideTick(at, false);
            moveOther(f);
            f.rideTick(at, true);
            double first = 0.04F;
            double second = first * 0.9F + 0.04F;
            PredictionResult both = f.rideTick(at.add(0, 0, first + second), true);
            assertFalse(both.hasEffectiveFlags(), "both " + describe(both) + both.getAcceptedClosestToTarget());
            double third = second * 0.9F + 0.04F;
            PredictionResult after = f.rideTick(at.add(0, 0, first + second + third), true);
            assertTrue(exact(after), "after " + describe(after) + after.getAcceptedClosestToTarget());
        }
    }

    private static void sync(JavaTickFixture f, int id, Vec3 at) {
        var packet = new ClientboundEntityPositionSync(id, new PositionPath.Linear(vec3d(at)), 0F, 0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    /** A move of the other boat that the client has not proven handled. */
    private static void moveOther(JavaTickFixture f) {
        var move = new ClientboundMoveEntity(
                OTHER, new EntityDelta.Linear((short) 40, (short) 0, (short) 0), 0F, 0F, true, false, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, move, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, move);
        event.tasksAfter().forEach(Runnable::run);
    }

    /** Rides backwards at the other boat with forward held, until it stops the boat; where that leaves it. */
    private static Vec3 hitTheOtherBoat(JavaTickFixture f) {
        f.player.setExperimentalChecks(true);
        Check offset = f.player.checkManager.getCheck(VehicleOffset.class);
        offset.setEnabled(true);
        offset.reload();
        f.addEntity(BOAT, "minecraft:oak_boat", START);
        f.addEntity(OTHER, "minecraft:oak_boat", OTHER_AT);
        f.place(START, Vec3.ZERO);
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
        Vec3 at = START.add(0, -0.04, 0);
        PredictionResult falling = f.rideTick(at, false);
        assertTrue(exact(falling), describe(falling));
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, -0.04, -0.4));

        moveOther(f);
        at = at.add(0, -0.08, -GAP);
        PredictionResult stopped = f.rideTick(at, false);
        assertTrue(stopped.getOffset() < 1.0E-5, describe(stopped));
        return at;
    }
}
