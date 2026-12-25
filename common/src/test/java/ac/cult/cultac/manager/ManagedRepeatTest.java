package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.manager.FlagServer.ParsedCommandText;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.manager.config.TestConfigFiles;
import ac.cult.cultac.manager.config.managed.ManagedConfig;
import ac.cult.cultac.manager.config.managed.Revision;
import ac.cult.cultac.manager.config.managed.TestRevisions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** How often the commands of a managed config's groups and levels run again. */
class ManagedRepeatTest {
    private static final List<String> CHECKS = List.of("Timer", "Post", "SprintA", "NoFall");

    @TempDir
    Path folder;

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @BeforeEach
    void files() throws Exception {
        TestConfigFiles.read(folder, "en");
        TestRevisions.write(
                folder.resolve("messages.yml"), "alerts-format", ParsedCommandText.ALERT + "%check_name% %vl%");
        Files.writeString(folder.resolve("punishments.yml"), """
            Punishments: {}
            punishment-check-name-version: 5
            cult-config-version: 7
            """);
    }

    private ConfigManagerFileImpl run(Map<String, Object> values) throws Exception {
        return run(true, values);
    }

    private ConfigManagerFileImpl run(boolean files, Map<String, Object> values) throws Exception {
        ConfigManagerFileImpl config = TestConfigFiles.read(folder, "en");
        config.manage(ManagedConfig.of(new Revision("ab".repeat(32), 1, files, values), config.serverFiles()));
        return config;
    }

    private static Map<String, Object> level(int at, int every) {
        return Map.of("al:Timer", at, "ae:Timer", every, "dc:Timer", at, "de:Timer", every, "aw:Timer", 300);
    }

    private static Map<String, Object> group(String mode, int minimum, List<String> checks, int at, int every) {
        Map<String, Object> values = new HashMap<>(Map.of(
                "g:mine:on",
                true,
                "g:mine:mode",
                mode,
                "g:mine:min",
                minimum,
                "g:mine:win",
                300,
                "g:mine:steps",
                List.of(Map.of("at", at, "do", "kick", "every", every, "cmd", "kick %player% again"))));
        for (String check : checks) values.put("g:mine+" + check, true);
        return values;
    }

    private static void flag(FlagServer server, String check) {
        server.flag(CheckCatalog.find(check).stableKey());
    }

    /** Which of {@code flags} more flags of Timer, each {@code seconds} after the one before, ran a {@code kind}. */
    private static List<Integer> runs(FlagServer server, String kind, int flags, int seconds) {
        List<Integer> runs = new ArrayList<>();
        for (int flag = 1; flag <= flags; flag++) {
            server.pass(seconds * 1000L);
            flag(server, "Timer");
            List<String> events = server.take();
            if (events.stream().anyMatch(event -> event.startsWith(kind))) runs.add(flag);
        }
        return runs;
    }

    private static final String ALERT = "due " + ParsedCommandText.ALERT;
    private static final String DISCORD = "due [webhook]";
    private static final String LOG = "due [log]";
    private static final String KICK = "ran kick";

    /** However many of the flags the window still holds. */
    @ParameterizedTest
    @CsvSource({
        "1, 1, 5, 40",
        "1, 1, 30, 40",
        "1, 1, 60, 40",
        "1, 1, 61, 40",
        "1, 1, 301, 40",
        "5, 5, 5, 8",
        "5, 5, 30, 8",
        "5, 5, 60, 8",
        "5, 5, 61, 8",
        "5, 5, 75, 8",
        "5, 5, 76, 0",
        "25, 25, 5, 1",
        "25, 25, 30, 0",
        "100, 40, 1, 0",
        "1, 50, 5, 1",
        "1, 50, 61, 1",
        "1, 50, 301, 40",
        "2, 3, 61, 13",
        "4, 2, 61, 19"
    })
    void aSteadyRateRunsACommandOnceForEachInterval(int at, int every, int seconds, int runs) throws Exception {
        try (FlagServer server = new FlagServer(run(level(at, every)))) {
            assertEquals(runs, runs(server, ALERT, 40, seconds).size(), "alerts");
        }
        try (FlagServer server = new FlagServer(run(level(at, every)))) {
            assertEquals(runs, runs(server, DISCORD, 40, seconds).size(), "posts on Discord");
        }
        for (String mode : List.of("all", "each")) {
            try (FlagServer server = new FlagServer(run(group(mode, 1, List.of("Timer"), at, every)))) {
                assertEquals(runs, runs(server, KICK, 40, seconds).size(), "kicks, counting " + mode);
            }
        }
    }

