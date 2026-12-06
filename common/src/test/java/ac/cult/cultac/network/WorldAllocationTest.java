package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import java.util.List;
import org.junit.jupiter.api.Test;

class WorldAllocationTest {
    @Test
    void fixedShapeShortcutMatchesTheActualBehaviorForEveryAdmittedState() throws Exception {
        try (var services = new RecordConsumerServices();
                var fixture = new RecordReceiveFixture(ProtocolVersion.V26_3)) {
            var geometry = fixture.player.compensatedWorld.geometry();
            var registry = ac.cult.blocksim.data.DataTables.defaults().registry();
            var point = new ac.cult.blocksim.engine.BlockPos(4, 64, 4);
            var context = new ac.cult.blocksim.engine.EntityCollisionContext(
                    64.1, true, 3, true, false, "minecraft:powder_snow_bucket", true, false, false);
            int admitted = 0;
            for (int state = 0; state < registry.stateCount(); state++) {
                var fixed = geometry.staticCollision(state);
                if (fixed == null) continue;
                admitted++;
                assertSame(geometry.collision(state, point, context), fixed);
                assertSame(geometry.collision(state, (ac.cult.blocksim.engine.BlockPos) null, null), fixed);
            }
            assertTrue(admitted > 0);
            assertNotNull(
                    geometry.staticCollision(registry.block("minecraft:chest").defaultState()));
            assertNotNull(geometry.staticCollision(
                    registry.block("minecraft:oak_stairs").defaultState()));
            for (String dynamic : java.util.List.of(
                    "minecraft:scaffolding",
                    "minecraft:shulker_box",
                    "minecraft:powder_snow",
                    "minecraft:moving_piston",
                    "minecraft:bamboo")) {
                assertNull(geometry.staticCollision(registry.block(dynamic).defaultState()), dynamic);
            }
        }
    }

    private static Object field(CompensatedWorld world, String name) throws Exception {
        var field = CompensatedWorld.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(world);
    }

    private static void invoke(CompensatedWorld world, String name) throws Exception {
        var method = CompensatedWorld.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(world);
    }
}
