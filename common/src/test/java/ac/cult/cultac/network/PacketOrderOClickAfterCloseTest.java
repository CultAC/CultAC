package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderO;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundContainerClose;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.inventory.MenuType;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * LocalPlayer#closeContainer clears the screen, and only Minecraft#handleKeybinds, inside the tick that ends with
 * ServerboundClientTickEndPacket, opens the player's inventory again; window clicks come only from an open screen.
 */
class PacketOrderOClickAfterCloseTest {
    @Test
    void anInventoryClickRightAfterTheCloseFlags() throws Exception {
        try (var f = fixture()) {
            close(f, 0);
            click(f, 0);
            assertEquals(1, violations(f));
        }
    }

    @Test
    void closingAChestThenClickingTheInventoryInTheSameTickFlags() throws Exception {
        try (var f = fixture()) {
            close(f, 7);
            click(f, 0);
            assertEquals(1, violations(f));
        }
    }

    @Test
    void aClickAfterTheTickEndThatCouldReopenTheInventoryDoesNotFlag() throws Exception {
        try (var f = fixture()) {
            close(f, 0);
            f.tickEnd();
            click(f, 0);
            assertEquals(0, violations(f));
        }
    }

    @Test
    void aClickInAnotherWindowDoesNotFlag() throws Exception {
        try (var f = fixture()) {
            close(f, 0);
            click(f, 7);
            assertEquals(0, violations(f));
        }
    }

    @Test
    void aClickInAnInventoryTheServerOpenedAfterTheCloseDoesNotFlag() throws Exception {
        try (var f = fixture()) {
            close(f, 7);
            var packet = new ClientboundOpenScreen(0, "minecraft:generic_9x1");
            f.player.openWindow.onServerWindow(
                    new PacketSendEvent<>(
                            f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.OPEN_SCREEN, packet, false),
                    0,
                    MenuType.GENERIC_9x1);
            f.pongThrough(f.player.lastTransactionSent.get());
            click(f, 0);
            assertEquals(0, violations(f));
        }
    }

    private static JavaTickFixture fixture() throws Exception {
        var f = new JavaTickFixture();
        f.player.setExperimentalChecks(true);
        var check = f.player.checkManager.getListener(PacketOrderO.class);
        check.setEnabled(true);
        check.reload();
        return f;
    }

    private static void close(JavaTickFixture f, int window) {
        var packet = new ServerboundContainerClose(window);
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.CONTAINER_CLOSE, packet), f.player);
    }

    @SuppressWarnings("unchecked")
    private static void click(JavaTickFixture f, int window) {
        var packet = new InventoryClick(window, 0, 36, 0, WindowClickType.PICKUP, Map.of(), SimItemStack.EMPTY);
        var type = (PacketType<InventoryClick>) CultAPI.INSTANCE
                .getNetworkManager()
                .dispatcher()
                .scanner()
                .runtime()
                .typeForRecord(InventoryClick.class);
        CheckManagerListener.receiveGeneric(f.event(type, packet), f.player);
    }

    private static double violations(JavaTickFixture f) {
        return f.player.checkManager.getListener(PacketOrderO.class).getViolations();
    }
}
