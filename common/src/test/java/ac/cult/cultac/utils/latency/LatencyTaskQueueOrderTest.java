package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The order LatencyTaskQueue runs tasks in. Movement-like traffic, where no task is more than one below a task queued
 * before it, runs in the order of the single-list scan the queue replaced. A task added two or more below a queued
 * task, such as a Bedrock receipt callback for an earlier Java proof, goes before the first such task rather than at
 * the end, so one drain that reaches both runs it first. Random scripts check that order against a full-scan model of
 * it: tasks at past, present, future and extreme transactions, continuations, drains that skip, repeat or go
 * backwards, tasks that enqueue or drain again while their batch runs, and tasks that throw part way through a batch.
 */
class LatencyTaskQueueOrderTest {

    @Test
    void aLateCallbackRunsBeforeTheFirstTaskTwoAboveIt() {
        var queue = new LatencyTaskQueue();
        var log = new ArrayList<String>();
        queue.add(23, () -> log.add("A"));
        queue.add(100, () -> log.add("B"));
        queue.add(23, () -> log.add("C"));
        drain(queue, 100);
        assertEquals(List.of("A", "C", "B"), log);

        // The scan queue appended C and ran it last.
        var scan = new ScanLatencyTaskQueue();
        var scanLog = new ArrayList<String>();
        scan.add(23, () -> scanLog.add("A"));
        scan.add(100, () -> scanLog.add("B"));
        scan.add(23, () -> scanLog.add("C"));
        drain(scan, 100);
        assertEquals(List.of("A", "B", "C"), scanLog);
    }

    @Test
    void lateCallbacksNearTheFrontKeepTheirPlaceAcrossTheRingEdge() {
        var queue = new LatencyTaskQueue();
        var log = new ArrayList<String>();
        queue.add(40, () -> log.add("A"));
        queue.add(40, () -> log.add("B"));
        for (int i = 0; i < 40; i++) {
            int id = i;
            queue.add(100, () -> log.add("F" + id));
        }
        queue.add(41, () -> log.add("C"));
        queue.add(30, () -> log.add("D"));
        queue.add(39, () -> log.add("E"));
        drain(queue, 41);
        assertEquals(List.of("D", "A", "B", "E", "C"), log);
        drain(queue, 100);
        assertEquals(45, log.size());
        for (int i = 0; i < 40; i++) assertEquals("F" + i, log.get(5 + i));
    }

    @Test
    void aTaskOneBelowAQueuedTaskKeepsInsertionOrder() {
        var queue = new LatencyTaskQueue();
        var log = new ArrayList<String>();
        queue.add(10, () -> log.add("A"));
        queue.add(11, () -> log.add("B"));
        queue.add(10, () -> log.add("C"));
        drain(queue, 11);
        assertEquals(List.of("A", "B", "C"), log);
    }

    @Test
    void aDrainThatSkipsTransactionsRunsEachReadyContinuationRightAfterItsTask() {
        var queue = new LatencyTaskQueue();
        var log = new ArrayList<String>();
        queue.addWithNextTransaction(10, () -> log.add("a"), () -> log.add("a'"));
        queue.add(11, () -> log.add("b"));
        queue.addWithNextTransaction(11, () -> log.add("c"), () -> log.add("c'"));
        queue.add(12, () -> log.add("d"));
        queue.add(14, () -> log.add("e"));
        drain(queue, 12);
        assertEquals(List.of("a", "a'", "b", "c", "c'", "d"), log);
        drain(queue, 14);
        assertEquals(List.of("a", "a'", "b", "c", "c'", "d", "e"), log);
    }

    @Test
    void aContinuationThatIsNotReadyRunsInItsTasksPlace() {
        var queue = new LatencyTaskQueue();
        var log = new ArrayList<String>();
        queue.addWithNextTransaction(10, () -> log.add("a"), () -> log.add("a'"));
        queue.add(11, () -> log.add("b"));
        drain(queue, 10);
        assertEquals(List.of("a"), log);
        drain(queue, 11);
        assertEquals(List.of("a", "a'", "b"), log);
    }

    @Test
    void aLateCallbackRunsInADrainThatSkipsPastIt() {
        var queue = new LatencyTaskQueue();
        var log = new ArrayList<String>();
        queue.addWithNextTransaction(23, () -> log.add("A"), () -> log.add("A'"));
        queue.add(100, () -> log.add("B"));
        queue.add(22, () -> log.add("C"));
        drain(queue, 24);
        assertEquals(List.of("A", "A'", "C"), log);
        drain(queue, 100);
        assertEquals(List.of("A", "A'", "C", "B"), log);
    }

