package ac.cult.cultac.bedrock.player;

import ac.cult.blocksim.data.BlockFamilies;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.StateFacts;
import java.util.Set;

/**
 * The blocks that keep rain off a Bedrock player below them. This is not Java's MOTION_BLOCKING heightmap: the client
 * lets rain through barriers, doors, scaffolding, anvils and more. A block that is not known to stop rain does not
 * count, since a real Riptide launch would be refused under it.
 */
public final class BedrockRainCover {
    private static final String BARRIER = "minecraft:barrier";
    private static final Set<String> PARTIAL = Set.of(
            "minecraft:honey_block",
            "minecraft:soul_sand",
            "minecraft:mud",
            "minecraft:dirt_path",
            "minecraft:farmland",
            "minecraft:chest",
            "minecraft:trapped_chest",
            "minecraft:ender_chest",
            "minecraft:hopper",
            "minecraft:cauldron",
            "minecraft:water_cauldron",
            "minecraft:lava_cauldron",
            "minecraft:composter",
            "minecraft:enchanting_table",
            "minecraft:end_portal_frame",
            "minecraft:lectern",
            "minecraft:stonecutter",
            "minecraft:daylight_detector");

    private BedrockRainCover() {}

    public static boolean covers(int state) {
        var registry = DataTables.defaults().registry();
        var facts = registry.facts(state);
        if (facts.has(StateFacts.AIR) || facts.fluidAmount() > 0) return false;
        // Open or closed, upper or lower half: the client makes no difference.
        if (BlockFamilies.SLAB.test(state)
                || BlockFamilies.STAIR.test(state)
                || BlockFamilies.FENCE.test(state)
                || BlockFamilies.FENCE_GATE.test(state)
                || BlockFamilies.WALL.test(state)
                || BlockFamilies.IRON_BARS.test(state)
                || BlockFamilies.TRAP_DOOR.test(state)) {
            return true;
        }
        String key = registry.block(state).key();
        if (facts.has(StateFacts.FULL_COLLISION)) return !key.equals(BARRIER);
        return PARTIAL.contains(key) || key.endsWith("_chain");
    }
}
