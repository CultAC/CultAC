package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsX;
import ac.cult.cultac.checks.impl.elytra.ElytraC;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderF;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderProcessor;
import ac.cult.cultac.checks.impl.post.PostCheck;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * LocalPlayer#tick sends the tick's ServerboundPlayerInputPacket, then LocalPlayer#sendPosition sends its sprint
 * command and its movement, after Minecraft#handleKeybinds sent the tick's attack. A movement the timer rejects is
 * still the one that ended those packets' tick, and the next tick's attack and sprint command belong to a new one.
 */
class RejectedTickMovementActionsTest {
    private static final int TARGET = 453;

    @Test
    void anAttackInTheTickAfterARejectedMovementDoesNotFollowItsSprintCommand() throws Exception {
        try (Client c = new Client()) {
            c.input(true);
            c.command(PlayerCommandAction.STOP_SPRINTING);
            assertTrue(c.rejectedMove(), "the movement reached prediction");
            c.end();
            c.attack();
            c.move();
            c.end();
            assertEquals(0, c.violations(PacketOrderF.class));
        }
    }

    @Test
    void aDigInTheTickAfterARejectedMovementDoesNotFollowItsSprintCommandOn1_21_11() throws Exception {
        try (Client c = new Client(JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11))) {
            c.input(true);
            c.command(PlayerCommandAction.STOP_SPRINTING);
            assertTrue(c.rejectedMove(), "the movement reached prediction");
            c.end();
            c.f.dig(PlayerAction.ABORT_DESTROY_BLOCK, Client.BELOW, Direction.DOWN);
            c.end();
            assertEquals(0, c.violations(PacketOrderF.class));
        }
    }

    @Test
    void aSprintCommandInTheTickAfterARejectedMovementIsNotADuplicate() throws Exception {
        try (Client c = new Client()) {
            c.command(PlayerCommandAction.START_SPRINTING);
            assertTrue(c.rejectedMove(), "the movement reached prediction");
            c.end();
            c.input(true);
            c.command(PlayerCommandAction.STOP_SPRINTING);
            c.move();
            c.end();
            assertEquals(0, c.violations(BadPacketsX.class));
        }
    }

    @Test
    void aSprintCommandAroundAnAttackInOneTickFlags() throws Exception {
        try (Client c = new Client()) {
            c.command(PlayerCommandAction.START_SPRINTING);
            c.attack();
            c.command(PlayerCommandAction.STOP_SPRINTING);
            c.move();
            c.end();
            assertEquals(1, c.violations(PacketOrderF.class));
            assertEquals(1, c.violations(BadPacketsX.class));
        }
    }

    @Test
    void aSprintCommandAroundAnAttackInATickWhoseMovementIsRejectedFlags() throws Exception {
        try (Client c = new Client()) {
            c.command(PlayerCommandAction.START_SPRINTING);
            c.attack();
            c.command(PlayerCommandAction.STOP_SPRINTING);
            assertTrue(c.rejectedMove(), "the movement reached prediction");
            c.end();
            assertEquals(1, c.violations(PacketOrderF.class));
            assertEquals(1, c.violations(BadPacketsX.class));
        }
    }

    @Test
    void aSprintCommandAfterARejectedMovementStillPrecedesTheNextTicksAttack() throws Exception {
        try (Client c = new Client()) {
            assertTrue(c.rejectedMove(), "the movement reached prediction");
            c.command(PlayerCommandAction.START_SPRINTING);
            c.end();
            c.attack();
            c.command(PlayerCommandAction.STOP_SPRINTING);
            c.move();
            c.end();
            assertEquals(1, c.violations(PacketOrderF.class));
            assertEquals(1, c.violations(BadPacketsX.class));
        }
    }

    @Test
    void aRejectedMovementBetweenASprintCommandAndAnAttackEndsTheTickAsAnAcceptedOneDoes() throws Exception {
        double accepted;
        try (Client c = new Client()) {
            c.command(PlayerCommandAction.START_SPRINTING);
            c.move();
            c.attack();
            c.move();
            c.end();
            accepted = c.violations(PacketOrderF.class);
        }
        try (Client c = new Client()) {
            c.command(PlayerCommandAction.START_SPRINTING);
            assertTrue(c.rejectedMove(), "the movement reached prediction");
            c.attack();
            c.move();
            c.end();
            assertEquals(accepted, c.violations(PacketOrderF.class));
        }
    }

    @Test
    void anAttackAfterARejectedMovementInItsOwnTickFlagsPost() throws Exception {
        try (Client c = new Client(PostCheck.class)) {
            c.command(PlayerCommandAction.START_SPRINTING);
            assertTrue(c.rejectedMove(), "the movement reached prediction");
            c.attack();
            c.end();
            c.settle();
            assertEquals(1, c.violations(PostCheck.class));
        }
    }

    @Test
    void anAttackAfterAnAcceptedMovementInItsOwnTickFlagsPost() throws Exception {
        try (Client c = new Client(PostCheck.class)) {
            c.command(PlayerCommandAction.START_SPRINTING);
            c.move();
            c.attack();
            c.end();
            c.settle();
            assertEquals(1, c.violations(PostCheck.class));
        }
    }

    @Test
    void anAttackInTheTickAfterARejectedMovementAndARejectedTickEndDoesNotFlagPost() throws Exception {
        try (Client c = new Client(PostCheck.class)) {
            assertTrue(c.timerRejectedMove(), "the movement reached prediction");
            c.rejectedEnd();
            c.attack();
            c.move();
            c.end();
            c.settle();
            assertEquals(0, c.violations(PostCheck.class));
        }
    }

    @Test
    void anAttackAfterARejectedMovementInATickWhoseEndIsRejectedFlagsPost() throws Exception {
        try (Client c = new Client(PostCheck.class)) {
            assertTrue(c.timerRejectedMove(), "the movement reached prediction");
            c.attack();
            c.rejectedEnd();
            c.settle();
            assertEquals(1, c.violations(PostCheck.class));
        }
    }

    @Test
    void twoRejectedMovementsInOneTickDoNotEndItsGlideStart() throws Exception {
        try (Client c = new Client(ElytraC.class)) {
            c.glide();
            assertTrue(c.rejectedMove(), "the movement reached prediction");
            assertTrue(c.rejectedMove(), "the second movement reached prediction");
            c.glide();
            c.end();
            assertEquals(1, c.violations(ElytraC.class));
        }
    }

    @Test
    void aRejectedSecondMovementDoesNotEndASprintCommandBeforeAnAttack() throws Exception {
        try (Client c = new Client()) {
            c.move();
            c.command(PlayerCommandAction.START_SPRINTING);
            assertTrue(c.rejectedMove(), "the second movement reached prediction");
            c.attack();
            c.end();
            assertEquals(1, c.violations(PacketOrderF.class));
        }
    }

    @Test
    void anAttackInTheTickAfterARejectedTickEndWithoutMovementDoesNotFollowItsSprintCommand() throws Exception {
        try (Client c = new Client()) {
            c.input(true);
            c.command(PlayerCommandAction.STOP_SPRINTING);
            c.rejectedEnd();
            c.attack();
            c.move();
            c.end();
            assertEquals(0, c.violations(PacketOrderF.class));
        }
    }

    @Test
    void aSprintCommandAroundAnAttackInATickWithoutMovementWhoseEndIsRejectedFlags() throws Exception {
        try (Client c = new Client()) {
            c.command(PlayerCommandAction.START_SPRINTING);
            c.attack();
            c.command(PlayerCommandAction.STOP_SPRINTING);
            c.rejectedEnd();
            assertEquals(1, c.violations(PacketOrderF.class));
            assertEquals(1, c.violations(BadPacketsX.class));
        }
    }

    @Test
    void aSprintCommandAfterARejectedMovementStillPrecedesAnAttackAfterTheRejectedTickEnd() throws Exception {
        try (Client c = new Client()) {
            assertTrue(c.timerRejectedMove(), "the movement reached prediction");
            c.command(PlayerCommandAction.START_SPRINTING);
            c.rejectedEnd();
            c.attack();
            c.move();
            c.end();
            assertEquals(1, c.violations(PacketOrderF.class));
        }
    }

    /** DumbTimer rejects the first movement over its backlog limit and cancels it before prediction. */
    private static final class Client implements AutoCloseable {
        private static final Vec3 AT = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
        private static final BlockPos BELOW = new BlockPos(0, JavaTickFixture.FLOOR_Y - 1, 0);

        final JavaTickFixture f;
        private final DumbTimer timer;

        @SafeVarargs
        Client(Class<? extends Check>... also) throws Exception {
            this(new JavaTickFixture(), also);
        }

        @SafeVarargs
        Client(JavaTickFixture fixture, Class<? extends Check>... also) throws Exception {
            f = fixture;
            f.player.checkManager.allChecks.values().forEach(other -> other.setEnabled(false));
            List<Class<? extends Check>> enabled =
                    new ArrayList<>(List.of(PacketOrderF.class, BadPacketsX.class, PacketOrderProcessor.class));
            enabled.addAll(List.of(also));
            for (Class<? extends Check> type : enabled) {
                f.player.checkManager.getCheck(type).setEnabled(true);
            }
            f.player.setExperimentalChecks(true);
            timer = f.player.checkManager.getListener(DumbTimer.class);
            f.player.compensatedWorld.updateBlock(BELOW, BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.place(AT, Vec3.ZERO);
            move();
            end();
            f.pongThrough(Math.max(1, f.player.lastTransactionSent.get()));
        }

        void input(boolean sprint) {
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, sprint));
        }

        void command(PlayerCommandAction action) {
            var packet = new ServerboundPlayerCommand(f.player.entityID, action, 0);
            var event = f.event(ServerboundPackets.PLAYER_COMMAND, packet);
            new PacketEntityAction().onPlayerCommand(event, f.player, packet);
            f.listener.onPlayerCommand(event, f.player, packet);
        }

        /** An airborne glide start, as ElytraC receives it. */
        void glide() {
            var packet =
                    new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_FLYING_WITH_ELYTRA, 0);
            f.player.checkManager
                    .getCheck(ElytraC.class)
                    .onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, packet), f.player, packet);
        }

        void attack() {
            var packet = new ServerboundInteract(TARGET, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.INTERACT, packet), f.player);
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

        void end() {
            int before = f.player.packetStateData.acceptedClientTick;
            f.tickEnd();
            assertEquals(before + 1, f.player.packetStateData.acceptedClientTick, "tick end not accepted");
        }

        /**
         * TimerCheck over its balance rejects the tick's first movement, and then that tick's end, or the end of a
         * tick without movement.
         */
        boolean timerRejectedMove() throws Exception {
            boolean[] cancelled = new boolean[1];
            timerCheckAhead(() -> cancelled[0] = move());
            return cancelled[0];
        }

        void rejectedEnd() throws Exception {
            int before = f.player.packetStateData.acceptedClientTick;
            timerCheckAhead(f::tickEnd);
            assertEquals(before, f.player.packetStateData.acceptedClientTick, "tick end accepted");
        }

        private void timerCheckAhead(Runnable packet) throws Exception {
            TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
            boolean enabled = timer.isEnabled();
            timer.setEnabled(true);
            Field balance = AbstractTimerCheck.class.getDeclaredField("timerBalanceRealTime");
            balance.setAccessible(true);
            long saved = balance.getLong(timer);
            balance.setLong(timer, System.nanoTime() + 1_000_000_000L);
            try {
                packet.run();
            } finally {
                balance.setLong(timer, saved);
                timer.setEnabled(enabled);
            }
        }

        /** Accepted ticks that run the prediction which reports queued flags. */
        void settle() {
            for (int tick = 0; tick < 4; tick++) {
                move();
                end();
            }
        }

        double violations(Class<? extends Check> type) {
            return f.player.checkManager.getCheck(type).getViolations();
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
}
