package ac.cult.cultac.cloud.history;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HistoryClientTest {
    private static final String KEY = "intake-secret-123";
    private static final UUID PLAYER = UUID.fromString("6a1f3c2e-5b4d-4e8f-9a0b-1c2d3e4f5a6b");
    private static final UUID SESSION = UUID.fromString("0f0e0d0c-0b0a-4908-8706-050403020100");

    private record Seen(String method, String uri, String authorization) {}

    private HttpServer server;
    private final ExecutorService calls = Executors.newSingleThreadExecutor(task -> new Thread(task, "history-call"));
    private final List<Seen> seen = new ArrayList<>();
    private volatile int status = 200;
    private volatile String answer = "{}";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            synchronized (seen) {
                seen.add(new Seen(
                        exchange.getRequestMethod(),
                        exchange.getRequestURI().toString(),
                        exchange.getRequestHeaders().getFirst("Authorization")));
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        calls.shutdownNow();
    }

    @Test
    void readsAFindingPageWithItsCursor() throws Exception {
        answer = "{\"player\":\"" + PLAYER + "\",\"session\":\"" + SESSION + "\",\"findings\":["
                + "{\"at\":1793140100000,\"tick\":1234,\"source\":\"engine\",\"check\":\"Reach\",\"value\":3.0,"
                + "\"detail\":\"distance=3.41\",\"extra\":[1]},"
                + "{\"at\":1793140200000,\"check\":\"killaura\"}],\"next\":\"c/2+=\"}";

        HistoryClient.Findings page =
                client().findings(PLAYER, SESSION, "a b&c", 200).get(10, TimeUnit.SECONDS);

        assertEquals("c/2+=", page.next());
        assertEquals(
                new HistoryClient.Finding(1793140100000L, 1234, "engine", "Reach", 3.0, "distance=3.41"),
                page.findings().get(0));
        assertEquals(
                new HistoryClient.Finding(1793140200000L, 0, "", "killaura", 0, ""),
                page.findings().get(1));
        assertEquals(
                "/api/v1/players/" + PLAYER + "/sessions/" + SESSION + "/findings?limit=200&after=a+b%26c",
                seen.get(0).uri());
        assertEquals("Bearer " + KEY, seen.get(0).authorization());

        answer = "{\"findings\":[],\"next\":null}";
        HistoryClient.Findings last =
                client().findings(PLAYER, SESSION, null, 9999).get(10, TimeUnit.SECONDS);
        assertNull(last.next());
        assertEquals(
                "/api/v1/players/" + PLAYER + "/sessions/" + SESSION + "/findings?limit=500",
                seen.get(1).uri());
    }

    @Test
    void anOkAnswerForgetsTheForbiddenOne() throws Exception {
        AtomicLong now = new AtomicLong();
        HistoryClient client = new HistoryClient(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                KEY,
                HttpClient.newHttpClient(),
                calls,
                now::get);
        status = 403;
        failure(() -> client.sessions(PLAYER, null, 10).get(10, TimeUnit.SECONDS));
        status = 200;
        answer = "{\"total\":0,\"sessions\":[]}";
        now.addAndGet(HistoryClient.REFUSAL_MEMORY.toNanos());

        assertEquals(0, client.sessions(PLAYER, null, 10).get(10, TimeUnit.SECONDS).total());
        now.set(0);
        assertFalse(client.refused());
    }

    @Test
    void anUnreadableAnswerIsAFailureWithStatusOk() {
        List<String> sessionAnswers = List.of(
                "<html>oops</html>",
                "[]",
                "{\"sessions\":[]}",
                "{\"total\":1}",
                "{\"total\":1,\"sessions\":{}}",
                "{\"total\":\"x\",\"sessions\":[]}",
                "{\"total\":1,\"sessions\":[{\"session\":\"not-a-uuid\",\"started\":1}]}",
                "{\"total\":1,\"sessions\":[{\"session\":\"" + SESSION + "\"}]}",
                "{\"total\":1,\"sessions\":[1]}",
                "[".repeat(100_000));
        for (String body : sessionAnswers) {
            answer = body;
            HistoryClient.Failure failure =
                    failure(() -> client().sessions(PLAYER, null, 10).get(10, TimeUnit.SECONDS));
            assertEquals(200, failure.status(), body.substring(0, Math.min(40, body.length())));
        }
        for (String body : List.of("{}", "{\"findings\":[{\"check\":\"Reach\"}]}", "{\"findings\":[{\"at\":1}]}")) {
            answer = body;
            HistoryClient.Failure failure =
                    failure(() -> client().findings(PLAYER, SESSION, null, 10).get(10, TimeUnit.SECONDS));
            assertEquals(200, failure.status(), body);
        }
    }

    @Test
    void missingOptionalFieldsTakeTheirDefaults() {
        HistoryClient.Sessions page = HistoryClient.readSessions("{\"total\":3,\"sessions\":[{\"session\":\"" + SESSION
                + "\",\"started\":100,\"ended\":250,\"checks\":[{\"check\":\"Timer\",\"flags\":4},"
                + "{\"check\":\"Reach\",\"flags\":2}]}]}");

        HistoryClient.Session session = page.sessions().get(0);
        assertNull(page.next());
        assertEquals(250, session.lastSeen());
        assertEquals("", session.endReason());
        assertEquals("", session.agentVersion());
        assertNull(session.server());
        assertNull(session.brand());
        assertEquals(0, session.protocol());
        assertEquals(6, session.findings());
        assertEquals("", session.checks().get(0).source());
    }

    @Test
    void anOversizedAnswerFails() {
        answer = "{\"total\":1,\"sessions\":[],\"pad\":\"" + "x".repeat(HistoryClient.MAX_BODY) + "\"}";
        ExecutionException failed = assertThrows(
                ExecutionException.class,
                () -> client().sessions(PLAYER, null, 10).get(20, TimeUnit.SECONDS));
        assertFalse(failed.getCause() instanceof HistoryClient.Failure);
    }

    private interface Call {
        Object get() throws Exception;
    }

    private static HistoryClient.Failure failure(Call call) {
        ExecutionException failed = assertThrows(ExecutionException.class, call::get);
        return assertInstanceOf(HistoryClient.Failure.class, failed.getCause());
    }

    private HistoryClient client() {
        return new HistoryClient(
                "http://127.0.0.1:" + server.getAddress().getPort(), KEY, HttpClient.newHttpClient(), calls);
    }
}
