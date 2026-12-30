package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveEntities;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A remote player rides a boat out of the chunks the client has loaded. ClientLevel#tickEntities ticks no entity there,
 * so ClientPacketListener#handleEntityPositionSync snaps the boat to every sync while no Entity#rideTick moves its
 * rider: the rider stays on the seat of the boat's last ticked tick, also once the boat is removed.
 */
class UntickedVehicleRiderTest {
    private static final int RIDER = 102;
    private static final int BOAT = 103;
    private static final int MOB = 104;
    // The fixture loads the chunks up to x = 32.
    private static final double LOADED_END = 32.0;
    private static final Vec3 ATTACKER = new Vec3(31.0, FLOOR_Y, 2.4);

    /** LivingEntity#pushEntities runs in the pusher's own tick, which a rider below an unticked root does not get. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aRiderHeldOnItsSeatPushesNobody(ClientVersion version) throws Exception {
        try (var f = start(version)) {
            mount(f);
            Vec3 standing = standBeside(f, leaveLoadedChunks(f));
            PredictionResult pushed = pushed(f, standing);
            assertEquals(0, pushed.getSimulationContext().getWorldData().getNumPushing());
            assertFalse(JavaTickFixture.exact(pushed), JavaTickFixture.describe(pushed));
        }
    }

    /** The ride tick that seats the rider on its returned boat pushes first, from the seat it held. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aHeldRiderPushesInTheTickItsBoatTicksAgain(ClientVersion version) throws Exception {
        try (var f = start(version)) {
            mount(f);
            Vec3 standing = standBeside(f, leaveLoadedChunks(f));
            f.pongThrough(sync(f, BOAT, new Vec3(20.5, FLOOR_Y, 0.5)));
            PredictionResult pushed = pushed(f, standing);
            assertTrue(JavaTickFixture.exact(pushed), JavaTickFixture.describe(pushed));
        }
    }

    /**
     * ClientLevel#tickPassenger runs the rider's Entity#commonTick, so its SteppedInterpolationHandler takes no step
     * while the boat does not tick. A position the server sends there is still ahead of the rider once it is off the
     * boat: all of it on 26.3, whose step spans one tick, and a third on 26.4.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aRiderThatLeavesAnUntickedBoatStepsAlongItsQueue(ClientVersion version) throws Exception {
        leaveUntickedBoat(version, false);
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aRiderWhoseUntickedBoatIsRemovedStepsAlongItsQueue(ClientVersion version) throws Exception {
        leaveUntickedBoat(version, true);
    }

    private static void leaveUntickedBoat(ClientVersion version, boolean removed) throws Exception {
        try (var f = start(version)) {
            mount(f);
            driveOut(f);
            SimpleCollisionBox seat = box(f).copy();
            Vec3 ahead = new Vec3(centerX(seat) - 1.5, seat.minY, (seat.minZ + seat.maxZ) / 2.0);
            f.pongThrough(steppedSync(f, RIDER, ahead));
            for (int i = 0; i < 4; i++) {
                tick(f);
                assertSeat(seat, box(f), "tick " + i + " below the boat");
            }
            if (removed) remove(f, BOAT);
            else f.setPassengers(BOAT, List.of());
            f.pongThrough(f.player.sendTrailingTransaction());
            assertSeat(seat, box(f), "Entity#stopRiding moves nothing");
            tick(f);
            double step = version == ClientVersion.V_26_3 ? 1.0 : 1.0 / 3.0;
            assertEquals(centerX(seat) - 1.5 * step, centerX(box(f)), 1.0E-6);
        }
    }

    /** Drives the boat out of the loaded chunks and four idle ticks on. */
    private static void driveOut(JavaTickFixture f) {
        double x = 28.0;
        while (f.player.compensatedEntities.isTicking(boat(f))) {
            f.pongThrough(sync(f, BOAT, new Vec3(x += 0.75, FLOOR_Y, 0.5)));
            tick(f);
            tick(f);
            assertTrue(x < 45, "the boat never left the loaded chunks");
        }
        for (int i = 0; i < 4; i++) tick(f);
    }

