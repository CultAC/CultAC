package ac.cult.cultac.utils.latency;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class LatencyTaskQueueTest {
    @Test
    public void nativeSpawnAndAttributesCannotBeHiddenBehindFutureJavaTasks() {
        var queue = new LatencyTaskQueue();
        var applied = new ArrayList<String>();
        queue.add(23, () -> applied.add("java spawn"));
        queue.add(100, () -> applied.add("future"));
        // Native receipt precedes the trailing Java spawn proof. Its callbacks
        // join the queue after later Java packets have already been observed.
        queue.add(23, () -> applied.add("bedrock spawn"));
        queue.add(23, () -> applied.add("jump 0.5"));
        drain(queue, 22);
        assertEquals(List.of(), applied);
        drain(queue, 23);
        assertEquals(List.of("java spawn", "bedrock spawn", "jump 0.5"), applied);
        // The next native receipt can now apply the complete attribute packet.
        applied.add("jump 0.67052144");
        drain(queue, 100);
        assertEquals(List.of("java spawn", "bedrock spawn", "jump 0.5", "jump 0.67052144", "future"), applied);
    }

    @Test
    public void outOfOrderDependenciesPreserveContinuationsAndFifo() {
        var queue = new LatencyTaskQueue();
        var applied = new ArrayList<Integer>();
        queue.addWithNextTransaction(10, () -> applied.add(10), () -> applied.add(11));
        queue.add(50, () -> applied.add(50));
        queue.addWithNextTransaction(10, () -> applied.add(12), () -> applied.add(13));
        drain(queue, 10);
        assertEquals(List.of(10, 12), applied);
        drain(queue, 11);
        assertEquals(List.of(10, 12, 11, 13), applied);
        queue.add(12, () -> applied.add(14));
        drain(queue, 12);
        drain(queue, 50);
        assertEquals(List.of(10, 12, 11, 13, 14, 50), applied);
    }

    @Test
    public void nestedDrainKeepsOuterBatchOrder() {
        var queue = new LatencyTaskQueue();
        var applied = new ArrayList<Integer>();
        for (int round = 0; round < 10; round++) {
            queue.add(1000, () -> applied.add(9));
            queue.addWithNextTransaction(
                    10,
                    () -> {
                        applied.add(1);
                        queue.add(10, () -> applied.add(3));
                        drain(queue, 10);
                    },
                    () -> applied.add(2));
            queue.add(10, () -> applied.add(4));
            drain(queue, 10);
            drain(queue, 11);
            drain(queue, 1000);
            assertEquals(List.of(1, 3, 4, 2, 9), applied);
            applied.clear();
        }
    }

    @Test
    public void drainedBurstReleasesItsStorage() throws ReflectiveOperationException {
        var queue = new LatencyTaskQueue();
        Runnable task = () -> {};
        for (int i = 0; i < 65_536; i++) queue.add(10, task);
        queue.add(12, task);
        drain(queue, 10);
        assertTrue(retainedCapacity(queue) <= 256);
        drain(queue, 12);
        assertTrue(retainedCapacity(queue) <= 256);
        for (int i = 0; i < 65_536; i++) queue.add(20, task);
        drain(queue, 20);
        assertTrue(retainedCapacity(queue) <= 256);
    }

    private static int retainedCapacity(LatencyTaskQueue queue) throws ReflectiveOperationException {
        Field transactions = LatencyTaskQueue.class.getDeclaredField("transactions");
        transactions.setAccessible(true);
        Field spareBatch = LatencyTaskQueue.class.getDeclaredField("spareBatch");
        spareBatch.setAccessible(true);
        Field batchTasks = LatencyTaskQueue.Batch.class.getDeclaredField("tasks");
        batchTasks.setAccessible(true);
        int capacity = ((int[]) transactions.get(queue)).length;
        Object batch = spareBatch.get(queue);
        if (batch != null) capacity = Math.max(capacity, ((Object[]) batchTasks.get(batch)).length);
        return capacity;
    }

    private static void drain(LatencyTaskQueue queue, int transaction) {
        var batch = queue.drainReady(transaction);
        if (batch == null) return;
        try {
            for (int i = 0; i < batch.size(); i++) ((Runnable) batch.take(i)).run();
        } finally {
            queue.release(batch);
        }
    }
}
