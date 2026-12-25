package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaLivingEntityPushes;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerInfoUpdate;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * A player dropped from a shared seat no longer shares a vehicle with the riders still on it. Each remote rider's
 * Entity#commonTick steps its SteppedInterpolationHandler to its packet position, then rideTick's
 * LivingEntity#pushEntities pushes the dropped player from there before Entity#positionRider reseats the rider.
 */
class DroppedCoRiderPushTest {
    private static final int SEAT = 100;
    private static final int RIDER = 101;
    private static final int OTHER_SEAT = 102;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 DROP = new Vec3(0.5, FLOOR_Y + 20, 0.5);
    private static final Vec3 SEAT_AT = DROP.add(0, 0.6, 2.5);
    private static final double FALL = (0 - 0.08) * 0.98F;

    enum Case {
        /** The rider's packet position overlaps the player; the move carries its push. */
        PUSHED(new Vec3(0.1, 0, 0.4), 1, true),
        /** The same overlap, with the push reversed. */
        REVERSED(new Vec3(0.1, 0, 0.4), -1, false),
        /** The rider's packet position does not reach the player; the move carries no push. */
        OUT_OF_REACH(new Vec3(0.1, 0, 0.7), 0, true),
        /** The same position, with the push an overlapping rider would give. */
        OUT_OF_REACH_PUSHED(new Vec3(0.1, 0, 0.7), 1, false);

        final Vec3 rider;
        final int push;
        final boolean exact;

        Case(Vec3 rider, int push, boolean exact) {
            this.rider = rider;
            this.push = push;
            this.exact = exact;
        }
    }

    /** A remote player spawned after the PlayerInfo entry ClientPacketListener#handleAddEntity requires. */
    private static void addRemotePlayer(JavaTickFixture f, int id, Vec3 at) {
        UUID profile = UUID.randomUUID();
        var info = new ClientboundPlayerInfoUpdate(
                EnumSet.of(
                        ClientboundPlayerInfoUpdate.Action.ADD_PLAYER,
                        ClientboundPlayerInfoUpdate.Action.UPDATE_GAME_MODE),
                List.of(new ClientboundPlayerInfoUpdate.Entry(profile, GameMode.SURVIVAL, Map.of())));
        var entities = f.player.compensatedEntities;
        entities.clientPlayerModes.update(info, Set.of(profile), entities.entityMap.values());
        var packet = new ClientboundAddEntity(id, "minecraft:player", new Vec3d(at.x, at.y, at.z), 0, 0, 0, profile);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, packet, false);
        f.player.packetEntityReplication.onAddEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    @ParameterizedTest
    @EnumSource(Case.class)
    void coRiderPushesFromItsSteppedPacketPosition(Case c) throws Exception {
        pushFromSteppedRider(c, true);
    }

    /**
     * The rider got its packet position while the player still sat beside it, and its seat drops it right after the
     * player. Entity#stopRiding keeps its handler, whose step it takes before it pushes.
     */
    @ParameterizedTest
    @EnumSource(Case.class)
    void coRiderDroppedInTheSameTickPushesFromItsSteppedPacketPosition(Case c) throws Exception {
        pushFromRiderMovedBeforeTheDrop(c, true);
    }

    /** The rider got its packet position while the player still sat beside it, and stays seated. */
    @ParameterizedTest
    @EnumSource(Case.class)
    void coRiderMovedBeforeThePlayerIsDroppedPushesFromItsSteppedPacketPosition(Case c) throws Exception {
        pushFromRiderMovedBeforeTheDrop(c, false);
    }

    private static void pushFromRiderMovedBeforeTheDrop(Case c, boolean dropsRider) throws Exception {
        try (var f = new JavaTickFixture()) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            seatTogether(f);
            moveRider(f, c);
            f.setPassengers(SEAT, List.of(RIDER));
            f.entityMotion(f.player.entityID, Vec3.ZERO);
            f.playerPosition(DROP, Vec3.ZERO, Set.of());
            if (dropsRider) f.setPassengers(SEAT, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            assertPush(f, c);
        }
    }

    /**
     * The player goes straight to another seat and leaves it again before its next tick. The rider that stays on the
     * first seat still takes its step and pushes, whether or not that seat's own list follows.
     */
    @ParameterizedTest
    @EnumSource(Case.class)
    void coRiderLeftForAnotherSeatPushesFromItsSteppedPacketPosition(Case c) throws Exception {
        for (boolean sendsLeftSeat : new boolean[] {true, false}) {
            try (var f = new JavaTickFixture()) {
                Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
                switchSeat(f, c, sendsLeftSeat);
                f.setPassengers(OTHER_SEAT, List.of());
                f.entityMotion(f.player.entityID, Vec3.ZERO);
                f.playerPosition(DROP, Vec3.ZERO, Set.of());
                f.pongThrough(f.player.lastTransactionSent.get());
                assertPush(f, c);
            }
        }
    }

