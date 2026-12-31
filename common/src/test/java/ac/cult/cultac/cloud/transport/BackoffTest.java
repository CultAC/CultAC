package ac.cult.cultac.cloud.transport;

import static ac.cult.cultac.cloud.transport.ConnectionFixture.settings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.CloudSettings;
import ac.cult.cultac.cloud.transport.ConnectionFixture.Globals;
import ac.cult.cultac.cloud.transport.ConnectionFixture.Receiver;
import io.netty.handler.codec.http.HttpResponseStatus;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class BackoffTest {
    private static final long STABLE = TimeUnit.SECONDS.toNanos(30);

    private long now = Long.MAX_VALUE - TimeUnit.SECONDS.toNanos(30);

    private CloudConnection.Backoff backoff(double random, int restartSeconds) {
        return new CloudConnection.Backoff(
                Duration.ofSeconds(1),
                Duration.ofSeconds(30),
                Duration.ofSeconds(5),
                Duration.ofSeconds(restartSeconds),
                STABLE,
                Duration.ofSeconds(5),
                () -> random,
                () -> now);
    }

    /** The whole seconds of {@code count} waits, each waited out before the next connect fails. */
    private List<Long> failures(CloudConnection.Backoff backoff, int count) {
        List<Long> seconds = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Duration wait = backoff.failed();
            now += wait.toNanos();
            seconds.add(wait.toSeconds());
        }
        return seconds;
    }

    @Test
    void connectsThatNeverWorkedBackOffToTheLongestStep() {
        assertEquals(List.of(1L, 2L, 4L, 8L, 16L, 30L, 30L), failures(backoff(0, 180), 7));
    }

    @Test
    void afterAStableSocketTheStepsStayShortThenGrowAsBefore() {
        CloudConnection.Backoff backoff = backoff(0, 20);
        assertEquals(Duration.ZERO, backoff.closed(STABLE));
        assertEquals(List.of(1L, 2L, 4L, 5L, 5L, 5L, 10L, 20L, 30L, 30L), failures(backoff, 10));
    }

    @Test
    void theRandomPartCountsTowardsTheShortSteps() {
        CloudConnection.Backoff backoff = backoff(1, 20);
        assertEquals(Duration.ofSeconds(5), backoff.closed(STABLE));
        assertEquals(List.of(2L, 4L, 8L, 10L, 15L, 25L), failures(backoff, 6));
    }

    @Test
    void timeSpentConnectingCountsTowardsTheShortSteps() {
        CloudConnection.Backoff backoff = backoff(0, 20);
        backoff.closed(STABLE);
        assertEquals(List.of(1L, 2L, 4L, 5L), failures(backoff, 4));
        now += TimeUnit.SECONDS.toNanos(8);
        assertEquals(List.of(10L, 20L), failures(backoff, 2));
    }

    @Test
    void aSocketThatDoesNotStayOpenBacksOffWithoutShortSteps() {
        CloudConnection.Backoff backoff = backoff(0, 180);
        assertEquals(1, backoff.closed(STABLE - 1).toSeconds());
        assertEquals(List.of(2L, 4L, 8L, 16L, 30L), failures(backoff, 5));
    }

    @Test
    void aRefusedKeyEndsTheShortSteps() {
        CloudConnection.Backoff backoff = backoff(0, 180);
        backoff.closed(STABLE);
        assertEquals(List.of(1L, 2L, 4L, 5L), failures(backoff, 4));
        backoff.refused();
        assertEquals(List.of(10L, 20L, 30L, 30L), failures(backoff, 4));
    }

    @Test
    void theShortStepsComeBackOnlyAfterAnotherStableSocket() {
        CloudConnection.Backoff backoff = backoff(0, 20);
        backoff.closed(STABLE);
        failures(backoff, 9);
        assertEquals(30, backoff.closed(STABLE - 1).toSeconds());
        assertEquals(List.of(30L), failures(backoff, 1));
        assertEquals(Duration.ZERO, backoff.closed(STABLE));
        assertEquals(List.of(1L, 2L, 4L, 5L, 5L), failures(backoff, 5));
    }

    @Test
    void theWaitTheServiceAskedForIsTheLeast() {
        CloudConnection.Backoff backoff = backoff(0.5, 180);
        backoff.closed(STABLE);
        assertEquals(62_500, backoff.failed(Duration.ofSeconds(60)).toMillis());
        assertEquals(3_000, backoff.failed(Duration.ofSeconds(1)).toMillis());
    }

    @Test
    void retryAfterIsReadInSecondsAndBounded() {
        assertEquals(Duration.ofSeconds(5), retryAfter("5"));
        assertEquals(Duration.ofMinutes(10), retryAfter("86400"));
        assertEquals(Duration.ZERO, retryAfter("-1"));
        assertEquals(Duration.ZERO, retryAfter("Wed, 21 Oct 2015 07:28:00 GMT"));
        assertEquals(Duration.ZERO, CloudConnection.retryAfter(HttpHeaders.of(Map.of(), (name, value) -> true)));
    }

    @Test
    void aConnectAskedToComeBackLaterDoes() throws Exception {
        try (Globals globals = new Globals();
                Receiver receiver = new Receiver()) {
            receiver.connections.configure(settings(receiver.url(), "test-key", CloudSettings.PROTOCOLS));
            receiver.connections.forServer("proxy.a");
            long answered = System.nanoTime();
            receiver.answerConnect(HttpResponseStatus.SERVICE_UNAVAILABLE, new byte[0], "3");
            assertNotNull(receiver.connects.poll(15, TimeUnit.SECONDS), "tried again");
            long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - answered);
            assertTrue(waited >= 3_000, waited + " ms");
        }
    }

    private static Duration retryAfter(String value) {
        return CloudConnection.retryAfter(HttpHeaders.of(Map.of("Retry-After", List.of(value)), (name, any) -> true));
    }
}
