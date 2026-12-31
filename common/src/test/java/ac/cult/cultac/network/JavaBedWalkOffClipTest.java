package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A 1.21.11 or 26.1 client that another player pushes off a bed: the last move starts with its box still over the bed
 * and ends past it. Entity#collide resolves y first, so the bed clips the fall, Entity#getOnPosLegacy finds it through
 * the supporting block, and BedBlock#bounceUp reverses the velocity the next fall starts from.
 */
class JavaBedWalkOffClipTest {
    private static final double TOP = FLOOR_Y + 0.5625;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    /** LivingEntity#moveRelative of the forward key on the ground, along x at a yaw of -90. */
    private static final double INPUT = 0.98F * 0.1F;
    /** What another player's LivingEntity#pushEntities adds to deltaMovement after the first move. */
    private static final double PUSH = 0.03;
    /** The player's box still overlaps the bed, which ends at x = 1. */
    private static final double LAST_X = 1.29;
    private static final double FIRST_MOVE = 0.2;
    private static final double LAST_MOVE = FIRST_MOVE * GROUND_FRICTION + PUSH + INPUT;
    private static final double OFF_MOVE = LAST_MOVE * GROUND_FRICTION + INPUT;
    private static final double FALL_MOVE = OFF_MOVE * GROUND_FRICTION;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void theFirstFallAfterTheClipHoldsTheBounce(ClientVersion version) throws Exception {
        try (var f = walkOff(version)) {
            assertExact(f.tick(fallen(settle(settledFall())), false));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void aFallThatHoversPastTheBounceStillFlags(ClientVersion version) throws Exception {
        try (var f = walkOff(version)) {
            assertRejected(f.tick(fallen(settle(settledFall()) + 0.02), false), "VerticalOffset");
        }
    }

    /** A walk across the bed whose last move starts over it and ends past it, still on its top. */
    private static JavaTickFixture walkOff(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var registry = DataTables.defaults().registry();
        int head = registry.with(
                registry.with(registry.block("minecraft:pink_bed").defaultState(), "facing", "north"), "part", "head");
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), head);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 1), registry.with(head, "part", "foot"));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.addRemotePlayer(9001, new Vec3(0.5, TOP, 0.5), GameMode.SURVIVAL);
        f.place(new Vec3(LAST_X - LAST_MOVE - FIRST_MOVE, TOP, 0.5), new Vec3(FIRST_MOVE - INPUT, settledFall(), 0.0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        f.player.xRot = -90.0F;
        f.input(FORWARD);
        assertExact(f.tick(new Vec3(LAST_X - LAST_MOVE, TOP, 0.5), true));
        assertExact(f.tick(new Vec3(LAST_X, TOP, 0.5), true));
        f.player.compensatedEntities.removeEntity(9001);
        assertExact(f.tick(new Vec3(LAST_X + OFF_MOVE, TOP, 0.5), true));
        f.input(NONE);
        return f;
    }

    private static Vec3 fallen(double velocityY) {
        return new Vec3(LAST_X + OFF_MOVE + FALL_MOVE, TOP + velocityY, 0.5);
    }

    private static double settledFall() {
        double velocityY = -0.0784000015258789;
        for (int tick = 0; tick < 200; tick++) velocityY = settle(velocityY);
        return velocityY;
    }

    /** BedBlock#bounceUp of a falling velocity, then LivingEntity#travelInAir's gravity and drag. */
    private static double settle(double velocityY) {
        return (-velocityY * 0.66F - 0.08) * (double) 0.98F;
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
