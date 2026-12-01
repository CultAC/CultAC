package ac.cult.blocksim;

import ac.cult.blocksim.behavior.ConsumableBehavior;
import ac.cult.blocksim.data.*;
import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.engine.*;
import ac.cult.blocksim.interaction.*;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** The client rules 26.4 changed, each on the releases either side of the change. */
class ClientRulesFrom26_4Test {
    private static final DataTables DATA = DataTables.defaults();
    private static final ItemRegistry ITEMS = new ItemRegistry(DATA);
    private static final BlockSimulator SIM = BlockSimulator.create(DATA, ITEMS, InteractionRegistries.defaults(),
            (context, state, shape) -> true, new ConsumableBehavior(context -> { throw new AssertionError("Not consuming food"); }));
    private static final MiningSpeed.State MINING = new MiningSpeed.State(true, false, 0, 1, .2, -1, -1, -1);
    private static final BlockPos FLOOR = new BlockPos(3, 63, 3), ABOVE = FLOOR.relative(Direction.UP);
    private static final BlockSimClientVersion OLD = BlockSimClientVersion.V26_3, NEW = BlockSimClientVersion.V26_4;

    private static int state(String key) { return DATA.registry().block("minecraft:" + key).defaultState(); }
    private static int with(int state, String property, String value) { return DATA.registry().with(state, property, value); }
    private static boolean from26_4(BlockSimClientVersion version) { return version.atLeast(NEW); }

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
    private static SimResult run(World world, SimPlayer owner, BlockSimClientVersion version, HolderSets.Overlay tags,
                                 BreakSession.State breaking, SimAction action) {
        var result = SIM.simulate(action, new SimInput(world, owner, new SimCooldowns(0, Map.of()), MINING, breaking, tags, version));
        assertNull(result.decline(), version.toString());
        return result;
    }
    private static SimResult run(World world, SimPlayer owner, BlockSimClientVersion version, SimAction action) {
        return run(world, owner, version, HolderSets.Overlay.EMPTY, BreakSession.State.initial(ITEMS.empty()), action);
    }

    @Test void aNewDigTargetClearsTheDestroyDelayFrom26_4() {
        // MultiPlayerGameMode#startDestroyBlock: destroyDelay = 0 in the branch that starts a new target.
        for (var version : BlockSimClientVersion.values()) {
            var world = new World(); world.states.put(ABOVE, state("stone"));
            var afterStop = new BreakSession.State(false, FLOOR, null, ITEMS.empty(), 0.0F, 0.0F, 5);
            var started = run(world, owner("diamond_pickaxe", 1), version, HolderSets.Overlay.EMPTY, afterStop,
                    new SimAction.StartBreak(ABOVE, Direction.UP));
            assertTrue(started.breaking().destroying(), version.toString());
            assertEquals(List.of(new BreakSession.Packet(BreakSession.Action.START, ABOVE, Direction.UP)), started.breakActions());
            assertEquals(from26_4(version) ? 0 : 5, started.breaking().delay(), version.toString());
            var next = run(world, started.player(), version, HolderSets.Overlay.EMPTY, started.breaking(),
                    new SimAction.ContinueBreak(ABOVE, Direction.UP));
            assertEquals(from26_4(version), next.breaking().progress() > 0.0F, version.toString());
            assertEquals(from26_4(version) ? 0 : 4, next.breaking().delay(), version.toString());
        }
    }

    @Test void aCreativeDigKeepsItsDestroyDelayOnEveryClient() {
        for (var version : BlockSimClientVersion.values()) {
            var world = new World(); world.states.put(ABOVE, state("stone"));
            var player = owner("diamond_pickaxe", 1, true, false, 0, 0, new Vec3(5.5, 64, 1.5));
            var started = run(world, player, version, HolderSets.Overlay.EMPTY, BreakSession.State.initial(ITEMS.empty()),
                    new SimAction.StartBreak(ABOVE, Direction.UP));
            assertEquals(5, started.breaking().delay(), version.toString());
        }
    }

