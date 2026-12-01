package ac.cult.cultac.manager.config.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

/** network.secret is the operator's own key (docs/network.md); no version bump may drop it. */
class NetworkSecretUpgradeTest {
    @TempDir
    Path directory;

    @Test
    void anOperatorsSecretSurvivesAnUpgrade() throws Exception {
        Map<String, Object> data = upgrade("network:\n  type: none\n  secret: \"a long random network secret\"\n");
        assertEquals("a long random network secret", network(data).get("secret"));
        assertEquals("none", network(data).get("type"));
    }

    @Test
    void noSecretAddsNone() throws Exception {
        assertFalse(network(upgrade("network:\n  type: none\n")).containsKey("secret"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> network(Map<String, Object> data) {
        return (Map<String, Object>) data.get("network");
    }

    private Map<String, Object> upgrade(String content) throws Exception {
        Path file = directory.resolve("config.yml");
        Files.writeString(file, content + "config-flavor: V2\nconfig-version: 21\n");
        assertTrue(new ConfigUpdater(
                        CultConfigSpecs.class, Logger.getLogger(getClass().getName()))
                .update(file.toFile(), CultConfigSpecs.mainConfig())
                .migrated);
        Map<String, Object> data = new Yaml().load(Files.readString(file));
        assertEquals(22, data.get("config-version"));
        return data;
    }
}
