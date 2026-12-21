package ac.cult.reload.host;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class MemoryGateTest {
    static final long GIB = 1L << 30;

    /** A JVM whose requested collections free {@code freed} bytes each, and its own {@code freedOnItsOwn}. */
    static class FakeJvm implements MemoryGate.Jvm {
        long used, max = 12 * GIB, metaspaceUsed, metaspaceMax = -1, freed, freedOnItsOwn, collections;
        boolean explicit = true, concurrent = true;
        /** Whether every pause sees a collection the JVM ran on its own finish. */
        boolean collectsOnItsOwn;

        /** The usage reads and requested collections, in order; pauses are only counted. */
        final List<String> calls = new ArrayList<>();

        int pauses;

        @Override
        public MemoryGate.Usage usage() {
            calls.add("usage");
            return new MemoryGate.Usage(used, max, metaspaceUsed, metaspaceMax);
        }

        @Override
        public long collections() {
            return collections;
        }

        @Override
        public boolean explicitCollection() {
            return explicit;
        }

        @Override
        public boolean concurrentCollection() {
            return concurrent;
        }

        @Override
        public boolean collect(Duration limit) {
            calls.add("collect");
            if (!explicit) return true;
            collections++;
            used = Math.max(0, used - freed);
            return true;
        }

        @Override
        public void pause(long millis) throws InterruptedException {
            pauses++;
            Thread.sleep(millis);
            if (collectsOnItsOwn) {
                collections++;
                used = Math.max(0, used - freedOnItsOwn);
            }
        }
    }

    final List<String> reports = new CopyOnWriteArrayList<>();

    MemoryGate gate(FakeJvm jvm) {
        return new MemoryGate(jvm, reports::add, Duration.ofSeconds(1), Duration.ofMillis(300));
    }

    @Test
    void theReserveIsAShareOfTheHeapWithAFloorThatASmallHeapCaps() {
        assertEquals((long) (12 * GIB * 0.15), MemoryGate.reserve(12 * GIB));
        assertEquals(256L << 20, MemoryGate.reserve(1536L << 20));
        assertEquals(128L << 20, MemoryGate.reserve(512L << 20));
    }

    @Test
    void aConcurrentCollectorCollectsBeforeEveryUpdate() throws Exception {
        var jvm = new FakeJvm();
        jvm.used = 3 * GIB;
        gate(jvm).admit(1, List.of());
        assertEquals(List.of("collect", "usage"), jvm.calls);
        assertTrue(reports.getFirst().contains("after a full collection"), reports.toString());
    }

    @Test
    void aStopTheWorldCollectorStartsFromTheLastCollectionWithoutWaitingWhenThereIsRoom() throws Exception {
        var jvm = new FakeJvm();
        jvm.concurrent = false;
        jvm.used = 3 * GIB;
        gate(jvm).admit(1, List.of());
        assertEquals(List.of("usage"), jvm.calls);
        assertEquals(0, jvm.pauses);
        assertEquals(1, reports.size(), reports.toString());
        assertTrue(reports.getFirst().contains("after the last collection"), reports.toString());
    }

    @Test
    void withoutRoomItGoesOnAsSoonAsACollectionTheJvmRunsOnItsOwnFreesEnough() throws Exception {
        var jvm = new FakeJvm();
        jvm.concurrent = false;
        jvm.used = 11 * GIB;
        jvm.freed = 6 * GIB;
        jvm.freedOnItsOwn = GIB / 2;
        jvm.collectsOnItsOwn = true;
        gate(jvm).admit(2, List.of());
        // 11264 MiB, then 10752 MiB after the first collection, then 10240 MiB fits under the 10445 MiB limit.
        assertEquals(List.of("usage", "usage", "usage"), jvm.calls);
        assertEquals(2, jvm.pauses);
        assertEquals(10 * GIB, jvm.used);
        assertTrue(reports.getFirst().startsWith("CultAC update waiting up to"), reports.toString());
        assertTrue(reports.getLast().startsWith("CultAC update memory check: 10240 of 12288"), reports.toString());
    }

    @Test
    void whenNoCollectionFreesEnoughInTheWaitItRequestsOneLastCollection() throws Exception {
        var jvm = new FakeJvm();
        jvm.concurrent = false;
        jvm.used = 11 * GIB;
        jvm.freed = 6 * GIB;
        long started = System.nanoTime();
        gate(jvm).admit(2, List.of());
        assertTrue(System.nanoTime() - started >= Duration.ofMillis(300).toNanos());
        assertEquals(List.of("usage", "collect", "usage"), jvm.calls);
        assertTrue(jvm.pauses > 0);
        assertTrue(reports.getLast().contains("after a full collection"), reports.toString());
    }

    @Test
    void withoutExplicitCollectionsItRefusesOnceTheWaitIsOverWithoutRequestingOne() {
        var jvm = new FakeJvm();
        jvm.explicit = false;
        jvm.used = 11 * GIB;
        jvm.freed = 6 * GIB;
        var refused = assertThrows(MemoryGate.Refused.class, () -> gate(jvm).admit(2, List.of()));
        assertEquals(List.of("usage"), jvm.calls);
        assertTrue(refused.getMessage().contains("after the last collection"), refused.getMessage());
    }

    @Test
    void aFullHeapIsRefusedWithWhatWasMeasured() {
        var jvm = new FakeJvm();
        jvm.used = 11 * GIB;
        jvm.freed = GIB / 4;
        var refused = assertThrows(MemoryGate.Refused.class, () -> gate(jvm).admit(3, List.of()));
        // A collection first, then the last one past the wait.
        assertEquals(List.of("collect", "usage", "collect", "usage"), jvm.calls);
        assertTrue(
                refused.getMessage()
                        .startsWith("not enough memory for another runtime: 10752 of 12288 MiB heap in use after a full"
                                + " collection, 1536 MiB free (needs 1843 MiB); no collection freed enough in "),
                refused.getMessage());
        assertTrue(refused.getMessage().contains(" s; 3 runtimes are loaded."), refused.getMessage());
        assertTrue(reports.getFirst().startsWith("CultAC update waiting up to"), reports.toString());
        assertTrue(reports.getLast().startsWith("CultAC update refused for memory after "), reports.toString());
    }

    @Test
    void aStoppingHostEndsTheWait() {
        var jvm = new FakeJvm();
        jvm.used = 11 * GIB;
        var stopping = new AtomicBoolean();
        var gate = new MemoryGate(jvm, reports::add, Duration.ofSeconds(1), Duration.ofSeconds(30));
        long started = System.nanoTime();
        Thread.ofPlatform().start(() -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException interrupted) {
                return;
            }
            stopping.set(true);
        });
        var refused = assertThrows(MemoryGate.Refused.class, () -> gate.admit(2, List.of(), stopping::get));
        assertEquals("the host is stopping", refused.getMessage());
        assertTrue(System.nanoTime() - started < Duration.ofSeconds(5).toNanos());
        // No last collection once the host stops.
        assertEquals(List.of("collect", "usage"), jvm.calls);
    }

    @Test
    void aRequestedCollectionThatDoesNotReturnInTimeIsNotAFullOne() throws Exception {
        var jvm = new FakeJvm() {
            @Override
            public boolean collect(Duration limit) {
                super.collect(limit);
                return false;
            }
        };
        jvm.used = 3 * GIB;
        gate(jvm).admit(1, List.of());
        assertTrue(reports.getLast().contains("after the last collection"), reports.toString());
    }

    @Test
    void anUnboundedHeapOrMetaspaceIsNotChecked() throws Exception {
        var jvm = new FakeJvm();
        jvm.max = -1;
        jvm.used = 40 * GIB;
        gate(jvm).admit(1, List.of());
    }

    @Test
    void aBoundedMetaspaceNeedsRoomForOneMoreRuntimesClasses() throws Exception {
        var jvm = new FakeJvm();
        jvm.used = GIB;
        jvm.metaspaceUsed = 600L << 20;
        jvm.metaspaceMax = 1000L << 20;
        assertThrows(MemoryGate.Refused.class, () -> gate(jvm).admit(1, List.of()));
        gate(jvm).admit(2, List.of());
    }

    @Test
    void anUnloadedRuntimeStillReachableAfterAFullCollectionIsReported() throws Exception {
        var jvm = new FakeJvm();
        jvm.used = GIB;
        ClassLoader held = new ClassLoader() {};
        var unloaded = List.of(
                new MemoryGate.Unloaded("held", "b141", System.currentTimeMillis(), new WeakReference<>(held)),
                new MemoryGate.Unloaded("gone", "b140", System.currentTimeMillis(), new WeakReference<>(null)));
        gate(jvm).admit(1, unloaded);
        assertEquals(
                1,
                reports.stream()
                        .filter(line -> line.contains("still in memory"))
                        .count(),
                reports.toString());
        assertTrue(
                reports.stream().anyMatch(line -> line.startsWith("CultAC runtime b141 (held)")), reports.toString());

        reports.clear();
        jvm.concurrent = false;
        gate(jvm).admit(1, unloaded);
        assertTrue(reports.stream().noneMatch(line -> line.contains("still in memory")), reports.toString());
        assertNotNull(held);
    }
}
