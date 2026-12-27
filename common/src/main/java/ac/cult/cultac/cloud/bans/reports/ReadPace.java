package ac.cult.cultac.cloud.bans.reports;

import java.util.concurrent.TimeUnit;

/**
 * When a ban plugin may be read again: after a hundred times what the last read took, at least a minute and at most ten,
 * so reading costs its database under one percent of its time.
 */
final class ReadPace {
    static final long LEAST = TimeUnit.MINUTES.toMillis(1);
    static final long MOST = TimeUnit.MINUTES.toMillis(10);

    private long notBefore = Long.MIN_VALUE;

    boolean due(long now) {
        return now >= notBefore;
    }

    void read(long now, long tookMillis) {
        // Under a minute, so a round a minute later finds it due.
        notBefore = now + Math.clamp(tookMillis * 100, LEAST, MOST) - 5_000;
    }
}
