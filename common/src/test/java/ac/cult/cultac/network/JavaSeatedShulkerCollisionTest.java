package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A server seats a scaled shulker on a block display to give the display a collision box. Entity#positionRider places
 * it at the display, off the block centre a standing shulker snaps to, and Shulker#canBeCollidedWith admits it there.
 */
class JavaSeatedShulkerCollisionTest {
    private static final int DISPLAY = 100;
    private static final int SHULKER = 101;
    private static final float SCALE = 1.375F;
    private static final Vec3 SEAT = new Vec3(0.5D, FLOOR_Y - 0.3125D, 0.125D);
    private static final double TOP = SEAT.y + SCALE;
    // Past the box of a shulker standing where the packets spawned this one, and inside the seated one's.
    private static final double Z = -0.8D;

    @Test
    void thePlayerLandsAndStaysOnAShulkerRidingADisplay() throws Exception {
        try (var f = seatedShulker()) {
            assertBox(f);
            double fall = JavaTickFixture.RESTING_Y;
            f.place(at(TOP + 0.05D), new Vec3(0.0D, fall, 0.0D));
            for (int tick = 0; tick < 4; tick++) {
                PredictionResult stood = f.tick(at(TOP), true);
                assertTrue(exact(stood), "tick " + tick + " " + describe(stood));
            }
        }
    }

