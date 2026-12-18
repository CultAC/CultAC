package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A sticky piston facing south whose extension is still moving when it retracts. PistonBaseBlock#triggerEvent
 * first runs PistonMovingBlockEntity#finalTick on the head's moving piston, so the head is air before
 * PistonStructureResolver runs, and the stone two blocks ahead is pulled one block north.
 */
class JavaStickyPistonRetractMidExtendTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double FALL = 0.0784000015258789;
    private static final int TOP = FLOOR_Y + 3;
    private static final BlockPos PISTON = new BlockPos(0, TOP - 1, -2);
    private static final BlockPos HEAD = new BlockPos(0, TOP - 1, -1);
    private static final BlockPos STONE = new BlockPos(0, TOP - 1, 0);
    private static final int STICKY_PISTON =
            REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "south");
    private static final int SOUTH = Direction.SOUTH.get3DDataValue();

    /**
     * The player stands on the stone (box z 0.2..0.8). The pulled stone's PistonMovingBlockEntity#getCollisionShape
     * sits at z 0..1 on the tick the event arrives and at z -0.5..0.5 on the next one, both under the player; at
     * progress 1 it reaches z -1..0 and the player falls.
     */
    @Test
    void aStonePulledFromUnderThePlayerHoldsItUpForTwoTicks() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 position = standOnStone(f);

            retractMidExtend(f);
            assertExact(f.tick(position, true));
            assertExact(f.tick(position, true));

            position = position.add(new Vec3(0, -FALL, 0));
            assertExact(f.tick(position, false));
        }
    }

    /**
     * The retraction arrives one client tick after the extension, to a client standing still that sends only its tick
     * ends: the head's PistonMovingBlockEntity sits at progress 0.5, the stone is pulled, and the client stands on it
     * for two ticks before it falls from rest.
     */
    @Test
    void aStillPlayerStandsTwoTicksOnAStonePulledATickAfterTheExtension() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 position = standOnStone(f);

            JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 0, SOUTH, STICKY_PISTON);
            assertClean(idleTick(f));
            JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 1, SOUTH, STICKY_PISTON);
            assertClean(idleTick(f));
            pullUpdates(f);
            assertClean(idleTick(f));

            position = position.add(new Vec3(0, -FALL, 0));
            assertExact(f.tick(position, false));
        }
    }

    /**
     * A client that keeps claiming the stone's top after the stone has left is rejected on the third tick, when the
     * pulled stone's PistonMovingBlockEntity reaches progress 1 and the player falls.
     */
    @Test
    void aGroundClaimHeldPastThePulledStoneIsRejected() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 position = standOnStone(f);

            retractMidExtend(f);
            assertExact(f.tick(position, true));
            assertExact(f.tick(position, true));

            assertRejected(f.tick(position, true), "GroundSpoof");
        }
    }

    /**
     * A retraction that reaches an extending block two ahead moving south finishes it in place
     * (PistonBaseBlock#triggerEvent's pistonPiece) and pulls nothing.
     */
    @Test
    void aRetractionOnAStillExtendingBlockLeavesItInPlace() throws Exception {
        try (var f = new JavaTickFixture()) {
            var world = f.player.compensatedWorld;
            world.updateBlock(PISTON, STICKY_PISTON);
            world.updateBlock(HEAD, REGISTRY.block("minecraft:stone").defaultState());
            for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff();

            JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 0, SOUTH, STICKY_PISTON);
            assertEquals("minecraft:moving_piston", REGISTRY.block(world.getBlockStateIdAt(STONE)).key());
            JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 1, SOUTH, STICKY_PISTON);

            assertEquals("minecraft:stone", REGISTRY.block(world.getBlockStateIdAt(STONE)).key());
            assertEquals("minecraft:air", REGISTRY.block(world.getBlockStateIdAt(HEAD)).key());
        }
    }

    /**
     * A sticky piston facing up pushes a rail one up, then retracts while the rail is still extending: the client
     * finishes the rail in place (BaseRailBlock#updateShape keeps it; only the server's BaseRailBlock#neighborChanged
     * drops an unsupported rail). A sticky piston facing west then extends into the rail and pushes it and the stone
     * ahead of it one block west, so the client stands on a stone the server never placed.
     */
    @Test
    void aRailFinishedInPlaceIsPushedOnWithTheStoneAheadOfIt() throws Exception {
        try (var f = new JavaTickFixture()) {
            var world = f.player.compensatedWorld;
            BlockPos upPiston = new BlockPos(0, TOP - 3, 0);
            BlockPos westPiston = new BlockPos(1, TOP - 1, 0);
            BlockPos ghost = new BlockPos(-2, TOP - 1, 0);
            int upState = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "up");
            int westState = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "west");
            world.updateBlock(upPiston, upState);
            world.updateBlock(
                    new BlockPos(0, TOP - 2, 0),
                    REGISTRY.with(REGISTRY.block("minecraft:rail").defaultState(), "shape", "north_south"));
            world.updateBlock(westPiston, westState);
            world.updateBlock(new BlockPos(-1, TOP - 1, 0), REGISTRY.block("minecraft:stone").defaultState());
            for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff();

            JavaPistonSlimeLaunchTest.blockEvent(f, upPiston, 0, Direction.UP.get3DDataValue(), upState);
            for (int tick = 0; tick < 2; tick++) world.removeInvalidPistonLikeStuff();
            JavaPistonSlimeLaunchTest.blockEvent(f, upPiston, 2, Direction.UP.get3DDataValue(), upState);
            JavaPistonSlimeLaunchTest.blockEvent(f, westPiston, 0, Direction.WEST.get3DDataValue(), westState);
            for (int tick = 0; tick < 8; tick++) world.removeInvalidPistonLikeStuff();

            assertEquals("minecraft:stone", REGISTRY.block(world.getBlockStateIdAt(ghost)).key());
            Vec3 position = new Vec3(-1.931870713470786, TOP, 0.52639908601816);
            f.place(position, new Vec3(0, -FALL, 0));
            assertExact(f.tick(position, true));
        }
    }

    private static Vec3 standOnStone(JavaTickFixture f) {
        var world = f.player.compensatedWorld;
        world.updateBlock(PISTON, STICKY_PISTON);
        world.updateBlock(STONE, REGISTRY.block("minecraft:stone").defaultState());
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff();

        Vec3 position = new Vec3(0.5, TOP, 0.5);
        f.place(position, new Vec3(0, -FALL, 0));
        assertExact(f.tick(position, true));
        return position;
    }

    /**
     * The extension and the retraction reach the client in one frame, then the server's own updates for the pull:
     * the source column empty and a moving piston at the destination, which the client already holds.
     */
    private static void retractMidExtend(JavaTickFixture f) {
        JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 0, SOUTH, STICKY_PISTON);
        JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 1, SOUTH, STICKY_PISTON);
        pullUpdates(f);
    }

    private static void pullUpdates(JavaTickFixture f) {
        var world = f.player.compensatedWorld;
        world.updateBlock(STONE, REGISTRY.block("minecraft:air").defaultState());
        world.updateBlock(
                HEAD,
                REGISTRY.with(
                        REGISTRY.with(REGISTRY.block("minecraft:moving_piston").defaultState(), "facing", "south"),
                        "type",
                        "normal"));
    }

    /** A client tick that sends only its tick end; the prediction it committed, or null. */
    private static PredictionResult idleTick(JavaTickFixture f) {
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        f.tickEnd();
        PredictionResult after = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        return after == before ? null : after;
    }

    private static void assertClean(PredictionResult result) {
        if (result != null) assertTrue(exact(result), describe(result));
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
