package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * A server teleport puts a client with jump held in the way of a block that an up piston lifts. The
 * PistonMovingBlockEntity#moveCollidedEntities is an Entity#move with MoverType.PISTON: it moves the player at most
 * 0.51 up, leaves Entity#deltaMovement alone and, moving up, clears Entity#onGround. The next travel therefore cannot
 * jump, and the fall goes on from the velocity it had.
 */
class JavaPistonShoveGroundTest {
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final double SHOVE = 0.51;
    private static final double FIRST_FALL = -0.08 * (double) 0.98F;
    private static final double SECOND_FALL = (FIRST_FALL - 0.08) * (double) 0.98F;
    // More than one full shove below the lifted block's top after its last pass.
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y + 1.0444, 0.5);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void theFallGoesOnThroughTheShove(ClientVersion version) throws Exception {
        try (var f = shoved(version)) {
            Vec3 at = AT.add(0, SHOVE + FIRST_FALL, 0);
            PredictionResult lifted = f.tick(at, false);
            assertTrue(exact(lifted), "lifted " + describe(lifted));
            at = at.add(0, SECOND_FALL, 0);
            PredictionResult falling = f.tick(at, false);
            assertTrue(exact(falling), "falling " + describe(falling));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void aJumpOutOfTheShoveNeedsGroundTheShoveCleared(ClientVersion version) throws Exception {
        try (var f = shoved(version)) {
            assertRejected(f.tick(AT.add(0, SHOVE + 0.42F, 0), false), "GroundSpoof");
        }
    }

    /** The client at rest at {@link #AT}, in the air, at the end of the tick whose pass finishes the lift. */
    private static JavaTickFixture shoved(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var registry = DataTables.defaults().registry();
        BlockPos base = new BlockPos(0, FLOOR_Y - 1, 0);
        int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "up");
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.input(JUMP);
        Vec3 above = AT.add(0, 3, 0);
        f.place(above, Vec3.ZERO);
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.UP.get3DDataValue(), piston);
        PredictionResult before = f.tick(above, false);
        assertTrue(exact(before), "before " + describe(before));
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.playerPosition(AT, Vec3.ZERO, Set.of());
        PredictionResult accepted = f.tick(AT, false);
        assertTrue(exact(accepted), "accepted " + describe(accepted));
        return f;
    }
}
