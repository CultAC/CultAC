package ac.cult.cultac.platform.velocity.bridge;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.bridge.proxy.BridgeMessageListener;
import ac.cult.cultac.bridge.proxy.BridgeSession;
import ac.cult.cultac.bridge.proxy.BridgeSessions;
import ac.cult.cultac.bridge.proxy.FakeBridgeSession;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.LobbyMode;
import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BackendLobbyTest {
    private static final UUID PLAYER = UUID.randomUUID();

    private final Map<UUID, BridgeSession> current = new HashMap<>();
    private final CultConnection connection = mock(CultConnection.class);
    private final LobbyMode lobby = mock(LobbyMode.class);
    /** The tasks waiting for the player's packet thread. */
    private final Queue<Runnable> tasks = new ArrayDeque<>();

    private final BackendLobby listener = new BackendLobby(
            new BridgeSessions() {
                @Override
                public @Nullable BridgeSession current(UUID id) {
                    return current.get(id);
                }

                @Override
                public void addListener(BridgeMessageListener added) {}

                @Override
                public void removeListener(BridgeMessageListener removed) {}
            },
            id -> id.equals(PLAYER) ? connection : null);

    @BeforeEach
    void setUp() {
        when(connection.lobby()).thenReturn(lobby);
        doAnswer(invocation -> tasks.add(invocation.getArgument(0)))
                .when(connection)
                .execute(any());
    }

    private void ready(FakeBridgeSession session) {
        current.put(PLAYER, session);
        listener.onReady(session);
    }

    private void run() {
        while (!tasks.isEmpty()) tasks.remove().run();
    }

    @Test
    void aReadyLobbyCompanionIsAnnounced() {
        ready(new FakeBridgeSession(PLAYER, "hub", EnumSet.of(ServerCapability.LOBBY), 0));
        run();
        verify(lobby).announced();
    }

    @Test
    void aCompanionThatDoesNotSayItIsALobbyIsNone() {
        ready(new FakeBridgeSession(PLAYER, "game", EnumSet.complementOf(EnumSet.of(ServerCapability.LOBBY)), 0));
        run();
        verify(lobby, never()).announced();
    }

    @Test
    void aSessionThatClosedOrGaveWayBeforeItsTaskRanIsIgnored() {
        var closed = new FakeBridgeSession(PLAYER, "hub", EnumSet.of(ServerCapability.LOBBY), 0);
        ready(closed);
        closed.state = BridgeSession.State.CLOSED;
        run();
        ready(new FakeBridgeSession(PLAYER, "hub", EnumSet.of(ServerCapability.LOBBY), 0));
        current.put(PLAYER, new FakeBridgeSession(PLAYER, "game", EnumSet.noneOf(ServerCapability.class), 0));
        run();
        verify(lobby, never()).announced();
    }

    @Test
    void aPlayerWithoutAConnectionIsIgnored() {
        listener.onReady(new FakeBridgeSession(UUID.randomUUID(), "hub", EnumSet.of(ServerCapability.LOBBY), 0));
        verify(connection, never()).execute(any());
    }
}
