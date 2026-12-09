package ac.cult.cultac.manager.config.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.Check;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

class SkipUnheldChecksUpgradeTest {
    @TempDir
    Path directory;

    @Test
    void aV21ConfigGainsTheSwitchOff() throws Exception {
        Map<String, Object> data = upgrade("disable-pong-cancelling: true\n");
        assertEquals(false, data.get(Check.SKIP_UNHELD_KEY));
        assertEquals(true, data.get("disable-pong-cancelling"));
    }

    @Test
    void anOperatorsSwitchIsKept() throws Exception {
        assertEquals(true, upgrade(Check.SKIP_UNHELD_KEY + ": true\n").get(Check.SKIP_UNHELD_KEY));
    }

    @Test
    void aFullCommentedV21ConfigKeepsItsCommentsOrderAndValues() throws Exception {
        String bundled;
        try (var source = CultConfigSpecs.class.getResourceAsStream("/config/en.yml")) {
            assertNotNull(source);
            bundled = new String(source.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
        String operators = bundled.replace("max-transaction-time: 60\n", "max-transaction-time: 45\n")
                .replace("disable-pong-cancelling: false\n", "disable-pong-cancelling: true\n")
                .replace("max-clicks-per-tick: 3\n", "max-clicks-per-tick: 7\n")
                .replace("  - antistutter:linear_3\n", "  - antistutter:linear_3\n  - example:linear\n");
        List<String> lines = new ArrayList<>(List.of(operators.split("\n", -1)));
        int key = lines.indexOf(Check.SKIP_UNHELD_KEY + ": false");
        int start = key;
        while (lines.get(start - 1).startsWith("#")) start--;
        lines.subList(start, key + 2).clear();
        String v21 = String.join("\n", lines).replace("config-version: 23\n", "config-version: 21\n");
        assertTrue(v21.contains("config-version: 21\n") && !v21.contains(Check.SKIP_UNHELD_KEY));

        Path file = directory.resolve("config.yml");
        Files.writeString(file, v21);
        assertTrue(new ConfigUpdater(
                        CultConfigSpecs.class, Logger.getLogger(getClass().getName()))
                .update(file.toFile(), CultConfigSpecs.mainConfig())
                .migrated);

        assertEquals(unquoted(operators), unquoted(Files.readString(file).replace("\r\n", "\n")));
        assertEquals(
                new Yaml().load(operators).toString(),
                new Yaml().load(Files.readString(file)).toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "es", "fr", "it", "ja", "nl", "pl", "pt", "ro", "ru", "tr", "uk", "zh"})
    void bundledLanguagesShipTheSwitchOff(String language) throws Exception {
        try (var source = CultConfigSpecs.class.getResourceAsStream("/config/" + language + ".yml")) {
            assertNotNull(source);
            Map<String, Object> data = new Yaml().load(source);
            assertEquals(23, data.get("config-version"));
            assertEquals(false, data.get(Check.SKIP_UNHELD_KEY));
        }
    }

    /** {@code yaml} with its list entries unquoted, as the updater may write them either way. */
    private static String unquoted(String yaml) {
        return yaml.replaceAll("(?m)^(\\s*- )\"(.*)\"$", "$1$2");
    }

    private Map<String, Object> upgrade(String content) throws Exception {
        Path file = directory.resolve("config.yml");
        Files.writeString(file, content + "config-flavor: V2\nconfig-version: 21\n");
        assertTrue(new ConfigUpdater(
                        CultConfigSpecs.class, Logger.getLogger(getClass().getName()))
                .update(file.toFile(), CultConfigSpecs.mainConfig())
                .migrated);
        Map<String, Object> data = new Yaml().load(Files.readString(file));
        assertEquals(23, data.get("config-version"));
        return data;
    }
}
