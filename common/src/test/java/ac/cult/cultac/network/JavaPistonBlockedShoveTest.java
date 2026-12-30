package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client jumps between a wall and the piston head that pushes it against that wall. The wall stops each shove, so
 * the first move over it is the travel alone and its key input stays in deltaMovement.
 */
class JavaPistonBlockedShoveTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final int BOAT = 100;
    private static final double FALL = -0.08 * (double) 0.98F;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput JUMP_ON =
            new ServerboundPlayerInput(true, false, false, false, true, false, false);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theTravelOverTheWallKeepsItsInput(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            PredictionResult next = overWall(f, 0.0);
            assertTrue(exact(next), "next " + describe(next));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aLongerMoveOverTheWallFlags(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            PredictionResult next = overWall(f, -0.01);
            assertFalse(next.getFlags().isEmpty(), "next " + describe(next));
        }
    }

    /**
     * The client walks away from a wall and the block it walks at pushes it back against the wall. Entity#move zeroes
     * the axis of deltaMovement the wall cuts, so the next travel starts from its key input alone.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theWallTakesTheSpeedAwayFromIt(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            double back = pushedAgainstTheWall(f);
            for (int pass = 0; pass < 2; pass++) {
                PredictionResult next = f.tick(new Vec3(1.7 + back, FLOOR_Y, 0.5), true);
                assertTrue(exact(next), "pass " + pass + " " + describe(next));
            }
        }
    }

    /** Entity#collide also stops a pass at a boat, over the client or beside it. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,false", "V_26_1,false", "V_26_2,false",
        "V_1_21_11,true", "V_26_1,true", "V_26_2,true"
    })
    void aBoatEndsTheShove(ClientVersion version, boolean up) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Vec3 at = nextToABoat(f, up);
            // The push fits 0.2 before the boat, and the next pass moves the client nowhere.
            Vec3 moved = up ? at.add(0, 2.0 - (double) 1.8F, 0) : at.add(0.2, 0, 0);
            for (int pass = 0; pass < 2; pass++) {
                PredictionResult next = f.tick(moved, !up);
                assertTrue(exact(next), "pass " + pass + " " + describe(next));
            }
        }
    }

    /**
     * The lift clears the ground of a client below the edge of a boat too, so it neither jumps in the next travel nor
     * steps out from below the boat with ground friction.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aJumpAfterALiftBelowABoatFlags(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Vec3 at = nextToABoat(f, true, new Vec3((double) (1.375F / 2.0F) + 0.25, 2.25, 0));
            f.player.xRot = 90.0F;
            var jumps = new ServerboundPlayerInput(true, false, false, false, true, false, false);
            f.input(jumps);
            double air = ClientMoveInput.of(f, jumps, 1.0F, 0.02F, 90.0F).x;
            double x = ClientMoveInput.of(f, jumps, 1.0F, 0.1F, 90.0F).x;
            double y = 0.42F;
            boolean flagged = false;
            // The block has two passes, and the jump goes on after them.
            for (int tick = 0; tick < 4 && !flagged; tick++) {
                at = at.add(x, y, 0);
                flagged = !f.tick(at, false).getFlags().isEmpty();
                x = x * (tick == 0 ? 0.6F * 0.91F : 0.91F) + air;
                y = (y - 0.08) * (double) 0.98F;
            }
            assertTrue(flagged, "the client jumped");
        }
    }

    /** The client walks towards the boat the block pushes it against, which ends its travel as well. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theClientWalksIntoTheBoat(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Vec3 at = nextToABoat(f, false).add(0.2, 0, 0);
            f.player.xRot = -90.0F;
            f.input(FORWARD);
            for (int tick = 0; tick < 4; tick++) {
                PredictionResult next = f.tick(at, true);
                assertTrue(exact(next), "tick " + tick + " " + describe(next));
            }
        }
    }

    /**
     * The block comes down on the head of a client on a slab, and the slab ends the push. Entity#move zeroes the fall
     * with it, so the next travel moves nothing and lands nowhere, and the one after it lands.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theFloorEndsAPushDown(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            BlockPos base = new BlockPos(0, FLOOR_Y + 4, 0);
            int piston = REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "down");
            f.player.compensatedWorld.updateBlock(base, piston);
            f.player.compensatedWorld.updateBlock(base.below(), BlockIds.STONE.defaultState());
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(0, FLOOR_Y, 0),
                    REGISTRY.block("minecraft:smooth_stone_slab").defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            Vec3 at = new Vec3(0.5, FLOOR_Y + 0.5, 0.5);
            f.place(at, new Vec3(0, FALL, 0));
            f.player.onGround = f.player.lastOnGround = true;
            f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
            JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.DOWN.get3DDataValue(), piston);
            boolean[] grounds = {true, true, false, true};
            for (int tick = 0; tick < grounds.length; tick++) {
                PredictionResult next = f.tick(at, grounds[tick]);
                assertTrue(exact(next), "tick " + tick + " " + describe(next));
            }
        }
    }

    /** The boat ends the lift, and the travel after it falls or stands. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,0.65,false", "V_1_21_11,1.0,false", "V_1_21_11,1.2,true",
        "V_26_1,0.65,false", "V_26_1,1.0,false", "V_26_1,1.2,true",
        "V_26_2,0.65,false", "V_26_2,1.0,false", "V_26_2,1.2,true"
    })
    void aRiseUnderTheBoatFlags(ClientVersion version, double rise, boolean onGround) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            PredictionResult risen = f.tick(nextToABoat(f, true).add(0, rise, 0), onGround);
            assertFalse(risen.getFlags().isEmpty(), describe(risen));
        }
    }

    /** The client standing 0.2 from a boat at the end of the tick whose pass pushes it there. */
    private static Vec3 nextToABoat(JavaTickFixture f, boolean up) throws Exception {
        double boat = (double) (1.375F / 2.0F);
        return nextToABoat(f, up, up ? new Vec3(0, 2, 0) : new Vec3((double) (0.6F / 2.0F) + 0.2 + boat, 0, 0));
    }

    /** With the boat at {@code boat} from the client. */
    private static Vec3 nextToABoat(JavaTickFixture f, boolean up, Vec3 boat) throws Exception {
        BlockPos base = up ? new BlockPos(0, FLOOR_Y - 2, 0) : new BlockPos(-1, FLOOR_Y, 0);
        Direction facing = up ? Direction.UP : Direction.EAST;
        int piston = REGISTRY.with(
                REGISTRY.block("minecraft:piston").defaultState(), "facing", up ? "up" : "east");
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(base.relative(facing), BlockIds.STONE.defaultState());
        Vec3 at = new Vec3(up ? 0.5 : 1.0 + (double) (0.6F / 2.0F), FLOOR_Y, 0.5);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, at.add(boat), 0, 0, 0);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        f.place(at, new Vec3(0, FALL, 0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        PredictionResult still = f.tick(at, true);
        assertTrue(exact(still), "still " + describe(still));
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, facing.get3DDataValue(), piston);
        PredictionResult before = f.tick(at, true);
        assertTrue(exact(before), "before " + describe(before));
        return at;
    }

    /** The client in the tick whose pass pushes it against the wall; its next travel. */
    private static double pushedAgainstTheWall(JavaTickFixture f) throws Exception {
        BlockPos base = new BlockPos(-1, FLOOR_Y, 0);
        int piston = REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "east");
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), BlockIds.STONE.defaultState());
        f.player.compensatedWorld.updateBlock(new BlockPos(2, FLOOR_Y, 0), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = 90.0F;
        f.input(FORWARD);
        double step = ClientMoveInput.of(f, FORWARD, 1.0F, 0.1F, 90.0F).x;
        Vec3 at = new Vec3(1.5, FLOOR_Y, 0.5);
        f.place(at.add(-step, 0, 0), new Vec3(0, FALL, 0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.EAST.get3DDataValue(), piston);
        PredictionResult walked = f.tick(at, true);
        assertTrue(exact(walked), "walked " + describe(walked));
        return ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 90.0F).x;
    }

    private static PredictionResult overWall(JavaTickFixture f, double extra) throws Exception {
        BlockPos base = new BlockPos(0, FLOOR_Y, 1);
        int piston = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "north");
        f.player.compensatedWorld.updateBlock(base, piston);
        for (int x = -1; x <= 1; x++) {
            f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, -1), BlockIds.STONE.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = 180.0F;
        f.player.yRot = 0.0F;
        Vec3 at = new Vec3(0.5, FLOOR_Y, 0.6F / 2.0F);
        f.place(at, new Vec3(0, FALL, 0));
        f.player.onGround = f.player.lastOnGround = true;
        PredictionResult rest = f.tick(at, true);
        assertTrue(exact(rest), "rest " + describe(rest));
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.NORTH.get3DDataValue(), piston);

        f.input(JUMP_ON);
        Vec3 input = ClientMoveInput.of(f, JUMP_ON, 1.0F, 0.02F, 180.0F);
        double rise = 0.42F;
        double z = 0.0;
        for (int tick = 0; tick < 4; tick++) {
            // Entity#collide moves along Y first, so the third rise clears the wall for its own Z move.
            z = tick < 2 ? 0.0 : z * 0.91F + input.z;
            boolean last = tick == 3;
            at = at.add(0, rise, last ? z + extra : z);
            PredictionResult moved = f.tick(at, false);
            if (last) return moved;
            assertTrue(exact(moved), "tick " + tick + " " + describe(moved));
            rise = (rise - 0.08) * (double) 0.98F;
        }
        throw new AssertionError();
    }
}
