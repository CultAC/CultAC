package ac.cult.cultac.cloud.flags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.CloudCause;
import ac.cult.cultac.checks.impl.cloud.CloudCombat;
import ac.cult.cultac.checks.impl.cloud.CloudExploitExperimental;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheckTest;
import ac.cult.cultac.cloud.CloudSettings;
import ac.cult.cultac.cloud.Generation;
import ac.cult.cultac.cloud.Pace;
import ac.cult.cultac.cloud.TestHttp;
import ac.cult.cultac.cloud.bans.BanRunner;
import ac.cult.cultac.cloud.bans.StaffBans;
import ac.cult.cultac.manager.FlagServer;
import ac.cult.cultac.manager.config.TestConfigFiles;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.CommandOutcome;
import ac.cult.cultac.player.CultPlayer;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.netty.channel.DefaultEventLoop;
import io.netty.channel.local.LocalChannel;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CloudFlagsTest {
    private static final String KEY = "intake-secret-123";
    private static final UUID PLAYER = UUID.fromString("6a1f3c2e-5b4d-4e8f-9a0b-1c2d3e4f5a6b");
    private static final UUID OTHER = UUID.fromString("7b2f3c2e-5b4d-4e8f-9a0b-1c2d3e4f5a6c");
    private static final String FLAG = "0f0e0d0c-0b0a-4908-8706-050403020100";
    private static final String SECOND = "1f0e0d0c-0b0a-4908-8706-050403020101";
    private static final String THIRD = "2f0e0d0c-0b0a-4908-8706-050403020102";

    private record Seen(String method, String uri, String authorization, String body, String alerts) {}

    private record Raised(UUID player, Class<? extends CloudFlagCheck> type) {}

    private HttpServer server;
    private final ExecutorService calls = Executors.newSingleThreadExecutor(task -> new Thread(task, "flag-call"));
    private final List<Seen> seen = Collections.synchronizedList(new ArrayList<>());
    private volatile JsonArray pending = new JsonArray();
    /** Whether the players of the pending flags came back somewhere before the claim. */
    private volatile boolean returned;

    private volatile int pendingStatus = 200;
    private volatile int claimStatus = 200;
    private final Queue<Integer> resultStatuses = new ConcurrentLinkedQueue<>();

    private final Set<UUID> online = ConcurrentHashMap.newKeySet();
    /** Players who leave between their claim and their flag. */
    private final Set<UUID> leaving = ConcurrentHashMap.newKeySet();
    /** Players who leave once their flag is queued on their packet thread. */
    private final Set<UUID> departing = ConcurrentHashMap.newKeySet();
    /** Players whose check takes no violation. */
    private final Set<UUID> refusing = ConcurrentHashMap.newKeySet();

    private final List<Raised> raised = Collections.synchronizedList(new ArrayList<>());
    private final Generation generation = new Generation();
    private final CloudFlags.Handled handled = new CloudFlags.Handled(CloudFlags.MAX_HANDLED);
    private final AtomicLong clock = new AtomicLong();
    private final Pace<UUID> pace = new Pace<>(3_600_000, CloudFlags.MAX_PER_PLAYER_HOUR, clock::get);

    // Create the test doubles before the accelerated packet-thread timeout starts.
    private final CloudFlagCheck accepted = mock(CloudFlagCheck.class);
    private final CloudFlagCheck refused = mock(CloudFlagCheck.class);

    private volatile Boolean punishes = true;
    private final CloudFlags.Host host = new CloudFlags.Host() {
        @Override
        public Boolean punishes() {
            return punishes;
        }

        @Override
        public boolean online(UUID player) {
            return online.contains(player);
        }

        @Override
        public boolean schedule(UUID player, Class<? extends CloudFlagCheck> type, Consumer<CloudFlagCheck> flag) {
            if (leaving.contains(player)) return false;
            raised.add(new Raised(player, type));
            if (departing.contains(player)) online.remove(player);
            flag.accept(refusing.contains(player) ? refused : accepted);
            return true;
        }

        @Override
        public CloudFlags.Subject subject(CloudFlags.Flag flag, Class<? extends CloudFlagCheck> type) {
            return online.contains(flag.player()) ? new Banned(flag) : null;
        }

        @Override
        public boolean left(UUID player) {
            return left != null;
        }

        @Override
        public CloudFlags.Away away(CloudFlags.Flag flag, Class<? extends CloudFlagCheck> type) {
            String quit = left;
            return quit == null
                    ? null
                    : new CloudFlags.Away(
                            new Banned(flag),
                            !refusing.contains(flag.player()),
                            quit.isEmpty() ? null : quit,
                            () -> quit.equals(left));
        }
    };

    /** Why a player who left here is not banned, empty when they are; null when nobody left. */
    private volatile @Nullable String left;

    /** What staff are told of each ban. */
    private final List<String> told = Collections.synchronizedList(new ArrayList<>());

    /** Where no flag carries a ban. */
    private abstract static class FlagHost implements CloudFlags.Host {
        @Override
        public Boolean punishes() {
            return true;
        }

        @Override
        public CloudFlags.Subject subject(CloudFlags.Flag flag, Class<? extends CloudFlagCheck> type) {
            throw new AssertionError("a flag without a ban");
        }
    }

    private class Banned implements CloudFlags.Subject {
        private final String about;

        Banned(CloudFlags.Flag flag) {
            about = flag.why().group();
        }

        @Override
        public String name() {
            return "Steve";
        }

        @Override
        public String fill(String template) {
            return template.replace("%player%", "Steve").replace("%check_name%", about);
        }

        @Override
        public void withheld(String why) {
            told.add("withheld " + about + ": " + why);
        }

        @Override
        public void banned(String command) {
            told.add("banned " + about + ": " + command);
        }

        @Override
        public void failed(String why) {
            told.add("failed " + about + ": " + why);
        }
    }

    /** The server's own ban command, null for none. */
    private volatile @Nullable String command;
    /** What it says, and what ran. */
    private volatile CommandOutcome says = new CommandOutcome(true, "command ran");

    private final List<String> ran = Collections.synchronizedList(new ArrayList<>());
    private final List<Runnable> stalled = Collections.synchronizedList(new ArrayList<>());
    private volatile boolean stalls;

    /** Whether a console takes the server's ban command now. */
    private volatile boolean reachable = true;

    private final StaffBans.Host console = new StaffBans.Host() {
        @Override
        public boolean reaches(String command, UUID player) {
            return reachable;
        }

        @Override
        public boolean online(UUID player) {
            return online.contains(player);
        }

        @Override
        public void schedule(Runnable task) {
            if (stalls) stalled.add(task);
            else task.run();
        }

        @Override
        public CompletableFuture<CommandOutcome> dispatch(String command, UUID player) {
            ran.add(command);
            return CompletableFuture.completedFuture(says);
        }
    };

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @BeforeEach
    void start() throws IOException {
        when(accepted.raise((List<String>) any())).thenReturn(true);
        when(accepted.applies(any())).thenReturn(true);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::answer);
        server.start();
    }

    @AfterEach
    void stop() {
        generation.next();
        CloudFlags.stop();
        server.stop(0);
        calls.shutdownNow();
    }

    private void answer(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String uri = exchange.getRequestURI().toString();
        seen.add(new Seen(
                exchange.getRequestMethod(),
                uri,
                exchange.getRequestHeaders().getFirst("Authorization"),
                body,
                exchange.getRequestHeaders().getFirst("X-CultAC-Experimental-Alerts")));
        int status;
        String reply;
        if (uri.startsWith("/api/v1/cloud-flags/pending")) {
            status = pendingStatus;
            JsonObject answer = new JsonObject();
            answer.addProperty("pollSeconds", 1);
            answer.add("flags", listed());
            reply = answer.toString();
        } else if (uri.contains("/claim?exact=1")) {
            status = claimStatus;
            reply = claim(uri).toString();
        } else {
            Integer result = resultStatuses.poll();
            status = result == null ? 200 : result;
            reply = "{}";
        }
        byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private CloudFlags flags(String serverId, CloudFlags.Host host) {
        return flags(serverId, host, false);
    }

    private CloudFlags flags(String serverId, CloudFlags.Host host, boolean managed) {
        return new CloudFlags(
                base(),
                KEY,
                serverId,
                TestHttp.CLIENT,
                calls,
                host,
                generation,
                handled,
                pace,
                CloudFlagsTest::soon,
                managed,
                command,
                new BanRunner(console, CloudFlagsTest::soon));
    }

    private static Executor soon(long seconds) {
        return CompletableFuture.delayedExecutor(seconds * 10, TimeUnit.MILLISECONDS);
    }

    private CloudFlags flags() {
        return flags("arena-1", host);
    }

    private static JsonObject flag(String id, UUID player, String flag) {
        JsonObject object = new JsonObject();
        object.addProperty("id", id);
        object.addProperty("player", player.toString());
        object.addProperty("flag", flag);
        return object;
    }

    /** The claim of the flag {@code uri} names, as the service answers it. */
    private JsonObject claim(String uri) {
        JsonObject answer = new JsonObject();
        answer.addProperty("leaseSeconds", 60);
        for (JsonElement listed : pending) {
            JsonObject flag = listed.getAsJsonObject();
            if (!uri.contains(flag.get("id").getAsString())) continue;
            JsonObject claimed = flag.deepCopy();
            if (returned) claimed.remove("away");
            answer.add("flag", claimed);
        }
        return answer;
    }

    /** The pending flags as the service lists them: a ban is told with the claim alone. */
    private JsonArray listed() {
        JsonArray listed = new JsonArray();
        for (JsonElement flag : pending) {
            JsonObject told = flag.getAsJsonObject().deepCopy();
            if (told.remove("ban") != null) told.addProperty("bans", true);
            listed.add(told);
        }
        return listed;
    }

    private static JsonObject awayBan() {
        JsonObject flag = ban();
        flag.addProperty("away", true);
        return flag;
    }

    private void pending(JsonObject... flags) {
        JsonArray array = new JsonArray();
        for (JsonObject flag : flags) array.add(flag);
        pending = array;
    }

    private List<Seen> posts() {
        synchronized (seen) {
            return seen.stream().filter(s -> s.method().equals("POST")).toList();
        }
    }

    private List<Seen> results() {
        return posts().stream().filter(s -> s.uri().endsWith("/result")).toList();
    }

    private long gets(String serverId) {
        synchronized (seen) {
            return seen.stream()
                    .filter(s ->
                            s.uri()
                                    .equals("/api/v1/cloud-flags/pending?server=" + serverId
                                            + "&exact=1&bans=none&punish=on"))
                    .count();
        }
    }

    private static void assertResult(Seen result, String id, boolean ok, String message) {
        assertEquals("/api/v1/cloud-flags/" + id + "/result", result.uri());
        JsonObject body = new JsonObject();
        body.addProperty("server", "arena-1");
        body.addProperty("ok", ok);
        body.addProperty("message", message);
        assertEquals(body, JsonParser.parseString(result.body()));
    }

    @Test
    void anOnlinePlayersFlagIsClaimedRaisedAndReported() throws Exception {
        online.add(PLAYER);
        pending(flag(FLAG, PLAYER, "CloudCombat"));

        assertEquals(CloudFlags.MIN_POLL_SECONDS, flags().pollOnce().get(60, TimeUnit.SECONDS));

        assertEquals(List.of(new Raised(PLAYER, CloudCombat.class)), raised);
        Seen get = seen.get(0);
        assertEquals("GET", get.method());
        assertEquals("/api/v1/cloud-flags/pending?server=arena-1&exact=1&bans=none&punish=on", get.uri());
        assertEquals("Bearer " + KEY, get.authorization());
        assertEquals("1", get.alerts());
        List<Seen> posts = posts();
        assertEquals(2, posts.size());
        assertEquals(
                "/api/v1/cloud-flags/" + FLAG + "/claim?exact=1&bans=none",
                posts.get(0).uri());
        assertEquals("Bearer " + KEY, posts.get(0).authorization());
        assertEquals("1", posts.get(0).alerts());
        assertEquals(
                JsonParser.parseString("{\"server\":\"arena-1\"}"),
                JsonParser.parseString(posts.get(0).body()));
        assertResult(posts.get(1), FLAG, true, "flagged");
    }

    @Test
    void aServerOfTheWebsitesConfigSaysSoWithEveryPollAndClaim() throws Exception {
        online.add(PLAYER);
        pending(flag(FLAG, PLAYER, "CloudCombat"));
        flags("arena-1", host, true).pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(
                "/api/v1/cloud-flags/pending?server=arena-1&exact=1&config=1&bans=none&punish=on",
                seen.get(0).uri());
        assertEquals(
                "/api/v1/cloud-flags/" + FLAG + "/claim?exact=1&config=1&bans=none",
                posts().get(0).uri());
        assertEquals(1, raised.size());
    }

    @Test
    void aFlagRaisesWithTheCategoriesTheServiceNames() throws Exception {
        JsonObject flag = flag(FLAG, PLAYER, "CloudCombatExperimental");
        flag.add("categories", JsonParser.parseString("[\"Triggerbot\", \"AimAssist\"]"));
        online.add(PLAYER);
        pending(flag);

        flags().pollOnce().get(60, TimeUnit.SECONDS);

        assertEquals(List.of("Triggerbot", "AimAssist"), accepted.categories());
    }

    @Test
    void aFlagWithoutUsableCategoriesStillReads() {
        JsonObject flag = flag(FLAG, PLAYER, "CloudCombatExperimental");
        assertEquals(List.of(), CloudFlags.flag(flag).categories());
        for (String unusable : new String[] {"null", "\"Triggerbot\"", "7", "{}", "[]", "[null, 7, {}, [], \"  \"]"}) {
            flag.add("categories", JsonParser.parseString(unusable));
            assertEquals(List.of(), CloudFlags.flag(flag).categories(), unusable);
        }
    }

    @Test
    void categoriesAreReadOnceEachAsShortPlainLines() {
        JsonArray categories = new JsonArray();
        categories.add(" %verbose%Trigger\nbot ");
        categories.add("verboseTrigger?bot");
        categories.add("x".repeat(500));
        for (int i = 0; i < 500; i++) categories.add("Category " + i);
        JsonObject flag = flag(FLAG, PLAYER, "CloudCombatExperimental");
        flag.add("categories", categories);

        List<String> read = CloudFlags.flag(flag).categories();
        assertEquals("verboseTrigger?bot", read.get(0));
        assertEquals("x".repeat(CloudFlags.MAX_CATEGORY - 1) + "…", read.get(1));
        assertEquals("Category 0", read.get(2));
        assertEquals(CloudFlags.MAX_CATEGORIES, read.size());
    }

    @Test
    void onlyPlayersOnlineHereAreClaimed() throws Exception {
        online.add(PLAYER);
        pending(flag(FLAG, OTHER, "CloudCombat"), flag(SECOND, PLAYER, "CloudExploitExperimental"));

        flags().pollOnce().get(60, TimeUnit.SECONDS);

        assertEquals(List.of(new Raised(PLAYER, CloudExploitExperimental.class)), raised);
        assertTrue(posts().stream().noneMatch(post -> post.uri().contains(FLAG)));
        assertEquals(
                "/api/v1/cloud-flags/" + SECOND + "/claim?exact=1&bans=none",
                posts().get(0).uri());
    }

    @Test
    void flagsPastAPlayersHourlyMostWaitForTheNextHour() throws Exception {
        pace.max(1);
        online.add(PLAYER);
        online.add(OTHER);
        pending(
                flag(FLAG, PLAYER, "CloudCombat"),
                flag(SECOND, PLAYER, "CloudExploitExperimental"),
                flag(THIRD, OTHER, "CloudCombat"));
        CloudFlags flags = flags();

        flags.pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(
                Set.of(new Raised(PLAYER, CloudCombat.class), new Raised(OTHER, CloudCombat.class)),
                Set.copyOf(raised));

        clock.set(3_599_000);
        flags.pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(2, raised.size());

        clock.set(3_600_000);
        flags.pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(new Raised(PLAYER, CloudExploitExperimental.class), raised.get(2));
    }

    @Test
    void aClaimTheServiceDoesNotGrantLeavesThePlayersCountAsItWas() throws Exception {
        pace.max(1);
        online.add(PLAYER);
        pending(flag(FLAG, PLAYER, "CloudCombat"));
        CloudFlags flags = flags();

        for (int status : new int[] {409, 503}) {
            claimStatus = status;
            flags.pollOnce().get(60, TimeUnit.SECONDS);
            assertTrue(raised.isEmpty());
        }

        claimStatus = 200;
        flags.pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(List.of(new Raised(PLAYER, CloudCombat.class)), raised);
    }

    @Test
    void aClaimThatIsNotSentLeavesThePlayersCountAndTheFlagAsTheyWere() throws Exception {
        pace.max(1);
        online.add(PLAYER);
        pending(flag(FLAG, PLAYER, "CloudCombat"));
        AtomicInteger sends = new AtomicInteger();
        AtomicBoolean rejecting = new AtomicBoolean(true);
        Executor executor = task -> {
            if (sends.incrementAndGet() > 1 && rejecting.get()) throw new RejectedExecutionException("full");
            calls.execute(task);
        };
        CloudFlags flags = new CloudFlags(
                base(),
                KEY,
                "arena-1",
                TestHttp.CLIENT,
                executor,
                host,
                generation,
                handled,
                pace,
                CloudFlagsTest::soon,
                false,
                null,
                new BanRunner(console, CloudFlagsTest::soon));

        flags.pollOnce().handle((next, error) -> next).get(60, TimeUnit.SECONDS);
        assertTrue(raised.isEmpty());
        assertTrue(posts().isEmpty());

        rejecting.set(false);
        flags.pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(List.of(new Raised(PLAYER, CloudCombat.class)), raised);
    }

    @Test
    void aRoundClaimsAtMostItsMost() throws Exception {
        pace.max(Integer.MAX_VALUE);
        online.add(PLAYER);
        leaving.add(PLAYER);
        JsonArray many = new JsonArray();
        for (int i = 0; i <= CloudFlags.MAX_CLAIMS_PER_ROUND; i++) {
            many.add(flag(new UUID(i, i).toString(), PLAYER, "CloudCombat"));
        }
        pending = many;
        AtomicInteger picked = new AtomicInteger();
        CloudFlags.Host counting = new FlagHost() {
            @Override
            public boolean online(UUID player) {
                picked.incrementAndGet();
                return host.online(player);
            }

            @Override
            public boolean schedule(UUID player, Class<? extends CloudFlagCheck> type, Consumer<CloudFlagCheck> flag) {
                return host.schedule(player, type, flag);
            }
        };

        flags("arena-1", counting).pollOnce().get(30, TimeUnit.SECONDS);

        assertEquals(CloudFlags.MAX_CLAIMS_PER_ROUND, picked.get());
    }

    @Test
    void aLostClaimRaisesNothing() throws Exception {
        online.add(PLAYER);
        claimStatus = 409;
        pending(flag(FLAG, PLAYER, "CloudCombat"));

        flags().pollOnce().get(60, TimeUnit.SECONDS);

        assertEquals(1, posts().size());
        assertTrue(raised.isEmpty());
    }

    @Test
    void aFlagIsNeverRaisedTwiceAcrossRounds() throws Exception {
        online.add(PLAYER);
        pending(flag(FLAG, PLAYER, "CloudCombat"));
        CloudFlags flags = flags();

        flags.pollOnce().get(60, TimeUnit.SECONDS);
        flags.pollOnce().get(60, TimeUnit.SECONDS);

        assertEquals(1, raised.size());
        assertEquals(1, results().size());
    }

    @Test
    void aPlayerWhoLeftBeforeTheFlagGetsNoResult() throws Exception {
        online.add(PLAYER);
        leaving.add(PLAYER);
        pending(flag(FLAG, PLAYER, "CloudCombat"));

        flags().pollOnce().get(60, TimeUnit.SECONDS);

        assertEquals(1, posts().size());
        assertTrue(results().isEmpty());
        assertFalse(handled.contains(FLAG));
    }

    @Test
    void aPlayerWhoLeftOnceTheFlagWasQueuedGetsNoResult() throws Exception {
        online.add(PLAYER);
        departing.add(PLAYER);
        pending(flag(FLAG, PLAYER, "CloudCombat"));

        flags().pollOnce().get(60, TimeUnit.SECONDS);

        assertEquals(1, posts().size());
        assertTrue(results().isEmpty());
        assertFalse(handled.contains(FLAG));
    }

    @Test
    void aViolationTheCheckRefusesIsReportedAsNotFlagged() throws Exception {
        online.add(PLAYER);
        refusing.add(PLAYER);
        pending(flag(FLAG, PLAYER, "CloudCombat"));

        flags().pollOnce().get(60, TimeUnit.SECONDS);

        assertEquals(1, results().size());
        assertResult(results().get(0), FLAG, false, "the check took no violation");
    }

    @Test
    void anUnknownFlagIsReportedAndRaisesNothing() throws Exception {
        online.add(PLAYER);
        pending(flag(FLAG, PLAYER, "CloudSomethingNew"));

        flags().pollOnce().get(60, TimeUnit.SECONDS);

        assertTrue(raised.isEmpty());
        assertEquals(2, posts().size());
        assertResult(results().get(0), FLAG, false, "unknown flag");
    }

    @Test
    void aFailedResultIsRetriedUntilTaken() throws Exception {
        online.add(PLAYER);
        resultStatuses.add(503);
        pending(flag(FLAG, PLAYER, "CloudCombat"));

        flags().pollOnce().get(60, TimeUnit.SECONDS);
        waitFor(() -> results().size() >= 2);

        assertEquals(1, raised.size());
        assertResult(results().get(1), FLAG, true, "flagged");
    }

    @Test
    void aServiceWithoutCloudFlagsIsAskedEveryFiveMinutes() throws Exception {
        pendingStatus = 404;

        assertEquals(CloudFlags.ABSENT_POLL_SECONDS, flags().pollOnce().get(60, TimeUnit.SECONDS));
        assertEquals(300, CloudFlags.ABSENT_POLL_SECONDS);
    }

    @Test
    void aReconfigureStopsTheOldChain() throws Exception {
        flags("old", host).start();
        waitFor(() -> gets("old") >= 3);
        flags("new", host).start();
        waitFor(() -> gets("new") >= 3);
        long old = gets("old");

        Thread.sleep(200);

        assertEquals(old, gets("old"));
        assertTrue(gets("new") > 3);
    }

    @Test
    void anUploadThatIsOffSendsNothing() throws Exception {
        CloudFlags.configure(CloudSettings.OFF, "arena-1", false, null);
        CloudFlags.configure(
                new CloudSettings(base(), KEY, "{server}", "arena-1", List.of(5), false),
                null,
                false,
                null);
        Thread.sleep(200);

        assertTrue(seen.isEmpty());
    }

    @Test
    void aFlagSaysWhichCheckIsBehindItAndWhetherItsCategoryPunishes() {
        JsonObject flag = flag(FLAG, PLAYER, "CloudCombat");
        assertNull(CloudFlags.flag(flag).cause(), "a service from before tells nothing");
        flag.addProperty("broad", true);
        assertEquals(new CloudCause(null, true), CloudFlags.flag(flag).cause());
        flag.addProperty("broad", false);
        assertEquals(new CloudCause(null, false), CloudFlags.flag(flag).cause());
        flag.addProperty("check", "c:AimAssist1");
        flag.addProperty("name", "AimAssist 1");
        assertEquals(
                new CloudCause("AimAssist 1", "c:AimAssist1", false),
                CloudFlags.flag(flag).cause());
        flag.addProperty("broad", true);
        assertEquals(
                new CloudCause("AimAssist 1", "c:AimAssist1", true),
                CloudFlags.flag(flag).cause());
        flag.remove("name");
        flag.addProperty("broad", "yes");
        assertEquals(
                new CloudCause("AimAssist1", "c:AimAssist1", false),
                CloudFlags.flag(flag).cause(),
                "nothing unclear punishes");
    }

    @Test
    void whatTheServiceTellsOfAFlagReachesItsCheck(@TempDir Path folder) throws Exception {
        TestConfigFiles.read(folder, "en");
        Files.writeString(folder.resolve("punishments.yml"), """
            Punishments:
              Category:
                checks: [=CloudCombat]
                commands: ['1:1 kick %player%']
              Exact:
                checks: ['=cloud:AimAssist 1']
                commands: ['1:1 ban %player% %check_name%']
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        JsonObject flag = flag(FLAG, PLAYER, "CloudCombat");
        flag.addProperty("check", "c:AimAssist1");
        flag.addProperty("name", "AimAssist 1");
        flag.addProperty("broad", false);
        pending(flag);
        try (FlagServer server = new FlagServer(TestConfigFiles.read(folder, "en"))) {
            flags("arena-1", new FlagHost() {
                        @Override
                        public boolean online(UUID player) {
                            return true;
                        }

                        @Override
                        public boolean schedule(
                                UUID player, Class<? extends CloudFlagCheck> type, Consumer<CloudFlagCheck> flag) {
                            flag.accept(server.player.checkManager.getCheck(type));
                            return true;
                        }
                    })
                    .pollOnce()
                    .get(60, TimeUnit.SECONDS);
            assertEquals(List.of("due ban Flagged AimAssist 1", "ran ban Flagged AimAssist 1"), server.take());
        }
        assertResult(results().get(0), FLAG, true, "flagged");
    }

    /** A flag the service bans the player for, as a claim answers it. */
    private static JsonObject ban() {
        JsonObject ban = new JsonObject();
        ban.addProperty("id", FLAG);
        ban.addProperty("player", PLAYER.toString());
        ban.addProperty("reason", "Cheating");
        ban.addProperty("term", "timed");
        ban.addProperty("durationSeconds", 2_592_000);
        ban.addProperty("duration", "30d");
        ban.addProperty("staff", "Gladiator");
        ban.addProperty("createdAt", 1);
        ban.addProperty("link", "https://portal.test/players/" + PLAYER);
        ban.addProperty("group", "Aim and Triggerbot");
        JsonObject flag = flag(FLAG, PLAYER, "CloudCombat");
        flag.addProperty("check", "c:SevenDayRule");
        flag.addProperty("name", "Aim and Triggerbot");
        flag.addProperty("broad", true);
        flag.add("ban", ban);
        return flag;
    }

    /** A server with a group that alerts, posts to Discord and bans for one flag of the check behind {@link #ban}. */
    private static void bansOnOneFlag(Path folder) throws IOException {
        Files.writeString(folder.resolve("punishments.yml"), """
            Punishments:
              Cloud:
                checks: ['CloudCombat']
                commands: ['1:1 [alert]', '1:1 [webhook]', '1:1 [log]', '1:1 ban %player% %check_name%']
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
    }

    private final class RealCheck extends FlagHost {
        private final FlagServer server;

        RealCheck(FlagServer server) {
            this.server = server;
        }

        @Override
        public boolean online(UUID player) {
            return true;
        }

        @Override
        public boolean schedule(UUID player, Class<? extends CloudFlagCheck> type, Consumer<CloudFlagCheck> flag) {
            flag.accept(server.player.checkManager.getCheck(type));
            return true;
        }

        @Override
        public CloudFlags.Subject subject(CloudFlags.Flag flag, Class<? extends CloudFlagCheck> type) {
            return new Banned(flag);
        }
    }

    @Test
    void aFlagWithABanReachesNoPunishmentGroup(@TempDir Path folder) throws Exception {
        command = BAN;
        bansOnOneFlag(folder);
        pending(ban());
        try (FlagServer server = new FlagServer(TestConfigFiles.read(folder, "en"))) {
            flags("arena-1", new RealCheck(server)).pollOnce().get(60, TimeUnit.SECONDS);
            assertEquals(List.of(), server.take());
            assertEquals(0, server.player.checkManager.getCheck(CloudCombat.class).violations);
        }
        assertEquals(List.of("ac force-ban Steve [Cloud] Aim and Triggerbot"), ran);
        assertResult(results().get(0), FLAG, true, "command ran");
    }

    @Test
    void theSameFlagWithoutABanGoesByThePunishmentGroups(@TempDir Path folder) throws Exception {
        command = BAN;
        bansOnOneFlag(folder);
        JsonObject flag = ban();
        flag.remove("ban");
        pending(flag);
        try (FlagServer server = new FlagServer(TestConfigFiles.read(folder, "en"))) {
            flags("arena-1", new RealCheck(server)).pollOnce().get(60, TimeUnit.SECONDS);
            List<String> events = server.take();
            assertEquals(5, events.size(), events.toString());
            assertTrue(events.contains("due [webhook]"), events.toString());
            assertTrue(events.contains("ran ban Flagged CloudCombat"), events.toString());
        }
        assertEquals(List.of(), ran);
        assertEquals(List.of(), told);
        assertResult(results().get(0), FLAG, true, "flagged");
    }

    private static final String BAN = "ac force-ban %player% [Cloud] %check_name%";

    @Test
    void aBanIsNotClaimedWhileNoConsoleCanTakeItsCommand() throws Exception {
        command = BAN;
        online.add(PLAYER);
        reachable = false;
        pending(ban());
        CloudFlags flags = flags();
        flags.pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(List.of(), posts());

        reachable = true;
        flags.pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(List.of("ac force-ban Steve [Cloud] Aim and Triggerbot"), ran);
    }

    @Test
    void aBanOfAPlayerWhoLeftRunsOnceTheServiceSaysTheyAreGone() throws Exception {
        command = BAN;
        pending(awayBan());
        CloudFlags flags = flags();
        flags.pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(List.of(), posts(), "a player this instance knows nothing of");

        left = "";
        pending(ban());
        flags.pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(List.of(), posts(), "a player who is not gone");

        pending(awayBan());
        flags.pollOnce().get(60, TimeUnit.SECONDS);
        flags.pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(List.of("ac force-ban Steve [Cloud] Aim and Triggerbot"), ran);
        assertEquals(1, told.size());
        assertResult(results().get(0), FLAG, true, "command ran");
    }

    @Test
    void aBanOfAPlayerWhoCameBackOnAnotherServerBeforeTheClaimIsNotRunHere() throws Exception {
        command = BAN;
        left = "";
        pending(awayBan());
        returned = true;
        flags().pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(1, posts().size(), "the claim alone");
        assertEquals(List.of(), ran);
    }

    @Test
    void aBanOfAPlayerWhoLeftGoesByWhatTheyWere() throws Exception {
        command = BAN;
        pending(awayBan());
        left = "the player has cult.immune";
        flags().pollOnce().get(60, TimeUnit.SECONDS);
        assertResult(results().get(0), FLAG, true, "not banned: the player has cult.immune");

        left = "";
        refusing.add(PLAYER);
        handled.remove(FLAG);
        flags().pollOnce().get(60, TimeUnit.SECONDS);
        assertResult(
                results().get(1), FLAG, true, "not banned: the check is off here, or the player is exempt from it");
        assertEquals(List.of(), ran);
    }

    @Test
    void aBanCommandThatNeedsThePlayerWaitsForThem() throws Exception {
        command = "ban %player% %brand%";
        left = "";
        pending(awayBan());
        flags().pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(List.of(), posts());
        assertFalse(seen.get(0).uri().contains("away"), seen.get(0).uri());
    }

    @Test
    void aBanNoServerTookIsReportedForAnotherTry() throws Exception {
        command = BAN;
        online.add(PLAYER);
        says = new CommandOutcome(false, "did not run on arena-1", true);
        pending(ban());
        CloudFlags flags = flags();
        flags.pollOnce().get(60, TimeUnit.SECONDS);
        assertTrue(
                results().get(0).body().contains("\"retry\":true"),
                results().get(0).body());

        says = new CommandOutcome(true, "ran on arena-2");
        flags.pollOnce().get(60, TimeUnit.SECONDS);
        assertResult(results().get(1), FLAG, true, "ran on arena-2");
    }

    @Test
    void aFlagWithABanRunsTheServersOwnCommandOnce() throws Exception {
        command = BAN;
        online.add(PLAYER);
        pending(ban());
        CloudFlags flags = flags();
        flags.pollOnce().get(60, TimeUnit.SECONDS);
        flags.pollOnce().get(60, TimeUnit.SECONDS);

        assertEquals(
                "/api/v1/cloud-flags/pending?server=arena-1&exact=1&bans=timed,permanent,server,config&away=1&punish=on",
                seen.get(0).uri());
        assertEquals(
                "/api/v1/cloud-flags/" + FLAG + "/claim?exact=1&bans=timed,permanent,server,config&away=1",
                posts().get(0).uri());
        assertEquals(List.of("ac force-ban Steve [Cloud] Aim and Triggerbot"), ran);
        assertEquals(
                List.of("banned Aim and Triggerbot: ac force-ban Steve [Cloud] Aim and Triggerbot"),
                told);
        assertEquals(1, results().size());
        assertResult(results().get(0), FLAG, true, "command ran");
    }

    @Test
    void aBanIsNotRunWhereTheServerWithholdsPunishmentsOrTakesNoFlag() throws Exception {
        command = BAN;
        online.add(PLAYER);
        pending(ban());
        when(accepted.withheld()).thenReturn("punishments are off");
        flags().pollOnce().get(60, TimeUnit.SECONDS);
        assertResult(results().get(0), FLAG, true, "not banned: punishments are off");
        assertEquals(List.of("withheld Aim and Triggerbot: punishments are off"), told);

        refusing.add(PLAYER);
        handled.remove(FLAG);
        flags().pollOnce().get(60, TimeUnit.SECONDS);
        assertResult(
                results().get(1), FLAG, true, "not banned: the check is off here, or the player is exempt from it");
        assertEquals(List.of(), ran);
        assertEquals(1, told.size(), "nothing is said of an exempt player");
    }

    @Test
    void eachPollSaysWhetherPunishmentsAreOnNow() throws Exception {
        CloudFlags flags = flags();
        for (Boolean now : Arrays.asList(true, false, null)) {
            punishes = now;
            flags.pollOnce().get(60, TimeUnit.SECONDS);
        }
        assertEquals(
                List.of("on", "off", "some"),
                seen.stream()
                        .map(s -> s.uri().substring(s.uri().indexOf("&punish=") + 8))
                        .toList());
    }

    @Test
    void aBanThatCannotRunSaysWhy() throws Exception {
        online.add(PLAYER);
        pending(ban());
        flags().pollOnce().get(60, TimeUnit.SECONDS);
        assertTrue(seen.get(0).uri().endsWith("&bans=none&punish=on"), seen.get(0).uri());
        assertResult(results().get(0), FLAG, false, "not run: this server has no ban command it can run");

        command = BAN;
        handled.remove(FLAG);
        says = new CommandOutcome(false, "unknown command");
        flags().pollOnce().get(60, TimeUnit.SECONDS);
        assertResult(results().get(1), FLAG, false, "unknown command");
        assertEquals(2, told.size());
        assertEquals(
                "failed Aim and Triggerbot: not run: this server has no ban command it can run", told.get(0));
        assertEquals("failed Aim and Triggerbot: unknown command", told.get(1));

        for (String field : List.of("player", "term")) {
            JsonObject flag = ban();
            flag.getAsJsonObject("ban").addProperty(field, field.equals("player") ? OTHER.toString() : "soon");
            pending(flag);
            handled.remove(FLAG);
            int before = raised.size();
            flags().pollOnce().get(60, TimeUnit.SECONDS);
            assertResult(results().get(results().size() - 1), FLAG, false, "the ban could not be read");
            assertEquals(before, raised.size(), "never raised as a flag this server would punish for");
        }
        assertEquals(1, ran.size());
        assertEquals(2, told.size());
    }

    @Test
    void aBanWithoutTheGroupItIsForGoesByTheCategoryAndNeverTheCheck() {
        JsonObject flag = ban();
        flag.getAsJsonObject("ban").remove("group");
        flag.addProperty("check", "c:AimAssist1");
        flag.addProperty("name", "AimAssist 1");
        assertEquals("CloudCombat", CloudFlags.flag(flag).why().group());
        JsonArray categories = new JsonArray();
        categories.add("Aim Assist");
        flag.add("categories", categories);
        assertEquals("Aim Assist", CloudFlags.flag(flag).why().group());
    }

    /** This server, with staff messages of an expansion that does not fit it. */
    private CloudFlags.Host silent(boolean beforeTheBan) {
        return new CloudFlags.Host() {
            @Override
            public Boolean punishes() {
                return host.punishes();
            }

            @Override
            public boolean online(UUID player) {
                return host.online(player);
            }

            @Override
            public boolean schedule(UUID player, Class<? extends CloudFlagCheck> type, Consumer<CloudFlagCheck> flag) {
                try {
                    return host.schedule(player, type, flag);
                } catch (NoClassDefFoundError failure) {
                    return true;
                }
            }

            @Override
            public CloudFlags.Subject subject(CloudFlags.Flag flag, Class<? extends CloudFlagCheck> type) {
                if (beforeTheBan) throw new NoClassDefFoundError("gone");
                return new Banned(flag) {
                    @Override
                    public void banned(String command) {
                        throw new NoClassDefFoundError("gone");
                    }

                    @Override
                    public void failed(String why) {
                        throw new NoClassDefFoundError("gone");
                    }

                    @Override
                    public void withheld(String why) {
                        throw new IllegalStateException("no staff here");
                    }
                };
            }
        };
    }

    @Test
    void aBanWhoseStaffMessageFailsIsStillReported() throws Exception {
        command = BAN;
        online.add(PLAYER);
        pending(ban());
        flags("arena-1", silent(false)).pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(1, ran.size());
        assertResult(results().get(0), FLAG, true, "command ran");

        handled.remove(FLAG);
        says = new CommandOutcome(false, "unknown command");
        flags("arena-1", silent(false)).pollOnce().get(60, TimeUnit.SECONDS);
        assertResult(results().get(1), FLAG, false, "unknown command");

        handled.remove(FLAG);
        when(accepted.withheld()).thenReturn("punishments are off");
        flags("arena-1", silent(false)).pollOnce().get(60, TimeUnit.SECONDS);
        assertResult(results().get(2), FLAG, true, "not banned: punishments are off");
        assertEquals(2, ran.size());
    }

    @Test
    void aBanWhosePlayerCannotBeReadIsReportedAndThePollerGoesOn() throws Exception {
        command = BAN;
        online.add(PLAYER);
        pending(ban());
        flags("arena-1", silent(true)).pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(List.of(), ran);
        assertResult(results().get(0), FLAG, false, "the flag failed");
    }

    @Test
    void aBanForACheckThisServerTurnedOffIsNotRun() throws Exception {
        command = BAN;
        online.add(PLAYER);
        pending(ban());
        when(accepted.applies(new CloudCause("Aim and Triggerbot", "c:SevenDayRule", true)))
                .thenReturn(false);
        flags().pollOnce().get(60, TimeUnit.SECONDS);
        assertEquals(List.of(), ran);
        assertEquals(List.of(), told);
        assertResult(
                results().get(0), FLAG, true, "not banned: the check is off here, or the player is exempt from it");
    }

    @Test
    void aBanTheServersThreadNeverTakesIsGivenUpUnrun() throws Exception {
        command = BAN;
        stalls = true;
        online.add(PLAYER);
        pending(ban());
        flags().pollOnce().get(60, TimeUnit.SECONDS);
        String result = results().get(0).body();
        assertTrue(result.contains("not run: the server was busy"), result);
        assertTrue(result.contains("\"retry\":true"), result);
        stalled.forEach(Runnable::run);
        assertEquals(List.of(), ran);
    }

    @Test
    void aBanStillWaitingWhenPunishmentsPauseIsLetGo() throws Exception {
        command = BAN;
        stalls = true;
        online.add(PLAYER);
        pending(ban());
        CompletableFuture<Long> round = flags().pollOnce();
        waitFor(() -> !stalled.isEmpty());
        when(accepted.withheld()).thenReturn("punishments are off");
        stalled.forEach(Runnable::run);
        round.get(60, TimeUnit.SECONDS);
        assertEquals(List.of(), ran);
        assertEquals(List.of(), results());
        assertFalse(handled.contains(FLAG));
    }

    @Test
    void aPlayerWhoQuitsAsTheirBanWaitsIsStillBanned() throws Exception {
        command = BAN;
        stalls = true;
        online.add(PLAYER);
        pending(ban());
        CompletableFuture<Long> round = flags().pollOnce();
        waitFor(() -> !stalled.isEmpty());
        left = "";
        online.remove(PLAYER);
        stalled.forEach(Runnable::run);
        round.get(60, TimeUnit.SECONDS);
        assertEquals(1, ran.size());
    }

    @Test
    void anOfflineBanCannotUseTheOldPermissionsAfterARejoin() throws Exception {
        command = BAN;
        stalls = true;
        left = "";
        pending(awayBan());
        CompletableFuture<Long> round = flags().pollOnce();
        waitFor(() -> !stalled.isEmpty());
        online.add(PLAYER);
        when(accepted.withheld()).thenReturn("the player has cult.immune");
        stalled.forEach(Runnable::run);
        round.get(60, TimeUnit.SECONDS);
        assertEquals(List.of(), ran);
        assertFalse(handled.contains(FLAG));
    }

    @Test
    void aNewQuitReplacesThePermissionsOfAnOfflineBanWaitingForDispatch() throws Exception {
        command = BAN;
        stalls = true;
        left = "";
        pending(awayBan());
        CompletableFuture<Long> round = flags().pollOnce();
        waitFor(() -> !stalled.isEmpty());
        left = "the player has cult.immune";
        stalled.forEach(Runnable::run);
        round.get(60, TimeUnit.SECONDS);
        assertEquals(List.of(), ran);
        assertFalse(handled.contains(FLAG));
    }

    @Test
    void aBanStillWaitingAtAReloadIsLetGo() throws Exception {
        command = BAN;
        stalls = true;
        online.add(PLAYER);
        pending(ban());
        CompletableFuture<Long> round = flags().pollOnce();
        waitFor(() -> !stalled.isEmpty());
        generation.next();
        stalled.forEach(Runnable::run);
        round.get(60, TimeUnit.SECONDS);
        assertEquals(List.of(), ran);
        assertEquals(List.of(), results());
        assertFalse(handled.contains(FLAG));
    }

    @Test
    void theFlagRaisesOneViolationOfItsCheckOnThePacketThread() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        DefaultEventLoop loop = new DefaultEventLoop();
        LocalChannel channel = new LocalChannel();
        loop.register(channel).sync();
        CultPlayer player = new CultPlayer(TestUsers.create(new User.Profile(PLAYER, "Notch"), channel));
        try {
            AtomicReference<Thread> packetThread = new AtomicReference<>();
            loop.submit(() -> packetThread.set(Thread.currentThread())).sync();
            AtomicReference<Thread> flaggedOn = new AtomicReference<>();
            CloudFlags.Host packetHost = new FlagHost() {
                @Override
                public boolean online(UUID uuid) {
                    return uuid.equals(PLAYER);
                }

                @Override
                public boolean schedule(
                        UUID uuid, Class<? extends CloudFlagCheck> type, Consumer<CloudFlagCheck> flag) {
                    return CloudFlags.PlatformHost.schedule(player, type, check -> {
                        flaggedOn.set(Thread.currentThread());
                        flag.accept(check);
                    });
                }
            };
            pending(flag(FLAG, PLAYER, "CloudCombat"));

            flags("arena-1", packetHost).pollOnce().get(60, TimeUnit.SECONDS);

            assertSame(packetThread.get(), flaggedOn.get());
            for (String name : CloudFlagCheckTest.NAMES) {
                CloudFlagCheck check = player.checkManager.getCheck(CloudFlagCheck.of(name));
                assertEquals(name.equals("CloudCombat") ? 1 : 0, check.violations, 0, name);
            }
            assertFalse(player.getSetbackTeleportUtil().isPendingSetback());
            assertResult(results().get(0), FLAG, true, "flagged");
        } finally {
            loop.submit(player::onRemove).sync();
            channel.close().sync();
            loop.shutdownGracefully().sync();
        }
    }

    private static void waitFor(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("timed out");
            Thread.sleep(10);
        }
    }
}
