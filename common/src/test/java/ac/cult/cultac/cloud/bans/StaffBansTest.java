package ac.cult.cultac.cloud.bans;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.cloud.CloudSettings;
import ac.cult.cultac.cloud.Generation;
import ac.cult.cultac.cloud.Pace;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.network.routing.NetworkService;
import ac.cult.cultac.network.routing.TestNetworks;
import ac.cult.cultac.platform.api.CommandOutcome;
import ac.cult.cultac.platform.api.player.FakePlatformPlayers;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class StaffBansTest {
    private static final String KEY = "intake-secret-123";
    private static final UUID PLAYER = UUID.fromString("6a1f3c2e-5b4d-4e8f-9a0b-1c2d3e4f5a6b");
    private static final UUID OTHER = UUID.fromString("7b2f3c2e-5b4d-4e8f-9a0b-1c2d3e4f5a6c");
    private static final String BAN = "0f0e0d0c-0b0a-4908-8706-050403020100";
    private static final String TIMED = "1f0e0d0c-0b0a-4908-8706-050403020101";
    private static final String THIRD = "2f0e0d0c-0b0a-4908-8706-050403020102";
    private static final long NOW = Instant.parse("2026-10-27T12:00:00Z").toEpochMilli();

    private record Seen(String method, String uri, String authorization, String body) {}

    private HttpServer server;
    private final ExecutorService calls = Executors.newSingleThreadExecutor(task -> new Thread(task, "ban-call"));
    private final List<Seen> seen = Collections.synchronizedList(new ArrayList<>());
    private volatile JsonArray pending = new JsonArray();
    private volatile int pendingStatus = 200;
    private volatile int claimStatus = 200;
    private volatile String claimReply = "{\"leaseSeconds\":60}";
    private final Queue<Integer> resultStatuses = new ConcurrentLinkedQueue<>();
    private volatile Runnable beforePending = () -> {};
    private volatile long graceSeconds = 15;

    private final Set<UUID> online = ConcurrentHashMap.newKeySet();
    private final List<String> dispatched = Collections.synchronizedList(new ArrayList<>());
    private volatile RuntimeException dispatchFailure;
    private volatile CompletableFuture<CommandOutcome> outcome = CompletableFuture.completedFuture(CommandOutcome.RAN);
    private volatile boolean holdTasks;
    private volatile boolean schedulerClosed;
    private volatile Runnable beforeClaim = () -> {};
    private final List<Runnable> held = Collections.synchronizedList(new ArrayList<>());
    private final AtomicLong clock = new AtomicLong(NOW);
    private final Generation generation = new Generation();
    private final StaffBans.Handled handled = new StaffBans.Handled(StaffBans.MAX_HANDLED);
    private final Pace<Object> pace = new Pace<>(60_000, StaffBans.DEFAULT_MAX_PER_MINUTE, clock::get);

    /** Who is online here when set; else {@link #online}. */
    private volatile StaffBans.Host presence;
    /** Whether a console takes a command now. */
    private volatile boolean reachable = true;

    private final StaffBans.Host host = new StaffBans.Host() {
        @Override
        public boolean online(UUID player) {
            StaffBans.Host listed = presence;
            return listed != null ? listed.online(player) : online.contains(player);
        }

        @Override
        public boolean elsewhere(UUID player) {
            return presence != null && presence.elsewhere(player);
        }

        @Override
        public boolean reaches(String command, UUID player) {
            return reachable;
        }

        @Override
        public void schedule(Runnable task) {
            if (schedulerClosed) throw new RejectedExecutionException("scheduler shut down");
            if (holdTasks) {
                held.add(task);
            } else {
                task.run();
            }
        }

        @Override
        public CompletableFuture<CommandOutcome> dispatch(String command, UUID player) {
            if (dispatchFailure != null) throw dispatchFailure;
            dispatched.add(command);
            return outcome;
        }
    };

    @BeforeAll
    static void installPlatform() {
        OfflineCultTestBootstrap.installConfig();
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::answer);
        server.start();
    }

    @AfterEach
    void stop() {
        generation.next();
        StaffBans.stop();
        server.stop(0);
        calls.shutdownNow();
    }

    private void answer(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String uri = exchange.getRequestURI().toString();
        seen.add(new Seen(
                exchange.getRequestMethod(), uri, exchange.getRequestHeaders().getFirst("Authorization"), body));
        int status;
        String reply;
        if (uri.startsWith("/api/v1/bans/pending")) {
            beforePending.run();
            status = pendingStatus;
            JsonObject answer = new JsonObject();
            answer.addProperty("pollSeconds", 1);
            answer.addProperty("graceSeconds", graceSeconds);
            answer.add("bans", pending);
            reply = answer.toString();
        } else if (uri.endsWith("/claim")) {
            beforeClaim.run();
            status = claimStatus;
            reply = claimReply;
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

    private StaffBans bans(String serverId, StaffBans.Commands commands) {
        return bans(serverId, commands, false);
    }

    private StaffBans bans(String serverId, StaffBans.Commands commands, boolean proxy) {
        return new StaffBans(
                base(),
                KEY,
                serverId,
                commands,
                proxy,
                HttpClient.newHttpClient(),
                calls,
                host,
                clock::get,
                generation,
                handled,
                pace,
                seconds -> CompletableFuture.delayedExecutor(seconds * 10, TimeUnit.MILLISECONDS));
    }

    private StaffBans bans() {
        return bans("arena-1", new StaffBans.Commands("ban %player% %reason%", "tempban %player% %duration% %reason%"));
    }

    private static JsonObject ban(String id, UUID player, Long seconds, long createdAt) {
        JsonObject ban = new JsonObject();
        ban.addProperty("id", id);
        ban.addProperty("player", player.toString());
        ban.addProperty("name", player.equals(PLAYER) ? "Notch" : "Other");
        ban.addProperty("reason", "fly hacks");
        ban.addProperty("cheat", "fly");
        ban.addProperty("cheatName", "Fly");
        ban.addProperty("durationSeconds", seconds);
        ban.addProperty("staff", "Mod");
        ban.addProperty("createdAt", Instant.ofEpochMilli(createdAt).toString());
        ban.addProperty("link", "https://panel.example/players/" + player);
        return ban;
    }

    private void pending(JsonObject... bans) {
        JsonArray array = new JsonArray();
        for (JsonObject ban : bans) array.add(ban);
        pending = array;
    }

    private List<Seen> posts() {
        synchronized (seen) {
            return seen.stream().filter(s -> s.method().equals("POST")).toList();
        }
    }

    private static String query(String terms, String durations, String server, String vars, String cmds) {
        return query(terms, durations, server, "terms,backend", vars, cmds);
    }

    private static String query(
            String terms, String durations, String server, String caps, String vars, String cmds) {
        return "/api/v1/bans/pending?terms=" + terms + "&durations=" + durations + "&server=" + server + "&caps=" + caps
                + "&vars=" + vars + "&cmds=" + cmds;
    }

    /** {@code ban} as a service that sends the term, the length token, the reason label and the silent flag. */
    private static JsonObject v2(JsonObject ban, String term, String duration, String reasonLabel, String silentFlag) {
        ban.addProperty("term", term);
        ban.addProperty("duration", duration);
        ban.addProperty("reasonLabel", reasonLabel);
        ban.addProperty("silentFlag", silentFlag);
        return ban;
    }

    private Seen resultFor(String id) {
        return results().stream()
                .filter(s -> s.uri().equals("/api/v1/bans/" + id + "/result"))
                .findFirst()
                .orElseThrow();
    }

    private List<Seen> results() {
        return posts().stream().filter(s -> s.uri().endsWith("/result")).toList();
    }

    private void assertResult(Seen result, boolean ok, String message) {
        assertEquals(result(ok, message), JsonParser.parseString(result.body()));
    }

    /** A ban nothing ran, which the service hands out again. */
    private void assertUnrun(Seen result, String message) {
        JsonObject body = result(false, message);
        body.addProperty("retry", true);
        assertEquals(body, JsonParser.parseString(result.body()));
    }

    private static JsonObject result(boolean ok, String message) {
        JsonObject body = new JsonObject();
        body.addProperty("server", "arena-1");
        body.addProperty("ok", ok);
        body.addProperty("message", message);
        return body;
    }

    @Test
    void aPendingBanIsClaimedDispatchedAndReported() throws Exception {
        pending(ban(BAN, PLAYER, null, NOW - 60_000));

        assertEquals(StaffBans.MIN_POLL_SECONDS, bans().pollOnce().get(5, TimeUnit.SECONDS));

        assertEquals(List.of("ban Notch fly hacks"), dispatched);
        Seen get = seen.get(0);
        assertEquals("GET", get.method());
        assertEquals(query("permanent,timed,server", "all", "arena-1", "player,reason", "2009f92b3e562497"), get.uri());
        assertEquals("Bearer " + KEY, get.authorization());
        List<Seen> posts = posts();
        assertEquals(2, posts.size());
        assertEquals("/api/v1/bans/" + BAN + "/claim", posts.get(0).uri());
        assertEquals(
                JsonParser.parseString("{\"server\":\"arena-1\"}"),
                JsonParser.parseString(posts.get(0).body()));
        assertEquals("/api/v1/bans/" + BAN + "/result", posts.get(1).uri());
        assertEquals(
                JsonParser.parseString("{\"server\":\"arena-1\",\"ok\":true,\"message\":\"dispatched\"}"),
                JsonParser.parseString(posts.get(1).body()));
    }

    @Test
    void anOnlinePlayerIsClaimedAtOnceAndAnOfflineOneAfterTheGrace() throws Exception {
        online.add(PLAYER);
        pending(ban(BAN, PLAYER, null, NOW), ban(TIMED, OTHER, 3600L, NOW));
        StaffBans bans = bans();

        bans.pollOnce().get(5, TimeUnit.SECONDS);
        assertEquals(List.of("ban Notch fly hacks"), dispatched);

        clock.set(NOW + 14_000);
        bans.pollOnce().get(5, TimeUnit.SECONDS);
        assertEquals(1, dispatched.size());

        clock.set(NOW + 15_000);
        bans.pollOnce().get(5, TimeUnit.SECONDS);
        assertEquals(List.of("ban Notch fly hacks", "tempban Other 1h fly hacks"), dispatched);
    }

    @Test
    void aPlayerThePlatformListsOnlineIsClaimedAtOnceWithoutAConnectionCultAcInspects() throws Exception {
        try (var players = new FakePlatformPlayers()) {
            players.online.add(new FakePlatformPlayers.Native(PLAYER));
            presence = new StaffBans.PlatformHost();
            pending(ban(BAN, PLAYER, null, NOW), ban(TIMED, OTHER, 3600L, NOW));

            bans().pollOnce().get(5, TimeUnit.SECONDS);

            assertEquals(List.of("ban Notch fly hacks"), dispatched, "a dormant player is banned at once");
        }
    }

    @Test
    void aBanIsLeftToTheInstanceThatHasItsPlayerHoweverOldItIs() throws Exception {
        TestNetworks networks = new TestNetworks();
        TestNetworks.install(networks.started("p3"));
        NetworkService theirs = networks.service("p7")
                .platform(new TestNetworks.Players().with(PLAYER, "Notch", "lobby"))
                .start();
        try (var players = new FakePlatformPlayers()) {
            presence = new StaffBans.PlatformHost();
            pending(ban(BAN, PLAYER, null, NOW), ban(TIMED, OTHER, 3600L, NOW));
            StaffBans bans = bans();

            clock.set(NOW + 3_600_000);
            bans.pollOnce().get(5, TimeUnit.SECONDS);
            assertEquals(List.of("tempban Other 1h fly hacks"), dispatched);

            networks.stop(theirs);
            bans.pollOnce().get(5, TimeUnit.SECONDS);
            assertEquals(List.of("tempban Other 1h fly hacks", "ban Notch fly hacks"), dispatched);
        } finally {
            NetworkModule.stop();
        }
    }

    @Test
    void aBanIsNotClaimedWhileNoConsoleCanTakeItsCommand() throws Exception {
        online.add(PLAYER);
        reachable = false;
        pending(ban(BAN, PLAYER, null, NOW), ban(TIMED, OTHER, 3600L, NOW));
        StaffBans bans = bans();

        clock.set(NOW + 15_000);
        bans.pollOnce().get(5, TimeUnit.SECONDS);
        assertTrue(dispatched.isEmpty());

        reachable = true;
        bans.pollOnce().get(5, TimeUnit.SECONDS);
        assertEquals(2, dispatched.size());
    }

    @Test
    void anOfflinePlayerWaitsAtLeastTheDefaultGrace() throws Exception {
        graceSeconds = 0;
        pending(ban(BAN, PLAYER, null, NOW));
        StaffBans bans = bans();

        clock.set(NOW + 14_000);
        bans.pollOnce().get(5, TimeUnit.SECONDS);
        assertTrue(dispatched.isEmpty());

        clock.set(NOW + 15_000);
        bans.pollOnce().get(5, TimeUnit.SECONDS);
        assertEquals(List.of("ban Notch fly hacks"), dispatched);
    }

    @Test
    void bansPastTheMinutesMostRunInALaterRound() throws Exception {
        pace.max(2);
        online.add(PLAYER);
        online.add(OTHER);
        pending(ban(BAN, PLAYER, null, NOW), ban(TIMED, OTHER, 3600L, NOW), ban(THIRD, PLAYER, 60L, NOW));
        StaffBans bans = bans();

        bans.pollOnce().get(5, TimeUnit.SECONDS);
        assertEquals(Set.of("ban Notch fly hacks", "tempban Other 1h fly hacks"), Set.copyOf(dispatched));

        clock.set(NOW + 59_000);
        bans.pollOnce().get(5, TimeUnit.SECONDS);
        assertEquals(2, dispatched.size());

        clock.set(NOW + 60_000);
        bans.pollOnce().get(5, TimeUnit.SECONDS);
        assertEquals("tempban Notch 1m fly hacks", dispatched.get(2));
    }

    @Test
    void aClaimTheServiceDoesNotGrantLeavesTheMinutesCountAsItWas() throws Exception {
        pace.max(1);
        online.add(PLAYER);
        pending(ban(BAN, PLAYER, null, NOW));
        StaffBans bans = bans();

        for (int status : new int[] {409, 503}) {
            claimStatus = status;
            bans.pollOnce().get(5, TimeUnit.SECONDS);
            assertTrue(dispatched.isEmpty());
        }

        claimStatus = 200;
        bans.pollOnce().get(5, TimeUnit.SECONDS);
        assertEquals(List.of("ban Notch fly hacks"), dispatched);
    }

    @Test
    void anEmptyTempCommandNeverClaimsATimedBan() throws Exception {
        pending(ban(TIMED, PLAYER, 3600L, NOW - 60_000));

        bans("arena-1", new StaffBans.Commands("ban %player%", "")).pollOnce().get(5, TimeUnit.SECONDS);

        assertTrue(posts().isEmpty());
        assertTrue(dispatched.isEmpty());
    }

    @Test
    void aLostClaimDispatchesNothing() throws Exception {
        claimStatus = 409;
        pending(ban(BAN, PLAYER, null, NOW - 60_000));

        bans().pollOnce().get(5, TimeUnit.SECONDS);

        assertEquals(1, posts().size());
        assertTrue(dispatched.isEmpty());
    }

    @Test
    void aWrappedThrowReportsItsCauseAndASilentOneSaysTheCommandFailed() throws Exception {
        dispatchFailure = new IllegalStateException(
                "Unhandled exception executing 'ban Notch'",
                new IllegalStateException("x".repeat(300), new NullPointerException()));
        pending(ban(BAN, PLAYER, null, NOW - 60_000));

        bans().pollOnce().get(5, TimeUnit.SECONDS);

        assertResult(results().get(0), false, "x".repeat(199) + "…");
        assertEquals(StaffBans.FAILED, StaffBans.why(new CompletionException(new NullPointerException()), "ban x"));
        IllegalStateException inner = new IllegalStateException("inner");
        RuntimeException outer = new RuntimeException("outer", inner);
        inner.initCause(outer);
        assertEquals("inner", StaffBans.why(outer, "ban x"));
    }

    @Test
    void aBanIsNeverDispatchedTwiceAcrossRoundsAndReloads() throws Exception {
        pending(ban(BAN, PLAYER, null, NOW - 60_000));

        bans().pollOnce().get(5, TimeUnit.SECONDS);
        bans().pollOnce().get(5, TimeUnit.SECONDS);
        StaffBans reloaded = bans();
        reloaded.pollOnce().get(5, TimeUnit.SECONDS);

        assertEquals(1, dispatched.size());
        assertEquals(2, posts().size());
    }

    @Test
    void theResultSaysWhatThePlatformReported() throws Exception {
        List<CommandOutcome> outcomes = List.of(CommandOutcome.RAN, CommandOutcome.UNKNOWN, CommandOutcome.SENT);
        for (int i = 0; i < outcomes.size(); i++) {
            outcome = CompletableFuture.completedFuture(outcomes.get(i));
            pending(ban("2f0e0d0c-0b0a-4908-8706-05040302010" + i, PLAYER, null, NOW - 60_000));

            bans().pollOnce().get(5, TimeUnit.SECONDS);

            if (!outcomes.get(i).again())
                assertResult(results().get(i), true, outcomes.get(i).message());
        }
        assertUnrun(results().get(1), "unknown command");
        assertResult(results().get(2), true, "sent");
    }

    @Test
    void aBanNothingRanIsHandedBackAndRunsOnALaterRound() throws Exception {
        pending(ban(BAN, PLAYER, null, NOW - 60_000));
        StaffBans bans = bans();
        outcome = CompletableFuture.completedFuture(CommandOutcome.UNKNOWN);
        bans.pollOnce().get(5, TimeUnit.SECONDS);
        assertUnrun(results().get(0), "unknown command");

        outcome = CompletableFuture.completedFuture(new CommandOutcome(true, "ran on arena-2"));
        bans.pollOnce().get(5, TimeUnit.SECONDS);
        bans.pollOnce().get(5, TimeUnit.SECONDS);

        assertEquals(2, dispatched.size());
        assertResult(results().get(1), true, "ran on arena-2");
    }

    @Test
    void aDispatchThatTimesOutNeverRunsLate() throws Exception {
        holdTasks = true;
        pending(ban(BAN, PLAYER, null, NOW - 60_000));

        bans().pollOnce().get(5, TimeUnit.SECONDS);
        assertUnrun(results().get(0), "not run: the server was busy");
        synchronized (held) {
            held.forEach(Runnable::run);
        }

        assertTrue(dispatched.isEmpty());
        assertEquals(2, posts().size());
    }

    @Test
    void aFailedResultIsRetriedUntilTakenAndNeverDispatchedAgain() throws Exception {
        resultStatuses.add(503);
        resultStatuses.add(503);
        pending(ban(BAN, PLAYER, null, NOW - 60_000));

        bans().pollOnce().get(5, TimeUnit.SECONDS);
        bans().pollOnce().get(5, TimeUnit.SECONDS);
        waitFor(() -> results().size() == 3);
        bans().pollOnce().get(5, TimeUnit.SECONDS);

        assertEquals(List.of("ban Notch fly hacks"), dispatched);
        List<Seen> results = results();
        assertEquals(3, results.size());
        for (Seen result : results) assertResult(result, true, "dispatched");
        assertEquals(4, posts().size());
    }

    @Test
    void aResultRefusedWithAnyClientErrorIsNotRetried() throws Exception {
        String[] ids = {BAN, TIMED, "2f0e0d0c-0b0a-4908-8706-050403020109"};
        int[] statuses = {400, 401, 403};
        for (int i = 0; i < ids.length; i++) {
            resultStatuses.add(statuses[i]);
            pending(ban(ids[i], PLAYER, null, NOW - 60_000));
            bans().pollOnce().get(5, TimeUnit.SECONDS);
        }
        Thread.sleep(StaffBans.RESULT_RETRY_SECONDS * 10 + 200);

        assertEquals(3, results().size());
        assertEquals(3, dispatched.size());
    }

    @Test
    void aClaimAnsweredAfterTheSchedulerClosedIsLetGoUnreported() throws Exception {
        schedulerClosed = true;
        pending(ban(BAN, PLAYER, null, NOW - 60_000));

        bans().pollOnce().get(5, TimeUnit.SECONDS);

        assertTrue(dispatched.isEmpty());
        assertTrue(results().isEmpty());
        assertFalse(handled.contains(BAN));
    }

    @Test
    void anOwedResultOutlivesTheHandledLimit() {
        StaffBans.Handled small = new StaffBans.Handled(1);
        assertTrue(small.add(BAN));
        small.owe(BAN);
        assertTrue(small.add(TIMED));

        assertFalse(small.add(BAN));
        small.paid(BAN);
        assertTrue(small.add(BAN));
    }

    @Test
    void eachTermRunsTheTemplateTheSelectionTableGives() {
        String plain = "ban %player% %reason%";
        String duration = "ban %player% %duration% %reason%";
        String seconds = "ban %player% seconds=%seconds% %reason%";
        String tempPlain = "tempban %player% %reason%";
        String tempDuration = "tempban %player% %duration% %reason%";
        String tempSeconds = "tempban %player% %seconds% %reason%";
        String all = "permanent,timed,server";
        // command, temp-command; the template a timed, a permanent and a server ban runs, "" when none; terms; durations
        String[][] rows = {
            {"", "", "", "", "", "", "timed"},
            {"", tempPlain, "", "", tempPlain, "server", "timed"},
            {"", tempDuration, tempDuration, tempDuration, "", "permanent,timed", "timed"},
            {"", tempSeconds, tempSeconds, "", "", "timed", "timed"},
            {plain, "", "", plain, plain, "permanent,server", "permanent"},
            {plain, tempPlain, "", plain, plain, "permanent,server", "all"},
            {plain, tempDuration, tempDuration, plain, plain, all, "all"},
            {plain, tempSeconds, tempSeconds, plain, plain, all, "all"},
            {duration, "", duration, duration, duration, all, "permanent"},
            {duration, tempPlain, duration, duration, duration, all, "all"},
            {duration, tempDuration, tempDuration, duration, duration, all, "all"},
            {duration, tempSeconds, tempSeconds, duration, duration, all, "all"},
            {seconds, "", seconds, seconds, seconds, all, "permanent"},
            {seconds, tempPlain, seconds, seconds, seconds, all, "all"},
            {seconds, tempDuration, tempDuration, seconds, seconds, all, "all"},
            {seconds, tempSeconds, tempSeconds, seconds, seconds, all, "all"},
        };
        for (String[] row : rows) {
            StaffBans.Commands commands = new StaffBans.Commands(row[0], row[1]);
            String where = "command '" + row[0] + "', temp-command '" + row[1] + "'";
            assertEquals(row[2], commands.of(StaffBans.Term.TIMED), "timed, " + where);
            assertEquals(row[3], commands.of(StaffBans.Term.PERMANENT), "permanent, " + where);
            assertEquals(row[4], commands.of(StaffBans.Term.SERVER), "server, " + where);
            assertEquals(row[5], commands.terms(), "terms, " + where);
            assertEquals(row[6], commands.durations(), "durations, " + where);
        }
    }

    @Test
    void aPermanentBanThroughATempCommandWithoutAPermanentLengthIsReportedNotRun() throws Exception {
        String withToken = "2f0e0d0c-0b0a-4908-8706-050403020102";
        pending(
                v2(ban(BAN, PLAYER, null, NOW - 60_000), "permanent", "", "Cheating", ""),
                ban(TIMED, OTHER, null, NOW - 60_000),
                v2(ban(withToken, PLAYER, null, NOW - 60_000), "permanent", "perm", "Cheating", ""));

        StaffBans.Commands commands = new StaffBans.Commands("", "tempban %player% %duration% %reason%");
        assertEquals("permanent,timed", commands.terms());
        bans("arena-1", commands).pollOnce().get(5, TimeUnit.SECONDS);

        assertEquals(List.of("tempban Notch perm fly hacks"), dispatched);
        String refused =
                "not run: permanent bans need cloud.staff-ban.command, or a permanent length set in the ban policy";
        assertResult(resultFor(BAN), false, refused);
        assertResult(resultFor(TIMED), false, refused);
    }

    @Test
    void oneCommandWithADurationRunsTimedPermanentAndServerBans() throws Exception {
        String third = "2f0e0d0c-0b0a-4908-8706-050403020102";
        pending(
                v2(ban(TIMED, OTHER, 2592000L, NOW - 60_000), "timed", "30d", "Cheating", "-s"),
                v2(ban(BAN, PLAYER, null, NOW - 60_000), "permanent", "", "Cheating", ""),
                v2(ban(third, PLAYER, null, NOW - 60_000), "server", "", "Cheating", "-s"));

        bans("arena-1", new StaffBans.Commands("litebans:ban %silent% %uuid% %duration% %reason%", ""))
                .pollOnce()
                .get(5, TimeUnit.SECONDS);

        assertEquals(
                List.of(
                        "litebans:ban -s " + PLAYER + " fly hacks",
                        "litebans:ban -s " + OTHER + " 30d fly hacks",
                        "litebans:ban " + PLAYER + " fly hacks"),
                dispatched.stream().sorted().toList());
        assertEquals(
                query(
                        "permanent,timed,server",
                        "permanent",
                        "arena-1",
                        "duration,reason,silent,uuid",
                        "bad382ba09940ec3"),
                seen.get(0).uri());
    }

    @Test
    void aClaimAnsweredWithABanNoCommandHereRunsIsReportedNotRun() throws Exception {
        JsonObject answered = v2(ban(BAN, PLAYER, 3600L, NOW - 60_000), "timed", "1h", "Fly", "");
        JsonObject reply = new JsonObject();
        reply.addProperty("leaseSeconds", 60);
        reply.add("ban", answered);
        claimReply = reply.toString();
        pending(ban(BAN, PLAYER, null, NOW - 60_000));

        bans("arena-1", new StaffBans.Commands("ban %player% %reason%", ""))
                .pollOnce()
                .get(5, TimeUnit.SECONDS);

        assertTrue(dispatched.isEmpty());
        assertResult(
                results().get(0),
                false,
                "not run: no command here runs timed bans: put %duration% in temp-command or command");
    }

    /**
     * One command for every ban, with neither a length nor a reason and with brackets that are plain text. It runs no
     * ban staff picked a length for, which could turn out permanent.
     */
    @Test
    void aNetworksOwnCommandRunsWithTheStaffMembersNameAndItsBracketsAsTheyAre() throws Exception {
        String own = "/guard ban-staff %player% %staff% [Shield] Cheating";
        String timed = "2f0e0d0c-0b0a-4908-8706-050403020102";
        pending(ban(BAN, PLAYER, null, NOW - 60_000), ban(timed, PLAYER, 3600L, NOW - 60_000));

        bans("arena-1", new StaffBans.Commands(own, own)).pollOnce().get(5, TimeUnit.SECONDS);

        String ran = "guard ban-staff Notch Mod [Shield] Cheating";
        assertEquals(List.of(ran), dispatched);
    }

    @Test
    void noCommandSetSendsNothing() throws Exception {
        CloudSettings settings = new CloudSettings(base(), KEY, "{server}", "arena-1", List.of(5), false);

        StaffBans.configure(settings, StaffBans.Commands.NONE, "arena-1", false);
        StaffBans.configure(settings, new StaffBans.Commands("ban %player%", ""), null, false);
        Thread.sleep(200);

        assertTrue(seen.isEmpty());
        assertFalse(StaffBans.Commands.NONE.any());
    }

    private static void waitFor(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("timed out");
            Thread.sleep(10);
        }
    }
}
