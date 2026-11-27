package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A 26.1 client jumps in the corner of a cage whose walls are sticky-piston columns: an up-facing sticky piston, its
 * head and a copper grate on top. The walls touch the player's box on its south and west faces. The server retracts
 * every column during the jump. MovingPistonBlock#getCollisionShape gives each moving block's shape at its progress
 * (PistonMovingBlockEntity#getCollisionShape), and Entity#collide clips the move only against the shapes the box
 * meets (Shapes#collide per axis), so walls beside the box never stop the jump.
 */
class JavaPistonCageJumpTest {
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final ServerboundPlayerInput FORWARD_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, false);
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final float YAW = 12.445912F;
    private static final float PITCH = 9.821721F;
    private static final double X = 23.30000001192093;
    private static final double Z = -59.30000001192093;
    private static final List<BlockPos> WALLS = List.of(
            new BlockPos(0, FLOOR_Y - 1, 0),
            new BlockPos(1, FLOOR_Y - 1, 0),
            new BlockPos(2, FLOOR_Y - 1, 0),
            new BlockPos(-1, FLOOR_Y - 1, -1),
            new BlockPos(-1, FLOOR_Y - 1, -2),
            new BlockPos(-1, FLOOR_Y - 1, -3));

    /** A recorded jump: the cage retracts before the third tick of the jump, and the jump carries on unclipped. */
    @Test
    void aJumpBesideRetractingCageWallsIsNotClipped() throws Exception {
        try (var f = cage()) {
            f.input(JUMP);
            assertExact(f.tick(recorded(X, 66.41999998688698, Z), false));
            assertExact(f.tick(recorded(X, 66.7531999805212, Z), false));
            retract(f);
            assertExact(f.tick(recorded(X, 67.00133597911214, Z), false));
            assertExact(f.tick(recorded(X, 67.16610926093821, Z), false));
            assertExact(f.tick(recorded(X, 67.24918707874468, Z), false));
            assertExact(f.tick(recorded(X, 67.25220334025373, Z), false));
            assertExact(f.tick(recorded(X, 67.17675927506424, Z), false));
            assertExact(f.tick(recorded(X, 67.02442408821369, Z), false));
            assertExact(f.tick(recorded(X, 66.79673560066871, Z), false));
            assertExact(f.tick(recorded(X, 66.49520087700593, Z), false));
            assertExact(f.tick(recorded(X, 66.1212968405392, Z), false));
            assertExact(f.tick(recorded(X, 66.0, Z), true));
        }
    }

    /** The cage retracts one tick later, so the moving walls stand beside the box at the top of the jump. */
    @Test
    void aJumpApexBesideRetractingCageWallsIsNotClipped() throws Exception {
        try (var f = cage()) {
            f.input(JUMP);
            assertExact(f.tick(recorded(X, 66.41999998688698, Z), false));
            assertExact(f.tick(recorded(X, 66.7531999805212, Z), false));
            assertExact(f.tick(recorded(X, 67.00133597911214, Z), false));
            retract(f);
            assertExact(f.tick(recorded(X, 67.16610926093821, Z), false));
            assertExact(f.tick(recorded(X, 67.24918707874468, Z), false));
            assertExact(f.tick(recorded(X, 67.25220334025373, Z), false));
            assertExact(f.tick(recorded(X, 67.17675927506424, Z), false));
        }
    }

    /** A recorded jump while walking forward into the corner: the walls stop the walk until they retract. */
    @Test
    void aWalkIntoRetractingCageWallsFollowsTheMovingShapes() throws Exception {
        try (var f = cage()) {
            f.input(FORWARD_JUMP);
            assertExact(f.tick(recorded(X, 66.41999998688698, Z), false));
            assertExact(f.tick(recorded(X, 66.7531999805212, Z), false));
            retract(f);
            assertExact(f.tick(recorded(X, 67.00133597911214, Z), false));
            assertExact(f.tick(recorded(23.295777162653486, 67.16610926093821, -59.28086032741831), false));
            assertExact(f.tick(recorded(23.281866100039665, 67.24918707874468, -59.21780968727884), false));
        }
    }

    /** The cage retracts before the second tick of the jump, while the player has just left the floor. */
    @Test
    void aJumpBesideCageWallsRetractingAfterTakeOffIsNotClipped() throws Exception {
        try (var f = cage()) {
            f.input(JUMP);
            assertExact(f.tick(recorded(X, 66.41999998688698, Z), false));
            retract(f);
            assertExact(f.tick(recorded(X, 66.7531999805212, Z), false));
            assertExact(f.tick(recorded(X, 67.00133597911214, Z), false));
            assertExact(f.tick(recorded(X, 67.16610926093821, Z), false));
            assertExact(f.tick(recorded(X, 67.24918707874468, Z), false));
            assertExact(f.tick(recorded(X, 67.25220334025373, Z), false));
        }
    }

    /**
     * As the cage retracts, an east-facing piston above the west wall extends into the rising player's box. Each
     * Level#tickBlockEntities pass after LocalPlayer#sendPosition shoves the player east by
     * PistonMovingBlockEntity#moveCollidedEntities (the head's swept area past the box, plus 0.01) before its next
     * travel, and the jump carries on.
     */
    @Test
    void aJumpBesideRetractingCageWallsCarriesOnThroughAPistonShove() throws Exception {
        try (var f = cage()) {
            BlockPos pusher = new BlockPos(-1, FLOOR_Y + 2, -1);
            int east = REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "east");
            f.player.compensatedWorld.updateBlock(pusher, east);
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.input(JUMP);
            assertExact(f.tick(recorded(X, 66.41999998688698, Z), false));
            assertExact(f.tick(recorded(X, 66.7531999805212, Z), false));
            retract(f);
            JavaPistonSlimeLaunchTest.blockEvent(f, pusher, 0, Direction.EAST.get3DDataValue(), east);
            assertExact(f.tick(recorded(X, 67.00133597911214, Z), false));
            double first = 23.5 - (X - 0.3F) + 0.01;
            double second = 24.0 - (X + first - 0.3F) + 0.01;
            assertExact(f.tick(recorded(X + first, 67.16610926093821, Z), false));
            assertExact(f.tick(recorded(X + first + second, 67.24918707874468, Z), false));
            assertExact(f.tick(recorded(X + first + second, 67.25220334025373, Z), false));
            assertExact(f.tick(recorded(X + first + second, 67.17675927506424, Z), false));
        }
    }

    /** A client that stops rising when the walls start to move is not let off by them. */
    @Test
    void aHoverBesideRetractingCageWallsFlags() throws Exception {
        try (var f = cage()) {
            f.input(JUMP);
            assertExact(f.tick(recorded(X, 66.41999998688698, Z), false));
            assertExact(f.tick(recorded(X, 66.7531999805212, Z), false));
            retract(f);
            PredictionResult hover = f.tick(recorded(X, 66.7531999805212, Z), false);
            assertFalse(hover.getFlags().isEmpty(), describe(hover));
        }
    }

    /** A client that rises higher than its jump after the walls start to move flags. */
    @Test
    void aHigherJumpBesideRetractingCageWallsFlags() throws Exception {
        try (var f = cage()) {
            f.input(JUMP);
            assertExact(f.tick(recorded(X, 66.41999998688698, Z), false));
            assertExact(f.tick(recorded(X, 66.7531999805212, Z), false));
            retract(f);
            assertExact(f.tick(recorded(X, 67.00133597911214, Z), false));
            PredictionResult higher = f.tick(recorded(X, 67.30133597911214, Z), false);
            assertFalse(higher.getFlags().isEmpty(), describe(higher));
        }
    }

    /** The player standing in the cage's corner, every wall extended and settled. */
    private static JavaTickFixture cage() throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", ClientVersion.V_26_1);
        int piston = REGISTRY.with(
                REGISTRY.with(stickyPiston(), "extended", "true"), "facing", "up");
        int head = REGISTRY.with(
                REGISTRY.with(REGISTRY.block("minecraft:piston_head").defaultState(), "facing", "up"),
                "type",
                "sticky");
        int grate = REGISTRY.block("minecraft:copper_grate").defaultState();
        for (BlockPos wall : WALLS) {
            f.player.compensatedWorld.updateBlock(wall, piston);
            f.player.compensatedWorld.updateBlock(wall.above(), head);
            f.player.compensatedWorld.updateBlock(wall.above().above(), grate);
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = YAW;
        f.player.yRot = PITCH;
        f.place(recorded(X, 66.0, Z), new Vec3(0, -0.0784000015258789, 0));
        f.addRemotePlayer(11957, recorded(X, 66.87256193565457, Z), GameMode.SURVIVAL);
        f.addRemotePlayer(9749, recorded(X, 66.87256193565457, Z), GameMode.SURVIVAL);
        f.addRemotePlayer(10237, recorded(X, 66.04043228017974, Z), GameMode.SURVIVAL);
        return f;
    }

    /** The server's block event retracting each wall, answered by the client. */
    private static void retract(JavaTickFixture f) {
        int piston = REGISTRY.with(stickyPiston(), "facing", "up");
        for (BlockPos wall : WALLS) {
            JavaPistonSlimeLaunchTest.blockEvent(f, wall, 1, Direction.UP.get3DDataValue(), piston);
        }
    }

    private static int stickyPiston() {
        return REGISTRY.block("minecraft:sticky_piston").defaultState();
    }

    /** A recorded position, moved so the recorded floor top 66.0 is FLOOR_Y. */
    private static Vec3 recorded(double x, double y, double z) {
        return new Vec3(x - 23.0, y - 66.0 + FLOOR_Y, z + 59.0);
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
