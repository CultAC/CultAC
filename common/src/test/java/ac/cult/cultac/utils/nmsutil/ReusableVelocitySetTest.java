package ac.cult.cultac.utils.nmsutil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.utils.math.Vec3;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ReusableVelocitySetTest {
    @Test
    void matchesHashSetOrderAndOperationsAcrossRandomizedRefillsAndOverflows() {
        Random random = new Random(42);
        // Pool includes colliding hashes (same hashCode modulo 16 and exact equal hashCode) and null.
        List<Vec3> universe = new ArrayList<>();
        universe.add(null);
        for (int i = 0; i < 16; i++) {
            universe.add(new Vec3(0, Double.longBitsToDouble(i + 1L), Double.longBitsToDouble(31L * (16 - i))));
        }
        for (int i = 0; i < 40; i++) {
            universe.add(new Vec3(random.nextInt(5) * 0.1, -0.0784 * random.nextInt(4), random.nextInt(5) * 0.1));
        }

        ReusableVelocitySet actual = new ReusableVelocitySet();
        HashSet<Vec3> expected = new HashSet<>();

        for (int cycle = 0; cycle < 500; cycle++) {
            int batchSize = random.nextInt(14);
            List<Vec3> batch = new ArrayList<>(batchSize);
            for (int i = 0; i < batchSize; i++) batch.add(universe.get(random.nextInt(universe.size())));

            if (actual.reusable() && batch.size() <= 11) {
                assertTrue(actual.refill(batch));
                expected = new HashSet<>(batch);
            } else {
                actual = new ReusableVelocitySet(batch);
                expected = new HashSet<>(batch);
            }
            assertSameState(expected, actual);

            for (int op = 0; op < 10; op++) {
                Vec3 v = universe.get(random.nextInt(universe.size()));
                int kind = random.nextInt(4);
                if (kind == 0) {
                    assertEquals(expected.add(v), actual.add(v));
                } else if (kind == 1) {
                    assertEquals(expected.remove(v), actual.remove(v));
                } else if (kind == 2) {
                    assertEquals(expected.contains(v), actual.contains(v));
                } else if (!expected.isEmpty()) {
                    int drop = random.nextInt(expected.size());
                    Iterator<Vec3> ei = expected.iterator();
                    Iterator<Vec3> ai = actual.iterator();
                    for (int k = 0; k <= drop; k++) {
                        assertEquals(ei.next(), ai.next());
                    }
                    ei.remove();
                    ai.remove();
                }
                assertSameState(expected, actual);
            }
        }
    }

    @Test
    void sameBucketCollisionsMatchHashSetTreeifyResizeOrder() {
        // 10 distinct vectors with identical hashCode (1*31 + k*31 = (k+1)*31 -> same hash).
        List<Vec3> colliding = new ArrayList<>();
        for (int k = 0; k < 10; k++) {
            colliding.add(new Vec3(0, Double.longBitsToDouble(k + 1L), Double.longBitsToDouble(31L * (10 - k))));
        }
        int commonHash = colliding.getFirst().hashCode();
        for (Vec3 v : colliding) assertEquals(commonHash, v.hashCode());

        ReusableVelocitySet actual = new ReusableVelocitySet();
        HashSet<Vec3> expected = new HashSet<>();
        for (Vec3 v : colliding) {
            assertTrue(actual.add(v));
            assertTrue(expected.add(v));
            assertSameState(expected, actual);
        }
        assertFalse(actual.reusable());
    }

    @Test
    void clearAndRefillAllocatesNoNodes() {
        ReusableVelocitySet set = new ReusableVelocitySet();
        List<Vec3> a = List.of(new Vec3(0.1, -0.0784, 0.2), new Vec3(0.3, -0.15, -0.1), new Vec3(0.0, 0.42, 0.0));
        List<Vec3> b = List.of(new Vec3(-0.2, 0.0, 0.1), new Vec3(0.05, -0.08, 0.05));
        for (int i = 0; i < 200; i++) {
            assertTrue(set.refill((i & 1) == 0 ? a : b));
        }

        ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long before = bean.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 1000; i++) {
            set.clear();
            List<Vec3> src = (i & 1) == 0 ? a : b;
            for (int j = 0, n = src.size(); j < n; j++) set.add(src.get(j));
        }
        long allocated = bean.getCurrentThreadAllocatedBytes() - before;
        assertEquals(0L, allocated, "refilling reusable set must allocate 0 bytes");
    }

    private static void assertSameState(HashSet<Vec3> expected, ReusableVelocitySet actual) {
        assertEquals(expected.size(), actual.size());
        assertEquals(expected.isEmpty(), actual.isEmpty());
        assertEquals(new ArrayList<>(expected), new ArrayList<>(actual));
        assertEquals(expected, actual);
    }
}
