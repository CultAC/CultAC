package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsF;
import ac.cult.cultac.events.packets.listeners.PacketPlayerDigging;
import ac.cult.cultac.network.RejectedTickEndCaptureTest.Client;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Minecraft#tick ends every client tick with ServerboundClientTickEndPacket, after handleKeybinds picked that tick's
 * attack or dig. A tick end the timer rejects ends no tick for the clock, but the client still ran that tick: an attack
 * in it and a dig in the next, which Minecraft#continueAttack starts from the held attack key, are two ticks' actions.
 */
class MultiActionsFRejectedTickTest {
    private static final int FIRST = 9001;

    @Test
    void anAttackThenADigInTheTickAfterARejectedTickEndDoesNotFlag() throws Exception {
        try (Client c = new Client(false)) {
            c.attack(FIRST);
            c.rejectedEnd();
            c.dig(0);
            c.end();
            assertEquals(0, violations(c));
        }
    }

    @Test
    void anAttackThenADigAcrossConsecutiveRejectedTickEndsDoesNotFlag() throws Exception {
        try (Client c = new Client(false)) {
            c.attack(FIRST);
            c.rejectedEnd();
            c.rejectedEnd();
            c.dig(0);
            c.rejectedEnd();
            c.end();
            assertEquals(0, violations(c));
            assertTrue(c.f.player.checkManager.getCheck(TimerCheck.class).getViolations() > 0);
        }
    }

    @Test
    void anAttackThenADigInTheTickAfterAMovementDumbTimerRejectsDoesNotFlag() throws Exception {
        try (Movement m = new Movement()) {
            m.attack();
            assertTrue(m.rejectedMove(), "the movement reached prediction");
            m.acceptedEnd();
            m.dig();
            m.move();
            m.acceptedEnd();
            assertEquals(0, m.check.getViolations());
        }
    }

    @Test
    void anAttackAndADigInOneTickAfterAMovementDumbTimerRejectsFlag() throws Exception {
        try (Movement m = new Movement()) {
            m.attack();
            assertTrue(m.rejectedMove(), "the movement reached prediction");
            m.acceptedEnd();
            m.attack();
            m.dig();
            m.move();
            m.acceptedEnd();
            assertEquals(1, m.check.getViolations());
        }
    }

    @Test
    void anAttackAndADigBeforeAMovementDumbTimerRejectsFlag() throws Exception {
        try (Movement m = new Movement()) {
            m.attack();
            m.dig();
            assertTrue(m.rejectedMove(), "the movement reached prediction");
            m.acceptedEnd();
            assertEquals(1, m.check.getViolations());
        }
    }

    @Test
    void anAttackAndADigInOneTickAfterARejectedTickEndFlag() throws Exception {
        try (Client c = new Client(false)) {
            c.attack(FIRST);
            c.rejectedEnd();
            c.attack(FIRST);
            c.dig(0);
            c.end();
            assertEquals(1, violations(c));
        }
    }

    @Test
    void anAttackAndADigInTheTickWhoseEndIsRejectedFlag() throws Exception {
        try (Client c = new Client(false)) {
            c.attack(FIRST);
            c.dig(0);
            c.rejectedEnd();
            c.end();
            assertEquals(1, violations(c));
        }
    }

    /** DumbTimer rejects the first movement over its backlog limit and cancels it without a flag. */
    private static final class Movement implements AutoCloseable {
        private static final Vec3 AT = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
        private static final BlockPos BELOW = new BlockPos(0, JavaTickFixture.FLOOR_Y - 1, 0);
        private static final int TARGET = 9001;

        final JavaTickFixture f = new JavaTickFixture();
        final MultiActionsF check;
        private final PacketPlayerDigging digging = new PacketPlayerDigging();
        private final DumbTimer timer;
        private int sequence;

        Movement() throws Exception {
            f.player.checkManager.allChecks.values().forEach(other -> other.setEnabled(false));
            check = f.player.checkManager.getCheck(MultiActionsF.class);
            check.setEnabled(true);
            f.player.setExperimentalChecks(true);
            timer = f.player.checkManager.getListener(DumbTimer.class);
            f.player.compensatedWorld.updateBlock(BELOW, BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.place(AT, Vec3.ZERO);
            move();
            f.tickEnd();
            f.pongThrough(Math.max(1, f.player.lastTransactionSent.get()));
        }

        void attack() {
            var packet = new ServerboundInteract(TARGET, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            check.onInteractEntity(f.event(ServerboundPackets.INTERACT, packet), f.player, packet);
        }

        /** Minecraft#continueAttack's dig start on the block below. */
        void dig() {
            var packet =
                    new ServerboundPlayerAction(PlayerAction.START_DESTROY_BLOCK, BELOW, Direction.UP, ++sequence);
            digging.onPlayerAction(f.event(ServerboundPackets.PLAYER_ACTION, packet), f.player, packet);
        }

        /** Whether the movement was cancelled. */
        boolean move() {
            var packet = new ServerboundMovePlayer(AT.x, AT.y, AT.z, 0, 0, true, false, true, true);
            var event = f.event(ServerboundPackets.MOVE_PLAYER, packet);
            f.listener.onMovePlayer(event, f.player, packet);
            return event.isCancelled();
        }

        boolean rejectedMove() throws Exception {
            overBudget(true);
            boolean cancelled = move();
            overBudget(false);
            return cancelled;
        }

        void acceptedEnd() {
            int before = f.player.packetStateData.acceptedClientTick;
            f.tickEnd();
            assertEquals(before + 1, f.player.packetStateData.acceptedClientTick, "tick end not accepted");
        }

        /** Puts DumbTimer over, or back under, its backlog limit. */
        private void overBudget(boolean over) throws Exception {
            JavaTickFixture.setField(DumbTimer.class, timer, "limitAbuseOverPing", over ? 1_000_000_000L : -1L);
            JavaTickFixture.setField(
                    DumbTimer.class, timer, "balance", over ? (double) System.nanoTime() : Double.NEGATIVE_INFINITY);
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }

    private static double violations(Client c) {
        return c.f.player.checkManager.getCheck(MultiActionsF.class).getViolations();
    }
}
