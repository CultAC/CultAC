package ac.cult.blocksim;

import ac.cult.blocksim.behavior.ConsumableBehavior;
import ac.cult.blocksim.data.*;
import ac.cult.blocksim.engine.*;
import ac.cult.blocksim.interaction.*;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Original client action contracts, including the release on each side of every changed boundary. */
class VersionedClientActionsTest {
    private static final DataTables DATA = DataTables.defaults();
    private static final ItemRegistry ITEMS = new ItemRegistry(DATA);
    private static final BlockSimulator SIM = simulator(InteractionRegistries.defaults());
    private static final BlockPos FLOOR = new BlockPos(3, 63, 3), ABOVE = FLOOR.relative(Direction.UP);

    private static BlockSimulator simulator(InteractionRegistries registries) {
        return BlockSimulator.create(DATA, ITEMS, registries, (context, state, shape) -> true,
                new ConsumableBehavior(context -> { throw new AssertionError("Not consuming food"); }));
    }
    private static int state(String key) { return DATA.registry().block("minecraft:" + key).defaultState(); }
    private static SimPlayer owner(String item, int count, boolean creative, boolean sneaking, float yaw, float pitch, Vec3 position) {
        var player = new SimPlayer(new SimPlayer.State(position, yaw, pitch, sneaking, creative, true, false,
                creative ? SimPlayer.GameMode.CREATIVE : SimPlayer.GameMode.SURVIVAL),
                ITEMS.stack("minecraft:" + item, count), ITEMS.empty());
        return new SimPlayer(player.state(), player.inventory(), null,
                new SimPlayer.Sight(position.addScaled(new Vec3(0, 1, 0), 1.62), 5.0), null, null);
    }
    private static SimPlayer owner(String item, int count) {
        return owner(item, count, false, false, 0, 0, new Vec3(5.5, 64, 1.5));
    }
    private static SimAction.UseOn click(BlockPos pos, Direction face) {
        return new SimAction.UseOn(Hand.MAIN_HAND, new BlockHit(pos, face,
                new Vec3(pos.x() + .5 + face.x() * .5, pos.y() + .5 + face.y() * .5, pos.z() + .5 + face.z() * .5), false));
    }
    private static SimResult run(BlockSimulator simulator, World world, SimPlayer owner, BlockSimClientVersion version,
                                 SimCooldowns cooldowns, SimAction action) {
        var result = simulator.simulate(action, new SimInput(world, owner, cooldowns, null,
                BreakSession.State.initial(ITEMS.empty()), HolderSets.Overlay.EMPTY, version));
        assertNull(result.decline(), version.toString());
        return result;
    }
    private static SimResult run(World world, SimPlayer owner, BlockSimClientVersion version, SimAction action) {
        return run(SIM, world, owner, version, new SimCooldowns(0, Map.of()), action);
    }

    @Test void olderHoesAndShovelsReturnSuccessButWaitForServerBlockChanges() {
        // Native HoeItem/ShovelItem mutate inside !isClientSide; AxeItem mutates on both sides.
        for (var version : BlockSimClientVersion.values()) for (String item : new String[]{"diamond_hoe", "diamond_shovel"}) {
            var world = new World(); world.states.put(FLOOR, state("grass_block"));
            var result = run(world, owner(item, 1), version, click(FLOOR, Direction.UP));
            assertEquals(InteractionKind.SUCCESS, result.interaction().kind(), version.toString());
            assertEquals(version == BlockSimClientVersion.V26_3 ? 1 : 0, result.writes().size(), version.toString());
            if (!result.writes().isEmpty()) assertEquals(state(item.endsWith("hoe") ? "farmland" : "dirt_path"), result.writes().getFirst().newState());
        }
    }

    @Test void sneakingPreservesAxeUseWithAnOffhandBlockingItem() {
        for (var version : BlockSimClientVersion.values()) {
            var world = new World(); world.states.put(FLOOR, state("oak_log"));
            var player = owner("diamond_axe", 1, false, true, 0, 0, new Vec3(5.5, 64, 1.5));
            player.hand(Hand.OFF_HAND, ITEMS.stack("minecraft:shield", 1));
            var result = run(world, player, version, click(FLOOR, Direction.UP));
            assertEquals(InteractionKind.SUCCESS, result.interaction().kind(), version.toString());
            if (version.atLeast(BlockSimClientVersion.V26_4)) assertTrue(result.writes().isEmpty(), version.toString());
            else assertEquals(state("stripped_oak_log"), result.writes().getFirst().newState(), version.toString());
        }
    }

    @Test void campfireBlockDispatchDoesNotPreemptTheOlderShovelContract() {
        // CampfireBlock's douses_campfires branch was introduced in 26.3, before tool dispatch.
        for (var version : BlockSimClientVersion.values()) for (var face : new Direction[]{Direction.UP, Direction.DOWN}) {
            var world = new World(); world.states.put(FLOOR, state("campfire"));
            var result = run(world, owner("diamond_shovel", 1), version, click(FLOOR, face));
            boolean blockDispatch = version.atLeast(BlockSimClientVersion.V26_3);
            assertEquals(blockDispatch || face != Direction.DOWN ? InteractionKind.SUCCESS : InteractionKind.PASS,
                    result.interaction().kind(), version.toString());
            assertEquals(blockDispatch ? 1 : 0, result.writes().size(), version.toString());
            if (!result.writes().isEmpty()) assertEquals("false", DATA.registry().value(result.writes().getFirst().newState(), "lit"));
        }
    }

    @Test void harvestedBerryOutlineDrivesTheNextBucketTarget() {
        // SweetBerryBushBlock.useWithoutItem sets age=1 before 1.21.9, narrowing its outline by 1/16.
        for (var version : BlockSimClientVersion.values()) {
            var world = new World(); world.states.put(ABOVE, DATA.registry().with(state("sweet_berry_bush"), "age", "3"));
            var player = owner("air", 0, false, false, 0, 30, new Vec3(3.03, 64, 1.5));
            var harvest = run(world, player, version, click(ABOVE, Direction.NORTH));
            assertEquals(InteractionKind.SUCCESS, harvest.interaction().kind());
            assertEquals(version.protocol() < 773 ? 1 : 0, harvest.writes().size(), version.toString());
            world.apply(harvest);
            player = harvest.player(); player.hand(Hand.MAIN_HAND, ITEMS.stack("minecraft:water_bucket", 1));
            var bucket = run(world, player, version, new SimAction.Use(Hand.MAIN_HAND));
            assertEquals(new BlockPos(3, 64, version.protocol() < 773 ? 4 : 2), bucket.writes().getFirst().pos(), version.toString());
            assertEquals(state("water"), bucket.writes().getFirst().newState());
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
