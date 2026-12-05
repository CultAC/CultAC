package ac.cult.cultac.utils.latency;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * ServerGamePacketListenerImpl#checkLimit: a use_item or use_item_on opens a window of the server's
 * incoming-packet-threshold at its decode time. The server handles that packet and the next eight of the window and
 * returns from every later one before it acknowledges the sequence. The server's window is not visible from here, so
 * the packets are counted as they leave for it. Where the servers' limit is disabled and this one stands in its
 * place, the same window runs on this clock and a packet is decoded when {@link #handles} is asked. Owner-thread only.
 */
public final class ServerUseLimit {
    private static final int HANDLED_PER_WINDOW = 9;
    private static final long TICK_NANOS = TimeUnit.MILLISECONDS.toNanos(50);

    private final long[] left = new long[HANDLED_PER_WINDOW];
    private int stored;
    private int next;
    private volatile long spanNanos = TimeUnit.MILLISECONDS.toNanos(300) + TICK_NANOS;
    private volatile int thresholdMillis = 300;
    private volatile boolean alone;
    private boolean windowOpen;
    private long windowStart;
    private int inWindow;
    private LongSupplier clock = System::nanoTime;

    /** The server's spam-limiter.incoming-packet-threshold in milliseconds; not positive when it is disabled. */
    public void threshold(int millis) {
        spanNanos = millis > 0 ? TimeUnit.MILLISECONDS.toNanos(millis) + TICK_NANOS : 0;
        thresholdMillis = millis;
    }

    /** Whether the servers' own limit is disabled and this one applies the threshold in its place. */
    public void alone(boolean alone) {
        this.alone = alone;
    }

    /** Whether the server handles one more use packet, sent behind {@code held} that are still held. */
    public boolean handles(int held) {
        long span = spanNanos;
        if (span == 0) return true;
        if (alone) return decode();
        long now = clock.getAsLong();
        int counted = held;
        for (int i = 0; i < stored; i++) {
            if (now - left[i] < span) counted++;
        }
        return counted < HANDLED_PER_WINDOW;
    }

    private boolean decode() {
        long timestamp = TimeUnit.NANOSECONDS.toMillis(clock.getAsLong());
        int threshold = thresholdMillis;
        if (windowOpen && timestamp - windowStart < threshold && inWindow++ >= HANDLED_PER_WINDOW - 1) return false;
        if (!windowOpen || timestamp - windowStart >= threshold) {
            windowOpen = true;
            windowStart = timestamp;
            inWindow = 0;
        }
        return true;
    }

    /** A use packet left for the server. */
    public void left() {
        left[next] = clock.getAsLong();
        next = (next + 1) % HANDLED_PER_WINDOW;
        if (stored < HANDLED_PER_WINDOW) stored++;
    }
}
