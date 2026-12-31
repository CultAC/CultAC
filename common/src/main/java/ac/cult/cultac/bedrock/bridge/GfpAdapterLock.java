package ac.cult.cultac.bedrock.bridge;

import ac.cult.cultac.utils.anticheat.LogUtil;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/** The adapter's lock. Tasks handed to it run under it in the order they came, after its holder and before the next. */
final class GfpAdapterLock {
    private static final long ABANDON_CHECK_MILLIS = 50L;

    private final ReentrantLock lock = new ReentrantLock();
    private final Queue<Runnable> handedOver = new ConcurrentLinkedQueue<>();

    void lock() {
        lock.lock();
        drainOrUnlock();
    }

    /** Waits for the lock only until {@code abandoned} holds. Returns whether this thread has it. */
    boolean lockUnless(BooleanSupplier abandoned) {
        boolean interrupted = false;
        boolean locked = lock.tryLock();
        while (!locked && !abandoned.getAsBoolean()) {
            try {
                locked = lock.tryLock(ABANDON_CHECK_MILLIS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
        if (locked) drainOrUnlock();
        return locked;
    }

    void unlock() {
        lock.unlock();
        runIfFree();
    }

    /** Runs the task under the lock and never waits for it: a thread that holds the lock runs the task for this one. */
    void handOver(Runnable task) {
        if (lock.isHeldByCurrentThread()) {
            task.run();
            return;
        }
        handedOver.add(task);
        runIfFree();
    }

    // Called after adding a task and after releasing the lock, so no task is left behind.
    private void runIfFree() {
        while (!lock.isHeldByCurrentThread() && !handedOver.isEmpty() && lock.tryLock()) {
            try {
                runHandedOver();
            } finally {
                lock.unlock();
            }
        }
    }

    // Callers enter the try that unlocks only after this.
    private void drainOrUnlock() {
        try {
            runHandedOver();
        } catch (Throwable failure) {
            lock.unlock();
            throw failure;
        }
    }

    private void runHandedOver() {
        if (lock.getHoldCount() != 1) return;
        Runnable task;
        while ((task = handedOver.poll()) != null) {
            try {
                task.run();
            } catch (Throwable failure) {
                LogUtil.error("Unable to send a Bedrock packet", failure);
            }
        }
    }
}
