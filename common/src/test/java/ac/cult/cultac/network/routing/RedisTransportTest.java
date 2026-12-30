package ac.cult.cultac.network.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Jedis wiring against a fake RESP server; a real Redis is not exercised here. */
class RedisTransportTest {
    /** Connects and reads give up after 4 s, and closing drains for 200 ms. */
    private static final RedisTransport.Timings TIMINGS = new RedisTransport.Timings(4_000, 4_000, 10_000, 30_000, 200);

    private static final List<String> CHANNELS = List.of("cultac.0123abcd.p3", "cultac.0123abcd.all");

    private FakeRedisServer server;
    private RedisTransport subscriber;
    private RedisTransport publisher;
    private final BlockingQueue<String> received = new LinkedBlockingQueue<>();

    @BeforeAll
    static void logging() {
        OfflineCultTestBootstrap.installConfig();
    }

    @BeforeEach
    void setUp() throws Exception {
        server = new FakeRedisServer();
        String address = "127.0.0.1:" + server.port();
        subscriber = transport(address);
        publisher = transport(address);
    }

    @AfterEach
    void tearDown() throws Exception {
        subscriber.close();
        publisher.close();
        server.close();
    }

    private static RedisTransport transport(String address) {
        return transport(new NetworkSettings.Redis(address, "", "", false), TIMINGS);
    }

    private static RedisTransport transport(NetworkSettings.Redis redis, RedisTransport.Timings timings) {
        return new RedisTransport(redis, Redaction.of(List.of(redis.password())), timings);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("timed out");
            Thread.sleep(20);
        }
    }

    private void subscribed() throws InterruptedException {
        await(() -> CHANNELS.stream().allMatch(channel -> server.subscribers(channel) == 1));
    }

    @Test
    void aPublishReachesTheSubscriberOnItsChannel() throws Exception {
        subscriber.start(CHANNELS, (channel, text) -> received.add(channel + " " + text));
        subscribed();

        publisher.publish("cultac.0123abcd.p3", "sig.{\"v\":1}");
        publisher.publish("cultac.0123abcd.other", "not subscribed");
        publisher.publish("cultac.0123abcd.all", "é broadcast");

        assertEquals("cultac.0123abcd.p3 sig.{\"v\":1}", received.poll(10, TimeUnit.SECONDS));
        assertEquals("cultac.0123abcd.all é broadcast", received.poll(10, TimeUnit.SECONDS));
        assertNull(received.poll(200, TimeUnit.MILLISECONDS));
    }

    @Test
    void resubscribesAfterTheServerDropsTheConnection() throws Exception {
        subscriber.start(CHANNELS, (channel, text) -> received.add(text));
        subscribed();
        publisher.publish("cultac.0123abcd.p3", "before");
        assertEquals("before", received.poll(10, TimeUnit.SECONDS));

        server.dropClients();
        subscribed();
        publisher.publish("cultac.0123abcd.p3", "after");
        assertEquals("after", received.poll(10, TimeUnit.SECONDS));
    }

    @Test
    void theWatchdogPingsWhilePublishesBlock() throws Exception {
        RedisTransport watched = transport(
                new NetworkSettings.Redis("127.0.0.1:" + server.port(), "", "", false),
                new RedisTransport.Timings(4_000, 4_000, 50, 10_000, 200));
        try {
            watched.start(CHANNELS, (channel, text) -> received.add(text));
            subscribed();
            server.stalled = true;
            watched.publish("cultac.0123abcd.p3", "unanswered");
            await(() -> server.publishes() == 1);
            int before = server.pings();
            await(() -> server.pings() >= before + 5);
            assertEquals(1, server.publishes());
        } finally {
            watched.close();
        }
    }

    @Test
    void theAddressMustBeOneHostAndPort() {
        for (String bad : List.of("redis://cache:6379", "a:6379,b:6379", "", ":6379", "cache:0", "cache:x", "::1"))
            assertThrows(
                    IllegalArgumentException.class,
                    () -> transport(new NetworkSettings.Redis(bad, "", "", false), TIMINGS)
                            .close(),
                    bad);
        transport("cache").close();
        transport("[::1]:6380").close();
    }
}
