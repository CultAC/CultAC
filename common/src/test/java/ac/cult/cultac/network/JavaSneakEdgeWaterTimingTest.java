package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A crouched player held at the floor's edge at x = 9 by Player#maybeBackOffFromEdge, on ticks after the water blocks in
 * its box changed, where the client may hold either water state. In flowing water Entity#baseTick's current and the
 * keys build deltaMovement toward the drop; on the dry floor the keys alone do. Releasing shift moves on all of the
 * hidden deltaMovement.
 */
class JavaSneakEdgeWaterTimingTest {
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput SNEAK_IN_WATER =
            new ServerboundPlayerInput(true, false, true, false, false, true, false);
    private static final ServerboundPlayerInput WADE =
            new ServerboundPlayerInput(true, false, true, false, false, false, false);
    private static final double EDGE_X = 9.299;
    private static final int HELD_TICKS = 6;
    private static final float YAW = 0.0F;
    private static final double WATER_FRICTION = 0.8F;

    @Test
    void theCurrentTheEdgeHidesAcrossARecentWaterChangeIsReleasedWithShift() throws Exception {
        PredictionResult result = releaseAfterHeldCurrent(0.0, new ArrayList<>());
        assertTrue(exact(result), describe(result));
    }

    /** The same release moving further toward the drop than the deltaMovement the edge hid. */
    @Test
    void aReleaseBeyondTheHiddenCurrentFlagsSpeed() throws Exception {
        PredictionResult result = releaseAfterHeldCurrent(0.02, new ArrayList<>());
        assertTrue(flagsSpeed(result), describe(result));
    }

    /**
     * A held tick after the water change that moves away from the edge further than either water state's travel
     * reaches: the wet and the dry delta back off by different amounts, and neither state moves by the other's.
     */
    @Test
    void aHeldTickAwayFromTheEdgeByTheOtherWaterStatesBackOffFlagsSpeed() throws Exception {
        try (var f = new JavaTickFixture()) {
            double[] hold = heldOnceInFlowingWater(f);
            changeWaterInTheBox(f);
            Vec3 dry = ClientMoveInput.of(f, SNEAK_IN_WATER, 0.3F, 0.1F, YAW);
            PredictionResult result = f.tick(new Vec3(EDGE_X - 0.135, FLOOR_Y, hold[2] + hold[1] + dry.z), true);
            assertEquals(
                    DesyncStatus.UNKNOWN,
                    result.getSimulationContext().getWorldData().getInWater());
            assertTrue(flagsSpeed(result), describe(result));
        }
    }

    /**
     * An edge holds every move toward it while the water around the player may be gone, so the client's velocity is the
     * one of a player in the water all along, or out of it.
     */
    @ParameterizedTest
    @ValueSource(ints = {3, 6})
    void theVelocityTheEdgeHidesInWaterThatMayBeGoneIsReleasedWithShift(int held) throws Exception {
        PredictionResult result = releaseAfterHoldInOpenWater(held, 0.0);
        assertTrue(exact(result), describe(result));
    }

    @ParameterizedTest
    @ValueSource(ints = {3, 6})
    void aReleaseBeyondTheVelocityHiddenInWaterThatMayBeGoneIsRejected(int held) throws Exception {
        PredictionResult result = releaseAfterHoldInOpenWater(held, 0.3);
        assertFalse(exact(result), describe(result));
    }

