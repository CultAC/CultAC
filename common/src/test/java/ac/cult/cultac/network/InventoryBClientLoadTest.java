package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.multiactions.MultiActionsD;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundContainerClose;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A KEEP_ENTITY_DATA respawn keeps the last sent input and sprint, and LocalPlayer#tick, the only sender of
 * player_input, waits for ClientPacketListener#hasClientLoaded. A server container_close removes the
 * LevelLoadingScreen, so the player can open the inventory, which releases every key, and close it before any tick
 * sends the released input. The ticks come from a 1.21.11 capture: forward and sprint keys sent before the respawn,
 * then fourteen ticks without serverbound movement before the player's container_close {0} and player_loaded.
 */
class InventoryBClientLoadTest {
    private static final Vec3 STANDING = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    private static final int TICKS_BEFORE_CLOSE = 14;

    @Test
    void anInventoryClosedBeforeTheClientLoadedDoesNotFlag() throws Exception {
        try (var f = respawnedWithForwardSprintKept()) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            assertEquals(0, closeViolations(f));
        }
    }

    @Test
    void anInventoryClosedAfterPlayerLoadedWithTheKeysStillHeldFlags() throws Exception {
        try (var f = respawnedWithForwardSprintKept()) {
            f.listener.onPlayerLoaded(
                    f.event(ServerboundPackets.PLAYER_LOADED, ServerboundPackets.PLAYER_LOADED.opaqueValue()),
                    f.player,
                    ServerboundPackets.PLAYER_LOADED.opaqueValue());
            f.tickEnd();
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            assertEquals(1, closeViolations(f));
        }
    }

    /** Movement proves LocalPlayer#tick ran, so a client that walks without player_loaded is judged. */
    @Test
    void anInventoryClosedAfterMovingWithoutPlayerLoadedFlags() throws Exception {
        try (var f = respawnedWithForwardSprintKept()) {
            f.tick(STANDING, true);
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            assertEquals(1, closeViolations(f));
        }
    }

    private static JavaTickFixture respawnedWithForwardSprintKept() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
        f.player.packetStateData.playerLoadedIntoLevel = true;
        f.place(STANDING, Vec3.ZERO);
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, true));
        f.tick(STANDING, true);
        f.player.packetStateData.playerLoadedIntoLevel = false;
        for (int tick = 0; tick < TICKS_BEFORE_CLOSE; tick++) f.tickEnd();
        assertTrue(f.player.packetStateData.knownInput.movingNoJump());
        return f;
    }

    private static double closeViolations(JavaTickFixture f) {
        var close = new ServerboundContainerClose(0);
        var check = f.player.checkManager.getListener(MultiActionsD.class);
        check.onContainerClose(
                new PacketReceiveEvent<>(
                        f.fixture.user, ConnectionPhase.PLAY, ServerboundPackets.CONTAINER_CLOSE, close),
                f.player,
                close);
        return check.getViolations();
    }
}
