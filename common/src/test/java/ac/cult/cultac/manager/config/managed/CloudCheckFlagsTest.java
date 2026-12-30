package ac.cult.cultac.manager.config.managed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.CloudCause;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.manager.FlagServer;
import ac.cult.cultac.manager.FlagServer.ParsedCommandText;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.manager.config.TestConfigFiles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Cloud flags whose exact check the service tells: which groups count them, and which commands they may run. */
class CloudCheckFlagsTest {
    private static final String BAN = "ban Flagged";
    private static final List<Object> STEPS = List.of(Map.of("at", 1, "do", "ban", "every", 1, "cmd", "ban %player%"));

    @TempDir
    Path folder;

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @BeforeEach
    void files() throws Exception {
        TestConfigFiles.read(folder, "en");
        Path messages = folder.resolve("messages.yml");
        FilesReportTest.set(messages, "alerts-format", ParsedCommandText.ALERT + "%check_name% x%vl% of %group_flags%");
    }

    private void punishments(String checks) throws Exception {
        Files.writeString(
                folder.resolve("punishments.yml"),
                "Punishments:\n  Cloud:\n    checks: " + checks
                        + "\n    commands: ['1:1 [alert]', '1:1 ban %player%']\npunishment-check-name-version: 5\n"
                        + "cult-config-version: 7\n");
    }

    private FlagServer server(@Nullable Revision revision) throws Exception {
        ConfigManagerFileImpl config = TestConfigFiles.read(folder, "en");
        if (revision != null) config.manage(ManagedConfig.of(revision, config.serverFiles()));
        return new FlagServer(config);
    }

    private static List<String> alert(String text) {
        return List.of("due ALERT " + text);
    }

    private static List<String> alertAndBan(String text) {
        return List.of("due ALERT " + text, "due " + BAN, "ran " + BAN);
    }

    /** As the four checks that punish today do, and any other one does not. */
    @Test
    void aCategoryInAFilesGroupPunishesOnlyForTheChecksThatPunishByThemselves() throws Exception {
        punishments("[CloudCombat]");
        try (FlagServer server = server(null)) {
            assertTrue(server.told("CloudCombat", "AimAssist 4", false));
            assertEquals(alert("CloudCombat x1 of CloudCombat x1"), server.take());
            assertTrue(server.told("CloudCombat", "AimAssist 1", true));
            assertEquals(alertAndBan("CloudCombat x2 of CloudCombat x2"), server.take());
            assertTrue(server.told("CloudCombat", null, true));
            assertEquals(alertAndBan("CloudCombat x3 of CloudCombat x3"), server.take());
            // A service that tells nothing.
            server.cloud("CloudCombat", null);
            assertEquals(alertAndBan("CloudCombat x4 of CloudCombat x4"), server.take());
        }
    }

    @Test
    void anEntryForExactlyThatCheckPunishesForIt() throws Exception {
        punishments("['=cloud:AimAssist 4']");
        try (FlagServer server = server(null)) {
            assertTrue(server.told("CloudCombat", "AimAssist 1", true));
            assertEquals(List.of(), server.take());
            assertTrue(server.told("CloudCombat", "aimassist 4", false));
            assertEquals(alertAndBan("aimassist 4 x1 of aimassist 4 x1"), server.take());
        }
    }

    @Test
    void aCheckTheServerTurnedOffAppliesToNobody() throws Exception {
        punishments("[CloudCombat]");
        try (FlagServer server = server(ManagedConfigTest.revision(true, Map.of("on:c:AimAssist1", false)))) {
            CloudFlagCheck check = server.player.checkManager.getCheck(CloudFlagCheck.of("CloudCombat"));
            assertFalse(check.applies(new CloudCause("AimAssist 1", "c:AimAssist1", true)));
            assertTrue(check.applies(new CloudCause("AimAssist 4", "c:AimAssist4", true)));
            assertTrue(check.applies(null));
        }
    }

    /** Whatever the service tells, a server without a word on exact cloud checks does and says what it did without. */
    @Test
    void aServerNobodySetCloudChecksForActsAsWithoutTheirNames() throws Exception {
        punishments("[Cloud, '!CloudExploit']");
        String[] names = {"AimAssist 1", "Chest Stealer 1", "KillAura 2"};
        for (Revision revision : new Revision[] {null, ManagedConfigTest.revision(true, Map.of("al:Timer", 3))}) {
            List<String> told;
            List<String> before;
            try (FlagServer server = server(revision)) {
                SplittableRandom random = new SplittableRandom(7);
                for (int i = 0; i < 500; i++) {
                    String category = CATEGORIES.get(random.nextInt(CATEGORIES.size()));
                    boolean twin = category.endsWith("Experimental");
                    server.told(category, names[random.nextInt(names.length)], !twin);
                }
                told = server.take();
            }
            try (FlagServer server = server(revision)) {
                SplittableRandom random = new SplittableRandom(7);
                for (int i = 0; i < 500; i++) {
                    server.cloud(CATEGORIES.get(random.nextInt(CATEGORIES.size())), null);
                    random.nextInt(names.length);
                }
                before = server.take();
            }
            assertEquals(before, told);
            assertTrue(told.size() > 500);
        }
    }

