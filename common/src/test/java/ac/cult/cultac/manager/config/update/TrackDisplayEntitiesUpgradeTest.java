package ac.cult.cultac.manager.config.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

class TrackDisplayEntitiesUpgradeTest {
    @TempDir
    Path directory;

    @Test
    void aV25ConfigGainsTheOptionOffWithItsComment() throws Exception {
        String upgraded = upgrade("disable-pong-cancelling: true\n");
        Map<String, Object> data = new Yaml().load(upgraded);
        assertEquals(false, data.get("track-display-entities"));
        assertEquals(true, data.get("disable-pong-cancelling"));
        assertTrue(upgraded.contains(
                "# Track display entities. Off saves CPU, but can affect checks while players ride display entities.\n"
                        + "track-display-entities: false\n"));
    }

    @Test
    void anOperatorsValueIsKept() throws Exception {
        Map<String, Object> data = new Yaml().load(upgrade("track-display-entities: true\n"));
        assertEquals(true, data.get("track-display-entities"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "es", "fr", "it", "ja", "nl", "pl", "pt", "ro", "ru", "tr", "uk", "zh"})
    void bundledLanguagesShipTheOptionOff(String language) throws Exception {
        try (var source = CultConfigSpecs.class.getResourceAsStream("/config/" + language + ".yml")) {
            assertNotNull(source);
            Map<String, Object> data = new Yaml().load(source);
            assertEquals(28, data.get("config-version"));
            assertEquals(false, data.get("track-display-entities"));
        }
    }

    private String upgrade(String content) throws Exception {
        Path file = directory.resolve("config.yml");
        Files.writeString(file, content + "config-flavor: V2\nconfig-version: 25\n");
        assertTrue(new ConfigUpdater(
                        CultConfigSpecs.class, Logger.getLogger(getClass().getName()))
                .update(file.toFile(), CultConfigSpecs.mainConfig())
                .migrated);
        String upgraded = Files.readString(file);
        assertEquals(28, new Yaml().<Map<String, Object>>load(upgraded).get("config-version"));
        return upgraded;
    }
}
