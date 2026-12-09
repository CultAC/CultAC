package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaBlockEntityPass;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPassState;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ClientPistonDeltas;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.latency.ClientBlockEntityPass;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A block-entity pass replays each mover only on the actors it can reach where the earlier movers left them: movers
 * far from every actor change nothing, and a mover the starting box misses still moves an actor shoved into it.
 */
class JavaPistonPassReachTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final long GAME_TIME = 100;

    @Test
    void aMoverReachesThePlayerWhereEarlierMoversLeftIt() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 position = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(position, Vec3.ZERO);
            f.input(NONE);
            var context = f.tick(position, true).getSimulationContext();
            // The box carries the player from x 0.5 to x 3.5.
            var carry = new ClientBlockEntityPass.ShulkerBox(
                    new SimpleCollisionBox(0, FLOOR_Y, 0, 1, FLOOR_Y + 2, 1), new Vec3(3, 0, 0));
            // Its stone face retreats from x 4 to x 3.5 while moving west, reaching only the carried box (x 3.2..3.8).
            var later = new ClientBlockEntityPass.Piston(
                    new BlockPos(3, FLOOR_Y, 0), BlockIds.STONE.defaultState(), Direction.WEST, true, false, 0);
            assertFalse(later.reaches(new SimpleCollisionBox(0.2, FLOOR_Y, 0.2, 0.8, FLOOR_Y + 1.8, 0.8)));

            var missed = replay(f, context, new ClientBlockEntityPass(List.of(later), GAME_TIME), position);
            assertFalse(missed.moved());
            assertEquals(position, missed.state().position());

            var chained = replay(f, context, new ClientBlockEntityPass(List.of(carry, later), GAME_TIME), position);
            assertEquals(3.5 - (0.6F / 2 + 0.01), chained.state().position().x, 1e-9);
            assertEquals(position.z, chained.state().position().z, 1e-12);
        }
    }

    /** The local player's replay of {@code pass}, standing still at {@code position}. */
    private static JavaBlockEntityPass.Result replay(
            JavaTickFixture f, SimulationContext context, ClientBlockEntityPass pass, Vec3 position) {
        return JavaBlockEntityPass.run(f.player, context, pass, standing(position), Pose.STANDING, false, position);
    }

    private static JavaPassState standing(Vec3 position) {
        return new JavaPassState(
                position,
                Vec3.ZERO,
                true,
                new MainSupportingBlockData(new BlockPos(0, FLOOR_Y - 1, 0), true),
                null,
                0,
                ClientPistonDeltas.NONE);
    }

}
