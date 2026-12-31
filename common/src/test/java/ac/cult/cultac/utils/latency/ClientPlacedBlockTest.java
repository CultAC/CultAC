package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ClientPlacedBlockTest {
    private static final Map<String, Object> TAG =
            Map.of("custom_data", Map.of("Values", Map.of("network:id", "a", "tier", 3, "glows", true)));

    @Test
    void anItemMatchesOnEveryListedValueAndMayHoldMore() {
        var entries = read(Map.of("item", "bedrock", "components", TAG, "placed-as", "oak_log[axis=x]"));
        int log = DataTables.defaults()
                .registry()
                .with(
                        DataTables.defaults()
                                .registry()
                                .block("minecraft:oak_log")
                                .defaultState(),
                        "axis",
                        "x");
        assertEquals(log, stateOf(entries, "{Values:{\"network:id\":\"a\",tier:3,glows:1b,more:1},other:2}"));
        assertEquals(ClientPlacedBlock.NONE, stateOf(entries, "{Values:{\"network:id\":\"b\",tier:3,glows:1b}}"));
        assertEquals(ClientPlacedBlock.NONE, stateOf(entries, "{Values:{\"network:id\":\"a\",tier:4,glows:1b}}"));
        assertEquals(ClientPlacedBlock.NONE, stateOf(entries, "{Values:{\"network:id\":\"a\",tier:3,glows:0b}}"));
        assertEquals(ClientPlacedBlock.NONE, stateOf(entries, "{\"network:id\":\"a\",tier:3,glows:1b}"));
        assertEquals(
                ClientPlacedBlock.NONE,
                ClientPlacedBlock.stateOf(entries, OfflineCultTestBootstrap.item("minecraft:bedrock")));
        var stone = OfflineCultTestBootstrap.item("minecraft:stone");
        stone.setComponent(
                "minecraft:custom_data", CanonicalSnbt.parse("{Values:{\"network:id\":\"a\",tier:3,glows:1b}}"));
        assertEquals(ClientPlacedBlock.NONE, ClientPlacedBlock.stateOf(entries, stone));
    }

    @Test
    void anUnusableEntryIsLeftOutWithAWarning() {
        var warnings = new ArrayList<String>();
        var entries = ClientPlacedBlock.read(
                List.of(
                        "bedrock",
                        Map.of("item", "bedrock"),
                        Map.of("placed-as", "stone"),
                        Map.of("item", "no_such_item", "placed-as", "stone"),
                        Map.of("item", "bedrock", "placed-as", "no_such_block"),
                        Map.of("item", "bedrock", "placed-as", "oak_log[axis=maybe]"),
                        Map.of("item", "bedrock", "placed-as", "oak_log[side=true]"),
                        Map.of("item", "bedrock", "placed-as", "oak_log[axis=x"),
                        Map.of("item", "bedrock", "placed-as", "stone", "components", "custom_data"),
                        Map.of("item", "bedrock", "placed-as", "stone")),
                warnings::add);
        assertEquals(1, entries.size());
        assertEquals(9, warnings.size(), warnings.toString());
        assertTrue(ClientPlacedBlock.read(null, warnings::add).isEmpty());
        assertEquals(9, warnings.size());
    }

    /** Read without its components, each of these would match every item of its id. */
    @Test
    void anEntryWithAMistypedOrEmptySectionIsLeftOut() {
        Map<String, Object> mistyped = Map.of("item", "bedrock", "placed-as", "stone", "component", TAG);
        for (Map<String, Object> entry : List.of(
                mistyped,
                withComponents(null),
                withComponents(Map.of()),
                withComponents(Map.of("custom_data", Map.of())),
                withComponents(Collections.singletonMap("custom_data", null)),
                withComponents(Map.of("custom_data", Collections.singletonMap("Values", null))),
                withComponents(Map.of("custom_data", Map.of("Values", Collections.singletonList(null)))))) {
            var warnings = new ArrayList<String>();
            assertTrue(ClientPlacedBlock.read(List.of(entry), warnings::add).isEmpty(), entry.toString());
            assertEquals(1, warnings.size(), entry.toString());
        }
    }

    private static Map<String, Object> withComponents(Object components) {
        Map<String, Object> entry = new HashMap<>(Map.of("item", "bedrock", "placed-as", "stone"));
        entry.put("components", components);
        return entry;
    }

    private static List<ClientPlacedBlock> read(Map<String, Object> entry) {
        return ClientPlacedBlock.read(List.of(entry), warning -> {
            throw new AssertionError(warning);
        });
    }

    private static int stateOf(List<ClientPlacedBlock> entries, String customData) {
        SimItemStack item = OfflineCultTestBootstrap.item("minecraft:bedrock");
        item.setComponent("minecraft:custom_data", CanonicalSnbt.parse(customData));
        return ClientPlacedBlock.stateOf(entries, item);
    }
}
