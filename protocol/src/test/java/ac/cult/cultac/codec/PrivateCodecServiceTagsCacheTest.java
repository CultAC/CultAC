package ac.cult.cultac.codec;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PrivateCodecServiceTagsCacheTest {
    private static final List<String> STATIC_REGISTRIES =
            List.of("minecraft:block", "minecraft:item", "minecraft:fluid", "minecraft:entity_type");

    @Test
    void mutatingCallerMapOrMemberListsDoesNotCorruptCacheKeyOrResult() {
        var service = new PrivateCodecService();
        try {
            var members = new ArrayList<String>();
            members.add("minecraft:stone");
            var mutable = new LinkedHashMap<String, List<String>>();
            mutable.put("cult:custom", members);

            var initial = service.tags(
                    "minecraft:block", mutable, ProtocolVersion.V26_3, ProtocolVersion.V1_21_4, ProtocolVersion.V26_3);
            assertEquals(List.of("minecraft:stone"), initial.get("cult:custom"));

            // Mutate both the member list and the map after the call.
            members.add("minecraft:dirt");
            mutable.put("cult:extra", new LinkedList<>(List.of("minecraft:sand")));

            var unchangedLookup = Map.of("cult:custom", List.of("minecraft:stone"));
            assertSame(
                    initial,
                    service.tags(
                            "minecraft:block",
                            unchangedLookup,
                            ProtocolVersion.V26_3,
                            ProtocolVersion.V1_21_4,
                            ProtocolVersion.V26_3));
            assertEquals(List.of("minecraft:stone"), initial.get("cult:custom"));

            var mutated = service.tags(
                    "minecraft:block", mutable, ProtocolVersion.V26_3, ProtocolVersion.V1_21_4, ProtocolVersion.V26_3);
            assertNotSame(initial, mutated);
            assertEquals(List.of("minecraft:stone", "minecraft:dirt"), mutated.get("cult:custom"));
            assertEquals(List.of("minecraft:sand"), mutated.get("cult:extra"));

            // Non-RandomAccess list lookup hits the same cached entry as a RandomAccess copy.
            var randomAccessCopy = new LinkedHashMap<String, List<String>>();
            randomAccessCopy.put("cult:custom", List.of("minecraft:stone", "minecraft:dirt"));
            randomAccessCopy.put("cult:extra", List.of("minecraft:sand"));
            assertSame(
                    mutated,
                    service.tags(
                            "minecraft:block",
                            randomAccessCopy,
                            ProtocolVersion.V26_3,
                            ProtocolVersion.V1_21_4,
                            ProtocolVersion.V26_3));
        } finally {
            service.close();
        }
    }

    @Test
    void tagsEmptyMatchesFullTagProjectionAcrossAllVersionPairsAndRegistries() {
        var service = new PrivateCodecService();
        try {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> service.tagsEmpty(
                            "minecraft:worldgen/biome", Set.of(), ProtocolVersion.MODEL, ProtocolVersion.V1_21_4));
            for (var source : ProtocolVersion.values()) {
                for (var client : ProtocolVersion.values()) {
                    for (String registry : STATIC_REGISTRIES) {
                        var sourceRegistry = ModelRegistryData.load(source).registry(registry);
                        String sampleMember = sourceRegistry.name(0);

                        boolean fullEmpty = service.tags(registry, Map.of(), source, client, client)
                                .isEmpty();
                        assertEquals(
                                fullEmpty,
                                service.tagsEmpty(registry, Set.of(), source, client),
                                registry + " empty " + source + " -> " + client);

                        var customWithMember = Map.of("cult:surviving", List.of(sampleMember));
                        boolean fullCustom = service.tags(registry, customWithMember, source, client, client)
                                .isEmpty();
                        assertEquals(
                                fullCustom,
                                service.tagsEmpty(registry, customWithMember.keySet(), source, client),
                                registry + " custom " + source + " -> " + client);

                        var unnamespaced = Map.of("sword_instantly_mines", List.of(sampleMember));
                        boolean fullVanilla = service.tags(registry, unnamespaced, source, client, client)
                                .isEmpty();
                        assertEquals(
                                fullVanilla,
                                service.tagsEmpty(registry, unnamespaced.keySet(), source, client),
                                registry + " vanilla " + source + " -> " + client);
                    }
                }
            }

            // Exercise ProtocolCodecs facade directly as well.
            assertEquals(
                    ProtocolCodecs.projectTags(
                                    "minecraft:block",
                                    Map.of(),
                                    ProtocolVersion.V1_21_4,
                                    ProtocolVersion.V1_21_5,
                                    ProtocolVersion.V1_21_5)
                            .isEmpty(),
                    ProtocolCodecs.projectedTagsEmpty(
                            "minecraft:block", Set.of(), ProtocolVersion.V1_21_4, ProtocolVersion.V1_21_5));
        } finally {
            service.close();
        }
    }
}