    private static PredictionResult releaseAfterHoldInOpenWater(int held, double further) throws Exception {
        try (var f = new JavaTickFixture()) {
            for (int z = -8; z <= 8; z++) {
                for (int x = -8; x <= 9; x++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), BlockIds.WATER.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.player.xRot = YAW;
            f.player.yRot = 20.0F;
            double velocity = 1.5;
            f.place(new Vec3(EDGE_X, FLOOR_Y, 0.5), new Vec3(velocity, 0.0, 0.0));
            for (int tick = 0; tick < held; tick++) {
                dryAndRefill(f);
                f.input(SneakEdgeClient.SNEAK_TOWARD_EDGE);
                PredictionResult result = f.tick(new Vec3(EDGE_X, FLOOR_Y, 0.5), true);
                assertEquals(
                        DesyncStatus.UNKNOWN,
                        result.getSimulationContext().getWorldData().getInWater());
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
                float scale = tick == 0 ? 1.0F : 0.3F;
                velocity += ClientMoveInput.of(f, SneakEdgeClient.SNEAK_TOWARD_EDGE, scale, 0.02F, YAW).x;
                velocity *= WATER_FRICTION;
            }
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            return f.tick(new Vec3(EDGE_X + velocity + further, FLOOR_Y, 0.5), true);
        }
    }

    private static void dryAndRefill(JavaTickFixture f) {
        for (int z = 0; z <= 1; z++) {
            for (int x = 8; x <= 9; x++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), 0);
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), BlockIds.WATER.defaultState());
            }
        }
    }

    private static boolean flagsSpeed(PredictionResult result) {
        return result.getFlags().stream()
                .anyMatch(flag -> flag.getCheck().getCheckName().equals("Speed"));
    }

    /**
     * One exact held tick in flowing water before any change: {@code {velocityX, velocityZ, z}} after it, the
     * velocities the client's deltaMovement holds.
     */
    private static double[] heldOnceInFlowingWater(JavaTickFixture f) {
        flowingTowardTheEdge(f);
        f.player.xRot = YAW;
        f.player.yRot = 20.0F;
        double z = 0.5;
        f.place(new Vec3(EDGE_X, FLOOR_Y, z), Vec3.ZERO);
        f.input(SHIFT);
        assertTrue(exact(f.tick(new Vec3(EDGE_X, FLOOR_Y, z), true)));
        f.input(SNEAK_IN_WATER);
        Vec3 input = ClientMoveInput.of(f, SNEAK_IN_WATER, 0.3F, 0.02F, YAW);
        double velocityX = 0.014D * WATER_FRICTION + 0.014D + input.x;
        double velocityZ = input.z;
        z += velocityZ;
        PredictionResult result = f.tick(new Vec3(EDGE_X, FLOOR_Y, z), true);
        assertTrue(exact(result), describe(result));
        assertTrue(result.isSneakEdgeCarried(), describe(result));
        return new double[] {velocityX * WATER_FRICTION, velocityZ * WATER_FRICTION, z};
    }

    /**
     * The held ticks, each asserted exact and added to {@code held}, then the release {@code further} past the hidden
     * deltaMovement on x.
     */
    private static PredictionResult releaseAfterHeldCurrent(double further, List<PredictionResult> held)
            throws Exception {
        try (var f = new JavaTickFixture()) {
            flowingTowardTheEdge(f);
            f.player.xRot = YAW;
            f.player.yRot = 20.0F;
            double z = 0.5;
            f.place(new Vec3(EDGE_X, FLOOR_Y, z), Vec3.ZERO);
            f.input(SHIFT);
            assertTrue(exact(f.tick(new Vec3(EDGE_X, FLOOR_Y, z), true)));
            double velocityX = 0.014D * WATER_FRICTION;

            f.input(SNEAK_IN_WATER);
            Vec3 input = ClientMoveInput.of(f, SNEAK_IN_WATER, 0.3F, 0.02F, YAW);
            double velocityZ = 0.0;
            for (int tick = 0; tick < HELD_TICKS; tick++) {
                if (tick == 1) changeWaterInTheBox(f);
                velocityX += 0.014D + input.x;
                velocityZ += input.z;
                z += velocityZ;
                PredictionResult result = f.tick(new Vec3(EDGE_X, FLOOR_Y, z), true);
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
                held.add(result);
                velocityX *= WATER_FRICTION;
                velocityZ *= WATER_FRICTION;
            }

            Vec3 release = ClientMoveInput.of(f, WADE, 0.3F, 0.02F, YAW);
            f.input(WADE);
            return f.tick(
                    new Vec3(EDGE_X + velocityX + 0.014D + release.x + further, FLOOR_Y, z + velocityZ + release.z),
                    true);
        }
    }

    /**
     * A level change of every water block the player's box meets that the next tick's state undoes: the client may hold
     * either, and no block's water stays.
     */
    private static void changeWaterInTheBox(JavaTickFixture f) {
        int flowing = DataTables.defaults().registry().with(BlockIds.WATER.defaultState(), "level", "1");
        int lower = DataTables.defaults().registry().with(BlockIds.WATER.defaultState(), "level", "2");
        for (int z = 0; z <= 1; z++) {
            BlockPos edge = new BlockPos(9, FLOOR_Y, z), still = new BlockPos(8, FLOOR_Y, z);
            f.player.compensatedWorld.updateBlock(edge, lower);
            f.player.compensatedWorld.updateBlock(edge, flowing);
            f.player.compensatedWorld.updateBlock(still, lower);
            f.player.compensatedWorld.updateBlock(still, BlockIds.WATER.defaultState());
        }
    }

    /** Still water up to x = 8 over the floor, level-1 water at x = 9 flowing over the edge: both push +x. */
    private static void flowingTowardTheEdge(JavaTickFixture f) {
        int flowing = DataTables.defaults().registry().with(BlockIds.WATER.defaultState(), "level", "1");
        for (int z = -8; z <= 8; z++) {
            for (int x = -8; x <= 8; x++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), BlockIds.WATER.defaultState());
            }
            f.player.compensatedWorld.updateBlock(new BlockPos(9, FLOOR_Y, z), flowing);
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }
}
