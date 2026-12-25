package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A 1.21.11 client digs the block on an up piston, which extends before the server acknowledges the dig.
 * PistonBaseBlock#triggerEvent writes the moving head over the predicted air, and ClientLevel#syncBlockState then puts
 * back the air the server verified at that block, which removes the head with its PistonMovingBlockEntity. No head
 * shoves the client that stands on the piston's edge. Without the acknowledgement the head lifts it.
 */
class JavaPistonOverPredictionTest {
    private static final int SEQUENCE = 7;
    private static final BlockPos BASE = new BlockPos(0, FLOOR_Y - 1, 0);
    private static final BlockPos HEAD = BASE.above();
    private static final double FALL = -0.08 * (double) 0.98F;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theAcknowledgementAfterTheEventRemovesTheMovingHead(boolean acknowledged) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var world = f.player.compensatedWorld;
            var registry = DataTables.defaults().registry();
            int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "up");
            world.updateBlock(BASE, piston);
            world.updateBlock(HEAD, BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);
            Vec3 beside = new Vec3(2.5, FLOOR_Y, 0.5);
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            f.place(beside, new Vec3(0, FALL, 0));

            world.startPredicting();
            world.updateBlock(HEAD, BlockIds.AIR.defaultState());
            world.stopPredicting(SEQUENCE);
            world.updateBlock(HEAD, BlockIds.AIR.defaultState());
            JavaPistonSlimeLaunchTest.blockEvent(f, BASE, 0, Direction.UP.get3DDataValue(), piston);
            assertTrue(
                    BlockIds.is(world.getBlockStateIdAt(HEAD), BlockIds.MOVING_PISTON),
                    "the event did not write the moving head");
            if (acknowledged) {
                world.handlePredictionConfirmation(SEQUENCE);
                f.pongThrough(f.player.lastTransactionSent.get());
                assertEquals(BlockIds.AIR.defaultState(), world.getBlockStateIdAt(HEAD));
            }

            // On the floor beside the piston, the box 0.1 over it.
            Vec3 edge = new Vec3(1.2, FLOOR_Y, 0.5);
            f.place(edge, new Vec3(0, FALL, 0));
            PredictionResult stood = f.tick(edge, true);
            assertTrue(exact(stood), "stood " + describe(stood));
            // The head lifts it by 0.51, and the fall ends on the head halfway out.
            PredictionResult next = f.tick(acknowledged ? edge : edge.add(0, 0.5, 0), true);
            assertTrue(exact(next), "next " + describe(next));
            assertEquals(
                    acknowledged,
                    next.getSimulationContext()
                            .getWorldData()
                            .getPistonPushes()
                            .getPistonPush()
                            .isEmpty(),
                    "shoved by the head");
        }
    }
}
