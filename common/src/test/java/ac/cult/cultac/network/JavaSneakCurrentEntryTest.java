package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

class JavaSneakCurrentEntryTest {
    @Test
    void releaseAfterSteppingSidewaysIntoFlow() throws Exception {
        PredictionResult result = release(0.0);
        assertTrue(exact(result), describe(result));
    }

    @Test
    void fasterThanTheStoredSpeedAndBothPushesFlags() throws Exception {
        PredictionResult result = release(0.05);
        assertFalse(exact(result), describe(result));
    }

    private static PredictionResult release(double extra) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            int water = BlockIds.WATER.defaultState();
            int flowing = DataTables.defaults().registry().with(water, "level", "1");
            for (int z = 1; z <= 4; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(8, FLOOR_Y, z), water);
                f.player.compensatedWorld.updateBlock(new BlockPos(9, FLOOR_Y, z), flowing);
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            Vec3 start = new Vec3(9.299, FLOOR_Y, 0.65);
            double hidden = 0.049;
            double along = 0.09;
            f.place(start, new Vec3(hidden, -0.0784, along));
            f.input(new ServerboundPlayerInput(false, false, false, false, false, true, false));
            Vec3 end = start.add(0, 0, along);
            PredictionResult edge = f.tick(end, true);
            assertTrue(exact(edge), describe(edge));

            // Player#maybeBackOffFromEdge kept x in deltaMovement. LivingEntity#checkFallDamage
            // adds the current before ground friction. The next Entity#baseTick adds it again.
            double drag = 0.6F * 0.91F;
            double current = 0.014;
            double held = (hidden + current) * drag + current;
            var speeds = f.player.checkManager.getSimulationProcessor().getValidPlayerStartingVels();
            if (extra == 0.0) {
                assertTrue(speeds.stream().anyMatch(v -> Math.abs(v.x - (hidden + current) * drag) < 1E-8),
                        speeds.toString());
            }
            Vec3 next = end.add(0, 0, along * drag);
            PredictionResult wade = f.tick(next, true);
            assertTrue(exact(wade), describe(wade));
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            return f.tick(next.add(held * 0.8F + current + extra, 0, along * drag * 0.8F), true);
        }
    }
}
