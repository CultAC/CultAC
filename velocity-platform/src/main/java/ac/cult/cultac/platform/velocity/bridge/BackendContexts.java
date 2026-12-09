package ac.cult.cultac.platform.velocity.bridge;

import ac.cult.cultac.bridge.protocol.BridgeMessage;
import ac.cult.cultac.bridge.protocol.BridgeMessage.BackendContext;
import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.player.CultPlayer;
import java.util.Collections;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import org.jetbrains.annotations.Nullable;

/**
 * Keeps the diagnostic context a bridged backend gives a player while they are on that backend: a new backend starts
 * empty, and the context ends with the session.
 */
public final class BackendContexts implements BridgeMessageListener {
    private final BridgeSessions sessions;
    private final Function<UUID, @Nullable CultPlayer> players;

    public BackendContexts(BridgeSessions sessions, Function<UUID, @Nullable CultPlayer> players) {
        this.sessions = sessions;
        this.players = players;
    }

    @Override
    public void onReady(BridgeSession session) {
        if (sessions.current(session.playerId()) != session) return;
        CultPlayer player = players.apply(session.playerId());
        if (player != null) player.diagnosticContext(Collections.emptySortedMap());
    }

    @Override
    public void onMessage(BridgeSession session, BridgeMessage message) {
        if (!(message instanceof BackendContext context) || !session.has(ServerCapability.BACKEND_CONTEXT)) return;
        if (sessions.current(session.playerId()) != session) return;
        CultPlayer player = players.apply(session.playerId());
        if (player != null) player.diagnosticContext(accepted(context.values()));
    }

    @Override
    public void onClosed(BridgeSession session) {
        BridgeSession current = sessions.current(session.playerId());
        if (current != null && current != session) return;
        CultPlayer player = players.apply(session.playerId());
        if (player != null) player.diagnosticContext(Collections.emptySortedMap());
    }

    /** The entries {@link BackendContext#valid} accepts, the first {@link BackendContext#MAX_ENTRIES} by key. */
    static SortedMap<String, String> accepted(Map<String, String> values) {
        SortedMap<String, String> kept = new TreeMap<>();
        for (Map.Entry<String, String> entry : new TreeMap<>(values).entrySet()) {
            if (kept.size() == BackendContext.MAX_ENTRIES) break;
            if (BackendContext.valid(entry.getKey(), entry.getValue())) kept.put(entry.getKey(), entry.getValue());
        }
        return Collections.unmodifiableSortedMap(kept);
    }
}
