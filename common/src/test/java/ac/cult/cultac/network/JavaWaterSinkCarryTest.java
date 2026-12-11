package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A client floating in open water with no movement keys and a vertical deltaMovement under 0.003. LocalPlayer#aiStep
 * runs goDownInWater's -0.04F while shift is held before LivingEntity#aiStep zeroes an axis under 0.003, so the carried
 * y survives the cut only on a tick that sinks.
 */
class JavaWaterSinkCarryTest {
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput JUMP_SHIFT =
            new ServerboundPlayerInput(false, false, false, false, true, true, false);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final List<ClientVersion> CLIENTS =
            List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3);
    private static final List<Double> CARRIES = List.of(-0.0029, -0.0014526310976293645, -0.0012, 0.0012, 0.0029);
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 2, 0.5);

    @Test
    void aSinkKeepsTheCarryUnderTheCut() throws Exception {
        for (ClientVersion client : CLIENTS) {
            for (double carry : CARRIES) {
                PredictionResult result = sink(client, SHIFT, carry, carry + (double) -0.04F);
                assertTrue(exact(result), client + " carry " + carry + ": " + describe(result));
            }
        }
    }

    @Test
    void aSinkDeeperThanTheCarryIsRejected() throws Exception {
        for (ClientVersion client : CLIENTS) {
            for (double carry : CARRIES) {
                assertRejected(sink(client, SHIFT, carry, carry + (double) -0.04F - 0.004), "VerticalOffset");
            }
        }
    }

    @Test
    void aJumpAfterTheSinkKeepsTheCarryUnderTheCut() throws Exception {
        for (ClientVersion client : CLIENTS) {
            for (double carry : CARRIES) {
                double dy = carry + (double) -0.04F + (double) 0.04F;
                PredictionResult result = sink(client, JUMP_SHIFT, carry, dy);
                assertTrue(exact(result), client + " carry " + carry + ": " + describe(result));
                assertRejected(sink(client, JUMP_SHIFT, carry, dy - 0.004), "VerticalOffset");
            }
        }
    }

    @Test
    void withoutShiftTheCarryIsCut() throws Exception {
        for (ClientVersion client : CLIENTS) {
            for (double carry : CARRIES) {
                PredictionResult cut = sink(client, NONE, carry, 0.0);
                assertTrue(exact(cut), client + " carry " + carry + ": " + describe(cut));
                if (carry < 0.0) assertRejected(sink(client, NONE, carry, carry), "VerticalOffset");
            }
        }
    }

    private static PredictionResult sink(ClientVersion client, ServerboundPlayerInput input, double carry, double dy)
            throws Exception {
        try (var f = new JavaTickFixture()) {
            setField(CultPlayer.class, f.player, "resolvedClientVersion", client);
            f.water(new BlockPos(-8, FLOOR_Y, -8), new BlockPos(8, FLOOR_Y + 5, 8));
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;
            f.place(START, new Vec3(0.0, carry, 0.0));
            f.input(input);
            return f.tick(START.add(0.0, dy, 0.0), false);
        }
    }
}
