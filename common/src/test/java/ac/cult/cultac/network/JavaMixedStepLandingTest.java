package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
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
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A player rising in water from LivingEntity#jumpOutOfFluid handles a downward velocity, lands on snow and steps onto
 * the ledge its input alone moves it over. The hop fits the same move without a step. Entity#collide steps after its
 * vertical clip, so the height of the step never reaches deltaMovement: Block#updateEntityMovementAfterFallOn (from
 * 26.2 Entity#restituteMovementAfterCollisions) leaves the ledge's bounce of the fall, or nothing.
 */
class JavaMixedStepLandingTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double SNOW_TOP = FLOOR_Y + 0.625;
    private static final double LEDGE = FLOOR_Y + 1;
    private static final double FALL = -0.165;
    private static final double HOP = 0.3F;
    /** LivingEntity#travelInWater's moveRelative of the forward key. */
    private static final double INPUT = 0.98F * 0.02F;

    private static final Vec3 START = new Vec3(0.5, SNOW_TOP - FALL / 2, 0.7);
    private static final Vec3 STEPPED = new Vec3(START.x, LEDGE, START.z + INPUT);
    /** A step of a quarter block, which the hop fits as well. */
    private static final double LOW_HOP = 0.25;
    private static final double NEXT_Z = INPUT * 0.8F + INPUT;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aStepBesideAHopLeavesNoRise(ClientVersion version) throws Exception {
        try (var f = stepped(version, BlockIds.STONE.defaultState())) {
            PredictionResult walk = f.tick(STEPPED.add(0.0, 0.0, NEXT_Z), true);
            assertTrue(exact(walk), describe(walk));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aRiseByTheHeightOfTheStepFlags(ClientVersion version) throws Exception {
        try (var f = stepped(version, BlockIds.STONE.defaultState())) {
            assertRejected(f.tick(STEPPED.add(0.0, inWater(LEDGE - START.y), NEXT_Z), false), "VerticalOffset");
        }
    }

    /**
     * SlimeBlock#bounceUp turns the fall the step started with into a rise. From 26.2
     * Entity#restituteMovementAfterCollisions weighs it by the share of the fall the whole move, step included, covers.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aStepOntoSlimeBouncesItsFall(ClientVersion version) throws Exception {
        try (var f = stepped(version, BlockIds.SLIME_BLOCK.defaultState())) {
            double rise = inWater(bounce(version));
            // SlimeBlock#stepOn slows the slide of an entity whose vertical speed is under 0.1.
            double slide = INPUT * 0.8F * (rise < 0.1 ? 0.4 + rise * 0.2 : 1.0) + INPUT;
            PredictionResult bounce = f.tick(STEPPED.add(0.0, rise, slide), false);
            assertTrue(exact(bounce), describe(bounce));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aRiseOffSlimeByTheHeightOfTheStepFlags(ClientVersion version) throws Exception {
        try (var f = stepped(version, BlockIds.SLIME_BLOCK.defaultState())) {
            assertRejected(f.tick(STEPPED.add(0.0, inWater(LEDGE - START.y), NEXT_Z), false), "VerticalOffset");
        }
    }

    /** A hop of the height of the step itself fits the move without it, and keeps its rise. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aHopOfTheHeightOfTheStepKeepsItsRise(ClientVersion version) throws Exception {
        try (var f = stepped(version, BlockIds.STONE.defaultState(), LEDGE - START.y)) {
            PredictionResult rise = f.tick(STEPPED.add(0.0, inWater(LEDGE - START.y), NEXT_Z), false);
            assertTrue(exact(rise), describe(rise));
        }
    }

    /** LivingEntity#jumpInLiquid adds nothing without the jump key, so a lower hop needs the step. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aLowerHopThatNeedsTheStepLeavesNoRise(ClientVersion version) throws Exception {
        try (var f = stepped(version, BlockIds.STONE.defaultState(), LEDGE - START.y - 0.02)) {
            assertRejected(f.tick(STEPPED.add(0.0, inWater(LEDGE - START.y), NEXT_Z), false), "VerticalOffset");
        }
    }

    /** Entity#collide also steps a player that rises off the ground, and the step stops that rise. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aStepOffARiseBesideAHopLeavesNoRise(ClientVersion version) throws Exception {
        try (var f = steppedOffARise(version)) {
            PredictionResult walk = f.tick(STEPPED.add(0.0, 0.0, NEXT_Z), true);
            assertTrue(exact(walk), describe(walk));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aHopBesideThatStepKeepsItsRise(ClientVersion version) throws Exception {
        try (var f = steppedOffARise(version)) {
            PredictionResult rise = f.tick(STEPPED.add(0.0, inWater(LOW_HOP), NEXT_Z), false);
            assertTrue(exact(rise), describe(rise));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void anotherRiseByTheHeightOfThatStepFlags(ClientVersion version) throws Exception {
        try (var f = steppedOffARise(version)) {
            assertRejected(f.tick(STEPPED.add(0.0, LOW_HOP, NEXT_Z), false), "VerticalOffset");
        }
    }

    private static double bounce(ClientVersion version) {
        if (version.isOlderThan(ClientVersion.V_26_2)) return -FALL;
        double portion = (LEDGE - START.y) / FALL;
        return (portion * 0.08 - FALL) * (1.0 + portion * (0.98F - 1.0));
    }

    /** What LivingEntity#travelInWater leaves of a vertical deltaMovement. */
    private static double inWater(double y) {
        return y * 0.8F - 0.005;
    }

    private static JavaTickFixture stepped(ClientVersion version, int ledge) throws Exception {
        return stepped(version, ledge, HOP);
    }

    private static JavaTickFixture stepped(ClientVersion version, int ledge, double hop) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.water(new BlockPos(-3, FLOOR_Y, -3), new BlockPos(3, FLOOR_Y + 1, 3));
        var registry = DataTables.defaults().registry();
        int snow = registry.with(registry.block("minecraft:snow").defaultState(), "layers", "6");
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), snow);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 1), ledge);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(START, new Vec3(0.0, hop, 0.0));
        f.input(FORWARD);
        f.pongThrough(f.velocity(new Vec3(0.0, FALL, 0.0)));
        PredictionResult step = f.tick(STEPPED, true);
        assertTrue(exact(step), describe(step));
        assertTrue(step.getValidMovements().isCanStep(), "the step is the move carried on");
        assertTrue(
                step.getRealities().stream()
                        .anyMatch(reality -> reality.getFlagSeverity() == 0.0
                                && !reality.getValidMovements().isCanStep()),
                "the hop fits the move as well");
        return f;
    }

    private static JavaTickFixture steppedOffARise(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.water(new BlockPos(-3, FLOOR_Y, -3), new BlockPos(3, FLOOR_Y + 1, 3));
        var registry = DataTables.defaults().registry();
        int snow = registry.with(registry.block("minecraft:snow").defaultState(), "layers", "7");
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), snow);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 1), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(new Vec3(START.x, LEDGE - LOW_HOP, START.z), new Vec3(0.0, 0.01, 0.0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        f.input(FORWARD);
        f.pongThrough(f.velocity(new Vec3(0.0, LOW_HOP, 0.0)));
        PredictionResult step = f.tick(STEPPED, false);
        assertTrue(exact(step), describe(step));
        assertFalse(step.getValidMovements().isCanStep(), "the hop is the move carried on");
        return f;
    }
}
