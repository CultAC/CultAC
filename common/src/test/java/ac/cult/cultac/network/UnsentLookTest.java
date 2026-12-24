package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.OmniSprint;
import ac.cult.cultac.checks.impl.prediction.runner.UnsentLook;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A client a teleport turned that keeps sending position-only moves at the turned look and sends that look some ticks
 * later. The engine takes the look the later rotation proves for those moves; a later rotation that does not prove it,
 * or none at all, leaves them flagged.
 */
class UnsentLookTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput BACK =
            new ServerboundPlayerInput(false, true, false, false, false, false, false);
    private static final Vec3 START = new Vec3(6.5, FLOOR_Y, 0.5);
    // The look the client's ticks last sent: facing +z.
    private static final float SENT = 0.0F;
    // The look the teleport turned the client to: facing -x.
    private static final float TURNED = 90.0F;
    // A turn left unsent for one tick more is judged by the last sent look.
    private static final int LAST_UNSENT_TICK = 19;
    private static final double GROUND_Y = -0.0784000015258789;
    private static final float SPRINT_SPEED = (float) ((double) 0.1F * (1.0D + (double) 0.3F));
    private static final float GROUND_FRICTION = 0.6F * 0.91F;

    @Test
    void sprintingAtTheTurnedLookIsExactOnceALaterRotationProvesIt() throws Exception {
        try (var f = fixture()) {
            var run = new Run(f);
            for (int tick = 0; tick < 3; tick++) {
                PredictionResult result = run.tick(FORWARD, Float.NaN);
                assertTrue(exact(result) && result.getFlags().isEmpty(), describe(result));
            }
            PredictionResult proof = run.tick(FORWARD, TURNED + 0.6F);
            assertTrue(proof.getFlags().isEmpty(), describe(proof));
            assertNotSetBack(f);
        }
    }

    @Test
    void aLookSentOnTheLastTickBeforeTheLimitProvesTheTurn() throws Exception {
        try (var f = fixture()) {
            var run = new Run(f);
            sprintUnsent(run, LAST_UNSENT_TICK);
            PredictionResult proof = run.tick(FORWARD, TURNED + 0.6F);
            assertTrue(proof.getFlags().isEmpty(), describe(proof));
            assertNotSetBack(f);
        }
    }

    @Test
    void aSprintWithTheLookUnsentAtTheLimitFlags() throws Exception {
        try (var f = fixture()) {
            var run = new Run(f);
            sprintUnsent(run, LAST_UNSENT_TICK);
            PredictionResult limit = run.tick(FORWARD, Float.NaN);
            assertTrue(limit.hasFlag(OmniSprint.class), describe(limit));
            assertSetBack(f);
        }
    }

    @Test
    void aSprintThatGoesOnPastTheLimitFlagsOnEveryTick() throws Exception {
        try (var f = fixture()) {
            var run = new Run(f);
            sprintUnsent(run, LAST_UNSENT_TICK);
            for (int tick = 0; tick < 20; tick++) {
                PredictionResult result = run.tick(FORWARD, Float.NaN);
                assertTrue(result.hasFlag(OmniSprint.class), tick + ": " + describe(result));
            }
            assertTrue(f.player.checkManager.getCheck(OmniSprint.class).violations > 0);
        }
    }

    private static void sprintUnsent(Run run, int ticks) throws Exception {
        for (int tick = 0; tick < ticks; tick++) {
            PredictionResult result = run.tick(FORWARD, Float.NaN);
            assertTrue(exact(result) && result.getFlags().isEmpty(), tick + ": " + describe(result));
        }
    }

    @Test
    void aLaterRotationAtTheLastSentLookFlagsTheTicksItDoesNotProve() throws Exception {
        try (var f = fixture()) {
            var run = new Run(f);
            for (int tick = 0; tick < 3; tick++) run.tick(FORWARD, Float.NaN);
            assertNotSetBack(f);
            PredictionResult settled = run.tick(FORWARD, SENT + 1.0F);
            assertTrue(settled.hasFlag(OmniSprint.class), describe(settled));
            assertSetBack(f);
        }
    }

    @Test
    void sprintingBackwardAtTheTurnedLookIsFlaggedAtOnce() throws Exception {
        try (var f = fixture()) {
            var run = new Run(f);
            PredictionResult result = run.tick(BACK, Float.NaN);
            assertTrue(result.hasFlag(OmniSprint.class), describe(result));
            assertSetBack(f);
        }
    }

    @Test
    void aClientThatNeverSendsItsLookIsFlagged() throws Exception {
        try (var f = fixture()) {
            var run = new Run(f);
            run.tick(FORWARD, Float.NaN);
            f.command(PlayerCommandAction.STOP_SPRINTING);
            for (int tick = 0; tick < UnsentLook.MAX_TICKS - 2; tick++) {
                PredictionResult result = run.tick(NONE, Float.NaN);
                assertFalse(result.hasFlag(OmniSprint.class), tick + ": " + describe(result));
            }
            assertNotSetBack(f);
            PredictionResult settled = run.tick(NONE, Float.NaN);
            assertTrue(settled.hasFlag(OmniSprint.class), describe(settled));
            assertSetBack(f);
        }
    }

    @Test
    void aNewTurnBeforeAnyRotationRaisesTheWithheldFlags() throws Exception {
        try (var f = fixture()) {
            var run = new Run(f);
            for (int tick = 0; tick < 3; tick++) run.tick(FORWARD, Float.NaN);
            assertNotSetBack(f);
            run.teleport(TURNED, TURNED + 90.0F);
            PredictionResult settled = run.tick(NONE, Float.NaN);
            assertTrue(settled.hasFlag(OmniSprint.class), describe(settled));
            assertSetBack(f);
        }
    }

    @Test
    void aTeleportAnsweredBeforeAnyRotationRaisesTheWithheldFlags() throws Exception {
        try (var f = fixture()) {
            var run = new Run(f);
            for (int tick = 0; tick < 3; tick++) run.tick(FORWARD, Float.NaN);
            assertNotSetBack(f);
            run.teleportAnsweredWithPosRot();
            run.tick(NONE, Float.NaN);
            assertSetBack(f);
        }
    }

    @Test
    void aRespawnBeforeAnyRotationRaisesTheWithheldFlags() throws Exception {
        try (var f = fixture()) {
            var run = new Run(f);
            for (int tick = 0; tick < 3; tick++) run.tick(FORWARD, Float.NaN);
            assertNotSetBack(f);
            run.respawn();
            run.tick(NONE, SENT);
            assertSetBack(f);
        }
    }

    @Test
    void flagsDueWhileASetbackIsPendingAreRaisedOnTheNextJudgedTick() throws Exception {
        try (var f = fixture()) {
            var run = new Run(f);
            for (int tick = 0; tick < 3; tick++) run.tick(FORWARD, Float.NaN);
            assertNotSetBack(f);
            f.player.getSetbackTeleportUtil().executeForceResync("test");
            PredictionResult exempt = run.tick(NONE, SENT);
            assertTrue(exempt.isExempt(), describe(exempt));
            run.acceptSetbacks();
            run.tick(NONE, Float.NaN);
            assertTrue(f.player.checkManager.getCheck(OmniSprint.class).violations > 0);
        }
    }

    @Test
    void aLookTheEngineHoldsWithoutATeleportIsJudgedWithTheLastSentLook() throws Exception {
        try (var f = fixture()) {
            var run = new Run(f, false);
            PredictionResult result = run.tick(FORWARD, Float.NaN);
            assertTrue(result.hasFlag(OmniSprint.class), describe(result));
            assertSetBack(f);
        }
    }

    private static JavaTickFixture fixture() throws Exception {
        return new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
    }

    private static void assertNotSetBack(JavaTickFixture f) {
        assertEquals(0.0, f.player.checkManager.getCheck(OmniSprint.class).violations);
        assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
    }

    private static void assertSetBack(JavaTickFixture f) {
        assertTrue(f.player.checkManager.getCheck(OmniSprint.class).violations > 0);
        assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
    }

    /** A grounded client a teleport turned from {@link #SENT} to {@link #TURNED}, sprinting from rest. */
    private static final class Run {
        final JavaTickFixture f;
        Vec3 position = START;
        Vec3 velocity = Vec3.ZERO;
        float yaw = TURNED;

        Run(JavaTickFixture f) {
            this(f, true);
        }

        /** Without {@code teleported}, the engine holds {@link #TURNED} with no teleport behind it. */
        Run(JavaTickFixture f, boolean teleported) {
            this.f = f;
            f.place(START, new Vec3(0, GROUND_Y, 0));
            send(new ServerboundMovePlayer(0, 0, 0, SENT, 0, true, false, false, true));
            f.tickEnd();
            if (teleported) {
                f.teleport(f.player.sendTrailingTransaction(), START, new RelativeFlag(0), SENT, 0, TURNED, 0);
            } else {
                f.player.xRot = TURNED;
            }
            f.command(PlayerCommandAction.START_SPRINTING);
        }

        /** One client tick: Pos when {@code sentYaw} is NaN, else PosRot at {@code sentYaw}, which it moves with. */
        PredictionResult tick(ServerboundPlayerInput keys, float sentYaw) {
            if (!Float.isNaN(sentYaw)) yaw = sentYaw;
            f.input(keys);
            float speed = f.player.isSprinting ? SPRINT_SPEED : 0.1F;
            Vec3 input = ClientMoveInput.of(f, keys, 1.0F, speed, yaw);
            // LivingEntity#aiStep zeroes a horizontal component below 0.003 before travel.
            double x = Math.abs(velocity.x) < 0.003 ? 0.0 : velocity.x;
            double z = Math.abs(velocity.z) < 0.003 ? 0.0 : velocity.z;
            Vec3 move = new Vec3(x + input.x, 0.0, z + input.z);
            position = position.add(move.x, 0.0, move.z);
            PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            send(Float.isNaN(sentYaw)
                    ? new ServerboundMovePlayer(position.x, position.y, position.z, 0, 0, true, false, true, false)
                    : new ServerboundMovePlayer(position.x, position.y, position.z, sentYaw, 0, true, false, true, true));
            f.tickEnd();
            PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            assertTrue(result != null && result != before, "the tick committed no prediction");
            velocity = new Vec3(move.x * GROUND_FRICTION, GROUND_Y, move.z * GROUND_FRICTION);
            return result;
        }

        /** A server teleport in place turning the client from {@code from} to {@code to}, accepted by id. */
        void teleport(float from, float to) {
            f.teleport(f.player.sendTrailingTransaction(), position, new RelativeFlag(0), from, 0, to, 0);
            velocity = Vec3.ZERO;
            yaw = to;
        }

        /** A server teleport in place the client answers with the PosRot ClientPacketListener#handleMovePlayer sends. */
        void teleportAnsweredWithPosRot() {
            SetbackTeleportUtil teleports = f.player.getSetbackTeleportUtil();
            teleports.javaTeleports()
                    .addSentTeleport(position, Vec3.ZERO, f.player.sendTrailingTransaction(), new RelativeFlag(0), false,
                            9000, yaw, 0, yaw, 0);
            f.pongThrough(f.player.lastTransactionSent.get());
            var ack = new ServerboundAcceptTeleportation(9000, null, yaw, 0);
            new PacketServerTeleport()
                    .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, ack), f.player, ack);
            var answer = new ServerboundMovePlayer(position.x, position.y, position.z, yaw, 0, true, false, true, true);
            var event = f.event(ServerboundPackets.MOVE_PLAYER, answer);
            f.listener.onMovePlayer(event, f.player, answer);
            assertTrue(event.answersTeleport(), "the PosRot did not answer the teleport");
            f.tickEnd();
            velocity = Vec3.ZERO;
        }

        /** A respawn in place, placed by the server and accepted; the new LocalPlayer faces {@link #SENT}. */
        void respawn() {
            DeadPlayerSetbackTest.respawn(f, 0, f.player.compensatedWorld.getLastClientboundDimension().dimension());
            f.pongThrough(f.player.lastTransactionSent.get());
            f.teleport(f.player.sendTrailingTransaction(), position, new RelativeFlag(0), SENT, 0, SENT, 0);
            f.player.packetStateData.playerLoadedIntoLevel = true;
            velocity = Vec3.ZERO;
            yaw = SENT;
        }

        /** The client accepts every pending setback where it puts it. */
        void acceptSetbacks() {
            SetbackTeleportUtil teleports = f.player.getSetbackTeleportUtil();
            TeleportData pending;
            while ((pending = teleports.pendingTeleports.peek()) != null) {
                f.pongThrough(pending.getTransaction());
                Vec3 target = pending.getLocation();
                var packet = new ServerboundAcceptTeleportation(
                        pending.getTeleportId(), new Vec3d(target.x, target.y, target.z), yaw, 0);
                new PacketServerTeleport()
                        .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet), f.player, packet);
                assertTrue(teleports.pendingTeleports.peek() != pending, "not accepted: " + target);
                position = target;
            }
            f.pongThrough(f.player.lastTransactionSent.get());
            velocity = Vec3.ZERO;
        }

        private void send(ServerboundMovePlayer packet) {
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        }
    }
}
