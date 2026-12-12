package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.breaking.RotationBreak;
import ac.cult.cultac.events.packets.listeners.PacketPlayerDigging;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * BlockStatePredictionHandler#endPredictionsUpTo restores a predicted break the server did not make, and
 * ClientLevel#syncBlockState then snaps a player inside the restored block to where it predicted from with
 * Entity#absSnapTo. No packet reports the snap, and Minecraft#tick picks the next dig from the snapped eye.
 */
class RotationBreakRollbackSnapTest {
    private static final BlockPos UNDER = new BlockPos(0, JavaTickFixture.FLOOR_Y - 1, 0);
    private static final Vec3 TOP = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    // Two ticks of fall into the broken block: (0 - 0.08) * 0.98F, then ((0 - 0.08) * 0.98F - 0.08) * 0.98F.
    private static final Vec3 FALL_1 = new Vec3(0.5, TOP.y - 0.0784000015258789, 0.5);
    private static final Vec3 FALL_2 = new Vec3(0.5, FALL_1.y - 0.1552320045166016, 0.5);
    // East and 11.4 degrees up, from the standing, crouching and swimming eyes: on the block only the standing eye
    // reaches UPPER, through its underside, and every eye passes over LOWER; from FALL_2 every eye passes under UPPER
    // and the swimming eye enters LOWER's west face.
    private static final float YAW = -90f;
    private static final float PITCH = -11.4f;
    private static final BlockPos LOWER = new BlockPos(4, JavaTickFixture.FLOOR_Y, 0);
    private static final BlockPos UPPER = new BlockPos(2, JavaTickFixture.FLOOR_Y + 2, 0);

    @Test
    void aDigAfterTheSnapRaysFromTheSnappedEye() throws Exception {
        assertEquals(0, flagsOfDigAfterSnap(UPPER, false));
        assertEquals(0, flagsOfDigAfterSnap(UPPER, true));
    }

    @Test
    void aDigOnlyTheEyeBeforeTheSnapLooksAtFlags() throws Exception {
        assertEquals(1, flagsOfDigAfterSnap(LOWER, false));
        assertEquals(1, flagsOfDigAfterSnap(LOWER, true));
    }

    private static double flagsOfDigAfterSnap(BlockPos target, boolean olderClient) throws Exception {
        try (var f = olderClient
                ? JavaTickFixture.olderHost(ProtocolVersion.V1_21_7, ClientVersion.V_1_21_11)
                : new JavaTickFixture()) {
            f.player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            RotationBreak check = f.player.checkManager.getCheck(RotationBreak.class);
            check.setEnabled(true);
            f.player.setExperimentalChecks(true);
            f.player.compensatedWorld.updateBlock(LOWER, BlockIds.STONE.defaultState());
            f.player.compensatedWorld.updateBlock(UPPER, BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            var digging = new PacketPlayerDigging();

            f.place(TOP, Vec3.ZERO);
            move(f, TOP, 0, 90, true);
            dig(f, digging, PlayerAction.START_DESTROY_BLOCK, UNDER, 1);
            f.tickEnd();
            // MultiPlayerGameMode#continueDestroyBlock destroys the block, then sends STOP_DESTROY_BLOCK.
            dig(f, digging, PlayerAction.STOP_DESTROY_BLOCK, UNDER, 2);
            move(f, FALL_1, 0, 90, false);
            move(f, FALL_2, 0, 90, false);
            assertEquals(0, check.getViolations());

            // ServerPlayerGameMode acknowledged the STOP with the block still there.
            f.player.compensatedWorld.handlePredictionConfirmation(2);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(TOP.y, f.player.y, "the restored block did not snap the player back");

            dig(f, digging, PlayerAction.START_DESTROY_BLOCK, target, 3);
            move(f, TOP, YAW, PITCH, true);
            return check.getViolations();
        }
    }

    private static void dig(
            JavaTickFixture f, PacketPlayerDigging digging, PlayerAction action, BlockPos pos, int seq) {
        var packet = new ServerboundPlayerAction(action, pos, Direction.UP, seq);
        var event = f.event(ServerboundPackets.PLAYER_ACTION, packet);
        digging.onPlayerAction(event, f.player, packet);
        f.listener.onPlayerAction(event, f.player, packet);
    }

    private static void move(JavaTickFixture f, Vec3 to, float yaw, float pitch, boolean onGround) {
        var packet = new ServerboundMovePlayer(to.x, to.y, to.z, yaw, pitch, onGround, false, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
    }
}
