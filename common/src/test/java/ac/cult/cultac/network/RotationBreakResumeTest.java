package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.breaking.RotationBreak;
import ac.cult.cultac.events.packets.listeners.PacketPlayerDigging;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * The digs of a player looking straight up at a block beside its feet: the ray of every look misses. A dig check that
 * flagged holds the next dig for its tick's look; one that runs again missed the digs in between.
 */
class RotationBreakResumeTest {
    private static final Vec3 FEET = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    private static final BlockPos TARGET = new BlockPos(2, JavaTickFixture.FLOOR_Y, 0);

    @Test
    void aDigCheckThatRunsAgainJudgesItsNextDigByThatDigsTick() throws Exception {
        assertFalse(secondDigHeld(true));
    }

    @Test
    void aDigCheckThatKeepsRunningHoldsTheDigAfterAFlagForItsTicksLook() throws Exception {
        assertTrue(secondDigHeld(false));
    }

    private static boolean secondDigHeld(boolean stopsInBetween) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            RotationBreak check = f.player.checkManager.getCheck(RotationBreak.class);
            f.player.checkManager.skipUnheld(true);
            check.hold(true, true);
            f.player.setExperimentalChecks(true);
            f.player.compensatedWorld.updateBlock(TARGET, BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.place(FEET, Vec3.ZERO);
            move(f);

            assertFalse(dig(f, 1).isCancelled());
            move(f);
            assertEquals(1, check.getViolations());

            if (stopsInBetween) {
                check.hold(false, true);
                check.hold(true, true);
            }
            assertFalse(dig(f, 2).isCancelled());
            boolean held = f.player.user.getCultConnection().forwardHold().gating();
            move(f);
            assertEquals(2, check.getViolations());
            assertFalse(f.player.user.getCultConnection().forwardHold().gating());
            return held;
        }
    }

    private static PacketReceiveEvent<ServerboundPlayerAction> dig(JavaTickFixture f, int sequence) {
        var action = new ServerboundPlayerAction(PlayerAction.START_DESTROY_BLOCK, TARGET, Direction.UP, sequence);
        var event = f.event(ServerboundPackets.PLAYER_ACTION, action);
        new PacketPlayerDigging().onPlayerAction(event, f.player, action);
        return event;
    }

    private static void move(JavaTickFixture f) {
        var packet = new ServerboundMovePlayer(FEET.x, FEET.y, FEET.z, 0F, -90F, true, false, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
    }
}
