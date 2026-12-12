package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.bedrock.player.BedrockPlayerState;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldStageBuilder;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.collisions.ClientBlockShapes;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.VoxelShapeCollisionBox;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import ac.cult.cultac.utils.latency.CompensatedWorld.ClientboundDimensionData;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * SupportScan and Collisions#hasState produce identical results to brute-force cell-by-cell scans across air variants,
 * full blocks, slabs, stairs, scaffolding, fences, honey blocks, versioned overrides, empty sections, and Bedrock.
 */
class SupportScanCollisionsParityTest {
    private static final BlockRegistry BLOCKS = DataTables.defaults().registry();

    private record Visit(int state, int x, int y, int z) {}

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_2", "V_1_21_5", "V_1_21_11", "V_26_3"})
    void supportScanMatchesBruteForceAcrossBlockTypesAndVersions(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            verifySupportMatrix(f.player);
        }
    }

    @Test
    void supportScanMatchesBruteForceOnBedrock() {
        OfflineCultTestBootstrap.installConfig();
        UUID uuid = UUID.randomUUID();
        User user = TestUsers.create(
                new User.Profile(uuid, ".Support_Bedrock"),
                new EmbeddedChannel(),
                OfflineCultTestBootstrap.platformConnection());
        CultPlayer player = new CultPlayer(user, MovementPlatform.BEDROCK, new BedrockPlayerState(uuid));
        user.bind(Mockito.mock(PlatformPlayer.class));
        try {
            player.compensatedWorld.ensureValidationChunkLoaded(0, 0);
            player.compensatedWorld.ensureValidationChunkLoaded(-1, -1);
            verifySupportMatrix(player);
        } finally {
            Object channel = player.user.getChannel();
            player.onRemove();
            if (channel instanceof EmbeddedChannel embedded) {
                embedded.runPendingTasks();
                embedded.finishAndReleaseAll();
            }
        }
    }

    @Test
    void hasStateMatchesBruteForceAcrossSectionsFiltersAndOverloads() throws Exception {
        try (var f = new JavaTickFixture()) {
            CultPlayer player = f.player;
            CompensatedWorld world = player.compensatedWorld;
            JavaTickFixture.setField(CompensatedWorld.class, world, "minHeight", -64);
            JavaTickFixture.setField(CompensatedWorld.class, world, "maxHeight", 320);
            JavaTickFixture.setField(CompensatedWorld.class, world, "clientMinHeight", -64);
            JavaTickFixture.setField(CompensatedWorld.class, world, "clientMaxHeight", 320);
            JavaTickFixture.setField(
                    CompensatedWorld.class,
                    world,
                    "lastClientboundDimension",
                    new ClientboundDimensionData("minecraft:overworld", -64, 320));
            world.clearChunks();
            for (int cx = -1; cx <= 1; cx++) {
                for (int cz = -1; cz <= 1; cz++) {
                    world.ensureValidationChunkLoaded(cx, cz);
                }
            }
            int air = state("minecraft:air");
            int caveAir = state("minecraft:cave_air");
            int voidAir = state("minecraft:void_air");
            int stone = BlockIds.STONE.defaultState();
            int honey = BlockIds.HONEY_BLOCK.defaultState();
            int bubble = BlockIds.BUBBLE_COLUMN.defaultState();
            int portal = BlockIds.NETHER_PORTAL.defaultState();

            // Populate negative Y section (-32..-17), section 0 (0..15), and section 4 (64..79); leave others empty.
            world.updateBlock(-2, -18, -2, stone);
            world.updateBlock(-1, -17, -1, honey);
            world.updateBlock(0, -16, 0, caveAir);
            world.updateBlock(1, 0, 1, voidAir);
            world.updateBlock(2, 1, 2, bubble);
            world.updateBlock(15, 64, 15, stone);
            world.updateBlock(16, 65, 16, portal);
            world.updateBlock(17, 66, 17, air);

            List<SimpleCollisionBox> boxes = List.of(
                    new SimpleCollisionBox(-3.5, -20.0, -3.5, 3.5, 4.0, 3.5),
                    new SimpleCollisionBox(14.0, 62.0, 14.0, 18.0, 68.0, 18.0),
                    new SimpleCollisionBox(-2.0, 16.0, -2.0, 2.0, 31.0, 2.0), // empty section
                    new SimpleCollisionBox(0.0, -200.0, 0.0, 2.0, -100.0, 2.0), // below minHeight
                    new SimpleCollisionBox(0.0, 400.0, 0.0, 2.0, 500.0, 2.0)); // above maxHeight

            List<IntPredicate> filters = List.of(
                    s -> BlockIds.is(s, BlockIds.HONEY_BLOCK),
                    s -> BlockIds.is(s, BlockIds.BUBBLE_COLUMN),
                    s -> BlockIds.is(s, BlockIds.NETHER_PORTAL),
                    s -> BlockIds.is(s, BlockIds.STONE),
                    s -> !BLOCKS.facts(s).has(StateFacts.AIR));

            for (SimpleCollisionBox box : boxes) {
                assertHasStateParity(player, box, null, -1);
                assertHasStateParity(player, box, null, 1);
                for (IntPredicate filter : filters) {
                    assertHasStateParity(player, box, filter, -1);
                    assertHasStateParity(player, box, filter, 1);
                }
            }

            assertTrue(Collisions.hasState(
                    player,
                    new SimpleCollisionBox(-3, -20, -3, 3, 4, 3),
                    s -> BlockIds.is(s, BlockIds.HONEY_BLOCK),
                    (s, pos) -> true));
            assertFalse(Collisions.hasState(
                    player,
                    new SimpleCollisionBox(14, 62, 14, 18, 68, 18),
                    s -> BlockIds.is(s, BlockIds.BUBBLE_COLUMN),
                    (s, pos) -> true));
        }
    }

    private static void verifySupportMatrix(CultPlayer player) {
        CompensatedWorld world = player.compensatedWorld;
        int air = state("minecraft:air");
        int caveAir = state("minecraft:cave_air");
        int voidAir = state("minecraft:void_air");
        int stone = BlockIds.STONE.defaultState();
        int bottomSlab = BLOCKS.with(BLOCKS.block("minecraft:stone_slab").defaultState(), "type", "bottom");
        int topSlab = BLOCKS.with(BLOCKS.block("minecraft:stone_slab").defaultState(), "type", "top");
        int stairs = state("minecraft:oak_stairs");
        int scaffolding = state("minecraft:scaffolding");
        int fence = state("minecraft:oak_fence");
        int honey = BlockIds.HONEY_BLOCK.defaultState();
        int soulSand = state("minecraft:soul_sand");
        int torch = state("minecraft:torch");
        int water = state("minecraft:water");
        int powderSnow = BlockIds.POWDER_SNOW.defaultState();
        int paleMoss = BLOCKS.with(BlockIds.PALE_MOSS_CARPET.defaultState(), "bottom", "false");
        int pitcherUpper = BLOCKS.with(
                BLOCKS.with(BlockIds.PITCHER_CROP.defaultState(), "age", "0"), "half", "upper");

        for (int x = -2; x <= 6; x++) {
            for (int y = FLOOR_Y - 2; y <= FLOOR_Y + 3; y++) {
                for (int z = -2; z <= 6; z++) {
                    int fill = ((x + y + z) & 3) == 0 ? caveAir : ((x + y + z) & 3) == 1 ? voidAir : air;
                    world.updateBlock(x, y, z, fill);
                }
            }
        }

        world.updateBlock(0, FLOOR_Y - 1, 0, stone);
        world.updateBlock(1, FLOOR_Y - 1, 0, honey);
        world.updateBlock(2, FLOOR_Y - 1, 0, bottomSlab);
        world.updateBlock(3, FLOOR_Y - 1, 0, topSlab);
        world.updateBlock(4, FLOOR_Y - 1, 0, stairs);
        world.updateBlock(5, FLOOR_Y - 1, 0, soulSand);

        world.updateBlock(0, FLOOR_Y - 1, 2, fence);
        world.updateBlock(1, FLOOR_Y - 1, 2, scaffolding);
        world.updateBlock(2, FLOOR_Y - 1, 2, powderSnow);
        world.updateBlock(3, FLOOR_Y - 1, 2, torch);
        world.updateBlock(4, FLOOR_Y - 1, 2, water);
        world.updateBlock(5, FLOOR_Y - 1, 2, paleMoss);

        world.updateBlock(0, FLOOR_Y - 1, 4, stone);
        world.updateBlock(1, FLOOR_Y - 1, 4, stone);
        world.updateBlock(0, FLOOR_Y - 1, 5, stone);
        world.updateBlock(1, FLOOR_Y - 1, 5, stone);
        world.updateBlock(3, FLOOR_Y - 1, 4, pitcherUpper);
        world.updateBlock(4, FLOOR_Y, 4, bottomSlab);
        world.updateBlock(5, FLOOR_Y - 1, 5, fence);

        WorldStageBuilder builder = new WorldStageBuilder();
        double[] xs = {0.5, 1.0 - 1.0E-8, 1.0, 1.5, 2.5, 3.5, 4.5, 5.5};
        double[] ys = {FLOOR_Y - 0.5, FLOOR_Y, FLOOR_Y + 0.5, FLOOR_Y + 0.875, FLOOR_Y + 1.0};
        double[] zs = {0.5, 2.5, 4.5, 5.0};

        for (boolean sneaking : new boolean[] {false, true}) {
            player.isSneaking = sneaking;
            for (double y : ys) {
                for (double x : xs) {
                    for (double z : zs) {
                        player.x = x;
                        player.y = y;
                        player.z = z;
                        SimpleCollisionBox pose = new SimpleCollisionBox(x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3);
                        Vec3 ownPos = new Vec3(x, y, z);

                        MainSupportingBlockData previous = new MainSupportingBlockData(new BlockPos(0, FLOOR_Y - 1, 0), true);
                        MainSupportingBlockData actual = builder.findMainSupportingBlockPos(
                                player, previous, 0.1, -0.1, pose, true, ownPos);
                        BlockPos expected = referenceMainSupportingBlock(
                                player, 0.1, -0.1, pose, ownPos);

                        assertEquals(
                                expected,
                                actual.getBlockPos(),
                                () -> "mismatch at (" + x + ", " + y + ", " + z + ") sneaking=" + sneaking);
                    }
                }
            }
        }
    }

    private static BlockPos referenceMainSupportingBlock(
            CultPlayer player, double lastMoveX, double lastMoveZ, SimpleCollisionBox maxPose, Vec3 ownPosition) {
        double minX = maxPose.minX, minY = maxPose.minY - 1.0E-6D, minZ = maxPose.minZ;
        double maxX = maxPose.maxX, maxY = maxPose.minY, maxZ = maxPose.maxZ;
        BlockPos found = referenceFindSupportingBlock(player, minX, minY, minZ, maxX, maxY, maxZ, ownPosition);
        if (found == null) {
            found = referenceFindSupportingBlock(
                    player,
                    minX - lastMoveX,
                    minY,
                    minZ - lastMoveZ,
                    maxX - lastMoveX,
                    maxY,
                    maxZ - lastMoveZ,
                    ownPosition);
        }
        return found;
    }

    /** Brute-force reference matching the original SupportScan with no air filter, no pruning, and no fast paths. */
    private static BlockPos referenceFindSupportingBlock(
            CultPlayer player,
            double minX,
            double minY,
            double minZ,
            double maxX,
            double maxY,
            double maxZ,
            Vec3 ownPosition) {
        SimpleCollisionBox searchBox = new SimpleCollisionBox(minX, minY, minZ, maxX, maxY, maxZ);
        int cellMinX = (int) Math.floor(minX - 1.0E-7) - 1;
        int cellMinY = (int) Math.floor(minY - 1.0E-7) - 1;
        int cellMinZ = (int) Math.floor(minZ - 1.0E-7) - 1;
        int cellMaxX = (int) Math.floor(maxX + 1.0E-7) + 1;
        int cellMaxY = (int) Math.floor(maxY + 1.0E-7) + 1;
        int cellMaxZ = (int) Math.floor(maxZ + 1.0E-7) + 1;

        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int y = cellMinY; y <= cellMaxY; y++) {
            for (int z = cellMinZ; z <= cellMaxZ; z++) {
                for (int x = cellMinX; x <= cellMaxX; x++) {
                    int block = player.compensatedWorld.getBlockStateIdAt(x, y, z);
                    int outer = (x == cellMinX || x == cellMaxX ? 1 : 0)
                            + (y == cellMinY || y == cellMaxY ? 1 : 0)
                            + (z == cellMinZ || z == cellMaxZ ? 1 : 0);
                    if (outer == 3
                            || outer == 1 && !BLOCKS.facts(block).has(StateFacts.LARGE_COLLISION)
                            || outer == 2 && !BlockIds.is(block, BlockIds.MOVING_PISTON)) continue;

                    CollisionBox collision = ClientBlockShapes.movement(player, block, x, y, z);
                    boolean fullBlock = collision instanceof VoxelShapeCollisionBox voxel
                            ? voxel.usesStrictFullBlockIntersection()
                            : collision.isFullBlock();
                    boolean intersects = !player.isBedrockMovement() && fullBlock
                            ? searchBox.intersects(x, y, z, x + 1.0, y + 1.0, z + 1.0)
                            : collision.isIntersected(searchBox);
                    if (!intersects) continue;

                    double dx = x + 0.5 - ownPosition.x;
                    double dy = y + 0.5 - ownPosition.y;
                    double dz = z + 0.5 - ownPosition.z;
                    double distance = dx * dx + dy * dy + dz * dz;
                    if (distance < bestDistance) {
                        best = new BlockPos(x, y, z);
                        bestDistance = distance;
                    } else if (distance == bestDistance) {
                        BlockPos pos = new BlockPos(x, y, z);
                        if (best == null || best.compareTo(pos) < 0) {
                            best = pos;
                            bestDistance = distance;
                        }
                    }
                }
            }
        }
        return best;
    }

    private static void assertHasStateParity(
            CultPlayer player, SimpleCollisionBox box, IntPredicate filter, int stopAt) {
        List<Visit> expected = new ArrayList<>();
        boolean expectedResult = referenceHasState(player, box, filter, stopAt, expected);

        List<Visit> actualPos = new ArrayList<>();
        boolean actualPosResult = filter == null
                ? Collisions.hasState(player, box, (state, pos) -> {
                    actualPos.add(new Visit(state, pos.getX(), pos.getY(), pos.getZ()));
                    return actualPos.size() == stopAt;
                })
                : Collisions.hasState(player, box, filter, (state, pos) -> {
                    actualPos.add(new Visit(state, pos.getX(), pos.getY(), pos.getZ()));
                    return actualPos.size() == stopAt;
                });
        assertEquals(expectedResult, actualPosResult);
        assertEquals(expected, actualPos);

        List<Visit> actualAt = new ArrayList<>();
        boolean actualAtResult = filter == null
                ? Collisions.hasState(player, box, (state, x, y, z) -> {
                    actualAt.add(new Visit(state, x, y, z));
                    return actualAt.size() == stopAt;
                })
                : Collisions.hasState(player, box, filter, (state, x, y, z) -> {
                    actualAt.add(new Visit(state, x, y, z));
                    return actualAt.size() == stopAt;
                });
        assertEquals(expectedResult, actualAtResult);
        assertEquals(expected, actualAt);
    }

    private static boolean referenceHasState(
            CultPlayer player, SimpleCollisionBox box, IntPredicate filter, int stopAt, List<Visit> out) {
        CompensatedWorld world = player.compensatedWorld;
        int minBlockX = (int) Math.floor(box.minX);
        int maxBlockX = (int) Math.floor(box.maxX);
        int minBlockY = (int) Math.floor(box.minY);
        int maxBlockY = (int) Math.floor(box.maxY);
        int minBlockZ = (int) Math.floor(box.minZ);
        int maxBlockZ = (int) Math.floor(box.maxZ);
        int minSection = world.getMinHeight() >> 4;
        int minY = Math.max(minSection << 4, minBlockY);
        int maxY = Math.min(world.getMaxHeight() - 1, maxBlockY);

        for (int cz = minBlockZ >> 4; cz <= maxBlockZ >> 4; cz++) {
            int minZ = cz == (minBlockZ >> 4) ? minBlockZ & 15 : 0;
            int maxZ = cz == (maxBlockZ >> 4) ? maxBlockZ & 15 : 15;
            for (int cx = minBlockX >> 4; cx <= maxBlockX >> 4; cx++) {
                int minX = cx == (minBlockX >> 4) ? minBlockX & 15 : 0;
                int maxX = cx == (maxBlockX >> 4) ? maxBlockX & 15 : 15;
                CachedChunk chunk = world.getChunk(cx, cz);
                if (chunk == null) continue;
                for (int y = minY; y <= maxY; y++) {
                    CachedSection section = chunk.getSection((y >> 4) - minSection);
                    if (section == null || section.isEmpty()) {
                        y = (y & ~15) + 15;
                        continue;
                    }
                    for (int currZ = minZ; currZ <= maxZ; currZ++) {
                        for (int currX = minX; currX <= maxX; currX++) {
                            int x = currX | (cx << 4);
                            int z = currZ | (cz << 4);
                            int data = section.getStateId(CachedChunk.index(x & 15, y & 15, z & 15));
                            if (filter != null && !filter.test(data)) continue;
                            out.add(new Visit(data, x, y, z));
                            if (out.size() == stopAt) return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static int state(String key) {
        return BLOCKS.block(key).defaultState();
    }
}
