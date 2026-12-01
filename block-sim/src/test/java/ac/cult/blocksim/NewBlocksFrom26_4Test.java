package ac.cult.blocksim;

import ac.cult.blocksim.behavior.BehaviorRegistry;
import ac.cult.blocksim.behavior.ConsumableBehavior;
import ac.cult.blocksim.data.*;
import ac.cult.blocksim.engine.*;
import ac.cult.blocksim.interaction.*;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Placement, survival and shape rules of the blocks 26.4 added. */
class NewBlocksFrom26_4Test {
    private static final DataTables DATA = DataTables.defaults();
    private static final ItemRegistry ITEMS = new ItemRegistry(DATA);
    private static final BlockSimulator SIM = BlockSimulator.create(DATA, ITEMS, InteractionRegistries.defaults(),
            (context, state, shape) -> true, new ConsumableBehavior(context -> { throw new AssertionError("Not consuming food"); }));
    private static final BlockPos FLOOR = new BlockPos(3, 63, 3), ABOVE = FLOOR.relative(Direction.UP);
    private static final String[] MATERIALS = {"snow_brick", "packed_ice_brick", "calcite", "polished_calcite", "polished_calcite_brick"};

    private static int state(String key) { return DATA.registry().block("minecraft:" + key).defaultState(); }
    private static int with(int state, String property, String value) { return DATA.registry().with(state, property, value); }
    private static String value(int state, String property) { return DATA.registry().value(state, property); }

    private static SimPlayer owner(String item, boolean sneaking) {
        var position = new Vec3(5.5, 64, 1.5);
        var player = new SimPlayer(new SimPlayer.State(position, 0, 0, sneaking, false, true, false, SimPlayer.GameMode.SURVIVAL),
                ITEMS.stack("minecraft:" + item, 8), ITEMS.empty());
        return new SimPlayer(player.state(), player.inventory(), null,
                new SimPlayer.Sight(position.addScaled(new Vec3(0, 1, 0), 1.62), 5.0), null, null);
    }
    private static SimAction.UseOn click(BlockPos pos, Direction face, double height) {
        return new SimAction.UseOn(Hand.MAIN_HAND, new BlockHit(pos, face,
                new Vec3(pos.x() + .5 + face.x() * .5, pos.y() + (face.y() == 0 ? height : .5 + face.y() * .5), pos.z() + .5 + face.z() * .5), false));
    }
    private static SimResult place(World world, String item, BlockPos pos, Direction face) { return place(world, item, pos, face, 0.25, false); }
    private static SimResult place(World world, String item, BlockPos pos, Direction face, double height, boolean sneaking) {
        var result = SIM.simulate(click(pos, face, height), new SimInput(world, owner(item, sneaking), new SimCooldowns(0, Map.of()), null,
                BreakSession.State.initial(ITEMS.empty()), HolderSets.Overlay.EMPTY, BlockSimClientVersion.V26_4));
        assertNull(result.decline(), item);
        world.apply(result);
        return result;
    }
    private static SimLevel level(World world) {
        return new SimLevel(world, DATA.registry(), new BehaviorRegistry(DATA), BlockSimClientVersion.V26_4);
    }
    private static List<Box> outline(World world, BlockPos pos) {
        var level = level(world);
        int state = world.stateAt(pos);
        return level.behavior(state).outlineShape(level, state, pos, EntityCollisionContext.emptyContext()).boxes();
    }
    private static List<Box> collision(World world, BlockPos pos) {
        var level = level(world);
        int state = world.stateAt(pos);
        return level.behavior(state).collisionShape(level, state, pos, EntityCollisionContext.emptyContext()).boxes();
    }

    @Test void theNewSlabsLayAHalfAndFillToADouble() {
        for (String material : MATERIALS) {
            var world = new World();
            place(world, material + "_slab", FLOOR, Direction.UP);
            assertEquals("bottom", value(world.stateAt(ABOVE), "type"), material);
            assertEquals(List.of(new Box(0, 0, 0, 1, 0.5, 1)), collision(world, ABOVE), material);
            place(world, material + "_slab", ABOVE, Direction.UP);
            assertEquals("double", value(world.stateAt(ABOVE), "type"), material);
            assertEquals(List.of(new Box(0, 0, 0, 1, 1, 1)), collision(world, ABOVE), material);

            world = new World(); world.states.put(ABOVE.relative(Direction.SOUTH), state("stone"));
            place(world, material + "_slab", ABOVE.relative(Direction.SOUTH), Direction.NORTH, 0.75, false);
            assertEquals("top", value(world.stateAt(ABOVE), "type"), material);
            world = new World(); world.states.put(ABOVE, state("water"));
            place(world, material + "_slab", FLOOR, Direction.UP);
            assertEquals("true", value(world.stateAt(ABOVE), "waterlogged"), material);
        }
    }

