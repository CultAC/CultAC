package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import java.util.List;
import org.junit.jupiter.api.Test;

class PacketHandlerScannerTest {
    private final PacketHandlerScanner scanner =
            new PacketHandlerScanner(ProtocolRuntime.create(ProtocolData.load(ProtocolVersion.MODEL)));

    @Test
    void duplicatesAreRejectedForTheWholeFamilyBeforeAnyCallbackIsPublished() {
        assertThrows(IllegalStateException.class, () -> scanner.receiveHandlers(new Duplicate()));
    }

    @Test
    void privateHandlersAreBoundAndCalled() {
        var listener = new PrivateHandler();
        scanner.receiveHandlers(listener).getFirst().handler().handle(null, null, new ServerboundPong(3));
        assertEquals(3, listener.received);
    }

    @Test
    void unwrappedFailuresPropagateAsTheSameInstanceInBothDirections() {
        var listener = new Throwing();
        PacketReceiveHandler<Object> receive =
                scanner.receiveHandlers(listener).getFirst().handler();
        PacketSendHandler<Object> send =
                scanner.sendHandlers(listener).getFirst().handler();
        for (Throwable failure : List.<Throwable>of(
                new IllegalArgumentException("runtime"), new AssertionError("error"), new LinkageError("linkage"))) {
            listener.failure = failure;
            assertSame(
                    failure, assertThrows(Throwable.class, () -> receive.handle(null, null, new ServerboundPong(1))));
            assertSame(failure, assertThrows(Throwable.class, () -> send.handle(null, null, new ClientboundPing(1))));
        }
    }

    static class Throwing {
        Throwable failure;

        @CultPacketHandler
        void pong(PacketReceiveEvent<ServerboundPong> event, CultPlayer player, ServerboundPong packet)
                throws Throwable {
            throw failure;
        }

        @CultPacketHandler
        void ping(PacketSendEvent<ClientboundPing> event, CultPlayer player, ClientboundPing packet) throws Throwable {
            throw failure;
        }
    }

    static class PrivateHandler {
        int received;

        @CultPacketHandler
        private void pong(PacketReceiveEvent<ServerboundPong> event, CultPlayer player, ServerboundPong packet) {
            received = packet.id();
        }
    }

    static class Duplex {
        int received, sent;

        @CultPacketHandler
        void pong(PacketReceiveEvent<ServerboundPong> event, CultPlayer player, ServerboundPong packet) {
            received = packet.id();
        }

        @CultPacketHandler
        void ping(PacketSendEvent<ClientboundPing> event, CultPlayer player, ClientboundPing packet) {
            sent = packet.id();
        }
    }

    static class Movement {
        ServerboundMovePlayer packet;

        @CultPacketHandler
        void move(PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
            this.packet = packet;
        }
    }

    interface DefaultPong {
        void pongSeen();

        @CultPacketHandler
        default void pong(PacketReceiveEvent<ServerboundPong> event, CultPlayer player, ServerboundPong packet) {
            pongSeen();
        }
    }

    static class Parent {
        @CultPacketHandler
        void move(PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
            fail("Shadowed parent called");
        }
    }

    static class Child extends Parent implements DefaultPong {
        int moves, pongs;

        @Override
        @CultPacketHandler
        void move(PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
            moves++;
        }

        @Override
        public void pongSeen() {
            pongs++;
        }
    }

    static class Duplicate {
        @CultPacketHandler
        void first(PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {}

        @CultPacketHandler
        void second(PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {}
    }

    static class Loaded {
        @CultPacketHandler("serverbound.player_loaded")
        void loaded(PacketReceiveEvent<Opaque> event, CultPlayer player, Opaque packet) {
            assertSame(ServerboundPackets.PLAYER_LOADED, packet.type());
        }
    }

    static class Unknown {
        @CultPacketHandler("serverbound.unknown")
        void unknown(PacketReceiveEvent<Opaque> event, CultPlayer player, Opaque packet) {}
    }
}
