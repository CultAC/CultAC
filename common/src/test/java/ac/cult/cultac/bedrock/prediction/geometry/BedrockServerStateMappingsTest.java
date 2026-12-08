package ac.cult.cultac.bedrock.prediction.geometry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.protocol.ProtocolVersion;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The bundled Bedrock collision catalog indexes the model's block states, the blocks 26.4 added among them. */
class BedrockServerStateMappingsTest {
    @Test
    void theCatalogHoldsEveryModelStateUnderItsOwnId() {
        OfflineCultTestBootstrap.installConfig();
        var catalog = BedrockCollisionOverrideCatalog.bundled();
        assertEquals(ProtocolVersion.MODEL, ProtocolVersion.of(catalog.javaProtocol()));
        var registry = DataTables.defaults().registry();
        assertEquals(registry.stateCount(), catalog.javaStateCount());
        int[] toCatalog = BedrockServerStateMappings.create(
                ProtocolVersion.MODEL.protocol(),
                registry.stateCount(),
                catalog.javaProtocol(),
                catalog.javaStateCount());
        for (int state = 0; state < toCatalog.length; state++) assertEquals(state, toCatalog[state]);

        // A wall 26.4 added has a Bedrock wall's boxes, state for state, where they differ from Java's.
        var oldWall = registry.block("minecraft:diorite_wall");
        int differing = 0;
        for (String added : List.of("minecraft:calcite_wall", "minecraft:snow_brick_wall")) {
            var wall = registry.block(added);
            assertEquals(oldWall.stateCount(), wall.stateCount());
            for (int index = 0; index < wall.stateCount(); index++) {
                var boxes = catalog.override(wall.firstState() + index);
                assertEquals(
                        catalog.override(oldWall.firstState() + index),
                        boxes,
                        registry.serialize(wall.firstState() + index));
                if (boxes.isPresent()) differing++;
            }
        }
        assertEquals(2 * 306, differing);
        int lonePost = registry.with(registry.block("minecraft:calcite_wall").defaultState(), "up", "false");
        assertEquals(
                List.of(new BlockAabb(0.25, 0.0, 0.25, 0.75, 1.5, 0.75)),
                catalog.override(lonePost).orElseThrow().boxes());
        // An ice crystal, an icicle and brittle ice have their Java shapes on Bedrock, so no entry.
        for (String block : List.of("minecraft:ice_crystal", "minecraft:icicle", "minecraft:brittle_ice")) {
            var states = registry.block(block);
            for (int state = states.firstState(); state < states.firstState() + states.stateCount(); state++) {
                assertTrue(catalog.override(state).isEmpty(), registry.serialize(state));
            }
        }
    }

    @Test
    void aHostWithoutViaVersionTranslatesNothing() {
        OfflineCultTestBootstrap.installConfig();
        assertFalse(BedrockServerStateMappings.hostTranslates(
                ProtocolVersion.MODEL.protocol(), ProtocolVersion.V26_3.protocol()));
    }
}
