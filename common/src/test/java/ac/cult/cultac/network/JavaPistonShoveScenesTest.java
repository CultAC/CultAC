package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The moves of a client that pistons lift, push into a corner or push from two sides, before 26.3. */
class JavaPistonShoveScenesTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);

    private static final double SHOVE = 0.51;

    private static final double TOUCHING = 1.0 + (double) (0.6F / 2.0F);

    private enum Scene {
        /** The block the client stands on rises. */
        LIFTED(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, 0.5, 0), new Vec3(0, 1, 0)) {
            @Override
            void build(JavaTickFixture f, List<Runnable> events) {
                piston(f, events, new BlockPos(0, FLOOR_Y - 2, 0), Direction.UP);
            }
        },
        /** A wall ends the shove, and the block that pushes stops against the client. */
        INTO_A_WALL(new Vec3(TOUCHING, FLOOR_Y, 0.5), new Vec3(0.4, 0, 0)) {
            @Override
            void build(JavaTickFixture f, List<Runnable> events) {
                piston(f, events, new BlockPos(-1, FLOOR_Y, 0), Direction.EAST);
                wall(f, 2, 0);
            }
        },
        /** Two pistons push the client into the corner of two walls. */
        INTO_A_CORNER(new Vec3(TOUCHING, FLOOR_Y, TOUCHING), new Vec3(0.4, 0, 0.4)) {
            @Override
            void build(JavaTickFixture f, List<Runnable> events) {
                TWO_SIDES.build(f, events);
                wall(f, 2, 1);
                wall(f, 1, 2);
            }
        },
        /**
         * An east piston at the client's feet and a south one at its head. The second push east comes first and takes
         * the client out of the way of the block that moves south.
         */
        TWO_SIDES(new Vec3(TOUCHING, FLOOR_Y, TOUCHING), new Vec3(SHOVE, 0, SHOVE), new Vec3(1.01, 0, SHOVE)) {
            @Override
            void build(JavaTickFixture f, List<Runnable> events) {
                piston(f, events, new BlockPos(-1, FLOOR_Y, 1), Direction.EAST);
                piston(f, events, new BlockPos(1, FLOOR_Y + 1, -1), Direction.SOUTH);
            }
        },
        /** The block the client stands on rises while another pushes it east. */
        UP_AND_ASIDE(new Vec3(TOUCHING, FLOOR_Y, 0.5), new Vec3(SHOVE, 0.5, 0)) {
            @Override
            void build(JavaTickFixture f, List<Runnable> events) {
                piston(f, events, new BlockPos(1, FLOOR_Y - 2, 0), Direction.UP);
                piston(f, events, new BlockPos(-1, FLOOR_Y + 1, 0), Direction.EAST);
            }
        };

        final Vec3 at;
        /** The client's position in each packet after the first pass, from {@link #at}. */
        final Vec3[] moved;

        Scene(Vec3 at, Vec3... moved) {
            this.at = at;
            this.moved = moved;
        }

        abstract void build(JavaTickFixture f, List<Runnable> events);
    }

    /**
     * Three piston heads side by side push a client north and one pushes it east while it steps to its right, off the
     * ground. Both parts of the step stay in deltaMovement, and the next travel on the ground starts from them.
     */
    @Disabled("Not ported: 23661967")
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aStepKeepsItsSpeedThroughPushesFromTwoSides(ClientVersion version) throws Exception {
        // Any of the three heads side by side gives the whole push north.
        for (int[] north : new int[][] {{0, -1, 1}, {0, 1}, {-1, 1}, {0, -1}}) {
            try (var f = betweenHeads(version, north)) {
                Vec3 travel = airStep(f).add(airStep(f).multiply(0.91F, 0, 0.91F));
                Vec3 at = PUSHED.add(travel);
                step(f, at, true);
                // The travel through the pass started off the ground, and the ones after it start on it.
                travel = travel.multiply(0.91F, 0, 0.91F).add(groundStep(f));
                at = at.add(travel);
                step(f, at, true);
                travel = travel.multiply(0.6F * 0.91F, 0, 0.6F * 0.91F).add(groundStep(f));
                step(f, at.add(travel), true);
            }
        }
    }

    @Disabled("Not ported: 23661967")
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aMoveBesideThePushesFromTwoSidesFlags(ClientVersion version) throws Exception {
        for (Vec3 off : new Vec3[] {new Vec3(0, 0, -0.1), new Vec3(-0.045, 0, 0), new Vec3(0, 0, 0.1)}) {
            try (var f = betweenHeads(version, 0, -1, 1)) {
                Vec3 travel = airStep(f).add(airStep(f).multiply(0.91F, 0, 0.91F));
                PredictionResult result = f.tick(PUSHED.add(travel).add(off), true);
                assertFalse(result.getFlags().isEmpty(), off + " " + describe(result));
            }
        }
    }

    private static final ServerboundPlayerInput RIGHT =
            new ServerboundPlayerInput(false, false, false, true, false, false, false);

    private static final float SOUTH_WEST = 120.0F;

    /** Where the client steps from, between the heads that end their stroke at x 0 and z 3. */
    private static final Vec3 BETWEEN = new Vec3(-0.1, FLOOR_Y, 2.9);

    /** Each push ends 0.01 past the head's face. */
    private static final Vec3 PUSHED =
            new Vec3(0.01 + (double) (0.6F / 2.0F), FLOOR_Y, 3.0 - 0.01 - (double) (0.6F / 2.0F));

    private static Vec3 airStep(JavaTickFixture f) {
        return ClientMoveInput.of(f, RIGHT, 1.0F, 0.02F, SOUTH_WEST);
    }

    private static Vec3 groundStep(JavaTickFixture f) {
        return ClientMoveInput.of(f, RIGHT, 1.0F, 0.1F, SOUTH_WEST);
    }

    /** The client between the heads at the end of the tick whose pass pushes it, north by those at {@code north}. */
    private static JavaTickFixture betweenHeads(ClientVersion version, int... north) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var events = new ArrayList<Runnable>();
        for (int x : north) head(f, events, new BlockPos(x, FLOOR_Y + 1, 4), Direction.NORTH);
        head(f, events, new BlockPos(-2, FLOOR_Y + 1, 2), Direction.EAST);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.input(RIGHT);
        f.player.xRot = SOUTH_WEST;
        events.forEach(Runnable::run);
        f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(BETWEEN, Vec3.ZERO);
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.UNKNOWN);
        step(f, BETWEEN.add(airStep(f)), false);
        return f;
    }

    private static void step(JavaTickFixture f, Vec3 at, boolean onGround) {
        PredictionResult result = f.tick(at, onGround);
        assertTrue(exact(result), at + " " + describe(result));
    }

    /** A sticky piston at {@code base} with nothing in front of it, and the block event that fires it. */
    private static void head(JavaTickFixture f, List<Runnable> events, BlockPos base, Direction facing) {
        var registry = DataTables.defaults().registry();
        int piston = registry.with(
                registry.block("minecraft:sticky_piston").defaultState(),
                "facing",
                facing.name().toLowerCase(Locale.ROOT));
        f.player.compensatedWorld.updateBlock(base, piston);
        events.add(() -> {
            try {
                JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, facing.get3DDataValue(), piston);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /**
     * The second push takes the client off the edge of a block, and it falls from there. One that walks against the
     * pushing block ends its travel on that block's face.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aClientPushedOffAnEdgeFalls(ClientVersion version) throws Exception {
        for (boolean against : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                var events = new ArrayList<Runnable>();
                piston(f, events, new BlockPos(-1, FLOOR_Y + 1, 0), Direction.EAST);
                f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y, 0), BlockIds.STONE.defaultState());
                Vec3 at = new Vec3(TOUCHING, FLOOR_Y + 1, 0.5);
                fire(f, events, at);
                f.player.xRot = 90.0F;
                f.input(new ServerboundPlayerInput(against, false, false, false, false, false, false));
                double back = against ? 0.01 : 0.0;
                PredictionResult pushed = f.tick(at.add(SHOVE - back, 0, 0), true);
                assertTrue(exact(pushed), against + " pushed " + describe(pushed));
                PredictionResult off = f.tick(at.add(1.01 - back, JavaTickFixture.RESTING_Y, 0), false);
                assertTrue(exact(off), against + " off " + describe(off));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theClientMovesWithThePistons(ClientVersion version) throws Exception {
        var failed = new ArrayList<String>();
        for (Scene scene : Scene.values()) {
            for (ServerboundPlayerInput keys : List.of(NONE, JUMP)) {
                try (var f = shoved(version, scene)) {
                    f.input(keys);
                    for (Vec3 moved : scene.moved) {
                        PredictionResult result = f.tick(scene.at.add(moved), true);
                        if (!exact(result)) {
                            failed.add(scene + " " + keys.jump() + " " + moved + " " + describe(result));
                        }
                    }
                }
            }
        }
        assertTrue(failed.isEmpty(), String.join("; ", failed));
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aRiseAboveThePistonsFlags(ClientVersion version) throws Exception {
        var passed = new ArrayList<String>();
        for (Scene scene : Scene.values()) {
            for (double rise : new double[] {0.1, 0.3, 0.5, 0.6}) {
                for (boolean onGround : new boolean[] {true, false}) {
                    try (var f = shoved(version, scene)) {
                        PredictionResult risen = f.tick(scene.at.add(scene.moved[0]).add(0, rise, 0), onGround);
                        if (risen.getFlags().isEmpty()) passed.add(scene + " " + rise + (onGround ? "g" : "a"));
                    }
                }
            }
        }
        assertTrue(passed.isEmpty(), String.join("; ", passed));
    }

    /** The client standing at {@link Scene#at} at the end of the tick whose block-entity pass moves it. */
    private static JavaTickFixture shoved(ClientVersion version, Scene scene) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var events = new ArrayList<Runnable>();
        scene.build(f, events);
        fire(f, events, scene.at);
        return f;
    }

    private static void fire(JavaTickFixture f, List<Runnable> events, Vec3 at) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.input(NONE);
        f.place(at, new Vec3(0, JavaTickFixture.RESTING_Y, 0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        PredictionResult still = f.tick(at, true);
        assertTrue(exact(still), "still " + describe(still));
        events.forEach(Runnable::run);
        PredictionResult before = f.tick(at, true);
        assertTrue(exact(before), "before " + describe(before));
    }

    private static void wall(JavaTickFixture f, int x, int z) {
        for (int y = 0; y < 2; y++) {
            f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + y, z), BlockIds.STONE.defaultState());
        }
    }

    /** A piston at {@code base} with a block in front of it, and the block event that fires it. */
    private static void piston(JavaTickFixture f, List<Runnable> events, BlockPos base, Direction facing) {
        var registry = DataTables.defaults().registry();
        int piston = registry.with(
                registry.block("minecraft:piston").defaultState(),
                "facing",
                facing.name().toLowerCase(Locale.ROOT));
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(base.relative(facing), BlockIds.STONE.defaultState());
        events.add(() -> {
            try {
                JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, facing.get3DDataValue(), piston);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }
}
