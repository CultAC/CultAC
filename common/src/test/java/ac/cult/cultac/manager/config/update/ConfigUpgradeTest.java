package ac.cult.cultac.manager.config.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckNames;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

/** A config.yml of every version ends at the newest one with the operator's values and today's defaults beside them. */
class ConfigUpgradeTest {
    private static final Map<String, Object> OPERATORS = Map.ofEntries(
            Map.entry("alerts.default-scope", "global"),
            Map.entry("alerts.print-to-console", false),
            Map.entry("bridge.enabled", false),
            Map.entry("bridge.secret", "a-long-random-bridge-secret"),
            Map.entry("cloud.enabled", true),
            Map.entry("cloud.api-key", "the-key"),
            Map.entry("cloud.proxy-id", "proxy-a"),
            Map.entry("cloud.uncaptured-servers", List.of("lobby", "hub-*")),
            Map.entry("cloud.remote-config", false),
            Map.entry("cloud.remote-config-keep", List.of("punishments")),
            Map.entry("cloud.remote-config-commands", List.of("warn")),
            Map.entry("linear-interpolation-opt-in", true),
            Map.entry(Check.SKIP_UNHELD_KEY, true),
            Map.entry("incoming-packet-threshold", 450),
            Map.entry("TimerA.client-clock-tolerance-ppm", 77),
            Map.entry("track-display-entities", true),
            Map.entry("max-clicks-per-tick", 7),
            Map.entry("disable-pong-cancelling", true),
            Map.entry("Simulation.an-option-of-their-own", "kept"));

    @TempDir
    Path directory;

    static IntStream versions() {
        return IntStream.range(9, CultConfigSpecs.APART);
    }

    @ParameterizedTest
    @MethodSource("versions")
    void theOperatorsValuesSurviveAnUpgradeFromEveryVersion(int version) throws Exception {
        Map<String, Object> data = upgrade(new Yaml().dump(nested(OPERATORS)), version);
        Map<String, Object> flat = flat(data);
        OPERATORS.forEach((key, value) -> assertEquals(value, flat.get(key), key));
        assertEquals(CultConfigSpecs.APART, data.get("config-version"));
        assertEquals(CheckNames.FIRST, data.get(CheckNames.CONFIG_KEY), "the names the file was written in");
    }

    @ParameterizedTest
    @MethodSource("versions")
    void whatTheFileLacksTakesTodaysDefault(int version) throws Exception {
        Map<String, Object> expected = flat(bundled("/config/en.yml"));
        expected.put(CheckNames.CONFIG_KEY, CheckNames.FIRST);
        assertEquals(expected, flat(upgrade("", version)));
    }

    @Test
    void theNetworkSecretAndTheStampedNamesAreKept() throws Exception {
        Map<String, Object> data = upgrade(
                "network:\n  type: none\n  secret: \"a long random network secret\"\n" + CheckNames.CONFIG_KEY + ": 3\n",
                21);
        assertEquals("a long random network secret", flat(data).get("network.secret"));
        assertEquals(3, data.get(CheckNames.CONFIG_KEY));
    }

    @Test
    void aServerThatOnlyObservedPunishesNobodyAfterTheUpgrade() throws Exception {
        assertEquals(true, upgrade("observe-only: true\n", 27).get("pause-punishments"));
        assertEquals(false, upgrade("observe-only: false\n", 27).get("pause-punishments"));
    }

    @Test
    void theCommandListAsItWasShippedAllowsEveryCommand() throws Exception {
        String shipped = "cloud:\n  remote-config-commands: [warn, mute, tempmute]\n";
        assertEquals(List.of("*"), flat(upgrade(shipped, 26)).get("cloud.remote-config-commands"));
    }

