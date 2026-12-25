package ac.cult.cultac.manager.config.managed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.checks.info.CheckNameAudit;
import ac.cult.cultac.manager.FlagServer;
import ac.cult.cultac.manager.FlagServer.ParsedCommandText;
import ac.cult.cultac.manager.PunishmentRules;
import ac.cult.cultac.manager.RandomPunishments;
import ac.cult.cultac.manager.RandomPunishments.Kind;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.manager.config.TestConfigFiles;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

/**
 * What a server reports of its files, given back to it: as its own files with nothing set it changes nothing, and as a
 * config that stands in their place it kicks and bans as they did.
 */
@Timeout(600)
class AdoptedFilesTest {
    private static final int FLAGS = 1_000;

    @TempDir
    Path folder;

    private record Flag(long after, String check, String category, String cloudCheck, boolean leaves) {}

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    private void messages() throws IOException {
        TestConfigFiles.read(folder, "en");
        Path messages = folder.resolve("messages.yml");
        FilesReportTest.set(
                messages, "alerts-format", ParsedCommandText.ALERT + "%check_name% %vl% %group_flags% %description%");
        FilesReportTest.set(messages, "alerts-format-suspected", ParsedCommandText.SUSPECT + "%check_name% %vl%");
        FilesReportTest.set(messages, "alerts-format-proxy", ParsedCommandText.PROXY + "%check_name% %vl%");
        FilesReportTest.set(folder.resolve("config.yml"), "experimental-checks", true);
    }

    /** Time that lets every flag of every window go. */
    private static final long ALL_GONE = 90_000_000;

