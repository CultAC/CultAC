package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Player#tick ends with updatePlayerPose whether or not LocalPlayer#sendPosition then sends a move. */
class JavaSilentTickPoseTest {
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.5);

    /** A crawling player turned spectator stands up inside the ceiling, as a spectator's desired pose needs no room. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aStillSpectatorStandsUpUnderALowCeiling(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            int stone = DataTables.defaults().registry().block("minecraft:stone").defaultState();
            f.place(AT, Vec3.ZERO);
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 1, 0), stone);
            f.tick(AT, true);
            assertEquals(Pose.SWIMMING, f.player.pose);

            f.player.gamemode = GameMode.SPECTATOR;
            f.player.isFlying = true;
            f.tickEnd();
            assertTrue(!f.player.packetStateData.receivedMovementThisClientTick);
            assertEquals(Pose.STANDING, f.player.pose);
        }
    }
}