    @Test void aBrokenStackIsNoStackFrom26_4() {
        // ItemStack#validateStrict rejects isBroken from 26.4, so ItemStackTemplate#create gives the empty stack.
        var templates = new ItemTemplates(ITEMS);
        var worn = ITEMS.stack("minecraft:diamond_pickaxe", 1);
        worn.damage(worn.maxDamage() - 1);
        var broken = ITEMS.stack("minecraft:diamond_pickaxe", 1);
        broken.damage(broken.maxDamage());
        var unbreakable = broken.copy();
        unbreakable.setComponent("minecraft:unbreakable", CanonicalSnbt.parse("{}"));
        for (var version : BlockSimClientVersion.values()) {
            assertTrue(templates.valid(worn, version), version.toString());
            assertTrue(templates.valid(unbreakable, version), version.toString());
            assertEquals(!from26_4(version), templates.valid(broken, version), version.toString());

            var contents = new MutableBundleContents(new BundleContents(List.of(ItemTemplate.fromNonEmptyStack(broken))), ITEMS, version);
            assertEquals(from26_4(version) ? "minecraft:air" : "minecraft:diamond_pickaxe", contents.removeOne().itemKey(), version.toString());
        }
    }

    @Test void aBrokenUseRemainderLeavesTheHandEmptyFrom26_4() {
        // UseRemainder#convertIntoRemainder returns ItemStackTemplate#create for the used-up stack.
        for (var version : new BlockSimClientVersion[]{OLD, NEW}) {
            var player = owner("stone", 1);
            player.hand(Hand.MAIN_HAND).setComponent("minecraft:use_remainder",
                    CanonicalSnbt.parse("{id:\"minecraft:diamond_pickaxe\",count:1,components:{\"minecraft:damage\":1561}}"));
            var result = run(new World(), player, version, click(FLOOR, Direction.UP));
            assertEquals(InteractionKind.SUCCESS, result.interaction().kind(), version.toString());
            assertEquals(from26_4(version) ? "minecraft:air" : "minecraft:diamond_pickaxe",
                    result.player().hand(Hand.MAIN_HAND).itemKey(), version.toString());
        }
    }

    @Test void aTaggedNeighbourWithoutAnAxisCountsAsAnAlignedLogFrom26_4() {
        // CreakingHeartBlock#hasRequiredLogs reads neighbour.getValueOrElse(AXIS, axis) from 26.4.
        var tags = new HolderSets.Overlay(Map.of("block:minecraft:pale_oak_logs", Set.of("minecraft:pale_oak_log", "minecraft:stone")));
        var world = new World();
        world.states.put(ABOVE.relative(Direction.UP), state("stone"));
        var placed = run(world, owner("creaking_heart", 1), NEW, tags, BreakSession.State.initial(ITEMS.empty()), click(FLOOR, Direction.UP));
        assertEquals("dormant", DATA.registry().value(placed.writes().getFirst().newState(), "creaking_heart_state"));

        for (var version : BlockSimClientVersion.values()) for (String axis : new String[]{"y", "x"}) {
            world = new World();
            world.states.put(FLOOR, with(state("pale_oak_log"), "axis", axis));
            world.states.put(ABOVE.relative(Direction.UP), with(state("pale_oak_log"), "axis", axis));
            placed = run(world, owner("creaking_heart", 1), version, tags, BreakSession.State.initial(ITEMS.empty()), click(FLOOR, Direction.UP));
            assertEquals(axis.equals("y") ? "dormant" : "uprooted",
                    DATA.registry().value(placed.writes().getFirst().newState(), "creaking_heart_state"), version + " " + axis);
        }
    }

    private static final class World implements StubWorldView {
        final Map<BlockPos, Integer> states = new HashMap<>();
        World() { for (int x = 0; x < 7; x++) for (int z = 0; z < 7; z++) states.put(new BlockPos(x, 63, z), state("stone")); }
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
