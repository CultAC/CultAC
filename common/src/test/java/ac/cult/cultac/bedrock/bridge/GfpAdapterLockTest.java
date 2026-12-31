package ac.cult.cultac.bedrock.bridge;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import org.junit.Test;

public class GfpAdapterLockTest {
    @Test(timeout = 60_000L)
    public void everyTaskRunsOnceInItsThreadsOrder() throws Exception {
        final int tasks = 50_000;
        final int senders = 4;
        var lock = new GfpAdapterLock();
        // Guarded by the lock.
        var next = new int[senders];
        var outOfOrder = new int[1];
        var start = new CountDownLatch(1);
        var threads = new ArrayList<Thread>();
        for (int sender = 0; sender < senders; sender++) {
            int id = sender;
            threads.add(new Thread(() -> {
                await(start);
                for (int task = 0; task < tasks; task++) {
                    int expected = task;
                    lock.handOver(() -> {
                        if (next[id]++ != expected) outOfOrder[0]++;
                    });
                }
            }));
        }
        threads.add(new Thread(() -> {
            await(start);
            for (int round = 0; round < tasks; round++) {
                lock.lock();
                lock.unlock();
            }
        }));
        threads.forEach(Thread::start);
        start.countDown();
        for (var thread : threads) thread.join();

        // Without taking the lock: nothing may be left for a later holder.
        for (int sender = 0; sender < senders; sender++) assertEquals(tasks, next[sender]);
        assertEquals(0, outOfOrder[0]);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }
}
