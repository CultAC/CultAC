package ac.cult.cultac.network.routing;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * An in-memory pub/sub broker delivering each publish synchronously, unless its transport holds it, recording every
 * message it delivered in delivery order.
 */
final class FakeBroker {
    record Published(String channel, String text) {}

    private final Map<String, List<FakeTransport>> subscribers = new ConcurrentHashMap<>();
    final List<Published> published = new CopyOnWriteArrayList<>();

    FakeTransport transport() {
        return new FakeTransport();
    }

    List<Published> on(String channel) {
        List<Published> matching = new ArrayList<>();
        for (Published message : published) if (message.channel().equals(channel)) matching.add(message);
        return matching;
    }

    final class FakeTransport implements MessageTransport {
        private volatile Receiver receiver;
        private final List<String> channels = new ArrayList<>();
        private final List<Published> held = new ArrayList<>();
        private boolean holding;
        private int losing;
        private Predicate<String> lost = text -> false;
        boolean closed;

        /** Loses the next {@code count} messages this transport publishes whose text {@code matches}, as pub/sub may. */
        synchronized void lose(int count, Predicate<String> matches) {
            losing = count;
            lost = matches;
        }

        /** Keeps what this transport publishes in flight until {@link #release}. */
        synchronized void hold() {
            holding = true;
        }

        /** Delivers what was held, in order, and stops holding. */
        void release() {
            List<Published> inFlight;
            synchronized (this) {
                holding = false;
                inFlight = List.copyOf(held);
                held.clear();
            }
            for (Published message : inFlight) deliver(message.channel(), message.text());
        }

        @Override
        public String name() {
            return "Fake";
        }

        @Override
        public void start(List<String> subscribed, Receiver receiver) {
            this.receiver = receiver;
            channels.addAll(subscribed);
            for (String channel : subscribed)
                subscribers
                        .computeIfAbsent(channel, ignored -> new CopyOnWriteArrayList<>())
                        .add(this);
        }

        @Override
        public void publish(String channel, String text) {
            if (closed) return;
            synchronized (this) {
                if (losing > 0 && lost.test(text)) {
                    losing--;
                    return;
                }
                if (holding) {
                    held.add(new Published(channel, text));
                    return;
                }
            }
            deliver(channel, text);
        }

        private void deliver(String channel, String text) {
            published.add(new Published(channel, text));
            for (FakeTransport subscriber : subscribers.getOrDefault(channel, List.of()))
                subscriber.receiver.receive(channel, text);
        }

        @Override
        public void close() {
            closed = true;
            for (String channel : channels)
                subscribers.getOrDefault(channel, List.of()).remove(this);
        }
    }
}
