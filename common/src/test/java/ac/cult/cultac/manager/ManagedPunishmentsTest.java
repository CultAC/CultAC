package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.checks.info.CheckPolicy;
import ac.cult.cultac.manager.FlagServer.ParsedCommandText;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.manager.config.TestConfigFiles;
import ac.cult.cultac.manager.config.managed.ManagedConfig;
import ac.cult.cultac.manager.config.managed.Revision;
import ac.cult.cultac.manager.config.managed.ServerChecks;
import ac.cult.cultac.manager.config.managed.TestRevisions;
import ac.cult.cultac.manager.datastore.DataStoreLifecycle;
import ac.cult.cultac.manager.datastore.StorageWriteHooks;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseBuf;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What a managed config's groups and levels share with those of punishments.yml. */
class ManagedPunishmentsTest {
    private static final List<Object> BAN = List.of(Map.of("at", 4, "do", "ban"));

    @TempDir
    Path folder;

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @BeforeEach
    void files() throws Exception {
        Files.writeString(folder.resolve("punishments.yml"), """
            Punishments:
              Speed:
                checks: ["=Timer", "=Post", "=CloudCombat"]
                commands: ["2:2 [alert]", "1:1 [log]", "9:0 kick %player%"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
    }

    private ConfigManagerFileImpl run(boolean files, Map<String, Object> values) throws Exception {
        ConfigManagerFileImpl config = TestConfigFiles.read(folder, "en");
        config.manage(ManagedConfig.of(new Revision("ab".repeat(32), 1, files, values), config.serverFiles()));
        return config;
    }

    private static String key(String name) {
        return CheckCatalog.find(name).stableKey();
    }

    @SuppressWarnings("unchecked")
    private static List<PunishGroup> groups(FlagServer server) throws ReflectiveOperationException {
        return (List<PunishGroup>)
                FlagServer.field(PunishmentManager.class, "groups").get(server.punishments());
    }

    @Test
    void aBanOfAManagedGroupNamesItsCausesLikeOneOfTheFiles() throws Exception {
        Map<String, Object> values = Map.of(
                "g:mine:on",
                true,
                "g:mine:name",
                "Mine",
                "g:mine:steps",
                BAN,
                "g:mine+Timer",
                true,
                "g:mine+Post",
                true,
                "g:mine+c:AimAssist1",
                true);
        try (FlagServer server = new FlagServer(run(true, values))) {
            server.flag(key("Timer"));
            server.flag(key("Post"));
            server.flag(key("Timer"));
            server.cloud("CloudCombat", "AimAssist 1");
            assertTrue(server.take().contains("ran ban Flagged Cheating"));
            PunishGroup mine = groups(server).stream()
                    .filter(group -> group.name.equals("Mine"))
                    .findFirst()
                    .orElseThrow();
            assertTrue(mine.commands.getFirst().bans);
            assertEquals(
                    Set.of(
                            new BanCause("Timer", key("Timer"), 2),
                            new BanCause("Post", key("Post"), 1),
                            new BanCause("AimAssist 1", "cult.cloud.combat", 1)),
                    Set.copyOf(PunishmentManager.causes(mine)));
        }
    }

    /** The chosen type says that it bans, not the command. */
    @Test
    void aBanWithoutTheWordInItsCommandIsStillABan() throws Exception {
        Map<String, Object> values = Map.of(
                "cmd:ban",
                "/guard force-ban %player% [Shield] Cheating Detected",
                "g:mine:on",
                true,
                "g:mine:name",
                "Mine",
                "g:mine:steps",
                BAN,
                "g:mine+Timer",
                true);
        ConfigManagerFileImpl config = run(true, values);
        assertTrue(CheckPolicy.of(config)
                .status(CheckCatalog.find("Timer"))
                .actions()
                .contains(new CheckPolicy.Action("/guard", 4, true)));
        try (FlagServer server = new FlagServer(config)) {
            PunishGroup mine = groups(server).stream()
                    .filter(group -> group.name.equals("Mine"))
                    .findFirst()
                    .orElseThrow();
            assertTrue(mine.commands.getFirst().bans);
            for (int flag = 0; flag < 4; flag++) server.flag(key("Timer"));
            assertTrue(server.take().contains("ran guard force-ban Flagged [Shield] Cheating Detected"));
        }
    }

    /** The website's ban command, else the first ban of punishments.yml, else a plain one, each filled the same way. */
    @Test
    void aBanOfTheCloudServiceRunsTheServersBanCommand() throws Exception {
        Path file = folder.resolve("punishments.yml");
        Map<String, String> filled = new LinkedHashMap<>();
        for (String command : List.of(
                "",
                "[ban] guard force-ban %player% [Shield] Cheating Detected",
                "ban %player% %group_flags% %check_name% %vl%x%experimental% %verbose%")) {
            if (!command.isEmpty())
                Files.writeString(
                        file, Files.readString(file).replaceFirst("9:0 [^\"]*", Matcher.quoteReplacement("9:0 " + command)));
            ConfigManagerFileImpl config = TestConfigFiles.read(folder, "en");
            try (FlagServer server = new FlagServer(config)) {
                filled.put(command, cloudBan(server, config));
            }
        }
        ConfigManagerFileImpl website = run(true, Map.of("cmd:ban", "guard ban %player% [Site] %check_name%"));
        try (FlagServer server = new FlagServer(website)) {
            filled.put("website", cloudBan(server, website));
        }
        assertEquals(
                List.of(
                        "ban Flagged Cheating",
                        "guard force-ban Flagged [Shield] Cheating Detected",
                        "ban Flagged Aim and Triggerbot x1 Aim and Triggerbot 1x ",
                        "guard ban Flagged [Site] Aim and Triggerbot"),
                List.copyOf(filled.values()));
    }

    private static String cloudBan(FlagServer server, ConfigManagerFileImpl config) {
        return server.punishments().cloudBan(config.banCommand(), "Aim and Triggerbot", server.checks().get("cult.cloud.combat"));
    }

    /** The flags at which the kick ran: five, two more once those are 200 seconds old, and three a while after. */
    private static List<Integer> kicks(FlagServer server) {
        List<Integer> kicks = new ArrayList<>();
        for (int flag = 1; flag <= 10; flag++) {
            if (flag == 6) server.pass(200_000);
            if (flag == 8) server.pass(101_000);
            server.flag(key("Timer"));
            if (server.take().contains("ran kick Flagged Cheating")) kicks.add(flag);
        }
        return kicks;
    }

    @Test
    void aRepeatedStepOfAManagedGroupRunsAgainAfterItsFlagsWhileOlderOnesLeaveTheWindow() throws Exception {
        Map<String, Object> step = Map.of("at", 2, "do", "kick", "every", 3, "cmd", "kick %player% Cheating");
        Map<String, Object> values = Map.of(
                "g:mine:on", true, "g:mine:win", 300, "g:mine:steps", List.of(step), "g:mine+Timer", true);
        for (boolean files : new boolean[] {true, false}) {
            try (FlagServer server = new FlagServer(run(files, values))) {
                assertEquals(List.of(2, 5, 8), kicks(server));
            }
        }
    }

    /** "5:5" with a flag every 61 seconds: the window is full at the fifth and stays so. */
    @Test
    void aRepeatedStepRunsOnceForEveryFiveFlagsAcrossRejoinsSavesAndAPause() throws Exception {
        Map<String, Object> values = new HashMap<>(Map.of(
                "g:mine:on",
                true,
                "g:mine:win",
                300,
                "g:mine:steps",
                List.of(Map.of("at", 5, "do", "kick", "every", 5, "cmd", "kick %player% Cheating")),
                "g:mine+Timer",
                true));
        List<Integer> kicks = new ArrayList<>();
        try (FlagServer server = new FlagServer(run(true, values))) {
            for (int flag = 1; flag <= 40; flag++) {
                if (flag == 8) server.reconnect();
                if (flag == 14 || flag == 33) {
                    values.put("al:Post", flag);
                    server.reload(run(true, values), true);
                }
                if (flag == 18 || flag == 24) {
                    values.put("pause-punishments", flag == 18);
                    server.reload(run(true, values), true);
                }
                server.pass(61_000);
                server.flag(key("Timer"));
                for (String event : server.take()) if (event.equals("ran kick Flagged Cheating")) kicks.add(flag);
            }
        }
        assertEquals(List.of(5, 10, 15, 25, 30, 35, 40), kicks);
    }

    /** An alert at the third flag and every fifth more, a post on Discord likewise, and every flag in the history. */
    @Test
    void aRepeatedAlertComesOnceForEveryFiveFlagsAndStartsOverAfterAQuietWindow() throws Exception {
        TestRevisions.write(folder.resolve("messages.yml"), "alerts-format", ParsedCommandText.ALERT + "%check_name%");
        Map<String, Object> values = Map.of(
                "al:Timer", 3, "ae:Timer", 5, "dc:Timer", 3, "de:Timer", 5, "aw:Timer", 300, "hi:Timer", true);
        List<Integer> alerts = new ArrayList<>(), posts = new ArrayList<>(), rows = new ArrayList<>();
        try (FlagServer server = new FlagServer(run(false, values))) {
            for (int flag = 1; flag <= 30; flag++) {
                if (flag == 10) server.reconnect();
                server.pass(flag == 25 ? 400_000 : 61_000);
                server.flag(key("Timer"));
                for (String event : server.take()) {
                    if (event.startsWith("due " + ParsedCommandText.ALERT)) alerts.add(flag);
                    if (event.equals("due [webhook]")) posts.add(flag);
                    if (event.equals("due [log]")) rows.add(flag);
                }
            }
        }
        assertEquals(List.of(3, 8, 13, 18, 23, 27), alerts);
        assertEquals(alerts, posts);
        assertEquals(30, rows.size());
    }

    @Test
    void aRepeatedCommandOfPunishmentsYmlWaitsForItsOldHigh() throws Exception {
        Files.writeString(folder.resolve("punishments.yml"), """
            Punishments:
              Speed:
                remove-violations-after: 300
                checks: ["=Timer"]
                commands: ["2:3 kick %player% Cheating"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        for (Map<String, Object> values : List.of(Map.<String, Object>of(), Map.<String, Object>of("prefix", "Acme"))) {
            try (FlagServer server = new FlagServer(run(true, values))) {
                assertEquals(List.of(2, 5), kicks(server));
            }
        }
    }

    @Test
    void aCommandOfAManagedGroupWaitsForAServerThatCanRunIt() throws Exception {
        for (String mode : List.of("all", "each")) {
            Map<String, Object> values = Map.of(
                    "g:mine:on",
                    true,
                    "g:mine:mode",
                    mode,
                    "g:mine:steps",
                    BAN,
                    "g:mine+Timer",
                    true,
                    "g:mine+Post",
                    true);
            try (FlagServer server = new FlagServer(run(true, values))) {
                server.reachable = false;
                for (int i = 0; i < 4; i++) server.flag(key("Timer"));
                assertFalse(server.take().contains("ran ban Flagged Cheating"));
                server.reachable = true;
                server.punishments().deliverWaiting();
                assertEquals(List.of("ran ban Flagged Cheating"), server.take());
                server.punishments().deliverWaiting();
                assertEquals(List.of(), server.take());
            }
        }
    }

    @Test
    void aStepThatRunsOnceRunsOnceInEachWindow() throws Exception {
        for (String mode : List.of("all", "each")) {
            Map<String, Object> values = Map.of(
                    "g:mine:on",
                    true,
                    "g:mine:mode",
                    mode,
                    "g:mine:win",
                    60,
                    "g:mine:steps",
                    List.of(Map.of("at", 2, "do", "ban")),
                    "g:mine+Timer",
                    true);
            try (FlagServer server = new FlagServer(run(true, values))) {
                assertEquals(1, bans(server, 2));
                server.pass(50_000);
                assertEquals(0, bans(server, 3));
                server.pass(10_000);
                assertEquals(0, bans(server, 1), "the window of its last run lasts");
                server.pass(1);
                assertEquals(0, bans(server, 1), "it counts the flags from here on");
                assertEquals(1, bans(server, 1));
            }
        }
    }

    /** The bans that {@code flags} more flags bring. */
    private static long bans(FlagServer server, int flags) {
        for (int i = 0; i < flags; i++) server.flag(key("Timer"));
        return server.take().stream().filter("ran ban Flagged Cheating"::equals).count();
    }

    /** Checks with one name are one check to the website, as they are to a group of punishments.yml that has the name. */
    @Test
    void checksWithOneNameCountAsOneWhereEachCountsByItself() throws Exception {
        Files.writeString(folder.resolve("punishments.yml"), """
            Punishments:
              Bags:
                remove-violations-after: 900
                checks: ["=InventoryD"]
                commands: ["15:0 ban %player% %group_flags%"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        Map<String, List<CheckCatalog.Entry>> byName = CheckCatalog.ENTRIES.stream()
                .filter(check -> ServerChecks.named(check.name()).size() > 1)
                .collect(Collectors.groupingBy(CheckCatalog.Entry::name));
        assertEquals(4, byName.get("InventoryD").size());
        for (List<CheckCatalog.Entry> same : byName.values()) {
            String name = same.getFirst().name();
            String first = same.getFirst().stableKey();
            String last = same.getLast().stableKey();
            Map<String, Object> values = Map.of(
                    "g:bags:on",
                    true,
                    "g:bags:mode",
                    "each",
                    "g:bags:steps",
                    List.of(Map.of("at", 15, "do", "ban", "cmd", "ban %player% %group_flags%")),
                    "g:bags+" + name,
                    true,
                    "g:bags+Timer",
                    true);
            for (boolean site : new boolean[] {true, false}) {
                if (!site && !name.equals("InventoryD")) continue;
                try (FlagServer server = new FlagServer(site ? run(false, values) : run(true, Map.of()))) {
                    String shown = server.checks().get(first).getDisplayName();
                    for (int i = 0; i < 8; i++) server.flag(first);
                    if (site) for (int i = 0; i < 8; i++) server.flag(key("Timer"));
                    for (int i = 0; i < 6; i++) server.flag(last);
                    assertEquals(List.of(), bansOf(server), name);
                    server.flag(last);
                    assertEquals(List.of("ran ban Flagged " + shown + " x15"), bansOf(server), name);
                    PunishGroup counted = groups(server).stream()
                            .filter(group -> group.name.equals(site ? "New group" : "Bags"))
                            .findFirst()
                            .orElseThrow()
                            .counting((Check) server.checks().get(last), null);
                    assertEquals(
                            Set.of(new BanCause(shown, first, 8), new BanCause(shown, last, 7)),
                            Set.copyOf(PunishmentManager.causes(counted)));
                }
            }
        }
    }

    private static List<String> bansOf(FlagServer server) {
        return server.take().stream()
                .filter(event -> event.startsWith("ran ban "))
                .toList();
    }

    @Test
    void commandsTheWebsiteGivesBackCountTheFlagsFromThere() throws Exception {
        Files.writeString(folder.resolve("punishments.yml"), """
            Punishments:
              Speed:
                checks: ["=Timer"]
                commands: ["1:1 [log]", "3:1 kick %player%", "3:0 ban %player% Cheating"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
        try (FlagServer server = new FlagServer(run(true, Map.of()))) {
            server.flag(key("Timer"));
            server.flag(key("Timer"));
            server.reload(run(true, Map.of("g:speed:on", false)), true);
            server.flag(key("Timer"));
            server.reload(run(true, Map.of()), true);
            server.flag(key("Timer"));
            server.flag(key("Timer"));
            assertEquals(Collections.nCopies(5, "due [log]"), server.take());
            server.flag(key("Timer"));
            List<String> ran = server.take();
            assertTrue(ran.contains("ran kick Flagged"), ran.toString());
            assertTrue(ran.contains("ran ban Flagged Cheating"), ran.toString());
        }
    }

    @Test
    void aCheckAlertsWithTheTextTheWebsiteChose() throws Exception {
        TestConfigFiles.read(folder, "en");
        Path messages = folder.resolve("messages.yml");
        TestRevisions.write(messages, "alerts-format", ParsedCommandText.ALERT + "%check_name%");
        TestRevisions.write(messages, "alerts-format-suspected", ParsedCommandText.SUSPECT + "%check_name%");
        for (String text : List.of("suspected", "detected")) {
            try (FlagServer server = new FlagServer(run(true, Map.of("tx:Timer", text)))) {
                server.flag(key("Timer"));
                server.flag(key("Timer"));
                server.flag(key("Post"));
                server.flag(key("Post"));
                String mark = text.equals("suspected") ? ParsedCommandText.SUSPECT : ParsedCommandText.ALERT;
                assertEquals(
                        List.of("due " + mark + "Timer", "due " + ParsedCommandText.ALERT + "Post"),
                        server.take().stream()
                                .filter(event -> !event.equals("due [log]"))
                                .toList());
            }
        }
    }

    /** A flag with its verbose in a binary form writes its row itself, whatever group logs it. */
    @Test
    void flagsOfACheckWhoseHistoryIsOffAreSavedNowhere() throws Exception {
        for (boolean saved : new boolean[] {true, false}) {
            StorageWriteHooks history = mock(StorageWriteHooks.class);
            DataStoreLifecycle lifecycle =
                    new DataStoreLifecycle(CultAPI.INSTANCE.getGrimPlugin(), CultAPI.INSTANCE.getBackendRegistry());
            Object shared = FlagServer.field(DataStoreLifecycle.class, "shared").get(lifecycle);
            FlagServer.field(shared.getClass(), "liveWriteHooks").set(shared, history);
            Field stored = FlagServer.field(CultAPI.class, "dataStoreLifecycle");
            Object original = stored.get(CultAPI.INSTANCE);
            stored.set(CultAPI.INSTANCE, lifecycle);
            try (FlagServer server = new FlagServer(run(true, Map.of("hi:Timer", saved)))) {
                Check timer = server.checks().get(key("Timer"));
                timer.flag(Verbose.of("offset={f64}").write(new VerboseBuf()).f64(1.5));
                verify(history, saved ? atLeast(1) : never())
                        .recordFlagData(any(), any(), anyDouble(), any(), anyLong(), any());
            } finally {
                stored.set(CultAPI.INSTANCE, original);
            }
        }
    }

    @Test
    void whatStaffReadAboutACheckIsWhatItsServerDoes() throws Exception {
        Map<String, Object> values = Map.of(
                "al:Timer",
                7,
                "hi:Timer",
                false,
                "g:speed:on",
                false,
                "g:mine:on",
                true,
                "g:mine:steps",
                BAN,
                "g:mine+Timer",
                true,
                "g:mine+Post",
                false);
        CheckPolicy policy = CheckPolicy.of(run(true, values));
        CheckPolicy.Status timer = policy.status(CheckCatalog.find("Timer"));
        assertEquals(7, timer.alertAt());
        assertFalse(timer.recorded());
        assertEquals(List.of(new CheckPolicy.Action("/ban", 4, true)), timer.actions());
        CheckPolicy.Status post = policy.status(CheckCatalog.find("Post"));
        assertEquals(2, post.alertAt());
        assertTrue(post.recorded());
        assertEquals(List.of(), post.actions());

        policy = CheckPolicy.of(run(false, values));
        assertEquals(
                List.of(new CheckPolicy.Action("/ban", 4, true)),
                policy.status(CheckCatalog.find("Timer")).actions());
        assertEquals(20, policy.status(CheckCatalog.find("Post")).alertAt());
        assertEquals(List.of(), policy.status(CheckCatalog.find("Post")).actions());
    }
}
