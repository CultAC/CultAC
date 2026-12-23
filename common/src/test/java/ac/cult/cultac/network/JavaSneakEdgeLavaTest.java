package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A 26.2 client standing in lava beside a wall presses shift in the tick the block under it goes. Entity#onGround still
 * makes Player#maybeBackOffFromEdge hold its z, and LivingEntity#travelInLava halves the whole deltaMovement for the next
 * tick, which falls past the edge and moves with it. The moves are a capture's, translated onto the fixture floor.
 */
class JavaSneakEdgeLavaTest {
    private ServerboundPlayerInput held = new ServerboundPlayerInput(false, true, false, true, false, true, true);
    private static final double[][] MOVES = {
        {547.6835734568323, 0.0, 132.6942566420757, 1894.5037},
        {547.6999999880791, -0.02, 132.6942566420757, 1894.0312},
        {547.6999999880791, -0.05, 132.67530934017245, 1893.1179},
        {547.6999999880791, -0.085, 132.66016267912363, 1891.9841},
    };

    @Test
    void theVelocityTheEdgeHidesInLavaMovesTheNextTick() throws Exception {
        try (var f = standing()) {
            for (int tick = 0; tick < MOVES.length; tick++) {
                PredictionResult last = move(f, tick, 0.0);
                if (tick == 1) assertTrue(carries(f, 2), "the z the edge hid");
                assertTrue(exact(last), "tick " + tick + " " + describe(last));
            }
        }
    }

    @Test
    void aMovePastTheHiddenVelocityIsFlagged() throws Exception {
        try (var f = standing()) {
            assertTrue(exact(move(f, 0, 0.0)));
            assertTrue(exact(move(f, 1, 0.0)));
            PredictionResult past = move(f, 2, 0.005);
            assertFlagged(past);
        }
    }

    enum Lava {
        STILL,
        FLOWING,
        JUMP_KEY
    }

    /** A current moves the player before the travel, and the jump key adds LivingEntity#jumpInLiquid. */
    @ParameterizedTest
    @EnumSource(Lava.class)
    void onlyStillLavaWithoutTheJumpKeyCarriesTheHeldVelocity(Lava lava) throws Exception {
        try (var f = standing()) {
            move(f, 0, 0.0);
            if (lava == Lava.FLOWING) {
                BlockRegistry registry = DataTables.defaults().registry();
                int flowing = registry.with(registry.block("minecraft:lava").defaultState(), "level", "3");
                f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), flowing);
            }
            if (lava == Lava.JUMP_KEY) held = new ServerboundPlayerInput(false, true, false, true, true, true, true);
            assertEquals(lava == Lava.STILL, move(f, 1, 0.0).isSneakEdgeCarried());
        }
    }

    /**
     * Whether the next tick may start from the velocity that, with one crouching input of the keys, gives the capture's z
     * of {@code tick}.
     */
    private boolean carries(JavaTickFixture f, int tick) {
        double input = ClientMoveInput.of(f, held, 0.3F, 0.02F, (float) MOVES[tick][3]).z;
        double z = MOVES[tick][2] - MOVES[tick - 1][2] - input;
        return f.player.checkManager.getSimulationProcessor().getValidPlayerStartingVels().stream()
                .anyMatch(next -> Math.abs(next.z - z) < 1.0E-7);
    }

    private PredictionResult move(JavaTickFixture f, int tick, double past) {
        if (tick == 1) {
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y - 1, 0), BlockIds.LAVA.defaultState());
            for (int i = 0; i < 3; i++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.input(held);
        }
        double[] move = MOVES[tick];
        f.player.xRot = (float) move[3];
        return f.tick(recorded(move[0], move[1], move[2] - past), tick == 0);
    }

    private static JavaTickFixture standing() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.V26_2, ClientVersion.V_26_2);
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                for (int y = FLOOR_Y - 3; y <= FLOOR_Y + 2; y++) {
                    boolean floor = x == 0 && z == 0 && y == FLOOR_Y - 1;
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, y, z),
                            (x == 1 || floor ? BlockIds.STONE : BlockIds.LAVA).defaultState());
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = 1894.9131F;
        f.player.yRot = 90.0F;
        // LivingEntity#travelInLava halves x and z and adds a quarter of gravity.
        f.place(
                recorded(547.6558421214007, 0.0, 132.72161012043202),
                new Vec3(0.025046933569456087 * 0.5, -0.02, -0.028728454253922564 * 0.5));
        f.input(new ServerboundPlayerInput(false, true, false, true, false, false, true));
        return f;
    }

    private static Vec3 recorded(double x, double y, double z) {
        return new Vec3(x - 547.0, FLOOR_Y + y, z - 132.0);
    }

    private static void assertFlagged(PredictionResult result) {
        assertFalse(result.isExempt(), describe(result));
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }
}
