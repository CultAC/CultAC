package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.combat.ReachCheck;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A stand rides a moving item display and carries riders. ClientPacketListener#handleSetEntityPassengersPacket drops
 * a rider without moving it, and LivingEntity#stopRiding places a rider only on the server, so a dropped rider stays
 * on the seat the last Entity#rideTick gave it: the display's newest move is not ride-ticked yet, and the rider's own
 * packet position, which trails its seat, only sets an interpolation target that its next tick applies.
 */
class DroppedRiderSeatTest {
    private static final int DISPLAY = 100;
    private static final int STAND = 101;
    private static final int OTHER = 102;
    private static final int BOAT = 103;
    private static final Vec3 DISPLAY_AT = new Vec3(0.5, FLOOR_Y + 1.0, 0.5);
    private static final double STEP = 1.0;
    private static final Vec3 OWN_MOVE = new Vec3(0.0, 0.0, 2.0);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    /** Both players share the stand's seat: the attacker's eye lies inside the dropped rider's box. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aCoRiderDroppedFromTheSharedSeatIsHitFromThatSeat(ClientVersion version) throws Exception {
        try (var f = sharedSeat(version)) {
            SimpleCollisionBox seat = reachBox(f);
            dropOther(f);
            assertBox(seat, reachBox(f), "the dropped rider keeps the seat of the last ride tick");

            PlayerHitboxes hitboxes = f.player.checkManager.getCheck(PlayerHitboxes.class);
            f.player.xRot = 0.0F;
            f.player.yRot = 90.0F;
            attack(f);
            f.rideTick();
            assertEquals(0, hitboxes.violations, "the eye on the shared seat is inside the dropped rider's box");
        }
    }

    /** The dropped rider's own move sets a target that its next tick interpolates toward; the pick comes first. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aDroppedRiderWhoseMoveArrivesBeforeTheHitIsStillOnItsSeat(ClientVersion version) throws Exception {
        try (var f = sharedSeat(version)) {
            dropOther(f);
            f.pongThrough(ownMove(f, -0.25, 0.6));

            PlayerHitboxes hitboxes = f.player.checkManager.getCheck(PlayerHitboxes.class);
            f.player.xRot = 0.0F;
            f.player.yRot = 90.0F;
            attack(f);
            f.rideTick();
            assertEquals(0, hitboxes.violations, "the move interpolates from the seat in the rider's own tick");
        }
    }

    /** A move of the rider handled while it still rides only sets a target: the drop leaves it on its seat. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiderMovedJustBeforeItsDropIsStillOnItsSeat(ClientVersion version) throws Exception {
        try (var f = sharedSeat(version)) {
            f.pongThrough(ownMove(f, -0.25, 0.6));
            dropOther(f);

            PlayerHitboxes hitboxes = f.player.checkManager.getCheck(PlayerHitboxes.class);
            f.player.xRot = 0.0F;
            f.player.yRot = 90.0F;
            attack(f);
            f.rideTick();
            assertEquals(0, hitboxes.violations, "the rider's own tick has not applied its move");
        }
    }

    /**
     * The attacker sits on a boat's front seat and the target on its back seat, with the boat riding the display: a
     * look at the target's seat hits after the drop, a look at its trailing packet position misses.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aLookAtTheDroppedRidersSeatHits(ClientVersion version) throws Exception {
        try (var f = stacked(version)) {
            SimpleCollisionBox seat = reachBox(f);
            f.setPassengers(BOAT, List.of(f.player.entityID));
            f.pongThrough(f.player.sendTrailingTransaction());
            assertBox(seat, reachBox(f), "the dropped rider keeps the seat of the last ride tick");

            PlayerHitboxes hitboxes = f.player.checkManager.getCheck(PlayerHitboxes.class);
            lookAt(f, center(seat));
            attack(f);
            f.rideTick();
            assertEquals(0, hitboxes.violations, "the look at the seat hits");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aLookAtTheDroppedRidersTrailingPositionMisses(ClientVersion version) throws Exception {
        try (var f = stacked(version)) {
            SimpleCollisionBox seat = reachBox(f);
            f.setPassengers(BOAT, List.of(f.player.entityID));
            f.pongThrough(f.player.sendTrailingTransaction());

            PlayerHitboxes hitboxes = f.player.checkManager.getCheck(PlayerHitboxes.class);
            Vec3 trailing = center(seat).add(-STEP - 0.2, 0, 0);
            lookAt(f, trailing);
            attack(f);
            f.rideTick();
            assertTrue(hitboxes.violations > 0, "only the server's trailing rider position lies on this look");
        }
    }

    /**
     * The target's own move arrives while it rides; one ride tick samples its path and reseats it one display step on;
     * the display moves again and the stand drops it. The drop keeps its InterpolationHandler: its next tick shifts the
     * rest of the path by its seat minus where that sample left it
     * (AbstractInterpolationHandler#adjustInterpolationTargetFromDeltas) and steps it
     * (SteppedInterpolationHandler#doInterpolate), so the following pick finds it halfway from the seat along its own
     * move.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3"})
    void aDroppedRiderKeepsSteppingItsPendingMoveFromTheSeat(ClientVersion version) throws Exception {
        try (var f = pendingMoveDropped(version)) {
            SimpleCollisionBox seat = f.seat;
            f.rideTick();

            Vec3 step = OWN_MOVE.multiply(0.5, 0.5, 0.5);
            assertBox(seat.copy().offset(step.x, step.y, step.z), reachBox(f.fixture), "halfway along the shifted path");
            PlayerHitboxes hitboxes = f.fixture.player.checkManager.getCheck(PlayerHitboxes.class);
            lookAt(f.fixture, center(seat).add(step));
            attack(f.fixture);
            f.rideTick();
            assertEquals(0, hitboxes.violations, "the look reaches the box the rider's step moved it to");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3"})
    void aLookAtTheFrozenSeatMissesOnceThePendingMoveSteps(ClientVersion version) throws Exception {
        try (var f = pendingMoveDropped(version)) {
            SimpleCollisionBox seat = f.seat;
            f.rideTick();

            PlayerHitboxes hitboxes = f.fixture.player.checkManager.getCheck(PlayerHitboxes.class);
            lookAt(f.fixture, center(seat));
            attack(f.fixture);
            f.rideTick();
            assertTrue(hitboxes.violations > 0, "the rider's own tick moved it off the seat");
        }
    }

    /** A rider dropped from a display that has not moved since the last ride tick stays where it sat. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiderDroppedFromAStationaryVehicleIsUnchanged(ClientVersion version) throws Exception {
        try (var f = start(version)) {
            f.setPassengers(STAND, List.of(f.player.entityID, OTHER));
            f.pongThrough(f.player.sendTrailingTransaction());
            f.rideTick();
            SimpleCollisionBox seat = reachBox(f);
            f.pongThrough(syncOther(f, center(seat).add(0, -0.9, 0)));
            f.rideTick();
            seat = reachBox(f);

            dropOther(f);
            PacketEntity other = f.player.compensatedEntities.getEntity(OTHER);
            assertNull(other.getRiding());
            assertBox(seat, reachBox(f), "nothing moves the rider");

            PlayerHitboxes hitboxes = f.player.checkManager.getCheck(PlayerHitboxes.class);
            f.player.xRot = 0.0F;
            f.player.yRot = 90.0F;
            attack(f);
            f.rideTick();
            assertEquals(0, hitboxes.violations);
        }
    }

    /**
     * The local player and the target ride the stand; the server's rider position of the target trails its seat by
     * one display step; the display has moved once more without a ride tick.
     */
    private static JavaTickFixture sharedSeat(ClientVersion version) throws Exception {
        JavaTickFixture f = start(version);
        f.setPassengers(STAND, List.of(f.player.entityID, OTHER));
        f.pongThrough(f.player.sendTrailingTransaction());
        trail(f);
        return f;
    }

