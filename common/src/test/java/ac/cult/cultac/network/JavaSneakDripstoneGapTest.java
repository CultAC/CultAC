package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client crouches with no movement keys on two upward pointed dripstone tips at x -143 and -142, whose
 * BlockBehaviour.OffsetType.XZ offsets leave a gap between them. Its box rests on the -143 tip; carried a little toward
 * +x, the moved box would rest on neither tip, so Player#maybeBackOffFromEdge zeroes x, while a 0.05 step reaches the
 * -142 tip and moves whole.
 */
class JavaSneakDripstoneGapTest {
    private static final double ON_TIPS = 34.6875D;
    private static final double ON_FLOOR = 35.0D;
    private static final Vec3 VELOCITY = new Vec3(0.013908387690918289D, -0.0784000015258789D, 0.007142488570593741D);
    // Recorded moves: x, z, yaw, pitch.
    private static final double[][] MOVES = {
        {-141.89427946140611D, 120.54798561139162D, -19.64092254638672D, 48.53207778930664D},
        {-141.89427946140611D, 120.55188541060414D, -18.842613220214844D, 49.06428527832031D},
    };

    @Test
    void theEdgeBetweenTheTipsHoldsX() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            settle(f, tip(), ON_TIPS);
            for (int i = 0; i < MOVES.length; i++) {
                PredictionResult r = tick(f, MOVES[i], MOVES[i][1], ON_TIPS);
                assertTrue(exact(r), "move " + i + ": " + describe(r) + " " + r.getFlags());
            }
        }
    }

    @Test
    void holdingXOnAWholeFloorStillFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            settle(f, BlockIds.STONE.defaultState(), ON_FLOOR);
            PredictionResult along = tick(f, MOVES[0], MOVES[0][1], ON_FLOOR);
            assertTrue(exact(along), describe(along));
            assertRejected(tick(f, MOVES[1], MOVES[1][1], ON_FLOOR), "InputKeys");
        }
    }

    @Test
    void holdingZBesideTheGapStillFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            settle(f, tip(), ON_TIPS);
            tick(f, MOVES[0], MOVES[0][1], ON_TIPS);
            assertRejected(tick(f, MOVES[1], MOVES[0][1], ON_TIPS), "InputKeys");
        }
    }

    private static int tip() {
        BlockRegistry registry = DataTables.defaults().registry();
        int tip = registry.with(registry.block("minecraft:pointed_dripstone").defaultState(), "thickness", "tip");
        return registry.with(tip, "vertical_direction", "up");
    }

    /**
     * A one-block-wide trench along x at z 120 with {@code support} at y 34 under x -143 and -142, and the player standing
     * at {@code y} at a fixed start position with a fixed carried velocity.
     */
    private static void settle(JavaTickFixture f, int support, double y) {
        for (int cx = -10; cx <= -8; cx++) {
            for (int cz = 6; cz <= 8; cz++) f.player.compensatedWorld.ensureValidationChunkLoaded(cx, cz);
        }
        int stone = BlockIds.STONE.defaultState();
        for (int x = -146; x <= -139; x++) {
            for (int by = 33; by <= 37; by++) {
                for (int z = 117; z <= 123; z++) {
                    boolean trench = z == 120 && (x == -143 || x == -142) && by >= 34;
                    int state = trench ? (by == 34 ? support : BlockIds.AIR.defaultState()) : stone;
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, by, z), state);
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.pose = Pose.CROUCHING;
        f.player.isSneaking = true;
        f.player.xRot = -19.64092254638672F;
        f.player.yRot = 48.53207778930664F;
        f.place(new Vec3(-141.90818784909703D, y, 120.54084312282103D), VELOCITY);
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        f.input(new ServerboundPlayerInput(false, false, false, false, false, true, false));
    }

    private static PredictionResult tick(JavaTickFixture f, double[] m, double z, double y) {
        f.player.xRot = (float) m[2];
        f.player.yRot = (float) m[3];
        return f.tick(new Vec3(m[0], y, z), true);
    }
}
