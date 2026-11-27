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
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client holding shift at a floor's edge against a wall, from a capture: forward walks it off the edge on X
 * and into the wall on Z, forward-left walks it along the wall, and on the tick shift is released the move is the X
 * velocity Player#maybeBackOffFromEdge hid plus the input LocalPlayer#aiStep still slows from the previous keys.
 * Entity#getInputVector rotates each tick's input by the client's Mth#sin table index, so the hidden X stays exact.
 */
class JavaSneakEdgeWallReleaseTest {
    private static final double DX = -440.0;
    private static final double DY = FLOOR_Y - 95.0;
    private static final double DZ = 1728.0;
    private static final double HELD_X = 444.70187241080635;
    private static final Vec3 RELEASE = at(444.6150040998498, 95.0, -1720.659007157366);
    // The release tick's sneak-slowed input, scaled up to the input without LocalPlayer#modifyInput's 0.3 slow.
    private static final Vec3 UNSLOWED_EXTRA = new Vec3(-0.04108109, 0.0, 0.00640813).scale(1.0 / 0.3 - 1.0);

    @Test
    void theReleaseAfterAHoldAlongAWallMovesWithTheHiddenVelocity() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            holdAlongTheWall(f);

            f.input(keys(true, true, false));
            PredictionResult release = f.tick(RELEASE, true);
            assertTrue(exact(release), "release: " + describe(release));

            f.input(keys(true, false, false));
            f.command(PlayerCommandAction.START_SPRINTING);
            f.player.xRot = 1206.193603515625F;
            f.player.yRot = 27.40825843811035F;
            PredictionResult off = f.tick(at(444.4647527500278, 94.92159999847412, -1720.7272087466558), false);
            assertTrue(exact(off), "off the edge: " + describe(off));
        }
    }

    @Test
    void aReleaseThatSkipsTheSneakSlowFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            holdAlongTheWall(f);

            f.input(keys(true, true, false));
            PredictionResult release = f.tick(RELEASE.add(UNSLOWED_EXTRA), true);
            assertRejected(release, "NoSneakSlow");
        }
    }

    @Test
    void aReleasePastTheHiddenVelocityFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            holdAlongTheWall(f);

            f.input(keys(true, true, false));
            PredictionResult release = f.tick(RELEASE.add(-0.01, 0.0, 0.0), true);
            assertRejected(release, "NoSneakSlow");
        }
    }

    /** The capture's ticks from the still edge to the last tick shift is held, each one exact. */
    private static void holdAlongTheWall(JavaTickFixture f) {
        build(f);
        Vec3 edge = at(HELD_X, 95.0, -1720.699999988079);
        f.player.xRot = 1202.916259765625F;
        f.player.yRot = 25.858388900756836F;
        f.place(edge, Vec3.ZERO);
        f.input(keys(false, false, true));
        for (int tick = 0; tick < 3; tick++) {
            PredictionResult settled = f.tick(edge, true);
            assertTrue(exact(settled), "settled: " + describe(settled));
        }

        f.input(keys(true, false, true));
        rotation(f, 1205.895751953125F, 27.52747917175293F);
        rotation(f, 1206.134033203125F, 27.52747917175293F);
        for (int tick = 0; tick < 3; tick++) f.tickEnd();

        f.input(keys(true, true, true));
        for (double z : new double[] {-1720.6935918581955, -1720.683684888989, -1720.6718675532904}) {
            PredictionResult along = f.tick(at(HELD_X, 95.0, z), true);
            assertTrue(exact(along), "along the wall: " + describe(along));
        }
    }

    private static ServerboundPlayerInput keys(boolean forward, boolean left, boolean shift) {
        return new ServerboundPlayerInput(forward, false, left, false, false, shift, true);
    }

    /** A tick whose MOVE_PLAYER carries only the rotation, with the wall's horizontal collision. */
    private static void rotation(JavaTickFixture f, float yaw, float pitch) {
        f.player.xRot = yaw;
        f.player.yRot = pitch;
        var packet = new ServerboundMovePlayer(0, 0, 0, yaw, pitch, true, true, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
    }

    private static Vec3 at(double x, double y, double z) {
        return new Vec3(x + DX, y + DY, z + DZ);
    }

    /** The blocks of the capture's grid that the player's box can reach, translated by (DX, DY, DZ), as full cubes. */
    private static void build(JavaTickFixture f) {
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
            }
        }
        block(f, 445, 94, -1721);
        block(f, 445, 94, -1720);
        block(f, 445, 94, -1722);
        for (int x = 442; x <= 444; x++) block(f, x, 94, -1720);
        block(f, 445, 95, -1722);
        block(f, 445, 95, -1723);
        for (int x = 442; x <= 444; x++) block(f, x, 95, -1720);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
    }

    private static void block(JavaTickFixture f, int x, int y, int z) {
        f.player.compensatedWorld.updateBlock(
                new BlockPos(x + (int) DX, y + (int) DY, z + (int) DZ), BlockIds.STONE.defaultState());
    }
}
