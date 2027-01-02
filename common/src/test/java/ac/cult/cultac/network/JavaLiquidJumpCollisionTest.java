package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockDefinition;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.Phase;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A client sinking through a deep pool against a wall presses jump. LivingEntity#aiStep adds jumpInLiquid's 0.04F to
 * the delta movement before travel moves it, and Entity#collide hands that movement to Shapes#collide, which returns 0
 * for any distance under 1.0E-7 once a shape is in the swept box. At lava's terminal sink of -0.04 the jump leaves a
 * distance under that, so with the wall in the box the move's Y is 0: Entity#move sets onGround, and Entity#collide
 * steps onto a wall low enough to step.
 */
class JavaLiquidJumpCollisionTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, false);
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final List<ClientVersion> CLIENTS =
            List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3);

    /** The wall's face; the player's box touches it. */
    private static final int WALL_Z = 2;
    /** The pool's depth in blocks over the stone floor. */
    private static final int DEPTH = 4;
    private static final double DEEP_Y = FLOOR_Y + 1.5D;
    /** The feet at the jump, 0.55 under the top of a one block wall. */
    private static final double LOW_WALL_Y = FLOOR_Y + 0.45D;
    /** LivingEntity#travelInLava's fixed point: s = s * 0.5 - 0.08 / 4. */
    private static final double LAVA_SINK = -0.04D;
    /** A client whose PLAYER_INPUT keys do not decide the travel input. */
    private static final ClientVersion KEYLESS_CLIENT = ClientVersion.V_1_21_4;

    @Test
    void aJumpAtTheLavaSinkAgainstAWallLandsOnTheSpot() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = pool(client, BlockIds.LAVA, DEPTH)) {
                Vec3 position = sinkAgainstWall(f, client, DEEP_Y, LAVA_SINK, FORWARD);
                f.input(FORWARD_JUMP);
                PredictionResult jump = f.tick(position, true);
                assertTrue(exact(jump), client + " jump: " + describe(jump));
            }
        }
    }

    /** A block placed into the player's side: LocalPlayer#moveTowardsClosestSpace pushes it out as the jump lands. */
    @Test
    void aJumpAtTheLavaSinkInsideABlockLandsOnTheSpot() throws Exception {
        for (ClientVersion client : CLIENTS) {
            PredictionResult jump = jumpInsideABlock(client, 0.0D);
            assertTrue(exact(jump), client + " jump: " + describe(jump));
        }
    }

    @Test
    void aGroundedFallInsideABlockFlags() throws Exception {
        for (ClientVersion client : CLIENTS) {
            assertRejected(jumpInsideABlock(client, LAVA_SINK), "GroundSpoof");
        }
    }

    private static PredictionResult jumpInsideABlock(ClientVersion client, double fall) throws Exception {
        try (var f = pool(client, BlockIds.LAVA, 0)) {
            Vec3 start = new Vec3(0.2D, DEEP_Y - 2.0D * LAVA_SINK, 0.5D);
            f.place(start, new Vec3(0.0D, LAVA_SINK, 0.0D));
            f.input(NONE);
            Vec3 position = start.add(0.0D, LAVA_SINK, 0.0D);
            PredictionResult sink = f.tick(position, false);
            assertTrue(exact(sink), client + " sink: " + describe(sink));
            f.player.compensatedWorld.updateBlock(new BlockPos(-1, FLOOR_Y + 2, 0), BlockIds.STONE.defaultState());
            if (fall == 0.0D) f.input(JUMP);
            return f.tick(position.add(0.1D, fall, 0.0D), true);
        }
    }

    @Test
    void aJumpWithTheFeetUnderTheLavaRisesOnce() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = pool(client, BlockIds.LAVA, DEPTH)) {
                Vec3 position = sinkWithTheFeetUnderTheLava(f, client);
                f.input(JUMP);
                assertRejected(f.tick(position.add(0.0, LAVA_SINK + 2.0D * 0.04F, 0.0), false), "VerticalOffset");
            }
        }
    }

    /** Two ticks sinking beside the wall with the lava gone from the cells of the feet; the position they end at. */
    private static Vec3 sinkWithTheFeetUnderTheLava(JavaTickFixture f, ClientVersion client) {
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z < WALL_Z; z++) {
                for (int y = FLOOR_Y; y < FLOOR_Y + 2; y++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.AIR.defaultState());
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        Vec3 position = new Vec3(0.5, FLOOR_Y + 1.2D - 2.0D * LAVA_SINK, WALL_Z - (double) 0.3F);
        f.place(position, new Vec3(0.0, LAVA_SINK, 0.0));
        f.input(NONE);
        for (int tick = 0; tick < 2; tick++) {
            position = position.add(0.0, LAVA_SINK, 0.0);
            PredictionResult sink = f.tick(position, false);
            assertTrue(exact(sink), client + " sink: " + describe(sink));
        }
        return position;
    }

    /** Without known keys, the start box overlapping the wall's face holds the shape every swept box holds. */
    @Test
    void aJumpAtTheLavaSinkAgainstAWallLandsWithoutKnownKeys() throws Exception {
        try (var f = pool(KEYLESS_CLIENT, BlockIds.LAVA, DEPTH)) {
            Vec3 position = sinkAgainstWall(f, KEYLESS_CLIENT, DEEP_Y, LAVA_SINK, NONE);
            f.input(JUMP);
            PredictionResult jump = f.tick(position, true);
            assertTrue(exact(jump), KEYLESS_CLIENT + " jump: " + describe(jump));
        }
    }

    @Test
    void aJumpAtTheLavaSinkAgainstALowWallStepsOntoIt() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = pool(client, BlockIds.LAVA, 1)) {
                Vec3 position = sinkAgainstWall(f, client, LOW_WALL_Y, LAVA_SINK, FORWARD);
                f.input(FORWARD_JUMP);
                PredictionResult step = f.tick(stepped(f, position), true);
                assertTrue(exact(step), client + " step: " + describe(step));
            }
        }
    }

    @Test
    void aRiseInShallowWaterWithoutTheJumpKeyFlags() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = shallowPool(client)) {
                Vec3 position = sinkIntoShallowWater(f, client);
                assertRejected(f.tick(position.add(0.0, 0.32D, 0.0), false), "VerticalOffset");
            }
        }
    }

    private static int water(String level) {
        return DataTables.defaults().registry().with(BlockIds.WATER.defaultState(), "level", level);
    }

    /** The recorded feet before the step, and the fall that left them there, over the floor. */
    private static final double SHALLOW_Y = FLOOR_Y + 0.185483704956354D;
    private static final double SHALLOW_FALL = -0.23942140579223633D;

    private static Vec3 sinkIntoShallowWater(JavaTickFixture f, ClientVersion client) {
        Vec3 position = wallPosition(SHALLOW_Y - SHALLOW_FALL);
        f.place(position, new Vec3(0.0, SHALLOW_FALL, 0.0));
        f.input(FORWARD);
        position = new Vec3(position.x, position.y + SHALLOW_FALL, position.z);
        PredictionResult sink = f.tick(position, false);
        assertTrue(exact(sink), client + " sink: " + describe(sink));
        return position;
    }

    /** Still water of level 3 over the floor, before a row of bottom slabs at {@link #WALL_Z}. */
    private static JavaTickFixture shallowPool(ClientVersion client) throws Exception {
        var f = pool(client, BlockIds.AIR, 0);
        int water = water("3");
        int slab = DataTables.defaults().registry().block("minecraft:stone_slab").defaultState();
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), z >= WALL_Z ? slab : water);
            }
        }
        return f;
    }

    /** The step ends inside the wall, which Phase rejects. */
    @Test
    void aStepOntoAWallTallerThanTheStepFlags() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = pool(client, BlockIds.LAVA, DEPTH)) {
                Vec3 position = sinkAgainstWall(f, client, LOW_WALL_Y, LAVA_SINK, FORWARD);
                f.input(FORWARD_JUMP);
                PredictionResult step = f.tick(stepped(f, position), true);
                boolean phase = f.player.checkManager.getCheck(Phase.class).violations > 0;
                assertTrue(phase || !exact(step), client + " step: " + describe(step));
            }
        }
    }

    @Test
    void aStepWithoutJumpFlags() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = pool(client, BlockIds.LAVA, 1)) {
                Vec3 position = sinkAgainstWall(f, client, LOW_WALL_Y, LAVA_SINK, FORWARD);
                f.input(FORWARD);
                PredictionResult step = f.tick(stepped(f, position), true);
                assertFalse(exact(step), client + " step: " + describe(step));
            }
        }
    }

    /**
     * Entity#collide's step from {@code position} onto the top of the one block wall: the float step height, then the
     * forward input LivingEntity#travelInLava's moveRelative adds, free above the wall.
     */
    private static Vec3 stepped(JavaTickFixture f, Vec3 position) {
        float height = (float) (FLOOR_Y + 1 - position.y);
        Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F);
        return position.add(input.x, height, input.z);
    }

    /** Two ticks pressing into the wall at the sink speed {@code sink}; the position the next tick starts from. */
    private static Vec3 sinkAgainstWall(
            JavaTickFixture f, ClientVersion client, double endY, double sink, ServerboundPlayerInput keys) {
        Vec3 position = wallPosition(endY - 2.0D * sink);
        f.place(position, new Vec3(0.0, sink, 0.0));
        f.input(keys);
        for (int tick = 0; tick < 2; tick++) {
            position = position.add(0.0, sink, 0.0);
            PredictionResult result = f.tick(position, false);
            assertTrue(exact(result), client + " sink tick " + tick + ": " + describe(result));
        }
        return position;
    }

    private static Vec3 wallPosition(double y) {
        return new Vec3(0.5, y, WALL_Z - 0.3D);
    }

    /**
     * {@code fluid} {@link #DEPTH} blocks deep over the floor, facing +z, with a stone wall {@code wallHeight} blocks
     * high from {@link #WALL_Z} on.
     */
    private static JavaTickFixture pool(ClientVersion client, BlockDefinition fluid, int wallHeight) throws Exception {
        var f = new JavaTickFixture();
        setField(CultPlayer.class, f.player, "resolvedClientVersion", client);
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                for (int y = FLOOR_Y; y < FLOOR_Y + DEPTH; y++) {
                    boolean wall = z >= WALL_Z && y < FLOOR_Y + wallHeight;
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, y, z), wall ? BlockIds.STONE.defaultState() : fluid.defaultState());
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        return f;
    }
}
