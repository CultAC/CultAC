package ac.cult.cultac.cloud.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.StampedConfig;
import ac.cult.cultac.cloud.CloudModule;
import ac.cult.cultac.cloud.Generation;
import ac.cult.cultac.manager.FlagServer;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.manager.config.TestConfigFiles;
import ac.cult.cultac.manager.config.managed.ConfigRules;
import ac.cult.cultac.manager.config.managed.FilesReport;
import ac.cult.cultac.manager.config.managed.ManagedConfig;
import ac.cult.cultac.manager.config.managed.Revision;
import ac.cult.cultac.manager.config.managed.RevisionStore;
import ac.cult.cultac.manager.config.managed.TestRevisions;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.grim.grimac.api.config.ConfigManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.function.ThrowingConsumer;
import org.junit.jupiter.api.io.TempDir;

/** One server between a real HTTP service and its own folder. */
@Timeout(120)
class CloudConfigTest {
    private static final String KEY = "intake-secret-123";
    private static final String FIRST = "a".repeat(64);
    private static final String SECOND = "b".repeat(64);
    private static final String NOTHING = "{\"pollSeconds\":5,\"enabled\":true,\"report\":false,\"config\":null}";

    private record Seen(String method, String uri, String authorization, String body) {}

    @TempDir
    Path folder;

    private HttpServer service;
    private final ExecutorService calls = Executors.newSingleThreadExecutor(task -> new Thread(task, "config-call"));
    private final List<Seen> seen = Collections.synchronizedList(new ArrayList<>());
    private volatile int pendingStatus = 200;
    private volatile String pending = NOTHING;
    private volatile int filesStatus = 200;
    private final Queue<Integer> resultStatuses = new ConcurrentLinkedQueue<>();
    private final Generation generation = new Generation();
    private final AtomicLong nanos = new AtomicLong();
    private final List<LogRecord> log = new CopyOnWriteArrayList<>();
    private final Handler logged = new Handler() {
        @Override
        public void publish(LogRecord line) {
            log.add(line);
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    };
    private Logger logger;
    private CloudConfig.Memory memory;
    private Server server;

    /** A server that reads its files anew on a reload, and runs them only when they load. */
    private class Server implements CloudConfig.Host {
        private volatile ConfigManager running;
        private int reloads;
        private int failures;
        private boolean current = true;
        /** What the server keeps as its switches are in force; null for what its files keep. */
        private @Nullable List<String> kept;

        private Map<String, Boolean> switched = Map.of();
        private Map<String, Boolean> staffSet = Map.of();

        /** Runs in the place of the next reload's own reading. */
        private Runnable instead;
        /** Runs once in the next reload, after it read the files. */
        private Runnable duringReload = () -> {};
        /** Runs once, after this many looks at the running config; the last of them still sees the one before. */
        private int looks;

        private Runnable afterLooks;

        @Override
        public ConfigManager running() {
            ConfigManager seen = running;
            if (looks > 0 && --looks == 0) afterLooks.run();
            return seen;
        }

        @Override
        public CompletableFuture<Boolean> reload() {
            reloads++;
            if (instead != null) {
                Runnable now = instead;
                instead = null;
                now.run();
                return CompletableFuture.completedFuture(true);
            }
            if (failures-- > 0) return CompletableFuture.completedFuture(false);
            try {
                ConfigManagerFileImpl next = TestConfigFiles.read(folder, "en");
                new BaseConfigManager().load(next);
                running = next;
                if (next.managed() != null) RevisionStore.at(folder).heard(next.serverFiles());
                Runnable during = duringReload;
                duringReload = () -> {};
                during.run();
                return CompletableFuture.completedFuture(true);
            } catch (RuntimeException unreadable) {
                return CompletableFuture.completedFuture(false);
            }
        }

        @Override
        public CompletableFuture<Boolean> putBack() {
            return reload();
        }

        @Override
        public List<String> kept(ManagedConfig config) {
            return kept == null ? config.kept() : kept;
        }

        @Override
        public Map<String, Boolean> switched() {
            return switched;
        }

        @Override
        public Map<String, Boolean> staffSet(ManagedConfig config) {
            return staffSet;
        }

        @Override
        public boolean current() {
            return current;
        }

        @Override
        public String build() {
            return "0.1.0-b631-stable-abc1234@0123456789ab";
        }

        private ConfigManagerFileImpl files() {
            return (ConfigManagerFileImpl) running;
        }
    }

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @BeforeEach
    void start() throws IOException {
        service = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        service.createContext("/", this::answer);
        service.start();
        TestConfigFiles.read(folder, "en");
        edit("config.yml", "  url: \"\"\n  api-key: \"\"", "  url: \"" + base() + "\"\n  api-key: \"" + KEY + "\"");
        startServer();
        // A logger nobody refers to is collected with its handlers.
        logger = LogUtil.getLogger();
        logger.addHandler(logged);
    }

    @AfterEach
    void stop() {
        logger.removeHandler(logged);
        generation.next();
        service.stop(0);
        calls.shutdownNow();
        TestRevisions.stop(folder);
    }

    /** Starts the server's process again: nothing but its folder is left of the last one. */
    private void startServer() {
        TestRevisions.stop(folder);
        memory = new CloudConfig.Memory(nanos::get);
        server = new Server();
        assertTrue(server.reload().join());
        server.reloads = 0;
    }

    private void edit(String file, String from, String to) throws IOException {
        Path path = folder.resolve(file);
        String text = Files.readString(path).replace("\r\n", "\n");
        assertTrue(text.contains(from), from);
        Files.writeString(path, text.replace(from, to));
    }

    private void answer(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String uri = exchange.getRequestURI().toString();
        seen.add(new Seen(
                exchange.getRequestMethod(), uri, exchange.getRequestHeaders().getFirst("Authorization"), body));
        int status;
        String answer = "{}";
        if (uri.startsWith("/api/v1/config/pending")) {
            status = pendingStatus;
            answer = pending;
        } else if (uri.equals("/api/v1/config/files")) {
            status = filesStatus;
        } else {
            Integer result = resultStatuses.poll();
            status = result == null ? 200 : result;
        }
        byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private String base() {
        return "http://127.0.0.1:" + service.getAddress().getPort();
    }

    private static String push(String id, int number, Map<String, Object> values) {
        return push(id, number, true, values);
    }

    private static String push(String id, int number, boolean files, Map<String, Object> values) {
        return "{\"pollSeconds\":5,\"enabled\":true,\"report\":false,\"config\":" + TestRevisions.config(id, number, files, values)
                + "}";
    }

    /** One round of the poller a reload starts. */
    private long poll() throws Exception {
        return poll(calls);
    }

    /** {@link #poll()} whose question goes out, and is answered, on {@code executor}. */
    private long poll(Executor executor) throws Exception {
        CloudConfig poller = new CloudConfig(
                base(),
                KEY,
                "arena-1",
                "backend",
                HttpClient.newHttpClient(),
                executor,
                seconds -> CompletableFuture.delayedExecutor(seconds * 10, TimeUnit.MILLISECONDS),
                server,
                RevisionStore.at(folder),
                generation,
                memory);
        return poller.pollOnce().get(20, TimeUnit.SECONDS);
    }

    private List<Seen> posts(String route) {
        synchronized (seen) {
            return seen.stream()
                    .filter(call -> call.method().equals("POST") && call.uri().endsWith(route))
                    .toList();
        }
    }

    private Seen lastGet() {
        synchronized (seen) {
            return seen.stream()
                    .filter(call -> call.method().equals("GET"))
                    .toList()
                    .getLast();
        }
    }

    /**
     * The results reported once there are {@code count}, as they arrived. Each goes out in a request of its own, so a test
     * that asks for the last one waits for the one before it first.
     */
    private List<JsonObject> results(int count) throws InterruptedException {
        await(() -> posts("/result").size() >= count);
        assertEquals(count, posts("/result").size());
        return posts("/result").stream().map(CloudConfigTest::json).toList();
    }

    private static JsonObject json(Seen post) {
        return JsonParser.parseString(post.body()).getAsJsonObject();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, "timed out");
            Thread.sleep(5);
        }
    }