    @Test void theNewStairsFaceThePlayerAndTurnTheirCorners() {
        for (String material : MATERIALS) {
            var world = new World();
            place(world, material + "_stairs", FLOOR, Direction.UP);
            int first = world.stateAt(ABOVE);
            assertEquals("south", value(first, "facing"), material);
            assertEquals("bottom", value(first, "half"), material);
            assertEquals("straight", value(first, "shape"), material);
            // StairBlock#getStairsShape: a quarter-turned stair of another new material in front makes an inner
            // corner, and one behind an outer corner.
            world.states.put(ABOVE.relative(Direction.NORTH), with(state("calcite_stairs"), "facing", "east"));
            var level = level(world);
            assertEquals("inner_left", value(level.updateFromNeighborShapes(first, ABOVE), "shape"), material);
            world.states.remove(ABOVE.relative(Direction.NORTH));
            world.states.put(ABOVE.relative(Direction.SOUTH), with(state("snow_brick_stairs"), "facing", "east"));
            assertEquals("outer_left", value(level.updateFromNeighborShapes(first, ABOVE), "shape"), material);
        }
    }

    @Test void theNewWallsJoinEachOtherAndRaiseTheirPost() {
        for (String material : MATERIALS) {
            var world = new World();
            place(world, material + "_wall", FLOOR, Direction.UP);
            assertEquals("true", value(world.stateAt(ABOVE), "up"), material);
            for (String side : new String[]{"north", "east", "south", "west"}) assertEquals("none", value(world.stateAt(ABOVE), side), material);
            place(world, "calcite_wall", FLOOR.relative(Direction.NORTH), Direction.UP);
            place(world, "snow_brick_wall", FLOOR.relative(Direction.SOUTH), Direction.UP);
            int middle = world.stateAt(ABOVE);
            assertEquals("low", value(middle, "north"), material);
            assertEquals("low", value(middle, "south"), material);
            assertEquals("false", value(middle, "up"), material);
            assertEquals("low", value(world.stateAt(ABOVE.relative(Direction.NORTH)), "south"), material);
        }
    }

    @Test void theNewFullBlocksAreFullCubesAndThePillarFollowsTheClickedAxis() {
        for (String block : new String[]{"snow_bricks", "packed_ice_bricks", "chiseled_packed_ice", "brittle_ice", "polished_calcite",
                "polished_calcite_bricks", "chiseled_soulshale"}) {
            var world = new World();
            place(world, block, FLOOR, Direction.UP);
            assertEquals(state(block), world.stateAt(ABOVE), block);
            assertEquals(List.of(new Box(0, 0, 0, 1, 1, 1)), collision(world, ABOVE), block);
        }
        var world = new World(); world.states.put(ABOVE.relative(Direction.SOUTH), state("stone"));
        place(world, "calcite_pillar", ABOVE.relative(Direction.SOUTH), Direction.NORTH);
        assertEquals("z", value(world.stateAt(ABOVE), "axis"));
        assertEquals(0.98F, DATA.registry().facts(state("brittle_ice")).friction());
        for (String block : new String[]{"packed_ice_bricks", "chiseled_packed_ice", "snow_bricks"})
            assertEquals(0.6F, DATA.registry().facts(state(block)).friction(), block);
    }

    @Test void anIceCrystalPointsAwayFromTheFaceItIsPlacedOn() {
        // AbstractCrystalClusterBlock: facing = clicked face, a 10x10 px box 7 px deep on the supporting face.
        Map<Direction, Box> shapes = Map.of(
                Direction.UP, new Box(0.1875, 0.0, 0.1875, 0.8125, 0.4375, 0.8125),
                Direction.DOWN, new Box(0.1875, 0.5625, 0.1875, 0.8125, 1.0, 0.8125),
                Direction.NORTH, new Box(0.1875, 0.1875, 0.5625, 0.8125, 0.8125, 1.0),
                Direction.SOUTH, new Box(0.1875, 0.1875, 0.0, 0.8125, 0.8125, 0.4375),
                Direction.WEST, new Box(0.5625, 0.1875, 0.1875, 1.0, 0.8125, 0.8125),
                Direction.EAST, new Box(0.0, 0.1875, 0.1875, 0.4375, 0.8125, 0.8125));
        var support = new BlockPos(3, 66, 3);
        for (Direction face : Direction.values()) {
            var world = new World(); world.states.put(support, state("stone"));
            var at = support.relative(face);
            place(world, "ice_crystal", support, face);
            int crystal = world.stateAt(at);
            assertEquals("minecraft:ice_crystal", DATA.registry().block(crystal).key(), face.toString());
            assertEquals(face.name().toLowerCase(Locale.ROOT), value(crystal, "facing"));
            assertEquals("false", value(crystal, "waterlogged"));
            assertEquals(List.of(shapes.get(face)), outline(world, at), face.toString());
            assertEquals(List.of(shapes.get(face)), collision(world, at), face.toString());

            // Its support gone, the neighbour update removes it.
            var level = level(world);
            world.states.put(support, state("air"));
            assertEquals(state("air"), level.behavior(crystal).updateShape(level, crystal, at, face.opposite(), support, state("air")), face.toString());
        }
        // No sturdy face behind it: the crystal is not placed.
        var world = new World(); world.states.put(support, state("oak_fence"));
        place(world, "ice_crystal", support, Direction.NORTH);
        assertEquals(state("air"), world.stateAt(support.relative(Direction.NORTH)));
        // Source water waterlogs it.
        world = new World(); world.states.put(ABOVE, state("water"));
        place(world, "ice_crystal", FLOOR, Direction.UP);
        assertEquals("true", value(world.stateAt(ABOVE), "waterlogged"));
    }

