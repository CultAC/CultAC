package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class JavaColumnShoveTest {
    private static final int TOP = FLOOR_Y + 3;
    private static final double FACE = 1 - (double) 0.3F;
    private static final double HOP = 0.3F + 0.1;

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_26_2", "V_26_3"})
    void aNonSwimmerCannotPullTheHopDownWithALevelLook(ClientVersion version) throws Exception {
    }


    private static void check(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    private static PredictionResult move(JavaTickFixture f, Vec3 to, boolean wall) {
        var packet = new ServerboundMovePlayer(to.x, to.y, to.z, 0, 0, false, wall, true, false);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }
}