    private String prefix() {
        return server.running().getStringElse("prefix", "");
    }

    private Path saved() {
        return folder.resolve(RevisionStore.FILE);
    }

    /** What the console shows about the website's config since it was last asked for. */
    private List<String> lines() {
        List<String> lines = log.stream()
                .filter(line -> line.getLevel().intValue() >= Level.INFO.intValue())
                .map(LogRecord::getMessage)
                .filter(line -> line.contains("Cloud config"))
                .toList();
        log.clear();
        return lines;
    }

    // ---------------------------------------------------------------- nothing set

    @Test
    void aServerNobodySetAnythingForAsksAndChangesNothing() throws Exception {
        String config = Files.readString(folder.resolve("config.yml"));
        ConfigManager running = server.running();

        assertEquals(5, poll());

        assertEquals(
                "/api/v1/config/pending?server=arena-1&tier=backend&build=631&rules="
                        + ConfigRules.get().sha() + "&commands=*&have=&files=",
                lastGet().uri());
        assertEquals("Bearer " + KEY, lastGet().authorization());
        assertEquals(1, seen.size());
        pendingStatus = 404;
        assertEquals(600, poll());
        for (int status : new int[] {500, 503, 401, 302}) {
            pendingStatus = status;
            assertEquals(5, poll());
        }
        pendingStatus = 200;
        for (String broken : List.of("", "nonsense", "[]", "[".repeat(100_000), "{\"config\":{\"revision\":5}}")) {
            pending = broken;
            assertEquals(5, poll());
        }
        assertEquals(0, server.reloads);
        assertEquals(running, server.running());
        assertNull(server.files().managed());
        assertEquals(config, Files.readString(folder.resolve("config.yml")));
        assertFalse(Files.exists(saved()));
        assertEquals(List.of(), lines(), "a server without a config of the website says nothing about it");
        assertEquals(0, posts("/result").size());
    }

    @Test
    void aConfigWithoutAValueIsTakenWithoutAReloadASaveOrAWord() throws Exception {
        ConfigManager running = server.running();
        pending = push(FIRST, 1, Map.of());
        for (int i = 0; i < 3; i++) poll();
        JsonObject result = results(1).getLast();
        assertEquals("applied", result.get("state").getAsString());
        assertEquals("[]", result.get("kept").toString());
        assertTrue(lastGet().uri().contains("&have=" + FIRST + "&"), lastGet().uri());

        pending = "{\"pollSeconds\":5,\"enabled\":true,\"config\":{\"revision\":\"" + FIRST + "\",\"number\":2,\"base\":\"files\"}}";
        poll();
        result = results(2).getLast();
        assertEquals("applied", result.get("state").getAsString());
        assertEquals(2, result.get("number").getAsInt());

        assertEquals(0, server.reloads);
        assertEquals(running, server.running());
        assertNull(server.files().managed());
        assertFalse(Files.exists(saved()));
        pendingStatus = 500;
        poll();
        assertEquals(List.of(), lines(), "a server without a config of the website says nothing about it");
        pendingStatus = 200;
        pending = NOTHING;
        poll();
        poll();
        assertTrue(lastGet().uri().contains("&have=&"), lastGet().uri());
        assertEquals(0, server.reloads);
    }

    @Test
    void aConfigWithoutAValueSaysWhatTheServerKeepsForItself() throws Exception {
        edit("config.yml", "  remote-config-keep: []", "  remote-config-keep: [\"punishments\"]");
        assertTrue(server.reload().join());
        pending = push(FIRST, 1, Map.of());
        poll();
        assertEquals("[\"punishments\"]", results(1).getLast().get("kept").toString());
    }

    @Test
    void theServiceChoosesHowOftenItIsAskedWithinLimits() throws Exception {
        pending = "{\"pollSeconds\":30}";
        assertEquals(30, poll());
        pending = "{\"pollSeconds\":1}";
        assertEquals(5, poll());
        pending = "{\"pollSeconds\":86400}";
        assertEquals(60, poll());
        pending = "{\"pollSeconds\":\"soon\"}";
        assertEquals(5, poll());
    }

    // ---------------------------------------------------------------- a revision

