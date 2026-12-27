package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * LocalPlayer#aiStep calls moveTowardsClosestSpace where the last tick's Level#tickBlockEntities left the client: a
 * client a piston shoved out of the way of its block is not in that block, and one shoved beside another block may be
 * in that one.
 */
class JavaPistonShoveClosestSpaceTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final BlockPos EAST = new BlockPos(-2, FLOOR_Y + 1, 0);
    private static final BlockPos SOUTH = new BlockPos(1, FLOOR_Y + 1, -2);
    private static final double HALF = 0.6F / 2.0F;
    private static final double FALL = -0.08 * (double) 0.98F;
    // PistonMovingBlockEntity#moveCollidedEntities leaves the client 0.01 past the block's face at 1.
    private static final double SHOVED = 1.0 + 0.01 + HALF;
    private static final ServerboundPlayerInput LEFT =
            new ServerboundPlayerInput(false, false, true, false, false, false, false);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aClientShovedOutOfTheWayOfABlockIsNotInIt(ClientVersion version) throws Exception {
        for (double x : new double[] {0.9, 1.0, 1.15}) {
            for (int silent = 0; silent <= 2; silent++) {
                try (var f = pushed(version, "minecraft:stone", new Vec3(x, FLOOR_Y, 0.5), silent, false)) {
                    PredictionResult result = travel(f, new Vec3(SHOVED, FLOOR_Y, 0.5), new Vec3(0, FALL, 0));
                    assertTrue(exact(result), x + " " + describe(result));
                    assertEquals(false, inBlock(result), x + " silent " + silent);
                }
            }
        }
    }

    /**
     * The first pass shoves the client a little, it travels with a key held, and the second pass shoves it out of the
     * way of the block: each travel starts where the shove before it ended, off the ground.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aClientShovedALittleAndThenOutOfTheWayTravelsFromEachShove(ClientVersion version) throws Exception {
        for (double start : new double[] {0.65, 0.75, 0.77, 0.79}) {
            try (var f = standing(version, "minecraft:stone", new Vec3(start, FLOOR_Y, 0.5), 0, false)) {
                JavaPistonSlimeLaunchTest.blockEvent(f, EAST, 0, Direction.EAST.get3DDataValue(), piston("east"));
                f.tickEnd();
                double x = 0.5 + 0.01 + HALF;
                Vec3 input = ClientMoveInput.of(f, LEFT, 1.0F, 0.02F, 0.0F);
                PredictionResult first = travel(f, new Vec3(x, FLOOR_Y, 0.5), new Vec3(0, FALL, 0));
                assertTrue(exact(first), start + " " + describe(first));
                settle(f, EAST, Direction.EAST, "east", REGISTRY.block("minecraft:stone").defaultState());
                Vec3 carried = new Vec3(input.x * 0.91F, FALL, input.z * 0.91F);
                PredictionResult second = travel(f, new Vec3(SHOVED, FLOOR_Y, 0.5 + input.z), carried);
                assertTrue(exact(second), start + " " + describe(second));
            }
        }
    }

    /** The first piston shoves the client east and the second, whose block moves in the same pass, shoves it south. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void twoPistonsShoveItOutOfTheWayOfBoth(ClientVersion version) throws Exception {
        try (var f = pushed(version, "minecraft:stone", new Vec3(1.15, FLOOR_Y, 1.1), 0, true)) {
            PredictionResult result = travel(f, new Vec3(SHOVED, FLOOR_Y, SHOVED), new Vec3(0, FALL, 0));
            assertTrue(exact(result), describe(result));
            assertEquals(false, inBlock(result));
        }
    }

    /** A slime block sets the deltaMovement along its axis to its direction before it shoves. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aSlimeBlockLaunchesItOutOfItsWay(ClientVersion version) throws Exception {
        try (var f = pushed(version, "minecraft:slime_block", new Vec3(1.15, FLOOR_Y, 0.5), 0, false)) {
            PredictionResult result = travel(f, new Vec3(SHOVED, FLOOR_Y, 0.5), new Vec3(1, FALL, 0));
            assertTrue(exact(result), describe(result));
            assertEquals(false, inBlock(result));
        }
    }

    /** The server puts a block over the client's south side: moveTowardsClosestSpace sets z to -0.1. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aClientInAnotherBlockAfterTheShoveIsPushedOutOfIt(ClientVersion version) throws Exception {
        for (boolean shoved : new boolean[] {true, false}) {
            for (String block : new String[] {"minecraft:stone", "minecraft:sand", "minecraft:shulker_box"}) {
                Vec3 start = new Vec3(shoved ? 1.15 : SHOVED, FLOOR_Y, 0.8);
                try (var f = pushed(version, "minecraft:stone", start, 0, false)) {
                    block(f, new BlockPos(1, FLOOR_Y + 1, 1), REGISTRY.block(block).defaultState());
                    PredictionResult result = travel(f, new Vec3(SHOVED, FLOOR_Y, 0.8), new Vec3(0, FALL, -0.1));
                    assertTrue(exact(result), block + " " + shoved + " " + describe(result));
                    assertEquals(true, inBlock(result), block + " " + shoved);
                }
            }
        }
    }

    private static boolean inBlock(PredictionResult result) {
        return result.getSimulationContext().getWorldData().isMightBeInBlock();
    }

    /** One travel in the air from {@code at} with the left key at yaw 0, onto the floor. */
    private static PredictionResult travel(JavaTickFixture f, Vec3 at, Vec3 velocity) {
        f.input(LEFT);
        Vec3 input = ClientMoveInput.of(f, LEFT, 1.0F, 0.02F, 0.0F);
        return f.tick(new Vec3(at.x + velocity.x + input.x, FLOOR_Y, at.z + velocity.z + input.z), true);
    }

    /** A client at {@code start} in front of a piston at head height and the block it pushes. */
    private static JavaTickFixture standing(
            ClientVersion version, String moved, Vec3 start, int silent, boolean second) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        int block = REGISTRY.block(moved).defaultState();
        block(f, EAST, piston("east"));
        block(f, EAST.relative(Direction.EAST), block);
        if (second) {
            block(f, SOUTH, piston("south"));
            block(f, SOUTH.relative(Direction.SOUTH), block);
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        f.place(start, new Vec3(0, FALL, 0));
        for (int tick = 0; tick < 3; tick++) {
            PredictionResult still = f.tick(start, true);
            assertTrue(exact(still), describe(still));
        }
        for (int tick = 0; tick < silent; tick++) f.tickEnd();
        return f;
    }

    /** {@link #standing} after both passes of the pistons, whose blocks have settled. */
    private static JavaTickFixture pushed(
            ClientVersion version, String moved, Vec3 start, int silent, boolean second) throws Exception {
        var f = standing(version, moved, start, silent, second);
        int block = REGISTRY.block(moved).defaultState();
        JavaPistonSlimeLaunchTest.blockEvent(f, EAST, 0, Direction.EAST.get3DDataValue(), piston("east"));
        if (second) {
            JavaPistonSlimeLaunchTest.blockEvent(f, SOUTH, 0, Direction.SOUTH.get3DDataValue(), piston("south"));
        }
        f.tickEnd();
        f.tickEnd();
        settle(f, EAST, Direction.EAST, "east", block);
        if (second) settle(f, SOUTH, Direction.SOUTH, "south", block);
        return f;
    }

    private static void settle(JavaTickFixture f, BlockPos piston, Direction direction, String facing, int block) {
        BlockPos head = piston.relative(direction);
        block(
                f,
                head,
                REGISTRY.with(REGISTRY.block("minecraft:piston_head").defaultState(), "facing", facing));
        block(f, head.relative(direction), block);
    }

    private static int piston(String facing) {
        return REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", facing);
    }

    private static void block(JavaTickFixture f, BlockPos pos, int state) {
        f.player.compensatedWorld.updateBlock(pos, state);
    }
}
