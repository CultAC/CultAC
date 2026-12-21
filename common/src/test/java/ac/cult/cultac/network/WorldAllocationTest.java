package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.BlockPos;
import ac.cult.blocksim.engine.EntityCollisionContext;
import ac.cult.cultac.protocol.ProtocolVersion;
import java.util.List;
import org.junit.jupiter.api.Test;

class WorldAllocationTest {
    @Test
    void fixedShapeShortcutMatchesTheActualBehaviorForEveryAdmittedState() throws Exception {
        try (var services = new RecordConsumerServices();
                var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var geometry = fixture.player.compensatedWorld.geometry();
            var registry = DataTables.defaults().registry();
            var point = new BlockPos(4, 64, 4);
            var context = new EntityCollisionContext(
                    64.1, true, 3, true, false, "minecraft:powder_snow_bucket", true, false, false);
            int admitted = 0;
            for (int state = 0; state < registry.stateCount(); state++) {
                var fixed = geometry.staticCollision(state);
                if (fixed == null) continue;
                admitted++;
                assertSame(geometry.collision(state, point, context), fixed);
                assertSame(geometry.collision(state, (BlockPos) null, null), fixed);
            }
            assertTrue(admitted > 0);
            assertNotNull(
                    geometry.staticCollision(registry.block("minecraft:chest").defaultState()));
            assertNotNull(geometry.staticCollision(
                    registry.block("minecraft:oak_stairs").defaultState()));
            for (String dynamic : List.of(
                    "minecraft:scaffolding",
                    "minecraft:shulker_box",
                    "minecraft:powder_snow",
                    "minecraft:moving_piston",
                    "minecraft:bamboo")) {
                assertNull(geometry.staticCollision(registry.block(dynamic).defaultState()), dynamic);
            }
        }
    }
}
