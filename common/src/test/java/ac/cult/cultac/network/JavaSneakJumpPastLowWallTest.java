package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A crouched jump over low snow against the chests behind it, whose faces stand a sixteenth further back.
 * Entity#collide moves along Y first, so the move passes the snow and ends flush against the chests. With two keys the
 * free axis shows more input than one sneak-slowed key gives, and the clipped axis hides the rest.
 */
class JavaSneakJumpPastLowWallTest {
    private static final List<ClientVersion> CLIENTS =
            List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3);
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(true, false, true, false, true, true, false);
    private static final int WALL_X = 2;
    private static final double CHEST_INSET = 0.0625D;
    private static final double GAP = 0.05D;
    private static final double SPEED = 0.3D;
    private static final float YAW = 15.0F;

    @Test
    void theClippedAxisHidesTheRestOfADiagonal() throws Exception {
        for (ClientVersion client : CLIENTS) {
            PredictionResult jump = jump(client, 0.0);
            assertTrue(exact(jump), client + " " + describe(jump));
        }
    }

    @Test
    void moreThanADiagonalOnTheFreeAxisFlags() throws Exception {
        for (ClientVersion client : CLIENTS) assertFalse(jump(client, 0.02).getFlags().isEmpty());
    }

    private static PredictionResult jump(ClientVersion client, double past) throws Exception {
        try (var f = new JavaTickFixture(
                client == ClientVersion.V_1_21_11 ? ProtocolVersion.V1_21_11 : ProtocolVersion.MODEL, client)) {
            var registry = DataTables.defaults().registry();
            int snow = registry.with(registry.block("minecraft:snow").defaultState(), "layers", "4");
            int chest = registry.block("minecraft:chest").defaultState();
            for (int z = -4; z <= 4; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(WALL_X, FLOOR_Y, z), snow);
                f.player.compensatedWorld.updateBlock(new BlockPos(WALL_X, FLOOR_Y + 1, z), chest);
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.player.xRot = YAW;
            Vec3 position = new Vec3(WALL_X - (double) 0.3F - GAP, FLOOR_Y, 0.5);
            f.place(position.add(-SPEED, 0.0, 0.0), new Vec3(SPEED, -0.0784000015258789D, 0.0));
            f.input(SHIFT);
            PredictionResult slide = f.tick(position, true);
            assertTrue(exact(slide), client + " slide: " + describe(slide));

            f.input(JUMP);
            Vec3 input = ClientMoveInput.of(f, JUMP, 0.3F, 0.1F, YAW);
            return f.tick(position.add(GAP + CHEST_INSET, 0.42F, input.z + past), false);
        }
    }
}
