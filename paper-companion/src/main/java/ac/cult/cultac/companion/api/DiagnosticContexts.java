package ac.cult.cultac.companion.api;

import ac.cult.cultac.bridge.protocol.BridgeMessage.BackendContext;
import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.companion.bridge.CompanionBridge;
import ac.cult.cultac.companion.bridge.CompanionMessageHandler;
import ac.cult.cultac.companion.bridge.CompanionSession;
import java.util.Collections;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

/**
 * The players' {@link DiagnosticContext}s and their forwarding to the proxy: each player's changes within a tick go
 * out as one BACKEND_CONTEXT, and a session that opens gets the player's context unless it is empty.
 */
final class DiagnosticContexts implements CompanionMessageHandler {
    static final DiagnosticContexts INSTANCE = new DiagnosticContexts();

    private static @Nullable Listener quits;

    private final Map<UUID, SortedMap<String, String>> values = new ConcurrentHashMap<>();
    private final Set<UUID> dirty = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private volatile @Nullable CompanionBridge bridge;
    private volatile Consumer<Runnable> nextTick = task -> {};

    static void enable(JavaPlugin plugin, CompanionBridge bridge) {
        quits = new Listener() {
            @EventHandler(priority = EventPriority.MONITOR)
            public void onQuit(PlayerQuitEvent event) {
                INSTANCE.forget(event.getPlayer().getUniqueId());
            }
        };
        Bukkit.getPluginManager().registerEvents(quits, plugin);
        if (bridge.isEnabled())
            INSTANCE.attach(bridge, task -> Bukkit.getScheduler().runTask(plugin, task));
    }

    static void disable() {
        if (quits != null) HandlerList.unregisterAll(quits);
        quits = null;
        INSTANCE.detach();
    }

    void attach(CompanionBridge bridge, Consumer<Runnable> nextTick) {
        bridge.addCapabilities(ServerCapability.BACKEND_CONTEXT.flag());
        bridge.addHandler(this);
        this.nextTick = nextTick;
        this.bridge = bridge;
    }

    void detach() {
        bridge = null;
        nextTick = task -> {};
        values.clear();
        dirty.clear();
        scheduled.set(false);
    }

    boolean set(UUID player, String key, @Nullable String value) {
        if (key == null || !BackendContext.KEY.matcher(key).matches()) return false;
        String written = value == null ? null : value.replace(' ', '-');
        if (written != null && !BackendContext.VALUE.matcher(written).matches()) return false;
        boolean[] accepted = {true};
        boolean[] changed = {false};
        values.compute(player, (id, current) -> {
            SortedMap<String, String> now = current == null ? Collections.emptySortedMap() : current;
            if (written == null ? !now.containsKey(key) : written.equals(now.get(key))) return current;
            if (written != null && !now.containsKey(key) && now.size() >= BackendContext.MAX_ENTRIES) {
                accepted[0] = false;
                return current;
            }
            SortedMap<String, String> next = new TreeMap<>(now);
            if (written == null) next.remove(key);
            else next.put(key, written);
            changed[0] = true;
            return next.isEmpty() ? null : Collections.unmodifiableSortedMap(next);
        });
        if (changed[0]) changed(player);
        return accepted[0];
    }

    void clear(UUID player) {
        if (values.remove(player) != null) changed(player);
    }

    SortedMap<String, String> get(UUID player) {
        return values.getOrDefault(player, Collections.emptySortedMap());
    }

    /** Drops the player's context without telling the proxy, whose session ends with the player's connection. */
    void forget(UUID player) {
        values.remove(player);
        dirty.remove(player);
    }

    private void changed(UUID player) {
        dirty.add(player);
        if (bridge != null && scheduled.compareAndSet(false, true)) nextTick.accept(this::flush);
    }

    /** Sends the context of every player whose context changed since the last flush. Main thread. */
    void flush() {
        scheduled.set(false);
        CompanionBridge current = bridge;
        for (Iterator<UUID> players = dirty.iterator(); players.hasNext(); ) {
            UUID player = players.next();
            players.remove();
            CompanionSession session = current == null ? null : current.session(player);
            if (session != null) session.send(new BackendContext(get(player)));
        }
    }

    @Override
    public void onOpened(CompanionSession session) {
        SortedMap<String, String> context = values.get(session.playerId());
        if (context != null) session.send(new BackendContext(context));
    }
}
