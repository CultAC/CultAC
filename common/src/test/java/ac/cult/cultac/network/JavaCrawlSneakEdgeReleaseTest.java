package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client crawls along a one-block-high tunnel over the hole of the floor block it mined, holding shift.
 * Player#maybeBackOffFromEdge stops its z move at the hole's edge while deltaMovement keeps the input LivingEntity#travel
 * added, slowed by sneaking_speed through Entity#isVisuallyCrawling. Releasing shift moves that hidden z velocity.
 */
class JavaCrawlSneakEdgeReleaseTest {
    private static final double DX = 389.0D;
    private static final double DY = FLOOR_Y + 13.0D;
    private static final double DZ = 455.0D;
    private static final int RELEASE_TICK = 7585;

    @Test
    void releasingShiftMovesTheVelocityTheCrawlEdgeHeld() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            settle(f);
            List<String> out = new ArrayList<>();
            boolean ok = true;
            for (Object[] m : MOVES) {
                PredictionResult r = move(f, m, 0.0D);
                out.add(m[0] + ": " + describe(r));
                ok &= exact(r);
            }
            assertTrue(ok, String.join("\n", out));
        }
    }

    @Test
    void moreThanTheHeldVelocityOnTheReleaseFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            settle(f);
            for (Object[] m : MOVES) {
                if ((int) m[0] < RELEASE_TICK) {
                    move(f, m, 0.0D);
                    continue;
                }
                // An extra z offset between what the slowed and the unslowed input add.
                assertRejected(move(f, m, 0.06D), "NoSneakSlow");
                return;
            }
        }
    }

    // Recorded crawl moves: move_player x, y, z, yaw, pitch, onGround; positions shifted by DX, DY, DZ.
    private static final Object[][] MOVES = {
        {7577, -388.5229778198997, -13.0, -453.89185060251344, 706.5126953125F, 59.408599853515625F, true},
        {7578, -388.51102560099906, -13.0, -453.829096287349, 703.3037109375F, 67.06925201416016F, true},
        {7579, -388.49426410514013, -13.0, -453.76727171153135, 699.62890625F, 75.81689453125F, true},
        {7580, -388.4729385300716, -13.0, -453.7067543444187, 695.5400390625F, 85.18567657470703F, true},
        {7581, -388.44745310345655, -13.0, -453.7067543444187, 691.9169921875F, 90.0F, true},
        {7582, -388.44451595454177, -13.0, -453.7067543444187, 690.3125F, 90.0F, true},
        {7583, -388.4538555598689, -13.0, -453.7067543444187, 690.2607421875F, 89.9482421875F, true},
        {7584, -388.4699328806031, -13.0, -453.7067543444187, 690.3125F, 89.4306640625F, true},
        {RELEASE_TICK, -388.4896543875644, -13.0, -453.6210192042728, 690.2607421875F, 89.37890625F, true},
        {7586, -388.52594992759197, -13.078400001525878, -453.5596235051608, 690.2607421875F, 89.37890625F, false},
        {7587, -388.5508728137538, -13.23363200604248, -453.52318458822964, 690.2607421875F, 89.37890625F, false},
    };

    /**
     * The tunnel along x = -389 at y = -13 under a ceiling at y = -12, its floor block at z = -454 mined, a wall at
     * z = -452, and the player crawling at its seq 7576 position with the deltaMovement the engine carried into 7577.
     */
    private static void settle(JavaTickFixture f) {
        int stone = BlockIds.STONE.defaultState();
        for (int x = -2; x <= 2; x++) {
            for (int z = -8; z <= 4; z++) {
                block(f, x, FLOOR_Y + 1, z, stone);
                if (x != 0 || z >= 3) block(f, x, FLOOR_Y, z, stone);
            }
        }
        block(f, 0, FLOOR_Y - 1, 1, 0);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.pose = Pose.SWIMMING;
        f.player.xRot = 710.4462890625F;
        f.player.yRot = 52.16206741333008F;
        f.place(
                at(-388.52939577232667, -13.0, -453.9552099627502),
                new Vec3(-4.409566635920001E-4, -0.0784000015258789, 0.03477062842457731));
        f.input(keys(true, false, false, true));
    }

    private static PredictionResult move(JavaTickFixture f, Object[] m, double extraZ) {
        switch ((int) m[0]) {
            case 7577 -> f.input(keys(true, false, true, true));
            case 7582 -> f.input(keys(true, true, true, true));
            case RELEASE_TICK -> f.input(keys(true, true, false, true));
            default -> {}
        }
        f.player.xRot = (float) m[4];
        f.player.yRot = (float) m[5];
        Vec3 to = at((double) m[1], (double) m[2], (double) m[3] + extraZ);
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        var packet = new ServerboundMovePlayer(
                to.x, to.y, to.z, f.player.xRot, f.player.yRot, (boolean) m[6], false, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertNotNull(result);
        assertTrue(result != before, "the tick committed no prediction");
        return result;
    }

    private static Vec3 at(double x, double y, double z) {
        return new Vec3(x + DX, y + DY, z + DZ);
    }

    private static ServerboundPlayerInput keys(boolean forward, boolean right, boolean shift, boolean sprint) {
        return new ServerboundPlayerInput(forward, false, false, right, false, shift, sprint);
    }

    private static void block(JavaTickFixture f, int x, int y, int z, int state) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), state);
    }
}
