package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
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
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A jump out of a shallow fluid meets a ledge higher than its first rise and steps onto it. Entity#move changed the
 * rise, so the vertical collision leaves the client no upward delta and it stands on the ledge a tick later.
 */
class JavaJumpStepOutOfFluidTest {
    private static final ServerboundPlayerInput JUMP_FORWARD =
            new ServerboundPlayerInput(true, false, false, false, true, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double FEET = 0.56908370296188;
    private static final double INPUT = 0.98F;
    private static final double FLUID_SPEED = 0.02F;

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
    void theLedgeEndsTheRise(Client client) throws Exception {
        try (var f = inLava(client)) {
            Vec3 ledge = stepOut(f);
            PredictionResult after = f.tick(new Vec3(ledge.x, FLOOR_Y + 1.0, ledge.z + slide()), true);
            assertTrue(exact(after), "after the step: " + describe(after));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aRiseAboveTheJumpOnTheLedgeFlags(Client client) throws Exception {
        try (var f = inLava(client)) {
            Vec3 ledge = stepOut(f);
            assertRejected(f.tick(new Vec3(ledge.x, ledge.y + 0.42F, ledge.z + slide()), false), "VerticalOffset");
        }
    }

    private static Vec3 stepOut(JavaTickFixture f) {
        f.input(JUMP_FORWARD);
        Vec3 ledge = new Vec3(0.5, FLOOR_Y + FEET + (float) (1.0 - FEET), 0.7 - 0.01 + FLUID_SPEED * INPUT);
        PredictionResult step = f.tick(ledge, false);
        assertTrue(exact(step), "step: " + describe(step));
        f.input(FORWARD);
        return ledge;
    }

    /** Lava halves the drift the step kept; the ledge tick adds the airborne input. */
    private static double slide() {
        return FLUID_SPEED * INPUT * 0.5 + 0.02F * INPUT;
    }

    /** The client left the floor by a teleport, which keeps Entity#onGround until its next move. */
    private static JavaTickFixture inLava(Client client) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, client.version);
        JavaTickFixture.floor(f.player);
        for (int x = -1; x <= 1; x++)
            for (int z = -1; z <= 1; z++) set(f.player, x, 0, z, "minecraft:obsidian");
        for (int z = 1; z <= 3; z++) set(f.player, 0, 0, z, "minecraft:obsidian");
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), BlockIds.LAVA.defaultState());
        f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        f.place(new Vec3(0.5, FLOOR_Y + FEET, 0.69), Vec3.ZERO);
        f.player.onGround = true;
        f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        return f;
    }

    private static void set(CultPlayer player, int x, int up, int z, String block) {
        player.compensatedWorld.updateBlock(
                new BlockPos(x, FLOOR_Y + up, z),
                DataTables.defaults().registry().block(block).defaultState());
    }
}
