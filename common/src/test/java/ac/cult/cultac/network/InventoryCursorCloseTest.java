package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundContainerClose;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundContainerClose;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.latency.CompensatedInventory;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A 26.3 client picks its offhand totem up, has its inventory screen closed with the totem on the cursor, puts
 * the totem into hotbar slot 3 and takes the shield there, then puts the shield into its offhand and raises it.
 * AbstractContainerMenu#removed returns a carried stack only for a ServerPlayer, so the client's InventoryMenu keeps the
 * totem on its cursor through the close.
 */
class InventoryCursorCloseTest {
    private static final int OFFHAND = 45;
    private static final int HOTBAR_3 = 39;

    @Test
    void aServerCloseKeepsTheCursorTheNextClicksPlace() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V26_3)) {
            when(f.connection.platform().getClientProtocol()).thenReturn(ProtocolVersion.V26_3);
            CompensatedInventory inventory = start(f);
            click(f, OFFHAND, Map.of(OFFHAND, SimItemStack.EMPTY), totem());
            serverClose(f);
            click(f, HOTBAR_3, Map.of(HOTBAR_3, totem()), shield());
            click(f, OFFHAND, Map.of(OFFHAND, shield()), SimItemStack.EMPTY);

            assertEquals("minecraft:shield", inventory.getOffHand().itemKey());
            assertEquals("minecraft:totem_of_undying", storage(inventory, HOTBAR_3).itemKey());
            assertTrue(inventory.menu.getCarried().isEmpty());
        }
    }

    @Test
    void aClientCloseKeepsTheCursorTheNextClicksPlace() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V26_3)) {
            when(f.connection.platform().getClientProtocol()).thenReturn(ProtocolVersion.V26_3);
            CompensatedInventory inventory = start(f);
            click(f, OFFHAND, Map.of(OFFHAND, SimItemStack.EMPTY), totem());
            clientClose(f);
            click(f, HOTBAR_3, Map.of(HOTBAR_3, totem()), shield());
            click(f, OFFHAND, Map.of(OFFHAND, shield()), SimItemStack.EMPTY);

            assertEquals("minecraft:shield", inventory.getOffHand().itemKey());
            assertEquals("minecraft:totem_of_undying", storage(inventory, HOTBAR_3).itemKey());
        }
    }

    @Test
    void aClickAfterACloseCannotPlaceAStackTheCursorNeverHeld() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V26_3)) {
            when(f.connection.platform().getClientProtocol()).thenReturn(ProtocolVersion.V26_3);
            CompensatedInventory inventory = start(f);
            serverClose(f);
            click(f, OFFHAND, Map.of(OFFHAND, shield()), SimItemStack.EMPTY);

            assertEquals("minecraft:totem_of_undying", inventory.getOffHand().itemKey());
            assertEquals("minecraft:shield", storage(inventory, HOTBAR_3).itemKey());
        }
    }

    private static CompensatedInventory start(RecordReceiveFixture f) {
        CompensatedInventory inventory = f.player.getInventory();
        inventory.inventory.getInventoryStorage().setItem(OFFHAND, totem());
        inventory.inventory.getInventoryStorage().setItem(HOTBAR_3, shield());
        return inventory;
    }

    private static SimItemStack storage(CompensatedInventory inventory, int slot) {
        return inventory.inventory.getInventoryStorage().getItem(slot);
    }

    private static SimItemStack totem() {
        return OfflineCultTestBootstrap.item("minecraft:totem_of_undying");
    }

    private static SimItemStack shield() {
        return OfflineCultTestBootstrap.item("minecraft:shield");
    }

    @SuppressWarnings("unchecked")
    private static void click(RecordReceiveFixture f, int slot, Map<Integer, SimItemStack> changed, SimItemStack carried) {
        var click = new InventoryClick(0, 0, slot, 0, WindowClickType.PICKUP, changed, carried);
        PacketType<InventoryClick> type =
                (PacketType<InventoryClick>) f.registrar.scanner().runtime().typeForRecord(InventoryClick.class);
        f.player.getInventory()
                .onContainerClick(new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, type, click), f.player, click);
    }

    private static void serverClose(RecordReceiveFixture f) {
        var packet = new ClientboundContainerClose(0);
        var event = new PacketSendEvent<>(f.user, ConnectionPhase.PLAY, ClientboundPackets.CONTAINER_CLOSE, packet, true);
        f.player.getInventory().onContainerClose(event, f.player, packet);
        for (int transaction = 1; transaction <= 8; transaction++) {
            f.player.lastTransactionReceived.set(transaction);
            f.player.latencyUtils.handleNettySyncTransaction(transaction);
        }
    }

    private static void clientClose(RecordReceiveFixture f) {
        var packet = new ServerboundContainerClose(0);
        f.player.getInventory()
                .onContainerClose(
                        new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, ServerboundPackets.CONTAINER_CLOSE, packet),
                        f.player,
                        packet);
    }
}
