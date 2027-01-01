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

/** Tells a player's {@link LobbyMode} what the companion of the backend they are on turns off. */
public final class BackendLobby implements BridgeMessageListener {
    private final BridgeSessions sessions;
    private final Function<UUID, @Nullable CultConnection> connections;

    public BackendLobby(BridgeSessions sessions, Function<UUID, @Nullable CultConnection> connections) {
        this.sessions = sessions;
        this.connections = connections;
    }

    @Override
    public void onReady(BridgeSession session) {
        boolean lobby = session.has(ServerCapability.LOBBY);
        boolean checksOff = lobby || session.has(ServerCapability.SERVER_CHECKS_OFF);
        boolean cloudOff = lobby || session.has(ServerCapability.CLOUD_CHECKS_OFF);
        if (!checksOff && !cloudOff) return;
        CultConnection connection = connections.apply(session.playerId());
        if (connection == null) return;
        connection.execute(() -> {
            // A play login or a reconfiguration closes the session of the backend it takes the client from.
            if (!session.isReady() || sessions.current(session.playerId()) != session) return;
            if (checksOff && cloudOff) connection.lobby().announced();
            else if (checksOff) connection.lobby().serverChecksOffAnnounced();
            else connection.lobby().cloudOffAnnounced();
        });
    }
}
