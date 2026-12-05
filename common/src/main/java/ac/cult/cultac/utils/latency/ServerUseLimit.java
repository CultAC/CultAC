package ac.cult.cultac.utils.latency;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * ServerGamePacketListenerImpl#checkLimit: a use_item or use_item_on opens a window of the server's
 * incoming-packet-threshold at its decode time. The server handles that packet and the next eight of the window and
 * returns from every later one before it acknowledges the sequence. The server's window is not visible from here, so
 * the packets are counted as they leave for it. Owner-thread only.
 */
public final class ServerUseLimit {
    private static final int HANDLED_PER_WINDOW = 9;
    private static final long TICK_NANOS = TimeUnit.MILLISECONDS.toNanos(50);

    private final long[] left = new long[HANDLED_PER_WINDOW];
    private int stored;
    private int next;
    private volatile long spanNanos = TimeUnit.MILLISECONDS.toNanos(300) + TICK_NANOS;
    private LongSupplier clock = System::nanoTime;

    /** The server's spam-limiter.incoming-packet-threshold in milliseconds; not positive when it is disabled. */
    public void threshold(int millis) {
        spanNanos = millis > 0 ? TimeUnit.MILLISECONDS.toNanos(millis) + TICK_NANOS : 0;
    }

    /** Whether the server handles one more use packet, sent behind {@code held} that are still held. */
    public boolean handles(int held) {
        long span = spanNanos;
        if (span == 0) return true;
        long now = clock.getAsLong();
        int counted = held;
        for (int i = 0; i < stored; i++) {
            if (now - left[i] < span) counted++;
        }
        return counted < HANDLED_PER_WINDOW;
    }

    /** A use packet left for the server. */
    public void left() {
        left[next] = clock.getAsLong();
        next = (next + 1) % HANDLED_PER_WINDOW;
        if (stored < HANDLED_PER_WINDOW) stored++;
    }
}