    /** The local player and the target ride a boat on the display, front and back seat. Then as {@link #sharedSeat}. */
    private static JavaTickFixture stacked(ClientVersion version) throws Exception {
        JavaTickFixture f = start(version);
        f.player.packetEntityReplication.addEntity(BOAT, EntityTypeIds.OAK_BOAT, DISPLAY_AT, 0, 0, 0, -1);
        f.setPassengers(DISPLAY, List.of(STAND, BOAT));
        f.setPassengers(BOAT, List.of(f.player.entityID, OTHER));
        f.pongThrough(f.player.sendTrailingTransaction());
        trail(f);
        return f;
    }

    private record Dropped(JavaTickFixture fixture, SimpleCollisionBox seat) implements AutoCloseable {
        void rideTick() {
            fixture.rideTick();
        }

        @Override
        public void close() throws Exception {
            fixture.close();
        }
    }

    /**
     * {@link #stacked} with the target's path finished, then its own move from its seat, a display step, a ride tick,
     * one more display step and the drop: the target sits on {@code seat} with the rest of its own path pending.
     */
    private static Dropped pendingMoveDropped(ClientVersion version) throws Exception {
        JavaTickFixture f = stacked(version);
        f.rideTick();
        f.pongThrough(syncOther(f, feet(reachBox(f)).add(OWN_MOVE)));
        f.pongThrough(moveDisplay(f, STEP));
        f.rideTick();
        f.pongThrough(moveDisplay(f, STEP));
        SimpleCollisionBox seat = reachBox(f);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.sendTrailingTransaction());
        assertBox(seat, reachBox(f), "the dropped rider keeps the seat of the last ride tick");
        return new Dropped(f, seat);
    }

    private static JavaTickFixture start(ClientVersion version) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.input(NONE);
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, -0.08 * 0.98F, 0));
        f.player.packetEntityReplication.addEntity(DISPLAY, EntityTypeIds.ITEM_DISPLAY, DISPLAY_AT, 0, 0, 0, -1);
        f.player.packetEntityReplication.addEntity(STAND, EntityTypeIds.ARMOR_STAND, DISPLAY_AT, 0, 0, 0, -1);
        f.addRemotePlayer(OTHER, DISPLAY_AT, GameMode.SURVIVAL);
        f.setPassengers(DISPLAY, List.of(STAND));
        return f;
    }

    private static void trail(JavaTickFixture f) {
        f.rideTick();
        SimpleCollisionBox seat = reachBox(f);
        f.pongThrough(syncOther(f, feet(seat)));
        f.pongThrough(moveDisplay(f, STEP));
        f.rideTick();
        f.pongThrough(moveDisplay(f, STEP));
        SimpleCollisionBox now = reachBox(f);
        assertEquals(seat.minX + STEP, now.minX, 1.0E-6, "the ride tick carried the target one step");
    }

    private static void dropOther(JavaTickFixture f) {
        f.setPassengers(STAND, List.of(f.player.entityID));
        f.pongThrough(f.player.sendTrailingTransaction());
    }

    private static SimpleCollisionBox reachBox(JavaTickFixture f) {
        PacketEntity other = f.player.compensatedEntities.getEntity(OTHER);
        return f.player.checkManager.getCheck(PlayerReach.class).getReachBox(other);
    }

    private static Vec3 center(SimpleCollisionBox box) {
        return new Vec3((box.minX + box.maxX) / 2, (box.minY + box.maxY) / 2, (box.minZ + box.maxZ) / 2);
    }

    private static Vec3 feet(SimpleCollisionBox box) {
        return new Vec3((box.minX + box.maxX) / 2, box.minY, (box.minZ + box.maxZ) / 2);
    }

    /** Same feet; the box after the drop may carry the position uncertainty of any non-rider. */
    private static void assertBox(SimpleCollisionBox expected, SimpleCollisionBox actual, String message) {
        Vec3 want = feet(expected), got = feet(actual);
        assertEquals(want.x, got.x, 1.0E-6, message + ": " + actual);
        assertEquals(want.z, got.z, 1.0E-6, message + ": " + actual);
        assertEquals(expected.minY, actual.minY, 0.04, message + ": " + actual);
        assertTrue(actual.maxX - actual.minX < expected.maxX - expected.minX + 0.07, message + ": " + actual);
    }

    /** Points the attacker's look (xRot yaw, yRot pitch) from its eye on its pick origin at {@code point}. */
    private static void lookAt(JavaTickFixture f, Vec3 point) {
        List<Vec3> origins = ReachCheck.attackOrigins(f.player);
        assertEquals(1, origins.size(), "one pick origin: " + origins);
        Vec3 seat = origins.getFirst();
        double dx = point.x - seat.x, dy = point.y - (seat.y + 1.62), dz = point.z - seat.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        f.player.xRot = (float) Math.toDegrees(Math.atan2(-dx, dz));
        f.player.yRot = (float) -Math.toDegrees(Math.atan2(dy, horizontal));
    }

    private static void attack(JavaTickFixture f) {
        var packet = new ServerboundInteract(OTHER, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        var event = new PacketReceiveEvent<>(f.player.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
        f.player.checkManager.getCheck(PlayerReach.class).onInteract(event, f.player, packet);
    }

    private static int syncOther(JavaTickFixture f, Vec3 at) {
        return sync(f, OTHER, at);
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

    /**
     * The target's own move by {@code dx}, {@code dz} from its packet position, which trails the seat it holds now by
     * one display step.
     */
    private static int ownMove(JavaTickFixture f, double dx, double dz) {
        return syncOther(f, feet(reachBox(f)).add(-STEP + dx, 0, dz));
    }

    private static int moveDisplay(JavaTickFixture f, double dx) {
        return move(f, DISPLAY, dx, 0.0);
    }

    private static int move(JavaTickFixture f, int id, double dx, double dz) {
        var packet = new ClientboundMoveEntity(
                id,
                new EntityDelta.Linear((short) Math.round(dx * 4096), (short) 0, (short) Math.round(dz * 4096)),
                0.0F,
                0.0F,
                true,
                true,
                false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }
}
