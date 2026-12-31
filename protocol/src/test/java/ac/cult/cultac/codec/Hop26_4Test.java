package ac.cult.cultac.codec;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.ProtocolVersion;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Registry IDs and tags across the hop between 26.3 and 26.4, in both directions. */
class Hop26_4Test {
    private static final ProtocolVersion OLDER = ProtocolVersion.V26_3, NEWER = ProtocolVersion.V26_4;
    private static PrivateCodecService decoder;

    @BeforeAll
    static void open() {
        decoder = new PrivateCodecService();
    }

    @AfterAll
    static void close() {
        if (decoder != null) decoder.close();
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
