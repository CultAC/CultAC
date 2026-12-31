package ac.cult.cultac.cloud.bans;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.CloudModule;
import ac.cult.cultac.cloud.CloudSettings;
import ac.cult.cultac.manager.BanCause;
import ac.cult.cultac.manager.FlagServer;
import ac.cult.cultac.manager.config.TestConfigFiles;
import ac.cult.cultac.manager.config.managed.TestRevisions;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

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
                            UUID.randomUUID(), null, "Example", "example.id", "Group", 42, List.of())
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
        var row = PunishmentBans.body(player, "smp", "Example", "example.id", "First group", 42, List.of());
        assertEquals("First group", row.get("group").getAsString());
        assertEquals("example.id", row.get("checkKey").getAsString());
        assertEquals("Example", row.get("check").getAsString());
        assertEquals("ban", row.get("type").getAsString());
        assertEquals("auto", row.get("by").getAsString());
        assertEquals("smp", row.get("server").getAsString());
        assertTrue(row.get("ref").getAsString().startsWith("cultac:"));
        assertEquals(player.toString(), row.get("player").getAsString());
        assertFalse(row.has("command"));
        assertFalse(row.has("checks"));
        var unknown = PunishmentBans.body(player, null, null, "", "Second", 42, List.of());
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
    void namesAnExactCloudCheckAsTheServiceShowsItAmongTheChecksAlone() {
        var row = PunishmentBans.body(
                UUID.randomUUID(),
                null,
                "CloudAutomation",
                "cult.cloud.automation",
                "Cloud",
                42,
                List.of(
                        new BanCause("Chest Stealer 1", "cult.cloud.automation", 2),
                        new BanCause("AimAssist 1", "cult.cloud.combat", 1),
                        new BanCause("Two\nLines", "cult.cloud.combat", 1),
                        new BanCause("CloudCombat", "cult.cloud.combat", 3)));
        assertEquals("CloudAutomation", row.get("check").getAsString());
        assertEquals("cult.cloud.automation", row.get("checkKey").getAsString());
        assertEquals(
                "[{\"check\":\"CloudCombat\",\"checkKey\":\"cult.cloud.combat\",\"flags\":3},"
                        + "{\"check\":\"Chest Stealer 1\",\"checkKey\":\"cult.cloud.automation\",\"flags\":2},"
                        + "{\"check\":\"AimAssist 1\",\"checkKey\":\"cult.cloud.combat\",\"flags\":1}]",
                row.get("checks").toString());
    }

    /** A service that takes letters, digits, dots, dashes and underscores as a check answers anything else with 400. */
    @Test
    @Timeout(60)
    void aBanForAnExactCloudCheckReachesAServiceThatKnowsOnlyItsCategory(@TempDir Path folder) throws Exception {
        List<JsonObject> taken = new CopyOnWriteArrayList<>();
        List<String> refused = new CopyOnWriteArrayList<>();
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", exchange -> {
            try (exchange) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if (!exchange.getRequestURI().getPath().equals("/api/v1/actions")) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                JsonObject row = JsonParser.parseString(body).getAsJsonObject();
                boolean known = row.get("check").getAsString().matches("[A-Za-z0-9._-]{0,64}");
                if (known) taken.add(row);
                else refused.add(body);
                exchange.sendResponseHeaders(known ? 202 : 400, -1);
            }
        });
        http.start();
        TestConfigFiles.read(folder, "en");
        Path config = folder.resolve("config.yml");
        TestRevisions.write(
                config, "cloud.url", "http://127.0.0.1:" + http.getAddress().getPort());
        TestRevisions.write(config, "cloud.api-key", "test");
        TestRevisions.write(config, "cloud.proxy-id", "smp");
        Files.writeString(folder.resolve("punishments.yml"), """
            Punishments:
              Cloud:
                checks: ['=cloud:AimAssist 1']
                commands: ['1:1 ban %player%']
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        try (FlagServer server = new FlagServer(TestConfigFiles.read(folder, "en"))) {
            CloudModule.configReloaded();
            server.cloud("CloudCombat", "AimAssist 1");
            while (taken.isEmpty() && refused.isEmpty()) Thread.sleep(5);
        } finally {
            CloudModule.configReloaded();
            http.stop(0);
        }
        assertEquals(List.of(), refused);
        assertEquals("CloudCombat", taken.getFirst().get("check").getAsString());
        assertEquals("cult.cloud.combat", taken.getFirst().get("checkKey").getAsString());
        assertEquals(
                "[{\"check\":\"AimAssist 1\",\"checkKey\":\"cult.cloud.combat\",\"flags\":1}]",
                taken.getFirst().get("checks").toString());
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