    @Test void anIcicleIsAttachedWhereItStartsItsColumn() {
        // IcicleBlock#getStateForPlacement: the speleothem state with attached = isStalactiteStartPos || isStalagmiteStartPos.
        var world = new World();
        place(world, "icicle", FLOOR, Direction.UP);
        int base = world.stateAt(ABOVE);
        assertEquals("up", value(base, "vertical_direction"));
        assertEquals("tip", value(base, "thickness"));
        assertEquals("true", value(base, "attached"));
        assertEquals(List.of(new Box(0.3125, 0.0, 0.3125, 0.6875, 0.6875, 0.6875)), collision(world, ABOVE));

        var second = ABOVE.relative(Direction.UP);
        place(world, "icicle", ABOVE, Direction.UP);
        assertEquals("tip", value(world.stateAt(second), "thickness"));
        assertEquals("false", value(world.stateAt(second), "attached"));
        // The first icicle thickens under the new tip and keeps the attached value it was placed with.
        assertEquals("frustum", value(world.stateAt(ABOVE), "thickness"));
        assertEquals("true", value(world.stateAt(ABOVE), "attached"));
        assertEquals(List.of(new Box(0.25, 0.0, 0.25, 0.75, 1.0, 0.75)), collision(world, ABOVE));

        var ceiling = new BlockPos(3, 67, 3);
        world = new World(); world.states.put(ceiling, state("stone"));
        place(world, "icicle", ceiling, Direction.DOWN);
        int hanging = world.stateAt(ceiling.relative(Direction.DOWN));
        assertEquals("down", value(hanging, "vertical_direction"));
        assertEquals("true", value(hanging, "attached"));
        place(world, "icicle", ceiling.relative(Direction.DOWN), Direction.DOWN);
        assertEquals("false", value(world.stateAt(ceiling.relative(Direction.DOWN, 2)), "attached"));

        // A stalagmite tip under a stalactite tip merges when the player is not sneaking.
        world = new World(); world.states.put(ceiling, state("stone"));
        place(world, "icicle", ceiling, Direction.DOWN);
        world.states.put(new BlockPos(3, 64, 3), state("stone"));
        place(world, "icicle", new BlockPos(3, 64, 3), Direction.UP);
        assertEquals("tip_merge", value(world.stateAt(new BlockPos(3, 65, 3)), "thickness"));
        assertEquals("tip_merge", value(world.stateAt(new BlockPos(3, 66, 3)), "thickness"));

        // No sturdy block or icicle behind it: the icicle is not placed.
        world = new World(); world.states.put(FLOOR, state("oak_fence"));
        place(world, "icicle", FLOOR, Direction.UP);
        assertEquals(state("air"), world.stateAt(ABOVE));
    }

    @Test void anIceBallIsThrownAndConsumedLikeASnowball() {
        // IceBallItem#use: consume(1) and SUCCESS on the client; the server spawns the projectile.
        for (String item : new String[]{"ice_ball", "snowball"}) {
            var result = SIM.simulate(new SimAction.Use(Hand.MAIN_HAND), new SimInput(new World(), owner(item, false),
                    new SimCooldowns(0, Map.of()), null, BreakSession.State.initial(ITEMS.empty()), HolderSets.Overlay.EMPTY,
                    BlockSimClientVersion.V26_4));
            assertNull(result.decline(), item);
            assertEquals(InteractionKind.SUCCESS, result.interaction().kind(), item);
            assertEquals(7, result.player().hand(Hand.MAIN_HAND).count(), item);
            assertTrue(result.writes().isEmpty(), item);
        }
    }

    private static final class World implements StubWorldView {
        final Map<BlockPos, Integer> states = new HashMap<>();
        World() { for (int x = 0; x < 7; x++) for (int z = 0; z < 7; z++) states.put(new BlockPos(x, 63, z), state("stone")); }
        void apply(SimResult result) { result.writes().forEach(w -> states.put(w.pos(), w.newState())); }
        public int stateAt(BlockPos pos) { return states.getOrDefault(pos, state("air")); }
        public boolean isLoaded(BlockPos pos) { return true; }
        public boolean isSectionEmpty(BlockPos pos) { return false; }
        public int minY() { return -64; }
        public int height() { return 384; }
        public boolean isWithinBorder(BlockPos pos) { return true; }
        public boolean creakingActiveAt(BlockPos pos) { return false; }
        public boolean waterEvaporatesAt(BlockPos pos) { return false; }
        public BlockEntityData blockEntityAt(BlockPos pos) { return null; }
    }
}
