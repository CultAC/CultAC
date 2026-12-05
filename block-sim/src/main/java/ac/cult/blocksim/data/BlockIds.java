package ac.cult.blocksim.data;

/** Generated 26.4 block handles; state lookup never resolves names. */
public final class BlockIds {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    public static final BlockDefinition AIR = REGISTRY.block(0);
    public static final BlockDefinition ANVIL = REGISTRY.block(13375);
    public static final BlockDefinition BAMBOO = REGISTRY.block(19465);
    public static final BlockDefinition BEACON = REGISTRY.block(12135);
    public static final BlockDefinition BUBBLE_COLUMN = REGISTRY.block(19480);
    public static final BlockDefinition CAULDRON = REGISTRY.block(11607);
    public static final BlockDefinition CAVE_VINES = REGISTRY.block(35724);
    public static final BlockDefinition CAVE_VINES_PLANT = REGISTRY.block(35776);
    public static final BlockDefinition CHEST = REGISTRY.block(5544);
    public static final BlockDefinition CHIPPED_ANVIL = REGISTRY.block(13379);
    public static final BlockDefinition CHORUS_PLANT = REGISTRY.block(17505);
    public static final BlockDefinition COBWEB = REGISTRY.block(2362);
    public static final BlockDefinition CRYING_OBSIDIAN = REGISTRY.block(26006);
    public static final BlockDefinition DAMAGED_ANVIL = REGISTRY.block(13383);
    public static final BlockDefinition END_GATEWAY = REGISTRY.block(17622);
    public static final BlockDefinition END_PORTAL = REGISTRY.block(11615);
    public static final BlockDefinition FARMLAND = REGISTRY.block(6875);
    public static final BlockDefinition FIRE = REGISTRY.block(4962);
    public static final BlockDefinition GLASS = REGISTRY.block(661);
    public static final BlockDefinition GLASS_PANE = REGISTRY.block(10478);
    public static final BlockDefinition GLOWSTONE = REGISTRY.block(9099);
    public static final BlockDefinition GLOW_LICHEN = REGISTRY.block(10664);
    public static final BlockDefinition HONEY_BLOCK = REGISTRY.block(26002);
    public static final BlockDefinition ICICLE = REGISTRY.block(35668);
    public static final BlockDefinition IRON_BARS = REGISTRY.block(10136);
    public static final BlockDefinition KELP = REGISTRY.block(19248);
    public static final BlockDefinition KELP_PLANT = REGISTRY.block(19274);
    public static final BlockDefinition LADDER = REGISTRY.block(7308);
    public static final BlockDefinition LAVA = REGISTRY.block(105);
    public static final BlockDefinition LECTERN = REGISTRY.block(24973);
    public static final BlockDefinition LIGHT = REGISTRY.block(14826);
    public static final BlockDefinition LILY_PAD = REGISTRY.block(11067);
    public static final BlockDefinition MOVING_PISTON = REGISTRY.block(3801);
    public static final BlockDefinition NETHER_PORTAL = REGISTRY.block(9100);
    public static final BlockDefinition OBSIDIAN = REGISTRY.block(4925);
    public static final BlockDefinition PALE_MOSS_CARPET = REGISTRY.block(37671);
    public static final BlockDefinition PISTON = REGISTRY.block(2379);
    public static final BlockDefinition PISTON_HEAD = REGISTRY.block(2387);
    public static final BlockDefinition PITCHER_CROP = REGISTRY.block(17606);
    public static final BlockDefinition PLAYER_HEAD = REGISTRY.block(13231);
    public static final BlockDefinition PLAYER_WALL_HEAD = REGISTRY.block(13248);
    public static final BlockDefinition POINTED_DRIPSTONE = REGISTRY.block(35688);
    public static final BlockDefinition POTENT_SULFUR = REGISTRY.block(28886);
    public static final BlockDefinition POWDER_SNOW = REGISTRY.block(32595);
    public static final BlockDefinition REDSTONE_WIRE = REGISTRY.block(6727);
    public static final BlockDefinition REINFORCED_DEEPSLATE = REGISTRY.block(37559);
    public static final BlockDefinition RESPAWN_ANCHOR = REGISTRY.block(26007);
    public static final BlockDefinition SCAFFOLDING = REGISTRY.block(24923);
    public static final BlockDefinition SEA_LANTERN = REGISTRY.block(15152);
    public static final BlockDefinition SEA_PICKLE = REGISTRY.block(19453);
    public static final BlockDefinition SHELF_MUSHROOM = REGISTRY.block(11640);
    public static final BlockDefinition SLIME_BLOCK = REGISTRY.block(14792);
    public static final BlockDefinition SNOW = REGISTRY.block(8589);
    public static final BlockDefinition SOUL_SAND = REGISTRY.block(9081);
    public static final BlockDefinition SOUL_SOIL = REGISTRY.block(9082);
    public static final BlockDefinition STICKY_PISTON = REGISTRY.block(2356);
    public static final BlockDefinition STONE = REGISTRY.block(1);
    public static final BlockDefinition STRAW_BED = REGISTRY.block(2289);
    public static final BlockDefinition SULFUR_SPIKE = REGISTRY.block(35708);
    public static final BlockDefinition SWEET_BERRY_BUSH = REGISTRY.block(25127);
    public static final BlockDefinition TRAPPED_CHEST = REGISTRY.block(13388);
    public static final BlockDefinition TURTLE_EGG = REGISTRY.block(19276);
    public static final BlockDefinition TWISTING_VINES = REGISTRY.block(25190);
    public static final BlockDefinition TWISTING_VINES_PLANT = REGISTRY.block(25216);
    public static final BlockDefinition VINE = REGISTRY.block(10536);
    public static final BlockDefinition WATER = REGISTRY.block(89);
    public static final BlockDefinition WEEPING_VINES = REGISTRY.block(25163);
    public static final BlockDefinition WEEPING_VINES_PLANT = REGISTRY.block(25189);

    private BlockIds() {}
    public static boolean is(int state, BlockDefinition block) { return REGISTRY.block(state) == block; }
}
