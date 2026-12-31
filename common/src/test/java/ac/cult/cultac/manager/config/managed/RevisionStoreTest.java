package ac.cult.cultac.manager.config.managed;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.FutureTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
class RevisionStoreTest {
    @TempDir
    Path folder;

    @AfterEach
    void stop() {
        TestRevisions.stop(folder);
    }

    /** What staff switch goes into what is tried in one step, so an attempt ends before that or after it. */
    @Test
    void anAttemptThatEndedDoesNotComeBackWithASwitchOfStaff() throws Exception {
        RevisionStore store = RevisionStore.at(folder);
        store.attempt(new Revision("a".repeat(64), 1, true, Map.of("observe-only", true)), key -> 1);
        FutureTask<Boolean> end = new FutureTask<>(store::withdraw);
        Thread ends = new Thread(end);
        synchronized (RevisionStore.LOCAL.get(folder.toAbsolutePath())) {
            ends.start();
            while (ends.isAlive() && ends.getState() != Thread.State.BLOCKED) Thread.onSpinWait();
            assertFalse(end.isDone(), "it ended while staff switched something");
            store.staffSet("observe-only", Long.MAX_VALUE);
        }
        assertTrue(end.get());
        assertFalse(store.withdraw());
    }
}
