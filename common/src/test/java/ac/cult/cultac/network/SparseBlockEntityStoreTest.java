package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.InteractionRegistries;
import ac.cult.blocksim.engine.ShulkerAnimation;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.latency.CompensatedBlockEntities;
import org.junit.jupiter.api.Test;

class SparseBlockEntityStoreTest {

    @Test
    void settledAnimationsResumeAfterEveryWritePath() {
        var entities = new CompensatedBlockEntities(InteractionRegistries::defaults);
        var registry = DataTables.defaults().registry();
        int shulker = registry.block("minecraft:shulker_box").defaultState();
        int stone = registry.block("minecraft:stone").defaultState();
        var pos = new BlockPos(5, 70, -9);
        var other = new BlockPos(-40, 12, 3);
        entities.blockEvent(other, shulker, 1, 1);
        var expected = entities.snapshot(pos, shulker);
        for (int tick = 0; tick < 120; tick++) {
            switch (tick) {
                case 3, 60 -> {
                    entities.blockEvent(pos, shulker, 1, 1);
                    expected = ShulkerAnimation.event(expected, 1, 1);
                }
                case 30, 75 -> {
                    entities.blockEvent(pos, shulker, 1, 0);
                    expected = ShulkerAnimation.event(expected, 1, 0);
                }
                case 90 -> {
                    entities.forgetChunk(pos.getX() >> 4, pos.getZ() >> 4);
                    expected = entities.snapshot(pos, shulker);
                    entities.blockEvent(pos, shulker, 1, 1);
                    expected = ShulkerAnimation.event(expected, 1, 1);
                }
                case 100 -> {
                    entities.stateChanged(pos, shulker, stone);
                    entities.stateChanged(pos, stone, shulker);
                    expected = entities.snapshot(pos, shulker);
                    entities.blockEvent(pos, shulker, 1, 1);
                    expected = ShulkerAnimation.event(expected, 1, 1);
                }
                default -> {}
            }
            entities.tick();
            expected = ShulkerAnimation.tick(expected);
            var actual = entities.snapshot(pos, shulker);
            assertEquals(expected.data().keys(), actual.data().keys(), "tick " + tick);
            for (String key : expected.data().keys())
                assertTrue(expected.data().sameValue(key, actual.data()), "tick " + tick + " " + key);
        }
    }

}
