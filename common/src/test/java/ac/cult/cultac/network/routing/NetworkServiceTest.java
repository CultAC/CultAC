package ac.cult.cultac.network.routing;

import static ac.cult.cultac.network.routing.TestNetworks.KEY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.network.NetworkPlayer;
import ac.cult.cultac.network.routing.NetworkPlatform.OnlinePlayer;
import ac.cult.cultac.network.routing.TestNetworks.Players;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import ac.cult.reload.api.HostContext;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class NetworkServiceTest {
    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    private final AtomicLong clock = new AtomicLong(1_793_140_000_000L);
    private final FakeBroker broker = new FakeBroker();
    private final TestNetworks networks = new TestNetworks(broker, clock);

    @BeforeAll
    static void logging() {
        OfflineCultTestBootstrap.installConfig();
    }

    private NetworkService service(String instance, Players players, HostContext host, byte[] key, boolean transport) {
        return builder(instance, players, host, transport ? broker.transport() : null)
                .key(key)
                .build();
    }

    private NetworkService service(String instance, Players players, HostContext host, MessageTransport transport) {
        return builder(instance, players, host, transport).build();
    }

    private TestNetworks.Builder builder(
            String instance, Players players, @Nullable HostContext host, @Nullable MessageTransport transport) {
        return networks.service(instance).platform(players).host(host).transport(transport);
    }

    private NetworkService started(String instance, Players players) {
        return networks.service(instance).platform(players).start();
    }

    private static HostContext host(Map<String, Object> shared, AtomicBoolean current) {
        return host(shared, current, UUID.randomUUID().toString());
    }

    private static HostContext host(Map<String, Object> shared, AtomicBoolean current, String generation) {
        return TestNetworks.host(shared, current::get, generation);
    }

    private List<JsonObject> rosterBodiesFrom(String instance) {
        List<JsonObject> bodies = new ArrayList<>();
        for (FakeBroker.Published message : broker.on(TestNetworks.channel(NetworkSettings.ALL))) {
            JsonObject envelope = JsonParser.parseString(
                            message.text().substring(message.text().indexOf('.') + 1))
                    .getAsJsonObject();
            if (envelope.get("from").getAsString().equals(instance)
                    && envelope.get("type").getAsString().equals("roster"))
                bodies.add(envelope.getAsJsonObject("body"));
        }
        return bodies;
    }

    @Test
    void localPlayersWinOverAStaleRemoteEntry() {
        Players here = new Players();
        NetworkService a = started("p3", here);
        started("p7", new Players().with(ALICE, "Alice", "lobby"));
        here.with(ALICE, "Alice", null);

        assertEquals("p3", a.locate("ALICE").orElseThrow().instance());
        assertEquals(List.of(new NetworkPlayer(ALICE, "Alice", "p3", null)), List.copyOf(a.roster()));
    }

    @Test
    void locateMatchesAUuidOrANameInAnyCase() {
        NetworkService a = started("p3", new Players().with(BOB, "Bob", null));
        started("p7", new Players().with(ALICE, "Alice", "lobby"));

        assertEquals("p7", a.locate(ALICE.toString()).orElseThrow().instance());
        assertEquals("p7", a.locate("aLiCe").orElseThrow().instance());
        assertEquals("p3", a.locate(BOB.toString()).orElseThrow().instance());
        assertTrue(a.locate("Carol").isEmpty());
        assertTrue(a.locate(UUID.randomUUID().toString()).isEmpty());
    }

    @Test
    void aGenerationPausedAfterItsCurrentCheckCannotTakeTheGoodbyeFromTheOneThatReplacedIt() throws Exception {
        Map<String, Object> shared = new ConcurrentHashMap<>();
        AtomicBoolean olderCurrent = new AtomicBoolean(true);
        AtomicBoolean newerCurrent = new AtomicBoolean(false);
        AtomicBoolean pauseOlder = new AtomicBoolean();
        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        HostContext olderHost = TestNetworks.host(
                shared,
                () -> {
                    boolean current = olderCurrent.get();
                    if (pauseOlder.compareAndSet(true, false)) {
                        paused.countDown();
                        resume.await();
                    }
                    return current;
                },
                "g1");
        Players here = new Players().with(BOB, "Bob", "lobby");
        NetworkService older = service("p3", here, olderHost, KEY, true);
        older.start();
        NetworkService peer = started("p7", new Players());
        NetworkService newer = service("p3", here, host(shared, newerCurrent, "g2"), KEY, true);

        pauseOlder.set(true);
        Thread tick = new Thread(older::tick);
        tick.start();
        assertTrue(paused.await(10, TimeUnit.SECONDS));
        olderCurrent.set(false);
        newerCurrent.set(true);
        Thread promotion = new Thread(newer::start);
        promotion.start();
        await(() -> promotion.getState() == Thread.State.TERMINATED || promotion.getState() == Thread.State.BLOCKED);
        resume.countDown();
        tick.join(10_000);
        promotion.join(10_000);
        assertFalse(tick.isAlive());
        assertFalse(promotion.isAlive());

        newerCurrent.set(false);
        older.stop();
        assertTrue(peer.locate("Bob").isPresent());
        newer.stop();
        assertTrue(peer.locate("Bob").isEmpty());
        assertTrue(rosterBodiesFrom("p3").getLast().getAsJsonObject("servers").isEmpty());
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("timed out");
            Thread.sleep(20);
        }
    }

    /** One receiving thread that counts the messages handed to it. */
    private static final class Receiver extends ThreadPoolExecutor {
        final AtomicInteger queued = new AtomicInteger();

        Receiver() {
            super(1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
        }

        @Override
        public void execute(Runnable task) {
            queued.incrementAndGet();
            super.execute(task);
        }
    }

    /** One scheduler thread; the tasks scheduled on it at a fixed rate run each time {@link #fire} asks, and only then. */
    private static final class ManualScheduler extends ScheduledThreadPoolExecutor {
        private final List<Runnable> periodic = new CopyOnWriteArrayList<>();

        ManualScheduler() {
            super(1);
        }

        @Override
        public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay, long period, TimeUnit unit) {
            periodic.add(command);
            return schedule(() -> {}, 1, TimeUnit.DAYS);
        }

        /** Runs the fixed-rate tasks on the scheduler thread, in the order they were scheduled, and waits for them. */
        void fire() throws Exception {
            submit(() -> periodic.forEach(Runnable::run)).get(10, TimeUnit.SECONDS);
        }
    }

    private NetworkService withReceiver(
            String instance, @Nullable ScheduledExecutorService scheduler, Receiver receiver, LogThrottle drops) {
        return networks.service(instance)
                .scheduler(scheduler)
                .receiver(receiver)
                .drops(drops)
                .build();
    }

    @Test
    void aFullReceiveQueueDropsWarnsOnceAWindowAndTheScheduledRosterUpkeepKeepsRunning() throws Exception {
        Receiver receiver = new Receiver();
        ManualScheduler scheduler = new ManualScheduler();
        AtomicLong nanos = new AtomicLong();
        CountDownLatch release = new CountDownLatch(1);
        try (CapturedLog log = new CapturedLog(Level.WARNING, "Dropped a received network message")) {
            NetworkService a =
                    withReceiver("p3", scheduler, receiver, new LogThrottle(TimeUnit.MINUTES.toNanos(1), nanos::get));
            a.start();
            NetworkService b = started("p7", new Players().with(ALICE, "Alice", "lobby"));
            await(() -> a.locate("Alice").isPresent());
            a.on("probe", envelope -> {
                try {
                    release.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });

            for (int i = 0; i < NetworkService.MAX_QUEUED_MESSAGES + 5; i++) b.send("p3", "probe", new JsonObject());
            assertEquals(1, log.messages().size());
            nanos.addAndGet(TimeUnit.MINUTES.toNanos(1));
            b.send("p3", "probe", new JsonObject());
            assertEquals(2, log.messages().size());
            assertTrue(
                    log.messages().get(1).endsWith("(4 more since the last report)"),
                    log.messages().get(1));

            long late = RosterCache.EXPIRY_MILLIS + 1;
            clock.addAndGet(late);
            broker.published.clear();
            scheduler.fire();
            assertEquals(1, rosterBodiesFrom("p3").size());
            clock.addAndGet(-late);
            assertTrue(a.locate("Alice").isEmpty(), "an instance the upkeep forgot stays gone with the clock back");
        } finally {
            release.countDown();
            receiver.shutdownNow();
            scheduler.shutdownNow();
        }
    }

    @Test
    void reportsPastTheCapTurnIntoOneFullRoster() {
        NetworkService a = started("p3", new Players());
        Players here = new Players().with(ALICE, "Alice", "lobby");
        NetworkService b = started("p7", here);
        for (int i = 0; i <= NetworkService.MAX_PENDING_REPORTS; i++)
            b.playerChanged(new OnlinePlayer(new UUID(9, i), "P" + i, "lobby"));
        int published = rosterBodiesFrom("p7").size();

        b.sendDelta();

        assertEquals(published + 1, rosterBodiesFrom("p7").size());
        assertTrue(rosterBodiesFrom("p7").getLast().get("full").getAsBoolean());
        assertEquals(
                List.of("Alice"), a.roster().stream().map(NetworkPlayer::name).toList());
        b.sendDelta();
        assertEquals(published + 1, rosterBodiesFrom("p7").size());
    }

    @Test
    void aRosterThatStillDoesNotFitIsLoggedOnce() {
        Players crowded = new Players();
        for (int i = 0; i < 20_000; i++) crowded.with(new UUID(7, i), "Player" + i, "lobby");
        NetworkService a = started("p3", new Players());
        try (CapturedLog log = new CapturedLog(Level.WARNING, "Network roster not sent")) {
            NetworkService b = started("p7", crowded);
            b.tick();
            assertEquals(1, log.messages().size());
            assertTrue(
                    log.messages().getFirst().contains("20000 players"),
                    log.messages().getFirst());
            assertTrue(a.roster().isEmpty());
        }
    }

    @Test
    void aRosterThatFitsOnlyWithoutBrandsReachesThePeersWithoutThemAndIsLoggedOnce() {
        Players crowded = new Players();
        for (int i = 0; i < 8_000; i++) {
            String brand = ("client " + i + " ").repeat(16).substring(0, 64);
            crowded.with(new UUID(7, i), "Player" + i, "server" + i % 8, brand);
        }
        NetworkService a = started("p3", new Players());
        try (CapturedLog sent = new CapturedLog(Level.WARNING, "Network roster sent without client brands");
                CapturedLog dropped = new CapturedLog(Level.WARNING, "Network roster not sent")) {
            NetworkService b = started("p7", crowded);
            b.tick();
            assertEquals(8_000, a.roster().size());
            assertEquals("server3", a.locate("Player3").orElseThrow().server());
            assertTrue(a.roster().stream().allMatch(player -> player.brand() == null));
            assertFalse(rosterBodiesFrom("p7").getLast().has("brands"));
            assertEquals(1, sent.messages().size());
            assertTrue(
                    sent.messages().getFirst().contains("8000 players"),
                    sent.messages().getFirst());
            assertTrue(dropped.messages().isEmpty());
        }
    }

    /** An older and a newer, current generation of p3 sharing one host, and a peer p7 that heard the newer one. */
    private record Swapped(NetworkService older, NetworkService newer, NetworkService peer) {}

    private Swapped swapped(Players here) {
        Map<String, Object> shared = new HashMap<>();
        AtomicBoolean olderCurrent = new AtomicBoolean(true);
        AtomicBoolean newerCurrent = new AtomicBoolean(false);
        NetworkService older = service("p3", here, host(shared, olderCurrent, "g1"), KEY, true);
        older.start();
        NetworkService peer = started("p7", new Players());
        olderCurrent.set(false);
        newerCurrent.set(true);
        NetworkService newer = service("p3", here, host(shared, newerCurrent, "g2"), KEY, true);
        newer.start();
        return new Swapped(older, newer, peer);
    }

    @Test
    void theLaterOfTwoReportsForOnePlayerWinsWhicheverGenerationMadeThem() {
        Swapped swapped = swapped(new Players().with(BOB, "Bob", "lobby"));

        swapped.newer().playerChanged(new OnlinePlayer(BOB, "Bob", "survival"));
        swapped.older().playerChanged(new OnlinePlayer(BOB, "Bob", "hub"));
        swapped.newer().sendDelta();
        assertEquals("hub", swapped.peer().locate("Bob").orElseThrow().server());

        swapped.older().playerChanged(new OnlinePlayer(BOB, "Bob", "lobby"));
        swapped.newer().playerChanged(new OnlinePlayer(BOB, "Bob", "survival"));
        swapped.newer().sendDelta();
        assertEquals("survival", swapped.peer().locate("Bob").orElseThrow().server());
    }

    @Test
    void runRunsALocalPlayersCommandThroughTheCommandManagerAndForwardsARemoteOne() {
        List<String> ranHere = new ArrayList<>();
        List<String> ranThere = new ArrayList<>();
        NetworkService a = networks.service("p3")
                .platform(new Players().with(BOB, "Bob", null))
                .commands(commands(ranHere))
                .start();
        NetworkService b = networks.service("p7")
                .platform(new Players().with(ALICE, "Alice", "lobby"))
                .commands(commands(ranThere))
                .start();
        Sender sender = mock(Sender.class);
        when(sender.getUniqueId()).thenReturn(UUID.randomUUID());
        when(sender.getName()).thenReturn("Mod");

        assertTrue(
                a.run(sender, "cult profile Bob", a.locate("Bob").orElseThrow()).join());
        assertEquals(List.of("cult profile Bob"), ranHere);

        assertTrue(a.run(sender, "cult profile Alice", a.locate("Alice").orElseThrow())
                .join());
        assertEquals(List.of("cult profile Alice"), ranThere);
        verify(sender, never()).performCommand(anyString());
    }

    private static RemoteCommands.Commands commands(List<String> ran) {
        return new RemoteCommands.Commands() {
            @Override
            public CompletionStage<?> execute(Sender sender, String line) {
                ran.add(line);
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public Set<String> permissionNodes() {
                return Set.of();
            }
        };
    }
}
