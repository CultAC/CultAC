package ac.cult.cultac.manager.config.managed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.manager.config.EnglishDefaults;
import ac.cult.cultac.manager.config.TestConfigFiles;
import ac.cult.cultac.manager.config.managed.ConfigRules.Rule;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

/** What a server tells of its own files: nothing that stays on it, and what a player's flags would do there. */
@Timeout(300)
class FilesReportTest {
    private static final String MARKER = "s3cret-marker-7f1c";

    @TempDir
    Path folder;

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    private FilesReport report() {
        return FilesReport.of(TestConfigFiles.read(folder, "en").serverFiles());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> load(Path file) throws IOException {
        return (Map<String, Object>) new Yaml().load(Files.readString(file));
    }

    /** Sets the dotted {@code key} in {@code file}, null taking it out. */
    @SuppressWarnings("unchecked")
    static void set(Path file, String key, @Nullable Object value) throws IOException {
        Map<String, Object> tree = Files.exists(file) ? load(file) : new LinkedHashMap<>();
        Map<String, Object> section = tree;
        String[] path = key.split("\\.");
        for (int i = 0; i < path.length - 1; i++) {
            if (!(section.get(path[i]) instanceof Map<?, ?>)) section.put(path[i], new LinkedHashMap<>());
            section = (Map<String, Object>) section.get(path[i]);
        }
        if (value == null) section.remove(path[path.length - 1]);
        else section.put(path[path.length - 1], value);
        Files.createDirectories(file.getParent());
        Files.writeString(file, new Yaml().dump(tree));
    }

    /** The file a setting of the website stands in. */
    static String fileOf(String key) {
        for (String file : List.of("messages", "discord"))
            if (EnglishDefaults.find(file, key) != null) return file + ".yml";
        return Set.of("embed-image-url", "include-verbose").contains(key) ? "discord.yml" : "config.yml";
    }

    /** Another value than {@code value} that the rules allow for {@code key}. */
    static Object other(String key, Object value) {
        Rule rule = ConfigRules.get().rule(key);
        return switch (rule.type()) {
            case SWITCH -> !(Boolean) value;
            case NUMBER -> {
                double from = ((Number) value).doubleValue();
                double to = from == rule.max() ? rule.min() : Math.min(rule.max(), Math.max(rule.min(), from) + 1);
                if (rule.whole()) yield (int) to;
                yield to == rule.max() && from != 0.5 * (rule.min() + rule.max())
                        ? 0.5 * (rule.min() + rule.max())
                        : to;
            }
            case TEXT -> key.startsWith("cloud.staff-ban") ? "ban %player% other" : "other";
            case MESSAGE -> value instanceof List<?> ? List.of("other", "lines") : "&7other";
            case COLOR -> "#010203";
            case URL -> "https://pics.example/other.png";
            case LIST -> List.of("other");
            case CHOICE ->
                rule.choices().stream()
                        .filter(choice -> !choice.equals(value))
                        .findFirst()
                        .orElseThrow();
            case BUILD -> "17";
        };
    }

    // ---------------------------------------------------------------- the values

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "es", "fr", "it", "ja", "nl", "pl", "pt", "ro", "ru", "tr", "uk", "zh"})
    void theFilesOfAFirstStartAreFreshInEveryLanguage(String language) {
        FilesReport first =
                FilesReport.of(TestConfigFiles.read(folder, language).serverFiles());
        assertTrue(first.fresh());
        FilesReport again =
                FilesReport.of(TestConfigFiles.read(folder, language).serverFiles());
        assertTrue(again.fresh());
        assertEquals(first, again);
        assertEquals(first.sha(), again.sha());
        assertEquals(
                ConfigRules.get().settings().size(),
                first.values().keySet().stream()
                        .filter(key -> ConfigKey.parse(key) instanceof ConfigKey.Setting)
                        .count());
    }

    @Test
    void whatStaysOnTheServerIsInNoReport() throws Exception {
        TestConfigFiles.read(folder, "en");
        Set<String> marked = TestRevisions.mark(folder, MARKER, Set.of());
        Set<String> all = new TreeSet<>(ConfigRules.get().serverOnly());
        all.removeIf(key -> key.startsWith("config-") || key.equals("network.secret") || key.startsWith("history."));
        assertEquals(all, marked);
        for (String key : List.of("network.secret", "history.database.host", "history.database.password"))
            set(folder.resolve("config.yml"), key, MARKER);
        set(folder.resolve("discord.yml"), "embed-image-url", "https://discord.com/api/webhooks/1/" + MARKER);
        set(folder.resolve("discord.yml"), "embed-footer-url", "https://me:" + MARKER + "@pics.example/a.png");
        set(folder.resolve("punishments.yml"), "Punishments.Post.commands", List.of("9:0 tell-discord " + MARKER));

        FilesReport report = report();
        String json = report.json("arena-1", "backend", "631");
        assertEquals(
                Map.of(
                        "g:post:steps",
                        List.of(Map.of("at", 9, "do", "run", "every", 0, "cmd", "tell-discord " + MARKER))),
                report.commands());
        assertFalse(report.values().toString().contains(MARKER));
        assertEquals(json.indexOf(MARKER), json.lastIndexOf(MARKER), "only the command holds it");
        assertNull(report.values().get("embed-image-url"));
        for (String key : JsonParser.parseString(json)
                .getAsJsonObject()
                .getAsJsonObject("values")
                .keySet()) assertFalse(ConfigRules.get().serverOnly(key), key);
    }

    @Test
    void anAddressThatMayHoldAPasswordIsInNoReport() throws IOException {
        TestConfigFiles.read(folder, "en");
        Path discord = folder.resolve("discord.yml");
        set(discord, "embed-thumbnail-url", "https://pics.example/%uuid%.png");
        for (String address : ConfigCheckerTest.SECRET) {
            set(discord, "embed-image-url", address);
            set(discord, "embed-footer-url", address);
            FilesReport report = report();
            assertFalse(report.json("arena-1", "backend", "631").contains("hunter"), address);
            assertFalse(report.values().containsKey("embed-image-url"), address);
            assertEquals("https://pics.example/%uuid%.png", report.values().get("embed-thumbnail-url"));
        }
    }

    // ---------------------------------------------------------------- the punishments

    private Map<String, Object> punishments(String yaml) throws IOException {
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("punishments.yml"), yaml);
        return report().values();
    }

    private static Map<String, Object> group(Map<String, Object> values, String id) {
        Map<String, Object> group = new TreeMap<>();
        values.forEach((key, value) -> {
            if (key.startsWith("g:" + id + ":") || key.startsWith("g:" + id + "+"))
                group.put(key.substring(3 + id.length() - 1), value);
        });
        return group;
    }

    /** Builds of the service that know no {@code commands} read the steps as before. */
    @Test
    void aCommandThatStandsInNoStepIsToldBesideThem() throws IOException {
        punishments("""
            Punishments:
              Speed:
                checks: ["Timer"]
                commands: ["1:0 warn %%player%%", "2:3 jail %%player%% 30", "4:0 ban Notch"]
              Long:
                checks: ["Timer"]
                commands: ["1:0 jail %s"]
              Plain:
                checks: ["Timer"]
                commands: ["1:0 ban %%player%%"]
            punishment-check-name-version: 5
            """.formatted("x".repeat(2_000)));
        FilesReport report = report();
        assertEquals(
                List.of(
                        Map.of("at", 1, "do", "run", "every", 0, "cmd", "warn %player%"),
                        Map.of("at", 2, "do", "run", "every", 3, "cmd", "(set on the server)"),
                        Map.of("at", 4, "do", "ban", "every", 0, "cmd", "ban Notch")),
                report.values().get("g:speed:steps"));
        assertEquals(
                Map.of(
                        "g:speed:steps",
                        List.of(Map.of("at", 2, "do", "run", "every", 3, "cmd", "jail %player% 30"))),
                report.commands());
        assertTrue(report.json("arena-1", "backend", "694").contains("jail %player% 30"));
    }

    @Test
    void aGroupAsksForDifferentChecksOnlyWhereItsFileMayHaveIt() throws IOException {
        String groups = """
            Punishments:
              Both:
                minimum-checks: 2
                checks: ["Timer", "Post"]
                commands: ["1:1 [alert]", "5:0 kick %player%"]
            punishment-check-name-version:\s""";
        Map<String, Object> values = punishments(groups + 5 + "\n");
        assertEquals(2, values.get("g:both:min"));
        assertEquals(1, values.get("al:Timer"));
        values = punishments(groups + 4 + "\n");
        assertEquals(1, values.get("g:both:min"));
        assertEquals(1, values.get("al:Timer"));
    }

    @Test
    void ofSeveralGroupsTheFewestFlagsCount() throws IOException {
        Map<String, Object> values = punishments("""
            Punishments:
              Many:
                remove-violations-after: 60
                checks: ["Reach"]
                commands: ["9:1 [alert]", "4:4 [webhook]", "1:1 [log]"]
              Few:
                remove-violations-after: 900
                checks: ["=PlayerReach"]
                commands: ["3:7 [alert]", "3:2 [alert]", "3:0 [alert]"]
            punishment-check-name-version: 5
            """);
        assertEquals(3, values.get("al:PlayerReach"));
        assertEquals(2, values.get("ae:PlayerReach"));
        assertEquals(900, values.get("aw:PlayerReach"));
        assertEquals(4, values.get("dc:PlayerReach"));
        assertEquals(9, values.get("al:EntityReach"));
        assertEquals(60, values.get("aw:EntityReach"));
        assertEquals(true, values.get("hi:PlayerReach"));
        assertEquals(0, values.get("al:Timer"));
        Map<String, Object> shared = report().shared();
        assertFalse(shared.containsKey("al:PlayerReach"));
        assertEquals(5, shared.get("al:EntityReach"));
        assertEquals(5, shared.get("dc:PlayerReach"));
    }

    @Test
    void theCloudKindsOfAGroupStandUnderTheirNamesAndExactChecksUnderTheirs() throws IOException {
        Map<String, Object> values = punishments("""
            Punishments:
              Cloud:
                checks: ["Cloud", "!CloudExploit", "!=cloud:AimAssist 1"]
                commands: ["1:0 ban %player%", "2:2 [alert]"]
              One:
                checks: ["=cloud:Chest Stealer 1"]
                commands: ["1:0 kick %player%"]
            punishment-check-name-version: 5
            """);
        Map<String, Object> cloud = group(values, "cloud");
        assertEquals(true, cloud.get("+CloudCombat"));
        assertEquals(true, cloud.get("+CloudAutomation"));
        assertEquals(false, cloud.get("+c:AimAssist1"));
        assertFalse(cloud.containsKey("+CloudCombatExperimental"));
        assertFalse(cloud.containsKey("+CloudExploit"));
        assertEquals(true, group(values, "one").get("+c:ChestStealer1"));
        assertEquals(2, values.get("al:CloudCombatExperimental"));
        assertEquals(0, values.get("al:CloudExploit"));
    }
}
