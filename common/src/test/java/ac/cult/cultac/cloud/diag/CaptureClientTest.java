package ac.cult.cultac.cloud.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CaptureClientTest {
    private static final String KEY = "intake-secret-123";
    /** The key as a JSON string can carry it, its first character escaped. */
    private static final String ESCAPED = "\\u0069" + KEY.substring(1);

    private static final UUID PLAYER = UUID.fromString("6a1f3c2e-5b4d-4e8f-9a0b-1c2d3e4f5a6b");

    private record Seen(String method, String uri, String authorization, String body) {}

    private HttpServer server;
    private final ExecutorService calls = Executors.newSingleThreadExecutor(task -> new Thread(task, "capture-call"));
    private final List<Seen> seen = new ArrayList<>();
    private volatile int status = 200;
    private volatile String answer = "{}";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            synchronized (seen) {
                seen.add(new Seen(
                        exchange.getRequestMethod(),
                        exchange.getRequestURI().toString(),
                        exchange.getRequestHeaders().getFirst("Authorization"),
                        body));
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, status == 204 ? -1 : bytes.length);
            if (status != 204) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        calls.shutdownNow();
    }

    private CaptureClient client() {
        return new CaptureClient(
                "http://127.0.0.1:" + server.getAddress().getPort(), KEY, HttpClient.newHttpClient(), calls);
    }

    @Test
    void startPostsThePlayerMinutesReasonAndStaffWithTheKeyInTheHeaderOnly() throws Exception {
        answer = "{\"player\":\"" + PLAYER + "\",\"until\":\"2026-12-09T12:10:00Z\",\"cutSeconds\":60,\"active\":2}";
        CaptureClient.Reply reply =
                client().start(PLAYER, 15, "  flies near spawn ", "Mod").get(10, TimeUnit.SECONDS);

        assertTrue(reply.ok());
        Seen request = seen.getFirst();
        assertEquals("POST", request.method());
        assertEquals("/api/v1/diag/capture", request.uri());
        assertEquals("Bearer " + KEY, request.authorization());
        JsonObject body = JsonParser.parseString(request.body()).getAsJsonObject();
        assertEquals(PLAYER.toString(), body.get("player").getAsString());
        assertEquals(15, body.get("minutes").getAsInt());
        assertEquals("flies near spawn", body.get("reason").getAsString());
        assertEquals("Mod", body.get("by").getAsString());
        assertFalse(request.body().contains(KEY));

        CaptureClient.Started started = CaptureClient.started(reply.body());
        assertEquals(new CaptureClient.Started("2026-12-09T12:10:00Z", 60, 2), started);
    }

    @Test
    void aBlankReasonIsLeftOutAndALongOneIsCut() throws Exception {
        client().start(PLAYER, 10, " ", "CONSOLE").get(10, TimeUnit.SECONDS);
        client().start(PLAYER, 10, "x".repeat(300), "CONSOLE").get(10, TimeUnit.SECONDS);
        assertFalse(JsonParser.parseString(seen.get(0).body()).getAsJsonObject().has("reason"));
        assertEquals(
                CaptureClient.MAX_REASON,
                JsonParser.parseString(seen.get(1).body())
                        .getAsJsonObject()
                        .get("reason")
                        .getAsString()
                        .length());
    }

    @Test
    void listAndStopUseTheirEndpoints() throws Exception {
        answer = "[{\"player\":\"" + PLAYER + "\",\"until\":1765282200000,\"reason\":\"review\",\"by\":\"Mod\","
                + "\"cutSeconds\":0},{\"player\":\"x\"},7]";
        List<CaptureClient.Live> live =
                CaptureClient.live(client().list().get(10, TimeUnit.SECONDS).body());
        assertEquals(
                List.of(
                        new CaptureClient.Live(PLAYER.toString(), "1765282200000", "review", "Mod", 0),
                        new CaptureClient.Live("x", "", "", "", null)),
                live);
        assertEquals("GET", seen.getFirst().method());
        assertEquals("/api/v1/diag/capture", seen.getFirst().uri());

        status = 204;
        CaptureClient.Reply stopped = client().stop(PLAYER).get(10, TimeUnit.SECONDS);
        assertTrue(stopped.ok());
        assertEquals("DELETE", seen.get(1).method());
        assertEquals("/api/v1/diag/capture/" + PLAYER, seen.get(1).uri());
        assertEquals("Bearer " + KEY, seen.get(1).authorization());
    }

    @Test
    void refusalsKeepTheirStatusAndTheKeyNeverReachesTheirText() throws Exception {
        status = 400;
        answer = "{\"message\":\"minutes must be 1..60, key " + ESCAPED + "\"}";
        CaptureClient.Reply invalid = client().start(PLAYER, 10, null, "Mod").get(10, TimeUnit.SECONDS);
        assertEquals(400, invalid.status());
        assertFalse(invalid.ok());
        assertEquals("minutes must be 1..60, key <api-key>", invalid.said());
        assertFalse(invalid.body().contains(KEY));

        status = 403;
        answer = "forbidden for " + KEY;
        CaptureClient.Reply forbidden = client().list().get(10, TimeUnit.SECONDS);
        assertEquals(403, forbidden.status());
        assertEquals("forbidden for <api-key>", forbidden.said());

        status = 409;
        answer = "{\"error\":\"limit\",\"active\":[\"" + PLAYER + "\",{\"player\":\"" + ESCAPED + "\"},{\"until\":1}]}";
        CaptureClient.Reply limit = client().start(PLAYER, 10, null, "Mod").get(10, TimeUnit.SECONDS);
        assertEquals(409, limit.status());
        assertEquals(List.of(PLAYER.toString(), "<api-key>", ""), limit.activePlayers());
    }

    @Test
    void unreadableAnswersGiveNothing() {
        assertEquals(new CaptureClient.Started("", null, null), CaptureClient.started("not json"));
        assertEquals(List.of(), CaptureClient.live("{\"nope\":1}"));
        assertEquals(List.of(), CaptureClient.activePlayers("<html>"));
        assertNull(CaptureClient.started("{\"cutSeconds\":\"60\"}").cutSeconds());
    }
}
