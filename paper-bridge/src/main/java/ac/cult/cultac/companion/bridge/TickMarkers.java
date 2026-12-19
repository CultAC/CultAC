package ac.cult.cultac.companion.bridge;

import ac.cult.cultac.bridge.protocol.BridgeMessage;
import ac.cult.cultac.bridge.protocol.BridgeMessage.Marker;
import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Answers MARKER frames at the end of the tick that reached them. The server corrects a click or held-slot change it
 * refuses while it handles the packet, and sends the menu's other changes at the player's tick
 * ({@code ServerPlayer#tick}); the answer goes out on the same connection after both.
 *
 * <p>Folia ticks each region on its own thread and fires {@link ServerTickEndEvent} once per region tick, on that
 * thread, after the region's packets; off Folia the one main thread does both. So the markers a thread reached are
 * answered at the end of that thread's tick, and only those.
 */
final class TickMarkers implements CompanionMessageHandler, Listener {
    /** Each session's latest marker this thread's tick has reached; only the thread that ticks touches its map. */
    private final ThreadLocal<Map<CompanionSession, Integer>> reached = ThreadLocal.withInitial(LinkedHashMap::new);

    @Override
    public void onMessage(CompanionSession session, BridgeMessage message) {
        if (message instanceof Marker marker)
            session.runInPacketOrder(() -> reached.get().put(session, marker.marker()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTickEnd(ServerTickEndEvent event) {
        Map<CompanionSession, Integer> tick = reached.get();
        if (tick.isEmpty()) return;
        tick.forEach((session, marker) -> session.send(new Marker(marker)));
        tick.clear();
    }
}
