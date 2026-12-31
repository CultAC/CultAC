package ac.cult.cultac.manager.config.update;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

class MessageAlertUpgradeTest {
    @TempDir
    Path directory;

    @Test
    void messagesTheOperatorAddedSurviveTheUpgrade() throws Exception {
        Map<String, Object> updated = upgradeV4("en", Map.of("alerts-format-staff", "%player% needs a look"));
        assertEquals("%player% needs a look", updated.get("alerts-format-staff"));
        assertEquals(6, updated.get("config-version"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void messagesTheOperatorAddedInsideAShippedSectionSurviveTheUpgrade() throws Exception {
        Map<String, Object> updated = upgradeV4("en", Map.of("disconnect", Map.of("staff", "%player% needs a look")));
        Map<String, Object> disconnect = (Map<String, Object>) updated.get("disconnect");
        assertEquals("%player% needs a look", disconnect.get("staff"));
        assertTrue(disconnect.size() > 1, disconnect.toString());
    }

    @Test
    void aTranslatedFileKeepsTheOperatorsSuspectedFormat() throws Exception {
        Map<String, Object> updated = upgradeV4("de", Map.of("alerts-format-suspected", "%player% ist verdächtig"));
        assertEquals("%player% ist verdächtig", updated.get("alerts-format-suspected"));
        assertEquals(6, updated.get("config-version"));
    }

    @Test
    void aV5FilesShippedSuspectedWordingGainsTheCategoriesAndKeepsItsOwnStyle() throws Exception {
        Map<String, Object> updated = upgradeFrom(
                5, "en", Map.of("alerts-format-suspected", "%prefix% &r&f%player% &cis suspected of cheating!"));
        assertEquals(
                "%prefix% &r&f%player% &cis suspected of cheating!%categories%",
                updated.get("alerts-format-suspected"));
        assertEquals(6, updated.get("config-version"));
    }

    @Test
    void aV5FilesOwnSuspectedWordingStaysAsItIs() throws Exception {
        for (String own : new String[] {
            "%player% needs a look", "%categories% %player% is suspected of cheating!", "is suspected of cheating! %vl%"
        }) {
            Map<String, Object> updated = upgradeFrom(5, "en", Map.of("alerts-format-suspected", own));
            assertEquals(own, updated.get("alerts-format-suspected"));
        }
    }

    @Test
    void operatorClickActionsArePreserved() throws Exception {
        String format = "<click:run_command:'/custom %player%'>%player%</click>";
        assertEquals(format, upgrade(format).get("alerts-format"));
    }

    private static boolean hasSpectate(Component component) {
        if (component instanceof TextComponent text
                && text.content().contains("Alice")
                && ClickEvent.runCommand("/gladiator spectate Alice").equals(component.clickEvent())) {
            assertNotNull(component.hoverEvent());
            return true;
        }
        return component.children().stream().anyMatch(MessageAlertUpgradeTest::hasSpectate);
    }

    private Map<String, Object> upgradeV4(String language, Map<String, Object> messages) throws Exception {
        return upgradeFrom(4, language, messages);
    }

    private Map<String, Object> upgradeFrom(int version, String language, Map<String, Object> messages)
            throws Exception {
        Path file = directory.resolve("messages.yml");
        Map<String, Object> data = new LinkedHashMap<>(messages);
        data.put("config-version", version);
        data.put("config-flavor", "V2");
        Files.writeString(file, new Yaml().dump(data));
        var results = new ConfigUpdater(CultConfigSpecs.class, Logger.getAnonymousLogger())
                .updateAll(Map.of(file.toFile(), CultConfigSpecs.messages()), language);
        assertTrue(results.get(file.toFile()).migrated);
        return new Yaml().load(Files.readString(file));
    }

    private Map<String, Object> upgrade(String format) throws Exception {
        Path file = directory.resolve("messages.yml");
        Files.writeString(
                file,
                new Yaml()
                        .dump(Map.of(
                                "config-version",
                                3,
                                "config-flavor",
                                "V2",
                                "alerts-format",
                                format,
                                "alerts-format-proxy",
                                format)));
        var result = new ConfigUpdater(CultConfigSpecs.class, Logger.getAnonymousLogger())
                .update(file.toFile(), CultConfigSpecs.messages());
        assertTrue(result.migrated);
        return new Yaml().load(Files.readString(file));
    }
}
