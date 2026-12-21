package ac.cult.reload.host;

import ac.cult.reload.api.HostContext;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Native events a bootstrap registers once, for hosts whose event buses cannot unregister a listener (Fabric). Each
 * generation subscribes per topic and its subscriptions end with it; callbacks run inside the generation's scope.
 */
public final class HostEvents {
    /** A player joined; the value is the host's native player. On the server thread. */
    public static final String JOIN = "join";
    /** A player left; the value is the host's native player, still online until every callback returned. */
    public static final String QUIT = "quit";
    /** The server finished a tick; the value is the server. On the server thread. */
    public static final String TICK = "tick";

    private static final Map<String, List<Subscription>> TOPICS = new ConcurrentHashMap<>();

    private HostEvents() {}

    public static void publish(String topic, Object value) {
        var subscriptions = TOPICS.get(topic);
        if (subscriptions == null) return;
        for (var subscription : subscriptions) {
            try {
                if (subscription.host == null) subscription.callback.accept(value);
                else subscription.host.resources().run(() -> subscription.callback.accept(value));
            } catch (Throwable failure) {
                Logger.getLogger("CultAC").log(Level.SEVERE, "CultAC " + topic + " callback failed", failure);
            }
        }
    }

    /** Subscribes for as long as {@code host}'s generation runs; null subscribes until the returned handle closes. */
    public static AutoCloseable subscribe(HostContext host, String topic, Consumer<Object> callback) {
        var subscription = new Subscription(host, callback);
        var subscriptions = TOPICS.computeIfAbsent(topic, ignored -> new CopyOnWriteArrayList<>());
        subscriptions.add(subscription);
        AutoCloseable handle = () -> subscriptions.remove(subscription);
        if (host != null)
            host.resources().track(handle, () -> {
                subscriptions.remove(subscription);
            });
        return handle;
    }

    private record Subscription(HostContext host, Consumer<Object> callback) {}
}
