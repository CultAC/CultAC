package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import org.junit.jupiter.api.Test;

/**
 * A client sneaks along the edge of a hole whose cobweb ends level with the floor. Entity#checkInsideBlocks finds the
 * cobweb after a move and Entity#move applies its multiplier to the next one, so a contact the engine cannot decide says
 * nothing about the back-off of the tick that makes it.
 */
class JavaSneakEdgeCobwebTest {
    /** Turns the diagonal input 38 degrees from the edge, which hides the rest of it. */
    private static final float YAW = 7.0F;

    /** The next move along the edge brings the box over the cobweb, which starts at z = 1. */
    private static final double BESIDE_Z = 0.69;

    @Test
    void theInputTheEdgeHidesBesideACobwebIsExact() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_2, ClientVersion.V_26_2)) {
            SneakEdgeClient client = heldBesideTheCobweb(f);
            PredictionResult result = client.tick(SneakEdgeClient.SNEAK_ALONG_EDGE);
            assertTrue(exact(result), describe(result));
        }
    }

    @Test
    void aMovePastTheSlowedInputIsFlagged() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_2, ClientVersion.V_26_2)) {
            SneakEdgeClient client = heldBesideTheCobweb(f);
            PredictionResult result = client.tick(SneakEdgeClient.SNEAK_ALONG_EDGE, true, 0.0, 0.005);
            assertFlagged(result);
        }
    }

    private static SneakEdgeClient heldBesideTheCobweb(JavaTickFixture f) throws Exception {
        for (int z = 1; z <= 8; z++) {
            f.player.compensatedWorld.updateBlock(new BlockPos(9, FLOOR_Y - 1, z), BlockIds.COBWEB.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = YAW;
        SneakEdgeClient client = new SneakEdgeClient(f, SneakEdgeClient.EDGE_X, BESIDE_Z);
        client.tick(SneakEdgeClient.SNEAK, true, 0.0);
        for (int tick = 0; tick < 6; tick++) {
            PredictionResult result = client.tick(SneakEdgeClient.SNEAK_TOWARD_EDGE);
            assertTrue(exact(result), "held tick " + tick + " " + describe(result));
        }
        return client;
    }

    private static void assertFlagged(PredictionResult result) {
        assertFalse(result.isExempt(), describe(result));
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }
}
