package ac.cult.cultac.checks.impl.prediction.checks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * ClientPacketListener#handleMovePlayer moves the client without writing LocalPlayer's xLast, so the tick after a
 * teleport can travel the client back to the position it sent before the teleport and send only its look. Positions are
 * from a recorded session: the move the server rejected, its teleport back, the next move, and the oak planks at
 * (9000, 62, 10010) that reached the client after the rotation-only tick.
 */
class PhaseWithheldPositionTest {
    private static final Vec3 REJECTED_MOVE = new Vec3(9000.700929209848, 62.0, 10011.298941494842);
    private static final Vec3 TELEPORT = new Vec3(9000.70575681605, 62.0, 10011.336855380361);
    private static final Vec3 NEXT_MOVE = new Vec3(9000.7001979662, 62.0, 10011.292613605907);
    private CultPlayer player;
    private EmbeddedChannel channel;

    @BeforeEach
    void setUp() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        channel = new EmbeddedChannel();
        player = new CultPlayer(TestUsers.create(new User.Profile(UUID.randomUUID(), "Withheld_Phase"), channel));
        Field version = CultPlayer.class.getDeclaredField("resolvedClientVersion");
        version.setAccessible(true);
        version.set(player, ClientVersion.V_1_21_11);
        player.gamemode = GameMode.SURVIVAL;
        SetbackFixtures.setLoaded(player.getSetbackTeleportUtil(), true);
        player.checkManager.getSimulationProcessor().handleRespawn();
        for (int x = 561; x <= 563; x++) {
            for (int z = 624; z <= 626; z++) {
                player.compensatedWorld.ensureValidationChunkLoaded(x, z);
            }
        }
    }

    @AfterEach
    void close() {
        player.onRemove();
        channel.runPendingTasks();
        channel.finishAndReleaseAll();
    }

    @Test
    void aBlockArrivingAfterTheWithheldTravelDoesNotFlagTheNextMove() {
        RecordingPhase phase = startedAt(REJECTED_MOVE);
        teleportTo(phase, TELEPORT);
        withheldTravel(phase, REJECTED_MOVE);
        planks(9000, 62, 10010);
        move(phase, NEXT_MOVE);
        assertEquals(0, phase.flags);
    }

    @Test
    void theNextMoveFromTheTeleportIntoTheBlockFlags() {
        RecordingPhase phase = startedAt(REJECTED_MOVE);
        teleportTo(phase, TELEPORT);
        planks(9000, 62, 10010);
        move(phase, NEXT_MOVE);
        assertEquals(1, phase.flags);
    }

    @Test
    void aWithheldTravelIntoABlockFlags() {
        RecordingPhase phase = startedAt(REJECTED_MOVE);
        teleportTo(phase, TELEPORT);
        planks(9000, 62, 10010);
        withheldTravel(phase, REJECTED_MOVE);
        assertEquals(1, phase.flags);
    }

    private void withheldTravel(RecordingPhase phase, Vec3 position) {
        at(position);
        phase.onPredictionComplete(new PredictionComplete(mock(PredictionResult.class), null, position));
    }

    private void teleportTo(RecordingPhase phase, Vec3 position) {
        var answer = new ServerboundMovePlayer(position.x, position.y, position.z, 0, 0, false, false, true, true);
        phase.onMovePlayer(moveEvent(answer, true), player, answer);
        at(position);
    }

    private static PacketReceiveEvent<ServerboundMovePlayer> moveEvent(
            ServerboundMovePlayer packet, boolean answersTeleport) {
        var event = new PacketReceiveEvent<>(null, ConnectionPhase.PLAY, ServerboundPackets.MOVE_PLAYER, packet);
        event.setAnswersTeleport(answersTeleport);
        return event;
    }

    private RecordingPhase startedAt(Vec3 position) {
        RecordingPhase phase = new RecordingPhase(player);
        phase.oldBox = GetBoundingBox.getBoundingBoxFromPosAndSize(position.x, position.y, position.z, 0.6F, 1.8F);
        at(position);
        return phase;
    }

    private void planks(int x, int y, int z) {
        player.compensatedWorld.applyBlockChangeRawDANGER(
                x, y, z, DataTables.defaults().registry().block("minecraft:oak_planks").defaultState());
    }

    private void at(Vec3 position) {
        player.x = player.lastX = position.x;
        player.y = player.lastY = position.y;
        player.z = player.lastZ = position.z;
        player.boundingBox =
                GetBoundingBox.getBoundingBoxFromPosAndSize(position.x, position.y, position.z, 0.6F, 1.8F);
    }

    private void move(RecordingPhase phase, Vec3 position) {
        assertFalse(player.inVehicle());
        assertFalse(player.getSetbackTeleportUtil().shouldBlockMovement());
        assertFalse(player.checkManager.getSimulationProcessor().isExempt());
        var move = new ServerboundMovePlayer(position.x, position.y, position.z, 0, 0, false, false, true, false);
        phase.onMovePlayer(moveEvent(move, false), player, move);
    }

    private static final class RecordingPhase extends Phase {
        private int flags;

        private RecordingPhase(CultPlayer player) {
            super(player);
        }

        @Override
        public boolean flag(String verbose) {
            flags++;
            return false;
        }
    }
}
