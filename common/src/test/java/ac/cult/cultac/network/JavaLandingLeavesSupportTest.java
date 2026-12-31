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
 * Entity#collide clips y first, at the x and z the tick started from, then the longer horizontal axis. A player falling
 * past the side of one bed lands on the corner of another. The same move's x leaves that corner and the block above the
 * beds that stood in the way of z, and its input takes z over the first bed. The landing bounces, and both horizontal
 * axes keep their velocity.
 */
class JavaLandingLeavesSupportTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double GRAVITY = 0.08D;
    private static final double AIR_DRAG = 0.98F;
    private static final double AIR_FRICTION = 0.91F;
    private static final double BED_TOP = 0.5625D;
    /** The height above the floor and the velocity of the last tick of a jump from it, before that tick's move. */
    private static final double DROP;

    private static final Vec3 FALL;

    static {
        double height = 0.0;
        double velocity = 0.42F;
        while (height + velocity > 0.0) {
            height += velocity;
            velocity = (velocity - GRAVITY) * AIR_DRAG;
        }
        DROP = height;
        FALL = new Vec3(0.06, velocity, 0.0);
    }

    /** The player's side touches the bed beyond z 0; 0.015 of its box is over the bed at x 0. */
    private static final Vec3 START = new Vec3(1.285, FLOOR_Y + BED_TOP + DROP, 0.6F / 2.0F);
    private static final double INPUT = 0.98F * 0.02F;

    enum Client {
        V_1_21_11(ClientVersion.V_1_21_11),
        V_26_2(ClientVersion.V_26_2),
        V_26_3(ClientVersion.V_26_3);

        final ClientVersion version;

        Client(ClientVersion version) {
            this.version = version;
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aLandingThatLeavesItsSupportKeepsBothHorizontalAxes(Client client) throws Exception {
        try (var f = falling(client, true)) {
            Vec3 at = START.add(FALL.x, -DROP, -INPUT);
            PredictionResult landing = f.tick(at, true);
            assertTrue(exact(landing), describe(landing));
            f.input(NONE);
            PredictionResult bounce = f.tick(at.add(carried(client)), false);
            assertTrue(exact(bounce), describe(bounce));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aBounceHigherThanTheFallFlags(Client client) throws Exception {
        try (var f = falling(client, true)) {
            Vec3 at = START.add(FALL.x, -DROP, -INPUT);
            assertTrue(exact(f.tick(at, true)));
            f.input(NONE);
            assertRejected(f.tick(at.add(carried(client)).add(0.0D, 0.2D, 0.0D), false), "VerticalOffset");
        }
    }

    /** Entity#move leaves no velocity on an axis a wall stopped, also once that wall is gone. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void theVelocityAWallStoppedFlags(Client client) throws Exception {
        try (var f = falling(client, true)) {
            BlockPos wall = new BlockPos(1, FLOOR_Y + 1, -1);
            set(f, wall, BlockIds.STONE.defaultState());
            f.input(NONE);
            f.place(START, FALL.add(0.0D, 0.0D, -0.2D));
            Vec3 at = START.add(FALL.x, -DROP, 0.0D);
            PredictionResult landing = f.tick(at, true);
            assertTrue(exact(landing), describe(landing));
            set(f, wall, BlockIds.AIR.defaultState());
            Vec3 bounce = new Vec3(FALL.x * AIR_FRICTION, carried(client).y, 0.0D);
            assertFlags(f.tick(at.add(bounce).add(0.0D, 0.0D, -0.2D * AIR_FRICTION), false));
        }
    }

    /** Without the bed the start is over, nothing stops the fall beside the other bed. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aLandingWithNothingUnderItsStartFlags(Client client) throws Exception {
        try (var f = falling(client, false)) {
            assertRejected(f.tick(START.add(FALL.x, -DROP, -INPUT), true), "VerticalOffset");
        }
    }

    private static void assertFlags(PredictionResult result) {
        assertFalse(result.isExempt(), describe(result));
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }

    private static Vec3 carried(Client client) {
        double bounce;
        if (client.version.isNewerThanOrEquals(ClientVersion.V_26_2)) {
            double portion = -DROP / FALL.y;
            bounce = (portion * GRAVITY - FALL.y) * (1.0D + portion * (AIR_DRAG - 1.0D)) * 0.75D;
        } else {
            bounce = -FALL.y * 0.66F;
        }
        return new Vec3(FALL.x * AIR_FRICTION, (bounce - GRAVITY) * AIR_DRAG, -INPUT * AIR_FRICTION);
    }

    private static JavaTickFixture falling(Client client, boolean support) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, client.version);
        int bed = DataTables.defaults().registry().block("minecraft:blue_bed").defaultState();
        if (support) set(f, new BlockPos(0, FLOOR_Y, 0), bed);
        set(f, new BlockPos(1, FLOOR_Y, -1), bed);
        set(f, new BlockPos(0, FLOOR_Y + 1, -1), BlockIds.STONE.defaultState());
        f.place(START, FALL);
        f.player.onGround = false;
        f.player.lastOnGround = false;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.FALSE);
        f.player.xRot = 180.0F;
        f.player.yRot = 0.0F;
        f.input(FORWARD);
        return f;
    }

    private static void set(JavaTickFixture f, BlockPos at, int state) {
        f.player.compensatedWorld.updateBlock(at, state);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }
}
