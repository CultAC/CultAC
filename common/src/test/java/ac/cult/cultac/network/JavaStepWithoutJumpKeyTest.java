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
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 player steps up with a rising deltaMovement and no jump key held. LivingEntity#aiStep runs jumpFromGround
 * only while LocalPlayer#applyInput's jumping, so the tick after the step carries the rise the step started with.
 */
class JavaStepWithoutJumpKeyTest {
    private static final double GRAVITY = 0.08D;

    private static final double AIR_DRAG = 0.98F;

    private static final double AIR_FRICTION = 0.91F;

    private static final double GROUND_FRICTION = 0.6F * 0.91F;

    private static final double BED_TOP = 0.5625D;

    private static final double SLIDE = 0.3D;

    private static final double FALL = -0.5D;

    private static final double DROP = 0.1D;

    private static final double JUMP = 0.42F;

    private static final Vec3 GROUND = new Vec3(0.5D, FLOOR_Y, 0.5D);

    private static final int CAMERA = 200;

    private static final ServerboundPlayerInput NO_KEYS =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    private static final ServerboundPlayerInput JUMP_KEY =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);

    /** BedBlock#updateEntityMovementAfterFallOn keeps a rising deltaMovement, so the bounce outlives the step. */
    @Test
    void theBounceOffABedOutlivesTheStepOntoTheBlockBesideIt() throws Exception {
        try (var f = overABed()) {
            Vec3 at = stepOffTheBed(f);
            double rise = (bounce() - GRAVITY) * AIR_DRAG;
            PredictionResult after = f.tick(at.add(slideAfterTheStep(), rise, 0.0D), false);
            assertTrue(exact(after), "after the step: " + describe(after));
        }
    }

    @Test
    void aJumpsRiseAfterThatStepFlagsWithoutTheJumpKey() throws Exception {
        try (var f = overABed()) {
            Vec3 at = stepOffTheBed(f);
            double rise = (JUMP - GRAVITY) * AIR_DRAG;
            assertRejected(f.tick(at.add(slideAfterTheStep(), rise, 0.0D), false), "VerticalOffset");
        }
    }

    @Test
    void theReportedJumpKeyJumpsAndItsAbsenceFlags() throws Exception {
        try (var f = standing()) {
            f.input(JUMP_KEY);
            PredictionResult jumped = f.tick(new Vec3(0.5D, FLOOR_Y + JUMP, 0.5D), false);
            assertTrue(exact(jumped), describe(jumped));
        }
        try (var f = standing()) {
            PredictionResult jumped = f.tick(new Vec3(0.5D, FLOOR_Y + JUMP, 0.5D), false);
            assertFalse(jumped.getFlags().isEmpty(), describe(jumped));
        }
    }

    /** MultiPlayerGameMode#createPlayer starts with Input.EMPTY. LocalPlayer#tick sends a change before moving. */
    @Test
    void aFreshClientsFirstJumpNeedsItsInputPacket() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            f.place(GROUND, Vec3.ZERO);
            assertRejected(f.tick(GROUND.add(0.0D, JUMP, 0.0D), false), "VerticalOffset");
        }
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            f.place(GROUND, Vec3.ZERO);
            f.input(JUMP_KEY);
            assertJumps(f);
        }
    }

    /** LocalPlayer#applyInput leaves LivingEntity#jumping alone while another entity is the camera. */
    @Test
    void aJumpUnderAnotherCameraIsClean() throws Exception {
        try (var f = standing()) {
            f.addRemotePlayer(CAMERA, new Vec3(3.5D, FLOOR_Y, 3.5D), GameMode.SURVIVAL);
            f.player.cameraEntity.onSetCamera(CAMERA);
            f.player.sendTransaction();
            f.pongThrough(f.player.lastTransactionSent.get());
            assertJumps(f);
        }
    }

    /** Before 1.21.2 a client reports its keys only while it rides. */
    @Test
    void aJumpOfAClientThatReportsNoKeysOnFootIsClean() throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", ClientVersion.V_1_21);
            f.place(GROUND, Vec3.ZERO);
            f.input(NO_KEYS);
            assertJumps(f);
        }
    }

    private static void assertJumps(JavaTickFixture f) {
        PredictionResult jumped = f.tick(GROUND.add(0.0D, JUMP, 0.0D), false);
        assertTrue(exact(jumped), describe(jumped));
    }

    private static double bounce() {
        return (-FALL * 0.66F - GRAVITY) * AIR_DRAG;
    }

    private static double slideAfterTheStep() {
        return SLIDE * AIR_FRICTION * GROUND_FRICTION;
    }

    /** Lands on the bed, then slides off it onto the full block beside it; the position after that step. */
    private static Vec3 stepOffTheBed(JavaTickFixture f) {
        Vec3 at = new Vec3(0.2D + SLIDE, FLOOR_Y + BED_TOP, 0.5D);
        PredictionResult landed = f.tick(at, true);
        assertTrue(exact(landed), "landing: " + describe(landed));
        at = new Vec3(at.x + SLIDE * AIR_FRICTION, FLOOR_Y + 1.0D, 0.5D);
        PredictionResult step = f.tick(at, false);
        assertTrue(exact(step), "step: " + describe(step));
        return at;
    }

    private static JavaTickFixture overABed() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        f.player.compensatedWorld.updateBlock(
                new BlockPos(0, FLOOR_Y, 0),
                DataTables.defaults().registry().block("minecraft:blue_bed").defaultState());
        f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y, 0), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(new Vec3(0.2D, FLOOR_Y + BED_TOP + DROP, 0.5D), new Vec3(SLIDE, FALL, 0.0D));
        f.input(NO_KEYS);
        f.player.onGround = false;
        f.player.lastOnGround = false;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.FALSE);
        return f;
    }

    private static JavaTickFixture standing() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        f.place(new Vec3(0.5D, FLOOR_Y, 0.5D), Vec3.ZERO);
        f.input(NO_KEYS);
        return f;
    }
}
