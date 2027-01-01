package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.multiactions.MultiActionsO;
import ac.cult.cultac.checks.impl.sprint.SprintH;
import ac.cult.cultac.events.packets.PacketChangeGameState;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundGameEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

class DemoIntroScreenTest {
    @Test
    void turningAfterDismissingTheIntroNeedsNoContainerClose() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            openInventory(f);
            gameEvent(f, GameEventType.DEMO_EVENT, 0);
            assertTrue(f.player.openWindow.mustBeOpen());
            f.pongThrough(f.player.lastTransactionSent.get());
            turn(f);
            assertEquals(0, f.player.checkManager.getCheck(MultiActionsO.class).getViolations());
        }
    }

    @Test
    void sprintingAfterDismissingThePopupNeedsNoContainerClose() throws Exception {
        try (var f = new JavaTickFixture()) {
            openInventory(f);
            gameEvent(f, GameEventType.DEMO_EVENT, 0);
            f.pongThrough(f.player.lastTransactionSent.get());
            sprint(f);
            assertEquals(0, f.player.checkManager.getCheck(SprintH.class).getViolations());
        }
    }

    @Test
    void creditsReplaceTheContainerBeforeTheNextRespawn() throws Exception {
        try (var f = new JavaTickFixture()) {
            openInventory(f);
            gameEvent(f, GameEventType.WIN_GAME, 1);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(f.player.openWindow.mustBeOpen());
        }
    }

    @Test
    void demoHelpTextLeavesTheInventoryOpen() throws Exception {
        try (var f = new JavaTickFixture()) {
            openInventory(f);
            gameEvent(f, GameEventType.DEMO_EVENT, 103);
            f.pongThrough(f.player.lastTransactionSent.get());
            turn(f);
            assertEquals(1, f.player.checkManager.getCheck(MultiActionsO.class).getViolations());
        }
    }

    @Test
    void sprintingDuringTheDemoHelpTextStillFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            openInventory(f);
            gameEvent(f, GameEventType.DEMO_EVENT, 103);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.openWindow.mustBeOpen());
            sprint(f);
            assertTrue(f.player.checkManager.getCheck(SprintH.class).getViolations() > 0);
        }
    }

    @Test
    void aChestOpenedAfterTheIntroStillForbidsTurning() throws Exception {
        try (var f = new JavaTickFixture()) {
            openInventory(f);
            gameEvent(f, GameEventType.DEMO_EVENT, 0);
            chest(f);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.tickEnd();
            turn(f);
            assertEquals(1, f.player.checkManager.getCheck(MultiActionsO.class).getViolations());
        }
    }

    @Test
    void theIntroReplacesAnEarlierChestEvenWithBothRepliesPending() throws Exception {
        try (var f = new JavaTickFixture()) {
            openInventory(f);
            chest(f);
            int chestProof = f.player.lastTransactionSent.get();
            gameEvent(f, GameEventType.DEMO_EVENT, 0);
            f.pongThrough(chestProof);
            assertTrue(f.player.openWindow.mustBeOpen());
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(f.player.openWindow.mustBeOpen());
        }
    }

    private static void chest(JavaTickFixture f) {
        var packet = new ClientboundOpenScreen(2, "minecraft:generic_9x3");
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.OPEN_SCREEN, packet, false);
        new PacketPlayerWindow().onOpenScreen(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    private static void openInventory(JavaTickFixture f) {
        f.player.setExperimentalChecks(true);
        var rotation = f.player.checkManager.getCheck(MultiActionsO.class);
        rotation.setEnabled(true);
        rotation.reload();
        var sprint = f.player.checkManager.getCheck(SprintH.class);
        sprint.setEnabled(true);
        sprint.reload();
        f.player.packetStateData.playerLoadedIntoLevel = true;
        f.place(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5), Vec3.ZERO);
        f.tickEnd();
        f.player.openWindow.onClientOpenOrCloseWindow(true);
        f.tickEnd();
        assertTrue(f.player.openWindow.mustBeOpen());
    }

    private static void gameEvent(JavaTickFixture f, GameEventType type, float parameter) {
        var packet = new ClientboundGameEvent(type, parameter);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.GAME_EVENT, packet, false);
        new PacketChangeGameState(f.player).onGameEvent(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    private static void turn(JavaTickFixture f) {
        var rot = new ServerboundMovePlayer(0, 0, 0, 30, 0, true, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.tickEnd();
    }

    private static void sprint(JavaTickFixture f) {
        var input = new ServerboundPlayerInput(true, false, false, false, false, false, true);
        f.player.checkManager.dispatchEarlyReceive(f.event(ServerboundPackets.PLAYER_INPUT, input));
        f.input(input);
        var packet = new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_SPRINTING, 0);
        var event = f.event(ServerboundPackets.PLAYER_COMMAND, packet);
        f.player.checkManager.dispatchEarlyReceive(event);
        new PacketEntityAction().onPlayerCommand(event, f.player, packet);
        f.listener.onPlayerCommand(event, f.player, packet);
        f.tickEnd();
    }
}
