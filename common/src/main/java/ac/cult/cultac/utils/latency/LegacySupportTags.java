package ac.cult.cultac.utils.latency;

import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolVersion;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The 26.x support tags the block simulator reads, filled as a client before 26.1 decides support: its placement and
 * survival rules read the {@code #dirt}, {@code #sand} and {@code #nylium} it received and a few fixed blocks, and a
 * 26.x {@code #dirt} holds none of the grass, mud and moss blocks a 1.21.11 {@code #dirt} holds.
 */
final class LegacySupportTags {
    /** Keys outside the vanilla namespace, which no tag rewriter renames or refills. */
    private static final String NAMESPACE = "cultac:";

    private LegacySupportTags() {}

    /** {@code blocks} are the block tags in the client's own names; the result is keyed as the simulator's tags. */
    static Map<String, Set<String>> of(Map<String, List<String>> blocks, ProtocolVersion client) {
        var dirt = blocks.getOrDefault("minecraft:dirt", List.of());
        var sand = blocks.getOrDefault("minecraft:sand", List.of());
        var nylium = blocks.getOrDefault("minecraft:nylium", List.of());
        var rules = new LinkedHashMap<String, List<String>>();
        // VegetationBlock#mayPlaceOn: #dirt or farmland.
        var vegetation = join(dirt, "minecraft:farmland");
        rules.put("supports_vegetation", vegetation);
        // AzaleaBlock#mayPlaceOn and MangrovePropaguleBlock#mayPlaceOn: clay or VegetationBlock#mayPlaceOn.
        rules.put("supports_azalea", join(vegetation, "minecraft:clay"));
        rules.put("supports_mangrove_propagule", join(vegetation, "minecraft:clay"));
        // WitherRoseBlock#mayPlaceOn: VegetationBlock#mayPlaceOn, netherrack, soul sand or soul soil.
        rules.put(
                "supports_wither_rose",
                join(vegetation, "minecraft:netherrack", "minecraft:soul_sand", "minecraft:soul_soil"));
        // NetherSproutsBlock#mayPlaceOn and RootsBlock#mayPlaceOn: #nylium, soul soil or VegetationBlock#mayPlaceOn.
        var roots = join(join(nylium, vegetation), "minecraft:soul_soil");
        rules.put("supports_nether_sprouts", roots);
        rules.put("supports_crimson_roots", roots);
        rules.put("supports_warped_roots", roots);
        // FungusBlock#mayPlaceOn: #nylium, mycelium, soul soil or VegetationBlock#mayPlaceOn.
        var fungus = join(roots, "minecraft:mycelium");
        rules.put("supports_crimson_fungus", fungus);
        rules.put("supports_warped_fungus", fungus);
        // SugarCaneBlock#canSurvive: #dirt or #sand below.
        rules.put("supports_sugar_cane", join(dirt, sand));
        var named = new LinkedHashMap<String, List<String>>();
        rules.forEach((key, members) -> named.put(NAMESPACE + key, members));
        var projected = ProtocolCodecs.projectTags("minecraft:block", named, client, client, ProtocolVersion.V26_3);
        var result = new HashMap<String, Set<String>>();
        rules.keySet()
                .forEach(key -> result.put(
                        "block:minecraft:" + key, Set.copyOf(projected.getOrDefault(NAMESPACE + key, List.of()))));
        return result;
    }

    private static List<String> join(List<String> members, String... blocks) {
        return join(members, List.of(blocks));
    }

    private static List<String> join(List<String> first, List<String> second) {
        var joined = new ArrayList<>(first);
        second.stream().filter(member -> !joined.contains(member)).forEach(joined::add);
        return joined;
    }
}
