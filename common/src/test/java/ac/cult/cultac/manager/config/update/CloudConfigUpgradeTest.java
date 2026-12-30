package ac.cult.cultac.manager.config.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

/** What a server says itself about the config of the cloud portal, in new files and in ones from before. */
class CloudConfigUpgradeTest {
    private static final Map<String, Object> SHIPPED = Map.of(
            "remote-config",
            true,
            "remote-config-keep",
            List.of(),
            "remote-config-commands",
            List.of("*"));

    @TempDir
    Path directory;

    @Test
    void aV24ConfigGainsTheSwitchesAndKeepsItsOwnValues() throws Exception {
        Map<String, Object> cloud = cloud(upgrade("cloud:\n  proxy-id: \"proxy-a\"\n  team-sync: true\n"));
        assertEquals(SHIPPED, switches(cloud));
        assertEquals("proxy-a", cloud.get("proxy-id"));
        assertEquals(true, cloud.get("team-sync"));
    }

    @Test
    void whatAnOperatorWroteAheadIsKept() throws Exception {
        Map<String, Object> cloud =
                cloud(upgrade("cloud:\n  remote-config: false\n  remote-config-keep: [punishments]\n"));
        assertEquals(false, cloud.get("remote-config"));
        assertEquals(List.of("punishments"), cloud.get("remote-config-keep"));
        assertEquals(SHIPPED.get("remote-config-commands"), cloud.get("remote-config-commands"));
    }

    @Test
    void theListAsItWasShippedAllowsEveryCommandAndAnOwnOneStays() throws Exception {
        assertEquals(
                List.of("*"),
                cloud(upgrade("cloud:\n  remote-config-commands: [warn, mute, tempmute]\n", 26))
                        .get("remote-config-commands"));
        for (List<String> own : List.of(List.<String>of(), List.of("warn"), List.of("warn", "mute", "tempmute", "jail")))
            assertEquals(
                    own,
                    cloud(upgrade("cloud:\n  remote-config-commands: " + own + "\n", 26))
                            .get("remote-config-commands"));
    }

    @ParameterizedTest
    @ValueSource(ints = {9, 10, 14, 18, 20, 22, 23, 24})
    void missingPermissionDefaultsToAllowingThePanel(int version) throws Exception {
        String cloud = "cloud:\n  enabled: true\n  url: \"https://cloud.example\"\n  api-key: \"key\"\n";
        assertEquals(SHIPPED, switches(cloud(upgrade(cloud, version))));
        assertEquals(SHIPPED, switches(cloud(upgrade("", version))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "es", "fr", "it", "ja", "nl", "pl", "pt", "ro", "ru", "tr", "uk", "zh"})
    void everyLanguageShipsThemWithAShortLineEach(String language) throws Exception {
        String text;
        try (var source = CultConfigSpecs.class.getResourceAsStream("/config/" + language + ".yml")) {
            text = new String(source.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
        assertEquals(SHIPPED, switches(cloud(new Yaml().load(text))));
        for (String key : SHIPPED.keySet()) {
            String[] before = text.split("\n  " + key + ": ", 2)[0].split("\n");
            String line = before[before.length - 1];
            assertTrue(line.startsWith("  # ") && line.length() <= 120, line);
            assertTrue(!before[before.length - 2].startsWith("  # "), "one line for " + key);
        }
    }

    private static Map<String, Object> switches(Map<String, Object> cloud) {
        Map<String, Object> switches = new HashMap<>(cloud);
        switches.keySet().removeIf(key -> !key.startsWith("remote-config"));
        return switches;
    }

    private Map<String, Object> upgrade(String content) throws Exception {
        return upgrade(content, 24);
    }

    private Map<String, Object> upgrade(String content, int version) throws Exception {
        Path file = directory.resolve("config.yml");
        Files.writeString(file, content + "config-flavor: V2\nconfig-version: " + version + "\n");
        assertTrue(new ConfigUpdater(
                        CultConfigSpecs.class, Logger.getLogger(getClass().getName()))
                .update(file.toFile(), CultConfigSpecs.mainConfig())
                .migrated);
        Map<String, Object> data = new Yaml().load(Files.readString(file));
        assertEquals(28, data.get("config-version"));
        return data;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cloud(Map<String, Object> data) {
        return (Map<String, Object>) data.get("cloud");
    }
}
