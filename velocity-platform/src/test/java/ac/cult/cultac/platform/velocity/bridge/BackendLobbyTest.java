package ac.cult.cultac.platform.velocity.bridge;

import static ac.cult.cultac.bridge.protocol.ServerCapability.CLOUD_CHECKS_OFF;
import static ac.cult.cultac.bridge.protocol.ServerCapability.LOBBY;
import static ac.cult.cultac.bridge.protocol.ServerCapability.SERVER_CHECKS_OFF;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.bridge.proxy.BridgeSession;
import ac.cult.cultac.bridge.proxy.BridgeSessions;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.LobbyMode;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BackendLobbyTest {
    private final UUID player = UUID.randomUUID();
    private final BridgeSessions sessions = mock(BridgeSessions.class);
    private final CultConnection connection = mock(CultConnection.class);
    private final LobbyMode lobby = mock(LobbyMode.class);
    private final Queue<Runnable> queued = new ArrayDeque<>();
    private final BackendLobby listener = new BackendLobby(sessions, id -> id.equals(player) ? connection : null);

    private void ready(boolean current, ServerCapability... capabilities) {
        BridgeSession session = mock(BridgeSession.class);
        when(session.playerId()).thenReturn(player);
        when(session.isReady()).thenReturn(true);
        for (ServerCapability capability : capabilities)
            when(session.has(capability)).thenReturn(true);
        when(sessions.current(player)).thenReturn(current ? session : null);
        when(connection.lobby()).thenReturn(lobby);
        doAnswer(call -> queued.add(call.getArgument(0))).when(connection).execute(any());
        listener.onReady(session);
        while (!queued.isEmpty()) queued.remove().run();
    }

    @Test
    void anOldCompanionsLobbyIsBoth() {
        ready(true, LOBBY);
        verify(lobby).announced();
    }

    @Test
    void bothSettingsAreALobby() {
        ready(true, SERVER_CHECKS_OFF, CLOUD_CHECKS_OFF);
        verify(lobby).announced();
    }

    @Test
    void onlyTheServersChecksOff() {
        ready(true, SERVER_CHECKS_OFF);
        verify(lobby).serverChecksOffAnnounced();
        verifyNoMoreInteractions(lobby);
    }

    @Test
    void onlyTheCloudOff() {
        ready(true, CLOUD_CHECKS_OFF);
        verify(lobby).cloudOffAnnounced();
    }

    @Test
    void aServerThatSaysNothingChangesNothing() {
        ready(true);
        verifyNoInteractions(lobby);
    }

    @Test
    void aSessionTheClientHasLeftChangesNothing() {
        for (var said : List.of(LOBBY, SERVER_CHECKS_OFF, CLOUD_CHECKS_OFF)) ready(false, said);
        verifyNoInteractions(lobby);
    }
}
