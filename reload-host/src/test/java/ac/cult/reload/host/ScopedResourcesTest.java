package ac.cult.reload.host;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ScopedResourcesTest {
    @Test
    void ticketsAndCancelledQueuedWorkReleaseExactlyOnce() throws Exception {
        var scope = new ScopedResources();
        var ticket = scope.acquire();
        var count = new AtomicInteger();
        Runnable queued = scope.once(count::incrementAndGet);
        var closed = scope.close().toCompletableFuture();
        ((AutoCloseable) queued).close();
        queued.run();
        ticket.close();
        ticket.close();
        closed.get(60, TimeUnit.SECONDS);
        assertEquals(0, count.get());
        assertEquals(0, scope.inFlight());
    }

    @Test
    void closeCancelsRecurringCallbacksAndWaitsForAcceptedWork() throws Exception {
        var scope = new ScopedResources();
        var executions = new AtomicInteger();
        Runnable recurring = scope.guard(executions::incrementAndGet);
        Runnable queued = scope.once(executions::incrementAndGet);
        recurring.run();
        var closed = scope.close().toCompletableFuture();
        assertFalse(closed.isDone());
        recurring.run();
        queued.run();
        closed.get(60, TimeUnit.SECONDS);
        assertEquals(2, executions.get());
        queued.run();
        assertEquals(2, executions.get());
    }

    @Test
    void failedCleanupNeverReportsSafeUnload() {
        var scope = new ScopedResources();
        scope.track(this, () -> {
            throw new IllegalStateException("Cannot detach native registration");
        });
        assertThrows(
                CompletionException.class,
                () -> scope.close().toCompletableFuture().join());
    }
}
