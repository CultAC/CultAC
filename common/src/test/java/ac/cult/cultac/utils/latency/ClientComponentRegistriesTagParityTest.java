package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.environment.ClientWorldDefaults;
import ac.cult.cultac.network.packet.RegistryTags;
import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ClientComponentRegistriesTagParityTest {
    private static final List<String> STATIC_REGISTRIES =
            List.of("minecraft:block", "minecraft:item", "minecraft:fluid", "minecraft:entity_type");

    @Test
    void modelInitialNamesExistInModelRegistryData() {
        var defaults = ClientWorldDefaults.defaults();
        var model = ModelRegistryData.load(ProtocolVersion.MODEL);
        for (String registry : STATIC_REGISTRIES) {
            var names = defaults.initialNames(registry);
            var table = model.registry(registry);
            assertFalse(names.isEmpty(), registry);
            for (String name : names) {
                assertTrue(table.id(name) >= 0, registry + " missing " + name);
            }
        }
    }

    @Test
    void projectedPayloadIsEmptyMatchesFullProjectionAcrossVersionsAndPayloads() {
        var defaults = ClientWorldDefaults.defaults();
        var defaultPayloads = new LinkedHashMap<String, RegistryTags.Payload>();
        var singleRemovedOrRenamed = new LinkedHashMap<String, List<RegistryTags.Payload>>();

        for (String registry : STATIC_REGISTRIES) {
            String prefix = registry.substring("minecraft:".length()) + ":";
            var initialNames = defaults.initialNames(registry);
            var nameToId = new LinkedHashMap<String, Integer>();
            for (int i = 0; i < initialNames.size(); i++) nameToId.put(initialNames.get(i), i);

            var allEntries = new LinkedHashMap<String, List<Integer>>();
            var singles = new ArrayList<RegistryTags.Payload>();
            for (var entry : DataTables.defaults().tags().entrySet()) {
                if (!entry.getKey().startsWith(prefix)) continue;
                String tagName = entry.getKey().substring(prefix.length());
                var ids = new ArrayList<Integer>();
                for (String member : entry.getValue()) {
                    Integer id = nameToId.get(member);
                    if (id != null) ids.add(id);
                }
                allEntries.put(tagName, ids);
                singles.add(new RegistryTags.Payload(Map.of(tagName, ids)));
            }
            defaultPayloads.put(registry, new RegistryTags.Payload(allEntries));
            singleRemovedOrRenamed.put(registry, singles);
        }

        for (var client : ProtocolVersion.values()) {
            for (String registry : STATIC_REGISTRIES) {
                // Empty payload
                assertEquals(
                        referenceProjectedIsEmpty(registry, RegistryTags.Payload.EMPTY, ProtocolVersion.MODEL, client),
                        ClientComponentRegistries.projectedPayloadIsEmpty(
                                registry, RegistryTags.Payload.EMPTY, ProtocolVersion.MODEL, client),
                        registry + " empty -> " + client);

                // Null payload (falls back to default tags)
                assertEquals(
                        referenceProjectedIsEmpty(registry, null, ProtocolVersion.MODEL, client),
                        ClientComponentRegistries.projectedPayloadIsEmpty(
                                registry, null, ProtocolVersion.MODEL, client),
                        registry + " null -> " + client);

                // Full default payload
                var full = defaultPayloads.get(registry);
                assertEquals(
                        referenceProjectedIsEmpty(registry, full, ProtocolVersion.MODEL, client),
                        ClientComponentRegistries.projectedPayloadIsEmpty(
                                registry, full, ProtocolVersion.MODEL, client),
                        registry + " full -> " + client);

                // Out-of-range member IDs (filtered out during export)
                var outOfRange = new RegistryTags.Payload(Map.of("cult:oob", List.of(-1, 999_999)));
                assertEquals(
                        referenceProjectedIsEmpty(registry, outOfRange, ProtocolVersion.MODEL, client),
                        ClientComponentRegistries.projectedPayloadIsEmpty(
                                registry, outOfRange, ProtocolVersion.MODEL, client),
                        registry + " oob -> " + client);

                // Every individual default tag (catches any tag removed by Via on downgrade/upgrade)
                for (var single : singleRemovedOrRenamed.get(registry)) {
                    assertEquals(
                            referenceProjectedIsEmpty(registry, single, ProtocolVersion.MODEL, client),
                            ClientComponentRegistries.projectedPayloadIsEmpty(
                                    registry, single, ProtocolVersion.MODEL, client),
                            registry + " single " + single.entries().keySet() + " -> " + client);
                }
            }

            // Non-static registry
            assertTrue(ClientComponentRegistries.projectedPayloadIsEmpty(
                    "minecraft:worldgen/biome", RegistryTags.Payload.EMPTY, ProtocolVersion.MODEL, client));
            assertFalse(ClientComponentRegistries.projectedPayloadIsEmpty(
                    "minecraft:worldgen/biome",
                    new RegistryTags.Payload(Map.of("test:biome", List.of())),
                    ProtocolVersion.MODEL,
                    client));
        }

        // Non-MODEL source pairs (e.g. upgrade 1.21.4 -> 1.21.5 adds tags to empty payload)
        for (var source : List.of(ProtocolVersion.V1_21_4, ProtocolVersion.V1_21_5, ProtocolVersion.V1_21_11)) {
            for (var client : List.of(ProtocolVersion.V1_21_4, ProtocolVersion.V1_21_5, ProtocolVersion.V1_21_11)) {
                for (String registry : STATIC_REGISTRIES) {
                    assertEquals(
                            referenceProjectedIsEmpty(registry, RegistryTags.Payload.EMPTY, source, client),
                            ClientComponentRegistries.projectedPayloadIsEmpty(
                                    registry, RegistryTags.Payload.EMPTY, source, client),
                            registry + " empty " + source + " -> " + client);
                    var simple = new RegistryTags.Payload(Map.of("cult:one", List.of(0)));
                    assertEquals(
                            referenceProjectedIsEmpty(registry, simple, source, client),
                            ClientComponentRegistries.projectedPayloadIsEmpty(registry, simple, source, client),
                            registry + " simple " + source + " -> " + client);
                }
            }
        }
    }

    private static boolean referenceProjectedIsEmpty(
            String registry, RegistryTags.Payload payload, ProtocolVersion source, ProtocolVersion client) {
        Map<String, List<String>> named;
        if (payload == null) {
            String prefix = registry.substring("minecraft:".length()) + ":";
            var map = new LinkedHashMap<String, List<String>>();
            DataTables.defaults().tags().forEach((key, members) -> {
                if (key.startsWith(prefix)) map.put(key.substring(prefix.length()), List.copyOf(members));
            });
            named = map;
        } else {
            var names = ClientWorldDefaults.defaults().initialNames(registry);
            var map = new LinkedHashMap<String, List<String>>();
            payload.entries()
                    .forEach((name, ids) -> map.put(
                            name,
                            ids.stream()
                                    .filter(id -> id >= 0 && id < names.size())
                                    .map(names::get)
                                    .toList()));
            named = map;
        }
        return ProtocolCodecs.projectTags(registry, named, source, client, client)
                .isEmpty();
    }
}
