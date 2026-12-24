package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client falls to the floor of shallow flowing lava, whose flow stops before the client walks on. LivingEntity#checkFallDamage
 * runs inside the move of a client out of water: from 26.1 its updateFluidInteraction pushes by the lava the move
 * reached, scaled by its depth below 0.4, and the 1.21.11 updateInWaterStateAndDoWaterCurrentPushing by water only.
 */
class JavaLavaEntryCurrentTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final Vec3 ABOVE = new Vec3(0.5D, FLOOR_Y + 0.4D, 0.5D);
    private static final Vec3 FALL = new Vec3(0.05D, -0.5D, 0.0D);
    private static final double AIR_FRICTION = 0.91F;
    private static final double LAVA_FLOW = 0.0023333333333333335D;
    /** Level 5 lava is 3/9 of a block deep. */
    private static final double PUSH = LAVA_FLOW * (double) (3.0F / 9.0F);
    private static final float DOWNSTREAM = -90.0F;

    enum Client {
        V_26_1(ClientVersion.V_26_1),
        V_26_2(ClientVersion.V_26_2),
        V_26_3(ClientVersion.V_26_3);

        final ClientVersion version;

        Client(ClientVersion version) {
            this.version = version;
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void theLavaALandingReachesPushesTheNextTick(Client client) throws Exception {
        PredictionResult result = afterLanding(client.version, PUSH);
        assertTrue(exact(result), describe(result));
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aPushOfDeeperLavaFlags(Client client) throws Exception {
        assertFlags(afterLanding(client.version, LAVA_FLOW));
    }

    @Test
    void anOldClientTakesNoLavaPushFromItsLanding() throws Exception {
        PredictionResult result = afterLanding(ClientVersion.V_1_21_11, 0.0D);
        assertTrue(exact(result), describe(result));
        assertFlags(afterLanding(ClientVersion.V_1_21_11, PUSH));
    }

    private static void assertFlags(PredictionResult result) {
        assertFalse(result.isExempt(), describe(result));
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }

    /** The tick after a landing whose deltaMovement took {@code push} along the flow. */
    private static PredictionResult afterLanding(ClientVersion version, double push) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var registry = DataTables.defaults().registry();
            set(f, 0, registry.with(BlockIds.LAVA.defaultState(), "level", "5"));
            set(f, 1, registry.with(BlockIds.LAVA.defaultState(), "level", "6"));
            f.place(ABOVE, FALL);
            f.player.onGround = false;
            f.player.lastOnGround = false;
            f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.FALSE);
            f.player.xRot = DOWNSTREAM;
            f.player.yRot = 0.0F;
            f.input(NONE);
            Vec3 landed = new Vec3(ABOVE.x + FALL.x, FLOOR_Y, ABOVE.z);
            PredictionResult landing = f.tick(landed, true);
            assertTrue(exact(landing), describe(landing));
            set(f, 1, registry.block("minecraft:cobblestone").defaultState());
            f.input(FORWARD);
            Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, DOWNSTREAM);
            return f.tick(landed.add((FALL.x + push) * AIR_FRICTION + input.x, 0.0D, input.z), true);
        }
    }

    private static void set(JavaTickFixture f, int x, int state) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, 0), state);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }
}
