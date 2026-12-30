package ac.cult.cultac.network;

import ac.cult.cultac.network.event.*;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.*;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import org.jetbrains.annotations.ApiStatus;

/** Owns registration and dispatch. Each packet retains one immutable route entry. */
public class PacketDispatcher {
    // Bedrock PLAY runs its own engine on the Geyser tick loop. Listeners still see Geyser's
    // Java projection of that movement, with its teleport and tick boundaries, so the projection
    // passes the shared movement gate. Every other PLAY packet is handled by the bridge.
    private static final Set<PacketType<?>> BEDROCK_BRIDGE_PLAY = Set.of(
            ServerboundPackets.MOVE_PLAYER,
            ServerboundPackets.MOVE_VEHICLE,
            ServerboundPackets.ACCEPT_TELEPORTATION,
            ServerboundPackets.CLIENT_TICK_END,
            ServerboundPackets.CONFIGURATION_ACKNOWLEDGED,
            ServerboundPackets.CUSTOM_PAYLOAD);
    private final ProtocolRuntime runtime;
    private final PacketHandlerScanner scanner;
    private PacketRouteBuilder registrations;
    private volatile PacketRoutes snapshot;
    private volatile PacketRoutes lobbySnapshot;
    private boolean registering;

    public PacketDispatcher(ProtocolRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime);
        scanner = new PacketHandlerScanner(runtime);
        registrations = newRouteBuilder();
        snapshot = registrations.compile(false);
        lobbySnapshot = registrations.compile(true);
    }

    public ProtocolRuntime runtime() {
        return runtime;
    }

    public PacketRouteBuilder newRouteBuilder() {
        return new PacketRouteBuilder(scanner);
    }

    public PacketHandlerScanner scanner() {
        return scanner;
    }

    public synchronized void register(Consumer<PacketRouteBuilder> batch) {
        publish(batch, false, false);
    }

    /** Registers CultAC's own handlers, which keep no event past their handler. */
    @ApiStatus.Internal
    public synchronized void registerOwn(Consumer<PacketRouteBuilder> batch) {
        publish(batch, false, true);
    }

    public synchronized void replace(Consumer<PacketRouteBuilder> batch) {
        publish(batch, true, false);
    }

    public void clear() {
        replace(ignored -> {});
    }

    private void publish(Consumer<PacketRouteBuilder> batch, boolean replace, boolean own) {
        if (registering) throw new IllegalStateException("Nested packet registration batch");
        registering = true;
        try {
            var next = replace ? newRouteBuilder() : registrations.copy();
            next.own = own;
            Objects.requireNonNull(batch).accept(next);
            next.own = false;
            next.scope(PacketRouteBuilder.Scope.EVERYWHERE);
            var routes = next.compile(false);
            var lobbyRoutes = next.compile(true);
            // Do not retain a mutable builder supplied to application code.
            registrations = next.copy();
            snapshot = routes;
            lobbySnapshot = lobbyRoutes;
        } finally {
            registering = false;
        }
    }

    public Route get(PacketDirection direction, ConnectionPhase phase, int id) {
        return snapshot.get(direction, phase, id);
    }

    public Route get(PacketType<?> type) {
        return snapshot.get(type);
    }

    /** Route for a canonical binding from {@link #runtime()}. */
    public Route get(ProtocolRuntime.ResolvedPacket<?> binding) {
        return getClass() == PacketDispatcher.class ? snapshot.get(binding.slot()) : get(binding.type());
    }

    /** The routes of a connection in {@link LobbyMode}. */
    PacketRoutes lobbyRoutes() {
        return lobbySnapshot;
    }

    /**
     * {@code own} is true when every handler on the route is CultAC's own; the transport reuses events only on such
     * a route.
     */
    public record Route(
            PacketType<?> type, ReceiveRoute<ServerboundPacket> receive, PacketSendRoute<Object> send, boolean own) {
        public Route(PacketType<?> type, ReceiveRoute<ServerboundPacket> receive, PacketSendRoute<Object> send) {
            this(type, receive, send, false);
        }
    }

    public record ReceiveRoute<R extends ServerboundPacket>(
            PacketReceiveRoute<? super R> early,
            PacketReceiveRoute<? super R> ordinary,
            PacketReceiveRoute<? super R> connection) {
        public <P extends R> void dispatch(PacketReceiveEvent<P> event, CultPlayer player) {
            var original = event.getOriginalPacket();
            if (!early.isEmpty()) early.dispatch(event, player, original);
            if (event.isCancelled()) return;
            if (!ordinary.isEmpty()) ordinary.dispatch(event, player, original);
            if (!connection.isEmpty()) connection.dispatch(event, player, event.getPacket());
        }
    }

    public <R extends ServerboundPacket> void receive(PacketReceiveEvent<R> event, ReceiveRoute<? super R> routes) {
        User user = event.getUser();
        if (user == null) return;
        if (!user.getPacketExecutor().inEventLoop()) throw new IllegalStateException("Receive outside packet owner");
        CultPlayer dispatching = null;
        try {
            if (user.getBedrockBridgeConnection() != null
                    && event.getPhase() == ConnectionPhase.PLAY
                    && !BEDROCK_BRIDGE_PLAY.contains(event.getPacketType())) return;
            var player = user.getCultPlayer();
            if (player != null
                    && event.getPacketType() == ServerboundPackets.CLIENT_TICK_END
                    && player.observer != null) player.clientTickEnds.incrementAndGet();
            if (player == null) {
                if (!routes.connection().isEmpty())
                    routes.connection().dispatch(event, null, event.getOriginalPacket());
            } else {
                dispatching = player;
                routes.dispatch(event, player);
                dispatching = null;
                PlayerObserver observer = player.observer;
                if (observer != null) observer.received(event.getOriginalPacket(), event.isCancelled());
            }
        } catch (Throwable failure) {
            discardFailedDispatch(event, failure);
            if (dispatching != null) receiveFailed(dispatching, event);
        }
    }

    public void send(PacketSendEvent<?> event, PacketSendRoute<Object> route) {
        User user = event.getUser();
        if (user == null || route.isEmpty()) return;
        if (!user.getPacketExecutor().inEventLoop()) throw new IllegalStateException("Send outside packet owner");
        try {
            var player = user.getCultPlayer();
            if (player != null) {
                route.dispatch(event, player, event.getOriginalPacket());
                PlayerObserver observer = player.observer;
                if (observer != null && !event.isCancelled() && !event.isAuthored()) observer.sent(event.getPacket());
            } else route.dispatchConnection(event, event.getOriginalPacket());
        } catch (Throwable failure) {
            discardFailedDispatch(event, failure);
        }
    }

    private static void receiveFailed(CultPlayer player, PacketReceiveEvent<?> event) {
        PlayerObserver observer = player.observer;
        if (observer == null) return;
        try {
            observer.receiveFailed(event.getPacketType(), event.getOriginalPacket());
        } catch (Throwable failure) {
            CultNetworkManager.reportFailure(
                    "packet observer " + event.getPacketType().key(), failure);
        }
    }

    void discardFailedDispatch(PacketEvent<?> event, Throwable failure) {
        event.discardChanges();
        CultNetworkManager.reportFailure(
                "packet handler " + event.getPacketType().key(), failure);
    }
}
