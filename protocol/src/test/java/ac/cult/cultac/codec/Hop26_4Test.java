package ac.cult.cultac.codec;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.IdTable;
import ac.cult.cultac.protocol.data.ModelIdMappings;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Registry IDs and tags across the hop between 26.3 and 26.4, in both directions. */
class Hop26_4Test {
    private static final ProtocolVersion OLDER = ProtocolVersion.V26_3, NEWER = ProtocolVersion.V26_4;
    private static final List<String> REGISTRIES =
            List.of("minecraft:block", "minecraft:item", "minecraft:entity_type", "minecraft:sound_event");
    private static PrivateCodecService decoder;

    @BeforeAll
    static void open() {
        decoder = new PrivateCodecService();
    }

    @AfterAll
    static void close() {
        if (decoder != null) decoder.close();
    }

    private static IntUnaryOperator ids(ModelIdMappings mappings, String registry) {
        return switch (registry) {
            case "minecraft:block" -> mappings::block;
            case "minecraft:item" -> mappings::item;
            case "minecraft:entity_type" -> mappings::entity;
            default -> mappings::sound;
        };
    }

    @Test
    void theViaVersionResolvesByBothNumbersOf26_4AndFollows26_3() {
        var version = ac.cult.shaded.vialib.api.protocol.version.ProtocolVersion.getProtocol(NEWER.protocol());
        assertTrue(version.isKnown());
        assertSame(Protocol26_3To26_4.VERSION, version);
        assertSame(
                version,
                ac.cult.shaded.vialib.api.protocol.version.ProtocolVersion.getProtocol(
                        ProtocolVersion.V26_4_SECOND_PROTOCOL));
        assertEquals(ProtocolVersion.V26_4_SECOND_PROTOCOL, version.getOriginalVersion());
        assertTrue(version.newerThan(
                ac.cult.shaded.vialib.api.protocol.version.ProtocolVersion.getProtocol(OLDER.protocol())));
    }

    @Test
    void everyOlderNameKeepsItsNameAndReturnsToItsId() {
        var older = ModelRegistryData.load(OLDER);
        var newer = ModelRegistryData.load(NEWER);
        var forward = decoder.mappings(OLDER, NEWER);
        var backward = decoder.mappings(NEWER, OLDER);
        for (String registry : REGISTRIES) {
            IdTable names = older.registry(registry), mapped = newer.registry(registry);
            for (int id = 0; id < names.size(); id++) {
                String name = names.name(id);
                int target = ids(forward, registry).applyAsInt(id);
                // 26.4 has no silent sound event.
                if (name.equals("minecraft:intentionally_empty")) {
                    assertEquals("minecraft:block.wool.step", mapped.name(target));
                    continue;
                }
                assertEquals(name, mapped.name(target), registry);
                assertEquals(id, ids(backward, registry).applyAsInt(target), name);
            }
        }
        assertEquals(older.blockStates().size(), forward.blockStateCount());
        for (int id = 0; id < forward.blockStateCount(); id++) {
            String state = older.blockStateName(id);
            int target = forward.blockState(id);
            // The jukebox's 26.4 playlist mode is off unless set.
            String expected =
                    state.startsWith("minecraft:jukebox[") ? state.replace("]", ",playlist_mode=false]") : state;
            assertEquals(expected, newer.blockStateName(target));
            assertEquals(id, backward.blockState(target), state);
        }
    }

