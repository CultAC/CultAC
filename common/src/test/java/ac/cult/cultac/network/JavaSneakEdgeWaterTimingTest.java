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

/**
 * A crouched player held at the floor's edge at x = 9 by Player#maybeBackOffFromEdge, on ticks after a water block in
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
    private static final double GROUND_FRICTION = 0.6F * 0.91F;

    @Test
    void theCurrentTheEdgeHidesAcrossARecentWaterChangeIsReleasedWithShift() throws Exception {
        PredictionResult result = releaseAfterHeldCurrent(0.0, new ArrayList<>());
        assertTrue(exact(result), describe(result));
    }

    @Test
    void everyHeldTickAcrossARecentWaterChangeIsCarried() throws Exception {
        List<PredictionResult> held = new ArrayList<>();
        releaseAfterHeldCurrent(0.0, held);
        for (int tick = 0; tick < held.size(); tick++) {
            PredictionResult result = held.get(tick);
            assertTrue(result.isSneakEdgeCarried(), "tick " + tick + " carries no deltaMovement");
            if (tick >= 1 && tick <= 3) {
                assertEquals(
                        DesyncStatus.UNKNOWN,
                        result.getSimulationContext().getWorldData().getInWater());
            }
        }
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
     * A client in flowing water that moves as if dry after the water change: LivingEntity#checkFallDamage would push a
     * dry player by the current after the move, so the dry carry is not the client's deltaMovement.
     */
    @Test
    void aDryMoveUnderAPostMoveCurrentCarriesNothing() throws Exception {
        try (var f = new JavaTickFixture()) {
            double[] hold = heldOnceInFlowingWater(f);
            double velocityZ = hold[1];
            double z = hold[2];
            for (int tick = 1; tick <= 3; tick++) {
                if (tick == 1) changeWaterInTheBox(f);
                velocityZ += ClientMoveInput.of(f, SNEAK_IN_WATER, 0.3F, 0.1F, YAW).z;
                z += velocityZ;
                PredictionResult result = f.tick(new Vec3(EDGE_X, FLOOR_Y, z), true);
                assertEquals(
                        DesyncStatus.UNKNOWN,
                        result.getSimulationContext().getWorldData().getInWater());
                assertFalse(result.isSneakEdgeCarried(), "tick " + tick + " " + describe(result));
                velocityZ *= GROUND_FRICTION;
            }
        }
    }

    /**
     * A dry hold whose keys push along and toward the edge, across the change of a water block in its box: only the
     * dry delta lands on the move, so the dry travel friction alone carries it and the release moves on it exactly.
     */
    @Test
    void aDryHoldAcrossARecentWaterChangeIsCarriedAndReleased() throws Exception {
        try (var f = new JavaTickFixture()) {
            SneakEdgeClient client = dryHold(f, SneakEdgeClient.SNEAK_ALONG_EDGE);
            for (int tick = 1; tick <= 3; tick++) {
                PredictionResult result = client.ticks.get(tick).result();
                assertEquals(
                        DesyncStatus.UNKNOWN,
                        result.getSimulationContext().getWorldData().getInWater());
                assertTrue(result.isSneakEdgeCarried(), "tick " + tick + " " + describe(result));
                assertEquals(DesyncStatus.FALSE, result.getSneakEdgeInWater(), "tick " + tick);
            }
            PredictionResult release = client.tick(SneakEdgeClient.RELEASE_ALONG_EDGE, true, 0.0);
            assertTrue(exact(release), describe(release));
        }
    }

    @Test
    void aDryReleaseBeyondTheHiddenVelocityFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            SneakEdgeClient client = dryHold(f, SneakEdgeClient.SNEAK_ALONG_EDGE);
            PredictionResult release = client.tick(SneakEdgeClient.RELEASE_ALONG_EDGE, true, 0.02);
            assertFalse(release.getFlags().isEmpty(), describe(release));
        }
    }

    /**
     * A dry hold that only crouches after the water change: with no keys and no current both water states move by the
     * same delta and land on the move, so neither state's friction is known to carry it.
     */
    @Test
    void aHoldBothWaterStatesReproduceCarriesNothing() throws Exception {
        try (var f = new JavaTickFixture()) {
            SneakEdgeClient client = dryHold(f, SneakEdgeClient.SNEAK);
            for (int tick = 1; tick <= 3; tick++) {
                PredictionResult result = client.ticks.get(tick).result();
                assertEquals(
                        DesyncStatus.UNKNOWN,
                        result.getSimulationContext().getWorldData().getInWater());
                assertTrue(client.ticks.get(tick).shortened(), "tick " + tick);
                assertFalse(result.isSneakEdgeCarried(), "tick " + tick + " " + describe(result));
            }
        }
    }

    private static boolean flagsSpeed(PredictionResult result) {
        return result.getFlags().stream()
                .anyMatch(flag -> flag.getCheck().getCheckName().equals("Speed"));
    }

    /**
     * A dry client sneaking toward the edge for one tick, then holding {@code keys} for three more after a water block
     * in its box appeared and went.
     */
    private static SneakEdgeClient dryHold(JavaTickFixture f, ServerboundPlayerInput keys) {
        f.player.xRot = YAW;
        SneakEdgeClient client = new SneakEdgeClient(f, EDGE_X);
        assertTrue(exact(client.tick(SneakEdgeClient.SNEAK_TOWARD_EDGE, true, 0.0)));
        BlockPos pos = new BlockPos(9, FLOOR_Y, 0);
        f.player.compensatedWorld.updateBlock(pos, BlockIds.WATER.defaultState());
        f.player.compensatedWorld.updateBlock(pos, BlockIds.AIR.defaultState());
        for (int tick = 1; tick <= 3; tick++) {
            PredictionResult result = client.tick(keys, true, 0.0);
            assertTrue(exact(result), "tick " + tick + " " + describe(result));
        }
        return client;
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

    /** A water level change in the player's box that the next tick's state undoes: the client may hold either. */
    private static void changeWaterInTheBox(JavaTickFixture f) {
        int flowing = DataTables.defaults().registry().with(BlockIds.WATER.defaultState(), "level", "1");
        int lower = DataTables.defaults().registry().with(BlockIds.WATER.defaultState(), "level", "2");
        BlockPos pos = new BlockPos(9, FLOOR_Y, 0);
        f.player.compensatedWorld.updateBlock(pos, lower);
        f.player.compensatedWorld.updateBlock(pos, flowing);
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
