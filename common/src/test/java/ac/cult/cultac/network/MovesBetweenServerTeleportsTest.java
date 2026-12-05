package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Minecraft#runTick handles packets only between client ticks, so after accepting a server teleport the client ticks
 * normally from its target until it handles the next one.
 */
class MovesBetweenServerTeleportsTest {
    private static final Vec3 TARGET = new Vec3(0.5, 100.0, 0.5);

    @Test
    void aVanillaFallBetweenTwoServerTeleportsIsExact() throws Exception {
        try (var ignored = JavaTickFixture.observeOnly();
                var f = teleported()) {
            int next = serverTeleport(f, 1002);
            fall(f, 3, "N+1 pending");
            accept(f, 1002, TARGET, next);
            fall(f, 3, "after N+1");
        }
    }

    @Test
    void aHoverBetweenTwoServerTeleportsFlags() throws Exception {
        try (var ignored = JavaTickFixture.observeOnly();
                var f = teleported()) {
            serverTeleport(f, 1002);
            assertExact(f.tick(TARGET, false), "tick 0");
            JavaTickFixture.assertRejected(f.tick(TARGET, false), "VerticalOffset");
        }
    }

    @Test
    void aSpeedMoveBetweenTwoServerTeleportsFlags() throws Exception {
        try (var ignored = JavaTickFixture.observeOnly();
                var f = teleported()) {
            serverTeleport(f, 1002);
            JavaTickFixture.assertRejected(f.tick(TARGET.add(0.5, 0.0, 0.0), false), "Speed");
        }
    }

    @Test
    void aCheatMoveBetweenAnAcceptedSetbackAndTheNextServerTeleportFlags() throws Exception {
        try (var f = teleported()) {
            SetbackTeleportUtil teleports = f.player.getSetbackTeleportUtil();
            assertExact(f.tick(TARGET, false), "tick 0");
            PredictionResult hover = f.tick(TARGET, false);
            JavaTickFixture.assertRejected(hover, "VerticalOffset");
            teleports.executeViolationSetback(hover);
            assertTrue(teleports.isPendingSetback(), "the hover was not set back");
            SetBackData setback = teleports.getRequiredSetBack();
            TeleportData correction = teleports.pendingTeleports.peek();
            assertNotNull(correction);
            accept(f, correction.getTeleportId(), correction.getLocation(), correction.getTransaction());
            assertTrue(setback.isComplete(), teleports.getDebugStrings());

            serverTeleport(f, 1002);
            Vec3 velocity = setback.getVelocity() == null ? Vec3.ZERO : setback.getVelocity();
            Vec3 cheat = correction.getLocation().add(velocity.x + 0.5, velocity.y, velocity.z);
            JavaTickFixture.assertRejected(f.tick(cheat, false), "Strafe");
        }
    }

    /** A 26.2 client that accepted a server teleport to {@link #TARGET}. */
    private static JavaTickFixture teleported() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.V26_2, ClientVersion.V_26_2);
        f.place(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5), Vec3.ZERO);
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        int transaction = serverTeleport(f, 1001);
        accept(f, 1001, TARGET, transaction);
        return f;
    }

    /** A server player_position to {@link #TARGET}, its delta movement zero; the ping before it. */
    private static int serverTeleport(JavaTickFixture f, int id) {
        int transaction = f.player.sendTrailingTransaction();
        f.player
                .getSetbackTeleportUtil()
                .javaTeleports()
                .addSentTeleport(TARGET, Vec3.ZERO, transaction, new RelativeFlag(0), true, id, 0, 0, 0, 0);
        return transaction;
    }

    /** ClientPacketListener#handleMovePlayer: the accept_teleportation and the PosRot echo at the target. */
    private static void accept(JavaTickFixture f, int id, Vec3 target, int transaction) {
        f.pongThrough(transaction);
        f.acceptTeleport(id);
        var echo = new ServerboundMovePlayer(target.x, target.y, target.z, 0, 0, false, false, true, true);
        var event = f.event(ServerboundPackets.MOVE_PLAYER, echo);
        f.listener.onMovePlayer(event, f.player, echo);
        assertTrue(event.answersTeleport(), "teleport " + id + " was not answered");
    }

    /** LivingEntity#travel moves by the delta movement, then applies gravity: from rest 0, -0.0784, -0.155232. */
    private static void fall(JavaTickFixture f, int ticks, String where) {
        double y = TARGET.y;
        double velocity = 0.0;
        for (int tick = 0; tick < ticks; tick++) {
            y += velocity;
            assertExact(f.tick(new Vec3(TARGET.x, y, TARGET.z), false), where + " tick " + tick);
            velocity = (velocity - 0.08) * (double) 0.98F;
        }
    }

    private static void assertExact(PredictionResult result, String where) {
        assertTrue(JavaTickFixture.exact(result), where + ": " + JavaTickFixture.describe(result));
    }
}
