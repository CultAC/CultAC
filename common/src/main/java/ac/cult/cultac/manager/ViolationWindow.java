package ac.cult.cultac.manager;

import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.function.ObjIntConsumer;

/**
 * The flags a punishment group counts, oldest first; each flag counts once until it is older than the window. A flag may
 * count only toward the group's built-in actions, or only toward its console commands.
 */
final class ViolationWindow {
    /** What a flag counts toward. */
    enum Toward {
        BOTH,
        ACTIONS,
        COMMANDS;

        boolean counts(boolean command) {
            return this == BOTH || command == (this == COMMANDS);
        }
    }

    private final ArrayDeque<Run> runs = new ArrayDeque<>();
    private final Object2IntOpenHashMap<String> counts = new Object2IntOpenHashMap<>();
    private int size;
    private long added;
    // Of those, the ones that count only toward the other kind of command: at 0 the built-in actions', at 1 the console
    // commands'.
    private final int[] others = new int[2];
    private final long[] othersAdded = new long[2];

    /** Counts one flag of the check with {@code checkKey} at {@code now}. */
    void add(long now, String checkKey) {
        add(now, checkKey, Toward.BOTH);
    }

    void add(long now, String checkKey, Toward toward) {
        Run last = runs.peekLast();
        if (last != null && last.time == now && last.toward == toward && last.checkKey.equals(checkKey)) {
            last.count++;
        } else {
            runs.addLast(new Run(now, checkKey, toward));
        }
        counts.addTo(checkKey, 1);
        size++;
        added++;
        if (toward != Toward.BOTH) {
            int other = toward == Toward.ACTIONS ? 1 : 0;
            others[other]++;
            othersAdded[other]++;
        }
    }

    /** The flags ever added that count toward a console {@code command} or a built-in action, a mark for {@link #countAfter}. */
    long added(boolean command) {
        return added - othersAdded[command ? 1 : 0];
    }

    /** The flags in the window added after {@code mark} that count toward a console {@code command} or a built-in action. */
    int countAfter(long mark, boolean command) {
        return (int) Math.min(size(command), added(command) - mark);
    }

    /** The check keys of the flags in the window added after {@code mark} that count toward a console command. */
    Set<String> commandKeysAfter(long mark) {
        int left = countAfter(mark, true);
        if (left == size) return new HashSet<>(counts.keySet());
        Set<String> keys = new HashSet<>();
        for (Iterator<Run> newest = runs.descendingIterator(); left > 0; ) {
            Run run = newest.next();
            if (!run.toward.counts(true)) continue;
            keys.add(run.checkKey);
            left -= run.count;
        }
        return keys;
    }

    /** Drops the flags more than {@code windowMillis} older than {@code now}. */
    void expire(long now, long windowMillis) {
        Run first;
        while ((first = runs.peekFirst()) != null && now - first.time > windowMillis) {
            size -= first.count;
            if (first.toward != Toward.BOTH) others[first.toward == Toward.ACTIONS ? 1 : 0] -= first.count;
            if (counts.addTo(first.checkKey, -first.count) == first.count) counts.removeInt(first.checkKey);
            runs.pollFirst();
        }
    }

    /** Whether {@link #expire} would drop a flag. */
    boolean expires(long now, long windowMillis) {
        Run first = runs.peekFirst();
        return first != null && now - first.time > windowMillis;
    }

    /** The flags in the window. */
    int size() {
        return size;
    }

    /** The flags in the window that count toward a console {@code command} or a built-in action. */
    int size(boolean command) {
        return size - others[command ? 1 : 0];
    }

    /** The flags in the window of the check with {@code checkKey}. */
    int count(String checkKey) {
        return counts.getInt(checkKey);
    }

    /** {@code checkKey} as the window has it already when only the case differs, else as it is. */
    String known(String checkKey) {
        if (counts.containsKey(checkKey)) return checkKey;
        for (String key : counts.keySet()) {
            if (key.equalsIgnoreCase(checkKey)) return key;
        }
        return checkKey;
    }

    /**
     * Hands {@code action} each check key in the window with the count of its flags added after {@code mark} that count
     * toward a console {@code command} or a built-in action.
     */
    void forEachCount(long mark, boolean command, ObjIntConsumer<String> action) {
        Object2IntOpenHashMap<String> counting = counts;
        int left = countAfter(mark, command);
        if (left < size) {
            counting = new Object2IntOpenHashMap<>();
            for (Iterator<Run> newest = runs.descendingIterator(); left > 0; ) {
                Run run = newest.next();
                if (!run.toward.counts(command)) continue;
                counting.addTo(run.checkKey, Math.min(left, run.count));
                left -= run.count;
            }
        }
        for (Object2IntMap.Entry<String> entry : counting.object2IntEntrySet()) {
            action.accept(entry.getKey(), entry.getIntValue());
        }
    }

    /** Consecutive flags of one check at one instant. */
    private static final class Run {
        private final long time;
        private final String checkKey;
        private final Toward toward;
        private int count = 1;

        private Run(long time, String checkKey, Toward toward) {
            this.time = time;
            this.checkKey = checkKey;
            this.toward = toward;
        }
    }
}