    @Test
    void everyNewerEntryIsShownAsAnOlderEntryOfItsKind() {
        var older = ModelRegistryData.load(OLDER);
        var newer = ModelRegistryData.load(NEWER);
        var backward = decoder.mappings(NEWER, OLDER);
        for (String registry : REGISTRIES) {
            IdTable names = newer.registry(registry), mapped = older.registry(registry);
            for (int id = 0; id < names.size(); id++) {
                int target = ids(backward, registry).applyAsInt(id);
                assertTrue(target >= 0 && target < mapped.size(), names.name(id));
                if (mapped.id(names.name(id)) >= 0) assertEquals(names.name(id), mapped.name(target));
            }
        }
        var shown = Map.of(
                "minecraft:entity_type/minecraft:frostbite", "minecraft:zombie",
                "minecraft:entity_type/minecraft:ice_ball", "minecraft:snowball",
                "minecraft:item/minecraft:frostbite_spawn_egg", "minecraft:zombie_spawn_egg",
                "minecraft:item/minecraft:ice_ball", "minecraft:snowball",
                "minecraft:item/minecraft:brittle_ice", "minecraft:ice",
                "minecraft:item/minecraft:icicle", "minecraft:pointed_dripstone",
                "minecraft:sound_event/minecraft:entity.frostbite.hurt", "minecraft:entity.zombie.hurt",
                "minecraft:sound_event/minecraft:block.brittle_ice.step", "minecraft:block.glass.step",
                "minecraft:sound_event/minecraft:block.ice.ambient", "minecraft:block.amethyst_block.chime",
                "minecraft:sound_event/minecraft:block.icicle.land", "minecraft:block.pointed_dripstone.land");
        shown.forEach((entry, expected) -> {
            String registry = entry.substring(0, entry.indexOf('/'));
            int id = newer.registry(registry).id(entry.substring(entry.indexOf('/') + 1));
            assertTrue(id >= 0, entry);
            assertEquals(
                    expected,
                    older.registry(registry).name(ids(backward, registry).applyAsInt(id)),
                    entry);
        });
        var states = Map.of(
                "minecraft:brittle_ice[age=2]", "minecraft:frosted_ice[age=2]",
                "minecraft:ice_crystal[facing=north,waterlogged=true]",
                        "minecraft:amethyst_cluster[facing=north,waterlogged=true]",
                "minecraft:icicle[attached=true,thickness=tip,vertical_direction=down,waterlogged=true]",
                        "minecraft:pointed_dripstone[thickness=tip,vertical_direction=down,waterlogged=true]",
                "minecraft:jukebox[has_record=true,playlist_mode=true]", "minecraft:jukebox[has_record=true]",
                "minecraft:calcite_pillar[axis=z]", "minecraft:quartz_pillar[axis=z]",
                "minecraft:packed_ice_bricks", "minecraft:prismarine_bricks",
                "minecraft:snow_bricks", "minecraft:snow_block");
        states.forEach((state, expected) -> {
            int id = newer.blockStateId(state);
            assertTrue(id >= 0, state);
            assertEquals(expected, older.blockStateName(backward.blockState(id)));
        });
        assertEquals(newer.blockStates().size(), backward.blockStateCount());
        for (int id = 0; id < backward.blockStateCount(); id++) {
            String state = newer.blockStateName(id);
            int target = backward.blockState(id);
            assertTrue(target >= 0 && target < older.blockStates().size(), state);
            String replacement = older.blockStateName(target);
            // A slab stays a slab, stairs stay stairs and a wall stays a wall, with every property they share.
            for (String kind : List.of("_slab", "_stairs", "_wall"))
                assertEquals(block(state).endsWith(kind), block(replacement).endsWith(kind), state);
            var values = properties(state);
            properties(replacement)
                    .forEach((property, value) -> assertEquals(value, values.get(property), state + " " + property));
        }
    }

    private static String block(String state) {
        int bracket = state.indexOf('[');
        return bracket < 0 ? state : state.substring(0, bracket);
    }

    private static Map<String, String> properties(String state) {
        var properties = new HashMap<String, String>();
        int bracket = state.indexOf('[');
        if (bracket >= 0)
            for (String property :
                    state.substring(bracket + 1, state.length() - 1).split(",")) {
                int equals = property.indexOf('=');
                properties.put(property.substring(0, equals), property.substring(equals + 1));
            }
        return properties;
    }

