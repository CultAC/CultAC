package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ElytraTransform;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import org.junit.jupiter.api.Test;

class JavaGlideEdgeTest {
    @Test
    void releasingShiftRestoresTheFullGlideAcrossTheLedge() throws Exception {
        PredictionResult last = glide(0);
        assertTrue(exact(last), describe(last));
    }

    @Test
    void releaseCannotAddExtraSpeed() throws Exception {
        PredictionResult last = glide(0.07);
        assertFalse(last.isExempt(), describe(last));
        assertFalse(last.getFlags().isEmpty(), describe(last));
    }

    private static PredictionResult glide(double extra) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            for (int x = 0; x <= 3; x++) {
                for (int z = -2; z <= 4; z++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
                }
            }
            for (int i = 0; i < 3; i++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.player.isGliding = true;
            f.player.refreshPlayerPose();
            f.player.xRot = -45;
            f.player.yRot = 0;
            Vec3 velocity = new Vec3(0.21, 0, 0.21);
            Vec3 at = new Vec3(-0.04, FLOOR_Y, 0.5);
            f.place(at, velocity);
            f.input(new ServerboundPlayerInput(true, false, false, false, false, true, false));
            for (int i = 0; i < 5; i++) {
                Vec3 travel = ElytraTransform.getElytraMovement(f.player, velocity, ReachUtils.getLook(f.player, -45, 0), 0, 0.08);
                velocity = new Vec3(travel.x, 0, travel.z);
                if (i == 4) {
                    f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
                    return f.tick(at.add(velocity.x + extra, 0, velocity.z), true);
                }
                // Player#maybeBackOffFromEdge changes movement before collision, leaving deltaMovement intact.
                double moved = velocity.x;
                while (moved > 0 && at.x + moved - 0.3F + 1.0E-7 >= 0) moved = Math.max(0, moved - 0.05);
                at = at.add(moved, 0, velocity.z);
                PredictionResult result = f.tick(at, true);
                assertTrue(exact(result), i + " " + describe(result));
            }
            throw new AssertionError();
        }
    }
}
