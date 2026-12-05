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

class IncomingPacketThresholdUpgradeTest {
    private static final String KEY = "incoming-packet-threshold";
    private static final String ENFORCE = "enforce-incoming-packet-threshold";

    @TempDir
    Path directory;

    @Test
    void aV22ConfigGainsPapersDefault() throws Exception {
        Map<String, Object> data = upgrade("disable-pong-cancelling: true\n");
        assertEquals(300, data.get(KEY));
        assertEquals(false, data.get(ENFORCE));
        assertEquals(true, data.get("disable-pong-cancelling"));
    }

    @Test
    void anOperatorsThresholdIsKept() throws Exception {
        assertEquals(-1, upgrade(KEY + ": -1\n").get(KEY));
        assertEquals(true, upgrade(ENFORCE + ": true\n").get(ENFORCE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "es", "fr", "it", "ja", "nl", "pl", "pt", "ro", "ru", "tr", "uk", "zh"})
    void bundledLanguagesShipPapersDefault(String language) throws Exception {
        try (var source = CultConfigSpecs.class.getResourceAsStream("/config/" + language + ".yml")) {
            assertNotNull(source);
            Map<String, Object> data = new Yaml().load(source);
            assertEquals(23, data.get("config-version"));
            assertEquals(300, data.get(KEY));
            assertEquals(false, data.get(ENFORCE));
        }
    }

    private Map<String, Object> upgrade(String content) throws Exception {
        Path file = directory.resolve("config.yml");
        Files.writeString(file, content + "config-flavor: V2\nconfig-version: 22\n");
        assertTrue(new ConfigUpdater(
                        CultConfigSpecs.class, Logger.getLogger(getClass().getName()))
                .update(file.toFile(), CultConfigSpecs.mainConfig())
                .migrated);
        Map<String, Object> data = new Yaml().load(Files.readString(file));
        assertEquals(23, data.get("config-version"));
        return data;
    }
}