    @Test
    void everyOlderVersionReachesTheNewestModelAndBack() {
        var newer = ModelRegistryData.load(NEWER);
        for (var version : ProtocolVersion.values()) {
            if (version == NEWER) continue;
            var data = ModelRegistryData.load(version);
            var up = ModelIdMappings.project(version, NEWER);
            var down = ModelIdMappings.project(NEWER, version);
            assertEquals(data.blockStates().size(), up.blockStateCount(), version.toString());
            assertEquals(newer.blockStates().size(), down.blockStateCount(), version.toString());
            for (int id = 0; id < up.blockStateCount(); id++) {
                int state = up.blockState(id);
                assertTrue(state >= 0 && state < newer.blockStates().size(), version + " " + id);
            }
            for (int id = 0; id < down.blockStateCount(); id++) {
                int state = down.blockState(id);
                assertTrue(state >= 0 && state < data.blockStates().size(), version + " " + id);
            }
            for (int id = 0; id < up.itemCount(); id++)
                assertTrue(up.item(id) >= 0
                        && up.item(id) < newer.registry("minecraft:item").size());
            for (int id = 0; id < down.itemCount(); id++)
                assertTrue(down.item(id) >= 0
                        && down.item(id) < data.registry("minecraft:item").size());
            for (int id = 0; id < up.entityCount(); id++)
                assertTrue(up.entity(id) >= -1
                        && up.entity(id)
                                < newer.registry("minecraft:entity_type").size());
            for (int id = 0; id < down.entityCount(); id++)
                assertTrue(down.entity(id) >= -1
                        && down.entity(id)
                                < data.registry("minecraft:entity_type").size());
        }
    }

    private static Map<String, List<String>> tags(String... entries) {
        var tags = new LinkedHashMap<String, List<String>>();
        for (String entry : entries) {
            String[] fields = entry.split(" ");
            tags.put(
                    "minecraft:" + fields[0],
                    java.util.Arrays.stream(fields)
                            .skip(1)
                            .map(member -> "minecraft:" + member)
                            .toList());
        }
        return tags;
    }

    private static List<String> members(String... members) {
        return java.util.Arrays.stream(members)
                .map(member -> "minecraft:" + member)
                .toList();
    }

    @Test
    void fluidTagsFollowTheMergedFluidRegistry() {
        var forward = decoder.tags(
                "minecraft:fluid",
                tags("water water flowing_water", "lava lava flowing_lava", "none empty"),
                OLDER,
                OLDER,
                NEWER);
        assertEquals(members("water"), forward.get("minecraft:water"));
        assertEquals(members("lava"), forward.get("minecraft:lava"));
        assertEquals(members("empty"), forward.get("minecraft:none"));
        // A 26.3 host has no tag for what 26.4 swims in.
        assertEquals(members("water"), forward.get("minecraft:swimmable"));
        var backward = decoder.tags(
                "minecraft:fluid", tags("water water", "lava lava", "swimmable water lava"), NEWER, NEWER, OLDER);
        assertEquals(members("water", "flowing_water"), backward.get("minecraft:water"));
        assertEquals(members("lava", "flowing_lava"), backward.get("minecraft:lava"));
        assertFalse(backward.containsKey("minecraft:swimmable"));
        // An older client on a 26.4 host: its fluids, as the 26.4 model names them.
        var seen = decoder.tags(
                "minecraft:fluid", tags("water water", "lava lava", "swimmable water lava"), NEWER, OLDER, NEWER);
        assertEquals(members("water"), seen.get("minecraft:water"));
        assertEquals(members("lava"), seen.get("minecraft:lava"));
        assertEquals(members("water"), seen.get("minecraft:swimmable"));
    }

