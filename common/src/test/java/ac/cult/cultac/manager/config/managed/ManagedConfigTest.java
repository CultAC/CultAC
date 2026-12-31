package ac.cult.cultac.manager.config.managed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.manager.FlagServer;
import ac.cult.cultac.manager.FlagServer.ParsedCommandText;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.manager.config.TestConfigFiles;
import ac.cult.cultac.manager.config.managed.ManagedConfig.Refused;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** What a server runs of a revision over its own files. */
@Timeout(300)
class ManagedConfigTest {
    private static final String ID = "ab".repeat(32);

    @TempDir
    Path folder;

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    static JsonElement resource(String name) throws IOException {
        try (InputStream in = ManagedConfigTest.class.getResourceAsStream("/managed-config/" + name)) {
            return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    static Revision revision(boolean files, Map<String, Object> values) {
        // As it comes over the wire, so numbers have the types the plugin reads them as.
        JsonObject json = new JsonObject();
        json.addProperty("revision", ID);
        json.addProperty("number", 7);
        json.addProperty("base", files ? "files" : "default");
        json.add("values", ConfigValues.json(values));
        return Revision.read(JsonParser.parseString(json.toString()).getAsJsonObject());
    }

    /** The files in the folder with {@code revision} over them. */
    private ConfigManagerFileImpl run(Revision revision) throws Refused {
        ConfigManagerFileImpl config = TestConfigFiles.read(folder, "en");
        config.manage(ManagedConfig.of(revision, config.serverFiles()));
        return config;
    }

    private void write(String file, String yaml) throws IOException {
        Files.createDirectories(folder);
        Files.writeString(folder.resolve(file), yaml);
    }

    // ---------------------------------------------------------------- the service's cases

    @Test
    void theServiceAndThisServerRefuseTheSameValuesInTheSameWords() throws Exception {
        TestConfigFiles.read(folder, "en");
        FilesReportTest.set(folder.resolve("config.yml"), "cloud.remote-config-commands", List.of("warn"));
        ServerFiles files = TestConfigFiles.read(folder, "en").serverFiles();
        ConfigChecker checker = new ConfigChecker(ConfigRules.get());
        int refused = 0;
        for (JsonElement each : resource("refused-cases.json").getAsJsonArray()) {
            JsonObject item = each.getAsJsonObject();
            String key = item.get("key").getAsString();
            String message = item.get("message").getAsString();
            if (item.has("only")) {
                // What only the service knows is no refusal here: a cloud check it tests, or a key this build lacks.
                boolean fine = !checker.known(key)
                        || checker.refusal(key, ConfigValues.read(item.get("value")), files.checked()) == null;
                assertTrue(fine, item.toString());
                continue;
            }
            JsonObject values = new JsonObject();
            values.addProperty("g:strong:on", true);
            values.addProperty("g:strong:name", "Strong");
            if (item.has("with"))
                item.getAsJsonObject("with").entrySet().forEach(with -> values.add(with.getKey(), with.getValue()));
            values.add(key, item.get("value"));
            JsonObject revision = new JsonObject();
            revision.addProperty("revision", ID);
            revision.addProperty("number", 1);
            revision.addProperty("base", "default");
            revision.add("values", values);
            if (message.equals("This value can't be read.")) {
                assertThrows(IllegalArgumentException.class, () -> Revision.read(revision), item.toString());
            } else if (key.equals("update.build")) {
                // The service takes no value of it at all, and this server says what is wrong with this one.
                assertNotNull(checker.refusal(key, ConfigValues.read(item.get("value")), files.checked()));
            } else {
                Refused reasons = assertThrows(
                        Refused.class, () -> ManagedConfig.of(Revision.read(revision), files), item.toString());
                assertEquals(List.of(message), List.copyOf(reasons.reasons().values()), item.toString());
            }
            refused++;
        }
        assertTrue(refused > 70, refused + " cases");
    }

    @Test
    void anAnswerOfTheServiceIsRunAsItIs() throws Exception {
        write("punishments.yml", """
            Punishments:
              AutoBans:
                remove-violations-after: 600
                checks: ["=PlayerReach", "CloudCombat"]
                commands: ["5:0 ban %player% Cheating"]
              Warnings:
                checks: ["Post"]
                commands: ["3:0 staffwarn %player%", "10:5 kick %player% Cheating"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        Revision revision =
                Revision.read(resource("pending-files.json").getAsJsonObject().getAsJsonObject("config"));
        ConfigManagerFileImpl config = run(revision);
        ManagedConfig managed = config.managed();
        assertEquals(List.of("client-mod-probe"), managed.skipped());
        assertEquals(List.of("acme", "cult"), config.getStringListElse("command-aliases", List.of()));
        assertEquals(List.of(), managed.kept());
        assertEquals("&6Acme &8»", config.getStringElse("prefix", ""));
        assertEquals("Speed", config.getStringElse("TimerA.displayname", ""));
        assertEquals("Plays faster than the game allows", config.getStringElse("TimerA.description", ""));
        assertEquals(List.of(key("Post")), config.getStringListElse(BaseConfigManager.CHECKS_OFF_KEY, List.of()));
        assertEquals(Set.of("c:aimassist2"), managed.cloudOff());
        assertEquals(Set.of(0, 1), managed.punishments().changed());
        assertEquals(
                List.of("autobans", "n48213"),
                managed.punishments().groups().stream().map(group -> group.id()).toList());
        var bans = managed.punishments().groups().getFirst();
        assertEquals("AutoBans", bans.title());
        assertEquals(900, bans.rule().window());
        assertEquals(
                List.of("kick %player% Unfair play", "tempban %player% 7d Cheating"),
                bans.rule().steps().stream().map(step -> step.command()).toList());
        assertEquals(Map.of("PlayerReach", false, "Speed", true), bans.rule().checks());
        assertEquals(Set.of("Timer"), managed.punishments().levels().checks().keySet());
        assertEquals(
                Set.of("c:aimassist4"), managed.punishments().levels().cloud().keySet());
    }

    // ---------------------------------------------------------------- the settings

    @Test
    void aRevisionLeavesTheFilesOnDiskAloneAndEndsWithTheNextReload() throws Exception {
        ConfigManagerFileImpl config = run(revision(true, Map.of("prefix", "pushed", "Reach.threshold", 0.05)));
        assertEquals("pushed", config.getStringElse("prefix", ""));
        assertFalse(Files.readString(folder.resolve("messages.yml")).contains("pushed"));
        assertEquals(0.05, config.getDoubleElse("Reach.threshold", 1));
        config.reload();
        assertNull(config.managed());
        assertEquals("&bCult &8»", config.getStringElse("prefix", ""));
        assertEquals(0.0005, config.getDoubleElse("Reach.threshold", 1));
    }

    @Test
    void oneValueThatIsNotAllowedRefusesTheWholeRevision() {
        Refused refused = assertThrows(
                Refused.class,
                () -> run(revision(
                        true,
                        Map.of("prefix", "pushed", "al:Timer", -1, "webhook", "https://x.example", "al:NoCheck", 1))));
        assertEquals(
                Map.of("al:Timer", "Use at least 0.", "webhook", "This setting stays on your server."),
                refused.reasons());
    }

    @Test
    void aSavedRevisionLosesOnlyWhatNoLongerFitsAndPunishesNobodySooner() throws Exception {
        write("punishments.yml", """
            Punishments:
              Bans:
                checks: ["Timer"]
                commands: ["5:0 ban %player% Cheating"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        TestConfigFiles.read(folder, "en");
        FilesReportTest.set(folder.resolve("config.yml"), "cloud.remote-config-commands", List.of("warn"));
        ServerFiles files = TestConfigFiles.read(folder, "en").serverFiles();
        Map<String, Object> values = new LinkedHashMap<>(Map.of(
                "prefix",
                "pushed",
                "Simulation.threshold",
                0.5,
                "g:bans:min",
                99,
                "g:mine:on",
                true,
                "g:mine:name",
                "Mine",
                "g:mine+Post",
                true,
                "g:mine:steps",
                List.of(Map.of("at", 1, "do", "ban"))));
        ManagedConfig config = ManagedConfig.saved(revision(true, values), files);
        assertEquals(Map.of("prefix", "pushed"), config.settings());
        assertEquals(Set.of("Simulation.threshold", "g:bans:min"), Set.copyOf(config.skipped()));
        assertEquals(Set.of(0), config.punishments().changed(), "a group with a part that does not fit bans nobody");
        assertEquals(
                List.of("mine"),
                config.punishments().groups().stream().map(group -> group.id()).toList());

        values.put("cmd:ban", "gone %player%");
        config = ManagedConfig.saved(revision(true, values), files);
        assertEquals(List.of(), config.punishments().groups().getFirst().rule().steps());
    }

    // ---------------------------------------------------------------- what the server keeps

    private ManagedConfig keeping(List<String> kept, boolean files, Map<String, Object> values) throws Exception {
        TestConfigFiles.read(folder, "en");
        FilesReportTest.set(folder.resolve("config.yml"), "cloud.remote-config-keep", kept);
        return run(revision(files, values)).managed();
    }

    @Test
    void theServerKeepsWhatItsOwnFileSays() throws Exception {
        Map<String, Object> values = new LinkedHashMap<>(Map.of(
                "Simulation.threshold",
                0.002,
                "Simulation.max-ceiling",
                5,
                "Reach.threshold",
                0.002,
                "prefix",
                "pushed",
                "on:Timer",
                false,
                "on:Post",
                false,
                "al:Timer",
                3,
                "g:mine:on",
                true,
                "nm:Timer",
                "Speed"));
        assertEquals(List.of(), keeping(List.of(), true, values).kept());

        ManagedConfig config = keeping(List.of("Simulation", "prefix", "on:Timer"), true, values);
        assertEquals(
                Set.of("Simulation.threshold", "Simulation.max-ceiling", "prefix", "on:Timer"),
                Set.copyOf(config.kept()));
        assertEquals(
                Map.of("Reach.threshold", 0.002, "checks-off", List.of(key("Post")), "TimerA.displayname", "Speed"),
                config.settings());
        assertNotNull(config.punishments());

        // A beginning ends at a dot, and a value the server keeps is not even looked at.
        values.put("Simulation.threshold", "nonsense");
        config = keeping(List.of("Simulation.threshold", "Reach.thresh", "pre"), true, values);
        assertEquals(List.of("Simulation.threshold"), config.kept());
    }

    @Test
    void theServerKeepsItsWholePunishments() throws Exception {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String field : List.of("al", "ae", "dc", "de")) values.put(field + ":Timer", 3);
        values.put("aw:Timer", 60);
        values.put("hi:Timer", false);
        values.put("tx:Timer", "suspected");
        values.put("g:mine:on", true);
        values.put("g:mine+Timer", true);
        values.put("cmd:ban", "ban %player%");
        values.put("prefix", "pushed");
        values.put("on:Timer", false);
        for (boolean files : new boolean[] {true, false}) {
            ManagedConfig config = keeping(List.of("punishments"), files, values);
            assertEquals(List.of("punishments"), config.kept(), "one word stands for all of them");
            assertNull(config.punishments(), "punishments.yml alone decides");
            assertEquals(Map.of("prefix", "pushed", "checks-off", List.of(key("Timer"))), config.settings());
        }
    }

    @Test
    void anEntryThatKeepsNothingIsNamed() throws Exception {
        TestConfigFiles.read(folder, "en");
        FilesReportTest.set(
                folder.resolve("config.yml"),
                "cloud.remote-config-keep",
                List.of(
                        "Simulation.",
                        "alerts",
                        "on:Timer",
                        "on:c:AimAssist1",
                        "punishments",
                        "Simulatio",
                        "on:Tim",
                        "webhook"));
        assertEquals(
                List.of("Simulatio", "on:Tim", "webhook"),
                TestConfigFiles.read(folder, "en").serverFiles().keptForNothing());
    }

    @Test
    void theServersFileSaysWhichCommandsThePortalRuns() throws Exception {
        Map<String, Object> values = Map.of(
                "g:mine:on", true, "g:mine:steps", List.of(Map.of("at", 1, "do", "run", "cmd", "jail %player%")));
        assertEquals(
                1, run(revision(true, values)).managed().punishments().groups().size());
        Map<String, Object> op = Map.of(
                "g:mine:on", true, "g:mine:steps", List.of(Map.of("at", 1, "do", "run", "cmd", "op %player%")));
        assertThrows(Refused.class, () -> run(revision(true, op)));
        FilesReportTest.set(folder.resolve("config.yml"), "cloud.remote-config-commands", List.of());
        assertThrows(Refused.class, () -> run(revision(true, values)));
        FilesReportTest.set(folder.resolve("config.yml"), "cloud.remote-config-commands", List.of("jail"));
        assertEquals(
                1, run(revision(true, values)).managed().punishments().groups().size());
        Map<String, Object> warns = Map.of(
                "g:mine:on", true, "g:mine:steps", List.of(Map.of("at", 1, "do", "run", "cmd", "warn %player%")));
        assertThrows(Refused.class, () -> run(revision(true, warns)));
    }

    // ---------------------------------------------------------------- the punishments

    private void messages() throws IOException {
        TestConfigFiles.read(folder, "en");
        Path messages = folder.resolve("messages.yml");
        FilesReportTest.set(messages, "alerts-format", ParsedCommandText.ALERT + "%check_name% %vl%");
        FilesReportTest.set(messages, "alerts-format-suspected", ParsedCommandText.SUSPECT + "%check_name% %vl%");
        FilesReportTest.set(messages, "alerts-format-proxy", ParsedCommandText.PROXY + "%check_name% %vl%");
    }

    private static List<String> flags(FlagServer server, String check, int flags) {
        server.take();
        List<String> events = new ArrayList<>();
        for (int i = 1; i <= flags; i++) {
            server.flag(check);
            for (String event : server.take()) events.add(i + " " + event);
        }
        return events;
    }

    private static String key(String name) {
        return ServerChecks.named(name).getFirst().stableKey();
    }

    @Test
    void aCheckWithALevelOfItsOwnLeavesTheSharedAlertsButNotThePunishments() throws Exception {
        messages();
        write("punishments.yml", """
            Punishments:
              Speed:
                checks: ["=Timer", "=TickTimer"]
                commands: ["4:0 kick %player%", "4:4 [alert]", "4:4 [proxy]", "1:1 [log]", "4:4 [webhook]"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        try (FlagServer server = new FlagServer(run(revision(true, Map.of("al:Timer", 2, "ae:Timer", 0))))) {
            // By itself at two flags, with the alert to other servers; the kick still counts both checks.
            assertEquals(
                    List.of("1 due [log]", "2 due ALERT Timer 2", "2 due [log]", "2 due PROXY Timer 2", "3 due [log]"),
                    flags(server, key("Timer"), 3));
            assertEquals(
                    List.of("1 due kick Flagged", "1 ran kick Flagged", "1 due [log]", "2 due [log]", "3 due [log]"),
                    flags(server, key("TickTimer"), 3));
            assertEquals(
                    List.of("1 due ALERT TickTimer 4", "1 due PROXY TickTimer 4", "1 due [log]", "1 due [webhook]"),
                    flags(server, key("TickTimer"), 1));
        }
        // Without an own al or ae the alert to other servers stays as the files say.
        try (FlagServer server = new FlagServer(run(revision(true, Map.of("dc:Timer", 1, "hi:Timer", false))))) {
            assertEquals(
                    List.of(
                            "1 due [webhook]",
                            "4 due ALERT Timer 4",
                            "4 due PROXY Timer 4",
                            "4 due kick Flagged",
                            "4 ran kick Flagged",
                            "5 due [webhook]"),
                    flags(server, key("Timer"), 5).stream()
                            .sorted((a, b) -> a.charAt(0) - b.charAt(0))
                            .toList());
        }
    }

    @Test
    void anOwnKeyChangesOnlyWhatItsGroupPunishes() throws Exception {
        messages();
        write("punishments.yml", """
            Punishments:
              Speed:
                remove-violations-after: 600
                checks: ["Timer", "Post"]
                commands: ["3:3 [alert]", "5:0 ban %player% Speed", "2:0 staffwarn %player%"]
              Other:
                checks: ["Timer"]
                commands: ["4:0 kick %player% Other"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("g:speed+Post", false);
        values.put(
                "g:speed:steps",
                List.of(
                        Map.of("at", 1, "do", "kick", "every", 2),
                        Map.of("at", 2, "do", "run", "cmd", "(set on the server)")));
        values.put("cmd:kick", "kick %player% Slow down");
        try (FlagServer server = new FlagServer(run(revision(true, values)))) {
            assertEquals(List.of(), flags(server, key("Post"), 2));
            assertEquals(
                    List.of(
                            "1 due ALERT Timer 1",
                            "1 due kick Flagged Slow down",
                            "1 ran kick Flagged Slow down",
                            "2 due staffwarn Flagged",
                            "2 ran staffwarn Flagged",
                            "3 due kick Flagged Slow down",
                            "3 ran kick Flagged Slow down",
                            "4 due ALERT Timer 4",
                            "4 due kick Flagged Other",
                            "4 ran kick Flagged Other"),
                    flags(server, key("Timer"), 4));
        }
        try (FlagServer server = new FlagServer(run(revision(true, Map.of("g:speed:on", false))))) {
            assertEquals(
                    List.of("3 due ALERT Timer 3", "4 due kick Flagged Other", "4 ran kick Flagged Other"),
                    flags(server, key("Timer"), 5));
            assertTrue(server.checks().get(key("Post")).isEnabled(), "the checks of the group still run");
        }
    }

    /** A command only the server knew comes back from the portal as it is in the file, or as somebody changed it. */
    @Test
    void aCommandOfTheFileIsRunAsItIsAndAsThePortalChangesIt() throws Exception {
        messages();
        write("punishments.yml", """
            Punishments:
              Speed:
                checks: ["Timer"]
                commands: ["1:0 lp user %player% parent add slow", "2:0 staffwarn %player%"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        Map<String, Object> lp = Map.of("at", 1, "do", "run", "cmd", "lp user %player% parent add slow");
        List<Map<String, Object>> same = List.of(lp, Map.of("at", 2, "do", "run", "cmd", "staffwarn %player%"));
        assertNull(run(revision(true, Map.of("g:speed:steps", same))).managed().punishments());
        Map<String, Object> changed = Map.of(
                "g:speed:steps", List.of(lp, Map.of("at", 2, "do", "run", "cmd", "staffwarn %player% Timer")));
        try (FlagServer server = new FlagServer(run(revision(true, changed)))) {
            assertEquals(
                    List.of(
                            "1 due lp user Flagged parent add slow",
                            "1 ran lp user Flagged parent add slow",
                            "2 due staffwarn Flagged Timer",
                            "2 ran staffwarn Flagged Timer"),
                    flags(server, key("Timer"), 2));
        }
        Map<String, Object> more = Map.of(
                "g:speed:steps",
                List.of(Map.of("at", 1, "do", "run", "cmd", "lp user %player% permission set *")));
        assertThrows(Refused.class, () -> run(revision(true, more)));
    }

    /** The checks of a group stand in its file, and a check that may not punish any more is left out of the values. */
    @Test
    void aGroupOfTheFilesMayAskForMoreChecksThanTheValuesName() throws Exception {
        messages();
        write("punishments.yml", """
            Punishments:
              Speed:
                checks: ["Timer", "Post"]
                commands: ["2:0 ban %player% Speed"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        try (FlagServer server = new FlagServer(run(revision(true, Map.of("g:speed:on", true, "g:speed:min", 2))))) {
            assertEquals(List.of(), flags(server, key("Timer"), 3));
            assertEquals(List.of("1 due ban Flagged Speed", "1 ran ban Flagged Speed"), flags(server, key("Post"), 1));
        }
        try (FlagServer server = new FlagServer(run(revision(true, Map.of("g:speed:on", true, "g:speed:min", 3))))) {
            assertEquals(List.of(), flags(server, key("Timer"), 3));
            assertEquals(List.of(), flags(server, key("Post"), 3));
        }
    }

    @Test
    void aServerOnTheDefaultRunsNothingOfItsOwnPunishments() throws Exception {
        messages();
        write("punishments.yml", """
            Punishments:
              Speed:
                checks: ["Timer", "Post"]
                commands: ["1:1 [alert]", "1:0 ban %player% Speed"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        Map<String, Object> values = new LinkedHashMap<>(Map.of(
                "al:Timer",
                2,
                "ae:Timer",
                0,
                "dc:Timer",
                0,
                "hi:Timer",
                false,
                "tx:Timer",
                "suspected",
                "g:off:steps",
                List.of(Map.of("at", 1, "do", "ban")),
                "g:off+Timer",
                true));
        try (FlagServer server = new FlagServer(run(revision(false, values)))) {
            assertEquals(List.of("2 due SUSPECT Timer 2", "2 due PROXY Timer 2"), flags(server, key("Timer"), 4));
            // A check the config says nothing about alerts as the shipped files have it, and is in no group.
            List<String> post = flags(server, key("Post"), 40);
            assertEquals(
                    List.of("20 due ALERT Post 20", "40 due ALERT Post 40"),
                    post.stream().filter(event -> event.contains("ALERT")).toList());
            assertTrue(post.contains("40 due [webhook]"));
            assertTrue(post.stream().noneMatch(event -> event.contains("ran ")));
            assertTrue(server.checks().get(key("PingA")).isEnabled(), "a check that is on runs without a group");
        }
    }

    @Test
    void whatTheWebsiteCallsACloudCheckStandsInItsAlerts() throws Exception {
        messages();
        FilesReportTest.set(folder.resolve("messages.yml"), "alerts-format", "ALERT %check_name%: %description%");
        write("punishments.yml", """
            Punishments:
              Cloud:
                checks: ["Cloud"]
                commands: ["1:1 [alert]"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        Map<String, Object> values = Map.of(
                "nm:c:AimAssist1", "Aim help",
                "ds:c:AimAssist1", "Aims for them",
                "al:c:AimAssist2", 2,
                "tx:c:AimAssist2", "suspected");
        try (FlagServer server = new FlagServer(run(revision(true, values)))) {
            server.cloud("CloudCombat", "AimAssist 1");
            server.cloud("CloudCombat", "AimAssist 3");
            server.cloud("CloudCombat", "AimAssist 2");
            server.cloud("CloudCombatExperimental", "aimassist 2");
            assertEquals(
                    List.of(
                            "due ALERT Aim help: Aims for them",
                            "due ALERT AimAssist 3: Flagged by Gladiator Cloud: combat",
                            // An alert of its own goes to the other servers as well.
                            "due SUSPECT aimassist 2 1",
                            "due PROXY aimassist 2 1"),
                    server.take());
        }
    }
}
