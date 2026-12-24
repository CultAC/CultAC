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

    /** Stands in reach of the block's second pass, takes the teleport and plays a step with the input of the air. */
    private static PredictionResult airStep(JavaTickFixture f, boolean piston) throws Exception {
        BlockPos base = new BlockPos(2, FLOOR_Y + 1, 0);
        int state = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "west");
        f.player.compensatedWorld.updateBlock(base, state);
        f.player.compensatedWorld.updateBlock(
                new BlockPos(1, FLOOR_Y + 1, 0), REGISTRY.block("minecraft:stone").defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = WEST;
        f.player.yRot = 0.0F;
        Vec3 at = new Vec3(-0.137, FLOOR_Y, 0.5);
        f.place(at, new Vec3(0, -0.08 * (double) 0.98F, 0));
        f.player.onGround = f.player.lastOnGround = true;
        stand(f, at);
        stand(f, at);
        if (piston) {
            JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.WEST.get3DDataValue(), state);
        }
        f.tickEnd();
        f.tickEnd();
        f.input(FORWARD);
        JavaShulkerLidPushTest.serverTeleport(f, TARGET, new RelativeFlag(0), TARGET);
        f.player.xRot = WEST;
        f.player.yRot = 0.0F;
        return f.tick(TARGET.add(ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, WEST).x, 0, 0), false);
    }

    private static void stand(JavaTickFixture f, Vec3 at) {
        PredictionResult still = f.tick(at, true);
        assertTrue(exact(still), "still " + describe(still));
    }
}