    private static final List<String> CATEGORIES = List.of(
            "CloudCombat",
            "CloudCombatExperimental",
            "CloudAutomation",
            "CloudAutomationExperimental",
            "CloudClient",
            "CloudClientExperimental",
            "CloudExploit",
            "CloudExploitExperimental");

    @Test
    void aPortalGroupPunishesForTheChecksItNames() throws Exception {
        punishments("[CloudCombat]");
        Revision revision = ManagedConfigTest.revision(
                true,
                Map.of("g:mine:on", true, "g:mine:steps", STEPS, "g:mine+c:AimAssist4", true, "g:cloud:on", false));
        try (FlagServer server = server(revision)) {
            assertTrue(server.told("CloudCombat", "AimAssist 4", false));
            assertEquals(alertAndBan("AimAssist 4 x1 of AimAssist 4 x1"), server.take());
            assertTrue(server.told("CloudCombat", "AimAssist 1", true));
            assertEquals(alert("AimAssist 1 x1 of AimAssist 1 x1, AimAssist 4 x1"), server.take());
        }
        // An own key for an exact check wins over the category the file's group names.
        revision =
                ManagedConfigTest.revision(true, Map.of("g:cloud+c:AimAssist1", false, "g:cloud+c:AimAssist4", true));
        try (FlagServer server = server(revision)) {
            assertTrue(server.told("CloudCombat", "AimAssist 1", true));
            assertEquals(alert("AimAssist 1 x1 of AimAssist 1 x1"), server.take());
            assertTrue(server.told("CloudCombat", "AimAssist 4", false));
            assertTrue(server.take().contains("ran " + BAN));
            assertTrue(server.told("CloudCombat", "AimAssist 2", true));
            assertTrue(server.take().contains("ran " + BAN));
            assertTrue(server.told("CloudCombat", "AimAssist 9", false));
            assertFalse(server.take().contains("ran " + BAN));
        }
    }

    /** The service's 7-day rule has no entry in a config: the group that names its kind bans for it whatever changes there. */
    @Test
    void aGroupOfTheFilesKeepsPunishingForAFlagTheConfigDoesNotNameWhateverChangesInIt() throws Exception {
        punishments("[CloudCombat]");
        for (Map<String, Object> values : List.<Map<String, Object>>of(
                Map.of("al:Timer", 5),
                Map.of(
                        "g:cloud+c:AimAssist1", false,
                        "g:cloud+c:AimAssist2", false,
                        "g:cloud+c:AttackManipulation1", false),
                Map.of("g:cloud+c:AimAssist4", true, "g:cloud+Timer", true),
                Map.of("g:cloud:win", 60, "g:cloud:name", "Mine", "g:cloud:mode", "each", "g:cloud:min", 1),
                Map.of("g:cloud:steps", STEPS),
                Map.of(
                        "on:c:AimAssist1",
                        false,
                        "al:c:AimAssist2",
                        5,
                        "g:mine:on",
                        true,
                        "g:mine+c:AimAssist2",
                        true))) {
            try (FlagServer server = server(ManagedConfigTest.revision(true, values))) {
                assertTrue(server.told("CloudCombat", new CloudCause("7-day rule", "c:SevenDayRule", true)));
                assertTrue(server.take().contains("ran " + BAN), values.toString());
            }
        }
        try (FlagServer server = server(ManagedConfigTest.revision(true, Map.of("g:cloud:on", false)))) {
            assertTrue(server.told("CloudCombat", new CloudCause("7-day rule", "c:SevenDayRule", true)));
            assertFalse(server.take().contains("ran " + BAN), "without the group");
        }
    }

