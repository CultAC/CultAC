package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.Riptide;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client swimming in shallow water whose blocks the server turns to air. Entity#updateSwimming ends the swim
 * in the first Entity#baseTick that finds no water, and Player#updatePlayerPose leaves the swimming pose at the end of
 * that tick, so the client crawls (LocalPlayer#isMovingSlowly through Entity#isVisuallyCrawling) for that one tick and
 * moves at its full input the next. Where the engine cannot tell whether the client had the air yet, it keeps the swim,
 * and the client may hold either pose.
 */
class JavaSwimExitInputTest {
    private static final ServerboundPlayerInput SPRINT_FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final Vec3 GROUNDED = new Vec3(0, -0.0784000015258789, 0);
    private static final Vec3 SWIM_AT = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 DRY_AT = new Vec3(8.5, FLOOR_Y, 0.5);
    private static final ClientVersion[] VERSIONS = {
        ClientVersion.V_1_21_6, ClientVersion.V_1_21_9, ClientVersion.V_1_21_11, ClientVersion.V_26_1, ClientVersion.V_26_3
    };
    private static final double SPRINT = (double) 0.98F * (double) 0.13F;

    @Test
    void standingAfterSwimClipsForwardInputAgainstAnUpperBlock() throws Exception {
        PredictionResult result = upperWall(true, 0);
        assertEquals(Pose.STANDING, result.getSimulationContext().getOtherPose());
        assertFalse(result.hasFlag(InputKeys.class), describe(result));
    }

    @Test
    void aCertainSwimCannotUseTheUpperWall() throws Exception {
        PredictionResult result = upperWall(false, 0);
        assertTrue(result.hasFlag(InputKeys.class), describe(result));
    }

    @Test
    void stoppingBeforeTheUpperWallIsNotACollision() throws Exception {
        PredictionResult result = upperWall(true, -0.02);
        assertTrue(result.hasFlag(InputKeys.class), describe(result));
    }

    private static PredictionResult upperWall(boolean mayHaveEnded, double extra) throws Exception {
        try (var f = leftWater(mayHaveEnded)) {
            var world = f.player.compensatedWorld;
            world.updateBlock(new BlockPos(0, FLOOR_Y + 1, 1), BlockIds.STONE.defaultState());
            for (int i = 0; i < 3; i++) world.removeInvalidPistonLikeStuff(0);
            if (mayHaveEnded) f.player.swimState.onPoseUpdated(Pose.STANDING);
            f.place(new Vec3(0.5, FLOOR_Y, 0.64), GROUNDED);
            f.player.xRot = -45;
            return f.tick(new Vec3(0.5 + SPRINT / Math.sqrt(2), FLOOR_Y, 1 - (double) 0.3F + extra), true);
        }
    }

    @Test
    void aSwimThatMayHaveEndedMovesAtTheFullInput() throws Exception {
        try (var f = leftWater(true)) {
            PredictionResult result = sprint(f, 1.0D);
            assertFalse(result.hasFlag(InputKeys.class), describe(result));
        }
    }

    @Test
    void aSwimTheEngineKnowsHeldStillFlagsTheFullInput() throws Exception {
        try (var f = leftWater(false)) {
            PredictionResult result = sprint(f, 1.0D);
            assertTrue(result.hasFlag(InputKeys.class), describe(result));
        }
    }

    @Test
    void moreThanTheFullInputStillFlags() throws Exception {
        try (var f = leftWater(true)) {
            PredictionResult result = sprint(f, 1.25D);
            assertTrue(result.hasFlag(InputKeys.class), describe(result));
        }
    }

    /** LocalPlayer#aiStep crouches a client that held the sneak key, in the pose out of the swim as well. */
    @Test
    void theFullInputAfterAHeldSneakKeyFlags() throws Exception {
        try (var f = leftWater(true)) {
            setField(SimulationProcessor.class, f.player.checkManager.getSimulationProcessor(), "lastSneaking", true);
            PredictionResult result = sprint(f, 1.0D);
            assertTrue(result.getSimulationContext().isPoseMayBeOutOfSwim(), describe(result));
            assertTrue(result.hasFlag(InputKeys.class), describe(result));
        }
    }

    /** The tick across the water's removal leaves the swim open, and the tick after it judges both poses. */
    @Test
    void waterTheServerJustRemovedLeavesTheSwimOpen() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = swimmingInShallowWater(version)) {
                PredictionResult wet = f.tick(SWIM_AT, true);
                assertFalse(f.player.swimState.mayHaveEnded(), version + " " + describe(wet));

                removeWater(f);
                PredictionResult open = f.tick(SWIM_AT, true);
                assertEquals(
                        DesyncStatus.UNKNOWN,
                        open.getSimulationContext().getWorldData().getInWater(),
                        version.toString());
                assertTrue(open.getSimulationContext().getWorldData().isSwimMayHaveEnded(), version.toString());
                assertFalse(open.getSimulationContext().isPoseMayBeOutOfSwim(), version.toString());

                PredictionResult after = f.tick(SWIM_AT, true);
                assertTrue(after.getSimulationContext().isPoseMayBeOutOfSwim(), version.toString());
            }
        }
    }

    @Test
    void waterThatStaysLeavesTheSwimHeld() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = swimmingInShallowWater(version)) {
                for (int tick = 0; tick < 3; tick++) {
                    PredictionResult result = f.tick(SWIM_AT, true);
                    assertFalse(
                            result.getSimulationContext().getWorldData().isSwimMayHaveEnded(),
                            version + " tick " + tick);
                    assertFalse(result.getSimulationContext().isPoseMayBeOutOfSwim(), version + " tick " + tick);
                }
            }
        }
    }

    /**
     * Water that touches the standing box alone. Entity#updateSwimming reads the box of the pose the client holds, which
     * the engine settles for 1.21.11 and from 26.3.
     */
    @Test
    void waterAboveTheSwimmingBoxLeavesTheSwimOpen() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = swimming(version, FLOOR_Y + 1, FLOOR_Y + 1)) {
                PredictionResult result = f.tick(SWIM_AT, true);
                boolean settled = version == ClientVersion.V_1_21_11 || version == ClientVersion.V_26_3;
                assertEquals(!settled, f.player.swimState.mayHaveEnded(), version + " " + describe(result));
                assertEquals(!settled, f.player.swimState.swimming(), version + " " + describe(result));
            }
        }
    }

    /**
     * Water at the standing eye alone. The next Entity#updateSwimming starts a swim on the eye this tick found, which is
     * in water only for a client that already left the swimming pose.
     */
    @Test
    void theEyeOutOfTheSwimMayStartTheNextOne() throws Exception {
        for (ClientVersion version : List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_3)) {
            for (boolean open : new boolean[] {true, false}) {
                String name = version + (open ? " open" : " held");
                try (var f = swimming(version, FLOOR_Y + 1, FLOOR_Y + 1)) {
                    f.water(new BlockPos(6, FLOOR_Y, -2), new BlockPos(10, FLOOR_Y + 2, 2));
                    if (open) f.player.swimState.onPoseUpdated(Pose.STANDING);
                    PredictionResult ended = f.tick(SWIM_AT, true);
                    assertFalse(f.player.swimState.swimming(), name + " " + describe(ended));

                    f.place(DRY_AT, GROUNDED);
                    PredictionResult next = f.tick(DRY_AT, true);
                    var world = next.getSimulationContext().getWorldData();
                    assertEquals(open, world.isUnderwater(), name + " " + describe(next));
                    assertEquals(open, world.isSwimming(), name + " " + describe(next));
                    assertEquals(open, world.isSwimMayHaveEnded(), name + " " + describe(next));
                }
            }
        }
    }

    /** TridentItem#releaseUsing only pushes a client off the ground, so its next Entity#baseTick finds the water. */
    @Test
    void aRiptideReleaseOffTheGroundKeepsTheSwim() throws Exception {
        for (ClientVersion version : VERSIONS) {
            for (DesyncStatus onGround : List.of(DesyncStatus.FALSE, DesyncStatus.UNKNOWN)) {
                String name = version + " on ground " + onGround;
                try (var f = swimmingInShallowWater(version)) {
                    release(f, onGround);
                    PredictionResult released = f.tick(SWIM_AT, true);
                    assertFalse(lifted(released), name);
                    assertEquals(
                            DesyncStatus.UNKNOWN,
                            released.getSimulationContext().getWorldData().getInWater(),
                            name);
                    assertTrue(f.player.swimState.swimming(), name + " " + describe(released));
                    assertFalse(f.player.swimState.mayHaveEnded(), name + " " + describe(released));

                    PredictionResult dry = sprintOnDryGround(f);
                    assertTrue(dry.hasFlag(InputKeys.class), name + " " + describe(dry));
                }
            }
        }
    }

    /**
     * Entity#isInWaterOrRain reads the water of the last Entity#baseTick, so a client that has just left the water still
     * releases, and the Entity#baseTick after it ends the swim.
     */
    @Test
    void aRiptideReleaseOutOfTheWaterEndsTheSwim() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = swimmingInShallowWater(version)) {
                f.place(DRY_AT, GROUNDED);
                release(f, DesyncStatus.FALSE);
                PredictionResult released = f.tick(DRY_AT, true);
                assertFalse(f.player.swimState.swimming(), version + " " + describe(released));

                PredictionResult dry = sprintOnDryGround(f);
                assertFalse(dry.hasFlag(InputKeys.class), version + " " + describe(dry));
            }
        }
    }

    /** A release on the ground lifts the client by up to 1.2 blocks before its Entity#baseTick looks for water. */
    @Test
    void aRiptideReleaseOnTheGroundEndsTheSwimOnlyAboveTheWater() throws Exception {
        for (ClientVersion version : VERSIONS) {
            for (DesyncStatus onGround : List.of(DesyncStatus.TRUE, DesyncStatus.UNKNOWN)) {
                String name = version + " on ground " + onGround;
                try (var f = swimmingInShallowWater(version)) {
                    release(f, onGround);
                    PredictionResult released = f.tick(SWIM_AT.add(0, 1.1999999F, 0), false);
                    assertTrue(lifted(released), name);
                    assertFalse(f.player.swimState.swimming(), name + " " + describe(released));
                }
                try (var f = swimming(version, FLOOR_Y, FLOOR_Y + 3)) {
                    release(f, onGround);
                    PredictionResult released = f.tick(SWIM_AT.add(0, 1.1999999F, 0), false);
                    assertTrue(lifted(released), name);
                    assertTrue(f.player.swimState.swimming(), name + " " + describe(released));
                    assertFalse(f.player.swimState.mayHaveEnded(), name + " " + describe(released));
                }
            }
        }
    }

    /** A release that may be a cancelled use lifts only the client that spins. */
    @Test
    void aReleaseWithoutTheSpinKeepsTheSwim() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = swimmingInShallowWater(version)) {
                release(f, DesyncStatus.TRUE);
                f.player.packetStateData.riptideReleaseCertain = false;
                PredictionResult cancelled = f.tick(SWIM_AT, true);
                assertEquals(0, cancelled.getSimulationContext().getRiptideLevel(), version.toString());
                assertTrue(f.player.swimState.swimming(), version + " " + describe(cancelled));
                assertFalse(f.player.swimState.mayHaveEnded(), version + " " + describe(cancelled));

                PredictionResult dry = sprintOnDryGround(f);
                assertTrue(dry.hasFlag(InputKeys.class), version + " " + describe(dry));
            }
        }
    }

    private static boolean lifted(PredictionResult result) {
        return Riptide.lifted(result.getSimulationContext(), result.getInitialStartingVel());
    }

    private static PredictionResult sprintOnDryGround(JavaTickFixture f) {
        f.place(DRY_AT, GROUNDED);
        return f.tick(DRY_AT.add(0, 0, SPRINT), true);
    }

    private static void release(JavaTickFixture f, DesyncStatus onGround) {
        f.player.checkManager.getSimulationProcessor().setLastOnGround(onGround);
        f.player.packetStateData.riptideLevel = 1;
        f.player.packetStateData.riptideReleaseCertain = true;
        f.player.riptideSpinAttackTicks = 20;
    }

    private static JavaTickFixture swimmingInShallowWater(ClientVersion version) throws Exception {
        return swimming(version, FLOOR_Y, FLOOR_Y);
    }

    private static JavaTickFixture swimming(ClientVersion version, int waterFrom, int waterTo) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.water(new BlockPos(-2, waterFrom, -2), new BlockPos(2, waterTo, 2));
        f.player.pose = Pose.SWIMMING;
        f.place(SWIM_AT, Vec3.ZERO);
        f.player.swimState.onClientTick(true, false, false);
        f.player.isSprinting = true;
        f.player.sprintState.onClientTick(true);
        f.input(SPRINT_FORWARD);
        return f;
    }

    private static void removeWater(JavaTickFixture f) {
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), BlockIds.AIR.defaultState());
            }
        }
    }

    /**
     * The client standing on the floor in the swimming pose its last tick left, sprinting, with the last
     * Entity#updateSwimming kept by the engine; {@code mayHaveEnded} says whether only an open in-water state kept it.
     */
    private static JavaTickFixture leftWater(boolean mayHaveEnded) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        f.player.pose = Pose.SWIMMING;
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), GROUNDED);
        f.player.swimState.onClientTick(true, mayHaveEnded, false);
        f.player.isSprinting = true;
        f.player.sprintState.onClientTick(true);
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.input(SPRINT_FORWARD);
        return f;
    }

    private static PredictionResult sprint(JavaTickFixture f, double scale) {
        return f.tick(new Vec3(0.5, FLOOR_Y, 0.5 + SPRINT * scale), true);
    }
}
