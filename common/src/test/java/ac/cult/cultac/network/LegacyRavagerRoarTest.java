package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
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
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * From 1.21.2 to 1.21.5 the client roars itself: Ravager#handleEntityEvent(39) sets stunnedTick to 40, and
 * Ravager#aiStep, after the interpolation step of super.aiStep, counts roarTick from 20 once stunnedTick reaches 0
 * and runs roar at roarTick 10, the 50th aiStep. Its client branch runs strongKnockback on the local player inside
 * the ravager's box inflated by 4.0.
 */
class LegacyRavagerRoarTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final int RAVAGER = 100;
    private static final byte STUN = 39;
    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 GROUNDED = new Vec3(0, -0.0784000015258789, 0);
    // On the 1/4096 position grid.
    private static final Vec3 RAVAGER_AT = new Vec3(-3328 / 4096.0, FLOOR_Y, 1024 / 4096.0);
    private static final Vec3 EXPLOSION = new Vec3(0.3, 0.1, -0.2);

    @Test
    void aPlayerStayingWhereABeforeTravelRoarPushesThemIsFlagged() throws Exception {
        try (var f = standing(ClientVersion.V_1_21_4)) {
            addRavager(f);
            f.player.compensatedEntities.appendSelfToClientTickOrder();

            event(f, STUN);
            for (int tick = 1; tick <= 49; tick++) assertExact(f.tick(STANDING, true));
            f.tick(STANDING, true);

            assertTrue(f.player.checkManager.getExplosionHandler().violations > 0, "the push was not required");
        }
    }

    /**
     * LocalPlayer#sendPosition sends nothing on most ticks a player stands still, so the roar tick's travel is predicted
     * at its tick end without the push, which only moves the next tick.
     */
    @Test
    void aRoarTickSendingNoPositionPushesTheNextTick() throws Exception {
        try (var f = standing(ClientVersion.V_1_21_4)) {
            addRavager(f);

            event(f, STUN);
            for (int tick = 1; tick <= 49; tick++) assertExact(f.tick(STANDING, true));
            f.tickEnd();
            assertExact(f.player.checkManager.getSimulationProcessor().getLastPrediction());

            assertExact(f.tick(STANDING.add(push(RAVAGER_AT)), false));
            assertEquals(0, f.player.checkManager.getExplosionHandler().violations);
        }
    }

    /** A ravager the local player ticks after pushes the travel of a roar tick that sends no position too. */
    @Test
    void aPlayerSendingNoPositionOnABeforeTravelRoarTickIsFlagged() throws Exception {
        try (var f = standing(ClientVersion.V_1_21_4)) {
            addRavager(f);
            f.player.compensatedEntities.appendSelfToClientTickOrder();

            event(f, STUN);
            for (int tick = 1; tick <= 49; tick++) assertExact(f.tick(STANDING, true));
            f.tickEnd();
            f.tick(STANDING, true);

            assertTrue(f.player.checkManager.getExplosionHandler().violations > 0, "the push was not required");
        }
    }

    @Test
    void aPlayerSendingOnlyItsStatusOnABeforeTravelRoarTickIsFlagged() throws Exception {
        try (var f = standing(ClientVersion.V_1_21_4)) {
            addRavager(f);
            f.player.compensatedEntities.appendSelfToClientTickOrder();

            event(f, STUN);
            for (int tick = 1; tick <= 49; tick++) assertExact(f.tick(STANDING, true));
            f.statusTick(true, false);
            f.tick(STANDING, true);

            assertTrue(f.player.checkManager.getExplosionHandler().violations > 0, "the push was not required");
        }
    }

    /** An explosion handled between the roar tick and the next adds to the push that tick consumes. */
    @Test
    void anExplosionHandledAfterTheRoarTickAddsToThePush() throws Exception {
        try (var f = standing(ClientVersion.V_1_21_4)) {
            addRavager(f);

            event(f, STUN);
            for (int tick = 1; tick <= 50; tick++) assertExact(f.tick(STANDING, true));
            f.explosion(EXPLOSION);

            assertExact(f.tick(STANDING.add(push(RAVAGER_AT)).add(EXPLOSION), false));
        }
    }

    @Test
    void aPlayerStayingWhereTheCountdownRoarPushesThemIsFlagged() throws Exception {
        try (var f = standing(ClientVersion.V_1_21_4)) {
            addRavager(f);

            event(f, STUN);
            for (int tick = 1; tick <= 50; tick++) assertExact(f.tick(STANDING, true));
            f.tick(STANDING, true);

            assertTrue(f.player.checkManager.getExplosionHandler().violations > 0, "the push was not required");
        }
    }

    /** From 1.21.6 the client's Ravager#roar does nothing off the server, so a stun alone pushes no one. */
    @Test
    void aStunPushesNoOneOn26_1() throws Exception {
        try (var f = standing(ClientVersion.V_26_1)) {
            addRavager(f);

            event(f, STUN);
            for (int tick = 1; tick <= 60; tick++) assertExact(f.tick(STANDING, true));
        }
    }

    private static JavaTickFixture standing(ClientVersion client) throws Exception {
        var f = new JavaTickFixture(
                client == ClientVersion.V_26_1 ? ProtocolVersion.V26_1 : ProtocolVersion.V1_21_4, client);
        f.place(STANDING, GROUNDED);
        f.input(NONE);
        assertExact(f.tick(STANDING, true));
        return f;
    }

    private static void addRavager(JavaTickFixture f) {
        addRavager(f, RAVAGER, RAVAGER_AT);
    }

    private static void addRavager(JavaTickFixture f, int id, Vec3 at) {
        var add = new ClientboundAddEntity(id, "minecraft:ravager", new Vec3d(at.x, at.y, at.z), 0, 0, 0);
        var event =
                new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, add, false);
        f.player.packetEntityReplication.onAddEntity(event, f.player, add);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        boolean riding = f.player.compensatedEntities.getSelf().getRiding() != null;
        for (int tick = 0; tick < 3; tick++) {
            if (riding) assertVehicleExact(f.rideTick(STANDING, true), tick);
            else assertExact(f.tick(STANDING, true));
        }
    }

    /** The ravager's entity event {@code status}, answered through its trailing ping before the client's next tick. */
    private static void event(JavaTickFixture f, byte status) {
        event(f, RAVAGER, status);
    }

    private static void event(JavaTickFixture f, int id, byte status) {
        send(f, id, status);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** Ravager {@code id}'s entity event {@code status}, unanswered. */
    private static void send(JavaTickFixture f, int id, byte status) {
        var packet = new ClientboundEntityEvent(id, status);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_EVENT, packet, false);
        f.player.packetEntityReplication.onEntityEvent(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    /** Ravager#strongKnockback from {@code at} on the standing player, as its grounded tick's move. */
    private static Vec3 push(Vec3 at) {
        double xd = STANDING.x - at.x;
        double zd = STANDING.z - at.z;
        double dd = Math.max(xd * xd + zd * zd, 0.001);
        return new Vec3(xd / dd * 4.0, GROUNDED.y + 0.2, zd / dd * 4.0);
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