    @Test
    void aFullCommentedFileKeepsItsCommentsOrderAndValues() throws Exception {
        String operators = text("/config/en.yml")
                .replace("max-transaction-time: 60\n", "max-transaction-time: 45\n")
                .replace("max-clicks-per-tick: 3\n", "max-clicks-per-tick: 7\n");
        List<String> lines = new ArrayList<>(List.of(operators.split("\n", -1)));
        int key = lines.indexOf(Check.SKIP_UNHELD_KEY + ": false");
        int start = key;
        while (lines.get(start - 1).startsWith("#")) start--;
        lines.subList(start, key + 2).clear();
        String older = String.join("\n", lines)
                .replace("config-version: " + CultConfigSpecs.APART + "\n", "config-version: 21\n");
        assertFalse(older.contains(Check.SKIP_UNHELD_KEY));
        Path file = directory.resolve("config.yml");
        Files.writeString(file, older);
        update(file, CultConfigSpecs.mainConfig());
        assertEquals(unquoted(operators), unquoted(Files.readString(file).replace("\r\n", "\n")));
    }

    @Test
    void punishmentsWithoutAStampAreNotGivenOne() throws Exception {
        Path file = directory.resolve("punishments.yml");
        Files.writeString(
                file,
                "Punishments:\n  Combat:\n    checks:\n      - \"AttackMobVisibility\"\n    commands:\n"
                        + "      - \"20:40 [alert]\"\n");
        update(file, CultConfigSpecs.cultConfig("/punishments/"));
        String upgraded = Files.readString(file);
        assertFalse(upgraded.contains(CheckNames.PUNISHMENTS_KEY), upgraded);
        assertTrue(upgraded.contains("AttackMobVisibility"), upgraded);
    }

    /** Only texts are translated: every key and every other value is the English file's. */
    @ParameterizedTest
    @ValueSource(strings = {"de", "es", "fr", "it", "ja", "nl", "pl", "pt", "ro", "ru", "tr", "uk", "zh"})
    void everyLanguageShipsTheSameSettings(String language) throws Exception {
        assertEquals(withoutTexts(bundled("/config/en.yml")), withoutTexts(bundled("/config/" + language + ".yml")));
    }

    private static Map<String, Object> withoutTexts(Map<String, Object> data) {
        Map<String, Object> flat = flat(data);
        // Only the English file names the first, and only the German one the second.
        flat.keySet().removeAll(List.of("max-pending-ping-ms", "VehicleC.setbackvl"));
        flat.replaceAll((key, value) -> value instanceof String ? "text" : value);
        return flat;
    }

    private Map<String, Object> upgrade(String content, int version) throws IOException {
        Path file = directory.resolve("config.yml");
        Files.writeString(file, (content.equals("{}\n") ? "" : content) + "config-flavor: V2\nconfig-version: "
                + version + "\n");
        assertTrue(update(file, CultConfigSpecs.mainConfig()));
        return new Yaml().load(Files.readString(file));
    }

    private boolean update(Path file, ConfigUpdater.Spec spec) throws IOException {
        return new ConfigUpdater(CultConfigSpecs.class, Logger.getLogger(getClass().getName()))
                .update(file.toFile(), spec)
                .migrated;
    }

    private static String text(String resource) throws IOException {
        try (var source = CultConfigSpecs.class.getResourceAsStream(resource)) {
            return new String(source.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    private static Map<String, Object> bundled(String resource) throws IOException {
        return new Yaml().load(text(resource));
    }

    /** {@code yaml} with its list entries unquoted, as the updater may write them either way. */
    private static String unquoted(String yaml) {
        return yaml.replaceAll("(?m)^(\\s*- )\"(.*)\"$", "$1$2");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> nested(Map<String, Object> flat) {
        Map<String, Object> root = new TreeMap<>();
        flat.forEach((key, value) -> {
            int dot = key.indexOf('.');
            if (dot < 0) root.put(key, value);
            else
                ((Map<String, Object>) root.computeIfAbsent(key.substring(0, dot), section -> new TreeMap<>()))
                        .put(key.substring(dot + 1), value);
        });
        return root;
    }

    private static Map<String, Object> flat(Map<String, Object> data) {
        Map<String, Object> flat = new TreeMap<>();
        flatten("", data, flat);
        return flat;
    }

    private static void flatten(String prefix, Map<?, ?> section, Map<String, Object> into) {
        section.forEach((key, value) -> {
            if (value instanceof Map<?, ?> inner && !inner.isEmpty()) flatten(prefix + key + ".", inner, into);
            else into.put(prefix + key, value);
        });
    }
}