    /** Checks this build never heard of, one with a name that does not spell its key, which only the service can tell. */
    @ParameterizedTest
    @CsvSource({"7-day rule, SevenDayRule", "AttackManipulation 4, AttackManipulation4"})
    void aCheckIsFoundByTheKeyTheServiceTellsWhateverItsName(String name, String key) throws Exception {
        CloudCause cause = new CloudCause(name, "c:" + key, true);
        punishments("[CloudCombat]");
        try (FlagServer server = server(null)) {
            assertTrue(server.told("CloudCombat", cause));
            assertEquals(alertAndBan("CloudCombat x1 of CloudCombat x1"), server.take());
        }
        Map<String, Object> values = new HashMap<>(
                Map.of("g:mine:on", true, "g:mine:steps", STEPS, "g:mine+c:" + key, true, "al:c:" + key, 1));
        try (FlagServer server = server(ManagedConfigTest.revision(false, values))) {
            assertTrue(server.told("CloudCombat", cause));
            assertEquals(alertAndBan(name + " x1 of " + name + " x1"), alertsAndBans(server));
            server.told("CloudCombat", "AimAssist 1", true);
            assertFalse(server.take().toString().contains(BAN));
        }
        values.put("nm:c:" + key, "Mine");
        try (FlagServer server = server(ManagedConfigTest.revision(false, values))) {
            assertTrue(server.told("CloudCombat", cause));
            assertEquals(alertAndBan("Mine x1 of Mine x1"), alertsAndBans(server));
        }
        values.put("on:c:" + key, false);
        try (FlagServer server = server(ManagedConfigTest.revision(false, values))) {
            assertFalse(server.told("CloudCombat", cause));
            assertEquals(List.of(), server.take());
        }
    }

    /** The shipped files, whose alerts a server on the default has, log and forward each flag as well. */
    private static List<String> alertsAndBans(FlagServer server) {
        return server.take().stream()
                .filter(event -> event.contains(ParsedCommandText.ALERT) || event.contains(BAN))
                .toList();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aFlagThatIsStillTestedNeverRunsACommandWhateverAnyConfigSays(boolean files) throws Exception {
        punishments("[Cloud, Experimental, '=cloud:AimAssist 4', '=CloudCombatExperimental']");
        Revision revision = ManagedConfigTest.revision(
                files,
                Map.of(
                        "g:mine:on", true,
                        "g:mine:steps", STEPS,
                        "g:mine+c:AimAssist4", true,
                        "g:mine+CloudCombatExperimental", true,
                        "g:mine+CloudCombat", true));
        for (Revision each : new Revision[] {null, revision}) {
            try (FlagServer server = server(each)) {
                for (String category : CATEGORIES) {
                    if (!category.endsWith("Experimental")) continue;
                    for (boolean broad : new boolean[] {true, false}) {
                        assertTrue(server.told(category, "AimAssist 4", broad));
                        assertTrue(server.told(category, null, broad));
                        server.cloud(category, "AimAssist 4");
                        server.cloud(category, null);
                    }
                }
                for (String event : server.take()) assertFalse(event.contains(BAN), event);
                assertTrue(server.told("CloudCombat", "AimAssist 4", false));
                assertTrue(server.take().contains("ran " + BAN));
            }
        }
        assertEquals(
                8,
                CATEGORIES.stream()
                        .filter(category -> CloudFlagCheck.of(category) != null)
                        .count());
    }

    @Test
    void aCloudCheckThatIsOffRaisesNothing() throws Exception {
        punishments("[CloudCombat]");
        try (FlagServer server = server(ManagedConfigTest.revision(true, Map.of("on:c:AimAssist1", false)))) {
            assertFalse(server.told("CloudCombat", "AimAssist 1", true));
            assertEquals(List.of(), server.take());
            assertTrue(server.told("CloudCombat", "AimAssist 2", true));
            // The rest goes on as the files say, under the names they know.
            assertEquals(alertAndBan("CloudCombat x1 of CloudCombat x1"), server.take());
        }
    }

    /** One flag of a check that may not punish by itself between others leaves their counts where they are. */
    @Test
    void aFlagThatOnlyAlertsDoesNotBringABanNearer() throws Exception {
        Files.writeString(folder.resolve("punishments.yml"), """
            Punishments:
              Cloud:
                checks: [CloudCombat]
                commands: ['3:0 ban %player%', '2:2 [alert]', '2:2 kick %player%']
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        try (FlagServer server = server(null)) {
            for (int i = 0; i < 6; i++) server.told("CloudCombat", "AimAssist 4", false);
            assertEquals(3, server.take().size());
            server.told("CloudCombat", "AimAssist 1", true);
            assertEquals(List.of(), server.take());
            server.told("CloudCombat", "AimAssist 1", true);
            assertEquals(
                    List.of("due ALERT CloudCombat x8 of CloudCombat x8", "due kick Flagged", "ran kick Flagged"),
                    server.take());
            server.told("CloudCombat", "AimAssist 4", false);
            assertEquals(List.of(), server.take());
            server.told("CloudCombat", "AimAssist 1", true);
            assertEquals(
                    List.of("due ALERT CloudCombat x10 of CloudCombat x10", "due " + BAN, "ran " + BAN), server.take());
        }
    }
}