    /** Entity#setRemoved stops the passengers riding, which leaves each where it is. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void theShulkerKeepsItsSeatWhenTheDisplayIsRemoved(ClientVersion version) throws Exception {
        try (var f = seatedShulker(version)) {
            f.place(at(TOP), new Vec3(0.0D, JavaTickFixture.RESTING_Y, 0.0D));
            PredictionResult seated = f.tick(at(TOP), true);
            assertTrue(exact(seated), describe(seated));
            f.player.compensatedEntities.removeEntity(DISPLAY);
            assertBox(f);
            for (int tick = 0; tick < 4; tick++) {
                PredictionResult stood = f.tick(at(TOP), true);
                assertTrue(exact(stood), "tick " + tick + " " + describe(stood));
            }
        }
    }

    /** A passenger list without it leaves it there as well. */
    @Test
    void theShulkerKeepsItsSeatWhenItIsDismounted() throws Exception {
        try (var f = seatedShulker()) {
            f.setPassengers(DISPLAY, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            assertBox(f);
            f.tick(new Vec3(5.5D, FLOOR_Y, 5.5D), true);
            assertBox(f);
        }
    }

    /** The next Shulker#setPos, of a position packet or of Shulker#onPeekAmountChange, puts it on its block. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theDismountedShulkerMovesToItsBlockWithTheNextSetPos(boolean peek) throws Exception {
        try (var f = seatedShulker()) {
            f.player.compensatedEntities.removeEntity(DISPLAY);
            if (peek) {
                ((PacketEntityShulker) f.player.compensatedEntities.getEntity(SHULKER)).onShapeData(null, (byte) 30);
                assertBox(f);
                f.tick(new Vec3(5.5D, FLOOR_Y, 5.5D), true);
            } else {
                sync(f);
                f.pongThrough(f.player.sendTrailingTransaction());
            }
            assertEquals(FLOOR_Y, box(f).minY, 1.0E-6D);
            assertEquals(0.5D - SCALE / 2.0D, box(f).minZ, 1.0E-6D);
        }
    }

    /** A move sent 200 ms after the dismount holds from its own pong, not from an earlier one or from its write. */
    @Test
    void theShulkerKeepsItsSeatUntilTheClientHasTheNextMove() throws Exception {
        try (var f = seatedShulker()) {
            f.place(at(TOP), new Vec3(0.0D, JavaTickFixture.RESTING_Y, 0.0D));
            f.setPassengers(DISPLAY, List.of());
            int dismount = f.player.lastTransactionSent.get();
            for (int tick = 0; tick < 4; tick++) {
                PredictionResult stood = f.tick(at(TOP), true);
                assertTrue(exact(stood), "before the pongs, tick " + tick + " " + describe(stood));
            }
            sync(f);
            int move = f.player.lastTransactionSent.get();
            assertTrue(move > dismount, "the move has a ping of its own");
            f.pongThrough(dismount);
            for (int tick = 0; tick < 4; tick++) {
                assertBox(f);
                PredictionResult stood = f.tick(at(TOP), true);
                assertTrue(exact(stood), "before the move, tick " + tick + " " + describe(stood));
            }
            f.pongThrough(move);
            assertEquals(0.5D - SCALE / 2.0D, box(f).minZ, 1.0E-6D);
        }
    }

    private static void sync(JavaTickFixture f) {
        var sync = new ClientboundEntityPositionSync(
                SHULKER, new PositionPath.Linear(new Vec3d(SEAT.x, SEAT.y, SEAT.z)), 0.0F, 0.0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, sync, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, sync);
        event.tasksAfter().forEach(Runnable::run);
    }

    @Test
    void standingAboveOrBesideThatShulkerFlags() throws Exception {
        try (var f = seatedShulker()) {
            f.place(at(TOP + 0.3D), new Vec3(0.0D, JavaTickFixture.RESTING_Y, 0.0D));
            assertRejected(f.tick(at(TOP + 0.3D), true), "GroundSpoof");
        }
        try (var f = seatedShulker()) {
            Vec3 beside = new Vec3(0.5D, TOP, SEAT.z - SCALE / 2.0D - 0.31D);
            f.place(beside, new Vec3(0.0D, JavaTickFixture.RESTING_Y, 0.0D));
            assertRejected(f.tick(beside, true), "GroundSpoof");
        }
    }

    /** Entity#canCollideWith excludes a passenger of the same root vehicle. */
    @Test
    void aShulkerRidingTheLocalPlayerDoesNotStopIt() throws Exception {
        try (var f = seatedShulker()) {
            f.setPassengers(DISPLAY, List.of());
            f.setPassengers(f.player.entityID, List.of(SHULKER));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.place(new Vec3(3.5D, FLOOR_Y, 3.5D), Vec3.ZERO);
            for (int tick = 0; tick < 3; tick++) {
                PredictionResult still = f.tick(new Vec3(3.5D, FLOOR_Y, 3.5D), true);
                assertTrue(exact(still), "tick " + tick + " " + describe(still));
            }
        }
    }

    private static Vec3 at(double y) {
        return new Vec3(0.5D, y, Z);
    }

    private static SimpleCollisionBox box(JavaTickFixture f) {
        return f.player.compensatedEntities.getEntity(SHULKER).getPossibleMovementCollisionBoxes();
    }

    private static void assertBox(JavaTickFixture f) {
        SimpleCollisionBox box = box(f);
        assertEquals(SEAT.y, box.minY, 1.0E-6D);
        assertEquals(TOP, box.maxY, 1.0E-6D);
        assertEquals(SEAT.z - SCALE / 2.0D, box.minZ, 1.0E-6D);
        assertEquals(SEAT.z + SCALE / 2.0D, box.maxZ, 1.0E-6D);
    }

    private static JavaTickFixture seatedShulker() throws Exception {
        return seatedShulker(ClientVersion.V_1_21_11);
    }

    private static JavaTickFixture seatedShulker(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(
                version == ClientVersion.V_26_3 ? ProtocolVersion.V26_3 : ProtocolVersion.V1_21_11, version);
        f.addEntity(DISPLAY, "minecraft:block_display", SEAT);
        f.addEntity(SHULKER, "minecraft:shulker", new Vec3(0.5D, FLOOR_Y, 0.5D));
        f.pongThrough(f.player.lastTransactionSent.get());
        var shulker = f.player.compensatedEntities.getEntity(SHULKER);
        shulker.onScale(SCALE, 0);
        shulker.onSizeHandled(0);
        shulker.refreshDimensions(f.player);
        f.setPassengers(DISPLAY, List.of(SHULKER));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.place(new Vec3(5.5D, FLOOR_Y, 5.5D), Vec3.ZERO);
        f.tick(new Vec3(5.5D, FLOOR_Y, 5.5D), true);
        return f;
    }
}
