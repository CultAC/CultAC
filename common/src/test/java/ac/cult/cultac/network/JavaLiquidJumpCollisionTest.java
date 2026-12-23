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
import ac.cult.cultac.protocol.ProtocolVersion;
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
    private static final ServerboundPlayerInput BACK_JUMP =
            new ServerboundPlayerInput(false, true, false, false, true, false, false);
    private static final ServerboundPlayerInput BACK =
            new ServerboundPlayerInput(false, true, false, false, false, false, false);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final List<ClientVersion> CLIENTS = List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_3);

    /** The wall's face; the player's box touches it. */
    private static final int WALL_Z = 2;
    /** The pool's depth in blocks over the stone floor. */
    private static final int DEPTH = 4;
    private static final double DEEP_Y = FLOOR_Y + 1.5D;
    /** The feet at the jump, 0.55 under the top of a one block wall. */
    private static final double LOW_WALL_Y = FLOOR_Y + 0.45D;
    /** LivingEntity#travelInLava's fixed point: s = s * 0.5 - 0.08 / 4. */
    private static final double LAVA_SINK = -0.04D;
    /** LivingEntity#travelInWater's fixed point: s = s * 0.8F - 0.08 / 16. */
    private static final double WATER_SINK = sinkInWater();
    private static final double FASTER_SINK = -0.06D;
    /** Gaps between the box and the wall's face: touching, and one tick of lava input away. */
    private static final double[] WALL_GAPS = {0.0D, 0.02D};
    /** Gaps a forward lava input of 0.02F closes: touching, and half of it. */
    private static final double[] FORWARD_REACHED_GAPS = {0.0D, 0.01D};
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

    @Test
    void aJumpAtTheWaterSinkRises() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = pool(client, BlockIds.WATER, DEPTH)) {
                Vec3 position = sinkAgainstWall(f, client, DEEP_Y, WATER_SINK, FORWARD);
                f.input(FORWARD_JUMP);
                assertRejected(f.tick(position, true), "GroundSpoof");
            }
            try (var f = pool(client, BlockIds.WATER, DEPTH)) {
                Vec3 position = sinkAgainstWall(f, client, DEEP_Y, WATER_SINK, FORWARD);
                f.input(FORWARD_JUMP);
                PredictionResult rise = f.tick(position.add(0.0, WATER_SINK + (double) 0.04F, 0.0), false);
                assertTrue(exact(rise), client + " rise: " + describe(rise));
            }
        }
    }

    @Test
    void aJumpFasterThanTheLavaSinkKeepsFalling() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = pool(client, BlockIds.LAVA, DEPTH)) {
                Vec3 position = wallPosition(DEEP_Y);
                f.place(position, new Vec3(0.0, FASTER_SINK, 0.0));
                f.input(FORWARD_JUMP);
                assertRejected(f.tick(position, true), "GroundSpoof");
            }
            try (var f = pool(client, BlockIds.LAVA, DEPTH)) {
                Vec3 position = wallPosition(DEEP_Y);
                f.place(position, new Vec3(0.0, FASTER_SINK, 0.0));
                f.input(FORWARD_JUMP);
                PredictionResult fall = f.tick(position.add(0.0, FASTER_SINK + (double) 0.04F, 0.0), false);
                assertTrue(exact(fall), client + " fall: " + describe(fall));
            }
        }
    }

    @Test
    void aJumpAtTheLavaSinkWithNothingInReachDoesNotLand() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = pool(client, BlockIds.LAVA, 0)) {
                Vec3 position = sinkInOpenLava(f, client);
                f.input(JUMP);
                assertRejected(f.tick(position, true), "GroundSpoof");
            }
            try (var f = pool(client, BlockIds.LAVA, 0)) {
                Vec3 position = sinkInOpenLava(f, client);
                f.input(JUMP);
                PredictionResult drift = f.tick(position.add(0.0, LAVA_SINK + (double) 0.04F, 0.0), false);
                assertTrue(exact(drift), client + " drift: " + describe(drift));
            }
        }
    }

    /**
     * Entity#collide gathers the shapes in the box swept along the move only, and BlockCollisions keeps those that
     * intersect it: a wall the move does not press into leaves Shapes#collide no shape, so the drift stays.
     */
    @Test
    void aJumpAtTheLavaSinkBesideAWallItDoesNotPressDoesNotLand() throws Exception {
        for (ClientVersion client : CLIENTS) {
            for (double gap : WALL_GAPS) {
                for (ServerboundPlayerInput keys : List.of(JUMP, BACK_JUMP)) {
                    String setup = client + " gap " + gap + (keys == JUMP ? " jump" : " back jump");
                    try (var f = pool(client, BlockIds.LAVA, DEPTH)) {
                        Vec3 position = sinkBesideWall(f, client, gap);
                        f.input(keys);
                        Vec3 input = ClientMoveInput.of(f, keys, 1.0F, 0.02F, 0.0F);
                        PredictionResult ground = f.tick(position.add(input.x, 0.0, input.z), true);
                        assertRejected(ground, "GroundSpoof");
                    }
                    try (var f = pool(client, BlockIds.LAVA, DEPTH)) {
                        Vec3 position = sinkBesideWall(f, client, gap);
                        f.input(keys);
                        Vec3 input = ClientMoveInput.of(f, keys, 1.0F, 0.02F, 0.0F);
                        PredictionResult drift =
                                f.tick(position.add(input.x, LAVA_SINK + (double) 0.04F, input.z), false);
                        assertTrue(exact(drift), setup + " drift: " + describe(drift));
                    }
                }
            }
        }
    }

    /** The forward input sweeps the box into the wall's face, so the shape stops the move. */
    @Test
    void aForwardJumpAtTheLavaSinkThatReachesAWallLands() throws Exception {
        for (ClientVersion client : CLIENTS) {
            for (double gap : FORWARD_REACHED_GAPS) {
                try (var f = pool(client, BlockIds.LAVA, DEPTH)) {
                    Vec3 position = sinkBesideWall(f, client, gap);
                    f.input(FORWARD_JUMP);
                    Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F);
                    PredictionResult ground = f.tick(position.add(input.x, 0.0, Math.min(input.z, gap)), true);
                    assertTrue(exact(ground), client + " gap " + gap + " ground: " + describe(ground));
                }
            }
        }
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

    /**
     * The delta carried toward the wall reaches its face, but the back input turns the move away from it, so the move's
     * swept box holds no shape.
     */
    @Test
    void aJumpCarriedTowardAWallWhileBackingAwayDoesNotLandWithoutKnownKeys() throws Exception {
        try (var f = pool(KEYLESS_CLIENT, BlockIds.LAVA, DEPTH)) {
            Vec3 forward = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F);
            double gap = 0.005D;
            Vec3 position = new Vec3(0.5, DEEP_Y, WALL_Z - (double) 0.3F - gap - forward.z);
            f.place(position, new Vec3(0.0, LAVA_SINK, 0.0));
            f.input(NONE);
            position = position.add(0.0, LAVA_SINK, 0.0);
            PredictionResult sink = f.tick(position, false);
            assertTrue(exact(sink), "sink: " + describe(sink));
            f.input(FORWARD);
            position = position.add(forward.x, LAVA_SINK, forward.z);
            PredictionResult carry = f.tick(position, false);
            assertTrue(exact(carry), "carry: " + describe(carry));
            f.input(BACK_JUMP);
            Vec3 back = ClientMoveInput.of(f, BACK, 1.0F, 0.02F, 0.0F);
            double z = forward.z * 0.5D + back.z;
            assertTrue(z < 0.0D, "move z " + z);
            assertRejected(f.tick(position.add(back.x, 0.0, z), true), "GroundSpoof");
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

    /**
     * A recorded climb out of draining water in the corner of a wall and a slab. Sinking against the wall may arm
     * jumpOutOfFluid's 0.3, but the fall lands on the slab and the step onto the wall zeroes the y velocity. With the
     * jump key released, 0.3 does not reach the wall's top.
     */
    @Test
    void aStepOutOfShallowWaterWithoutTheJumpKeyKeepsNoRise() throws Exception {
        try (var f = shallowCorner()) {
            Vec3 position = CORNER.subtract(CORNER_SINK);
            f.place(position, new Vec3(0.0, CORNER_SINK.y, CORNER_DRIFT));
            f.player.xRot = -85.78125F;
            f.input(LEFT_FORWARD_JUMP);
            PredictionResult sink = f.tick(CORNER, false);
            assertTrue(exact(sink), "sink: " + describe(sink));

            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), water("2"));
            f.player.xRot = -87.1875F;
            f.input(LEFT_FORWARD);
            position = CORNER.add(CORNER_STEP);
            PredictionResult step = f.tick(position, true);
            assertTrue(exact(step), "step: " + describe(step));

            f.input(NONE);
            // LivingEntity#travelInAir's drag of the step's move, and no rise.
            position = position.add(CORNER_STEP.x * 0.91F, 0.0, CORNER_STEP.z * 0.91F);
            PredictionResult stand = f.tick(position, true);
            assertTrue(exact(stand), "stand: " + describe(stand));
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

    private static final ServerboundPlayerInput LEFT_FORWARD =
            new ServerboundPlayerInput(true, false, true, false, false, false, false);
    private static final ServerboundPlayerInput LEFT_FORWARD_JUMP =
            new ServerboundPlayerInput(true, false, true, false, true, false, false);
    /** The recorded feet before the step, the moves around them and the z velocity the first one started with. */
    private static final Vec3 CORNER = new Vec3(0.6999999880791D, FLOOR_Y + 0.685483704956354D, 0.868234302055D);
    private static final Vec3 CORNER_SINK = new Vec3(0.0D, -0.2394214079306778D, -0.020045030662004137D);
    private static final Vec3 CORNER_STEP =
            new Vec3(0.014817666375392946D, 0.31451629504364575D, -0.03167350998046459D);
    private static final double CORNER_DRIFT = -0.007672170409932733D * 0.91F;

    /** A falling water block beside slabs, with a full block at the corner the player steps onto. */
    private static JavaTickFixture shallowCorner() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        var registry = DataTables.defaults().registry();
        int slab = registry.block("minecraft:spruce_slab").defaultState();
        int stone = BlockIds.STONE.defaultState();
        for (int z = -2; z <= 2; z++) {
            f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y, z), z > 0 ? stone : slab);
        }
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 1), slab);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), water("8"));
        f.player.compensatedWorld.updateBlock(new BlockPos(-1, FLOOR_Y, 0), water("1"));
        f.player.compensatedWorld.updateBlock(new BlockPos(-1, FLOOR_Y, 1), water("2"));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        return f;
    }

    private static int water(String level) {
        return DataTables.defaults().registry().with(BlockIds.WATER.defaultState(), "level", level);
    }

    private static final double SLAB_HEIGHT = 0.5D;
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

    /**
     * Two ticks sinking with no keys, the box's face {@code gap} from the wall's: EntityDimensions#makeBoundingBox
     * spans the float half width; the position the next tick starts from.
     */
    private static Vec3 sinkBesideWall(JavaTickFixture f, ClientVersion client, double gap) {
        Vec3 position = new Vec3(0.5, DEEP_Y - 2.0D * LAVA_SINK, WALL_Z - (double) 0.3F - gap);
        f.place(position, new Vec3(0.0, LAVA_SINK, 0.0));
        f.input(NONE);
        for (int tick = 0; tick < 2; tick++) {
            position = position.add(0.0, LAVA_SINK, 0.0);
            PredictionResult result = f.tick(position, false);
            assertTrue(exact(result), client + " gap " + gap + " sink tick " + tick + ": " + describe(result));
        }
        return position;
    }

    private static Vec3 sinkInOpenLava(JavaTickFixture f, ClientVersion client) {
        Vec3 position = new Vec3(0.5, DEEP_Y, 0.5);
        f.place(position, new Vec3(0.0, LAVA_SINK, 0.0));
        for (int tick = 0; tick < 2; tick++) {
            position = position.add(0.0, LAVA_SINK, 0.0);
            PredictionResult result = f.tick(position, false);
            assertTrue(exact(result), client + " sink tick " + tick + ": " + describe(result));
        }
        return position;
    }

    private static Vec3 wallPosition(double y) {
        return new Vec3(0.5, y, WALL_Z - 0.3D);
    }

    private static double sinkInWater() {
        double s = 0.0D;
        for (int i = 0; i < 400; i++) s = s * 0.8F - 0.08D / 16.0D;
        return s;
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
