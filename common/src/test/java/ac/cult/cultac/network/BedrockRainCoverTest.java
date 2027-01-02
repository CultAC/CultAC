package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

class BedrockRainCoverTest {
    private static final Vec3 FEET = new Vec3(8.5D, 64.0D, 8.5D);

    @Test
    void aRoofOverEveryColumnOfThePlayerKeepsRainOff() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        try (var services = new RecordConsumerServices();
                var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var player = fixture.player;
            var world = player.compensatedWorld;
            var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
            world.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
            world.setDimension("minecraft:overworld", dimension);
            world.ensureValidationChunkLoaded(0, 0);
            assertFalse(world.bedrockRainReaches(FEET));
            world.applyClientWeather(GameEventType.RAIN_LEVEL_CHANGE, 1.0F);
            assertTrue(world.bedrockRainReaches(FEET));

            for (String cover : new String[] {
                "stone",
                "glass",
                "oak_leaves",
                "oak_slab",
                "cut_copper_stairs",
                "nether_brick_fence",
                "oak_fence_gate",
                "cobblestone_wall",
                "white_stained_glass_pane",
                "iron_bars",
                "iron_trapdoor",
                "copper_chain",
                "hopper"
            }) {
                roof(world, cover);
                assertFalse(world.bedrockRainReaches(FEET), cover);
                assertTrue(world.bedrockRainReaches(new Vec3(8.5D, 71.0D, 8.5D)), cover);
                // The player reaches out from under the edge.
                assertTrue(world.bedrockRainReaches(new Vec3(8.8D, 64.0D, 8.5D)), cover);
            }
            for (String open : new String[] {"barrier", "oak_door", "anvil", "scaffolding", "air"}) {
                roof(world, open);
                assertTrue(world.bedrockRainReaches(FEET), open);
            }
            // The highest block of the column lets rain through, the one below it does not.
            roof(world, "barrier");
            world.applyBlockChangeRawDANGER(8, 68, 8, state("stone"));
            assertFalse(world.bedrockRainReaches(FEET));
        }
    }

    private static void roof(CompensatedWorld world, String block) {
        world.applyBlockChangeRawDANGER(8, 70, 8, state(block));
    }

    private static int state(String block) {
        return DataTables.defaults().registry().block("minecraft:" + block).defaultState();
    }
}