    @Test
    void aDrainInsideARunningBatchLeavesThatBatchWhole() {
        var queue = new LatencyTaskQueue();
        var log = new ArrayList<String>();
        queue.add(5, () -> {
            log.add("A");
            queue.add(5, () -> log.add("X"));
            drainLogging(queue, 5, log);
        });
        queue.add(5, () -> log.add("B"));
        queue.addWithNextTransaction(4, () -> log.add("C"), () -> log.add("C'"));
        queue.add(6, () -> log.add("D"));
        drainLogging(queue, 5, log);
        assertEquals(List.of("5", "A", "5", "X", "5", "B", "4", "C", "5", "C'"), log);
        drainLogging(queue, 6, log);
        assertEquals(List.of("5", "A", "5", "X", "5", "B", "4", "C", "5", "C'", "6", "D"), log);
    }

    private static void drainLogging(LatencyTaskQueue queue, int transaction, List<String> log) {
        var batch = queue.drainReady(transaction);
        if (batch == null) return;
        try {
            for (int i = 0; i < batch.size(); i++) {
                log.add(Integer.toString(batch.transaction(i)));
                ((Runnable) batch.take(i)).run();
            }
        } finally {
            queue.release(batch);
        }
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

    private static void drain(ScanLatencyTaskQueue queue, int transaction) {
        var node = queue.drainReady(transaction);
        ScanLatencyTaskQueue.TaskNode released = null;
        try {
            while (node != null) {
                var next = node.next();
                var task = node.runnable();
                released = node.clearAndLink(released);
                task.run();
                node = next;
            }
        } finally {
            queue.recycle(released);
        }
    }

    private interface Queue {
        void add(int transaction, Runnable task);

        void addNext(int transaction, Runnable task, Runnable next);

        /** Drains and runs the batch; a throwing task ends the batch and the rest is dropped. */
        void drain(int transaction, Driver driver);
    }

    /** One queue driven by the shared script; task behaviour depends only on the seed and the task id. */
    private static final class Driver {
        final Queue queue;
        final long seed;
        final List<Integer> log = new ArrayList<>();
        int sent;
        int received;
        int nextId;
        int depth;

        Driver(Queue queue, long seed) {
            this.queue = queue;
            this.seed = seed;
        }

        void apply(long op) {
            Random random = new Random(op);
            int kind = random.nextInt(100);
            if (kind < 40) {
                enqueue(random, sent);
            } else if (kind < 52) {
                sent += 1 + random.nextInt(2);
            } else {
                int transaction = switch (random.nextInt(20)) {
                    case 0 -> received - random.nextInt(4);
                    case 1 -> Integer.MAX_VALUE;
                    case 2 -> received + 5 + random.nextInt(10);
                    default -> received + random.nextInt(4);
                };
                received = Math.max(received, transaction == Integer.MAX_VALUE ? received : transaction);
                queue.drain(transaction, this);
            }
        }

        void enqueue(Random random, int base) {
            int transaction = switch (random.nextInt(25)) {
                case 0 -> Integer.MAX_VALUE;
                case 1 -> Integer.MAX_VALUE - 1;
                case 2 -> Integer.MIN_VALUE;
                case 3 -> base + 20 + random.nextInt(40);
                case 4, 5, 6 -> base - random.nextInt(6);
                default -> base + random.nextInt(4);
            };
            int id = nextId++;
            if (random.nextInt(3) == 0) {
                queue.addNext(transaction, task(id), () -> log.add(-id - 1));
            } else {
                queue.add(transaction, task(id));
            }
        }

        private Runnable task(int id) {
            return () -> {
                log.add(id);
                Random random = new Random(seed * 1_000_003L + id);
                int roll = random.nextInt(100);
                if (roll < 2) throw new IllegalStateException("abort " + id);
                if (roll < 22) {
                    int count = 1 + random.nextInt(3);
                    for (int i = 0; i < count; i++) enqueue(random, received + random.nextInt(3) - 1);
                } else if (roll < 26 && depth < 3) {
                    depth++;
                    try {
                        queue.drain(received + random.nextInt(2), this);
                    } finally {
                        depth--;
                    }
                }
            };
        }
    }
}