    @Test
    void aRevisionIsReloadedReadBackSavedAndReported() throws Exception {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("Reach.threshold", 0.05);
        values.put("prefix", "pushed");
        values.put("on:FreecamA", false);
        values.put("al:NextYear", 5);
        values.put("client-mod-probe", true);
        values.put("command-aliases", List.of("acme"));
        values.put("update.build", "631");
        pending = push(FIRST, 7, values);
        String config = Files.readString(folder.resolve("config.yml"));

        assertEquals(5, poll());

        assertEquals(1, server.reloads);
        assertEquals("pushed", prefix());
        assertEquals(0.05, server.running().getDoubleElse("Reach.threshold", 1));
        assertEquals(
                List.of("cult.badpackets.repeated_position"),
                server.running().getStringListElse("checks-off", List.of()));
        assertEquals(config, Files.readString(folder.resolve("config.yml")));
        JsonObject result = results(1).getFirst();
        assertEquals(
                "/api/v1/config/" + FIRST + "/result",
                posts("/result").getFirst().uri());
        assertTrue(result.remove("tookMillis").getAsLong() >= 0);
        assertEquals(JsonParser.parseString("""
            {"server":"arena-1","state":"applied","number":7,"build":"631","reasons":{},
             "skipped":["al:NextYear","client-mod-probe","update.build"],
             "waiting":{"command-aliases":"restart"},"kept":[]}\
            """), result);
        assertEquals(FIRST, TestRevisions.saved(Files.readString(saved())).id());
        assertEquals(1, lines().size());

        pending = "{\"pollSeconds\":5,\"enabled\":true,\"config\":{\"revision\":\"" + FIRST + "\",\"number\":7,\"base\":\"files\"}}";
        poll();
        poll();
        assertTrue(lastGet().uri().contains("&have=" + FIRST + "&"));
        assertEquals(1, server.reloads);
        assertEquals(1, posts("/result").size());
        assertEquals(List.of(), lines());

        // The same values as another version, such as an undo of an undo, change nothing but the number.
        pending = "{\"pollSeconds\":5,\"enabled\":true,\"config\":{\"revision\":\"" + FIRST + "\",\"number\":9,\"base\":\"files\"}}";
        poll();
        assertEquals(9, results(2).getLast().get("number").getAsInt());
        assertEquals(9, TestRevisions.saved(Files.readString(saved())).number());
        assertEquals(1, server.reloads);

        // What waited for a start is in force after one.
        startServer();
        assertEquals("pushed", prefix());
        poll();
        assertEquals(new JsonObject(), results(3).getLast().getAsJsonObject("waiting"));
    }

    @Test
    void aRevisionWithOneValueThatIsNotAllowedChangesNothingAndIsNotTriedAgain() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        results(1);
        Map<String, Object> bad = new LinkedHashMap<>(Map.of("prefix", "second", "al:Timer", -1));
        pending = push(SECOND, 2, bad);
        poll();
        poll();
        assertEquals(1, server.reloads);
        assertEquals("first", prefix());
        JsonObject result = results(2).getLast();
        assertEquals("refused", result.get("state").getAsString());
        assertEquals(
                "{\"al:Timer\":\"Use at least 0.\"}",
                result.getAsJsonObject("reasons").toString());
        assertTrue(lastGet().uri().contains("&have=" + FIRST + "&"));

        // Staff who changed their files may ask for another try.
        assertTrue(server.reload().join());
        memory = new CloudConfig.Memory(nanos::get);
        poll();
        assertEquals(3, results(3).size());

