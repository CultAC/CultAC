package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.protocol.*;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PacketDispatcherTest {
    private final ProtocolRuntime runtime = ProtocolRuntime.create(ProtocolData.load(ProtocolVersion.MODEL));
    private final PacketDispatcher dispatcher = new PacketDispatcher(runtime);

    private PacketDispatcher.Route pong() {
        int id = runtime.data()
                .packets(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND)
                .id("minecraft:pong");
        return dispatcher.get(PacketDirection.SERVERBOUND, ConnectionPhase.PLAY, id);
    }

    @Test
    void batchesPublishOnlyAfterSuccessfulValidation() {
        assertThrows(
                IllegalArgumentException.class,
                () -> dispatcher.register(batch -> {
                    batch.receive(ServerboundPackets.PONG, PacketListenerPriority.NORMAL, (e, p, r) -> {});
                    assertNull(pong(), "An incomplete batch must not reach packet threads");
                    batch.sendRoute(ServerboundPackets.PONG, PacketListenerPriority.NORMAL, (e, p, r) -> {});
                }));
        assertNull(pong());
        dispatcher.register(
                batch -> batch.receive(ServerboundPackets.PONG, PacketListenerPriority.NORMAL, (e, p, r) -> {}));
        var previous = pong();
        assertNotNull(previous);
        assertThrows(
                IllegalStateException.class,
                () -> dispatcher.replace(batch -> {
                    assertSame(previous, pong());
                    throw new IllegalStateException("Invalid replacement");
                }));
        assertSame(previous, pong());
    }

    @Test
    void publishedRoutesKeepPriorityAndTieOrderAcrossLaterBatches() {
        var calls = new ArrayList<String>();
        dispatcher.register(batch -> {
            batch.receiveConnection(ServerboundPackets.PONG, PacketListenerPriority.HIGH, (e, p) -> calls.add("high"));
            batch.receiveConnection(
                    ServerboundPackets.PONG, PacketListenerPriority.NORMAL, (e, p) -> calls.add("first"));
        });
        var previous = pong();
        dispatcher.register(batch -> {
            batch.receiveConnection(
                    ServerboundPackets.PONG, PacketListenerPriority.NORMAL, (e, p) -> calls.add("second"));
            batch.receiveConnection(ServerboundPackets.PONG, PacketListenerPriority.LOW, (e, p) -> calls.add("low"));
        });
        var channel = new EmbeddedChannel();
        var session = new CultConnection(channel, dispatcher, ignored -> null);
        var user = new User(new User.Profile(UUID.randomUUID(), "RouteTest"), session);
        var event =
                new PacketReceiveEvent<>(user, ConnectionPhase.PLAY, ServerboundPackets.PONG, new ServerboundPong(1));
        try {
            dispatcher.receive(event, previous.receive());
            assertEquals(List.of("first", "high"), calls);
            calls.clear();
            dispatcher.receive(event, pong().receive());
            assertEquals(List.of("low", "first", "second", "high"), calls);
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
