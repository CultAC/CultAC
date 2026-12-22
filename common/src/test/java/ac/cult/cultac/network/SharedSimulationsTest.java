package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.packet.RegistryData;
import ac.cult.cultac.network.packet.RegistryTags;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.WireValueDecoder.RegistryEntry;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.latency.ClientComponentRegistries.SimulationActions;
import ac.cult.cultac.utils.latency.ClientWorldRegistries;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Connections share a simulator exactly when everything it is built from was received alike. */
class SharedSimulationsTest {
    private static final String BIOMES = "minecraft:worldgen/biome";
    private static final List<String> BIOME_ORDER = List.of("minecraft:plains", "minecraft:desert");
    private static final byte[] INSTRUMENT = {10, 0, 0};

    @Test
    void equalContentSharesOneSimulator() {
        var first = actions(received(BIOME_ORDER, tags("test:a", "test:b"), INSTRUMENT), Set.of("minecraft:vanilla"));
        var second = actions(
                received(BIOME_ORDER, tags("test:a", "test:b"), INSTRUMENT.clone()), Set.of("minecraft:vanilla"));
        assertSame(first.tags(), second.tags());
        assertSame(first.registries().interactions(), second.registries().interactions());
        assertSame(first.simulator(), second.simulator());
    }

    @Test
    void anyDifferenceInTheContentBuildsItsOwn() {
        var tags = tags("test:a", "test:b");
        var first = actions(received(BIOME_ORDER, tags, INSTRUMENT), Set.of("minecraft:vanilla"));
        assertEquals(Set.of("minecraft:plains"), biome(first));

        var reorderedBiomes = actions(received(BIOME_ORDER.reversed(), tags, INSTRUMENT), Set.of("minecraft:vanilla"));
        assertEquals(Set.of("minecraft:desert"), biome(reorderedBiomes));
        assertNotSame(first.simulator(), reorderedBiomes.simulator());

        // The entry order decides which tag wins a rename collision.
        var reorderedTags =
                actions(received(BIOME_ORDER, tags("test:b", "test:a"), INSTRUMENT), Set.of("minecraft:vanilla"));
        assertNotSame(first.tags(), reorderedTags.tags());

        var otherDefinition = actions(received(BIOME_ORDER, tags, null), Set.of("minecraft:vanilla"));
        assertSame(first.tags(), otherDefinition.tags());
        assertNotSame(first.registries().interactions(), otherDefinition.registries().interactions());
        assertNotSame(first.simulator(), otherDefinition.simulator());

        assertNotSame(first.simulator(), actions(received(BIOME_ORDER, tags, INSTRUMENT), Set.of()).simulator());

        // An empty payload clears the registry's memberships; one never received keeps the defaults.
        var cleared = received(BIOME_ORDER, tags, INSTRUMENT);
        cleared.appendTags(new RegistryTags(Map.of("minecraft:fluid", RegistryTags.Payload.EMPTY)));
        var clearedFluids = actions(cleared, Set.of("minecraft:vanilla"));
        assertEquals(Set.of(), clearedFluids.tags().tags().get("fluid:minecraft:water"));
        assertFalse(first.tags().tags().containsKey("fluid:minecraft:water"));
    }

    private static Set<String> biome(SimulationActions actions) {
        return actions.tags().tags().get("worldgen/biome:test:received");
    }

    private static SimulationActions actions(ClientComponentRegistries state, Set<String> features) {
        return state.blockSimulatorActions(
                ProtocolVersion.MODEL, ProtocolVersion.MODEL, features, DataTables.defaults());
    }

    private static Map<String, List<Integer>> tags(String... names) {
        var tags = new LinkedHashMap<String, List<Integer>>();
        for (String name : names) tags.put(name, List.of(1));
        return tags;
    }

    private static ClientComponentRegistries received(
            List<String> biomes, Map<String, List<Integer>> blocks, byte[] instrument) {
        var state = new ClientComponentRegistries();
        state.beginConfiguration();
        state.appendConfigurationRegistryData(new RegistryData(
                BIOMES, biomes.stream().map(name -> new RegistryEntry(name, null)).toList()));
        state.appendConfigurationRegistryData(new RegistryData(
                "minecraft:instrument", List.of(new RegistryEntry("test:instrument", instrument))));
        state.publish(
                state.stageConfiguration(ProtocolVersion.MODEL, ProtocolVersion.MODEL, ProtocolVersion.MODEL, null),
                ProtocolVersion.MODEL);
        // The world registries of a connection exist before its tags name their entries.
        state.worldRegistries(ClientWorldRegistries::modelDefaults);
        var payloads = new LinkedHashMap<String, RegistryTags.Payload>();
        payloads.put(BIOMES, new RegistryTags.Payload(Map.of("test:received", List.of(0))));
        payloads.put("minecraft:block", new RegistryTags.Payload(blocks));
        state.appendTags(new RegistryTags(payloads));
        return state;
    }
}
