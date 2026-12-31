package ac.cult.cultac.platform.velocity.bridge;

import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.bridge.proxy.BridgeMessageListener;
import ac.cult.cultac.bridge.proxy.BridgeSession;
import ac.cult.cultac.bridge.proxy.BridgeSessions;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.LobbyMode;
import java.util.UUID;
import java.util.function.Function;
import org.jetbrains.annotations.Nullable;

/** Puts a player in {@link LobbyMode} when the companion of the backend they are on says that it is a lobby. */
public final class BackendLobby implements BridgeMessageListener {
    private final BridgeSessions sessions;
    private final Function<UUID, @Nullable CultConnection> connections;

    public BackendLobby(BridgeSessions sessions, Function<UUID, @Nullable CultConnection> connections) {
        this.sessions = sessions;
        this.connections = connections;
    }

    @Override
    public void onReady(BridgeSession session) {
        if (!session.has(ServerCapability.LOBBY)) return;
        CultConnection connection = connections.apply(session.playerId());
        if (connection == null) return;
        connection.execute(() -> {
            // A play login or a reconfiguration closes the session of the backend it takes the client from.
            if (session.isReady() && sessions.current(session.playerId()) == session)
                connection.lobby().announced();
        });
    }
}
