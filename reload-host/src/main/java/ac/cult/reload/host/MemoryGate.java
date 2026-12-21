package ac.cult.reload.host;

import com.sun.management.HotSpotDiagnosticMXBean;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Runs before a hot update loads another runtime beside the running ones, which needs {@link #reserve} of the heap
 * free. Where {@code System.gc()} is a concurrent cycle (Shenandoah, ZGC, G1 with {@code ExplicitGCInvokesConcurrent})
 * it collects first, so runtimes earlier updates unloaded are gone and the heap in use is measured after a full
 * collection; elsewhere a forced collection pauses the server, so it starts from what the last collection left. Without
 * that room it waits until {@link #WAIT_LIMIT} after it began, measuring again after every collection the JVM runs on its
 * own, and goes on as soon as one frees enough. Past the wait it requests one last collection, unless
 * {@code DisableExplicitGC} forbids it, and refuses if that does not free enough either: a loaded heap answers with a
 * refusal instead of an {@code OutOfMemoryError}. A stopping host ends the wait with a refusal. Unloaded runtimes still
 * reachable after a requested collection are reported: something still references their classes.
 *
 * <p>It runs off the manager thread, which stays free meanwhile to retire and unload the draining runtimes whose memory
 * the wait is for.
 */
final class MemoryGate {
    /** The share of the maximum heap an update leaves free for the new runtime. */
    static final double RESERVE = 0.15;
    /** The least free heap an update needs, unless that is over {@link #MAX_RESERVE} of a small heap. */
    static final long MIN_RESERVE = 256L << 20;
    /** The most of the maximum heap the reserve takes, so a small heap is not refused outright. */
    static final double MAX_RESERVE = 0.25;
    /** How long a requested collection is waited for; past it the update goes on with what was measured. */
    static final Duration COLLECT_LIMIT = Duration.ofSeconds(30);
    /** How long after it began an update without room waits for collections, before the last requested one. */
    static final Duration WAIT_LIMIT = Duration.ofSeconds(30);
    /** How often the wait looks for a finished collection. */
    static final long POLL_MILLIS = 100;

    /** The heap and metaspace, after the last collection where the JVM reports it; a max of -1 is unbounded. */
    record Usage(long heapUsed, long heapMax, long metaspaceUsed, long metaspaceMax) {}

    /** What the gate reads and asks of the JVM; replaced in tests. */
    interface Jvm {
        Usage usage();

        /** The collections every collector has finished. */
        long collections();

        /** Whether {@code System.gc()} collects; false under {@code -XX:+DisableExplicitGC}. */
        boolean explicitCollection();

        /** Whether {@code System.gc()} runs as a concurrent cycle instead of a stop-the-world collection. */
        boolean concurrentCollection();

        /** {@code System.gc()}, waiting at most {@code limit}; whether it returned in that time. */
        boolean collect(Duration limit) throws InterruptedException;

        /** Sleeps {@code millis}, the poll while waiting for collections. */
        default void pause(long millis) throws InterruptedException {
            Thread.sleep(millis);
        }
    }

    /** A runtime that was unloaded, held weakly to tell whether its classes left memory. */
    record Unloaded(String id, String display, long unloadedAt, WeakReference<ClassLoader> loader) {
        boolean collected() {
            return loader.get() == null;
        }
    }

    /** Why an update was refused, in the line the operator sees. */
    static final class Refused extends IOException {
        Refused(String message) {
            super(message);
        }
    }

    private final Jvm jvm;
    private final Consumer<String> report;
    private final Duration collectLimit, waitLimit;

    MemoryGate(Consumer<String> report) {
        this(SYSTEM, report, COLLECT_LIMIT, WAIT_LIMIT);
    }

    MemoryGate(Jvm jvm, Consumer<String> report, Duration collectLimit, Duration waitLimit) {
        this.jvm = jvm;
        this.report = report;
        this.collectLimit = collectLimit;
        this.waitLimit = waitLimit;
    }

    /** The free heap an update needs beside a heap of {@code max} bytes. */
    static long reserve(long max) {
        return Math.min((long) (max * MAX_RESERVE), Math.max(MIN_RESERVE, (long) (max * RESERVE)));
    }

    void admit(int loaded, List<Unloaded> unloaded) throws Refused, InterruptedException {
        admit(loaded, unloaded, () -> false);
    }

    /**
     * Returns once there is room for another runtime, collecting and waiting for collections as this JVM allows.
     *
     * @param loaded the runtimes loaded now, which the new one joins
     * @param unloaded the runtimes earlier updates unloaded whose classes may still be in memory
     * @param stopping whether the host is stopping, which ends the wait
     * @throws Refused when there is still not room for another runtime after {@link #WAIT_LIMIT}, or the host stops
     */
    void admit(int loaded, List<Unloaded> unloaded, BooleanSupplier stopping) throws Refused, InterruptedException {
        long started = System.nanoTime();
        long deadline = started + waitLimit.toNanos();
        boolean explicit = jvm.explicitCollection();
        // Whether a requested collection finished, and whether the usage was measured right after one.
        boolean collected = explicit && jvm.concurrentCollection() && collect();
        boolean full = collected;
        Usage usage = jvm.usage();
        if (!fits(usage, loaded)) {
            long left = Math.max(0, deadline - System.nanoTime());
            report.accept("CultAC update waiting up to " + TimeUnit.NANOSECONDS.toSeconds(left + 999_999_999)
                    + " s for a collection to free memory: " + describe(usage, full));
            long seen = jvm.collections();
            while (!fits(usage, loaded) && System.nanoTime() - deadline < 0) {
                if (stopping.getAsBoolean()) throw new Refused("the host is stopping");
                jvm.pause(POLL_MILLIS);
                long now = jvm.collections();
                if (now == seen) continue;
                seen = now;
                usage = jvm.usage();
                full = false;
            }
            if (!fits(usage, loaded)) {
                if (stopping.getAsBoolean()) throw new Refused("the host is stopping");
                if (explicit && collect()) {
                    collected = full = true;
                    usage = jvm.usage();
                }
            }
        }
        if (collected) reportRetained(unloaded);
        String measured = describe(usage, full);
        String waited = String.format(Locale.ROOT, "%.1f s", (System.nanoTime() - started) / 1e9);
        if (!fits(usage, loaded)) {
            report.accept("CultAC update refused for memory after " + waited + ": " + measured);
            throw new Refused("not enough memory for another runtime: " + measured + "; no collection freed enough in "
                    + waited + "; " + loaded + " runtime" + (loaded == 1 ? " is" : "s are")
                    + " loaded. Update once draining runtimes have stopped (/cult runtimes), or restart");
        }
        report.accept("CultAC update memory check: " + measured + " (" + waited + ")");
    }

    private boolean fits(Usage usage, int loaded) {
        if (usage.heapMax() > 0 && usage.heapMax() - usage.heapUsed() < reserve(usage.heapMax())) return false;
        // A bounded metaspace takes the new runtime's classes: about one loaded runtime's share of it.
        return usage.metaspaceMax() <= 0
                || usage.metaspaceMax() - usage.metaspaceUsed() >= usage.metaspaceUsed() / Math.max(1, loaded);
    }

    /** @return whether the requested collection finished */
    private boolean collect() throws InterruptedException {
        long before = jvm.collections();
        return jvm.collect(collectLimit) && jvm.collections() != before;
    }

    private void reportRetained(List<Unloaded> unloaded) {
        long now = System.currentTimeMillis();
        for (var runtime : unloaded) {
            if (runtime.collected()) continue;
            report.accept("CultAC runtime " + runtime.display() + " (" + runtime.id() + "), unloaded "
                    + TimeUnit.MILLISECONDS.toMinutes(now - runtime.unloadedAt())
                    + " min ago, is still in memory after a full collection: something still references its classes");
        }
    }

    /** {@code 10752 of 12288 MiB heap in use after ..., 1536 MiB free (needs 1843 MiB)}, and a bounded metaspace. */
    private static String describe(Usage usage, boolean full) {
        String when = full ? "after a full collection" : "after the last collection";
        if (usage.heapMax() <= 0) return mib(usage.heapUsed()) + " heap in use " + when;
        String heap = (usage.heapUsed() >> 20) + " of " + mib(usage.heapMax()) + " heap in use " + when + ", "
                + mib(usage.heapMax() - usage.heapUsed()) + " free (needs " + mib(reserve(usage.heapMax())) + ")";
        return usage.metaspaceMax() <= 0
                ? heap
                : heap + "; " + (usage.metaspaceUsed() >> 20) + " of " + mib(usage.metaspaceMax()) + " metaspace";
    }

    private static String mib(long bytes) {
        return (bytes >> 20) + " MiB";
    }

    /** This JVM, through its management beans. */
    static final Jvm SYSTEM = new Jvm() {
        @Override
        public Usage usage() {
            long used = 0, max = -1, metaspaceUsed = 0, metaspaceMax = -1;
            boolean measured = false;
            for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
                try {
                    if (pool.getType() == MemoryType.HEAP) {
                        var afterCollection = pool.getCollectionUsage();
                        if (afterCollection != null) {
                            used += afterCollection.getUsed();
                            measured = true;
                        }
                    } else if (pool.getName().equals("Metaspace")) {
                        var usage = pool.getUsage();
                        metaspaceUsed = usage.getUsed();
                        metaspaceMax = usage.getMax();
                    }
                } catch (RuntimeException invalid) {
                    // A pool that became invalid counts for nothing.
                }
            }
            var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
            if (!measured) used = heap.getUsed();
            max = heap.getMax() > 0 ? heap.getMax() : Runtime.getRuntime().maxMemory();
            return new Usage(used, max == Long.MAX_VALUE ? -1 : max, metaspaceUsed, metaspaceMax);
        }

        @Override
        public long collections() {
            long count = 0;
            for (GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans())
                count += Math.max(0, collector.getCollectionCount());
            return count;
        }

        @Override
        public boolean explicitCollection() {
            return !"true".equals(option("DisableExplicitGC"));
        }

        @Override
        public boolean concurrentCollection() {
            // Shenandoah turns the option on unless it was turned off; ZGC always collects concurrently.
            String concurrent = option("ExplicitGCInvokesConcurrent");
            for (GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans()) {
                String name = collector.getName();
                if (name.startsWith("ZGC")) return true;
                if (name.startsWith("Shenandoah")) return concurrent == null || "true".equals(concurrent);
            }
            return "true".equals(concurrent);
        }

        @Override
        public boolean collect(Duration limit) throws InterruptedException {
            Thread collector =
                    Thread.ofPlatform().daemon().name("cult-update-gc").start(System::gc);
            return collector.join(limit);
        }

        private static String option(String name) {
            try {
                return ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class)
                        .getVMOption(name)
                        .getValue();
            } catch (RuntimeException | LinkageError unavailable) {
                return null;
            }
        }
    };
}
