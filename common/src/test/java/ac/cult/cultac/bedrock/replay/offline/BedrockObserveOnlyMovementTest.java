package ac.cult.cultac.bedrock.replay.offline;

import static org.junit.Assert.*;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.prediction.BedrockPredictionTrigger;
import ac.cult.cultac.bedrock.prediction.integration.BedrockProfileState;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;
import ac.cult.cultac.bedrock.protocol.BedrockAuthInputFrame;
import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import ac.cult.cultac.bedrock.protocol.BedrockMovementCorrection;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.Test;

public class BedrockObserveOnlyMovementTest {
    private static final Vec3 START = new Vec3(2, 100, 3);
    private static final Vec3 MOVED = START.add(5, 0, 0);
    private static final double FALL = -0.0784;

    @Test
    public void theModelFollowsAFlaggedClientThatNothingCorrects() throws Exception {
        try (var ignored = observeOnly(true)) {
            var player = player();
            try {
                assertTrue(process(player, 2, MOVED, FALL).hasEffectiveFlags());
                assertState(player, MOVED, FALL);

                double next = (FALL - 0.08) * 0.98;
                assertFalse(process(player, 3, MOVED.add(0, FALL, 0), next).hasEffectiveFlags());
                assertTrue(process(player, 4, MOVED.add(5, 0, 0), next).hasEffectiveFlags());
            } finally {
                OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
            }
        }
    }

    @Test
    public void anEnforcingServerKeepsItsOwnState() throws Exception {
        try (var ignored = observeOnly(false)) {
            var player = player();
            try {
                assertTrue(process(player, 2, MOVED, FALL).hasEffectiveFlags());
                assertEquals(START.x, state(player).physicalFeetPosition().x(), 0.001);
            } finally {
                OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
            }
        }
    }

    /** With no client connected a correction that is sent fails, which drops the outstanding one. */
    @Test
    public void onlyAnEnforcingServerRepeatsACorrection() throws Exception {
        assertTrue(outstandingAfterFlaggedTicks(true));
        assertFalse(outstandingAfterFlaggedTicks(false));
    }

    private static boolean outstandingAfterFlaggedTicks(boolean observeOnly) throws Exception {
        try (var ignored = observeOnly(observeOnly)) {
            var player = player();
            try {
                var corrections = player.bedrockState.movementCorrections;
                process(player, 2, START, 0);
                corrections.observe(player, correction(player, player.lastTransactionReceived.get() + 1));
                corrections.acknowledge(1);
                for (int tick = 3; tick < 12; tick++) {
                    assertTrue(process(player, tick, START.add(5 * tick, 0, 0), 0).hasEffectiveFlags());
                }
                return corrections.hasPendingCorrection();
            } finally {
                OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
            }
        }
    }

    @Test
    public void aTakenPlacementNeedsNoCleanMovementToComplete() throws Exception {
        try (var ignored = observeOnly(true)) {
            var player = player();
            try {
                var corrections = player.bedrockState.movementCorrections;
                process(player, 2, START, 0);
                corrections.observe(player, correction(player, -1));
                process(player, 3, START.add(5, 0, 0), 0);
                assertTrue(corrections.hasPendingCorrection());
                corrections.acknowledge(1);
                for (int tick = 4; tick < 6; tick++) process(player, tick, START.add(5 * tick, 0, 0), 0);
                assertFalse(corrections.hasPendingCorrection());
            } finally {
                OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
            }
        }
    }

    /** A player whose exempt first frame put the model at {@link #START}. */
    private static CultPlayer player() {
        CultPlayer player = OfflineBedrockReplayRunnerTest.offlinePlayer();
        SetbackFixtures.setLoaded(player.getSetbackTeleportUtil(), true);
        player.canFly = player.isFlying = true;
        process(player, 1, START, 0);
        player.canFly = player.isFlying = false;
        return player;
    }

    private static PredictionResult process(CultPlayer player, long tick, Vec3 position, double velocity) {
        var frame = BedrockAuthInputFrame.builder(player.user.getUUID())
                .protocolVersion(0)
                .clientTick(tick)
                .inputMode(1)
                .playMode(2)
                .deviceId(3)
                .position(position)
                .packetPosition(position.add(0, 1.62, 0))
                .delta(Vec3.ZERO)
                .reportedEndOfTickVelocity(new Vec3(0, velocity, 0))
                .rotation(0, 0, 0)
                .moveVector(0, 0)
                .authorityMode("client-auth-input")
                .build();
        player.bedrockState.offerAuthInputFrame(frame);
        var result = player.checkManager
                .getSimulationProcessor()
                .processBedrockAuthInputFrame(frame, BedrockPredictionTrigger.OFFLINE_REPLAY);
        assertNotNull(result);
        return result;
    }

    private static BedrockMovementCorrection correction(CultPlayer player, int transaction) {
        return new BedrockMovementCorrection(
                1,
                player.bedrockState.movementCorrections.generation(),
                -1,
                -1,
                2,
                START,
                Vec3.ZERO,
                0,
                0,
                false,
                BedrockCoordinateFrame.IDENTITY,
                transaction,
                null,
                false);
    }

    private static BedrockMovementState state(CultPlayer player) {
        return BedrockProfileState.previousState(player.checkManager
                .getSimulationProcessor()
                .getCurrentPredictionCommit()
                .carry());
    }

    private static void assertState(CultPlayer player, Vec3 position, double velocity) {
        var state = state(player);
        assertEquals(position.x, state.physicalFeetPosition().x(), 0.000001);
        assertEquals(position.y, state.physicalFeetPosition().y(), 0.000001);
        assertEquals(position.z, state.physicalFeetPosition().z(), 0.000001);
        assertEquals(velocity, state.velocity().y(), 0.000001);
    }

    private static AutoCloseable observeOnly(boolean value) throws ReflectiveOperationException {
        OfflineCultTestBootstrap.installConfig();
        var manager = CultAPI.INSTANCE.getConfigManager();
        var field = BaseConfigManager.class.getDeclaredField("observeOnly");
        field.setAccessible(true);
        boolean original = field.getBoolean(manager);
        field.setBoolean(manager, value);
        return () -> field.setBoolean(manager, original);
    }
}
