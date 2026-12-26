package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Before 26.3 PistonMovingBlockEntity shoves the client after it sent its position, and Entity#move with
 * MoverType.PISTON clears Entity#onGround. A player_position the client handles next replaces the position and leaves
 * the ground alone, so the travel from the new position starts off the ground. The client stands still, so the tick of
 * the second pass, the one that reaches it, sends no movement.
 */
class JavaPistonShoveTeleportGroundTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final float WEST = 90.0F;
    private static final Vec3 TARGET = new Vec3(-3.5, FLOOR_Y, 0.5);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theTravelAfterTheTeleportStartsOffTheGround(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            PredictionResult first = airStep(f, true);
            assertTrue(exact(first), describe(first));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void withoutAShoveTheGroundStays(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            PredictionResult first = airStep(f, false);
            assertFalse(first.getFlags().isEmpty(), describe(first));
        }
    }

    /**
     * Player#tick ends with updatePlayerPose, and Level#tickBlockEntities follows, so the shove meets the pose of the
     * tick's end: a client that crouches on a slab, clear of a block that moves in above it, stands up in its reach.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aClientThatStandsUpInTheTickOfTheShoveIsShoved(ClientVersion version) throws Exception {
        for (boolean stands : new boolean[] {true, false}) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                for (int x = -8; x <= 0; x++) {
                    for (int z = -1; z <= 1; z++) {
                        f.player.compensatedWorld.updateBlock(
                                new BlockPos(x, FLOOR_Y, z),
                                REGISTRY.block("minecraft:smooth_stone_slab").defaultState());
                    }
                }
                Vec3 at = new Vec3(-0.137, FLOOR_Y + 0.5, 0.5);
                PredictionResult first = airStep(f, true, FLOOR_Y + 2, at, TARGET.add(0, 0.5, 0), stands);
                if (stands) assertTrue(exact(first), describe(first));
                else assertFalse(first.getFlags().isEmpty(), describe(first));
            }
        }
    }

    /** Stands in reach of the block's second pass, takes the teleport and plays a step with the input of the air. */
    private static PredictionResult airStep(JavaTickFixture f, boolean piston) throws Exception {
        return airStep(f, piston, FLOOR_Y + 1, new Vec3(-0.137, FLOOR_Y, 0.5), TARGET, null);
    }

    /** {@code standsUp}: whether a crouching client stands up in the tick of the second pass; null for a standing one. */
    private static PredictionResult airStep(
            JavaTickFixture f, boolean piston, int blockY, Vec3 at, Vec3 target, Boolean standsUp) throws Exception {
        BlockPos base = new BlockPos(2, blockY, 0);
        int state = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "west");
        f.player.compensatedWorld.updateBlock(base, state);
        f.player.compensatedWorld.updateBlock(
                new BlockPos(1, blockY, 0), REGISTRY.block("minecraft:stone").defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = WEST;
        f.player.yRot = 0.0F;
        f.place(at, new Vec3(0, -0.08 * (double) 0.98F, 0));
        f.player.onGround = f.player.lastOnGround = true;
        if (standsUp != null) f.input(SHIFT);
        stand(f, at);
        stand(f, at);
        if (piston) {
            JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.WEST.get3DDataValue(), state);
        }
        f.tickEnd();
        if (standsUp == Boolean.TRUE) f.input(NONE);
        f.tickEnd();
        f.input(FORWARD);
        JavaShulkerLidPushTest.serverTeleport(f, target, new RelativeFlag(0), target);
        f.player.xRot = WEST;
        f.player.yRot = 0.0F;
        return f.tick(target.add(ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, WEST).x, 0, 0), false);
    }

    private static void stand(JavaTickFixture f, Vec3 at) {
        PredictionResult still = f.tick(at, true);
        assertTrue(exact(still), "still " + describe(still));
    }
}
