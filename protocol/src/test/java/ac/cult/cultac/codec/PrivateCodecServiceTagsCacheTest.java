package ac.cult.cultac.codec;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolResolutionException;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import java.lang.reflect.Field;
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
    void cacheHitMatchesFreshProjectionAndPreservesInputOrderSensitivity() {
        var service = new PrivateCodecService();
        try {
            var orderA = new LinkedHashMap<String, List<String>>();
            orderA.put("minecraft:dry_vegetation_may_place_on", List.of("minecraft:stone"));
            orderA.put("cult:marker", List.of("minecraft:dirt"));
            orderA.put("minecraft:dead_bush_may_place_on", List.of("minecraft:sand"));

            var orderB = new LinkedHashMap<String, List<String>>();
            orderB.put("minecraft:dead_bush_may_place_on", List.of("minecraft:sand"));
            orderB.put("cult:marker", List.of("minecraft:dirt"));
            orderB.put("minecraft:dry_vegetation_may_place_on", List.of("minecraft:stone"));

            var firstA = service.tags(
                    "minecraft:block",
                    orderA,
                    ProtocolVersion.V1_21_4,
                    ProtocolVersion.V1_21_5,
                    ProtocolVersion.V1_21_5);
            var secondA = service.tags(
                    "minecraft:block",
                    new LinkedHashMap<>(orderA),
                    ProtocolVersion.V1_21_4,
                    ProtocolVersion.V1_21_5,
                    ProtocolVersion.V1_21_5);
            assertSame(firstA, secondA);

            var projectedB = service.tags(
                    "minecraft:block",
                    orderB,
                    ProtocolVersion.V1_21_4,
                    ProtocolVersion.V1_21_5,
                    ProtocolVersion.V1_21_5);
            assertNotSame(firstA, projectedB);
            assertEquals(List.of("minecraft:sand"), firstA.get("minecraft:dry_vegetation_may_place_on"));
            assertEquals(List.of("minecraft:stone"), projectedB.get("minecraft:dry_vegetation_may_place_on"));
            assertEquals(
                    List.of("cult:marker", "minecraft:dry_vegetation_may_place_on"),
                    firstA.keySet().stream().limit(2).toList());
            assertEquals(
                    List.of("cult:marker", "minecraft:dry_vegetation_may_place_on"),
                    projectedB.keySet().stream().limit(2).toList());
        } finally {
            service.close();
        }
    }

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
    void lruEvictionBoundsCacheSizeAndCloseClearsEntries() throws Exception {
        var service = new PrivateCodecService();
        Field cacheField = PrivateCodecService.class.getDeclaredField("tagCache");
        cacheField.setAccessible(true);
        Map<?, ?> cache = (Map<?, ?>) cacheField.get(service);
        try {
            var oldest = Map.of("cult:tag_0", List.of("minecraft:stone"));
            var kept = Map.of("cult:tag_1", List.of("minecraft:stone"));
            var oldestResult = service.tags(
                    "minecraft:block", oldest, ProtocolVersion.V26_3, ProtocolVersion.V1_21_11, ProtocolVersion.V26_3);
            var keptResult = service.tags(
                    "minecraft:block", kept, ProtocolVersion.V26_3, ProtocolVersion.V1_21_11, ProtocolVersion.V26_3);

            for (int i = 2; i < 140; i++) {
                if (i == 100) {
                    // Touch tag_1 so tag_0 remains the least recently used entry.
                    assertSame(
                            keptResult,
                            service.tags(
                                    "minecraft:block",
                                    kept,
                                    ProtocolVersion.V26_3,
                                    ProtocolVersion.V1_21_11,
                                    ProtocolVersion.V26_3));
                }
                var input = Map.of("cult:tag_" + i, List.of("minecraft:stone"));
                var projected = service.tags(
                        "minecraft:block",
                        input,
                        ProtocolVersion.V26_3,
                        ProtocolVersion.V1_21_11,
                        ProtocolVersion.V26_3);
                assertEquals(List.of("minecraft:stone"), projected.get("cult:tag_" + i));
            }

            assertEquals(128, cache.size());
            assertSame(
                    keptResult,
                    service.tags(
                            "minecraft:block",
                            kept,
                            ProtocolVersion.V26_3,
                            ProtocolVersion.V1_21_11,
                            ProtocolVersion.V26_3));
            var reloadedOldest = service.tags(
                    "minecraft:block", oldest, ProtocolVersion.V26_3, ProtocolVersion.V1_21_11, ProtocolVersion.V26_3);
            assertNotSame(oldestResult, reloadedOldest);
            assertEquals(oldestResult, reloadedOldest);

            // Failed projections must not populate the cache or disturb existing entries.
            assertThrows(
                    ProtocolResolutionException.class,
                    () -> service.tags(
                            "minecraft:block",
                            Map.of("cult:bad", List.of("cult:does_not_exist")),
                            ProtocolVersion.V26_3,
                            ProtocolVersion.V1_21_11,
                            ProtocolVersion.V26_3));
            assertEquals(128, cache.size());
        } finally {
            service.close();
        }
        assertTrue(cache.isEmpty());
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