    private static int steppedSync(JavaTickFixture f, int id, Vec3 to) {
        var path = new PositionPath.Stepped(List.of(new PositionPath.Step(new Vec3d(to.x, to.y, to.z), 1)));
        var packet = new ClientboundEntityPositionSync(id, path, 20.0F, 0.0F, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    /** Stands the local player still in the last loaded chunk, inside the box of a rider on {@code seat}. */
    private static Vec3 standBeside(JavaTickFixture f, SimpleCollisionBox seat) {
        Vec3 standing = new Vec3(LOADED_END - 0.05, FLOOR_Y, 1.0);
        double dx = centerX(seat) - standing.x;
        assertTrue(Math.abs(dx) < 0.55, "the rider is out of touch: " + seat);
        f.place(standing, new Vec3(0, JavaTickFixture.RESTING_Y, 0));
        return standing;
    }

    /**
     * The rider ticks after the local player: a tick on the spot, then one that claims the Entity#push from the place
     * the rider holds before them.
     */
    private static PredictionResult pushed(JavaTickFixture f, Vec3 standing) {
        PacketEntity rider = f.player.compensatedEntities.getEntity(MOB);
        if (rider == null) rider = f.player.compensatedEntities.getEntity(RIDER);
        SimpleCollisionBox box = f.player.compensatedEntities.currentMovementBox(rider);
        double dx = standing.x - centerX(box);
        double dz = standing.z - (box.minZ + box.maxZ) / 2.0;
        double root = Math.sqrt(Math.max(Math.abs(dx), Math.abs(dz)));
        PredictionResult still = f.tick(standing, true);
        assertTrue(JavaTickFixture.exact(still), JavaTickFixture.describe(still));
        return f.tick(standing.add(dx / root * 0.05F, 0, dz / root * 0.05F), true);
    }

    private static JavaTickFixture start(ClientVersion version) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        for (int bx = 30; bx <= 31; bx++) {
            for (int bz = 0; bz <= 3; bz++) {
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(bx, FLOOR_Y - 1, bz), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(ATTACKER, new Vec3(0, -0.08 * 0.98F, 0));
        f.addRemotePlayer(RIDER, new Vec3(26.5, FLOOR_Y, 0.5), GameMode.SURVIVAL);
        f.player.packetEntityReplication.addEntity(
                BOAT, EntityTypeIds.OAK_BOAT, new Vec3(27.5, FLOOR_Y, 0.5), 0, 0, 0, -1);
        f.pongThrough(f.player.sendTrailingTransaction());
        tick(f);
        return f;
    }

    private static void mount(JavaTickFixture f) {
        f.setPassengers(BOAT, List.of(RIDER));
        f.pongThrough(f.player.sendTrailingTransaction());
    }

    /** Moves the boat out of the loaded chunks and ten blocks on; the rider's box when the boat last ticked. */
    private static SimpleCollisionBox leaveLoadedChunks(JavaTickFixture f) {
        double x = 28.0;
        while (f.player.compensatedEntities.isTicking(boat(f))) {
            f.pongThrough(sync(f, BOAT, new Vec3(x += 0.75, FLOOR_Y, 0.5)));
            tick(f);
            tick(f);
            assertTrue(x < 45, "the boat never left the loaded chunks");
        }
        SimpleCollisionBox seat = box(f).copy();
        assertEquals(boat(f).clientPhysicalPosition.x, centerX(seat), 1.0E-6, "the rider sits on the boat");
        for (int i = 0; i < 10; i++) {
            x += 1.0;
            f.pongThrough(i < 4 ? move(f, BOAT) : sync(f, BOAT, new Vec3(x, FLOOR_Y, 0.5)));
            f.pongThrough(turn(f, 10.0F * i));
            tick(f);
            assertSeat(seat, box(f), "move " + i + " outside the loaded chunks");
        }
        assertFalse(f.player.compensatedEntities.isTicking(boat(f)));
        assertEquals(x, boat(f).clientPhysicalPosition.x, 1.0E-6, "the boat snaps to its syncs");
        return seat;
    }

    /** A client tick of the standing attacker; the hits after it are judged only while no correction is in flight. */
    private static void tick(JavaTickFixture f) {
        f.tick(ATTACKER, true);
        assertFalse(f.player.getSetbackTeleportUtil().shouldBlockMovement(), "the attacker stands still");
    }

    private static PacketEntity boat(JavaTickFixture f) {
        return f.player.compensatedEntities.getEntity(BOAT);
    }

    private static SimpleCollisionBox box(JavaTickFixture f) {
        return f.player.compensatedEntities.currentMovementBox(f.player.compensatedEntities.getEntity(RIDER));
    }

    private static double centerX(SimpleCollisionBox box) {
        return (box.minX + box.maxX) / 2.0;
    }

    private static void assertSeat(SimpleCollisionBox expected, SimpleCollisionBox actual, String message) {
        assertEquals(centerX(expected), centerX(actual), 1.0E-6, message + ": " + actual);
        assertEquals(expected.minY, actual.minY, 1.0E-6, message + ": " + actual);
        assertEquals(expected.minZ, actual.minZ, 1.0E-6, message + ": " + actual);
    }

    private static void remove(JavaTickFixture f, int id) {
        var packet = new ClientboundRemoveEntities(List.of(id));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.REMOVE_ENTITIES, packet, false);
        f.player.packetEntityReplication.onRemoveEntities(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static int sync(JavaTickFixture f, int id, Vec3 at) {
        var packet = new ClientboundEntityPositionSync(
                id, new PositionPath.Linear(new Vec3d(at.x, at.y, at.z)), 0.0F, 0.0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.sendTrailingTransaction();
    }

    /** A relative move of one block along +X. */
    private static int move(JavaTickFixture f, int id) {
        return moveEntity(f, new ClientboundMoveEntity(
                id, new EntityDelta.Linear((short) 4096, (short) 0, (short) 0), 0.0F, 0.0F, false, true, false));
    }

    /** ServerEntity#sendChanges sends a passenger's rotation alone. */
    private static int turn(JavaTickFixture f, float yaw) {
        return moveEntity(f, new ClientboundMoveEntity(
                RIDER, new EntityDelta.Linear((short) 0, (short) 0, (short) 0), yaw, 0.0F, true, false, true));
    }

    private static int moveEntity(JavaTickFixture f, ClientboundMoveEntity packet) {
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.sendTrailingTransaction();
    }
}
