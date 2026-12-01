package ac.cult.cultac.codec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The registry entries of 26.3 and 26.4 that have no entry of the same name in the other version, each with the entry
 * it projects to, and the 26.4 tags a 26.3 host never sends. Every other entry maps by its name. This stands in for
 * the 26.4 mapping data of ViaVersion and ViaBackwards and goes when the pinned Via carries its own.
 *
 * <p>An older client is shown a 26.4 block as a 26.3 block of the same class, collision shape and friction: a slab as a
 * slab, stairs as stairs and a wall as a wall with the same properties, a full cube as a full cube, {@code brittle_ice}
 * as the ice with its friction and age, {@code ice_crystal} as the amethyst cluster with its box, and {@code icicle}
 * as the dripstone of its thickness and direction.
 */
final class Content26_4 {
    private static final String NAMESPACE = "minecraft:";

    /** {@code registry, 26.4 entry, 26.3 entry}; a trailing {@code *} maps every unlisted entry with that prefix. */
    private static final Map<String, Map<String, String>> ADDED = table("""
            block brittle_ice frosted_ice
            block calcite_pillar quartz_pillar
            block calcite_slab diorite_slab
            block calcite_stairs diorite_stairs
            block calcite_wall diorite_wall
            block chiseled_packed_ice prismarine_bricks
            block chiseled_soulshale chiseled_nether_bricks
            block ice_crystal amethyst_cluster
            block icicle pointed_dripstone
            block packed_ice_bricks prismarine_bricks
            block packed_ice_brick_slab prismarine_brick_slab
            block packed_ice_brick_stairs prismarine_brick_stairs
            block packed_ice_brick_wall prismarine_wall
            block polished_calcite calcite
            block polished_calcite_slab polished_diorite_slab
            block polished_calcite_stairs polished_diorite_stairs
            block polished_calcite_wall diorite_wall
            block polished_calcite_bricks quartz_bricks
            block polished_calcite_brick_slab quartz_slab
            block polished_calcite_brick_stairs quartz_stairs
            block polished_calcite_brick_wall diorite_wall
            block snow_bricks snow_block
            block snow_brick_slab smooth_quartz_slab
            block snow_brick_stairs smooth_quartz_stairs
            block snow_brick_wall diorite_wall
            item brittle_ice ice
            item frostbite_spawn_egg zombie_spawn_egg
            item ice_ball snowball
            item music_disc_flurry music_disc_13
            entity_type frostbite zombie
            entity_type ice_ball snowball
            particle_type freezing snowflake
            sound_event block.blue_ice.* block.glass.*
            sound_event block.brittle_ice.crack block.glass.break
            sound_event block.brittle_ice.* block.glass.*
            sound_event block.chiseled_soulshale.* block.nether_bricks.*
            sound_event block.frosted_ice.* block.glass.*
            sound_event block.ice.ambient block.amethyst_block.chime
            sound_event block.ice.* block.glass.*
            sound_event block.ice_crystal.ambient block.amethyst_block.chime
            sound_event block.ice_crystal.* block.amethyst_cluster.*
            sound_event block.icicle.* block.pointed_dripstone.*
            sound_event block.packed_ice.* block.glass.*
            sound_event entity.chicken_picky.step entity.chicken.step
            sound_event entity.drowned.converted_to_zombie entity.husk.converted_to_zombie
            sound_event entity.frostbite.converted_to_zombie entity.husk.converted_to_zombie
            sound_event entity.frostbite.throw entity.snowball.throw
            sound_event entity.frostbite.* entity.zombie.*
            sound_event entity.ice_ball.break block.glass.break
            sound_event entity.ice_ball.throw entity.snowball.throw
            sound_event entity.parrot.imitate.frostbite entity.parrot.imitate.zombie
            sound_event entity.zombie.converted_to_frostbite entity.zombie.converted_to_drowned
            sound_event entity.zombie_nautilus.riding entity.nautilus.riding
            sound_event event.mob_effect.freezing entity.player.hurt_freeze
            sound_event music_disc.flurry music_disc.13
            """);

    /**
     * {@code registry, 26.3 entry, 26.4 entry}. 26.4 has no silent sound event: a sound that may be absent there is
     * absent instead, and this entry names the sound of the rest. A thrown snowball breaks into the particle of its
     * item in 26.4.
     */
    private static final Map<String, Map<String, String>> REMOVED = table("""
            sound_event intentionally_empty block.wool.step
            particle_type item_snowball item
            """);

    /** {@code block, property, value}: the value of a block state property that only 26.4 has. */
    private static final Map<String, Map<String, String>> STATE_DEFAULTS = table("""
            jukebox playlist_mode false
            """);

    /** The 26.3 entity type tags 26.4 renamed, with every 26.4 tag that took over each one's members. */
    static final Map<String, List<String>> ENTITY_TAGS = entityTags();

