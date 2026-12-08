package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPredictionCarry;
import ac.cult.cultac.events.packets.worldreader.PacketWorldReaderTwentySix;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockEvent;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * From 26.4 Entity#checkInsideBlocks notes each fluid the moving box meets (EntityFluidInteraction's
 * touchedWhileMoving), and a water noted there holds the fall distance at zero in every later block pass until the
 * next Entity#baseTick's fluid update clears it. PistonMovingBlockEntity#moveEntityByPiston runs such a pass of its
 * own, after the travel of the same tick.
 */
class JavaFallDistanceSweptWaterTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final BlockPos WATER = new BlockPos(1, 70, 0);
    private static final BlockPos PISTON = new BlockPos(2, 73, 0);
    private static final Vec3 START = new Vec3(0.4, 70.8, 0.5);
    private static final double ACROSS = 2.2;

    /**
     * The travel carries the player across the water's block, from beside it to beside it, and ends with the player's
     * head 0.1 into the space the piston's head then takes: the piston moves the player that 0.1 and 0.01 more, down.
     * The player stands in no water before or after, so only the water its travel met keeps the distance at zero.
     */
    @ParameterizedTest(name = "water on the way {0}")
    @ValueSource(booleans = {true, false})
    void aPistonMoveAfterATravelThatMetWaterKeepsTheDistanceAtZero(boolean water) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_4)) {
            int piston = REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "down");
            f.player.compensatedWorld.updateBlock(PISTON, piston);
            if (water) f.player.compensatedWorld.updateBlock(WATER, BlockIds.WATER.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.place(START, new Vec3(ACROSS, 0, 0));
            f.input(NONE);
            extend(f, piston);

            double pushed = START.y + (double) 1.8F - (PISTON.y() - 0.5) + 0.01;
            PredictionResult result = f.tick(new Vec3(START.x + ACROSS, START.y - pushed, START.z), false);
            assertTrue(exact(result), describe(result));

            var carry = (JavaPredictionCarry)
                    f.player.checkManager.getSimulationProcessor().getCurrentPredictionCarry();
            assertFalse(carry.states().isEmpty());
            for (var state : carry.states()) {
                assertEquals(water ? 0.0 : pushed, state.fallDistance(), 1.0E-9);
                assertEquals(water, state.sweptWater());
            }
        }
    }

    private static void extend(JavaTickFixture f, int state) {
        var packet = new ClientboundBlockEvent(PISTON, 0, 0, REGISTRY.blockIndex(state));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.BLOCK_EVENT, packet, false);
        new PacketWorldReaderTwentySix().handleBlockEvent(f.player, event, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