        // The service goes on with what this server runs, and then with something it can.
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        pending = push(SECOND, 3, Map.of("prefix", "third"));
        poll();
        assertEquals("third", prefix());
    }

    @Test
    void aResultHoldsOnlyAsManyReasonsAsTheServiceTakes() throws Exception {
        Map<String, Object> bad = new LinkedHashMap<>();
        for (String key : ConfigRules.get().settings()) bad.put(key, List.of(Map.of("no", "x".repeat(5000))));
        pending = push(FIRST, 1, bad);
        poll();
        JsonObject result = results(1).getFirst();
        assertEquals(50, result.getAsJsonObject("reasons").size());
        for (String key : result.getAsJsonObject("reasons").keySet())
            assertTrue(result.getAsJsonObject("reasons").get(key).getAsString().length() <= 200);
        Map<String, Object> unknown = new LinkedHashMap<>();
        for (int i = 0; i < 5000; i++) unknown.put("al:Next" + i, 1);
        pending = push(SECOND, 2, unknown);
        poll();
        result = results(2).getLast();
        assertEquals(500, result.getAsJsonArray("skipped").size());
        assertTrue(result.toString().length() < 64 << 10);
    }

    @Test
    void aReloadThatFailsLeavesWhatRanBefore() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        results(1);
        String saved = Files.readString(saved());
        pending = push(SECOND, 2, Map.of("prefix", "second"));
        server.failures = 1;
        poll();
        poll();
        assertEquals("first", prefix());
        assertEquals(saved, Files.readString(saved()));
        JsonObject result = results(2).getLast();
        assertEquals("rolled-back", result.get("state").getAsString());
        assertEquals(
                "{\"\":\"This server could not reload its config. Its console says why.\"}",
                result.getAsJsonObject("reasons").toString());
        assertTrue(server.reload().join());
        assertEquals("first", prefix());

        // Whoever reloads may have mended what went wrong.
        memory.configured();
        poll();
        assertEquals("second", prefix());
        assertEquals("applied", results(3).getLast().get("state").getAsString());
    }

    /** The loader says yes to a reload of a server that is still starting, and reads nothing. */
    @Test
    void aConfigThatComesWhileTheServerStartsIsTakenOnceItHasStarted() throws Exception {
        Runnable starting = () -> {};
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        for (int round = 1; round <= 2; round++) {
            server.instead = starting;
            assertEquals(5, poll());
            assertEquals(round, server.reloads);
            assertNull(server.files().managed());
            assertFalse(Files.exists(saved()));
        }
        assertEquals(List.of(), lines());

        poll();
        assertEquals("first", prefix());
        assertEquals("applied", results(1).getFirst().get("state").getAsString());
        assertEquals(FIRST, TestRevisions.saved(Files.readString(saved())).id());

        pending = NOTHING;
        server.instead = starting;
        poll();
        assertEquals("first", prefix());
        assertTrue(Files.exists(saved()));
        poll();
        assertEquals("&bCult &8»", prefix());
        assertFalse(Files.exists(saved()));
    }

    @Test
    void aServerWhoseStartNeverEndsSaysThatTheConfigFailed() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        for (int second = 0; second < 120; second += 5) {
            server.instead = () -> {};
            poll();
            nanos.addAndGet(TimeUnit.SECONDS.toNanos(5));
        }
        assertEquals(24, server.reloads);
        assertEquals(List.of(), posts("/result"));

        server.instead = () -> {};
        poll();
        JsonObject result = results(1).getFirst();
        assertEquals("rolled-back", result.get("state").getAsString());
        assertEquals("{\"\":\"The reload failed.\"}", result.getAsJsonObject("reasons").toString());
        assertFalse(Files.exists(saved()));
        poll();
        assertEquals(25, server.reloads, "not tried again before a new one comes");

        pending = push(SECOND, 2, Map.of("prefix", "second"));
        poll();
        assertEquals("second", prefix());
    }

    @Test
    void aValueThatDoesNotReadBackTakesTheRevisionBack() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        results(1);
        pending = push(SECOND, 2, Map.of("prefix", "second"));
        server.instead = () -> {
            ConfigManagerFileImpl next = TestConfigFiles.read(folder, "en");
            // Something of the running server answers another value than the one it was given.
            TestRevisions.put(next, "prefix", "another");
            server.running = next;
        };
        poll();
        assertEquals("first", prefix());
        JsonObject result = results(2).getLast();
        assertEquals("rolled-back", result.get("state").getAsString());
        assertEquals(
                "{\"prefix\":\"It read back another.\"}",
                result.getAsJsonObject("reasons").toString());
        assertEquals(FIRST, TestRevisions.saved(Files.readString(saved())).id());
    }

    @Test
    void theWebsiteSettingNothingAnyMoreLeavesTheFilesAlone() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        pending = NOTHING;
        server.failures = 1;
        poll();
        assertEquals("first", prefix(), "a return that fails is taken back");
        assertTrue(Files.exists(saved()));
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        pending = NOTHING;
        poll();
        assertEquals("&bCult &8»", prefix());
        assertNull(server.files().managed());
        assertFalse(Files.exists(saved()));
        startServer();
        assertEquals("&bCult &8»", prefix());
    }

    @Test
    void aConfigWithoutAValueTakesBackTheOneBefore() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        results(1);
        pending = push(SECOND, 2, Map.of());
        server.failures = 1;
        poll();
        assertEquals("rolled-back", results(2).getLast().get("state").getAsString());
        assertEquals("first", prefix(), "a return that fails is taken back");
        assertEquals(FIRST, TestRevisions.saved(Files.readString(saved())).id());

        pending = push(SECOND, 3, Map.of());
        poll();
        JsonObject result = results(3).getLast();
        assertEquals("applied", result.get("state").getAsString());
        assertEquals(3, result.get("number").getAsInt());
        assertEquals("&bCult &8»", prefix());
        assertNull(server.files().managed());
        assertFalse(Files.exists(saved()));
        poll();
        assertTrue(lastGet().uri().contains("&have=" + SECOND + "&"), lastGet().uri());

        startServer();
        poll();
        assertTrue(lastGet().uri().contains("&have=&"), lastGet().uri());
        results(4);
        assertEquals(0, server.reloads);
    }

    /** What a proxy says for a service that starts up, and a service that lost its mind. */
    @Test
    void onlyAWholeAnswerTakesAConfigAway() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        lines();
        for (String nonsense : List.of(
                "{}",
                "{\"message\":\"starting\"}",
                "{\"config\":null}",
                "{\"pollSeconds\":null,\"config\":null}",
                "{\"pollSeconds\":\"5\",\"report\":true,\"config\":null}",
                "{\"pollSeconds\":5,\"config\":\"oops\"}",
                "{\"pollSeconds\":5,\"config\":[]}",
                "{\"pollSeconds\":5,\"config\":false}")) {
            pending = nonsense;
            assertEquals(5, poll());
            assertEquals("first", prefix(), nonsense);
            assertEquals(FIRST, TestRevisions.saved(Files.readString(saved())).id(), nonsense);
        }
        assertEquals(1, server.reloads);
        assertEquals(0, posts("/files").size());
        List<String> lines = lines();
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.getFirst().contains("cannot be read"), lines.toString());

        pending = "{\"pollSeconds\":5}";
        poll();
        assertEquals("&bCult &8»", prefix());
        assertFalse(Files.exists(saved()));
    }

    // ---------------------------------------------------------------- starts and the cloud away

    @Test
    void aSaveIsReadOnceUntilItChanges() throws Exception {
        RevisionStore store = RevisionStore.at(folder);
        assertNull(store.runs());
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        Revision runs = store.runs();
        assertEquals(FIRST, runs.id());
        assertSame(runs, store.runs());
        pending = push(SECOND, 2, Map.of("prefix", "second"));
        poll();
        assertEquals(SECOND, store.runs().id());
    }

    @Test
    void aStartRunsTheSavedRevisionBeforeAnyAnswer() throws Exception {
        pending = push(FIRST, 1, false, Map.of("prefix", "first", "g:mine:on", true));
        poll();
        lines();
        pendingStatus = 500;
        startServer();
        assertEquals("first", prefix());
        assertEquals(1, server.files().managedPunishments().groups().size());
        poll();
        poll();
        assertEquals("first", prefix());
        assertEquals(1, server.files().managedPunishments().groups().size());
        List<String> lines = lines();
        assertEquals(2, lines.size(), lines.toString());
        assertTrue(lines.getFirst().contains("running version 1 from cloud-config.json"), lines.toString());
        assertTrue(lines.getLast().contains("HTTP 500"), lines.toString());

        // An outage of its own is news again, but never one line per poll.
        nanos.addAndGet(TimeUnit.MINUTES.toNanos(11));
        poll();
        assertEquals(List.of(), lines());
        pendingStatus = 200;
        poll();
        pendingStatus = 503;
        poll();
        poll();
        assertEquals(1, lines().size());
    }

    @Test
    void anUnreadableSaveRunsTheFilesWithoutTheirCommandsUntilTheServiceAnswers() throws Exception {
        Files.writeString(folder.resolve("punishments.yml"), """
            Punishments:
              Speed:
                checks: ["Timer"]
                commands: ["1:1 [alert]", "1:0 ban %player%"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        for (String damaged : List.of(
                "",
                "{",
                "{\"format\":1}",
                "{\"format\":2,\"revision\":\"" + FIRST + "\"}",
                "null",
                "\u0000".repeat(500))) {
            Files.writeString(saved(), damaged);
            startServer();
            var punishments = server.files().managedPunishments();
            assertTrue(punishments.files());
            assertEquals(Set.of(0), punishments.changed());
            assertEquals(List.of(), punishments.groups());
            assertEquals("&bCult &8»", prefix());
            assertEquals(1, lines().size(), damaged);
            pendingStatus = 500;
            poll();
            assertEquals(Set.of(0), server.files().managedPunishments().changed());
            pendingStatus = 200;
            pending = NOTHING;
            poll();
            assertNull(server.files().managed(), "the files decide once the service says so");
            assertFalse(Files.exists(saved()));
            Files.writeString(saved(), damaged);
            startServer();
            pending = push(FIRST, 1, Map.of("prefix", "first"));
            poll();
            assertTrue(lastGet().uri().contains("&have=&"));
            assertEquals("first", prefix());
            assertNull(server.files().managedPunishments());
            lines();
        }
    }

    @Test
    void whatASaveThatAStopCutOffLeavesBehindIsDropped() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        Path leftover = folder.resolve(".cloud-config-123.tmp");
        Files.writeString(leftover, "{\"form");
        startServer();
        assertEquals("first", prefix());
        assertFalse(Files.exists(leftover));
    }

    @Test
    void aSaveThatFailsIsSaidAndTheRevisionRuns() throws Exception {
        // A folder in its place that is not empty cannot be replaced.
        Files.createDirectories(saved().resolve("full"));
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        assertEquals("first", prefix());
        assertEquals("applied", results(1).getFirst().get("state").getAsString());
        assertTrue(lines().stream().anyMatch(line -> line.contains("cannot save")));
        try (var left = Files.list(folder)) {
            assertEquals(
                    0, left.filter(file -> file.toString().endsWith(".tmp")).count());
        }
    }

    @Test
    void turnedOffTheServerRunsItsOwnFilesFromTheNextReloadOnAndKeepsNothingOfTheWebsite() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first", "observe-only", true));
        poll();
        edit("config.yml", "  remote-config: true", "  remote-config: false");
        assertEquals("first", prefix());
        assertTrue(Files.exists(saved()));

        lines();
        assertTrue(server.reload().join());
        assertEquals("&bCult &8»", prefix());
        assertNull(server.files().managed());
        assertFalse(CloudModule.manages(server.running()));
        assertFalse(Files.exists(saved()));
        assertNull(RevisionStore.at(folder).runs());
        assertFalse(RevisionStore.at(folder).sets("observe-only"));
        assertEquals(1, lines().stream().filter(line -> line.contains("own files")).count());
        assertTrue(server.reload().join());
        assertEquals(List.of(), lines());
        startServer();
        assertEquals("&bCult &8»", prefix());

        edit("config.yml", "  remote-config: false", "  remote-config: true");
        assertTrue(server.reload().join());
        assertEquals("&bCult &8»", prefix(), "its own files decide until the service answers");
        memory.forget();
        poll();
        assertTrue(lastGet().uri().endsWith("&have=&files="), lastGet().uri());
        assertEquals("first", prefix());
        assertTrue(CloudModule.manages(server.running()));
    }

    @Test
    void aLoadWithTheSwitchOffDropsWhatAnAttemptTries() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        server.duringReload = () -> {
            try {
                edit("config.yml", "  remote-config: true", "  remote-config: false");
            } catch (IOException impossible) {
                throw new IllegalStateException(impossible);
            }
            TestConfigFiles.read(folder, "en");
        };
        poll();
        assertTrue(server.reload().join());
        assertEquals("&bCult &8»", prefix());
        assertFalse(Files.exists(saved()));
        assertNull(RevisionStore.at(folder).runs());
    }

    @Test
    void aReloadForARevisionThatFindsTheSwitchOffTellsNothingOfIt() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        results(1);
        pending = push(SECOND, 2, Map.of("prefix", "second"));
        edit("config.yml", "  remote-config: true", "  remote-config: false");
        int reloads = server.reloads;
        lines();
        poll();
        assertEquals(reloads + 1, server.reloads);
        assertEquals("&bCult &8»", prefix());
        assertFalse(Files.exists(saved()));
        assertEquals(1, posts("/result").size());
        assertEquals(1, lines().size());

        edit("config.yml", "  remote-config: false", "  remote-config: true");
        assertTrue(server.reload().join());
        memory.configured();
        poll();
        assertEquals("second", prefix());
        assertEquals("applied", results(2).getLast().get("state").getAsString());
    }

    @Test
    void aSwitchOffWhileARevisionIsTakenLeavesNothingOfItAndIsNoFailure() throws Throwable {
        String own = prefix();
        whileARevisionIsTaken(
                () -> {
                    turn("remote-config", false);
                    reloadByStaff();
                },
                when -> {
                    assertEquals(own, prefix(), when);
                    assertFalse(Files.exists(saved()), when);
                    assertNull(RevisionStore.at(folder).runs(), when);
                    turn("remote-config", true);
                    reloadByStaff();
                    assertEquals(own, prefix(), when + ", on again before the service answers");
                    poll();
                    assertEquals("second", prefix(), when + ", on again");
                });
    }

    @Test
    void aSwitchOffReadWhileARevisionIsTakenLeavesNothingOfItAndIsNoFailure() throws Throwable {
        String own = prefix();
        whileARevisionIsTaken(
                () -> {
                    turn("remote-config", false);
                    TestConfigFiles.read(folder, "en");
                },
                when -> {
                    assertFalse(Files.exists(saved()), when);
                    assertNull(RevisionStore.at(folder).runs(), when);
                    reloadByStaff();
                    assertEquals(own, prefix(), when);
                    turn("remote-config", true);
                    reloadByStaff();
                    assertEquals(own, prefix(), when + ", on again before the service answers");
                });
    }

    @Test
    void aSwitchOffAndOnAgainWhileARevisionIsTakenHasTheServerTakeItAfresh() throws Throwable {
        String own = prefix();
        whileARevisionIsTaken(
                () -> {
                    turn("remote-config", false);
                    reloadByStaff();
                    turn("remote-config", true);
                    reloadByStaff();
                },
                when -> {
                    assertEquals(own, prefix(), when);
                    assertFalse(Files.exists(saved()), when);
                    poll();
                    assertTrue(
                            lastGet().uri().contains("&have=&"),
                            when + ": " + lastGet().uri());
                    assertEquals("second", prefix(), when);
                });
    }

    @Test
    void anUploadTurnedOffWhileARevisionIsTakenKeepsOneForLaterAndIsNoFailure() throws Throwable {
        String own = prefix();
        whileARevisionIsTaken(
                () -> {
                    turn("enabled", false);
                    reloadByStaff();
                },
                when -> {
                    assertEquals(own, prefix(), when);
                    String kept = TestRevisions.saved(Files.readString(saved())).id();
                    turn("enabled", true);
                    reloadByStaff();
                    assertEquals(kept.equals(FIRST) ? "first" : "second", prefix(), when);
                    poll();
                    assertEquals("second", prefix(), when);
                });
    }

    @Test
    void aSwitchOffReadBetweenAQuestionAndItsAnswerIsNoFaultOfTheAnswer() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        results(1);
        // The service leaves the values out of what the server says it has.
        pending = pending.replace(",\"values\":{\"prefix\":\"first\"}", "");
        turn("remote-config", false);
        int reloads = server.reloads;
        lines();
        poll(task -> {
            TestConfigFiles.read(folder, "en");
            calls.execute(task);
        });
        assertEquals(1, lines().size(), "the switch is off");
        assertEquals(reloads, server.reloads);
        assertEquals(1, posts("/result").size());
    }

    @Test
    void aSwitchOffInFilesThatDoNotLoadIsNoFailureOfARevisionAndEndsItsTries() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        pending = push(SECOND, 2, Map.of("prefix", "second"));
        turn("remote-config", false);
        TestRevisions.write(folder.resolve("config.yml"), "check-name-version", 99);
        int reloads = server.reloads;
        poll();
        poll();
        assertEquals(reloads + 1, server.reloads);
        assertEquals("first", prefix(), "a reload that fails changes nothing that runs");
        assertFalse(Files.exists(saved()));
        results(1);
    }

    /**
     * Has a server that runs version 1 take version 2, again and again: {@code meanwhile} comes right after the reload,
     * then after the first look the apply takes at the running config, and so on. A version that was not kept by then is
     * not said to run. {@code then} sees how each one ended.
     */
    private void whileARevisionIsTaken(Executable meanwhile, ThrowingConsumer<String> then) throws Throwable {
        AtomicBoolean came = new AtomicBoolean(true);
        AtomicBoolean kept = new AtomicBoolean();
        int look = 0;
        for (; came.getAndSet(false); look++) {
            pending = push(FIRST, 1, Map.of("prefix", "first"));
            poll();
            assertEquals("first", prefix());
            pending = push(SECOND, 2, Map.of("prefix", "second"));
            int looks = look;
            server.afterLooks = () -> {
                came.set(true);
                kept.set(RevisionStore.at(folder).runs().id().equals(SECOND));
                assertDoesNotThrow(meanwhile);
            };
            server.duringReload = () -> {
                server.looks = looks;
                if (looks == 0) server.afterLooks.run();
            };
            lines();
            poll();
            server.looks = 0;
            if (!came.get()) continue;
            List<String> said = lines();
            assertTrue(said.stream().noneMatch(line -> line.contains("could not be applied")), said.toString());
            boolean runs = said.stream().anyMatch(line -> line.contains("running version 2"));
            assertTrue(kept.get() || !runs, "after look " + look);
            then.accept("after look " + look);
        }
        assertTrue(look > 2, "the apply looks at the running config");
        await(() -> json(posts("/result").getLast()).get("number").getAsInt() == 2);
        assertEquals(
                Set.of("applied"),
                posts("/result").stream()
                        .map(post -> json(post).get("state").getAsString())
                        .collect(Collectors.toSet()));
    }

    private void turn(String option, boolean on) throws IOException {
        String after = option.equals("enabled") ? "\n  url" : "";
        edit("config.yml", "  " + option + ": " + !on + after, "  " + option + ": " + on + after);
    }

    /** A reload staff ask for, with what its configure does here. */
    private void reloadByStaff() {
        assertTrue(server.reload().join());
        generation.next();
        memory.configured();
        if (!CloudModule.manages(server.running())) memory.forget();
    }

    @Test
    void aServerWhoseUploadIsOffRunsItsOwnFilesAndHasItsRevisionBackWithTheUpload() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        edit("config.yml", "  enabled: true\n  url", "  enabled: false\n  url");
        assertTrue(server.reload().join());
        assertEquals("&bCult &8»", prefix());
        assertFalse(CloudModule.manages(server.running()));
        edit("config.yml", "  enabled: false\n  url", "  enabled: true\n  url");
        assertTrue(server.reload().join());
        assertEquals("first", prefix());
    }

    @Test
    void theWebsiteNeverSetsTheSwitchNorWhatBelongsToIt() throws Exception {
        Map<String, Object> sent = new TreeMap<>(Map.of(
                "cloud.remote-config", false,
                "cloud.remote-config-commands", List.of("op"),
                "cloud.remote-config-keep", List.of("prefix")));
        pending = push(FIRST, 1, sent);
        poll();
        assertEquals(Map.of(), server.files().managed().settings());
        assertTrue(CloudModule.manages(server.running()));
        assertEquals(
                "[\"cloud.remote-config\",\"cloud.remote-config-commands\",\"cloud.remote-config-keep\"]",
                results(1).getFirst().getAsJsonArray("skipped").toString());
    }

    // ---------------------------------------------------------------- results

    @Test
    void onlyTheNewestResultIsOwedUntilTheServiceTakesIt() throws Exception {
        resultStatuses.addAll(List.of(503, 503));
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        await(() -> posts("/result").size() >= 3);
        Thread.sleep(300);
        assertEquals(3, posts("/result").size());
        assertTrue(posts("/result").stream().allMatch(post -> post.uri().contains(FIRST)));

        resultStatuses.add(400);
        pending = push(SECOND, 2, Map.of("prefix", "second"));
        poll();
        await(() -> posts("/result").size() >= 4);
        Thread.sleep(300);
        assertEquals(4, posts("/result").size(), "a result the service refuses is not sent again");
    }

    @Test
    void anAnswerToAPollerThatStoppedChangesNothing() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        CloudConfig old = new CloudConfig(
                base(),
                KEY,
                "arena-1",
                "backend",
                HttpClient.newHttpClient(),
                task -> {
                    // The configure of a reload comes between the question and its answer.
                    generation.next();
                    calls.execute(task);
                },
                seconds -> calls,
                server,
                RevisionStore.at(folder),
                generation,
                memory);
        old.pollOnce().get(20, TimeUnit.SECONDS);
        assertEquals("&bCult &8»", prefix());
        assertEquals(0, server.reloads);
    }

    @Test
    void anOlderGenerationOfThePluginNeitherAsksNorApplies() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        server.current = false;
        assertEquals(5, poll());
        assertEquals(0, seen.size());
        server.current = true;
        poll();
        assertEquals("first", prefix());
    }

    @Test
    void aServerWhoseConfigAnotherPluginSetsRefuses() throws Exception {
        server.running = StampedConfig.of(Map.of());
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        assertEquals("refused", results(1).getFirst().get("state").getAsString());
        assertEquals(0, server.reloads);
        assertEquals(0, posts("/files").size());
    }

    @Test
    void whatStaffDecideByCommandIsReportedWhileTheyDo() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first", "observe-only", true));
        poll();
        assertEquals("[]", results(1).getLast().get("kept").toString());
        server.kept = List.of("observe-only");
        poll();
        poll();
        assertEquals("[\"observe-only\"]", results(2).getLast().get("kept").toString());
        server.kept = null;
        poll();
        assertEquals("[]", results(3).getLast().get("kept").toString());
        assertEquals(1, server.reloads);
    }

    @Test
    void whatStaffSwitchHoldsUntilTheWebsiteSetsItToSomethingElse() throws Exception {
        pending = push(FIRST, 1, Map.of("prefix", "first", "observe-only", true, "on:Timer", false));
        poll();
        assertTrue(observes());
        assertEquals("[]", results(1).getLast().get("kept").toString());

        // As /cult observe off does it where config.yml says so already.
        RevisionStore.at(folder).staffSet("observe-only", Long.MAX_VALUE);
        assertTrue(server.reload().join());
        assertFalse(observes());
        poll();
        poll();
        assertEquals("[\"observe-only\"]", results(2).getLast().get("kept").toString());

        startServer();
        assertFalse(observes());
        pending = push(FIRST, 2, Map.of());
        poll();
        assertEquals("[\"observe-only\"]", results(3).getLast().get("kept").toString());
        pending = push(SECOND, 3, Map.of("prefix", "second", "observe-only", true, "on:Timer", false));
        poll();
        assertEquals("second", prefix());
        assertFalse(observes());
        assertEquals("[\"observe-only\"]", results(4).getLast().get("kept").toString());

        pending = push(FIRST, 4, Map.of("prefix", "first", "observe-only", false));
        poll();
        assertFalse(observes());
        assertEquals("[]", results(5).getLast().get("kept").toString());
        pending = push(SECOND, 5, Map.of("prefix", "second", "observe-only", true));
        poll();
        assertTrue(observes());
        assertEquals("[]", results(6).getLast().get("kept").toString());
    }

    @Test
    void whatStaffWriteIntoConfigYmlHoldsOverASaveThatDoesNotKnowOfThemToo() throws Exception {
        pending = push(FIRST, 1, Map.of("observe-only", true, "on:Timer", false));
        poll();
        JsonObject saved = JsonParser.parseString(Files.readString(saved())).getAsJsonObject();
        assertEquals(
                Set.of("observe-only", "on:Timer"),
                saved.getAsJsonObject("words").keySet());
        saved.remove("words");
        Files.writeString(saved(), saved.toString());
        startServer();
        assertTrue(observes());

        edit("config.yml", "observe-only: false", "observe-only: true");
        assertTrue(server.reload().join());
        assertTrue(observes());
        edit("config.yml", "observe-only: true", "observe-only: false");
        assertTrue(server.reload().join());
        assertFalse(observes());
        startServer();
        assertFalse(observes());
        assertEquals(List.of("observe-only"), server.files().managed().kept());
    }

    @Test
    void whatStaffSwitchWhileTheirServerTakesAConfigIsTheNewerWord() throws Exception {
        pending = push(FIRST, 1, Map.of("observe-only", true));
        server.duringReload = () -> RevisionStore.at(folder).staffSet("observe-only", Long.MAX_VALUE);
        poll();
        results(1);
        assertTrue(server.reload().join());
        assertFalse(observes());
        poll();
        assertEquals("[\"observe-only\"]", results(2).getLast().get("kept").toString());
    }

    @Test
    void aServerTheWebsiteMadeObserveOnlyIsUpdatedToPunishmentsOff() throws Exception {
        pending = push(FIRST, 1, Map.of("observe-only", true));
        poll();
        edit("config.yml", "config-version: 28", "config-version: 27");
        startServer();
        assertTrue(observes());
        assertTrue(server.running().getBooleanElse("pause-punishments", false));
        assertTrue(server.files().raised());
        assertTrue(Files.readString(folder.resolve("config.yml")).contains("\npause-punishments: true"));
        assertTrue(server.reload().join());
        assertFalse(server.files().raised());
    }

    private boolean observes() {
        return server.running().getBooleanElse("observe-only", false);
    }

    @Test
    void theSwitchesInForceAreThoseOfTheRunningServer() throws Exception {
        pending = push(FIRST, 1, Map.of("observe-only", true, "dormant", false, "on:Timer", false, "on:Post", true));
        poll();
        ManagedConfig managed = server.files().managed();
        CloudConfig.Host platform = new CloudConfig.PlatformHost();
        try (FlagServer ignored = new FlagServer(server.running())) {
            assertEquals(List.of(), platform.kept(managed));
            assertEquals(Map.of(), platform.staffSet(managed));
        }
        try (FlagServer ignored = new FlagServer(StampedConfig.of(Map.of("dormant", true)))) {
            assertEquals(Set.of("observe-only", "dormant", "on:Timer"), Set.copyOf(platform.kept(managed)));
            assertEquals(Map.of("observe-only", false, "dormant", true), platform.staffSet(managed));
        }
    }

    // ---------------------------------------------------------------- the files

    @Test
    void thePanelMustExplicitlyAllowReportsAndRevisionsAndCanSwitchBackWithoutARestart() throws Exception {
        String active = push(FIRST, 1, Map.of("prefix", "first")).replace("\"report\":false", "\"report\":true");
        pending = active.replace("\"enabled\":true,", "");
        poll();
        assertEquals(0, posts("/files").size());
        assertEquals(0, server.reloads);
        pending = active;
        poll();
        await(() -> posts("/files").size() == 1);
        assertEquals("first", prefix());

        pending = active.replace("\"enabled\":true", "\"enabled\":false");
        poll();
        assertEquals("&bCult &8»", prefix());
        assertFalse(Files.exists(saved()));
        assertEquals(1, posts("/files").size());
        pending = active;
        poll();
        assertEquals("first", prefix());
        assertEquals(3, server.reloads);
    }

    @Test
    void theFilesAreToldWhenTheServiceAsksAndWhenTheyChanged() throws Exception {
        poll();
        assertEquals(0, posts("/files").size());
        pending = "{\"pollSeconds\":5,\"enabled\":true,\"report\":true,\"config\":null}";
        poll();
        await(() -> posts("/files").size() == 1);
        FilesReport report = FilesReport.of(server.files().serverFiles());
        JsonObject told = json(posts("/files").getFirst());
        assertEquals(report.sha(), told.get("sha").getAsString());
        assertEquals("arena-1", told.get("server").getAsString());
        assertEquals("backend", told.get("tier").getAsString());
        assertEquals("631", told.get("build").getAsString());
        assertTrue(told.get("fresh").getAsBoolean());
        assertEquals(report.values().size(), told.getAsJsonObject("values").size());

        pending = push(FIRST, 1, Map.of("prefix", "first", "al:Timer", 3));
        await(() -> !filesOf(lastGetAfterPoll()).isEmpty());
        assertEquals(report.sha(), filesOf(lastGet().uri()));
        assertEquals(1, posts("/files").size(), "a config of the website changes nothing in the files");
        assertEquals("first", prefix());

        edit("messages.yml", "prefix: \"&bCult", "prefix: \"&cMine");
        assertTrue(server.reload().join());
        assertEquals("first", prefix());
        poll();
        await(() -> posts("/files").size() == 2);
        JsonObject values = json(posts("/files").getLast()).getAsJsonObject("values");
        assertEquals("&cMine &8»", values.get("prefix").getAsString());
        assertFalse(json(posts("/files").getLast()).get("fresh").getAsBoolean());

        filesStatus = 400;
        pending =
                "{\"pollSeconds\":5,\"enabled\":true,\"report\":true,\"config\":" + TestRevisions.config(FIRST, 1, true, Map.of()) + "}";
        poll();
        poll();
        await(() -> posts("/files").size() == 4);
        List<String> lines = lines();
        assertEquals(1, lines.stream().filter(line -> line.contains("HTTP 400")).count(), lines.toString());
    }

    @Test
    void aSwitchStaffSetInTheGameIsToldWithoutAReload() throws Exception {
        pending = "{\"pollSeconds\":5,\"enabled\":true,\"report\":true,\"config\":null}";
        poll();
        await(() -> posts("/files").size() == 1);
        JsonObject before = json(posts("/files").getFirst()).getAsJsonObject("values");
        assertFalse(before.get("pause-punishments").getAsBoolean());
        pending = "{\"pollSeconds\":5,\"enabled\":true,\"report\":false,\"config\":null}";
        server.switched = Map.of("pause-punishments", true);
        poll();
        await(() -> posts("/files").size() == 2);
        JsonObject after = json(posts("/files").getLast()).getAsJsonObject("values");
        assertTrue(after.get("pause-punishments").getAsBoolean());
        poll();
        assertEquals(2, posts("/files").size());
        assertEquals(0, server.reloads);
    }

    /** The service makes a switch that staff set in the game the network's: what staff set after that still stands. */
    @Test
    void aSwitchTheServiceTookFromStaffStaysTheirs() throws Exception {
        pending = push(FIRST, 1, Map.of("pause-punishments", true, "observe-only", true));
        poll();
        assertTrue(server.files().managed().switches().get("pause-punishments") > 0);
        server.staffSet = Map.of("pause-punishments", false);
        await(() -> {
            lastGetAfterPoll();
            return posts("/result").getLast().body().contains("\"switched\":{\"pause-punishments\":false}");
        });
        pending = push(SECOND, 2, Map.of("pause-punishments", false, "observe-only", false));
        poll();
        assertEquals(0, server.files().managed().switches().get("pause-punishments"));
        assertTrue(server.files().managed().switches().get("observe-only") > 0, "the website's word");
    }

    private String lastGetAfterPoll() {
        try {
            poll();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
        return lastGet().uri();
    }

    private static String filesOf(String uri) {
        return uri.substring(uri.indexOf("&files=") + "&files=".length());
    }

    @Test
    void filesTooLargeToTellAreSaidOnceAndChangeNothingElse() throws Exception {
        StringBuilder groups = new StringBuilder("Punishments:\n");
        for (int i = 0; i < 1100; i++)
            groups.append("  Group").append(i).append(":\n    checks: [Timer]\n    commands: ['9:0 kick %player%']\n");
        Files.writeString(
                folder.resolve("punishments.yml"),
                groups + "punishment-check-name-version: 5\ncult-config-version: 7\n");
        startServer();
        pending = "{\"pollSeconds\":5,\"enabled\":true,\"report\":true,\"config\":"
                + TestRevisions.config(FIRST, 1, true, Map.of("prefix", "first")) + "}";
        poll();
        poll();
        assertEquals("first", prefix());
        assertEquals(0, posts("/files").size());
        assertEquals(
                1, lines().stream().filter(line -> line.contains("too large")).count());
    }

    /** Every value that stays on the server, in what one server sends and logs on every road there is. */
    @Test
    void nothingThatStaysOnTheServerIsSentOrLogged() throws Exception {
        String marker = "s3cret-marker-7f1c";
        Set<String> marked = TestRevisions.mark(folder, marker, Set.of("cloud.url", "cloud.api-key", "cloud.enabled", "cloud.remote-config"));
        assertTrue(marked.size() > 100, marked.size() + " keys");
        startServer();
        lines();
        for (String answer : List.of(
                "{\"pollSeconds\":5,\"enabled\":true,\"report\":true,\"config\":null}",
                push(FIRST, 1, Map.of("prefix", "first", "g:mine:on", true)),
                push(SECOND, 2, Map.of("webhook", "x", "bridge.secret", "y", "al:Timer", -1)),
                push(SECOND, 3, false, Map.of("prefix", "second", "no.such.key", 1)))) {
            pending = answer;
            server.failures = answer.contains("second") ? 1 : 0;
            poll();
        }
        await(() -> posts("/files").size() == 1);
        results(3);
        startServer();
        pendingStatus = 500;
        poll();
        synchronized (seen) {
            for (Seen call : seen) {
                assertFalse(call.uri().contains(marker) || call.body().contains(marker), call.toString());
                assertFalse(call.uri().contains(KEY) || call.body().contains(KEY), call.toString());
            }
        }
        assertTrue(log.size() >= 5, log.size() + " lines");
        for (LogRecord line : log)
            assertFalse(line.getMessage().contains(marker) || line.getMessage().contains(KEY), line.getMessage());
        assertFalse(Files.readString(saved()).contains(marker));
    }

    @Test
    void aVersionIsNamedByItsNumberOrByItsText() {
        assertEquals("631", CloudConfig.build("0.1.0-b631-stable-abc1234@0123456789ab"));
        assertEquals("0.1.0-dev-abc1234", CloudConfig.build("0.1.0-dev-abc1234@0123456789ab"));
        assertEquals("0.1.0-feat-abc1234+no_relocate", CloudConfig.build("0.1.0-feat-abc1234+no_relocate"));
        assertEquals("", CloudConfig.build("@@"));
    }

    @Test
    void aSwitchOffThatFailsToReloadIsTriedAgain() throws Exception {
        String own = prefix();
        pending = push(FIRST, 1, Map.of("prefix", "first"));
        poll();
        assertNotEquals(own, prefix());
        pending = "{\"pollSeconds\":5,\"enabled\":false,\"report\":false,\"config\":null}";
        server.failures = 1;
        poll();
        poll();
        assertNotEquals(own, prefix());
        nanos.addAndGet(CloudConfig.RETURN_NANOS);
        poll();
        assertEquals(own, prefix());
    }

    @Test
    void anOptionThatSaysNeitherYesNorNoKeepsTheServerOnItsOwnFiles() throws Exception {
        assertTrue(CloudModule.remoteConfig(TestConfigFiles.read(folder, "en")));
        edit("config.yml", "  remote-config: true", "  remote-config: disabled");
        assertFalse(CloudModule.remoteConfig(TestConfigFiles.read(folder, "en")));
        edit("config.yml", "  remote-config: disabled\n", "");
        assertTrue(CloudModule.remoteConfig(TestConfigFiles.read(folder, "en")));
    }

    @Test
    void aRefusalTheServiceDidNotTakeIsToldAgainOnceSwitchedBackOn() throws Exception {
        String bad = push(FIRST, 1, Map.of("al:Timer", -1));
        resultStatuses.add(409);
        pending = bad;
        poll();
        await(() -> posts("/result").size() == 1);
        pending = "{\"pollSeconds\":5,\"enabled\":false,\"report\":false,\"config\":null}";
        poll();
        pending = bad;
        poll();
        poll();
        await(() -> posts("/result").size() == 2);
    }
}
