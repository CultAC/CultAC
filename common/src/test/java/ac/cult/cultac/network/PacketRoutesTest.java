package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import java.util.List;
import org.junit.jupiter.api.Test;

class PacketRoutesTest {
    @Test
    void everyBoundIdOfARoutedFamilyReachesItsEntryInEveryDeclaredPhase() {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            ProtocolData data = ProtocolData.load(version);
            PacketDispatcher routes = new PacketDispatcher(ProtocolRuntime.create(data));
            routes.register(batch -> batch.receive(
                    ServerboundPackets.MOVE_PLAYER,
                    ac.cult.cultac.network.event.PacketListenerPriority.NORMAL,
                    (event, player, packet) -> {}));
            routes.register(batch -> batch.receive(
                    ServerboundPackets.KEEP_ALIVE,
                    ac.cult.cultac.network.event.PacketListenerPriority.NORMAL,
                    (event, player, packet) -> {}));
            for (PacketType<?> type : List.of(ServerboundPackets.MOVE_PLAYER, ServerboundPackets.KEEP_ALIVE)) {
                for (String name : type.wireNames(data)) {
                    for (ConnectionPhase phase : type.phases()) {
                        var entry = routes.get(
                                PacketDirection.SERVERBOUND,
                                phase,
                                data.packets(phase, PacketDirection.SERVERBOUND).id(name));
                        assertSame(type, entry.type(), version + "/" + phase + "/" + name);
                        assertNotNull(entry.receive());
                    }
                }
            }
            int pong = data.packets(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND)
                    .id("minecraft:pong");
            assertNull(routes.get(PacketDirection.SERVERBOUND, ConnectionPhase.PLAY, pong));
            assertNull(routes.get(PacketDirection.SERVERBOUND, ConnectionPhase.PLAY, -1));
            assertNull(routes.get(PacketDirection.SERVERBOUND, ConnectionPhase.PLAY, Integer.MAX_VALUE));
        }
    }

    @Test
    void structuralFamiliesKeepACallbackFreeRouteWhileOrdinaryFamiliesClear() {
        ProtocolData data = ProtocolData.load(ProtocolVersion.V26_3);
        PacketDispatcher routes = new PacketDispatcher(ProtocolRuntime.create(data));
        int intention = data.packets(ConnectionPhase.HANDSHAKE, PacketDirection.SERVERBOUND)
                .id("minecraft:intention");
        assertEquals(
                new PacketDispatcher.Route(ServerboundPackets.INTENTION, null, null),
                routes.get(PacketDirection.SERVERBOUND, ConnectionPhase.HANDSHAKE, intention));

        int bundle =
                data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND).id("minecraft:bundle_delimiter");
        PacketDispatcher.Route structural = new PacketDispatcher.Route(ClientboundPackets.BUNDLE_DELIMITER, null, null);
        assertEquals(structural, routes.get(PacketDirection.CLIENTBOUND, ConnectionPhase.PLAY, bundle));
        routes.register(batch -> batch.send(
                ClientboundPackets.BUNDLE_DELIMITER,
                ac.cult.cultac.network.event.PacketListenerPriority.NORMAL,
                (event, player, packet) -> {}));
        assertNotNull(routes.get(PacketDirection.CLIENTBOUND, ConnectionPhase.PLAY, bundle)
                .send());
        routes.clear();
        assertEquals(structural, routes.get(PacketDirection.CLIENTBOUND, ConnectionPhase.PLAY, bundle));

        int ping =
                data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND).id("minecraft:ping");
        routes.register(batch -> batch.send(
                ClientboundPackets.PING,
                ac.cult.cultac.network.event.PacketListenerPriority.NORMAL,
                (event, player, packet) -> {}));
        assertSame(
                ClientboundPackets.PING,
                routes.get(PacketDirection.CLIENTBOUND, ConnectionPhase.PLAY, ping)
                        .type());
        routes.clear();
        assertNull(routes.get(PacketDirection.CLIENTBOUND, ConnectionPhase.PLAY, ping));
    }

    @Test
    void familiesOutsideTheRuntimeCatalogAreRejected() {
        PacketDispatcher routes =
                new PacketDispatcher(ProtocolRuntime.create(ProtocolData.load(ProtocolVersion.V26_3)));
        var source = ServerboundPackets.PONG;
        var foreign = new PacketType<>(
                source.key(),
                source.recordClass(),
                source.direction(),
                source.phases(),
                source.wireNames(),
                source.since(),
                source.codec());
        assertThrows(
                IllegalArgumentException.class,
                () -> routes.register(batch -> batch.receive(
                        foreign,
                        ac.cult.cultac.network.event.PacketListenerPriority.NORMAL,
                        (event, player, packet) -> {})));
    }

}