    @Test
    void aFullWindowRunsACommandAfterEachInterval() throws Exception {
        try (FlagServer server = new FlagServer(run(level(100, 40)))) {
            // The window holds 101 flags from the 101st on.
            assertEquals(List.of(100, 140, 180, 220, 260, 300, 340, 380), runs(server, ALERT, 400, 3));
        }
    }

    @Test
    void aSingleFlagLongAfterABurstAlerts() throws Exception {
        for (int every : new int[] {1, 50}) {
            try (FlagServer server = new FlagServer(run(level(1, every)))) {
                assertEquals(every == 1 ? 10 : 1, runs(server, ALERT, 10, 0).size());
                assertEquals(9, runs(server, ALERT, 9, 600).size(), "again every " + every);
            }
        }
    }

    @Test
    void aCommandWaitsForItsThresholdAgainAfterAFlagFindsFewer() throws Exception {
        try (FlagServer server = new FlagServer(run(level(5, 5)))) {
            assertEquals(List.of(5), runs(server, ALERT, 7, 0));
            server.pass(301_000);
            assertEquals(List.of(5, 10), runs(server, ALERT, 12, 0));
        }
    }

    @Test
    void everyFlagIsSavedAtEveryRate() throws Exception {
        for (int seconds : new int[] {0, 30, 61, 310}) {
            try (FlagServer server = new FlagServer(run(false, level(5, 5)))) {
                assertEquals(40, runs(server, LOG, 40, seconds).size(), "a flag every " + seconds + " seconds");
            }
        }
    }

    @Test
    void theCountGoesOnWhereThePlayerRejoinsWithinTheWindow() throws Exception {
        for (Map<String, Object> values : List.of(level(5, 5), group("each", 1, List.of("Timer"), 5, 5))) {
            String kind = values.containsKey("al:Timer") ? ALERT : KICK;
            try (FlagServer server = new FlagServer(run(values))) {
                assertEquals(List.of(5), runs(server, kind, 8, 61));
                server.reconnect();
                assertEquals(List.of(2, 7, 12), runs(server, kind, 12, 61));
                server.pass(301_000);
                server.reconnect();
                assertEquals(List.of(5), runs(server, kind, 9, 0));
            }
        }
    }

    @Test
    void theCountGoesOnThroughASaveThatLeavesTheGroupAsItIs() throws Exception {
        Map<String, Object> values = group("all", 1, List.of("Timer"), 5, 5);
        try (FlagServer server = new FlagServer(run(values))) {
            assertEquals(List.of(5), runs(server, KICK, 8, 61));
            values.put("al:Post", 3);
            server.reload(run(values), true);
            assertEquals(List.of(2, 7), runs(server, KICK, 8, 61));
        }
    }

    @Test
    void theChecksOfAGroupCountTogetherOrEachByItself() throws Exception {
        for (String mode : List.of("all", "each")) {
            try (FlagServer server = new FlagServer(run(group(mode, 1, List.of("Timer", "Post"), 5, 5)))) {
                List<Integer> ran = new ArrayList<>();
                for (int flag = 1; flag <= 30; flag++) {
                    server.pass(20_000);
                    flag(server, flag % 3 == 0 ? "Post" : "Timer");
                    if (server.take().contains("ran kick Flagged again")) ran.add(flag);
                }
                // Timer's fifth, tenth, fifteenth and twentieth, and Post's fifth and tenth.
                assertEquals(mode.equals("all") ? List.of(5, 10, 15, 20, 25, 30) : List.of(7, 14, 15, 22, 29, 30), ran);
            }
        }
    }