    /** Random flags; with {@code whole}, a window keeps all its flags or none. */
    private static List<Flag> flags(
            SplittableRandom random, List<CheckCatalog.Entry> checks, int count, boolean whole) {
        List<CheckCatalog.Entry> flagging = new ArrayList<>();
        for (int i = random.nextInt(1, 8); i > 0; i--) flagging.add(checks.get(random.nextInt(checks.size())));
        List<Flag> flags = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            long after = switch (random.nextInt(12)) {
                case 0, 1, 2 -> random.nextLong(1_000);
                case 3, 4 -> random.nextLong(60_000);
                case 5 -> random.nextLong(400_000);
                case 6 -> random.nextInt(30) == 0 ? ALL_GONE : 0;
                default -> 0;
            };
            if (whole) after = random.nextInt(40) == 0 ? ALL_GONE : 0;
            CheckCatalog.Entry check = flagging.get(random.nextInt(flagging.size()));
            boolean cloud = CloudFlagCheck.of(check.name()) != null;
            String[] names = {null, "AimAssist 1", "Chest Stealer 1", "KillAura 2"};
            flags.add(new Flag(
                    after,
                    check.stableKey(),
                    cloud ? check.name() : null,
                    cloud ? names[random.nextInt(names.length)] : null,
                    random.nextInt(50) == 0));
        }
        return flags;
    }

    /** What each flag ran; {@code leaving} lets the player leave and join again whenever time passes. */
    private static List<List<String>> run(ConfigManagerFileImpl config, List<Flag> flags, boolean leaving)
            throws ReflectiveOperationException {
        List<List<String>> ran = new ArrayList<>();
        try (FlagServer server = new FlagServer(config)) {
            for (Flag flag : flags) {
                server.pass(flag.after);
                if (flag.leaves || leaving && flag.after > 0) server.reconnect();
                if (flag.category != null) server.cloud(flag.category, flag.cloudCheck);
                else server.flag(flag.check);
                ran.add(server.take());
            }
        }
        return ran;
    }

    private static List<String> kicksAndBans(List<String> events) {
        return events.stream()
                .filter(event -> event.startsWith("ran ") && !event.contains("warn ") && !event.contains("mute "))
                .sorted()
                .toList();
    }

    @Test
    void aRevisionWithoutPunishmentKeysChangesNothing() throws Exception {
        messages();
        int events = 0;
        for (int seed = 0; seed < 100; seed++) {
            SplittableRandom random = new SplittableRandom(seed);
            Map<String, Object> file = new RandomPunishments(random, Kind.ANYTHING).file(1 + seed % CheckNames.LATEST);
            Files.writeString(folder.resolve("punishments.yml"), new Yaml().dump(file));
            List<Flag> flags = flags(random, CheckCatalog.ENTRIES, FLAGS, false);
            ConfigManagerFileImpl alone = TestConfigFiles.read(folder, "en");
            List<List<String>> before = run(alone, flags, false);
            ConfigManagerFileImpl managed = TestConfigFiles.read(folder, "en");
            Revision revision =
                    ManagedConfigTest.revision(true, Map.of("prefix", "Acme", "max-ping-out-of-flying", 900));
            managed.manage(ManagedConfig.of(revision, managed.serverFiles()));
            assertNull(managed.managedPunishments());
            assertEquals(FilesReport.of(alone.serverFiles()), FilesReport.of(managed.serverFiles()));
            assertEquals(before, run(managed, flags, false), "seed " + seed);
            events += before.stream().mapToInt(List::size).sum();
        }
        assertTrue(events > 15_000, events + " events");
    }

    /** Whether a group of the file waits for flags of different checks. */
    private static boolean waitsForChecks(Map<String, Object> file) {
        return ((Map<?, ?>) file.get("Punishments"))
                .values().stream()
                        .anyMatch(group ->
                                ((Map<?, ?>) group).get("minimum-checks") instanceof Integer minimum && minimum > 1);
    }

    /** The file with every command run once. */
    private static void once(Map<String, Object> file) {
        for (Object group : ((Map<?, ?>) file.get("Punishments")).values()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> written = (Map<String, Object>) group;
            if (!(written.get("commands") instanceof List<?> commands)) continue;
            written.put(
                    "commands",
                    commands.stream()
                            .map(command -> String.valueOf(command).replaceFirst("^(\\s*\\d+\\s*):\\s*\\d+", "$1:0"))
                            .toList());
        }
    }

    /**
     * A repeated command of the files waits for its old high while some of its flags are in the window, and a managed one
     * counts on with each flag. So with those a window keeps all its flags or none here. After a run that waited for
     * another check, one of the files keeps to its boundaries and a managed one leaves a whole interval, so that one never
     * runs ahead.
     */
    @Test
    void theReportedValuesInPlaceOfTheFilesKickAndBanAsTheyDid() throws Exception {
        messages();
        int adopted = 0;
        int late = 0;
        int ran = 0;
        for (int seed = 0; seed < 500; seed++) {
            SplittableRandom random = new SplittableRandom(seed);
            int version = 1 + seed % CheckNames.LATEST;
            Map<String, Object> file = new RandomPunishments(random, Kind.SHOWN).file(version);
            boolean repeated = seed % 4 < 2;
            if (!repeated) once(file);
            Files.writeString(folder.resolve("punishments.yml"), new Yaml().dump(file));
            ConfigManagerFileImpl files = TestConfigFiles.read(folder, "en");
            Map<String, Object> reported = FilesReport.of(files.serverFiles()).values();
            ConfigManagerFileImpl managed = TestConfigFiles.read(folder, "en");
            try {
                managed.manage(ManagedConfig.of(ManagedConfigTest.revision(false, reported), managed.serverFiles()));
            } catch (ManagedConfig.Refused refused) {
                // Such as a group that asks for more checks than it holds, which punishes nobody.
                assertTrue(refused.getMessage().contains("Use at most that many"), refused.getMessage());
                continue;
            }
            adopted++;
            List<Flag> flags = flags(random, whole(files.serverFiles()), FLAGS, repeated);
            // A command that runs once runs again for a player who comes back a window later, and so does a step.
            List<List<String>> before = run(files, flags, true);
            List<List<String>> after = run(managed, flags, seed % 2 == 0);
            if (repeated && waitsForChecks(file)) {
                int ahead = 0;
                for (int i = 0; i < flags.size(); i++) {
                    ahead += kicksAndBans(after.get(i)).size()
                            - kicksAndBans(before.get(i)).size();
                    assertTrue(ahead <= 0, "seed " + seed + " flag " + i + "\n" + new Yaml().dump(file));
                }
                late++;
                continue;
            }
            for (int i = 0; i < flags.size(); i++) {
                assertEquals(
                        kicksAndBans(before.get(i)),
                        kicksAndBans(after.get(i)),
                        "seed " + seed + " flag " + i + " " + flags.get(i) + "\n" + new Yaml().dump(file));
                ran += kicksAndBans(before.get(i)).size();
            }
        }
        assertTrue(adopted > 250, adopted + " files adopted");
        assertTrue(late > 10, late + " files with a group that waits for different checks");
        assertTrue(ran > 10_000, ran + " kicks and bans");
        System.out.println(adopted + " files adopted, " + ran + " kicks and bans alike");
    }

    /**
     * The checks the website can put into a group as the file has them: no group holds only a part of their name. Those a
     * group punishes for come up more often.
     */
    private static List<CheckCatalog.Entry> whole(ServerFiles files) {
        FilePunishments punishments = files.punishments();
        List<CheckCatalog.Entry> whole = new ArrayList<>();
        for (CheckCatalog.Entry check : CheckCatalog.ENTRIES) {
            if (check.onTrial()) continue;
            boolean fits = true;
            for (PunishmentRules.Group group : punishments.rules().groups()) {
                boolean held = CheckNameAudit.holds(group.selectors(), check, punishments.nameVersion());
                for (CheckCatalog.Entry part : ServerChecks.named(check.name()))
                    fits &= held == CheckNameAudit.holds(group.selectors(), part, punishments.nameVersion());
            }
            boolean punished = punishments.groups().stream()
                    .anyMatch(group -> !group.steps().isEmpty()
                            && Boolean.TRUE.equals(group.checks().get(check.name())));
            for (int times = punished ? 30 : 1; fits && times > 0; times--) whole.add(check);
        }
        return whole;
    }
}
