package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * PistonMovingBlockEntity#moveCollidedEntities moves remote entities on the client as well. The server knows nothing of
 * a player that only its clients have, so nothing brings that player back, and its LivingEntity#pushEntities pushes
 * from where the piston left it.
 */
class PistonMovedPusherTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final int PUSHER = 71;
    private static final BlockPos PISTON = new BlockPos(3, FLOOR_Y + 1, -1);
    /** Flush with the piston's front face. */
    private static final Vec3 SPAWN = new Vec3(3.5, FLOOR_Y, (double) (0.6F / 2.0F));
    /** The head's two sweeps, to z 0.5 and to z 1.0, each leave a box 0.01 past them. */
    private static final Vec3 SHOVED = SPAWN.add(0, 0, 1.01);

    private static final Vec3 PLAYER = new Vec3(3.0, FLOOR_Y, 1.6);

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2"})
    void aPlayerAPistonMovedPushesFromWhereItWasLeft(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            extend(f);
            PredictionResult pushed = f.tick(PLAYER.add(push()), true);
            assertTrue(exact(pushed), describe(pushed));
        }
    }

    @Test
    void theSamePushWithoutThePistonFlags() throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11)) {
            for (int tick = 0; tick < 3; tick++) f.tick(PLAYER, true);
            PredictionResult pushed = f.tick(PLAYER.add(push()), true);
            assertTrue(pushed.hasEffectiveFlags(), describe(pushed));
        }
    }

    @Test
    void aMovePastThePushFlags() throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11)) {
            extend(f);
            PredictionResult pushed = f.tick(PLAYER.add(push().scale(3.0)), true);
            assertTrue(pushed.hasEffectiveFlags(), describe(pushed));
        }
    }

    /** InterpolationHandler#interpolateTo from a look packet keeps InterpolationHandler#position. */
    @Test
    void aLookAfterTheShoveLeavesThePusherThere() throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11)) {
            extend(f);
            var pusher = f.player.compensatedEntities.getEntity(PUSHER);
            pusher.onBundleFirstTransaction(false, false, 0, 0, 0, 40.0F, 0.0F, f.player);
            pusher.onSecondTransaction();
            for (int tick = 0; tick < 4; tick++) f.tickEnd();
            assertEquals(SHOVED.z, pusher.clientPhysicalPosition.z, 1.0E-6);
        }
    }

    /** The server's next relative move adds to the last position it sent, which the piston leaves alone. */
    @Test
    void theCodecBaseStaysWhereTheServerPutIt() throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11)) {
            extend(f);
            var pusher = f.player.compensatedEntities.getEntity(PUSHER);
            assertEquals(SHOVED.z, pusher.clientPhysicalPosition.z, 1.0E-6);
            assertEquals(SPAWN, pusher.desyncClientPos);
        }
    }

    /** Two ticks sweep the head out, and the third runs the pushes that the next travel moves by. */
    private static void extend(JavaTickFixture f) {
        JavaPistonSlimeLaunchTest.blockEvent(
                f,
                PISTON,
                0,
                Direction.SOUTH.get3DDataValue(),
                f.player.compensatedWorld.getBlockStateIdAt(PISTON));
        for (int tick = 0; tick < 3; tick++) {
            PredictionResult stood = f.tick(PLAYER, true);
            assertTrue(exact(stood), describe(stood));
        }
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.compensatedWorld.updateBlock(
                PISTON, REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "south"));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.addRemotePlayer(PUSHER, SPAWN, GameMode.SURVIVAL);
        f.place(PLAYER, Vec3.ZERO);
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        PredictionResult stood = f.tick(PLAYER, true);
        assertTrue(exact(stood), describe(stood));
        return f;
    }

    /** Entity#push from {@link #SHOVED}. */
    private static Vec3 push() {
        double x = PLAYER.x - SHOVED.x;
        double z = PLAYER.z - SHOVED.z;
        double root = Math.sqrt(Math.max(Math.abs(x), Math.abs(z)));
        return new Vec3(x / root * 0.05F, 0, z / root * 0.05F);
    }
}
