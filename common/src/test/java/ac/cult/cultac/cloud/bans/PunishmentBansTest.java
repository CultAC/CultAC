package ac.cult.cultac.cloud.bans;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.CloudSettings;
import ac.cult.cultac.manager.BanCause;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class PunishmentBansTest {
    @Test
    void retryPostsTheSameReportAndStopsWhenDisabled() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> bodies = new CopyOnWriteArrayList<>();
        http.createContext("/api/v1/actions", exchange -> {
            try (exchange) {
                bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.sendResponseHeaders(bodies.size() == 1 ? 503 : 202, -1);
            }
        });
        http.start();
        try {
            CloudSettings settings = new CloudSettings(
                    "http://127.0.0.1:" + http.getAddress().getPort(), "test", "{server}", "test", List.of(5), false);
            String body = PunishmentBans.body(
                            UUID.randomUUID(), null, "Example", "example.id", "Group", "ban", 42, List.of())
                    .toString();
            assertEquals(
                    202, PunishmentBans.post(settings, body, () -> true, true).get(10, TimeUnit.SECONDS));
            assertEquals(
                    PunishmentBans.NOT_SENT, PunishmentBans.post(settings, body, () -> false, true).join());
            assertEquals(List.of(body, body), bodies);
        } finally {
            http.stop(0);
        }
    }

    @Test
    void reportsTheBanWithItsGroupAndCheck() {
        UUID player = UUID.randomUUID();
        var row = PunishmentBans.body(player, "smp", "Example", "example.id", "First group", "tempban", 42, List.of());
        assertEquals("First group", row.get("group").getAsString());
        assertEquals("example.id", row.get("checkKey").getAsString());
        assertEquals("Example", row.get("check").getAsString());
        assertEquals("tempban", row.get("type").getAsString());
        assertEquals("auto", row.get("by").getAsString());
        assertEquals("smp", row.get("server").getAsString());
        assertTrue(row.get("ref").getAsString().startsWith("cultac:"));
        assertEquals(player.toString(), row.get("player").getAsString());
        assertFalse(row.has("command"));
        assertFalse(row.has("checks"));
        var unknown = PunishmentBans.body(player, null, null, "", "Second", "ban", 42, List.of());
        assertEquals("", unknown.get("check").getAsString());
        assertEquals("ban", unknown.get("type").getAsString());
        assertFalse(unknown.has("server"));
    }

    @Test
    void namesEveryCheckOfTheGroupWithItsFlagsMostFirst() {
        var row = PunishmentBans.body(
                UUID.randomUUID(),
                null,
                "Timer",
                "timer",
                "Movement",
                "ban",
                42,
                List.of(
                        new BanCause("Timer", "timer", 4),
                        new BanCause("Simulation", "simulation", 12),
                        new BanCause("Bad name", "bad", 3),
                        new BanCause("Phase", "bad key!", 2),
                        new BanCause("Simulation", "simulation", 1),
                        new BanCause("Idle", "idle", 0)));
        assertEquals(
                "[{\"check\":\"Simulation\",\"checkKey\":\"simulation\",\"flags\":13},"
                        + "{\"check\":\"Timer\",\"checkKey\":\"timer\",\"flags\":4},"
                        + "{\"check\":\"Phase\",\"flags\":2}]",
                row.get("checks").toString());
    }

    @Test
    void namesAtMostTheChecksTheServiceTakes() {
        List<BanCause> causes = new ArrayList<>();
        for (int i = 0; i < PunishmentBans.MAX_CAUSES + 5; i++)
            causes.add(new BanCause("Check" + i, "check" + i, i + 1));
        var checks = PunishmentBans.checks(causes);
        assertEquals(PunishmentBans.MAX_CAUSES, checks.size());
        assertEquals(
                "Check" + (PunishmentBans.MAX_CAUSES + 4),
                checks.get(0).getAsJsonObject().get("check").getAsString());
    }
}
