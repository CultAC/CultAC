package ac.cult.cultac.bedrock.bridge;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.player.BedrockBlockLayers;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import java.util.Collections;
import org.geysermc.geyser.GeyserImpl;
import org.geysermc.geyser.level.block.Blocks;
import org.geysermc.geyser.registry.BlockRegistries;
import org.geysermc.geyser.registry.java.BuiltInJavaRegistries;
import org.geysermc.geyser.registry.populator.BlockRegistryPopulator;
import org.junit.Test;

public class GeyserClientBlockStatesTest {
    private static final ac.cult.blocksim.data.BlockRegistry REGISTRY =
            DataTables.defaults().registry();

    /**
     * Geyser's own palettes: the stand-ins its oldest Bedrock version gets, and none for the newest but the blocks
     * Geyser's Java version lacks.
     */
    @Test
    public void realGeyserPalettesGiveOlderBedrockVersionsTheirStandIns() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        var geyser = mock(GeyserImpl.class, RETURNS_DEEP_STUBS);
        when(geyser.getBootstrap().getResourceOrThrow(anyString()))
                .thenAnswer(call -> GeyserImpl.class.getClassLoader().getResourceAsStream(call.getArgument(0)));
        when(geyser.getBootstrap().getResourceOrNull(anyString()))
                .thenAnswer(call -> GeyserImpl.class.getClassLoader().getResourceAsStream(call.getArgument(0)));
        var instance = GeyserImpl.class.getDeclaredField("instance");
        instance.setAccessible(true);
        Object previous = instance.get(null);
        instance.set(null, geyser);
        try {
            var blocks = BuiltInJavaRegistries.BLOCK;
            var open = blocks.getClass().getDeclaredMethod("allowUnsafeAccess");
            open.setAccessible(true);
            open.invoke(blocks);
            Blocks.AIR.javaId();
            BlockRegistryPopulator.populate(BlockRegistryPopulator.Stage.INIT_JAVA);
            BlockRegistryPopulator.populate(BlockRegistryPopulator.Stage.INIT_BEDROCK);
            var versions = BlockRegistries.BLOCKS.get();
            var newest = GeyserClientBlockStates.newest();
            // The newest Bedrock version gets every block of Geyser's own Java version as itself.
            var foreign = GeyserBlockStateMappings.tables(newest).foreignStates();
            var heldByNewest = GeyserClientBlockStates.replacements(newest);
            for (int state : heldByNewest.keySet()) {
                assertTrue(
                        REGISTRY.serialize(state),
                        foreign.get(BedrockBlockLayers.fromJava(state).primary()));
            }
            if (!foreign.isEmpty()) {
                // This Geyser speaks an older Java version: it is handed ViaBackwards' block for one added since.
                assertEquals(
                        state("minecraft:amethyst_cluster", "facing", "west"),
                        heldByNewest.get(state("minecraft:ice_crystal", "facing", "west")));
                assertEquals(
                        "minecraft:pointed_dripstone",
                        REGISTRY.block(heldByNewest.get(
                                        REGISTRY.block("minecraft:icicle").defaultState()))
                                .key());
                assertEquals(
                        REGISTRY.block("minecraft:diorite_wall").defaultState(),
                        heldByNewest.get(REGISTRY.block("minecraft:calcite_wall").defaultState()));
                assertFalse(heldByNewest.containsKey(
                        REGISTRY.block("minecraft:jukebox").defaultState()));
            }
            var oldest = versions.get(Collections.min(versions.keySet()));
            var replacements = GeyserClientBlockStates.replacements(oldest);

            assertEquals(
                    state("minecraft:andesite_slab", "type", "top"),
                    replacements.get(state("minecraft:gray_wool_slab", "type", "top")));
            assertEquals(
                    REGISTRY.block("minecraft:yellow_carpet").defaultState(),
                    replacements.get(REGISTRY.block("minecraft:straw_bed").defaultState()));
            int stairs = REGISTRY.with(state("minecraft:white_concrete_stairs", "facing", "east"), "half", "top");
            int standIn = replacements.get(stairs);
            assertEquals(
                    "minecraft:smooth_quartz_stairs", REGISTRY.block(standIn).key());
            assertEquals("east", REGISTRY.value(standIn, "facing"));
            assertEquals("top", REGISTRY.value(standIn, "half"));
            replacements.forEach((state, replacement) -> {
                assertNotEquals(REGISTRY.blockIndex(state), REGISTRY.blockIndex(replacement));
                assertFalse("a stand-in is held as itself", replacements.containsKey((int) replacement));
            });
        } finally {
            instance.set(null, previous);
        }
    }

    private static int state(String block, String property, String value) {
        return REGISTRY.with(REGISTRY.block(block).defaultState(), property, value);
    }
}
