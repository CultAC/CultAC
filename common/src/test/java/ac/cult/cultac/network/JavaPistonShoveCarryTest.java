package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * What a player carries out of a piston's shove. The shove is an Entity#move with MoverType.PISTON of its own: it
 * leaves deltaMovement alone unless a block cuts it up or down, and Player#updatePlayerPose ran before it.
 */
class JavaPistonShoveCarryTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final int STONE = BlockIds.STONE.defaultState();
    private static final double HALF_WIDTH = 0.6F / 2.0F;
    private static final double GROUNDED_Y = -0.08 * (double) 0.98F;

    /**
     * A rising block catches a fall and lifts the player to its top. The piston's second event sets the block down at
     * once, and the player falls on through it at its own speed.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aFallTheLiftCatchesKeepsItsSpeed(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            int piston = piston("minecraft:sticky_piston", "up");
            BlockPos base = new BlockPos(0, FLOOR_Y - 2, 0);
            block(f, base, piston);
            block(f, base.relative(Direction.UP), STONE);
            settle(f);
            double fall = -0.3739;
            double y = FLOOR_Y + 0.4952;
            f.place(new Vec3(0.5, y, 0.5), new Vec3(0, fall, 0));
            event(f, base, 0, Direction.UP, piston);
            assertExact("lifted", f.tick(new Vec3(0.5, FLOOR_Y + 0.51, 0.5), false));

            event(f, base, 2, Direction.UP, piston);
            y = FLOOR_Y + 0.51 + (fall - 0.08) * (double) 0.98F;
            // LocalPlayer#moveTowardsClosestSpace steps out of the block the player is in.
            assertExact("falls on", f.tick(new Vec3(0.6, y, 0.5), false));
        }
    }

    /** Two rising blocks press the player against a ceiling, which ends its fall. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aLiftTheCeilingCutsEndsTheFall(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            int piston = piston("minecraft:piston", "up");
            for (int x = 0; x < 2; x++) {
                block(f, new BlockPos(x, FLOOR_Y - 2, 0), piston);
                block(f, new BlockPos(x, FLOOR_Y - 1, 0), STONE);
                block(f, new BlockPos(x, FLOOR_Y + 2, 0), STONE);
            }
            settle(f);
            double y = FLOOR_Y + 2 - (double) 1.8F;
            f.place(new Vec3(1.0, y, 0.5), new Vec3(0.05, GROUNDED_Y, 0));
            for (int x = 0; x < 2; x++) event(f, new BlockPos(x, FLOOR_Y - 2, 0), 0, Direction.UP, piston);
            assertExact("first pass", f.tick(new Vec3(1.05, y, 0.5), false));
            assertExact("second pass", f.tick(new Vec3(1.05 + 0.05 * 0.91F, y, 0.5), false));
        }
    }

    /**
     * A sideways shove ends at the moving block's face wherever the travel ended; the player slides on at its own
     * speed.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aSidewaysShoveLeavesTheSlide(ClientVersion version) throws Exception {
        StringBuilder bad = new StringBuilder();
        for (double speed = -0.14; speed < 0.15; speed += 0.04) {
            for (double x = 0.32; x < 1.0; x += 0.06) slide(version, x, speed, bad);
        }
        assertEquals("", bad.toString());
    }

    private static void slide(ClientVersion version, double startX, double startSpeed, StringBuilder bad)
            throws Exception {
        boolean reportsAfterPass = version.isNewerThanOrEquals(ClientVersion.V_26_3);
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            int piston = piston("minecraft:piston", "east");
            BlockPos base = new BlockPos(-1, FLOOR_Y, 0);
            block(f, base, piston);
            settle(f);
            double x = startX, speed = startSpeed;
            boolean ground = true;
            f.place(new Vec3(x, FLOOR_Y, 0.5), new Vec3(speed, GROUNDED_Y, 0));
            for (int tick = 0; tick < 5; tick++) {
                if (tick == 0) event(f, base, 0, Direction.EAST, piston);
                double face = Math.min(1, 0.5 * tick);
                if (x + speed - HALF_WIDTH < face) return;
                x += speed;
                speed *= ground ? 0.6F * 0.91F : 0.91F;
                if (Math.abs(speed) < 0.003) speed = 0;
                ground = true;
                double travelled = x;
                double front = 0.5 * (tick + 1);
                if (tick < 2 && x - HALF_WIDTH < front) {
                    x += Math.min(front - (x - HALF_WIDTH), 0.5) + 0.01;
                    ground = false;
                }
                var result = reportsAfterPass
                        ? f.tick(new Vec3(x, FLOOR_Y, 0.5), ground)
                        : f.tick(new Vec3(travelled, FLOOR_Y, 0.5), true);
                if (!exact(result)) {
                    bad.append("\nfrom ").append(startX).append(" at ").append(startSpeed).append(" tick ").append(tick)
                            .append(' ').append(describe(result));
                    return;
                }
            }
        }
    }

    /**
     * A standing player falls inside a block at head height, which leaves no pose room at its travel's end, so it stays
     * in the one it has. The piston above then presses it down to where the swimming box fits.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aShoveDownKeepsThePoseOfTheTravelsEnd(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            double y = FLOOR_Y + 0.5 - GROUNDED_Y;
            f.place(new Vec3(0.5, y, 0.5), new Vec3(0, 0, 0));
            assertExact("free", f.tick(new Vec3(0.5, y, 0.5), false));
            y += GROUNDED_Y;
            block(f, new BlockPos(0, FLOOR_Y + 1, 0), STONE);
            // Only west is free, so LocalPlayer#moveTowardsClosestSpace steps there.
            block(f, new BlockPos(1, FLOOR_Y + 1, 0), STONE);
            block(f, new BlockPos(0, FLOOR_Y + 1, 1), STONE);
            block(f, new BlockPos(0, FLOOR_Y + 1, -1), STONE);
            int piston = piston("minecraft:piston", "down");
            BlockPos base = new BlockPos(0, FLOOR_Y + 3, 0);
            block(f, base, piston);
            settle(f);
            event(f, base, 0, Direction.DOWN, piston);
            assertExact("first pass", f.tick(new Vec3(0.4, y, 0.5), false));
            y = FLOOR_Y + 2 - (double) 1.8F - 0.01;
            assertExact("pressed down", f.tick(new Vec3(0.3, y, 0.5), false));
            assertEquals(Pose.STANDING, f.player.pose);
        }
    }

    /** The shove puts the player where the pushed block lands, and the client steps out of it along the shove. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aStepOutOfThePushedBlockAddsToTheShove(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            int piston = piston("minecraft:piston", "east");
            BlockPos base = new BlockPos(-2, FLOOR_Y, 0);
            block(f, base, piston);
            block(f, base.relative(Direction.EAST), STONE);
            block(f, new BlockPos(0, FLOOR_Y, -1), STONE);
            block(f, new BlockPos(0, FLOOR_Y, 1), STONE);
            settle(f);
            f.place(new Vec3(HALF_WIDTH, FLOOR_Y, 0.5), new Vec3(0, GROUNDED_Y, 0));
            assertExact("standing", f.tick(new Vec3(HALF_WIDTH, FLOOR_Y, 0.5), true));
            event(f, base, 0, Direction.EAST, piston);
            f.statusTick(true, false);
            block(f, new BlockPos(0, FLOOR_Y, 0), STONE);
            assertExact("steps out", f.tick(new Vec3(HALF_WIDTH + 0.5 + 0.01 + 0.1, FLOOR_Y, 0.5), true));
        }
    }

    /** Entity#collide steps the shoved player up a slab; the step's rise is no landing. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aShoveUpAStepLeavesTheGround(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            int piston = piston("minecraft:piston", "east");
            BlockPos base = new BlockPos(-1, FLOOR_Y, 0);
            block(f, base, piston);
            block(f, new BlockPos(1, FLOOR_Y, 0), REGISTRY.block("minecraft:stone_slab").defaultState());
            settle(f);
            f.place(new Vec3(0.65, FLOOR_Y, 0.5), new Vec3(0, GROUNDED_Y, 0));
            event(f, base, 0, Direction.EAST, piston);
            assertExact("steps up", f.tick(new Vec3(0.5 + 0.01 + HALF_WIDTH, FLOOR_Y + 0.5, 0.5), false));
        }
    }

    private static int piston(String block, String facing) {
        return REGISTRY.with(REGISTRY.block(block).defaultState(), "facing", facing);
    }

    private static void block(JavaTickFixture f, BlockPos pos, int state) {
        f.player.compensatedWorld.updateBlock(pos, state);
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static void event(JavaTickFixture f, BlockPos base, int type, Direction facing, int state)
            throws Exception {
        JavaPistonSlimeLaunchTest.blockEvent(f, base, type, facing.get3DDataValue(), state);
    }

    private static void assertExact(String name, PredictionResult result) {
        assertTrue(exact(result), name + " " + describe(result));
    }
}