    /** {@code registry, tag, members}: the vanilla members of each 26.4 tag that 26.3 has no tag for. */
    static final Map<String, Map<String, List<String>>> TAGS = tags("""
            block face_occluding_ice_blocks ice brittle_ice frosted_ice
            block ice_cave_ore_replaceables calcite packed_ice
            block ice_crevasse_replaceables stone granite diorite andesite deepslate tuff calcite packed_ice
            block jukebox_containers chest trapped_chest copper_chest exposed_copper_chest weathered_copper_chest \
            oxidized_copper_chest waxed_copper_chest waxed_exposed_copper_chest waxed_weathered_copper_chest \
            waxed_oxidized_copper_chest
            block large_icicle_replaceable calcite stone deepslate packed_ice
            block melts_icicle_above magma_block
            block pathfinding/avoid_in_air cocoa
            block pathfinding/damage_cautious wither_rose icicle pointed_dripstone sulfur_spike
            block pathfinding/damaging cactus sweet_berry_bush
            block pathfinding/drop_down acacia_trapdoor birch_trapdoor dark_oak_trapdoor pale_oak_trapdoor \
            jungle_trapdoor oak_trapdoor spruce_trapdoor crimson_trapdoor warped_trapdoor mangrove_trapdoor \
            bamboo_trapdoor cherry_trapdoor poplar_trapdoor iron_trapdoor copper_trapdoor exposed_copper_trapdoor \
            weathered_copper_trapdoor oxidized_copper_trapdoor waxed_copper_trapdoor waxed_exposed_copper_trapdoor \
            waxed_weathered_copper_trapdoor waxed_oxidized_copper_trapdoor lily_pad big_dripleaf
            block pathfinding/leaves jungle_leaves oak_leaves spruce_leaves pale_oak_leaves dark_oak_leaves \
            acacia_leaves birch_leaves azalea_leaves flowering_azalea_leaves mangrove_leaves cherry_leaves \
            red_poplar_leaves orange_poplar_leaves yellow_poplar_leaves
            block pathfinding/open air void_air cave_air
            block pathfinding/powder_snow powder_snow
            block pathfinding/rails rail powered_rail detector_rail activator_rail
            block pathfinding/sticky honey_block
            block triggers_ambient_ice_block_sounds ice
            block triggers_ambient_ice_crystal_sounds packed_ice
            block wall_side_shape_override honey_block
            item frostbite_preferred_weapons ice_ball
            item jukebox_containers chest trapped_chest copper_chest exposed_copper_chest weathered_copper_chest \
            oxidized_copper_chest waxed_copper_chest waxed_exposed_copper_chest waxed_weathered_copper_chest \
            waxed_oxidized_copper_chest
            item knocks_back_players_even_with_zero_damage snowball
            item sheep_wool_dyes white_dye orange_dye magenta_dye light_blue_dye yellow_dye lime_dye pink_dye \
            gray_dye light_gray_dye cyan_dye purple_dye blue_dye brown_dye green_dye red_dye black_dye
            item sulfur_cube_archetype/cold blue_ice
            fluid swimmable water
            entity_type does_not_break_brittle_ice frostbite stray
            entity_type immune_to_weakness parched
            entity_type immune_to_wither wither wither_skeleton
            """);

    private Content26_4() {}

    /**
     * The 26.3 entry of {@code registry} an older client is shown for the 26.4 entry {@code name}, or null where the
     * table names none. The item of a 26.4 block is the item of the block that stands in for it unless listed.
     */
    static String older(String registry, String name) {
        String found = listed(ADDED, registry, name);
        if (found == null && registry.equals("minecraft:item")) found = listed(ADDED, "minecraft:block", name);
        return found == null ? null : NAMESPACE + found;
    }

    /** The 26.4 entry of {@code registry} that the 26.3 entry {@code name} becomes, or null where it names none. */
    static String newer(String registry, String name) {
        String found = listed(REMOVED, registry, name);
        return found == null ? null : NAMESPACE + found;
    }

    /** The value of {@code property}, which only the 26.4 states of {@code block} have, or null. */
    static String stateDefault(String block, String property) {
        return listed(STATE_DEFAULTS, block, NAMESPACE + property);
    }

    /** The row of {@code group} for {@code name}, both without their namespace in the table. */
    private static String listed(Map<String, Map<String, String>> table, String group, String name) {
        var entries = table.get(group.substring(NAMESPACE.length()));
        if (entries == null) return null;
        String path = name.substring(NAMESPACE.length());
        String exact = entries.get(path);
        if (exact != null) return exact;
        for (var entry : entries.entrySet()) {
            String prefix = entry.getKey();
            if (!prefix.endsWith("*") || !path.startsWith(prefix.substring(0, prefix.length() - 1))) continue;
            String target = entry.getValue();
            return target.substring(0, target.length() - 1) + path.substring(prefix.length() - 1);
        }
        return null;
    }

    private static Map<String, List<String>> entityTags() {
        var tags = new LinkedHashMap<String, List<String>>();
        tags.put("freeze_immune_entity_types", List.of("immune_to_freezing"));
        tags.put("ignores_poison_and_regen", List.of("immune_to_poison", "immune_to_regeneration"));
        return tags;
    }

    private static Map<String, Map<String, String>> table(String rows) {
        var table = new LinkedHashMap<String, Map<String, String>>();
        for (String row : rows.strip().split("\n")) {
            String[] fields = row.strip().split(" ");
            if (fields.length != 3) throw new IllegalStateException("Invalid 26.4 content row: " + row);
            if (table.computeIfAbsent(fields[0], group -> new LinkedHashMap<>()).put(fields[1], fields[2]) != null)
                throw new IllegalStateException("Repeated 26.4 content row: " + row);
        }
        return table;
    }

    private static Map<String, Map<String, List<String>>> tags(String rows) {
        var tags = new LinkedHashMap<String, Map<String, List<String>>>();
        for (String row : rows.strip().split("\n")) {
            String[] fields = row.strip().split(" +");
            var members = new ArrayList<String>();
            for (int index = 2; index < fields.length; index++) members.add(NAMESPACE + fields[index]);
            if (fields.length < 3
                    || tags.computeIfAbsent(NAMESPACE + fields[0], group -> new LinkedHashMap<>())
                                    .put(fields[1], List.copyOf(members))
                            != null) throw new IllegalStateException("Invalid 26.4 tag row: " + row);
        }
        return tags;
    }
}
