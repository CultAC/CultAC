package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The server's entity data clears the sprint flag of a sprinting client and leaves its minecraft:sprinting modifier.
 * LocalPlayer#aiStep then starts sprinting from the held sprint key and stops at the wall the last move met, and
 * LivingEntity#setSprinting(false) removes the modifier, so the tick travels at walking speed. The floor is gone and
 * shift is pressed, so Player#maybeBackOffFromEdge hides that input until the next tick.
 */
class JavaSneakEdgeSprintKeyStopTest {
    private static final List<ClientVersion> CLIENTS =
            List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3);
    private static final ServerboundPlayerInput SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput SPRINT_SHIFT =
            new ServerboundPlayerInput(true, false, false, false, false, true, true);
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, true);
    /** Forward is -x. */
    private static final float YAW = 90.0F;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    private static final double WALK = 0.98F * 0.1F;
    private static final double RUN = 0.98F * 0.13F;
    private static final double FALL = 0.08D * (double) 0.98F;

    @Test
    void theEdgeHidesTheWalkingInput() throws Exception {
        for (ClientVersion client : CLIENTS) {
            PredictionResult released = release(client, WALK);
            assertTrue(exact(released), client + " " + describe(released));
        }
    }

    @Test
    void aReleaseWithTheSprintingInputFlags() throws Exception {
        for (ClientVersion client : CLIENTS) assertRejected(release(client, RUN), "NoSneakSlow");
    }

    /** The fall after a tick held over the removed floor, with {@code input} hidden in it. */
    private static PredictionResult release(ClientVersion client, double input) throws Exception {
        try (var f = new JavaTickFixture(
                client == ClientVersion.V_1_21_11 ? ProtocolVersion.V1_21_11 : ProtocolVersion.MODEL, client)) {
            f.player.xRot = YAW;
            Vec3 position = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(position, new Vec3(0.0, -FALL, 0.0));
            f.input(SPRINT);
            f.command(PlayerCommandAction.START_SPRINTING);
            double x = -RUN;
            position = position.add(x, 0.0, 0.0);
            PredictionResult run = f.tick(position, true);
            assertTrue(exact(run), client + " run: " + describe(run));

            f.player.sprintState.onServerFlag(false);
            for (int blockX = -8; blockX <= 8; blockX++) {
                for (int blockZ = -8; blockZ <= 8; blockZ++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(blockX, FLOOR_Y - 1, blockZ), BlockIds.AIR.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.input(SPRINT_SHIFT);
            f.command(PlayerCommandAction.STOP_SPRINTING);
            position = position.add(0.0, -FALL, 0.0);
            PredictionResult held = f.tick(position, false);
            assertTrue(exact(held), client + " held: " + describe(held));

            f.input(SHIFT);
            x = (x * GROUND_FRICTION - input) * GROUND_FRICTION;
            return f.tick(position.add(x, (-FALL - 0.08D) * (double) 0.98F, 0.0), false);
        }
    }
}
