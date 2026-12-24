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

class TimerClientClockToleranceUpgradeTest {
    private static final String KEY = "client-clock-tolerance-ppm";

    @TempDir
    Path directory;

    @Test
    void aV23ConfigGainsTheDefaultTolerance() throws Exception {
        Map<String, Object> timer = timerA(upgrade("TimerA:\n  setbackvl: 10\n  drift: 150\n"));
        assertEquals(200, timer.get(KEY));
        assertEquals(150, timer.get("drift"));
    }

    @Test
    void anOperatorsToleranceIsKept() throws Exception {
        assertEquals(0, timerA(upgrade("TimerA:\n  " + KEY + ": 0\n")).get(KEY));
    }

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "es", "fr", "it", "ja", "nl", "pl", "pt", "ro", "ru", "tr", "uk", "zh"})
    void bundledLanguagesShipTheDefaultTolerance(String language) throws Exception {
        try (var source = CultConfigSpecs.class.getResourceAsStream("/config/" + language + ".yml")) {
            assertNotNull(source);
            Map<String, Object> data = new Yaml().load(source);
            assertEquals(25, data.get("config-version"));
            assertEquals(200, timerA(data).get(KEY));
            assertEquals(120, timerA(data).get("drift"));
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> timerA(Map<String, Object> data) {
        return (Map<String, Object>) data.get("TimerA");
    }

    private Map<String, Object> upgrade(String content) throws Exception {
        Path file = directory.resolve("config.yml");
        Files.writeString(file, content + "config-flavor: V2\nconfig-version: 23\n");
        assertTrue(new ConfigUpdater(
                        CultConfigSpecs.class, Logger.getLogger(getClass().getName()))
                .update(file.toFile(), CultConfigSpecs.mainConfig())
                .migrated);
        Map<String, Object> data = new Yaml().load(Files.readString(file));
        assertEquals(25, data.get("config-version"));
        return data;
    }
}
