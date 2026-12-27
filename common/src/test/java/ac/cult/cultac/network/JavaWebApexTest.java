package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

class JavaWebApexTest {
    @Test
    void aMotionAfterAWithheldRiseStartsAtTheApex() throws Exception {
        jump(false, false);
    }

    @Test
    void aShortenedMotionAfterAWithheldRiseStillFlags() throws Exception {
        jump(true, false);
    }

    @Test
    void theWallsClipBothHorizontalAxesAfterAWithheldRise() throws Exception {
        jump(false, true);
    }

    private static void jump(boolean shorten, boolean corner) throws Exception {
        try (var f = new JavaTickFixture()) {
            int web = DataTables.defaults().registry().block("minecraft:cobweb").defaultState();
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 3, 0), web);
            if (corner) {
                f.player.compensatedWorld.updateBlock(new BlockPos(-1, FLOOR_Y + 1, 0), BlockIds.STONE.defaultState());
                f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 1, -1), BlockIds.STONE.defaultState());
            }
            for (int i = 0; i < 3; i++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            Vec3 pos = new Vec3(corner ? 0.3F : 0.5, FLOOR_Y, corner ? 0.3F : 0.5);
            f.place(pos, Vec3.ZERO);
            f.tick(pos, true);
            f.input(new ServerboundPlayerInput(false, false, false, false, true, false, false));
            double dy = 0.42F;
            for (int i = 0; i < 5; i++) {
                pos = pos.add(0, dy, 0);
                var rise = f.tick(pos, false);
                assertTrue(exact(rise), describe(rise));
                dy = (dy - 0.08) * 0.98F;
            }
            // The head has entered the web. LivingEntity keeps dy above .003, but WebBlock scales
            // the rise below LocalPlayer.sendPosition's threshold, so this tick only sends its end.
            double withheld = dy * 0.05F;
            assertTrue(dy > 0.003 && withheld < 2.0E-4);
            double motion = corner ? -1284.0 / 16383 : -2048.0 / 16383;
            Vec3 velocity = corner ? new Vec3(-0.5, motion, -0.75) : new Vec3(0, motion, 0);
            int proof = f.velocity(velocity);
            f.tickEnd();
            double atApex = f.player.y;
            f.pongThrough(proof);
            double response = motion * 0.05F;
            Vec3 end = pos.add(0, withheld + (shorten ? response * 0.5 : response), 0);
            var packet = new ServerboundMovePlayer(end.x, end.y, end.z, 0, 0, false, corner, true, false);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
            f.tickEnd();
            var result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            double violations = f.player.checkManager.getKnockbackHandler().violations;
            if (shorten) {
                assertTrue(violations > 0, describe(result));
            } else {
                assertEquals(0.0, violations, describe(result));
                assertTrue(exact(result), describe(result));
                assertEquals(pos.y + withheld, atApex, 1.0E-12);
            }
        }
    }
}
