package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class JavaPistonAfterStepTest {
    private static final ServerboundPlayerInput RIGHT =
            new ServerboundPlayerInput(false, false, false, true, false, true, false);

    @Test
    void theSecondHalfOfThePushMovesThePlayerOffTheSlab() throws Exception {
        PredictionResult result = walk(0.5, 0);
        assertTrue(exact(result), describe(result));
    }

    @Test
    void aRiseAboveTheSlabFlags() throws Exception {
        PredictionResult result = walk(0.58, 0);
        assertFalse(result.isExempt() || result.getFlags().isEmpty(), describe(result));
    }

    @Test
    void movingPastThePushFlags() throws Exception {
        PredictionResult result = walk(0.5, 0.02);
        assertFalse(result.isExempt() || result.getFlags().isEmpty(), describe(result));
    }

    private static PredictionResult walk(double rise, double extra) throws Exception {
        try (var f = new JavaTickFixture()) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            var registry = DataTables.defaults().registry();
            int east = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "east");
            BlockPos base = new BlockPos(-3, FLOOR_Y + 1, 0);
            f.player.compensatedWorld.updateBlock(base, east);
            f.player.compensatedWorld.updateBlock(new BlockPos(-2, FLOOR_Y + 1, 0), BlockIds.STONE.defaultState());
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(-1, FLOOR_Y, 0), registry.block("minecraft:smooth_stone_slab").defaultState());
            for (int i = 0; i < 3; i++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);

            Vec3 at = new Vec3(0.332, FLOOR_Y, 0.95);
            f.place(at, new Vec3(0, RESTING_Y, 0));
            f.player.xRot = -60.0F;
            f.input(new ServerboundPlayerInput(false, false, false, false, false, true, false));
            assertTrue(exact(f.tick(at, true)));
            assertTrue(exact(f.tick(at, true)));
            f.input(RIGHT);
            JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.EAST.get3DDataValue(), east);
            Vec3 input = ClientMoveInput.of(f, RIGHT, 0.3F, 0.1F, -60.0F);
            at = at.add(input);
            PredictionResult first = f.tick(at, true);
            assertTrue(exact(first), describe(first));

            // Entity#collide steps onto the slab while the stone still ends at x = -0.5.
            // PistonMovingBlockEntity then carries the player 0.01 beyond its final face.
            Vec3 travel = input.scale(0.6F * 0.91F).add(input);
            double edge = at.x + travel.x - 0.6F / 2;
            assertTrue(edge < 0 && edge > -0.5);
            return f.tick(at.add(travel).add(0.01 - edge + extra, rise, 0), false);
        }
    }
}
