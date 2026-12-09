package ac.cult.cultac.platform.velocity.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import ac.cult.cultac.bridge.protocol.BridgeMessage.BackendContext;
import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.player.CultPlayer;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

class BackendContextsTest {
    private static final UUID PLAYER = UUID.randomUUID();

    private final CultPlayer player = mock(CultPlayer.class);
    private final Map<UUID, BridgeSession> current = new HashMap<>();
    private final BackendContexts contexts = new BackendContexts(
            new BridgeSessions() {
                @Override
                public @Nullable BridgeSession current(UUID id) {
                    return current.get(id);
                }

                @Override
                public void addListener(BridgeMessageListener listener) {}

                @Override
                public void removeListener(BridgeMessageListener listener) {}
            },
            id -> id.equals(PLAYER) ? player : null);

    @Test
    void theCurrentBackendsContextIsKeptUntilItsSessionCloses() {
        FakeBridgeSession game = new FakeBridgeSession(PLAYER, "game");
        current.put(PLAYER, game);

        contexts.onReady(game);
        verify(player).diagnosticContext(sorted());
        contexts.onMessage(game, new BackendContext(Map.of("mode", "br-solo", "map", "highland")));
        verify(player).diagnosticContext(sorted("map", "highland", "mode", "br-solo"));

        contexts.onClosed(game);
        verify(player, times(2)).diagnosticContext(sorted());
    }

    @Test
    void aBackendSwitchStartsEmptyAndTheOldSessionIsIgnored() {
        FakeBridgeSession lobby = new FakeBridgeSession(PLAYER, "lobby");
        FakeBridgeSession game = new FakeBridgeSession(PLAYER, "game");
        current.put(PLAYER, game);

        contexts.onReady(game);
        contexts.onMessage(lobby, new BackendContext(Map.of("mode", "lobby")));
        contexts.onClosed(lobby);
        verify(player).diagnosticContext(sorted());
        verify(player, never()).diagnosticContext(sorted("mode", "lobby"));
    }

    @Test
    void invalidEntriesAreDroppedAndTheCapHolds() {
        FakeBridgeSession game = new FakeBridgeSession(PLAYER, "game");
        current.put(PLAYER, game);
        Map<String, String> sent = new HashMap<>();
        sent.put("a", "1");
        sent.put("b", "two words");
        sent.put("C", "3");
        for (String key : new String[] {"d", "e", "f", "g", "h", "i"}) sent.put(key, key);

        contexts.onMessage(game, new BackendContext(Map.of("map", "high,land", "mode", "duels")));
        verify(player).diagnosticContext(sorted("mode", "duels"));
        assertEquals(
                Map.of("a", "1", "d", "d", "e", "e", "f", "f", "g", "g", "h", "h"), BackendContexts.accepted(sent));
    }

    @Test
    void anOldCompanionWithoutTheCapabilityIsIgnored() {
        FakeBridgeSession older = new FakeBridgeSession(
                PLAYER, "game", EnumSet.complementOf(EnumSet.of(ServerCapability.BACKEND_CONTEXT)), 0);
        current.put(PLAYER, older);

        contexts.onMessage(older, new BackendContext(Map.of("mode", "duels")));
        verify(player, never()).diagnosticContext(any());
    }

    private static SortedMap<String, String> sorted(String... pairs) {
        SortedMap<String, String> map = new TreeMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return map;
    }
}
