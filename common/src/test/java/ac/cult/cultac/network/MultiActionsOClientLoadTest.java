package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.checks.impl.multiactions.MultiActionsO;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import org.junit.jupiter.api.Test;

/**
 * LocalPlayer#tick sends no movement until ClientPacketListener#hasClientLoaded, while MouseHandler turns the player
 * whenever the mouse is grabbed. A turn made after a respawn and before a server screen opens reaches the server with
 * the first move after ServerboundPlayerLoadedPacket. The look and the ticks come from a 1.21.11 capture: the respawn
 * look 0/0, a use_item reporting the turned look two ticks before a generic_9x5 screen opens, and player_loaded four
 * ticks after it, followed by that look.
 */
class MultiActionsOClientLoadTest {
    private static final int WINDOW = 15;
    private static final float TURNED_YAW = 0.19350918f;
    private static final float TURNED_PITCH = 0.34831652f;

    private final PacketPlayerWindow window = new PacketPlayerWindow();

    @Test
    void aTurnMadeBeforeAScreenOpenedWhileLoadingDoesNotFlag() throws Exception {
        try (var f = respawnedThenScreenOpened()) {
            loaded(f);
            look(f, TURNED_YAW, TURNED_PITCH);
            assertEquals(0, violations(f));
        }
    }

    @Test
    void aTurnInTheScreenAfterLoadingFlags() throws Exception {
        try (var f = respawnedThenScreenOpened()) {
            loaded(f);
            look(f, TURNED_YAW, TURNED_PITCH);
            f.tickEnd();
            look(f, TURNED_YAW + 0.5f, TURNED_PITCH);
            assertEquals(1, violations(f));
        }
    }

    /** Movement before player_loaded proves LocalPlayer#tick ran: the next tick's turn flags. */
    @Test
    void movesWithoutPlayerLoadedStillFlagTheNextTurn() throws Exception {
        try (var f = respawnedThenScreenOpened()) {
            look(f, TURNED_YAW, TURNED_PITCH);
            f.tickEnd();
            look(f, TURNED_YAW + 0.5f, TURNED_PITCH);
            assertEquals(1, violations(f));
        }
    }

    @Test
    void aTurnInAScreenOpenedAfterLoadingFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            enable(f);
            f.tickEnd();
            look(f, 0.0f, 0.0f);
            f.tickEnd();
            openScreen(f);
            f.tickEnd();
            look(f, TURNED_YAW, TURNED_PITCH);
            assertEquals(1, violations(f));
        }
    }

    private JavaTickFixture respawnedThenScreenOpened() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
        enable(f);
        f.tickEnd();
        look(f, 0.0f, 0.0f);
        f.tickEnd();
        f.player.packetStateData.playerLoadedIntoLevel = false;
        for (int tick = 0; tick < 9; tick++) f.tickEnd();
        openScreen(f);
        for (int tick = 0; tick < 4; tick++) f.tickEnd();
        return f;
    }

    private static void enable(JavaTickFixture f) {
        MultiActionsO check = f.player.checkManager.getCheck(MultiActionsO.class);
        f.player.setExperimentalChecks(true);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
    }

    private void openScreen(JavaTickFixture f) {
        var packet = new ClientboundOpenScreen(WINDOW, "minecraft:generic_9x5");
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.OPEN_SCREEN, packet, false);
        window.onOpenScreen(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void loaded(JavaTickFixture f) {
        f.listener.onPlayerLoaded(
                f.event(ServerboundPackets.PLAYER_LOADED, ServerboundPackets.PLAYER_LOADED.opaqueValue()),
                f.player,
                ServerboundPackets.PLAYER_LOADED.opaqueValue());
    }

    private static void look(JavaTickFixture f, float yaw, float pitch) {
        var rot = new ServerboundMovePlayer(0, 0, 0, yaw, pitch, true, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
    }

    private static double violations(JavaTickFixture f) {
        return f.player.checkManager.getCheck(MultiActionsO.class).getViolations();
    }
}
