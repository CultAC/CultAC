package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class SentRidingGraphTest {
    /**
     * A client that stops answering pings while entities keep being removed: every removal is a change whose proof it
     * has not answered, so none can be forgotten. Each new proof must not rescan the ones still owed.
     */
    @Test
    void proofsOwedByAStalledClientCostNoRescan() {
        SentRidingGraph graph = new SentRidingGraph(true);
        int removals = 100_000;
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
            for (int entity = 0; entity < removals; entity++) {
                graph.remove(entity);
                graph.provenAt(entity + 1, 0);
            }
        });
        for (int entity = 0; entity < removals; entity += 997) {
            assertTrue(graph.changeUnanswered(entity, entity), entity + " was forgotten before its proof");
            assertFalse(graph.changeUnanswered(entity, entity + 1), entity + " is still owed after its proof");
        }

        // The client answers them all, and with the next proof every answered change is forgotten.
        graph.provenAt(removals + 1, removals);
        for (int entity = 0; entity < removals; entity += 997) {
            assertFalse(graph.changeUnanswered(entity, removals), entity + " is owed after every proof was answered");
        }
    }

    /** A change sent again after its first proof is owed until its own proof, however far the first one is answered. */
    @Test
    void aChangeSentAgainIsOwedUntilItsOwnProof() {
        SentRidingGraph graph = new SentRidingGraph(true);
        graph.setPassengers(1, new int[] {2});
        graph.provenAt(10, 0);
        graph.setPassengers(1, new int[] {});
        for (int entity = 100; entity < 400; entity++) graph.remove(entity);
        graph.provenAt(20, 10);
        assertTrue(graph.changeUnanswered(2, 19), "the second change was forgotten with the first proof");
        assertFalse(graph.changeUnanswered(2, 20));

        graph.setPassengers(1, new int[] {2});
        assertTrue(graph.changeUnanswered(2, 20), "a change still unproven was forgotten");
        graph.provenAt(30, 25);
        assertTrue(graph.changeUnanswered(2, 29));
        assertFalse(graph.changeUnanswered(2, 30));
    }
}
