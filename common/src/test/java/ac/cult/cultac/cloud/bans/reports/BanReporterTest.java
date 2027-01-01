package ac.cult.cultac.cloud.bans.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.CloudSettings;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class BanReporterTest {
    private static final long MINUTE = TimeUnit.MINUTES.toMillis(1);

    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final List<String> keys = new CopyOnWriteArrayList<>();
    private final List<String> taken = new CopyOnWriteArrayList<>();
    private final List<Long> waits = new ArrayList<>();
    private final List<ReportedBan> bans = new ArrayList<>();
    private final List<ReportedUnban> unbans = new ArrayList<>();
    private volatile String asked = "{\"on\":true,\"pollSeconds\":60,\"reads\":true}";
    private volatile int askStatus = 200;
    private volatile int postStatus = 202;
    private volatile String refusedId;
    private volatile boolean latest = true;
    private volatile String stopAt;
    private final List<String> said = new ArrayList<>();
    private int opened;
    private int followed;
    private int stores;
    private HttpServer http;
    private BanReporter reporter;

    private final BanSource source = new BanSource() {
        @Override
        public String plugin() {
            return "Lite Bans";
        }

        @Override
        public String store() {
            stores++;
            return "abc";
        }

        @Override
        public Reader open() {
            opened++;
            return new Reader() {
                @Override
                public Changes next(long now) {
                    return new Changes(
                            List.copyOf(bans.subList(0, Math.min(MOST, bans.size()))), List.copyOf(unbans));
                }

                @Override
                public void follow(long now) {
                    followed++;
                }

                @Override
                public void delivered() {
                    bans.subList(0, Math.min(MOST, bans.size())).clear();
                    unbans.clear();
                }
            };
        }
    };

    @BeforeEach
    void serve() throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", exchange -> {
            try (exchange) {
                calls.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
                keys.add(exchange.getRequestHeaders().getFirst("Authorization"));
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if (exchange.getRequestURI().getPath().equals(stopAt)) latest = false;
                if (exchange.getRequestMethod().equals("GET")) {
                    byte[] answer = asked.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(askStatus, answer.length);
                    exchange.getResponseBody().write(answer);
                    return;
                }
                if (postStatus == 429) exchange.getResponseHeaders().add("Retry-After", "90");
                boolean refused = refusedId != null && body.contains('"' + refusedId + '"');
                if (postStatus == 202 && !refused) {
                    JsonObject rows = JsonParser.parseString(body).getAsJsonObject();
                    for (String list : rows.keySet())
                        for (JsonElement row : rows.getAsJsonArray(list))
                            taken.add(list + " " + row.getAsJsonObject().get("id").getAsString());
                }
                exchange.sendResponseHeaders(refused ? 400 : postStatus, -1);
            }
        });
        http.start();
        reporter = reporter(source);
    }

    /** Past the first ask, which only finds out whether the network wants its bans reported. */
    private void open() throws Exception {
        assertEquals(0, reporter.round());
        assertEquals("GET /api/v1/bans/reporting?server=sky.1&plugin=Lite+Bans&store=", calls.removeFirst());
        assertEquals(0, stores);
    }

    private BanReporter reporter(BanSource from) {
        CloudSettings settings = new CloudSettings(
                "http://127.0.0.1:" + http.getAddress().getPort(), "key", "{server}", "test", List.of(5), false);
        return new BanReporter(settings, "sky.1", () -> from, () -> 10_000, waits::add, () -> latest, said::add);
    }

    @AfterEach
    void stop() {
        http.stop(0);
    }

    private static ReportedBan ban(String id) {
        return new ReportedBan(id, new UUID(0, 1), "Steve", 1_000, null, "Cheating", null, null);
    }

    @Test
    void stoppingDuringTheAskLeavesTheDatabaseAlone() throws Exception {
        stopAt = "/api/v1/bans/reporting";
        reporter.round();
        assertEquals(0, opened);
    }

    @Test
    void stoppingWhilePostingBansDoesNotSendUnbansOrAdvanceTheReader() throws Exception {
        open();
        bans.add(ban("a"));
        unbans.add(new ReportedUnban("a", new UUID(0, 1), 2_000, null, null));
        stopAt = "/api/v1/bans";
        reporter.round();
        assertEquals(List.of("bans a"), taken);
        assertEquals(1, unbans.size());
    }

    @Test
    void stoppingWhileABatchIsRefusedDoesNotSendItsHalves() throws Exception {
        open();
        bans.add(ban("a"));
        bans.add(ban("b"));
        refusedId = "b";
        stopAt = "/api/v1/bans";
        reporter.round();
        assertEquals(2, calls.size());
        assertEquals(2, bans.size());
    }

    @Test
    void asksThenReportsBansAndUnbans() throws Exception {
        open();
        bans.add(ban("a"));
        unbans.add(new ReportedUnban("a", new UUID(0, 1), 2_000, "Mod", null));
        assertEquals(MINUTE, reporter.round());
        assertEquals("GET /api/v1/bans/reporting?server=sky.1&plugin=Lite+Bans&store=abc", calls.getFirst());
        assertEquals(List.of("bans a", "unbans a"), taken);
        assertTrue(keys.stream().allMatch("Bearer key"::equals));
        assertEquals(MINUTE, reporter.round());
        assertEquals(1, opened);
        assertEquals("Lite Bans bans are reported", said.getLast());
    }

    @Test
    void statusReflectsAnUnansweredPollAndRecovers() throws Exception {
        open();
        reporter.round();
        assertEquals("Lite Bans bans are reported", said.getLast());
        askStatus = 503;
        assertEquals(MINUTE, reporter.round());
        assertTrue(said.getLast().contains("HTTP 503"), said.getLast());
        askStatus = 200;
        reporter.round();
        assertEquals("Lite Bans bans are reported", said.getLast());
    }

    @Test
    void statusDoesNotClaimSuccessWhileABatchIsWaiting() throws Exception {
        open();
        bans.add(ban("a"));
        postStatus = 429;
        assertEquals(90_000, reporter.round());
        assertTrue(said.getLast().contains("HTTP 429"), said.getLast());
        postStatus = 202;
        reporter.round();
        assertEquals("Lite Bans bans are reported", said.getLast());
        assertEquals(List.of("bans a"), taken);
    }

    @Test
    void readsNothingUntilTheNetworkWantsItAndFollowsWhileAnotherServerReports() throws Exception {
        bans.add(ban("a"));
        asked = "{\"on\":false,\"pollSeconds\":120,\"reads\":true}";
        assertEquals(2 * MINUTE, reporter.round());
        assertEquals(0, stores);
        assertEquals(0, opened);
        asked = "{\"on\":true,\"pollSeconds\":60,\"reads\":false}";
        assertEquals(0, reporter.round());
        assertEquals(MINUTE, reporter.round());
        assertTrue(taken.isEmpty());
        assertEquals(1, followed);
        assertEquals(List.of("", "Lite Bans bans are reported by another server"), said);
        asked = "{\"on\":true,\"pollSeconds\":60}";
        reporter.round();
        assertEquals(List.of("bans a"), taken);
        assertEquals(1, opened);
    }

    @Test
    void withoutABanPluginItSaysSoAndAsksRarely() throws Exception {
        assertEquals(5 * MINUTE, reporter(null).round());
        assertEquals("GET /api/v1/bans/reporting?server=sky.1&plugin=&store=", calls.getFirst());
    }

    @Test
    void leavesAServiceWithoutBanReportsAlone() throws Exception {
        askStatus = 404;
        assertEquals(60 * MINUTE, reporter.round());
        askStatus = 500;
        assertEquals(MINUTE, reporter.round());
        assertEquals(2 * MINUTE, reporter.round());
    }

    @Test
    void theSameBatchGoesAgainAfterAFailure() throws Exception {
        open();
        bans.add(ban("a"));
        postStatus = 503;
        assertEquals(MINUTE, reporter.round());
        assertEquals(2 * MINUTE, reporter.round());
        postStatus = 429;
        assertEquals(4 * MINUTE, reporter.round());
        postStatus = 202;
        assertEquals(MINUTE, reporter.round());
        bans.add(ban("b"));
        postStatus = 429;
        assertEquals(90_000, reporter.round());
        postStatus = 202;
        bans.clear();
        assertEquals(List.of("bans a"), taken);
    }

    @Test
    void oneRowTheServiceCannotTakeCostsThatRowAlone() throws Exception {
        open();
        for (String id : List.of("a", "b", "bad", "c", "d")) bans.add(ban(id));
        refusedId = "bad";
        assertEquals(MINUTE, reporter.round());
        assertEquals(List.of("bans a", "bans b", "bans c", "bans d"), taken);
        assertTrue(bans.isEmpty());
    }

    @Test
    void aLongListIsSpacedOut() throws Exception {
        open();
        for (int i = 0; i < 6 * BanSource.MOST; i++) bans.add(ban("ban-" + i));
        assertEquals(0, reporter.round());
        assertEquals(5 * BanSource.MOST, taken.size());
        assertEquals(List.of(BanSource.MOST * BanReporter.ROW_MILLIS), waits.stream().distinct().toList());
        assertEquals(5, waits.size());
        assertFalse(bans.isEmpty());
    }
}