    @Test
    void aCommandThatLacksDifferentChecksRunsWithTheFlagThatBringsThem() throws Exception {
        try (FlagServer server = new FlagServer(run(group("all", 2, List.of("Timer", "Post"), 3, 3)))) {
            assertEquals(List.of(), runs(server, KICK, 4, 61));
            flag(server, "Post");
            assertTrue(server.take().contains("ran kick Flagged again"));
            assertEquals(List.of(3), runs(server, KICK, 5, 61), "three more, however late the last one ran");
            // Post's flag has left the window.
            assertEquals(List.of(), runs(server, KICK, 5, 61));
        }
    }

    /** A minimum of two checks at "5:5": the second check comes late, for a connection of its own where the player rejoins. */
    @Test
    void aKickOrBanThatCameLateLeavesAWholeIntervalToTheNext() throws Exception {
        for (String does : List.of("kick", "ban")) {
            for (boolean rejoins : new boolean[] {false, true}) {
                Map<String, Object> values = group("all", 2, List.of("Timer", "Post"), 5, 5);
                Map<String, Object> step = Map.of("at", 5, "do", does, "every", 5, "cmd", does + " %player% again");
                values.put("g:mine:steps", List.of(step));
                try (FlagServer server = new FlagServer(run(values))) {
                    assertEquals(List.of(), runs(server, "ran " + does, 13, 1));
                    if (rejoins) server.reconnect();
                    flag(server, "Post");
                    assertTrue(server.take().contains("ran " + does + " Flagged again"), does);
                    if (rejoins) server.reconnect();
                    assertEquals(List.of(5, 10, 15), runs(server, "ran " + does, 16, 1), does);
                }
            }
        }
    }

    @Test
    void aFlagRendersItsVerboseWhereItCouldRunACommand() throws Exception {
        try (FlagServer server = new FlagServer(run(level(5, 5)))) {
            Check timer = server.checks().get(CheckCatalog.find("Timer").stableKey());
            runs(server, ALERT, 7, 61);
            assertFalse(server.punishments().mayRenderVerbose(timer, 2));
            assertTrue(server.punishments().mayRenderVerbose(timer, 3));
            server.pass(301_000);
            assertFalse(server.punishments().mayRenderVerbose(timer, 4));
            assertTrue(server.punishments().mayRenderVerbose(timer, 5));
        }
        try (FlagServer server = new FlagServer(run(level(5, 50)))) {
            Check timer = server.checks().get(CheckCatalog.find("Timer").stableKey());
            runs(server, ALERT, 6, 0);
            runs(server, ALERT, 1, 200);
            assertFalse(server.punishments().mayRenderVerbose(timer, 4));
            server.pass(101_000);
            // One flag is left, so the count starts over with the next.
            assertFalse(server.punishments().mayRenderVerbose(timer, 3));
            assertTrue(server.punishments().mayRenderVerbose(timer, 4));
        }
        try (FlagServer server = new FlagServer(run(level(1, 50)))) {
            Check timer = server.checks().get(CheckCatalog.find("Timer").stableKey());
            runs(server, ALERT, 7, 1);
            assertFalse(server.punishments().mayRenderVerbose(timer, 1));
            server.pass(301_000);
            assertTrue(server.punishments().mayRenderVerbose(timer, 1));
        }
    }

    // ---------------------------------------------------------------- against a model that keeps every flag

    private record Step(int at, int every, String text) {}

    private record Group(Set<String> checks, boolean each, int minimum, int window, List<Step> steps, String text) {
        static Group random(SplittableRandom random, String id) {
            Set<String> checks = CHECKS.stream()
                    .filter(check -> random.nextInt(3) > 0)
                    .collect(Collectors.toCollection(TreeSet::new));
            checks.add("Timer");
            boolean each = random.nextBoolean();
            List<Step> steps = new ArrayList<>();
            for (int s = 1 + random.nextInt(3); s > 0; s--)
                steps.add(new Step(1 + random.nextInt(6), 1 + random.nextInt(6), "kick Flagged " + id + s));
            steps.sort(Comparator.comparingInt(Step::at));
            int minimum = each ? 1 : 1 + random.nextInt(Math.min(3, checks.size()));
            return new Group(checks, each, minimum, List.of(5, 30, 300).get(random.nextInt(3)), steps, id);
        }

