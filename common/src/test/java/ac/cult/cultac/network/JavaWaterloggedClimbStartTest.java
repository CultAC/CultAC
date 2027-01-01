package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A climb whose next tick starts in water with jump held. The travel leaves the climb's y in deltaMovement and the next
 * LivingEntity#aiStep adds jumpInLiquid's 0.04F to it before that tick's move.
 */
class JavaWaterloggedClimbStartTest {
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final ServerboundPlayerInput FORWARD_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, false);
    private static final ServerboundPlayerInput FORWARD_SPRINT_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, true);
    private static final double FALL = -0.5;
    private static final Vec3 ABOVE = new Vec3(0.5, FLOOR_Y + 2.1, 0.5);
    /** LivingEntity#travelInAir after the climb's 0.2. */
    private static final double DRY_CLIMB = (0.2 - 0.08) * 0.98F;
    /** LivingEntity#travelInWater after the climb's 0.2, with getFluidFallingAdjustedMovement's gravity. */
    private static final double WET_CLIMB = 0.2 * 0.8F - 0.005;

    /** A jumping fall that ends on a waterlogged ladder climbs, and the tick after it starts in the ladder's water. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aFallOntoAWaterloggedLadderStartsWithTheClimbAndTheLiquidJump(ClientVersion version) throws Exception {
        try (var f = fallOntoTheLadder(version)) {
            double y = ABOVE.y + FALL;
            double climb = DRY_CLIMB + 0.04F;
            assertExact(f.tick(new Vec3(0.5, y += climb, 0.5), false));
            assertExact(f.tick(new Vec3(0.5, y + climb * 0.8F - 0.005 + 0.04F, 0.5), false));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aSecondLiquidJumpOnTheClimbStillFlags(ClientVersion version) throws Exception {
        try (var f = fallOntoTheLadder(version)) {
            double y = ABOVE.y + FALL + DRY_CLIMB + 0.04F + 0.04F;
            assertRejected(f.tick(new Vec3(0.5, y, 0.5), false), "VerticalOffset");
        }
    }

    /**
     * A climber beside lava whose ladder has just been waterlogged: the client may be in the new water, which
     * LivingEntity#travelInFluid prefers over the lava, so the climb's y may be the one travelInWater leaves.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aClimbInWaterTheClientMayHaveStartsWithTheLiquidJump(ClientVersion version) throws Exception {
        try (var f = climbBesideLava(version)) {
            assertExact(climbTick(f, WET_CLIMB + 0.04F));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aFasterClimbInWaterTheClientMayHaveStillFlags(ClientVersion version) throws Exception {
        try (var f = climbBesideLava(version)) {
            assertRejected(climbTick(f, WET_CLIMB + 0.04F + 0.02), "VerticalOffset");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void stoppingSprintCannotApplyGravityToThePreviousClimb(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            climbInWater(f, true);
            command(f, PlayerCommandAction.STOP_SPRINTING);
            f.input(JUMP);
            // Entity#updateSwimming ran before the sprint stopped, so Player#travel still turns the rise along the look.
            double rise = 0.2 * 0.8F + 0.04F;
            assertExact(climbTick(f, rise - rise * 0.06));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void startingSprintCannotSkipGravityOnThePreviousClimb(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            climbInWater(f, false);
            command(f, PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD_SPRINT_JUMP);
            assertRejected(climbTick(f, 0.2 * 0.8F + 0.04F), "VerticalOffset");
        }
    }

    private static void climbInWater(JavaTickFixture f, boolean sprint) {
        f.water(new BlockPos(-2, FLOOR_Y, -2), new BlockPos(2, FLOOR_Y + 6, 2));
        for (int y = FLOOR_Y; y <= FLOOR_Y + 6; y++) place(f, y, true);
        settle(f);
        f.place(new Vec3(0.5, FLOOR_Y + 1.2, 0.8125 - 0.3), Vec3.ZERO);
        if (sprint) command(f, PlayerCommandAction.START_SPRINTING);
        f.input(sprint ? FORWARD_SPRINT_JUMP : FORWARD_JUMP);
        assertExact(climbTick(f, 0.04F));
    }

    private static void command(JavaTickFixture f, PlayerCommandAction action) {
        var command = new ServerboundPlayerCommand(f.player.entityID, action, 0);
        new PacketEntityAction().onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, command), f.player, command);
    }

    private static JavaTickFixture fallOntoTheLadder(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.water(new BlockPos(-2, FLOOR_Y, -2), new BlockPos(2, FLOOR_Y + 1, 2));
        place(f, FLOOR_Y + 1, true);
        settle(f);
        f.place(ABOVE, new Vec3(0, FALL, 0));
        f.input(JUMP);
        assertExact(f.tick(ABOVE.add(new Vec3(0, FALL, 0)), false));
        return f;
    }

    /** One tick in the lava at x = -1, against the ladder whose block two above the feet's has just been waterlogged. */
    private static JavaTickFixture climbBesideLava(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        for (int y = FLOOR_Y; y <= FLOOR_Y + 6; y++) {
            place(f, y, false);
            f.player.compensatedWorld.updateBlock(new BlockPos(-1, y, 0), BlockIds.LAVA.defaultState());
        }
        settle(f);
        // A north-facing ladder's shape starts 13/16 into its block.
        f.place(new Vec3(0.2, FLOOR_Y + 1.2, 0.8125 - 0.3), Vec3.ZERO);
        f.input(FORWARD_JUMP);
        place(f, FLOOR_Y + 2, true);
        assertExact(climbTick(f, 0.04F));
        return f;
    }

    private static PredictionResult climbTick(JavaTickFixture f, double rise) {
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        var packet = new ServerboundMovePlayer(
                f.player.x, f.player.y + rise, f.player.z, 0.0F, 0.0F, false, true, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertTrue(result != before, "the tick committed no prediction");
        return result;
    }

    private static void place(JavaTickFixture f, int y, boolean waterlogged) {
        int ladder = DataTables.defaults()
                .registry()
                .with(BlockIds.LADDER.defaultState(), "waterlogged", String.valueOf(waterlogged));
        f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 0), ladder);
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