    /** In the first tick on the other seat the rider left behind pushes from its step, and then sits on its seat again. */
    @Test
    void coRiderLeftForAnotherSeatStepsForOneTick() throws Exception {
        for (boolean sendsLeftSeat : new boolean[] {true, false}) {
            try (var f = new JavaTickFixture()) {
                Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
                switchSeat(f, Case.PUSHED, sendsLeftSeat);
                f.pongThrough(f.player.lastTransactionSent.get());
                var entities = f.player.compensatedEntities;
                var rider = entities.getEntity(RIDER);
                double stepped = SEAT_AT.z + Math.round(packetDelta(Case.PUSHED).z * 4096) / 4096.0;
                var box = entities.untrackedRiderPushBox(rider);
                assertEquals(stepped, (box.minZ + box.maxZ) / 2, 1e-9);
                f.rideTick();
                box = entities.untrackedRiderPushBox(rider);
                assertEquals(SEAT_AT.z, (box.minZ + box.maxZ) / 2, 1e-9);
            }
        }
    }

    private static void switchSeat(JavaTickFixture f, Case c, boolean sendsLeftSeat) throws Exception {
        seatTogether(f);
        f.addEntity(OTHER_SEAT, "minecraft:item_display", DROP.add(0, 0.6, 0));
        f.pongThrough(f.player.lastTransactionSent.get());
        moveRider(f, c);
        f.setPassengers(OTHER_SEAT, List.of(f.player.entityID));
        if (sendsLeftSeat) f.setPassengers(SEAT, List.of(RIDER));
    }

    /**
     * A rider seated away from the player, never in its riding tree, pushes from its stepped position the same way
     * after its vehicle's passenger list is sent again.
     */
    @ParameterizedTest
    @EnumSource(Case.class)
    void riderSeatedAwayPushesFromItsSteppedPacketPosition(Case c) throws Exception {
        pushFromSteppedRider(c, false);
    }

    private static void pushFromSteppedRider(Case c, boolean sharedSeat) throws Exception {
        try (var f = new JavaTickFixture()) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            if (sharedSeat) {
                seatTogether(f);
            } else {
                f.place(DROP, Vec3.ZERO);
                f.input(NONE);
                f.addEntity(SEAT, "minecraft:item_display", SEAT_AT);
                addRemotePlayer(f, RIDER, SEAT_AT);
                f.setPassengers(SEAT, List.of(RIDER));
                f.pongThrough(f.player.lastTransactionSent.get());
            }

            f.setPassengers(SEAT, List.of(RIDER));
            f.entityMotion(f.player.entityID, Vec3.ZERO);
            f.playerPosition(DROP, Vec3.ZERO, Set.of());
            moveRider(f, c);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertPush(f, c);
        }
    }

    private static void seatTogether(JavaTickFixture f) throws Exception {
        f.place(SEAT_AT, Vec3.ZERO);
        f.input(NONE);
        f.addEntity(SEAT, "minecraft:item_display", SEAT_AT);
        addRemotePlayer(f, RIDER, SEAT_AT);
        f.setPassengers(SEAT, List.of(f.player.entityID, RIDER));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.rideTick();
        f.rideTick();
    }

    private static Vec3 packetDelta(Case c) {
        return DROP.add(c.rider).subtract(SEAT_AT);
    }

    private static void moveRider(JavaTickFixture f, Case c) {
        Vec3 delta = packetDelta(c);
        var move = new ClientboundMoveEntity(
                RIDER,
                new EntityDelta.Stepped(List.of(new EntityDelta.Step(
                        (short) Math.round(delta.x * 4096),
                        (short) Math.round(delta.y * 4096),
                        (short) Math.round(delta.z * 4096),
                        1))),
                0F,
                0F,
                false,
                true,
                false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, move, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, move);
        event.tasksAfter().forEach(Runnable::run);
    }

    /** The tick the rider pushes in, and the move that carries its push or claims another. */
    private static void assertPush(JavaTickFixture f, Case c) {
        Vec3 delta = packetDelta(c);
        var pushTick = f.tick(DROP, false);
        assertTrue(exact(pushTick), describe(pushTick));

        Vec3 packetPosition = new Vec3(
                SEAT_AT.x + Math.round(delta.x * 4096) / 4096.0,
                SEAT_AT.y,
                SEAT_AT.z + Math.round(delta.z * 4096) / 4096.0);
        Vec3 push = JavaLivingEntityPushes.impulse(packetPosition, DROP);
        assertEquals(0.0, push.y);
        var moved = f.tick(DROP.add(push.x * c.push, FALL, push.z * c.push), false);
        if (c.exact) assertTrue(exact(moved), describe(moved));
        else assertFalse(exact(moved), describe(moved));
    }
}