        void write(Map<String, Object> values) {
            String key = "g:" + text;
            values.put(key + ":on", true);
            values.put(key + ":mode", each ? "each" : "all");
            values.put(key + ":min", minimum);
            values.put(key + ":win", window);
            for (String check : checks) values.put(key + "+" + check, true);
            values.put(
                    key + ":steps",
                    steps.stream()
                            .map(step -> Map.of(
                                    "at",
                                    step.at,
                                    "every",
                                    step.every,
                                    "do",
                                    "kick",
                                    "cmd",
                                    step.text.replace("Flagged", "%player%")))
                            .toList());
        }
    }

    private record Flag(long time, String check) {}

    /** The flags one group ever got, or one check of it, and by step the one that runs it next: -1 until enough count. */
    private static final class Tally {
        final List<Flag> flags = new ArrayList<>();
        final int[] next;

        Tally(Group group) {
            next = new int[group.steps.size()];
        }

        List<String> flag(Group group, long now, String check) {
            flags.add(new Flag(now, check));
            List<Flag> window = flags.stream()
                    .filter(flag -> now - flag.time <= group.window * 1000L)
                    .toList();
            boolean enough = window.stream().map(Flag::check).distinct().count() >= group.minimum;
            List<String> ran = new ArrayList<>();
            for (int s = 0; s < next.length; s++) {
                Step step = group.steps.get(s);
                boolean waits = next[s] < 0 || flags.size() == 1 || window.size() == 1;
                if (window.size() < step.at) next[s] = -1;
                else {
                    if (waits) next[s] = flags.size();
                    if (flags.size() < next[s] || !enough) continue;
                    next[s] = flags.size() + step.every;
                    ran.add("ran " + step.text);
                }
            }
            return ran;
        }
    }

    @Test
    void randomFlagsRunWhatTheModelSays() throws Exception {
        int ran = 0;
        for (int seed = 0; seed < 300; seed++) {
            SplittableRandom random = new SplittableRandom(seed);
            Map<String, Object> values = new HashMap<>();
            List<Group> groups = new ArrayList<>();
            for (int g = 1 + random.nextInt(3); g > 0; g--) {
                Group group = Group.random(random, "g" + g);
                group.write(values);
                groups.add(group);
            }
            Map<String, Tally> tallies = new HashMap<>();
            long now = 0;
            try (FlagServer server = new FlagServer(run(values))) {
                long pace = List.of(0L, 1_000L, 6_000L, 61_000L).get(random.nextInt(4));
                for (int i = 0; i < 200; i++) {
                    long pass = random.nextInt(4) == 0 ? random.nextLong(pace + 1) : pace;
                    if (random.nextInt(60) == 0) pass = 400_000;
                    if (random.nextInt(30) == 0)
                        pace = List.of(0L, 1_000L, 6_000L, 61_000L).get(random.nextInt(4));
                    now += pass;
                    server.pass(pass);
                    if (random.nextInt(25) == 0) server.reconnect();
                    if (random.nextInt(40) == 0) {
                        values.put("al:Post", 1 + random.nextInt(9));
                        server.reload(run(values), true);
                    }
                    String check = CHECKS.get(random.nextInt(CHECKS.size()));
                    List<String> expected = new ArrayList<>();
                    for (Group group : groups) {
                        if (!group.checks.contains(check)) continue;
                        String key = group.text + (group.each ? "+" + check : "");
                        expected.addAll(tallies.computeIfAbsent(key, any -> new Tally(group))
                                .flag(group, now, check));
                    }
                    flag(server, check);
                    List<String> events = server.take().stream()
                            .filter(event -> event.startsWith("ran "))
                            .sorted()
                            .toList();
                    assertEquals(
                            expected.stream().sorted().toList(), events, "seed " + seed + " flag " + i + "\n" + groups);
                    ran += events.size();
                }
            }
        }
        assertTrue(ran > 20_000, ran + " kicks");
    }
}
