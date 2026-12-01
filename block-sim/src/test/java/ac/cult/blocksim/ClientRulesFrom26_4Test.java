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

    @Test void aToolTransformStillSucceedsAndConsumesButWritesNoBlockFrom26_4() {
        // BlockTransformer#transformBlock: level.setBlock moved behind !isClientSide; consume and SUCCESS stayed.
        for (var version : new BlockSimClientVersion[]{OLD, NEW}) for (String tool : new String[]{"diamond_axe", "diamond_hoe", "diamond_shovel"}) {
            var world = new World(); world.states.put(FLOOR, state(tool.endsWith("axe") ? "oak_log" : "grass_block"));
            var result = run(world, owner(tool, 1), version, click(FLOOR, Direction.UP));
            assertEquals(InteractionKind.SUCCESS, result.interaction().kind(), version + " " + tool);
            assertEquals(from26_4(version) ? 0 : 1, result.writes().size(), version + " " + tool);
        }
        for (var version : new BlockSimClientVersion[]{OLD, NEW}) {
            var world = new World(); world.states.put(FLOOR, state("grass_block"));
            var player = owner("stick", 3);
            player.hand(Hand.MAIN_HAND).components(player.hand(Hand.MAIN_HAND).components()
                    .with("minecraft:block_transformer", com.google.gson.JsonParser.parseString("\"minecraft:shovel\"")));
            var result = run(world, player, version, click(FLOOR, Direction.UP));
            assertEquals(InteractionKind.SUCCESS, result.interaction().kind(), version.toString());
            assertEquals(2, result.player().hand(Hand.MAIN_HAND).count(), version.toString());
            assertEquals(from26_4(version) ? 0 : 1, result.writes().size(), version.toString());
        }
    }

    @Test void aMushroomIsPlacedOnACentreSupportWhateverTheLightFrom26_4() {
        // MushroomBlock#canSurvive: canSupportCenter(below, UP) from 26.4; solid render (and light) before.
        for (var version : new BlockSimClientVersion[]{OLD, NEW}) for (String below : new String[]{"stone", "glass", "oak_fence", "oak_leaves"}) {
            var world = new World(); world.states.put(FLOOR, state(below));
            var result = run(world, owner("red_mushroom", 1), version, click(FLOOR, Direction.UP));
            boolean placed = from26_4(version) ? !below.equals("oak_leaves") : below.equals("stone");
            assertEquals(placed ? 1 : 0, result.writes().size(), version + " " + below);
        }
    }

    @Test void honeySupportsWhatIsPlacedAgainstItFrom26_4() {
        // HoneyBlock#getBlockSupportShape is a full cube from 26.4; before, the inset collision shape decided.
        for (var version : new BlockSimClientVersion[]{OLD, NEW}) {
            var world = new World(); world.states.put(FLOOR, state("honey_block"));
            for (String item : new String[]{"torch", "redstone", "rail", "oak_pressure_plate"}) {
                var onTop = run(world, owner(item, 1), version, click(FLOOR, Direction.UP));
                assertEquals(from26_4(version) ? 1 : 0, onTop.writes().size(), version + " " + item);
            }
            world.states.put(ABOVE, state("honey_block"));
            var onSide = run(world, owner("ladder", 1), version, click(ABOVE, Direction.NORTH));
            assertEquals(from26_4(version) ? 1 : 0, onSide.writes().size(), version.toString());
            var level = new SimLevel(world, DATA.registry(), new ac.cult.blocksim.behavior.BehaviorRegistry(DATA), version);
            for (Direction face : Direction.values())
                assertEquals(from26_4(version), level.isFaceSturdy(state("honey_block"), ABOVE, face), version + " " + face);
        }
    }

    @Test void aWallReadsTheOutlineOfHoneyAboveItFrom26_4() {
        // WallBlock#updateShape: a wall_side_shape_override block above is tested by getShape, not getCollisionShape.
        for (var version : new BlockSimClientVersion[]{OLD, NEW}) {
            var world = new World();
            world.states.put(ABOVE.relative(Direction.NORTH), state("cobblestone_wall"));
            world.states.put(ABOVE.relative(Direction.UP), state("honey_block"));
            var placed = run(world, owner("cobblestone_wall", 1), version, click(FLOOR, Direction.UP));
            int wall = placed.writes().getFirst().newState();
            assertEquals(from26_4(version) ? "tall" : "low", DATA.registry().value(wall, "north"), version.toString());
            assertEquals("none", DATA.registry().value(wall, "south"), version.toString());

            // A block outside the tag keeps its collision shape on every client.
            world.states.put(ABOVE.relative(Direction.UP), state("stone"));
            placed = run(world, owner("cobblestone_wall", 1), version, click(FLOOR, Direction.UP));
            assertEquals("tall", DATA.registry().value(placed.writes().getFirst().newState(), "north"), version.toString());
        }
    }

    @Test void aJukeboxUnderASingleContainerIsPlacedInPlaylistModeFrom26_4() {
        // JukeboxBlock#getStateForPlacement and #updateShape: playlist_mode = JukeboxBlockEntity#isInPlaylistMode.
        for (var version : new BlockSimClientVersion[]{OLD, NEW}) {
            for (String above : new String[]{"chest", "trapped_chest", "barrel", "stone", "double"}) {
                var world = new World();
                int container = above.equals("double") ? with(state("chest"), "type", "left") : state(above);
                world.states.put(ABOVE.relative(Direction.UP), container);
                var placed = run(world, owner("jukebox", 1), version, click(FLOOR, Direction.UP));
                // The jukebox_containers tag holds the chests; a barrel is a container outside it.
                boolean playlist = from26_4(version) && above.endsWith("chest");
                assertEquals(Boolean.toString(playlist), DATA.registry().value(placed.writes().getFirst().newState(), "playlist_mode"),
                        version + " " + above);
            }
            // A container placed on a jukebox updates the jukebox's shape.
            var world = new World(); world.states.put(ABOVE, state("jukebox"));
            var placed = run(world, owner("chest", 1), version, click(ABOVE, Direction.UP));
            boolean updated = placed.writes().stream().anyMatch(write -> write.pos().equals(ABOVE)
                    && DATA.registry().value(write.newState(), "playlist_mode").equals("true"));
            assertEquals(from26_4(version), updated, version.toString());
        }
    }

    @Test void fireOutsideTheBuildHeightIsRefusedFrom26_4() {
        // BaseFireBlock#canBePlacedAt: level.isInValidBounds(pos) && state.canSurvive, or a portal.
        var top = new BlockPos(3, 319, 3);
        for (var version : new BlockSimClientVersion[]{OLD, NEW}) for (String item : new String[]{"flint_and_steel", "fire_charge"}) {
            var world = new World(); world.states.put(top, state("stone"));
            var player = owner(item, 1, false, false, 0, 90, new Vec3(3.5, 320, 3.5));
            var result = run(world, player, version, click(top, Direction.UP));
            assertTrue(result.writes().isEmpty(), version + " " + item);
            if (item.equals("flint_and_steel"))
                assertEquals(from26_4(version) ? InteractionKind.FAIL : InteractionKind.SUCCESS, result.interaction().kind(), version.toString());
            else assertEquals(from26_4(version) ? 1 : 0, result.player().hand(Hand.MAIN_HAND).count(), version.toString());

            // Inside the bounds every client lights the fire.
            world = new World();
            result = run(world, owner(item, 1), version, click(FLOOR, Direction.UP));
            assertEquals(1, result.writes().size(), version + " " + item);
        }
    }

    @Test void evaporatingWaterKeepsTheBucketFullOutsideTheBuildHeightFrom26_4() {
        // BucketItem#emptyContents: the water-evaporates branch returns false outside the valid bounds.
        var top = new BlockPos(3, 319, 3);
        for (var version : new BlockSimClientVersion[]{OLD, NEW}) {
            var world = new World(); world.evaporates = true; world.states.put(top, state("stone"));
            var player = owner("water_bucket", 1, false, false, 0, 90, new Vec3(3.5, 320, 3.5));
            var result = run(world, player, version, new SimAction.Use(Hand.MAIN_HAND));
            assertTrue(result.writes().isEmpty(), version.toString());
            assertEquals(from26_4(version) ? InteractionKind.FAIL : InteractionKind.SUCCESS, result.interaction().kind(), version.toString());
            assertEquals(from26_4(version) ? "minecraft:water_bucket" : "minecraft:bucket",
                    result.player().hand(Hand.MAIN_HAND).itemKey(), version.toString());

            // Inside the bounds the water evaporates on every client.
            world = new World(); world.evaporates = true;
            player = owner("water_bucket", 1, false, false, 0, 90, new Vec3(3.5, 64, 3.5));
            result = run(world, player, version, new SimAction.Use(Hand.MAIN_HAND));
            assertEquals("minecraft:bucket", result.player().hand(Hand.MAIN_HAND).itemKey(), version.toString());
        }
    }

    @Test void aWaterPotionOnDirtIsConsumedAndLeavesItsBottleToTheRemainderFrom26_4() {
        // PotionItem#useOn: itemStack.consume(1, player) from 26.4; ItemUtils#createFilledResult into the hand before.
        for (var version : new BlockSimClientVersion[]{OLD, NEW}) for (boolean creative : new boolean[]{false, true}) {
            var world = new World(); world.states.put(FLOOR, state("dirt"));
            var player = owner("potion", 1, creative, false, 0, 0, new Vec3(5.5, 64, 1.5));
            player.hand(Hand.MAIN_HAND).setComponent("minecraft:potion_contents", CanonicalSnbt.parse("{potion:\"minecraft:water\"}"));
            var result = run(world, player, version, click(FLOOR, Direction.UP));
            assertEquals(InteractionKind.SUCCESS, result.interaction().kind(), version + " " + creative);
            assertEquals(state("mud"), result.writes().getFirst().newState(), version + " " + creative);
            assertEquals(creative ? "minecraft:potion" : "minecraft:glass_bottle",
                    result.player().hand(Hand.MAIN_HAND).itemKey(), version + " " + creative);
            boolean bottleAdded = false;
            for (int slot = 0; slot < 36; slot++)
                if (slot != result.player().inventory().selected()
                        && result.player().inventory().get(slot).itemKey().equals("minecraft:glass_bottle")) bottleAdded = true;
            // A creative player's createFilledResult adds the bottle the inventory lacks; consume adds nothing.
            assertEquals(creative && !from26_4(version), bottleAdded, version + " " + creative);
        }
    }

    @Test void aBoatOrMinecartItemCreatesTheEntityItsStackNamesFrom26_4() {
        // BoatItem#getBoat and AbstractMinecart#createMinecart read TypedEntityData#getType of the stack from 26.4.
        for (var version : new BlockSimClientVersion[]{OLD, NEW}) {
            for (String data : new String[]{"own", "none", "pig", "raft"}) {
                var world = new World(); world.entities = true;
                var player = owner("oak_boat", 1, false, false, 0, 60, new Vec3(3.5, 64, 1.5));
                retype(player.hand(Hand.MAIN_HAND), data, "minecraft:bamboo_raft");
                var result = run(world, player, version, new SimAction.Use(Hand.MAIN_HAND));
                boolean created = !from26_4(version) || data.equals("own") || data.equals("raft");
                assertEquals(created ? InteractionKind.SUCCESS : InteractionKind.FAIL, result.interaction().kind(), version + " " + data);
            }
            for (String data : new String[]{"own", "none", "pig", "raft"}) {
                var world = new World(); world.entities = true; world.states.put(ABOVE, state("rail"));
                var player = owner("minecart", 1);
                retype(player.hand(Hand.MAIN_HAND), data, "minecraft:chest_minecart");
                var result = run(world, player, version, click(ABOVE, Direction.UP));
                boolean created = !from26_4(version) || data.equals("own") || data.equals("raft");
                assertEquals(created ? InteractionKind.SUCCESS : InteractionKind.FAIL, result.interaction().kind(), version + " " + data);
            }
        }
    }

    private static void retype(SimItemStack stack, String data, String sameFamily) {
        switch (data) {
            case "none" -> stack.components(stack.components().overlay(Components.EMPTY, Set.of("minecraft:entity_data")));
            case "pig" -> stack.setComponent("minecraft:entity_data", CanonicalSnbt.parse("{id:\"minecraft:pig\"}"));
            case "raft" -> stack.setComponent("minecraft:entity_data", CanonicalSnbt.parse("{id:\"" + sameFamily + "\"}"));
            default -> { }
        }
    }

    @Test void aLilyPadWhoseRayMissesFallsThroughToItemUseFrom26_4() {
        // PlaceOnFluidBlockItem#use returns Item#use for a missed ray; PlaceOnWaterBlockItem placed above its end.
        for (var version : new BlockSimClientVersion[]{OLD, NEW}) for (String item : new String[]{"lily_pad", "frogspawn"}) {
            var player = owner(item, 1, false, false, 0, -60, new Vec3(3.5, 80, 3.5));
            var result = run(new World(), player, version, new SimAction.Use(Hand.MAIN_HAND));
            assertEquals(from26_4(version) ? InteractionKind.PASS : InteractionKind.FAIL, result.interaction().kind(), version + " " + item);
            assertTrue(result.writes().isEmpty(), version + " " + item);

            // A ray that reaches source water places on every client.
            var world = new World(); world.states.put(FLOOR, state("water"));
            player = owner(item, 1, false, false, 0, 90, new Vec3(3.5, 64.5, 3.5));
            result = run(world, player, version, new SimAction.Use(Hand.MAIN_HAND));
            assertEquals(ABOVE, result.writes().getFirst().pos(), version + " " + item);
        }
    }

    @Test void aLilyPadNeedsSourceWaterOnEveryClient() {
        // LilyPadBlock#mayPlaceOn: is(SUPPORTS_LILY_PAD) named the source fluid before 26.4, isSourceOfType after.
        for (var version : BlockSimClientVersion.values()) {
            var level = new SimLevel(new World(), DATA.registry(), new ac.cult.blocksim.behavior.BehaviorRegistry(DATA), version);
            int pad = state("lily_pad");
            var world = new World(); world.states.put(FLOOR, state("water"));
            level = new SimLevel(world, DATA.registry(), new ac.cult.blocksim.behavior.BehaviorRegistry(DATA), version);
            assertTrue(level.behavior(pad).canSurvive(level, pad, ABOVE), version.toString());
            world.states.put(FLOOR, with(state("water"), "level", "3"));
            assertFalse(level.behavior(pad).canSurvive(level, pad, ABOVE), version.toString());
            world.states.put(FLOOR, with(state("water"), "level", "8"));
            assertFalse(level.behavior(pad).canSurvive(level, pad, ABOVE), version.toString());
        }
    }

    @Test void aMissedPickFacesDownInsteadOfNorthFrom26_4() {
        // Direction#getApproximateNearest starts from NEGATIVE_INFINITY from 26.4 and from Float.MIN_VALUE before.
        for (var version : BlockSimClientVersion.values()) {
            assertEquals(from26_4(version) ? Direction.DOWN : Direction.NORTH,
                    Direction.approximateNearest(version, new Vec3(0, 0, 0)), version.toString());
            assertEquals(Direction.UP, Direction.approximateNearest(version, new Vec3(0.1, 0.9, -0.2)), version.toString());
            assertEquals(Direction.WEST, Direction.approximateNearest(version, new Vec3(-1, 0.5, 0.5)), version.toString());
        }
    }

    @Test void aWaterloggedGrateHoldsAFallingSourceOnlyBefore26_4() {
        // WaterloggedTransparentBlock#getFluidState: getSource(true) before 26.4, getSource() from it.
        int grate = with(state("copper_grate"), "waterlogged", "true");
        int stairs = with(state("oak_stairs"), "waterlogged", "true");
        for (var version : BlockSimClientVersion.values()) {
            var fluid = DATA.registry().fluid(grate, version);
            assertTrue(fluid.isSourceOfType("minecraft:water"), version.toString());
            assertEquals(!from26_4(version), fluid.falling(), version.toString());
            assertFalse(DATA.registry().fluid(stairs, version).falling(), version.toString());
            assertEquals(8, fluid.amount(), version.toString());
        }
        int flowing = with(state("water"), "level", "3"), falling = with(state("water"), "level", "8");
        for (var version : BlockSimClientVersion.values()) {
            assertFalse(DATA.registry().fluid(flowing, version).isSource(), version.toString());
            assertEquals("minecraft:flowing_water", DATA.registry().fluid(flowing, version).legacyType());
            assertTrue(DATA.registry().fluid(falling, version).falling(), version.toString());
            assertEquals("minecraft:water", DATA.registry().fluid(state("water"), version).legacyType());
        }
    }

    /** Whether a rule-based transformer whose only rule tests {@code predicate} at the clicked block transforms it. */
    private static boolean matches(World world, BlockSimClientVersion version, String predicate) {
        world.states.put(FLOOR, state("dirt"));
        var player = owner("stick", 1);
        player.hand(Hand.MAIN_HAND).components(player.hand(Hand.MAIN_HAND).components().with("minecraft:block_transformer",
                com.google.gson.JsonParser.parseString("""
                [{"update_from_neighbors":false,"block_state_provider":{"type":"rule_based",
                  "rules":[{"if_true":%s,"then":{"id":"stone"}}]}}]
                """.formatted(predicate))));
        return run(world, player, version, click(FLOOR, Direction.UP)).interaction().kind() == InteractionKind.SUCCESS;
    }

    @Test void aFluidPredicateReadsOneTypePerLiquidAndItsStateFrom26_4() {
        // MatchingFluidsPredicate#test: fluidState.is(fluids) && statePredicate.matches(fluidState) from 26.4.
        // Before, a flowing liquid was its own fluid type and the predicate had no state.
        String above = "\"offset\":[0,1,0]";
        int source = state("water"), flowing = with(state("water"), "level", "3"), falling = with(state("water"), "level", "8");
        for (var version : new BlockSimClientVersion[]{OLD, NEW}) {
            var world = new World();
            world.states.put(ABOVE, source);
            assertTrue(matches(world, version, "{\"type\":\"matching_fluids\",\"fluids\":\"minecraft:water\"," + above + "}"), version.toString());
            assertTrue(matches(world, version, "{\"type\":\"matching_fluids\",\"fluids\":\"#minecraft:water\"," + above + "}"), version.toString());
            assertFalse(matches(world, version, "{\"type\":\"matching_fluids\",\"fluids\":\"minecraft:lava\"," + above + "}"), version.toString());
            world.states.put(ABOVE, flowing);
            assertEquals(from26_4(version),
                    matches(world, version, "{\"type\":\"matching_fluids\",\"fluids\":\"minecraft:water\"," + above + "}"), version.toString());
            assertEquals(from26_4(version),
                    matches(world, version, "{\"type\":\"matching_fluids\",\"fluids\":[\"minecraft:water\"]," + above + "}"), version.toString());
            assertTrue(matches(world, version, "{\"type\":\"matching_fluids\",\"fluids\":\"#minecraft:water\"," + above + "}"), version.toString());
        }
        String water = "{\"type\":\"matching_fluids\",\"fluids\":\"minecraft:water\"," + above + ",\"state\":";
        var world = new World();
        world.states.put(ABOVE, source);
        assertTrue(matches(world, NEW, water + "{\"source\":\"true\"}}"));
        assertFalse(matches(world, NEW, water + "{\"source\":\"false\"}}"));
        assertTrue(matches(world, NEW, water + "{\"level\":\"8\"}}"));
        assertFalse(matches(world, NEW, water + "{\"waterlogged\":\"true\"}}"));
        world.states.put(ABOVE, flowing);
        assertFalse(matches(world, NEW, water + "{\"source\":\"true\"}}"));
        assertTrue(matches(world, NEW, water + "{\"source\":\"false\",\"level\":{\"min\":\"4\",\"max\":\"6\"}}}"));
        assertFalse(matches(world, NEW, water + "{\"level\":{\"min\":\"6\"}}}"));
        assertFalse(matches(world, NEW, water + "{\"level\":{\"max\":\"nine\"}}}"));
        world.states.put(ABOVE, falling);
        assertTrue(matches(world, NEW, water + "{\"source\":\"false\",\"level\":\"8\"}}"));
        world.states.put(ABOVE, state("air"));
        assertFalse(matches(world, NEW, "{\"type\":\"matching_fluids\",\"fluids\":\"minecraft:empty\"," + above + ",\"state\":{\"source\":\"false\"}}"));
        assertTrue(matches(world, NEW, "{\"type\":\"matching_fluids\",\"fluids\":\"minecraft:empty\"," + above + "}"));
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
        boolean evaporates, entities;
        @Override public String dimensionKey() { return "minecraft:overworld"; }
        public boolean creakingActiveAt(BlockPos pos) { return false; }
        public boolean waterEvaporatesAt(BlockPos pos) { return evaporates; }
        public BlockEntityData blockEntityAt(BlockPos pos) {
            int state = stateAt(pos);
            return BlockEntityPrototypes.create(DATA.registry().block(state), state);
        }
        @Override public boolean canSpawn(ac.cult.blocksim.entity.EntityTypes.Type type) { return check(); }
        @Override public boolean hasFeature(String key) { check(); return false; }
        @Override public boolean hasPickableEntityAtEye(SimPlayer player) { check(); return false; }
        @Override public boolean hasEntityCollision(Box box, boolean boatSource) { check(); return false; }
        @Override public boolean hasBorderCollision(Box box, Vec3 source) { check(); return false; }
        @Override public boolean hasMinecartIn(Box box) { check(); return false; }
        private boolean check() {
            if (!entities) throw new IllegalStateException("Missing compensated entity queries");
            return true;
        }
    }
}
