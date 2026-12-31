package ac.cult.cultac.network;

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
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A sprint jump whose rise passes a pointed dripstone tip that clips the X move: Entity#collide then tries the
 * collider heights as steps, the height 0 of the tip underfoot first, and keeps that unraised move because the
 * moveRelative input carries its Z past where the jump's own move stops. The terrain is the client's around
 * x -52, z 172, raised by {@link #DY}; the start, velocity, rotation, keys and end are its tick.
 */
class DripstoneJumpStepTest {
    private static final int DY = 88;
    private static final Vec3 START = new Vec3(-51.87214441940363, -24.3125 + DY, 171.77191390628636);
    private static final Vec3 VELOCITY = new Vec3(-0.12615000753149452, -0.0784000015258789, 0.1204727695494051);
    private static final Vec3 STEPPED_END = new Vec3(-52.15981822295947, -24.3125 + DY, 172.06666666269302);
    private static final float YAW = -345.6246337890625F;
    private static final float PITCH = 19.949024200439453F;
    private static final ServerboundPlayerInput FORWARD_RIGHT_JUMP_SPRINT =
            new ServerboundPlayerInput(true, false, false, true, true, false, true);
    private static final ServerboundPlayerInput JUMP_SPRINT =
            new ServerboundPlayerInput(false, false, false, false, true, false, true);
    private static final BlockPos CLIPPING_TIP = new BlockPos(-53, -24 + DY, 172);
    private static final List<ClientVersion> CLIENTS =
            List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_1, ClientVersion.V_26_3);

    @Test
    void aJumpClippedByADripstoneStepsAtTheFloorItStandsOn() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = standingOnTheTip(client, true)) {
                f.input(FORWARD_RIGHT_JUMP_SPRINT);
                PredictionResult result = f.tick(STEPPED_END, false);
                assertTrue(exact(result), client + ": " + describe(result));
            }
        }
    }

    @Test
    void theUnraisedMoveWithoutTheClippingTipFlags() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = standingOnTheTip(client, false)) {
                f.input(FORWARD_RIGHT_JUMP_SPRINT);
                assertFlagged(client, f.tick(STEPPED_END, false));
            }
        }
    }

    /** Entity#collide's step leaves verticalCollision false, so Entity#move sets onGround false. */
    @Test
    void aGroundClaimOnTheUnraisedMoveFlags() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = standingOnTheTip(client, true)) {
                f.input(FORWARD_RIGHT_JUMP_SPRINT);
                assertFlagged(client, f.tick(STEPPED_END, true));
            }
        }
    }

    /** Without the keys' input the Z move stops short of the tip, so the X move never clips and the jump rises. */
    @Test
    void theUnraisedMoveWithoutTheKeysInputFlags() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = standingOnTheTip(client, true)) {
                f.input(JUMP_SPRINT);
                assertFlagged(client, f.tick(STEPPED_END, false));
            }
        }
    }

    private static void assertFlagged(ClientVersion client, PredictionResult result) {
        assertFalse(result.isExempt(), client + ": " + describe(result));
        assertFalse(result.getFlags().isEmpty(), client + ": " + describe(result));
    }

    private static JavaTickFixture standingOnTheTip(ClientVersion client, boolean clippingTip) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, client);
        var player = f.player;
        var registry = DataTables.defaults().registry();
        for (int chunkZ = 10; chunkZ <= 11; chunkZ++) player.compensatedWorld.ensureValidationChunkLoaded(-4, chunkZ);
        int dripstoneBlock = registry.block("minecraft:dripstone_block").defaultState();
        int up = registry.with(
                registry.block("minecraft:pointed_dripstone").defaultState(), "vertical_direction", "up");
        int tip = registry.with(up, "thickness", "tip");
        int frustum = registry.with(up, "thickness", "frustum");
        for (int x = -54; x <= -50; x++) {
            for (int z = 169; z <= 173; z++) {
                player.compensatedWorld.updateBlock(new BlockPos(x, -26 + DY, z), dripstoneBlock);
            }
        }
        player.compensatedWorld.updateBlock(new BlockPos(-52, -25 + DY, 171), tip);
        player.compensatedWorld.updateBlock(new BlockPos(-53, -25 + DY, 172), frustum);
        player.compensatedWorld.updateBlock(new BlockPos(-51, -25 + DY, 173), tip);
        player.compensatedWorld.updateBlock(CLIPPING_TIP, clippingTip ? tip : BlockIds.AIR.defaultState());
        for (int tick = 0; tick < 3; tick++) player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.command(PlayerCommandAction.START_SPRINTING);
        f.place(START, VELOCITY);
        player.onGround = true;
        player.lastOnGround = true;
        player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        player.xRot = YAW;
        player.yRot = PITCH;
        return f;
    }
}
