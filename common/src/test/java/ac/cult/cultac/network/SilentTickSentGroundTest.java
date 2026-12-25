package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * LocalPlayer#sendPosition sends StatusOnly only when onGround differs from the last one it sent, that of a movement a
 * check rejected included. ClientPacketListener#handleMovePlayer answers a correction without writing that value or
 * xLast.
 */
class SilentTickSentGroundTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);
    /** A knock up and away, which the correction gives the client a second time. */
    private static final Vec3 KNOCK = new Vec3(0.35, 0.35, -0.15);

    private static final double FRICTION = 0.91F;
    private static final double GRAVITY = 0.08;
    private static final double DRAG = 0.98F;

    /** The corrected client travels back onto the place it last sent, still in the air, and sends nothing. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSilentTickKeepsTheGroundOfTheRejectedMove(ClientVersion version) throws Exception {
        try (var f = corrected(version, false)) {
            PredictionResult silent = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            assertTrue(exact(silent), "silent " + describe(silent));
            Vec3 at = STANDING.add(KNOCK.x, KNOCK.y, KNOCK.z);
            Vec3 velocity = KNOCK;
            for (int tick = 0; tick < 4; tick++) {
                velocity = new Vec3(velocity.x * FRICTION, (velocity.y - GRAVITY) * DRAG, velocity.z * FRICTION);
                at = at.add(velocity.x, velocity.y, velocity.z);
                PredictionResult flown = f.tick(at, false);
                assertTrue(exact(flown), "tick " + tick + " " + describe(flown));
            }
        }
    }

    /** The rejected move claimed ground, so the silent tick in the air claims it again. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSilentTickInTheAirAfterAGroundClaimFlags(ClientVersion version) throws Exception {
        try (var f = corrected(version, true)) {
            PredictionResult silent = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            JavaTickFixture.assertRejected(silent, "GroundSpoof");
        }
    }

    /** A rejected move sent with {@code claimed}, the correction's answer and the same move again, unsent. */
    private static JavaTickFixture corrected(ClientVersion version, boolean claimed) throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.player.packetStateData.playerLoadedIntoLevel = true;
        f.place(STANDING, Vec3.ZERO);
        f.pongThrough(f.player.sendTrailingTransaction());
        f.input(NONE);
        f.tick(STANDING, true);
        PredictionResult stood = f.tick(STANDING, true);
        assertTrue(exact(stood), describe(stood));
        SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(STANDING, KNOCK));
        // TimerCheck over its balance rejects the move before its prediction.
        TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
        timer.setEnabled(true);
        long ahead = System.nanoTime() + 1_000_000_000L;
        JavaTickFixture.setField(AbstractTimerCheck.class, timer, "timerBalanceRealTime", ahead);
        var rejected = f.move(STANDING.add(KNOCK.x, KNOCK.y, KNOCK.z), claimed);
        timer.setEnabled(false);
        f.resetTimerBalances();
        PredictionResult last = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertTrue(rejected.isCancelled(), "the move passed");
        assertTrue(last == stood, "the rejected move was predicted");
        f.tickEnd();
        f.fixture.channel.runPendingTasks();
        f.fixture.channel.flushOutbound();
        accept(f);
        f.tickEnd();
        PredictionResult silent = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertTrue(silent != stood, "the silent tick was not judged");
        assertTrue(silent.getTarget().distanceTo(KNOCK) < 1.0E-5, "the silent tick ended off the last sent position");
        return f;
    }

    /** ClientPacketListener#handleMovePlayer answers each pending teleport, in order, with the position it took. */
    private static void accept(JavaTickFixture f) {
        TeleportData pending;
        while ((pending = f.player.getSetbackTeleportUtil().pendingTeleports.peek()) != null) {
            f.pongThrough(pending.getTransaction());
            Vec3 at = pending.getLocation();
            var packet = new ServerboundAcceptTeleportation(
                    pending.getTeleportId(),
                    new Vec3d(at.x, at.y, at.z),
                    pending.getFinalYaw(),
                    pending.getFinalPitch());
            new PacketServerTeleport()
                    .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet), f.player, packet);
            assertFalse(f.player.getSetbackTeleportUtil().pendingTeleports.peek() == pending, "not accepted: " + at);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