    @Test
    void entityTypeTagsTakeTheNamesOfEachVersion() {
        var forward = decoder.tags(
                "minecraft:entity_type",
                tags("freeze_immune_entity_types stray wither", "ignores_poison_and_regen zombie", "undead zombie"),
                OLDER,
                OLDER,
                NEWER);
        assertEquals(members("stray", "wither"), forward.get("minecraft:immune_to_freezing"));
        assertEquals(members("zombie"), forward.get("minecraft:immune_to_poison"));
        assertEquals(members("zombie"), forward.get("minecraft:immune_to_regeneration"));
        assertEquals(members("zombie"), forward.get("minecraft:undead"));
        assertFalse(forward.containsKey("minecraft:freeze_immune_entity_types"));
        assertFalse(forward.containsKey("minecraft:ignores_poison_and_regen"));
        // What 26.3 hardcodes, 26.4 reads from tags; frostbite is not a 26.3 entity type.
        assertEquals(members("wither", "wither_skeleton"), forward.get("minecraft:immune_to_wither"));
        assertEquals(members("parched"), forward.get("minecraft:immune_to_weakness"));
        assertEquals(members("stray"), forward.get("minecraft:does_not_break_brittle_ice"));
        var backward = decoder.tags(
                "minecraft:entity_type",
                tags(
                        "immune_to_freezing stray frostbite",
                        "immune_to_poison spider zombie",
                        "immune_to_regeneration zombie",
                        "immune_to_wither wither",
                        "undead zombie frostbite"),
                NEWER,
                NEWER,
                OLDER);
        assertEquals(members("stray", "zombie"), backward.get("minecraft:freeze_immune_entity_types"));
        // The 26.3 tag stops both effects: only what 26.4 protects from both is in it.
        assertEquals(members("zombie"), backward.get("minecraft:ignores_poison_and_regen"));
        assertEquals(members("zombie", "zombie"), backward.get("minecraft:undead"));
        assertEquals(
                tags("freeze_immune_entity_types", "ignores_poison_and_regen", "undead")
                        .keySet(),
                backward.keySet());
    }

    @Test
    void blockAndItemTagsMapTheirMembersAndGainTheTagsOnly26_4Has() {
        var blocks = decoder.tags(
                "minecraft:block", tags("ice ice packed_ice", "jukebox_containers barrel"), OLDER, OLDER, NEWER);
        assertEquals(members("ice", "packed_ice"), blocks.get("minecraft:ice"));
        // A tag the host did send keeps the host's members.
        assertEquals(members("barrel"), blocks.get("minecraft:jukebox_containers"));
        assertEquals(members("honey_block"), blocks.get("minecraft:wall_side_shape_override"));
        assertEquals(
                members("wither_rose", "pointed_dripstone", "sulfur_spike"),
                blocks.get("minecraft:pathfinding/damage_cautious"));
        var shown = decoder.tags(
                "minecraft:block",
                tags("ice ice brittle_ice packed_ice_bricks", "wall_side_shape_override honey_block"),
                NEWER,
                NEWER,
                OLDER);
        assertEquals(members("ice", "frosted_ice", "prismarine_bricks"), shown.get("minecraft:ice"));
        assertFalse(shown.containsKey("minecraft:wall_side_shape_override"));
        var items = decoder.tags("minecraft:item", tags("slabs stone_slab"), OLDER, OLDER, NEWER);
        assertEquals(members("stone_slab"), items.get("minecraft:slabs"));
        assertEquals(members("snowball"), items.get("minecraft:knocks_back_players_even_with_zero_damage"));
        assertEquals(List.of(), items.get("minecraft:frostbite_preferred_weapons"));
        var older = decoder.tags(
                "minecraft:item",
                tags("slabs stone_slab calcite_slab", "knocks_back_players_even_with_zero_damage snowball"),
                NEWER,
                NEWER,
                OLDER);
        assertEquals(members("stone_slab", "diorite_slab"), older.get("minecraft:slabs"));
        assertFalse(older.containsKey("minecraft:knocks_back_players_even_with_zero_damage"));
        // Tags outside the vanilla namespace pass with their members mapped.
        var custom = decoder.tags(
                "minecraft:block", Map.of("cult:custom", members("stone", "jukebox")), OLDER, OLDER, NEWER);
        assertEquals(members("stone", "jukebox"), custom.get("cult:custom"));
    }
}
